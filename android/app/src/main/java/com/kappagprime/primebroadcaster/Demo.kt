package com.kappagprime.primebroadcaster

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import org.json.JSONArray
import org.json.JSONObject

// «Prova senza account»: l'app si usa senza Twitch, con una regia finta (scene, fonti, audio,
// posizioni, chat e feed di esempio). Serve a chi vuole guardarla prima di entrare e a chi controlla
// l'app per il Play Store. Niente diretta vera: per quella si entra con Twitch.
object Demo {
    private const val PREF = "demo_mode"
    private var app: Context? = null
    private var stored = false

    // attiva solo finché non si entra con Twitch
    val on: Boolean get() = stored && !Auth.loggedIn
    val usable: Boolean get() = Auth.loggedIn || on

    fun init(ctx: Context) {
        app = ctx.applicationContext
        stored = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean(PREF, false)
    }

    fun set(ctx: Context, v: Boolean) {
        stored = v
        ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putBoolean(PREF, v).apply()
        if (v) reset()
    }

    // --- regia finta ----------------------------------------------------------------------------

    private class Item(val id: Long, val name: String, var x: Float, var y: Float, var w: Float, var h: Float,
                       var visible: Boolean = true, var locked: Boolean = false, val pb: String = "")

    private class Mixer(val name: String, val db: Double, var muted: Boolean, val loud: Double)

    private val scenes = linkedMapOf<String, MutableList<Item>>()
    private var current = "Gioco"
    private var streaming = true
    private var streamFrom = 0L
    private var recording = false
    private var recordFrom = 0L
    private val audio = mutableListOf<Mixer>()
    private var feed = JSONArray()
    private var tick = 0

    private fun reset() {
        scenes.clear()
        // in alto la fonte che sta sopra, come nella lista di OBS
        scenes["Gioco"] = mutableListOf(
            Item(5, "Alert", 660f, 60f, 600f, 170f),
            Item(4, L.t("Chat"), 1480f, 705f, 400f, 330f),
            Item(3, "Webcam", 1460f, 370f, 420f, 315f),
            Item(2, "Barra obiettivo", 40f, 990f, 560f, 60f, pb = "goal"),
            Item(1, "Gioco", 0f, 0f, 1920f, 1080f, locked = true),
        )
        scenes["Just Chatting"] = mutableListOf(
            Item(14, L.t("Chat"), 1300f, 140f, 560f, 800f),
            Item(13, "Webcam", 80f, 140f, 1120f, 800f),
            Item(12, "Sfondo", 0f, 0f, 1920f, 1080f, locked = true),
        )
        scenes["Torno subito"] = mutableListOf(
            Item(22, L.t("Scritta «Torno subito»"), 460f, 400f, 1000f, 280f),
            Item(21, "Sfondo", 0f, 0f, 1920f, 1080f, locked = true),
        )
        scenes["Fine live"] = mutableListOf(
            Item(32, L.t("Scritta «Grazie a tutti»"), 460f, 400f, 1000f, 280f),
            Item(31, "Sfondo", 0f, 0f, 1920f, 1080f, locked = true),
        )
        current = "Gioco"
        val now = System.currentTimeMillis()
        streaming = true; streamFrom = now - (1 * 3600 + 23 * 60 + 41) * 1000L
        recording = false
        audio.clear()
        audio += Mixer(L.t("Microfono"), -4.5, false, -14.0)
        audio += Mixer(L.t("Audio del desktop"), -9.0, false, -20.0)
        audio += Mixer("Musica", -18.0, false, -30.0)
        audio += Mixer("Discord", -6.0, true, -24.0)
        val s = now / 1000
        fun ev(t: String, n: String, w: String, m: String, ago: Long, big: Boolean = false) =
            JSONObject().put("t", t).put("n", n).put("w", w).put("m", m).put("at", s - ago).put("b", big)
        feed = JSONArray()
            .put(ev("sub", L.t("LunaGamer"), L.t("Abbonamento Tier 1 · 6 mesi"), L.t("Che live ragazzi!"), 40, true))
            .put(ev("bits", "Marco_88", "500 bit", L.t("Vai così!"), 180, true))
            .put(ev("follow", "PixelFox", L.t("Ha iniziato a seguirti"), "", 420))
            .put(ev("tip", "Giulia", "5,00 €", L.t("Per il caffè ☕"), 900, true))
            .put(ev("gift", "Davide_RPG", "5 abbonamenti regalati", "", 1500, true))
            .put(ev("raid", "StreamerAmico", L.t("Raid con 42 spettatori"), "", 2400, true))
            .put(ev("follow", "NottePlay", L.t("Ha iniziato a seguirti"), "", 3000))
    }

