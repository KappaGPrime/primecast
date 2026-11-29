package com.kappagprime.primebroadcaster

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject

// Permesso di Twitch dell'utente (arriva insieme all'accesso): serve per andare in diretta dal
// telefono (chiave della diretta), titolo e categoria, alert, scrivere in chat.
// Il rinnovo passa dal custode (Cloudflare), dove sta il segreto dell'app Twitch, come nel plugin.
object TwitchApi {
    // Gli stessi permessi del plugin OBS, più la chiave della diretta.
    const val SCOPES = "user:read:email channel:manage:broadcast moderator:read:followers " +
        "channel:read:subscriptions bits:read user:write:chat user:read:emotes " +
        "moderator:read:chatters moderator:manage:chat_settings moderator:manage:shield_mode " +
        "channel:read:stream_key"

    private lateinit var prefs: SharedPreferences
    private val lock = Any()

    fun init(context: Context) {
        if (!::prefs.isInitialized) {
            prefs = context.applicationContext.getSharedPreferences("twitch", Context.MODE_PRIVATE)
        }
    }

    val hasTokens: Boolean get() = prefs.getString("refresh", "").orEmpty().isNotEmpty()
    val userId: String get() = prefs.getString("tw_uid", "").orEmpty()
    val login: String get() = prefs.getString("tw_login", "").orEmpty()

    // Bloccante (dal thread dell'accesso). Il permesso appartiene all'app Twitch dell'accesso (quella
    // di Supabase): le richieste a Twitch vanno fatte con il suo codice, che si legge da Twitch stesso.
    fun saveLoginTokens(access: String, refresh: String) {
        prefs.edit().putString("access", access).putString("refresh", refresh)
            .remove("tw_uid").remove("tw_login").remove("login_client_id").apply()
        validate(access)
    }

    private fun validate(access: String): Boolean {
        return try {
            val r = Http.request("GET", "https://id.twitch.tv/oauth2/validate", mapOf("Authorization" to "OAuth $access"))
            if (!r.ok) return false
            val o = JSONObject(r.body)
            prefs.edit().putString("login_client_id", o.optString("client_id"))
                .putString("tw_uid", o.optString("user_id")).putString("tw_login", o.optString("login")).apply()
            true
        } catch (_: Exception) {
            false
        }
    }

    // Ultimo errore di Twitch (da mostrare quando qualcosa non va)
    @Volatile var lastError = ""
        private set

    fun clear() {
        prefs.edit().clear().apply()
    }

    // ---------------------------------------------------------------- richieste (bloccanti)

    class Result(val status: Int, val body: String) {
        val ok get() = status in 200..299
        fun json(): JSONObject = try {
            JSONObject(body)
        } catch (_: Exception) {
            JSONObject()
        }
    }

    fun clientId(): String {
        prefs.getString("login_client_id", "")?.let { if (it.isNotEmpty()) return it }
        accessToken()?.let { if (validate(it)) prefs.getString("login_client_id", "")?.let { id -> if (id.isNotEmpty()) return id } }
        prefs.getString("client_id", "")?.let { if (it.isNotEmpty()) return it }
        val res = Http.request("GET", Config.FILES_URL + "/v1/config", emptyMap())
        val id = if (res.ok) JSONObject(res.body).optString("twitch_client_id") else ""
        if (id.isNotEmpty()) prefs.edit().putString("client_id", id).apply()
        return id
    }

    // Richiesta alle API di Twitch (helix/...). Rinnova il permesso una volta se è scaduto.
    fun helix(method: String, path: String, body: JSONObject? = null): Result {
        val access = prefs.getString("access", "").orEmpty()
        if (access.isEmpty()) return Result(401, "manca il permesso di Twitch")
        var r = rawHelix(method, path, body, access)
        if (r.status == 401) {
            val fresh = refresh() ?: return r
            r = rawHelix(method, path, body, fresh)
        }
        return r
    }

