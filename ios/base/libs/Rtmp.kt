package com.pedro.rtmp.rtmp

import android.media.MediaCodec
import com.pedro.common.ConnectChecker
import com.pedro.common.StreamingStatsReport
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit
import kotlin.concurrent.Volatile

// Invio RTMP/RTMPS scritto da noi, con le stesse chiamate della libreria usata su Android.
class RtmpClient(private val c: ConnectChecker) {
    private class Pacco(val tipo: Int, val dati: ByteArray, val ts: Int, val chiave: Boolean = false, val testa: Boolean = false)
    private val coda = LinkedBlockingDeque<Pacco>()
    @Volatile private var presa: java.net.Socket? = null
    @Volatile private var giro = 0
    @Volatile private var attiva = false
    private var tentativi = 0; private var resta = 0
    private var url = ""; private var w = 1280; private var h = 720; private var fps = 30
    private var freq = 48000; private var stereo = true; private var soloVideo = false
    private var sps: ByteArray? = null; private var pps: ByteArray? = null
    private var byteCoda = 0
    private val massimo = 600
    val javaSocket: java.net.Socket? get() = presa
    fun setReTries(n: Int) { tentativi = n; resta = n }
    fun shouldRetry(r: String): Boolean { val d = attiva && !r.contains("Endpoint malformed") && resta > 0; return d }
    fun setVideoResolution(a: Int, b: Int) { w = a; h = b }
    fun setFps(f: Int) { fps = f }
    fun setOnlyVideo(b: Boolean) { soloVideo = b }
    fun setAudioInfo(f: Int, s: Boolean) { freq = f; stereo = s }
    fun setVideoInfo(s: ByteBuffer, p: ByteBuffer, v: ByteBuffer?) { sps = senza(s); pps = senza(p) }
    private fun senza(b: ByteBuffer): ByteArray { val x = b.array(); val n = if (x.size > 3 && x[2].toInt() == 1) 3 else 4; return x.copyOfRange(n, x.size) }
    fun hasCongestion(perc: Float = 20f): Boolean = coda.size >= massimo * perc / 100
    fun connect(u: String) { if (attiva) return; attiva = true; url = u; c.onConnectionStarted(u); parti(0) }
    fun reConnect(dopo: Long) { resta--; chiudi(); parti(dopo) }
    private fun parti(dopo: Long) { val g = ++giro; coda.clear(); Thread({ if (dopo > 0) Thread.sleep(dopo); if (g == giro && attiva) gira(g) }, "pb-rtmp").start() }
    fun disconnect() { if (!attiva) return; attiva = false; giro++; val p = presa; val u = scrittore; if (p != null && u != null) try { u.fine() } catch (_: Exception) {}; chiudi(); coda.clear(); c.onDisconnect() }
    private fun chiudi() { val p = presa; presa = null; try { p?.close() } catch (_: Exception) {} }
    @Volatile private var scrittore: Scrittore? = null

    private fun gira(g: Int) {
        try {
            val m = Regex("^(rtmps?)://([^/:]+)(?::(\\d+))?/([^/]+)/(.+)$").find(url) ?: throw java.io.IOException("Endpoint malformed")
            val tls = m.groupValues[1] == "rtmps"; val host = m.groupValues[2]; val porta = m.groupValues[3].toIntOrNull() ?: if (tls) 443 else 1935; val app = m.groupValues[4]; val chiave = m.groupValues[5]
            val s = if (tls) javax.net.ssl.SSLSocketFactory.getDefault().createSocket() else java.net.Socket()
            s.connect(java.net.InetSocketAddress(host, porta), 8000); s.soTimeout = 15000; s.tcpNoDelay = true
            if (tls) (s as? javax.net.ssl.SSLSocket)?.startHandshake()
            if (g != giro) { s.close(); return }
            presa = s
            val u = Scrittore(s.getOutputStream(), s.getInputStream()); scrittore = u
            u.saluto()
            u.collega(app, "${m.groupValues[1]}://$host${if (m.groupValues[3].isEmpty()) "" else ":$porta"}/$app", chiave)
            s.soTimeout = 0
            if (g != giro) return
            c.onAuthSuccess(); c.onConnectionSuccess()
            // chi legge risponde ai messaggi del server e si accorge se chiude
            Thread({ try { while (g == giro) u.leggi() } catch (e: Exception) { caduta(g, e.message ?: "collegamento chiuso") } }, "pb-rtmp-in").start()
            u.metadati(w, h, fps, freq, stereo, !soloVideo)
            u.intestazioni(sps!!, pps!!); if (!soloVideo) u.intestazioneAudio(freq, stereo)
            var spsMandato = sps; var conta = 0L; var t0 = System.currentTimeMillis()
            while (g == giro) {
                val p = coda.poll(200, TimeUnit.MILLISECONDS)
                if (p != null) { if (p.tipo == 9 && p.chiave && sps !== spsMandato) { u.intestazioni(sps!!, pps!!, p.ts); spsMandato = sps }; u.manda(if (p.tipo == 9) 6 else 4, p.tipo, p.ts, p.dati); conta += p.dati.size }
                val t = System.currentTimeMillis(); if (t - t0 >= 1000) { c.onStreamingStats(StreamingStatsReport(conta * 8 * 1000 / (t - t0))); conta = 0; t0 = t }
            }
        } catch (e: Exception) { caduta(g, e.message ?: e::class.simpleName ?: "errore") }
    }
    private fun caduta(g: Int, r: String) { if (g != giro || !attiva) return; giro++; chiudi(); if (r == "auth") c.onAuthError() else c.onConnectionFailed(r) }

