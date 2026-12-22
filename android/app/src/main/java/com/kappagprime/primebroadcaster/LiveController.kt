package com.kappagprime.primebroadcaster

import android.Manifest
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.widget.ScrollView
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.materialswitch.MaterialSwitch

// Riquadro con le proporzioni dell'immagine in diretta (16:9 o 9:16), centrato nello spazio libero.
class AspectFrame(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {
    var aspect = 16f / 9f
        set(v) {
            if (field != v) {
                field = v
                requestLayout()
            }
        }

    // Tutto schermo: l'immagine riempie lo schermo (i bordi che escono si tagliano solo nell'anteprima)
    var cover = false
        set(v) {
            if (field != v) {
                field = v
                requestLayout()
            }
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        var fw = w
        var fh = (w / aspect).toInt()
        if (cover) {
            if (fh < h) {
                fh = h
                fw = (h * aspect).toInt()
            }
        } else if (fh > h) {
            fh = h
            fw = (h * aspect).toInt()
        }
        super.onMeasure(MeasureSpec.makeMeasureSpec(fw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(fh, MeasureSpec.EXACTLY))
    }
}

// Riquadri di alert e chat da trascinare (al centro) e ridimensionare (angolo in basso a destra).
class LayoutEditView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private val density = resources.displayMetrics.density
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
        pathEffect = DashPathEffect(floatArrayOf(10 * density, 6 * density), 0f)
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 14 * density
        color = 0xFFFFFFFF.toInt()
        isFakeBoldText = true
        setShadowLayer(3 * density, 0f, 1 * density, 0xFF000000.toInt())
    }
    private val handle = 34 * density

    // Cestino in alto a sinistra di ogni riquadro (chiede conferma il controller)
    var onDelete: ((LiveOverlay.Box) -> Unit)? = null

    // Editor: tieni premuto un widget per selezionarlo (trema, cornice illuminata) e regolarne la trasparenza
    var selectedKey: String? = null
        set(v) {
            field = v
            invalidate()
        }
    var onSelect: ((LiveOverlay.Box?) -> Unit)? = null
    private var pressBox: LiveOverlay.Box? = null
    private var downX = 0f
    private var downY = 0f
    private val longPress = Runnable {
        val b = pressBox ?: return@Runnable
        selectedKey = b.key
        drag = null
        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        onSelect?.invoke(b)
    }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 8f * density
        color = 0x40FFC83D
    }
    private val solid = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        color = 0xFFFFC83D.toInt()
    }
    private val tagText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 10 * resources.displayMetrics.scaledDensity
        color = 0xFFFFC83D.toInt()
        typeface = androidx.core.content.res.ResourcesCompat.getFont(context, R.font.inter_semibold)
    }
    private val tagBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x990A0A0F.toInt() }
    private val tagLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = 0x66FFC83D
    }
    private val eye = androidx.core.content.ContextCompat.getDrawable(context, R.drawable.fs_ic_eye)?.mutate()?.apply { setTint(0xFFFFC83D.toInt()) }

    // Sotto la cornice: «cosa vedi tu: trasparenza N%» se per te il widget non è pieno
    private fun drawMeTag(canvas: Canvas, px: RectF, pct: Int) {
        val text = L.t("cosa vedi tu: trasparenza $pct%")
        val ic = 11 * density
        val padH = 8 * density
        val h = 20 * density
        val w = padH * 2 + ic + 4 * density + tagText.measureText(text)
        val r = RectF(px.left, px.bottom + 6 * density, px.left + w, px.bottom + 6 * density + h)
        canvas.drawRoundRect(r, h / 2, h / 2, tagBg)
        canvas.drawRoundRect(r, h / 2, h / 2, tagLine)
        eye?.setBounds((r.left + padH).toInt(), (r.centerY() - ic / 2).toInt(), (r.left + padH + ic).toInt(), (r.centerY() + ic / 2).toInt())
        eye?.draw(canvas)
        canvas.drawText(text, r.left + padH + ic + 4 * density, r.centerY() + tagText.textSize * 0.36f, tagText)
    }
    private var drag: LiveOverlay.Box? = null
    private var mode = 0 // 0 sposta, 1 ridimensiona, 2 ritaglia
    private var side = 0 // lato del ritaglio: 1 sinistra, 2 sopra, 3 destra, 4 sotto
    private var lastX = 0f
    private var lastY = 0f
    private var pinchStart = 0f
    private var pinchRect: RectF? = null

    private fun colorFor(key: String) = when (key) {
        "chat" -> 0xFF00E5FF.toInt()
        "alert" -> 0xFFFFC400.toInt()
        else -> 0xFFFF4FD8.toInt()
    }

    override fun onDraw(canvas: Canvas) {
        val ov = Live.overlay ?: return
        for (box in ov.boxes()) {
            val r = ov.rectOf(box.key) ?: continue
            val px = RectF(r.left * width, r.top * height, r.right * width, r.bottom * height)
            if (box.key != "camera") {
                val me = ov.transMe(box.key)
                if (me > 0) drawMeTag(canvas, px, me)
            }
            if (box.key == selectedKey) {
                // trema e la cornice resta illuminata
                val t = (System.currentTimeMillis() % 250L) / 250f
                canvas.save()
                canvas.rotate(0.6f * kotlin.math.sin(t * 2 * Math.PI).toFloat(), px.centerX(), px.centerY())
                canvas.drawRoundRect(px, 10 * density, 10 * density, glow)
                canvas.drawRoundRect(px, 10 * density, 10 * density, solid)
                canvas.restore()
                postInvalidateOnAnimation()
            }
            val color = colorFor(box.key)
            stroke.color = color
            fill.color = (color and 0x00FFFFFF) or 0x22000000
            canvas.drawRect(px, fill)
            canvas.drawRect(px, stroke)
            fill.color = 0xCC000000.toInt()
            val tp = trashAt(px)
            canvas.drawCircle(tp.x, tp.y, handle / 2f, fill)
            canvas.drawText("🗑", tp.x - label.textSize * 0.55f, tp.y + label.textSize * 0.38f, label)
            if (small(px)) canvas.drawText(box.label, tp.x + handle * 0.7f, tp.y + label.textSize * 0.38f, label)
            else canvas.drawText(box.label, px.left + handle * 1.3f, px.top + 20 * density, label)
            if (ov.web(box.key)?.hasMedia == true) {
                // ⏯ pausa/play e ⟲ ricomincia, in basso a sinistra
                fill.color = 0xCC000000.toInt()
                canvas.drawCircle(px.left + handle * 0.6f, px.bottom - handle * 0.6f, handle / 2f, fill)
                canvas.drawCircle(px.left + handle * 1.8f, px.bottom - handle * 0.6f, handle / 2f, fill)
                canvas.drawText("⏯", px.left + handle * 0.6f - label.textSize * 0.55f, px.bottom - handle * 0.6f + label.textSize * 0.38f, label)
                canvas.drawText("⟲", px.left + handle * 1.8f - label.textSize * 0.4f, px.bottom - handle * 0.6f + label.textSize * 0.38f, label)
            }
            val locked = ov.isLocked(box.key)
            fill.color = if (locked) 0xFFEB0400.toInt() else 0xCC000000.toInt()
            val lp = lockAt(px)
            canvas.drawCircle(lp.x, lp.y, handle / 2f, fill)
            canvas.drawText(if (locked) "🔒" else "🔓", lp.x - label.textSize * 0.55f, lp.y + label.textSize * 0.38f, label)
            if (!locked) {
                fill.color = color
                canvas.drawCircle(px.right, px.bottom, handle / 2.2f, fill)
                if (ov.web(box.key) != null) {
                    // maniglie del ritaglio a metà dei lati
                    fill.color = 0xFFFFFFFF.toInt()
                    val w = 5 * density
                    val l = 18 * density
                    canvas.drawRect(px.left - w, px.centerY() - l, px.left + w, px.centerY() + l, fill)
                    canvas.drawRect(px.right - w, px.centerY() - l, px.right + w, px.centerY() + l, fill)
                    canvas.drawRect(px.centerX() - l, px.top - w, px.centerX() + l, px.top + w, fill)
                    canvas.drawRect(px.centerX() - l, px.bottom - w, px.centerX() + l, px.bottom + w, fill)
                }
            }
        }
    }

    private fun near(x: Float, y: Float, px: Float, py: Float, d: Float) = kotlin.math.hypot(x - px, y - py) < d

    // Riquadri piccoli: cestino e lucchetto stanno fuori, sopra gli angoli, così il riquadro resta libero da prendere
    private fun small(px: RectF) = px.width() < handle * 3.2f || px.height() < handle * 2.4f
    private fun trashAt(px: RectF) = if (small(px)) android.graphics.PointF(px.left - handle * 0.55f, px.top - handle * 0.55f)
        else android.graphics.PointF(px.left + handle * 0.6f, px.top + handle * 0.6f)
    private fun lockAt(px: RectF) = if (small(px)) android.graphics.PointF(px.right + handle * 0.55f, px.top - handle * 0.55f)
        else android.graphics.PointF(px.right - handle * 0.6f, px.top + handle * 0.6f)
    // cestino e lucchetto scattano solo con un tocco (non sfiorandoli o trascinando)
    private var tapAction: (() -> Unit)? = null

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val ov = Live.overlay ?: return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                drag = null
                pinchRect = null
                downX = e.x
                downY = e.y
                tapAction = null
                removeCallbacks(longPress)
                // tieni premuto un widget (non la fotocamera) per selezionarlo; un tocco fuori lo deseleziona
                pressBox = ov.boxes().asReversed().firstOrNull { b ->
                    b.key != "camera" && ov.rectOf(b.key)?.contains(e.x / width, e.y / height) == true
                }
                if (pressBox != null) postDelayed(longPress, 450)
                else if (selectedKey != null) {
                    selectedKey = null
                    onSelect?.invoke(null)
                }
                val boxes = ov.boxes().asReversed()
                for (box in boxes) {
                    val r = ov.rectOf(box.key) ?: continue
                    val bpx = RectF(r.left * width, r.top * height, r.right * width, r.bottom * height)
                    val tp = trashAt(bpx)
                    if (near(e.x, e.y, tp.x, tp.y, handle * 0.7f)) {
                        removeCallbacks(longPress)
                        tapAction = { onDelete?.invoke(box) }
                        return true
                    }
                    val wl = ov.web(box.key)
                    if (wl?.hasMedia == true) {
                        if (near(e.x, e.y, r.left * width + handle * 0.6f, r.bottom * height - handle * 0.6f, handle * 0.6f)) {
                            wl.togglePlay(); return true
                        }
                        if (near(e.x, e.y, r.left * width + handle * 1.8f, r.bottom * height - handle * 0.6f, handle * 0.6f)) {
                            wl.restart(); return true
                        }
                    }
                    val lp = lockAt(bpx)
                    if (near(e.x, e.y, lp.x, lp.y, handle * 0.7f)) {
                        removeCallbacks(longPress)
                        tapAction = {
                            ov.setLocked(box.key, !ov.isLocked(box.key))
                            invalidate()
                        }
                        return true
                    }
                }
                loop@ for (box in boxes) {
                    if (ov.isLocked(box.key)) continue
                    val r = ov.rectOf(box.key) ?: continue
                    val l = r.left * width
                    val t = r.top * height
                    val rr = r.right * width
                    val b = r.bottom * height
                    if (near(e.x, e.y, rr, b, handle)) {
                        drag = box; mode = 1; break@loop
                    }
                    if (ov.web(box.key) != null) {
                        val cx = (l + rr) / 2
                        val cy = (t + b) / 2
                        side = when {
                            near(e.x, e.y, l, cy, handle) -> 1
                            near(e.x, e.y, cx, t, handle) -> 2
                            near(e.x, e.y, rr, cy, handle) -> 3
                            near(e.x, e.y, cx, b, handle) -> 4
                            else -> 0
                        }
                        if (side != 0) {
                            drag = box; mode = 2; break@loop
                        }
                    }
                }
                if (drag == null) for (box in boxes) {
                    if (ov.isLocked(box.key)) continue
                    val r = ov.rectOf(box.key) ?: continue
                    if (r.contains(e.x / width, e.y / height)) {
                        drag = box; mode = 0; break
                    }
                }
                lastX = e.x
                lastY = e.y
                parent?.requestDisallowInterceptTouchEvent(true)
                return true // anche fuori dai riquadri: serve per il pinch con due dita
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                removeCallbacks(longPress)
                // due dita: pizzica per ingrandire o rimpicciolire il riquadro toccato (o quello tra le dita)
                if (drag == null && e.pointerCount >= 2) {
                    val mx = (e.getX(0) + e.getX(1)) / 2 / width
                    val my = (e.getY(0) + e.getY(1)) / 2 / height
                    drag = ov.boxes().asReversed().firstOrNull { b -> !ov.isLocked(b.key) && ov.rectOf(b.key)?.contains(mx, my) == true }
                }
                val box = drag ?: return true
                if (e.pointerCount >= 2) {
                    pinchStart = kotlin.math.hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1)).coerceAtLeast(1f)
                    pinchRect = ov.rectOf(box.key)
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (kotlin.math.hypot(e.x - downX, e.y - downY) > 10 * density) {
                    removeCallbacks(longPress)
                    tapAction = null
                }
                val box = drag ?: return false
                val start = pinchRect
                if (start != null && e.pointerCount >= 2) {
                    val f = kotlin.math.hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1)) / pinchStart
                    val w = (start.width() * f).coerceIn(0.08f, 3f)
                    val h = if (box.aspect != null) w * Live.outW / box.aspect / Live.outH else (start.height() * f).coerceIn(0.06f, 3f)
                    val r = RectF(start.centerX() - w / 2, start.centerY() - h / 2, start.centerX() + w / 2, start.centerY() + h / 2)
                    ov.setRectOf(box.key, r, persist = false)
                    invalidate()
                    return true
                }
                val dx = (e.x - lastX) / width
                val dy = (e.y - lastY) / height
                lastX = e.x
                lastY = e.y
                val r = ov.rectOf(box.key) ?: return false
                when (mode) {
                    1 -> {
                        r.right = (r.right + dx).coerceIn(r.left + 0.08f, 3f)
                        val aspect = box.aspect
                        if (aspect != null) r.bottom = r.top + r.width() * Live.outW / aspect / Live.outH
                        else r.bottom = (r.bottom + dy).coerceIn(r.top + 0.06f, 3f)
                    }
                    2 -> {
                        val wl = ov.web(box.key) ?: return false
                        val c = RectF(wl.crop)
                        // quanto della pagina c'è in un'unità dell'immagine
                        val perX = (1f - c.left - c.right) / r.width()
                        val perY = (1f - c.top - c.bottom) / r.height()
                        when (side) {
                            1 -> { val n = (c.left + dx * perX).coerceIn(0f, 0.95f - c.right); r.left += (n - c.left) / perX; c.left = n }
                            3 -> { val n = (c.right - dx * perX).coerceIn(0f, 0.95f - c.left); r.right -= (n - c.right) / perX; c.right = n }
                            2 -> { val n = (c.top + dy * perY).coerceIn(0f, 0.95f - c.bottom); r.top += (n - c.top) / perY; c.top = n }
                            4 -> { val n = (c.bottom - dy * perY).coerceIn(0f, 0.95f - c.top); r.bottom -= (n - c.bottom) / perY; c.bottom = n }
                        }
                        ov.setCrop(box.key, c, persist = false)
                    }
                    else -> {
                        val nx = (r.left + dx).coerceIn(-r.width() + 0.05f, 0.95f)
                        val ny = (r.top + dy).coerceIn(-r.height() + 0.05f, 0.95f)
                        r.offsetTo(nx, ny)
                    }
                }
                ov.setRectOf(box.key, r, persist = false)
                invalidate()
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                pinchRect = null
                // si continua col dito rimasto
                val keep = if (e.actionIndex == 0) 1 else 0
                lastX = e.getX(keep)
                lastY = e.getY(keep)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPress)
                val tap = tapAction
                tapAction = null
                if (tap != null && e.actionMasked == MotionEvent.ACTION_UP) tap()
                drag?.let { b ->
                    ov.rectOf(b.key)?.let { ov.setRectOf(b.key, it, persist = true) }
                    if (mode == 2) ov.web(b.key)?.let { ov.setCrop(b.key, it.crop, persist = true) }
                }
                drag = null
                pinchRect = null
                invalidate()
                return true
            }
        }
        return false
    }
}

