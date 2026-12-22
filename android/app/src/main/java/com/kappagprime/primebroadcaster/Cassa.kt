package com.kappagprime.primebroadcaster

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.concurrent.TimeUnit

// «Alert dalla cassa»: quando arriva una donazione, dei bit, una sub, un raid... il telefono lo legge a voce
// (voci del telefono, gratis) e, se chi dona mette un link di YouTube, fa partire il video.
// Il suono esce dall'audio del telefono: cassa Bluetooth, cavo o altoparlante. Non va nella diretta.
// Il video di YouTube si vede sempre (regole di YouTube) in un riquadro sopra la schermata, col tasto «Salta».
object Cassa {
    private const val TAG = "PB-Cassa"
    const val TIP = "tip"
    const val BITS = "bits"
    const val SUB = "sub"
    const val GIFT = "subgift"
    const val RAID = "raid"
    const val FOLLOW = "follow"
    val KINDS = listOf(TIP, BITS, SUB, GIFT, RAID, FOLLOW)

    // I segnaposto che si possono mettere nel testo letto, per ogni alert
    fun tags(kind: String) = when (kind) {
        TIP -> listOf("Nome", "Cifra", "Messaggio")
        BITS -> listOf("Nome", "Bit", "Messaggio")
        SUB -> listOf("Nome", "Mesi", "Messaggio")
        GIFT -> listOf("Nome", "Sub")
        RAID -> listOf("Nome", "Spettatori")
        else -> listOf("Nome")
    }

    class Rule(var on: Boolean, var min: Double, var text: String, var voice: String)

    private fun defaults(kind: String) = when (kind) {
        TIP -> Rule(true, 2.0, "[Nome] ha donato [Cifra]: [Messaggio]", "")
        BITS -> Rule(true, 100.0, "[Nome] ha mandato [Bit] bit: [Messaggio]", "")
        SUB -> Rule(true, 0.0, "[Nome] si è abbonato! [Messaggio]", "")
        GIFT -> Rule(true, 1.0, "[Nome] ha regalato [Sub] sub", "")
        RAID -> Rule(true, 10.0, "Raid di [Nome] con [Spettatori] spettatori", "")
        else -> Rule(false, 0.0, "[Nome] ti segue", "")
    }