    fun sendVideo(b: ByteBuffer, i: MediaCodec.BufferInfo) {
        if (!attiva) return
        val d = b.array(); val chiave = i.flags and 1 != 0
        // da «00 00 00 01» alla lunghezza davanti a ogni pezzo (AVCC); SPS e PPS viaggiano a parte
        val o = java.io.ByteArrayOutputStream(d.size + 16); o.write(if (chiave) 0x17 else 0x27); o.write(1); o.write(0); o.write(0); o.write(0)
        var p = 0; val n = d.size; var inizio = -1
        fun pezzo(a: Int, z: Int) { if (z <= a) return; val t = d[a].toInt() and 31; if (t == 7 || t == 8 || t == 9) return; val l = z - a; o.write(l ushr 24); o.write(l ushr 16); o.write(l ushr 8); o.write(l); o.write(d, a, l) }
        while (p + 2 < n) { if (d[p].toInt() == 0 && d[p + 1].toInt() == 0 && d[p + 2].toInt() == 1) { if (inizio >= 0) pezzo(inizio, if (p > inizio && d[p - 1].toInt() == 0) p - 1 else p); inizio = p + 3; p += 3 } else p++ }
        if (inizio >= 0) pezzo(inizio, n)
        metti(Pacco(9, o.toByteArray(), (i.presentationTimeUs / 1000).toInt(), chiave))
    }
    fun sendAudio(b: ByteBuffer, i: MediaCodec.BufferInfo) { if (!attiva || soloVideo) return; val d = b.array(); val o = ByteArray(d.size + 2); o[0] = testaAudio(); o[1] = 1; d.copyInto(o, 2); metti(Pacco(8, o, (i.presentationTimeUs / 1000).toInt())) }
    private fun testaAudio() = (0xA0 or 0x0C or 0x02 or (if (stereo) 1 else 0)).toByte() // AAC, 44 kHz, 16 bit
    private fun metti(p: Pacco) { if (coda.size >= massimo) { coda.clear() }; coda.offer(p) }

