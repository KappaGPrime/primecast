package android.net

import pb.ponte.sistema

class Uri private constructor(private val s: String) {
    override fun toString() = s
    override fun equals(other: Any?) = other is Uri && other.s == s
    override fun hashCode() = s.hashCode()
    val scheme: String? get() = s.substringBefore(':', "").ifEmpty { null }
    private val senza get() = s.substringBefore('#').substringBefore('?')
    val host: String? get() = if ("://" in s) senza.substringAfter("://").substringBefore('/').substringAfter('@').substringBefore(':').ifEmpty { null } else null
    val authority: String? get() = if ("://" in s) senza.substringAfter("://").substringBefore('/') else null
    val path: String? get() = if ("://" in s) senza.substringAfter("://").let { val i = it.indexOf('/'); if (i < 0) "" else dec(it.substring(i)) } else null
    val lastPathSegment: String? get() = path?.trimEnd('/')?.substringAfterLast('/')?.ifEmpty { null }
    val pathSegments: List<String> get() = (path ?: "").split('/').filter { it.isNotEmpty() }
    val encodedQuery: String? get() = s.substringBefore('#').substringAfter('?', "").ifEmpty { null }
    val query: String? get() = encodedQuery?.let { dec(it) }
    val encodedFragment: String? get() = s.substringAfter('#', "").ifEmpty { null }
    val fragment: String? get() = encodedFragment?.let { dec(it) }
    val queryParameterNames: Set<String> get() = (encodedQuery ?: "").split('&').filter { it.isNotEmpty() }.map { dec(it.substringBefore('=')) }.toSet()
    fun getQueryParameter(k: String): String? = (encodedQuery ?: "").split('&').firstOrNull { dec(it.substringBefore('=')) == k }?.let { dec(it.substringAfter('=', "").replace('+', ' ')) }
    fun buildUpon() = Builder(s)
    class Builder(private var b: String = "") { fun scheme(x: String): Builder { b = "$x:" + b.substringAfter(':', ""); return this }; fun authority(x: String): Builder { b = b.substringBefore(':') + "://$x"; return this }; fun path(x: String): Builder { b = b.trimEnd('/') + "/" + x.trimStart('/'); return this }; fun appendPath(x: String) = path(encode(x)); fun appendQueryParameter(k: String, v: String?): Builder { b += (if ('?' in b) "&" else "?") + encode(k) + "=" + encode(v); return this }; fun build() = parse(b) }
    companion object { val EMPTY = Uri(""); fun parse(s: String) = Uri(s); fun fromFile(f: java.io.File) = Uri("file://" + f.path)
        fun encode(s: String?): String { val o = StringBuilder(); for (b in (s ?: "").encodeToByteArray()) { val c = (b.toInt() and 255).toChar(); if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "_-!.~'()*") o.append(c) else o.append('%').append((b.toInt() and 255).toString(16).uppercase().padStart(2, '0')) }; return o.toString() }
        fun decode(s: String?) = dec(s ?: "")
        private fun dec(s: String): String { if ('%' !in s) return s; val o = ByteArray(s.length * 3); var n = 0; var i = 0; while (i < s.length) { val h = if (s[i] == '%' && i + 2 < s.length + 0) s.substring(i + 1, i + 3).toIntOrNull(16) else null; if (h != null) { o[n++] = h.toByte(); i += 3 } else { var j = i + 1; if (s[i].isHighSurrogate() && j < s.length) j++; for (b in s.substring(i, j).encodeToByteArray()) o[n++] = b; i = j } }; return o.decodeToString(0, n) } }
}
class Network(val interfaccia: String = "") { fun bindSocket(s: java.net.DatagramSocket) { if (interfaccia.isNotEmpty()) sistema.altro("lega", listOf(s, interfaccia)) }; fun getByName(h: String): java.net.InetAddress = java.net.InetAddress.getByName(h)
    override fun equals(other: Any?) = other is Network && other.interfaccia == interfaccia; override fun hashCode() = interfaccia.hashCode() }
class LinkProperties
class NetworkCapabilities(private val t: String) { companion object { const val TRANSPORT_CELLULAR = 0; const val TRANSPORT_WIFI = 1; const val TRANSPORT_ETHERNET = 3; const val TRANSPORT_VPN = 4; const val NET_CAPABILITY_INTERNET = 12; const val NET_CAPABILITY_VALIDATED = 16; const val NET_CAPABILITY_NOT_METERED = 11 }
    fun hasTransport(i: Int) = when (i) { 0 -> t == "cell"; 1 -> t == "wifi"; 3 -> t == "cavo"; else -> false }; fun hasCapability(i: Int) = t != "no"; val linkUpstreamBandwidthKbps = 0 }
class NetworkRequest(val tipo: Int) { class Builder { private var t = -1; fun addTransportType(i: Int): Builder { t = i; return this }; fun addCapability(i: Int): Builder = this; fun removeCapability(i: Int): Builder = this; fun build() = NetworkRequest(t) } }
class ConnectivityManager { open class NetworkCallback { open fun onAvailable(network: Network) {}; open fun onLost(network: Network) {}; open fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) {}; open fun onCapabilitiesChanged(network: Network, c: NetworkCapabilities) {} }
    private val n = Network(); private fun tipo() = sistema.altro("rete") as? String ?: "wifi"
    val activeNetwork: Network? get() = if (tipo() == "no") null else n
    fun getNetworkCapabilities(x: Network?): NetworkCapabilities? = if (x == null) null else NetworkCapabilities(tipo())
    val allNetworks: Array<Network> get() = arrayOf(n)
    private val cb = ArrayList<NetworkCallback>()
    fun registerDefaultNetworkCallback(c: NetworkCallback, h: android.os.Handler?) = registerDefaultNetworkCallback(c)
    fun registerDefaultNetworkCallback(c: NetworkCallback) { cb.add(c); if (cb.size == 1) sistema.altro("segui_rete", { ok: Boolean -> for (x in cb.toList()) if (ok) x.onAvailable(n) else x.onLost(n) }) }
    // una rete precisa (Wi-Fi, dati mobili): serve a usare le due insieme
    private val mie = HashMap<NetworkCallback, Any?>()
    fun registerNetworkCallback(r: NetworkRequest, c: NetworkCallback) = requestNetwork(r, c)
    fun requestNetwork(r: NetworkRequest, c: NetworkCallback) { mie[c] = sistema.altro("rete_precisa", listOf(r.tipo, { nome: String, ok: Boolean -> val n = Network(nome); if (ok) c.onAvailable(n) else c.onLost(n) })) }
    fun unregisterNetworkCallback(c: NetworkCallback) { if (!cb.remove(c)) mie.remove(c)?.let { sistema.altro("rete_precisa_via", it) } } }
