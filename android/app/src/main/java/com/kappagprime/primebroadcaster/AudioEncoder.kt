package com.kappagprime.primebroadcaster

import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.util.Log

// Legge l'audio (del gioco o del microfono) e lo codifica in AAC.
class AudioEncoder(
    private val record: AudioRecord,
    val sampleRate: Int,
    val channels: Int,
    private val onFrame: (aac: ByteArray, ptsNs: Long) -> Unit,
) {
    companion object {
        private const val TAG = "PB-Audio"
    }

    private lateinit var codec: MediaCodec
    @Volatile private var running = false
    private var inThread: Thread? = null
    private var outThread: Thread? = null

    fun start() {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, if (channels == 2) 192_000 else 128_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024)
        }
        codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        record.startRecording()
        running = true
        inThread = Thread({ feed() }, "pb-audio-in").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }
        outThread = Thread({ drain() }, "pb-audio-out").apply { start() }
    }

    private fun feed() {
        val bytesPerFrame = 2 * channels
        val chunk = ByteArray(1024 * bytesPerFrame)
        var nextNs = 0L // orologio dell'audio: avanza esattamente con i campioni letti
        while (running) {
            val n = record.read(chunk, 0, chunk.size)
            if (n <= 0) {
                if (n < 0) Log.w(TAG, "lettura audio: $n")
                Thread.sleep(5)
                continue
            }
            val frames = n / bytesPerFrame
            val durationNs = frames * 1_000_000_000L / sampleRate
            // Il blocco appena letto è iniziato circa "durata" fa. Se l'orologio dell'audio si
            // allontana troppo da quello del sistema (pause, salti) si riallinea.
            val estimate = System.nanoTime() - durationNs
            if (nextNs == 0L || kotlin.math.abs(nextNs - estimate) > 40_000_000L) nextNs = estimate
            val ptsNs = nextNs
            nextNs += durationNs

            var offset = 0
            while (offset < n && running) {
                val index = try {
                    codec.dequeueInputBuffer(50_000)
                } catch (e: IllegalStateException) {
                    return
                }
                if (index < 0) continue
                val buf = codec.getInputBuffer(index)
                if (buf == null) {
                    codec.queueInputBuffer(index, 0, 0, ptsNs / 1000, 0)
                    continue
                }
                buf.clear()
                val len = minOf(buf.remaining(), n - offset)
                buf.put(chunk, offset, len)
                val pts = ptsNs + (offset / bytesPerFrame).toLong() * 1_000_000_000L / sampleRate
                codec.queueInputBuffer(index, 0, len, pts / 1000, 0)
                offset += len
            }
        }
    }

    private fun drain() {
        val info = MediaCodec.BufferInfo()
        while (running) {
            val index = try {
                codec.dequeueOutputBuffer(info, 100_000)
            } catch (e: IllegalStateException) {
                break
            }
            if (index < 0) continue
            try {
                val buffer = codec.getOutputBuffer(index)
                if (buffer != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    buffer.position(info.offset)
                    buffer.limit(info.offset + info.size)
                    val data = ByteArray(info.size)
                    buffer.get(data)
                    onFrame(data, info.presentationTimeUs * 1000)
                }
                codec.releaseOutputBuffer(index, false)
            } catch (e: IllegalStateException) {
                break
            }
        }
    }

    fun stop() {
        running = false
        try {
            record.stop()
        } catch (_: Exception) {
        }
        inThread?.join(500)
        outThread?.join(500)
        try {
            codec.stop()
        } catch (_: Exception) {
        }
        try {
            codec.release()
        } catch (_: Exception) {
        }
        record.release()
    }
}
