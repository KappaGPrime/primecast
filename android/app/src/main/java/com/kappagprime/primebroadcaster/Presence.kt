package com.kappagprime.primebroadcaster

import android.content.Context
import android.os.Build
import android.provider.Settings
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.UUID

// Dice al cloud dove trovare il telefono (indirizzi sulla rete locale, porta, parola d'ordine),
// così il plugin in OBS si collega da solo. Il segnale si ripete ogni 10 secondi.
class Presence(private val context: Context) {
    companion object {
        private const val TAG = "PB-Presence"

        fun deviceId(context: Context): String {
            val prefs = context.getSharedPreferences("device", Context.MODE_PRIVATE)
            var id = prefs.getString("id", null)
            if (id == null) {
                id = UUID.randomUUID().toString()
                prefs.edit().putString("id", id).apply()
            }
            return id
        }

        fun deviceName(context: Context): String {
            val name = try {
                Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
            } catch (_: Exception) {
                null
            }
            return if (!name.isNullOrBlank()) name else Build.MODEL
        }

        // Indirizzi IPv4 delle reti locali (Wi-Fi, cavo, hotspot); esclusa la rete dati mobile.
        fun localAddresses(): List<String> {
            val out = mutableListOf<Pair<Int, String>>()
            try {
                for (iface in NetworkInterface.getNetworkInterfaces()) {
                    if (!iface.isUp || iface.isLoopback) continue
                    val n = iface.name.lowercase()
                    if (n.startsWith("rmnet") || n.startsWith("ccmni") || n.startsWith("v4-") ||
                        n.startsWith("dummy") || n.startsWith("tun") || n.startsWith("ppp") || n.startsWith("ims")
                    ) continue
                    val rank = when {
                        n.startsWith("wlan") -> 0
                        n.startsWith("eth") -> 1
                        n.startsWith("ap") || n.startsWith("swlan") -> 2
                        else -> 3
                    }
                    for (addr in iface.inetAddresses) {
                        if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                            out += rank to (addr.hostAddress ?: continue)
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "indirizzi: ${e.message}")
            }
            return out.sortedBy { it.first }.map { it.second }.distinct()
        }
    }

    @Volatile private var running = false
    private var thread: Thread? = null
    private val lock = Object()

    var port = 0
    var passphrase = ""
    var mode = ""
    var lastError: String? = null
        private set

    fun start() {
        running = true
        thread = Thread({
            while (running) {
                send(true)
                synchronized(lock) {
                    if (running) lock.wait(10_000)
                }
            }
        }, "pb-presence").apply { start() }
    }

    // Da chiamare quando cambia la rete (es. passaggio al Wi-Fi del lavoro).
    fun refreshNow() {
        synchronized(lock) { lock.notifyAll() }
    }

    fun stop() {
        running = false
        synchronized(lock) { lock.notifyAll() }
        Thread({ send(false) }, "pb-presence-stop").start()
    }

    private fun send(streaming: Boolean) {
        val token = Auth.accessToken()
        if (token == null) {
            lastError = L.t("Accesso scaduto: rientra con Twitch.")
            return
        }
        val body = JSONObject()
            .put("user_id", Auth.userId)
            .put("device_id", deviceId(context))
            .put("name", deviceName(context))
            .put("ips", JSONArray(localAddresses()))
            .put("port", port)
            .put("passphrase", if (streaming) passphrase else "")
            .put("mode", mode)
            .put("streaming", streaming)
            .put("app_version", BuildConfig.VERSION_NAME)
        try {
            val headers = Http.supabaseHeaders(token) + ("Prefer" to "resolution=merge-duplicates,return=minimal")
            val res = Http.request(
                "POST", "${Config.SUPABASE_URL}/rest/v1/phones?on_conflict=user_id,device_id", headers, body.toString()
            )
            lastError = if (res.ok) null else L.t("Cloud: ${Auth.serverMessage(res.body)}")
            if (!res.ok) Log.w(TAG, "presenza: ${res.status} ${res.body}")
        } catch (e: Exception) {
            lastError = L.t("Nessuna connessione a internet.")
            Log.w(TAG, "presenza: ${e.message}")
        }
    }
}
