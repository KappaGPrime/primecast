package com.kappagprime.primebroadcaster

// MPEG-TS per l'invio SRT: video H.264 + audio AAC (ADTS), come lo fanno gli encoder IRL.
// Esce a pezzi di 7 pacchetti (1316 byte, la misura standard di SRT); a fine fotogramma il pezzo va
// via subito anche se non è pieno, così non resta niente fermo in attesa.
class TsMuxer(private val out: (ByteArray, Boolean) -> Unit) {
    companion object {
        private const val PID_PMT = 0x1000
        private const val PID_VIDEO = 0x100
        private const val PID_AUDIO = 0x101
        private const val CHUNK = 7 * 188
        private val SAMPLE_RATES = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)
    }

    private val cc = HashMap<Int, Int>()
    private var chunk = ByteArray(CHUNK)
    private var chunkLen = 0
    private var chunkKey = false
    private var audio = true
    private var sampleIndex = 3
    private var channels = 2
    private var sps: ByteArray? = null // con il prefisso 00 00 00 01
    private var pps: ByteArray? = null
    private var lastPsiUs = -1L

    fun setAudio(enabled: Boolean, sampleRate: Int = 48000, stereo: Boolean = true) {
        audio = enabled
        sampleIndex = SAMPLE_RATES.indexOf(sampleRate).let { if (it < 0) 3 else it }
        channels = if (stereo) 2 else 1
    }

    fun setVideoConfig(s: ByteArray, p: ByteArray) {
        sps = byteArrayOf(0, 0, 0, 1) + s
        pps = byteArrayOf(0, 0, 0, 1) + p
    }

    fun reset() {
        cc.clear()
        chunkLen = 0
        chunkKey = false
        lastPsiUs = -1L
    }

    // fotogramma H.264 in formato Annex B (con i prefissi 00 00 00 01), tempo in microsecondi
    fun video(frame: ByteArray, ptsUs: Long, key: Boolean) {
        if (key || lastPsiUs < 0 || ptsUs - lastPsiUs > 500_000) {
            writePsi()
            lastPsiUs = ptsUs
        }
        // AUD davanti a ogni fotogramma; SPS e PPS davanti ai fotogrammi chiave se non ci sono già
        var es = byteArrayOf(0, 0, 0, 1, 9, 0xF0.toByte())
        if (key && !hasNal(frame, 7)) {
            sps?.let { es += it }
            pps?.let { es += it }
        }
        es += frame
        val pts = pts90(ptsUs)
        val pes = pesHeader(0xE0, pts, 0) + es
        writePes(PID_VIDEO, pes, pcr = pts - 4500, key = key)
        flush()
    }

    // un fotogramma AAC grezzo (senza ADTS)
    fun audio(aac: ByteArray, ptsUs: Long) {
        if (!audio) return
        val len = aac.size + 7
        val adts = byteArrayOf(
            0xFF.toByte(), 0xF1.toByte(),
            ((1 shl 6) or (sampleIndex shl 2) or (channels shr 2)).toByte(),
            (((channels and 3) shl 6) or (len shr 11)).toByte(),
            ((len shr 3) and 0xFF).toByte(),
            (((len and 7) shl 5) or 0x1F).toByte(),
            0xFC.toByte(),
        )
        val pes = pesHeader(0xC0, pts90(ptsUs), adts.size + aac.size) + adts + aac
        writePes(PID_AUDIO, pes, pcr = null, key = false)
        flush()
    }

    // «fine diretta» per la VPS (pacchetto sul PID 0x1FFE, che i lettori ignorano): chiude subito verso Twitch
    fun endMarker() {
        val p = ByteArray(188) { 0xFF.toByte() }
        p[0] = 0x47
        p[1] = (0x40 or (0x1FFE shr 8)).toByte()
        p[2] = 0xFE.toByte()
        p[3] = (0x10 or nextCc(0x1FFE)).toByte()
        val m = "PRIMEBROADCASTER-FINE".toByteArray()
        System.arraycopy(m, 0, p, 4, m.size)
        emit(p, false)
        flush()
    }

    // 1,4 s di margine: il PCR (un po' prima del PTS) non va mai sotto zero
    private fun pts90(us: Long) = ((us + 1_400_000L) * 9 / 100) and 0x1FFFFFFFFL

    private fun hasNal(b: ByteArray, type: Int): Boolean {
        var i = 0
        while (i + 3 < b.size) {
            if (b[i].toInt() == 0 && b[i + 1].toInt() == 0 && b[i + 2].toInt() == 1) {
                if ((b[i + 3].toInt() and 0x1F) == type) return true
                i += 3
            } else i++
        }
        return false
    }

    private fun pesHeader(streamId: Int, pts: Long, payload: Int): ByteArray {
        // lunghezza 0 per il video (fotogrammi grandi), esatta per l'audio
        val len = if (streamId == 0xE0) 0 else (payload + 8).coerceAtMost(0xFFFF)
        return byteArrayOf(
            0, 0, 1, streamId.toByte(), (len shr 8).toByte(), len.toByte(),
            0x84.toByte(), 0x80.toByte(), 5,
            (0x21 or ((pts shr 29).toInt() and 0x0E)).toByte(),
            (pts shr 22).toByte(),
            (((pts shr 14).toInt() and 0xFE) or 1).toByte(),
            (pts shr 7).toByte(),
            (((pts shl 1).toInt() and 0xFE) or 1).toByte(),
        )
    }

    private fun nextCc(pid: Int): Int {
        val v = cc[pid] ?: 0
        cc[pid] = (v + 1) and 0x0F
        return v
    }

    private fun writePes(pid: Int, pes: ByteArray, pcr: Long?, key: Boolean) {
        var pos = 0
        var first = true
        while (pos < pes.size) {
            val p = ByteArray(188) { 0xFF.toByte() }
            p[0] = 0x47
            p[1] = ((if (first) 0x40 else 0) or (pid shr 8)).toByte()
            p[2] = pid.toByte()
            // campo di adattamento: PCR e «si può partire da qui» sul primo pacchetto, riempimento sull'ultimo
            var afBody: ByteArray? = null
            if (first && (pcr != null || key)) {
                afBody = if (pcr != null) {
                    val b = pcr and 0x1FFFFFFFFL
                    byteArrayOf(
                        ((if (key) 0x40 else 0) or 0x10).toByte(),
                        (b shr 25).toByte(), (b shr 17).toByte(), (b shr 9).toByte(), (b shr 1).toByte(),
                        (((b and 1).toInt() shl 7) or 0x7E).toByte(), 0,
                    )
                } else byteArrayOf(0x40)
            }
            val remaining = pes.size - pos
            val room = 184 - (afBody?.let { 1 + it.size } ?: 0)
            if (remaining < room) {
                // non basta a riempire il pacchetto: il campo di adattamento si allunga con 0xFF
                val stuff = room - remaining
                afBody = if (afBody == null) {
                    if (stuff == 1) ByteArray(0) else ByteArray(stuff - 1) { 0xFF.toByte() }.also { it[0] = 0 }
                } else afBody + ByteArray(stuff) { 0xFF.toByte() }
            }
            var o = 4
            if (afBody != null) {
                p[3] = (0x30 or nextCc(pid)).toByte()
                p[4] = afBody.size.toByte()
                System.arraycopy(afBody, 0, p, 5, afBody.size)
                o = 5 + afBody.size
            } else {
                p[3] = (0x10 or nextCc(pid)).toByte()
            }
            val n = minOf(188 - o, remaining)
            System.arraycopy(pes, pos, p, o, n)
            pos += n
            emit(p, key && first)
            first = false
        }
    }

    private fun writePsi() {
        val pat = section(0x00, byteArrayOf(0, 1, 0xC1.toByte(), 0, 0, 0, 1, (0xE0 or (PID_PMT shr 8)).toByte(), PID_PMT.toByte()))
        val streams = mutableListOf<Byte>()
        streams += listOf(0x1B, 0xE0 or (PID_VIDEO shr 8), PID_VIDEO and 0xFF, 0xF0, 0).map { it.toByte() }
        if (audio) streams += listOf(0x0F, 0xE0 or (PID_AUDIO shr 8), PID_AUDIO and 0xFF, 0xF0, 0).map { it.toByte() }
        val pmt = section(
            0x02,
            byteArrayOf(0, 1, 0xC1.toByte(), 0, 0, (0xE0 or (PID_VIDEO shr 8)).toByte(), PID_VIDEO.toByte(), 0xF0.toByte(), 0) +
                streams.toByteArray(),
        )
        psiPacket(0, pat)
        psiPacket(PID_PMT, pmt)
    }

    // tabella con lunghezza e CRC: table_id + [0xB0|lunghezza] + corpo + CRC32
    private fun section(tableId: Int, body: ByteArray): ByteArray {
        val len = body.size + 4
        val s = byteArrayOf(tableId.toByte(), (0xB0 or (len shr 8)).toByte(), len.toByte()) + body
        val crc = crc32(s)
        return s + byteArrayOf((crc shr 24).toByte(), (crc shr 16).toByte(), (crc shr 8).toByte(), crc.toByte())
    }

    private fun psiPacket(pid: Int, sec: ByteArray) {
        val p = ByteArray(188) { 0xFF.toByte() }
        p[0] = 0x47
        p[1] = (0x40 or (pid shr 8)).toByte()
        p[2] = pid.toByte()
        p[3] = (0x10 or nextCc(pid)).toByte()
        p[4] = 0 // pointer field
        System.arraycopy(sec, 0, p, 5, sec.size)
        emit(p, false)
    }

    private fun crc32(b: ByteArray): Int {
        var crc = -1
        for (x in b) {
            crc = crc xor ((x.toInt() and 0xFF) shl 24)
            repeat(8) { crc = if (crc and 0x80000000.toInt() != 0) (crc shl 1) xor 0x04C11DB7 else crc shl 1 }
        }
        return crc
    }

    private fun emit(p: ByteArray, key: Boolean) {
        if (chunkLen == 0) chunkKey = key
        System.arraycopy(p, 0, chunk, chunkLen, 188)
        chunkLen += 188
        if (chunkLen == CHUNK) flush()
    }

    private fun flush() {
        if (chunkLen == 0) return
        out(chunk.copyOf(chunkLen), chunkKey)
        chunkLen = 0
        chunkKey = false
    }
}
