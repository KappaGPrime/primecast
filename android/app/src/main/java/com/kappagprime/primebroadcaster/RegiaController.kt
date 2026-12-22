package com.kappagprime.primebroadcaster

import android.graphics.Color
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.materialswitch.MaterialSwitch
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

// Un canale che si può comandare: il proprio oppure quello di chi ci ha aggiunto come regista.
class RegiaChannel(val ownerId: String, val login: String, val name: String, val own: Boolean)

// Sezione "Regia": comandi di OBS (scene, audio, fonti, diretta) e chat, secondo i permessi.
class RegiaController(private val activity: AppCompatActivity, private val root: View) {
    companion object {
        // Permessi che il proprietario può dare a ogni regista (stessi nomi del custode).
        val PERMS = listOf(
            "scenes" to L.t("Cambiare scena"),
            "audio" to L.t("Audio (togliere e rimettere)"),
            "sources" to L.t("Mostrare, nascondere e modificare le fonti"),
            "stream" to L.t("Avviare e fermare la diretta"),
            "pause" to L.t("Pausa e muto"),
            "intercom" to L.t("Interfono"),
            "record" to L.t("Avviare e fermare la registrazione"),
            "chat" to L.t("Vedere la chat"),
            "chatmod" to L.t("Sospendere e bannare in chat"),
            "preview" to L.t("Anteprima"),
        )
        private const val MAX_CHAT = 250
    }

    private val main = Handler(Looper.getMainLooper())
    private val prefs = activity.getSharedPreferences("settings", AppCompatActivity.MODE_PRIVATE)
    private val client = Http.base.newBuilder().pingInterval(20, TimeUnit.SECONDS).build()

    private val channelButton: MaterialButton = root.findViewById(R.id.regiaChannel)
    private val teamButton: MaterialButton = root.findViewById(R.id.regiaTeam)
    private val statusText: TextView = root.findViewById(R.id.regiaStatus)
    private val alertsText: TextView = root.findViewById(R.id.regiaAlerts)
    private val viewGroup: MaterialButtonToggleGroup = root.findViewById(R.id.regiaView)
    private val controlsScroll: View = root.findViewById(R.id.regiaControlsScroll)
    // Chat con tutte le emote (7TV, BetterTTV, FFZ): la stessa pagina del pannello in OBS
    private val chatScroll: WebView = root.findViewById(R.id.regiaChatScroll)
    private var chatLoaded = ""
    private val feedScroll: View = root.findViewById(R.id.regiaFeedScroll)
    private val pageScroll: ScrollView? = root.findViewById(R.id.regiaPage)
    private val programBox: android.widget.FrameLayout = root.findViewById(R.id.regiaProgramBox)
    private val previewImage = android.widget.ImageView(activity).apply { scaleType = android.widget.ImageView.ScaleType.FIT_CENTER }
    // regista senza il permesso «Anteprima»
    private val noPreview = TextView(activity).apply {
        text = L.t("Il proprietario non ti ha dato l'anteprima.")
        textSize = 12.5f
        setTextColor(0xFFA6A6B5.toInt())
        gravity = android.view.Gravity.CENTER
        visibility = View.GONE
    }
    private var previewAt = 0L
    private var previewAskAt = 0L

    // --- Posizioni: spostare le fonti della scena (frecce o dito sull'anteprima)
    private val posOverlay = PosOverlay(activity)
    private val posPanel = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
    private var posSelected = -1L
    private var posKey = ""
    private var posStep = 10
    private val posChips = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
    private var posPendX = 0f
    private var posPendY = 0f
    private var posFlushAt = 0L
    private var lastErr = ""
    private var lastErrAt = 0L
    private val feedBox: LinearLayout = root.findViewById(R.id.regiaFeed)
    private var feedKey = ""
    private val liveRow: View = root.findViewById(R.id.regiaLiveRow)
    // PAUSA e MUTO: gli stessi due tasti della Diretta e di OBS (permesso «Pausa e muto»)

