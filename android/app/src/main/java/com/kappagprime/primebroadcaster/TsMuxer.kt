package com.kappagprime.primebroadcaster

import java.io.ByteArrayOutputStream

// Impacchettatore MPEG-TS minimo: un programma con un video (H.264 o HEVC) e un audio (AAC con ADTS).
// Ogni fotogramma diventa una sequenza di pacchetti da 188 byte passata a [output].
class TsMuxer(private val hevc: Boolean, private val output: (ByteArray) -> Unit) {
    companion object {
        private const val PACKET = 188
        private const val PID_PMT = 0x1000
        private const val PID_VIDEO = 0x100
        private const val PID_AUDIO = 0x101
        private const val PSI_INTERVAL_90K = 90_000L / 2 // tabelle almeno ogni mezzo secondo

        private val AUD_AVC = byteArrayOf(0, 0, 0, 1, 0x09, 0xF0.toByte())
        private val AUD_HEVC = byteArrayOf(0, 0, 0, 1, 0x46, 0x01, 0x50)

        private val CRC_TABLE = IntArray(256).also { t ->
            for (i in 0 until 256) {
                var c = i shl 24
                repeat(8) { c = if (c and 0x80000000.toInt() != 0) (c shl 1) xor 0x04C11DB7 else c shl 1 }
                t[i] = c
            }
        }

        fun crc32(data: ByteArray, from: Int, to: Int): Int {
            var crc = -1
            for (i in from until to) {
                crc = (crc shl 8) xor CRC_TABLE[((crc ushr 24) xor (data[i].toInt() and 0xFF)) and 0xFF]
            }
            return crc
        }
    }

    private val cc = IntArray(0x2000)
    private var lastPsi = Long.MIN_VALUE
    private var videoConfig: ByteArray? = null
    private val out = ByteArrayOutputStream(256 * 1024)
    private val pkt = ByteArray(PACKET)

    // Intestazioni del codec (SPS/PPS, o VPS/SPS/PPS per HEVC): vanno ripetute a ogni fotogramma chiave.
    @Synchronized
    fun setVideoConfig(config: ByteArray) {
        videoConfig = config
    }

    @Synchronized
    fun writeVideo(data: ByteArray, pts90k: Long, keyFrame: Boolean) {
        out.reset()
        if (keyFrame || pts90k - lastPsi >= PSI_INTERVAL_90K || lastPsi == Long.MIN_VALUE) {
            writePsi()
            lastPsi = pts90k
        }
        val es = ByteArrayOutputStream(data.size + 128)
        es.write(if (hevc) AUD_HEVC else AUD_AVC)
        val config = videoConfig
        if (keyFrame && config != null && !startsWithParameterSets(data)) es.write(config)
        es.write(data)
        val pes = pesHeader(0xE0, pts90k, 0) + es.toByteArray()
        writePes(PID_VIDEO, pes, pcr = pts90k - 9_000, randomAccess = keyFrame)
        output(out.toByteArray())
    }

    @Synchronized
    fun writeAudio(aac: ByteArray, pts90k: Long, sampleRate: Int, channels: Int) {
        out.reset()
        if (lastPsi == Long.MIN_VALUE) {
            writePsi()
            lastPsi = pts90k
        }
        val frame = adts(aac, sampleRate, channels) + aac
        val pes = pesHeader(0xC0, pts90k, frame.size) + frame
        writePes(PID_AUDIO, pes, pcr = null, randomAccess = true)
        output(out.toByteArray())
    }

    private fun startsWithParameterSets(data: ByteArray): Boolean {
        val type = firstNalType(data) ?: return false
        return if (hevc) type == 32 || type == 33 else type == 7
    }

    private fun firstNalType(data: ByteArray): Int? {
        var i = 0
        while (i + 3 < data.size) {
            if (data[i].toInt() == 0 && data[i + 1].toInt() == 0) {
                val start = when {
                    data[i + 2].toInt() == 1 -> i + 3
                    data[i + 2].toInt() == 0 && data[i + 3].toInt() == 1 -> i + 4
                    else -> -1
                }
                if (start in 0 until data.size) {
                    val b = data[start].toInt() and 0xFF
                    return if (hevc) (b shr 1) and 0x3F else b and 0x1F
                }
            }
            i++
        }
        return null
    }

    private fun pesHeader(streamId: Int, pts: Long, payloadSize: Int): ByteArray {
        val h = ByteArray(14)
        h[0] = 0; h[1] = 0; h[2] = 1; h[3] = streamId.toByte()
        // Per il video la lunghezza resta 0 (illimitata), come permette lo standard.
        val len = if (streamId == 0xE0) 0 else (3 + 5 + payloadSize).let { if (it > 0xFFFF) 0 else it }
        h[4] = (len shr 8).toByte(); h[5] = len.toByte()
        h[6] = 0x80.toByte()  // '10' + nessun flag
        h[7] = 0x80.toByte()  // solo PTS
        h[8] = 5
        writeTimestamp(h, 9, 0x2, pts)
        return h
    }

    private fun writeTimestamp(b: ByteArray, at: Int, prefix: Int, ts: Long) {
        val t = ts and 0x1FFFFFFFFL
        b[at] = ((prefix shl 4) or (((t shr 30) and 0x07).toInt() shl 1) or 1).toByte()
        val mid = ((t shr 15) and 0x7FFF).toInt()
        b[at + 1] = (mid shr 7).toByte()
        b[at + 2] = ((mid shl 1) or 1).toByte()
        val low = (t and 0x7FFF).toInt()
        b[at + 3] = (low shr 7).toByte()
        b[at + 4] = ((low shl 1) or 1).toByte()
    }

