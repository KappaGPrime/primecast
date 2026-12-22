package com.kappagprime.primebroadcaster

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.TypefaceSpan
import android.util.AttributeSet
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.res.ResourcesCompat
import com.google.android.material.materialswitch.MaterialSwitch
import java.util.Locale

// Strato della diretta a tutto schermo: chi lo tocca mentre i tasti sono nascosti li fa solo ricomparire.
class FullLayer(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {
    var onUserTouch: (() -> Boolean)? = null // true = i tasti erano nascosti: il tocco serve solo a farli tornare
    var onEmptyTap: (() -> Unit)? = null // tocco sull'immagine (non su un tasto): nasconde i tasti
    private var eating = false
    private var downX = 0f
    private var downY = 0f

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) eating = onUserTouch?.invoke() == true
        if (eating) return true
        return super.dispatchTouchEvent(e)
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x
                downY = e.y
            }
            MotionEvent.ACTION_UP -> {
                val slop = 12 * resources.displayMetrics.density
                if (kotlin.math.abs(e.x - downX) < slop && kotlin.math.abs(e.y - downY) < slop) onEmptyTap?.invoke()
            }
        }
        return true
    }
}

// Batteria disegnata come nella bozza: contorno chiaro e riempimento verde (rosso se scarica).
class BatteryIcon(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    var level = 1f
        set(v) { field = v; invalidate() }
    var fillColor = 0xFF3CDC8C.toInt()
        set(v) { field = v; invalidate() }
    private val d = resources.displayMetrics.density
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * d
        color = 0xFFD6D6DE.toInt()
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()

    override fun onDraw(c: Canvas) {
        val sw = 1.5f * d
        r.set(sw / 2, sw / 2, width - sw / 2, height - sw / 2)
        c.drawRoundRect(r, 3 * d, 3 * d, stroke)
        val inner = width - 2 * sw - 2 * d
        r.set(sw + d, sw + d, sw + d + inner * level.coerceIn(0f, 1f), height - sw - d)
        fill.color = fillColor
        c.drawRoundRect(r, d, d, fill)
    }
}

// La diretta a tutto schermo (stile IRL Pro), uguale alla bozza «App · Diretta a tutto schermo»
// in verticale e in orizzontale. I dati vengono da Live; le scelte (impostazioni, fonti, scene…)
// le fa LiveController attraverso Host.
class LiveFull(private val activity: AppCompatActivity, container: ViewGroup, private val host: Host) {
    interface Host {
        fun fsPositions()
        fun fsSendChat(text: String)
        fun fsSettings()
        fun fsSources()
        fun fsGo()
        fun fsTitle()
        fun fsTitleText(): String
        fun fsPickScene(sc: PhoneScene)
        fun fsSceneMenu(sc: PhoneScene)
        fun fsNewScene()
        fun fsScenes(): List<PhoneScene>
        fun fsCurrentScene(): String?
        fun fsKeysShown(shown: Boolean) // con i tasti sparisce anche la barra dell'app
    }

    val root: FullLayer = LayoutInflater.from(activity).inflate(R.layout.layout_live_full, container, false) as FullLayer
    private val main = Handler(Looper.getMainLooper())
    private val landscape = activity.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    private fun <T : View> v(id: Int): T = root.findViewById(id)

    private val live: LinearLayout = v(R.id.fsLive)
    private val liveDot: View = v(R.id.fsLiveDot)
    private val liveText: TextView = v(R.id.fsLiveText)
    private val viewers: TextView = v(R.id.fsViewers)
    private val titleText: TextView = v(R.id.fsTitleText)
    private val mbps: TextView = v(R.id.fsMbps)
    private val gb: TextView = v(R.id.fsGb)
    private val nets: TextView = v(R.id.fsNets)
    private val battery: BatteryIcon = v(R.id.fsBattery)
    private val batt: TextView = v(R.id.fsBatt)
    private val temp: TextView = v(R.id.fsTemp)
    private val badge: TextView = v(R.id.fsAlertsBadge)
    private val lensGroup: View = v(R.id.fsLenses)
    private val lens05: TextView = v(R.id.fsLens05)
    private val lens1: TextView = v(R.id.fsLens1)
    private val lens5: TextView = v(R.id.fsLens5)
    private val torch: ImageView = v(R.id.fsTorch)
    private val meterBox: View = v(R.id.fsMeter)
    private val meterFill: View = v(R.id.fsMeterFill)
    private val chat: View = v(R.id.fsChat)
    private val chatLines: LinearLayout = v(R.id.fsChatLines)
    private val scenes: LinearLayout = v(R.id.fsScenes)
    private val timer: TextView = v(R.id.fsTimer)
    private val pause: View = v(R.id.fsPause)
    private val pauseBars: View = v(R.id.fsPauseBars)
    private val play: View = v(R.id.fsPlay)
    private val stop: View = v(R.id.fsStop)
    private val stopMark: View = v(R.id.fsStopMark)
    private val mic: ImageView = v(R.id.fsMic)
    private val chatWrite: View = v(R.id.fsChatWrite)
    private val chatInput: android.widget.EditText = v(R.id.fsChatInput)
    // la riga delle scene (in orizzontale insieme a Fonti) lascia il posto a quella per scrivere in chat
    private val scenesBox: View = root.findViewById<View>(R.id.fsScenesRow) ?: root.findViewById(R.id.fsScenesScroll)
    private var writing = false
    private var imeSeen = false
    private var cut = intArrayOf(0, 0, 0, 0)
    private var navBottom = 0
    private var navEnd = 0