    private fun items() = scenes.getOrPut(current) { mutableListOf() }

    fun perms(): JSONObject = JSONObject().put("scenes", true).put("audio", true).put("sources", true)
        .put("stream", true).put("record", true).put("chat", true)

    fun state(): JSONObject {
        if (scenes.isEmpty()) reset()
        tick++
        val now = System.currentTimeMillis()
        val st = JSONObject().put("t", "state")
        val sc = JSONArray(); for (k in scenes.keys) sc.put(k)
        st.put("scenes", sc).put("current", current)
        val arr = JSONArray()
        for (it in items()) {
            val o = JSONObject().put("id", it.id).put("name", it.name).put("visible", it.visible)
                .put("box", JSONArray().put(Math.round(it.x)).put(Math.round(it.y)).put(Math.round(it.w)).put(Math.round(it.h)))
                .put("locked", it.locked)
            if (it.pb.isNotEmpty()) o.put("pb", it.pb)
            arr.put(o)
        }
        st.put("items", arr).put("canvas", JSONArray().put(1920).put(1080))
        val au = JSONArray()
        for (m in audio) {
            // livelli che si muovono come una voce vera
            val wave = Math.sin(tick * 1.7 + m.name.length) * 6 + Math.random() * 6
            au.put(JSONObject().put("name", m.name).put("muted", m.muted).put("db", m.db)
                .put("level", if (m.muted) -100.0 else m.loud + wave))
        }
        st.put("audio", au)
        st.put("streaming", streaming).put("recording", recording)
            .put("streamSecs", if (streaming) (now - streamFrom) / 1000 else 0)
            .put("recordSecs", if (recording) (now - recordFrom) / 1000 else 0)
            .put("dropped", 0.0).put("fps", 60.0).put("alerts", JSONArray())
            .put("timer", JSONObject().put("active", false).put("paused", false).put("remaining", 0))
            .put("feed", feed).put("emergency", false).put("studioMode", false)
            .put("backupCam", false).put("webcamDown", false)
            .put("pc", JSONObject().put("cpu", 18 + (tick % 5)).put("ram_percent", 41).put("obs_ram_mb", 812)
                .put("gpu_temp", 61).put("gpu_use", 37).put("fps", 60).put("render_lagged", 0).put("render_total", 301000)
                .put("encoder_skipped", 0).put("encoder_total", 301000).put("stream_dropped", 0).put("stream_total", 301000))
        return st
    }

    // I comandi cambiano la regia finta; ritorna un avviso da mostrare (o null)
    fun handle(cmd: JSONObject): String? {
        if (scenes.isEmpty()) reset()
        fun find() = items().firstOrNull { it.id == cmd.optLong("id") } ?: items().firstOrNull { it.name == cmd.optString("name") }
        when (cmd.optString("cmd")) {
            "scene" -> if (scenes.containsKey(cmd.optString("name"))) current = cmd.optString("name")
            "mute" -> audio.firstOrNull { it.name == cmd.optString("source") }?.muted = cmd.optBoolean("muted")
            "item" -> find()?.visible = cmd.optBoolean("visible")
            "lock" -> find()?.locked = cmd.optBoolean("locked")
            "stream" -> { streaming = cmd.optBoolean("on"); if (streaming) streamFrom = System.currentTimeMillis() }
            "record" -> { recording = cmd.optBoolean("on"); if (recording) recordFrom = System.currentTimeMillis() }
            "move" -> find()?.let {
                if (it.locked) return L.t("«${it.name}» ha il lucchetto: tienila premuta per sbloccarla.")
                it.x += cmd.optDouble("dx").toFloat(); it.y += cmd.optDouble("dy").toFloat()
            }
            "scale" -> find()?.let {
                if (it.locked) return L.t("«${it.name}» ha il lucchetto: tienila premuta per sbloccarla.")
                val f = cmd.optDouble("factor", 1.0).toFloat()
                val cx = it.x + it.w / 2; val cy = it.y + it.h / 2
                it.w *= f; it.h *= f; it.x = cx - it.w / 2; it.y = cy - it.h / 2
            }
            "center" -> find()?.let {
                if (it.locked) return L.t("«${it.name}» ha il lucchetto: tienila premuta per sbloccarla.")
                val axis = cmd.optString("axis")
                if (axis != "y") it.x = (1920 - it.w) / 2
                if (axis != "x") it.y = (1080 - it.h) / 2
            }
            else -> return L.t("Nella prova questa funzione non è attiva: entra col tuo account e collega OBS per usarla.")
        }
        return null
    }

