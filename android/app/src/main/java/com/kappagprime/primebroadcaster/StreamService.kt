package com.kappagprime.primebroadcaster

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.AudioManager
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.media.MediaRecorder
import android.media.projection.MediaProjectionManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import android.view.OrientationEventListener
import androidx.core.content.ContextCompat
import java.security.SecureRandom

// Stato condiviso con l'interfaccia (aggiornato sempre dal thread principale).
object StreamState {
    @Volatile var micMuted = false // «Microfono acceso» spento: a OBS arriva silenzio
    var running = false
    var status = ""
    var pcAddress: String? = null
    var mode = ""
    private val listeners = mutableSetOf<() -> Unit>()

    fun listen(l: () -> Unit) = listeners.add(l)
    fun unlisten(l: () -> Unit) = listeners.remove(l)
    fun notifyChanged() = listeners.toList().forEach { it() }
}

class StreamService : Service() {
    companion object {
        private const val TAG = "PB-Service"
        const val ACTION_START = "start"
        const val ACTION_STOP = "stop"
        const val ACTION_SWITCH_CAMERA = "switch_camera"
        const val ACTION_ORIENTATION = "orientation"
        const val EXTRA_MODE = "mode"           // "screen" | "camera"
        const val EXTRA_QUALITY = "quality"     // "high" | "medium" | "low"
        const val EXTRA_HEVC = "hevc"
        const val EXTRA_FRONT = "front"
        const val EXTRA_NATURAL = "natural"
        const val EXTRA_NET = "net"             // "home" (collegamento diretto) | "irl" (SRT)
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        private const val CHANNEL = "stream"
        private const val NOTIFICATION_ID = 1

        @Volatile var camera: CameraCapture? = null
            private set

        fun stop(context: Context) {
            context.startService(Intent(context, StreamService::class.java).setAction(ACTION_STOP))
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private var server: StreamServer? = null
    private var srt: SrtLink? = null      // rete «IRL»: al posto di server
    private var aac: AacEncoder? = null   // in SRT l'audio viaggia in AAC
    private var video: VideoEncoder? = null
    private var audio: AudioCapture? = null
    private var screen: ScreenCapture? = null
    private var presence: Presence? = null
    private var orientationListener: OrientationEventListener? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private var baseNs = 0L
    private var fps = 30
    private var bitrate = 8_000_000
    private var shortSide = 1080
    private var hevc = false
    private var isCamera = false
    private var cameraRotation = 0
    private var pendingRotation = -1
    private var stopping = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> if (!StreamState.running) start(intent) else Log.i(TAG, "già in trasmissione")
            ACTION_STOP -> stopAll(null)
            ACTION_SWITCH_CAMERA -> switchCamera()
            ACTION_ORIENTATION -> camera?.let { rotateCamera(cameraRotation) }
        }
        return START_NOT_STICKY
    }

    private fun setStatus(text: String, pc: String? = StreamState.pcAddress) {
        main.post {
            StreamState.status = text
            StreamState.pcAddress = pc
            StreamState.notifyChanged()
            updateNotification()
        }
    }

    // ---------------------------------------------------------------- avvio

    @SuppressLint("WakelockTimeout")
    private fun start(intent: Intent) {
        Auth.init(this)
        val mode = intent.getStringExtra(EXTRA_MODE) ?: "screen"
        isCamera = mode == "camera"
        isMic = mode == "mic"
        // Il PC decodifica con il decodificatore H.264 di Windows: niente HEVC per ora.
        hevc = false
        when (intent.getStringExtra(EXTRA_QUALITY) ?: "medium") {
            "high" -> { shortSide = 1080; fps = 60; bitrate = 12_000_000 }
            "low" -> { shortSide = 720; fps = 30; bitrate = 4_000_000 }
            else -> { shortSide = 1080; fps = 30; bitrate = 8_000_000 }
        }
        if (hevc) bitrate = bitrate * 7 / 10

        val micGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        createChannel()
        val type = if (isMic) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else if (isCamera) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or
                (if (micGranted) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
        } else ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        try {
            startForeground(NOTIFICATION_ID, buildNotification(L.t("Avvio…")), type)
        } catch (e: Exception) {
            Log.e(TAG, "startForeground", e)
            fail(L.t("Android non ha permesso di avviare la trasmissione: ${e.message}"))
            return
        }

        StreamState.running = true
        StreamState.mode = mode
        StreamState.pcAddress = null
        stopping = false
        setStatus(L.t("Avvio…"), null)

        wifiLock = (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "PrimeBroadcaster").apply {
                setReferenceCounted(false)
                acquire()
            }
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PrimeBroadcaster:stream").apply {
                setReferenceCounted(false)
                acquire()
            }

