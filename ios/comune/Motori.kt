// Fotocamera e codificatori: stesse chiamate dell'app Android, sotto c'è il motore dell'iPhone
package com.kappagprime.primebroadcaster

import android.content.Context
import android.graphics.RectF
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Size
import android.view.Surface
import pb.ponte.*
import kotlin.concurrent.Volatile

interface GlOverlay {
    fun glDraw(x: Int, y: Int, w: Int, h: Int, preview: Boolean)
    fun glRelease()
    fun cameraRect(): RectF? = RectF(0f, 0f, 1f, 1f)
}

class CameraCapture(private val context: Context, front: Boolean, private val fps: Int, private val onLost: ((Boolean) -> Unit)? = null, private val onError: (String) -> Unit) {
    companion object {
        private const val TAG = "PB-Camera"
        @Volatile var mirrorPreview = true
        @Volatile var mirrorOutput = false
        fun loadMirror(ctx: Context) { val p = ctx.getSharedPreferences("live", Context.MODE_PRIVATE); mirrorPreview = p.getBoolean("mirror_preview", true); mirrorOutput = p.getBoolean("mirror_output", false) }
    }
    init { loadMirror(context) }
    @Volatile var front = front
        private set
    private val thread = HandlerThread("pb-camera-gl").apply { start() }
    private val handler = Handler(thread.looper)
    private val motore get() = pb.ponte.motore
    private var foto: Foto? = null
    private var encoder: Uscita? = null; private var encoderW = 0; private var encoderH = 0
    private var previewOut: Uscita? = null; private var previewW = 0; private var previewH = 0
    @Volatile var overlay: GlOverlay? = null
    @Volatile var previewRaw = false
    private var activeOverlay: GlOverlay? = null
    @Volatile private var plannedW = 0
    @Volatile private var plannedH = 0
    @Volatile private var ticking = false
    private var chiusa = false
    private var targetLong = 1920
    private var rotation = 0
    private var nextTick = 0.0
    private val tick = object : Runnable { override fun run() {
        if (!ticking) return
        val now = android.os.SystemClock.uptimeMillis(); nextTick += 1000.0 / fps; if (nextTick < now) nextTick = now + 1.0
        handler.postAtTime(this, nextTick.toLong())
        try { drawFrame() } catch (e: Exception) { Log.w(TAG, "disegno: ${e.message}") }
    } }
    fun startTicking() { handler.post { if (!ticking) { ticking = true; nextTick = android.os.SystemClock.uptimeMillis().toDouble(); handler.post(tick) } } }
    fun setPlannedOutput(width: Int, height: Int) { plannedW = width; plannedH = height }

    var zoomMin = 1f; private set
    var zoomMax = 1f; private set
    var hasFlash = false; private set
    var exposureMin = 0; private set
    var exposureMax = 0; private set
    var minFocus = 0f; private set
    @Volatile var zoom = 1f; private set
    @Volatile var torch = false; private set
    @Volatile var exposure = 0; private set
    @Volatile var focusAuto = true; private set
    @Volatile var focus = 0f; private set
    var onControlsChanged: (() -> Unit)? = null
    fun setZoom(v: Float) { zoom = v.coerceIn(zoomMin, zoomMax); applyControls() }
    fun setTorch(on: Boolean) { torch = on && hasFlash && !front; applyControls() }
    fun setExposure(v: Int) { exposure = v.coerceIn(exposureMin, exposureMax); applyControls() }
    fun setFocus(auto: Boolean, value: Float) { focusAuto = auto || minFocus <= 0f; focus = value.coerceIn(0f, minFocus); applyControls() }
    private fun applyControls() { handler.post { foto?.controlli(zoom, torch, exposure, focusAuto, focus) } }

    var captureSize = Size(1080, 1920); private set // già dritta, col telefono in verticale
    fun naturalSize() = captureSize

