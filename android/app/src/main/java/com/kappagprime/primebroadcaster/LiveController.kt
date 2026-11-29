package com.kappagprime.primebroadcaster

import android.Manifest
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Canvas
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
import com.google.android.material.bottomsheet.BottomSheetDialog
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

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        var fw = w
        var fh = (w / aspect).toInt()
        if (fh > h) {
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
    private val handle = 26 * density

    private var drag = -1
    private var resizing = false
    private var lastX = 0f
    private var lastY = 0f

    private fun rectFor(layer: Int): RectF? = Live.overlay?.rect(layer)

    override fun onDraw(canvas: Canvas) {
        val ov = Live.overlay ?: return
        for (layer in listOf(LiveOverlay.CHAT, LiveOverlay.ALERT)) {
            val visible = if (layer == LiveOverlay.CHAT) ov.showChat else ov.showAlerts
            if (!visible) continue
            val r = ov.rect(layer)
            val px = RectF(r.left * width, r.top * height, r.right * width, r.bottom * height)
            val color = if (layer == LiveOverlay.CHAT) 0xFF00E5FF.toInt() else 0xFFFFC400.toInt()
            stroke.color = color
            fill.color = (color and 0x00FFFFFF) or 0x22000000
            canvas.drawRect(px, fill)
            canvas.drawRect(px, stroke)
            canvas.drawText(if (layer == LiveOverlay.CHAT) "Chat" else "Alert", px.left + 8 * density, px.top + 20 * density, label)
            fill.color = color
            canvas.drawCircle(px.right, px.bottom, handle / 2.2f, fill)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val ov = Live.overlay ?: return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                drag = -1
                // prima gli angoli (per ridimensionare), poi l'interno
                for (layer in listOf(LiveOverlay.ALERT, LiveOverlay.CHAT)) {
                    val r = rectFor(layer) ?: continue
                    if (!(if (layer == LiveOverlay.CHAT) ov.showChat else ov.showAlerts)) continue
                    if (kotlin.math.hypot(e.x - r.right * width, e.y - r.bottom * height) < handle) {
                        drag = layer
                        resizing = true
                        break
                    }
                }
                if (drag < 0) for (layer in listOf(LiveOverlay.ALERT, LiveOverlay.CHAT)) {
                    val r = rectFor(layer) ?: continue
                    if (!(if (layer == LiveOverlay.CHAT) ov.showChat else ov.showAlerts)) continue
                    if (r.contains(e.x / width, e.y / height)) {
                        drag = layer
                        resizing = false
                        break
                    }
                }
                lastX = e.x
                lastY = e.y
                if (drag >= 0) parent?.requestDisallowInterceptTouchEvent(true)
                return drag >= 0
            }
            MotionEvent.ACTION_MOVE -> {
                if (drag < 0) return false
                val dx = (e.x - lastX) / width
                val dy = (e.y - lastY) / height
                lastX = e.x
                lastY = e.y
                val r = ov.rect(drag)
                if (resizing) {
                    r.right = (r.right + dx).coerceIn(r.left + 0.12f, 1f)
                    r.bottom = (r.bottom + dy).coerceIn(r.top + 0.06f, 1f)
                } else {
                    val nx = (r.left + dx).coerceIn(0f, 1f - r.width())
                    val ny = (r.top + dy).coerceIn(0f, 1f - r.height())
                    r.offsetTo(nx, ny)
                }
                ov.setRect(drag, r, persist = false)
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (drag >= 0) ov.setRect(drag, ov.rect(drag), persist = true)
                drag = -1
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
) {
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
    private val layoutButton: MaterialButton = root.findViewById(R.id.liveLayout)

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

    private val listener: () -> Unit = { render() }
    private val micColors = micButton.textColors

    private val permissions = activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r[Manifest.permission.CAMERA] == false) {
            statusText.visibility = View.VISIBLE
            statusText.text = "Senza il permesso della fotocamera non posso andare in diretta."
            return@registerForActivityResult
        }
        if (r[Manifest.permission.RECORD_AUDIO] == false) toast("Senza microfono la diretta va senza audio.")
        startPreviewIfReady()
    }

    init {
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
        statusText.setOnClickListener {
            Live.error = null
            statusText.visibility = View.GONE
        }
        layoutButton.setOnClickListener { setEditing(!editing) }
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
        Live.closePreview()
    }

    fun setVisible(v: Boolean) {
        if (visible == v) return
        visible = v
        val window = activity.window
        if (v) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            lockOrientation()
            startPreviewIfReady()
            loadChannel()
        } else {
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

    private fun lockOrientation() {
        activity.requestedOrientation = if (wantLandscape()) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    }

    private fun startPreviewIfReady() {
        if (!visible || !started) return
        if (!Auth.loggedIn) {
            statusText.visibility = View.VISIBLE
            statusText.text = "Prima accedi con Twitch (pagina «Invia al PC»)."
            return
        }
        if (StreamState.running) {
            statusText.visibility = View.VISIBLE
            statusText.text = "Il telefono sta già mandando le immagini al PC: fermalo da «Invia al PC» per andare in diretta da qui."
            return
        }
        val wanted = mutableListOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) wanted += Manifest.permission.POST_NOTIFICATIONS
        val missing = wanted.filter { ContextCompat.checkSelfPermission(activity, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) {
            if (missing.contains(Manifest.permission.CAMERA) || missing.contains(Manifest.permission.RECORD_AUDIO)) {
                permissions.launch(missing.toTypedArray())
                return
            }
        }
        if (Live.phase == Live.Phase.OFF) {
            Live.chimeOn = prefs.getBoolean("chime", true)
            Live.startPreview(activity, wantLandscape(), prefs.getBoolean("front", false), prefs.getString("quality", "medium") ?: "medium")
        }
        frame.aspect = Live.outW.toFloat() / Live.outH
        if (surfaceReady && preview.holder.surface.isValid) {
            Live.setPreviewSurface(preview.holder.surface, preview.width, preview.height)
        }
        Live.overlay?.placeholder = editing && !isLive()
    }

    private fun restartPreview() {
        if (isLive()) return
        Live.closePreview()
        lockOrientation()
        main.postDelayed({ startPreviewIfReady() }, 400)
    }

    private fun setEditing(v: Boolean) {
        editing = v
        edit.visibility = if (v) View.VISIBLE else View.GONE
        Live.overlay?.placeholder = v && !isLive()
        edit.invalidate()
        layoutButton.text = if (v) "Fatto" else "Posizioni"
    }

    private fun onGo() {
        if (isLive()) {
            AlertDialog.Builder(activity)
                .setMessage("Vuoi terminare la diretta?")
                .setPositiveButton("Termina") { _, _ -> Live.stopLive() }
                .setNegativeButton("Annulla", null)
                .show()
            return
        }
        if (Live.phase != Live.Phase.PREVIEW) {
            startPreviewIfReady()
            return
        }
        setEditing(false)
        val t = title
        val g = gameId
        LiveService.start(activity)
        Live.goLive()
        if (t != null || g != null) Thread {
            val ok = try {
                TwitchApi.updateChannel(t, g)
            } catch (_: Exception) {
                false
            }
            main.post { if (!ok) toast("Non sono riuscito a cambiare titolo o categoria su Twitch.") }
        }.start()
    }

    private fun sendChat() {
        val text = chatInput.text.toString().trim()
        if (text.isEmpty()) return
        chatInput.setText("")
        Live.sendChat(text) { ok -> if (!ok) toast("Messaggio non inviato (serve rifare l'accesso con Twitch?).") }
    }

    private fun loadChannel() {
        if (channelLoaded || !TwitchApi.hasTokens) return
        channelLoaded = true
        Thread {
            val info = try {
                TwitchApi.channelInfo()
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

    private fun openSettings() {
        val v = LayoutInflater.from(activity).inflate(R.layout.layout_live_settings, null)
        val dialog = BottomSheetDialog(activity)
        dialog.setContentView(v)
        val live = isLive()

        val titleEdit = v.findViewById<EditText>(R.id.liveTitle)
        titleEdit.setText(title ?: currentTitle)
        val category = v.findViewById<MaterialButton>(R.id.liveCategory)
        category.text = "Categoria: " + (gameName ?: currentGame.ifEmpty { "—" })
        category.setOnClickListener { pickCategory { c -> gameId = c.id; gameName = c.name; category.text = "Categoria: ${c.name}" } }
        if (!TwitchApi.hasTokens) {
            v.findViewById<TextView>(R.id.liveChannelHint).text =
                "Per titolo, categoria, alert e diretta serve il permesso di Twitch: esci e rientra con Twitch dalla pagina «Invia al PC»."
        }

        val orient = v.findViewById<MaterialButtonToggleGroup>(R.id.liveOrient)
        orient.check(if (wantLandscape()) R.id.liveLandscape else R.id.livePortrait)
        val quality = v.findViewById<MaterialButtonToggleGroup>(R.id.liveQuality)
        quality.check(
            when (prefs.getString("quality", "medium")) {
                "high" -> R.id.liveQHigh
                "low" -> R.id.liveQLow
                else -> R.id.liveQMedium
            }
        )
        for (g in listOf(orient, quality)) for (i in 0 until g.childCount) g.getChildAt(i).isEnabled = !live
        val natural = v.findViewById<MaterialSwitch>(R.id.liveNatural)
        natural.isChecked = prefs.getBoolean("natural", true)
        natural.isEnabled = !live

        val ov = Live.overlay
        val showAlerts = v.findViewById<MaterialSwitch>(R.id.liveShowAlerts)
        val chime = v.findViewById<MaterialSwitch>(R.id.liveChime)
        val showChat = v.findViewById<MaterialSwitch>(R.id.liveShowChat)
        val chatBg = v.findViewById<MaterialSwitch>(R.id.liveChatBg)
        val chatFade = v.findViewById<MaterialSwitch>(R.id.liveChatFade)
        showAlerts.isChecked = ov?.showAlerts ?: true
        chime.isChecked = prefs.getBoolean("chime", true)
        showChat.isChecked = ov?.showChat ?: true
        chatBg.isChecked = ov?.chatBackground ?: true
        chatFade.isChecked = ov?.chatFade ?: false
        showAlerts.setOnCheckedChangeListener { _, c -> Live.overlay?.showAlerts = c; edit.invalidate() }
        chime.setOnCheckedChangeListener { _, c -> prefs.edit().putBoolean("chime", c).apply(); Live.chimeOn = c }
        showChat.setOnCheckedChangeListener { _, c -> Live.overlay?.showChat = c; edit.invalidate() }
        chatBg.setOnCheckedChangeListener { _, c -> Live.overlay?.chatBackground = c }
        chatFade.setOnCheckedChangeListener { _, c -> Live.overlay?.chatFade = c }

        val size = v.findViewById<MaterialButtonToggleGroup>(R.id.liveTextSize)
        val scale = ov?.textScale ?: 1f
        size.check(if (scale < 0.9f) R.id.liveTextS else if (scale > 1.15f) R.id.liveTextL else R.id.liveTextM)
        size.addOnButtonCheckedListener { _, id, checked ->
            if (!checked) return@addOnButtonCheckedListener
            Live.overlay?.textScale = when (id) {
                R.id.liveTextS -> 0.8f
                R.id.liveTextL -> 1.3f
                else -> 1f
            }
        }
        v.findViewById<View>(R.id.liveTestAlert).setOnClickListener { Live.testAlert() }
        v.findViewById<View>(R.id.liveResetPos).setOnClickListener { Live.overlay?.resetPositions(); edit.invalidate() }
        v.findViewById<TextView>(R.id.liveEventsHint).text = when {
            !TwitchApi.hasTokens -> "Alert: arrivano dalla chat (sub, bit, raid). Per i follow serve rifare l'accesso con Twitch."
            Live.eventsConnected -> "Alert collegati a Twitch: follow, sub, sub regalate, bit e raid."
            else -> "Alert: collegamento a Twitch in corso…"
        }

        dialog.setOnDismissListener {
            val t = titleEdit.text.toString().trim()
            if (t.isNotEmpty() && t != currentTitle) title = t
            val wantL = orient.checkedButtonId == R.id.liveLandscape
            val q = when (quality.checkedButtonId) {
                R.id.liveQHigh -> "high"
                R.id.liveQLow -> "low"
                else -> "medium"
            }
            val changed = wantL != wantLandscape() || q != prefs.getString("quality", "medium") ||
                natural.isChecked != prefs.getBoolean("natural", true)
            prefs.edit().putBoolean("landscape", wantL).putString("quality", q).putBoolean("natural", natural.isChecked).apply()
            if (changed && !isLive()) restartPreview()
        }
        dialog.show()
    }

    private fun pickCategory(onPick: (TwitchApi.Category) -> Unit) {
        val input = EditText(activity).apply {
            hint = "Cerca (es. Just Chatting, Minecraft)"
            setSingleLine()
        }
        val box = LinearLayout(activity).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input)
        }
        AlertDialog.Builder(activity)
            .setTitle("Categoria")
            .setView(box)
            .setPositiveButton("Cerca") { _, _ ->
                val q = input.text.toString().trim()
                if (q.isEmpty()) return@setPositiveButton
                Thread {
                    val list = try {
                        TwitchApi.searchCategories(q)
                    } catch (_: Exception) {
                        emptyList()
                    }
                    main.post {
                        if (list.isEmpty()) {
                            toast("Nessuna categoria trovata.")
                            return@post
                        }
                        AlertDialog.Builder(activity)
                            .setTitle("Scegli la categoria")
                            .setItems(list.map { it.name }.toTypedArray()) { _, i -> onPick(list[i]) }
                            .setNegativeButton("Annulla", null)
                            .show()
                    }
                }.start()
            }
            .setNegativeButton("Annulla", null)
            .show()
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
                if (Live.kbps > 0) parts += "${Live.kbps} kbps"
                parts.joinToString(" · ")
            }
            Live.Phase.STARTING -> "Avvio…"
            Live.Phase.RECONNECTING -> "● Riconnessione…"
            Live.Phase.PREVIEW -> "Anteprima"
            Live.Phase.OFF -> "Diretta dal telefono"
        }
        badge.setBackgroundResource(R.drawable.pill)
        if (phase == Live.Phase.LIVE || phase == Live.Phase.RECONNECTING) badge.background.mutate().setTint(0xE6EB0400.toInt())

        val err = Live.error
        val msg = err ?: Live.status
        if (msg.isNotEmpty()) {
            statusText.visibility = View.VISIBLE
            statusText.text = msg
        } else if (phase != Live.Phase.OFF) {
            statusText.visibility = View.GONE
        }

        chatRow.visibility = if (phase == Live.Phase.LIVE && TwitchApi.hasTokens) View.VISIBLE else View.GONE
        micButton.text = if (Live.micMuted) "Mic spento" else "Microfono"
        if (Live.micMuted) micButton.setTextColor(ContextCompat.getColor(activity, R.color.pb_live))
        else micButton.setTextColor(micColors)
        go.text = if (live) "Termina" else "Vai in diretta"
        go.setBackgroundColor(ContextCompat.getColor(activity, if (live) R.color.pb_live else R.color.pb_purple))
        go.isEnabled = phase != Live.Phase.STARTING
        if (editing) edit.invalidate()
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