    // La barra dell'app (Home, Invia al PC, Diretta, Regia) sta sopra all'immagine: i tasti restano fuori
    fun setNavSpace(bottom: Int, end: Int) {
        // Fuori diretta, quando i tasti si nascondono sparisce anche la barra dell'app: lo spazio però resta
        // com'era, così Vai in diretta, Registra e gli altri tasti non si spostano sotto il dito
        if (!keysShown && !isLive() && bottom <= navBottom && end <= navEnd) return
        navBottom = bottom
        navEnd = end
        applyPad()
    }

    private fun applyPad() {
        root.setPadding(cut[0], cut[1], cut[2] + navEnd, cut[3] + navBottom)
    }

    private fun liftForKeyboard(ime: Int) {
        val d = activity.resources.displayMetrics.density
        // la barra si appoggia 8dp sopra la tastiera: si misura sullo schermo dove sta davvero (prima si
        // contava dal fondo della pagina, che non è il fondo dello schermo, e restava molto più in alto)
        val lift = if (ime > 0 && chatWrite.height > 0) {
            val decor = activity.window.decorView
            val dl = IntArray(2).also { decor.getLocationOnScreen(it) }
            val target = dl[1] + decor.height - ime - 8 * d
            // dal genitore (senza gli spostamenti e gli ingrandimenti dell'animazione)
            val pl = IntArray(2).also { (chatWrite.parent as View).getLocationOnScreen(it) }
            val naturalBottom = (pl[1] + chatWrite.bottom).toFloat()
            target - naturalBottom
        } else 0f
        chatWrite.translationY = lift
        if (!landscape) root.findViewById<View>(R.id.fsChatArea)?.translationY = lift
    }

    private fun setWriting(on: Boolean) {
        writing = on
        val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        imeSeen = false
        val sendBtn = v<View>(R.id.fsChatSend)
        val camBtns = root.findViewById<View>(R.id.fsCamBtns)
        if (on) {
            showKeys(true)
            main.removeCallbacks(hideKeys)
            // in verticale la barra finisce prima della colonna dei tasti (il tasto della chat resta libero
            // per chiuderla) e i tasti della fotocamera si fanno da parte finché scrivi
            if (!landscape) {
                val col = root.findViewById<View>(R.id.fsRightBtns)
                val d = activity.resources.displayMetrics.density
                if (col != null && col.width > 0) {
                    val lp = chatWrite.layoutParams as ViewGroup.MarginLayoutParams
                    lp.marginEnd = (root.width - root.paddingRight - col.left + 8 * d).toInt().coerceAtLeast((12 * d).toInt())
                    chatWrite.layoutParams = lp
                }
                camBtns?.animate()?.alpha(0f)?.setDuration(180)?.withEndAction { if (writing) camBtns.visibility = View.INVISIBLE }?.start()
            }
            chatWrite.visibility = View.VISIBLE
            scenesBox.visibility = View.INVISIBLE
            chatInput.requestFocus()
            imm.showSoftInput(chatInput, 0)
            // come la bozza: puntino dal tasto della chat, linea che scivola, barra che si compone
            ChatBarFx.open(chatWrite, v<View>(R.id.fsChatBtn), listOf(sendBtn), chatInput)
        } else {
            imm.hideSoftInputFromWindow(chatInput.windowToken, 0)
            ChatBarFx.close(chatWrite, v<View>(R.id.fsChatBtn), null, listOf(sendBtn), chatInput) {
                if (writing) return@close
                chatWrite.visibility = View.GONE
                scenesBox.visibility = View.VISIBLE
                liftForKeyboard(0)
                camBtns?.let { it.visibility = View.VISIBLE; it.animate().alpha(1f).setDuration(200).start() }
            }
            showKeys(true)
        }
    }

