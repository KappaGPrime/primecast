package com.kappagprime.primebroadcaster

import android.os.Handler
import android.os.Looper
import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit

// Eventi del canale direttamente da Twitch (EventSub): follow, sub, sub regalate, bit, raid.
// Servono per gli alert della diretta dal telefono, anche con OBS spento.
class TwitchEvents(private val onAlert: (LiveAlert) -> Unit, private val onState: (Boolean) -> Unit) {
    companion object {
        private const val TAG = "PB-Events"
        private const val URL = "wss://eventsub.wss.twitch.tv/ws"
    }

    private val main = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder().readTimeout(0, TimeUnit.MILLISECONDS).build()
    private var socket: WebSocket? = null
    @Volatile private var running = false
    private var generation = 0
    private var backoff = 3_000L
    @Volatile var connected = false
        private set

    fun start() {
        if (running) return
        running = true
        connect(URL)
    }

    fun stop() {
        running = false
        generation++
        connected = false
        socket?.close(1000, null)
        socket = null
    }

    private fun connect(url: String) {
        val gen = ++generation
        socket = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (gen != generation) return
                try {
                    handle(JSONObject(text))
                } catch (e: Exception) {
                    Log.w(TAG, "messaggio non valido: ${e.message}")
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = lost(gen)
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = lost(gen)
        })
    }

    private fun lost(gen: Int) {
        if (gen != generation || !running) return
        setConnected(false)
        val wait = backoff
        backoff = (backoff * 2).coerceAtMost(60_000)
        main.postDelayed({ if (gen == generation && running) connect(URL) }, wait)
    }

    private fun setConnected(v: Boolean) {
        connected = v
        main.post { onState(v) }
    }

    private fun handle(m: JSONObject) {
        val meta = m.optJSONObject("metadata") ?: return
        val payload = m.optJSONObject("payload") ?: return
        when (meta.optString("message_type")) {
            "session_welcome" -> {
                val id = payload.optJSONObject("session")?.optString("id").orEmpty()
                if (id.isNotEmpty()) Thread { subscribe(id) }.start()
            }
            "session_reconnect" -> {
                val url = payload.optJSONObject("session")?.optString("reconnect_url").orEmpty()
                if (url.isNotEmpty()) {
                    // la vecchia connessione resta aperta finché la nuova non è pronta
                    val old = socket
                    connect(url)
                    main.postDelayed({ old?.close(1000, null) }, 5_000)
                }
            }
            "notification" -> {
                val type = payload.optJSONObject("subscription")?.optString("type").orEmpty()
                val e = payload.optJSONObject("event") ?: return
                toAlert(type, e)?.let { a -> main.post { onAlert(a) } }
            }
            "revocation" -> Log.w(TAG, "evento revocato: ${payload.optJSONObject("subscription")?.optString("type")}")
        }
    }

    private fun subscribe(session: String) {
        if (!TwitchApi.ensureUser()) {
            Log.w(TAG, "manca il permesso di Twitch: niente alert")
            return
        }
        val me = TwitchApi.userId
        fun cond(vararg kv: Pair<String, String>) = JSONObject().apply { for ((k, v) in kv) put(k, v) }
        val subs = listOf(
            Triple("channel.follow", "2", cond("broadcaster_user_id" to me, "moderator_user_id" to me)),
            Triple("channel.subscribe", "1", cond("broadcaster_user_id" to me)),
            Triple("channel.subscription.message", "1", cond("broadcaster_user_id" to me)),
            Triple("channel.subscription.gift", "1", cond("broadcaster_user_id" to me)),
            Triple("channel.cheer", "1", cond("broadcaster_user_id" to me)),
            Triple("channel.raid", "1", cond("to_broadcaster_user_id" to me)),
        )
        var ok = 0
        for ((type, version, condition) in subs) {
            val body = JSONObject().put("type", type).put("version", version).put("condition", condition)
                .put("transport", JSONObject().put("method", "websocket").put("session_id", session))
            try {
                val r = TwitchApi.helix("POST", "eventsub/subscriptions", body)
                if (r.ok || r.status == 409) ok++ else Log.w(TAG, "$type: ${r.status} ${r.body.take(200)}")
            } catch (e: Exception) {
                Log.w(TAG, "$type: ${e.message}")
            }
        }
        if (ok > 0) {
            backoff = 3_000L
            setConnected(true)
        }
    }

    private fun toAlert(type: String, e: JSONObject): LiveAlert? {
        val user = e.optString("user_name").ifEmpty { e.optString("user_login") }
        return when (type) {
            "channel.follow" -> LiveAlert("follow", user, "Nuovo follower")
            "channel.subscribe" -> {
                if (e.optBoolean("is_gift")) null // arriva già con le sub regalate
                else LiveAlert("sub", user, "Nuovo abbonato" + tier(e.optString("tier")), count = 1)
            }
            "channel.subscription.message" -> {
                val months = e.optInt("cumulative_months", 0)
                val msg = e.optJSONObject("message")?.optString("text").orEmpty()
                LiveAlert("resub", user, L.t("Abbonato da $months mesi") + tier(e.optString("tier")), msg, count = months)
            }
            "channel.subscription.gift" -> {
                val n = e.optInt("total", 1)
                val who = if (e.optBoolean("is_anonymous")) "Anonimo" else user
                LiveAlert("subgift", who, if (n == 1) L.t("Ha regalato una sub") else L.t("Ha regalato $n sub"), count = n)
            }
            "channel.cheer" -> {
                val who = if (e.optBoolean("is_anonymous")) "Anonimo" else user
                val bits = e.optInt("bits", 0)
                LiveAlert("bits", who, "$bits bit", e.optString("message"), amount = bits.toDouble())
            }
            "channel.raid" -> {
                val n = e.optInt("viewers", 0)
                LiveAlert("raid", e.optString("from_broadcaster_user_name"), L.t("Raid con $n spettatori"), count = n)
            }
            else -> null
        }
    }

    private fun tier(t: String) = when (t) {
        "2000" -> " (livello 2)"
        "3000" -> " (livello 3)"
        else -> ""
    }
}
