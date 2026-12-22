package com.kappagprime.primebroadcaster

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.SecureRandom

// Bonding SRTLA (lo stesso protocollo di BELABOX): la live SRT parte su più reti insieme (Wi-Fi e dati
// mobili), pacchetto per pacchetto sulla rete che in quel momento va meglio. Se una rete cade, va avanti
// sulle altre senza che SRT se ne accorga.
//
// Il client SRT (RootEncoder) si collega qui in locale (127.0.0.1:localPort); questo lo gira alla VPS
// (srtla_rec) su ogni rete, e rimanda indietro al client SRT le risposte della VPS.
class SrtlaBond(private val context: Context, private val host: String, private val port: Int) {
    companion object {
        private const val TAG = "PB-Srtla"
        private const val MTU = 1500
        private const val ID_LEN = 256
        private const val PKT_LOG = 256
        private const val CONN_TIMEOUT_S = 4
        private const val REG_TIMEOUT_S = 2
        private const val T_REG_ERR = 0x9210
        private const val IDLE_S = 1
        private const val WINDOW_MIN = 1
        private const val WINDOW_DEF = 20
        private const val WINDOW_MAX = 60
        private const val WINDOW_MULT = 1000
        private const val WINDOW_DECR = 100
        private const val WINDOW_INCR = 30

        private const val SRT_ACK = 0x8002
        private const val SRT_NAK = 0x8003
        private const val T_KEEPALIVE = 0x9000
        private const val T_ACK = 0x9100
        private const val T_REG1 = 0x9200
        private const val T_REG2 = 0x9201
        private const val T_REG3 = 0x9202
        private const val T_REG_NGP = 0x9211
    }

    private inner class Conn(val network: Network, val label: String) {
        val socket = DatagramSocket()
        var server: InetSocketAddress? = null
        var window = WINDOW_DEF * WINDOW_MULT
        var inFlight = 0
        val log = IntArray(PKT_LOG) { -1 }
        var idx = 0
        var lastRcvd = 0L // secondi
        var lastSent = 0L
        var reader: Thread? = null
    }

    private val lock = Any()
    private val conns = mutableListOf<Conn>()
    private val id = ByteArray(ID_LEN).also { SecureRandom().nextBytes(it) }
    private var pendingReg2: Conn? = null
    private var pendingTimeout = 0L
    private val local = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
    @Volatile private var srtAddr: InetSocketAddress? = null
    @Volatile private var running = false
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private val callbacks = mutableListOf<ConnectivityManager.NetworkCallback>()

    val localPort: Int get() = local.localPort
    // almeno una rete registrata sulla VPS: solo da qui ha senso far partire il collegamento SRT
    @Volatile var registered = false
        private set

    // Per il bitrate che segue la rete: pacchetti dati mandati e pacchetti che la VPS dice persi
    private val sentData = java.util.concurrent.atomic.AtomicInteger()
    private val lostData = java.util.concurrent.atomic.AtomicInteger()
    fun takeStats(): Pair<Int, Int> = sentData.getAndSet(0) to lostData.getAndSet(0)

    // Reti attive adesso (es. "Wi-Fi + Dati mobili"), per la scritta nell'app
    fun linksText(): String = synchronized(lock) {
        val now = now()
        conns.filter { it.lastRcvd > 0 && now - it.lastRcvd <= CONN_TIMEOUT_S }.joinToString(" + ") { it.label }
    }

