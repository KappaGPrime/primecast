@file:OptIn(ExperimentalForeignApi::class)
package java.net

import java.io.*
import kotlinx.cinterop.*
import kotlinx.cinterop.ByteVar
import platform.CoreFoundation.*
import platform.CFNetwork.*
import platform.darwin.*
import platform.posix.*

open class SocketException(m: String? = null) : IOException(m)
open class ConnectException(m: String? = null) : SocketException(m)
open class SocketTimeoutException(m: String? = null) : InterruptedIOException(m)
open class UnknownHostException(m: String? = null) : IOException(m)
private fun err(c: String) = "$c: ${strerror(errno)?.toKString()}"

object URLEncoder { fun encode(s: String, c: String = "UTF-8"): String { val o = StringBuilder(); for (b in s.encodeToByteArray()) { val x = b.toInt() and 255; val k = x.toChar(); if (k in 'a'..'z' || k in 'A'..'Z' || k in '0'..'9' || k in "-_.*") o.append(k) else if (k == ' ') o.append('+') else o.append('%').append("0123456789ABCDEF"[x shr 4]).append("0123456789ABCDEF"[x and 15]) }; return o.toString() } }
object URLDecoder { fun decode(s: String, c: String = "UTF-8"): String { val o = ByteArrayOutputStream(); var i = 0; while (i < s.length) { val k = s[i]; if (k == '%' && i + 2 < s.length) { o.write(s.substring(i + 1, i + 3).toInt(16)); i += 3 } else { if (k == '+') o.write(32) else o.write(k.toString().encodeToByteArray()); i++ } }; return o.toString() } }
class URI(private val s: String) { override fun toString() = s; val host: String? get() = s.substringAfter("://").substringBefore('/').substringBefore(':') }
class URL(private val s: String) { init { if (!s.startsWith("http")) throw IOException("no protocol: $s") }; override fun toString() = s; val host: String get() = URI(s).host ?: ""; fun openConnection(): URLConnection = HttpURLConnection(s) }
abstract class URLConnection
class HttpURLConnection(private val s: String) : URLConnection() {
    var connectTimeout = 15000; var readTimeout = 15000; var requestMethod = "GET"; var useCaches = false; var instanceFollowRedirects = true; var doOutput = false
    private val t = HashMap<String, String>(); private val r by lazy { pb.ponte.sistema.rete.chiedi(requestMethod, s, t, null, connectTimeout + readTimeout) }
    fun setRequestProperty(k: String, v: String) { t[k] = v }
    val responseCode: Int get() { if (r.codice == 0) throw IOException(r.errore ?: "rete"); return r.codice }
    val inputStream: InputStream get() { if (responseCode >= 400) throw IOException("HTTP $responseCode"); return ByteArrayInputStream(r.corpo) }
    val contentLength get() = r.corpo.size; val contentType: String? get() = getHeaderField("Content-Type"); fun getHeaderField(k: String): String? = r.intestazioni.entries.firstOrNull { it.key.equals(k, true) }?.value
    fun connect() { responseCode }; fun disconnect() {}
}

