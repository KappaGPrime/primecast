package com.kappagprime.primebroadcaster

import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

// Collegamento breve con OBS del proprio canale (stessa stanza della Regia), per il passaggio
// della diretta tra telefono e PC: chiede lo stato o manda un comando e aspetta la risposta.
object ObsLink {
    class State(val online: Boolean, val streaming: Boolean)

    private val client = OkHttpClient.Builder().pingInterval(15, TimeUnit.SECONDS).build()
    private val main = Handler(Looper.getMainLooper())

    // Comando a OBS con una richiesta normale (più affidabile del collegamento continuo mentre si è in
    // diretta): il server risponde quando OBS l'ha eseguito. done arriva sul thread principale.
    fun command(cmd: String, done: (ok: Boolean, error: String?) -> Unit) {
        // prima il collegamento già aperto del telefono «pronto»; se non c'è o non risponde, la richiesta normale
        val t0 = System.currentTimeMillis()
        Diag.step("comando $cmd")
        val sent = Pronto.command(cmd, 25_000) { ok, err ->
            Diag.step("comando $cmd (collegamento aperto): ${if (ok) "ok" else err} in ${System.currentTimeMillis() - t0} ms")
            // niente secondo tentativo: OBS potrebbe averlo già eseguito in ritardo (due passaggi insieme)
            done(ok, if (err == "OBS non è collegato") L.t("Il server non vede OBS collegato alla regia.") else err)
        }
        if (!sent) commandHttp(cmd, done)
    }

    private fun commandHttp(cmd: String, done: (ok: Boolean, error: String?) -> Unit) {
        val t0 = System.currentTimeMillis()
        val finish: (Boolean, String?) -> Unit = { ok, err ->
            Diag.step("comando $cmd (richiesta): ${if (ok) "ok" else err} in ${System.currentTimeMillis() - t0} ms")
            done(ok, err)
        }
        commandHttpRaw(cmd, finish)
    }

    private fun commandHttpRaw(cmd: String, done: (ok: Boolean, error: String?) -> Unit) {
        Thread {
            var ok = false
            var err: String? = null
            try {
                val token = Auth.accessToken() ?: throw Exception(L.t("Accesso scaduto: rientra con Twitch."))
                val url = Config.REGIA_URL.replace("wss://", "https://").replace("/connect", "/cmd") +
                    "?owner=" + URLEncoder.encode(Auth.userId, "UTF-8")
                val req = Request.Builder().url(url)
                    .header("Authorization", "Bearer $token")
                    .post(okhttp3.RequestBody.create(null, JSONObject().put("cmd", cmd).toString()))
                    .build()
                client.newBuilder().callTimeout(30, TimeUnit.SECONDS).build().newCall(req).execute().use { r ->
                    val body = try { JSONObject(r.body?.string().orEmpty()) } catch (_: Exception) { JSONObject() }
                    ok = r.isSuccessful && body.optBoolean("ok")
                    if (!ok) err = body.optString("error").ifEmpty { L.t("errore del server (${r.code})") }
                        .let { if (it == "OBS non è collegato") L.t("Il server non vede OBS collegato alla regia.") else it }
                }
            } catch (e: Exception) {
                err = e.message ?: L.t("Server della regia non raggiungibile.")
            }
            main.post { done(ok, err) }
        }.start()
    }

    // cmd = null: solo lo stato. done arriva sul thread principale.
    fun request(cmd: JSONObject?, timeoutMs: Long = 6000, done: (ok: Boolean, state: State?, error: String?) -> Unit) {
        Thread {
            val token = Auth.accessToken()
            if (token == null) {
                main.post { done(false, null, L.t("Accesso scaduto: rientra con Twitch.")) }
                return@Thread
            }
            var finished = false
            var lastState: State? = null
            var socket: WebSocket? = null
            var opened = false
            fun finish(ok: Boolean, err: String?) {
                synchronized(this) {
                    if (finished) return
                    finished = true
                }
                socket?.close(1000, null)
                val st = lastState
                main.post { done(ok, st, err) }
            }
            val req = Request.Builder()
                .url("${Config.REGIA_URL}?role=phone&owner=${URLEncoder.encode(Auth.userId, "UTF-8")}")
                .header("Authorization", "Bearer $token")
                .build()
            socket = client.newWebSocket(req, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    opened = true
                    // il comando parte subito: se OBS non c'è, risponde il server
                    if (cmd != null) webSocket.send(JSONObject(cmd.toString()).put("t", "cmd").put("id", 1).toString())
                    webSocket.send(JSONObject().put("t", "need_state").toString())
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val m = try { JSONObject(text) } catch (_: Exception) { return }
                    when (m.optString("t")) {
                        "state" -> {
                            lastState = State(true, m.optBoolean("streaming"))
                            if (cmd == null) finish(true, null)
                        }
                        "result" -> finish(
                            m.optBoolean("ok"),
                            m.optString("error").ifEmpty { null }?.let { if (it == "OBS non è collegato") L.t("Il server non vede OBS collegato alla regia.") else it }
                        )
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    finish(false, L.t("Server della regia non raggiungibile (${response?.code ?: t.javaClass.simpleName})."))
                }
            })
            main.postDelayed({
                Thread { finish(
                    cmd == null && lastState != null,
                    if (!opened) L.t("Collegamento con la regia non riuscito.") else if (lastState == null) L.t("OBS non ha mandato il suo stato.") else L.t("OBS non ha risposto al comando.")
                ) }.start()
            }, timeoutMs)
        }.start()
    }
}
