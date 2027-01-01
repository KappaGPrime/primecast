package okio
class ByteString(val d: ByteArray) { val size get() = d.size; fun toByteArray() = d.copyOf(); operator fun get(i: Int) = d[i]; fun utf8() = d.decodeToString(); fun substring(a: Int, b: Int = d.size) = ByteString(d.copyOfRange(a, b))
    companion object { fun ByteArray.toByteString() = ByteString(copyOf()); fun ByteArray.toByteString(o: Int, n: Int) = ByteString(copyOfRange(o, o + n)) } }
