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
import android.view.View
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
import okhttp3.OkHttpClient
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
            "scenes" to "Cambiare scena",
            "audio" to "Audio (togliere e rimettere)",
            "sources" to "Mostrare e nascondere le fonti",
            "stream" to "Avviare e fermare la diretta",
            "record" to "Avviare e fermare la registrazione",
            "chat" to "Vedere la chat",
            "preview" to "Anteprima con audio (in arrivo)",
        )
        private const val MAX_CHAT = 250
    }

    private val main = Handler(Looper.getMainLooper())
    private val prefs = activity.getSharedPreferences("settings", AppCompatActivity.MODE_PRIVATE)
    private val client = OkHttpClient.Builder().pingInterval(20, TimeUnit.SECONDS).build()

    private val channelButton: MaterialButton = root.findViewById(R.id.regiaChannel)
    private val teamButton: MaterialButton = root.findViewById(R.id.regiaTeam)
    private val statusText: TextView = root.findViewById(R.id.regiaStatus)
    private val alertsText: TextView = root.findViewById(R.id.regiaAlerts)
    private val viewGroup: MaterialButtonToggleGroup = root.findViewById(R.id.regiaView)
    private val controlsScroll: View = root.findViewById(R.id.regiaControlsScroll)
    private val chatScroll: ScrollView = root.findViewById(R.id.regiaChatScroll)
    private val chatBox: LinearLayout = root.findViewById(R.id.regiaChat)
    private val feedScroll: View = root.findViewById(R.id.regiaFeedScroll)
    private val feedBox: LinearLayout = root.findViewById(R.id.regiaFeed)
    private var feedKey = ""
    private val liveRow: View = root.findViewById(R.id.regiaLiveRow)
    private val streamButton: MaterialButton = root.findViewById(R.id.regiaStream)
    private val recordButton: MaterialButton = root.findViewById(R.id.regiaRecord)
    private val scenesTitle: View = root.findViewById(R.id.regiaScenesTitle)
    private val scenesBox: ChipGroup = root.findViewById(R.id.regiaScenes)
    private val audioTitle: View = root.findViewById(R.id.regiaAudioTitle)
    private val audioBox: LinearLayout = root.findViewById(R.id.regiaAudio)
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
    private var chatStatus = ""

    private val chat = TwitchChat(::addChat) { s ->
        chatStatus = s
        render()
    }

    private val ticker = object : Runnable {
        override fun run() {
            renderStatus()
            main.postDelayed(this, 1000)
        }
    }

    init {
        channelButton.setOnClickListener { pickChannel() }
        teamButton.setOnClickListener { openTeam() }
        viewGroup.isSingleSelection = true
        viewGroup.isSelectionRequired = true
        viewGroup.check(
            when (prefs.getString("regiaView", "both")) {
                "controls" -> R.id.viewControls
                "chat" -> R.id.viewChat
                "feed" -> R.id.viewFeed
                else -> R.id.viewBoth
            }
        )
        viewGroup.addOnButtonCheckedListener { _, id, checked ->
            if (!checked) return@addOnButtonCheckedListener
            prefs.edit().putString(
                "regiaView", when (id) {
                    R.id.viewControls -> "controls"
                    R.id.viewChat -> "chat"
                    R.id.viewFeed -> "feed"
                    else -> "both"
                }
            ).apply()
            render()
        }
        streamButton.setOnClickListener {
            val on = !(state?.optBoolean("streaming") ?: false)
            confirm(if (on) "Avviare la diretta su OBS?" else "Fermare la diretta?", if (on) "Avvia" else "Ferma") {
                send(JSONObject().put("cmd", "stream").put("on", on))
            }
        }
        recordButton.setOnClickListener {
            val on = !(state?.optBoolean("recording") ?: false)
            confirm(if (on) "Avviare la registrazione su OBS?" else "Fermare la registrazione?", if (on) "Registra" else "Ferma") {
                send(JSONObject().put("cmd", "record").put("on", on))
            }
        }
        render()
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
        chat.stop()
        chatBox.removeAllViews()
        update()
    }

    // Collegati solo mentre la sezione è aperta e l'app è davanti (niente consumo inutile).
    private fun update() {
        val active = started && visible && Auth.loggedIn
        main.removeCallbacks(ticker)
        if (!active) {
            disconnect()
            chat.stop()
            render()
            return
        }
        main.post(ticker)
        if (channels.isEmpty()) loadChannels() else connect()
        render()
    }

    // --- canali --------------------------------------------------------------------------------

    private fun loadChannels(then: (() -> Unit)? = null) {
        if (loadingChannels) return
        loadingChannels = true
        statusText.text = "Carico i canali…"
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
                        error = "Elenco dei canali non disponibile (${res.status})."
                    }
                }
            } catch (e: Exception) {
                error = "Connessione non riuscita."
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

    private fun pickChannel() {
        if (!Auth.loggedIn) {
            toast("Prima accedi con Twitch (sezione «Invia al PC»).")
            return
        }
        loadChannels {
            if (channels.size <= 1) {
                toast("Per ora puoi comandare solo il tuo canale: chi ti aggiunge come regista compare qui.")
                return@loadChannels
            }
            val names = channels.map { if (it.own) "${it.name} (il mio canale)" else it.name }.toTypedArray()
            AlertDialog.Builder(activity)
                .setTitle("Quale canale vuoi comandare?")
                .setItems(names) { _, which -> selectChannel(channels[which]) }
                .show()
        }
    }

    private fun selectChannel(c: RegiaChannel) {
        if (c.ownerId == channel?.ownerId) return
        channel = c
        prefs.edit().putString("regiaOwner", c.ownerId).apply()
        disconnect()
        chat.stop()
        chatBox.removeAllViews()
        update()
    }

    // --- collegamento alla stanza -----------------------------------------------------------------

    private fun connect() {
        val c = channel ?: return
        if (socket != null || connecting) return
        connecting = true
        val gen = ++generation
        Thread {
            val token = Auth.accessToken()
            main.post {
                if (gen != generation) return@post
                connecting = false
                if (token == null) {
                    statusText.text = "Accesso scaduto: rientra con Twitch."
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
            statusText.text = "Non hai più il permesso di fare regia su questo canale."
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
                connected = true
                backoff = 2_000
                perms = m.optJSONObject("perms") ?: JSONObject()
                obsOnline = m.optBoolean("obs")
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
            }
            "result" -> {
                if (!m.optBoolean("ok", true)) toast("Comando non riuscito: ${m.optString("error")}")
                return
            }
            else -> return
        }
        render()
    }

    private fun send(cmd: JSONObject) {
        val s = socket
        if (s == null || !connected) {
            toast("La regia non è collegata.")
            return
        }
        if (!obsOnline) {
            toast("OBS non è collegato.")
            return
        }
        cmd.put("t", "cmd").put("id", nextId++)
        s.send(cmd.toString())
    }

    private fun can(p: String) = perms.optBoolean(p, false)

    // --- interfaccia ----------------------------------------------------------------------------

    private fun render() {
        val c = channel
        channelButton.text = when {
            !Auth.loggedIn -> "Accedi con Twitch"
            c == null -> "Canale"
            c.own -> "${c.name} (il mio canale) ▾"
            else -> "${c.name} ▾"
        }
        teamButton.visibility = if (c?.own == true) View.VISIBLE else View.GONE

        val mode = viewGroup.checkedButtonId
        val chatAllowed = c != null && (c.own || can("chat")) && c.login.isNotEmpty()
        val showFeed = mode == R.id.viewFeed
        val showControls = !showFeed && (mode != R.id.viewChat || !chatAllowed)
        val showChat = !showFeed && chatAllowed && mode != R.id.viewControls
        feedScroll.visibility = if (showFeed) View.VISIBLE else View.GONE
        controlsScroll.visibility = if (showControls) View.VISIBLE else View.GONE
        chatScroll.visibility = if (showChat) View.VISIBLE else View.GONE
        viewGroup.visibility = View.VISIBLE
        root.findViewById<View>(R.id.viewChat).visibility = if (chatAllowed) View.VISIBLE else View.GONE
        root.findViewById<View>(R.id.viewBoth).visibility = if (chatAllowed) View.VISIBLE else View.GONE
        if (showChat && started && visible && c != null) chat.start(c.login) else chat.stop()

        renderControls()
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
            t.text = "Nessun evento per ora (il feed si attiva da OBS: pannello «Feed Prime Broadcaster»)."
            t.setTextColor(ContextCompat.getColor(activity, R.color.pb_text_dim))
            feedBox.addView(t)
            return
        }
        val colors = mapOf(
            "follow" to ("Follow" to 0xFF9CC1FF.toInt()), "sub" to ("Sub" to 0xFFCBB2FF.toInt()),
            "gift" to ("Regalo" to 0xFFCBB2FF.toInt()), "bits" to ("Bit" to 0xFF7EE6F0.toInt()),
            "raid" to ("Raid" to 0xFFFFC27A.toInt()), "tip" to ("Donazione" to 0xFF8FF0B0.toInt()),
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
        if (!Auth.loggedIn) {
            statusText.text = "Accedi con Twitch per usare la regia."
            return
        }
        if (channel == null) return
        if (!connected) {
            statusText.setTextColor(Color.WHITE)
            statusText.text = "Collegamento alla regia…"
            return
        }
        if (!obsOnline || st == null) {
            statusText.setTextColor(ContextCompat.getColor(activity, R.color.pb_text_dim))
            statusText.text = "OBS non è collegato: sul PC apri OBS e lascia attiva «Regia dal telefono» nel pannello Prime Broadcaster."
            return
        }
        val passed = (System.currentTimeMillis() - stateAt) / 1000
        val parts = mutableListOf<String>()
        if (st.optBoolean("streaming")) parts += "● LIVE ${clock(st.optLong("streamSecs") + passed)}"
        else parts += "Non in diretta"
        if (st.optBoolean("recording")) parts += "● REC ${clock(st.optLong("recordSecs") + passed)}"
        val dropped = st.optDouble("dropped", 0.0)
        if (st.optBoolean("streaming") && dropped >= 0.5) parts += "frame persi ${"%.1f".format(dropped)}%"
        val fps = st.optDouble("fps", 0.0)
        if (fps > 0 && fps < 25) parts += "${fps.toInt()} fps"
        if (chatStatus.isNotEmpty() && chatScroll.visibility == View.VISIBLE && !chatStatus.startsWith("Chat di")) parts += chatStatus
        statusText.text = parts.joinToString("   ")
        statusText.setTextColor(
            ContextCompat.getColor(activity, if (st.optBoolean("streaming")) R.color.pb_live else R.color.pb_text)
        )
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
        recordButton.visibility = if (can("record")) View.VISIBLE else View.GONE
        if (st != null) {
            val live = st.optBoolean("streaming")
            streamButton.text = if (live) "Ferma diretta" else "Avvia diretta"
            streamButton.setBackgroundColor(ContextCompat.getColor(activity, if (live) R.color.pb_live else R.color.pb_purple))
            recordButton.text = if (st.optBoolean("recording")) "Ferma registrazione" else "Registra"
        }

        val scenes = st?.optJSONArray("scenes") ?: JSONArray()
        val audio = st?.optJSONArray("audio") ?: JSONArray()
        val items = st?.optJSONArray("items") ?: JSONArray()
        val current = st?.optString("current").orEmpty()

        scenesTitle.visibility = if (ready && can("scenes")) View.VISIBLE else View.GONE
        scenesBox.visibility = scenesTitle.visibility
        audioTitle.visibility = if (ready && can("audio") && audio.length() > 0) View.VISIBLE else View.GONE
        audioBox.visibility = audioTitle.visibility
        itemsTitle.visibility = if (ready && can("sources") && items.length() > 0) View.VISIBLE else View.GONE
        itemsBox.visibility = itemsTitle.visibility
        if (!ready) return

        // Si ricostruisce solo se cambiano le liste; altrimenti si aggiornano gli interruttori.
        val key = StringBuilder()
        for (i in 0 until scenes.length()) key.append(scenes.optString(i)).append('\u0001')
        key.append('\u0002')
        for (i in 0 until audio.length()) key.append(audio.optJSONObject(i)?.optString("name")).append('\u0001')
        key.append('\u0002').append(current)
        for (i in 0 until items.length()) key.append(items.optJSONObject(i)?.optLong("id")).append('\u0001')
        if (key.toString() != structureKey) {
            structureKey = key.toString()
            buildScenes(scenes)
            buildAudio(audio)
            buildItems(items, current)
        }
        for (i in 0 until scenesBox.childCount) {
            val chip = scenesBox.getChildAt(i) as Chip
            chip.isChecked = chip.tag == current
        }
        for (i in 0 until minOf(audioBox.childCount, audio.length())) {
            val row = audioBox.getChildAt(i) as LinearLayout
            val a = audio.getJSONObject(i)
            val sw = row.getChildAt(1) as MaterialSwitch
            sw.tag = null
            sw.isChecked = !a.optBoolean("muted")
            sw.tag = a.optString("name")
            (row.getChildAt(0) as TextView).text = audioLabel(a)
        }
        for (i in 0 until minOf(itemsBox.childCount, items.length())) {
            val row = itemsBox.getChildAt(i) as LinearLayout
            val sw = row.getChildAt(1) as MaterialSwitch
            val it = items.getJSONObject(i)
            sw.tag = null
            sw.isChecked = it.optBoolean("visible")
            sw.tag = it.optLong("id")
        }
    }

    private fun buildScenes(scenes: JSONArray) {
        scenesBox.removeAllViews()
        for (i in 0 until scenes.length()) {
            val name = scenes.optString(i)
            val chip = Chip(activity)
            chip.text = name
            chip.tag = name
            chip.isCheckable = true
            chip.isCheckedIconVisible = false
            chip.textSize = 16f
            chip.chipMinHeight = dp(44).toFloat()
            chip.setOnClickListener {
                // Torna com'era finché OBS non conferma il cambio (così si vede la scena vera)
                chip.isChecked = chip.tag == state?.optString("current")
                send(JSONObject().put("cmd", "scene").put("name", name))
            }
            scenesBox.addView(chip)
        }
    }

    private fun audioLabel(a: JSONObject): String {
        val db = a.optDouble("db", 0.0)
        val vol = if (db <= -99) "-∞ dB" else "${"%.1f".format(db)} dB"
        return if (a.optBoolean("muted")) "${a.optString("name")}  ·  muto" else "${a.optString("name")}  ·  $vol"
    }

    private fun buildAudio(audio: JSONArray) {
        audioBox.removeAllViews()
        for (i in 0 until audio.length()) {
            val a = audio.getJSONObject(i)
            audioBox.addView(row(audioLabel(a), !a.optBoolean("muted"), a.optString("name")) { sw, on ->
                val name = sw.tag as? String ?: return@row
                send(JSONObject().put("cmd", "mute").put("source", name).put("muted", !on))
            })
        }
    }

    private fun buildItems(items: JSONArray, scene: String) {
        itemsBox.removeAllViews()
        for (i in 0 until items.length()) {
            val it = items.getJSONObject(i)
            itemsBox.addView(row(it.optString("name"), it.optBoolean("visible"), it.optLong("id")) { sw, on ->
                val id = sw.tag as? Long ?: return@row
                send(JSONObject().put("cmd", "item").put("scene", scene).put("id", id).put("visible", on))
            })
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
        t.textSize = 15f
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

    // --- chat ----------------------------------------------------------------------------------

    private fun addChat(line: ChatLine) {
        val tv = TextView(activity)
        tv.textSize = 14f
        tv.setTextColor(ContextCompat.getColor(activity, R.color.pb_text))
        val sb = SpannableStringBuilder()
        if (line.event != null && line.event != "highlight") {
            val icon = when (line.event) {
                "bits" -> "💎 "
                "sub", "resub" -> "⭐ "
                "subgift" -> "🎁 "
                "raid" -> "🚀 "
                "announcement" -> "📣 "
                else -> "ℹ️ "
            }
            val start = sb.length
            sb.append(icon).append(line.system ?: "")
            sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (line.text.isNotEmpty()) sb.append("\n")
            tv.setBackgroundColor(
                when (line.event) {
                    "notice" -> Color.TRANSPARENT
                    "raid" -> 0x553A7BFF
                    "bits" -> 0x5500B8D4
                    else -> 0x559146FF
                }
            )
            tv.setPadding(dp(6), dp(4), dp(6), dp(4))
        }
        if (line.text.isNotEmpty()) {
            if (line.name.isNotEmpty()) {
                val start = sb.length
                sb.append(line.name).append(": ")
                sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                val color = try {
                    if (!line.color.isNullOrEmpty()) Color.parseColor(line.color) else 0xFFB57BFF.toInt()
                } catch (_: Exception) {
                    0xFFB57BFF.toInt()
                }
                sb.setSpan(ForegroundColorSpan(color), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            sb.append(line.text)
        }
        if (line.event == "highlight") tv.setBackgroundColor(0x339146FF)
        tv.text = sb
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.bottomMargin = dp(3)
        // Si scorre in fondo da solo solo se si era già in fondo (per leggere con calma i vecchi messaggi)
        val atBottom = chatScroll.scrollY + chatScroll.height >= chatBox.height - dp(40)
        chatBox.addView(tv, lp)
        while (chatBox.childCount > MAX_CHAT) chatBox.removeViewAt(0)
        if (atBottom) chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
    }

    // --- registi (solo per il proprio canale) ------------------------------------------------------

    private fun openTeam() {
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
                    else if (res.status == 404) main.post { toast("Manca la tabella dei registi su Supabase.") }
                }
            } catch (_: Exception) {
            }
            main.post {
                val list = rows
                if (list == null) {
                    toast("Elenco dei registi non disponibile.")
                    return@post
                }
                val names = (0 until list.length()).map { i ->
                    val o = list.getJSONObject(i)
                    val p = o.optJSONObject("perms") ?: JSONObject()
                    val count = PERMS.count { p.optBoolean(it.first) }
                    "${o.optString("member_login")}  ($count permessi)"
                }.toTypedArray()
                val b = AlertDialog.Builder(activity)
                    .setTitle("Registi del tuo canale")
                    .setPositiveButton("Aggiungi regista") { _, _ -> editMember(null, JSONObject()) }
                    .setNegativeButton("Chiudi", null)
                if (names.isEmpty()) b.setMessage("Nessuno per ora. Aggiungi un moderatore con il suo nome Twitch e scegli cosa può fare.")
                else b.setItems(names) { _, which ->
                    val o = list.getJSONObject(which)
                    editMember(o.optString("member_login"), o.optJSONObject("perms") ?: JSONObject())
                }
                b.show()
            }
        }.start()
    }

    private fun editMember(login: String?, current: JSONObject) {
        val box = LinearLayout(activity)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(20), dp(8), dp(20), 0)
        val input = EditText(activity)
        input.hint = "Nome Twitch (es. polterguys)"
        input.isSingleLine = true
        if (login != null) {
            input.setText(login)
            input.isEnabled = false
        }
        box.addView(input)
        val checks = PERMS.map { (key, label) ->
            val cb = CheckBox(activity)
            cb.text = label
            // L'anteprima con audio arriva nella prossima fase, ma si può già concedere.
            cb.isChecked = if (login == null) key == "scenes" || key == "chat" || key == "audio" else current.optBoolean(key)
            box.addView(cb)
            key to cb
        }
        val scroll = ScrollView(activity)
        scroll.addView(box)
        val b = AlertDialog.Builder(activity)
            .setTitle(if (login == null) "Nuovo regista" else "Permessi di $login")
            .setView(scroll)
            .setPositiveButton("Salva") { _, _ ->
                val l = input.text.toString().trim().removePrefix("@").lowercase()
                if (!l.matches(Regex("[a-z0-9_]{2,25}"))) {
                    toast("Nome Twitch non valido.")
                    return@setPositiveButton
                }
                if (l == Auth.login) {
                    toast("Il tuo canale lo comandi già tu.")
                    return@setPositiveButton
                }
                val p = JSONObject()
                for ((key, cb) in checks) p.put(key, cb.isChecked)
                saveMember(l, p)
            }
            .setNegativeButton("Annulla", null)
        if (login != null) b.setNeutralButton("Rimuovi") { _, _ ->
            confirm("Togliere a $login la regia del tuo canale?", "Rimuovi") { removeMember(login) }
        }
        b.show()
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
                    ).ok
                }
            } catch (_: Exception) {
                false
            }
            main.post {
                toast(if (ok) "Fatto: $login ora può fare regia (gli basta entrare nell'app con il suo Twitch)." else "Salvataggio non riuscito.")
            }
        }.start()
    }

    private fun removeMember(login: String) {
        Thread {
            val ok = try {
                val token = Auth.accessToken()
                token != null && Http.request(
                    "DELETE",
                    "${Config.SUPABASE_URL}/rest/v1/regia_access?owner_id=eq.${enc(Auth.userId)}&member_login=eq.${enc(login)}",
                    Http.supabaseHeaders(token)
                ).ok
            } catch (_: Exception) {
                false
            }
            main.post { toast(if (ok) "$login rimosso." else "Rimozione non riuscita.") }
        }.start()
    }

    // --- varie ---------------------------------------------------------------------------------

    private fun confirm(message: String, yes: String, action: () -> Unit) {
        AlertDialog.Builder(activity)
            .setMessage(message)
            .setPositiveButton(yes) { _, _ -> action() }
            .setNegativeButton("Annulla", null)
            .show()
    }

    private fun toast(s: String) = Toast.makeText(activity, s, Toast.LENGTH_LONG).show()
    private fun dp(v: Int) = (v * activity.resources.displayMetrics.density).toInt()
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
}
