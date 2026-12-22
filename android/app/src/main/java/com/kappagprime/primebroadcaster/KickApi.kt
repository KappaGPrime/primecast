package com.kappagprime.primebroadcaster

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
import java.util.concurrent.TimeUnit

// API pubbliche di Kick (con il token ricevuto all'accesso con Kick). Tutto bloccante.
object KickApi {
    private const val API = "https://api.kick.com/public/v1"
    var lastError = ""
        private set

    private fun call(method: String, path: String, body: JSONObject? = null): HttpResult? {
        val token = Auth.platformToken() ?: run { lastError = L.t("accesso a Kick scaduto: esci e rientra con Kick"); return null }
        val h = mutableMapOf("Authorization" to "Bearer $token", "Accept" to "application/json")
        if (body != null) h["Content-Type"] = "application/json"
        val r = Http.request(method, if (path.startsWith("http")) path else API + path, h, body?.toString())
        if (!r.ok) lastError = Auth.serverMessage(r.body).ifEmpty { "errore ${r.status}" }
        return r
    }

    private fun channel(): JSONObject? {
        val r = call("GET", "/channels") ?: return null
        if (!r.ok) return null
        return try {
            JSONObject(r.body).optJSONArray("data")?.optJSONObject(0)
        } catch (_: Exception) {
            null
        }
    }

    // Indirizzo completo per la diretta (server + chiave), come lo vuole il client RTMP
    fun ingestUrl(): String? {
        val s = channel()?.optJSONObject("stream") ?: return null
        var server = s.optString("url").trim()
        val key = s.optString("key").trim()
        if (server.isEmpty() || key.isEmpty()) {
            lastError = L.t("Kick non ha dato la chiave della diretta")
            return null
        }
        if (!server.contains("://")) server = "rtmps://$server"
        server = server.trimEnd('/')
        if (!server.endsWith("/app")) server += "/app"
        return "$server/$key"
    }

    fun channelInfo(): TwitchApi.ChannelInfo? {
        val c = channel() ?: return null
        val cat = c.optJSONObject("category")
        return TwitchApi.ChannelInfo(
            c.optString("stream_title"),
            cat?.optInt("id", 0)?.takeIf { it > 0 }?.toString().orEmpty(),
            cat?.optString("name").orEmpty(),
        )
    }

    fun updateChannel(title: String?, categoryId: String?): Boolean {
        val b = JSONObject()
        if (!title.isNullOrBlank()) b.put("stream_title", title)
        categoryId?.toIntOrNull()?.let { b.put("category_id", it) }
        if (b.length() == 0) return true
        val r = call("PATCH", "/channels", b) ?: return false
        return r.ok
    }

    fun searchCategories(query: String): List<TwitchApi.Category> {
        val q = query.trim()
        if (q.length < 3) return emptyList() // Kick cerca da 3 lettere in su
        val r = call("GET", "https://api.kick.com/public/v2/categories?limit=25&name=" + URLEncoder.encode(q, "UTF-8")) ?: return emptyList()
        if (!r.ok) return emptyList()
        val arr = try {
            JSONObject(r.body).optJSONArray("data") ?: JSONArray()
        } catch (_: Exception) {
            JSONArray()
        }
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optInt("id", 0)
            if (id <= 0) null else TwitchApi.Category(id.toString(), o.optString("name"))
        }
    }

    fun viewers(): Int? {
        val s = channel()?.optJSONObject("stream") ?: return null
        return if (s.optBoolean("is_live")) s.optInt("viewer_count", 0) else null
    }

    // null = inviato, altrimenti il motivo
    fun sendChat(text: String): String? {
        val b = JSONObject().put("type", "user").put("content", text.take(500))
        Auth.platformChannelId.toLongOrNull()?.let { b.put("broadcaster_user_id", it) }
        val r = call("POST", "/chat", b) ?: return lastError
        return if (r.ok) null else L.t("Kick: $lastError")
    }
}

// Chat ed eventi di Kick in tempo reale dal nostro server (webhook ufficiali di Kick).
// Ricollegamento automatico finché non si chiama stop().
class KickChat(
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

    fun start(channelId: String) {
        if (running && channelId == channel) return
        stop()
        if (channelId.isEmpty()) return
        channel = channelId
        running = true
        connect()
    }

    fun stop() {
        running = false
        generation++
        socket?.close(1000, null)
        socket = null
    }

    private fun connect() {
        val gen = generation
        val url = Config.FILES_URL.replace("https://", "wss://") + "/v1/kick/events?channel=" + URLEncoder.encode(channel, "UTF-8")
        socket = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                backoff = 2_000L
                main.post { if (gen == generation) onState(true) }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (gen != generation) return
                val o = try {
                    JSONObject(text)
                } catch (_: Exception) {
                    return
                }
                if (o.optString("t") == "hello") {
                    // ultimi messaggi della chat (niente avvisi vecchi a schermo)
                    val h = o.optJSONArray("history") ?: return
                    for (i in 0 until h.length()) h.optJSONObject(i)?.let { if (it.optString("t") == "chat") handle(it, gen) }
                } else handle(o, gen)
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
        val id = o.optString("id").ifEmpty { o.optString("mid") }
        if (id.isNotEmpty()) {
            synchronized(seen) {
                if (!seen.add(id)) return
                if (seen.size > 500) seen.remove(seen.first())
            }
        }
        when (o.optString("t")) {
            "chat" -> {
                val line = toChatLine(o)
                main.post { if (gen == generation) onLine(line) }
            }
            "event" -> {
                val a = LiveAlert(o.optString("kind"), o.optString("name"), o.optString("title"), o.optString("message"),
                    o.optDouble("amount", 0.0), o.optString("currency"), o.optInt("count", o.optInt("months", 0)))
                main.post { if (gen == generation) onAlert(a) }
            }
        }
    }

    // Testo con il nome dell'emote al suo posto, e la posizione dell'immagine (in caratteri Unicode)
    private fun toChatLine(o: JSONObject): ChatLine {
        val sb = StringBuilder()
        val emotes = mutableListOf<Triple<Int, Int, String>>()
        val parts = o.optJSONArray("parts")
        if (parts != null && parts.length() > 0) {
            for (i in 0 until parts.length()) {
                val p = parts.optJSONObject(i) ?: continue
                val e = p.optString("emote")
                if (e.isNotEmpty()) {
                    val name = p.optString("name").ifEmpty { "emote" }
                    val start = sb.codePointCount(0, sb.length)
                    sb.append(name)
                    emotes += Triple(start, start + name.codePointCount(0, name.length) - 1, "kick:$e")
                } else sb.append(p.optString("text"))
            }
        } else sb.append(o.optString("text"))
        return ChatLine(o.optString("name"), o.optString("color").ifEmpty { null }, sb.toString(), emotes = emotes)
    }
}
