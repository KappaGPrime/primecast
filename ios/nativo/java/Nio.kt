package java.nio

class ByteOrder private constructor(val n: String) { companion object { val BIG_ENDIAN = ByteOrder("B"); val LITTLE_ENDIAN = ByteOrder("L"); fun nativeOrder() = LITTLE_ENDIAN } }
abstract class Buffer(protected val cap: Int) {
    protected var p = 0; protected var l = cap
    fun position() = p; fun limit() = l; fun capacity() = cap; fun remaining() = l - p; fun hasRemaining() = p < l
    open fun position(n: Int): Buffer { p = n; return this }; open fun limit(n: Int): Buffer { l = n; if (p > l) p = l; return this }
    open fun rewind(): Buffer { p = 0; return this }; open fun clear(): Buffer { p = 0; l = cap; return this }; open fun flip(): Buffer { l = p; p = 0; return this }
}
class ByteBuffer private constructor(private val d: ByteArray) : Buffer(d.size) {
    private var g = true
    fun array() = d; fun order(o: ByteOrder): ByteBuffer { g = o === ByteOrder.BIG_ENDIAN; return this }; fun order() = if (g) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN; fun arrayOffset() = 0; fun hasArray() = true
    fun put(b: Byte): ByteBuffer { d[p++] = b; return this }; fun put(i: Int, b: Byte): ByteBuffer { d[i] = b; return this }
    fun put(b: ByteArray): ByteBuffer = put(b, 0, b.size); fun put(b: ByteArray, o: Int, n: Int): ByteBuffer { b.copyInto(d, p, o, o + n); p += n; return this }
    fun put(b: ByteBuffer): ByteBuffer { val n = b.remaining(); put(b.d, b.p, n); b.p += n; return this }
    private fun m(v: Long, n: Int): ByteBuffer { for (k in 0 until n) d[p + k] = (v ushr (8 * (if (g) n - 1 - k else k))).toByte(); p += n; return this }
    private fun q(i: Int, n: Int): Long { var v = 0L; for (k in 0 until n) v = v or ((d[i + k].toLong() and 255) shl (8 * (if (g) n - 1 - k else k))); return v }
    fun putShort(v: Short) = m(v.toLong(), 2); fun putInt(v: Int) = m(v.toLong(), 4); fun putLong(v: Long) = m(v, 8); fun putFloat(v: Float) = m(v.toRawBits().toLong(), 4); fun putDouble(v: Double) = m(v.toRawBits(), 8)
    fun putInt(i: Int, v: Int): ByteBuffer { val s = p; p = i; m(v.toLong(), 4); p = s; return this }
    fun get() = d[p++]; fun get(i: Int) = d[i]; fun get(b: ByteArray): ByteBuffer = get(b, 0, b.size); fun get(b: ByteArray, o: Int, n: Int): ByteBuffer { d.copyInto(b, o, p, p + n); p += n; return this }
    private fun u(n: Int): Long { val v = q(p, n); p += n; return v }
    fun getShort() = u(2).toShort(); fun getInt() = u(4).toInt(); fun getLong() = u(8); fun getFloat() = Float.fromBits(u(4).toInt()); fun getShort(i: Int) = q(i, 2).toShort(); fun getInt(i: Int) = q(i, 4).toInt(); fun getLong(i: Int) = q(i, 8)
    val short: Short get() = getShort(); val int: Int get() = getInt(); val long: Long get() = getLong()
    override fun position(n: Int): ByteBuffer { p = n; return this }; override fun limit(n: Int): ByteBuffer { super.limit(n); return this }; override fun rewind(): ByteBuffer { p = 0; return this }; override fun clear(): ByteBuffer { super.clear(); return this }; override fun flip(): ByteBuffer { super.flip(); return this }
    fun duplicate() = ByteBuffer(d).also { it.p = p; it.l = l; it.g = g }; fun slice() = wrap(d.copyOfRange(p, l))
    fun asFloatBuffer() = FloatBuffer.allocate(remaining() / 4); fun asShortBuffer(): ShortBuffer = ShortBuffer(ShortArray(remaining() / 2) { q(p + it * 2, 2).toShort() })
    companion object { fun wrap(b: ByteArray) = ByteBuffer(b); fun wrap(b: ByteArray, o: Int, n: Int) = ByteBuffer(b).also { it.p = o; it.l = o + n }; fun allocate(n: Int) = ByteBuffer(ByteArray(n)); fun allocateDirect(n: Int) = allocate(n) }
}
class ShortBuffer(private val d: ShortArray) : Buffer(d.size) { fun get() = d[p++]; fun get(i: Int) = d[i]; fun get(b: ShortArray): ShortBuffer { d.copyInto(b, 0, p, p + b.size); p += b.size; return this }; fun array() = d; companion object { fun wrap(b: ShortArray) = ShortBuffer(b) } }
class FloatBuffer private constructor(private val d: FloatArray) : Buffer(d.size) {
    fun put(v: Float): FloatBuffer { d[p++] = v; return this }; fun put(i: Int, v: Float): FloatBuffer { d[i] = v; return this }; fun put(b: FloatArray): FloatBuffer { b.copyInto(d, p); p += b.size; return this }; fun put(b: FloatArray, o: Int, n: Int): FloatBuffer { b.copyInto(d, p, o, o + n); p += n; return this }
    fun get() = d[p++]; fun get(i: Int) = d[i]; fun get(b: FloatArray): FloatBuffer { d.copyInto(b, 0, p, p + b.size); p += b.size; return this }; fun array() = d
    override fun position(n: Int): FloatBuffer { p = n; return this }; override fun rewind(): FloatBuffer { p = 0; return this }; override fun clear(): FloatBuffer { super.clear(); return this }
    companion object { fun allocate(n: Int) = FloatBuffer(FloatArray(n)); fun wrap(b: FloatArray) = FloatBuffer(b) }
}
