package com.kappagprime.primebroadcaster

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.util.Log

// Codificatore audio AAC (per la diretta su Twitch): riceve PCM 16 bit e restituisce i blocchi AAC.
class AacEncoder(
    val sampleRate: Int,
    val channels: Int,
    private val bitrate: Int,
    private val onFrame: (data: ByteArray, ptsUs: Long) -> Unit,
) {
    companion object {
        private const val TAG = "PB-Aac"
    }

    private lateinit var codec: MediaCodec
    @Volatile private var running = false
    private var thread: Thread? = null
    private val lock = Object()

    fun start() {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        }
        codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        running = true
        thread = Thread({
            try {
                drain()
            } catch (t: Throwable) {
                Log.w(TAG, "audio fermato: ${t.message}")
            }
        }, "pb-aac-out").apply { start() }
    }

    // Dal thread dell'audio.
    fun feed(pcm: ByteArray, ptsUs: Long) {
        if (!running) return
        var offset = 0
        val bytesPerFrame = 2 * channels
        synchronized(lock) {
            while (offset < pcm.size && running) {
                val index = try {
                    codec.dequeueInputBuffer(20_000)
                } catch (e: IllegalStateException) {
                    return
                }
                if (index < 0) return // codificatore in ritardo: si salta il blocco
                val buf = codec.getInputBuffer(index) ?: return
                buf.clear()
                val n = minOf(buf.remaining(), pcm.size - offset)
                buf.put(pcm, offset, n)
                val pts = ptsUs + (offset / bytesPerFrame) * 1_000_000L / sampleRate
                codec.queueInputBuffer(index, 0, n, pts, 0)
                offset += n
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
                    onFrame(data, info.presentationTimeUs)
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
            thread?.join(2000)
        } catch (_: Exception) {
        }
        synchronized(lock) {
            try {
                codec.stop()
            } catch (_: Exception) {
            }
            try {
                codec.release()
            } catch (_: Exception) {
            }
        }
    }
}