    // ------------------------------------------------------------------------------------------------
    private inner class Scrittore(val o: OutputStream, val i: InputStream) {
        private var pezzo = 128; private var pezzoIn = 128; private var flusso = 1; private val lucch = Any()
        private var finestra = 2_500_000; private var letti = 0L; private var detti = 0L
        fun saluto() {
            val c1 = ByteArray(1537); c1[0] = 3; java.security.SecureRandom().nextBytes(c1); c1[0] = 3; for (k in 1..8) c1[k] = 0
            o.write(c1); o.flush(); val s = tanti(1 + 1536); if (s[0].toInt() != 3) throw java.io.IOException("risposta RTMP non valida"); o.write(s, 1, 1536); o.flush(); tanti(1536); letti = 3073
        }
        private fun tanti(n: Int): ByteArray { val b = ByteArray(n); var k = 0; while (k < n) { val r = i.read(b, k, n - k); if (r < 0) throw java.io.IOException("collegamento chiuso dal server"); k += r }; letti += n; return b }
        private fun uno() = tanti(1)[0].toInt() and 255
        // messaggio = pezzi da «pezzo» byte
        fun manda(canale: Int, tipo: Int, ts: Int, d: ByteArray, str: Int = flusso) = synchronized(lucch) {
            val lungo = ts < 0 || ts >= 0xFFFFFF; val t = if (lungo) 0xFFFFFF else ts
            val b = java.io.ByteArrayOutputStream(d.size + 64); b.write(canale); b.write(t shr 16); b.write(t shr 8); b.write(t); b.write(d.size shr 16); b.write(d.size shr 8); b.write(d.size); b.write(tipo); b.write(str); b.write(str shr 8); b.write(str shr 16); b.write(str shr 24)
            fun est() { b.write(ts ushr 24); b.write(ts ushr 16); b.write(ts ushr 8); b.write(ts) }
            if (lungo) est()
            var p = 0; while (p < d.size) { if (p > 0) { b.write(0xC0 or canale); if (lungo) est() }; val n = minOf(pezzo, d.size - p); b.write(d, p, n); p += n }
            o.write(b.toByteArray()); o.flush()
        }
        private fun i32(v: Int) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
        private val capi = HashMap<Int, IntArray>(); private val corpi = HashMap<Int, java.io.ByteArrayOutputStream>()
        // un messaggio intero dal server: (tipo, dati)
        private fun messaggio(): Pair<Int, ByteArray> { while (true) {
            val b0 = uno(); val fmt = b0 shr 6; var cs = b0 and 63; if (cs == 0) cs = 64 + uno() else if (cs == 1) { val a = uno(); cs = 64 + a + uno() * 256 }
            val h = capi.getOrPut(cs) { IntArray(4) } // ts, lunghezza, tipo, esteso
            if (fmt < 3) { val q = tanti(3); h[0] = ((q[0].toInt() and 255) shl 16) or ((q[1].toInt() and 255) shl 8) or (q[2].toInt() and 255); if (fmt < 2) { val w = tanti(4); h[1] = ((w[0].toInt() and 255) shl 16) or ((w[1].toInt() and 255) shl 8) or (w[2].toInt() and 255); h[2] = w[3].toInt() and 255; if (fmt == 0) tanti(4) }; h[3] = if (h[0] == 0xFFFFFF) 1 else 0 }
            if (h[3] == 1) tanti(4)
            val c = corpi.getOrPut(cs) { java.io.ByteArrayOutputStream() }; val n = minOf(pezzoIn, h[1] - c.size()); if (n > 0) c.write(tanti(n))
            if (letti - detti > finestra / 2) { detti = letti; manda(2, 3, 0, i32(letti.toInt()), 0) }
            if (c.size() >= h[1]) { val d = c.toByteArray(); c.reset(); if (!interno(h[2], d)) return h[2] to d } } }
        private fun interno(t: Int, d: ByteArray): Boolean { fun n(o: Int) = ((d[o].toInt() and 255) shl 24) or ((d[o + 1].toInt() and 255) shl 16) or ((d[o + 2].toInt() and 255) shl 8) or (d[o + 3].toInt() and 255)
            when (t) { 1 -> pezzoIn = n(0) and 0x7FFFFFFF; 3 -> {}; 5 -> finestra = n(0); 6 -> manda(2, 5, 0, i32(2_500_000), 0); 4 -> if (d.size >= 6 && d[1].toInt() == 6) manda(2, 4, 0, byteArrayOf(0, 7) + d.copyOfRange(2, 6), 0); else -> return false }; return true }
        fun leggi() { val (t, d) = messaggio(); if (t == 20) { val v = Amf.leggi(d); if (v.getOrNull(0) == "onStatus") { val k = (v.lastOrNull { it is Map<*, *> } as? Map<*, *>)?.get("code")?.toString() ?: ""; if (k.startsWith("NetStream.Unpublish") || k.contains("Failed") || k.contains("Denied") || k.contains("BadName")) throw java.io.IOException(k) } } }
        private var num = 1
        private fun comando(nome: String, str: Int, vararg a: Any?) = manda(3, 20, 0, Amf.scrivi(nome, num++.toDouble(), *a), str)
        private fun aspetta(vale: (List<Any?>) -> Boolean): List<Any?> { while (true) { val (t, d) = messaggio(); if (t != 20 && t != 17) continue; val v = Amf.leggi(if (t == 17) d.copyOfRange(1, d.size) else d); val k = (v.lastOrNull { it is Map<*, *> } as? Map<*, *>)?.get("code")?.toString() ?: ""
            if (v.getOrNull(0) == "_error" && v.getOrNull(1) != 2.0 && v.getOrNull(1) != 3.0 || k.contains("Rejected") || k.contains("Denied") || k.contains("BadName") || k.contains("Failed")) throw java.io.IOException(if (k.contains("Denied") || k.contains("Rejected")) "auth" else k.ifEmpty { "rifiutato dal server" }); if (vale(v)) return v } }
        fun collega(app: String, tc: String, chiave: String) {
            manda(2, 1, 0, i32(4096), 0); pezzo = 4096
            comando("connect", 0, linkedMapOf("app" to app, "type" to "nonprivate", "flashVer" to "FMLE/3.0 (compatible; PrimeBroadcaster)", "swfUrl" to tc, "tcUrl" to tc))
            aspetta { it.getOrNull(0) == "_result" }
            comando("releaseStream", 0, null, chiave); comando("FCPublish", 0, null, chiave); val n = num; comando("createStream", 0, null)
            val r = aspetta { it.getOrNull(0) == "_result" && it.getOrNull(1) == n.toDouble() }; flusso = (r.getOrNull(3) as? Double)?.toInt() ?: 1
            comando("publish", flusso, null, chiave, "live"); this.chiave = chiave
            aspetta { it.getOrNull(0) == "onStatus" }
        }
        private var chiave = ""
        fun fine() { comando("FCUnpublish", 0, null, chiave); comando("deleteStream", 0, null, flusso.toDouble()) }
        fun metadati(w: Int, h: Int, fps: Int, f: Int, s: Boolean, audio: Boolean) { val m = linkedMapOf<String, Any?>("duration" to 0.0, "width" to w.toDouble(), "height" to h.toDouble(), "videocodecid" to 7.0, "framerate" to fps.toDouble(), "videodatarate" to 0.0); if (audio) { m["audiocodecid"] = 10.0; m["audiosamplerate"] = f.toDouble(); m["audiosamplesize"] = 16.0; m["stereo"] = s }; m["encoder"] = "Prime Broadcaster"; manda(4, 18, 0, Amf.scrivi("@setDataFrame", "onMetaData", Amf.Elenco(m))) }
        fun intestazioni(s: ByteArray, p: ByteArray, ts: Int = 0) { val b = java.io.ByteArrayOutputStream(); b.write(byteArrayOf(0x17, 0, 0, 0, 0, 1, s[1], s[2], s[3], 0xFF.toByte(), 0xE1.toByte(), (s.size shr 8).toByte(), s.size.toByte())); b.write(s); b.write(byteArrayOf(1, (p.size shr 8).toByte(), p.size.toByte())); b.write(p); manda(6, 9, ts, b.toByteArray()) }
        fun intestazioneAudio(f: Int, s: Boolean) { val k = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000).indexOf(f).let { if (it < 0) 3 else it }; val c = if (s) 2 else 1; val v = (2 shl 11) or (k shl 7) or (c shl 3); manda(4, 8, 0, byteArrayOf(testaAudio(), 0, (v shr 8).toByte(), v.toByte())) }
    }
}

