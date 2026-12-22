package com.kappagprime.primebroadcaster

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.net.URLEncoder

// Scheda Home: account e piattaforme, stato di PC / OBS / diretta, le tre funzioni e le novità.
class HomeController(
    private val activity: Activity,
    private val root: View,
    private val openPage: (String) -> Unit,
    private val openAccount: () -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val d = activity.resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()

    private var visible = false
    private var loading = false

    // ultimo stato letto dalla regia (null = non ancora letto)
    private var obsOnline: Boolean? = null
    private var pcName = ""
    private var obsStreaming = false
    private var obsRecording = false

    private val liveListener: () -> Unit = { if (visible) renderStatus() }
    private val poll = object : Runnable {
        override fun run() {
            if (!visible) return
            load()
            main.postDelayed(this, 15_000)
        }
    }

    init {
        root.findViewById<View>(R.id.homeAccount).setOnClickListener { openAccount() }
        root.findViewById<View>(R.id.homeRefresh).setOnClickListener { load(true) }
        buildTiles()
        buildNews()
    }

    fun setVisible(v: Boolean) {
        if (v == visible) return
        visible = v
        main.removeCallbacks(poll)
        if (v) {
            Live.listen(liveListener)
            render()
            main.post(poll)
        } else {
            Live.unlisten(liveListener)
        }
    }

    fun onStop() = setVisible(false)

    fun accountChanged() {
        obsOnline = null
        pcName = ""
        obsStreaming = false
        obsRecording = false
        render()
        if (visible) load(true)
    }

    fun render() {
        renderAccount()
        renderPlatforms()
        renderStatus()
        // Pubblicità: spazio pronto ma spento finché non si decide (solo qui, mai altrove)
        root.findViewById<View>(R.id.homeAd).visibility = View.GONE
    }

    // --- account e piattaforme -----------------------------------------------------------------------

    private fun renderAccount() {
        val demo = Demo.on
        val p = Auth.platform
        root.findViewById<TextView>(R.id.homeName).text = when {
            demo -> L.t("Prova")
            Auth.loggedIn -> Auth.displayName
            else -> L.t("Non collegato")
        }
        root.findViewById<TextView>(R.id.homePlatform).text =
            if (demo) L.t("Stai provando l'app senza account") else L.t("Collegato con ${Platform.label(p)} · tocca per le impostazioni")
        root.findViewById<TextView>(R.id.homeAvatar).apply {
            background = ContextCompat.getDrawable(activity, R.drawable.avatar)
            text = if (demo) "P" else Auth.displayName.take(1).uppercase().ifEmpty { "?" }
            backgroundTintList = ColorStateList.valueOf(
                if (demo) ContextCompat.getColor(activity, R.color.pb_purple) else Platform.color(p)
            )
            setTextColor(if (demo) ContextCompat.getColor(activity, R.color.pb_on_yellow) else Platform.onColor(p))
            // immagine del canale al posto dell'iniziale, appena scaricata
            if (!demo && Auth.loggedIn) Avatar.show(this, Auth.avatarUrl)
        }
    }

    private fun renderPlatforms() {
        val box = root.findViewById<LinearLayout>(R.id.homePlatforms)
        box.removeAllViews()
        for (p in Platform.ALL) {
            val mine = !Demo.on && Auth.loggedIn && Auth.platform == p
            box.addView(row(
                dotColor = Platform.color(p),
                title = Platform.label(p),
                value = if (mine) "Collegato" else L.t("Non collegato"),
                valueColor = if (mine) Color.parseColor("#9FE7C0") else ContextCompat.getColor(activity, R.color.pb_text_dim),
                hint = if (mine) "@${Auth.login}" else "",
            ))
        }
        box.addView(TextView(activity).apply {
            text = L.t("L'app usa la piattaforma con cui sei entrato. Per cambiarla esci e rientra con un'altra.")
            setTextColor(ContextCompat.getColor(activity, R.color.pb_text_dim))
            textSize = 12f
            setPadding(0, dp(6), 0, dp(6))
        })
    }

    // --- stato di PC, OBS e diretta -----------------------------------------------------------------

    private fun renderStatus() {
        val box = root.findViewById<LinearLayout>(R.id.homeStatus)
        box.removeAllViews()
        val ok = Color.parseColor("#3CDC8C")
        val off = Color.parseColor("#5A5A68")
        val live = ContextCompat.getColor(activity, R.color.pb_live)
        val dim = ContextCompat.getColor(activity, R.color.pb_text_dim)
        val text = ContextCompat.getColor(activity, R.color.pb_text)

        val online = if (Demo.on) true else obsOnline
        val pc = if (Demo.on) L.t("PC di prova") else pcName
        val pcValue = when (online) {
            null -> if (loading) "Controllo…" else "—"
            true -> pc.ifEmpty { "Collegato" }
            false -> L.t("Nessun PC collegato")
        }
        box.addView(row(if (online == true) ok else off, "PC", pcValue, if (online == true) text else dim, ""))
        box.addView(row(
            if (online == true) ok else off, "OBS",
            when (online) { null -> "—"; true -> L.t("Aperto col plugin"); false -> "Chiuso" },
            if (online == true) text else dim,
            if (online == false) L.t("Apri OBS sul PC con lo stesso account") else "",
        ))

        // Diretta: dal telefono (questa app) oppure da OBS
        val phoneLive = Live.phase == Live.Phase.LIVE || Live.phase == Live.Phase.RECONNECTING
        val obsLive = if (Demo.on) true else obsStreaming
        val (liveText, liveColor) = when {
            phoneLive -> L.t("In diretta dal telefono") to live
            obsLive -> L.t("In diretta da OBS") to live
            else -> L.t("Spenta") to dim
        }
        box.addView(row(if (phoneLive || obsLive) live else off, L.t("Diretta"), liveText, liveColor,
            if (obsRecording && !Demo.on) L.t("OBS sta anche registrando") else ""))
    }

    private fun load(force: Boolean = false) {
        if (Demo.on || !Auth.loggedIn) { renderStatus(); return }
        if (loading && !force) return
        loading = true
        if (obsOnline == null) renderStatus()
        Thread {
            var o: JSONObject? = null
            try {
                val token = Auth.accessToken()
                if (token != null) {
                    val url = "${Config.FILES_URL}/v1/regia/status?owner=" + URLEncoder.encode(Auth.userId, "UTF-8")
                    val r = Http.request("GET", url, mapOf("Authorization" to "Bearer $token"))
                    if (r.ok) o = JSONObject(r.body)
                }
            } catch (_: Exception) {
            }
            main.post {
                loading = false
                if (o != null) {
                    obsOnline = o.optBoolean("obs")
                    pcName = o.optString("active").ifEmpty { o.optJSONArray("pcs")?.optString(0).orEmpty() }
                    obsStreaming = o.optBoolean("streaming")
                    obsRecording = o.optBoolean("recording")
                }
                if (visible) renderStatus()
            }
        }.start()
    }

    // --- le tre funzioni --------------------------------------------------------------------------

    private fun buildTiles() {
        val box = root.findViewById<LinearLayout>(R.id.homeTiles)
        box.removeAllViews()
        val tiles = listOf(
            Triple("send", R.drawable.ic_nav_send, L.t("Invia al PC") to L.t("Schermo, fotocamera o microfono del telefono dentro OBS")),
            Triple("live", R.drawable.ic_nav_live, L.t("Diretta") to L.t("Vai in diretta dal telefono con chat e avvisi")),
            Triple("regia", R.drawable.ic_nav_regia, L.t("Regia") to L.t("Comanda OBS da lontano: scene, fonti, audio")),
        )
        for ((i, t) in tiles.withIndex()) {
            val (page, icon, texts) = t
            val tile = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                background = ContextCompat.getDrawable(activity, R.drawable.card22)
                setPadding(dp(12), dp(14), dp(12), dp(14))
                isClickable = true
                isFocusable = true
                foreground = android.util.TypedValue().let { tv ->
                    activity.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
                    ContextCompat.getDrawable(activity, tv.resourceId)
                }
                setOnClickListener { openPage(page) }
            }
            val iconBg = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(ContextCompat.getColor(activity, R.color.pb_purple))
            }
            tile.addView(ImageView(activity).apply {
                setImageResource(icon)
                imageTintList = ColorStateList.valueOf(ContextCompat.getColor(activity, R.color.pb_on_yellow))
                background = iconBg
                setPadding(dp(8), dp(8), dp(8), dp(8))
            }, LinearLayout.LayoutParams(dp(40), dp(40)))
            tile.addView(TextView(activity).apply {
                text = texts.first
                setTextColor(ContextCompat.getColor(activity, R.color.pb_text))
                textSize = 15f
                setTypeface(typeface, Typeface.BOLD)
                setPadding(0, dp(10), 0, 0)
                maxLines = 1
            })
            tile.addView(TextView(activity).apply {
                text = texts.second
                setTextColor(ContextCompat.getColor(activity, R.color.pb_text_dim))
                textSize = 12f
                setPadding(0, dp(4), 0, 0)
            })
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
            if (i > 0) lp.marginStart = dp(8)
            box.addView(tile, lp)
        }
    }

    // --- novità ---------------------------------------------------------------------------------

    private fun buildNews() {
        val box = root.findViewById<LinearLayout>(R.id.homeNews)
        box.removeAllViews()
        for ((i, n) in News.items.withIndex()) {
            box.addView(TextView(activity).apply {
                text = n.first
                setTextColor(ContextCompat.getColor(activity, R.color.pb_text))
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
                if (i > 0) setPadding(0, dp(12), 0, 0)
            })
            box.addView(TextView(activity).apply {
                text = n.second
                setTextColor(ContextCompat.getColor(activity, R.color.pb_text_dim))
                textSize = 13f
                setPadding(0, dp(3), 0, 0)
                setLineSpacing(0f, 1.15f)
            })
        }
    }

    // --- riga «pallino · titolo · valore» ---------------------------------------------------------

    private fun row(dotColor: Int, title: String, value: String, valueColor: Int, hint: String): View {
        val r = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(9), 0, dp(9))
        }
        r.addView(View(activity).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(dotColor) }
        }, LinearLayout.LayoutParams(dp(10), dp(10)).apply { marginEnd = dp(12) })
        val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(activity).apply {
            text = title
            setTextColor(ContextCompat.getColor(activity, R.color.pb_text))
            textSize = 15f
        })
        if (hint.isNotEmpty()) col.addView(TextView(activity).apply {
            text = hint
            setTextColor(ContextCompat.getColor(activity, R.color.pb_text_dim))
            textSize = 12f
            maxLines = 1
        })
        r.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(TextView(activity).apply {
            text = value
            setTextColor(valueColor)
            textSize = 14f
            maxLines = 1
            gravity = Gravity.END
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(8)
        })
        return r
    }
}

// Novità dell'app mostrate nella Home (le più recenti in alto)
object News {
    val items = listOf(
        L.t("Diretta su Kick") to L.t("Chi entra con Kick va in diretta dal telefono su Kick, con chat, avvisi (follow, sub, KICKs), titolo e categoria."),
        L.t("Entra con Twitch, Kick o YouTube") to L.t("Alla prima apertura scegli dove fai le dirette: l'app si adatta a quella piattaforma."),
        "Nuova Home" to L.t("Da qui vedi il tuo account, se il PC e OBS sono collegati e se sei in diretta, e vai subito alla funzione che ti serve."),
    )
}
