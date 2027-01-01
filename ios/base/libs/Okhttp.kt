package okhttp3

import java.io.IOException
import java.util.concurrent.TimeUnit
import okio.ByteString
import pb.ponte.sistema

class MediaType(val t: String) { override fun toString() = t; companion object { fun String.toMediaType() = MediaType(this); fun String.toMediaTypeOrNull(): MediaType? = MediaType(this) } }
class RequestBody(val tipo: MediaType?, val dati: ByteArray) { fun contentLength() = dati.size.toLong()
    companion object { fun String.toRequestBody(t: MediaType? = null) = RequestBody(t, encodeToByteArray()); fun ByteArray.toRequestBody(t: MediaType? = null) = RequestBody(t, this); fun create(t: MediaType?, s: String) = RequestBody(t, s.encodeToByteArray()) } }
class Request(val metodo: String, val url: String, val testa: Map<String, String>, val corpo: RequestBody?) {
    class Builder { private var m = "GET"; private var u = ""; private val h = LinkedHashMap<String, String>(); private var c: RequestBody? = null
        fun url(s: String): Builder { u = s; return this }
        fun header(k: String, v: String): Builder { h[k] = v; return this }
        fun addHeader(k: String, v: String) = header(k, v)
        fun method(x: String, b: RequestBody?): Builder { m = x; c = b; return this }
        fun get() = method("GET", null); fun post(b: RequestBody) = method("POST", b)
        fun build() = Request(m, u, h, c) } }
class ResponseBody(val d: ByteArray) { fun string() = d.decodeToString(); fun bytes() = d; fun byteStream(): java.io.InputStream = java.io.ByteArrayInputStream(d); fun contentLength() = d.size.toLong(); fun close() {} }
class Response(val code: Int, val body: ResponseBody?, private val h: Map<String, String>) : java.io.Closeable { val headers: List<Pair<String, String>> get() = h.entries.map { it.key to it.value }; val isSuccessful get() = code in 200..299; fun header(k: String, d: String? = null): String? = h.entries.firstOrNull { it.key.equals(k, true) }?.value ?: d; val message = ""; override fun close() {} }
class Call(private val r: Request, private val ms: Int) { private var via = false
    fun execute(): Response { val t = LinkedHashMap(r.testa); r.corpo?.tipo?.let { if (t.keys.none { k -> k.equals("Content-Type", true) }) t["Content-Type"] = it.t }
        val x = sistema.rete.chiedi(r.metodo, r.url, t, r.corpo?.dati, ms); if (via) throw IOException("Canceled"); if (x.errore != null) throw IOException(x.errore); return Response(x.codice, ResponseBody(x.corpo), x.intestazioni) }
    fun cancel() { via = true } }
class Dispatcher { val executorService = Spegni(); class Spegni { fun shutdown() {} } }
class ConnectionPool { fun evictAll() {} }
class OkHttpClient internal constructor(internal val leggi: Int, internal val ping: Long) {
    constructor() : this(10_000, 0)
    val dispatcher = Dispatcher(); val connectionPool = ConnectionPool()
    fun newBuilder() = Builder(leggi, ping)
    fun newCall(r: Request) = Call(r, leggi)
    fun newWebSocket(r: Request, l: WebSocketListener): WebSocket = WebSocket(r, l).also { it.apri() }
    class Builder(private var l: Int = 10_000, private var p: Long = 0) { fun connectTimeout(a: Long, u: TimeUnit): Builder = this; fun readTimeout(a: Long, u: TimeUnit): Builder { l = u.toMillis(a).toInt(); return this }; fun writeTimeout(a: Long, u: TimeUnit): Builder = this; fun callTimeout(a: Long, u: TimeUnit): Builder = this; fun pingInterval(a: Long, u: TimeUnit): Builder { p = u.toMillis(a); return this }; fun retryOnConnectionFailure(b: Boolean): Builder = this; fun followRedirects(b: Boolean): Builder = this; fun build() = OkHttpClient(l, p) }
}
abstract class WebSocketListener { open fun onOpen(webSocket: WebSocket, response: Response) {}; open fun onMessage(webSocket: WebSocket, text: String) {}; open fun onMessage(webSocket: WebSocket, bytes: ByteString) {}; open fun onClosing(webSocket: WebSocket, code: Int, reason: String) {}; open fun onClosed(webSocket: WebSocket, code: Int, reason: String) {}; open fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {} }
class WebSocket internal constructor(private val r: Request, private val l: WebSocketListener) { private var p: pb.ponte.Presa? = null; private var via = false
    internal fun apri() { p = sistema.rete.presa(r.url, r.testa, object : pb.ponte.PresaAscolta {
        override fun aperta() { l.onOpen(this@WebSocket, Response(101, null, emptyMap())) }
        override fun testo(s: String) { l.onMessage(this@WebSocket, s) }
        override fun dati(b: ByteArray) { l.onMessage(this@WebSocket, ByteString(b)) }
        override fun chiusa(codice: Int, motivo: String) { if (!via) { via = true; l.onClosing(this@WebSocket, codice, motivo); l.onClosed(this@WebSocket, codice, motivo) } }
        override fun errore(e: String, codice: Int) { if (!via) { via = true; l.onFailure(this@WebSocket, IOException(e), if (codice > 0) Response(codice, null, emptyMap()) else null) } } }) }
    fun send(s: String): Boolean = p?.testo(s) ?: false
    fun send(b: ByteString): Boolean = p?.dati(b.d) ?: false
    fun queueSize() = 0L
    fun close(c: Int, m: String?): Boolean { p?.chiudi(c, m); return true }
    fun cancel() { p?.taglia() } }
