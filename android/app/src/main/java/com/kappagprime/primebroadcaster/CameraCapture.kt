package com.kappagprime.primebroadcaster

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.Matrix
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.Executor
import kotlin.math.abs

// Disegno sopra l'immagine della fotocamera (alert e chat della diretta), nello stesso OpenGL.
interface GlOverlay {
    // x, y, w, h: il riquadro dell'immagine nella superficie attuale (viewport di OpenGL).
    // preview = true quando si disegna lo schermo del telefono (lì vale anche «cosa vedi tu»).
    fun glDraw(x: Int, y: Int, w: Int, h: Int, preview: Boolean)
    fun glRelease()
    // Dove va la fotocamera (frazioni dell'immagine); null = nascosta in questa scena
    fun cameraRect(): android.graphics.RectF? = android.graphics.RectF(0f, 0f, 1f, 1f)
}

// Fotocamera: Camera2 -> texture OpenGL -> codificatore (+ anteprima nell'app).
// Passando da OpenGL l'immagine esce sempre dritta, anche girando il telefono.
class CameraCapture(
    private val context: Context,
    front: Boolean,
    private val fps: Int,
    // chiamata quando la fotocamera si perde (true) e quando torna (false); se manca, vale come errore
    private val onLost: ((Boolean) -> Unit)? = null,
    private val onError: (String) -> Unit,
) {
    companion object {
        private const val TAG = "PB-Camera"
        private const val EGL_RECORDABLE_ANDROID = 0x3142

        // Fotocamera davanti: come in uno specchio, oppure come ti vedono gli altri (Impostazioni → Fotocamera davanti).
        // Si può cambiare anche in diretta: vale dal fotogramma dopo.
        @Volatile var mirrorPreview = true  // quello che vedi tu sul telefono
        @Volatile var mirrorOutput = false  // quello che va in diretta e a OBS (dritto: le scritte si leggono)

        fun loadMirror(ctx: Context) {
            val p = ctx.getSharedPreferences("live", Context.MODE_PRIVATE)
            mirrorPreview = p.getBoolean("mirror_preview", true)
            mirrorOutput = p.getBoolean("mirror_output", false)
        }

        private const val VERTEX = """
            attribute vec4 aPosition;
            attribute vec4 aTexCoord;
            uniform mat4 uTexMatrix;
            uniform mat4 uRotMatrix;
            varying vec2 vTex;
            void main() {
                gl_Position = aPosition;
                vTex = (uTexMatrix * (uRotMatrix * aTexCoord)).xy;
            }
        """
        private const val FRAGMENT = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTex;
            uniform samplerExternalOES sTexture;
            void main() {
                gl_FragColor = texture2D(sTexture, vTex);
            }
        """
    }

    init { loadMirror(context) }

    @Volatile var front = front
        private set
    private var targetLong = 1920
    private val thread = HandlerThread("pb-camera-gl").apply { start() }
    private val handler = Handler(thread.looper)
    private val executor = Executor { handler.post(it) }

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglConfig: EGLConfig? = null
    private var pbuffer: EGLSurface = EGL14.EGL_NO_SURFACE
    private var encoderSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var encoderW = 0
    private var encoderH = 0
    private var previewSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var previewW = 0
    private var previewH = 0

    // Alert e chat disegnati sopra (solo nella diretta dal telefono).
    @Volatile var overlay: GlOverlay? = null
    // Anteprima «solo fotocamera» a tutto riquadro (Scena pronta): niente overlay della scena attuale
    @Volatile var previewRaw = false
    private var activeOverlay: GlOverlay? = null

    // Dimensioni dell'uscita da mostrare nell'anteprima quando il codificatore non c'è ancora.
    @Volatile private var plannedW = 0
    @Volatile private var plannedH = 0

    // Diretta dal telefono: si disegna a tempo (fps fissi) e non solo quando arriva un'immagine dalla
    // fotocamera, così schermo del gioco e overlay vanno avanti anche con la fotocamera nascosta.
    @Volatile private var ticking = false
    @Volatile private var newFrame = false
    private var nextTick = 0.0
    private val tick = object : Runnable {
        override fun run() {
            if (!ticking) return
            // tabella di marcia fissa: ogni fotogramma ha il suo orario, così i ritardi non si sommano (prima
            // uscivano meno fotogrammi di quelli scelti)
            val now = android.os.SystemClock.uptimeMillis()
            nextTick += 1000.0 / fps
            if (nextTick < now) nextTick = now + 1.0
            handler.postAtTime(this, nextTick.toLong())
            // OpenGL non ancora pronto: si riprova al giro dopo (prima il disegno si fermava per sempre)
            if (eglDisplay == EGL14.EGL_NO_DISPLAY) return
            try {
                drawFrame()
            } catch (e: Exception) {
                Log.w(TAG, "disegno: ${e.message}")
            }
        }
    }

    fun startTicking() {
        handler.post {
            if (ticking) return@post
            ticking = true
            nextTick = android.os.SystemClock.uptimeMillis().toDouble()
            handler.post(tick)
        }
    }

    fun setPlannedOutput(width: Int, height: Int) {
        plannedW = width
        plannedH = height
    }

    private var program = 0
    private var texId = 0
    private var surfaceTexture: SurfaceTexture? = null
    private var cameraSurface: Surface? = null
    private val stMatrix = FloatArray(16)
    private var rotation = 0 // gradi, come Display.getRotation() (antiorario)

    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var fpsRange: Range<Int>? = null

    // ---------------------------------------------------------------- comandi della fotocamera
    // (diretta a tutto schermo: lenti, torcia, luminosità, messa a fuoco)
    var zoomMin = 1f
        private set
    var zoomMax = 1f
        private set
    var hasFlash = false
        private set
    var exposureMin = 0
        private set
    var exposureMax = 0
        private set
    var minFocus = 0f // 0 = fuoco fisso
        private set
    @Volatile var zoom = 1f
        private set
    @Volatile var torch = false
        private set
    @Volatile var exposure = 0
        private set
    @Volatile var focusAuto = true
        private set
    @Volatile var focus = 0f // diottrie: 0 = lontano, minFocus = vicinissimo
        private set
    var onControlsChanged: (() -> Unit)? = null

    fun setZoom(v: Float) { zoom = v.coerceIn(zoomMin, zoomMax); applyControls() }
    fun setTorch(on: Boolean) { torch = on && hasFlash && !front; applyControls() }
    fun setExposure(v: Int) { exposure = v.coerceIn(exposureMin, exposureMax); applyControls() }
    fun setFocus(auto: Boolean, value: Float) { focusAuto = auto || minFocus <= 0f; focus = value.coerceIn(0f, minFocus); applyControls() }

    private fun applyControls() {
        handler.post {
            val d = camera ?: return@post
            val s = session ?: return@post
            val r = fpsRange ?: return@post
            try {
                s.setRepeatingRequest(buildRequest(d, r), null, handler)
            } catch (e: Exception) {
                Log.w(TAG, "comandi fotocamera: ${e.message}")
            }
        }
    }

    private fun buildRequest(device: CameraDevice, range: Range<Int>): CaptureRequest {
        val surface = cameraSurface ?: throw IllegalStateException("superficie mancante")
        return device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
            addTarget(surface)
            set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, range)
            set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
            if (focusAuto || minFocus <= 0f) {
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
            } else {
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                set(CaptureRequest.LENS_FOCUS_DISTANCE, focus)
            }
            if (Build.VERSION.SDK_INT >= 30 && zoomMax > zoomMin) set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom)
            if (exposureMax > exposureMin) set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, exposure)
            set(CaptureRequest.FLASH_MODE, if (torch && hasFlash && !front) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)
        }.build()
    }

    private fun readControls(chars: CameraCharacteristics) {
        val zr = if (Build.VERSION.SDK_INT >= 30) chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) else null
        zoomMin = zr?.lower ?: 1f
        zoomMax = zr?.upper ?: 1f
        hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        val ae = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
        exposureMin = ae?.lower ?: 0
        exposureMax = ae?.upper ?: 0
        minFocus = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        // a ogni cambio di fotocamera si riparte da 1×, torcia spenta, luminosità e fuoco automatici
        zoom = 1f.coerceIn(zoomMin, zoomMax)
        torch = false
        exposure = 0
        focusAuto = true
        focus = 0f
    }
    var sensorOrientation = 90
        private set
    var captureSize = Size(1920, 1080)
        private set

    private val quad: FloatBuffer = floatBuffer(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
    private val uv: FloatBuffer = floatBuffer(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)

    // Dimensioni dell'immagine "dritta" quando il telefono è nella sua posizione naturale.
    fun naturalSize(): Size =
        if (sensorOrientation % 180 == 90) Size(captureSize.height, captureSize.width) else captureSize

    fun open(targetLong: Int, onReady: () -> Unit) {
        this.targetLong = targetLong
        handler.post {
            try {
                setupGl()
            } catch (e: Exception) {
                onError(L.t("OpenGL non disponibile: ${e.message}"))
                return@post
            }
            openDevice(onReady)
        }
    }

    // Passa dalla fotocamera posteriore a quella frontale (e viceversa) senza fermare l'invio.
    // ogni apertura ha il suo numero: se nel frattempo è partita un'altra (cambi veloci), quella vecchia si chiude
    private var openGen = 0

    fun switchCamera(onSwitched: () -> Unit) {
        handler.post {
            try {
                session?.close()
            } catch (_: Exception) {
            }
            session = null
            camera?.close()
            camera = null
            front = !front
            openDevice(onSwitched)
        }
    }

    // Fotocamera presa da un'altra app (es. videochiamata) o andata in errore mentre si era già in onda: la
    // diretta NON si ferma. Resta l'ultima immagine (audio e overlay vanno avanti) e si riprova ogni 2 secondi.
    private var everOpened = false
    private var retrying = false
    private fun lostDevice(message: String) {
        val cb = onLost
        if (cb == null || !everOpened) return onError(message)
        session = null
        if (!retrying) {
            retrying = true
            Log.w(TAG, "$message La riprendo appena si libera.")
            cb(true)
        }
        val gen = openGen
        handler.postDelayed({
            if (retrying && gen == openGen && camera == null && eglDisplay != EGL14.EGL_NO_DISPLAY) openDevice {}
        }, 2_000)
    }

    // Dal thread di OpenGL.
    private fun openDevice(onReady: () -> Unit) {
        try {
            openDeviceNow(onReady)
        } catch (e: Exception) {
            lostDevice(L.t("Impossibile aprire la fotocamera: ${e.message}"))
        }
    }

    @SuppressLint("MissingPermission")
    private fun openDeviceNow(onReady: () -> Unit) {
        val manager = context.getSystemService(CameraManager::class.java)
        val facing = if (front) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
        val id = manager.cameraIdList.firstOrNull {
            manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == facing
        } ?: manager.cameraIdList.firstOrNull()
        if (id == null) {
            onError(L.t("Nessuna fotocamera disponibile."))
            return
        }
        val chars = manager.getCameraCharacteristics(id)
        readControls(chars)
        sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val sizes = map?.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty()
        captureSize = chooseSize(sizes, targetLong)
        surfaceTexture?.setDefaultBufferSize(captureSize.width, captureSize.height)
        val ranges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES).orEmpty()
        val range = ranges.filter { it.upper == fps }.maxByOrNull { it.lower }
            ?: ranges.filter { it.upper >= fps }.minByOrNull { it.upper }
            ?: Range(fps, fps)
        Log.i(TAG, "fotocamera $id ${captureSize.width}x${captureSize.height} sensore $sensorOrientation° fps $range")
        val gen = ++openGen
        try {
            manager.openCamera(id, executor, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    if (gen != openGen) {
                        // superata da un cambio più recente
                        try { device.close() } catch (_: Exception) {}
                        return
                    }
                    camera = device
                    everOpened = true
                    if (retrying) {
                        retrying = false
                        onLost?.invoke(false)
                    }
                    startSession(device, range)
                    onReady()
                }

                override fun onDisconnected(device: CameraDevice) {
                    device.close()
                    if (camera === device || (camera == null && gen == openGen)) {
                        camera = null
                        lostDevice(L.t("La fotocamera è stata presa da un'altra app."))
                    }
                }

                override fun onError(device: CameraDevice, error: Int) {
                    device.close()
                    if (camera === device || (camera == null && gen == openGen)) {
                        camera = null
                        lostDevice(L.t("Errore della fotocamera ($error)."))
                    }
                }
            })
        } catch (e: Exception) {
            lostDevice(L.t("Impossibile aprire la fotocamera: ${e.message}"))
        }
    }

    private fun chooseSize(sizes: List<Size>, targetLong: Int): Size {
        if (sizes.isEmpty()) return Size(1920, 1080)
        val wide = sizes.filter { abs(it.width.toFloat() / it.height - 16f / 9f) < 0.02f }
        val pool = wide.ifEmpty { sizes }
        return pool.filter { maxOf(it.width, it.height) >= targetLong }.minByOrNull { it.width * it.height }
            ?: pool.maxBy { it.width * it.height }
    }

    private fun startSession(device: CameraDevice, range: Range<Int>) {
        val surface = cameraSurface ?: return
        val callback = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(s: CameraCaptureSession) {
                if (camera !== device) {
                    try { s.close() } catch (_: Exception) {}
                    return
                }
                session = s
                fpsRange = range
                try {
                    s.setRepeatingRequest(buildRequest(device, range), null, handler)
                    onControlsChanged?.invoke()
                } catch (e: Exception) {
                    onError(L.t("La fotocamera non parte: ${e.message}"))
                }
            }

            override fun onConfigureFailed(s: CameraCaptureSession) {
                if (camera !== device) return // fotocamera vecchia, già sostituita
                onError(L.t("Configurazione della fotocamera non riuscita."))
            }
        }
        try {
            device.createCaptureSession(
                SessionConfiguration(SessionConfiguration.SESSION_REGULAR, listOf(OutputConfiguration(surface)), executor, callback)
            )
        } catch (e: Exception) {
            // la fotocamera è stata chiusa nel frattempo (es. cambio veloce): ci pensa l'apertura più recente
            Log.w(TAG, "sessione non creata: ${e.message}")
        }
    }

    // ---------------------------------------------------------------- OpenGL

    private fun setupGl() {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        check(EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) { "eglInitialize" }
        val attribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
            EGL_RECORDABLE_ANDROID, 1, EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val num = IntArray(1)
        check(EGL14.eglChooseConfig(eglDisplay, attribs, 0, configs, 0, 1, num, 0) && num[0] > 0) { "eglChooseConfig" }
        eglConfig = configs[0]
        eglContext = EGL14.eglCreateContext(
            eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0
        )
        check(eglContext != EGL14.EGL_NO_CONTEXT) { "eglCreateContext" }
        pbuffer = EGL14.eglCreatePbufferSurface(
            eglDisplay, eglConfig, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0
        )
        EGL14.eglMakeCurrent(eglDisplay, pbuffer, pbuffer, eglContext)

        program = buildProgram()
        val tex = IntArray(1)
        GLES20.glGenTextures(1, tex, 0)
        texId = tex[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        val st = SurfaceTexture(texId)
        st.setDefaultBufferSize(captureSize.width, captureSize.height)
        st.setOnFrameAvailableListener({ if (ticking) newFrame = true else drawFrame() }, handler)
        surfaceTexture = st
        cameraSurface = Surface(st)
    }

    private fun buildProgram(): Int {
        fun shader(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src)
            GLES20.glCompileShader(s)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "shader: " + GLES20.glGetShaderInfoLog(s) }
            return s
        }
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, shader(GLES20.GL_VERTEX_SHADER, VERTEX))
        GLES20.glAttachShader(p, shader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT))
        GLES20.glLinkProgram(p)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { "link: " + GLES20.glGetProgramInfoLog(p) }
        return p
    }

    // Nuovo codificatore (all'avvio o quando il telefono passa da verticale a orizzontale).
    fun setEncoderSurface(surface: Surface?, width: Int, height: Int) {
        handler.post {
            if (eglDisplay == EGL14.EGL_NO_DISPLAY) return@post
            if (encoderSurface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglMakeCurrent(eglDisplay, pbuffer, pbuffer, eglContext)
                EGL14.eglDestroySurface(eglDisplay, encoderSurface)
                encoderSurface = EGL14.EGL_NO_SURFACE
            }
            if (surface != null) {
                encoderSurface = EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, surface, intArrayOf(EGL14.EGL_NONE), 0)
                encoderW = width
                encoderH = height
            }
        }
    }

    // Anteprima nell'app (null quando l'app non è in primo piano).
    fun setPreviewSurface(surface: Surface?, width: Int, height: Int) {
        handler.post {
            if (eglDisplay == EGL14.EGL_NO_DISPLAY) return@post
            if (previewSurface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglMakeCurrent(eglDisplay, pbuffer, pbuffer, eglContext)
                EGL14.eglDestroySurface(eglDisplay, previewSurface)
                previewSurface = EGL14.EGL_NO_SURFACE
            }
            if (surface != null && surface.isValid) {
                previewSurface = try {
                    EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, surface, intArrayOf(EGL14.EGL_NONE), 0)
                } catch (e: Exception) {
                    EGL14.EGL_NO_SURFACE
                }
                previewW = width
                previewH = height
            }
        }
    }

    fun setRotation(degrees: Int) {
        handler.post { rotation = degrees }
    }

    private fun drawFrame() {
        if (eglDisplay == EGL14.EGL_NO_DISPLAY) return
        val st = surfaceTexture ?: return
        val update = !ticking || newFrame
        newFrame = false
        if (encoderSurface == EGL14.EGL_NO_SURFACE && previewSurface == EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(eglDisplay, pbuffer, pbuffer, eglContext)
            if (update) st.updateTexImage()
            return
        }
        EGL14.eglMakeCurrent(eglDisplay, pbuffer, pbuffer, eglContext)
        if (update) {
            st.updateTexImage()
            st.getTransformMatrix(stMatrix)
        }
        val now = System.nanoTime()
        val ov = overlay
        if (ov !== activeOverlay) {
            activeOverlay?.glRelease()
            activeOverlay = ov
        }

        if (encoderSurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(eglDisplay, encoderSurface, encoderSurface, eglContext)
            // In diretta e verso OBS la frontale va dritta (le scritte si leggono), se non si è scelto lo specchio.
            drawCamera(0, 0, encoderW, encoderH, rotMatrix(rotation, unmirror = front && !mirrorOutput), ov)
            ov?.glDraw(0, 0, encoderW, encoderH, false)
            EGLExt.eglPresentationTimeANDROID(eglDisplay, encoderSurface, now)
            EGL14.eglSwapBuffers(eglDisplay, encoderSurface)
        }
        if (previewSurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(eglDisplay, previewSurface, previewSurface, eglContext)
            GLES20.glViewport(0, 0, previewW, previewH)
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            // L'anteprima mostra la stessa inquadratura che arriva a OBS, adattata al riquadro.
            val outW = if (encoderW > 0) encoderW else if (plannedW > 0) plannedW else naturalSize().width
            val outH = if (encoderH > 0) encoderH else if (plannedH > 0) plannedH else naturalSize().height
            val raw = previewRaw
            val scale = if (raw) maxOf(previewW.toFloat() / outW, previewH.toFloat() / outH)
            else minOf(previewW.toFloat() / outW, previewH.toFloat() / outH)
            val w = (outW * scale).toInt()
            val h = (outH * scale).toInt()
            drawCamera((previewW - w) / 2, (previewH - h) / 2, w, h, rotMatrix(rotation, unmirror = front && !mirrorPreview), if (raw) null else ov)
            if (!raw) ov?.glDraw((previewW - w) / 2, (previewH - h) / 2, w, h, true)
            EGL14.eglSwapBuffers(eglDisplay, previewSurface)
        }
    }

    // Sfondo nero e fotocamera nel suo riquadro (o niente se la scena non la usa).
    private fun drawCamera(x: Int, y: Int, w: Int, h: Int, rot: FloatArray, ov: GlOverlay?) {
        val r = if (ov == null) android.graphics.RectF(0f, 0f, 1f, 1f) else ov.cameraRect()
        GLES20.glViewport(x, y, w, h)
        GLES20.glEnable(GLES20.GL_SCISSOR_TEST)
        GLES20.glScissor(x, y, w, h)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
        if (r == null) return
        draw(
            (x + r.left * w).toInt(), (y + (1f - r.bottom) * h).toInt(),
            (r.width() * w).toInt().coerceAtLeast(1), (r.height() * h).toInt().coerceAtLeast(1), rot
        )
        GLES20.glViewport(x, y, w, h)
    }

    private fun draw(x: Int, y: Int, w: Int, h: Int, rot0: FloatArray) {
        // Ritaglio al centro: l'immagine resta dritta e senza deformazioni anche se il riquadro
        // ha un'altra forma (es. telefono in verticale e uscita orizzontale).
        val nat = naturalSize()
        val swap = rotation % 180 != 0
        val ia = if (swap) nat.height.toFloat() / nat.width else nat.width.toFloat() / nat.height
        val oa = w.toFloat() / h
        val su = if (oa < ia) oa / ia else 1f
        val sv = if (oa > ia) ia / oa else 1f
        val rot = rot0.copyOf()
        val a = rot0[0]; val d = rot0[1]; val b = rot0[4]; val e = rot0[5]
        rot[0] = a * su; rot[1] = d * su; rot[4] = b * sv; rot[5] = e * sv
        rot[12] = rot0[12] + a * 0.5f * (1 - su) + b * 0.5f * (1 - sv)
        rot[13] = rot0[13] + d * 0.5f * (1 - su) + e * 0.5f * (1 - sv)
        GLES20.glViewport(x, y, w, h)
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        val pos = GLES20.glGetAttribLocation(program, "aPosition")
        val tc = GLES20.glGetAttribLocation(program, "aTexCoord")
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "uTexMatrix"), 1, false, stMatrix, 0)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "uRotMatrix"), 1, false, rot, 0)
        GLES20.glEnableVertexAttribArray(pos)
        GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glEnableVertexAttribArray(tc)
        GLES20.glVertexAttribPointer(tc, 2, GLES20.GL_FLOAT, false, 0, uv)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(pos)
        GLES20.glDisableVertexAttribArray(tc)
    }

    // Trasforma le coordinate dell'uscita in quelle dell'immagine dritta (posizione naturale).
    // x' = a*u + b*v + c ; y' = d*u + e*v + f
    private fun affine(a: Float, b: Float, c: Float, d: Float, e: Float, f: Float) = FloatArray(16).also {
        it[0] = a; it[1] = d; it[4] = b; it[5] = e; it[12] = c; it[13] = f; it[10] = 1f; it[15] = 1f
    }

    private fun rotMatrix(degrees: Int, unmirror: Boolean): FloatArray {
        val r = when (degrees) {
            90 -> affine(0f, 1f, 0f, -1f, 0f, 1f)    // telefono girato a sinistra
            180 -> affine(-1f, 0f, 1f, 0f, -1f, 1f)  // a testa in giù
            270 -> affine(0f, -1f, 1f, 1f, 0f, 0f)   // telefono girato a destra
            else -> affine(1f, 0f, 0f, 0f, 1f, 0f)
        }
        if (!unmirror) return r
        val m = affine(-1f, 0f, 1f, 0f, 1f, 0f)
        return FloatArray(16).also { Matrix.multiplyMM(it, 0, r, 0, m, 0) }
    }

    private fun floatBuffer(vararg v: Float): FloatBuffer =
        ByteBuffer.allocateDirect(v.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(v)
            position(0)
        }

    // Bloccante: quando torna, OpenGL non disegna più sul codificatore (che si può liberare).
    fun close() {
        val done = java.util.concurrent.CountDownLatch(1)
        val posted = handler.post {
            try {
                session?.close()
            } catch (_: Exception) {
            }
            session = null
            camera?.close()
            camera = null
            ticking = false
            surfaceTexture?.setOnFrameAvailableListener(null)
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                try {
                    EGL14.eglMakeCurrent(eglDisplay, pbuffer, pbuffer, eglContext)
                    activeOverlay?.glRelease()
                } catch (_: Exception) {
                }
                activeOverlay = null
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (encoderSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, encoderSurface)
                if (previewSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, previewSurface)
                if (pbuffer != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, pbuffer)
                EGL14.eglDestroyContext(eglDisplay, eglContext)
                EGL14.eglTerminate(eglDisplay)
            }
            encoderSurface = EGL14.EGL_NO_SURFACE
            previewSurface = EGL14.EGL_NO_SURFACE
            eglDisplay = EGL14.EGL_NO_DISPLAY
            cameraSurface?.release()
            surfaceTexture?.release()
            surfaceTexture = null
            done.countDown()
            thread.quitSafely()
        }
        if (posted && Thread.currentThread() !== thread) done.await(3, java.util.concurrent.TimeUnit.SECONDS)
    }
}