    fun open(targetLong: Int, onReady: () -> Unit) { this.targetLong = targetLong; handler.post { apri(onReady) } }
    private var gen = 0
    private fun apri(onReady: () -> Unit) {
        if (chiusa) return
        val m = motore ?: return onError(L.t("fotocamera non disponibile"))
        val g = ++gen; var detto = false
        foto?.chiudi(); val f = m.foto(); foto = f
        f.apri(front, targetLong, fps, { d -> handler.post { if (g == gen) { captureSize = Size(d.larga, d.alta); zoomMin = d.zoomMin; zoomMax = d.zoomMax; hasFlash = d.flash; exposureMin = d.espMin; exposureMax = d.espMax; minFocus = d.fuocoMin; zoom = zoom.coerceIn(zoomMin, zoomMax); if (front) torch = false; f.controlli(zoom, torch, exposure, focusAuto, focus); onControlsChanged?.invoke(); if (!detto) { detto = true; onReady() } } } },
            { via -> handler.post { if (g == gen) { val cb = onLost; if (cb != null) cb(via) else if (via) onError(L.t("Un'altra app sta usando la fotocamera.")) } } },
            { e -> handler.post { if (g == gen) onError(e) } },
            { if (!ticking) handler.post { if (g == gen) try { drawFrame() } catch (_: Exception) {} } })
    }
    fun switchCamera(onSwitched: () -> Unit) { handler.post { front = !front; zoom = 1f; apri(onSwitched) } }

    fun setEncoderSurface(surface: Surface?, width: Int, height: Int) { handler.post { encoder?.chiudi(); encoder = surface?.dati?.let { motore?.uscita(it) }; encoderW = if (encoder != null) width else encoderW; encoderH = if (encoder != null) height else encoderH } }
    fun setPreviewSurface(surface: Surface?, width: Int, height: Int) { handler.post { previewOut?.chiudi(); previewOut = surface?.dati?.let { motore?.uscita(it) }; previewW = width; previewH = height } }
    fun setRotation(degrees: Int) { handler.post { rotation = degrees } }

