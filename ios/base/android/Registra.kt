package android.media

import pb.ponte.motore

class AudioFormat private constructor(val frequenza: Int, val maschera: Int) { class Builder { private var f = 48000; private var m = CHANNEL_IN_MONO; fun setEncoding(i: Int): Builder = this; fun setSampleRate(i: Int): Builder { f = i; return this }; fun setChannelMask(i: Int): Builder { m = i; return this }; fun build() = AudioFormat(f, m) }
    companion object { const val ENCODING_PCM_16BIT = 2; const val CHANNEL_IN_MONO = 16; const val CHANNEL_IN_STEREO = 12; const val CHANNEL_OUT_MONO = 4; const val CHANNEL_OUT_STEREO = 12 } }
class MediaRecorder { object AudioSource { const val MIC = 1; const val CAMCORDER = 5; const val VOICE_RECOGNITION = 6; const val VOICE_COMMUNICATION = 7; const val UNPROCESSED = 9; const val DEFAULT = 0 } }
class AudioPlaybackCaptureConfiguration { class Builder(p: android.media.projection.MediaProjection) { fun addMatchingUsage(i: Int) = this; fun build() = AudioPlaybackCaptureConfiguration() } }
// Microfono. I suoni delle altre app sull'iPhone non si possono prendere: in quel caso il registratore risulta «non pronto»
class AudioRecord(sorgente: Int, private val freq: Int, maschera: Int, enc: Int = 2, grande: Int = 0, sistema: Boolean = false) {
    class Builder { private var s = 1; private var f: AudioFormat? = null; private var sis = false; fun setAudioSource(i: Int): Builder { s = i; return this }; fun setAudioFormat(x: AudioFormat): Builder { f = x; return this }; fun setBufferSizeInBytes(i: Int): Builder = this; fun setAudioPlaybackCaptureConfig(c: AudioPlaybackCaptureConfiguration): Builder { sis = true; return this }; fun build() = AudioRecord(s, f!!.frequenza, f!!.maschera, sistema = sis) }
    private val m = if (sistema) null else try { motore?.microfono(sorgente == MediaRecorder.AudioSource.VOICE_RECOGNITION || sorgente == MediaRecorder.AudioSource.UNPROCESSED, if (maschera == AudioFormat.CHANNEL_IN_STEREO) 2 else 1) } catch (_: Exception) { null }
    val state get() = if (m != null) STATE_INITIALIZED else 0
    val sampleRate get() = m?.frequenza ?: freq
    val channelCount = m?.canali ?: 1
    val audioSessionId = 1
    fun startRecording() { m?.avvia() }
    fun read(b: ByteArray, o: Int, n: Int): Int = m?.leggi(b, o, n) ?: -3
    fun read(b: ShortArray, o: Int, n: Int): Int { val q = ByteArray(n * 2); val k = read(q, 0, q.size); if (k < 0) return k; for (i in 0 until k / 2) b[o + i] = ((q[i * 2].toInt() and 255) or (q[i * 2 + 1].toInt() shl 8)).toShort(); return k / 2 }
    fun stop() { m?.ferma() }
    fun release() { m?.ferma() }
    companion object { const val STATE_INITIALIZED = 1; const val READ_BLOCKING = 0; fun getMinBufferSize(a: Int, b: Int, c: Int) = 3840 }
}
class AudioTrack private constructor(f: Int, c: Int, chiamata: Boolean) {
    class Builder { private var f: AudioFormat? = null; fun setAudioAttributes(a: AudioAttributes): Builder = this; fun setAudioFormat(x: AudioFormat): Builder { f = x; return this }; fun setBufferSizeInBytes(i: Int): Builder = this; fun setTransferMode(i: Int): Builder = this; fun setPerformanceMode(i: Int): Builder = this; fun build() = AudioTrack(f!!.frequenza, if (f!!.maschera == AudioFormat.CHANNEL_OUT_STEREO) 2 else 1, true) }
    private val c = motore?.casse(f, c, chiamata)
    fun setPreferredDevice(d: AudioDeviceInfo?): Boolean { preferredDevice0 = d; d?.let { pb.ponte.sistema.altro("uscita", it.id) }; return true }
    private var preferredDevice0: AudioDeviceInfo? = null
    fun play() {}; fun pause() {}; fun flush() {}
    fun write(b: ShortArray, o: Int, n: Int): Int = c?.scrivi(b, o, n) ?: n
    fun write(b: ShortArray, o: Int, n: Int, m: Int): Int = write(b, o, n)
    fun write(b: ByteArray, o: Int, n: Int, m: Int): Int = write(b, o, n)
    fun write(b: ByteArray, o: Int, n: Int): Int { val s = ShortArray(n / 2) { ((b[o + it * 2].toInt() and 255) or (b[o + it * 2 + 1].toInt() shl 8)).toShort() }; write(s, 0, s.size); return n }
    fun setVolume(v: Float): Int { c?.volume(v); return 0 }
    fun stop() { c?.ferma() }; fun release() { c?.ferma() }
    companion object { const val MODE_STREAM = 1; const val WRITE_BLOCKING = 0; const val WRITE_NON_BLOCKING = 1; const val PERFORMANCE_MODE_LOW_LATENCY = 1; fun getMinBufferSize(a: Int, b: Int, c: Int) = 3840 }
}
class MediaCodec { class BufferInfo { var offset = 0; var size = 0; var presentationTimeUs = 0L; var flags = 0; fun set(o: Int, s: Int, t: Long, f: Int) { offset = o; size = s; presentationTimeUs = t; flags = f } }; companion object { const val BUFFER_FLAG_KEY_FRAME = 1; const val BUFFER_FLAG_CODEC_CONFIG = 2 } }