// 4 byte (IPv4) o 16 (IPv6)
open class InetAddress internal constructor(val address: ByteArray, internal val zona: UInt = 0u) {
    val hostAddress: String? get() = memScoped { val b = allocArray<ByteVar>(64); address.usePinned { inet_ntop(if (address.size == 4) AF_INET else AF_INET6, it.addressOf(0), b, 64u) }?.toKString() }
    val isLoopbackAddress get() = if (address.size == 4) address[0].toInt() == 127 else address.take(15).all { it.toInt() == 0 } && address[15].toInt() == 1
    val isLinkLocalAddress get() = if (address.size == 4) address[0] == 169.toByte() && address[1] == 254.toByte() else address[0] == 0xFE.toByte() && (address[1].toInt() and 0xC0) == 0x80
    val isSiteLocalAddress get() = address.size == 4 && (address[0].toInt() == 10 || (address[0] == 192.toByte() && address[1] == 168.toByte()) || (address[0] == 172.toByte() && (address[1].toInt() and 0xF0) == 16))
    override fun equals(other: Any?) = other is InetAddress && other.address.contentEquals(address); override fun hashCode() = address.contentHashCode(); override fun toString() = "/$hostAddress"
    companion object {
        internal fun di(b: ByteArray, z: UInt = 0u): InetAddress = if (b.size == 16 && b.take(10).all { it.toInt() == 0 } && b[10].toInt() == -1 && b[11].toInt() == -1) Inet4Address(b.copyOfRange(12, 16)) else if (b.size == 4) Inet4Address(b) else Inet6Address(b, z)
        fun getByName(h: String) = getAllByName(h)[0]
        fun getAllByName(h: String): Array<InetAddress> = memScoped {
            val s = alloc<addrinfo>(); s.ai_family = AF_UNSPEC; s.ai_socktype = SOCK_STREAM; s.ai_flags = AI_DEFAULT
            val r = alloc<CPointerVar<addrinfo>>(); val e = getaddrinfo(h, null, s.ptr, r.ptr)
            if (e != 0) throw UnknownHostException("Unable to resolve host \"$h\"")
            val o = ArrayList<InetAddress>(); var p = r.value; while (p != null) { p.pointed.ai_addr?.let { leggi(it)?.address?.let { a -> o.add(a) } }; p = p.pointed.ai_next }
            freeaddrinfo(r.value); if (o.isEmpty()) throw UnknownHostException(h); o.toTypedArray()
        }
    }
}
class Inet4Address internal constructor(b: ByteArray) : InetAddress(b)
class Inet6Address internal constructor(b: ByteArray, z: UInt = 0u) : InetAddress(b, z)
open class SocketAddress
class InetSocketAddress(val address: InetAddress?, val port: Int, private val nome: String? = null) : SocketAddress() {
    constructor(h: String, p: Int) : this(try { InetAddress.getByName(h) } catch (_: UnknownHostException) { null }, p, h)
    constructor(p: Int) : this(null, p)
    val hostString: String get() = nome ?: address?.hostAddress ?: "0.0.0.0"; val hostName get() = hostString; val isUnresolved get() = address == null && nome != null
    override fun equals(other: Any?) = other is InetSocketAddress && other.address == address && other.port == port; override fun hashCode() = (address?.hashCode() ?: 0) * 31 + port; override fun toString() = "$hostString:$port"
}
internal fun leggi(a: CPointer<sockaddr>): InetSocketAddress? = when (a.pointed.sa_family.toInt()) {
    AF_INET -> { val x = a.reinterpret<sockaddr_in>().pointed; val b = x.sin_addr.ptr.reinterpret<ByteVar>().readBytes(4); InetSocketAddress(Inet4Address(b), giraPorta(x.sin_port.toInt())) }
    AF_INET6 -> { val x = a.reinterpret<sockaddr_in6>().pointed; val b = x.sin6_addr.ptr.reinterpret<ByteVar>().readBytes(16); InetSocketAddress(InetAddress.di(b, x.sin6_scope_id), giraPorta(x.sin6_port.toInt())) }
    else -> null
}
private fun giraPorta(p: Int) = ((p and 255) shl 8) or ((p shr 8) and 255)
// indirizzo pronto per il sistema; «sei» = presa che accetta tutti e due i tipi (IPv4 dentro IPv6)
internal inline fun <T> indirizzo(a: InetAddress?, porta: Int, sei: Boolean, f: (CPointer<sockaddr>, UInt) -> T): T = memScoped {
    val b = a?.address
    if (!sei && (b == null || b.size == 4)) { val x = alloc<sockaddr_in>(); memset(x.ptr, 0, sizeOf<sockaddr_in>().convert()); x.sin_len = sizeOf<sockaddr_in>().convert(); x.sin_family = AF_INET.convert(); x.sin_port = giraPorta(porta).convert(); b?.forEachIndexed { i, v -> x.sin_addr.ptr.reinterpret<ByteVar>()[i] = v }; f(x.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) }
    else { val x = alloc<sockaddr_in6>(); memset(x.ptr, 0, sizeOf<sockaddr_in6>().convert()); x.sin6_len = sizeOf<sockaddr_in6>().convert(); x.sin6_family = AF_INET6.convert(); x.sin6_port = giraPorta(porta).convert(); val q = x.sin6_addr.ptr.reinterpret<ByteVar>()
        if (b != null) { if (b.size == 4) { q[10] = -1; q[11] = -1; for (i in 0..3) q[12 + i] = b[i] } else { for (i in 0..15) q[i] = b[i]; x.sin6_scope_id = a.zona } }; f(x.ptr.reinterpret(), sizeOf<sockaddr_in6>().convert()) }
}
private fun opz(fd: Int, l: Int, n: Int, v: Int) = memScoped { val x = alloc<IntVar>(); x.value = v; setsockopt(fd, l, n, x.ptr, 4u) }
// aspetta che la presa sia pronta: vero se lo è, falso a tempo scaduto
private fun pronta(fd: Int, leggere: Boolean, ms: Int): Boolean = memScoped { val p = alloc<pollfd>(); p.fd = fd; p.events = (if (leggere) POLLIN else POLLOUT).convert(); while (true) { val r = poll(p.ptr, 1u, if (ms <= 0) -1 else ms); if (r < 0 && errno == EINTR) continue; return@memScoped r != 0 }; @Suppress("UNREACHABLE_CODE") false }