    // --- anteprima composta con le fonti nelle loro posizioni -------------------------------------

    private var gameBmp: Bitmap? = null
    private var camBmp: Bitmap? = null

    private fun image(name: String): Bitmap? {
        val c = app ?: return null
        val id = c.resources.getIdentifier(name, "drawable", c.packageName)
        if (id == 0) return null
        return try { BitmapFactory.decodeResource(c.resources, id) } catch (_: Throwable) { null }
    }

    private fun cover(cv: Canvas, b: Bitmap, dst: RectF, p: Paint) {
        val sr = b.width.toFloat() / b.height; val dr = dst.width() / dst.height()
        val src = if (sr > dr) {
            val w = (b.height * dr).toInt(); Rect((b.width - w) / 2, 0, (b.width + w) / 2, b.height)
        } else {
            val h = (b.width / dr).toInt(); Rect(0, (b.height - h) / 2, b.width, (b.height + h) / 2)
        }
        cv.drawBitmap(b, src, dst, p)
    }

    fun preview(): Bitmap {
        if (scenes.isEmpty()) reset()
        if (gameBmp == null) gameBmp = image("demo_gioco")
        if (camBmp == null) camBmp = image("demo_webcam")
        val s = 0.5f // tela 1920×1080 disegnata a metà
        val bmp = Bitmap.createBitmap(960, 540, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        cv.drawColor(Color.BLACK)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; typeface = Typeface.DEFAULT_BOLD }
        for (it in items().reversed()) {
            if (!it.visible) continue
            val r = RectF(it.x * s, it.y * s, (it.x + it.w) * s, (it.y + it.h) * s)
            when {
                it.name == "Gioco" -> gameBmp?.let { b -> cover(cv, b, r, p) } ?: run {
                    p.shader = LinearGradient(0f, r.top, 0f, r.bottom, 0xFF2B5876.toInt(), 0xFF4E4376.toInt(), Shader.TileMode.CLAMP)
                    cv.drawRect(r, p); p.shader = null
                }
                it.name == "Sfondo" -> {
                    p.shader = LinearGradient(r.left, r.top, r.right, r.bottom, 0xFF1B1030.toInt(), 0xFF3A2160.toInt(), Shader.TileMode.CLAMP)
                    cv.drawRect(r, p); p.shader = null
                }
                it.name == "Webcam" -> {
                    val save = cv.save()
                    val path = android.graphics.Path().apply { addRoundRect(r, 14f, 14f, android.graphics.Path.Direction.CW) }
                    cv.clipPath(path)
                    camBmp?.let { b -> cover(cv, b, r, p) } ?: run { p.color = 0xFF34364A.toInt(); cv.drawRect(r, p) }
                    cv.restoreToCount(save)
                    p.style = Paint.Style.STROKE; p.strokeWidth = 3f; p.color = 0xFFFFC83D.toInt()
                    cv.drawRoundRect(r, 14f, 14f, p); p.style = Paint.Style.FILL
                }
                it.name == "Chat" -> {
                    p.color = 0xB3101018.toInt(); cv.drawRoundRect(r, 12f, 12f, p)
                    val lines = listOf(L.t("LunaGamer") to L.t("che giocata!!"), "Marco_88" to "GG", "PixelFox" to L.t("ciao a tutti 👋"),
                        "Giulia" to "ahahah", "NottePlay" to L.t("quanto manca al boss?"), "Davide_RPG" to L.t("vai così"),
                        "Sara_" to "bellissimo", "Ale99" to L.t("prima volta qui!"))
                    val colors = intArrayOf(0xFFFF7EB6.toInt(), 0xFF7EE6F0.toInt(), 0xFFFFC83D.toInt(), 0xFF8FF0B0.toInt(), 0xFFCBB2FF.toInt())
                    val ts = (r.height() / 13).coerceIn(9f, 18f); text.textSize = ts
                    var y = r.top + ts * 1.6f; var i = 0
                    while (y < r.bottom - ts * 0.5f) {
                        val (n, m) = lines[i % lines.size]
                        text.color = colors[i % colors.size]; cv.drawText("$n:", r.left + ts * 0.6f, y, text)
                        val nw = text.measureText("$n: ")
                        text.color = Color.WHITE; text.typeface = Typeface.DEFAULT
                        cv.drawText(m, r.left + ts * 0.6f + nw, y, text); text.typeface = Typeface.DEFAULT_BOLD
                        y += ts * 1.55f; i++
                    }
                }
                it.name == "Alert" -> {
                    p.shader = LinearGradient(r.left, 0f, r.right, 0f, 0xFF7B3FE4.toInt(), 0xFFFF4F8B.toInt(), Shader.TileMode.CLAMP)
                    cv.drawRoundRect(r, 16f, 16f, p); p.shader = null
                    text.color = Color.WHITE; text.textAlign = Paint.Align.CENTER
                    text.textSize = r.height() * 0.30f; cv.drawText(L.t("LunaGamer si è abbonata!"), r.centerX(), r.centerY() - r.height() * 0.02f, text)
                    text.typeface = Typeface.DEFAULT; text.textSize = r.height() * 0.2f
                    cv.drawText(L.t("6 mesi · «Che live ragazzi!»"), r.centerX(), r.centerY() + r.height() * 0.28f, text)
                    text.typeface = Typeface.DEFAULT_BOLD; text.textAlign = Paint.Align.LEFT
                }
                it.name == "Barra obiettivo" -> {
                    p.color = 0xCC101018.toInt(); cv.drawRoundRect(r, r.height() / 2, r.height() / 2, p)
                    val fill = RectF(r.left, r.top, r.left + r.width() * 0.64f, r.bottom)
                    p.color = 0xFFFFC83D.toInt(); cv.drawRoundRect(fill, r.height() / 2, r.height() / 2, p)
                    text.color = Color.WHITE; text.textSize = r.height() * 0.42f; text.textAlign = Paint.Align.CENTER
                    text.setShadowLayer(4f, 0f, 1f, Color.BLACK)
                    cv.drawText("Obiettivo sub: 64 / 100", r.centerX(), r.centerY() + text.textSize * 0.35f, text)
                    text.clearShadowLayer(); text.textAlign = Paint.Align.LEFT
                }
                it.name.startsWith("Scritta") -> {
                    text.color = Color.WHITE; text.textAlign = Paint.Align.CENTER; text.textSize = r.height() * 0.38f
                    val t = it.name.substringAfter("«").substringBefore("»")
                    cv.drawText(t, r.centerX(), r.centerY() + text.textSize * 0.35f, text)
                    text.textAlign = Paint.Align.LEFT
                }
            }
        }
        return bmp
    }

