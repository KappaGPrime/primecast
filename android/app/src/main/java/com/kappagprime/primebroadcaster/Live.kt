package com.kappagprime.primebroadcaster

import org.json.JSONObject
import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.OrientationEventListener
import android.view.Surface
import com.pedro.common.ConnectChecker
import com.pedro.common.StreamingStatsReport
import com.pedro.rtmp.rtmp.RtmpClient
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

// Diretta dal telefono su Twitch: fotocamera + microfono, con alert e chat disegnati sopra.
// Vive finché l'app la usa (anteprima) o finché è in diretta (tenuta viva da LiveService).
object Live {
    private const val TAG = "PB-Live"

    enum class Phase { OFF, PREVIEW, STARTING, LIVE, RECONNECTING }

    // Stato per l'interfaccia (sempre dal thread principale)
    var phase = Phase.OFF
        private set
    var status = ""
        private set
    var error: String? = null
    var liveSinceMs = 0L
        private set
    var kbps = 0
        private set
    var viewers: Int? = null
        private set
    var eventsConnected = false
        private set
    var micMuted = false
        set(v) { field = v; notifyChanged() }
    // PAUSA: immagine «Torno subito» al posto di camera e overlay, nessun suono (microfono e
    // suoni degli avvisi), la diretta resta collegata. Il MUTO del microfono è separato: alla
    // ripresa resta com'era prima della pausa.
    var paused = false
        private set

    // ---------------------------------------------------------------- per la diretta a tutto schermo
    // Livello del microfono (0..1), dati mandati, ultimi avvisi e ultimi messaggi della chat.
    @Volatile var micLevel = 0f
        private set
    @Volatile var bytesSent = 0L
        private set
    class AlertEntry(val alert: LiveAlert, val timeMs: Long = System.currentTimeMillis())
    val alertLog = ArrayList<AlertEntry>()
    var alertsUnseen = 0
    val chatLog = ArrayList<ChatLine>()

    private fun meter(pcm: ByteArray) {
        var peak = 0
        var i = 0
        while (i + 1 < pcm.size) {
            val v = (pcm[i].toInt() and 0xFF) or (pcm[i + 1].toInt() shl 8)
            val a = if (v < 0) -v else v
            if (a > peak) peak = a
            i += 8
        }
        val db = if (peak <= 0) -60.0 else 20 * kotlin.math.log10(peak / 32768.0)
        val lvl = ((db + 60) / 60).toFloat().coerceIn(0f, 1f)
        micLevel = if (lvl > micLevel) lvl else micLevel * 0.85f + lvl * 0.15f
    }