open class Socket internal constructor(internal var fd: Int, private var remoto: InetSocketAddress?) : Closeable {
    constructor() : this(-1, null)
    @Volatile protected var chiusa = false
    var soTimeout = 0
    var tcpNoDelay = false; set(v) { field = v; if (fd >= 0) opz(fd, IPPROTO_TCP, TCP_NODELAY, if (v) 1 else 0) }
    var keepAlive = false; set(v) { field = v; if (fd >= 0) opz(fd, SOL_SOCKET, SO_KEEPALIVE, if (v) 1 else 0) }
    var sendBufferSize = 0; set(v) { field = v; if (fd >= 0) opz(fd, SOL_SOCKET, SO_SNDBUF, v) }
    var receiveBufferSize = 0; set(v) { field = v; if (fd >= 0) opz(fd, SOL_SOCKET, SO_RCVBUF, v) }
    fun setSoLinger(si: Boolean, s: Int) { if (fd >= 0) memScoped { val x = alloc<linger>(); x.l_onoff = if (si) 1 else 0; x.l_linger = s; setsockopt(fd, SOL_SOCKET, SO_LINGER, x.ptr, sizeOf<linger>().convert()) } }
    open val isConnected get() = remoto != null; val isClosed get() = chiusa; val inetAddress: InetAddress? get() = remoto?.address; val port get() = remoto?.port ?: 0
    open fun connect(a: SocketAddress, ms: Int = 0) {
        a as InetSocketAddress; val tutti = a.address?.let { if (a.hostString == it.hostAddress) arrayOf(it) else InetAddress.getAllByName(a.hostString) } ?: InetAddress.getAllByName(a.hostString)
        var ult: IOException? = null
        for (i in tutti) {
            if (chiusa) throw SocketException("Socket closed")
            val f = socket(if (i.address.size == 4) AF_INET else AF_INET6, SOCK_STREAM, 0); if (f < 0) { ult = SocketException(err("socket")); continue }
            opz(f, SOL_SOCKET, SO_NOSIGPIPE, 1); if (sendBufferSize > 0) opz(f, SOL_SOCKET, SO_SNDBUF, sendBufferSize); if (tcpNoDelay) opz(f, IPPROTO_TCP, TCP_NODELAY, 1); if (keepAlive) opz(f, SOL_SOCKET, SO_KEEPALIVE, 1)
            val fl = fcntl(f, F_GETFL); fcntl(f, F_SETFL, fl or O_NONBLOCK); fd = f
            val r = indirizzo(i, a.port, false) { p, n -> connect(f, p, n) }
            if (r != 0 && errno != EINPROGRESS) { ult = ConnectException(err("Failed to connect to $a")); platform.posix.close(f); fd = -1; continue }
            if (r != 0) { if (!pronta(f, false, ms)) { platform.posix.close(f); fd = -1; ult = SocketTimeoutException("failed to connect to $a after ${ms}ms"); continue }
                val e = memScoped { val x = alloc<IntVar>(); val n = alloc<UIntVar>(); n.value = 4u; getsockopt(f, SOL_SOCKET, SO_ERROR, x.ptr, n.ptr); x.value }
                if (e != 0) { platform.posix.close(f); fd = -1; ult = ConnectException("Failed to connect to $a: ${strerror(e)?.toKString()}"); continue } }
            fcntl(f, F_SETFL, fl); remoto = InetSocketAddress(i, a.port, a.hostString); return
        }
        throw ult ?: ConnectException("Failed to connect to $a")
    }
    private val entra = object : InputStream() {
        override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 255 }
        override fun read(b: ByteArray, o: Int, n: Int): Int { if (n == 0) return 0; if (chiusa) throw SocketException("Socket closed"); if (soTimeout > 0 && !pronta(fd, true, soTimeout)) throw SocketTimeoutException("Read timed out")
            while (true) { val r = b.usePinned { recv(fd, it.addressOf(o), n.convert(), 0) }.toInt(); if (r > 0) return r; if (chiusa) throw SocketException("Socket closed"); if (r == 0) return -1; if (errno != EINTR) throw SocketException(err("recv")) } }
        override fun close() = this@Socket.close()
    }
    private val esce = object : OutputStream() {
        override fun write(c: Int) = write(byteArrayOf(c.toByte()), 0, 1)
        override fun write(b: ByteArray, o: Int, n: Int) { if (n == 0) return; var k = 0; b.usePinned { p -> while (k < n) { if (chiusa) throw SocketException("Socket closed"); val r = send(fd, p.addressOf(o + k), (n - k).convert(), 0).toInt(); if (r < 0) { if (errno == EINTR) continue; throw SocketException(err("sendto")) }; k += r } } }
        override fun close() = this@Socket.close()
    }
    open fun getInputStream(): InputStream = entra; open fun getOutputStream(): OutputStream = esce
    val inputStream get() = getInputStream(); val outputStream get() = getOutputStream()
    override fun close() { if (chiusa) return; chiusa = true; val f = fd; if (f >= 0) { shutdown(f, SHUT_RDWR); platform.posix.close(f) } }
}
// Presa cifrata (TLS) di iOS: il certificato del server viene controllato dal sistema
class PresaTls : javax.net.ssl.SSLSocket() {
    private var r: CFReadStreamRef? = null; private var w: CFWriteStreamRef? = null; private var su = false; private val l = Monitor()
    override val isConnected get() = su
    override fun connect(a: SocketAddress, ms: Int) { a as InetSocketAddress; memScoped {
        val pr = alloc<CFReadStreamRefVar>(); val pw = alloc<CFWriteStreamRefVar>(); val h = CFStringCreateWithCString(null, a.hostString, kCFStringEncodingUTF8)
        CFStreamCreatePairWithSocketToHost(null, h, a.port.convert(), pr.ptr, pw.ptr); CFRelease(h); r = pr.value; w = pw.value
        CFReadStreamSetProperty(r, kCFStreamPropertySocketSecurityLevel, kCFStreamSocketSecurityLevelNegotiatedSSL); CFReadStreamSetProperty(r, kCFStreamPropertyShouldCloseNativeSocket, kCFBooleanTrue)
        if (!CFReadStreamOpen(r) || !CFWriteStreamOpen(w)) { close(); throw ConnectException("Failed to connect to $a") }
        val f = System.nanoTime() + (if (ms <= 0) 30_000 else ms) * 1_000_000L
        while (!CFWriteStreamCanAcceptBytes(w) || CFWriteStreamGetStatus(w) != kCFStreamStatusOpen) { if (chiusa) throw SocketException("Socket closed"); val s = CFWriteStreamGetStatus(w); if (s == kCFStreamStatusError || CFReadStreamGetStatus(r) == kCFStreamStatusError) { val e = errore(); close(); throw ConnectException("Failed to connect to $a: $e") }; if (System.nanoTime() > f) { close(); throw SocketTimeoutException("failed to connect to $a after ${ms}ms") }; Thread.sleep(10) }
        su = true } }
    private fun errore(): String { val e = CFWriteStreamCopyError(w) ?: CFReadStreamCopyError(r) ?: return "?"; val c = CFErrorGetCode(e); CFRelease(e); return "errore TLS $c" }
    private val entra = object : InputStream() {
        override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 255 }
        override fun read(b: ByteArray, o: Int, n: Int): Int { if (n == 0) return 0; val f = System.nanoTime() + soTimeout * 1_000_000L
            while (true) { if (chiusa) throw SocketException("Socket closed"); val s = CFReadStreamGetStatus(r); if (s == kCFStreamStatusAtEnd) return -1; if (s == kCFStreamStatusError) throw SocketException(errore())
                if (CFReadStreamHasBytesAvailable(r)) { val k = b.usePinned { CFReadStreamRead(r, it.addressOf(o).reinterpret(), n.convert()) }.toInt(); if (k > 0) return k; if (k == 0) return -1; throw SocketException(errore()) }
                if (soTimeout > 0 && System.nanoTime() > f) throw SocketTimeoutException("Read timed out"); Thread.sleep(15) } }
    }
    private val esce = object : OutputStream() {
        override fun write(c: Int) = write(byteArrayOf(c.toByte()), 0, 1)
        override fun write(b: ByteArray, o: Int, n: Int) { var k = 0; b.usePinned { p -> while (k < n) { if (chiusa) throw SocketException("Socket closed"); val x = CFWriteStreamWrite(w, p.addressOf(o + k).reinterpret(), (n - k).convert()).toInt(); if (x <= 0) throw SocketException(errore()); k += x } } }
    }
    override fun getInputStream(): InputStream = entra; override fun getOutputStream(): OutputStream = esce
    override fun close() { l.con { if (chiusa) return; chiusa = true }; r?.let { CFReadStreamClose(it) }; w?.let { CFWriteStreamClose(it) } }
}
class ServerSocket(porta: Int = -1) : Closeable {
    private var fd = socket(AF_INET, SOCK_STREAM, 0); @Volatile private var chiusa = false; var localPort = 0; private set; var soTimeout = 0
    var reuseAddress = true; set(v) { field = v; opz(fd, SOL_SOCKET, SO_REUSEADDR, if (v) 1 else 0) }
    init { opz(fd, SOL_SOCKET, SO_REUSEADDR, 1); if (porta >= 0) bind(InetSocketAddress(porta)) }
    fun bind(a: InetSocketAddress, coda: Int = 50) { if (indirizzo(a.address, a.port, false) { p, n -> platform.posix.bind(fd, p, n) } != 0) throw IOException(err("bind")); if (listen(fd, coda) != 0) throw IOException(err("listen")); localPort = if (a.port != 0) a.port else memScoped { val s = alloc<sockaddr_storage>(); val n = alloc<UIntVar>(); n.value = sizeOf<sockaddr_storage>().convert(); getsockname(fd, s.ptr.reinterpret(), n.ptr); leggi(s.ptr.reinterpret())?.port ?: 0 } }
    fun accept(): Socket = memScoped { if (soTimeout > 0 && !pronta(fd, true, soTimeout)) throw SocketTimeoutException("Accept timed out"); val s = alloc<sockaddr_storage>(); val n = alloc<UIntVar>(); n.value = sizeOf<sockaddr_storage>().convert(); val f = accept(fd, s.ptr.reinterpret(), n.ptr); if (f < 0 || chiusa) throw SocketException(err("accept")); opz(f, SOL_SOCKET, SO_NOSIGPIPE, 1); Socket(f, leggi(s.ptr.reinterpret())) }
    override fun close() { if (chiusa) return; chiusa = true; shutdown(fd, SHUT_RDWR); platform.posix.close(fd) }
}
class DatagramPacket(var data: ByteArray, var length: Int, var address: InetAddress?, var port: Int) { constructor(b: ByteArray, n: Int) : this(b, n, null, 0); constructor(b: ByteArray, n: Int, a: InetSocketAddress) : this(b, n, a.address, a.port); val socketAddress get() = InetSocketAddress(address, port) }
class DatagramSocket(porta: Int = 0, a: InetAddress? = null) : Closeable {
    private val sei = a == null || a.address.size == 16; val fd = socket(if (sei) AF_INET6 else AF_INET, SOCK_DGRAM, 0); @Volatile private var chiusa = false; val isClosed get() = chiusa; var soTimeout = 0; var localPort = 0; private set
    var sendBufferSize = 0; set(v) { field = v; opz(fd, SOL_SOCKET, SO_SNDBUF, v) }; var receiveBufferSize = 0; set(v) { field = v; opz(fd, SOL_SOCKET, SO_RCVBUF, v) }; var reuseAddress = false; var broadcast = false
    init { if (sei) opz(fd, IPPROTO_IPV6, IPV6_V6ONLY, 0); opz(fd, SOL_SOCKET, SO_NOSIGPIPE, 1); if (indirizzo(a, porta, sei) { p, n -> bind(fd, p, n) } != 0) throw SocketException(err("bind"))
        memScoped { val s = alloc<sockaddr_storage>(); val n = alloc<UIntVar>(); n.value = sizeOf<sockaddr_storage>().convert(); getsockname(fd, s.ptr.reinterpret(), n.ptr); localPort = leggi(s.ptr.reinterpret())?.port ?: 0 } }
    fun send(p: DatagramPacket) { if (chiusa) throw SocketException("Socket closed"); val r = p.data.usePinned { b -> indirizzo(p.address, p.port, sei) { a, n -> sendto(fd, b.addressOf(0), p.length.convert(), 0, a, n) } }; if (r < 0) throw SocketException(err("sendto")) }
    fun receive(p: DatagramPacket) = memScoped { if (chiusa) throw SocketException("Socket closed"); if (soTimeout > 0 && !pronta(fd, true, soTimeout)) throw SocketTimeoutException("Receive timed out")
        val s = alloc<sockaddr_storage>(); val n = alloc<UIntVar>(); n.value = sizeOf<sockaddr_storage>().convert(); val r = p.data.usePinned { recvfrom(fd, it.addressOf(0), p.data.size.convert(), 0, s.ptr.reinterpret(), n.ptr) }.toInt(); if (r < 0 || chiusa) throw SocketException(if (chiusa) "Socket closed" else err("recvfrom")); p.length = r; leggi(s.ptr.reinterpret())?.let { p.address = it.address; p.port = it.port }; Unit }
    override fun close() { if (chiusa) return; chiusa = true; shutdown(fd, SHUT_RDWR); platform.posix.close(fd) }
}
// Nomi come su Android, perché il codice dell'app riconosce quelli (wlan = Wi-Fi, rmnet = rete del telefono, ap = hotspot)
class NetworkInterface(val name: String, val isUp: Boolean, val isLoopback: Boolean, val inetAddresses: List<InetAddress>) {
    companion object { fun getNetworkInterfaces(): List<NetworkInterface> = memScoped {
        val p = alloc<CPointerVar<ifaddrs>>(); if (getifaddrs(p.ptr) != 0) throw SocketException(err("getifaddrs")); val m = LinkedHashMap<String, Pair<Int, ArrayList<InetAddress>>>(); var q = p.value
        while (q != null) { val x = q.pointed; val n = x.ifa_name!!.toKString(); val v = m.getOrPut(n) { x.ifa_flags.toInt() to ArrayList() }; x.ifa_addr?.let { leggi(it)?.address?.let { a -> v.second.add(a) } }; q = x.ifa_next }
        freeifaddrs(p.value); m.map { (n, v) -> val k = when { n == "en0" -> "wlan0"; n.startsWith("pdp_ip") -> "rmnet" + n.drop(6); n.startsWith("bridge") -> "ap" + n.drop(6); n.startsWith("en") -> "eth" + n.drop(2); n.startsWith("utun") || n.startsWith("ipsec") -> "tun" + n.drop(4); n.startsWith("awdl") || n.startsWith("llw") || n.startsWith("anpi") -> "dummy$n"; else -> n }; NetworkInterface(k, v.first and IFF_UP != 0, v.first and IFF_LOOPBACK != 0, v.second) } } }
}
