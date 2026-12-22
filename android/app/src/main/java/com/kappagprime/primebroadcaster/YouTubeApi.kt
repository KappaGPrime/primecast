package com.kappagprime.primebroadcaster

import android.content.Context
import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

// YouTube (con il token ricevuto all'accesso con YouTube). Tutto bloccante.
//
// Diretta: una «chiave» fissa dell'app sul canale (liveStream «Prime Broadcaster», fatta una volta) e a
// ogni diretta una trasmissione nuova (liveBroadcast) collegata a quella chiave, che parte da sola appena
// arriva il video e si chiude da sola quando smette. Titolo, categoria e visibilità sono quelli scelti
// nell'app. I «punti» di Google sono pochi al giorno per tutta l'app: si chiama il meno possibile.
object YouTubeApi {
    private const val API = "https://www.googleapis.com/youtube/v3"
    private const val STREAM_TITLE = "Prime Broadcaster"
    var lastError = ""
        private set

    // Trasmissione di questa diretta (per titolo, spettatori, chat e chiusura)
    @Volatile var broadcastId = ""
        private set
    @Volatile var liveChatId = ""
        private set

    private val prefs get() = PbApp.instance.getSharedPreferences("youtube", Context.MODE_PRIVATE)

    // Visibilità della diretta: public | unlisted | private
    var privacy: String
        get() = prefs.getString("privacy", "public") ?: "public"
        set(v) = prefs.edit().putString("privacy", v).apply()

    private fun call(method: String, path: String, body: JSONObject? = null): HttpResult? {
        val token = Auth.platformToken() ?: run { lastError = L.t("accesso a YouTube scaduto: esci e rientra con YouTube"); return null }
        val h = mutableMapOf("Authorization" to "Bearer $token", "Accept" to "application/json")
        if (body != null) h["Content-Type"] = "application/json"
        val r = Http.request(method, API + path, h, body?.toString())
        if (!r.ok) lastError = googleError(r.body, r.status)
        return r
    }

    private fun googleError(body: String, status: Int): String {
        return try {
            val e = JSONObject(body).optJSONObject("error")
            val reason = e?.optJSONArray("errors")?.optJSONObject(0)?.optString("reason").orEmpty()
            when (reason) {
                "liveStreamingNotEnabled" -> L.t("le dirette non sono attive sul tuo canale: attivale su youtube.com/features (la prima volta YouTube ci mette fino a 24 ore)")
                "quotaExceeded" -> L.t("limite giornaliero di YouTube finito: riprova domani")
                "insufficientLivePermissions" -> L.t("il tuo canale non può fare dirette adesso")
                else -> e?.optString("message").orEmpty().ifEmpty { "errore $status" }
            }
        } catch (_: Exception) {
            "errore $status"
        }
    }

    private fun json(r: HttpResult?): JSONObject? = if (r != null && r.ok) try {
        JSONObject(r.body)
    } catch (_: Exception) {
        null
    } else null