    // chat di esempio nella scheda Chat della regia
    fun chatHtml(): String {
        val msgs = listOf(
            L.t("LunaGamer") to "#FF7EB6" to L.t("che giocata!!"), "Marco_88" to "#7EE6F0" to L.t("GG ragazzi"),
            "PixelFox" to "#FFC83D" to L.t("ciao a tutti 👋"), "Giulia" to "#8FF0B0" to "ahahah troppo forte",
            "NottePlay" to "#CBB2FF" to L.t("quanto manca al boss?"), "Davide_RPG" to "#FF7EB6" to L.t("vai così 💪"),
            "Sara_" to "#7EE6F0" to L.t("bellissima questa live"), "Ale99" to "#FFC83D" to L.t("prima volta qui, bel canale!"),
            L.t("LunaGamer") to "#FF7EB6" to L.t("il prossimo giro lo vinci"), "Marco_88" to "#7EE6F0" to L.t("500 bit per il boss 😎"),
        )
        val sb = StringBuilder("<html><head><meta name='viewport' content='width=device-width'><style>" +
            "body{background:#1F2129;color:#EDEDF2;font-family:sans-serif;font-size:15px;margin:10px}" +
            "p{margin:0 0 9px}b{font-weight:700}</style></head><body>")
        for ((nc, m) in msgs) sb.append("<p><b style='color:${nc.second}'>${nc.first}</b>: $m</p>")
        return sb.append("</body></html>").toString()
    }
}
