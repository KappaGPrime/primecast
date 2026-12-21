package com.kappagprime.primebroadcaster

import android.app.Application
import android.content.Context
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

// Avvio dell'app: raccoglie i crash (si mandano al cloud al giro dopo, anche senza accesso)
// e legge gli «interruttori» del server.
class PbApp : Application() {
    companion object {
        lateinit var instance: PbApp
            private set
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        L.init(this) // lingua del telefono
        CrashReports.install(this)
        CrashReports.sendPending(this)
        AppConfig.refresh()
    }
}

object CrashReports {
    private fun dir(c: Context) = File(c.filesDir, "crash").apply { mkdirs() }

    fun install(c: Context) {
        val app = c.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val sw = StringWriter()
                e.printStackTrace(PrintWriter(sw))
                val o = JSONObject()
                    .put("kind", "crash_android")
                    .put("app", BuildConfig.VERSION_NAME)
                    .put("build", BuildConfig.VERSION_CODE)
                    .put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
                    .put("android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                    .put("thread", t.name)
                    .put("error", e.toString())
                    .put("stack", sw.toString().take(60_000))
                File(dir(app), "${System.currentTimeMillis()}.json").writeText(o.toString())
            } catch (_: Throwable) {
            }
            previous?.uncaughtException(t, e)
        }
    }

    fun sendPending(c: Context) {
        val files = dir(c).listFiles()?.sortedBy { it.name }?.take(5) ?: return
        if (files.isEmpty()) return
        Thread {
            for (f in files) {
                try {
                    val token = Auth.accessToken()
                    val h = mutableMapOf("Content-Type" to "application/json")
                    if (token != null) h["Authorization"] = "Bearer $token"
                    val r = Http.request("POST", Config.FILES_URL + "/v1/report", h, f.readText())
                    if (r.ok || r.status in 400..499) f.delete()
                } catch (_: Exception) {
                }
            }
        }.start()
    }
}

// Interruttori dal server (/v1/config): li cambiamo noi, in caso di problemi, senza pubblicare
// un aggiornamento. Finché non arrivano vale tutto acceso.
object AppConfig {
    @Volatile var relay = true
    @Volatile var preview = true
    @Volatile var assistant = true
    @Volatile var regia = true
    @Volatile var vpsLive = true
    @Volatile var minAndroid = 0
    @Volatile var message = ""
    @Volatile private var lastLoad = 0L

    fun refresh(force: Boolean = false, done: (() -> Unit)? = null) {
        val now = System.currentTimeMillis()
        if (!force && now - lastLoad < 5 * 60_000L) { done?.invoke(); return }
        lastLoad = now
        Thread {
            try {
                val r = Http.request("GET", Config.FILES_URL + "/v1/config", emptyMap())
                if (r.ok) {
                    val j = JSONObject(r.body)
                    j.optJSONObject("features")?.let {
                        relay = it.optBoolean("relay", true)
                        preview = it.optBoolean("preview", true)
                        assistant = it.optBoolean("assistant", true)
                        regia = it.optBoolean("regia", true)
                        vpsLive = it.optBoolean("vps_live", true)
                    }
                    minAndroid = j.optJSONObject("min")?.optInt("android", 0) ?: 0
                    message = j.optString("message", "")
                }
            } catch (_: Exception) {
            }
            done?.let { android.os.Handler(android.os.Looper.getMainLooper()).post(it) }
        }.start()
    }
}