    private fun isoNow(): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(System.currentTimeMillis() + 5_000))

    // La chiave fissa dell'app sul canale (cercata una volta, poi ricordata)
    private fun stream(): JSONObject? {
        val saved = prefs.getString("stream", "").orEmpty()
        val list = json(call("GET", "/liveStreams?part=id,snippet,cdn&mine=true&maxResults=50")) ?: return null
        val items = list.optJSONArray("items") ?: JSONArray()
        for (i in 0 until items.length()) {
            val s = items.optJSONObject(i) ?: continue
            if (s.optString("id") == saved || s.optJSONObject("snippet")?.optString("title") == STREAM_TITLE) {
                prefs.edit().putString("stream", s.optString("id")).apply()
                return s
            }
        }
        val body = JSONObject()
            .put("snippet", JSONObject().put("title", STREAM_TITLE))
            .put("cdn", JSONObject().put("ingestionType", "rtmp").put("resolution", "variable").put("frameRate", "variable"))
            .put("contentDetails", JSONObject().put("isReusable", true))
        val s = json(call("POST", "/liveStreams?part=id,snippet,cdn,contentDetails", body)) ?: return null
        prefs.edit().putString("stream", s.optString("id")).apply()
        return s
    }

    // Indirizzo completo per la diretta: crea la trasmissione e la collega alla chiave
    fun ingestUrl(): String? {
        val s = stream() ?: return null
        val ing = s.optJSONObject("cdn")?.optJSONObject("ingestionInfo") ?: run { lastError = L.t("YouTube non ha dato la chiave"); return null }
        val name = ing.optString("streamName")
        var server = ing.optString("rtmpsIngestionAddress").ifEmpty { ing.optString("ingestionAddress") }
        if (name.isEmpty() || server.isEmpty()) {
            lastError = L.t("YouTube non ha dato la chiave")
            return null
        }
        server = server.trimEnd('/')

        val title = prefs.getString("title", "").orEmpty().ifEmpty { L.t("Diretta di ${Auth.displayName}").trim() }
        val body = JSONObject()
            .put("snippet", JSONObject().put("title", title.take(100)).put("scheduledStartTime", isoNow()))
            .put("status", JSONObject().put("privacyStatus", privacy).put("selfDeclaredMadeForKids", false))
            .put("contentDetails", JSONObject()
                .put("enableAutoStart", true).put("enableAutoStop", true)
                .put("latencyPreference", "low").put("enableDvr", true)
                .put("monitorStream", JSONObject().put("enableMonitorStream", false)))
        val b = json(call("POST", "/liveBroadcasts?part=id,snippet,status,contentDetails", body)) ?: return null
        val id = b.optString("id")
        if (id.isEmpty()) return null
        if (json(call("POST", "/liveBroadcasts/bind?part=id,snippet&id=$id&streamId=${s.optString("id")}")) == null) return null
        broadcastId = id
        liveChatId = b.optJSONObject("snippet")?.optString("liveChatId").orEmpty()
        // categoria scelta (la trasmissione è anche un video)
        prefs.getString("category", "").orEmpty().takeIf { it.isNotEmpty() }?.let { setCategory(id, it, title) }
        return "$server/$name"
    }

    // Fine della diretta: la trasmissione si chiude subito (senza aspettare lo stop automatico)
    fun endBroadcast() {
        val id = broadcastId
        if (id.isEmpty()) return
        broadcastId = ""
        liveChatId = ""
        call("POST", "/liveBroadcasts/transition?broadcastStatus=complete&id=$id&part=id")
    }

    fun channelInfo(): TwitchApi.ChannelInfo {
        val cat = prefs.getString("category", "").orEmpty()
        return TwitchApi.ChannelInfo(prefs.getString("title", "").orEmpty(), cat, prefs.getString("category_name", "").orEmpty())
    }

    fun updateChannel(title: String?, categoryId: String?): Boolean {
        val e = prefs.edit()
        if (!title.isNullOrBlank()) e.putString("title", title)
        if (!categoryId.isNullOrBlank()) {
            e.putString("category", categoryId)
            categories.firstOrNull { it.id == categoryId }?.let { e.putString("category_name", it.name) }
        }
        e.apply()
        val id = broadcastId
        if (id.isEmpty()) return true // vale per la prossima diretta
        val t = prefs.getString("title", "").orEmpty()
        var ok = true
        if (!title.isNullOrBlank()) {
            val body = JSONObject().put("id", id)
                .put("snippet", JSONObject().put("title", title.take(100)).put("scheduledStartTime", isoNow()))
            ok = call("PUT", "/liveBroadcasts?part=snippet", body)?.ok == true
        }
        if (!categoryId.isNullOrBlank()) ok = setCategory(id, categoryId, t) && ok
        return ok
    }

    private fun setCategory(videoId: String, categoryId: String, title: String): Boolean {
        val body = JSONObject().put("id", videoId)
            .put("snippet", JSONObject().put("title", title.ifEmpty { L.t("Diretta") }.take(100)).put("categoryId", categoryId))
        return call("PUT", "/videos?part=snippet", body)?.ok == true
    }

    @Volatile private var categories: List<TwitchApi.Category> = emptyList()

    // Le categorie di YouTube sono poche e fisse: si scaricano una volta e si cercano qui
    fun searchCategories(query: String): List<TwitchApi.Category> {
        if (categories.isEmpty()) {
            val o = json(call("GET", "/videoCategories?part=snippet&regionCode=IT&hl=it")) ?: throw java.io.IOException(lastError)
            val arr = o.optJSONArray("items") ?: JSONArray()
            categories = (0 until arr.length()).mapNotNull { i ->
                val c = arr.optJSONObject(i) ?: return@mapNotNull null
                val sn = c.optJSONObject("snippet") ?: return@mapNotNull null
                if (!sn.optBoolean("assignable")) null else TwitchApi.Category(c.optString("id"), sn.optString("title"))
            }
        }
        val q = query.trim().lowercase()
        return if (q.isEmpty()) categories else categories.filter { it.name.lowercase().contains(q) }.ifEmpty { categories }
    }

    // Spettatori ora (null = non in diretta)
    fun viewers(): Int? {
        val id = broadcastId
        if (id.isEmpty()) return null
        val o = json(call("GET", "/videos?part=liveStreamingDetails&id=$id")) ?: return null
        val d = o.optJSONArray("items")?.optJSONObject(0)?.optJSONObject("liveStreamingDetails") ?: return null
        if (!d.has("concurrentViewers")) return if (d.has("actualStartTime") && !d.has("actualEndTime")) 0 else null
        return d.optString("concurrentViewers").toIntOrNull()
    }

    // null = inviato, altrimenti il motivo
    fun sendChat(text: String): String? {
        val token = Auth.platformToken() ?: return "accesso a YouTube scaduto"
        val b = JSONObject().put("text", text.take(200)).put("channel", Auth.platformChannelId)
        if (liveChatId.isNotEmpty()) b.put("chat", liveChatId)
        val r = Http.request("POST", "${Config.FILES_URL}/v1/youtube/chat",
            mapOf("Authorization" to "Bearer $token", "Content-Type" to "application/json"), b.toString())
        return if (r.ok) null else L.t("YouTube: ") + Auth.serverMessage(r.body).ifEmpty { "errore ${r.status}" }
    }
}