    private fun sendWritten() {
        val text = chatInput.text.toString().trim()
        if (text.isEmpty()) return
        chatInput.setText("")
        host.fsSendChat(text)
    }

    // I tasti che si nascondono dopo 5 secondi (le informazioni restano)
    // in orizzontale il microfono sta nella colonna dei tasti: si nascondono gli altri, lui resta
    private val rightKeys: List<View> = (root.findViewById<ViewGroup>(R.id.fsRightBtns)).let { col ->
        if (col.findViewById<View>(R.id.fsMic) == null) listOf(col)
        else (0 until col.childCount).map { col.getChildAt(it) }.filter { it.id != R.id.fsMic && it !is android.widget.Space }
    }
    private val keys: List<View> = rightKeys + listOfNotNull<View>(
        root.findViewById<View>(R.id.fsCamBtns),
        root.findViewById<View>(R.id.fsScenesScroll), root.findViewById<View>(R.id.fsSources),
        root.findViewById<View>(R.id.fsTitle), root.findViewById<View>(R.id.fsInfo),
    )
    private var keysShown = true
    private val hideKeys = Runnable { showKeys(false) }

    private val bold = ResourcesCompat.getFont(activity, R.font.inter_bold)
    private val regular = ResourcesCompat.getFont(activity, R.font.inter_regular)
    private val semibold = ResourcesCompat.getFont(activity, R.font.inter_semibold)

    var attached = false
        private set

    // In diretta lo schermo resta nel verso della diretta: se giri il telefono, i tasti restano
    // dove sono ma si girano per restare dritti (come in IRL Pro).
    private val turnable: List<View> = listOf(
        R.id.fsSettings, R.id.fsAlerts, R.id.fsAlertsBadge, R.id.fsPositions, R.id.fsChatBtn, R.id.fsTorch, R.id.fsExposure, R.id.fsFlip,
        R.id.fsSources, R.id.fsMic, R.id.fsLens05, R.id.fsLens1, R.id.fsLens5, R.id.fsPauseBars, R.id.fsPlay,
    ).map { root.findViewById<View>(it) }
    private var phoneDeg = 0
    private var turned = 0f
    private val tilt = object : android.view.OrientationEventListener(activity) {
        override fun onOrientationChanged(deg: Int) {
            if (deg == ORIENTATION_UNKNOWN) return
            val snapped = ((deg + 45) / 90 % 4) * 90
            // un po' di margine per non farli ballare a metà strada
            var diff = kotlin.math.abs(deg - snapped)
            if (diff > 180) diff = 360 - diff
            if (diff > 30 || snapped == phoneDeg) return
            phoneDeg = snapped
            turnKeys()
        }
    }

    private fun turnKeys() {
        var want = 0f
        if (isLive()) {
            @Suppress("DEPRECATION")
            val screen = activity.windowManager.defaultDisplay.rotation * 90
            var r = ((360 - phoneDeg) % 360 - screen) % 360
            if (r < 0) r += 360
            if (r > 180) r -= 360
            want = r.toFloat()
        }
        if (want == turned) return
        turned = want
        for (k in turnable) k.animate().rotation(want).setDuration(250).start()
    }

