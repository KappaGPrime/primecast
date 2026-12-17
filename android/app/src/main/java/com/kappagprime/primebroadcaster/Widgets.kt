package com.kappagprime.primebroadcaster

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject

// Dati che i widget delle scene leggono dalla pagina (PB.info()): tempo di live, ultimo follower e
// abbonato, abbonati per l'obiettivo, velocità.
object WidgetInfo {
    @Volatile var lastFollow = ""
        private set
    @Volatile var lastSub = ""
        private set
    @Volatile var speedKmh = -1f
        private set
    private var prefs: android.content.SharedPreferences? = null

    fun init(ctx: Context) {
        if (prefs != null) return
        val p = ctx.getSharedPreferences("widgets", Context.MODE_PRIVATE)
        prefs = p
        lastFollow = p.getString("last_follow", "") ?: ""
        lastSub = p.getString("last_sub", "") ?: ""
    }

    // Contatore degli abbonati arrivati (per l'obiettivo abbonati)
    fun subs(): Int = prefs?.getInt("subs", 0) ?: 0

    fun onAlert(a: LiveAlert) {
        val p = prefs ?: return
        when (a.kind) {
            "follow" -> {
                lastFollow = a.name
                p.edit().putString("last_follow", a.name).apply()
            }
            "sub", "resub", "member", "membership", "subgift", "giftsub" -> {
                lastSub = a.name
                val n = if (a.kind == "subgift" || a.kind == "giftsub") Regex("(\\d+)").find(a.title)?.value?.toIntOrNull() ?: 1 else 1
                p.edit().putString("last_sub", a.name).putInt("subs", subs() + n).apply()
            }
        }
    }

    fun json(): String = JSONObject()
        .put("live", if (Live.phase == Live.Phase.LIVE || Live.phase == Live.Phase.RECONNECTING) Live.liveSinceMs else 0L)
        .put("follow", lastFollow)
        .put("sub", lastSub)
        .put("subs", subs())
        .put("speed", speedKmh.toDouble())
        .put("cs", Live.overlay?.chatStyle ?: 0)
        .toString()

    // ---------------------------------------------------------------- velocità (GPS)
    private var lm: LocationManager? = null
    private val listener = LocationListener { loc: Location ->
        speedKmh = if (loc.hasSpeed()) loc.speed * 3.6f else 0f
    }

    fun hasLocationPermission(ctx: Context) =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    // Il GPS resta acceso solo se la scena attuale ha il widget della velocità
    @SuppressLint("MissingPermission")
    fun trackSpeed(ctx: Context, on: Boolean) {
        if (on && hasLocationPermission(ctx)) {
            if (lm != null) return
            val m = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            try {
                m.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, listener, Looper.getMainLooper())
                lm = m
            } catch (_: Exception) {
            }
        } else if (!on) {
            lm?.removeUpdates(listener)
            lm = null
            speedKmh = -1f
        }
    }
}

// Widget pronti da mettere nelle scene del telefono (testi che si aggiornano, obiettivo, pagine web).
object Widgets {
    private fun spec(item: JSONObject) =
        JSONObject().put("w", Live.outW).put("h", Live.outH).put("items", JSONArray().put(item))

    private fun margin() = minOf(Live.outW, Live.outH) * 0.04

    private fun textSize() = (minOf(Live.outW, Live.outH) * 0.06).toInt()

    // al: 1 sinistra, 2 destra, 4 sopra, 8 sotto (come in OBS)
    private fun text(text: String, x: Double, y: Double, al: Int, size: Int = textSize()) = JSONObject()
        .put("t", "text").put("text", text).put("face", "sans-serif").put("size", size).put("bold", true)
        .put("color", "#ffffff").put("w", true)
        .put("x", x).put("y", y).put("al", al)

    // Grandezze in frazioni del lato corto dell'immagine (servono anche all'anteprima della Scena pronta)
    const val SIZE_NORMAL = 0.06
    const val SIZE_TEXT = 0.07
    const val SIZE_SMALL = 0.04
    const val GOAL_W = 0.62

    // Sposta il widget: centro in frazioni dell'immagine (dall'anteprima della Scena pronta)
    fun placeAt(src: PcSource, fx: Double, fy: Double): PcSource {
        val it = src.spec?.optJSONArray("items")?.optJSONObject(0) ?: return src
        it.put("x", fx * Live.outW).put("y", fy * Live.outH).put("al", 0)
        return src
    }

    private fun phone(name: String, kind: String, item: JSONObject) =
        PcSource(name, kind, spec(item), "telefono", url = "w-" + System.nanoTime())

    fun liveTime() = phone(L.t("Tempo di live"), "text",
        text("00:00:00", Live.outW - margin(), margin(), 2 or 4).put("dyn", "live"))

    fun clock() = phone(L.t("Ora"), "text", text("00:00", margin(), margin(), 1 or 4).put("dyn", "clock"))

    fun countdown(minutes: Int) = phone(L.t("Conto alla rovescia"), "text",
        text("00:00:00", Live.outW / 2.0, margin(), 4).put("dyn", "countdown")
            .put("end", System.currentTimeMillis() + minutes * 60_000L).put("mins", minutes))

    fun customText(t: String) = phone(t.take(20), "text", text(t, Live.outW / 2.0, Live.outH * 0.75, 0, (minOf(Live.outW, Live.outH) * 0.07).toInt()))

    fun lastFollowSub() = phone(L.t("Ultimo follower e abbonato"), "text",
        text("—", Live.outW - margin(), Live.outH - margin(), 2 or 8, (minOf(Live.outW, Live.outH) * 0.04).toInt())
            .put("dyn", "lastfs").put("lf", L.t("Ultimo follower")).put("ls", L.t("Ultimo abbonato")))

    fun speed() = phone(L.t("Velocità"), "text",
        text("-- km/h", Live.outW - margin(), margin() + textSize() * 1.6, 2 or 4).put("dyn", "speed"))

    fun subGoal(title: String, start: Int, target: Int): PcSource {
        val w = (minOf(Live.outW, Live.outH) * 0.62).toInt()
        val h = (w * 0.15).toInt()
        val item = JSONObject().put("t", "goal").put("title", title).put("start", start).put("target", target)
            .put("base", WidgetInfo.subs()).put("w", w).put("h", h)
            .put("x", margin()).put("y", margin() + textSize() * 1.6).put("al", 1 or 4)
        return phone(L.t("Obiettivo abbonati"), "text", item)
    }

    fun marathon() = phone(L.t("Timer maratona"), "text",
        text("--:--:--", Live.outW / 2.0, Live.outH * 0.15, 0, textSize()).put("timer", true))

    // Pagina web (overlay del bot, widget…): come le fonti personalizzate, solo il link
    fun web(name: String, url: String) = PcSource(name, "browser", null, "telefono", url = url)

    fun hasSpeed(sources: List<PcSource>) = sources.any { it.spec?.toString()?.contains("\"dyn\":\"speed\"") == true }
}
