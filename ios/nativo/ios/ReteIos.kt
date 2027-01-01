// Rete su iPhone: richieste e collegamenti fissi (WebSocket) con NSURLSession
@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
package pb.ios

import kotlinx.cinterop.*
import platform.Foundation.*
import platform.darwin.*
import pb.ponte.*

object ReteIos : Rete {
    private val s: NSURLSession by lazy { NSURLSession.sessionWithConfiguration(NSURLSessionConfiguration.ephemeralSessionConfiguration.apply { HTTPShouldSetCookies = false; requestCachePolicy = NSURLRequestReloadIgnoringLocalCacheData; HTTPMaximumConnectionsPerHost = 8; waitsForConnectivity = false }) }
    private fun domanda(url: String, testa: Map<String, String>): NSMutableURLRequest? { val u = NSURL.URLWithString(url) ?: NSURL.URLWithString((url as NSString).stringByAddingPercentEncodingWithAllowedCharacters(NSCharacterSet.URLFragmentAllowedCharacterSet) ?: return null) ?: return null; return NSMutableURLRequest(u).apply { for ((k, v) in testa) setValue(v, forHTTPHeaderField = k) } }
    override fun chiedi(metodo: String, url: String, testa: Map<String, String>, corpo: ByteArray?, attesaMs: Int): Risposta = autoreleasepool {
        val r = domanda(url, testa) ?: return@autoreleasepool Risposta(0, ByteArray(0), "indirizzo non valido")
        r.setHTTPMethod(metodo); r.setTimeoutInterval(maxOf(1000, attesaMs) / 1000.0); corpo?.let { r.setHTTPBody(it.nsdata()) }
        val fine = java.util.concurrent.CountDownLatch(1); var o: Risposta? = null
        val t = s.dataTaskWithRequest(r) { d, q, e ->
            val h = q as? NSHTTPURLResponse
            o = if (h == null || e != null && d == null) Risposta(0, ByteArray(0), e?.localizedDescription ?: "nessuna risposta") else { val m = HashMap<String, String>(); for ((k, v) in h.allHeaderFields) m[k.toString()] = v.toString(); Risposta(h.statusCode.toInt(), d?.byte() ?: ByteArray(0), null, m) }
            fine.countDown()
        }
        t.resume()
        try { if (!fine.await(maxOf(1000, attesaMs) + 15000L, java.util.concurrent.TimeUnit.MILLISECONDS)) { t.cancel(); return@autoreleasepool Risposta(0, ByteArray(0), "tempo scaduto") } } catch (e: InterruptedException) { t.cancel(); throw e }
        o!!
    }
    // ---- WebSocket
    private class Orecchio(val f: Filo) : NSObject(), NSURLSessionWebSocketDelegateProtocol {
        override fun URLSession(session: NSURLSession, webSocketTask: NSURLSessionWebSocketTask, didOpenWithProtocol: String?) = f.apre()
        override fun URLSession(session: NSURLSession, webSocketTask: NSURLSessionWebSocketTask, didCloseWithCode: NSURLSessionWebSocketCloseCode, reason: NSData?) { f.chiusa(didCloseWithCode.toInt(), reason); session.finishTasksAndInvalidate() }
        override fun URLSession(session: NSURLSession, task: NSURLSessionTask, didCompleteWithError: NSError?) { f.caduta(didCompleteWithError, (task.response as? NSHTTPURLResponse)?.statusCode?.toInt() ?: 0); session.finishTasksAndInvalidate() }
    }
    private class Filo(val a: PresaAscolta) : Presa {
        var t: NSURLSessionWebSocketTask? = null; private var finita = false; private val l = Monitor(); private var aperta = false; private var risposto = true
        private fun chiudiTutto(): Boolean = l.con { if (finita) false else { finita = true; true } }
        private val coda = fili.next()
        // gli avvisi escono sempre dallo stesso filo, uno alla volta
        private fun avvisa(f: () -> Unit) { dispatch_async(coda) { Ios.prova(f) } }
        fun apre() { aperta = true; avvisa { a.aperta() }; ascolta(); batti() }
        fun chiusa(c: Int, r: NSData?) { if (chiudiTutto()) { val m = r?.byte()?.decodeToString() ?: ""; avvisa { a.chiusa(c, m) } } }
        fun caduta(e: NSError?, c: Int = 0) { if (chiudiTutto()) { val m = e?.localizedDescription ?: "collegamento chiuso"; avvisa { a.errore(m, c) } } }
        private fun ascolta() { t?.receiveMessageWithCompletionHandler { m, e -> if (m != null) { val s = m.string; val d = m.data; if (!finita) { if (s != null) avvisa { a.testo(s) } else if (d != null) { val b = d.byte(); avvisa { a.dati(b) } } }; ascolta() } else if (aperta) { val x = t; if (x != null && x.closeCode != NSURLSessionWebSocketCloseCodeInvalid) { if (chiudiTutto()) { val k = x.closeCode.toInt(); avvisa { a.chiusa(k, "") } } } else caduta(e) } } }
        // segno di vita ogni 15 secondi: se il server non risponde il collegamento è caduto
        private fun batti() { dispatch_after(dispatch_time(DISPATCH_TIME_NOW, 15_000_000_000), coda) { if (!finita) { if (!risposto) { caduta(null); t?.cancel() } else { risposto = false; t?.sendPingWithPongReceiveHandler { e -> if (e == null) risposto = true }; batti() } } } }
        private fun manda(m: NSURLSessionWebSocketMessage): Boolean { if (finita) return false; t?.sendMessage(m) { _ -> }; return true }
        override fun testo(s: String) = manda(NSURLSessionWebSocketMessage(string = s)); override fun dati(b: ByteArray) = manda(NSURLSessionWebSocketMessage(data = b.nsdata()))
        override fun chiudi(codice: Int, motivo: String?) { if (chiudiTutto()) avvisa { a.chiusa(codice, motivo ?: "") }; t?.cancelWithCloseCode(codice.toLong(), motivo?.encodeToByteArray()?.nsdata()) }
        override fun taglia() { chiudiTutto(); t?.cancel() }
    }
    private val fili = iterator { var n = 0; while (true) yield(dispatch_queue_create("pb.ws.${n++}", null)) }
    override fun presa(url: String, testa: Map<String, String>, a: PresaAscolta): Presa = autoreleasepool {
        val f = l.con { Filo(a) }; val r = domanda(url.replace("https://", "wss://").replace("http://", "ws://"), testa)
        if (r == null) { a.errore("indirizzo non valido", 0); return@autoreleasepool f }
        val q = NSOperationQueue().apply { maxConcurrentOperationCount = 1 }
        val s = NSURLSession.sessionWithConfiguration(NSURLSessionConfiguration.ephemeralSessionConfiguration.apply { HTTPShouldSetCookies = false; timeoutIntervalForRequest = 20.0 }, Orecchio(f), q)
        f.t = s.webSocketTaskWithRequest(r).apply { maximumMessageSize = 32 * 1024 * 1024; resume() }; f
    }
    private val l = Monitor()
}