    private fun drawFrame() {
        val ov = overlay
        if (ov !== activeOverlay) { activeOverlay?.glRelease(); activeOverlay = ov }
        val e = encoder; val now = System.nanoTime()
        if (e != null && e.inizia(encoderW, encoderH)) {
            drawCamera(0, 0, encoderW, encoderH, rotMatrix(rotation, front && !mirrorOutput), ov)
            ov?.glDraw(0, 0, encoderW, encoderH, false)
            e.fine(now)
        }
        val p = previewOut
        if (p != null && previewW > 0 && previewH > 0 && p.inizia(previewW, previewH)) {
            val outW = if (encoderW > 0) encoderW else if (plannedW > 0) plannedW else naturalSize().width
            val outH = if (encoderH > 0) encoderH else if (plannedH > 0) plannedH else naturalSize().height
            val raw = previewRaw
            val scale = if (raw) maxOf(previewW.toFloat() / outW, previewH.toFloat() / outH) else minOf(previewW.toFloat() / outW, previewH.toFloat() / outH)
            val w = (outW * scale).toInt(); val h = (outH * scale).toInt()
            drawCamera((previewW - w) / 2, (previewH - h) / 2, w, h, rotMatrix(rotation, front && !mirrorPreview), if (raw) null else ov)
            if (!raw) ov?.glDraw((previewW - w) / 2, (previewH - h) / 2, w, h, true)
            p.fine(now)
        }
    }
    private fun drawCamera(x: Int, y: Int, w: Int, h: Int, rot: FloatArray, ov: GlOverlay?) {
        val r = if (ov == null) RectF(0f, 0f, 1f, 1f) else ov.cameraRect() ?: return
        draw((x + r.left * w).toInt(), (y + (1f - r.bottom) * h).toInt(), (r.width() * w).toInt().coerceAtLeast(1), (r.height() * h).toInt().coerceAtLeast(1), rot)
    }
    private fun draw(x: Int, y: Int, w: Int, h: Int, r: FloatArray) {
        val img = foto?.immagine() ?: return
        val nat = naturalSize(); val swap = rotation % 180 != 0
        val ia = if (swap) nat.height.toFloat() / nat.width else nat.width.toFloat() / nat.height; val oa = w.toFloat() / h
        val su = if (oa < ia) oa / ia else 1f; val sv = if (oa > ia) ia / oa else 1f
        val uv = FloatArray(8)
        for (i in 0 until 4) { // angoli: basso-sx, basso-dx, alto-sx, alto-dx
            val u = 0.5f + ((i and 1) - 0.5f) * su; val v = 0.5f + ((i shr 1) - 0.5f) * sv
            uv[i * 2] = r[0] * u + r[1] * v + r[2]; uv[i * 2 + 1] = 1f - (r[3] * u + r[4] * v + r[5])
        }
        motore?.quadri?.disegna(img, x, y, w, h, uv, 1f)
    }
    private fun rotMatrix(degrees: Int, unmirror: Boolean): FloatArray {
        val r = when (degrees) { 90 -> floatArrayOf(0f, 1f, 0f, -1f, 0f, 1f); 180 -> floatArrayOf(-1f, 0f, 1f, 0f, -1f, 1f); 270 -> floatArrayOf(0f, -1f, 1f, 1f, 0f, 0f); else -> floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f) }
        if (!unmirror) return r
        // specchio prima della rotazione: u -> 1 - u
        return floatArrayOf(-r[0], r[1], r[0] + r[2], -r[3], r[4], r[3] + r[5])
    }
    fun close() {
        val done = java.util.concurrent.CountDownLatch(1)
        val ok = handler.post { chiusa = true; gen++; ticking = false; foto?.chiudi(); foto = null; try { activeOverlay?.glRelease() } catch (_: Exception) {}; activeOverlay = null; encoder?.chiudi(); encoder = null; previewOut?.chiudi(); previewOut = null; done.countDown(); thread.quitSafely() }
        if (ok) done.await(3, java.util.concurrent.TimeUnit.SECONDS)
    }
}

class VideoEncoder(val width: Int, val height: Int, private val fps: Int, private val bitrate: Int, private val hevc: Boolean, private val repeatFrames: Boolean, private val onConfig: (ByteArray) -> Unit, private val onFrame: (data: ByteArray, ptsUs: Long, keyFrame: Boolean) -> Unit, private val keyFrameSec: Float = 1f, private val constantBitrate: Boolean = false) {
    companion object { fun fitSize(width: Int, height: Int, fps: Int, hevc: Boolean): Pair<Int, Int> = Pair(width, height) }
    private var c: CodVideo? = null
    lateinit var inputSurface: Surface
        private set
    @Volatile var muted = false
    fun start() {
        val m = motore ?: throw IllegalStateException("codificatore non disponibile")
        val q = m.codVideo(width, height, fps, bitrate, keyFrameSec, constantBitrate, { if (!muted) onConfig(it) }, { d, t, k -> if (!muted) onFrame(d, t, k) })
        inputSurface = Surface(q.ingresso); c = q; q.avvia()
    }
    fun requestKeyFrame() { c?.chiave() }
    fun setBitrate(bps: Int) { c?.bitrate(bps) }
    fun stop() { c?.ferma(); c = null }
}

class AacEncoder(val sampleRate: Int, val channels: Int, private val bitrate: Int, private val onFrame: (data: ByteArray, ptsUs: Long) -> Unit) {
    private var c: CodAudio? = null
    fun start() { c = (motore ?: throw IllegalStateException("audio non disponibile")).codAudio(sampleRate, channels, bitrate, onFrame) }
    fun feed(pcm: ByteArray, ptsUs: Long) { c?.dai(pcm, ptsUs) }
    fun stop() { c?.ferma(); c = null }
}
