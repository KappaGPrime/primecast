package com.kappagprime.primebroadcaster

import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import kotlin.random.Random

// Un messaggio della chat, già pronto da mostrare.
class ChatLine(
    val name: String,
    val color: String?,
    val text: String,
    // null = messaggio normale; altrimenti il tipo di evento (sub, resub, subgift, raid, bits, ...)
    val event: String? = null,
    val system: String? = null,
    // Emote di Twitch nel testo: (inizio, fine compresa, id), in caratteri Unicode come le manda Twitch
    val emotes: List<Triple<Int, Int, String>> = emptyList(),
)

// Chat di Twitch in sola lettura (accesso anonimo, come fa la chat incorporata nei siti).
// Ricollegamento automatico finché non si chiama stop().
class TwitchChat(private val onLine: (ChatLine) -> Unit, private val onState: (String) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder().pingInterval(30, TimeUnit.SECONDS).build()
    private var socket: WebSocket? = null
    private var channel = ""
    private var running = false
    private var generation = 0
    private var backoff = 2_000L

    fun start(login: String) {
        val l = login.lowercase()
        if (running && l == channel) return
        stop()
        if (l.isEmpty()) return
        channel = l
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
        onState(L.t("Collegamento alla chat…"))
        val req = Request.Builder().url("wss://irc-ws.chat.twitch.tv:443").build()
        socket = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send("CAP REQ :twitch.tv/tags twitch.tv/commands")
                webSocket.send("PASS SCHMOOPIIE")
                webSocket.send("NICK justinfan${Random.nextInt(10000, 99999)}")
                webSocket.send("JOIN #$channel")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                for (raw in text.split("\r\n")) {
                    if (raw.isEmpty()) continue
                    if (raw.startsWith("PING")) {
                        webSocket.send("PONG :tmi.twitch.tv")
                        continue
                    }
                    val line = parse(raw) ?: continue
                    main.post { if (gen == generation) handle(line) }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = retry(gen)
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = retry(gen)
        })
    }

    private fun retry(gen: Int) {
        main.post {
            if (gen != generation || !running) return@post
            onState(L.t("Chat scollegata, riprovo…"))
            val wait = backoff
            backoff = (backoff * 2).coerceAtMost(30_000)
            main.postDelayed({ if (gen == generation && running) connect() }, wait)
        }
    }

    private class Irc(val tags: Map<String, String>, val command: String, val params: List<String>, val trailing: String?)

    private fun handle(m: Irc) {
        when (m.command) {
            "001" -> {}
            "JOIN" -> {
                backoff = 2_000
                onState(L.t("Chat di #$channel"))
            }
            "PRIVMSG" -> {
                var text = m.trailing ?: return
                // /me
                if (text.startsWith("\u0001ACTION ") && text.endsWith("\u0001")) text = text.substring(8, text.length - 1)
                val name = m.tags["display-name"].orEmpty().ifEmpty { "?" }
                val bits = m.tags["bits"]?.toIntOrNull() ?: 0
                if (bits > 0) {
                    onLine(ChatLine(name, m.tags["color"], text, "bits", L.t("$name ha mandato $bits bit")))
                } else {
                    val event = if (m.tags["msg-id"] == "highlighted-message") "highlight" else null
                    onLine(ChatLine(name, m.tags["color"], text, event, emotes = parseEmotes(m.tags["emotes"])))
                }
            }
            "USERNOTICE" -> {
                val id = m.tags["msg-id"].orEmpty()
                val system = m.tags["system-msg"].orEmpty()
                val name = m.tags["display-name"].orEmpty()
                val event = when (id) {
                    "sub", "resub" -> id
                    "subgift", "submysterygift", "anonsubgift", "giftpaidupgrade", "anongiftpaidupgrade" -> "subgift"
                    "raid" -> "raid"
                    "announcement" -> "announcement"
                    else -> "notice"
                }
                onLine(ChatLine(name, m.tags["color"], m.trailing.orEmpty(), event, system.ifEmpty { id }))
            }
            "NOTICE" -> {
                val t = m.trailing.orEmpty()
                if (t.isNotEmpty()) onLine(ChatLine("", null, "", "notice", t))
            }
            "RECONNECT" -> socket?.close(1000, null)
        }
    }

    private fun parse(raw: String): Irc? {
        var rest = raw
        val tags = HashMap<String, String>()
        if (rest.startsWith("@")) {
            val sp = rest.indexOf(' ')
            if (sp < 0) return null
            for (kv in rest.substring(1, sp).split(';')) {
                val eq = kv.indexOf('=')
                if (eq > 0) tags[kv.substring(0, eq)] = unescape(kv.substring(eq + 1))
            }
            rest = rest.substring(sp + 1)
        }
        if (rest.startsWith(":")) {
            val sp = rest.indexOf(' ')
            if (sp < 0) return null
            rest = rest.substring(sp + 1)
        }
        var trailing: String? = null
        val ti = rest.indexOf(" :")
        if (ti >= 0) {
            trailing = rest.substring(ti + 2)
            rest = rest.substring(0, ti)
        }
        val parts = rest.split(' ').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        return Irc(tags, parts[0], parts.drop(1), trailing)
    }

    // "25:0-4,12-16/1902:6-10" -> [(0,4,25), (12,16,25), (6,10,1902)]
    private fun parseEmotes(tag: String?): List<Triple<Int, Int, String>> {
        if (tag.isNullOrEmpty()) return emptyList()
        val out = mutableListOf<Triple<Int, Int, String>>()
        for (group in tag.split('/')) {
            val colon = group.indexOf(':')
            if (colon <= 0) continue
            val id = group.substring(0, colon)
            for (range in group.substring(colon + 1).split(',')) {
                val dash = range.indexOf('-')
                if (dash <= 0) continue
                val a = range.substring(0, dash).toIntOrNull() ?: continue
                val b = range.substring(dash + 1).toIntOrNull() ?: continue
                out += Triple(a, b, id)
            }
        }
        return out.sortedBy { it.first }
    }

    private fun unescape(v: String): String {
        if (!v.contains('\\')) return v
        val sb = StringBuilder()
        var i = 0
        while (i < v.length) {
            val c = v[i]
            if (c == '\\' && i + 1 < v.length) {
                when (v[i + 1]) {
                    's' -> sb.append(' ')
                    ':' -> sb.append(';')
                    '\\' -> sb.append('\\')
                    'r' -> {}
                    'n' -> sb.append(' ')
                    else -> sb.append(v[i + 1])
                }
                i += 2
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }
}
