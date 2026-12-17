package com.kappagprime.primebroadcaster

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

// Interfono: voce del regista allo streamer (PCM 16 kHz mono, pezzi da 100 ms) dentro la stanza della regia.
// Si ascolta SOLO in cuffia o con gli auricolari: con l'altoparlante il microfono della diretta la prenderebbe.
// La voce è segnata come «non catturabile», così la cattura dell'audio interno (nostra o di altre app) non la prende;
// con il Bluetooth si riproduce come musica, non come chiamata (altrimenti Android sposterebbe il microfono sugli auricolari).
object Intercom {
    private const val TAG = "PB-Interfono"
    const val RATE = 16_000
    const val CHUNK = 1_600 // 100 ms

    // --- ascolto ---------------------------------------------------------------------------------------
    private var track: AudioTrack? = null
    @Volatile var lastFrom = ""
        private set
    @Volatile var lastAt = 0L
        private set

    fun headphones(ctx: Context): Boolean {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val ok = setOf(
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_USB_HEADSET
        ) + (if (Build.VERSION.SDK_INT >= 31) setOf(AudioDeviceInfo.TYPE_BLE_HEADSET) else emptySet())
        return am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in ok }
    }

    @Synchronized
    private fun ensureTrack(): AudioTrack {
        track?.let { return it }
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE)
            .build()
        val fmt = AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
        val min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val t = AudioTrack.Builder().setAudioAttributes(attrs).setAudioFormat(fmt)
            .setBufferSizeInBytes(maxOf(min, CHUNK * 2 * 4)).setTransferMode(AudioTrack.MODE_STREAM).build()
        t.play()
        track = t
        return t
    }

    // Un pezzo di voce arrivato dalla stanza: si suona solo se ci sono le cuffie
    fun play(ctx: Context, m: JSONObject) {
        lastFrom = m.optString("from")
        lastAt = System.currentTimeMillis()
        val pcm = m.optString("pcm")
        if (pcm.isEmpty() || !headphones(ctx)) return
        try {
            val bytes = Base64.decode(pcm, Base64.DEFAULT)
            ensureTrack().write(bytes, 0, bytes.size, AudioTrack.WRITE_NON_BLOCKING)
        } catch (e: Exception) {
            Log.w(TAG, "riproduzione: ${e.message}")
        }
    }

    @Synchronized
    fun releasePlayer() {
        track?.let { try { it.stop(); it.release() } catch (_: Exception) {} }
        track = null
    }

    // --- parlare (tasto tenuto premuto) -------------------------------------------------------------------
    @Volatile private var talking = false
    private var seq = 0

    fun canRecord(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun startTalking(ctx: Context, send: (String) -> Unit, target: () -> String): Boolean {
        if (talking || !canRecord(ctx)) return false
        talking = true
        thread(name = "pb-interfono") {
            var rec: AudioRecord? = null
            try {
                val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                // VOICE_COMMUNICATION: cancellazione dell'eco e del rumore del telefono
                rec = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, maxOf(min, CHUNK * 4))
                rec.startRecording()
                val buf = ByteArray(CHUNK * 2)
                while (talking) {
                    var got = 0
                    while (got < buf.size && talking) {
                        val n = rec.read(buf, got, buf.size - got)
                        if (n <= 0) break
                        got += n
                    }
                    if (got <= 0) break
                    val b64 = Base64.encodeToString(buf, 0, got, Base64.NO_WRAP)
                    send(JSONObject().put("t", "ic").put("to", target()).put("seq", ++seq).put("pcm", b64).toString())
                }
            } catch (e: Exception) {
                Log.w(TAG, "microfono: ${e.message}")
            } finally {
                try { rec?.stop(); rec?.release() } catch (_: Exception) {}
                send(JSONObject().put("t", "ic").put("to", target()).put("seq", ++seq).put("pcm", "").put("end", true).toString())
                talking = false
            }
        }
        return true
    }

    fun stopTalking() { talking = false }
    val isTalking get() = talking

    // --- telefono in Diretta: ascolta l'interfono della propria regia ---------------------------------------
    // Collegamento leggero alla stanza (ruolo «ic»: non fa partire lo stato di OBS né l'anteprima).
    object Listener {
        private val main = Handler(Looper.getMainLooper())
        private val client = OkHttpClient.Builder().pingInterval(25, TimeUnit.SECONDS).build()
        private var socket: WebSocket? = null
        private var ctx: Context? = null
        private var on = false
        private var backoff = 2_000L
        var onVoice: (() -> Unit)? = null

        private val devCallback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>?) = announce()
            override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>?) = announce()
        }

        fun start(context: Context) {
            if (on || Demo.on || Auth.userId.isEmpty()) return
            on = true
            ctx = context.applicationContext
            (ctx!!.getSystemService(Context.AUDIO_SERVICE) as AudioManager).registerAudioDeviceCallback(devCallback, main)
            connect()
        }

        fun stop() {
            if (!on) return
            on = false
            try { (ctx?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager)?.unregisterAudioDeviceCallback(devCallback) } catch (_: Exception) {}
            socket?.close(1000, "fine diretta")
            socket = null
            releasePlayer()
        }

        private fun announce() {
            val c = ctx ?: return
            val hp = headphones(c)
            socket?.send(JSONObject().put("t", "ic_ready").put("canHear", hp)
                .put("why", if (hp) "" else L.t("senza cuffie")).toString())
        }

        private fun connect() {
            if (!on) return
            thread(name = "pb-interfono-rete") {
                val token = Auth.accessToken()
                main.post {
                    if (!on) return@post
                    if (token == null) { main.postDelayed({ connect() }, 10_000); return@post }
                    val dev = Build.MODEL + " · Diretta"
                    val req = Request.Builder()
                        .url("${Config.REGIA_URL}?role=ic&kind=diretta&dev=${java.net.URLEncoder.encode(dev, "UTF-8")}&owner=${Auth.userId}")
                        .header("Authorization", "Bearer $token").build()
                    socket = client.newWebSocket(req, object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: okhttp3.Response) {
                            backoff = 2_000
                            main.post { announce() }
                        }

                        override fun onMessage(webSocket: WebSocket, text: String) {
                            val m = try { JSONObject(text) } catch (_: Exception) { return }
                            if (m.optString("t") == "ic") {
                                ctx?.let { play(it, m) }
                                main.post { onVoice?.invoke() }
                            }
                        }

                        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = retry()
                        override fun onFailure(webSocket: WebSocket, t: Throwable, response: okhttp3.Response?) = retry()
                    })
                }
            }
        }

        private fun retry() {
            main.post {
                if (!on) return@post
                socket = null
                main.postDelayed({ connect() }, backoff)
                backoff = minOf(backoff * 2, 30_000)
            }
        }
    }
}
