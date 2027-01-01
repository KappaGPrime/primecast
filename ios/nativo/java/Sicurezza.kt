@file:OptIn(ExperimentalForeignApi::class)
package java.security
import kotlinx.cinterop.*
import platform.CoreCrypto.*
import platform.Security.*
class SecureRandom { fun nextBytes(b: ByteArray) { if (b.isNotEmpty()) b.usePinned { SecRandomCopyBytes(kSecRandomDefault, b.size.convert(), it.addressOf(0)) } }
    fun nextInt(): Int { val b = ByteArray(4); nextBytes(b); return (b[0].toInt() shl 24) or ((b[1].toInt() and 255) shl 16) or ((b[2].toInt() and 255) shl 8) or (b[3].toInt() and 255) }
    fun nextInt(n: Int): Int { val max = Int.MAX_VALUE - Int.MAX_VALUE % n; while (true) { val v = nextInt() and Int.MAX_VALUE; if (v < max) return v % n } } }
class MessageDigest private constructor(private val a: String) { private val d = java.io.ByteArrayOutputStream(); fun update(b: ByteArray) = d.write(b)
    fun digest(): ByteArray { val x = d.toByteArray(); d.reset(); return digest(x) }
    fun digest(b: ByteArray): ByteArray { val s = d.toByteArray() + b; d.reset(); val o = UByteArray(when (a) { "SHA-256" -> 32; "SHA-1" -> 20; "MD5" -> 16; else -> throw IllegalArgumentException(a) }); val i = if (s.isEmpty()) ByteArray(1) else s
        i.usePinned { p -> o.usePinned { q -> when (a) { "SHA-256" -> CC_SHA256(p.addressOf(0), s.size.convert(), q.addressOf(0)); "SHA-1" -> CC_SHA1(p.addressOf(0), s.size.convert(), q.addressOf(0)); else -> CC_MD5(p.addressOf(0), s.size.convert(), q.addressOf(0)) } } }; return o.toByteArray() }
    companion object { fun getInstance(a: String) = MessageDigest(a) } }
open class GeneralSecurityException(m: String? = null) : Exception(m)
