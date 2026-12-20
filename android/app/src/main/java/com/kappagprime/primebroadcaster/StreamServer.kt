package com.kappagprime.primebroadcaster

import android.util.Log
import org.json.JSONObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.URLEncoder
import java.util.concurrent.LinkedBlockingQueue
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

// Il telefono aspetta OBS sulla rete locale (come scrcpy: video H.264 grezzo, nessun buffer).
// È il PC che si collega, quindi su Windows non serve aprire porte nel firewall.
// Tutto viaggia cifrato (AES-GCM) con una chiave ricavata dalla parola d'ordine che il PC legge
// dal cloud tramite l'account: chi non ha l'account non può né vedere né collegarsi.
//
// Protocollo:
//   telefono -> PC: "PBR2" + 16 byte casuali (nonceP)
//   PC -> telefono: 16 byte casuali (nonceC) + messaggio cifrato "HELLO-OBS"
//   chiave = SHA-256(parola d'ordine + nonceP + nonceC), primi 16 byte
//   ogni messaggio: [lunghezza u32][dati cifrati + tag]; IV = "PB" + direzione + 0 + contatore u64
//   contenuto: [tipo u8][flag u8][canali u8][0][tempo in µs i64][dati]
class StreamServer(
    private val passphrase: String,
    private val onClient: (connected: Boolean, address: String?) -> Unit,
    private val onKeyFrameNeeded: () -> Unit,
) {
    companion object {
        private const val TAG = "PB-Server"
        const val TYPE_VIDEO = 2
        const val TYPE_AUDIO = 3
        const val TYPE_KEYFRAME_REQUEST = 10
        const val FLAG_KEY = 1
        private const val MAX_QUEUED_BYTES = 1_500_000L // oltre: la rete non tiene il passo
        private val MAGIC = byteArrayOf('P'.code.toByte(), 'B'.code.toByte(), 'R'.code.toByte(), '2'.code.toByte())
        private val HELLO = "HELLO-OBS".toByteArray(Charsets.US_ASCII)
    }

    private class Packet(val data: ByteArray, val video: Boolean)

    var port = 0
        private set

    private var server: ServerSocket? = null
    @Volatile private var running = false
    @Volatile private var session: Session? = null
    private var acceptThread: Thread? = null

    val hasClient get() = session != null

    fun start() {
        var lastError: Exception? = null
        for (p in Config.FIRST_PORT..Config.LAST_PORT) {
            try {
                val s = ServerSocket()
                s.reuseAddress = true
                s.bind(InetSocketAddress(p), 2)
                server = s
                port = p
                break
            } catch (e: Exception) {
                lastError = e
            }
        }
        val s = server ?: throw IllegalStateException(L.t("Nessuna porta libera: ${lastError?.message}"))
        running = true
        acceptThread = Thread({
            while (running) {
                try {
                    val socket = s.accept()
                    Thread({ handshake(socket) }, "pb-handshake").start()
                } catch (e: Exception) {
                    if (running) Log.w(TAG, "accept: ${e.message}")
                }
            }
        }, "pb-accept").apply { start() }
    }

    private fun handshake(socket: Socket) {
        try {
            socket.tcpNoDelay = true
            socket.sendBufferSize = 2 * 1024 * 1024
            socket.soTimeout = 5000
        } catch (_: Exception) {
        }
        handshake(socket.getInputStream(), socket.getOutputStream(), socket.inetAddress?.hostAddress,
            ready = { try { socket.soTimeout = 0 } catch (_: Exception) {} },
            closer = { try { socket.close() } catch (_: Exception) {} })
    }

    private fun handshake(rawIn: InputStream, rawOut: OutputStream, address: String?, ready: () -> Unit, closer: () -> Unit) {
        try {
            val input = DataInputStream(rawIn)
            val output = DataOutputStream(rawOut)
            val nonceP = ByteArray(16).also { SecureRandom().nextBytes(it) }
            output.write(MAGIC)
            output.write(nonceP)
            output.flush()

            val nonceC = ByteArray(16)
            input.readFully(nonceC)
            val len = input.readInt()
            if (len !in 16..1024) throw IOException(L.t("saluto non valido"))
            val sealed = ByteArray(len)
            input.readFully(sealed)

            val key = MessageDigest.getInstance("SHA-256").run {
                update(passphrase.toByteArray(Charsets.UTF_8))
                update(nonceP)
                update(nonceC)
                digest()
            }.copyOf(16)
            val hello = open(key, 2, 0, sealed) ?: throw IOException("chiave sbagliata")
            if (!hello.contentEquals(HELLO)) throw IOException(L.t("saluto non valido"))

            ready()
            val newSession = Session(closer, input, output, key)
            val old = session
            session = newSession
            old?.close()
            Log.i(TAG, "OBS collegato da $address")
            onClient(true, address)
            onKeyFrameNeeded()
            newSession.start()
        } catch (e: Exception) {
            Log.w(TAG, "collegamento rifiutato: ${e.message}")
            closer()
        }
    }

    private inner class Session(
        val closer: () -> Unit,
        val input: DataInputStream,
        val output: DataOutputStream,
        val key: ByteArray,
    ) {
        private val queue = LinkedBlockingDeque<Packet>()
        private val queuedBytes = AtomicLong(0)
        private var counter = 0L
        @Volatile var closed = false
        @Volatile var waitKey = true // si parte sempre da un fotogramma chiave

        fun start() {
            Thread({ sendLoop() }, "pb-send").apply {
                priority = Thread.MAX_PRIORITY
                start()
            }
            Thread({ readLoop() }, "pb-read").start()
        }

        fun offer(type: Int, flags: Int, channels: Int, tsUs: Long, payload: ByteArray) {
            if (closed) return
            val video = type == TYPE_VIDEO
            if (video) {
                val key = flags and FLAG_KEY != 0
                if (queuedBytes.get() > MAX_QUEUED_BYTES) {
                    // La rete è rimasta indietro: si butta il video in coda e si riparte da un
                    // fotogramma chiave, così il ritardo non si accumula mai.
                    queue.removeIf { it.video }
                    recount()
                    waitKey = true
                    onKeyFrameNeeded()
                }
                if (waitKey && !key) return
                if (key) waitKey = false
            }
            val plain = ByteBuffer.allocate(12 + payload.size)
                .put(type.toByte()).put(flags.toByte()).put(channels.toByte()).put(0)
                .putLong(tsUs).put(payload).array()
            queue.offer(Packet(plain, video))
            queuedBytes.addAndGet(plain.size.toLong())
        }

        private fun recount() {
            queuedBytes.set(queue.sumOf { it.data.size.toLong() })
        }

        private fun sendLoop() {
            try {
                while (!closed) {
                    val p = queue.poll(200, TimeUnit.MILLISECONDS) ?: continue
                    queuedBytes.addAndGet(-p.data.size.toLong())
                    val sealed = seal(key, 1, counter++, p.data)
                    output.writeInt(sealed.size)
                    output.write(sealed)
                    if (queue.isEmpty()) output.flush()
                }
            } catch (e: Exception) {
                if (!closed) Log.i(TAG, "OBS scollegato: ${e.message}")
            }
            end()
        }

        private fun readLoop() {
            var rx = 0L
            try {
                while (!closed) {
                    val len = input.readInt()
                    if (len !in 16..65536) break
                    val sealed = ByteArray(len)
                    input.readFully(sealed)
                    val plain = open(key, 2, ++rx, sealed) ?: break
                    if (plain.isNotEmpty() && plain[0].toInt() == TYPE_KEYFRAME_REQUEST) onKeyFrameNeeded()
                }
            } catch (_: Exception) {
            }
            end()
        }

        private fun end() {
            if (closed) return
            close()
            if (session === this) {
                session = null
                onClient(false, null)
            }
        }

        fun close() {
            closed = true
            queue.clear()
            closer()
        }
    }

    fun sendVideo(data: ByteArray, tsUs: Long, keyFrame: Boolean) {
        session?.offer(TYPE_VIDEO, if (keyFrame) FLAG_KEY else 0, 0, tsUs, data)
    }

    fun sendAudio(pcm: ByteArray, tsUs: Long, channels: Int) {
        session?.offer(TYPE_AUDIO, 0, channels, tsUs, pcm)
    }

    private fun iv(direction: Int, counter: Long): ByteArray =
        ByteBuffer.allocate(12).put('P'.code.toByte()).put('B'.code.toByte()).put(direction.toByte()).put(0)
            .putLong(counter).array()

    private fun seal(key: ByteArray, direction: Int, counter: Long, plain: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv(direction, counter)))
        return c.doFinal(plain)
    }

    private fun open(key: ByteArray, direction: Int, counter: Long, sealed: ByteArray): ByteArray? = try {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv(direction, counter)))
        c.doFinal(sealed)
    } catch (_: Exception) {
        null
    }

    // ---- ponte via internet: quando OBS non è sulla stessa rete (telefono col 5G / 4G) -----------
    // Il telefono resta collegato al ponte del cloud; quando OBS lo chiama da lì, il ponte manda
    // «start» e parte lo stesso saluto cifrato della rete di casa. Il ponte vede solo byte cifrati.
    private val http = OkHttpClient.Builder().pingInterval(15, TimeUnit.SECONDS).build()
    @Volatile var relayOnline = false
        private set

    private inner class RelayConn(val ws: WebSocket) {
        private val incoming = LinkedBlockingQueue<ByteArray>()
        @Volatile var closed = false
        private val EOF = ByteArray(0)
        fun feed(b: ByteArray) { if (!closed) incoming.offer(b) }
        fun finish() { incoming.offer(EOF) }
        val input = object : InputStream() {
            private var cur: ByteArray? = null
            private var pos = 0
            private fun fill(): Boolean {
                while (cur == null || pos >= cur!!.size) {
                    if (closed) return false
                    val n = incoming.poll(500, TimeUnit.MILLISECONDS) ?: continue
                    if (n === EOF) { closed = true; return false }
                    cur = n; pos = 0
                }
                return true
            }
            override fun read(): Int = if (!fill()) -1 else (cur!![pos++].toInt() and 0xff)
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                if (!fill()) return -1
                val n = minOf(len, cur!!.size - pos)
                System.arraycopy(cur!!, pos, b, off, n)
                pos += n
                return n
            }
        }
        val output = object : OutputStream() {
            private val buf = ByteArrayOutputStream(64 * 1024)
            override fun write(b: Int) { buf.write(b); if (buf.size() >= 256 * 1024) flush() }
            override fun write(b: ByteArray, off: Int, len: Int) { buf.write(b, off, len); if (buf.size() >= 256 * 1024) flush() }
            override fun flush() {
                if (buf.size() == 0) return
                if (closed) throw IOException("ponte chiuso")
                if (!ws.send(buf.toByteArray().toByteString())) throw IOException("ponte chiuso")
                buf.reset()
                // la rete del telefono non tiene il passo: si aspetta (e la coda di prima butta il video vecchio)
                var waited = 0
                while (ws.queueSize() > 1_500_000 && !closed && waited < 3000) { Thread.sleep(10); waited += 10 }
            }
        }
        fun close() { closed = true; incoming.offer(EOF) }
    }

    // Il telefono aspetta il PC su due ponti insieme: quello sulla nostra VPS (più diretto, niente limiti
    // di Cloudflare) e quello su Cloudflare (riserva se la VPS è spenta o irraggiungibile). Il plugin prova
    // prima la VPS e, se lì il telefono non c'è, passa a Cloudflare: si usa quello dove arriva il PC.
    private val relaySockets = java.util.concurrent.ConcurrentHashMap<String, WebSocket>()
    private val relayUp = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    fun startRelay(deviceId: String) {
        val dev = URLEncoder.encode(deviceId, "UTF-8")
        relayLoop("cloud") { token ->
            if (!AppConfig.relay) null
            else Request.Builder()
                .url(Config.FILES_URL.replace("https://", "wss://") + "/v1/pipe?role=phone&dev=" + dev)
                .header("Authorization", "Bearer $token")
                .build()
        }
        relayLoop("vps") { token ->
            // biglietto dal cloud (vale 10 minuti, si chiede a ogni collegamento)
            val res = Http.request("GET", "${Config.FILES_URL}/v1/irl/pipe?dev=$dev", mapOf("Authorization" to "Bearer $token"), null)
            val o = if (res.ok) runCatching { JSONObject(res.body) }.getOrNull() else null
            if (o == null || !o.optBoolean("ready")) null
            else Request.Builder()
                .url(o.optString("url") + "?role=phone&dev=" + dev + "&t=" + URLEncoder.encode(o.optString("ticket"), "UTF-8"))
                .build()
        }
    }

    private fun relayLoop(name: String, makeRequest: (String) -> Request?) {
        Thread({
            var backoff = 2000L
            var conn: RelayConn? = null
            while (running) {
                val token = Auth.accessToken()
                if (token == null) { Thread.sleep(5000); continue }
                val req = try { makeRequest(token) } catch (_: Exception) { null }
                // ponte spento dal server o VPS non pronta: si riprova più tardi
                if (req == null) { Thread.sleep(60_000); if (name == "cloud") AppConfig.refresh(); continue }
                val done = java.util.concurrent.CountDownLatch(1)
                val ws = http.newWebSocket(req, object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        relayUp[name] = true; relayOnline = true; backoff = 2000L
                    }
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        when (text) {
                            "start" -> {
                                conn?.close()
                                val c = RelayConn(webSocket)
                                conn = c
                                Thread({
                                    handshake(c.input, c.output, "internet", ready = {}, closer = { c.close() })
                                }, "pb-relay-handshake-$name").start()
                            }
                            "end" -> conn?.finish()
                        }
                    }
                    override fun onMessage(webSocket: WebSocket, bytes: ByteString) { conn?.feed(bytes.toByteArray()) }
                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { conn?.close(); done.countDown() }
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { conn?.close(); done.countDown() }
                })
                relaySockets[name] = ws
                done.await()
                relaySockets.remove(name)
                relayUp[name] = false
                relayOnline = relayUp.values.any { it }
                if (running) { Thread.sleep(backoff); backoff = minOf(backoff * 2, 30_000L) }
            }
            conn?.close()
        }, "pb-relay-$name").apply { isDaemon = true; start() }
    }

    fun stop() {
        running = false
        relaySockets.values.forEach { it.close(1000, null) }
        session?.close()
        session = null
        try {
            server?.close()
        } catch (_: Exception) {
        }
        server = null
        acceptThread?.interrupt()
    }
}