    private fun rawHelix(method: String, path: String, body: JSONObject?, token: String): Result {
        val h = mapOf(
            "Client-Id" to clientId(),
            "Authorization" to "Bearer $token",
            "Content-Type" to "application/json",
        )
        val res = Http.request(method, "https://api.twitch.tv/helix/$path", h, body?.toString())
        if (!res.ok) {
            val msg = try {
                JSONObject(res.body).optString("message")
            } catch (_: Exception) {
                ""
            }
            lastError = "Twitch ha risposto ${res.status}" + if (msg.isNotEmpty()) ": $msg" else ""
        }
        return Result(res.status, res.body)
    }

    fun accessToken(): String? = prefs.getString("access", null)?.takeIf { it.isNotEmpty() }

    fun refresh(): String? {
        synchronized(lock) {
            val refresh = prefs.getString("refresh", "").orEmpty()
            if (refresh.isEmpty()) return null
            val session = Auth.accessToken() ?: return null
            val body = JSONObject().put("refresh_token", refresh).put("client_id", clientId()).toString()
            val res = try {
                Http.request(
                    "POST", Config.FILES_URL + "/v1/twitch/refresh",
                    mapOf("Authorization" to "Bearer $session", "Content-Type" to "application/json"), body
                )
            } catch (_: Exception) {
                return null
            }
            if (res.status == 400 || res.status == 401) {
                // permesso revocato: bisogna rifare l'accesso
                prefs.edit().remove("access").remove("refresh").apply()
                return null
            }
            if (!res.ok) return null
            val o = JSONObject(res.body)
            val access = o.optString("access_token")
            if (access.isEmpty()) return null
            prefs.edit().putString("access", access)
                .putString("refresh", o.optString("refresh_token").ifEmpty { refresh }).apply()
            return access
        }
    }

    // Id e nome del canale collegato (dalla risposta di Twitch, non da Supabase).
    fun ensureUser(): Boolean {
        if (userId.isNotEmpty()) return true
        val r = helix("GET", "users")
        if (!r.ok) return false
        val u = r.json().optJSONArray("data")?.optJSONObject(0) ?: return false
        prefs.edit().putString("tw_uid", u.optString("id")).putString("tw_login", u.optString("login")).apply()
        return userId.isNotEmpty()
    }

    fun streamKey(): String? {
        if (!ensureUser()) return null
        val r = helix("GET", "streams/key?broadcaster_id=$userId")
        if (!r.ok) return null
        return r.json().optJSONArray("data")?.optJSONObject(0)?.optString("stream_key")?.takeIf { it.isNotEmpty() }
    }

    class ChannelInfo(val title: String, val gameId: String, val gameName: String)

    fun channelInfo(): ChannelInfo? {
        if (!ensureUser()) return null
        val r = helix("GET", "channels?broadcaster_id=$userId")
        if (!r.ok) return null
        val c = r.json().optJSONArray("data")?.optJSONObject(0) ?: return null
        return ChannelInfo(c.optString("title"), c.optString("game_id"), c.optString("game_name"))
    }

    fun updateChannel(title: String?, gameId: String?): Boolean {
        if (!ensureUser()) return false
        val b = JSONObject()
        if (title != null) b.put("title", title)
        if (gameId != null) b.put("game_id", gameId)
        return helix("PATCH", "channels?broadcaster_id=$userId", b).ok
    }

    class Category(val id: String, val name: String)

    fun searchCategories(query: String): List<Category> {
        val q = java.net.URLEncoder.encode(query, "UTF-8")
        val r = helix("GET", "search/categories?first=20&query=$q")
        if (!r.ok) throw java.io.IOException(lastError)
        val arr = r.json().optJSONArray("data") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            Category(o.optString("id"), o.optString("name"))
        }
    }

    // Spettatori ora (null = non in diretta su Twitch).
    fun viewers(): Int? {
        if (!ensureUser()) return null
        val r = helix("GET", "streams?user_id=$userId")
        if (!r.ok) return null
        val s = r.json().optJSONArray("data")?.optJSONObject(0) ?: return null
        return s.optInt("viewer_count", 0)
    }

    fun sendChat(text: String): Boolean {
        if (!ensureUser()) return false
        val b = JSONObject().put("broadcaster_id", userId).put("sender_id", userId).put("message", text)
        return helix("POST", "chat/messages", b).ok
    }
}
