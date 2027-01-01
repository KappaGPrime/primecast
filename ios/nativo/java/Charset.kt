package java.nio.charset
class Charset(val nome: String) { fun name() = nome; companion object { fun forName(n: String) = Charset(n.uppercase()) } }
object StandardCharsets { val UTF_8 get() = Charsets.UTF_8; val US_ASCII get() = Charsets.US_ASCII; val ISO_8859_1 get() = Charsets.ISO_8859_1 }
