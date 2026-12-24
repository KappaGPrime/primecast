package com.kappagprime.primebroadcaster

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.util.Base64
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom

// Piattaforme con cui si entra. Alla prima apertura si sceglie e l'app si adatta a quella.
object Platform {
    const val TWITCH = "twitch"
    const val KICK = "kick"
    const val YOUTUBE = "youtube"
    val ALL = listOf(TWITCH, KICK, YOUTUBE)

    fun label(p: String) = when (p) {
        KICK -> "Kick"
        YOUTUBE -> "YouTube"
        else -> "Twitch"
    }

    fun color(p: String) = when (p) {
        KICK -> 0xFF53FC18.toInt()
        YOUTUBE -> 0xFFFF0033.toInt()
        else -> 0xFF9146FF.toInt()
    }

    // testo sopra il colore della piattaforma
    fun onColor(p: String) = if (p == KICK) 0xFF0B0B0B.toInt() else 0xFFFFFFFF.toInt()
}

// Sessione dell'utente: accesso con Twitch tramite Supabase (OAuth con PKCE), come nel plugin OBS;
// con Kick e YouTube l'accesso passa dal nostro server (Supabase non li ha), con lo stesso PKCE.
object Auth {
    private lateinit var prefs: SharedPreferences
    private val lock = Any()

    fun init(context: Context) {
        if (!::prefs.isInitialized) {
            prefs = context.applicationContext.getSharedPreferences("session", Context.MODE_PRIVATE)
        }
        TwitchApi.init(context)
    }

    val loggedIn: Boolean
        get() = prefs.getString("refresh", "").orEmpty().isNotEmpty() && userId.isNotEmpty()

    val userId: String get() = prefs.getString("uid", "").orEmpty()

    // Piattaforma dell'account (chi era già entrato prima: Twitch)
    val platform: String get() = prefs.getString("platform", Platform.TWITCH) ?: Platform.TWITCH
    val platformLabel: String get() = Platform.label(platform)
    val avatarUrl: String get() = prefs.getString("avatar", "").orEmpty()
    val displayName: String get() = prefs.getString("name", "").orEmpty()

    // Nome utente Twitch (minuscolo): serve per la chat e per i permessi della regia.
    val login: String get() = prefs.getString("login", "").orEmpty()

    // Per chi aveva già fatto l'accesso prima che il nome utente venisse salvato. Bloccante.
    fun ensureLogin(): String {
        if (login.isNotEmpty()) return login
        val token = accessToken() ?: return ""
        try {
            val res = Http.request("GET", "${Config.SUPABASE_URL}/auth/v1/user", Http.supabaseHeaders(token))
            if (res.ok) {
                val l = pickLogin(JSONObject(res.body))
                if (l.isNotEmpty()) prefs.edit().putString("login", l).apply()
            }
        } catch (_: Exception) {
        }
        return login
    }

