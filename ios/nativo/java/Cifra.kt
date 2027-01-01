@file:OptIn(ExperimentalForeignApi::class)
package javax.crypto
import kotlinx.cinterop.*
import pb.csrt.*
open class AEADBadTagException(m: String? = null) : java.security.GeneralSecurityException(m)
// AES-GCM come quello di Android (in coda ai dati i 16 byte di controllo), con mbedTLS
class Cipher private constructor() {
    private var m = 0; private lateinit var k: ByteArray; private lateinit var iv: ByteArray
    fun init(modo: Int, c: javax.crypto.spec.SecretKeySpec, p: javax.crypto.spec.GCMParameterSpec) { m = modo; k = c.b; iv = p.iv }
    fun doFinal(d: ByteArray): ByteArray = memScoped {
        val x = alloc<mbedtls_gcm_context>(); mbedtls_gcm_init(x.ptr)
        fun ByteArray.u() = (if (isEmpty()) ByteArray(1) else this).toUByteArray().refTo(0)
        try {
            if (mbedtls_gcm_setkey(x.ptr, MBEDTLS_CIPHER_ID_AES, k.u(), (k.size * 8).convert()) != 0) throw java.security.GeneralSecurityException("chiave")
            if (m == ENCRYPT_MODE) {
                val o = UByteArray(d.size + 16); val r = o.usePinned { q -> mbedtls_gcm_crypt_and_tag(x.ptr, MBEDTLS_GCM_ENCRYPT, d.size.convert(), iv.u(), iv.size.convert(), null, 0u, d.u(), q.addressOf(0), 16u, q.addressOf(d.size)) }
                if (r != 0) throw java.security.GeneralSecurityException("gcm $r"); o.toByteArray()
            } else {
                val n = d.size - 16; if (n < 0) throw AEADBadTagException("corto"); val o = UByteArray(maxOf(1, n)); val i = d.toUByteArray()
                val r = i.usePinned { p -> o.usePinned { q -> mbedtls_gcm_auth_decrypt(x.ptr, n.convert(), iv.u(), iv.size.convert(), null, 0u, p.addressOf(n), 16u, p.addressOf(0), q.addressOf(0)) } }
                if (r != 0) throw AEADBadTagException("controllo non valido"); o.toByteArray().copyOf(n)
            }
        } finally { mbedtls_gcm_free(x.ptr) }
    }
    companion object { const val ENCRYPT_MODE = 1; const val DECRYPT_MODE = 2; fun getInstance(s: String) = Cipher() }
}
