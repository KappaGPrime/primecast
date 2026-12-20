package com.kappagprime.primebroadcaster

import android.content.Context
import android.media.MediaCodec
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.pedro.common.ConnectChecker
import com.pedro.srt.srt.SrtClient
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.ByteBuffer

// Invio al PC in SRT (rete «IRL»): video H.264 + audio AAC in MPEG-TS, cifrati con la parola d'ordine.
// SRT rimanda i pacchetti persi e regge le reti che cambiano: è il collegamento per quando si è in giro.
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
) {
    companion object {
        private const val TAG = "PB-Srt"
        private const val LATENCY_MS = 200 // margine per rimandare i pacchetti persi
        private const val MIN_BITRATE = 300_000
    }

    private val main = Handler(Looper.getMainLooper())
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

    private val client = SrtClient(object : ConnectChecker {
        override fun onConnectionStarted(url: String) {}

        override fun onConnectionSuccess() {
            Log.i(TAG, "collegato in SRT a $where")
            giveVideoInfo()
            waitKey = true
            baseUs = -1L
            publishing = true
            connecting = false
            onKeyFrameNeeded()
            onState(true, where)
            if (viaVps) startAbr()
        }

        override fun onConnectionFailed(reason: String) {
            Log.w(TAG, "SRT: $reason")
            lost()
        }

        override fun onDisconnect() {
            if (publishing) lost()
        }

        override fun onAuthError() {}
        override fun onAuthSuccess() {}
    })

    private fun lost() {
        val was = publishing
        publishing = false
        connecting = false
        if (was) onState(false, null)
        // si chiude del tutto; il thread che cerca il PC si ricollega da solo (anche a un'altra rete)
        try {
            client.disconnect()
        } catch (_: Exception) {
        }
        synchronized(lock) { lock.notifyAll() }
    }

    fun setAudioInfo(sampleRate: Int, stereo: Boolean) {
        client.setAudioInfo(sampleRate, stereo)
    }

    // Senza audio (es. permesso del microfono negato): da chiamare prima di start().
    fun videoOnly() {
        client.setOnlyVideo(true)
    }

    fun start() {
        running = true
        finder = Thread({ findLoop() }, "pb-srt-find").apply { start() }
    }

    fun stop() {
        running = false
        publishing = false
        bond?.stop()
        bond = null
        synchronized(lock) { lock.notifyAll() }
        try {
            client.disconnect()
        } catch (_: Exception) {
        }
    }

    // Le intestazioni vanno ridate al client a OGNI collegamento: quando si scollega (anche solo per
    // un tentativo andato male) il client le cancella, e da lì mandava solo l'audio: il video veniva
    // scartato tutto («waiting for a valid video info»). Era il motivo del video che non arrivava.
    @Volatile private var spsPps: Pair<ByteArray, ByteArray>? = null

    private fun giveVideoInfo() {
        val (s, p) = spsPps ?: return
        try {
            client.setVideoInfo(ByteBuffer.wrap(s), ByteBuffer.wrap(p), null)
        } catch (e: Exception) {
            Log.w(TAG, "intestazioni video: ${e.message}")
        }
    }

    // Intestazioni H.264 (SPS e PPS), da chiamare a ogni nuovo codificatore (cambia la misura).
    fun setVideoConfig(cfg: ByteArray) {
        val nals = splitNals(cfg)
        val s = nals.firstOrNull { (it[startLen(it)].toInt() and 0x1F) == 7 } ?: return
        val p = nals.firstOrNull { (it[startLen(it)].toInt() and 0x1F) == 8 } ?: return
        // senza il prefisso 00 00 00 01: il client lo rimette da solo (prima finiva doppio)
        spsPps = s.copyOfRange(startLen(s), s.size) to p.copyOfRange(startLen(p), p.size)
        giveVideoInfo()
        haveVideoInfo = true
        synchronized(lock) { lock.notifyAll() }
    }

    fun sendVideo(data: ByteArray, ptsUs: Long, key: Boolean) {
        if (!publishing) return
        if (waitKey) {
            if (!key) return
            waitKey = false
            baseUs = ptsUs
        }
        val ts = ptsUs - baseUs
        if (ts < 0) return
        val info = MediaCodec.BufferInfo().apply { set(0, data.size, ts, if (key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0) }
        client.sendVideo(ByteBuffer.wrap(data), info)
    }

    fun sendAudio(data: ByteArray, ptsUs: Long) {
        val base = baseUs
        if (!publishing || waitKey || base < 0) return
        val ts = ptsUs - base
        if (ts < 0) return
        val info = MediaCodec.BufferInfo().apply { set(0, data.size, ts, 0) }
        client.sendAudio(ByteBuffer.wrap(data), info)
    }

    // ------------------------------------------------------------------ ricerca del PC

    private class Target(val url: String, val label: String, val vps: Boolean = false)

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
                    main.post {
                        // isRetry: il client riparte anche dopo un tentativo andato male
                        if (running) {
                            giveVideoInfo()
                            client.connect(t.url, true)
                        } else connecting = false
                    }
                    // se il collegamento non riesce entro poco, si riprova
                    // (sulla VPS il collegamento può metterci una decina di secondi: con 8 s si
                    //  interrompeva sempre prima che riuscisse, e la diretta non partiva mai)
                    waitMs(if (t.vps) 20_000 else 12_000)
                    if (!publishing) {
                        connecting = false
                        try {
                            client.disconnect()
                        } catch (_: Exception) {
                        }
                        // un attimo perché il client si chiuda del tutto prima del prossimo tentativo
                        try {
                            Thread.sleep(2_000)
                        } catch (_: InterruptedException) {
                        }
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
                val b = bond ?: continue
                val (sent, lost) = b.takeStats()
                if (sent <= 0) continue
                val loss = lost.toDouble() / sent
                val nb = when {
                    loss > 0.10 -> { calm = 0; bitrate * 6 / 10 }
                    loss > 0.03 -> { calm = 0; bitrate * 8 / 10 }
                    loss < 0.01 && ++calm >= 4 -> { calm = 2; bitrate * 110 / 100 }
                    else -> bitrate
                }.coerceIn(MIN_BITRATE, maxBitrate)
                if (nb != bitrate) {
                    bitrate = nb
                    onBitrate(nb)
                    Log.i(TAG, "rete: persi ${(loss * 100).toInt()}%, video a ${nb / 1000} kb/s")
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
                irlAt = now
            }
        }
        val o = irl ?: return null
        if (!o.optBoolean("ready")) return null
        val host = o.optString("host")
        val key = o.optString("key")
        val pass = o.optString("pass")
        if (host.isEmpty() || key.isEmpty() || pass.length !in 10..79) return null
        val b = bond ?: SrtlaBond(context, host, o.optInt("srtla_port", 9000)).also {
            it.start()
            bond = it
        }
        // si aspetta che il bonding sia registrato sulla VPS (pochi decimi di secondo): prima il primo
        // tentativo SRT andava quasi sempre perso e la diretta partiva con 10-15 secondi di ritardo
        val until = System.currentTimeMillis() + 6_000
        while (!b.registered && running && System.currentTimeMillis() < until) {
            try { Thread.sleep(100) } catch (_: InterruptedException) { break }
        }
        val url = "srt://127.0.0.1:${b.localPort}?streamid=publish:irl/$key&passphrase=$pass" +
            "&latency=${o.optInt("latency", 1500)}"
        return Target(url, "VPS IRL", vps = true)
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
                    val url = "srt://$ip:$port?streamid=" + URLEncoder.encode(deviceId, "UTF-8") +
                        "&passphrase=" + URLEncoder.encode(pass, "UTF-8") + "&latency=$LATENCY_MS"
                    best = Target(url, o.optString("name", "PC"))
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