    // Indirizzo da aprire nel browser per accedere con Twitch, Kick o YouTube.
    fun loginUrl(platform: String = Platform.TWITCH): Uri {
        val verifier = randomVerifier()
        prefs.edit().putString("verifier", verifier).putString("login_platform", platform).apply()
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        val challenge = Base64.encodeToString(digest, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        if (platform == Platform.KICK || platform == Platform.YOUTUBE) {
            return Uri.parse("${Config.FILES_URL}/v1/login/$platform/start").buildUpon()
                .appendQueryParameter("challenge", challenge)
                .appendQueryParameter("redirect", Config.LOGIN_REDIRECT)
                .build()
        }
        return Uri.parse("${Config.SUPABASE_URL}/auth/v1/authorize").buildUpon()
            .appendQueryParameter("provider", "twitch")
            .appendQueryParameter("redirect_to", Config.LOGIN_REDIRECT)
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("code_challenge_method", "s256")
            // Insieme all'accesso, il permesso di Twitch per la diretta dal telefono (chiave, titolo, alert)
            .appendQueryParameter("scopes", TwitchApi.SCOPES)
            // Pagina di conferma di Twitch sempre visibile: si può scegliere un altro account
            .appendQueryParameter("force_verify", "true")
            .build()
    }

    // Ritorno dal browser (com.kappagprime.primebroadcaster://login?code=...). Bloccante.
    fun completeLogin(uri: Uri): String? {
        val verifier = prefs.getString("verifier", "").orEmpty()
        // Kick / YouTube: il nostro server ci dà un codice monouso da scambiare con la sessione
        val pbcode = uri.getQueryParameter("pbcode")
        if (!pbcode.isNullOrEmpty()) {
            if (verifier.isEmpty()) return L.t("Accesso scaduto: riprova.")
            val body = JSONObject().put("code", pbcode).put("verifier", verifier).toString()
            return try {
                val res = Http.request("POST", "${Config.FILES_URL}/v1/login/finish", mapOf("Content-Type" to "application/json"), body)
                if (res.ok) forgetPrevious()
                if (!res.ok) serverMessage(res.body)
                else if (!applyTokenResponse(res.body)) L.t("Risposta del server non valida.")
                else {
                    val o = JSONObject(res.body)
                    val p = o.optString("platform", prefs.getString("login_platform", "") ?: "")
                    val e = prefs.edit().remove("verifier").putString("platform", p)
                    o.optJSONObject("platform_tokens")?.let { t ->
                        e.putString("p_access", t.optString("access_token"))
                            .putString("p_refresh", t.optString("refresh_token"))
                            .putLong("p_exp", t.optLong("expires_at"))
                    }
                    o.optJSONObject("platform_profile")?.let { pr ->
                        e.putString("p_channel", pr.optString("channelId"))
                    }
                    e.commit()
                    null
                }
            } catch (e: Exception) {
                L.t("Connessione non riuscita: ${e.message}")
            }
        }
        val code = uri.getQueryParameter("code")
        if (code.isNullOrEmpty()) {
            return uri.getQueryParameter("error_description") ?: L.t("Accesso annullato.")
        }
        if (verifier.isEmpty()) return L.t("Accesso scaduto: riprova.")
        val body = JSONObject().put("auth_code", code).put("code_verifier", verifier).toString()
        return try {
            val res = Http.request(
                "POST", "${Config.SUPABASE_URL}/auth/v1/token?grant_type=pkce", Http.supabaseHeaders(), body
            )
            if (res.ok) forgetPrevious()
            if (!res.ok) serverMessage(res.body)
            else if (!applyTokenResponse(res.body)) L.t("Risposta del server non valida.")
            else {
                prefs.edit().remove("verifier").putString("platform", Platform.TWITCH).apply()
                null
            }
        } catch (e: Exception) {
            L.t("Connessione non riuscita: ${e.message}")
        }
    }

    // C'è un token di Kick/YouTube salvato (senza rinnovarlo: si può chiamare dall'interfaccia)
    val hasPlatformTokens: Boolean
        get() = platform != Platform.TWITCH && (prefs.getString("p_refresh", "").orEmpty().isNotEmpty() ||
            prefs.getString("p_access", "").orEmpty().isNotEmpty())

    // ID del canale sulla piattaforma (Kick: broadcaster_user_id; YouTube: id del canale)
    val platformChannelId: String get() = prefs.getString("p_channel", "").orEmpty()

    // Token di Kick o YouTube (per diretta, chat, titolo...), rinnovato dal nostro server se scade.
    // Bloccante. Null se l'account non è Kick/YouTube o se va rifatto l'accesso.
    // Un rinnovo alla volta: Kick cambia il codice di rinnovo ogni volta, e due rinnovi insieme lo bruciavano.
    private val platformLock = Any()
    fun platformToken(): String? = synchronized(platformLock) { platformTokenNow() }

    private fun platformTokenNow(): String? {
        synchronized(lock) {
            if (platform == Platform.TWITCH) return null
            val access = prefs.getString("p_access", "").orEmpty()
            if (access.isNotEmpty() && prefs.getLong("p_exp", 0) - 120 > System.currentTimeMillis() / 1000) return access
            val refresh = prefs.getString("p_refresh", "").orEmpty()
            if (refresh.isEmpty()) return null
        }
        val pb = accessToken() ?: return null
        val path = if (platform == Platform.KICK) "kick" else "google"
        val refresh = prefs.getString("p_refresh", "").orEmpty()
        return try {
            val res = Http.request(
                "POST", "${Config.FILES_URL}/v1/oauth/$path/token",
                mapOf("Content-Type" to "application/json", "Authorization" to "Bearer $pb"),
                JSONObject().put("refresh_token", refresh).toString()
            )
            if (!res.ok) return null
            val o = JSONObject(res.body)
            val a = o.optString("access_token")
            if (a.isEmpty()) return null
            val e = prefs.edit().putString("p_access", a)
                .putLong("p_exp", System.currentTimeMillis() / 1000 + o.optLong("expires_in", 3600))
            o.optString("refresh_token").takeIf { it.isNotEmpty() }?.let { e.putString("p_refresh", it) }
            e.apply()
            a
        } catch (_: Exception) {
            null
        }
    }

    // Restituisce un token valido (lo rinnova se sta per scadere). Bloccante. Null se non collegato.
    fun accessToken(): String? {
        synchronized(lock) {
            val refresh = prefs.getString("refresh", "").orEmpty()
            if (refresh.isEmpty()) return null
            val access = prefs.getString("access", "").orEmpty()
            val expiresAt = prefs.getLong("expires_at", 0)
            if (access.isNotEmpty() && expiresAt - 120 > System.currentTimeMillis() / 1000) return access

            val body = JSONObject().put("refresh_token", refresh).toString()
            val res = try {
                Http.request(
                    "POST", "${Config.SUPABASE_URL}/auth/v1/token?grant_type=refresh_token",
                    Http.supabaseHeaders(), body
                )
            } catch (e: Exception) {
                return null
            }
            // Si esce dall'account SOLO se il server dice chiaramente che la sessione non vale più. Troppe
            // richieste (429), server in pausa e altri errori passeggeri: si riprova dopo (prima si usciva da soli,
            // anche in piena diretta)
            if (res.status in 400..499) {
                val gone = res.status in listOf(400, 401, 403) && listOf("refresh_token", "Invalid Refresh Token",
                    "invalid_grant", "session_not_found", "user_not_found").any { res.body.contains(it) }
                if (gone) clear()
                return null
            }
            if (!res.ok || !applyTokenResponse(res.body)) return null
            return prefs.getString("access", null)
        }
    }

    fun logout() {
        val token = prefs.getString("access", "").orEmpty()
        clear()
        if (token.isNotEmpty()) {
            Thread {
                try {
                    Http.request("POST", "${Config.SUPABASE_URL}/auth/v1/logout?scope=local", Http.supabaseHeaders(token), "{}")
                } catch (_: Exception) {
                }
            }.start()
        }
    }

    // È entrato un altro account senza passare da «Esci»: via i permessi di quello di prima (Twitch, Kick, YouTube),
    // così non si mescolano, e la sua sessione si chiude anche sul server
    private fun forgetPrevious() {
        if (loggedIn) logout()
    }

    private fun clear() {
        prefs.edit().remove("access").remove("refresh").remove("expires_at").remove("uid").remove("name").remove("login")
            .remove("platform").remove("avatar").remove("p_access").remove("p_refresh").remove("p_exp").remove("p_channel").apply()
        TwitchApi.clear()
    }

    private fun applyTokenResponse(body: String): Boolean {
        val o = try {
            JSONObject(body)
        } catch (e: Exception) {
            return false
        }
        val access = o.optString("access_token")
        val refresh = o.optString("refresh_token")
        if (access.isEmpty() || refresh.isEmpty()) return false
        var exp = o.optLong("expires_at", 0)
        if (exp <= 0) exp = System.currentTimeMillis() / 1000 + o.optLong("expires_in", 3600)
        val edit = prefs.edit().putString("access", access).putString("refresh", refresh).putLong("expires_at", exp)
        val user = o.optJSONObject("user")
        if (user != null) {
            edit.putString("uid", user.optString("id"))
            edit.putString("name", pickName(user))
            edit.putString("login", pickLogin(user))
            edit.putString("avatar", user.optJSONObject("user_metadata")?.optString("avatar_url").orEmpty())
        }
        edit.commit()
        val pAccess = o.optString("provider_token")
        val pRefresh = o.optString("provider_refresh_token")
        if (pAccess.isNotEmpty() && pRefresh.isNotEmpty()) TwitchApi.saveLoginTokens(pAccess, pRefresh)
        return true
    }

    private fun pickName(user: JSONObject): String {
        val meta = user.optJSONObject("user_metadata")
        if (meta != null) {
            for (key in listOf("nickname", "preferred_username", "name", "full_name", "user_name", "slug")) {
                val v = meta.optString(key)
                if (v.isNotEmpty()) return v
            }
        }
        return user.optString("email")
    }

    private fun pickLogin(user: JSONObject): String {
        val meta = user.optJSONObject("user_metadata") ?: return ""
        for (key in listOf("name", "preferred_username", "user_name", "slug")) {
            val v = meta.optString(key).trim().lowercase()
            // Twitch: lettere, numeri e _; Kick e YouTube anche - e .
            if (v.matches(Regex("[a-z0-9_.-]{2,40}"))) return v
        }
        return ""
    }

    fun serverMessage(body: String): String {
        try {
            val o = JSONObject(body)
            for (key in listOf("error_description", "msg", "message", "error")) {
                val v = o.optString(key)
                if (v.isNotEmpty()) return v
            }
        } catch (_: Exception) {
        }
        return body.take(200)
    }

    private fun randomVerifier(): String {
        val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"
        val rnd = SecureRandom()
        return (1..64).map { chars[rnd.nextInt(chars.length)] }.joinToString("")
    }
}
