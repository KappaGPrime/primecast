package io.github.thibaultbee.srtdroid.core.models
import io.github.thibaultbee.srtdroid.core.enums.*
import pb.ponte.*
// Stessa libreria SRT di Android (libsrt), chiamata attraverso il ponte
class SrtSocket { private val p = motore?.srt() ?: throw java.io.IOException("SRT non disponibile")
    fun setSockFlag(o: SockOpt, v: Any) = p.opzione(o.name, if (v is Transtype) v.name else v)
    fun connect(h: String, porta: Int) = p.collega(h, porta)
    fun send(b: ByteArray): Int = p.manda(b)
    fun bstats(azzera: Boolean): StatoSrt = p.stato()
    fun close() = p.chiudi() }