        baseNs = System.nanoTime()
        val irl = intent.getStringExtra(EXTRA_NET) == "irl"
        val passphrase = if (irl) "srt-irl" else randomPassphrase()
        if (irl) {
            // Rete IRL: è il telefono a collegarsi in SRT al PC (che si mette in ascolto quando lo vede)
            srt = SrtLink(this,
                onState = { connected, where ->
                    if (connected) setStatus(L.t("Collegato a OBS in SRT"), where ?: "PC")
                    else setStatus(L.t("In attesa di OBS sul PC (SRT)…"), null)
                },
                onKeyFrameNeeded = { video?.requestKeyFrame() },
                maxBitrate = bitrate,
                onBitrate = { b -> video?.setBitrate(b) },
                onVia = { vps ->
                    // il plugin capisce dal «:vps» che deve prendere la live dalla VPS IRL
                    presence?.let {
                        it.mode = if (vps) "$mode:vps" else "$mode:srt"
                        it.refreshNow()
                    }
                })
        } else {
            val srv = StreamServer(passphrase,
                onClient = { connected, address ->
                    if (connected) setStatus(L.t("Collegato a OBS"), address ?: "PC")
                    else setStatus(L.t("In attesa di OBS sul PC…"), null)
                },
                onKeyFrameNeeded = { video?.requestKeyFrame() })
            try {
                srv.start()
            } catch (e: Exception) {
                fail(L.t("Impossibile preparare la rete: ${e.message}"))
                return
            }
            server = srv
            // anche via internet: così OBS riceve il telefono pure se è col 5G o su un'altra rete
            srv.startRelay(Presence.deviceId(this))
        }

        try {
            naturalAudio = intent.getBooleanExtra(EXTRA_NATURAL, true)
            if (isMic) startMic(micGranted)
            else if (isCamera) startCamera(intent.getBooleanExtra(EXTRA_FRONT, false), micGranted)
            else startScreen(intent, micGranted)
        } catch (e: Exception) {
            Log.e(TAG, "avvio", e)
            fail(L.t("Avvio non riuscito: ${e.message}"))
            return
        }