    private fun adts(aac: ByteArray, sampleRate: Int, channels: Int): ByteArray {
        val freqIndex = when (sampleRate) {
            96000 -> 0; 88200 -> 1; 64000 -> 2; 48000 -> 3; 44100 -> 4; 32000 -> 5
            24000 -> 6; 22050 -> 7; 16000 -> 8; 12000 -> 9; 11025 -> 10; 8000 -> 11; else -> 3
        }
        val len = aac.size + 7
        val h = ByteArray(7)
        h[0] = 0xFF.toByte()
        h[1] = 0xF1.toByte() // MPEG-4, nessun CRC
        h[2] = (((2 - 1) shl 6) or (freqIndex shl 2) or ((channels shr 2) and 1)).toByte() // AAC LC
        h[3] = (((channels and 3) shl 6) or ((len shr 11) and 0x03)).toByte()
        h[4] = ((len shr 3) and 0xFF).toByte()
        h[5] = (((len and 7) shl 5) or 0x1F).toByte()
        h[6] = 0xFC.toByte()
        return h
    }

    private fun writePes(pid: Int, pes: ByteArray, pcr: Long?, randomAccess: Boolean) {
        var pos = 0
        var first = true
        while (pos < pes.size) {
            java.util.Arrays.fill(pkt, 0xFF.toByte())
            pkt[0] = 0x47
            pkt[1] = ((if (first) 0x40 else 0) or ((pid shr 8) and 0x1F)).toByte()
            pkt[2] = pid.toByte()

            // Campo di adattamento: PCR e accesso casuale sul primo pacchetto, riempimento sull'ultimo.
            val wantPcr = first && pcr != null
            val wantRa = first && randomAccess
            val fields = if (wantPcr || wantRa) 1 + (if (wantPcr) 6 else 0) else 0
            val minAf = if (fields > 0) 1 + fields else 0
            val payload = minOf(PACKET - 4 - minAf, pes.size - pos)
            val afTotal = PACKET - 4 - payload // byte del campo di adattamento, lunghezza compresa

            pkt[3] = ((if (afTotal > 0) 0x30 else 0x10) or (cc[pid] and 0x0F)).toByte()
            cc[pid] = (cc[pid] + 1) and 0x0F

            if (afTotal > 0) {
                val afLength = afTotal - 1
                pkt[4] = afLength.toByte()
                if (afLength > 0) {
                    var flags = 0
                    if (wantRa) flags = flags or 0x40
                    if (wantPcr) flags = flags or 0x10
                    pkt[5] = flags.toByte()
                    if (wantPcr) {
                        val base = pcr!!.coerceAtLeast(0) and 0x1FFFFFFFFL
                        pkt[6] = (base shr 25).toByte()
                        pkt[7] = (base shr 17).toByte()
                        pkt[8] = (base shr 9).toByte()
                        pkt[9] = (base shr 1).toByte()
                        pkt[10] = (((base and 1).toInt() shl 7) or 0x7E).toByte()
                        pkt[11] = 0
                    }
                    // il resto del campo resta a 0xFF (riempimento)
                }
            }
            System.arraycopy(pes, pos, pkt, PACKET - payload, payload)
            pos += payload
            out.write(pkt)
            first = false
        }
    }

    private fun writePsi() {
        // PAT
        val pat = byteArrayOf(
            0x00, 0xB0.toByte(), 0x0D, 0x00, 0x01, 0xC1.toByte(), 0x00, 0x00,
            0x00, 0x01, (0xE0 or (PID_PMT shr 8)).toByte(), PID_PMT.toByte(), 0, 0, 0, 0
        )
        writeSection(0, pat)

        // PMT
        val videoType = if (hevc) 0x24 else 0x1B
        val pmt = byteArrayOf(
            0x02, 0xB0.toByte(), 0x17, 0x00, 0x01, 0xC1.toByte(), 0x00, 0x00,
            (0xE0 or (PID_VIDEO shr 8)).toByte(), PID_VIDEO.toByte(), 0xF0.toByte(), 0x00,
            videoType.toByte(), (0xE0 or (PID_VIDEO shr 8)).toByte(), PID_VIDEO.toByte(), 0xF0.toByte(), 0x00,
            0x0F, (0xE0 or (PID_AUDIO shr 8)).toByte(), PID_AUDIO.toByte(), 0xF0.toByte(), 0x00,
            0, 0, 0, 0
        )
        writeSection(PID_PMT, pmt)
    }

    private fun writeSection(pid: Int, section: ByteArray) {
        val crc = crc32(section, 0, section.size - 4)
        section[section.size - 4] = (crc ushr 24).toByte()
        section[section.size - 3] = (crc ushr 16).toByte()
        section[section.size - 2] = (crc ushr 8).toByte()
        section[section.size - 1] = crc.toByte()
        java.util.Arrays.fill(pkt, 0xFF.toByte())
        pkt[0] = 0x47
        pkt[1] = (0x40 or ((pid shr 8) and 0x1F)).toByte()
        pkt[2] = pid.toByte()
        pkt[3] = (0x10 or (cc[pid] and 0x0F)).toByte()
        cc[pid] = (cc[pid] + 1) and 0x0F
        pkt[4] = 0 // pointer field
        System.arraycopy(section, 0, pkt, 5, section.size)
        out.write(pkt)
    }
}