    // --- Regia riordinata come la bozza ------------------------------------------------------------
    private val inter by lazy { androidx.core.content.res.ResourcesCompat.getFont(activity, R.font.inter_regular) }
    private val interSemi by lazy { androidx.core.content.res.ResourcesCompat.getFont(activity, R.font.inter_semibold) }
    private fun roundBg(color: Int, radius: Int, stroke: Int = 0) = android.graphics.drawable.GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat(); if (stroke != 0) setStroke(dp(1), stroke)
    }
    // Barra con titolo e categoria sopra l'anteprima (come nella Diretta): toccandola si cambiano
    private val titleMain = TextView(activity).apply { textSize = 13f; setTextColor(0xFFF4F4F7.toInt()); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
    private val titleGame = TextView(activity).apply { textSize = 11f; setTextColor(0xFF9C9CAC.toInt()); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
    private val titleBar = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = roundBg(0x0AFFFFFF, 14, 0x1AFFFFFF)
        setPadding(dp(14), 0, dp(14), 0)
        isClickable = true
        visibility = View.GONE
    }
    private var titleAskAt = 0L
    private val quietIds = HashSet<Int>()
    private var savedTitle: Pair<String, String>? = null
    // Quadratino della Pausa: c'è solo in diretta, a destra di «Termina diretta»
    private val pauseSquare = MaterialButton(activity).apply {
        insetTop = 0; insetBottom = 0; minWidth = 0; minHeight = 0
        iconPadding = 0
        iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
        setIconResource(R.drawable.ic_music_playpause)
        iconSize = dp(20)
        cornerRadius = dp(16)
        strokeWidth = dp(1) + dp(1) / 2
        setPadding(0, 0, 0, 0)
        visibility = View.GONE
        contentDescription = L.t("Pausa")
    }
    // Chat: tasto «Scrivi» che si allunga nella barra per scrivere
    private val chatFrame = android.widget.FrameLayout(activity)
    private val composer = ChatComposer(activity) { text -> send(JSONObject().put("cmd", "chat_send").put("text", text)) }
    // In fondo: Interfono e «Altre funzioni»
    private fun sectionLabel(t: String) = TextView(activity).apply {
        text = t.uppercase()
        textSize = 12f
        letterSpacing = 0.06f
        setTextColor(0xFF9C9CAC.toInt())
        setPadding(dp(4), dp(18), 0, dp(8))
    }
    private val icLabel = sectionLabel(L.t("Interfono"))
    private val moreLabel = sectionLabel(L.t("Altre funzioni"))
    private val moreCard = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        background = roundBg(0x0AFFFFFF, 22, 0x14FFFFFF)
        clipToOutline = true
    }
    private fun moreRow(icon: Int, title: String, sub: String, click: () -> Unit) = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(12))
        isClickable = true
        foreground = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x14FFFFFF), null, null)
        setOnClickListener { click() }
        val ib = android.widget.FrameLayout(activity).apply { background = roundBg(0x1FFFC83D, 10) }
        ib.addView(android.widget.ImageView(activity).apply {
            setImageResource(icon)
            imageTintList = android.content.res.ColorStateList.valueOf(0xFFFFC83D.toInt())
        }, android.widget.FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER))
        addView(ib, LinearLayout.LayoutParams(dp(34), dp(34)))
        val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(activity).apply { text = title; textSize = 14f; setTextColor(0xFFF4F4F7.toInt()); typeface = interSemi })
        col.addView(TextView(activity).apply { text = sub; textSize = 12f; setTextColor(0xFF9C9CAC.toInt()); typeface = inter; setPadding(0, dp(2), 0, 0) })
        addView(col, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(12); marginEnd = dp(8) })
        addView(TextView(activity).apply { text = "›"; textSize = 18f; setTextColor(0xFF6E6E80.toInt()) })
    }
    private var moreBuilt = false
    private val moreRows = HashMap<String, View>()

    private fun keyButton(text: String, icon: Int) = MaterialButton(activity).apply {
        this.text = text
        setIconResource(icon)
        insetTop = 0
        insetBottom = 0
        cornerRadius = dp(20)
        strokeWidth = dp(1)
        setTextColor(ContextCompat.getColor(activity, R.color.pb_text))
        iconTint = android.content.res.ColorStateList.valueOf(ContextCompat.getColor(activity, R.color.pb_text))
        backgroundTintList = android.content.res.ColorStateList.valueOf(0x0AFFFFFF)
        strokeColor = android.content.res.ColorStateList.valueOf(0x14FFFFFF)
    }

    private fun paintKey(b: MaterialButton, on: Boolean, color: Int) {
        val c = if (on) color else ContextCompat.getColor(activity, R.color.pb_text)
        b.setTextColor(c)
        b.iconTint = android.content.res.ColorStateList.valueOf(c)
        b.backgroundTintList = android.content.res.ColorStateList.valueOf(if (on) (color and 0x00FFFFFF) or 0x1A000000 else 0x0AFFFFFF)
        b.strokeColor = android.content.res.ColorStateList.valueOf(if (on) (color and 0x00FFFFFF) or 0x59000000 else 0x14FFFFFF)
    }
    private val streamButton: MaterialButton = root.findViewById(R.id.regiaStream)
    private val recordButton: MaterialButton = root.findViewById(R.id.regiaRecord)
    private val scenesTitle: View = root.findViewById(R.id.regiaScenesTitle)
    private val scenesBox: android.widget.GridLayout = root.findViewById(R.id.regiaScenes)
    private val audioTitle: View = root.findViewById(R.id.regiaAudioTitle)
    private val audioBox: LinearLayout = root.findViewById(R.id.regiaAudio)
    // Musica del PC (Spotify, YouTube nel browser…): mini lettore sotto l'audio
    private val musicPanel = MusicPanel(activity) { send(it) }.also { mp ->
        val parent = audioBox.parent as ViewGroup
        parent.addView(mp.bar, parent.indexOfChild(audioBox) + 1, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })
    }
    private val itemsTitle: View = root.findViewById(R.id.regiaItemsTitle)
    private val itemsBox: LinearLayout = root.findViewById(R.id.regiaItems)

    private var started = false
    private var visible = false
    private var channels = listOf<RegiaChannel>()
    private var channel: RegiaChannel? = null
    private var loadingChannels = false

    // Collegamento alla stanza
    private var socket: WebSocket? = null
    private var generation = 0
    private var backoff = 2_000L
    private var connected = false
    private var connecting = false
    private var obsOnline = false
    private var perms = JSONObject()
    private var state: JSONObject? = null
    private var stateAt = 0L
    private var nextId = 1
    private var structureKey = ""
    // Interruttori appena toccati: per un attimo vale la scelta fatta, non lo stato che arriva
    private val pendingUntil = HashMap<String, Long>()
    private var propsDialog: AlertDialog? = null
    private var propsSource = ""
    private var propsBox: LinearLayout? = null
    private var chatStatus = ""

    private fun chatStart(login: String) {
        if (login == chatLoaded) return
        chatLoaded = login
        if (Demo.on) { chatScroll.loadDataWithBaseURL(null, Demo.chatHtml(), "text/html", "utf-8", null); return }
        chatScroll.loadUrl("${Config.CHAT_URL}?ro=1&channel=${enc(login)}")
        // spazio in fondo alla chat per il tasto «Scrivi» (gli ultimi messaggi non finiscono sotto)
        for (t in listOf(1_500L, 4_000L)) main.postDelayed({
            if (chatLoaded == login) chatScroll.evaluateJavascript("document.body.style.paddingBottom='66px';window.scrollTo(0,document.body.scrollHeight)", null)
        }, t)
    }

    private fun chatStop() {
        if (chatLoaded.isEmpty()) return
        chatLoaded = ""
        chatScroll.loadUrl("about:blank")
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (Demo.on) {
                // regia di prova: livelli audio e tempo che si muovono, anteprima sempre presente
                demoRefresh()
                main.postDelayed(this, 1000)
                return
            }
            renderStatus()
            // anteprima di quello che succede sul PC, anche fuori diretta: si chiede finché la pagina è aperta
            val now = System.currentTimeMillis()
            val allowed = channel?.own == true || perms.optBoolean("preview")
            noPreview.visibility = if (connected && !allowed) View.VISIBLE else View.GONE
            if (allowed && visible && connected && obsOnline && AppConfig.preview && now - previewAskAt > 4000) {
                previewAskAt = now
                socket?.send("{\"t\":\"preview\"}")
            }
            if (previewAt > 0 && now - previewAt > 8000) {
                previewImage.setImageDrawable(null)
                previewAt = 0
            }
            main.postDelayed(this, 1000)
        }
    }

    // Dichiarate PRIMA di init: init disegna già la regia, e in Kotlin una proprietà dichiarata dopo
    // vale ancora «null» in quel momento (era la causa dell'app che si chiudeva all'avvio).
    private var precheckButton: View? = null
    private var lastPrecheck: JSONArray? = null
    private var icDevices = JSONArray()
    private var icMe = ""
    private var icTarget = "all"
    private var icBox: LinearLayout? = null
    private var icTargetButton: MaterialButton? = null
    private var icPtt: MaterialButton? = null
    private var icListen: com.google.android.material.materialswitch.MaterialSwitch? = null
    private var icOutButton: MaterialButton? = null
    private val icClear = Runnable { renderIntercom() }
    private var layouts = JSONObject()
    private var arrangeButton: View? = null
    private val SCENE_COLORS = listOf(
        "" to L.t("Normale"), "#FF4D6A" to L.t("Rosso"), "#FF9F1A" to L.t("Arancione"), "#FFC83D" to L.t("Giallo"),
        "#3CDC8C" to L.t("Verde"), "#4DA3FF" to L.t("Azzurro"), "#B07CFF" to L.t("Viola")
    )

    init {
        chatScroll.settings.javaScriptEnabled = true
        chatScroll.settings.domStorageEnabled = true
        chatScroll.setBackgroundColor(0xFF1F2129.toInt())
        channelButton.setOnClickListener { pickChannel() }
        teamButton.setOnClickListener { openTeam() }
        // Schede Audio · Fonti · Chat · Attività: si aprono sotto e spingono giù il resto;
        // ripremendo la scheda aperta (o toccando uno spazio vuoto) si chiudono
        viewGroup.isSingleSelection = true
        viewGroup.isSelectionRequired = false
        when (prefs.getString("regiaView", "none")) {
            "controls" -> viewGroup.check(R.id.viewControls)
            "chat" -> viewGroup.check(R.id.viewChat)
            "feed" -> viewGroup.check(R.id.viewFeed)
            "pos" -> viewGroup.check(R.id.viewPos)
            "both" -> viewGroup.check(R.id.viewBoth)
        }
        viewGroup.addOnButtonCheckedListener { group, id, checked ->
            if (!checked && group.checkedButtonId != View.NO_ID) return@addOnButtonCheckedListener
            prefs.edit().putString(
                "regiaView", if (!checked) "none" else when (id) {
                    R.id.viewControls -> "controls"
                    R.id.viewChat -> "chat"
                    R.id.viewFeed -> "feed"
                    R.id.viewPos -> "pos"
                    else -> "both"
                }
            ).apply()
            render()
            if (checked) when (id) {
                R.id.viewChat -> Fx.fadeUp(chatFrame)
                R.id.viewFeed -> Fx.fadeUp(feedScroll)
                R.id.viewPos -> Fx.fadeUp(posPanel)
                else -> Fx.fadeUp(controlsScroll)
            }
            // la pagina scorre fino alla scheda aperta
            if (checked) pageScroll?.post { pageScroll.smoothScrollTo(0, (viewGroup.top - dp(8)).coerceAtLeast(0)) }
        }
        (pageScroll?.getChildAt(0))?.setOnClickListener { viewGroup.clearChecked() }
        // la chat scorre da sola dentro la pagina
        chatScroll.setOnTouchListener { v, _ -> v.parent?.requestDisallowInterceptTouchEvent(true); false }
        // anteprima del PC sopra il quadro del programma
        programBox.addView(previewImage, 0, android.widget.FrameLayout.LayoutParams(
            android.widget.FrameLayout.LayoutParams.MATCH_PARENT, android.widget.FrameLayout.LayoutParams.MATCH_PARENT))
        programBox.addView(noPreview, 1, android.widget.FrameLayout.LayoutParams(-1, -1))
        programBox.addView(posOverlay, android.widget.FrameLayout.LayoutParams(
            android.widget.FrameLayout.LayoutParams.MATCH_PARENT, android.widget.FrameLayout.LayoutParams.MATCH_PARENT))
        posOverlay.onPick = { id -> posSelected = id; posOverlay.selected = id; renderPosChips() }
        posOverlay.onDrag = { dx, dy -> posPendX += dx; posPendY += dy; flushMove(false) }
        (controlsScroll.parent as? LinearLayout)?.let { it.addView(posPanel, it.indexOfChild(controlsScroll) + 1) }
        buildPosPanel()
        buildLayoutExtras()
        streamButton.setOnClickListener {
            val on = !(state?.optBoolean("streaming") ?: false)
            confirm(if (on) L.t("Avviare la diretta su OBS?") else L.t("Fermare la diretta?"), if (on) L.t("Avvia") else L.t("Ferma")) {
                send(JSONObject().put("cmd", "stream").put("on", on))
            }
        }
        recordButton.setOnClickListener {
            val on = !(state?.optBoolean("recording") ?: false)
            confirm(if (on) L.t("Avviare la registrazione su OBS?") else L.t("Fermare la registrazione?"), if (on) L.t("Registra") else L.t("Ferma")) {
                send(JSONObject().put("cmd", "record").put("on", on))
            }
        }
        render()
    }

    private fun buildLayoutExtras() {
        val page = liveRow.parent as LinearLayout
        // barra titolo e categoria sopra l'anteprima
        val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        titleMain.typeface = interSemi
        titleGame.typeface = inter
        col.addView(titleMain)
        col.addView(titleGame, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })
        titleBar.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        titleBar.addView(android.widget.ImageView(activity).apply {
            setImageResource(R.drawable.ic_rg_pencil)
            imageTintList = android.content.res.ColorStateList.valueOf(0xFFFFC83D.toInt())
        }, LinearLayout.LayoutParams(dp(14), dp(14)).apply { marginStart = dp(10) })
        titleBar.setOnClickListener {
            // la finestra esce dal centro della barra
            val l = IntArray(2); titleBar.getLocationOnScreen(l)
            Fx.touchX = l[0] + titleBar.width / 2f
            Fx.touchY = l[1] + titleBar.height / 2f
            Fx.touchAt = android.os.SystemClock.uptimeMillis()
            openChannel()
        }
        Fx.press(titleBar, 0.97f)
        (programBox.parent as? ViewGroup)?.let { pp -> // col telefono girato l'anteprima sta nella colonna di sinistra
            pp.addView(titleBar, pp.indexOfChild(programBox), LinearLayout.LayoutParams(-1, dp(44)).apply { bottomMargin = dp(8) })
        }

        // quadratino della Pausa nella riga della diretta
        (liveRow as LinearLayout).addView(pauseSquare, LinearLayout.LayoutParams(dp(52), dp(52)).apply { marginStart = dp(8) })
        pauseSquare.setOnClickListener {
            send(JSONObject().put("cmd", "emergency").put("on", state?.optBoolean("emergency") != true))
        }
        Fx.press(pauseSquare, 0.88f)
        Fx.press(streamButton)
        Fx.press(recordButton)

        // chat con il tasto «Scrivi» sopra
        val idx = page.indexOfChild(chatScroll)
        val lp = chatScroll.layoutParams
        page.removeView(chatScroll)
        chatFrame.addView(chatScroll, android.widget.FrameLayout.LayoutParams(-1, -1))
        chatFrame.addView(composer, android.widget.FrameLayout.LayoutParams(composer.closedWidth, dp(46), Gravity.BOTTOM or Gravity.END).apply { setMargins(dp(10), dp(10), dp(10), dp(10)) })
        chatFrame.background = roundBg(0xFF1F2129.toInt(), 22, 0x14FFFFFF)
        chatFrame.clipToOutline = true
        page.addView(chatFrame, idx, lp)

        // in fondo: Interfono e «Altre funzioni»
        page.addView(icLabel)
        page.addView(moreLabel)
        page.addView(moreCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) })
    }

    // Le voci di «Altre funzioni», nell'ordine della bozza
    private fun ensureMore() {
        if (moreBuilt) return
        moreBuilt = true
        val pre = moreRow(R.drawable.ic_rg_check, L.t("Controlla se sono pronto per la live"), L.t("Microfoni, scene, connessione e disco")) {
            toast(L.t("Controllo in corso sul PC…"))
            send(JSONObject().put("cmd", "precheck"))
        }
        val tim = moreRow(R.drawable.ic_rg_timer, L.t("Timer maratona"), L.t("Avvia, aggiungi o togli tempo")) { openTimer() }
        val ext = moreRow(R.drawable.ic_rg_star, L.t("Funzioni speciali e stato del PC"), L.t("Pausa d'emergenza, webcam di riserva, statistiche")) { openExtras() }
        val ass = moreRow(R.drawable.ic_rg_help, L.t("Assistente"), L.t("Problemi di OBS")) { openAssistant() }
        val arr = moreRow(R.drawable.ic_rg_grid, L.t("Sistema i tasti della regia"), L.t("Ordine, colori e grandezza delle scene")) { openArrange() }
        for (r in listOf(pre, tim, ext, ass, arr)) {
            moreCard.addView(r, LinearLayout.LayoutParams(-1, -2))
            Fx.press(r, 0.97f)
        }
        moreRows["precheck"] = pre; moreRows["timer"] = tim; moreRows["extras"] = ext; moreRows["assistant"] = ass; moreRows["arrange"] = arr
    }

    // Titolo e categoria per la barra in alto: si chiedono al PC senza disturbare se non si può
    private fun askTitle(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - titleAskAt < 120_000) return
        if (!connected || !obsOnline || !can("stream") || Demo.on) return
        titleAskAt = now
        quietIds += nextId
        send(JSONObject().put("cmd", "channel_get"))
    }

    private fun showTitle(title: String, game: String) {
        titleMain.text = title.ifEmpty { L.t("Senza titolo") }
        titleGame.text = game.ifEmpty { L.t("Nessuna categoria") }
    }

    // --- ciclo di vita -------------------------------------------------------------------------

    fun onStart() {
        started = true
        update()
    }

    fun onStop() {
        started = false
        update()
    }

    fun setVisible(v: Boolean) {
        visible = v
        update()
    }

    fun accountChanged() {
        channels = emptyList()
        channel = null
        disconnect()
        chatStop()
        update()
    }

    // Collegati solo mentre la sezione è aperta e l'app è davanti (niente consumo inutile).
    private fun update() {
        val active = started && visible && Demo.usable
        main.removeCallbacks(ticker)
        if (!active) {
            disconnect()
            chatStop()
            render()
            return
        }
        main.post(ticker)
        if (Demo.on) {
            if (channel?.ownerId != "demo") {
                channels = listOf(RegiaChannel("demo", "prova", L.t("Canale di prova"), true))
                channel = channels[0]
            }
            connected = true
            obsOnline = true
            perms = Demo.perms()
            demoRefresh()
            return
        }
        if (channels.isEmpty()) loadChannels() else connect()
        render()
    }

    // --- canali --------------------------------------------------------------------------------

    private fun loadChannels(then: (() -> Unit)? = null) {
        if (loadingChannels) return
        loadingChannels = true
        statusText.text = L.t("Carico i canali…")
        Thread {
            val list = mutableListOf<RegiaChannel>()
            var error: String? = null
            try {
                val myLogin = Auth.ensureLogin()
                list += RegiaChannel(Auth.userId, myLogin, Auth.displayName.ifEmpty { myLogin }, true)
                val token = Auth.accessToken()
                if (token != null && myLogin.isNotEmpty()) {
                    val url = "${Config.SUPABASE_URL}/rest/v1/regia_access?select=owner_id,owner_login,owner_name" +
                        "&member_login=eq.${enc(myLogin)}"
                    val res = Http.request("GET", url, Http.supabaseHeaders(token))
                    if (res.ok) {
                        val arr = JSONArray(res.body)
                        for (i in 0 until arr.length()) {
                            val o = arr.getJSONObject(i)
                            val owner = o.optString("owner_id")
                            if (owner == Auth.userId) continue
                            val login = o.optString("owner_login")
                            list += RegiaChannel(owner, login, o.optString("owner_name").ifEmpty { login }, false)
                        }
                    } else if (res.status != 404) {
                        error = L.t("Elenco dei canali non disponibile (${res.status}).")
                    }
                }
            } catch (e: Exception) {
                error = L.t("Connessione non riuscita.")
            }
            main.post {
                loadingChannels = false
                channels = list
                val saved = prefs.getString("regiaOwner", "")
                channel = list.firstOrNull { it.ownerId == saved } ?: list.firstOrNull()
                if (error != null) toast(error)
                then?.invoke()
                update()
            }
        }.start()
    }

    // Tocco sul canale: scegli il canale da comandare, oppure esci per entrare con un altro account Twitch
    private fun pickChannel() {
        val logout = { activity.findViewById<View>(R.id.loginButton)?.performClick(); Unit }
        if (!Auth.loggedIn) {
            logout() // da disconnessi (anche nella prova) lo stesso tasto fa entrare con Twitch
            return
        }
        loadChannels {
            val names = channels.map { if (it.own) L.t("${it.name} (il mio canale)") else it.name }.toMutableList()
            names += L.t("Esci e accedi con un altro account")
            AlertDialog.Builder(activity)
                .setTitle(L.t("Account: ${Auth.displayName}"))
                .setItems(names.toTypedArray()) { _, which ->
                    if (which == channels.size) logout() else selectChannel(channels[which])
                }
                .pop()
        }
    }

    private fun selectChannel(c: RegiaChannel) {
        if (c.ownerId == channel?.ownerId) return
        channel = c
        prefs.edit().putString("regiaOwner", c.ownerId).apply()
        disconnect()
        chatStop()
        update()
    }

    // --- collegamento alla stanza -----------------------------------------------------------------

    private fun connect() {
        val c = channel ?: return
        if (socket != null || connecting) return
        if (!AppConfig.regia) {
            statusText.text = L.t("La regia è momentaneamente disattivata per manutenzione. Riprova più tardi.")
            return
        }
        connecting = true
        val gen = ++generation
        Thread {
            val token = Auth.accessToken()
            main.post {
                if (gen != generation) return@post
                connecting = false
                if (token == null) {
                    statusText.text = L.t("Accesso scaduto: rientra con Twitch.")
                    // Il rinnovo dell'accesso a volte arriva un attimo dopo: si riprova da soli
                    main.postDelayed({ if (gen == generation && started && visible) connect() }, 5_000)
                    return@post
                }
                val req = Request.Builder()
                    .url("${Config.REGIA_URL}?role=phone&owner=${enc(c.ownerId)}")
                    .header("Authorization", "Bearer $token")
                    .build()
                socket = client.newWebSocket(req, object : WebSocketListener() {
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        main.post { if (gen == generation) onRoomMessage(text) }
                    }

                    // anteprima di OBS: immagini binarie («PBTH» + JPEG)
                    override fun onMessage(webSocket: WebSocket, bytes: okio.ByteString) {
                        if (bytes.size < 8 || bytes.substring(0, 4).utf8() != "PBTH") return
                        val data = bytes.substring(4).toByteArray()
                        val bmp = android.graphics.BitmapFactory.decodeByteArray(data, 0, data.size) ?: return
                        main.post {
                            if (gen == generation) {
                                previewImage.setImageBitmap(bmp)
                                previewAt = System.currentTimeMillis()
                            }
                        }
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        val code = response?.code ?: 0
                        main.post { if (gen == generation) lost(code) }
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        main.post { if (gen == generation) lost(0) }
                    }
                })
            }
        }.start()
    }

    private fun demoRefresh() {
        state = Demo.state()
        stateAt = System.currentTimeMillis()
        previewImage.setImageBitmap(Demo.preview())
        previewAt = stateAt
        render()
    }

    private fun disconnect() {
        generation++
        socket?.close(1000, null)
        socket = null
        connecting = false
        connected = false
        obsOnline = false
        state = null
        structureKey = ""
    }

    private fun lost(httpCode: Int) {
        socket = null
        connected = false
        obsOnline = false
        if (httpCode == 403) {
            statusText.text = L.t("Non hai più il permesso di fare regia su questo canale.")
            channels = emptyList()
            render()
            return
        }
        render()
        val wait = backoff
        backoff = (backoff * 2).coerceAtMost(30_000)
        val gen = generation
        main.postDelayed({ if (gen == generation && started && visible) connect() }, wait)
    }

    private fun onRoomMessage(text: String) {
        val m = try {
            JSONObject(text)
        } catch (_: Exception) {
            return
        }
        when (m.optString("t")) {
            "hello" -> {
                main.post { icAnnounce() }
                connected = true
                backoff = 2_000
                perms = m.optJSONObject("perms") ?: JSONObject()
                obsOnline = m.optBoolean("obs")
                // Se lo stato di OBS non arriva, lo si richiede
                val g = generation
                main.postDelayed({
                    if (g == generation && connected && state == null) socket?.send("{\"t\":\"need_state\"}")
                }, 2_500)
            }
            "props" -> {
                showProps(m)
                return
            }
            "thumb" -> {
                val b64 = m.optString("jpg")
                if (b64.isNotEmpty()) try {
                    val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                    android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let {
                        previewImage.setImageBitmap(it)
                        previewAt = System.currentTimeMillis()
                    }
                } catch (_: Exception) {}
                return
            }
            "music_art" -> {
                musicPanel.setArt(m.optString("key"), m.optString("img"))
                return
            }
            "ic_devices" -> {
                icDevices = m.optJSONArray("list") ?: JSONArray()
                if (m.has("me")) icMe = m.optString("me")
                renderIntercom()
                return
            }
            "ic" -> {
                Intercom.play(activity, m)
                renderIntercom()
                main.removeCallbacks(icClear)
                main.postDelayed(icClear, 1_600)
                return
            }
            "layouts" -> {
                layouts = m.optJSONObject("data") ?: JSONObject()
                structureKey = ""
            }
            "obs" -> {
                obsOnline = m.optBoolean("online")
                if (!obsOnline) {
                    state = null
                    structureKey = ""
                }
            }
            "state" -> {
                obsOnline = true
                state = m
                stateAt = System.currentTimeMillis()
                m.optJSONObject("timer")?.let { WebLayer.timerJson = JSONObject(it.toString()).put("at", stateAt).toString() }
            }
            "result" -> {
                if (quietIds.remove(m.optInt("id", -1))) {
                    if (m.optBoolean("ok", true) && m.has("title")) fillChannel(m)
                    return
                }
                if (m.optBoolean("channelSaved")) savedTitle?.let { showTitle(it.first, it.second) }
                if (!m.optBoolean("ok", true)) {
                    // lo stesso errore una volta sola (spostando col dito arrivano tanti comandi)
                    val err = m.optString("error")
                    val now = System.currentTimeMillis()
                    if (err != lastErr || now - lastErrAt > 4000) toast(L.t("Comando non riuscito: $err"))
                    lastErr = err; lastErrAt = now
                }
                else if (m.has("precheck")) showPrecheck(m.optJSONArray("precheck") ?: JSONArray())
                else if (m.has("assistant")) assistantSay(m.optString("assistant"))
                else if (m.optBoolean("assistantDone")) assistantSend?.isEnabled = true
                else if (m.has("title")) fillChannel(m)
                else if (m.optBoolean("chatSent")) toast(L.t("Messaggio inviato in chat"))
                else if (m.optBoolean("channelSaved")) toast(L.t("Titolo e categoria aggiornati"))
                return
            }
            else -> return
        }
        render()
    }

    private fun send(cmd: JSONObject) {
        if (Demo.on) {
            Demo.handle(cmd)?.let { msg -> if (msg != lastErr || System.currentTimeMillis() - lastErrAt > 4000) toast(msg); lastErr = msg; lastErrAt = System.currentTimeMillis() }
            demoRefresh()
            return
        }
        val s = socket
        if (s == null || !connected) {
            toast(L.t("La regia non è collegata."))
            return
        }
        if (!obsOnline) {
            toast(L.t("OBS non è collegato."))
            return
        }
        cmd.put("t", "cmd").put("id", nextId++)
        s.send(cmd.toString())
    }

    private fun can(p: String) = perms.optBoolean(p, false)

    // --- titolo, categoria e messaggi in chat (li cambia OBS col suo collegamento a Twitch) ----
    private var channelTitle: EditText? = null
    private var channelGame: EditText? = null

    private fun ensureChannelButton() {}

    private fun field(hint: String, lines: Int = 1): EditText = EditText(activity).apply {
        this.hint = hint
        if (lines > 1) { minLines = lines; isSingleLine = false } else isSingleLine = true
    }

    private fun label(t: String) = TextView(activity).apply {
        text = t
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, 24, 0, 4)
    }

    // Finestra «Titolo e categoria» come la bozza: esce a molla dal centro della barra (PopWindows)
    private fun openChannel() {
        val grotesk = androidx.core.content.res.ResourcesCompat.getFont(activity, R.font.space_grotesk_semibold)
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg(0xFF121219.toInt(), 26, 0x1AFFFFFF)
            setPadding(dp(18), dp(20), dp(18), dp(18))
            elevation = dp(24).toFloat()
        }
        val head = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val ib = android.widget.FrameLayout(activity).apply { background = roundBg(0x24FFC83D, 10) }
        ib.addView(android.widget.ImageView(activity).apply {
            setImageResource(R.drawable.ic_rg_pencil)
            imageTintList = android.content.res.ColorStateList.valueOf(0xFFFFC83D.toInt())
        }, android.widget.FrameLayout.LayoutParams(dp(17), dp(17), Gravity.CENTER))
        head.addView(ib, LinearLayout.LayoutParams(dp(34), dp(34)))
        head.addView(TextView(activity).apply { text = L.t("Titolo e categoria"); textSize = 20f; setTextColor(0xFFF4F4F7.toInt()); typeface = grotesk },
            LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(10) })
        card.addView(head)
        fun small(t: String, top: Int) = card.addView(TextView(activity).apply { text = t; textSize = 12f; setTextColor(0xFF9C9CAC.toInt()); typeface = inter },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) })
        fun box(f: EditText) {
            f.background = roundBg(0x0AFFFFFF, 14, 0x1AFFFFFF)
            f.setPadding(dp(12), dp(10), dp(12), dp(10))
            f.textSize = 14f
            f.setTextColor(0xFFF4F4F7.toInt())
            f.setHintTextColor(0xFF6E6E80.toInt())
            f.typeface = inter
            // bordo giallo mentre scrivi, come nella bozza
            f.setOnFocusChangeListener { v, has ->
                v.background = if (has) android.graphics.drawable.GradientDrawable().apply {
                    setColor(0x0AFFFFFF); cornerRadius = dp(14).toFloat(); setStroke(dp(1) + dp(1) / 2, 0xFFFFC83D.toInt())
                } else roundBg(0x0AFFFFFF, 14, 0x1AFFFFFF)
            }
        }
        small(L.t("Titolo della live"), 16)
        val title = field(L.t("Titolo della live"), 2).apply { box(this); minHeight = dp(64); gravity = Gravity.TOP or Gravity.START }
        card.addView(title, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        small(L.t("Categoria"), 12)
        val gameRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundBg(0x0AFFFFFF, 14, 0x1AFFFFFF)
            setPadding(dp(12), 0, dp(4), 0)
        }
        gameRow.addView(View(activity).apply {
            background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFF9146FF.toInt(), 0xFF3A2A6B.toInt())).apply { cornerRadius = dp(4).toFloat() }
        }, LinearLayout.LayoutParams(dp(22), dp(30)))
        val game = field(L.t("Categoria (es. Minecraft)")).apply {
            background = null; textSize = 14f; setTextColor(0xFFF4F4F7.toInt()); setHintTextColor(0xFF6E6E80.toInt()); typeface = inter
            setPadding(dp(10), 0, dp(8), 0)
        }
        gameRow.addView(game, LinearLayout.LayoutParams(0, -1, 1f))
        game.setOnFocusChangeListener { _, has ->
            gameRow.background = if (has) android.graphics.drawable.GradientDrawable().apply {
                setColor(0x0AFFFFFF); cornerRadius = dp(14).toFloat(); setStroke(dp(1) + dp(1) / 2, 0xFFFFC83D.toInt())
            } else roundBg(0x0AFFFFFF, 14, 0x1AFFFFFF)
        }
        card.addView(gameRow, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(6) })
        val keys = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        val cancel = MaterialButton(activity).apply {
            text = L.t("Annulla"); isAllCaps = false; textSize = 14f; insetTop = 0; insetBottom = 0; cornerRadius = dp(18)
            setTextColor(0xFFF4F4F7.toInt()); typeface = interSemi
            backgroundTintList = android.content.res.ColorStateList.valueOf(0x0DFFFFFF)
            strokeColor = android.content.res.ColorStateList.valueOf(0x1AFFFFFF); strokeWidth = dp(1)
        }
        val save = MaterialButton(activity).apply {
            text = L.t("Salva"); isAllCaps = false; textSize = 14f; insetTop = 0; insetBottom = 0; cornerRadius = dp(18)
            setTextColor(0xFF14110A.toInt()); setTypeface(interSemi, Typeface.BOLD)
            backgroundTintList = android.content.res.ColorStateList.valueOf(0xFFFFC83D.toInt())
        }
        keys.addView(cancel, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(8) })
        keys.addView(save, LinearLayout.LayoutParams(0, dp(48), 1.4f))
        Fx.press(cancel); Fx.press(save)
        card.addView(keys, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18) })
        // margine trasparente intorno: il rimbalzo della molla non viene tagliato
        val frame = android.widget.FrameLayout(activity).apply { setPadding(dp(18), dp(18), dp(18), dp(18)); clipChildren = false }
        frame.addView(card, android.widget.FrameLayout.LayoutParams(-1, -2))
        channelTitle = title
        channelGame = game
        val dlg = AlertDialog.Builder(activity).setView(frame).create()
        dlg.setOnDismissListener { channelTitle = null; channelGame = null }
        cancel.setOnClickListener { dlg.dismiss() }
        save.setOnClickListener {
            savedTitle = title.text.toString().trim() to game.text.toString().trim()
            send(JSONObject().put("cmd", "channel_set").put("title", title.text.toString().trim())
                .put("game", game.text.toString().trim()))
            dlg.dismiss()
        }
        dlg.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        dlg.pop()
        dlg.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        // si vede subito quello che c'è adesso (poi arriva quello fresco dal PC)
        if (titleMain.text.isNotEmpty() && titleMain.text != L.t("Senza titolo")) title.setText(titleMain.text)
        if (titleGame.text.isNotEmpty() && titleGame.text != L.t("Nessuna categoria")) game.setText(titleGame.text)
        send(JSONObject().put("cmd", "channel_get"))
    }

    // --- timer maratona (lo stesso del plugin) -----------------------------------------------
    private var timerButton: View? = null
    private var timerText: TextView? = null
    private var timerPause: MaterialButton? = null

    private fun ensureTimerButton() = ensureMore()

    private fun fmtTimer(sec: Double): String {
        val neg = sec < 0
        var t = kotlin.math.floor(kotlin.math.abs(sec)).toLong()
        val d = t / 86400; t %= 86400
        val body = String.format("%02d:%02d:%02d", t / 3600, (t % 3600) / 60, t % 60)
        return (if (neg) "−" else "") + (if (d > 0) "${d}g " else "") + body
    }

    // «+10m», «-1h30m», «+45s», «1,5s», «90» → secondi
    private fun parseDur(raw: String): Double? {
        var s = raw.trim().lowercase().replace(',', '.').replace(" ", "")
        if (s.isEmpty()) return null
        var sign = 1.0
        if (s.startsWith("+")) s = s.drop(1) else if (s.startsWith("-")) { sign = -1.0; s = s.drop(1) }
        val re = Regex("(\\d+(?:\\.\\d+)?)(g|d|h|m|s)?")
        var total = 0.0
        var used = 0
        for (m in re.findAll(s)) {
            val v = m.groupValues[1].toDouble()
            total += when (m.groupValues[2]) { "g", "d" -> v * 86400; "h" -> v * 3600; "m" -> v * 60; else -> v }
            used += m.value.length
        }
        return if (used == s.length && used > 0) sign * total else null
    }

    private fun timerCmd(action: String, seconds: Double = 0.0) =
        send(JSONObject().put("cmd", "timer").put("action", action).put("seconds", seconds))

    private fun openTimer() {
        val box = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 16, 48, 0) }
        val big = TextView(activity).apply {
            textSize = 34f; gravity = Gravity.CENTER; setTypeface(typeface, Typeface.BOLD); setPadding(0, 8, 0, 16)
        }
        box.addView(big)
        val pauseB = MaterialButton(activity)
        pauseB.setOnClickListener {
            val t = state?.optJSONObject("timer")
            timerCmd(if (t?.optBoolean("paused") == true) "resume" else "pause")
        }
        box.addView(pauseB)
        val quick = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        for (m in listOf(-10, -1, 1, 10)) {
            val b = MaterialButton(activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
            b.text = (if (m > 0) "+" else "−") + kotlin.math.abs(m) + "m"
            b.setOnClickListener { timerCmd("add", m * 60.0) }
            quick.addView(b, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = 6 })
        }
        box.addView(quick)
        val custom = field("es. +45s, -1h30m, +2,5m")
        box.addView(label(L.t("Aggiungi o togli"))); box.addView(custom)
        val addB = MaterialButton(activity).apply { text = L.t("Applica") }
        addB.setOnClickListener {
            val v = parseDur(custom.text.toString())
            if (v == null) toast(L.t("Scrivi per esempio +45s, -10m o +1h30m")) else { timerCmd("add", v); custom.setText("") }
        }
        box.addView(addB)
        val startF = field(L.t("Durata iniziale, es. 24h"))
        box.addView(label(L.t("Avvia da capo"))); box.addView(startF)
        val startB = MaterialButton(activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply { text = L.t("Avvia da capo") }
        startB.setOnClickListener {
            val v = parseDur(startF.text.toString())
            if (v == null || v <= 0) { toast(L.t("Scrivi la durata, es. 24h")); return@setOnClickListener }
            confirm(L.t("Ripartire il timer da ${fmtTimer(v)}?"), L.t("Avvia")) { timerCmd("start", v) }
        }
        box.addView(startB)
        timerText = big
        timerPause = pauseB
        val dlg = AlertDialog.Builder(activity)
            .setTitle(L.t("Timer maratona"))
            .setView(ScrollView(activity).apply { addView(box) })
            .setNegativeButton(L.t("Chiudi"), null)
            .create()
        dlg.setOnDismissListener { timerText = null; timerPause = null }
        dlg.pop()
        renderTimer()
    }

    private val timerTick = object : Runnable {
        override fun run() {
            renderTimer()
            if (timerText != null) main.postDelayed(this, 500)
        }
    }

    private fun renderTimer() {
        val big = timerText ?: return
        val t = state?.optJSONObject("timer")
        if (t == null || !t.optBoolean("active")) {
            big.text = L.t("Fermo")
            timerPause?.isEnabled = false
            timerPause?.text = L.t("Pausa")
        } else {
            // il tempo scorre anche tra un aggiornamento e l'altro
            var rem = t.optDouble("remaining")
            if (!t.optBoolean("paused")) rem -= (System.currentTimeMillis() - stateAt) / 1000.0
            big.text = fmtTimer(rem)
            big.setTextColor(if (rem < 0) Color.parseColor("#FF4D5E") else ContextCompat.getColor(activity, R.color.pb_text))
            timerPause?.isEnabled = true
            timerPause?.text = if (t.optBoolean("paused")) L.t("Riprendi") else L.t("Pausa")
        }
        main.removeCallbacks(timerTick)
        if (timerText != null) main.postDelayed(timerTick, 500)
    }

    // --- assistente (Claude sul PC): stessa chat del plugin --------------------------------------
    private var assistantButton: View? = null
    private var assistantLog: TextView? = null
    private var assistantScroll: ScrollView? = null
    private var assistantSend: MaterialButton? = null
    private val assistantLines = android.text.SpannableStringBuilder()

    // «Tu» in giallo, «Assistente» in arancione (come sul PC)
    private fun assistantAppend(who: String, text: String) {
        val start = assistantLines.length
        assistantLines.append(who).append(": ")
        val col = if (who == "Tu") Color.parseColor("#FFC83D") else Color.parseColor("#D97757")
        assistantLines.setSpan(android.text.style.ForegroundColorSpan(col), start, start + who.length + 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        assistantLines.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), start, start + who.length + 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        assistantLines.append(text).append("\n\n")
    }

    // --- Posizioni ---------------------------------------------------------------------------------
    private fun posItems(): List<JSONObject> {
        val arr = state?.optJSONArray("items") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.filter { it.optBoolean("visible") && it.has("box") }
    }

    private fun renderPos() {
        val st = state ?: return
        st.optJSONArray("canvas")?.let { posOverlay.canvasW = it.optDouble(0, 1920.0).toFloat(); posOverlay.canvasH = it.optDouble(1, 1080.0).toFloat() }
        val items = posItems()
        posOverlay.boxes = items.map {
            val b = it.getJSONArray("box")
            val x = b.optDouble(0).toFloat(); val y = b.optDouble(1).toFloat()
            PosOverlay.Box(it.optLong("id"), it.optString("name"), android.graphics.RectF(x, y, x + b.optDouble(2).toFloat(), y + b.optDouble(3).toFloat()))
        }
        if (items.none { it.optLong("id") == posSelected }) posSelected = items.firstOrNull()?.optLong("id") ?: -1L
        posOverlay.selected = posSelected
        posOverlay.settle()
        val key = st.optString("current") + items.joinToString { it.optLong("id").toString() + it.optString("name") + it.optBoolean("locked") }
        if (key != posKey) { posKey = key; renderPosChips() }
    }

    private fun renderPosChips() {
        posChips.removeAllViews()
        for (item in posItems()) {
            val id = item.optLong("id")
            val b = MaterialButton(activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
            b.text = item.optString("name") + if (item.optBoolean("locked")) " 🔒" else ""
            b.isAllCaps = false
            b.textSize = 12f
            if (id == posSelected) {
                b.backgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#FFC83D"))
                b.setTextColor(Color.BLACK)
            }
            b.setOnClickListener {
                posSelected = id; posOverlay.selected = id; renderPosChips()
                if (item.optBoolean("locked")) toast(L.t("Ha il lucchetto: tienila premuta per sbloccarla."))
            }
            // tenendo premuto si toglie (o si rimette) il lucchetto di OBS
            b.setOnLongClickListener {
                val locked = item.optBoolean("locked")
                posSelected = id; posOverlay.selected = id
                send(JSONObject().put("cmd", "lock").put("scene", state?.optString("current").orEmpty())
                    .put("id", id).put("name", item.optString("name")).put("locked", !locked))
                toast(if (locked) L.t("Sbloccata: ora puoi spostarla.") else L.t("Bloccata col lucchetto."))
                true
            }
            posChips.addView(b, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6) })
        }
    }

    private fun posCmd(cmd: String): JSONObject? {
        val item = posItems().firstOrNull { x -> x.optLong("id") == posSelected } ?: run { toast(L.t("Scegli prima una fonte.")); return null }
        return JSONObject().put("cmd", cmd).put("scene", state?.optString("current").orEmpty())
            .put("id", posSelected).put("name", item.optString("name"))
    }

    // lo spostamento col dito parte a pacchetti (circa 14 al secondo), non a ogni millimetro
    private fun flushMove(force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - posFlushAt < 70) {
            main.removeCallbacks(flushLater)
            main.postDelayed(flushLater, 75)
            return
        }
        if (posPendX == 0f && posPendY == 0f) return
        posFlushAt = now
        val c = posCmd("move") ?: return
        send(c.put("dx", Math.round(posPendX)).put("dy", Math.round(posPendY)))
        posPendX -= Math.round(posPendX); posPendY -= Math.round(posPendY)
    }
    private val flushLater = Runnable { flushMove(true) }

    private fun buildPosPanel() {
        val box = posPanel
        box.setPadding(dp(4), dp(4), dp(4), dp(8))
        box.addView(label(L.t("Scegli la fonte (o toccala sull'anteprima) e spostala col dito o con le frecce. Con il lucchetto 🔒: tienila premuta per sbloccarla.")))
        box.addView(android.widget.HorizontalScrollView(activity).apply { isHorizontalScrollBarEnabled = false; addView(posChips) })
        // passo delle frecce
        val steps = com.google.android.material.button.MaterialButtonToggleGroup(activity).apply { isSingleSelection = true; isSelectionRequired = true }
        for ((t, v) in listOf(L.t("Piano (1 px)") to 1, "Medio (10 px)" to 10, "Veloce (50 px)" to 50)) {
            val b = MaterialButton(activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
            b.id = View.generateViewId(); b.text = t; b.isAllCaps = false; b.textSize = 12f; b.tag = v
            steps.addView(b, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            if (v == posStep) steps.check(b.id)
        }
        steps.addOnButtonCheckedListener { g, id, on -> if (on) posStep = (g.findViewById<View>(id).tag as Int) }
        box.addView(steps, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        // frecce: tenendole premute la fonte continua a muoversi
        fun arrow(t: String, dx: Int, dy: Int) = MaterialButton(activity).apply {
            text = t; textSize = 20f; minWidth = 0; minimumWidth = 0; insetTop = 0; insetBottom = 0; setPadding(0, 0, 0, 0)
            val rep = object : Runnable {
                override fun run() {
                    posPendX += dx * posStep; posPendY += dy * posStep
                    flushMove(true)
                    main.postDelayed(this, 110)
                }
            }
            setOnTouchListener { v, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { v.isPressed = true; main.post(rep) }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { v.isPressed = false; main.removeCallbacks(rep) }
                }
                true
            }
        }
        // croce di frecce: tre righe da tre caselle della stessa misura
        val pad = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        fun padRow(vararg v: View?) = LinearLayout(activity).apply {
            gravity = Gravity.CENTER
            for (x in v) addView(x ?: View(activity), LinearLayout.LayoutParams(dp(76), dp(54)).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
        }
        pad.addView(padRow(null, arrow("↑", 0, -1), null))
        pad.addView(padRow(arrow("←", -1, 0), null, arrow("→", 1, 0)))
        pad.addView(padRow(null, arrow("↓", 0, 1), null))
        box.addView(pad, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        fun btn(t: String, make: () -> JSONObject?) = MaterialButton(activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = t; isAllCaps = false; textSize = 12f
            setOnClickListener { make()?.let { send(it) } }
        }
        fun rowOf(vararg v: View) = LinearLayout(activity).apply { for (x in v) addView(x, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4) }) }
        box.addView(rowOf(btn(L.t("Più grande")) { posCmd("scale")?.put("factor", 1.05) }, btn(L.t("Più piccola")) { posCmd("scale")?.put("factor", 1 / 1.05) }))
        box.addView(rowOf(btn(L.t("Al centro")) { posCmd("center") }, btn("Centro ↔") { posCmd("center")?.put("axis", "x") }, btn("Centro ↕") { posCmd("center")?.put("axis", "y") }))
    }

    // --- funzioni speciali: pausa d'emergenza, webcam di riserva, chiudere la diretta, stato del PC
    private var extrasButton: View? = null
    private var extrasText: TextView? = null
    private var extrasPause: MaterialSwitch? = null
    private var extrasCam: MaterialSwitch? = null

    // «Controlla se sono pronto per andare in live»: i controlli li fa il plugin sul PC (gratis)

    private fun ensurePrecheckButton() = ensureMore()

    // --- Interfono: tieni premuto per parlare allo streamer (o agli altri registi) ---------------------

    private fun icAnnounce() {
        val want = icListen?.isChecked == true
        val hp = Intercom.headphones(activity)
        socket?.send(JSONObject().put("t", "ic_ready").put("canHear", want && hp)
            .put("why", if (!want) "ascolto spento" else if (!hp) L.t("senza cuffie") else "").toString())
    }

    private fun ensureIntercom() {
        if (icBox != null) return
        val parent = liveRow.parent as? LinearLayout ?: return
        val box = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(6), 0, dp(6)) }
        val tgt = MaterialButton(activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
        tgt.isAllCaps = false
        tgt.setOnClickListener { chooseIcTarget() }
        val ptt = keyButton(L.t("Tieni premuto per parlare"), R.drawable.ic_mic)
        @Suppress("ClickableViewAccessibility")
        ptt.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    if (!Intercom.canRecord(activity)) {
                        activity.requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 77)
                    } else if (Intercom.startTalking(activity, { t -> socket?.send(t) }, { icTarget })) {
                        v.isPressed = true
                        renderIntercom()
                    }
                    true
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    Intercom.stopTalking()
                    v.isPressed = false
                    main.postDelayed({ renderIntercom() }, 150)
                    true
                }
                else -> true
            }
        }
        val listen = com.google.android.material.materialswitch.MaterialSwitch(activity).apply {
            text = L.t("Ascolta l'interfono qui (solo in cuffia)")
            setOnCheckedChangeListener { _, _ -> icAnnounce() }
        }
        // uscita del PC dove lo streamer sente la voce (si sceglie anche da qui, non solo da OBS)
        val out = MaterialButton(activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
        out.isAllCaps = false
        out.setOnClickListener { chooseIcOutput() }
        box.addView(tgt, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        box.addView(out, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        box.addView(ptt, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(60)))
        box.addView(listen)
        box.background = roundBg(0x0AFFFFFF, 22, 0x14FFFFFF)
        box.setPadding(dp(12), dp(12), dp(12), dp(12))
        for (b in listOf(tgt, out)) {
            b.insetTop = 0; b.insetBottom = 0
            b.cornerRadius = dp(14)
            b.gravity = Gravity.CENTER_VERTICAL or Gravity.START
            b.setTextColor(0xFFF4F4F7.toInt())
            b.textSize = 13f
            b.backgroundTintList = android.content.res.ColorStateList.valueOf(0x0AFFFFFF)
            b.strokeColor = android.content.res.ColorStateList.valueOf(0x1AFFFFFF)
            b.layoutParams = LinearLayout.LayoutParams(-1, dp(42)).apply { bottomMargin = dp(8) }
            Fx.press(b, 0.97f)
        }
        ptt.layoutParams = LinearLayout.LayoutParams(-1, dp(64)).apply { topMargin = dp(2) }
        ptt.cornerRadius = dp(20)
        ptt.textSize = 16f
        listen.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
        parent.addView(box, parent.indexOfChild(icLabel) + 1,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        icBox = box; icTargetButton = tgt; icPtt = ptt; icListen = listen; icOutButton = out
        renderIntercom()
    }

    private fun icOthers() = (0 until icDevices.length()).mapNotNull { icDevices.optJSONObject(it) }.filter { it.optString("id") != icMe && it.optString("kind") != "pronto" }

    private fun chooseIcTarget() {
        val others = icOthers()
        val ids = listOf("all") + others.map { it.optString("id") }
        val labels = listOf(L.t("Tutti quelli che ascoltano (${others.count { it.optBoolean("canHear") }})")) + others.map {
            it.optString("label") + if (it.optBoolean("canHear")) "" else " · " + it.optString("why").ifEmpty { L.t("non ascolta") }
        }
        AlertDialog.Builder(activity)
            .setTitle(L.t("A chi parli?"))
            .setItems(labels.toTypedArray()) { _, i ->
                val o = if (i == 0) null else others[i - 1]
                if (o != null && !o.optBoolean("canHear")) toast(L.t("${o.optString("label")} ora non può ascoltare: ${o.optString("why").ifEmpty { "non ascolta" }}."))
                else { icTarget = ids[i]; renderIntercom() }
            }
            .pop()
    }

    private fun chooseIcOutput() {
        val ic = state?.optJSONObject("intercom")
        val outs = ic?.optJSONArray("outputs")
        if (ic == null || outs == null) {
            toast(L.t("Aggiorna il plugin sul PC per scegliere l'uscita da qui."))
            return
        }
        val list = (0 until outs.length()).mapNotNull { outs.optJSONObject(it) }
        val labels = listOf(L.t("Nessuna (interfono spento)")) + list.map {
            it.optString("name") + if (it.optBoolean("live")) L.t(" · va in diretta, non si può") else ""
        }
        AlertDialog.Builder(activity)
            .setTitle(L.t("Dove lo streamer sente la voce"))
            .setItems(labels.toTypedArray()) { _, i ->
                val o = if (i == 0) null else list[i - 1]
                if (o != null && o.optBoolean("live")) toast(L.t("Quell'uscita è catturata da OBS: la voce andrebbe in diretta."))
                else send(JSONObject().put("cmd", "ic_output").put("id", o?.optString("id") ?: ""))
            }
            .pop()
    }

    private fun renderIntercom() {
        val box = icBox ?: return
        val st = state
        box.visibility = if (connected && (can("intercom") || channel?.ownerId == Auth.userId)) View.VISIBLE else View.GONE
        val others = icOthers()
        if (icTarget != "all" && others.none { it.optString("id") == icTarget }) icTarget = "all"
        val name = if (icTarget == "all") L.t("Tutti quelli che ascoltano (${others.count { it.optBoolean("canHear") }})")
        else others.first { it.optString("id") == icTarget }.optString("label")
        icTargetButton?.text = dimLabel(L.t("Parli a"), name)
        val ic = st?.optJSONObject("intercom")
        icOutButton?.visibility = if (ic?.optJSONArray("outputs") != null) View.VISIBLE else View.GONE
        if (ic != null) {
            val chosen = ic.optString("chosen")
            val outs = ic.optJSONArray("outputs")
            val outName = (0 until (outs?.length() ?: 0)).mapNotNull { outs?.optJSONObject(it) }
                .firstOrNull { it.optString("id") == chosen }?.optString("name")
            icOutButton?.text = dimLabel(L.t("Lo streamer sente da"), (outName ?: L.t("nessuna")) + if (!ic.optBoolean("canHear")) L.t(" (spento)") else "")
        }
        val talking = Intercom.isTalking
        val hearing = System.currentTimeMillis() - Intercom.lastAt < 1_500
        icPtt?.text = when {
            talking -> "● Stai parlando…"
            hearing -> "🎧 ${Intercom.lastFrom} parla"
            else -> L.t("Tieni premuto per parlare")
        }
        icPtt?.let {
            // giallo come la bozza; rosso e pulsante mentre parli
            val c = if (talking) 0xFFFF3B5C.toInt() else 0xFFFFC83D.toInt()
            it.backgroundTintList = android.content.res.ColorStateList.valueOf(c)
            it.strokeColor = android.content.res.ColorStateList.valueOf(c)
            val tc = if (talking) Color.WHITE else 0xFF14110A.toInt()
            it.setTextColor(tc)
            it.iconTint = android.content.res.ColorStateList.valueOf(tc)
            if (talking) Fx.pulse(it) else Fx.stopPulse(it)
        }
        icLabel.visibility = box.visibility
        if (st == null) return
    }

    private fun dimLabel(label: String, value: String): CharSequence = android.text.SpannableStringBuilder().apply {
        append(label)
        setSpan(android.text.style.ForegroundColorSpan(0xFF9C9CAC.toInt()), 0, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        append("  ").append(value)
    }

    private fun showPrecheck(items: JSONArray) {
        lastPrecheck = items
        val box = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        var red = 0
        var yellow = 0
        for (i in 0 until items.length()) {
            val o = items.optJSONObject(i) ?: continue
            val st = o.optString("status")
            if (st == "red") red++
            if (st == "yellow") yellow++
            val color = when (st) { "green" -> 0xFF3CDC8C; "yellow" -> 0xFFFFC83D; "red" -> 0xFFFF4D6A; else -> 0xFF6B6F7E }.toInt()
            val t = TextView(activity)
            val text = android.text.SpannableStringBuilder()
            text.append("● ", android.text.style.ForegroundColorSpan(color), 0)
            text.append(o.optString("label"), android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0)
            text.append("\n" + o.optString("detail"))
            t.text = text
            t.setPadding(0, dp(6), 0, dp(6))
            box.addView(t)
        }
        val title = when {
            red > 0 -> L.t("$red problemi da sistemare prima di partire")
            yellow > 0 -> L.t("Puoi partire, ma guarda gli avvisi")
            else -> L.t("Tutto pronto: puoi andare in live")
        }
        val b = AlertDialog.Builder(activity)
            .setTitle(title)
            .setView(ScrollView(activity).apply { addView(box) })
            .setPositiveButton(L.t("Chiudi"), null)
            .setNeutralButton(L.t("Ricontrolla")) { _, _ -> send(JSONObject().put("cmd", "precheck")) }
        if (red + yellow > 0 && can("stream")) b.setNegativeButton(L.t("Chiedi a Claude")) { _, _ ->
            val lines = (0 until items.length()).mapNotNull { items.optJSONObject(it) }.joinToString("\n") {
                val w = when (it.optString("status")) { "green" -> "OK"; "yellow" -> "AVVISO"; "red" -> "PROBLEMA"; else -> L.t("NON VERIFICATO") }
                "[$w] ${it.optString("label")}: ${it.optString("detail")}"
            }
            send(JSONObject().put("cmd", "assistant_ask").put("text",
                L.t("Ho fatto il controllo prima della live. Spiegami in modo semplice cosa non va e come lo sistemo, partendo dai problemi rossi:\n\n$lines")))
            toast(L.t("Domanda mandata all'assistente sul PC: la risposta arriva nella scheda Assistente."))
        }
        b.pop()
    }

    private fun ensureExtrasButton() = ensureMore()

    private fun pcStatusText(): String {
        val st = state ?: return L.t("OBS non è collegato.")
        val pc = st.optJSONObject("pc") ?: return L.t("Stato del PC non disponibile (aggiorna il plugin sul PC).")
        val lines = mutableListOf<String>()
        fun pct(a: Int, b: Int) = if (b > 0) " (${"%.1f".format(a * 100.0 / b)}%)" else ""
        fun mb(v: Double) = if (v >= 1024) "%.2f GB".format(v / 1024) else "%.1f MB".format(v)
        // PC
        val cpu = pc.optDouble("cpu", -1.0)
        if (cpu >= 0) lines += L.t("Processore: ${cpu.toInt()}%")
        if (pc.has("ram_percent")) lines += L.t("Memoria del PC: ${pc.optInt("ram_percent")}% (OBS ${pc.optInt("obs_ram_mb")} MB)")
        if (pc.has("gpu_temp") || pc.has("gpu_use")) {
            val t = if (pc.has("gpu_temp")) "${pc.optInt("gpu_temp")} °C" else L.t("temperatura non letta")
            val u = if (pc.has("gpu_use")) L.t(", uso ${pc.optInt("gpu_use")}%") else ""
            lines += L.t("Scheda video: $t$u")
        } else lines += L.t("Scheda video: non leggibile su questo PC")
        if (pc.has("disk_free_gb")) lines += L.t("Spazio libero per le registrazioni: ${"%.1f".format(pc.optDouble("disk_free_gb"))} GB")
        if (pc.has("disk_full_min")) {
            val m = pc.optInt("disk_full_min")
            lines += L.t("Disco pieno tra circa ") + (if (m >= 120) L.t("${m / 60} ore") else L.t("$m minuti"))
        }
        // Video
        lines += ""
        lines += L.t("Fotogrammi al secondo: ${"%.0f".format(pc.optDouble("fps"))}")
        if (pc.has("render_ms")) lines += L.t("Tempo medio per creare un fotogramma: ${"%.1f".format(pc.optDouble("render_ms"))} ms")
        val rl = pc.optInt("render_lagged"); val rt = pc.optInt("render_total")
        val es = pc.optInt("encoder_skipped"); val et = pc.optInt("encoder_total")
        lines += L.t("Persi dalla scheda video (troppo carico grafico): $rl${pct(rl, rt)}")
        lines += L.t("Persi dalla codifica (PC troppo carico): $es${pct(es, et)}")
        // Diretta e registrazione
        lines += ""
        val live = st.optBoolean("streaming")
        lines += L.t("Diretta: ") + when {
            pc.optBoolean("stream_reconnecting") -> L.t("si sta ricollegando")
            live -> L.t("attiva")
            else -> L.t("non attiva")
        }
        if (live) {
            if (pc.has("stream_kbps")) lines += L.t("   Velocità di invio: ${pc.optInt("stream_kbps")} kb/s")
            if (pc.has("stream_mb")) lines += L.t("   Dati mandati: ") + mb(pc.optDouble("stream_mb"))
            if (pc.has("stream_dropped")) {
                val d = pc.optInt("stream_dropped"); val t = pc.optInt("stream_total")
                lines += L.t("   Persi dalla connessione: $d${pct(d, t)}")
            }
        }
        val rec = pc.optBoolean("recording")
        lines += L.t("Registrazione: ") + (if (rec) L.t("attiva") else L.t("non attiva"))
        if (rec) {
            if (pc.has("rec_kbps")) lines += L.t("   Velocità di scrittura: ${pc.optInt("rec_kbps")} kb/s")
            if (pc.has("rec_mb")) lines += L.t("   Dati registrati: ") + mb(pc.optDouble("rec_mb"))
        }
        if (st.optBoolean("webcamDown")) lines += L.t("\n⚠ Una webcam in scena non manda immagine: puoi usare il telefono come webcam di riserva.")
        return lines.joinToString("\n")
    }

    private fun openExtras() {
        val box = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 16, 48, 0) }
        val st = state
        val pause = MaterialSwitch(activity).apply {
            text = L.t("Pausa d'emergenza (scena «Torno subito» e microfoni spenti)")
            isChecked = st?.optBoolean("emergency") == true
            setOnCheckedChangeListener { v, on -> if (v.isPressed) send(JSONObject().put("cmd", "emergency").put("on", on)) }
        }
        if (can("pause")) {
            box.addView(pause)
            box.addView(label(L.t("Quando la togli torna la scena di prima e si riaccendono i microfoni che erano accesi.")))
        }
        val cam = MaterialSwitch(activity).apply {
            text = L.t("Telefono come webcam di riserva")
            isChecked = st?.optBoolean("backupCam") == true
            setOnCheckedChangeListener { v, on -> if (v.isPressed) send(JSONObject().put("cmd", "backup_cam").put("on", on)) }
        }
        box.addView(cam)
        box.addView(label(L.t("Il telefono prende il posto della webcam in tutte le scene (stessa posizione e misura). Poi apri «Invia» e manda la fotocamera al PC. Togliendola torna la webcam.")))
        fun action(t: String, a: String) = MaterialButton(activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = t
            setOnClickListener { send(JSONObject().put("cmd", "obs_action").put("action", a)); toast(L.t("Fatto")) }
        }
        box.addView(action(L.t("Foto dello schermo della diretta"), "screenshot"))
        val studioOn = st?.optBoolean("studioMode") == true
        box.addView(action(if (studioOn) L.t("Spegni la modalità studio") else L.t("Accendi la modalità studio"), if (studioOn) "studio_off" else "studio_on"))
        box.addView(action(L.t("Accendi la fotocamera virtuale"), "vcam_on"))
        box.addView(action(L.t("Spegni la fotocamera virtuale"), "vcam_off"))
        val stop = MaterialButton(activity).apply {
            text = L.t("Chiudi la diretta")
            setBackgroundColor(ContextCompat.getColor(activity, R.color.pb_live))
            setOnClickListener {
                AlertDialog.Builder(activity)
                    .setMessage(L.t("Chiudere la diretta su OBS adesso?"))
                    .setPositiveButton(L.t("Chiudi la diretta")) { _, _ -> send(JSONObject().put("cmd", "stream").put("on", false)) }
                    .setNegativeButton(L.t("Annulla"), null).pop()
            }
        }
        box.addView(stop)
        box.addView(label(L.t("Stato del PC")))
        val info = TextView(activity).apply { setTextColor(ContextCompat.getColor(activity, R.color.pb_text)); textSize = 14f; text = pcStatusText() }
        box.addView(info)
        extrasText = info
        extrasPause = pause
        extrasCam = cam
        val dlg = AlertDialog.Builder(activity)
            .setTitle(L.t("Funzioni speciali"))
            .setView(ScrollView(activity).apply { addView(box) })
            .setNegativeButton(L.t("Chiudi"), null)
            .create()
        dlg.setOnDismissListener { extrasText = null; extrasPause = null; extrasCam = null }
        dlg.pop()
    }

    private fun ensureAssistantButton() = ensureMore()

    private fun assistantSay(text: String) {
        assistantAppend(L.t("Assistente"), text)
        assistantLog?.text = assistantLines
        assistantScroll?.post { assistantScroll?.fullScroll(View.FOCUS_DOWN) }
    }

    private fun openAssistant() {
        val box = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 16, 48, 0) }
        val log = TextView(activity).apply { setTextColor(ContextCompat.getColor(activity, R.color.pb_text)); textSize = 14f }
        if (assistantLines.isEmpty()) assistantLines.append(L.t("Scrivi cosa non va in OBS: l'assistente controlla il PC e ti risponde.\n\n"))
        log.text = assistantLines
        val scroll = ScrollView(activity).apply { addView(log) }
        box.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(320)))
        val input = field(L.t("es. la webcam è nera"), 2)
        box.addView(input)
        val sendB = MaterialButton(activity).apply { text = L.t("Invia") }
        sendB.setOnClickListener {
            val t = input.text.toString().trim()
            if (t.isEmpty()) return@setOnClickListener
            assistantAppend("Tu", t)
            log.text = assistantLines
            input.setText("")
            sendB.isEnabled = false
            send(JSONObject().put("cmd", "assistant_ask").put("text", t))
            scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        }
        box.addView(sendB)
        assistantLog = log
        assistantScroll = scroll
        assistantSend = sendB
        val dlg = AlertDialog.Builder(activity)
            .setTitle(L.t("Assistente"))
            .setView(box)
            .setNegativeButton(L.t("Chiudi"), null)
            .create()
        dlg.setOnDismissListener { assistantLog = null; assistantScroll = null; assistantSend = null }
        dlg.pop()
    }

    private fun fillChannel(m: JSONObject) {
        showTitle(m.optString("title"), m.optString("game"))
        channelTitle?.let { if (it.text.isEmpty()) it.setText(m.optString("title")) }
        channelGame?.let { if (it.text.isEmpty()) it.setText(m.optString("game")) }
    }

    // --- interfaccia ----------------------------------------------------------------------------

    private fun render() {
        val c = channel
        channelButton.text = when {
            Demo.on -> L.t("Canale di prova ▾")
            !Auth.loggedIn -> L.t("Accedi con Twitch")
            c == null -> L.t("Canale")
            c.own -> "${c.name} ▾"
            else -> "${c.name} ▾"
        }
        teamButton.visibility = if (c?.own == true && !Demo.on) View.VISIBLE else View.GONE

        val mode = viewGroup.checkedButtonId
        val chatAllowed = c != null && (c.own || can("chat")) && c.login.isNotEmpty()
        // Come la bozza: le scene sempre in alto, sotto le schede Audio · Fonti · Chat · Attività
        val showFeed = mode == R.id.viewFeed
        val showChat = chatAllowed && mode == R.id.viewChat
        val showControls = (mode == R.id.viewControls || mode == R.id.viewBoth)
        val showPos = mode == R.id.viewPos && can("sources")
        posPanel.visibility = if (showPos) View.VISIBLE else View.GONE
        posOverlay.active = showPos
        root.findViewById<View>(R.id.viewPos).visibility = if (can("sources")) View.VISIBLE else View.GONE
        if (showPos) renderPos()
        feedScroll.visibility = if (showFeed) View.VISIBLE else View.GONE
        controlsScroll.visibility = if (showControls) View.VISIBLE else View.GONE
        chatScroll.visibility = if (showChat) View.VISIBLE else View.GONE
        chatFrame.visibility = chatScroll.visibility
        composer.visibility = if (showChat && (c?.own == true || can("chat"))) View.VISIBLE else View.GONE
        if (!showChat && composer.isOpen) composer.reset()
        viewGroup.visibility = View.VISIBLE
        root.findViewById<View>(R.id.viewChat).visibility = if (chatAllowed) View.VISIBLE else View.GONE
        if (showChat && started && visible && c != null) chatStart(c.login) else chatStop()

        renderControls()
        val audioTab = mode != R.id.viewBoth
        audioTitle.visibility = View.GONE
        itemsTitle.visibility = View.GONE
        if (audioTab) itemsBox.visibility = View.GONE else audioBox.visibility = View.GONE
        renderFeed()
        renderStatus()
    }

    // Feed attività (lo stesso del pannello in OBS)
    private fun renderFeed() {
        val arr = state?.optJSONArray("feed") ?: JSONArray()
        val key = arr.toString()
        if (key == feedKey) return
        feedKey = key
        feedBox.removeAllViews()
        if (arr.length() == 0) {
            val t = TextView(activity)
            t.text = L.t("Nessun evento per ora (il feed si attiva da OBS: pannello «Feed Prime Broadcaster»).")
            t.setTextColor(ContextCompat.getColor(activity, R.color.pb_text_dim))
            feedBox.addView(t)
            return
        }
        val colors = mapOf(
            "follow" to (L.t("Follow") to 0xFF9CC1FF.toInt()), "sub" to (L.t("Sub") to 0xFFCBB2FF.toInt()),
            "gift" to (L.t("Regalo") to 0xFFCBB2FF.toInt()), "bits" to (L.t("Bit") to 0xFF7EE6F0.toInt()),
            "raid" to (L.t("Raid") to 0xFFFFC27A.toInt()), "tip" to (L.t("Donazione") to 0xFF8FF0B0.toInt()),
        )
        val now = System.currentTimeMillis() / 1000
        for (i in 0 until arr.length()) {
            val e = arr.getJSONObject(i)
            val (label, color) = colors[e.optString("t")] ?: ("" to Color.WHITE)
            val tv = TextView(activity)
            val sb = SpannableStringBuilder()
            var start = sb.length
            sb.append(e.optString("n"))
            sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.append("  ")
            start = sb.length
            sb.append(label)
            sb.setSpan(ForegroundColorSpan(color), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            val ago = now - e.optLong("at")
            sb.append("  ·  " + when {
                ago < 60 -> "ora"
                ago < 3600 -> "${ago / 60} min"
                ago < 86400 -> "${ago / 3600} h"
                else -> "${ago / 86400} g"
            })
            sb.append("\n").append(e.optString("w"))
            val m = e.optString("m")
            if (m.isNotEmpty()) sb.append("\n“").append(m).append("”")
            tv.text = sb
            tv.textSize = 14f
            tv.setTextColor(ContextCompat.getColor(activity, R.color.pb_text))
            tv.setPadding(dp(10), dp(8), dp(10), dp(8))
            tv.setBackgroundColor(if (e.optBoolean("b")) 0xFF2A2540.toInt() else 0xFF262832.toInt())
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.bottomMargin = dp(6)
            feedBox.addView(tv, lp)
        }
    }

    private fun renderStatus() {
        val st = state
        if (!Demo.usable) {
            statusText.text = L.t("Accedi con Twitch per usare la regia.")
            return
        }
        if (channel == null) return
        if (!connected) {
            statusText.setTextColor(Color.WHITE)
            statusText.text = L.t("Collegamento alla regia…")
            return
        }
        if (!obsOnline || st == null) {
            statusText.setTextColor(ContextCompat.getColor(activity, R.color.pb_text_dim))
            statusText.text = L.t("OBS non è collegato: sul PC apri OBS e lascia attiva «Regia dal telefono» nel pannello Prime Broadcaster.")
            return
        }
        val passed = (System.currentTimeMillis() - stateAt) / 1000
        val parts = mutableListOf<String>()
        if (st.optBoolean("streaming")) parts += L.t("● OBS IN DIRETTA ${clock(st.optLong("streamSecs") + passed)}")
        else parts += L.t("Non in diretta · anteprima del PC")
        if (st.optBoolean("recording")) parts += "● REC ${clock(st.optLong("recordSecs") + passed)}"
        val dropped = st.optDouble("dropped", 0.0)
        if (st.optBoolean("streaming") && dropped >= 0.5) parts += "frame persi ${"%.1f".format(dropped)}%"
        val fps = st.optDouble("fps", 0.0)
        if (fps > 0 && fps < 25) parts += "${fps.toInt()} fps"
        if (chatStatus.isNotEmpty() && chatScroll.visibility == View.VISIBLE && !chatStatus.startsWith(L.t("Chat di"))) parts += chatStatus
        statusText.text = parts.joinToString("   ")
        // Pillola come nella bozza: rossa in diretta, grigia fuori
        val onAir = st.optBoolean("streaming")
        statusText.setTextColor(if (onAir) Color.WHITE else ContextCompat.getColor(activity, R.color.pb_text_dim))
        statusText.background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(if (onAir) ContextCompat.getColor(activity, R.color.pb_live) else ContextCompat.getColor(activity, R.color.pb_card))
        }
        statusText.setPadding(dp(10), dp(5), dp(10), dp(5))
        val cur = st.optString("current")
        root.findViewById<TextView>(R.id.regiaProgram).text = if (cur.isNotEmpty()) "Programma · $cur" else L.t("Programma")
    }

    private fun clock(secs: Long): String {
        val h = secs / 3600
        val m = (secs % 3600) / 60
        val s = secs % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
    }

    private fun renderControls() {
        val st = state
        val ready = connected && obsOnline && st != null
        // Avvisi dell'assistente di OBS (microfono mutato, gioco senza audio, ...)
        val alerts = st?.optJSONArray("alerts")
        val lines = (0 until (alerts?.length() ?: 0)).map { alerts!!.optString(it) }.filter { it.isNotEmpty() }
        alertsText.visibility = if (ready && lines.isNotEmpty()) View.VISIBLE else View.GONE
        alertsText.text = lines.joinToString("\n")
        liveRow.visibility = if (ready && (can("stream") || can("record"))) View.VISIBLE else View.GONE
        streamButton.visibility = if (can("stream")) View.VISIBLE else View.GONE
        ensureChannelButton()
        ensureAssistantButton()
        ensureExtrasButton()
        ensurePrecheckButton()
        ensureArrangeButton()
        ensureIntercom()
        renderIntercom()
        moreRows["arrange"]?.visibility = if (ready && can("scenes")) View.VISIBLE else View.GONE
        moreRows["precheck"]?.visibility = if (ready && can("stream")) View.VISIBLE else View.GONE
        extrasText?.text = pcStatusText()
        state?.let { st ->
            extrasPause?.let { if (it.isChecked != st.optBoolean("emergency")) it.isChecked = st.optBoolean("emergency") }
            extrasCam?.let { if (it.isChecked != st.optBoolean("backupCam")) it.isChecked = st.optBoolean("backupCam") }
        }
        moreRows["assistant"]?.visibility = if (ready && can("stream")) View.VISIBLE else View.GONE
        moreRows["timer"]?.visibility = if (ready && can("stream")) View.VISIBLE else View.GONE
        moreRows["assistant"]?.visibility = if (ready && can("stream") && AppConfig.assistant) View.VISIBLE else View.GONE
        moreLabel.visibility = if (ready && moreRows.values.any { it.visibility == View.VISIBLE }) View.VISIBLE else View.GONE
        moreCard.visibility = moreLabel.visibility
        titleBar.visibility = if (ready && can("stream")) View.VISIBLE else View.GONE
        if (titleBar.visibility == View.VISIBLE && visible) askTitle()
        recordButton.visibility = if (can("record")) View.VISIBLE else View.GONE
        val showPause = ready && can("pause") && st?.optBoolean("streaming") == true
        if (showPause && pauseSquare.visibility != View.VISIBLE) { pauseSquare.visibility = View.VISIBLE; Fx.popIn(pauseSquare) }
        else if (!showPause) pauseSquare.visibility = View.GONE
        st?.let {
            val paused = it.optBoolean("emergency")
            val orange = 0xFFFF9F1A.toInt()
            pauseSquare.setIconResource(if (paused) R.drawable.ic_music_play else R.drawable.ic_music_playpause)
            pauseSquare.iconTint = android.content.res.ColorStateList.valueOf(if (paused) 0xFF14110A.toInt() else orange)
            pauseSquare.backgroundTintList = android.content.res.ColorStateList.valueOf(if (paused) orange else 0x24FF9F1A)
            pauseSquare.strokeColor = android.content.res.ColorStateList.valueOf(orange)
            pauseSquare.contentDescription = if (paused) L.t("Riprendi") else L.t("Pausa")
        }
        if (st != null) {
            val live = st.optBoolean("streaming")
            streamButton.text = if (live) L.t("Termina diretta") else L.t("Avvia diretta")
            streamButton.setBackgroundColor(ContextCompat.getColor(activity, if (live) R.color.pb_live else R.color.pb_purple))
            streamButton.setTextColor(if (live) Color.WHITE else ContextCompat.getColor(activity, R.color.pb_on_yellow))
            recordButton.text = if (st.optBoolean("recording")) L.t("Ferma registrazione") else android.text.SpannableStringBuilder("● ").apply {
                setSpan(android.text.style.ForegroundColorSpan(0xFFFF3B5C.toInt()), 0, 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                append(L.t("Registra"))
            }
        }

        val scenes = st?.optJSONArray("scenes") ?: JSONArray()
        val audio = st?.optJSONArray("audio") ?: JSONArray()
        val layout = currentLayout()
        // fonti nascoste nella disposizione della regia (restano in OBS, qui non si vedono)
        val hiddenItems = layout.optJSONArray("hiddenItems")?.let { h -> (0 until h.length()).map { h.optString(it) }.toSet() } ?: emptySet()
        val allItems = st?.optJSONArray("items") ?: JSONArray()
        val items = JSONArray().also { out ->
            for (i in 0 until allItems.length()) allItems.optJSONObject(i)?.let { if (it.optString("name") !in hiddenItems) out.put(it) }
        }
        val current = st?.optString("current").orEmpty()

        scenesTitle.visibility = if (ready && can("scenes")) View.VISIBLE else View.GONE
        scenesBox.visibility = scenesTitle.visibility
        audioTitle.visibility = if (ready && can("audio") && audio.length() > 0) View.VISIBLE else View.GONE
        audioBox.visibility = audioTitle.visibility
        if (viewGroup.checkedButtonId == R.id.viewBoth) audioBox.visibility = View.GONE
        itemsTitle.visibility = if (ready && can("sources") && items.length() > 0) View.VISIBLE else View.GONE
        itemsBox.visibility = if (viewGroup.checkedButtonId == R.id.viewBoth) itemsTitle.visibility else View.GONE
        audioTitle.visibility = View.GONE
        itemsTitle.visibility = View.GONE
        musicPanel.update(st?.optJSONObject("music"), ready && can("audio"), viewGroup.checkedButtonId == R.id.viewControls)
        if (!ready) return

        // Si ricostruisce solo se cambiano le liste; altrimenti si aggiornano gli interruttori.
        val key = StringBuilder()
        for (i in 0 until scenes.length()) key.append(scenes.optString(i)).append('\u0001')
        key.append('\u0002')
        for (i in 0 until audio.length()) key.append(audio.optJSONObject(i)?.optString("name")).append('\u0001')
        key.append('\u0002').append(current).append('\u0002').append(layout.toString())
        for (i in 0 until items.length()) key.append(items.optJSONObject(i)?.optLong("id")).append('\u0001')
        if (key.toString() != structureKey) {
            structureKey = key.toString()
            buildScenes(scenes, layout)
            buildAudio(audio)
            buildItems(items, current)
        }
        for (i in 0 until scenesBox.childCount) {
            val b = scenesBox.getChildAt(i) as MaterialButton
            styleScene(b, b.tag == current)
        }
        for (i in 0 until minOf(audioBox.childCount, audio.length())) {
            val row = audioBox.getChildAt(i) as LinearLayout
            val a = audio.getJSONObject(i)
            val sw = row.getChildAt(1) as MaterialSwitch
            if (!isPending("a:" + a.optString("name"))) {
                sw.tag = null
                sw.isChecked = !a.optBoolean("muted")
                sw.tag = a.optString("name")
            }
            val col = row.getChildAt(0) as LinearLayout
            (col.getChildAt(0) as TextView).text = audioLabel(a)
            (col.getChildAt(1) as LevelMeter).set(a.optDouble("level", -100.0))
        }
        for (i in 0 until minOf(itemsBox.childCount, items.length())) {
            val row = itemsBox.getChildAt(i) as LinearLayout
            val sw = row.getChildAt(1) as MaterialSwitch
            val it = items.getJSONObject(i)
            if (!isPending("i:" + it.optLong("id"))) {
                sw.tag = null
                sw.isChecked = it.optBoolean("visible")
                sw.tag = it.optLong("id")
            }
        }
    }

    // Scene in griglia da 3 (stile A): quella in onda bordata di rosso
    private fun styleScene(b: MaterialButton, onAir: Boolean) {
        // Come la bozza: scena in onda con bordo rosso e fondo rosato, le altre a vetro
        b.backgroundTintList = android.content.res.ColorStateList.valueOf(if (onAir) 0x1FFF3B5C else 0x0AFFFFFF)
        b.strokeColor = android.content.res.ColorStateList.valueOf(if (onAir) ContextCompat.getColor(activity, R.color.pb_live) else 0x14FFFFFF)
        b.strokeWidth = if (onAir) dp(1) + dp(1) / 2 else dp(1)
        b.cornerRadius = dp(if (onAir) 16 else 22)
    }

    // --- disposizione della regia: ordine, scene e fonti nascoste, colori, grandezza dei tasti ---
    // Una per raccolta di scene di OBS, salvata nella stanza della regia: la vedono uguale tutti i registi.

    private fun currentLayout(): JSONObject =
        layouts.optJSONObject(state?.optString("collection").orEmpty()) ?: JSONObject()

    // Scene nell'ordine scelto: [codice, nome]; le nuove scene di OBS finiscono in fondo da sole
    private fun orderedScenes(scenes: JSONArray, layout: JSONObject): List<Pair<String, String>> {
        val ids = state?.optJSONArray("sceneIds")
        val all = (0 until scenes.length()).map { i ->
            val id = ids?.optString(i).orEmpty().ifEmpty { scenes.optString(i) }
            id to scenes.optString(i)
        }
        val order = layout.optJSONArray("order")?.let { o -> (0 until o.length()).map { o.optString(it) } } ?: emptyList()
        val pos = order.withIndex().associate { it.value to it.index }
        return all.sortedBy { pos[it.first] ?: (10_000 + all.indexOf(it)) }
    }


    private fun ensureArrangeButton() = ensureMore()

    private fun openArrange() {
        val st = state ?: return
        val coll = st.optString("collection")
        val layout = JSONObject(currentLayout().toString())
        val rows = orderedScenes(st.optJSONArray("scenes") ?: JSONArray(), layout).toMutableList()
        val hidden = layout.optJSONArray("hidden")?.let { h -> (0 until h.length()).map { h.optString(it) } }?.toMutableSet() ?: mutableSetOf()
        val colors = layout.optJSONObject("colors") ?: JSONObject()
        val hiddenItems = layout.optJSONArray("hiddenItems")?.let { h -> (0 until h.length()).map { h.optString(it) } }?.toMutableSet() ?: mutableSetOf()
        var size = layout.optString("size", "m")

        val box = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
        fun label(t: String) = TextView(activity).apply { text = t; setPadding(0, dp(10), 0, dp(4)); setTypeface(typeface, android.graphics.Typeface.BOLD) }
        box.addView(label(L.t("Grandezza dei tasti")))
        val sizes = listOf("s" to L.t("Piccoli"), "m" to L.t("Medi"), "l" to L.t("Grandi"))
        val sizeGroup = android.widget.RadioGroup(activity).apply { orientation = LinearLayout.HORIZONTAL }
        sizes.forEachIndexed { i, (k, t) ->
            sizeGroup.addView(android.widget.RadioButton(activity).apply { id = 1000 + i; text = t; isChecked = k == size })
        }
        sizeGroup.setOnCheckedChangeListener { _, id -> size = sizes[id - 1000].first }
        box.addView(sizeGroup)

        box.addView(label(L.t("Scene (frecce per l'ordine, spunta per mostrarla, colore)")))
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        box.addView(list)
        fun fill() {
            list.removeAllViews()
            rows.forEachIndexed { i, (id, name) ->
                val r = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
                fun arrow(t: String, enabled: Boolean, move: Int) = MaterialButton(activity, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
                    text = t; minWidth = 0; minimumWidth = 0; setPadding(dp(6), 0, dp(6), 0); isEnabled = enabled
                    setOnClickListener { rows.add(i + move, rows.removeAt(i)); fill() }
                }
                r.addView(arrow("▲", i > 0, -1))
                r.addView(arrow("▼", i < rows.size - 1, 1))
                r.addView(CheckBox(activity).apply {
                    text = name
                    isChecked = id !in hidden
                    setOnCheckedChangeListener { _, on -> if (on) hidden.remove(id) else hidden.add(id) }
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                val c = MaterialButton(activity, null, com.google.android.material.R.attr.borderlessButtonStyle)
                fun paint() {
                    val hex = colors.optString(id)
                    c.text = SCENE_COLORS.firstOrNull { it.first == hex }?.second ?: L.t("Normale")
                    c.setTextColor(if (hex.isEmpty()) ContextCompat.getColor(activity, R.color.pb_text) else Color.parseColor(hex))
                }
                paint()
                c.setOnClickListener {
                    val idx = SCENE_COLORS.indexOfFirst { it.first == colors.optString(id) }
                    val next = SCENE_COLORS[(idx + 1) % SCENE_COLORS.size].first
                    if (next.isEmpty()) colors.remove(id) else colors.put(id, next)
                    paint()
                }
                r.addView(c)
                list.addView(r)
            }
        }
        fill()

        val items = st.optJSONArray("items") ?: JSONArray()
        if (items.length() > 0) {
            box.addView(label(L.t("Fonti della scena in onda da mostrare nella regia")))
            for (i in 0 until items.length()) {
                val n = items.optJSONObject(i)?.optString("name") ?: continue
                box.addView(CheckBox(activity).apply {
                    text = n
                    isChecked = n !in hiddenItems
                    setOnCheckedChangeListener { _, on -> if (on) hiddenItems.remove(n) else hiddenItems.add(n) }
                })
            }
        }

        AlertDialog.Builder(activity)
            .setTitle(L.t("Tasti della regia · $coll"))
            .setView(ScrollView(activity).apply { addView(box) })
            .setPositiveButton(L.t("Salva")) { _, _ ->
                val out = JSONObject()
                    .put("order", JSONArray(rows.map { it.first }))
                    .put("hidden", JSONArray(hidden.toList()))
                    .put("colors", colors)
                    .put("hiddenItems", JSONArray(hiddenItems.toList()))
                    .put("size", size)
                layouts.put(coll, out) // si vede subito, poi arriva a tutti dal server
                structureKey = ""
                render()
                socket?.send(JSONObject().put("t", "layout_set").put("collection", coll).put("layout", out).toString())
            }
            .setNeutralButton(L.t("Come in OBS")) { _, _ ->
                layouts.remove(coll)
                structureKey = ""
                render()
                socket?.send(JSONObject().put("t", "layout_set").put("collection", coll).put("layout", JSONObject()).toString())
            }
            .setNegativeButton(L.t("Annulla"), null)
            .pop()
    }

    private fun buildScenes(scenes: JSONArray, layout: JSONObject) {
        scenesBox.removeAllViews()
        val hidden = layout.optJSONArray("hidden")?.let { h -> (0 until h.length()).map { h.optString(it) }.toSet() } ?: emptySet()
        val colors = layout.optJSONObject("colors") ?: JSONObject()
        val size = layout.optString("size", "m")
        scenesBox.columnCount = when (size) { "s" -> 4; "l" -> 2; else -> 3 }
        for ((id, name) in orderedScenes(scenes, layout)) {
            if (id in hidden) continue
            val b = MaterialButton(activity)
            b.text = name
            b.tag = name
            b.isAllCaps = false
            b.maxLines = 2
            b.textSize = 13f
            b.insetTop = 0
            b.insetBottom = 0
            b.minHeight = 0
            b.minWidth = 0
            b.cornerRadius = dp(14)
            b.setTextColor(ContextCompat.getColor(activity, R.color.pb_text))
            styleScene(b, name == state?.optString("current"))
            colors.optString(id).takeIf { it.isNotEmpty() }?.let { b.setTextColor(Color.parseColor(it)) }
            b.setOnClickListener { send(JSONObject().put("cmd", "scene").put("name", name)) }
            Fx.press(b)
            val lp = android.widget.GridLayout.LayoutParams(
                android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED),
                android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED, 1f)
            )
            lp.width = 0
            lp.height = dp(when (size) { "s" -> 38; "l" -> 64; else -> 46 })
            if (size == "l") b.textSize = 15f
            lp.setMargins(dp(4), dp(4), dp(4), dp(4))
            scenesBox.addView(b, lp)
        }
    }

    private fun audioLabel(a: JSONObject): String {
        val db = a.optDouble("db", 0.0)
        val vol = if (db <= -99) "-∞ dB" else "${"%.1f".format(db)} dB"
        return if (a.optBoolean("muted")) "${a.optString("name")}   muto" else "${a.optString("name")}   $vol"
    }

    private fun buildAudio(audio: JSONArray) {
        audioBox.removeAllViews()
        for (i in 0 until audio.length()) {
            val a = audio.getJSONObject(i)
            val r = row(audioLabel(a), !a.optBoolean("muted"), a.optString("name")) { sw, on ->
                val name = sw.tag as? String ?: return@row
                pendingUntil["a:$name"] = System.currentTimeMillis() + 2_000
                send(JSONObject().put("cmd", "mute").put("source", name).put("muted", !on))
            }
            // Nome con sotto la stanghetta del livello, come il mixer di OBS
            val label = r.getChildAt(0)
            r.removeViewAt(0)
            val col = LinearLayout(activity)
            col.orientation = LinearLayout.VERTICAL
            col.addView(label, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            val meter = LevelMeter(activity)
            col.addView(meter, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(6)).apply { topMargin = dp(7); bottomMargin = dp(10); marginEnd = dp(12) })
            r.addView(col, 0, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            audioBox.addView(r)
        }
    }

    private fun buildItems(items: JSONArray, scene: String) {
        itemsBox.removeAllViews()
        for (i in 0 until items.length()) {
            val it = items.getJSONObject(i)
            val name = it.optString("name")
            val r = row("$name  ›", it.optBoolean("visible"), it.optLong("id")) { sw, on ->
                val id = sw.tag as? Long ?: return@row
                pendingUntil["i:$id"] = System.currentTimeMillis() + 2_000
                send(JSONObject().put("cmd", "item").put("scene", scene).put("id", id).put("name", name).put("visible", on))
            }
            // Tocco sul nome: le proprietà della fonte, come in OBS; il timer maratona apre i suoi comandi
            val pb = it.optString("pb")
            if (pb == "timer") r.getChildAt(0).setOnClickListener { openTimer() }
            else if (can("sources")) r.getChildAt(0).setOnClickListener { openProps(name) }
            itemsBox.addView(r)
        }
        // aggiungere le fonti della maratona alla scena in onda
        if (can("sources")) {
            val add = MaterialButton(activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
            add.text = L.t("+ Aggiungi una fonte")
            add.isAllCaps = false
            add.setOnClickListener {
                val what = arrayOf("timer", "goal", "effetti")
                AlertDialog.Builder(activity)
                    .setTitle(L.t("Aggiungi a «$scene»"))
                    .setItems(arrayOf(L.t("Timer maratona"), "Barra obiettivo", L.t("Effetti della maratona"))) { _, i ->
                        send(JSONObject().put("cmd", "timer").put("action", "add_source").put("what", what[i]))
                    }
                    .setNegativeButton(L.t("Annulla"), null)
                    .pop()
            }
            itemsBox.addView(add, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        }
    }

    // Riga con nome e interruttore; il listener ignora i cambi fatti dal codice (tag null).
    private fun row(label: String, on: Boolean, tag: Any, onChange: (MaterialSwitch, Boolean) -> Unit): LinearLayout {
        val r = LinearLayout(activity)
        r.orientation = LinearLayout.HORIZONTAL
        r.gravity = Gravity.CENTER_VERTICAL
        r.minimumHeight = dp(48)
        val t = TextView(activity)
        t.text = label
        t.setTextColor(ContextCompat.getColor(activity, R.color.pb_text))
        t.textSize = 13f
        r.addView(t, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val sw = MaterialSwitch(activity)
        sw.isChecked = on
        sw.tag = tag
        sw.setOnCheckedChangeListener { b, checked ->
            val s = b as MaterialSwitch
            if (s.tag == null) return@setOnCheckedChangeListener
            onChange(s, checked)
        }
        r.addView(sw)
        return r
    }

    private fun isPending(key: String): Boolean {
        val until = pendingUntil[key] ?: return false
        if (System.currentTimeMillis() < until) return true
        pendingUntil.remove(key)
        return false
    }

    // --- proprietà di una fonte -----------------------------------------------------------------

    private fun openProps(source: String) {
        propsSource = source
        val box = LinearLayout(activity)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(20), dp(8), dp(20), dp(8))
        val wait = TextView(activity)
        wait.text = L.t("Carico le proprietà…")
        box.addView(wait)
        val scroll = ScrollView(activity)
        scroll.addView(box)
        propsBox = box
        propsDialog?.dismiss()
        propsDialog = AlertDialog.Builder(activity)
            .setTitle(source)
            .setView(scroll)
            .setPositiveButton(L.t("Chiudi"), null)
            .setOnDismissListener { propsBox = null; propsSource = "" }
            .pop()
        send(JSONObject().put("cmd", "props").put("source", source))
    }

    private fun setProp(p: JSONObject, value: Any) {
        send(
            JSONObject().put("cmd", "setprop").put("source", propsSource).put("name", p.optString("name"))
                .put("type", p.optString("type")).put("format", p.optString("format")).put("value", value)
        )
    }

    private fun showProps(m: JSONObject) {
        val box = propsBox ?: return
        if (m.optString("source") != propsSource) return
        box.removeAllViews()
        val list = m.optJSONArray("list") ?: JSONArray()
        if (list.length() == 0) {
            val t = TextView(activity)
            t.text = L.t("Questa fonte non ha proprietà da cambiare dal telefono.")
            box.addView(t)
        }
        for (i in 0 until list.length()) {
            val p = list.getJSONObject(i)
            val label = p.optString("label")
            val enabled = p.optBoolean("enabled", true)
            when (p.optString("type")) {
                "info" -> {
                    val t = TextView(activity)
                    t.text = label
                    t.alpha = 0.7f
                    t.setPadding(0, dp(6), 0, dp(6))
                    box.addView(t)
                }
                "bool" -> {
                    val r = row(label, p.optBoolean("value"), "p") { _, on -> setProp(p, on) }
                    r.getChildAt(1).isEnabled = enabled
                    box.addView(r)
                }
                "list" -> {
                    val items = p.optJSONArray("items") ?: JSONArray()
                    val cur = p.opt("value")
                    var curLabel = ""
                    for (j in 0 until items.length()) {
                        val it = items.getJSONObject(j)
                        if (it.opt("value").toString() == cur.toString() ||
                            (cur is Number && it.opt("value") is Number && (it.opt("value") as Number).toDouble() == cur.toDouble())
                        ) curLabel = it.optString("label")
                    }
                    val b = MaterialButton(activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
                    b.isAllCaps = false
                    b.text = "$label: ${curLabel.ifEmpty { "—" }}"
                    b.isEnabled = enabled && items.length() > 0
                    b.setOnClickListener {
                        val labels = Array(items.length()) { items.getJSONObject(it).optString("label") }
                        AlertDialog.Builder(activity).setTitle(label).setItems(labels) { _, which ->
                            setProp(p, items.getJSONObject(which).opt("value") ?: "")
                        }.pop()
                    }
                    box.addView(b)
                }
                "int", "float" -> {
                    val isInt = p.optString("type") == "int"
                    val t = TextView(activity)
                    t.text = label
                    t.setPadding(0, dp(8), 0, 0)
                    box.addView(t)
                    val e = EditText(activity)
                    val v = p.optDouble("value", 0.0)
                    e.setText(if (isInt) v.toLong().toString() else v.toString())
                    e.inputType = android.text.InputType.TYPE_CLASS_NUMBER or
                        android.text.InputType.TYPE_NUMBER_FLAG_SIGNED or
                        (if (isInt) 0 else android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL)
                    e.isEnabled = enabled
                    e.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                    e.setSingleLine()
                    e.setOnEditorActionListener { _, _, _ ->
                        val n = e.text.toString().replace(',', '.').toDoubleOrNull()
                        if (n != null) setProp(p, if (isInt) n.toLong() else n)
                        false
                    }
                    box.addView(e)
                }
                "text" -> {
                    val t = TextView(activity)
                    t.text = label
                    t.setPadding(0, dp(8), 0, 0)
                    box.addView(t)
                    val e = EditText(activity)
                    e.setText(p.optString("value"))
                    e.isEnabled = enabled
                    e.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                    e.setSingleLine()
                    e.setOnEditorActionListener { _, _, _ ->
                        setProp(p, e.text.toString())
                        false
                    }
                    box.addView(e)
                }
            }
        }
    }

    // --- chat ----------------------------------------------------------------------------------


    // --- registi (solo per il proprio canale) ------------------------------------------------------

    // Quanti registi ci sono (per la pagina Impostazioni)
    fun teamCount(done: (Int?) -> Unit) {
        Thread {
            val n = try {
                Auth.accessToken()?.let { t ->
                    val r = Http.request("GET", "${Config.SUPABASE_URL}/rest/v1/regia_access?select=member_login&owner_id=eq.${enc(Auth.userId)}",
                        Http.supabaseHeaders(t))
                    if (r.ok) JSONArray(r.body).length() else null
                }
            } catch (_: Exception) { null }
            main.post { done(n) }
        }.start()
    }

    fun openTeam() {
        Thread {
            var rows: JSONArray? = null
            try {
                val token = Auth.accessToken()
                if (token != null) {
                    val res = Http.request(
                        "GET",
                        "${Config.SUPABASE_URL}/rest/v1/regia_access?select=member_login,perms&owner_id=eq.${enc(Auth.userId)}&order=member_login",
                        Http.supabaseHeaders(token)
                    )
                    if (res.ok) rows = JSONArray(res.body)
                    else if (res.status == 404) main.post { toast(L.t("Manca la tabella dei registi su Supabase.")) }
                }
            } catch (_: Exception) {
            }
            main.post {
                val list = rows
                if (list == null) {
                    toast(L.t("Elenco dei registi non disponibile."))
                    return@post
                }
                val names = (0 until list.length()).map { i ->
                    val o = list.getJSONObject(i)
                    val p = o.optJSONObject("perms") ?: JSONObject()
                    val count = PERMS.count { p.optBoolean(it.first) }
                    "${o.optString("member_login")}  ($count permessi)"
                }.toTypedArray()
                val b = AlertDialog.Builder(activity)
                    .setTitle(L.t("Registi del tuo canale"))
                    .setPositiveButton(L.t("Aggiungi regista")) { _, _ -> editMember(null, JSONObject()) }
                    .setNegativeButton(L.t("Chiudi"), null)
                if (names.isEmpty()) b.setMessage(L.t("Nessuno per ora. Aggiungi un moderatore con il suo nome di ${Auth.platformLabel} e scegli cosa può fare."))
                else b.setItems(names) { _, which ->
                    val o = list.getJSONObject(which)
                    editMember(o.optString("member_login"), o.optJSONObject("perms") ?: JSONObject())
                }
                b.pop()
            }
        }.start()
    }

    private fun editMember(login: String?, current: JSONObject) {
        val box = LinearLayout(activity)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(20), dp(8), dp(20), 0)
        val input = EditText(activity)
        input.hint = L.t("Nome su ${Auth.platformLabel} (es. polterguys)")
        input.isSingleLine = true
        if (login != null) {
            input.setText(login)
            input.isEnabled = false
        }
        box.addView(input)
        val checks = PERMS.map { (key, label) ->
            val cb = CheckBox(activity)
            cb.text = label
            // «Pausa e muto» e «Interfono» mai impostati valgono come «Diretta» (lo stesso fa il server)
            cb.isChecked = when {
                login == null -> key == "scenes" || key == "chat" || key == "audio" || key == "preview"
                !current.has(key) && (key == "pause" || key == "intercom") -> current.optBoolean("stream")
                else -> current.optBoolean(key)
            }
            box.addView(cb)
            key to cb
        }
        val scroll = ScrollView(activity)
        scroll.addView(box)
        val b = AlertDialog.Builder(activity)
            .setTitle(if (login == null) L.t("Nuovo regista") else L.t("Permessi di $login"))
            .setView(scroll)
            .setPositiveButton(L.t("Salva")) { _, _ ->
                val l = input.text.toString().trim().removePrefix("@").lowercase()
                if (!l.matches(Regex("[a-z0-9_.-]{2,40}"))) {
                    toast(L.t("Nome ${Auth.platformLabel} non valido."))
                    return@setPositiveButton
                }
                if (l == Auth.login) {
                    toast(L.t("Il tuo canale lo comandi già tu."))
                    return@setPositiveButton
                }
                // si parte da quelli che ha già: i permessi che questa versione non conosce non si perdono
                val p = JSONObject(current.toString())
                for ((key, cb) in checks) p.put(key, cb.isChecked)
                saveMember(l, p)
            }
            .setNegativeButton(L.t("Annulla"), null)
        if (login != null) b.setNeutralButton(L.t("Rimuovi")) { _, _ ->
            confirm(L.t("Togliere a $login la regia del tuo canale?"), L.t("Rimuovi")) { removeMember(login) }
        }
        b.pop()
    }

    private fun saveMember(login: String, p: JSONObject) {
        Thread {
            val ok = try {
                val token = Auth.accessToken()
                val myLogin = Auth.ensureLogin()
                if (token == null) false else {
                    val body = JSONObject()
                        .put("owner_id", Auth.userId)
                        .put("member_login", login)
                        .put("owner_name", Auth.displayName)
                        .put("owner_login", myLogin)
                        .put("perms", p)
                    val h = Http.supabaseHeaders(token).toMutableMap()
                    h["Prefer"] = "resolution=merge-duplicates,return=minimal"
                    Http.request(
                        "POST", "${Config.SUPABASE_URL}/rest/v1/regia_access?on_conflict=owner_id,member_login", h,
                        JSONArray().put(body).toString()
                    ).ok.also { if (it) notifyRoom(token) }
                }
            } catch (_: Exception) {
                false
            }
            main.post {
                toast(if (ok) L.t("Fatto: $login ora può fare regia (gli basta entrare nell'app con il suo account ${Auth.platformLabel}).") else L.t("Salvataggio non riuscito."))
            }
        }.start()
    }

    // I registi collegati ricevono subito i permessi nuovi; chi non è più regista viene scollegato
    private fun notifyRoom(token: String) {
        try {
            Http.request(
                "POST", "${Config.FILES_URL}/v1/regia/perms?owner=${enc(Auth.userId)}",
                mapOf("Authorization" to "Bearer $token"), "{}"
            )
        } catch (_: Exception) {
        }
    }

    private fun removeMember(login: String) {
        Thread {
            val ok = try {
                val token = Auth.accessToken()
                token != null && Http.request(
                    "DELETE",
                    "${Config.SUPABASE_URL}/rest/v1/regia_access?owner_id=eq.${enc(Auth.userId)}&member_login=eq.${enc(login)}",
                    Http.supabaseHeaders(token)
                ).ok.also { if (it) notifyRoom(token) }
            } catch (_: Exception) {
                false
            }
            main.post { toast(if (ok) L.t("$login rimosso.") else L.t("Rimozione non riuscita.")) }
        }.start()
    }

    // --- varie ---------------------------------------------------------------------------------

    private fun confirm(message: String, yes: String, action: () -> Unit) {
        AlertDialog.Builder(activity)
            .setMessage(message)
            .setPositiveButton(yes) { _, _ -> action() }
            .setNegativeButton(L.t("Annulla"), null)
            .pop()
    }

    private fun toast(s: String) = Toast.makeText(activity, s, Toast.LENGTH_LONG).show()
    private fun dp(v: Int) = (v * activity.resources.displayMetrics.density).toInt()
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
}


// Stanghetta del livello audio: verde, gialla sopra -20 dB, rossa sopra -9 dB (come OBS);
// scende piano come i misuratori veri, così si legge bene anche con aggiornamenti ogni 1/4 di secondo.
class LevelMeter(context: android.content.Context) : View(context) {
    private var level = 0f
    private val bg = android.graphics.Paint().apply { color = 0x12FFFFFF }
    private val fg = android.graphics.Paint()
    private val rect = android.graphics.RectF()

    fun set(db: Double) {
        val v = if (db <= -60) 0f else ((db + 60) / 60).toFloat().coerceIn(0f, 1f)
        level = if (v >= level) v else maxOf(v, level - 0.08f)
        fg.color = when {
            db > -9 -> 0xFFE5243B.toInt()
            db > -20 -> 0xFFF5C542.toInt()
            else -> 0xFF7DE3A6.toInt()
        }
        invalidate()
    }

    override fun onDraw(c: android.graphics.Canvas) {
        val r = height / 2f
        rect.set(0f, 0f, width.toFloat(), height.toFloat())
        c.drawRoundRect(rect, r, r, bg)
        if (level > 0f) {
            rect.set(0f, 0f, width * level, height.toFloat())
            c.drawRoundRect(rect, r, r, fg)
        }
    }
}