    init {
        root.onUserTouch = {
            val wasHidden = !keysShown
            showKeys(true)
            wasHidden
        }
        // un tocco sull'immagine nasconde i tasti (restano LIVE, tempo, pausa, stop, microfono e chat);
        // un altro tocco li fa tornare
        root.onEmptyTap = { if (!writing) showKeys(false) }
        v<View>(R.id.fsPositions).setOnClickListener { host.fsPositions() }
        v<View>(R.id.fsChatBtn).setOnClickListener { setWriting(!writing) }
        v<View>(R.id.fsChatSend).setOnClickListener { sendWritten() }
        chatInput.setOnEditorActionListener { _, id, _ ->
            if (id == android.view.inputmethod.EditorInfo.IME_ACTION_SEND) { sendWritten(); true } else false
        }
        v<View>(R.id.fsSettings).setOnClickListener { host.fsSettings() }
        v<View>(R.id.fsSources).setOnClickListener { host.fsSources() }
        v<View>(R.id.fsTitle).setOnClickListener { host.fsTitle() }
        v<View>(R.id.fsFlip).setOnClickListener { Live.switchCamera() }
        v<View>(R.id.fsAlerts).setOnClickListener { showAlerts() }
        v<View>(R.id.fsExposure).setOnClickListener { exposureDialog() }
        torch.setOnClickListener { Live.camera?.let { it.setTorch(!it.torch) } }
        mic.setOnClickListener { Live.micMuted = !Live.micMuted }
        pause.setOnClickListener { onPause() }
        stop.setOnClickListener { onStop() }
        lens05.setOnClickListener { setZoom(lensValue(0)) }
        lens1.setOnClickListener { setZoom(1f) }
        lens5.setOnClickListener { setZoom(lensValue(2)) }
        // Senza barre di Android: i tasti restano fuori dal foro della fotocamera
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val c = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            val b = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            cut = intArrayOf(maxOf(0, c.left - b.left), maxOf(0, c.top - b.top), maxOf(0, c.right - b.right), maxOf(0, c.bottom - b.bottom))
            applyPad()
            // tastiera: la riga per scrivere (e in verticale la chat) salgono sopra
            val ime = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime()).bottom
            val imeOn = insets.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime())
            if (writing) {
                if (imeOn) imeSeen = true
                else if (imeSeen) {
                    // tastiera chiusa (anche col tasto indietro): si chiude anche la riga
                    main.post { setWriting(false) }
                }
            }
            liftForKeyboard(if (writing && imeOn) ime else 0)
            insets
        }
    }

    fun attach(container: ViewGroup) {
        if (root.parent == null) container.addView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.visibility = View.VISIBLE
        attached = true
        scenesKey = ""
        showKeys(true)
        host.fsKeysShown(true)
        main.removeCallbacks(meterTick)
        main.post(meterTick)
        main.removeCallbacks(slowTick)
        main.post(slowTick)
        if (tilt.canDetectOrientation()) tilt.enable()
        androidx.core.view.ViewCompat.requestApplyInsets(root)
    }

    fun detach() {
        if (writing) setWriting(false)
        attached = false
        root.visibility = View.GONE
        tilt.disable()
        main.removeCallbacks(meterTick)
        main.removeCallbacks(slowTick)
        main.removeCallbacks(hideKeys)
    }

    // ---------------------------------------------------------------- tasti che si nascondono

    private fun isLive() = Live.phase == Live.Phase.LIVE || Live.phase == Live.Phase.RECONNECTING || Live.phase == Live.Phase.STARTING

    private fun showKeys(on: Boolean) {
        main.removeCallbacks(hideKeys)
        if (on != keysShown) {
            keysShown = on
            host.fsKeysShown(on)
            for (k in keys) {
                k.animate().cancel()
                if (on) {
                    k.visibility = View.VISIBLE
                    k.animate().alpha(1f).setDuration(180).start()
                } else {
                    k.animate().alpha(0f).setDuration(220).withEndAction { if (!keysShown) k.visibility = View.INVISIBLE }.start()
                }
            }
        }
        // Dopo 5 secondi senza toccare i tasti si nascondono (solo in diretta: prima si prepara tutto)
        if (on && attached && isLive() && !writing) main.postDelayed(hideKeys, 5_000)
    }

    // ---------------------------------------------------------------- aggiornamento

    private val meterTick = object : Runnable {
        override fun run() {
            if (!attached) return
            val h = meterBox.height
            val lp = meterFill.layoutParams
            val want = (h * (if (Live.micMuted || Live.paused) 0f else Live.micLevel)).toInt()
            if (lp.height != want) {
                lp.height = want
                meterFill.layoutParams = lp
            }
            main.postDelayed(this, 80)
        }
    }

    private val slowTick = object : Runnable {
        override fun run() {
            if (!attached) return
            phoneInfo()
            update()
            main.postDelayed(this, 1_000)
        }
    }

    fun update() {
        if (!attached) return
        val phase = Live.phase
        val on = isLive()
        // LIVE / ANTEPRIMA
        live.setBackgroundResource(if (phase == Live.Phase.LIVE || phase == Live.Phase.RECONNECTING) R.drawable.fs_live else R.drawable.fs_live_off)
        liveText.text = when (phase) {
            Live.Phase.LIVE -> "LIVE"
            Live.Phase.RECONNECTING -> L.t("RICONNESSIONE…")
            Live.Phase.STARTING -> L.t("AVVIO…")
            else -> L.t("ANTEPRIMA")
        }
        liveDot.visibility = if (phase == Live.Phase.LIVE) View.VISIBLE else View.GONE
        viewers.text = Live.viewers?.let { "%,d".format(Locale.ITALY, it) } ?: "—"
        titleText.text = host.fsTitleText()

        // Rete
        mbps.text = if (on && Live.kbps > 0) String.format(Locale.ITALY, "%.1f Mbps", Live.kbps / 1000.0) else "— Mbps"
        val b = Live.bytesSent
        val used = if (b >= 100_000_000L || !on) String.format(Locale.ITALY, "%.1f GB", b / 1_000_000_000.0)
        else String.format(Locale.ITALY, "%d MB", b / 1_000_000L)
        gb.text = if (landscape) " · $used" else L.t("$used usati")
        nets.text = Live.networkName()

        // Avvisi
        val n = Live.alertsUnseen
        badge.visibility = if (n > 0) View.VISIBLE else View.GONE
        badge.text = if (n > 9) "9+" else n.toString()

        // Fotocamera
        val cam = Live.camera
        cam?.onControlsChanged = { main.post { update() } }
        torch.visibility = if (cam != null && cam.hasFlash && !cam.front) View.VISIBLE else View.GONE
        val torchOn = cam?.torch == true
        torch.background.mutate().setTint(if (torchOn) 0xFFFFC83D.toInt() else 0x6B0A0A0F)
        torch.setColorFilter(if (torchOn) 0xFF14110A.toInt() else Color.WHITE)
        val zMin = cam?.zoomMin ?: 1f
        val zMax = cam?.zoomMax ?: 1f
        lens05.visibility = if (zMin < 0.95f) View.VISIBLE else View.GONE
        lens5.visibility = if (zMax >= 2f) View.VISIBLE else View.GONE
        lens05.text = lensLabel(lensValue(0))
        lens5.text = lensLabel(lensValue(2))
        lensGroup.visibility = if (lens05.visibility == View.VISIBLE || lens5.visibility == View.VISIBLE) View.VISIBLE else View.GONE
        val z = cam?.zoom ?: 1f
        val active = listOf(lens05 to lensValue(0), lens1 to 1f, lens5 to lensValue(2))
            .filter { it.first.visibility == View.VISIBLE }
            .minByOrNull { kotlin.math.abs(it.second - z) }?.first
        for (t in listOf(lens05, lens1, lens5)) {
            val a = t === active
            t.setBackgroundResource(if (a) R.drawable.fs_lens_on else 0)
            t.setTextColor(if (a) 0xFF14110A.toInt() else 0xFFF4F4F7.toInt())
            t.typeface = if (a) bold else semibold
        }

        // Microfono
        mic.setImageResource(if (Live.micMuted) R.drawable.fs_ic_mic_off else R.drawable.fs_ic_mic)
        mic.setColorFilter(if (Live.micMuted) 0xFFFF8098.toInt() else Color.WHITE)
        mic.contentDescription = if (Live.micMuted) L.t("Microfono spento: tocca per riaccenderlo") else L.t("Microfono acceso: tocca per mutare")

        // Tempo, pausa e fine diretta
        if (phase == Live.Phase.LIVE || phase == Live.Phase.RECONNECTING) {
            val secs = ((System.currentTimeMillis() - Live.liveSinceMs) / 1000).coerceAtLeast(0)
            timer.text = "%02d:%02d:%02d".format(secs / 3600, secs % 3600 / 60, secs % 60)
            timer.visibility = View.VISIBLE
        } else timer.visibility = View.INVISIBLE
        pause.visibility = if (on) View.VISIBLE else View.GONE
        pauseBars.visibility = if (Live.paused) View.GONE else View.VISIBLE
        play.visibility = if (Live.paused) View.VISIBLE else View.GONE
        pause.contentDescription = if (Live.paused) L.t("Riprendi la diretta") else L.t("Metti in pausa la diretta")
        stopMark.setBackgroundResource(if (on) R.drawable.fs_stop else R.drawable.fs_rec)
        stop.contentDescription = if (on) L.t("Termina diretta") else L.t("Vai in diretta")
        stop.isEnabled = phase != Live.Phase.STARTING
        stop.alpha = if (phase == Live.Phase.STARTING) 0.5f else 1f

        renderChat()
        renderScenes()
        turnKeys()
        if (on && keysShown && !writing && !main.hasCallbacks(hideKeys)) main.postDelayed(hideKeys, 5_000)
    }

    // Batteria e temperatura (la temperatura è quella della batteria, come nelle app di diretta)
    private fun phoneInfo() {
        val bat = activity.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return
        val level = bat.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) * 100 / maxOf(1, bat.getIntExtra(BatteryManager.EXTRA_SCALE, 100))
        val plugged = bat.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        val tempC = bat.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10
        battery.level = level / 100f
        battery.fillColor = if (level <= 20 && !plugged) 0xFFFF3B5C.toInt() else 0xFF3CDC8C.toInt()
        batt.text = if (plugged) "$level% ⚡" else "$level%"
        val thermal = (activity.getSystemService(Context.POWER_SERVICE) as PowerManager).currentThermalStatus
        val (word, color) = when {
            thermal >= PowerManager.THERMAL_STATUS_SEVERE || tempC >= 45 -> L.t("troppo caldo") to 0xFFFF3B5C.toInt()
            thermal >= PowerManager.THERMAL_STATUS_MODERATE || tempC >= 41 -> L.t("caldo") to 0xFFFFC83D.toInt()
            else -> L.t("ok") to 0xFFD6D6DE.toInt()
        }
        temp.text = "$tempC °C · $word"
        temp.setTextColor(color)
    }

    // ---------------------------------------------------------------- chat solo per te

    private val palette = intArrayOf(0xFF7FD3FF.toInt(), 0xFFFFB86B.toInt(), 0xFFC9A8FF.toInt(), 0xFF9FE7C0.toInt(), 0xFFFF8FA8.toInt())
    private var chatKey = ""

    private fun nameColor(l: ChatLine): Int {
        val c = try { l.color?.let { Color.parseColor(it) } } catch (_: Exception) { null }
        // colori troppo scuri non si leggono sopra la fotocamera
        if (c != null) {
            val lum = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000
            if (lum >= 110) return c
        }
        return palette[(l.name.hashCode() and 0x7FFFFFFF) % palette.size]
    }

    // La chat «solo per te» è sempre presente e piena (la chat della diretta, se c'è, la regoli in Posizioni)
    private fun renderChat() {
        chat.visibility = View.VISIBLE
        val max = if (landscape) 4 else 5
        val lines = Live.chatLog.takeLast(max)
        val key = lines.joinToString("\u0001") { it.name + it.text }
        if (key == chatKey) return
        chatKey = key
        chatLines.removeAllViews()
        val d = activity.resources.displayMetrics.density
        for ((i, l) in lines.withIndex()) {
            val t = TextView(activity)
            val sb = SpannableStringBuilder()
            sb.append(l.name)
            sb.setSpan(ForegroundColorSpan(nameColor(l)), 0, l.name.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (bold != null) sb.setSpan(TypefaceSpan(bold), 0, l.name.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            val body = if (l.event != null && !l.system.isNullOrEmpty()) l.system else l.text
            sb.append(" ").append(body)
            t.text = sb
            t.typeface = regular
            t.setTextColor(0xFFF4F4F7.toInt())
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            t.setLineSpacing(0f, 1.35f)
            t.includeFontPadding = false
            t.setShadowLayer(2 * d, 0f, 1 * d, 0xE6000000.toInt())
            t.maxLines = 3
            t.ellipsize = android.text.TextUtils.TruncateAt.END
            chatLines.addView(t, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                if (i > 0) topMargin = (3 * d).toInt()
            })
        }
    }

    // ---------------------------------------------------------------- scene

    private var scenesKey = ""

    private fun renderScenes() {
        val list = host.fsScenes()
        val cur = host.fsCurrentScene()
        val key = list.joinToString("|") { it.id + it.name } + cur
        if (key == scenesKey) return
        scenesKey = key
        scenes.removeAllViews()
        val d = activity.resources.displayMetrics.density
        for ((i, sc) in list.withIndex()) {
            val on = sc.id == cur
            val t = TextView(activity)
            t.text = sc.name
            t.gravity = android.view.Gravity.CENTER
            t.setPadding(((if (landscape) 13 else 14) * d).toInt(), 0, ((if (landscape) 13 else 14) * d).toInt(), 0)
            t.setBackgroundResource(if (on) R.drawable.fs_scene_on else R.drawable.fs_scene)
            t.setTextColor(if (on) 0xFF14110A.toInt() else 0xFFF4F4F7.toInt())
            t.typeface = if (on) bold else regular
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            t.maxLines = 1
            t.includeFontPadding = false
            t.setOnClickListener { host.fsPickScene(sc) }
            t.setOnLongClickListener { host.fsSceneMenu(sc); true }
            scenes.addView(t, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, (36 * d).toInt()).apply {
                if (i > 0) marginStart = (6 * d).toInt()
            })
        }
        // «+» per aggiungere una scena, come nella vista normale
        val plus = TextView(activity).apply {
            text = "+"
            gravity = android.view.Gravity.CENTER
            setBackgroundResource(R.drawable.fs_scene)
            setTextColor(0xFFF4F4F7.toInt())
            typeface = regular
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            includeFontPadding = false
            contentDescription = L.t("Nuova scena")
            setOnClickListener { host.fsNewScene() }
        }
        scenes.addView(plus, LinearLayout.LayoutParams((36 * d).toInt(), (36 * d).toInt()).apply {
            if (list.isNotEmpty()) marginStart = (6 * d).toInt()
        })
    }

    // ---------------------------------------------------------------- pausa e fine diretta (sempre con conferma)

    private fun onPause() {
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

    private fun onStop() {
        if (!isLive()) {
            host.fsGo()
            return
        }
        // come nella schermata di prima: chiudere, oppure passare la diretta a OBS sul PC
        AlertDialog.Builder(activity)
            .setTitle(L.t("Diretta in corso"))
            .setItems(arrayOf(L.t("Termina la diretta"), L.t("Passa la diretta al PC (OBS)"))) { _, which ->
                if (which == 0) {
                    AlertDialog.Builder(activity)
                        .setMessage(L.t("Sei sicuro di voler chiudere la live?"))
                        .setPositiveButton(L.t("Chiudi la live")) { _, _ -> Live.stopLive() }
                        .setNegativeButton(L.t("Annulla"), null)
                        .pop()
                } else {
                    android.widget.Toast.makeText(activity, L.t("Passo la diretta al PC…"), android.widget.Toast.LENGTH_SHORT).show()
                    Live.handoffToPc(activity) { err ->
                        android.widget.Toast.makeText(activity, err ?: L.t("Diretta passata a OBS."), android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            }
            .setNegativeButton(L.t("Annulla"), null)
            .pop()
    }

    // ---------------------------------------------------------------- lenti

    // 0 = grandangolo, 2 = zoom: si usa quello che il telefono ha davvero (fino a 0,5× e 5×)
    private fun lensValue(i: Int): Float {
        val cam = Live.camera ?: return 1f
        return when (i) {
            0 -> maxOf(cam.zoomMin, 0.5f)
            2 -> if (cam.zoomMax >= 5f) 5f else 2f
            else -> 1f
        }
    }

    private fun lensLabel(z: Float): String {
        val s = if (z == z.toInt().toFloat()) z.toInt().toString() else String.format(Locale.ITALY, "%.1f", z)
        return "$s×"
    }

    private fun setZoom(z: Float) {
        Live.camera?.setZoom(z)
        update()
    }

    // ---------------------------------------------------------------- avvisi

    private fun showAlerts() {
        val list = Live.alertLog.toList()
        Live.alertsUnseen = 0
        update()
        val fmt = java.text.SimpleDateFormat("HH:mm", Locale.ITALY)
        val items = list.map { e ->
            val a = e.alert
            buildString {
                append(fmt.format(java.util.Date(e.timeMs))).append("  ")
                append(a.name).append(" · ").append(a.title)
                if (a.message.isNotBlank()) append(" — «").append(a.message).append("»")
            }
        }
        val b = AlertDialog.Builder(activity).setTitle(L.t("Ultimi avvisi"))
        if (items.isEmpty()) b.setMessage(L.t("Nessun avviso per ora: qui trovi follow, abbonamenti, bit, raid e donazioni appena arrivano."))
        else b.setItems(items.toTypedArray(), null)
        b.setPositiveButton(L.t("Chiudi"), null).pop()
    }

    // ---------------------------------------------------------------- luminosità e messa a fuoco

    private fun exposureDialog() {
        val cam = Live.camera ?: return
        val d = activity.resources.displayMetrics.density
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((22 * d).toInt(), (8 * d).toInt(), (22 * d).toInt(), 0)
        }
        fun label(text: String) = TextView(activity).apply {
            this.text = text
            setTextColor(0xFFF4F4F7.toInt())
            typeface = semibold
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, (12 * d).toInt(), 0, (4 * d).toInt())
        }
        fun ends(a: String, b: String) = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(TextView(activity).apply { text = a; setTextColor(0xFFA6A6B5.toInt()); textSize = 12f }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(activity).apply { text = b; setTextColor(0xFFA6A6B5.toInt()); textSize = 12f })
        }
        var light: SeekBar? = null
        if (cam.exposureMax > cam.exposureMin) {
            box.addView(label(L.t("Luminosità")))
            light = SeekBar(activity).apply {
                max = cam.exposureMax - cam.exposureMin
                progress = cam.exposure - cam.exposureMin
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar, p: Int, user: Boolean) { if (user) cam.setExposure(p + cam.exposureMin) }
                    override fun onStartTrackingTouch(s: SeekBar) {}
                    override fun onStopTrackingTouch(s: SeekBar) {}
                })
            }
            box.addView(light)
            box.addView(ends(L.t("Più scuro"), L.t("Più chiaro")))
        }
        var auto: MaterialSwitch? = null
        var focus: SeekBar? = null
        if (cam.minFocus > 0f) {
            box.addView(label(L.t("Messa a fuoco")))
            val sw = MaterialSwitch(activity).apply {
                text = L.t("Automatica")
                isChecked = cam.focusAuto
                setTextColor(0xFFF4F4F7.toInt())
            }
            auto = sw
            box.addView(sw)
            val sb = SeekBar(activity).apply {
                max = 100
                progress = (cam.focus / cam.minFocus * 100).toInt()
                isEnabled = !cam.focusAuto
                alpha = if (cam.focusAuto) 0.4f else 1f
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar, p: Int, user: Boolean) { if (user) cam.setFocus(false, cam.minFocus * p / 100f) }
                    override fun onStartTrackingTouch(s: SeekBar) {}
                    override fun onStopTrackingTouch(s: SeekBar) {}
                })
            }
            focus = sb
            sw.setOnCheckedChangeListener { _, on ->
                sb.isEnabled = !on
                sb.alpha = if (on) 0.4f else 1f
                cam.setFocus(on, cam.minFocus * sb.progress / 100f)
            }
            box.addView(sb)
            box.addView(ends(L.t("Lontano"), L.t("Vicino")))
        }
        if (light == null && auto == null) {
            box.addView(label(L.t("Questa fotocamera non permette di cambiare luminosità e messa a fuoco.")))
        }
        AlertDialog.Builder(activity)
            .setTitle(L.t("Luminosità e messa a fuoco"))
            .setView(box)
            .setNeutralButton(L.t("Tutto automatico")) { _, _ ->
                cam.setExposure(0)
                cam.setFocus(true, 0f)
            }
            .setPositiveButton(L.t("Chiudi"), null)
            .pop()
        showKeys(true)
    }
}

