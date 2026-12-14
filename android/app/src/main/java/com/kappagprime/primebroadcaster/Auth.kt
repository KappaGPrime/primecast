package com.kappagprime.primebroadcaster

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.util.Base64
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom

// Sessione dell'utente: accesso con Twitch tramite Supabase (OAuth con PKCE), come nel plugin OBS.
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

    // Indirizzo da aprire nel browser per accedere con Twitch.
    fun loginUrl(): Uri {
        val verifier = randomVerifier()
        prefs.edit().putString("verifier", verifier).apply()
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        val challenge = Base64.encodeToString(digest, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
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
        val code = uri.getQueryParameter("code")
        if (code.isNullOrEmpty()) {
            return uri.getQueryParameter("error_description") ?: "Accesso annullato."
        }
        val verifier = prefs.getString("verifier", "").orEmpty()
        if (verifier.isEmpty()) return "Accesso scaduto: riprova."
        val body = JSONObject().put("auth_code", code).put("code_verifier", verifier).toString()
        return try {
            val res = Http.request(
                "POST", "${Config.SUPABASE_URL}/auth/v1/token?grant_type=pkce", Http.supabaseHeaders(), body
            )
            if (!res.ok) serverMessage(res.body)
            else if (!applyTokenResponse(res.body)) "Risposta del server non valida."
            else {
                prefs.edit().remove("verifier").apply()
                null
            }
        } catch (e: Exception) {
            "Connessione non riuscita: ${e.message}"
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
            if (res.status in 400..499) {
                clear()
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

    private fun clear() {
        prefs.edit().remove("access").remove("refresh").remove("expires_at").remove("uid").remove("name").remove("login").apply()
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
            if (v.matches(Regex("[a-z0-9_]{2,25}"))) return v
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