        srt?.let {
            if (audio == null) it.videoOnly()
            it.start()
        }
        presence = Presence(this).apply {
            port = server?.port ?: 0
            this.passphrase = passphrase
            // il plugin capisce dal «:srt» che deve aspettare il telefono in SRT
            this.mode = if (irl) (if (srt?.viaVps == true) "$mode:vps" else "$mode:srt") else mode
            start()
        }
        watchNetwork()
        setStatus(if (irl) L.t("In attesa di OBS sul PC (SRT)…") else L.t("In attesa di OBS sul PC…"), null)
    }

    private fun newVideoEncoder(width: Int, height: Int): VideoEncoder {
        val (w, h) = VideoEncoder.fitSize(width, height, fps, hevc)
        val link = srt
        if (link != null) {
            // SRT: le intestazioni (SPS/PPS) le aggiunge il client davanti ai fotogrammi chiave
            return VideoEncoder(
                w, h, fps, bitrate, hevc, repeatFrames = !isCamera,
                onConfig = { link.setVideoConfig(it) },
                onFrame = { data, ptsUs, key -> link.sendVideo(data, clockUs(ptsUs * 1000), key) },
            ).also {
                it.start()
                // codificatore rifatto (es. telefono girato): riparte dal bitrate che la rete regge adesso
                if (link.bitrate > 0) it.setBitrate(link.bitrate)
            }
        }
        val srv = server!!
        var config: ByteArray? = null
        return VideoEncoder(
            w, h, fps, bitrate, hevc, repeatFrames = !isCamera,
            onConfig = { config = it },
            onFrame = { data, ptsUs, key ->
                // Le intestazioni del codec viaggiano davanti a ogni fotogramma chiave: OBS si
                // aggancia in qualunque momento.
                val c = config
                val payload = if (key && c != null) c + data else data
                srv.sendVideo(payload, clockUs(ptsUs * 1000), key)
            },
        ).also { it.start() }
    }

    // Tempo in µs sull'orologio del telefono (System.nanoTime); il PC lo allinea al suo.
    private fun clockUs(ns: Long): Long {
        val now = System.nanoTime()
        val t = if (kotlin.math.abs(ns - now) > 3_000_000_000L) now else ns
        return t / 1000
    }

    private fun align8(v: Double) = (Math.round(v / 8.0) * 8).toInt()

    // ---------------------------------------------------------------- schermo

    private fun startScreen(intent: Intent, micGranted: Boolean) {
        val code = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        @Suppress("DEPRECATION")
        val data: Intent = intent.getParcelableExtra(EXTRA_RESULT_DATA)
            ?: throw IllegalStateException(L.t("manca il permesso di registrare lo schermo"))
        val projection = getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, data)
            ?: throw IllegalStateException(L.t("permesso di registrare lo schermo non valido"))

        val capture = ScreenCapture(this, projection,
            onOrientation = { landscape -> main.post { rotateScreen(landscape) } },
            onStopped = { main.post { stopAll(null) } })
        screen = capture
        val landscape = capture.isLandscapeNow()
        val (w, h) = screenSize(capture, landscape)
        val enc = newVideoEncoder(w, h)
        video = enc
        capture.start(enc.inputSurface, enc.width, enc.height, landscape)

        if (micGranted) {
            try {
                val config = AudioPlaybackCaptureConfiguration.Builder(projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build()
                startAudio(buildRecord(config, null))
            } catch (e: Exception) {
                Log.w(TAG, "audio del gioco non disponibile: ${e.message}")
            }
        }
    }

    private fun screenSize(capture: ScreenCapture, landscape: Boolean): Pair<Int, Int> {
        val (nw, nh) = capture.naturalSize()
        val shortNat = minOf(nw, nh).toDouble()
        val longNat = maxOf(nw, nh).toDouble()
        // Il lato lungo non supera il Full HD (1280 in leggera): in OBS il telefono non occupa mai
        // più di così, e un'immagine più piccola arriva prima.
        val longMax = if (shortSide <= 720) 1280.0 else 1920.0
        val s = minOf(shortSide.toDouble(), shortNat, longMax * shortNat / longNat)
        val shortOut = align8(s).let { if (it > s + 1) it - 8 else it }.coerceAtLeast(16)
        val longOut = align8(longNat * shortOut / shortNat)
        return if (landscape) Pair(longOut, shortOut) else Pair(shortOut, longOut)
    }

    private fun rotateScreen(landscape: Boolean) {
        val capture = screen ?: return
        if (stopping) return
        val (w, h) = screenSize(capture, landscape)
        val old = video
        old?.muted = true
        val enc = newVideoEncoder(w, h)
        video = enc
        capture.switchSurface(enc.inputSurface, enc.width, enc.height)
        Thread { old?.stop() }.start()
        Log.i(TAG, "rotazione: ora ${enc.width}x${enc.height}")
    }

    // ---------------------------------------------------------------- solo microfono (emergenza)
    private var isMic = false
    private var micFrameTimer: Runnable? = null

    private fun startMic(micGranted: Boolean) {
        if (!micGranted) throw IllegalStateException(L.t("serve il permesso del microfono"))
        // un'immagine fissa piccola (serve al collegamento; OBS non la mostra)
        val enc = newVideoEncoder(640, 360)
        video = enc
        val draw = Runnable {
            try {
                val c = enc.inputSurface.lockHardwareCanvas()
                c.drawColor(android.graphics.Color.BLACK) // OBS non lo mostra: in modalità microfono si usa solo la voce
                enc.inputSurface.unlockCanvasAndPost(c)
            } catch (e: Exception) {
                Log.w(TAG, "immagine del microfono: ${e.message}")
            }
        }
        val tick = object : Runnable {
            override fun run() {
                if (stopping || video !== enc) return
                draw.run()
                main.postDelayed(this, 1000)
            }
        }
        micFrameTimer = tick
        main.post(tick)
        startAudio(buildRecord(null, micSource()))
        StreamState.notifyChanged()
    }

    // ---------------------------------------------------------------- fotocamera

    private fun startCamera(front: Boolean, micGranted: Boolean) {
        val cam = CameraCapture(this, front, fps,
            onLost = { lost ->
                if (lost) setStatus(L.t("📷 La fotocamera la sta usando un'altra app: la riprendo appena si libera."))
                else { video?.requestKeyFrame(); setStatus(L.t("Fotocamera ripresa.")) }
            }) { msg -> main.post { fail(msg) } }
        camera = cam
        val longSide = align8(shortSide * 16.0 / 9.0)
        cam.open(longSide) {
            main.post {
                if (stopping) return@post
                cameraRotation = fixRotation(currentDeviceRotation())
                cam.setRotation(cameraRotation)
                val (w, h) = cameraSize(cam, cameraRotation)
                val enc = newVideoEncoder(w, h)
                video = enc
                cam.setEncoderSurface(enc.inputSurface, enc.width, enc.height)
                StreamState.notifyChanged()
            }
        }
        orientationListener = object : OrientationEventListener(this@StreamService) {
            private var since = 0L
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
                val snapped = ((orientation + 45) / 90 * 90) % 360
                // orientamento scelto nell'app: si segue solo il verso (destra/sinistra), mai il cambio
                val rotation = fixRotation((360 - snapped) % 360) // come Display.getRotation(), in gradi
                if (rotation == cameraRotation) {
                    pendingRotation = -1
                    return
                }
                val now = System.currentTimeMillis()
                if (rotation != pendingRotation) {
                    pendingRotation = rotation
                    since = now
                } else if (now - since > 600) {
                    pendingRotation = -1
                    rotateCamera(rotation)
                }
            }
        }.also { if (it.canDetectOrientation()) it.enable() }

        if (micGranted) {
            try {
                startAudio(buildRecord(null, micSource()))
            } catch (e: Exception) {
                Log.w(TAG, "microfono non disponibile: ${e.message}")
            }
        }
    }

    private fun switchCamera() {
        val cam = camera ?: return
        if (stopping) return
        cam.switchCamera {
            main.post {
                getSharedPreferences("settings", MODE_PRIVATE).edit().putBoolean("front", cam.front).apply()
                video?.requestKeyFrame()
                StreamState.notifyChanged()
            }
        }
    }

    // Orizzontale o verticale fissi (scelto in «Invia al PC»): l'immagine non si gira più da sola
    // L'immagine segue sempre il verso del telefono (resta dritta); la forma dell'uscita
    // (orizzontale o verticale) la decide l'interruttore e la fotocamera viene ritagliata al centro.
    private fun fixRotation(r: Int): Int = r

    private fun currentDeviceRotationNatural(): Boolean = resources.configuration.let {
        val r = currentDeviceRotation()
        val portraitNow = it.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
        if (r % 180 == 0) portraitNow else !portraitNow
    }

    private fun currentDeviceRotation(): Int {
        val d = getSystemService(android.hardware.display.DisplayManager::class.java)
            .getDisplay(android.view.Display.DEFAULT_DISPLAY)
        return (d?.rotation ?: 0) * 90
    }

    private fun cameraSize(cam: CameraCapture, rotation: Int): Pair<Int, Int> {
        val longSide = align8(shortSide * 16.0 / 9.0)
        val landscape = getSharedPreferences("settings", MODE_PRIVATE).getBoolean("send_landscape", true)
        return if (landscape) Pair(longSide, shortSide) else Pair(shortSide, longSide)
    }

    private fun rotateCamera(rotation: Int) {
        val cam = camera ?: return
        if (stopping) return
        val oldPortrait = video?.let { it.height > it.width } ?: cameraSize(cam, cameraRotation).let { it.second > it.first }
        cameraRotation = rotation
        val (w, h) = cameraSize(cam, rotation)
        cam.setRotation(rotation)
        if ((h > w) != oldPortrait) {
            val old = video
            old?.muted = true
            val enc = newVideoEncoder(w, h)
            video = enc
            cam.setEncoderSurface(enc.inputSurface, enc.width, enc.height)
            main.postDelayed({ Thread { old?.stop() }.start() }, 300)
            StreamState.notifyChanged()
        }
        Log.i(TAG, "rotazione fotocamera: $rotation°")
    }

    // ---------------------------------------------------------------- audio

    // "Audio naturale": il microfono così com'è, senza la riduzione del rumore del telefono (che nei
    // locali rumorosi taglia la voce). "Voce pulita": filtri del telefono accesi.
    private var naturalAudio = true

    private fun micSource(): Int {
        if (!naturalAudio) return MediaRecorder.AudioSource.CAMCORDER
        val am = getSystemService(AudioManager::class.java)
        val raw = am?.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
        // VOICE_RECOGNITION per Android è senza riduzione del rumore e senza controllo del volume
        return if (raw) MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.VOICE_RECOGNITION
    }

    // Forza accesi o spenti i filtri audio del telefono sulla nostra registrazione.
    private fun applyAudioEffects(rec: AudioRecord) {
        val id = rec.audioSessionId
        val on = !naturalAudio
        try {
            if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(id)?.let { it.enabled = on; effects += it }
        } catch (_: Exception) {
        }
        try {
            if (AutomaticGainControl.isAvailable()) AutomaticGainControl.create(id)?.let { it.enabled = on; effects += it }
        } catch (_: Exception) {
        }
        try {
            if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(id)?.let { it.enabled = false; effects += it }
        } catch (_: Exception) {
        }
    }

    private val effects = mutableListOf<AudioEffect>()

    @SuppressLint("MissingPermission")
    private fun buildRecord(capture: AudioPlaybackCaptureConfiguration?, source: Int?): AudioRecord {
        val rate = 48_000
        fun make(channelMask: Int): AudioRecord {
            val min = AudioRecord.getMinBufferSize(rate, channelMask, AudioFormat.ENCODING_PCM_16BIT)
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(rate)
                .setChannelMask(channelMask)
                .build()
            val b = AudioRecord.Builder().setAudioFormat(format).setBufferSizeInBytes(maxOf(min * 2, rate / 5 * 4))
            if (capture != null) b.setAudioPlaybackCaptureConfig(capture)
            if (source != null) b.setAudioSource(source)
            return b.build()
        }
        var rec = make(AudioFormat.CHANNEL_IN_STEREO)
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            rec = make(AudioFormat.CHANNEL_IN_MONO)
        }
        check(rec.state == AudioRecord.STATE_INITIALIZED) { L.t("registratore audio non pronto") }
        if (source != null) applyAudioEffects(rec)
        return rec
    }

    private fun startAudio(record: AudioRecord) {
        srt?.let { link ->
            // SRT: audio in AAC (stessi tempi del video, così restano allineati)
            val enc = AacEncoder(record.sampleRate, record.channelCount, 160_000) { data, ptsUs -> link.sendAudio(data, ptsUs) }
            enc.start()
            aac = enc
            link.setAudioInfo(record.sampleRate, record.channelCount == 2)
            val cap = AudioCapture(record) { pcm, ptsNs, _ ->
                if (StreamState.micMuted) java.util.Arrays.fill(pcm, 0.toByte())
                enc.feed(pcm, ptsNs / 1000)
            }
            cap.start()
            audio = cap
            return
        }
        val srv = server ?: return
        val cap = AudioCapture(record) { pcm, ptsNs, channels ->
            if (StreamState.micMuted) java.util.Arrays.fill(pcm, 0.toByte())
            srv.sendAudio(pcm, ptsNs / 1000, channels)
        }
        cap.start()
        audio = cap
    }

    // ---------------------------------------------------------------- rete

    private fun watchNetwork() {
        val cm = getSystemService(ConnectivityManager::class.java)
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                presence?.refreshNow()
            }

            override fun onLinkPropertiesChanged(network: Network, lp: android.net.LinkProperties) {
                presence?.refreshNow()
            }
        }
        try {
            cm.registerDefaultNetworkCallback(cb)
            networkCallback = cb
        } catch (_: Exception) {
        }
    }

    // ---------------------------------------------------------------- arresto

    private fun fail(message: String) {
        stopAll(message)
    }

    private fun stopAll(error: String?) {
        if (stopping) return
        stopping = true
        orientationListener?.disable()
        orientationListener = null
        networkCallback?.let {
            try {
                getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it)
            } catch (_: Exception) {
            }
        }
        networkCallback = null
        presence?.stop()
        presence = null

        val v = video
        val a = audio
        val fx = effects.toList()
        effects.clear()
        val sc = screen
        val c = camera
        val srv = server
        val link = srt
        val enc = aac
        video = null
        audio = null
        srt = null
        aac = null
        screen = null
        camera = null
        server = null
        // Ordine sicuro: prima si smette di disegnare/catturare, poi si liberano i codificatori.
        Thread {
            for (e in fx) try {
                e.release()
            } catch (_: Exception) {
            }
            try {
                srv?.stop()
                link?.stop()
                try {
                    sc?.detachSurface()
                } catch (_: Exception) {
                }
                c?.close()
                a?.stop()
                enc?.stop()
                v?.stop()
                try {
                    sc?.stop()
                } catch (_: Exception) {
                }
            } catch (t: Throwable) {
                Log.w(TAG, "arresto: ${t.message}")
            }
        }.start()

        wifiLock?.release()
        wakeLock?.release()
        wifiLock = null
        wakeLock = null

        StreamState.running = false
        StreamState.pcAddress = null
        StreamState.status = error ?: ""
        StreamState.notifyChanged()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stopAll(null)
        super.onDestroy()
    }

    // ---------------------------------------------------------------- notifica

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, L.t("Trasmissione al PC"), NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, StreamService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        val title = if (isCamera) L.t("Fotocamera inviata al PC") else L.t("Schermo inviato al PC")
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
        if (isCamera) {
            val switch = PendingIntent.getService(
                this, 2, Intent(this, StreamService::class.java).setAction(ACTION_SWITCH_CAMERA),
                PendingIntent.FLAG_IMMUTABLE
            )
            b.addAction(Notification.Action.Builder(null, "Cambia fotocamera", switch).build())
        }
        return b.addAction(Notification.Action.Builder(null, L.t("Ferma"), stop).build()).build()
    }

    private fun updateNotification() {
        if (!StreamState.running) return
        val text = StreamState.status.ifEmpty { L.t("In attesa di OBS sul PC…") }
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(text))
    }

    // Parola d'ordine fissa per questo telefono: così l'indirizzo che OBS usa non cambia a ogni
    // avvio e OBS si ricollega da solo senza dover rifare la fonte.
    private fun randomPassphrase(): String {
        val prefs = getSharedPreferences("device", MODE_PRIVATE)
        prefs.getString("passphrase", null)?.let { if (it.length >= 16) return it }
        val chars = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"
        val rnd = SecureRandom()
        val pass = (1..24).map { chars[rnd.nextInt(chars.length)] }.joinToString("")
        prefs.edit().putString("passphrase", pass).apply()
        return pass
    }
}
