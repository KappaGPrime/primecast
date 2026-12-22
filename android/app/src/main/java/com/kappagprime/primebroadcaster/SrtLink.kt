package com.kappagprime.primebroadcaster

import android.content.Context
import android.util.Log
import io.github.thibaultbee.srtdroid.core.enums.SockOpt
import io.github.thibaultbee.srtdroid.core.enums.Transtype
import io.github.thibaultbee.srtdroid.core.models.SrtSocket
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit

// Invio al PC in SRT (rete «IRL»): video H.264 + audio AAC in MPEG-TS, cifrati con la parola d'ordine.
// SRT rimanda i pacchetti persi e regge le reti che cambiano: è il collegamento per quando si è in giro.
// SRT è libsrt (la libreria ufficiale di Haivision, la stessa delle app IRL e di OBS): prima era quello di
// RootEncoder, che non ripeteva la stretta di mano quando un pacchetto andava perso (sul 5G il collegamento
// ci metteva 10 secondi e più) e rimandava i pacchetti persi solo in parte.
//
// Dove mandare: il PC (plugin, fonte «Telefono») si mette in ascolto e scrive nel cloud dove trovarlo
// (riga in «phones» con mode "obs-srt:<id del telefono>"). Il telefono legge quella riga e si collega.
// Il collegamento parte sempre dal telefono: il router di casa non si tocca.
//
// Con la VPS IRL pronta (cloud: /v1/irl) si va invece sulla VPS, con il bonding (Wi-Fi + dati mobili
// insieme, SrtlaBond): da lì la prende il plugin. È la strada per quando si è in giro.
class SrtLink(
    private val context: Context,
    private val onState: (connected: Boolean, where: String?) -> Unit,
    private val onKeyFrameNeeded: () -> Unit,
    private val onVia: (vps: Boolean) -> Unit = {},
    // bitrate che segue la rete (solo sulla VPS): massimo scelto nelle impostazioni
    private val maxBitrate: Int = 8_000_000,
    private val onBitrate: (Int) -> Unit = {},
    // "irl": al PC (OBS legge dalla VPS o direttamente); "tel": diretta che la VPS manda a Twitch
    private val path: String = "irl",
) {
    companion object {
        private const val TAG = "PB-Srt"
        private const val LATENCY_MS = 200 // margine per rimandare i pacchetti persi
        private const val MIN_BITRATE = 300_000
        private const val QUEUE_MAX = 1500 // pezzi da 1316 byte: circa 2 MB
    }

    private val deviceId = Presence.deviceId(context)
    @Volatile private var running = false
    @Volatile private var connecting = false
    @Volatile private var publishing = false
    @Volatile private var waitKey = true
    @Volatile private var baseUs = -1L
    @Volatile private var haveVideoInfo = false
    private var finder: Thread? = null
    private val lock = Object()
    private var where: String? = null
    private var bond: SrtlaBond? = null
    private var irl: JSONObject? = null
    private var irlAt = 0L
    @Volatile var viaVps = false
        private set
    private var lastLinks = ""
    @Volatile var bitrate = 0
        private set
    private var calm = 0
    private var abr: Thread? = null

    // MPEG-TS a pezzi da 1316 byte -> coda -> SRT (un thread che manda, così il codificatore non aspetta)
    private val muxLock = Any()
    private val mux = TsMuxer { chunk, _ -> queue.offer(chunk) }
    private val queue = LinkedBlockingDeque<ByteArray>()
    @Volatile private var socket: SrtSocket? = null
    private var sender: Thread? = null

    private fun onConnected(s: SrtSocket) {
        Log.i(TAG, "collegato in SRT a $where")
        synchronized(muxLock) {
            mux.reset()
            queue.clear()
            waitKey = true
            baseUs = -1L
        }
        socket = s
        publishing = true
        connecting = false
        sender = Thread({ sendLoop(s) }, "pb-srt-send").apply { start() }
        onKeyFrameNeeded()
        onState(true, where)
        if (viaVps) startAbr()
    }

    private fun sendLoop(s: SrtSocket) {
        while (running && publishing && socket === s) {
            val chunk = try { queue.poll(200, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { break } ?: continue
            try {
                s.send(chunk)
            } catch (e: Exception) {
                Log.w(TAG, "SRT: ${e.message}")
                lost()
                break
            }
        }
    }

    private fun lost() {
        val was = publishing
        publishing = false
        connecting = false
        if (was) onState(false, null)
        // si chiude del tutto; il thread che cerca il PC si ricollega da solo (anche a un'altra rete)
        closeSocket()
        synchronized(lock) { lock.notifyAll() }
    }

    private fun closeSocket() {
        val s = socket
        socket = null
        try {
            s?.close()
        } catch (_: Exception) {
        }
        queue.clear()
    }

    fun setAudioInfo(sampleRate: Int, stereo: Boolean) {
        synchronized(muxLock) { mux.setAudio(true, sampleRate, stereo) }
    }

    // Senza audio (es. permesso del microfono negato): da chiamare prima di start().
    fun videoOnly() {
        synchronized(muxLock) { mux.setAudio(false) }
    }

    fun start() {
        running = true
        finder = Thread({ findLoop() }, "pb-srt-find").apply { start() }
    }

    // Fine della diretta voluta (non una rete persa): la VPS chiude subito verso Twitch invece di aspettare.
    // Bloccante per al massimo un secondo: da chiamare fuori dal thread dell'interfaccia.
    fun finish() {
        if (publishing) {
            synchronized(muxLock) { mux.endMarker() }
            val until = System.currentTimeMillis() + 1000
            while (queue.isNotEmpty() && System.currentTimeMillis() < until) Thread.sleep(20)
            Thread.sleep(150)
        }
        stop()
    }

    fun stop() {
        running = false
        publishing = false
        bond?.stop()
        bond = null
        synchronized(lock) { lock.notifyAll() }
        closeSocket()
    }

    @Volatile private var spsPps: Pair<ByteArray, ByteArray>? = null

    private fun giveVideoInfo() {
        val (s, p) = spsPps ?: return
        synchronized(muxLock) { mux.setVideoConfig(s, p) }
    }

    // Intestazioni H.264 (SPS e PPS), da chiamare a ogni nuovo codificatore (cambia la misura).
    fun setVideoConfig(cfg: ByteArray) {
        val nals = splitNals(cfg)
        val s = nals.firstOrNull { (it[startLen(it)].toInt() and 0x1F) == 7 } ?: return
        val p = nals.firstOrNull { (it[startLen(it)].toInt() and 0x1F) == 8 } ?: return
        // senza il prefisso 00 00 00 01: lo rimette il muxer
        spsPps = s.copyOfRange(startLen(s), s.size) to p.copyOfRange(startLen(p), p.size)
        giveVideoInfo()
        haveVideoInfo = true
        synchronized(lock) { lock.notifyAll() }
    }

    fun sendVideo(data: ByteArray, ptsUs: Long, key: Boolean) {
        if (!publishing) return
        synchronized(muxLock) {
            // la rete non tiene il passo (più di ~2 s di roba in coda): si butta il vecchio e si riparte da
            // un fotogramma intero, invece di accumulare ritardo
            if (queue.size > QUEUE_MAX && !waitKey) {
                queue.clear()
                waitKey = true
                onKeyFrameNeeded()
                Log.w(TAG, "rete troppo lenta: coda svuotata")
            }
            if (waitKey) {
                if (!key) return
                waitKey = false
                if (baseUs < 0) baseUs = ptsUs
            }
            val ts = ptsUs - baseUs
            if (ts < 0) return
            mux.video(data, ts, key)
        }
    }

    fun sendAudio(data: ByteArray, ptsUs: Long) {
        synchronized(muxLock) {
            val base = baseUs
            if (!publishing || waitKey || base < 0) return
            val ts = ptsUs - base
            if (ts < 0) return
            mux.audio(data, ts)
        }
    }

    // ------------------------------------------------------------------ ricerca del PC

    private class Target(
        val host: String, val port: Int, val streamId: String, val pass: String, val latency: Int,
        val label: String, val vps: Boolean = false,
    )

    // libsrt: la stretta di mano si ripete da sola ogni 250 ms se un pacchetto si perde
    private fun connectSrt(t: Target): SrtSocket? {
        val s = SrtSocket()
        return try {
            s.setSockFlag(SockOpt.TRANSTYPE, Transtype.LIVE)
            s.setSockFlag(SockOpt.PAYLOADSIZE, 1316)
            s.setSockFlag(SockOpt.LATENCY, t.latency)
            s.setSockFlag(SockOpt.STREAMID, t.streamId)
            s.setSockFlag(SockOpt.PASSPHRASE, t.pass)
            s.setSockFlag(SockOpt.PBKEYLEN, 16)
            s.setSockFlag(SockOpt.CONNTIMEO, 8000)
            s.setSockFlag(SockOpt.PEERIDLETIMEO, 5000)
            // invio a ritmo costante (stima del flusso + margine per rimandare i persi): niente raffiche
            // a ogni fotogramma chiave che riempivano la rete del telefono
            s.setSockFlag(SockOpt.MAXBW, 0L)
            s.setSockFlag(SockOpt.INPUTBW, 0L)
            s.setSockFlag(SockOpt.OHEADBW, 50)
            s.connect(t.host, t.port)
            s
        } catch (e: Exception) {
            Log.w(TAG, "SRT non collegato a ${t.label}: ${e.message}")
            try { s.close() } catch (_: Exception) {}
            null
        }
    }

    private fun findLoop() {
        while (running) {
            if (!publishing && !connecting && haveVideoInfo) {
                val t = try {
                    findTarget()
                } catch (e: Exception) {
                    Log.w(TAG, "ricerca del PC: ${e.message}")
                    null
                }
                if (t != null) {
                    where = t.label
                    if (t.vps != viaVps || t.vps) {
                        viaVps = t.vps
                        onVia(t.vps)
                    }
                    connecting = true
                    Log.i(TAG, "mi collego a ${t.label}")
                    val s = connectSrt(t)
                    if (s != null && running) {
                        onConnected(s)
                    } else {
                        try { s?.close() } catch (_: Exception) {}
                        connecting = false
                        // si riprova tra poco (il cloud può dare un indirizzo nuovo)
                        try { Thread.sleep(1_000) } catch (_: InterruptedException) {}
                    }
                    continue
                }
            }
            // sulla VPS: la scritta dice su quali reti sta andando (cambiano mentre si gira)
            val b = bond
            if (publishing && viaVps && b != null) {
                val links = b.linksText() + speedText()
                if (links != lastLinks) {
                    lastLinks = links
                    onState(true, if (links.isEmpty()) "VPS IRL" else L.t("VPS IRL · ") + links.removePrefix(" · "))
                }
            }
            waitMs(2_000)
        }
    }


    // ------------------------------------------------------------------ bitrate che segue la rete
    // Sulla VPS (5G, reti in giro) la banda in invio cambia di continuo: se la VPS segnala pacchetti
    // persi il video scende subito, quando la rete è tranquilla risale piano fino al massimo scelto.
    // Senza questo, con poca banda passava solo l'audio (il video arrivava sempre a pezzi).
    private fun startAbr() {
        if (abr?.isAlive == true) return
        bitrate = (maxBitrate / 2).coerceAtMost(3_000_000).coerceAtLeast(MIN_BITRATE) // si parte prudenti e si sale
        onBitrate(bitrate)
        calm = 0
        abr = Thread({
            while (running && publishing && viaVps) {
                try { Thread.sleep(1000) } catch (_: InterruptedException) { break }
                val s = socket ?: continue
                // dati di libsrt dell'ultimo secondo: pacchetti mandati e persi, e quanto aspetta in uscita
                val st = try { s.bstats(true) } catch (_: Exception) { continue }
                val sent = st.pktSent.toInt()
                if (sent <= 0) continue
                val loss = st.pktSndLoss.toDouble() / sent
                val waiting = st.msSndBuf
                val nb = when {
                    loss > 0.10 || waiting > 600 -> { calm = 0; bitrate * 6 / 10 }
                    loss > 0.03 || waiting > 300 -> { calm = 0; bitrate * 8 / 10 }
                    loss < 0.01 && waiting < 150 && ++calm >= 4 -> { calm = 2; bitrate * 110 / 100 }
                    else -> bitrate
                }.coerceIn(MIN_BITRATE, maxBitrate)
                if (nb != bitrate) {
                    bitrate = nb
                    onBitrate(nb)
                    Log.i(TAG, "rete: persi ${(loss * 100).toInt()}%, in uscita $waiting ms, rtt ${st.msRTT.toInt()} ms, video a ${nb / 1000} kb/s")
                    lastLinks = "" // la scritta si aggiorna con la velocità nuova
                }
            }
        }, "pb-srt-abr").apply { isDaemon = true; start() }
    }

    private fun speedText(): String = if (bitrate > 0) " · " + "%.1f".format(bitrate / 1_000_000.0).replace('.', ',') + " Mb/s" else ""

    // VPS IRL dell'account (chiave e indirizzo dal cloud; si richiede ogni 5 minuti)
    private fun vpsTarget(token: String): Target? {
        val now = System.currentTimeMillis()
        if (irl == null || now - irlAt > 300_000) {
            val res = Http.request("GET", "${Config.FILES_URL}/v1/irl", mapOf("Authorization" to "Bearer $token"), null)
            if (res.ok) {
                irl = JSONObject(res.body)
                // «non pronta» non si tiene a mente 5 minuti: si richiede tra poco
                irlAt = if (irl?.optBoolean("ready") == true) now else now - 290_000
            }
        }
        val o = irl ?: return null
        if (!o.optBoolean("ready")) return null
        val host = o.optString("host")
        val key = o.optString("key")
        val pass = o.optString("pass")
        if (host.isEmpty() || key.isEmpty() || pass.length !in 10..79) return null
        if (!running) return null // fermato mentre si chiedeva l'indirizzo: niente collegamenti orfani
        val b = bond ?: SrtlaBond(context, host, o.optInt("srtla_port", 9000)).also {
            it.start()
            bond = it
        }
        if (!running) {
            b.stop()
            bond = null
            return null
        }
        // si aspetta che il bonding sia registrato sulla VPS (pochi decimi di secondo): prima il primo
        // tentativo SRT andava quasi sempre perso e la diretta partiva con 10-15 secondi di ritardo
        val until = System.currentTimeMillis() + 6_000
        while (!b.registered && running && System.currentTimeMillis() < until) {
            try { Thread.sleep(100) } catch (_: InterruptedException) { break }
        }
        return Target("127.0.0.1", b.localPort, "publish:$path/$key", pass,
            // verso Twitch qualche secondo in più non si nota (Twitch ne aggiunge già) e dà a SRT il tempo di
            // rimandare i pezzi persi sul 5G: niente fotogrammi rotti che fanno andare in errore chi guarda
            if (path == "tel") o.optInt("out_latency", 2500) else o.optInt("latency", 800), "VPS IRL", vps = true)
    }

    private fun waitMs(ms: Long) {
        synchronized(lock) {
            if (running) lock.wait(ms)
        }
    }

    // Il PC in ascolto per questo telefono (o per qualsiasi telefono), sulla stessa rete se possibile.
    private fun findTarget(): Target? {
        val token = Auth.accessToken() ?: return null
        vpsTarget(token)?.let { return it }
        if (path != "irl") return null // la diretta verso Twitch passa solo dalla VPS
        val res = Http.request("POST", "${Config.SUPABASE_URL}/rest/v1/rpc/my_phones", Http.supabaseHeaders(token), "{}")
        if (!res.ok) return null
        val arr = JSONArray(res.body)
        val mine = Presence.localAddresses()
        var best: Target? = null
        var bestScore = -1
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val mode = o.optString("mode")
            if (!mode.startsWith("obs-srt")) continue
            val forPhone = mode.substringAfter(':', "")
            if (forPhone.isNotEmpty() && forPhone != deviceId) continue
            if (!o.optBoolean("streaming") || o.optDouble("age_seconds", 1e9) > 30) continue
            val pass = o.optString("passphrase")
            val port = o.optInt("port")
            val ips = o.optJSONArray("ips") ?: continue
            if (port <= 0 || pass.length !in 10..79) continue
            for (k in 0 until ips.length()) {
                val ip = ips.optString(k)
                if (ip.isEmpty()) continue
                // stessa rete del telefono: prima scelta; poi gli altri indirizzi del PC
                val score = (if (sameSubnet(ip, mine)) 10 else 0) + (if (forPhone.isNotEmpty()) 2 else 0)
                if (score > bestScore) {
                    bestScore = score
                    best = Target(ip, port, deviceId, pass, LATENCY_MS, o.optString("name", "PC"))
                }
            }
        }
        return best
    }

    private fun sameSubnet(ip: String, mine: List<String>): Boolean {
        // reti di casa: confronto dei primi tre numeri (/24), basta per scegliere l'indirizzo giusto
        val a = ip.substringBeforeLast('.', "")
        return a.isNotEmpty() && mine.any { it.substringBeforeLast('.', "") == a }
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
}
