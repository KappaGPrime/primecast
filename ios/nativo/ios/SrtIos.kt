@file:OptIn(ExperimentalForeignApi::class)
package pb.ios

import java.io.IOException
import kotlinx.cinterop.*
import pb.csrt.*
import pb.ponte.*
import platform.posix.*

class SrtIos : PresaSrt {
    companion object { private val acceso by lazy { srt_startup() } }
    private val s = run { acceso; srt_create_socket() }
    private fun err() = srt_getlasterror_str()?.toKString() ?: "SRT"
    override fun opzione(nome: String, v: Any) { val o = when (nome) { "TRANSTYPE" -> SRTO_TRANSTYPE; "PAYLOADSIZE" -> SRTO_PAYLOADSIZE; "LATENCY" -> SRTO_LATENCY; "STREAMID" -> SRTO_STREAMID; "PASSPHRASE" -> SRTO_PASSPHRASE; "PBKEYLEN" -> SRTO_PBKEYLEN; "CONNTIMEO" -> SRTO_CONNTIMEO; "PEERIDLETIMEO" -> SRTO_PEERIDLETIMEO; "MAXBW" -> SRTO_MAXBW; "INPUTBW" -> SRTO_INPUTBW; "OHEADBW" -> SRTO_OHEADBW; else -> throw IOException("opzione $nome") }
        val r = memScoped { when (v) { is String -> if (o == SRTO_TRANSTYPE) { val x = alloc<IntVar>(); x.value = if (v == "FILE") 1 else 0; srt_setsockflag(s, o, x.ptr, 4) } else { val b = v.encodeToByteArray(); if (b.isEmpty()) 0 else b.usePinned { srt_setsockflag(s, o, it.addressOf(0), b.size) } }; is Long -> { val x = alloc<LongVar>(); x.value = v; srt_setsockflag(s, o, x.ptr, 8) }; is Int -> if (o == SRTO_MAXBW || o == SRTO_INPUTBW) { val x = alloc<LongVar>(); x.value = v.toLong(); srt_setsockflag(s, o, x.ptr, 8) } else { val x = alloc<IntVar>(); x.value = v; srt_setsockflag(s, o, x.ptr, 4) }; else -> throw IOException("opzione $nome") } }
        if (r != 0) throw IOException("SRT $nome: ${err()}") }
    override fun collega(host: String, porta: Int) { val a = java.net.InetAddress.getByName(host); val r = java.net.indirizzo(a, porta, false) { p, n -> srt_connect(s, p.reinterpret(), n.toInt()) }; if (r != 0) throw IOException(err()) }
    override fun manda(b: ByteArray): Int { val r = b.usePinned { srt_sendmsg(s, it.addressOf(0), b.size, -1, 1) }; if (r < 0) throw IOException(err()); return r }
    override fun stato(): StatoSrt = memScoped { val x = alloc<SRT_TRACEBSTATS>(); if (srt_bstats(s, x.ptr, 1) != 0) throw IOException(err()); StatoSrt(x.pktSent, x.pktSndLoss, x.msSndBuf, x.msRTT) }
    override fun chiudi() { srt_close(s) }
}
