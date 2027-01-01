package android.util

import pb.ponte.sistema

object Log {
    fun d(t: String, m: String, e: Throwable? = null): Int { sistema.registro("D", t, m + (e?.let { "\n" + it.stackTraceToString() } ?: "")); return 0 }
    fun i(t: String, m: String, e: Throwable? = null): Int { sistema.registro("I", t, m + (e?.let { "\n" + it.stackTraceToString() } ?: "")); return 0 }
    fun v(t: String, m: String, e: Throwable? = null): Int = 0
    fun w(t: String, m: String, e: Throwable? = null): Int { sistema.registro("W", t, m + (e?.let { "\n" + it.stackTraceToString() } ?: "")); return 0 }
    fun w(t: String, e: Throwable): Int = w(t, "", e)
    fun e(t: String, m: String, e: Throwable? = null): Int { sistema.registro("E", t, m + (e?.let { "\n" + it.stackTraceToString() } ?: "")); return 0 }
    fun getStackTraceString(e: Throwable?) = e?.stackTraceToString() ?: ""
}
class DisplayMetrics { var density = 1f; var scaledDensity = 1f; var densityDpi = 160; var widthPixels = 0; var heightPixels = 0 }
class TypedValue { var resourceId = 0; var data = 0
    companion object { const val COMPLEX_UNIT_PX = 0; const val COMPLEX_UNIT_DIP = 1; const val COMPLEX_UNIT_SP = 2
        fun applyDimension(u: Int, v: Float, m: DisplayMetrics) = when (u) { COMPLEX_UNIT_DIP -> v * m.density; COMPLEX_UNIT_SP -> v * m.scaledDensity; else -> v } } }
class Size(val width: Int, val height: Int) { override fun toString() = "${width}x$height"; override fun equals(other: Any?) = other is Size && other.width == width && other.height == height; override fun hashCode() = width * 31 + height }
class Rational(val numerator: Int, val denominator: Int)
class Range<T : Comparable<T>>(val lower: T, val upper: T) { fun contains(v: T) = v >= lower && v <= upper; fun clamp(v: T) = if (v < lower) lower else if (v > upper) upper else v }
// Attributi di una vista nell'XML (con lo stile già sciolto)
class AttributeSet(val v: Map<String, String>) { operator fun get(k: String) = v[k] }
class SparseArray<T> { private val m = HashMap<Int, T>(); fun get(k: Int): T? = m[k]; fun put(k: Int, v: T) { m[k] = v }; fun remove(k: Int) { m.remove(k) }; fun size() = m.size; fun clear() = m.clear() }
open class LruCache<K : Any, V : Any>(val max: Int) {
    private val m = LinkedHashMap<K, V>(); private var tot = 0
    open fun sizeOf(k: K, v: V) = 1
    fun get(k: K): V? = synchronized(this) { m.remove(k)?.also { m[k] = it } }
    fun put(k: K, v: V): V? = synchronized(this) { val o = m.remove(k); if (o != null) tot -= sizeOf(k, o); m[k] = v; tot += sizeOf(k, v); while (tot > max && m.isNotEmpty()) { val e = m.keys.first(); val x = m.remove(e)!!; tot -= sizeOf(e, x) }; o }
    fun evictAll() = synchronized(this) { m.clear(); tot = 0 }
}
object Base64 {
    const val DEFAULT = 0; const val NO_PADDING = 1; const val NO_WRAP = 2; const val URL_SAFE = 8
    private const val A = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    fun encodeToString(b: ByteArray, o: Int, n: Int, f: Int) = encodeToString(b.copyOfRange(o, o + n), f)
    fun encodeToString(b: ByteArray, f: Int): String {
        val o = StringBuilder((b.size + 2) / 3 * 4); var i = 0
        while (i < b.size) {
            val x = (b[i].toInt() and 255 shl 16) or ((if (i + 1 < b.size) b[i + 1].toInt() and 255 else 0) shl 8) or (if (i + 2 < b.size) b[i + 2].toInt() and 255 else 0)
            val n = minOf(3, b.size - i)
            for (k in 0..3) if (k <= n) { val c = A[(x shr (18 - 6 * k)) and 63]; o.append(if (f and URL_SAFE != 0) (if (c == '+') '-' else if (c == '/') '_' else c) else c) } else if (f and NO_PADDING == 0) o.append('=')
            i += 3
        }
        if (f and NO_WRAP == 0) o.append('\n')
        return o.toString()
    }
    fun encode(b: ByteArray, f: Int) = encodeToString(b, f).encodeToByteArray()
    fun decode(s: String, f: Int): ByteArray {
        val o = ByteArray(s.length * 3 / 4 + 3); var n = 0; var acc = 0; var bit = 0
        for (c in s) { val v = when (c) { in 'A'..'Z' -> c - 'A'; in 'a'..'z' -> c - 'a' + 26; in '0'..'9' -> c - '0' + 52; '+', '-' -> 62; '/', '_' -> 63; '=', '\n', '\r', ' ' -> continue; else -> throw IllegalArgumentException("bad base-64") }
            acc = (acc shl 6) or v; bit += 6; if (bit >= 8) { bit -= 8; o[n++] = (acc shr bit).toByte() } }
        return o.copyOf(n)
    }
    fun decode(b: ByteArray, f: Int) = decode(b.decodeToString(), f)
}
open class Property<T, V>(val name: String)
