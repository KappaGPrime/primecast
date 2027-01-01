package javax.net.ssl
abstract class SSLSocket : java.net.Socket() { open fun startHandshake() {} }
open class SSLSocketFactory { fun createSocket(): java.net.Socket = java.net.PresaTls(); companion object { fun getDefault() = SSLSocketFactory() } }