// Chat ed eventi di YouTube dal nostro server (che la legge una volta sola per canale).
// Il server ha bisogno del token di YouTube per leggerla: glielo diamo e lo rinnoviamo noi.
class YouTubeChat(
    private val onLine: (ChatLine) -> Unit,
    private val onAlert: (LiveAlert) -> Unit,
    private val onState: (Boolean) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder().pingInterval(30, TimeUnit.SECONDS).build()
    private var socket: WebSocket? = null
    private var channel = ""
    private var running = false
    private var generation = 0
    private var backoff = 2_000L
    private val seen = LinkedHashSet<String>()
    private var sentChat = ""

    fun start(channelId: String) {
        if (running && channelId == channel) return
        stop()
        if (channelId.isEmpty()) return
        channel = channelId
        running = true
        connect()
        main.postDelayed(refresher, 40 * 60_000L)
    }

    fun stop() {
        running = false
        generation++
        main.removeCallbacks(refresher)
        socket?.close(1000, null)
        socket = null
    }

    // il token di Google dura un'ora: lo si rinnova prima
    private val refresher = object : Runnable {
        override fun run() {
            if (!running) return
            sendAuth()
            main.postDelayed(this, 40 * 60_000L)
        }
    }

    // anche quando la diretta l'abbiamo appena creata noi: così il server non deve cercarla
    fun chatKnown() {
        if (YouTubeApi.liveChatId.isNotEmpty() && YouTubeApi.liveChatId != sentChat) sendAuth()
    }

    private fun sendAuth() {
        val ws = socket ?: return
        Thread {
            val token = Auth.platformToken() ?: return@Thread
            val chat = YouTubeApi.liveChatId
            val m = JSONObject().put("t", "auth").put("token", token)
            if (chat.isNotEmpty()) m.put("chat", chat)
            if (ws.send(m.toString())) sentChat = chat
        }.start()
    }

    private fun connect() {
        val gen = generation
        val url = Config.FILES_URL.replace("https://", "wss://") + "/v1/youtube/events?channel=" + URLEncoder.encode(channel, "UTF-8")
        socket = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                backoff = 2_000L
                sendAuth()
                main.post { if (gen == generation) onState(true) }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (gen != generation) return
                val o = try {
                    JSONObject(text)
                } catch (_: Exception) {
                    return
                }
                when (o.optString("t")) {
                    "hello" -> {
                        // ultimi messaggi della chat (niente avvisi vecchi a schermo)
                        val h = o.optJSONArray("history") ?: return
                        for (i in 0 until h.length()) h.optJSONObject(i)?.let { if (it.optString("t") == "chat") handle(it, gen) }
                    }
                    "need_token" -> sendAuth()
                    else -> handle(o, gen)
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = retry(gen)
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = retry(gen)
        })
    }

    private fun retry(gen: Int) {
        main.post {
            if (gen != generation || !running) return@post
            onState(false)
            main.postDelayed({ if (gen == generation && running) connect() }, backoff)
            backoff = (backoff * 2).coerceAtMost(30_000L)
        }
    }

    private fun handle(o: JSONObject, gen: Int) {
        val id = o.optString("id")
        if (id.isNotEmpty()) {
            synchronized(seen) {
                if (!seen.add(id)) return
                if (seen.size > 500) seen.remove(seen.first())
            }
        }
        when (o.optString("t")) {
            "chat" -> {
                val line = ChatLine(o.optString("name"), null, o.optString("text"))
                main.post { if (gen == generation) onLine(line) }
            }
            "event" -> {
                if (o.optBoolean("old")) return
                // colori degli avvisi: Super Chat come i bit, membri come gli abbonati
                val kind = when (o.optString("kind")) {
                    "superchat" -> "bits"
                    "member" -> "sub"
                    "gift" -> "subgift"
                    else -> o.optString("kind")
                }
                // Super Chat: la cifra e la valuta servono agli alert dalla cassa (contano come donazioni)
                val a = LiveAlert(kind, o.optString("name"), o.optString("title"), o.optString("message"),
                    o.optDouble("amount", 0.0), o.optString("currency"), o.optInt("count", 0))
                main.post { if (gen == generation) onAlert(a) }
            }
        }
    }
}