// AMF0: il modo in cui RTMP scrive comandi e dati
internal object Amf {
    class Elenco(val m: Map<String, Any?>)
    fun scrivi(vararg a: Any?): ByteArray { val o = java.io.ByteArrayOutputStream(); for (x in a) uno(x, o); return o.toByteArray() }
    private fun nome(s: String, o: java.io.ByteArrayOutputStream) { val b = s.encodeToByteArray(); o.write(b.size shr 8); o.write(b.size); o.write(b) }
    private fun uno(x: Any?, o: java.io.ByteArrayOutputStream) { when (x) { null -> o.write(5); is Double -> { o.write(0); val l = x.toRawBits(); for (k in 7 downTo 0) o.write((l ushr (8 * k)).toInt() and 255) }; is Boolean -> { o.write(1); o.write(if (x) 1 else 0) }; is String -> { o.write(2); nome(x, o) }
        is Map<*, *> -> { o.write(3); for ((k, v) in x) { nome(k as String, o); uno(v, o) }; o.write(0); o.write(0); o.write(9) }; is Elenco -> { o.write(8); val n = x.m.size; o.write(n shr 24); o.write(n shr 16); o.write(n shr 8); o.write(n); for ((k, v) in x.m) { nome(k, o); uno(v, o) }; o.write(0); o.write(0); o.write(9) }; else -> throw IllegalArgumentException() } }
    fun leggi(d: ByteArray): List<Any?> { val l = ArrayList<Any?>(); var p = 0
        fun u16(): Int { val v = ((d[p].toInt() and 255) shl 8) or (d[p + 1].toInt() and 255); p += 2; return v }
        fun nome(): String { val n = u16(); val s = d.decodeToString(p, p + n); p += n; return s }
        fun uno(): Any? { when (d[p++].toInt()) { 0 -> { var v = 0L; repeat(8) { v = (v shl 8) or (d[p++].toLong() and 255) }; return Double.fromBits(v) }; 1 -> return d[p++].toInt() != 0; 2 -> return nome(); 3 -> { val m = LinkedHashMap<String, Any?>(); while (true) { val k = nome(); if (k.isEmpty() && d[p].toInt() == 9) { p++; return m }; m[k] = uno() } }; 5, 6 -> return null; 8 -> { p += 4; val m = LinkedHashMap<String, Any?>(); while (p < d.size) { val k = nome(); if (k.isEmpty() && d[p].toInt() == 9) { p++; return m }; m[k] = uno() }; return m }; 10 -> { p += 4; return null }; else -> { p = d.size; return null } }; @Suppress("UNREACHABLE_CODE") return null }
        try { while (p < d.size) l.add(uno()) } catch (_: IndexOutOfBoundsException) {}; return l }
}