    // Rete in uso adesso: «Wi-Fi», «Dati mobili», «Cavo»
    fun networkName(): String {
        if (!::app.isInitialized) return ""
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return L.t("Nessuna rete")
        return when {
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> L.t("Wi-Fi")
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> L.t("Dati mobili")
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) -> L.t("Cavo")
            else -> L.t("Rete")
        }
    }

    fun setPaused(on: Boolean) {
        if (on == paused) return
        val ov = overlay
        if (on) ov?.setMask(pauseCard()) else ov?.setMask(null)
        paused = on
        notifyChanged()
    }

    private fun pauseCard(): android.graphics.Bitmap {
        val w = if (landscape) 1280 else 720
        val h = if (landscape) 720 else 1280
        val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp)
        c.drawColor(0xFF0B0F14.toInt())
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFC83D.toInt()
            textAlign = android.graphics.Paint.Align.CENTER
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            textSize = minOf(w, h) / 8f
        }
        c.drawText(L.t("Torno subito"), w / 2f, h / 2f + p.textSize / 3f, p)
        return bmp
    }

    private val listeners = mutableSetOf<() -> Unit>()
    fun listen(l: () -> Unit) = listeners.add(l)
    fun unlisten(l: () -> Unit) = listeners.remove(l)
    private fun notifyChanged() = main.post { listeners.toList().forEach { it() } }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var app: Context

    var camera: CameraCapture? = null
        private set
    var overlay: LiveOverlay? = null
        private set
    private var orientationListener: OrientationEventListener? = null
    private var rotation = 0

    // Uscita scelta per questa sessione
    var landscape = true
        private set
    var outW = 1920
        private set
    var outH = 1080
        private set
    private var fps = 30
    private var targetBitrate = 6_000_000
    private var minBitrate = 1_000_000
    private var currentBitrate = 6_000_000
    var chimeOn = true

    private var video: VideoEncoder? = null
    private var aac: AacEncoder? = null
    private var mic: AudioCapture? = null
    private val effects = mutableListOf<AudioEffect>()
    private var rtmp: RtmpClient? = null
    // Diretta che passa dalla VPS: il telefono manda in SRT (con il bonding Wi-Fi + dati mobili) e la VPS tiene
    // il collegamento con Twitch. Così il passaggio al PC (e ritorno) avviene senza staccarsi da Twitch.
    private var vps: SrtLink? = null
    var viaVps = false
        private set
    private var chat: TwitchChat? = null
    private var projection: android.media.projection.MediaProjection? = null
    @Volatile private var overlayAudio: OverlayAudio? = null
    private var events: TwitchEvents? = null
    private var kickChat: KickChat? = null
    private var ytChat: YouTubeChat? = null

    @Volatile private var publishing = false
    @Volatile private var waitKey = true
    @Volatile private var baseUs = -1L
    @Volatile private var sps: ByteBuffer? = null
    private var url = ""
    private var userStopped = false

    // ---------------------------------------------------------------- anteprima

    // quality: "high" 1080p 6 Mbit, "medium" 720p 3,5 Mbit, "low" 480p 1,5 Mbit (rete del telefono debole)
    fun startPreview(context: Context, landscape: Boolean, front: Boolean, quality: String) {
        app = context.applicationContext
        if (phase != Phase.OFF) return
        this.landscape = landscape
        val short = when (quality) {
            "high" -> { targetBitrate = 6_000_000; minBitrate = 1_500_000; 1080 }
            "low" -> { targetBitrate = 1_500_000; minBitrate = 500_000; 480 }
            else -> { targetBitrate = 3_500_000; minBitrate = 1_000_000; 720 }
        }
        currentBitrate = targetBitrate
        fps = 30
        val long = (short * 16 / 9 + 7) / 8 * 8
        val (w, h) = VideoEncoder.fitSize(if (landscape) long else short, if (landscape) short else long, fps, false)
        outW = w
        outH = h

        val ov = LiveOverlay(app).also { it.configure(w, h) }
        ov.setWebSources(PhoneScenes.currentSources(app.getSharedPreferences("live", Context.MODE_PRIVATE)))
        ov.onAlertShown = {
            if (chimeOn) chime.play()
            alertLog.add(0, AlertEntry(it))
            while (alertLog.size > 30) alertLog.removeAt(alertLog.size - 1)
            alertsUnseen++
            notifyChanged()
        }
        ov.onChat = {
            chatLog.add(it)
            while (chatLog.size > 30) chatLog.removeAt(0)
            notifyChanged()
        }
        overlay = ov
        val scene = PhoneScenes.current(app.getSharedPreferences("live", Context.MODE_PRIVATE))
        val cam = CameraCapture(app, if (scene != null && scene.camera != "none") scene.camera == "front" else front, fps,
            onLost = { lost -> main.post { cameraLost(lost) } }) { msg -> main.post { fail(msg) } }
        camera = cam
        cam.setPlannedOutput(w, h)
        cam.startTicking()
        PhoneScenes.current(app.getSharedPreferences("live", Context.MODE_PRIVATE))?.let { sc ->
            ov.setCameraScene(sc.id, sc.camera != "none")
        }
        cam.overlay = ov
        phase = Phase.PREVIEW
        status = ""
        cam.open(long) {
            main.post {
                rotation = if (landscape) landscapeRotation() else 0
                cam.setRotation(rotation)
                notifyChanged()
            }
        }
        orientationListener = object : OrientationEventListener(app) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN || !this@Live.landscape) return
                // In orizzontale si segue solo il verso (girato a sinistra o a destra)
                val r = when (orientation) {
                    in 45..135 -> 270
                    in 225..315 -> 90
                    else -> return
                }
                if (r != rotation) {
                    rotation = r
                    camera?.setRotation(r)
                }
            }
        }.also { if (it.canDetectOrientation()) it.enable() }
        startChatAndEvents()
        notifyChanged()
    }

    private fun landscapeRotation(): Int {
        val d = app.getSystemService(android.hardware.display.DisplayManager::class.java)
            .getDisplay(android.view.Display.DEFAULT_DISPLAY)
        val r = (d?.rotation ?: 1) * 90
        return if (r == 270) 270 else 90
    }

    // La fotocamera l'ha presa un'altra app (o è tornata): la diretta resta in piedi
    @Volatile private var cameraAway = false
    private fun cameraLost(lost: Boolean) {
        cameraAway = lost
        warning = if (lost) CAMERA_AWAY else null
        if (!lost) video?.requestKeyFrame()
        if (phase == Phase.PREVIEW) status = if (lost) CAMERA_AWAY else ""
        notifyChanged()
    }
    private val CAMERA_AWAY get() = L.t("📷 La fotocamera la sta usando un'altra app: la diretta continua, la riprendo appena si libera.")

    fun setPreviewSurface(surface: Surface?, w: Int, h: Int) {
        camera?.setPreviewSurface(surface, w, h)
    }

    // remember = false: cambio solo per guardare (anteprima della Scena pronta), la scena non se lo ricorda
    fun switchCamera(remember: Boolean = true) {
        val cam = camera ?: return
        cam.switchCamera {
            main.post {
                if (!remember) {
                    video?.requestKeyFrame()
                    notifyChanged()
                    return@post
                }
                val prefs = app.getSharedPreferences("live", Context.MODE_PRIVATE)
                prefs.edit().putBoolean("front", cam.front).apply()
                // la scena si ricorda la fotocamera scelta: girando il telefono (o riaprendo) resta quella
                val cur = PhoneScenes.current(prefs)
                if (cur != null && cur.camera != "none") {
                    val side = if (cam.front) "front" else "back"
                    if (cur.camera != side) {
                        val all = PhoneScenes.load(prefs)
                        all.firstOrNull { it.id == cur.id }?.camera = side
                        PhoneScenes.save(prefs, all)
                    }
                }
                video?.requestKeyFrame()
                notifyChanged()
            }
        }
    }

    // Uscita dalla pagina (o app in secondo piano) senza diretta: si spegne tutto.
    fun closePreview() {
        if (phase != Phase.PREVIEW) return
        shutdown()
    }

    private fun startChatAndEvents() {
        // Alert dalla cassa: donazioni di StreamElements/Streamlabs e voce per gli eventi del canale
        if (::app.isInitialized) Cassa.start(app)
        // Kick: chat e avvisi insieme, dal nostro server (webhook di Kick)
        if (Auth.loggedIn && Auth.platform == Platform.KICK) {
            val ov = overlay ?: return
            kickChat = KickChat({ ov.addChat(it) }, { ov.pushAlert(it); Cassa.onAlert(it) }, { ok -> eventsConnected = ok; notifyChanged() })
                .also { it.start(Auth.platformChannelId) }
            return
        }
        // YouTube: chat ed eventi dal nostro server (letti una volta per canale)
        if (Auth.loggedIn && Auth.platform == Platform.YOUTUBE) {
            val ov = overlay ?: return
            ytChat = YouTubeChat({ ov.addChat(it) }, { ov.pushAlert(it); Cassa.onAlert(it) }, { ok -> eventsConnected = ok; notifyChanged() })
                .also { it.start(Auth.platformChannelId) }
            return
        }
        if (Auth.loggedIn && Auth.platform != Platform.TWITCH) return
        val login = TwitchApi.login.ifEmpty { Auth.login }
        val ov = overlay ?: return
        chat = TwitchChat({ line ->
            ov.addChat(line)
            // Senza EventSub (permesso mancante) gli eventi arrivano dalla chat
            if (!eventsConnected && line.event != null) chatEventToAlert(line)?.let { ov.pushAlert(it); Cassa.onAlert(it) }
        }, { }).also {
            if (login.isNotEmpty()) it.start(login)
            else Thread { if (TwitchApi.ensureUser()) main.post { chat?.start(TwitchApi.login) } }.start()
        }
        events = TwitchEvents({ ov.pushAlert(it); Cassa.onAlert(it) }, { ok -> eventsConnected = ok; notifyChanged() }).also {
            if (TwitchApi.hasTokens) it.start()
        }
    }

    private fun chatEventToAlert(l: ChatLine): LiveAlert? = when (val ev = l.event) {
        "sub", "resub" -> LiveAlert(ev ?: "sub", l.name, L.t("Nuovo abbonato"), l.text)
        "subgift" -> LiveAlert("subgift", l.name, l.system ?: L.t("Sub regalata"))
        "raid" -> LiveAlert("raid", l.name, l.system ?: L.t("Raid"))
        "bits" -> LiveAlert("bits", l.name, l.system ?: L.t("Bit"), l.text)
        else -> null
    }

    fun testAlert() {
        overlay?.pushAlert(LiveAlert("follow", Auth.displayName.ifEmpty { L.t("Spettatore") }, L.t("Alert di prova")), force = true)
    }

    // ---------------------------------------------------------------- diretta

    // Da chiamare dopo aver avviato LiveService (serve l'app in primo piano).
    fun goLive() {
        if (phase != Phase.PREVIEW) return
        phase = Phase.STARTING
        error = null
        userStopped = false
        bytesSent = 0L
        status = L.t("Chiedo la chiave della diretta a ${Auth.platformLabel}…")
        notifyChanged()
        Thread {
            val key = try {
                PlatformApi.ingestUrl()
            } catch (e: Exception) {
                null
            }
            val useVps = key != null && vpsReady(key)
            Diag.step("partenza: chiave ${if (key != null) "ok" else "mancante"}, VPS ${if (useVps) "sì" else "no"}")
            main.post {
                if (phase != Phase.STARTING) return@post
                if (key == null) {
                    fail(
                        if (!PlatformApi.hasTokens) L.t("Manca il permesso di ${Auth.platformLabel} per la diretta: esci e rientra con ${Auth.platformLabel} (toccando il tuo nome).")
                        else L.t("${Auth.platformLabel} non mi ha dato la chiave della diretta (${PlatformApi.lastError}). Controlla la connessione e riprova.")
                    )
                    return@post
                }
                url = key
                viaVps = useVps
                ytChat?.chatKnown()
                startEncoders()
            }
        }.start()
    }

    // Prova a far passare la diretta dalla VPS: le dice dove mandarla e controlla che sia pronta.
    private fun vpsReady(target: String): Boolean {
        if (!AppConfig.vpsLive) return false
        val token = Auth.accessToken() ?: return false
        return try {
            val irl = Http.request("GET", "${Config.FILES_URL}/v1/irl", mapOf("Authorization" to "Bearer $token"), null)
            if (!irl.ok || !org.json.JSONObject(irl.body).optBoolean("ready")) return false
            val body = org.json.JSONObject().put("url", target).toString()
            Http.request("POST", "${Config.FILES_URL}/v1/irl/out",
                mapOf("Authorization" to "Bearer $token", "Content-Type" to "application/json"), body).ok
        } catch (_: Exception) {
            false
        }
    }

    private fun startEncoders() {
        val cam = camera ?: return fail(L.t("Fotocamera non pronta."))
        status = L.t("Collegamento a ${Auth.platformLabel}…")
        notifyChanged()
        sps = null
        publishing = false
        val client = RtmpClient(checker)
        client.setReTries(60)
        client.setVideoResolution(outW, outH)
        client.setFps(fps)
        rtmp = client
        if (viaVps) startVps()

        val enc = VideoEncoder(
            outW, outH, fps, currentBitrate, hevc = false, repeatFrames = false,
            onConfig = { cfg -> onVideoConfig(cfg) },
            onFrame = { data, ptsUs, key -> onVideo(data, ptsUs, key) },
            keyFrameSec = 2f, constantBitrate = true,
        )
        try {
            enc.start()
        } catch (e: Exception) {
            return fail(L.t("Il codificatore video non parte: ${e.message}"))
        }
        video = enc
        cam.setEncoderSurface(enc.inputSurface, enc.width, enc.height)

        try {
            val rec = buildMic()
            val a = AacEncoder(rec.sampleRate, rec.channelCount, 160_000) { data, pts -> onAudio(data, pts) }
            a.start()
            aac = a
            client.setAudioInfo(rec.sampleRate, rec.channelCount == 2)
            vps?.setAudioInfo(rec.sampleRate, rec.channelCount == 2)
            val cap = AudioCapture(rec) { pcm, ptsNs, channels ->
                if (micMuted || paused) pcm.fill(0)
                meter(pcm)
                if (!paused) {
                    overlayAudio?.mixInto(pcm, channels)
                    chime.mix(pcm, channels)
                }
                a.feed(pcm, ptsNs / 1000)
            }
            cap.start()
            mic = cap
        } catch (e: Exception) {
            Log.w(TAG, "microfono: ${e.message}")
            client.setOnlyVideo(true)
            vps?.videoOnly()
        }
    }

    private fun startVps() {
        val link = SrtLink(app,
            onState = { connected, where -> main.post { onVpsState(connected, where) } },
            onKeyFrameNeeded = { video?.requestKeyFrame() },
            maxBitrate = targetBitrate,
            onBitrate = { b -> main.post { if (vps != null) { currentBitrate = b; kbps = b / 1000; video?.setBitrate(b) } } },
            path = "tel",
        )
        vps = link
        link.start()
        // se entro 15 secondi la VPS non risponde, si va dritti su Twitch come prima
        main.postDelayed(vpsFallback, 15_000)
    }

    private val vpsFallback = Runnable {
        if (vps == null || phase != Phase.STARTING) return@Runnable
        Log.w(TAG, "VPS non raggiungibile: diretta dritta a ${Auth.platformLabel}")
        Diag.step("VPS non raggiungibile in 15 s: diretta dritta")
        vps?.stop()
        vps = null
        viaVps = false
        val client = rtmp ?: return@Runnable
        sps?.let { client.connect(url) }
    }

    // In onda dalla VPS, e la VPS non risponde più da 45 secondi mentre il telefono ha internet (server fermo):
    // si va dritti sulla piattaforma, invece di restare per sempre su «mi ricollego»
    private val vpsGone = object : Runnable {
        override fun run() {
            if (vps == null || phase != Phase.RECONNECTING || userStopped) return
            val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
            val online = cm.getNetworkCapabilities(cm.activeNetwork)
                ?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
            if (!online) { main.postDelayed(this, 5_000); return } // è la rete del telefono: si aspetta
            Diag.step("VPS ferma da 45 s: diretta dritta")
            val old = vps
            vps = null
            vpsWhere = null
            viaVps = false
            Thread { old?.stop() }.start()
            status = L.t("Rete persa, mi ricollego a ${Auth.platformLabel}…")
            notifyChanged()
            val client = rtmp ?: return
            if (sps != null) client.connect(url)
        }
    }

    // true mentre «Prendi dal PC» fa il passaggio da sé (OBS lo chiude lui)
    private var handoffInCorso = false

    private fun takeOverFromObs() {
        if (phase != Phase.LIVE || vps == null) return
        ObsLink.request(null, 8_000) { _, st, err ->
            if (st == null) Diag.step("stato di OBS non arrivato: $err")
            if (st?.streaming != true || phase != Phase.LIVE || vps == null) return@request
            Diag.start("OBS in diretta mentre parte il telefono")
            status = L.t("OBS era in diretta: lo stacco, la diretta passa al telefono.")
            notifyChanged()
            ObsLink.command("handoff_to_phone") { ok, err ->
                status = if (ok) "" else (err ?: L.t("OBS non ha risposto: chiudi la diretta da OBS."))
                if (!ok) Diag.fail(err ?: "OBS non ha risposto")
                notifyChanged()
            }
        }
    }

    private fun onVpsState(connected: Boolean, where: String?) {
        if (vps == null) return
        if (connected) {
            main.removeCallbacks(vpsGone)
            if (phase == Phase.STARTING) Diag.step("collegato alla VPS ($where)")
            main.removeCallbacks(vpsFallback)
            vpsWhere = where
            if (phase == Phase.STARTING || phase == Phase.RECONNECTING) {
                if (liveSinceMs == 0L) liveSinceMs = System.currentTimeMillis()
                val first = phase == Phase.STARTING
                phase = Phase.LIVE
                if (first) {
                    announceLive(true)
                    Intercom.Listener.start(app)
                    // OBS in diretta sullo stesso canale tiene occupato Twitch (rifiuta il telefono):
                    // se nessuno sta già facendo il passaggio, il telefono chiede a OBS di staccarsi
                    if (handoffInCorso) handoffInCorso = false
                    else main.postDelayed({ takeOverFromObs() }, 1_500)
                }
                status = ""
                main.removeCallbacks(tick)
                main.postDelayed(tick, 2_000)
            }
            quality = Quality.GOOD
        } else if (phase == Phase.LIVE && !userStopped) {
            // il bonding si ricollega da solo (anche su un'altra rete); Twitch intanto aspetta sulla VPS
            phase = Phase.RECONNECTING
            status = L.t("Rete persa, mi ricollego…")
            quality = Quality.BAD
            main.removeCallbacks(vpsGone)
            main.postDelayed(vpsGone, 45_000)
        }
        notifyChanged()
    }

    // su quali reti sta andando (Wi-Fi, dati mobili o tutte e due), per il riquadro Rete
    var vpsWhere: String? = null
        private set

    // Suoni degli overlay (StreamElements...) presi direttamente dall'app e mescolati al microfono.
    fun setProjection(mp: android.media.projection.MediaProjection) {
        try {
            projection?.stop()
        } catch (_: Exception) {
        }
        projection = mp
        screenDisplay = null
        screenSurface?.let { attachScreen(it) }
        try {
            overlayAudio?.stop()
            overlayAudio = OverlayAudio(mp).also { it.start() }
        } catch (e: Exception) {
            Log.w(TAG, "suoni degli overlay: ${e.message}")
        }
    }

    // Intestazioni H.264 (SPS e PPS): appena arrivano ci si collega a Twitch.
    private fun onVideoConfig(cfg: ByteArray) {
        val nals = splitNals(cfg)
        val s = nals.firstOrNull { (it[startLen(it)].toInt() and 0x1F) == 7 } ?: return
        val p = nals.firstOrNull { (it[startLen(it)].toInt() and 0x1F) == 8 } ?: return
        vps?.setVideoConfig(cfg)
        val client = rtmp ?: return
        client.setVideoInfo(ByteBuffer.wrap(s), ByteBuffer.wrap(p), null)
        if (sps == null) {
            sps = ByteBuffer.wrap(s)
            // dalla VPS non serve il collegamento diretto (resta pronto se la VPS non risponde)
            main.post { if (rtmp === client && vps == null) client.connect(url) }
        }
    }

    private fun startLen(b: ByteArray) = if (b.size > 3 && b[2].toInt() == 1) 3 else 4

    private fun splitNals(data: ByteArray): List<ByteArray> {
        val starts = mutableListOf<Int>()
        var i = 0
        while (i + 3 < data.size) {
            if (data[i].toInt() == 0 && data[i + 1].toInt() == 0 &&
                (data[i + 2].toInt() == 1 || (data[i + 2].toInt() == 0 && data[i + 3].toInt() == 1))
            ) {
                starts += i
                i += 3
            } else i++
        }
        return starts.mapIndexed { n, s -> data.copyOfRange(s, if (n + 1 < starts.size) starts[n + 1] else data.size) }
            .filter { it.size > 4 }
    }

    private fun onVideo(data: ByteArray, ptsUs: Long, key: Boolean) {
        vps?.let {
            it.sendVideo(data, ptsUs, key)
            bytesSent += data.size
            return
        }
        val client = rtmp ?: return
        if (!publishing) return
        if (waitKey) {
            if (!key) return
            waitKey = false
            baseUs = ptsUs
        }
        val ts = ptsUs - baseUs
        if (ts < 0) return
        val info = MediaCodec.BufferInfo().apply {
            set(0, data.size, ts, if (key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
        }
        client.sendVideo(ByteBuffer.wrap(data), info)
        bytesSent += data.size
    }

    private fun onAudio(data: ByteArray, ptsUs: Long) {
        vps?.let {
            it.sendAudio(data, ptsUs)
            bytesSent += data.size
            return
        }
        val client = rtmp ?: return
        val base = baseUs
        if (!publishing || waitKey || base < 0) return
        val ts = ptsUs - base
        if (ts < 0) return
        val info = MediaCodec.BufferInfo().apply { set(0, data.size, ts, 0) }
        client.sendAudio(ByteBuffer.wrap(data), info)
        bytesSent += data.size
    }

    private val checker = object : ConnectChecker {
        override fun onConnectionStarted(url: String) {}

        override fun onConnectionSuccess() {
            waitKey = true
            baseUs = -1L
            publishing = true
            rtmp?.setReTries(60)
            video?.requestKeyFrame()
            main.post {
                if (liveSinceMs == 0L) liveSinceMs = System.currentTimeMillis()
                phase = Phase.LIVE
                announceLive(true)
                // interfono della propria regia: si ascolta in cuffia mentre si è in diretta
                Intercom.Listener.start(app)
                watchNetwork()
                status = ""
                notifyChanged()
                main.removeCallbacks(tick)
                main.postDelayed(tick, 2_000)
            }
        }

        override fun onConnectionFailed(reason: String) {
            publishing = false
            main.post {
                val client = rtmp ?: return@post
                if (userStopped) return@post
                if (client.shouldRetry(reason)) {
                    phase = Phase.RECONNECTING
                    status = L.t("Rete persa, mi ricollego a ${Auth.platformLabel}…")
                    notifyChanged()
                    client.reConnect(3_000)
                } else {
                    fail(L.t("Collegamento a ${Auth.platformLabel} perso: $reason"))
                }
            }
        }

        override fun onDisconnect() {
            publishing = false
        }

        override fun onAuthError() {
            main.post { fail(L.t("${Auth.platformLabel} ha rifiutato la chiave della diretta.")) }
        }

        override fun onAuthSuccess() {}

        override fun onNewBitrate(bitrate: Long) {
            kbps = (bitrate / 1000).toInt()
        }

        override fun onStreamingStats(report: StreamingStatsReport) {
            kbps = (report.bitrate / 1000).toInt()
        }
    }

    // ---------------------------------------------------------------- motore di rete
    // Ogni secondo: bitrate che segue la rete (scende subito se la coda d'invio si riempie, risale piano
    // dopo 6 secondi tranquilli), qualità della connessione per l'indicatore, temperatura e batteria.
    enum class Quality { GOOD, FAIR, BAD }
    var quality = Quality.GOOD
        private set
    var warning: String? = null // avviso da mostrare (caldo, batteria, cambio rete)
        private set
    private var ticks = 0
    private var calm = 0
    private var thermalCap = 1.0 // il caldo abbassa il tetto del bitrate
    private var netNote: String? = null
    private var netNoteUntil = 0L

    private fun applyBitrate(b: Int, why: String) {
        val nb = b.coerceIn(minBitrate, (targetBitrate * thermalCap).toInt().coerceAtLeast(minBitrate))
        if (nb == currentBitrate) return
        currentBitrate = nb
        video?.setBitrate(nb)
        Log.i(TAG, "$why: bitrate ${nb / 1000} kbps")
    }

    private fun adaptBitrate() {
        if (vps != null) {
            // dalla VPS il bitrate lo regola il collegamento SRT (dai pacchetti persi): qui solo l'indicatore
            val cap = (targetBitrate * thermalCap).toInt()
            quality = when {
                phase == Phase.RECONNECTING || currentBitrate < cap * 45 / 100 -> Quality.BAD
                currentBitrate < cap * 80 / 100 -> Quality.FAIR
                else -> Quality.GOOD
            }
            return
        }
        val client = rtmp ?: return
        val severe = try { client.hasCongestion(50f) } catch (_: Exception) { false }
        val mild = severe || try { client.hasCongestion(20f) } catch (_: Exception) { false }
        when {
            severe -> { calm = 0; applyBitrate(currentBitrate * 6 / 10, "rete intasata") }
            mild -> { calm = 0; applyBitrate(currentBitrate * 85 / 100, "rete lenta") }
            ++calm >= 6 -> { calm = 3; applyBitrate(currentBitrate * 108 / 100, "rete tranquilla") }
        }
        val cap = (targetBitrate * thermalCap).toInt()
        quality = when {
            phase == Phase.RECONNECTING || severe || currentBitrate < cap * 45 / 100 -> Quality.BAD
            mild || currentBitrate < cap * 80 / 100 -> Quality.FAIR
            else -> Quality.GOOD
        }
    }

    // Temperatura (Android 10+) e batteria: avvisi chiari, e col caldo forte si abbassa la qualità
    private fun checkDevice() {
        val pm = app.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        val t = pm.currentThermalStatus
        thermalCap = when {
            t >= android.os.PowerManager.THERMAL_STATUS_CRITICAL -> 0.5
            t >= android.os.PowerManager.THERMAL_STATUS_SEVERE -> 0.7
            else -> 1.0
        }
        if (currentBitrate > targetBitrate * thermalCap) applyBitrate(currentBitrate, "telefono caldo")
        val bat = app.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
        val level = bat?.let { it.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1) * 100 / maxOf(1, it.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100)) } ?: -1
        val plugged = (bat?.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        warning = when {
            cameraAway -> CAMERA_AWAY
            t >= android.os.PowerManager.THERMAL_STATUS_CRITICAL -> L.t("🔥 Telefono bollente: qualità al minimo. Toglilo dal sole e dalla cover, o rischia di spegnersi.")
            t >= android.os.PowerManager.THERMAL_STATUS_SEVERE -> L.t("🔥 Telefono molto caldo: ho abbassato la qualità per non farlo spegnere.")
            netNote != null && System.currentTimeMillis() < netNoteUntil -> netNote
            level in 0..10 && !plugged -> L.t("🔋 Batteria al $level%: collega il caricatore.")
            t >= android.os.PowerManager.THERMAL_STATUS_MODERATE -> L.t("🌡 Il telefono si sta scaldando.")
            level in 0..20 && !plugged -> L.t("🔋 Batteria al $level%.")
            else -> null
        }
    }

    // Cambio di rete (Wi-Fi ↔ 4G/5G): ci si ricollega subito sulla rete nuova, invece di aspettare che
    // il collegamento vecchio scada da solo (decine di secondi di diretta ferma).
    private var netCallback: android.net.ConnectivityManager.NetworkCallback? = null
    private var currentNet: android.net.Network? = null

    private fun watchNetwork() {
        if (netCallback != null) return
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        currentNet = cm.activeNetwork
        val cb = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) {
                main.post {
                    val old = currentNet
                    currentNet = network
                    if (old == null || old == network || phase != Phase.LIVE || vps != null) return@post
                    val caps = cm.getNetworkCapabilities(network)
                    val name = when {
                        caps?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) == true -> L.t("Wi-Fi")
                        caps?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) == true -> L.t("Dati mobili")
                        else -> L.t("Rete")
                    }
                    netNote = L.t("📶 Passata a $name: mi ricollego subito.")
                    netNoteUntil = System.currentTimeMillis() + 8_000
                    phase = Phase.RECONNECTING
                    status = L.t("Cambio rete: mi ricollego su $name…")
                    applyBitrate(currentBitrate * 7 / 10, "cambio rete")
                    notifyChanged()
                    try { rtmp?.reConnect(300) } catch (e: Exception) { Log.w(TAG, "ricollegamento: ${e.message}") }
                }
            }

            override fun onLost(network: android.net.Network) {
                main.post { if (network == currentNet) currentNet = null }
            }
        }
        try {
            cm.registerDefaultNetworkCallback(cb, main)
            netCallback = cb
        } catch (e: Exception) {
            Log.w(TAG, "controllo della rete: ${e.message}")
        }
    }

    private fun unwatchNetwork() {
        val cb = netCallback ?: return
        netCallback = null
        try { (app.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager).unregisterNetworkCallback(cb) } catch (_: Exception) {}
    }

    private val tick = object : Runnable {
        override fun run() {
            if (phase != Phase.LIVE && phase != Phase.RECONNECTING) return
            adaptBitrate()
            if (ticks % 5 == 0) checkDevice()
            if (ticks++ % 30 == 0) Thread {
                val v = try {
                    PlatformApi.viewers()
                } catch (_: Exception) {
                    null
                }
                main.post { viewers = v; notifyChanged() }
            }.start()
            notifyChanged()
            main.postDelayed(this, 1_000)
        }
    }

    // ---------------------------------------------------------------- passaggio telefono ↔ PC

    // La maschera (immagine scelta nelle impostazioni) a tutto schermo, ritagliata sulla diretta.
    fun showMask(ctx: android.content.Context, on: Boolean): Boolean {
        val ov = overlay ?: return false
        if (!on) {
            ov.setMask(null)
            return true
        }
        val f = java.io.File(ctx.filesDir, "handoff_mask.img")
        if (!f.isFile) return false
        val src = android.graphics.BitmapFactory.decodeFile(f.path) ?: return false
        val tw = if (landscape) 1280 else 720
        val th = if (landscape) 720 else 1280
        val out = android.graphics.Bitmap.createBitmap(tw, th, android.graphics.Bitmap.Config.ARGB_8888)
        val sc = maxOf(tw / src.width.toFloat(), th / src.height.toFloat())
        val dw = src.width * sc
        val dh = src.height * sc
        android.graphics.Canvas(out).drawBitmap(
            src, null,
            android.graphics.RectF((tw - dw) / 2f, (th - dh) / 2f, (tw + dw) / 2f, (th + dh) / 2f),
            android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
        )
        src.recycle()
        ov.setMask(out)
        return true
    }

    // Il telefono esce dalla diretta senza chiuderla (la continua il PC attraverso la VPS)
    private fun leaveLive() {
        if (phase != Phase.LIVE && phase != Phase.STARTING && phase != Phase.RECONNECTING) return
        userStopped = true
        endLive(final = false)
        phase = if (camera != null) Phase.PREVIEW else Phase.OFF
        notifyChanged()
    }

    // Dal telefono al PC: maschera, si chiude la diretta del telefono e OBS parte sulla sua maschera.
    fun handoffToPc(ctx: android.content.Context, done: (String?) -> Unit) {
        if (phase != Phase.LIVE) return done(L.t("Il telefono non è in diretta."))
        Diag.start("dal telefono al PC" + if (vps != null) " (VPS)" else "")
        if (vps != null) {
            // dalla VPS: OBS manda alla VPS, la VPS passa a OBS senza staccarsi da Twitch, poi il telefono esce
            status = L.t("Passo la diretta al PC…")
            notifyChanged()
            ObsLink.command("handoff_to_pc_vps") { ok, e ->
                if (!ok) {
                    status = ""
                    notifyChanged()
                    Diag.fail(e ?: "OBS non ha risposto")
                    return@command done((e ?: L.t("OBS non ha risposto.")) + L.t(" La diretta resta sul telefono."))
                }
                // OBS è partito: la VPS passa a lui al primo fotogramma intero (al massimo un paio di secondi)
                main.postDelayed({
                    leaveLive()
                    status = L.t("Diretta passata al PC.")
                    notifyChanged()
                    done(null)
                }, 5_000)
            }
            return
        }
        run {
            val masked = showMask(ctx, true)
            main.postDelayed({
                // OBS parte subito; il telefono si stacca «a strappo» (come una rete persa), senza dire
                // a Twitch che la diretta è finita: così Twitch aspetta il nuovo arrivato sulla stessa diretta.
                // Mentre il telefono trasmette, la sua rete è piena e il comando non passa: prima il telefono
                // si stacca «a strappo» (Twitch tiene aperta la diretta qualche istante), poi parte OBS.
                dropLive()
                status = L.t("Passo la diretta al PC…")
                notifyChanged()
                fun ask(left: Int): Unit = ObsLink.command("handoff_to_pc") { ok, e ->
                    if (!ok && left > 0) {
                        main.postDelayed({ ask(left - 1) }, 1500)
                        return@command
                    }
                    showMask(ctx, false)
                    status = if (ok) L.t("Diretta passata al PC.") else L.t("OBS non è partito: avvialo da OBS.")
                    notifyChanged()
                    done(if (ok) null else (e ?: L.t("OBS non ha risposto.")) + L.t(" Avvia la diretta da OBS."))
                }
                main.postDelayed({ ask(2) }, 500)
            }, if (masked) 2000 else 0)
        }
    }

    // Dal PC al telefono: OBS mette la maschera e si stacca, poi parte il telefono (con la sua maschera).
    // Se la diretta del telefono passa dalla VPS: il telefono parte, appena è in onda (e la VPS è passata a
    // lui) OBS si stacca. Se anche OBS era sulla VPS non c'è nessun buco.
    fun handoffFromPc(ctx: android.content.Context, startLive: () -> Unit, done: (String?) -> Unit) {
        if (AppConfig.vpsLive) {
            Diag.step("passaggio con la VPS")
            handoffInCorso = true
            startLive()
            val until = System.currentTimeMillis() + 25_000
            fun waitOnAir() {
                // senza VPS (non pronta, o non ha risposto in 15 s) Twitch non accetta il telefono finché OBS è
                // collegato: OBS si stacca subito e il telefono entra al tentativo dopo (come prima della VPS)
                if (phase == Phase.STARTING && vps == null && rtmp != null && !viaVps) {
                    handoffInCorso = false
                    Diag.step("telefono senza VPS: OBS si stacca prima")
                    return handoffFromPcOld(ctx, done)
                }
                if (phase == Phase.LIVE) {
                    Diag.step("telefono in onda (${if (vps != null) "VPS" else "diretto"})")
                    if (vps == null) return handoffFromPcOld(ctx, done) // la VPS non ha risposto: come prima
                    main.postDelayed({
                        ObsLink.command("handoff_to_phone") { ok, err ->
                            if (!ok) Diag.fail(err ?: "OBS non ha risposto")
                            done(if (ok) null else (err ?: L.t("OBS non ha risposto: chiudi la diretta da OBS.")))
                        }
                    }, 3_000)
                    return
                }
                if (System.currentTimeMillis() > until || phase == Phase.PREVIEW || phase == Phase.OFF) {
                    handoffInCorso = false
                    Diag.fail("telefono non in onda (fase $phase, ${if (vps != null) "VPS" else "senza VPS"}, $status)")
                    return done(L.t("Il telefono non è partito: la diretta resta su OBS."))
                }
                main.postDelayed({ waitOnAir() }, 500)
            }
            waitOnAir()
            return
        }
        handoffFromPcOldStart(ctx, startLive, done)
    }

    private fun handoffFromPcOld(ctx: android.content.Context, done: (String?) -> Unit) {
        ObsLink.command("handoff_to_phone") { ok, err ->
            done(if (ok) null else (err ?: L.t("OBS non ha risposto: chiudi la diretta da OBS.")))
        }
    }

    private fun handoffFromPcOldStart(ctx: android.content.Context, startLive: () -> Unit, done: (String?) -> Unit) {
        val masked = showMask(ctx, true)
        // Prima parte il telefono (con la maschera), poi OBS si stacca: niente buco in mezzo
        startLive()
        if (masked) main.postDelayed({ showMask(ctx, false) }, 7000)
        main.postDelayed({
            ObsLink.command("handoff_to_phone") { ok, err ->
                done(if (ok) null else (err ?: L.t("OBS non ha risposto: chiudi la diretta da OBS.")))
            }
        }, 3000)
    }

    // Chiude la connessione con Twitch di colpo, senza il saluto finale (come se cadesse la rete).
    fun dropLive() {
        try {
            val c = rtmp
            val sock = c?.javaClass?.getMethod("getJavaSocket")?.invoke(c) as? java.net.Socket
            sock?.close()
        } catch (_: Throwable) {
        }
        stopLive()
    }

    fun stopLive() {
        if (phase != Phase.LIVE && phase != Phase.STARTING && phase != Phase.RECONNECTING) return
        userStopped = true
        endLive()
        Thread {
            try {
                PlatformApi.endLive()
            } catch (_: Exception) {
            }
        }.start()
        phase = if (camera != null) Phase.PREVIEW else Phase.OFF
        status = L.t("Diretta terminata.")
        notifyChanged()
    }

    // Per il pannello admin: chi è in diretta dal telefono adesso (una richiesta all'inizio e una alla fine)
    private var announced = false
    private fun announceLive(on: Boolean) {
        if (on == announced) return
        announced = on
        Thread {
            try {
                val t = Auth.accessToken() ?: return@Thread
                Http.request(
                    "POST", "${Config.FILES_URL}/v1/live",
                    mapOf("Authorization" to "Bearer $t", "Content-Type" to "application/json"),
                    org.json.JSONObject().put("on", on).put("kind", "phone").toString()
                )
            } catch (_: Exception) {
            }
        }.start()
    }

    private fun endLive(final: Boolean = true) {
        handoffInCorso = false
        announceLive(false)
        main.removeCallbacks(tick)
        Intercom.Listener.stop()
        unwatchNetwork()
        warning = null
        quality = Quality.GOOD
        if (paused) setPaused(false)
        publishing = false
        micLevel = 0f
        val client = rtmp
        main.removeCallbacks(vpsFallback)
        main.removeCallbacks(vpsGone)
        // fine voluta: la VPS chiude subito verso Twitch; nel passaggio al PC invece la diretta continua da OBS
        vps?.let { l -> Thread { if (final) l.finish() else l.stop() }.start() }
        vps = null
        vpsWhere = null
        val v = video
        val a = aac
        val m = mic
        val fx = effects.toList()
        effects.clear()
        rtmp = null
        video = null
        aac = null
        mic = null
        camera?.setEncoderSurface(null, 0, 0)
        Thread {
            try {
                client?.disconnect()
            } catch (_: Exception) {
            }
            m?.stop()
            for (e in fx) try {
                e.release()
            } catch (_: Exception) {
            }
            a?.stop()
            // il disegno sul codificatore è già staccato (setEncoderSurface è in coda prima)
            Thread.sleep(150)
            v?.stop()
        }.start()
        liveSinceMs = 0L
        viewers = null
        kbps = 0
        currentBitrate = targetBitrate
        // con la cattura dello schermo in uso il servizio resta (Android chiude il permesso senza)
        if (projection == null) LiveService.stop(app)
    }

    val hasProjection get() = projection != null

    // Cattura dello schermo fermata da Android (tasto «Interrompi condivisione»): si lascia andare, senza toccare
    // la diretta né il servizio che la tiene viva
    fun projectionStopped(mp: android.media.projection.MediaProjection) = main.post {
        if (projection !== mp) return@post
        val oa = overlayAudio
        val vd = screenDisplay
        overlayAudio = null
        projection = null
        screenDisplay = null
        Thread { oa?.stop(); vd?.release() }.start()
        if (phase == Phase.PREVIEW || phase == Phase.OFF) LiveService.stop(app)
        notifyChanged()
    }

    private fun releaseProjection() {
        val oa = overlayAudio
        val pr = projection
        val vd = screenDisplay
        overlayAudio = null
        projection = null
        screenDisplay = null
        screenSurface = null
        Thread {
            oa?.stop()
            vd?.release()
            try {
                pr?.stop()
            } catch (_: Exception) {
            }
        }.start()
        if (::app.isInitialized) LiveService.stop(app)
    }

    // ---------------------------------------------------------------- cattura dello schermo

    private var screenDisplay: android.hardware.display.VirtualDisplay? = null
    private var screenSurface: Surface? = null

    // Grandezza della cattura: come l'uscita (orizzontale o verticale), il gioco si adatta dentro.
    fun screenSize(): Pair<Int, Int> = Pair(outW, outH)

    fun attachScreen(sf: Surface) {
        screenSurface = sf
        val mp = projection ?: return
        val vd = screenDisplay
        if (vd != null) {
            vd.surface = sf
            return
        }
        try {
            val dpi = app.resources.displayMetrics.densityDpi
            screenDisplay = mp.createVirtualDisplay(
                "pb-screen", outW, outH, dpi, android.hardware.display.DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                sf, null, null
            )
        } catch (e: Exception) {
            Log.w(TAG, "cattura dello schermo: ${e.message}")
            error = L.t("Cattura dello schermo non riuscita: ${e.message}")
            notifyChanged()
        }
    }

    fun detachScreen(sf: Surface) {
        if (screenSurface === sf) {
            screenSurface = null
            screenDisplay?.surface = null
        }
    }

    // Scena del telefono: fotocamera frontale, posteriore o nessuna
    fun applySceneCamera(sceneId: String, mode: String) {
        overlay?.setCameraScene(sceneId, mode != "none")
        val cam = camera ?: return
        val wantFront = mode == "front"
        if (mode != "none" && cam.front != wantFront) switchCamera()
        notifyChanged()
    }

    private fun fail(message: String) {
        Log.w(TAG, message)
        val wasLive = phase != Phase.PREVIEW && phase != Phase.OFF
        if (wasLive) {
            userStopped = true
            endLive()
        }
        error = message
        status = ""
        phase = if (camera != null) Phase.PREVIEW else Phase.OFF
        notifyChanged()
    }

    private fun shutdown() {
        if (phase == Phase.LIVE || phase == Phase.STARTING || phase == Phase.RECONNECTING) {
            userStopped = true
            endLive()
        }
        releaseProjection()
        orientationListener?.disable()
        orientationListener = null
        chat?.stop()
        chat = null
        kickChat?.stop()
        kickChat = null
        ytChat?.stop()
        ytChat = null
        events?.stop()
        events = null
        Cassa.stop()
        cameraAway = false
        val cam = camera
        val ov = overlay
        camera = null
        overlay = null
        Thread {
            cam?.close()
            ov?.release()
        }.start()
        phase = Phase.OFF
        notifyChanged()
    }

    // Spegnimento completo (dalla notifica o quando l'app viene chiusa).
    fun stopAll() {
        shutdown()
    }

    // done(null) = inviato (o comando eseguito), altrimenti il motivo dell'errore
    fun sendChat(text: String, done: (String?) -> Unit) {
        Thread {
            val err = try {
                PlatformApi.sendChat(text)
            } catch (e: Exception) {
                e.message ?: "errore"
            }
            main.post { done(err) }
        }.start()
    }

    // ---------------------------------------------------------------- microfono

    @SuppressLint("MissingPermission")
    private fun buildMic(): AudioRecord {
        val natural = app.getSharedPreferences("live", Context.MODE_PRIVATE).getBoolean("natural", true)
        val am = app.getSystemService(AudioManager::class.java)
        val source = if (!natural) MediaRecorder.AudioSource.CAMCORDER
        else if (am?.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true") MediaRecorder.AudioSource.UNPROCESSED
        else MediaRecorder.AudioSource.VOICE_RECOGNITION
        val rate = 48_000
        fun make(mask: Int): AudioRecord {
            val min = AudioRecord.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_16BIT)
            val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(mask).build()
            return AudioRecord.Builder().setAudioSource(source).setAudioFormat(format)
                .setBufferSizeInBytes(maxOf(min * 2, rate / 5 * 4)).build()
        }
        var rec = make(AudioFormat.CHANNEL_IN_STEREO)
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            rec = make(AudioFormat.CHANNEL_IN_MONO)
        }
        check(rec.state == AudioRecord.STATE_INITIALIZED) { L.t("microfono non pronto") }
        val id = rec.audioSessionId
        val on = !natural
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
        return rec
    }

    // ---------------------------------------------------------------- suono degli alert

    // Due note brevi mescolate al microfono (si sentono in diretta quando compare un alert).
    private val chime = object {
        private val samples: ShortArray = run {
            val rate = 48_000
            val notes = listOf(1046.5 to 0.0, 1568.0 to 0.14) // do e sol
            val len = (rate * 0.75).toInt()
            ShortArray(len) { i ->
                val t = i / rate.toDouble()
                var v = 0.0
                for ((f, start) in notes) {
                    val tt = t - start
                    if (tt < 0) continue
                    val env = (1 - exp(-tt * 400)) * exp(-tt * 6.0)
                    v += env * (sin(2 * PI * f * tt) + 0.3 * sin(4 * PI * f * tt))
                }
                (v * 0.22 * Short.MAX_VALUE).toInt().coerceIn(-32767, 32767).toShort()
            }
        }
        @Volatile private var pos = -1

        fun play() {
            pos = 0
        }

        fun mix(pcm: ByteArray, channels: Int) {
            var p = pos
            if (p < 0) return
            var i = 0
            while (i + 1 < pcm.size && p < samples.size) {
                val s = samples[p]
                for (c in 0 until channels) {
                    if (i + 1 >= pcm.size) break
                    val cur = ((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xFF)).toShort()
                    val mixed = (cur + s).coerceIn(-32768, 32767)
                    pcm[i] = mixed.toByte()
                    pcm[i + 1] = (mixed shr 8).toByte()
                    i += 2
                }
                p++
            }
            pos = if (p >= samples.size) -1 else p
        }
    }
}

