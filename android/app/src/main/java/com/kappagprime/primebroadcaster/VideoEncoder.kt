package com.kappagprime.primebroadcaster

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Bundle
import android.util.Log
import android.view.Surface

// Codificatore video hardware con ingresso da Surface (schermo o fotocamera).
class VideoEncoder(
    val width: Int,
    val height: Int,
    private val fps: Int,
    private val bitrate: Int,
    private val hevc: Boolean,
    private val repeatFrames: Boolean,
    private val onConfig: (ByteArray) -> Unit,
    private val onFrame: (data: ByteArray, ptsUs: Long, keyFrame: Boolean) -> Unit,
    // Diretta su Twitch: un fotogramma chiave ogni 2 secondi e bitrate costante (come chiede Twitch).
    private val keyFrameSec: Float = 1f,
    private val constantBitrate: Boolean = false,
) {
    companion object {
        private const val TAG = "PB-Video"

        fun mime(hevc: Boolean) = if (hevc) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC

        // Riduce la risoluzione finché il codificatore del telefono la accetta.
        fun fitSize(width: Int, height: Int, fps: Int, hevc: Boolean): Pair<Int, Int> {
            val caps = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { it.isEncoder && it.supportedTypes.any { t -> t.equals(mime(hevc), true) } }
                .sortedByDescending { it.isHardwareAccelerated }
                .firstOrNull()?.getCapabilitiesForType(mime(hevc))?.videoCapabilities
                ?: return Pair(width, height)
            var w = width
            var h = height
            repeat(12) {
                if (caps.areSizeAndRateSupported(w, h, fps.toDouble()) || caps.isSizeSupported(w, h)) return Pair(w, h)
                w = (w * 0.9).toInt() / 16 * 16
                h = (h * 0.9).toInt() / 16 * 16
            }
            return Pair(width, height)
        }
    }

    private lateinit var codec: MediaCodec
    lateinit var inputSurface: Surface
        private set
    @Volatile private var running = false

    // Dopo una rotazione il vecchio codificatore viene zittito finché non si spegne.
    @Volatile var muted = false
    private var thread: Thread? = null

    fun start() {
        val format = MediaFormat.createVideoFormat(mime(hevc), width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(
                MediaFormat.KEY_BITRATE_MODE,
                if (constantBitrate) MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR
                else MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
            )
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_OPERATING_RATE, fps)
            setInteger(MediaFormat.KEY_PRIORITY, 0) // tempo reale
            setFloat(MediaFormat.KEY_I_FRAME_INTERVAL, keyFrameSec) // OBS si aggancia entro un secondo
            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            if (android.os.Build.VERSION.SDK_INT >= 30) setInteger(MediaFormat.KEY_LATENCY, 1)
            if (repeatFrames) {
                // Schermo fermo: ripete l'ultima immagine così il flusso non si interrompe.
                setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 1_000_000L / fps * 3)
            }
            // Colori dichiarati (BT.709, gamma ridotta): il PC li decodifica uguali
            setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
            setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
            setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
            if (!hevc) {
                setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileHigh)
            } else {
                setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.HEVCProfileMain)
            }
        }

        codec = MediaCodec.createEncoderByType(mime(hevc))
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        } catch (e: Exception) {
            // Alcuni codificatori rifiutano profilo o latenza: si riprova con le impostazioni di base.
            Log.w(TAG, "configurazione completa rifiutata (${e.message}), riprovo semplice")
            codec.reset()
            format.removeKey(MediaFormat.KEY_PROFILE)
            format.removeKey(MediaFormat.KEY_LATENCY)
            if (constantBitrate) format.setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
            format.removeKey(MediaFormat.KEY_COLOR_STANDARD)
            format.removeKey(MediaFormat.KEY_COLOR_RANGE)
            format.removeKey(MediaFormat.KEY_COLOR_TRANSFER)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        }
        inputSurface = codec.createInputSurface()
        codec.start()
        running = true
        thread = Thread({
            try {
                drain()
            } catch (t: Throwable) {
                Log.w(TAG, "codificatore fermato: ${t.message}")
            }
        }, "pb-video-out").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }
        Log.i(TAG, "codificatore ${codec.name} ${width}x$height ${fps}fps ${bitrate / 1000}kbps")
    }

    fun requestKeyFrame() {
        if (!running) return
        try {
            codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
        } catch (_: Exception) {
        }
    }

    // Cambia il bitrate al volo (rete che peggiora o migliora durante la diretta).
    fun setBitrate(bps: Int) {
        if (!running) return
        try {
            codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, bps) })
        } catch (_: Exception) {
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
                if (buffer != null && info.size > 0) {
                    buffer.position(info.offset)
                    buffer.limit(info.offset + info.size)
                    val data = ByteArray(info.size)
                    buffer.get(data)
                    if (muted) {
                        // scartato
                    } else if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                        onConfig(data)
                    } else {
                        onFrame(data, info.presentationTimeUs, info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0)
                    }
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
        try {
            codec.stop()
        } catch (_: Exception) {
        }
        try {
            codec.release()
        } catch (_: Exception) {
        }
        try {
            inputSurface.release()
        } catch (_: Exception) {
        }
    }
}
