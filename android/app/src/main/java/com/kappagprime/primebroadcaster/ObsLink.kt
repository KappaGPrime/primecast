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

    // cmd = null: solo lo stato. done arriva sul thread principale.
    fun request(cmd: JSONObject?, timeoutMs: Long = 6000, done: (ok: Boolean, state: State?, error: String?) -> Unit) {
        Thread {
            val token = Auth.accessToken()
            if (token == null) {
                main.post { done(false, null, "Accesso scaduto: rientra con Twitch.") }
                return@Thread
            }
            var finished = false
            var lastState: State? = null
            var socket: WebSocket? = null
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
                    webSocket.send(JSONObject().put("t", "need_state").toString())
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val m = try { JSONObject(text) } catch (_: Exception) { return }
                    when (m.optString("t")) {
                        "state" -> {
                            lastState = State(true, m.optBoolean("streaming"))
                            if (cmd == null) finish(true, null)
                            else if (!m.has("sent")) {
                                // prima lo stato, poi il comando (una volta sola)
                                if (cmd.optBoolean("_sent")) return
                                cmd.put("_sent", true)
                                webSocket.send(JSONObject(cmd.toString()).put("t", "cmd").put("id", 1).toString())
                            }
                        }
                        "result" -> finish(m.optBoolean("ok"), m.optString("error").ifEmpty { null })
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    finish(false, "OBS non raggiungibile.")
                }
            })
            main.postDelayed({
                Thread { finish(cmd == null && lastState != null, if (lastState == null) "OBS non è collegato." else "OBS non ha risposto.") }.start()
            }, timeoutMs)
        }.start()
    }
}