    fun start() {
        running = true
        Thread({ fromSrt() }, "pb-srtla-local").start()
        Thread({ housekeeping() }, "pb-srtla-house").start()
        // una richiesta per ogni tipo di rete: Android tiene accesi i dati mobili anche col Wi-Fi
        listOf(
            NetworkCapabilities.TRANSPORT_WIFI to L.t("Wi-Fi"),
            NetworkCapabilities.TRANSPORT_CELLULAR to L.t("Dati mobili"),
            NetworkCapabilities.TRANSPORT_ETHERNET to L.t("Cavo"),
        ).forEach { (transport, label) ->
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addTransportType(transport)
                .build()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = addNetwork(network, label)
                override fun onLost(network: Network) = removeNetwork(network)
            }
            try {
                cm.requestNetwork(req, cb)
                callbacks += cb
            } catch (e: Exception) {
                Log.w(TAG, "rete $label non richiesta: ${e.message}")
            }
        }
    }

    fun stop() {
        running = false
        callbacks.forEach {
            try {
                cm.unregisterNetworkCallback(it)
            } catch (_: Exception) {
            }
        }
        callbacks.clear()
        synchronized(lock) {
            conns.forEach { it.socket.close() }
            conns.clear()
        }
        local.close()
    }

    private fun now() = System.currentTimeMillis() / 1000

    private fun addNetwork(network: Network, label: String) {
        if (!running) return
        Thread({
            // rete appena arrivata: a volte i primi tentativi non vanno. Prima bastava un errore e quella rete non
            // si usava più fino al cambio dopo
            for (attempt in 1..5) {
                if (!running || tryAdd(network, label)) break
                try { Thread.sleep(1_000) } catch (_: InterruptedException) { break }
            }
        }, "pb-srtla-add").start()
    }

    // true = aggiunta (o non serve più)
    private fun tryAdd(network: Network, label: String): Boolean {
            val c = try { Conn(network, label) } catch (e: Exception) { return false }
            try {
                network.bindSocket(c.socket)
                c.server = InetSocketAddress(network.getByName(host), port)
                c.window = WINDOW_MIN * WINDOW_MULT
                synchronized(lock) {
                    if (!running || conns.any { it.network == network }) {
                        c.socket.close()
                        return true
                    }
                    conns += c
                }
                Log.i(TAG, "rete aggiunta: $label")
                c.reader = Thread({ fromServer(c) }, "pb-srtla-$label").apply { start() }
                sendReg2(c) // il server risponde «nessun gruppo» e si parte con la registrazione
                return true
            } catch (e: Exception) {
                Log.w(TAG, "rete $label non usabile: ${e.message}")
                c.socket.close()
                return cm.getNetworkCapabilities(network) == null // sparita: inutile riprovare
            }
    }

    private fun removeNetwork(network: Network) {
        synchronized(lock) {
            val gone = conns.filter { it.network == network }
            gone.forEach {
                it.socket.close()
                Log.i(TAG, "rete persa: ${it.label}")
            }
            conns.removeAll(gone)
            if (pendingReg2 in gone) pendingReg2 = null
        }
    }

    private fun send(c: Conn, buf: ByteArray, len: Int): Boolean {
        val to = c.server ?: return false
        return try {
            c.socket.send(DatagramPacket(buf, len, to))
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun typeBytes(t: Int) = byteArrayOf((t shr 8).toByte(), t.toByte())

    private fun sendReg1(c: Conn) = send(c, typeBytes(T_REG1) + id, 2 + ID_LEN)

    private fun sendReg2(c: Conn) {
        val b = synchronized(lock) { typeBytes(T_REG2) + id }
        send(c, b, 2 + ID_LEN)
    }

    // ------------------------------------------------------------------ dal client SRT verso la VPS

    private fun selectConn(): Conn? {
        val t = now()
        var best: Conn? = null
        var bestScore = -1
        for (c in conns) {
            if (c.lastRcvd + CONN_TIMEOUT_S < t) continue
            val score = c.window / (c.inFlight + 1)
            if (score > bestScore) {
                best = c
                bestScore = score
            }
        }
        best?.lastSent = t
        return best
    }

    private fun fromSrt() {
        val buf = ByteArray(MTU)
        val p = DatagramPacket(buf, buf.size)
        while (running) {
            try {
                p.length = buf.size
                local.receive(p)
            } catch (_: Exception) {
                if (!running) return
                continue
            }
            srtAddr = InetSocketAddress(p.address, p.port)
            val n = p.length
            val c = synchronized(lock) { selectConn() } ?: continue
            if (send(c, buf, n)) {
                val sn = sn(buf, n)
                if (sn >= 0) sentData.incrementAndGet()
                if (sn >= 0) synchronized(lock) {
                    c.log[c.idx] = sn
                    c.idx = (c.idx + 1) % PKT_LOG
                    c.inFlight++
                }
            } else synchronized(lock) {
                c.lastRcvd = 1 // invio fallito: rete fuori finché la VPS non risponde di nuovo
            }
        }
    }

    private fun u16(b: ByteArray, o: Int) = ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)

    private fun u32(b: ByteArray, o: Int): Long =
        ((b[o].toLong() and 0xFF) shl 24) or ((b[o + 1].toLong() and 0xFF) shl 16) or
            ((b[o + 2].toLong() and 0xFF) shl 8) or (b[o + 3].toLong() and 0xFF)

    // numero del pacchetto dati SRT (i pacchetti di controllo hanno il primo bit a 1)
    private fun sn(b: ByteArray, n: Int): Int {
        if (n < 4) return -1
        val v = u32(b, 0)
        return if (v and 0x80000000L == 0L) v.toInt() else -1
    }

    // ------------------------------------------------------------------ dalla VPS

    private fun fromServer(c: Conn) {
        val buf = ByteArray(MTU)
        val p = DatagramPacket(buf, buf.size)
        while (running) {
            try {
                p.length = buf.size
                c.socket.receive(p)
            } catch (_: Exception) {
                if (!running || c.socket.isClosed) return
                continue
            }
            val n = p.length
            if (n < 2) continue
            val type = u16(buf, 0)
            val t = now()
            when (type) {
                T_REG_NGP -> synchronized(lock) {
                    // il server non conosce il nostro gruppo: si registra (una rete alla volta)
                    val active = conns.count { it.lastRcvd + CONN_TIMEOUT_S >= t }
                    if (active == 0 && pendingReg2 == null && t > pendingTimeout) {
                        if (sendReg1(c)) {
                            pendingReg2 = c
                            pendingTimeout = t + REG_TIMEOUT_S
                        }
                    }
                }
                T_REG_ERR -> synchronized(lock) {
                    // registrazione rifiutata: si riparte subito da capo
                    if (pendingReg2 == c) {
                        pendingReg2 = null
                        pendingTimeout = 0
                    }
                }
                T_REG2 -> {
                    var all: List<Conn> = emptyList()
                    synchronized(lock) {
                        if (pendingReg2 == c && n >= 2 + ID_LEN &&
                            buf.copyOfRange(2, 2 + ID_LEN / 2).contentEquals(id.copyOfRange(0, ID_LEN / 2))
                        ) {
                            System.arraycopy(buf, 2, id, 0, ID_LEN)
                            pendingReg2 = null
                            pendingTimeout = t + REG_TIMEOUT_S
                            all = conns.toList()
                            Log.i(TAG, "gruppo registrato")
                        }
                    }
                    all.forEach { sendReg2(it) }
                }
                else -> {
                    synchronized(lock) { c.lastRcvd = t }
                    when (type) {
                        SRT_ACK -> if (n >= 20) srtAck(u32(buf, 16).toInt())
                        SRT_NAK -> {
                            var i = 4
                            while (i < n / 4) {
                                val v = u32(buf, i * 4)
                                if (v and 0x80000000L != 0L && i + 1 < n / 4) {
                                    val first = (v and 0x7FFFFFFF).toInt()
                                    val last = u32(buf, (i + 1) * 4).toInt()
                                    var lost = first
                                    lostData.addAndGet((last - first + 1).coerceIn(1, 1000))
                                    while (lost <= last && lost - first < 1000) nak(lost++)
                                    i += 2
                                } else {
                                    lostData.incrementAndGet()
                                    nak(v.toInt())
                                    i++
                                }
                            }
                        }
                        T_ACK -> {
                            for (i in 1 until n / 4) srtlaAck(u32(buf, i * 4).toInt())
                            continue
                        }
                        T_KEEPALIVE -> continue
                        T_REG3 -> {
                            registered = true
                            Log.i(TAG, "rete collegata: ${c.label}")
                            continue
                        }
                    }
                    // tutto il resto (risposte SRT) torna al client SRT
                    val to = srtAddr ?: continue
                    try {
                        local.send(DatagramPacket(buf, n, to))
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    private fun nak(packet: Int) = synchronized(lock) {
        for (c in conns) {
            var i = (c.idx - 1 + PKT_LOG) % PKT_LOG
            while (i != c.idx) {
                if (c.log[i] == packet) {
                    c.log[i] = -1
                    c.window = maxOf(c.window - WINDOW_DECR, WINDOW_MIN * WINDOW_MULT)
                    return@synchronized
                }
                i = (i - 1 + PKT_LOG) % PKT_LOG
            }
        }
    }

    private fun srtlaAck(ack: Int) = synchronized(lock) {
        var found = false
        for (c in conns) {
            var i = (c.idx - 1 + PKT_LOG) % PKT_LOG
            while (!found && i != c.idx) {
                if (c.log[i] == ack) {
                    found = true
                    if (c.inFlight > 0) c.inFlight--
                    c.log[i] = -1
                    if (c.inFlight * WINDOW_MULT > c.window) c.window += WINDOW_INCR - 1
                    break
                }
                i = (i - 1 + PKT_LOG) % PKT_LOG
            }
            if (c.lastRcvd != 0L) c.window = minOf(c.window + 1, WINDOW_MAX * WINDOW_MULT)
        }
    }

    private fun srtAck(ack: Int) = synchronized(lock) {
        for (c in conns) {
            var count = 0
            var i = (c.idx - 1 + PKT_LOG) % PKT_LOG
            while (i != c.idx) {
                if (c.log[i] < ack) c.log[i] = -1 else count++
                i = (i - 1 + PKT_LOG) % PKT_LOG
            }
            c.inFlight = count
        }
    }

    // ------------------------------------------------------------------ ogni secondo

    private fun housekeeping() {
        while (running) {
            try {
                // finché non è registrata si riprova più spesso (sul 5G i pacchetti della registrazione si
                // perdono: ogni secondo d'attesa era un secondo in più prima che partisse la diretta)
                Thread.sleep(if (registered) 1000 else 400)
            } catch (_: InterruptedException) {
            }
            val t = now()
            val reg2 = mutableListOf<Conn>()
            val reg1 = mutableListOf<Conn>()
            val keep = mutableListOf<Conn>()
            synchronized(lock) {
                if (pendingReg2 != null && t > pendingTimeout) pendingReg2 = null
                for (c in conns) {
                    if (c.lastRcvd + CONN_TIMEOUT_S < t) {
                        if (c.lastRcvd > 0) {
                            Log.i(TAG, "rete ${c.label} ferma, la ricollego")
                            c.lastRcvd = 0
                            c.lastSent = 0
                            c.window = WINDOW_MIN * WINDOW_MULT
                            c.inFlight = 0
                            c.log.fill(-1)
                        }
                        if (pendingReg2 == null) reg2 += c else if (pendingReg2 == c) reg1 += c
                        continue
                    }
                    if (c.lastSent + IDLE_S < t) keep += c
                }
            }
            reg2.forEach { sendReg2(it) }
            reg1.forEach { sendReg1(it) }
            keep.forEach { send(it, typeBytes(T_KEEPALIVE), 2) }
        }
    }
}