// Pagina «Diretta»: anteprima, comandi e impostazioni della diretta dal telefono.
class LiveController(
    private val activity: AppCompatActivity,
    private val root: View,
    private val onLiveChanged: (Boolean) -> Unit,
) : LiveFull.Host {
    // Diretta a tutto schermo: MainActivity nasconde la barra in basso e quelle di Android
    var onFullChanged: ((bars: Boolean, nav: Boolean) -> Unit)? = null

    // Spazio occupato dalla barra dell'app sopra la Diretta (la mette MainActivity)
    fun setNavSpace(bottom: Int, end: Int) {
        navSpace = intArrayOf(bottom, end)
        full?.setNavSpace(bottom, end)
    }
    private var navSpace = intArrayOf(0, 0)
    private val main = Handler(Looper.getMainLooper())
    private val prefs = activity.getSharedPreferences("live", Context.MODE_PRIVATE)
    private val frame: AspectFrame = root.findViewById(R.id.liveFrame)
    private val preview: SurfaceView = root.findViewById(R.id.livePreview)
    private val edit: LayoutEditView = root.findViewById(R.id.liveEdit)
    private val badge: TextView = root.findViewById(R.id.liveBadge)
    private val statusText: TextView = root.findViewById(R.id.liveStatus)
    private val chatRow: View = root.findViewById(R.id.liveChatRow)
    private val chatInput: EditText = root.findViewById(R.id.liveChatInput)
    private val go: MaterialButton = root.findViewById(R.id.liveGo)
    private val micButton: MaterialButton = root.findViewById(R.id.liveMic)
    private val pauseButton: MaterialButton = root.findViewById(R.id.livePause)
    private val clearVoice = Runnable { render() }
    private val layoutButton: MaterialButton = root.findViewById(R.id.liveLayout)
    private val scenesScroll: View = root.findViewById(R.id.liveScenesScroll)
    private val scenesRow: LinearLayout = root.findViewById(R.id.liveScenes)
    private var scenesKey = ""
    private val box: android.widget.FrameLayout = root.findViewById(R.id.liveBox)
    private var full: LiveFull? = null
    private var fullOn = false
    private class Saved(val vis: Int, val pad: IntArray, val margins: IntArray?)
    private val saved = HashMap<View, Saved>()
    private var savedBoxBg: android.graphics.drawable.Drawable? = null
    // Indietro mentre sistemi le posizioni: chiude «Posizioni» (come «Fatto»)
    private val backFromEditing = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = setEditing(false)
    }

    private var visible = false
    private var started = false
    private var editing = false
    private var surfaceReady = false
    private var wasLive = false

    // Titolo e categoria scelti (salvati su Twitch alla partenza della diretta)
    private var title: String? = null
    private var gameId: String? = null
    private var gameName: String? = null
    private var channelLoaded = false

    private var chatOpen = false
    private val listener: () -> Unit = { render() }
    private val micColors = micButton.textColors

    // Chiediamo i permessi una volta sola per apertura: se l'utente dice no (o Android non mostra più la richiesta)
    // non si richiede di nuovo, altrimenti si entra in un giro infinito che fa chiudere l'app
    private var permissionsAsked = false

    private val permissions = activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r[Manifest.permission.CAMERA] == false) {
            statusText.visibility = View.VISIBLE
            statusText.text = L.t("Senza il permesso della fotocamera non posso andare in diretta.")
            return@registerForActivityResult
        }
        if (r[Manifest.permission.RECORD_AUDIO] == false) toast(L.t("Senza microfono la diretta va senza audio."))
        startPreviewIfReady()
    }

    init {
        WidgetInfo.init(activity)
        preview.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {}
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                surfaceReady = true
                Live.setPreviewSurface(holder.surface, width, height)
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                surfaceReady = false
                Live.setPreviewSurface(null, 0, 0)
            }
        })
        root.findViewById<View>(R.id.liveFlip).setOnClickListener { Live.switchCamera() }
        micButton.setOnClickListener { Live.micMuted = !Live.micMuted }
        pauseButton.setOnClickListener { askPause() }
        activity.onBackPressedDispatcher.addCallback(activity, backFromEditing)
        // interfono: scritta «Mario ti parla» mentre arriva la voce del regista (si sente solo in cuffia)
        Intercom.Listener.onVoice = {
            render()
            root.removeCallbacks(clearVoice)
            root.postDelayed(clearVoice, 1_600)
        }
        root.findViewById<View>(R.id.liveChatToggle).setOnClickListener {
            chatOpen = !chatOpen
            render()
        }
        statusText.setOnClickListener {
            Live.error = null
            statusText.visibility = View.GONE
        }
        layoutButton.setOnClickListener { setEditing(!editing) }
        root.findViewById<View>(R.id.liveSources).setOnClickListener { addSourceMenu() }
        edit.onDelete = { box -> deleteBox(box) }
        edit.onSelect = { b -> showWidgetPanel(b) }
        root.findViewById<View>(R.id.liveSettings).setOnClickListener { openSettings() }
        go.setOnClickListener { onGo() }
        root.findViewById<View>(R.id.liveChatSend).setOnClickListener { sendChat() }
        chatInput.setOnEditorActionListener { _, id, _ ->
            if (id == EditorInfo.IME_ACTION_SEND) {
                sendChat()
                true
            } else false
        }
    }

    fun onStart() {
        started = true
        Live.listen(listener)
        if (visible) startPreviewIfReady()
        render()
    }

    fun onStop() {
        started = false
        Live.unlisten(listener)
        // Senza diretta la fotocamera si spegne appena l'app va in secondo piano
        // (non quando lo schermo gira: la pagina si ricostruisce e riprende la stessa anteprima)
        if (!activity.isChangingConfigurations) Live.closePreview()
    }

    fun setVisible(v: Boolean) {
        if (visible == v) return
        visible = v
        val window = activity.window
        if (v) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            // la tastiera non deve schiacciare la Diretta: salgono solo la riga per scrivere e la chat
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
            lockOrientation()
            followScreen()
            startPreviewIfReady()
            loadChannel()
            applyFull(true) // la Diretta è una schermata sola (stile IRL Pro)
        } else {
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            applyFull(false)
            setEditing(false)
            if (!isLive()) {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                Live.closePreview()
            }
        }
        render()
    }

    private fun isLive() = Live.phase == Live.Phase.LIVE || Live.phase == Live.Phase.STARTING || Live.phase == Live.Phase.RECONNECTING

    private fun wantLandscape() = prefs.getBoolean("landscape", true)

    // Rotazione automatica del telefono accesa?
    private fun autoRotate() = try {
        android.provider.Settings.System.getInt(activity.contentResolver, android.provider.Settings.System.ACCELEROMETER_ROTATION, 0) == 1
    } catch (_: Exception) {
        false
    }

    // Fuori diretta, con la rotazione automatica, la pagina gira insieme al telefono (verticale ↔ orizzontale).
    // In diretta il verso resta quello della diretta (non si può cambiare a metà): girano solo i tasti.
    private fun lockOrientation() {
        // USER segue il telefono e rispetta la rotazione bloccata: se è bloccata in verticale, resta verticale
        val want = if (isLive()) {
            if (wantLandscape()) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        } else ActivityInfo.SCREEN_ORIENTATION_USER
        if (activity.requestedOrientation != want) activity.requestedOrientation = want
    }

    // Il verso della diretta segue quello dello schermo, senza passare dalle impostazioni
    private fun followScreen() {
        if (isLive()) return
        val land = activity.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        if (land != wantLandscape()) {
            prefs.edit().putBoolean("landscape", land).apply()
            if (Live.phase == Live.Phase.PREVIEW) Live.closePreview()
        }
    }

    private fun startPreviewIfReady() {
        if (!visible || !started) return
        if (!Demo.usable) {
            statusText.visibility = View.VISIBLE
            statusText.text = L.t("Prima accedi con Twitch (pagina «Invia al PC»).")
            return
        }
        if (StreamState.running) {
            statusText.visibility = View.VISIBLE
            statusText.text = L.t("Il telefono sta già mandando le immagini al PC: fermalo da «Invia al PC» per andare in diretta da qui.")
            return
        }
        val wanted = mutableListOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) wanted += Manifest.permission.POST_NOTIFICATIONS
        val missing = wanted.filter { ContextCompat.checkSelfPermission(activity, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) {
            if (missing.contains(Manifest.permission.CAMERA) || missing.contains(Manifest.permission.RECORD_AUDIO)) {
                if (!permissionsAsked) {
                    permissionsAsked = true
                    permissions.launch(missing.toTypedArray())
                    return
                }
                if (missing.contains(Manifest.permission.CAMERA)) {
                    statusText.visibility = View.VISIBLE
                    statusText.text = L.t("Manca il permesso della fotocamera: attivalo da Impostazioni del telefono › App › Prime Broadcaster › Autorizzazioni.")
                    return
                }
            }
        }
        if (Live.phase == Live.Phase.OFF) {
            Live.chimeOn = prefs.getBoolean("chime", true)
            Live.startPreview(activity, wantLandscape(), prefs.getBoolean("front", false), prefs.getString("quality", "medium") ?: "medium")
            if (PhoneScenes.current(prefs)?.sources?.any { it.kind == "screen" } == true && !Live.hasProjection) askScreen()
        }
        frame.aspect = Live.outW.toFloat() / Live.outH
        if (surfaceReady && preview.holder.surface.isValid) {
            Live.setPreviewSurface(preview.holder.surface, preview.width, preview.height)
        }
        Live.overlay?.placeholder = editing && !isLive()
        Live.overlay?.onLayoutChanged = { edit.invalidate() }
    }

    private fun restartPreview() {
        if (isLive()) return
        Live.closePreview()
        lockOrientation()
        main.postDelayed({ startPreviewIfReady() }, 400)
    }

    // Tutto schermo: mentre sistemi le posizioni restano solo l'immagine e il tasto «Fatto»
    // «Fatto» ben visibile anche sopra widget gialli: bordo scuro e bianco, e pulsa finché sei nell'Editor
    private val donePulse by lazy {
        android.animation.AnimatorSet().apply {
            val sx = android.animation.ObjectAnimator.ofFloat(fullDone, View.SCALE_X, 1f, 1.12f)
            val sy = android.animation.ObjectAnimator.ofFloat(fullDone, View.SCALE_Y, 1f, 1.12f)
            for (a in listOf(sx, sy)) {
                a.repeatCount = android.animation.ValueAnimator.INFINITE
                a.repeatMode = android.animation.ValueAnimator.REVERSE
                a.duration = 600
            }
            playTogether(sx, sy)
        }
    }

    private val fullDone: MaterialButton by lazy {
        MaterialButton(activity).apply {
            text = L.t("✓  Fatto")
            isAllCaps = false
            textSize = 16f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(0xFF14110A.toInt())
            backgroundTintList = android.content.res.ColorStateList.valueOf(0xFFFFC83D.toInt())
            strokeColor = android.content.res.ColorStateList.valueOf(Color.WHITE)
            strokeWidth = dp(3)
            elevation = dp(8).toFloat()
            setPadding(dp(26), dp(12), dp(26), dp(12))
            setOnClickListener { setEditing(false) }
            box.addView(this, android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.TOP or android.view.Gravity.CENTER_HORIZONTAL,
            ).apply { topMargin = dp(16) })
            visibility = View.GONE
        }
    }

    // ---------------------------------------------------------------- Editor: trasparenza del widget scelto
    private var panelKey: String? = null
    private lateinit var liveSlider: FsSlider
    private lateinit var meSlider: FsSlider
    private lateinit var livePct: TextView
    private lateinit var mePct: TextView

    private val widgetPanel: LinearLayout by lazy {
        val d = activity.resources.displayMetrics.density
        fun px(v: Float) = (v * d).toInt()
        val bold = androidx.core.content.res.ResourcesCompat.getFont(activity, R.font.inter_bold)
        val semi = androidx.core.content.res.ResourcesCompat.getFont(activity, R.font.inter_semibold)
        fun chip(bg: Int, fg: Int, text: String, icon: View, iconLeft: Float, iconSize: Float): View {
            val f = android.widget.FrameLayout(activity).apply {
                background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 12 * d; setColor(bg) }
                minimumHeight = px(37f)
            }
            f.addView(TextView(activity).apply {
                this.text = text
                setTextColor(fg)
                typeface = bold
                textSize = 10f
                letterSpacing = 0.04f
                gravity = android.view.Gravity.CENTER
                includeFontPadding = false
                setLineSpacing(0f, 1.25f)
                setPadding(px(26f), px(6f), px(8f), px(6f))
            }, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.CENTER))
            f.addView(icon, android.widget.FrameLayout.LayoutParams(px(iconSize), px(iconSize), android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL).apply { leftMargin = px(iconLeft) })
            return f
        }
        fun pct() = TextView(activity).apply {
            setTextColor(0xFFF4F4F7.toInt())
            typeface = semi
            textSize = 12f
            gravity = android.view.Gravity.END or android.view.Gravity.CENTER_VERTICAL
        }
        fun row(chip: View, slider: FsSlider, pct: TextView) = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(chip, LinearLayout.LayoutParams(px(138f), ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(slider, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = px(10f) })
            addView(pct, LinearLayout.LayoutParams(px(38f), ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = px(10f) })
        }
        val rec = View(activity).apply {
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 2.5f * d; setColor(Color.WHITE) }
        }
        val eye = android.widget.ImageView(activity).apply {
            setImageResource(R.drawable.fs_ic_eye)
            setColorFilter(0xFF14110A.toInt())
        }
        liveSlider = FsSlider(activity, 0xFFFF3B5C.toInt())
        meSlider = FsSlider(activity, 0xFFFFC83D.toInt())
        livePct = pct()
        mePct = pct()
        liveSlider.onChange = { v ->
            panelKey?.let { Live.overlay?.setTrans(it, live = v) }
            livePct.text = "$v%"
        }
        meSlider.onChange = { v ->
            panelKey?.let { Live.overlay?.setTrans(it, me = v) }
            mePct.text = "$v%"
            edit.invalidate()
        }
        val p = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 18 * d
                setColor(0xD10A0A0F.toInt())
                setStroke(px(1f), 0x29FFFFFF)
            }
            setPadding(px(14f), px(14f), px(14f), px(14f))
            isClickable = true
            visibility = View.GONE
        }
        p.addView(row(chip(0xFFFF3B5C.toInt(), Color.WHITE, L.t("COSA VEDONO\nIN LIVE"), rec, 14f, 9f), liveSlider, livePct))
        // «Trasparenza» al centro tra le due barre
        p.addView(LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(View(activity), LinearLayout.LayoutParams(px(148f), 1))
            addView(TextView(activity).apply {
                text = L.t("TRASPARENZA")
                setTextColor(0xFFA6A6B5.toInt())
                typeface = semi
                textSize = 11f
                letterSpacing = 0.08f
                gravity = android.view.Gravity.CENTER
                includeFontPadding = false
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(View(activity), LinearLayout.LayoutParams(px(48f), 1))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(14f)).apply { topMargin = px(6f); bottomMargin = px(6f) })
        p.addView(row(chip(0xFFFFC83D.toInt(), 0xFF14110A.toInt(), L.t("COSA VEDI TU"), eye, 12f, 13f), meSlider, mePct))
        box.addView(p, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.TOP).apply {
            leftMargin = px(12f)
            rightMargin = px(12f)
        })
        p
    }

    private fun showWidgetPanel(b: LiveOverlay.Box?) {
        val ov = Live.overlay
        if (b == null || ov == null) {
            panelKey = null
            if (editing || widgetPanel.visibility == View.VISIBLE) widgetPanel.visibility = View.GONE
            return
        }
        panelKey = b.key
        liveSlider.value = ov.transLive(b.key)
        meSlider.value = ov.transMe(b.key)
        livePct.text = "${liveSlider.value}%"
        mePct.text = "${meSlider.value}%"
        widgetPanel.visibility = View.VISIBLE
        widgetPanel.bringToFront()
        // sotto il widget (lasciando posto alla scritta gialla); se non c'è spazio, sopra
        val d = activity.resources.displayMetrics.density
        val r = ov.rectOf(b.key) ?: return
        val e = IntArray(2)
        val bx = IntArray(2)
        edit.getLocationInWindow(e)
        box.getLocationInWindow(bx)
        val offY = e[1] - bx[1]
        widgetPanel.measure(
            View.MeasureSpec.makeMeasureSpec(box.width - (24 * d).toInt(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val ph = widgetPanel.measuredHeight
        var top = (offY + r.bottom * edit.height + 34 * d).toInt()
        if (top + ph > box.height - 12 * d) top = (offY + r.top * edit.height - ph - 34 * d).toInt()
        top = top.coerceIn((70 * d).toInt(), maxOf((70 * d).toInt(), box.height - ph - (12 * d).toInt()))
        (widgetPanel.layoutParams as android.widget.FrameLayout.LayoutParams).let {
            it.topMargin = top
            widgetPanel.layoutParams = it
        }
    }

    private fun setEditing(v: Boolean) {
        editing = v
        backFromEditing.isEnabled = v
        if (!v) {
            edit.selectedKey = null
            showWidgetPanel(null)
        }
        if (fullOn) {
            full?.root?.visibility = if (v) View.GONE else View.VISIBLE
            fullDone.visibility = if (v) View.VISIBLE else View.GONE
            if (v) {
                val cut = androidx.core.view.ViewCompat.getRootWindowInsets(box)
                    ?.getInsets(androidx.core.view.WindowInsetsCompat.Type.displayCutout() or androidx.core.view.WindowInsetsCompat.Type.statusBars())?.top ?: 0
                (fullDone.layoutParams as? android.widget.FrameLayout.LayoutParams)?.let {
                    it.topMargin = cut + dp(14)
                    fullDone.layoutParams = it
                }
                fullDone.bringToFront()
                donePulse.start()
            } else donePulse.cancel()
        } else if (v || fullDone.visibility == View.VISIBLE) fullDone.visibility = View.GONE
        edit.visibility = if (v) View.VISIBLE else View.GONE
        Live.overlay?.placeholder = v && !isLive()
        edit.invalidate()
        layoutButton.text = if (v) L.t("Fatto") else L.t("Posizioni")
        // Mentre sistemi le posizioni i tasti spariscono: tutta l'immagine resta libera da toccare
        for (id in listOf(R.id.liveFlip, R.id.liveFullBtn, R.id.liveMic, R.id.liveGo, R.id.liveSettings, R.id.liveSources, R.id.liveChatToggle))
            root.findViewById<View>(id).visibility = if (v) View.GONE else View.VISIBLE
        if (v) {
            scenesScroll.visibility = View.GONE
            chatRow.visibility = View.GONE
            statusText.visibility = View.GONE
        } else {
            scenesKey = ""
            render()
        }
    }

    private fun onGo() {
        if (Demo.on && !isLive()) {
            AlertDialog.Builder(activity)
                .setTitle(L.t("Stai provando l'app"))
                .setMessage(L.t("Nella prova non si va in diretta. Entra con Twitch per andare in diretta sul tuo canale."))
                .setPositiveButton(L.t("Accedi con Twitch")) { _, _ -> activity.findViewById<View>(R.id.loginButton)?.performClick() }
                .setNegativeButton(L.t("Chiudi"), null)
                .pop()
            return
        }
        if (isLive()) {
            AlertDialog.Builder(activity)
                .setTitle(L.t("Diretta in corso"))
                .setItems(arrayOf(L.t("Termina la diretta"), L.t("Passa la diretta al PC (OBS)"))) { _, which ->
                    if (which == 0) {
                        Live.stopLive() // la scelta nella finestra è già la conferma
                    } else {
                        toast(L.t("Passo la diretta al PC…"))
                        Live.handoffToPc(activity) { err -> toast(err ?: L.t("Diretta passata a OBS.")) }
                    }
                }
                .setNegativeButton(L.t("Annulla"), null)
                .pop()
            return
        }
        if (Live.phase != Live.Phase.PREVIEW) {
            startPreviewIfReady()
            return
        }
        setEditing(false)
        // La conferma esce subito (un tocco per sbaglio non deve far partire la diretta) e una sola volta:
        // intanto si guarda se OBS è già in diretta; se sì, la finestra diventa «Prendi dal PC».
        if (askingGo) return
        askingGo = true
        var obsAnswered = false
        val confirm = AlertDialog.Builder(activity)
            .setMessage(L.t("Sei sicuro di voler andare in diretta?"))
            .setPositiveButton(L.t("Vai in diretta")) { _, _ -> proceedGo() }
            .setNegativeButton(L.t("Annulla"), null)
            .pop()
        confirm.setOnDismissListener { if (!obsAnswered) askingGo = false }
        ObsLink.request(null, 5000) { _, st, _ ->
            obsAnswered = true
            if (st?.streaming != true || !confirm.isShowing) {
                if (!confirm.isShowing) askingGo = false
                else confirm.setOnDismissListener { askingGo = false }
                return@request
            }
            confirm.setOnDismissListener(null)
            confirm.dismiss()
            AlertDialog.Builder(activity)
                .setMessage(L.t("OBS sul PC è in diretta. Vuoi prendere la diretta dal PC e continuarla col telefono?"))
                .setPositiveButton(L.t("Prendi dal PC")) { _, _ ->
                    toast(L.t("Prendo la diretta dal PC…"))
                    Diag.start("dal PC al telefono, «Prendi dal PC»")
                    Live.handoffFromPc(activity, { proceedGo() }) { err -> if (err != null) toast(err) }
                }
                .setNegativeButton(L.t("Annulla"), null)
                .pop()
                .setOnDismissListener { askingGo = false }
        }
    }

    // Il PC passa la diretta al telefono (dal plugin, quando in OBS premi «Interrompi diretta»):
    // si apre la fotocamera, il telefono va in onda e poi chiude OBS da solo, come con «Prendi dal PC».
    fun takeFromPc(pc: String) {
        if (isLive() || Demo.on) return
        if (editing) setEditing(false)
        toast(if (pc.isNotEmpty()) L.t("«$pc» ti passa la diretta…") else L.t("Il PC ti passa la diretta…"))
        Diag.start("dal PC al telefono, chiesto da OBS")
        val until = System.currentTimeMillis() + 15_000
        fun whenReady() {
            if (Live.phase == Live.Phase.PREVIEW) {
                Live.handoffFromPc(activity, { proceedGo() }) { err -> if (err != null) toast(err) }
                return
            }
            if (System.currentTimeMillis() > until) {
                Diag.fail("fotocamera non partita (fase ${Live.phase})")
                return toast(L.t("La fotocamera non è partita: la diretta resta su OBS."))
            }
            startPreviewIfReady()
            main.postDelayed({ whenReady() }, 400)
        }
        whenReady()
    }

    private var askingGo = false

    private fun proceedGo() {
        if (Live.phase != Live.Phase.PREVIEW) return
        // le chat non fanno suoni: per quelle non serve chiedere niente ad Android
        val web = Live.overlay?.webLayers.orEmpty().filter { it.visible && !it.source.label.contains("chat", ignoreCase = true) }
        if (web.isNotEmpty() && prefs.getBoolean("web_sound", true) && !Live.hasProjection) {
            // Android chiede il permesso per prendere i suoni degli overlay
            val mpm = activity.getSystemService(android.media.projection.MediaProjectionManager::class.java)
            // Schermo intero: serve solo per i suoni dell'app (Android non registra lo schermo per la diretta)
            val intent = if (Build.VERSION.SDK_INT >= 34)
                mpm.createScreenCaptureIntent(android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay())
            else mpm.createScreenCaptureIntent()
            projectionLauncher.launch(intent)
            return
        }
        startLive(0, null)
    }

    // Immagine mostrata mentre la diretta passa dal telefono al PC o al contrario
    private val maskLauncher = activity.registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@registerForActivityResult
        try {
            activity.contentResolver.openInputStream(uri)?.use { input ->
                java.io.File(activity.filesDir, "handoff_mask.img").outputStream().use { input.copyTo(it) }
            }
            toast(L.t("Immagine del passaggio salvata."))
        } catch (e: Exception) {
            toast(L.t("Non riesco a leggere l'immagine."))
        }
    }

    private val projectionLauncher = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == android.app.Activity.RESULT_OK && r.data != null) startLive(r.resultCode, r.data)
        else {
            // Annulla: la diretta NON parte da sola, si chiede cosa fare
            AlertDialog.Builder(activity)
                .setTitle(L.t("Suoni degli overlay"))
                .setMessage(L.t("Android chiede questo permesso a ogni diretta (è una regola del telefono, non si può dare una volta per sempre): serve solo per far sentire in diretta i suoni degli overlay, come gli avvisi. Lo schermo non viene registrato."))
                .setPositiveButton(L.t("Vai in diretta senza suoni")) { _, _ -> startLive(0, null) }
                .setNeutralButton(L.t("Sempre senza suoni")) { _, _ ->
                    prefs.edit().putBoolean("web_sound", false).apply()
                    toast(L.t("Non te lo chiedo più: puoi riattivare i suoni degli overlay dalle Impostazioni della diretta."))
                    startLive(0, null)
                }
                .setNegativeButton(L.t("Non partire"), null)
                .pop()
        }
    }

    private fun startLive(code: Int, projection: android.content.Intent?) {
        if (Live.phase != Live.Phase.PREVIEW) return
        LiveService.start(activity, code, projection)
        Live.goLive()
        if (title != null || gameId != null) saveChannel()
    }

    private fun saveChannel() {
        val t = title
        val g = gameId
        Thread {
            val ok = try {
                PlatformApi.updateChannel(t, g)
            } catch (_: Exception) {
                false
            }
            main.post {
                if (!ok) toast(L.t("Non sono riuscito a cambiare titolo o categoria su ${Auth.platformLabel}: ${PlatformApi.lastError}"))
                else {
                    if (t != null) currentTitle = t
                    gameName?.let { currentGame = it }
                }
            }
        }.start()
    }

    private fun sendChat() {
        val text = chatInput.text.toString().trim()
        if (text.isEmpty()) return
        chatInput.setText("")
        Live.sendChat(text) { err ->
            if (err != null) toast(L.t("Chat: $err"))
            else if (text.startsWith("/")) toast(L.t("Comando eseguito."))
        }
    }

    private fun loadChannel() {
        if (channelLoaded || !PlatformApi.hasTokens) return
        channelLoaded = true
        Thread {
            val info = try {
                PlatformApi.channelInfo()
            } catch (_: Exception) {
                null
            }
            main.post {
                if (info == null) {
                    channelLoaded = false
                    return@post
                }
                if (title == null) currentTitle = info.title
                if (gameId == null) currentGame = info.gameName
            }
        }.start()
    }

    private var currentTitle = ""
    private var currentGame = ""

    // ---------------------------------------------------------------- impostazioni

    // ---------------------------------------------------------------- Impostazioni diretta (riordinate, come la bozza)
    // Restano solo le cose che non ci sono da nessun'altra parte: titolo e categoria si cambiano toccando il titolo,
    // il verso girando il telefono, chat/avvisi/sfondo nello stile della scena, le fonti dal tasto Fonti.
    private fun openSettings() {
        val d = activity.resources.displayMetrics.density
        fun px(v: Float) = (v * d).toInt()
        val inter = androidx.core.content.res.ResourcesCompat.getFont(activity, R.font.inter_regular)
        val interMed = androidx.core.content.res.ResourcesCompat.getFont(activity, R.font.inter_semibold)
        val interBold = androidx.core.content.res.ResourcesCompat.getFont(activity, R.font.inter_bold)
        val grotesk = androidx.core.content.res.ResourcesCompat.getFont(activity, R.font.space_grotesk_semibold)
        fun round(color: Int, r: Float, stroke: Int = 0) = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = r * d
            setColor(color)
            if (stroke != 0) setStroke(px(1f), stroke)
        }
        fun tv(t: String, sp: Float, color: Int, face: android.graphics.Typeface? = inter) = TextView(activity).apply {
            text = t
            textSize = sp
            setTextColor(color)
            typeface = face
            includeFontPadding = false
        }
        val live = isLive()
        val ov = Live.overlay

        val dialog = androidx.appcompat.app.AppCompatDialog(activity, R.style.PB_FullDialog)
        val page = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF0A0A0F.toInt())
        }
        // testata
        val head = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(px(18f), px(18f), px(18f), px(6f))
        }
        head.addView(tv("‹", 22f, 0xFFF4F4F7.toInt()).apply {
            gravity = android.view.Gravity.CENTER
            background = round(0x0DFFFFFF, 14f, 0x14FFFFFF)
            setOnClickListener { dialog.dismiss() }
            contentDescription = L.t("Indietro")
        }, LinearLayout.LayoutParams(px(40f), px(40f)))
        head.addView(tv(L.t("Impostazioni diretta"), 22f, 0xFFF4F4F7.toInt(), grotesk),
            LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(10f) })
        page.addView(head)

        val scroll = ScrollView(activity).apply { isVerticalScrollBarEnabled = false }
        val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, px(8f)) }
        scroll.addView(body)
        page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        fun section(t: String) = body.addView(tv(t.uppercase(), 12f, 0xFFA6A6B5.toInt(), interMed).apply {
            letterSpacing = 0.06f
            setPadding(px(18f), px(14f), px(18f), px(6f))
        })
        fun card(vararg rows: View) {
            val c = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                background = round(0x0AFFFFFF, 20f, 0x14FFFFFF)
            }
            for ((i, r) in rows.withIndex()) {
                if (i > 0) c.addView(View(activity).apply { setBackgroundColor(0x0FFFFFFF) },
                    LinearLayout.LayoutParams(-1, px(1f)).apply { marginStart = px(16f); marginEnd = px(16f) })
                c.addView(r)
            }
            body.addView(c, LinearLayout.LayoutParams(-1, -2).apply { marginStart = px(14f); marginEnd = px(14f) })
        }
        fun texts(title: String, sub: String?) = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(tv(title, 14f, 0xFFF4F4F7.toInt(), interMed))
            if (sub != null) addView(tv(sub, 12f, 0xFF9C9CAC.toInt()).apply { setLineSpacing(0f, 1.35f) },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(2f) })
        }
        // interruttore giallo come nella bozza
        class Toggle(on: Boolean) {
            var on = on
            val view = android.widget.FrameLayout(activity)
            private val knob = View(activity)
            init {
                view.addView(knob, android.widget.FrameLayout.LayoutParams(px(20f), px(20f)))
                paint()
            }
            fun paint() {
                view.background = round(if (on) 0xFFFFC83D.toInt() else 0x2EFFFFFF, 999f)
                knob.background = round(if (on) 0xFF14110A.toInt() else Color.WHITE, 999f)
                (knob.layoutParams as android.widget.FrameLayout.LayoutParams).apply {
                    gravity = (if (on) android.view.Gravity.END else android.view.Gravity.START) or android.view.Gravity.CENTER_VERTICAL
                    leftMargin = px(3f); rightMargin = px(3f)
                }
                knob.requestLayout()
            }
        }
        fun switchRow(title: String, sub: String, t: Toggle, enabled: Boolean = true) = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(px(16f), px(11f), px(16f), px(11f))
            addView(texts(title, sub), LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = px(12f) })
            addView(t.view, LinearLayout.LayoutParams(px(44f), px(26f)))
            alpha = if (enabled) 1f else 0.45f
            setOnClickListener { if (enabled) { t.on = !t.on; t.paint() } }
        }
        fun chevronRow(title: String, sub: String?, value: String?, click: () -> Unit) = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(px(16f), px(12f), px(16f), px(12f))
            addView(texts(title, sub), LinearLayout.LayoutParams(0, -2, 1f))
            if (value != null) addView(tv(value, 13f, 0xFF9C9CAC.toInt()), LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(8f) })
            addView(tv("›", 16f, 0xFF6E6E80.toInt()), LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(8f) })
            setOnClickListener { click() }
        }
        fun seg(opts: List<String>, sel: Int, note: String, enabled: Boolean, pick: (Int) -> Unit): View {
            val wrap = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(px(12f), px(10f), px(12f), px(12f))
            }
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                background = round(0x0DFFFFFF, 15f)
                setPadding(px(4f), px(4f), px(4f), px(4f))
                alpha = if (enabled) 1f else 0.45f
            }
            val views = ArrayList<TextView>()
            fun paint(s: Int) {
                for ((i, v) in views.withIndex()) {
                    v.background = if (i == s) round(0xFFFFC83D.toInt(), 11f) else null
                    v.setTextColor(if (i == s) 0xFF14110A.toInt() else 0xFFB4B4C2.toInt())
                    v.typeface = if (i == s) interBold else inter
                }
            }
            for ((i, o) in opts.withIndex()) {
                val v = tv(o, 13f, 0xFFB4B4C2.toInt()).apply {
                    gravity = android.view.Gravity.CENTER
                    setOnClickListener { if (enabled) { paint(i); pick(i) } }
                }
                views += v
                row.addView(v, LinearLayout.LayoutParams(0, px(36f), 1f).apply { if (i > 0) marginStart = px(4f) })
            }
            paint(sel)
            wrap.addView(row)
            wrap.addView(tv(note, 12f, 0xFF9C9CAC.toInt()).apply { setLineSpacing(0f, 1.35f) },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8f) })
            return wrap
        }

        // Qualità della diretta
        val qKeys = listOf("high", "medium", "low")
        var q = qKeys.indexOf(prefs.getString("quality", "medium")).coerceAtLeast(0)
        section(L.t("Qualità della diretta"))
        card(seg(listOf("1080p", "720p", "480p"), q,
            L.t("1080p con un buon Wi-Fi o il 5G, 720p va bene quasi ovunque, 480p quando la rete è debole. Se la rete peggiora, la qualità scende da sola.") + "\n" +
                L.t("Si sceglie prima di andare in diretta: durante la live non si può cambiare."), !live) { q = it })

        // Audio
        val noise = Toggle(!prefs.getBoolean("natural", true))
        val webSound = Toggle(prefs.getBoolean("web_sound", true))
        val chime = Toggle(prefs.getBoolean("chime", true))
        section(L.t("Audio"))
        card(
            switchRow(L.t("Riduzione del rumore"), L.t("Toglie il rumore di fondo dal microfono (vento, traffico)."), noise, !live),
            switchRow(L.t("Suoni degli overlay in diretta"), L.t("Fa sentire in live i suoni degli avvisi del tuo bot (es. StreamElements)."), webSound),
            switchRow(L.t("Bip sul telefono per gli avvisi"), L.t("Solo per te: suona quando arriva un follow, un abbonamento…"), chime),
        )

        // Alert dalla cassa: voce per donazioni, bit, sub... e video di YouTube dalle donazioni
        Cassa.load(activity)
        section(L.t("Alert dalla cassa"))
        card(chevronRow(L.t("Alert dalla cassa"), L.t("Il telefono legge a voce donazioni, bit, sub e raid, e fa partire i video di YouTube delle donazioni."),
            if (Cassa.on) L.t("Accesi") else L.t("Spenti")) { CassaPage(activity).open() })

        // Chat e avvisi a schermo
        val scale = ov?.textScale ?: 1f
        var size = if (scale < 0.9f) 0 else if (scale > 1.15f) 2 else 1
        val fade = Toggle(ov?.chatFade ?: false)
        section(L.t("Chat e avvisi a schermo"))
        card(
            seg(listOf(L.t("Piccolo"), L.t("Medio"), L.t("Grande")), size, L.t("Grandezza del testo di chat e avvisi."), true) { size = it },
            switchRow(L.t("I messaggi spariscono dopo 30 secondi"), L.t("Se è spento, restano gli ultimi messaggi."), fade),
            chevronRow(L.t("Prova un avviso"), L.t("Per vedere come appare in diretta."), null) { Live.testAlert() },
            chevronRow(L.t("Rimetti chat e avvisi al posto iniziale"), null, null) {
                Live.overlay?.resetPositions()
                edit.invalidate()
                toast(L.t("Chat e avvisi rimessi al posto iniziale."))
            },
        )

        // Passaggio telefono ↔ PC
        val hasMask = java.io.File(activity.filesDir, "handoff_mask.img").isFile
        section(L.t("Passaggio telefono ↔ PC"))
        card(chevronRow(L.t("Immagine del passaggio"), L.t("La vedono gli spettatori mentre la diretta passa dal telefono al PC."),
            if (hasMask) L.t("Scelta") else L.t("Nessuna")) { maskLauncher.launch("image/*") })

        // Overlay da OBS
        section(L.t("Overlay da OBS"))
        card(chevronRow(L.t("Ricarica gli overlay"), L.t("Se un overlay di OBS non si aggiorna."), null) {
            Live.overlay?.reloadWeb()
            toast(L.t("Overlay ricaricati."))
        })

        // Annulla / Salva
        val bottom = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(px(14f), px(10f), px(14f), px(18f))
        }
        bottom.addView(tv(L.t("Annulla"), 14f, 0xFFF4F4F7.toInt()).apply {
            gravity = android.view.Gravity.CENTER
            background = round(0x0AFFFFFF, 18f, 0x14FFFFFF)
            setOnClickListener { dialog.dismiss() }
        }, LinearLayout.LayoutParams(0, px(50f), 1f))
        bottom.addView(tv(L.t("Salva"), 14f, 0xFF14110A.toInt(), interBold).apply {
            gravity = android.view.Gravity.CENTER
            background = round(0xFFFFC83D.toInt(), 18f)
            setOnClickListener {
                Live.overlay?.let { o ->
                    o.chatFade = fade.on
                    o.textScale = when (size) { 0 -> 0.8f; 2 -> 1.3f; else -> 1f }
                }
                Live.chimeOn = chime.on
                val qs = qKeys[q]
                val changed = qs != prefs.getString("quality", "medium") || !noise.on != prefs.getBoolean("natural", true)
                prefs.edit().putString("quality", qs).putBoolean("natural", !noise.on)
                    .putBoolean("chime", chime.on).putBoolean("web_sound", webSound.on).apply()
                dialog.dismiss()
                if (changed && !isLive()) restartPreview()
                render()
            }
        }, LinearLayout.LayoutParams(0, px(50f), 1f).apply { marginStart = px(8f) })
        page.addView(bottom)

        dialog.setContentView(page)
        dialog.window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(page) { view, insets ->
            val bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        dialog.pop()
    }

    // Mostra/nasconde gli overlay al volo (anche in diretta): utile per outro, intro, schermate.
    private fun toggleOverlays() {
        val ov = Live.overlay
        val layers = ov?.webLayers.orEmpty()
        if (ov == null || layers.isEmpty()) {
            toast(L.t("Nessuna fonte in questa scena: aggiungile da «Fonti»."))
            return
        }
        val names = layers.map { it.source.label }.toTypedArray()
        val checked = BooleanArray(layers.size) { layers[it].visible }
        AlertDialog.Builder(activity)
            .setTitle(L.t("Overlay visibili"))
            .setMultiChoiceItems(names, checked) { _, i, on ->
                ov.setWebVisible(layers[i].source.key, on)
                edit.invalidate()
            }
            .setPositiveButton(L.t("Chiudi"), null)
            .pop()
    }

    private fun pickWebSources(current: List<PcSource>, onPick: (List<PcSource>) -> Unit) {
        toast(L.t("Cerco gli overlay nelle tue scene…"))
        Thread {
            val result = try {
                Result.success(OverlayCatalog.fetch().sources)
            } catch (e: Exception) {
                Result.failure(e)
            }
            main.post {
                val list = result.getOrNull()
                if (list == null) {
                    toast(L.t("Non riesco a leggere le scene dal cloud: ${result.exceptionOrNull()?.message}"))
                    return@post
                }
                if (list.isEmpty()) {
                    AlertDialog.Builder(activity)
                        .setMessage(L.t("Nel cloud non ci sono scene. In OBS, dal pannello Prime Broadcaster, carica la raccolta di scene con i tuoi overlay."))
                        .setPositiveButton("OK", null)
                        .pop()
                    return@post
                }
                val checked = BooleanArray(list.size) { i -> current.any { it.id == list[i].id } }
                val many = list.map { it.collection }.distinct().size > 1
                val labels = list.map { s -> s.label + if (many) "  (${s.collection})" else "" }.toTypedArray()
                AlertDialog.Builder(activity)
                    .setTitle(L.t("Fonti da mettere nella scena"))
                    .setMultiChoiceItems(labels, checked) { _, i, on -> checked[i] = on }
                    .setPositiveButton("OK") { _, _ -> onPick(list.filterIndexed { i, _ -> checked[i] }) }
                    .setNegativeButton(L.t("Annulla"), null)
                    .pop()
            }
        }.start()
    }

    private fun pickCategory(onPick: (TwitchApi.Category) -> Unit) {
        val input = EditText(activity).apply {
            hint = when (Auth.platform) {
                Platform.KICK -> L.t("Cerca, almeno 3 lettere (es. Just Chatting)")
                Platform.YOUTUBE -> L.t("Cerca (es. Giochi, Intrattenimento)")
                else -> L.t("Cerca (es. Just Chatting, Minecraft)")
            }
            setSingleLine()
        }
        val box = LinearLayout(activity).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input)
        }
        AlertDialog.Builder(activity)
            .setTitle(L.t("Categoria"))
            .setView(box)
            .setPositiveButton(L.t("Cerca")) { _, _ ->
                val q = input.text.toString().trim()
                if (q.isEmpty()) return@setPositiveButton
                Thread {
                    var err: String? = null
                    val list = try {
                        PlatformApi.searchCategories(q)
                    } catch (e: Exception) {
                        err = e.message
                        emptyList()
                    }
                    main.post {
                        if (err != null) {
                            toast(L.t("Ricerca non riuscita ($err). Se continua, esci e rientra con Twitch."))
                            return@post
                        }
                        if (list.isEmpty()) {
                            toast(L.t("Nessuna categoria trovata."))
                            return@post
                        }
                        AlertDialog.Builder(activity)
                            .setTitle(L.t("Scegli la categoria"))
                            .setItems(list.map { it.name }.toTypedArray()) { _, i -> onPick(list[i]) }
                            .setNegativeButton(L.t("Annulla"), null)
                            .pop()
                    }
                }.start()
            }
            .setNegativeButton(L.t("Annulla"), null)
            .pop()
    }

    // ---------------------------------------------------------------- stato

    private val clock = object : Runnable {
        override fun run() {
            render()
            if (isLive()) main.postDelayed(this, 1_000)
        }
    }

    private fun render() {
        val live = isLive()
        if (live != wasLive) {
            wasLive = live
            onLiveChanged(live)
            if (live) {
                main.removeCallbacks(clock)
                main.postDelayed(clock, 1_000)
                Live.overlay?.placeholder = false
            } else if (!visible) {
                activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
        val phase = Live.phase
        badge.text = when (phase) {
            Live.Phase.LIVE -> {
                val secs = (System.currentTimeMillis() - Live.liveSinceMs) / 1000
                val parts = mutableListOf("● LIVE " + clockText(secs))
                Live.viewers?.let { parts += "$it spettatori" }
                // qualità della connessione: pallino verde, giallo o rosso accanto al bitrate
                val dot = when (Live.quality) { Live.Quality.GOOD -> "🟢"; Live.Quality.FAIR -> "🟡"; Live.Quality.BAD -> "🔴" }
                if (Live.kbps > 0) parts += "$dot ${Live.kbps} kbps"
                parts.joinToString(" · ")
            }
            Live.Phase.STARTING -> L.t("Avvio…")
            Live.Phase.RECONNECTING -> "● Riconnessione…"
            Live.Phase.PREVIEW -> L.t("Anteprima")
            Live.Phase.OFF -> L.t("Diretta dal telefono")
        }
        if (phase == Live.Phase.LIVE || phase == Live.Phase.RECONNECTING) {
            badge.setBackgroundResource(R.drawable.pill)
            badge.background.mutate().setTint(ContextCompat.getColor(activity, R.color.pb_live))
            badge.setPadding(dp(10), dp(5), dp(10), dp(5))
            (badge.layoutParams as? LinearLayout.LayoutParams)?.let { it.width = LinearLayout.LayoutParams.WRAP_CONTENT; it.weight = 0f }
        } else {
            // anche fuori diretta una «pillola», come nella bozza
            badge.setBackgroundResource(R.drawable.card)
            badge.setPadding(dp(10), dp(5), dp(10), dp(5))
            (badge.layoutParams as? LinearLayout.LayoutParams)?.let { it.width = LinearLayout.LayoutParams.WRAP_CONTENT; it.weight = 0f }
        }

        val err = Live.error
        val msg = err ?: Live.status
        if (msg.isNotEmpty()) {
            statusText.visibility = View.VISIBLE
            statusText.text = msg
        } else if (phase != Live.Phase.OFF) {
            statusText.visibility = View.GONE
        }

        // avvisi del motore di rete: caldo, batteria, cambio di rete
        if (msg.isEmpty() && Live.warning != null && (phase == Live.Phase.LIVE || phase == Live.Phase.RECONNECTING)) {
            statusText.visibility = View.VISIBLE
            statusText.text = Live.warning
        }
        if (System.currentTimeMillis() - Intercom.lastAt < 1_500) {
            statusText.visibility = View.VISIBLE
            statusText.text = if (Intercom.headphones(activity)) L.t("🎧 ${Intercom.lastFrom} ti parla")
            else L.t("🎧 ${Intercom.lastFrom} ti sta parlando: collega le cuffie per sentirlo")
        }
        chatRow.visibility = if (chatOpen) View.VISIBLE else View.GONE
        micButton.text = if (Live.micMuted) L.t("Muto") else L.t("Microfono")
        micButton.setIconResource(if (Live.micMuted) R.drawable.ic_mic_off else R.drawable.ic_mic)
        val micColor = if (Live.micMuted) ContextCompat.getColor(activity, R.color.pb_live) else ContextCompat.getColor(activity, R.color.pb_text)
        micButton.setTextColor(micColor)
        micButton.iconTint = android.content.res.ColorStateList.valueOf(if (Live.micMuted) 0xFFFF8098.toInt() else micColor)
        if (Live.micMuted) micButton.setTextColor(0xFFFF8098.toInt())
        micButton.backgroundTintList = android.content.res.ColorStateList.valueOf(if (Live.micMuted) 0x1AFF3B5C else 0x0AFFFFFF)
        micButton.strokeColor = android.content.res.ColorStateList.valueOf(if (Live.micMuted) 0x59FF3B5C else 0x14FFFFFF)
        // PAUSA: solo in diretta; arancione quando è attiva
        pauseButton.isEnabled = live
        pauseButton.alpha = if (live) 1f else 0.4f
        pauseButton.text = if (Live.paused) L.t("Riprendi") else L.t("Pausa")
        val pauseColor = if (Live.paused) 0xFFFF9F1A.toInt() else ContextCompat.getColor(activity, R.color.pb_text)
        pauseButton.setTextColor(pauseColor)
        pauseButton.iconTint = android.content.res.ColorStateList.valueOf(pauseColor)
        pauseButton.backgroundTintList = android.content.res.ColorStateList.valueOf(if (Live.paused) 0x1AFF9F1A else 0x0AFFFFFF)
        pauseButton.strokeColor = android.content.res.ColorStateList.valueOf(if (Live.paused) 0x59FF9F1A else 0x14FFFFFF)
        go.text = if (live) "Termina diretta" else L.t("Vai in diretta")
        go.setIconResource(0)
        go.backgroundTintList = android.content.res.ColorStateList.valueOf(ContextCompat.getColor(activity, if (live) R.color.pb_live else R.color.pb_purple))
        go.setTextColor(if (live) 0xFFFFFFFF.toInt() else ContextCompat.getColor(activity, R.color.pb_on_yellow))
        go.isEnabled = phase != Live.Phase.STARTING
        if (editing) {
            edit.invalidate()
            chatRow.visibility = View.GONE
            return
        }
        renderScenes()
        applyImmersive()
        if (visible) lockOrientation()
        if (fullOn) {
            hideForFull()
            full?.update()
        }
    }

    // ---------------------------------------------------------------- tutto schermo (stile IRL Pro)

    private fun applyFull(on: Boolean) {
        if (on == fullOn) return
        // prima si chiude «Posizioni» e si svuota la memoria della pagina normale, POI si entra:
        // così uscendo si sa sempre com'era la pagina (prima restava tutto nascosto)
        if (on) {
            setEditing(false)
            saved.clear()
        }
        fullOn = on
        if (on) {
            savedBoxBg = box.background
            hideForFull()
            box.background = null
            box.clipToOutline = false
            frame.cover = true
            val f = full ?: LiveFull(activity, box, this).also { full = it }
            f.attach(box)
            f.setNavSpace(navSpace[0], navSpace[1])
            // gli avvisi (errori, interfono) a metà schermo, sopra ai tasti
            (statusText.layoutParams as? android.widget.FrameLayout.LayoutParams)?.let {
                it.gravity = android.view.Gravity.CENTER
                statusText.layoutParams = it
            }
            statusText.bringToFront()
            f.update()
        } else {
            full?.detach()
            fullDone.visibility = View.GONE
            for ((v, st) in saved) {
                v.visibility = st.vis
                v.setPadding(st.pad[0], st.pad[1], st.pad[2], st.pad[3])
                val m = st.margins
                val lp = v.layoutParams
                if (m != null && lp is ViewGroup.MarginLayoutParams) {
                    lp.setMargins(m[0], m[1], m[2], m[3])
                    v.layoutParams = lp
                }
            }
            saved.clear()
            box.background = savedBoxBg
            box.clipToOutline = true
            frame.cover = false
            (statusText.layoutParams as? android.widget.FrameLayout.LayoutParams)?.let {
                it.gravity = android.view.Gravity.BOTTOM
                statusText.layoutParams = it
            }
            scenesKey = ""
        }
        render()
    }

    // Senza barre (né quella dell'app né quelle di Android) solo mentre sei in diretta
    private var immersive = false
    private var navHidden = false
    private fun applyImmersive() {
        val bars = fullOn && visible
        val nav = bars && (isLive() || keysHidden)
        if (bars == immersive && nav == navHidden) return
        immersive = bars
        navHidden = nav
        onFullChanged?.invoke(bars, nav)
    }

    private fun remember(v: View) {
        if (saved.containsKey(v)) return
        val lp = v.layoutParams as? ViewGroup.MarginLayoutParams
        saved[v] = Saved(
            v.visibility,
            intArrayOf(v.paddingLeft, v.paddingTop, v.paddingRight, v.paddingBottom),
            lp?.let { intArrayOf(it.leftMargin, it.topMargin, it.rightMargin, it.bottomMargin) },
        )
    }

    // Resta solo l'anteprima, a tutto schermo: si nasconde tutto il resto della pagina Diretta
    private fun hideForFull() {
        val keep = setOf<View?>(frame, statusText, full?.root, if (editing) fullDone else null)
        for (i in 0 until box.childCount) {
            val c = box.getChildAt(i)
            if (c !in keep && c.visibility != View.GONE) {
                remember(c)
                c.visibility = View.GONE
            }
        }
        var child: View = box
        var parent = box.parent as? ViewGroup ?: return
        while (true) {
            for (i in 0 until parent.childCount) {
                val c = parent.getChildAt(i)
                if (c !== child && c.visibility != View.GONE) {
                    remember(c)
                    c.visibility = View.GONE
                }
            }
            if (parent.paddingLeft or parent.paddingTop or parent.paddingRight or parent.paddingBottom != 0) {
                remember(parent)
                parent.setPadding(0, 0, 0, 0)
            }
            val lp = child.layoutParams as? ViewGroup.MarginLayoutParams
            if (lp != null && (lp.leftMargin or lp.topMargin or lp.rightMargin or lp.bottomMargin) != 0) {
                remember(child)
                lp.setMargins(0, 0, 0, 0)
                child.layoutParams = lp
            }
            if (parent === root) break
            child = parent
            parent = parent.parent as? ViewGroup ?: break
        }
    }

    private fun askPause() {
        if (!isLive()) return
        if (Live.paused) {
            Live.setPaused(false)
            return
        }
        AlertDialog.Builder(activity)
            .setMessage(L.t("Sei sicuro di voler mettere in pausa la live?"))
            .setPositiveButton(L.t("Metti in pausa")) { _, _ -> Live.setPaused(true) }
            .setNegativeButton(L.t("Annulla"), null)
            .pop()
    }

    // LiveFull.Host
    override fun fsPositions() = setEditing(true)
    override fun fsSendChat(text: String) {
        Live.sendChat(text) { err ->
            if (err != null) toast(L.t("Chat: $err"))
            else if (text.startsWith("/")) toast(L.t("Comando eseguito."))
        }
    }
    override fun fsSettings() = openSettings()
    override fun fsSources() = addSourceMenu()
    override fun fsGo() = onGo()
    override fun fsTitle() = quickChannel()
    override fun fsTitleText(): String {
        val t = (title ?: currentTitle).ifEmpty { L.t("Titolo della diretta") }
        val g = (gameName ?: currentGame).ifEmpty { L.t("Categoria") }
        return "$t · $g"
    }
    override fun fsPickScene(sc: PhoneScene) {
        prefs.edit().putString("scene_current", sc.id).apply()
        applyScene()
    }
    override fun fsSceneMenu(sc: PhoneScene) = sceneMenu(sc)
    override fun fsNewScene() = newScene()
    override fun fsScenes(): List<PhoneScene> = PhoneScenes.load(prefs)
    override fun fsCurrentScene(): String? = PhoneScenes.current(prefs)?.id
    private var keysHidden = false
    override fun fsKeysShown(shown: Boolean) {
        keysHidden = !shown
        applyImmersive()
    }

    // Titolo e categoria al volo (dal tutto schermo): in diretta si salvano subito
    private fun quickChannel() {
        var pendingId = gameId
        var pendingName = gameName
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val input = EditText(activity).apply {
            hint = L.t("Titolo della diretta")
            setText(title ?: currentTitle)
            setSingleLine()
        }
        box.addView(input)
        val cat = MaterialButton(activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            isAllCaps = false
            text = L.t("Categoria: ") + (gameName ?: currentGame.ifEmpty { "—" })
            setOnClickListener {
                pickCategory { c ->
                    pendingId = c.id
                    pendingName = c.name
                    text = L.t("Categoria: ${c.name}")
                }
            }
        }
        box.addView(cat, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        // YouTube: anche chi può vedere la diretta (prima stava nelle impostazioni)
        if (Auth.platform == Platform.YOUTUBE) {
            val labels = mapOf("public" to L.t("Pubblica"), "unlisted" to L.t("Non in elenco"), "private" to L.t("Privata"))
            val vis = MaterialButton(activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
            fun showVis() { vis.text = L.t("Visibilità: ") + (labels[YouTubeApi.privacy] ?: L.t("Pubblica")) }
            showVis()
            vis.isAllCaps = false
            vis.setOnClickListener {
                val keys = labels.keys.toList()
                AlertDialog.Builder(activity)
                    .setTitle(L.t("Chi può vedere la diretta"))
                    .setSingleChoiceItems(keys.map { labels[it] }.toTypedArray(), keys.indexOf(YouTubeApi.privacy)) { d, i ->
                        YouTubeApi.privacy = keys[i]
                        showVis()
                        d.dismiss()
                    }
                    .pop()
            }
            box.addView(vis, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        }
        AlertDialog.Builder(activity)
            .setTitle(L.t("Titolo e categoria"))
            .setView(box)
            .setPositiveButton(L.t("Salva")) { _, _ ->
                val t = input.text.toString().trim()
                if (t.isNotEmpty() && t != currentTitle) title = t
                gameId = pendingId
                gameName = pendingName
                if (isLive() && (title != null || gameId != null)) saveChannel()
                render()
            }
            .setNegativeButton(L.t("Annulla"), null)
            .pop()
    }

    // Riga delle scene del telefono: tocchi una scena e compaiono le sue fonti.
    // Tieni premuto per rinominarla o eliminarla; «+» per crearne una (vuota o copiata da OBS).
    private fun renderScenes() {
        if (Live.phase == Live.Phase.OFF) {
            scenesScroll.visibility = View.GONE
            return
        }
        val scenes = PhoneScenes.load(prefs)
        val cur = PhoneScenes.current(prefs)?.id
        val key = scenes.joinToString("|") { it.id + it.name } + cur
        if (key == scenesKey) return
        scenesKey = key
        scenesRow.removeAllViews()
        scenesScroll.visibility = View.VISIBLE
        val w = ((root.width.takeIf { it > 0 } ?: activity.resources.displayMetrics.widthPixels) - dp(20)) / 4 - dp(6)
        fun button(text: String, active: Boolean): MaterialButton {
            val b = MaterialButton(activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
            b.text = text
            b.maxLines = 1
            b.ellipsize = android.text.TextUtils.TruncateAt.END
            b.textSize = 12f
            b.insetTop = 0
            b.insetBottom = 0
            b.minHeight = 0
            // Pillole come la bozza: quella attiva bianca, le altre a vetro
            b.cornerRadius = dp(20)
            b.setPadding(dp(14), 0, dp(14), 0)
            b.setTextColor(if (active) 0xFF0A0A0F.toInt() else 0xFFF4F4F7.toInt())
            b.backgroundTintList = android.content.res.ColorStateList.valueOf(if (active) 0xFFF4F4F7.toInt() else 0x0AFFFFFF)
            b.strokeColor = android.content.res.ColorStateList.valueOf(0x1AFFFFFF)
            b.strokeWidth = if (active) 0 else dp(1)
            b.textSize = 13f
            b.letterSpacing = 0f
            b.isAllCaps = false
            val vertical = scenesRow.orientation == LinearLayout.VERTICAL
            scenesRow.addView(
                b,
                if (vertical) LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44)).apply { bottomMargin = dp(8) }
                else LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(40)).apply { marginEnd = dp(8) }
            )
            return b
        }
        for (sc in scenes) {
            val b = button(sc.name, sc.id == cur)
            b.setOnClickListener {
                prefs.edit().putString("scene_current", sc.id).apply()
                applyScene()
            }
            b.setOnLongClickListener {
                sceneMenu(sc)
                true
            }
        }
        button("+", false).apply {
            background = ContextCompat.getDrawable(activity, R.drawable.scene_add)
            backgroundTintList = null
            setTextColor(ContextCompat.getColor(activity, R.color.pb_text_dim))
            textSize = 20f
            contentDescription = L.t("Nuova scena")
            setOnClickListener { newScene() }
        }
    }

    // ---------------------------------------------------------------- fonti del telefono

    private fun addSourceMenu() {
        if (PhoneScenes.current(prefs) == null) {
            Toast.makeText(activity, L.t("Crea prima una scena col tasto + nella riga delle scene"), Toast.LENGTH_LONG).show()
            return
        }
        val items = arrayOf(
            L.t("Cattura dello schermo (giochi e app)"),
            "Fotocamera posteriore",
            "Fotocamera frontale",
            L.t("Immagine o GIF dal telefono"),
            L.t("Testo"),
            L.t("Timer maratona (dal PC)"),
            L.t("Fonti da OBS"),
            L.t("Accendi o spegni le fonti della scena"),
            L.t("Ordine e nomi delle fonti"),
            L.t("Editor (sposta, ridimensiona, trasparenza)"),
            L.t("Tempo di live"),
            L.t("Conto alla rovescia"),
            L.t("Ora"),
            L.t("Obiettivo abbonati"),
            L.t("Ultimo follower e abbonato"),
            L.t("Velocità (IRL)"),
            L.t("Pagina web (link)"),
            L.t("Stile della chat e degli avvisi"),
        )
        AlertDialog.Builder(activity)
            .setTitle(L.t("Aggiungi alla scena «${PhoneScenes.current(prefs)?.name ?: ""}»"))
            .setItems(items) { _, i ->
                when (i) {
                    0 -> addToScene(PcSource(L.t("Schermo"), "screen", null, "telefono", w = Live.screenSize().first, h = Live.screenSize().second))
                    1 -> setSceneCamera("back")
                    2 -> setSceneCamera("front")
                    3 -> imagePicker.launch("image/*")
                    4 -> askText()
                    5 -> {
                        // il timer vive sul PC: qui si mostra il tempo che arriva con la Regia
                        val item = org.json.JSONObject().put("t", "text").put("timer", true).put("text", "--:--:--")
                            .put("face", "sans-serif").put("size", (Live.outH * 0.09).toInt()).put("bold", true)
                            .put("color", "#ffffff").put("outline", true).put("ow", 4).put("oc", "#000").put("shadow", true)
                            .put("x", Live.outW / 2.0).put("y", Live.outH * 0.15).put("al", 0)
                        addToScene(PcSource(L.t("Timer maratona"), "text", phoneSpec(item), "telefono", url = "timer-" + System.currentTimeMillis()))
                    }
                    6 -> pickWebSources(PhoneScenes.current(prefs)?.sources.orEmpty()) { chosen ->
                        val sc = PhoneScenes.current(prefs) ?: return@pickWebSources
                        val phone = sc.sources.filter { it.collection == "telefono" }
                        saveSceneSources(phone + chosen)
                    }
                    7 -> toggleOverlays()
                    8 -> sourcesOrder()
                    9 -> setEditing(true)
                    10 -> addToScene(Widgets.liveTime())
                    11 -> askNumber(L.t("Conto alla rovescia"), L.t("Minuti"), 10) { addToScene(Widgets.countdown(it)) }
                    12 -> addToScene(Widgets.clock())
                    13 -> askGoal()
                    14 -> addToScene(Widgets.lastFollowSub())
                    15 -> {
                        askLocationPermission()
                        addToScene(Widgets.speed())
                    }
                    16 -> askWebLink()
                    17 -> lookMenu()
                }
            }
            .pop()
    }

    // Elenco delle fonti della scena: avanti/indietro (chi sta sopra), rinomina, togli
    private fun sourcesOrder() {
        val sc = PhoneScenes.current(prefs) ?: return
        val list = sc.sources.toMutableList()
        if (list.isEmpty()) { toast(L.t("La scena non ha fonti.")); return }
        val names = list.mapIndexed { i, s -> "${i + 1}. ${s.name}" }.toTypedArray()
        AlertDialog.Builder(activity)
            .setTitle(L.t("Fonti di «${sc.name}» (l'ultima sta sopra)"))
            .setItems(names) { _, i ->
                val src = list[i]
                AlertDialog.Builder(activity)
                    .setTitle(src.name)
                    .setItems(arrayOf(L.t("Porta più sopra"), L.t("Porta più sotto"), L.t("Rinomina"), L.t("Togli dalla scena"))) { _, a ->
                        when (a) {
                            0 -> if (i < list.size - 1) { list.add(i + 1, list.removeAt(i)); saveSceneSources(list) }
                            1 -> if (i > 0) { list.add(i - 1, list.removeAt(i)); saveSceneSources(list) }
                            2 -> {
                                val input = EditText(activity).apply { setText(src.name); setSingleLine(); selectAll() }
                                val box = LinearLayout(activity).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(input) }
                                AlertDialog.Builder(activity).setTitle(L.t("Nome della fonte")).setView(box)
                                    .setPositiveButton("OK") { _, _ ->
                                        val n = input.text.toString().trim()
                                        if (n.isNotEmpty()) {
                                            list[i] = PcSource(n, src.kind, src.spec, src.collection, url = src.url, w = src.width, h = src.height, scope = src.scope)
                                            saveSceneSources(list)
                                        }
                                    }.setNegativeButton(L.t("Annulla"), null).pop()
                            }
                            else -> { list.removeAt(i); saveSceneSources(list) }
                        }
                    }.pop()
            }
            .setNegativeButton(L.t("Chiudi"), null)
            .pop()
    }

    private fun saveSceneSources(list: List<PcSource>) {
        val sc = PhoneScenes.current(prefs) ?: return
        val all = PhoneScenes.load(prefs)
        all.firstOrNull { it.id == sc.id }?.sources = list
        PhoneScenes.save(prefs, all)
        applyScene()
    }

    private fun addToScene(src: PcSource) {
        val sc = PhoneScenes.current(prefs) ?: return
        if (sc.sources.any { it.id == src.id && src.kind == "screen" }) {
            toast(L.t("La cattura dello schermo è già in questa scena."))
            return
        }
        saveSceneSources(sc.sources + src)
    }

    private fun setSceneCamera(mode: String) {
        val sc = PhoneScenes.current(prefs) ?: return
        if (PhoneScenes.isBase(sc) && mode == "none") {
            toast(L.t("Nella «${PhoneScenes.BASE_NAME}» la fotocamera resta sempre: per una scena senza, creane una nuova col +."))
            return
        }
        val all = PhoneScenes.load(prefs)
        all.firstOrNull { it.id == sc.id }?.camera = mode
        PhoneScenes.save(prefs, all)
        applyScene()
    }

    // Permesso di Android per catturare lo schermo (resta finché la diretta o l'anteprima sono aperte)
    private fun askScreen() {
        val mpm = activity.getSystemService(android.media.projection.MediaProjectionManager::class.java)
        val intent = if (Build.VERSION.SDK_INT >= 34)
            mpm.createScreenCaptureIntent(android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay())
        else mpm.createScreenCaptureIntent()
        screenLauncher.launch(intent)
    }

    private val screenLauncher = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == android.app.Activity.RESULT_OK && r.data != null) LiveService.start(activity, r.resultCode, r.data)
        else toast(L.t("Senza il permesso la cattura dello schermo resta nera."))
    }

    private val imagePicker = activity.registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@registerForActivityResult
        Thread {
            try {
                val dir = java.io.File(activity.filesDir, "telefono").apply { mkdirs() }
                val type = activity.contentResolver.getType(uri).orEmpty()
                val ext = when {
                    type.contains("gif") -> "gif"
                    type.contains("png") -> "png"
                    type.contains("webp") -> "webp"
                    else -> "jpg"
                }
                val f = java.io.File(dir, "img_${System.currentTimeMillis()}.$ext")
                activity.contentResolver.openInputStream(uri)!!.use { input -> f.outputStream().use { input.copyTo(it) } }
                val item = org.json.JSONObject().put("t", "image").put("src", "file://" + f.absolutePath)
                    .put("x", Live.outW / 2.0).put("y", Live.outH / 2.0).put("al", 0)
                val src = PcSource(L.t("Immagine"), "image", phoneSpec(item), "telefono", url = f.name)
                main.post {
                    val cb = pendingImage
                    pendingImage = null
                    if (cb != null) cb(src) else addToScene(src)
                }
            } catch (e: Exception) {
                main.post { toast(L.t("Immagine non caricata: ${e.message}")) }
            }
        }.start()
    }

    private fun askNumber(title: String, hint: String, value: Int, done: (Int) -> Unit) {
        val input = EditText(activity).apply {
            this.hint = hint
            setText(value.toString())
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        AlertDialog.Builder(activity).setTitle(title)
            .setView(LinearLayout(activity).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(input) })
            .setPositiveButton("OK") { _, _ -> done(input.text.toString().toIntOrNull()?.coerceIn(1, 24 * 60) ?: value) }
            .setNegativeButton(L.t("Annulla"), null).pop()
    }

    private fun askGoal() {
        fun field(h: String, v: String, num: Boolean) = EditText(activity).apply {
            hint = h
            setText(v)
            if (num) inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        val t = field(L.t("Titolo"), L.t("Obiettivo abbonati"), false)
        val s = field(L.t("Abbonati che hai adesso"), "0", true)
        val g = field(L.t("Obiettivo"), "50", true)
        AlertDialog.Builder(activity).setTitle(L.t("Obiettivo abbonati"))
            .setView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(8), dp(20), 0)
                addView(t); addView(s); addView(g)
            })
            .setPositiveButton("OK") { _, _ ->
                addToScene(Widgets.subGoal(t.text.toString().trim().ifEmpty { L.t("Obiettivo abbonati") },
                    s.text.toString().toIntOrNull() ?: 0, g.text.toString().toIntOrNull()?.coerceAtLeast(1) ?: 50))
            }
            .setNegativeButton(L.t("Annulla"), null).pop()
    }

    private fun askWebLink() {
        val n = EditText(activity).apply { hint = L.t("Nome (es. Sub goal di StreamElements)") }
        val u = EditText(activity).apply { hint = "https://…"; inputType = android.text.InputType.TYPE_TEXT_VARIATION_URI }
        AlertDialog.Builder(activity).setTitle(L.t("Pagina web (link)"))
            .setView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(8), dp(20), 0)
                addView(n); addView(u)
            })
            .setPositiveButton("OK") { _, _ ->
                val url = u.text.toString().trim()
                if (url.startsWith("http")) addToScene(Widgets.web(n.text.toString().trim().ifEmpty { L.t("Pagina web") }, url))
                else toast(L.t("Il link deve iniziare con https://"))
            }
            .setNegativeButton(L.t("Annulla"), null).pop()
    }

    private fun phoneSpec(item: org.json.JSONObject) =
        org.json.JSONObject().put("w", Live.outW).put("h", Live.outH).put("items", org.json.JSONArray().put(item))

    private fun askText() {
        val input = EditText(activity).apply { hint = L.t("Scritta da mostrare") }
        val box = LinearLayout(activity).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(input) }
        AlertDialog.Builder(activity)
            .setTitle(L.t("Testo"))
            .setView(box)
            .setPositiveButton(L.t("Aggiungi")) { _, _ ->
                val t = input.text.toString().trim()
                if (t.isEmpty()) return@setPositiveButton
                val item = org.json.JSONObject().put("t", "text").put("text", t).put("face", "sans-serif")
                    .put("size", (Live.outH * 0.07).toInt()).put("bold", true).put("color", "#ffffff")
                    .put("outline", true).put("ow", 3).put("oc", "#000").put("shadow", true)
                    .put("x", Live.outW / 2.0).put("y", Live.outH / 2.0).put("al", 0)
                addToScene(PcSource(t.take(20), "text", phoneSpec(item), "telefono", url = System.currentTimeMillis().toString()))
            }
            .setNegativeButton(L.t("Annulla"), null)
            .pop()
    }

    // Cestino: toglie la fonte dalla scena attuale (chat e alert dell'app si spengono)
    private fun deleteBox(box: LiveOverlay.Box) {
        val sc = PhoneScenes.current(prefs)
        val what = when (box.key) {
            "camera" -> L.t("Togliere la fotocamera dalla scena «${sc?.name ?: ""}»?")
            "chat" -> L.t("Spegnere la chat a schermo?")
            "alert" -> L.t("Spegnere gli alert dell'app?")
            else -> L.t("Togliere «${box.label}» dalla scena «${sc?.name ?: ""}»?")
        }
        AlertDialog.Builder(activity)
            .setMessage(what)
            .setPositiveButton(if (box.key.startsWith("web:") || box.key == "camera") L.t("Togli") else L.t("Spegni")) { _, _ ->
                when (box.key) {
                    "camera" -> setSceneCamera("none")
                    "chat" -> Live.overlay?.showChat = false
                    "alert" -> Live.overlay?.showAlerts = false
                    else -> if (sc != null) {
                        val all = PhoneScenes.load(prefs)
                        all.firstOrNull { it.id == sc.id }?.let { s -> s.sources = s.sources.filter { it.scoped(s.id).key != box.key } }
                        PhoneScenes.save(prefs, all)
                        applyScene()
                    }
                }
                edit.invalidate()
            }
            .setNegativeButton(L.t("Annulla"), null)
            .pop()
    }

    private fun applyScene() {
        Live.overlay?.setWebSources(PhoneScenes.currentSources(prefs))
        WidgetInfo.trackSpeed(activity, Widgets.hasSpeed(PhoneScenes.current(prefs)?.sources.orEmpty()))
        PhoneScenes.current(prefs)?.let { sc ->
            Live.applySceneCamera(sc.id, sc.camera)
            if (sc.sources.any { it.kind == "screen" } && !Live.hasProjection) askScreen()
        }
        scenesKey = ""
        renderScenes()
        edit.invalidate()
    }

    private fun sceneMenu(sc: PhoneScene) {
        if (PhoneScenes.isBase(sc)) {
            toast(L.t("«${PhoneScenes.BASE_NAME}» è fissa: fotocamera e chat già pronte. Le tue scene le crei col +."))
            return
        }
        AlertDialog.Builder(activity)
            .setTitle(sc.name)
            .setItems(arrayOf(L.t("Rinomina"), L.t("Duplica"), L.t("Sposta a sinistra"), L.t("Sposta a destra"), L.t("Elimina"))) { _, i ->
                val all = PhoneScenes.load(prefs)
                val idx = all.indexOfFirst { it.id == sc.id }
                when (i) {
                    0 -> askName(sc.name) { n ->
                        all.firstOrNull { it.id == sc.id }?.name = n
                        PhoneScenes.save(prefs, all)
                        applyScene()
                    }
                    1 -> addScene(sc.name + " (copia)", sc.sources) // la copia diventa la scena attiva
                    2, 3 -> {
                        val to = if (i == 2) idx - 1 else idx + 1
                        // la scena base resta sempre la prima
                        if (idx >= 0 && to in all.indices && !PhoneScenes.isBase(all[to])) {
                            val x = all.removeAt(idx)
                            all.add(to, x)
                            PhoneScenes.save(prefs, all)
                            applyScene()
                        }
                    }
                    else -> confirmDelete(sc, all)
                }
            }
            .pop()
    }

    private fun confirmDelete(sc: PhoneScene, all: MutableList<PhoneScene>) {
        if (all.size <= 1) {
            toast(L.t("Deve restare almeno una scena."))
            return
        }
        AlertDialog.Builder(activity)
            .setMessage(L.t("Eliminare la scena «${sc.name}»?"))
            .setPositiveButton(L.t("Elimina")) { _, _ ->
                all.removeAll { it.id == sc.id }
                PhoneScenes.save(prefs, all)
                applyScene()
            }
            .setNegativeButton(L.t("Annulla"), null)
            .pop()
    }

    private fun askName(current: String, done: (String) -> Unit) {
        val input = EditText(activity).apply { setText(current); setSingleLine(); selectAll() }
        val box = LinearLayout(activity).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(input) }
        AlertDialog.Builder(activity)
            .setTitle(L.t("Nome della scena"))
            .setView(box)
            .setPositiveButton("OK") { _, _ -> input.text.toString().trim().takeIf { it.isNotEmpty() }?.let(done) }
            .setNegativeButton(L.t("Annulla"), null)
            .pop()
    }

    private fun addScene(name: String, sources: List<PcSource>) {
        val all = PhoneScenes.load(prefs)
        val sc = PhoneScene(PhoneScenes.newId(), name, sources)
        all += sc
        PhoneScenes.save(prefs, all)
        prefs.edit().putString("scene_current", sc.id).apply()
        applyScene()
    }

    // ---------------------------------------------------------------- Nuova scena e Scene pronte
    private val readyScene by lazy {
        ReadyScene(activity, object : ReadyScene.Host {
            override fun createReadyScene(name: String, camera: String, look: org.json.JSONObject, sources: List<PcSource>) {
                val all = PhoneScenes.load(prefs)
                val sc = PhoneScene(PhoneScenes.newId(), name, sources, camera)
                all += sc
                PhoneScenes.save(prefs, all)
                prefs.edit().putString("look_${sc.id}", look.toString()).putString("scene_current", sc.id).apply()
                applyScene()
                toast(L.t("Scena «$name» pronta: sistemala quando vuoi con l'Editor."))
            }

            override fun copyFromObs() = copyObsScene()
            override fun emptyScene() = askName("Scena ${PhoneScenes.load(prefs).size}") { addScene(it, emptyList()) }
            override fun pickImage(done: (PcSource) -> Unit) {
                pendingImage = done
                imagePicker.launch("image/*")
            }

            override fun askLocation() = askLocationPermission()
            override fun restorePreview() {
                if (surfaceReady && preview.holder.surface.isValid) Live.setPreviewSurface(preview.holder.surface, preview.width, preview.height)
            }
        })
    }

    private fun newScene() = readyScene.showNewScene()

    private var pendingImage: ((PcSource) -> Unit)? = null

    private val locationLauncher = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (!ok) toast(L.t("Senza il permesso della posizione la velocità non si può misurare."))
        else WidgetInfo.trackSpeed(activity, Widgets.hasSpeed(PhoneScenes.current(prefs)?.sources.orEmpty()))
    }

    private fun askLocationPermission() {
        if (!WidgetInfo.hasLocationPermission(activity)) locationLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    // Stile della chat e degli avvisi della scena attuale (come nelle Scene pronte)
    private fun lookMenu() {
        val sc = PhoneScenes.current(prefs) ?: return
        val look = try { org.json.JSONObject(prefs.getString("look_${sc.id}", null) ?: "{}") } catch (_: Exception) { org.json.JSONObject() }
        val chatNames = arrayOf(L.t("Classica"), L.t("Bolle"), L.t("Neon"), L.t("Pulita"))
        val alertNames = arrayOf(L.t("Pop"), L.t("Banner"), L.t("Neon"))
        val kindKeys = arrayOf("follow", "subs", "bits", "raid", "superchat")
        val kindNames = arrayOf(L.t("Follow"), L.t("Abbonamenti"), L.t("Bit"), L.t("Raid"), L.t("Super Chat (YouTube)"))
        var cs = look.optInt("cs", 0)
        var al = look.optInt("as", 0)
        val have = look.optJSONArray("kinds")?.let { a -> (0 until a.length()).map { a.optString(it) }.toSet() } ?: kindKeys.toSet()
        val checked = BooleanArray(kindKeys.size) { kindKeys[it] in have }
        fun save() {
            look.put("cs", cs).put("as", al).put("kinds", org.json.JSONArray(kindKeys.filterIndexed { i, _ -> checked[i] }))
            prefs.edit().putString("look_${sc.id}", look.toString()).apply()
            Live.overlay?.setCameraScene("", Live.overlay?.cameraVisible ?: true)
            applyScene()
        }
        AlertDialog.Builder(activity).setTitle(L.t("Stile della chat"))
            .setSingleChoiceItems(chatNames, cs) { d, i -> cs = i; d.dismiss()
                AlertDialog.Builder(activity).setTitle(L.t("Stile degli avvisi"))
                    .setSingleChoiceItems(alertNames, al) { d2, j -> al = j; d2.dismiss()
                        AlertDialog.Builder(activity).setTitle(L.t("Quali avvisi"))
                            .setMultiChoiceItems(kindNames, checked) { _, k, on -> checked[k] = on }
                            .setPositiveButton(L.t("Salva")) { _, _ -> save() }
                            .setNegativeButton(L.t("Annulla"), null).pop()
                    }.pop()
            }.pop()
    }

    private fun copyObsScene() {
        toast(L.t("Leggo le scene dal cloud…"))
        Thread {
            val cat = try {
                OverlayCatalog.fetch()
            } catch (e: Exception) {
                main.post { toast(L.t("Non riesco a leggere le scene dal cloud: ${e.message}")) }
                return@Thread
            }
            main.post {
                if (cat.scenes.isEmpty()) {
                    toast(L.t("Nel cloud non ci sono scene: caricale da OBS (pannello Prime Broadcaster)."))
                    return@post
                }
                AlertDialog.Builder(activity)
                    .setTitle(L.t("Copia da OBS"))
                    .setItems(cat.scenes.map { "${it.name}  (${it.items.size} fonti)" }.toTypedArray()) { _, i ->
                        val sc = cat.scenes[i]
                        addScene(sc.name, sc.items)
                        val msg = StringBuilder(L.t("Scena «${sc.name}» copiata con ${sc.items.size} fonti:\n"))
                        sc.items.forEach { msg.append("• ").append(it.label).append('\n') }
                        if (sc.skipped.isNotEmpty()) {
                            msg.append(L.t("\nNon disponibili sul telefono (catture del gioco, finestre, schermo, file rimasti solo sul PC):\n"))
                            sc.skipped.forEach { msg.append("• ").append(it).append('\n') }
                        }
                        AlertDialog.Builder(activity).setMessage(msg.toString()).setPositiveButton("OK", null).pop()
                    }
                    .setNegativeButton(L.t("Annulla"), null)
                    .pop()
            }
        }.start()
    }

    private fun clockText(secs: Long): String {
        val h = secs / 3600
        val m = secs % 3600 / 60
        val s = secs % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
    }

    private fun toast(s: String) = Toast.makeText(activity, s, Toast.LENGTH_LONG).show()
    private fun dp(v: Int) = (v * activity.resources.displayMetrics.density).toInt()
}