    // ---------------------------------------------------------------- impostazioni (salvate sul telefono)
    var on = false
    var volume = 70
    val rules = HashMap<String, Rule>()
    var ytOn = true
    var ytMin = 5.0
    var ytMaxSec = 60
    var slToken = "" // Streamlabs: «Socket API token», resta solo sul telefono
    private var loaded = false

    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        val p = ctx.getSharedPreferences("pb", Context.MODE_PRIVATE)
        val j = try { JSONObject(p.getString("cassa", "{}")!!) } catch (_: Exception) { JSONObject() }
        on = j.optBoolean("on", false)
        volume = j.optInt("vol", 70).coerceIn(0, 100)
        ytOn = j.optBoolean("yt", true)
        ytMin = j.optDouble("ytMin", 5.0)
        ytMaxSec = j.optInt("ytMax", 60).coerceIn(10, 600)
        slToken = j.optString("sl")
        val r = j.optJSONObject("rules") ?: JSONObject()
        for (k in KINDS) {
            val d = defaults(k)
            val o = r.optJSONObject(k)
            rules[k] = if (o == null) d else Rule(o.optBoolean("on", d.on), o.optDouble("min", d.min),
                o.optString("text", d.text), o.optString("voice"))
        }
    }

    fun save(ctx: Context) {
        val r = JSONObject()
        for ((k, v) in rules) r.put(k, JSONObject().put("on", v.on).put("min", v.min).put("text", v.text).put("voice", v.voice))
        val j = JSONObject().put("on", on).put("vol", volume).put("yt", ytOn).put("ytMin", ytMin).put("ytMax", ytMaxSec)
            .put("sl", slToken).put("rules", r)
        ctx.getSharedPreferences("pb", Context.MODE_PRIVATE).edit().putString("cassa", j.toString()).apply()
    }

    fun rule(kind: String): Rule = rules[kind] ?: defaults(kind).also { rules[kind] = it }

    // ---------------------------------------------------------------- testi
    fun money(amount: Double, currency: String): String {
        val cur = currency.ifEmpty { "EUR" }
        return try {
            val f = java.text.NumberFormat.getCurrencyInstance(Locale.ITALY)
            f.currency = java.util.Currency.getInstance(cur.uppercase())
            f.format(amount)
        } catch (_: Exception) {
            String.format(Locale.ITALY, "%.2f %s", amount, cur)
        }
    }

    // Come si legge a voce una cifra: «5 euro», «5 euro e 50»
    private fun spokenMoney(amount: Double, currency: String): String {
        val cents = Math.round(amount * 100) % 100
        val whole = Math.floor(amount).toLong()
        val name = when (currency.uppercase().ifEmpty { "EUR" }) {
            "EUR" -> "euro"
            "USD" -> if (whole == 1L) "dollaro" else "dollari"
            "GBP" -> if (whole == 1L) "sterlina" else "sterline"
            "CHF" -> "franchi svizzeri"
            else -> currency
        }
        return if (cents == 0L) "$whole $name" else "$whole $name e $cents"
    }

    private val urlRe = Regex("""(https?://\S+|www\.\S+|\b\S+\.(com|it|net|org|tv|be)/\S*)""", RegexOption.IGNORE_CASE)
    private fun cleanMessage(m: String) = urlRe.replace(m, " ").replace(Regex("\\s+"), " ").trim().take(220)

    fun fill(template: String, values: Map<String, String>): String {
        var t = template
        for ((k, v) in values) t = t.replace("[$k]", v)
        t = t.replace(Regex("\\[[A-Za-zà-ù]+]"), "")
        // niente «Mario ha donato 5 euro:» con i due punti finali se il messaggio è vuoto
        return t.replace(Regex("\\s+"), " ").trim().trimEnd(':', ',', '-', '–', ' ').trim()
    }

    fun sample(kind: String): Map<String, String> = mapOf(
        "Nome" to "Mario", "Cifra" to spokenMoney(5.0, "EUR"), "Messaggio" to L.t("ciao a tutti!"),
        "Bit" to "500", "Mesi" to "6", "Sub" to "5", "Spettatori" to "25")

    // ---------------------------------------------------------------- voci del telefono (gratis)
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val pending = ArrayList<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    private var app: Context? = null

    private fun ensureTts(ctx: Context, then: () -> Unit) {
        app = ctx.applicationContext
        if (ttsReady) { then(); return }
        pending += then
        if (tts != null) return
        tts = TextToSpeech(ctx.applicationContext) { status ->
            main.post {
                ttsReady = status == TextToSpeech.SUCCESS
                if (ttsReady) {
                    tts?.language = Locale.ITALIAN
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(id: String?) {}
                        override fun onDone(id: String?) { main.post { if (id == "pb") next() } }
                        @Deprecated("") override fun onError(id: String?) { main.post { if (id == "pb") next() } }
                        override fun onStop(id: String?, interrupted: Boolean) { main.post { if (id == "pb") next() } }
                    })
                } else Log.w(TAG, "voce del telefono non disponibile ($status)")
                val todo = ArrayList(pending)
                pending.clear()
                if (ttsReady) todo.forEach { it() }
                else {
                    // si riproverà al prossimo avviso; intanto la coda va avanti (i video di YouTube non servono la voce)
                    try { tts?.shutdown() } catch (_: Exception) {}
                    tts = null
                    if (busy && video == null) next()
                }
            }
        }
    }

    // Voci in italiano installate sul telefono (prima quelle che funzionano anche senza internet)
    fun voices(ctx: Context, done: (List<Voice>) -> Unit) = ensureTts(ctx) {
        val list = try { tts?.voices?.toList() ?: emptyList() } catch (_: Exception) { emptyList() }
        val lang = Locale.getDefault().language
        done(list.filter { it.locale.language == lang || it.locale.language == "it" }
            .filter { !it.features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) }
            .sortedWith(compareBy({ it.isNetworkConnectionRequired }, { it.name })))
    }

    fun voiceLabel(ctx: Context, name: String, all: List<Voice>): String {
        val i = all.indexOfFirst { it.name == name }
        val lang = Locale.getDefault().getDisplayLanguage(Locale.getDefault()).replaceFirstChar { it.uppercase() }
        return if (i < 0) L.t("$lang · voce 1") else L.t("$lang · voce ${i + 1}")
    }

    private fun say(text: String, voice: String) {
        val t = tts ?: return next()
        val v = try { t.voices?.firstOrNull { it.name == voice } } catch (_: Exception) { null }
        if (v != null) t.voice = v else t.language = Locale.getDefault()
        val params = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume / 100f) }
        // se la voce rifiuta il testo non arriva nessun «finito»: si passa avanti, se no la coda si fermava lì
        if (t.speak(text, TextToSpeech.QUEUE_FLUSH, params, "pb") != TextToSpeech.SUCCESS) main.post { next() }
    }

    // «▶ Prova» nelle impostazioni: legge subito, senza passare dalla coda
    fun tryVoice(ctx: Context, kind: String, template: String, voice: String) = ensureTts(ctx) {
        val t = tts ?: return@ensureTts
        val v = try { t.voices?.firstOrNull { it.name == voice } } catch (_: Exception) { null }
        if (v != null) t.voice = v else t.language = Locale.getDefault()
        val params = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume / 100f) }
        t.speak(fill(template, sample(kind)), TextToSpeech.QUEUE_FLUSH, params, "prova")
    }

    // ---------------------------------------------------------------- coda
    private sealed class Item {
        class Speak(val text: String, val voice: String) : Item()
        class Video(val id: String, val start: Int, val who: String, val badge: String) : Item()
    }
    private val queue = ArrayDeque<Item>()
    private var busy = false

    private fun enqueue(items: List<Item>) {
        if (items.isEmpty()) return
        queue.addAll(items)
        if (!busy) next()
    }

    private fun next() {
        video?.close()
        video = null
        val it = queue.removeFirstOrNull()
        if (it == null) { busy = false; return }
        busy = true
        when (it) {
            is Item.Speak -> {
                val ctx = app ?: return next()
                ensureTts(ctx) { say(it.text, it.voice) }
            }
            is Item.Video -> {
                val act = host?.get()
                if (act == null || act.isFinishing) { next(); return }
                video = VideoCard(act, it).also { v -> v.show() }
            }
        }
    }

    // «Salta»: ferma quello che sta suonando e passa al prossimo
    fun skip() {
        if (video != null) { video?.close(); video = null; next(); return }
        try { tts?.stop() } catch (_: Exception) {}
    }

    // ---------------------------------------------------------------- eventi in arrivo
    private val ytRe = Regex("""(?:youtube\.com/(?:watch\?(?:\S*&)?v=|shorts/|live/|embed/)|youtu\.be/)([A-Za-z0-9_-]{11})(?:\S*?[?&]t=(\d+))?""",
        RegexOption.IGNORE_CASE)
    private val seen = LinkedHashSet<String>()

    // Donazioni (StreamElements, Streamlabs, Super Chat di YouTube)
    fun onDonation(name: String, amount: Double, currency: String, message: String, id: String = "") {
        if (!on) return
        if (id.isNotEmpty()) {
            if (!seen.add(id)) return
            if (seen.size > 200) seen.remove(seen.first())
        }
        val r = rule(TIP)
        val items = ArrayList<Item>()
        if (r.on && amount >= r.min)
            items += Item.Speak(fill(r.text, mapOf("Nome" to name, "Cifra" to spokenMoney(amount, currency),
                "Messaggio" to cleanMessage(message))), r.voice)
        val m = ytRe.find(message)
        if (ytOn && m != null && amount >= ytMin)
            items += Item.Video(m.groupValues[1], m.groupValues[2].toIntOrNull() ?: 0, name, "💶 $name · ${money(amount, currency)}")
        enqueue(items)
    }

    // Eventi della piattaforma (Twitch, Kick, YouTube): arrivano insieme agli avvisi a schermo
    fun onAlert(a: LiveAlert) {
        if (!on) return
        when {
            // Super Chat di YouTube: hanno una valuta, contano come donazioni
            a.kind == "bits" && a.currency.isNotEmpty() -> onDonation(a.name, a.amount, a.currency, a.message)
            a.kind == "bits" || a.kind == "kicks" -> {
                val r = rule(BITS)
                if (r.on && a.amount >= r.min)
                    enqueue(listOf(Item.Speak(fill(r.text, mapOf("Nome" to a.name, "Bit" to a.amount.toLong().toString(),
                        "Messaggio" to cleanMessage(a.message))), r.voice)))
            }
            a.kind == "sub" || a.kind == "resub" -> {
                val r = rule(SUB)
                if (r.on) enqueue(listOf(Item.Speak(fill(r.text, mapOf("Nome" to a.name,
                    "Mesi" to a.count.coerceAtLeast(1).toString(), "Messaggio" to cleanMessage(a.message))), r.voice)))
            }
            a.kind == "subgift" -> {
                val r = rule(GIFT)
                val n = a.count.coerceAtLeast(1)
                if (r.on && n >= r.min) enqueue(listOf(Item.Speak(fill(r.text, mapOf("Nome" to a.name, "Sub" to n.toString())), r.voice)))
            }
            a.kind == "raid" -> {
                val r = rule(RAID)
                if (r.on && a.count >= r.min)
                    enqueue(listOf(Item.Speak(fill(r.text, mapOf("Nome" to a.name, "Spettatori" to a.count.toString())), r.voice)))
            }
            a.kind == "follow" -> {
                val r = rule(FOLLOW)
                if (r.on) enqueue(listOf(Item.Speak(fill(r.text, mapOf("Nome" to a.name)), r.voice)))
            }
        }
    }

    // ---------------------------------------------------------------- dove si vede il video
    private var host: WeakReference<Activity>? = null
    private var video: VideoCard? = null
    fun attach(a: Activity) { host = WeakReference(a); app = a.applicationContext }
    fun detach(a: Activity) {
        if (host?.get() === a) {
            host = null
            // senza schermata il video non si può vedere: si salta (le regole di YouTube vogliono il video visibile)
            if (video != null) skip()
        }
    }

    // ---------------------------------------------------------------- collegamenti (attivi durante la diretta)
    private val client = Http.base.newBuilder().readTimeout(0, TimeUnit.MILLISECONDS).pingInterval(25, TimeUnit.SECONDS).build()
    private var se: SocketIo? = null
    private var sl: SocketIo? = null
    @Volatile var seOnline = false
        private set
    @Volatile var slOnline = false
        private set
    var onStatus: (() -> Unit)? = null
    private var started = false
    private var seConnecting = false

    fun start(ctx: Context) {
        load(ctx)
        app = ctx.applicationContext
        started = true
        refreshSources()
    }

    fun stop() {
        started = false
        se?.close(); se = null
        sl?.close(); sl = null
        seOnline = false; slOnline = false
        queue.clear()
        if (video != null) { video?.close(); video = null }
        try { tts?.stop() } catch (_: Exception) {}
        busy = false
    }

    // Si ricollega quando cambiano le impostazioni (accesa/spenta, Streamlabs collegato...)
    fun refreshSources() {
        if (!started || !on) {
            se?.close(); se = null; sl?.close(); sl = null
            seOnline = false; slOnline = false
            main.post { onStatus?.invoke() }
            return
        }
        if (se == null && !seConnecting) {
            seConnecting = true
            Thread {
            val token = seToken()
            main.post {
                seConnecting = false
                if (token.isEmpty() || !started || !on || se != null) return@post
                se = SocketIo("wss://realtime.streamelements.com/socket.io/?cluster=main&EIO=3&transport=websocket",
                    onOpen = { s -> s.emit("authenticate", JSONObject().put("method", "jwt").put("token", token)) },
                    onEvent = { name, data ->
                        when (name) {
                            "authenticated" -> { seOnline = true; onStatus?.invoke() }
                            "unauthorized" -> { seOnline = false; onStatus?.invoke() }
                            "event" -> seEvent(data as? JSONObject)
                        }
                    },
                    onLost = { seOnline = false; onStatus?.invoke() })
            }
            }.start()
        }
        if (sl == null && slToken.isNotEmpty()) {
            sl = SocketIo("wss://sockets.streamlabs.com/socket.io/?token=${slToken}&EIO=3&transport=websocket",
                onOpen = { slOnline = true; onStatus?.invoke() },
                onEvent = { name, data -> if (name == "event") slEvent(data as? JSONObject) },
                onLost = { slOnline = false; onStatus?.invoke() })
        } else if (sl != null && slToken.isEmpty()) {
            sl?.close(); sl = null; slOnline = false
        }
    }

    // Il collegamento a StreamElements è lo stesso del plugin (salvato nell'account)
    @Volatile private var seCache: String? = null
    fun seToken(force: Boolean = false): String {
        if (!force) seCache?.let { return it }
        val tok = Auth.accessToken() ?: return ""
        return try {
            val r = Http.request("GET", "${Config.FILES_URL}/v1/secret/se", mapOf("Authorization" to "Bearer $tok"))
            val v = if (r.ok) JSONObject(r.body).optString("value") else ""
            seCache = v
            v
        } catch (_: Exception) { "" }
    }
    fun setSeCache(v: String) { seCache = v; se?.close(); se = null; refreshSources() }

    private fun seEvent(o: JSONObject?) {
        if (o == null || o.optString("type") != "tip") return
        val d = o.optJSONObject("data") ?: return
        onDonation(d.optString("displayName").ifEmpty { d.optString("username") }, d.optDouble("amount", 0.0),
            d.optString("currency", "EUR"), htmlDecode(d.optString("message")), "se-" + o.optString("_id"))
    }

    private fun slEvent(o: JSONObject?) {
        if (o == null || o.optString("type") != "donation") return
        val list = o.optJSONArray("message") ?: return
        for (i in 0 until list.length()) {
            val d = list.optJSONObject(i) ?: continue
            val amount = d.optString("amount").replace(",", ".").toDoubleOrNull() ?: d.optDouble("amount", 0.0)
            onDonation(d.optString("from").ifEmpty { d.optString("name") }, amount, d.optString("currency", "EUR"),
                htmlDecode(d.optString("message")), "sl-" + d.optString("id", d.optString("_id")))
        }
    }

    private fun htmlDecode(s: String) = android.text.Html.fromHtml(s, android.text.Html.FROM_HTML_MODE_LEGACY).toString()

    // socket.io (versione 2, quella di StreamElements e Streamlabs) sopra un WebSocket
    private class SocketIo(
        private val url: String,
        val onOpen: (SocketIo) -> Unit,
        val onEvent: (String, Any?) -> Unit,
        val onLost: () -> Unit,
    ) {
        private var ws: WebSocket? = null
        private var gen = 0
        private var closed = false
        private var backoff = 3_000L
        private val h = Handler(Looper.getMainLooper())
        private val ping = object : Runnable {
            override fun run() { ws?.send("2"); h.postDelayed(this, 20_000) }
        }
        init { open() }

        private fun open() {
            val g = ++gen
            ws = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    h.post {
                        if (g != gen || closed) return@post
                        when {
                            text.startsWith("40") -> {
                                backoff = 3_000L
                                h.removeCallbacks(ping); h.postDelayed(ping, 20_000)
                                onOpen(this@SocketIo)
                            }
                            text.startsWith("42") -> try {
                                val arr = JSONArray(text.substring(2))
                                onEvent(arr.optString(0), arr.opt(1))
                            } catch (e: Exception) { Log.w(TAG, "evento non valido: ${e.message}") }
                            text.startsWith("41") -> lost(g)
                        }
                    }
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { h.post { lost(g) } }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { h.post { lost(g) } }
            })
        }

        private fun lost(g: Int) {
            if (g != gen || closed) return
            gen++
            h.removeCallbacks(ping)
            try { ws?.cancel() } catch (_: Exception) {}
            onLost()
            val wait = backoff
            backoff = (backoff * 2).coerceAtMost(60_000)
            h.postDelayed({ if (!closed) open() }, wait)
        }

        fun emit(name: String, data: Any) { ws?.send("42" + JSONArray().put(name).put(data).toString()) }

        fun close() {
            closed = true
            gen++
            h.removeCallbacksAndMessages(null)
            try { ws?.close(1000, null) } catch (_: Exception) {}
            ws = null
        }
    }

    // ---------------------------------------------------------------- riquadro del video (come la bozza)
    @SuppressLint("SetJavaScriptEnabled", "ViewConstructor")
    private class VideoCard(private val act: Activity, private val item: Item.Video) {
        private val d = act.resources.displayMetrics.density
        private fun px(v: Float) = (v * d).toInt()
        private val root = act.findViewById<ViewGroup>(android.R.id.content)
        private val card = LinearLayout(act)
        private val web = WebView(act)
        private val title = TextView(act)
        private val bar = View(act)
        private val barBg = FrameLayout(act)
        private val time = TextView(act)
        private var started = false
        private var done = false
        private var played = 0.0
        private val h = Handler(Looper.getMainLooper())
        private val limit = Runnable { finish() }
        private val noStart = Runnable { if (!started) finish() }

        private fun round(color: Int, r: Float, stroke: Int = 0) = GradientDrawable().apply {
            cornerRadius = r * d; setColor(color); if (stroke != 0) setStroke(px(1f), stroke)
        }

        fun show() {
            val inter = androidx.core.content.res.ResourcesCompat.getFont(act, R.font.inter_regular)
            val interMed = androidx.core.content.res.ResourcesCompat.getFont(act, R.font.inter_semibold)
            val interBold = androidx.core.content.res.ResourcesCompat.getFont(act, R.font.inter_bold)
            card.orientation = LinearLayout.VERTICAL
            card.background = round(0xB80A0A0F.toInt(), 18f, 0x29FFFFFF)
            card.clipToOutline = true
            card.elevation = px(10f).toFloat()

            // video: almeno 200×200 come chiede YouTube
            val box = FrameLayout(act)
            web.settings.javaScriptEnabled = true
            web.settings.mediaPlaybackRequiresUserGesture = false
            web.settings.domStorageEnabled = true
            web.setBackgroundColor(Color.BLACK)
            web.webChromeClient = WebChromeClient()
            web.addJavascriptInterface(Bridge(), "PB")
            web.loadUrl("${Config.FILES_URL}/v1/yt?v=${item.id}&t=${item.start}")
            box.addView(web, FrameLayout.LayoutParams(-1, -1))
            box.addView(TextView(act).apply {
                text = item.badge
                textSize = 11f
                typeface = interBold
                setTextColor(0xFF14110A.toInt())
                background = round(0xFFFFC83D.toInt(), 999f)
                setPadding(px(8f), px(4f), px(8f), px(4f))
                includeFontPadding = false
            }, FrameLayout.LayoutParams(-2, -2).apply { leftMargin = px(10f); topMargin = px(10f) })
            card.addView(box, LinearLayout.LayoutParams(-1, px(200f)))

            val row = LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(px(12f), px(10f), px(12f), px(10f))
            }
            val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
            title.apply {
                text = L.t("Il video che ha mandato ${item.who}")
                textSize = 12.5f
                typeface = interMed
                setTextColor(0xFFF4F4F7.toInt())
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                includeFontPadding = false
            }
            col.addView(title)
            barBg.background = round(0x1FFFFFFF, 2f)
            bar.background = round(0xFFFF0033.toInt(), 2f)
            barBg.addView(bar, FrameLayout.LayoutParams(0, -1))
            col.addView(barBg, LinearLayout.LayoutParams(-1, px(4f)).apply { topMargin = px(7f) })
            time.apply {
                text = "0:00 / ${clock(ytMaxSec.toDouble())}"
                textSize = 10.5f
                typeface = inter
                setTextColor(0xFFA6A6B5.toInt())
                includeFontPadding = false
            }
            col.addView(time, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(5f) })
            row.addView(col, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = px(10f) })
            row.addView(TextView(act).apply {
                text = L.t("Salta ⏭")
                textSize = 12.5f
                typeface = interBold
                setTextColor(0xFF0A0A0F.toInt())
                gravity = Gravity.CENTER
                background = round(0xFFF4F4F7.toInt(), 999f)
                setPadding(px(14f), 0, px(14f), 0)
                setOnClickListener { skip() }
            }, LinearLayout.LayoutParams(-2, px(36f)))
            card.addView(row)

            root.addView(card, FrameLayout.LayoutParams(-1, -2).apply {
                leftMargin = px(12f); rightMargin = px(112f); topMargin = px(104f)
                gravity = Gravity.TOP or Gravity.START
            })
            h.postDelayed(noStart, 20_000)
        }

        private fun clock(s: Double): String { val t = s.toInt().coerceAtLeast(0); return "${t / 60}:${"%02d".format(t % 60)}" }

        inner class Bridge {
            @JavascriptInterface fun onState(s: Int) = h.post {
                if (done) return@post
                if (s == 1 && !started) {
                    started = true
                    h.postDelayed(limit, ytMaxSec * 1000L)
                    // volume della cassa anche per il video
                    web.evaluateJavascript("pbVolume($volume)", null)
                }
                if (s == 0) finish()
            }.let { }
            @JavascriptInterface fun onTime(cur: Double, dur: Double, t: String) = h.post {
                if (done) return@post
                played = cur - item.start
                val total = if (dur > 0) minOf(dur - item.start, ytMaxSec.toDouble()) else ytMaxSec.toDouble()
                val f = (played / total).coerceIn(0.0, 1.0)
                (bar.layoutParams as FrameLayout.LayoutParams).width = (barBg.width * f).toInt()
                bar.requestLayout()
                time.text = "${clock(played)} / ${clock(total)}"
            }.let { }
            @JavascriptInterface fun onError(code: Int) = h.post {
                Log.w(TAG, "video $code non riproducibile (incorporamento non permesso o rimosso)")
                finish()
            }.let { }
        }

        private fun finish() {
            if (done) return
            done = true
            h.post { next() }
        }

        fun close() {
            done = true
            h.removeCallbacksAndMessages(null)
            try { web.evaluateJavascript("pbStop()", null) } catch (_: Exception) {}
            root.removeView(card)
            try { web.destroy() } catch (_: Exception) {}
        }
    }
}
