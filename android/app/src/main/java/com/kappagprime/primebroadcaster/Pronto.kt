package com.kappagprime.primebroadcaster

import android.content.Context
import android.os.Handler
import android.os.Looper
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

// Telefono «pronto»: mentre l'app è aperta resta collegato alla stanza della regia, così il plugin
// in OBS lo vede e, quando premi «Interrompi diretta», può passargli la diretta (arriva «take_live»).
object Pronto {
    private val client = Http.base.newBuilder().pingInterval(20, TimeUnit.SECONDS).build()
    private val main = Handler(Looper.getMainLooper())
    private var on = false
    private var socket: WebSocket? = null
    private var backoff = 2_000L
    private var ctx: Context? = null
    private var onTake: ((String) -> Unit)? = null
    @Volatile private var open = false
    private var nextId = 1
    private val waiting = HashMap<String, (Boolean, String?) -> Unit>()

    val ready get() = on && open

    // Comando a OBS sul collegamento già aperto (risposta sul thread principale; null se non collegato)
    fun command(cmd: String, timeoutMs: Long, done: (ok: Boolean, error: String?) -> Unit): Boolean {
        val ws = socket
        if (!ready || ws == null) return false
        val id = "p" + (nextId++)
        waiting[id] = done
        if (!ws.send(JSONObject().put("t", "cmd").put("cmd", cmd).put("id", id).toString())) {
            waiting.remove(id)
            return false
        }
        main.postDelayed({ answer(id, false, L.t("OBS non ha risposto in tempo.")) }, timeoutMs)
        return true
    }

    fun start(context: Context, take: (pc: String) -> Unit) {
        onTake = take
        if (on || Demo.on || Auth.userId.isEmpty()) return
        on = true
        ctx = context.applicationContext
        backoff = 2_000
        if (socket == null) connect()
    }

    // App in secondo piano: ci si stacca, ma se un comando a OBS aspetta ancora la risposta (es. «Passa al PC» e
    // poi schermo spento) si resta collegati finché arriva: prima il telefono non sapeva mai che OBS era partito
    // e continuava a trasmettere anche lui.
    fun stop() {
        if (!on) return
        on = false
        if (waiting.isEmpty()) closeNow()
    }

    private fun closeNow() {
        val s = socket
        socket = null
        open = false
        s?.close(1000, "app chiusa")
    }

    private fun answer(id: String, ok: Boolean, err: String?) {
        waiting.remove(id)?.invoke(ok, err)
        if (!on && waiting.isEmpty()) closeNow()
    }

    private fun connect() {
        if (!on) return
        val c = ctx ?: return
        thread(name = "pb-pronto") {
            val token = Auth.accessToken()
            main.post {
                if (!on || socket != null) return@post
                if (token == null) { main.postDelayed({ connect() }, 10_000); return@post }
                val dev = URLEncoder.encode(Presence.deviceName(c), "UTF-8")
                val req = Request.Builder()
                    .url("${Config.REGIA_URL}?role=ic&kind=pronto&dev=$dev&owner=${URLEncoder.encode(Auth.userId, "UTF-8")}")
                    .header("Authorization", "Bearer $token").build()
                socket = client.newWebSocket(req, object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: okhttp3.Response) {
                        backoff = 2_000
                        open = true
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val m = try { JSONObject(text) } catch (_: Exception) { return }
                        if (m.optString("t") == "result" && m.optString("id").startsWith("p")) {
                            val id = m.optString("id")
                            val ok = m.optBoolean("ok")
                            val err = m.optString("error").ifEmpty { null }.takeIf { it != "null" }
                            main.post { answer(id, ok, err) }
                            return
                        }
                        if (m.optString("t") == "take_live") {
                            val pc = m.optString("from")
                            main.post { if (on) onTake?.invoke(pc) }
                        }
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = retry(webSocket)
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: okhttp3.Response?) = retry(webSocket)
                })
            }
        }
    }

    private fun retry(ws: WebSocket) {
        main.post {
            if (socket !== ws) return@post
            open = false
            socket = null
            if (!on) return@post
            main.postDelayed({ connect() }, backoff)
            backoff = minOf(backoff * 2, 30_000)
        }
    }
}