// Barra da 0 a 100 come nella bozza dell'Editor: binario sottile, parte piena colorata, pallino bianco.
class FsSlider(context: Context, private val color: Int) : View(context) {
    var value = 0
        set(v) {
            field = v.coerceIn(0, 100)
            invalidate()
        }
    var onChange: ((Int) -> Unit)? = null
    private val d = resources.displayMetrics.density
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x24FFFFFF }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = this@FsSlider.color }
    private val thumb = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = Color.WHITE
        setShadowLayer(2 * d, 0f, 1 * d, 0x80000000.toInt())
    }
    private val r = RectF()

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null) // per l'ombra del pallino
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (28 * d).toInt())
    }

    override fun onDraw(c: Canvas) {
        val pad = 10 * d
        val cy = height / 2f
        val w = width - 2 * pad
        r.set(pad, cy - 3 * d, pad + w, cy + 3 * d)
        c.drawRoundRect(r, 3 * d, 3 * d, track)
        val x = pad + w * value / 100f
        if (value > 0) {
            r.set(pad, cy - 3 * d, x, cy + 3 * d)
            c.drawRoundRect(r, 3 * d, 3 * d, fill)
        }
        c.drawCircle(x, cy, 10 * d, thumb)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val pad = 10 * d
                val v = ((e.x - pad) / (width - 2 * pad) * 100f).toInt().coerceIn(0, 100)
                if (v != value) {
                    value = v
                    onChange?.invoke(v)
                }
                return true
            }
        }
        return true
    }
}
