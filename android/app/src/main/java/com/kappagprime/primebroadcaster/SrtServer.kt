package com.kappagprime.primebroadcaster

import android.util.Log
import io.github.thibaultbee.srtdroid.core.Srt
import io.github.thibaultbee.srtdroid.core.enums.SockOpt
import io.github.thibaultbee.srtdroid.core.enums.Transtype
import io.github.thibaultbee.srtdroid.core.models.SrtSocket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

// Il telefono aspetta OBS in SRT (modo "listener"): è il PC che si collega, così su Windows
// non serve aprire nessuna porta nel firewall. Il flusso è cifrato con una parola d'ordine
// che il PC legge dal cloud tramite l'account.
class SrtServer(
    private val passphrase: String,
    private val onClient: (connected: Boolean, address: String?) -> Unit,
) {
    companion object {
        private const val TAG = "PB-SRT"
        private const val CHUNK = 1316 // 7 pacchetti TS: la misura classica per SRT
        private const val MAX_QUEUE = 3000 // ~4 MB: oltre vuol dire che la rete non ce la fa
        @Volatile private var started = false

        fun startUp() {
            if (!started) {
                Srt.startUp()
                started = true
            }
        }
    }

    var port = 0
        private set

    private var listener: SrtSocket? = null
    @Volatile private var client: SrtSocket? = null
    @Volatile private var running = false
    private val queue = LinkedBlockingQueue<ByteArray>()
    private var acceptThread: Thread? = null
    private var sendThread: Thread? = null

    // Chiamato quando la coda trabocca: serve un nuovo fotogramma chiave.
    var onOverflow: (() -> Unit)? = null

    val hasClient get() = client != null

    fun start() {
        startUp()
        var lastError: Exception? = null
        for (p in Config.FIRST_PORT..Config.LAST_PORT) {
            val s = SrtSocket()
            try {
                configure(s)
                s.bind("0.0.0.0", p)
                s.listen(1)
                listener = s
                port = p
                break
            } catch (e: Exception) {
                lastError = e
                try {
                    s.close()
                } catch (_: Exception) {
                }
            }
        }
        val l = listener ?: throw IllegalStateException("Nessuna porta libera: ${lastError?.message}")
        running = true

        acceptThread = Thread({
            while (running) {
                try {
                    val accepted = l.accept()
                    val socket = accepted.first
                    val address = accepted.second
                    if (!running) {
                        socket.close()
                        break
                    }
                    dropClient()
                    queue.clear()
                    client = socket
                    Log.i(TAG, "OBS collegato da $address")
                    onClient(true, address?.address?.hostAddress)
                } catch (e: Exception) {
                    if (running) {
                        Log.w(TAG, "accept: ${e.message}")
                        Thread.sleep(300)
                    }
                }
            }
        }, "pb-srt-accept").apply { start() }

        sendThread = Thread({
            while (running) {
                val chunk = try {
                    queue.poll(200, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    null
                } ?: continue
                val c = client ?: continue
                try {
                    c.send(chunk)
                } catch (e: Exception) {
                    Log.i(TAG, "OBS scollegato: ${e.message}")
                    if (client === c) {
                        dropClient()
                        onClient(false, null)
                    }
                }
            }
        }, "pb-srt-send").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }
    }

    private fun configure(s: SrtSocket) {
        s.setSockFlag(SockOpt.TRANSTYPE, Transtype.LIVE)
        s.setSockFlag(SockOpt.PASSPHRASE, passphrase)
        s.setSockFlag(SockOpt.PBKEYLEN, 16)
        s.setSockFlag(SockOpt.LATENCY, 120)
        s.setSockFlag(SockOpt.PAYLOADSIZE, CHUNK)
        // Buffer più grandi per reggere i picchi dei fotogrammi chiave in alta qualità.
        s.setSockFlag(SockOpt.SNDBUF, 8 * 1024 * 1024)
        s.setSockFlag(SockOpt.UDP_SNDBUF, 4 * 1024 * 1024)
    }

    // Dati TS già impacchettati: li divido in messaggi SRT da 1316 byte.
    fun send(ts: ByteArray) {
        if (client == null) return
        if (queue.size > MAX_QUEUE) {
            queue.clear()
            onOverflow?.invoke()
            return
        }
        var pos = 0
        while (pos < ts.size) {
            val n = minOf(CHUNK, ts.size - pos)
            queue.offer(ts.copyOfRange(pos, pos + n))
            pos += n
        }
    }

    private fun dropClient() {
        val c = client
        client = null
        try {
            c?.close()
        } catch (_: Exception) {
        }
    }

    fun stop() {
        running = false
        dropClient()
        try {
            listener?.close()
        } catch (_: Exception) {
        }
        listener = null
        acceptThread?.interrupt()
        sendThread?.interrupt()
        queue.clear()
    }
}