// Audio riprodotto dall'app stessa (le pagine degli overlay): letto a parte e mescolato al microfono.
class OverlayAudio(projection: android.media.projection.MediaProjection) {
    private val record: AudioRecord
    private val ring = ShortArray(48_000 * 2) // un secondo, stereo
    private var write = 0
    private var available = 0
    private val lock = Any()
    @Volatile private var running = false
    private var thread: Thread? = null

    init {
        val config = android.media.AudioPlaybackCaptureConfiguration.Builder(projection)
            // audio dei giochi e delle app (come «Audio del desktop» in OBS), overlay compresi
            .addMatchingUsage(android.media.AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(android.media.AudioAttributes.USAGE_GAME)
            .addMatchingUsage(android.media.AudioAttributes.USAGE_UNKNOWN)
            .build()
        val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(48_000)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()
        @SuppressLint("MissingPermission")
        val r = AudioRecord.Builder().setAudioFormat(format).setAudioPlaybackCaptureConfig(config)
            .setBufferSizeInBytes(48_000 / 5 * 4).build()
        check(r.state == AudioRecord.STATE_INITIALIZED) { L.t("cattura dei suoni non pronta") }
        record = r
    }

    fun start() {
        record.startRecording()
        running = true
        thread = Thread({
            val buf = ShortArray(960)
            while (running) {
                val n = record.read(buf, 0, buf.size)
                if (n <= 0) {
                    Thread.sleep(5)
                    continue
                }
                synchronized(lock) {
                    for (i in 0 until n) {
                        ring[write] = buf[i]
                        write = (write + 1) % ring.size
                    }
                    available = minOf(ring.size, available + n)
                }
            }
        }, "pb-overlay-audio").apply { start() }
    }

    // pcm: microfono 16 bit (mono o stereo), modificato sul posto.
    fun mixInto(pcm: ByteArray, channels: Int) {
        synchronized(lock) {
            if (available < 2) return
            var read = (write - available + ring.size) % ring.size
            var i = 0
            while (i + 1 < pcm.size && available >= 2) {
                val l = ring[read].toInt()
                val r = ring[(read + 1) % ring.size].toInt()
                read = (read + 2) % ring.size
                available -= 2
                if (channels == 1) {
                    i = add(pcm, i, (l + r) / 2)
                } else {
                    i = add(pcm, i, l)
                    if (i + 1 < pcm.size) i = add(pcm, i, r)
                }
            }
            // se il microfono resta indietro non si accumula ritardo
            if (available > 48_000 / 5 * 2) available = 48_000 / 10 * 2
        }
    }

    private fun add(pcm: ByteArray, i: Int, v: Int): Int {
        val cur = ((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xFF)).toShort().toInt()
        val m = (cur + v).coerceIn(-32768, 32767)
        pcm[i] = m.toByte()
        pcm[i + 1] = (m shr 8).toByte()
        return i + 2
    }

    fun stop() {
        running = false
        try {
            record.stop()
        } catch (_: Exception) {
        }
        try {
            thread?.join(1000)
        } catch (_: Exception) {
        }
        record.release()
    }
}
