package com.kappagprime.primebroadcaster

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.ImageSpan
import android.text.style.StyleSpan
import android.util.LruCache
import okhttp3.OkHttpClient
import okhttp3.Request
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.ConcurrentHashMap

// Un evento da mostrare a schermo (follow, sub, bit, raid...).
// amount: cifra donata (o bit/KICKs), count: spettatori del raid, sub regalate o mesi di abbonamento
class LiveAlert(val kind: String, val name: String, val title: String, val message: String = "",
                val amount: Double = 0.0, val currency: String = "", val count: Int = 0)

// Un messaggio della chat a schermo.
class LiveChatEntry(val line: ChatLine, val timeMs: Long = System.currentTimeMillis())

// Alert e chat disegnati sopra la fotocamera: arrivano uguali in diretta e nell'anteprima.
// Le posizioni sono in frazioni dell'immagine (0..1), separate per orizzontale e verticale.
class LiveOverlay(private val context: android.content.Context) : GlOverlay {
    companion object {
        const val CHAT = 0
        const val ALERT = 1
        private const val ALERT_MS = 6_000L
        private const val FADE_IN_MS = 350L
        private const val FADE_OUT_MS = 450L

        private const val VERTEX = """
            attribute vec4 aPosition;
            attribute vec2 aTexCoord;
            varying vec2 vTex;
            void main() {
                gl_Position = aPosition;
                vTex = aTexCoord;
            }
        """
        private const val FRAGMENT = """
            precision mediump float;
            varying vec2 vTex;
            uniform sampler2D sTexture;
            uniform float uAlpha;
            void main() {
                gl_FragColor = texture2D(sTexture, vTex) * uAlpha;
            }
        """

        private const val FRAGMENT_OES = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTex;
            uniform samplerExternalOES sTexture;
            uniform float uAlpha;
            void main() {
                gl_FragColor = texture2D(sTexture, vTex) * uAlpha;
            }
        """
        private const val VERTEX_OES = """
            attribute vec4 aPosition;
            attribute vec4 aTexCoord;
            uniform mat4 uTexMatrix;
            varying vec2 vTex;
            void main() {
                gl_Position = aPosition;
                vTex = (uTexMatrix * aTexCoord).xy;
            }
        """

        fun defaultRect(layer: Int, landscape: Boolean): RectF = when {
            layer == CHAT && landscape -> RectF(0.02f, 0.40f, 0.32f, 0.97f)
            layer == CHAT -> RectF(0.03f, 0.56f, 0.75f, 0.92f)
            landscape -> RectF(0.30f, 0.05f, 0.70f, 0.23f)
            else -> RectF(0.08f, 0.08f, 0.92f, 0.19f)
        }
    }

    private class Layer {
        @Volatile var rect = RectF()
        @Volatile var pending: Bitmap? = null
        var tex = 0
        var hasImage = false
        @Volatile var visible = true
        @Volatile var startNs = 0L // solo alert: quando è comparso (0 = niente da mostrare)
    }

    private val layers = arrayOf(Layer(), Layer())
    private val renderThread = HandlerThread("pb-overlay").apply { start() }
    private val render = Handler(renderThread.looper)
    private val main = Handler(Looper.getMainLooper())
    private val prefs = context.getSharedPreferences("live", android.content.Context.MODE_PRIVATE)

    // Dimensioni dell'immagine in uscita (per disegnare testi nitidi alla grandezza giusta).
    @Volatile var outW = 1920
        private set
    @Volatile var outH = 1080
        private set
    var landscape = true
        private set

    // Impostazioni
    var showChat = true
        set(v) { field = v; layers[CHAT].visible = v; save() }
    var showAlerts = true
        set(v) { field = v; layers[ALERT].visible = v; save() }
    var textScale = 1f // 0.8 piccolo, 1 medio, 1.3 grande
        set(v) { field = v; save(); redrawChat() }
    var chatBackground = true
        set(v) { field = v; save(); redrawChat() }
    var chatFade = false // i messaggi spariscono dopo 30 secondi
        set(v) { field = v; save(); redrawChat() }
    var placeholder = false // esempi visibili mentre si sistemano le posizioni (solo prima della diretta)
        set(v) { field = v; redrawChat() }

    private val chat = ArrayList<LiveChatEntry>()
    private val alerts = ArrayDeque<LiveAlert>()
    var onAlertShown: ((LiveAlert) -> Unit)? = null

    init {
        // prima si leggono tutte, poi si impostano (ogni impostazione salva anche le altre)
        val sc = prefs.getBoolean("showChat", true)
        val sa = prefs.getBoolean("showAlerts", true)
        val ts = prefs.getFloat("textScale", 1f)
        val bg = prefs.getBoolean("chatBg", true)
        val cf = prefs.getBoolean("chatFade", false)
        showChat = sc
        showAlerts = sa
        textScale = ts
        chatBackground = bg
        chatFade = cf
    }

    private fun save() {
        prefs.edit().putBoolean("showChat", showChat).putBoolean("showAlerts", showAlerts)
            .putFloat("textScale", textScale).putBoolean("chatBg", chatBackground).putBoolean("chatFade", chatFade).apply()
    }

    fun configure(width: Int, height: Int) {
        outW = width
        outH = height
        landscape = width >= height
        for (i in layers.indices) layers[i].rect = loadRect(i)
        for (w in webLayers) w.rect = loadWebRect(w.source)
        redrawChat()
    }

    private fun key(layer: Int) = (if (layer == CHAT) "chat" else "alert") + if (landscape) "_l" else "_p"

    // Se nell'altro verso del telefono la posizione non è mai stata sistemata, si parte da quella
    // dell'altro verso (stesse proporzioni dello schermo), così girando il telefono resta tutto in ordine.
    private fun other(k: String) = if (k.endsWith("_l")) k.dropLast(2) + "_p" else k.dropLast(2) + "_l"
    private fun saved(k: String): String? = prefs.getString(k, null) ?: prefs.getString(other(k), null)

    private fun loadRect(layer: Int): RectF {
        val s = saved(key(layer)) ?: return defaultRect(layer, landscape)
        val p = s.split(',').mapNotNull { it.toFloatOrNull() }
        return if (p.size == 4) RectF(p[0], p[1], p[2], p[3]) else defaultRect(layer, landscape)
    }

    fun rect(layer: Int): RectF = RectF(layers[layer].rect)

    fun setRect(layer: Int, r: RectF, persist: Boolean) {
        val old = layers[layer].rect
        layers[layer].rect = RectF(r)
        if (persist) prefs.edit().putString(key(layer), "${r.left},${r.top},${r.right},${r.bottom}").apply()
        // Spostare non richiede di ridisegnare: solo cambiando grandezza
        val resized = kotlin.math.abs(old.width() - r.width()) > 0.001f || kotlin.math.abs(old.height() - r.height()) > 0.001f
        if (resized || persist) if (layer == CHAT) redrawChat() else redrawAlert()
    }

    fun resetPositions() {
        for (i in layers.indices) {
            prefs.edit().remove(key(i)).apply()
            layers[i].rect = defaultRect(i, landscape)
        }
        for (w in webLayers) {
            prefs.edit().remove(webKey(w.source)).remove("crop_" + w.source.key).apply()
            w.crop = RectF()
            w.rect = defaultWebRect(w.source)
        }
        redrawChat()
        redrawAlert()
    }

    // ---------------------------------------------------------------- overlay del PC (pagine web)

    @Volatile var webLayers: List<WebLayer> = emptyList()
        private set
    private val retired = java.util.concurrent.ConcurrentLinkedQueue<WebLayer>()

    fun setWebSources(list: List<PcSource>) {
        val old = webLayers
        val keep = old.filter { l -> list.any { it.id == l.source.id } }
        old.filter { it !in keep }.forEach { retired += it }
        webLayers = list.map { src ->
            keep.firstOrNull { it.source.id == src.id } ?: WebLayer(context, src).also {
                it.crop = prefs.getString("crop_" + src.key, null)?.split(',')?.mapNotNull { v -> v.toFloatOrNull() }
                    ?.takeIf { c -> c.size == 4 }?.let { c -> RectF(c[0], c[1], c[2], c[3]) } ?: RectF()
                it.rect = loadWebRect(src)
                // Prima volta: il riquadro si stringe da solo attorno al contenuto (niente pagina intera vuota)
                if (!prefs.contains("crop_" + src.key)) it.onBounds = { bb -> autoFit(it, bb) }
                it.setVisible(prefs.getBoolean("vis_" + src.key, true))
            }
        }
    }

    fun reloadWeb() = webLayers.forEach { it.reload() }

    // Mostra o nasconde un overlay al volo (es. l'outro): riacceso riparte dall'inizio.
    fun setWebVisible(key: String, v: Boolean) {
        webLayers.firstOrNull { it.source.key == key }?.setVisible(v)
        prefs.edit().putBoolean("vis_$key", v).apply()
    }

    // Lucchetto: un riquadro bloccato non si sposta e non si ridimensiona per sbaglio.
    // ---------------------------------------------------------------- trasparenza dei widget (Editor)
    // 0 = pieno, 100 = invisibile. «In live» vale per la diretta (e quindi anche per te),
    // «cosa vedi tu» si aggiunge solo sullo schermo del telefono.
    private val transCache = java.util.concurrent.ConcurrentHashMap<String, IntArray>()

    private fun trans(key: String): IntArray = transCache.getOrPut(key) {
        intArrayOf(prefs.getInt("tlive_$key", 0), prefs.getInt("tme_$key", 0))
    }

    fun transLive(key: String) = trans(key)[0]
    fun transMe(key: String) = trans(key)[1]

    fun setTrans(key: String, live: Int? = null, me: Int? = null) {
        val t = trans(key).copyOf()
        if (live != null) t[0] = live.coerceIn(0, 100)
        if (me != null) t[1] = me.coerceIn(0, 100)
        transCache[key] = t
        prefs.edit().putInt("tlive_$key", t[0]).putInt("tme_$key", t[1]).apply()
    }

    private fun alphaOf(key: String, preview: Boolean): Float {
        val t = trans(key)
        var a = 1f - t[0] / 100f
        if (preview) a *= 1f - t[1] / 100f
        return a
    }

    fun isLocked(key: String) = prefs.getBoolean("lock_$key", false)
    fun setLocked(key: String, v: Boolean) = prefs.edit().putBoolean("lock_$key", v).apply()

    private fun webKey(src: PcSource) = src.key + if (landscape) "_l" else "_p"

    // Di partenza la pagina copre tutta l'immagine (come una scena di OBS), con le sue proporzioni.
    private fun defaultWebRect(src: PcSource): RectF {
        val aspect = src.width.toFloat() / src.height
        var w = 1f
        var h = w * outW / aspect / outH
        if (h > 1f) {
            h = 1f
            w = h * outH * aspect / outW
        }
        return RectF((1f - w) / 2f, (1f - h) / 2f, (1f + w) / 2f, (1f + h) / 2f)
    }

    private fun loadWebRect(src: PcSource): RectF {
        val p = saved(webKey(src))?.split(',')?.mapNotNull { it.toFloatOrNull() }
        return if (p != null && p.size == 4) RectF(p[0], p[1], p[2], p[3]) else defaultWebRect(src)
    }

    // Riquadri da spostare nella schermata «Posizioni». aspect = proporzioni da mantenere (pagine web).
    class Box(val key: String, val label: String, val aspect: Float?)

    fun boxes(): List<Box> {
        val out = mutableListOf<Box>()
        if (cameraVisible) out += Box("camera", L.t("Fotocamera"), outW.toFloat() / outH)
        for (w in webLayers) if (w.visible) out += Box(w.source.key, w.source.name, w.aspect)
        if (showChat) out += Box("chat", L.t("Chat"), null)
        if (showAlerts) out += Box("alert", "Alert dell'app", null)
        return out
    }

    fun web(key: String) = webLayers.firstOrNull { it.source.key == key }

    // Fotocamera della scena: riquadro spostabile come le altre fonti (di partenza tutta l'immagine)
    @Volatile var cameraVisible = true
    @Volatile private var camRect = RectF(0f, 0f, 1f, 1f)
    private var camScene = ""

    // ---------------------------------------------------------------- aspetto della scena (Scene pronte)
    // Stile della chat: 0 Classica, 1 Bolle, 2 Neon, 3 Pulita. Stile degli avvisi: 0 Pop, 1 Banner, 2 Neon.
    @Volatile var chatStyle = 0
        private set
    @Volatile var alertStyle = 0
        private set
    // gruppi di avvisi da mostrare (null = tutti): follow, subs, bits, raid, superchat
    @Volatile private var alertKinds: Set<String>? = null

    private fun applyLook(sceneId: String) {
        val raw = prefs.getString("look_$sceneId", null)
        val o = try { raw?.let { org.json.JSONObject(it) } } catch (_: Exception) { null }
        chatStyle = o?.optInt("cs", 0) ?: 0
        alertStyle = o?.optInt("as", 0) ?: 0
        alertKinds = o?.optJSONArray("kinds")?.let { a -> (0 until a.length()).map { a.optString(it) }.toSet() }
        if (o != null) {
            if (o.has("chat")) showChat = o.optBoolean("chat", true)
            if (o.has("alerts")) showAlerts = o.optBoolean("alerts", true)
        }
        redrawChat()
        redrawAlert()
    }

    private fun alertGroup(kind: String) = when (kind) {
        "follow" -> "follow"
        "sub", "resub", "subgift", "giftsub", "member", "membership" -> "subs"
        "bits" -> "bits"
        "raid" -> "raid"
        "superchat", "supersticker" -> "superchat"
        else -> kind
    }

    fun setCameraScene(sceneId: String, visible: Boolean) {
        if (sceneId != camScene) applyLook(sceneId)
        camScene = sceneId
        cameraVisible = visible
        val p = saved("cam_${sceneId}" + if (landscape) "_l" else "_p")?.split(',')?.mapNotNull { it.toFloatOrNull() }
        camRect = if (p != null && p.size == 4) RectF(p[0], p[1], p[2], p[3]) else RectF(0f, 0f, 1f, 1f)
    }

    override fun cameraRect(): RectF? = if (cameraVisible) camRect else null

    // Ritaglio di un overlay (solo pagine/scene): frazioni da togliere ai quattro lati.
    fun setCrop(key: String, c: RectF, persist: Boolean) {
        val l = web(key) ?: return
        l.crop = RectF(c)
        if (persist) prefs.edit().putString("crop_$key", "${c.left},${c.top},${c.right},${c.bottom}").apply()
    }

    private fun autoFit(l: WebLayer, bb: RectF) {
        l.onBounds = null
        if (bb.width() <= 0.01f || bb.height() <= 0.01f || prefs.contains("crop_" + l.source.key)) return
        val r = l.rect
        val c = l.crop
        // il riquadro attuale mostra la pagina da c.left a 1-c.right: si tiene il contenuto dov'è
        val pw = 1f - c.left - c.right
        val ph = 1f - c.top - c.bottom
        val nr = RectF(
            r.left + (bb.left - c.left) / pw * r.width(), r.top + (bb.top - c.top) / ph * r.height(),
            r.left + (bb.right - c.left) / pw * r.width(), r.top + (bb.bottom - c.top) / ph * r.height()
        )
        setCrop(l.source.key, RectF(bb.left, bb.top, 1f - bb.right, 1f - bb.bottom), true)
        setRectOf(l.source.key, nr, true)
        onLayoutChanged?.invoke()
    }

    var onLayoutChanged: (() -> Unit)? = null

    fun resetCrop(key: String) = setCrop(key, RectF(), true)

    fun rectOf(key: String): RectF? = when (key) {
        "camera" -> RectF(camRect)
        "chat" -> rect(CHAT)
        "alert" -> rect(ALERT)
        else -> webLayers.firstOrNull { it.source.key == key }?.rect?.let { RectF(it) }
    }

    fun setRectOf(key: String, r: RectF, persist: Boolean) {
        when (key) {
            "camera" -> {
                camRect = RectF(r)
                if (persist) prefs.edit().putString("cam_${camScene}" + (if (landscape) "_l" else "_p"),
                    "${r.left},${r.top},${r.right},${r.bottom}").apply()
            }
            "chat" -> setRect(CHAT, r, persist)
            "alert" -> setRect(ALERT, r, persist)
            else -> {
                val l = webLayers.firstOrNull { it.source.key == key } ?: return
                l.rect = RectF(r)
                if (persist) prefs.edit().putString(webKey(l.source), "${r.left},${r.top},${r.right},${r.bottom}").apply()
            }
        }
    }

    // ---------------------------------------------------------------- chat

    var onChat: ((ChatLine) -> Unit)? = null

    fun addChat(line: ChatLine) {
        main.post {
            onChat?.invoke(line)
            chat += LiveChatEntry(line)
            while (chat.size > 60) chat.removeAt(0)
            redrawChat()
        }
    }

    fun clearChat() {
        main.post {
            chat.clear()
            redrawChat()
        }
    }

    private val fadeTick = object : Runnable {
        override fun run() {
            if (chatFade && chat.isNotEmpty()) redrawChat()
            main.postDelayed(this, 5_000)
        }
    }

    init {
        main.postDelayed(fadeTick, 5_000)
    }

    private fun redrawChat() {
        main.post {
            val now = System.currentTimeMillis()
            val entries = if (placeholder && chat.isEmpty()) samples()
            else chat.filter { !chatFade || now - it.timeMs < 30_000 }
            val r = layers[CHAT].rect
            val w = (r.width() * outW).toInt().coerceAtLeast(32)
            val h = (r.height() * outH).toInt().coerceAtLeast(32)
            val list = entries.toList()
            render.removeCallbacksAndMessages(CHAT)
            render.postAtTime({ layers[CHAT].pending = drawChat(list, w, h) }, CHAT, android.os.SystemClock.uptimeMillis())
        }
    }

    private fun samples() = listOf(
        LiveChatEntry(ChatLine(L.t("Spettatore"), "#1E90FF", L.t("Ciao a tutti! Qui si vede la chat"))),
        LiveChatEntry(ChatLine(L.t("Moderatore"), "#00C853", L.t("Trascina il riquadro dove vuoi"))),
        LiveChatEntry(ChatLine(L.t("Amico"), "#FF7F50", L.t("e allarga l'angolo per ingrandirlo"))),
    )

    private fun baseText() = minOf(outW, outH) * 0.036f * textScale

    private fun drawChat(entries: List<LiveChatEntry>, w: Int, h: Int): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        if (entries.isEmpty()) return bmp
        val canvas = Canvas(bmp)
        val size = baseText()
        val pad = size * 0.5f
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size
            color = Color.WHITE
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
            setShadowLayer(size * 0.12f, 0f, size * 0.06f, 0xCC000000.toInt())
        }
        val textW = (w - pad * 2).toInt().coerceAtLeast(16)
        val layouts = ArrayList<StaticLayout>()
        var used = pad
        for (e in entries.asReversed()) {
            val text = buildLine(e.line, size)
            val l = StaticLayout.Builder.obtain(text, 0, text.length, paint, textW)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(0f, 1.05f)
                .setIncludePad(false)
                .build()
            if (used + l.height + pad > h && layouts.isNotEmpty()) break
            layouts += l
            used += l.height + size * 0.3f
        }
        val style = chatStyle
        if (style == 0 && chatBackground) {
            val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66000000 }
            val top = (h - used - pad * 0.4f).coerceAtLeast(0f)
            canvas.drawRoundRect(RectF(0f, top, w.toFloat(), h.toFloat()), size * 0.6f, size * 0.6f, bg)
        }
        if (style == 2) {
            // Neon: scritte che brillano
            for (l in layouts) l.paint.setShadowLayer(size * 0.35f, 0f, 0f, 0xFF00E5FF.toInt())
        }
        val bubble = Paint(Paint.ANTI_ALIAS_FLAG)
        var y = h - pad
        for ((idx, l) in layouts.withIndex()) {
            y -= l.height
            if (style == 1) {
                // Bolle: ogni messaggio nella sua nuvoletta, del colore di chi scrive
                var lw = 0f
                for (i in 0 until l.lineCount) lw = maxOf(lw, l.getLineWidth(i))
                val e = entries.asReversed().getOrNull(idx)
                val hsv = FloatArray(3)
                Color.colorToHSV(nameColor(e?.line?.color), hsv)
                hsv[2] = hsv[2] * 0.55f
                bubble.color = (Color.HSVToColor(hsv) and 0x00FFFFFF) or 0xE0000000.toInt()
                val r = RectF(pad * 0.4f, y - pad * 0.35f, pad + lw + pad * 0.6f, y + l.height + pad * 0.35f)
                val rad = size * 0.7f
                canvas.drawRoundRect(r, rad, rad, bubble)
                canvas.drawRect(r.left, r.bottom - rad, r.left + rad, r.bottom, bubble.apply { }) // angolo in basso a sinistra a punta
            }
            canvas.save() // il messaggio più vecchio, se non ci sta tutto, esce tagliato dall'alto
            canvas.translate(pad, y)
            l.draw(canvas)
            canvas.restore()
            y -= if (style == 1) size * 0.8f else size * 0.3f
        }
        return bmp
    }

    private fun buildLine(line: ChatLine, size: Float): CharSequence {
        val sb = SpannableStringBuilder()
        if (line.event != null && line.event != "highlight" && line.system != null) {
            val start = sb.length
            sb.append(line.system)
            sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(ForegroundColorSpan(0xFFCBB2FF.toInt()), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (line.text.isNotEmpty()) sb.append("  ")
        } else if (line.name.isNotEmpty()) {
            val start = sb.length
            sb.append(line.name)
            sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(ForegroundColorSpan(nameColor(line.color)), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.append(": ")
        }
        val textStart = sb.length
        sb.append(line.text)
        // Emote al posto delle parole (posizioni di Twitch in caratteri Unicode)
        for ((a, b, id) in line.emotes) {
            val s0 = codeIndex(line.text, a) ?: continue
            val s1 = codeIndex(line.text, b + 1) ?: continue
            if (s1 <= s0) continue
            val bmp = Emotes.get(id) { redrawChat() } ?: continue
            val d = BitmapDrawable(context.resources, bmp)
            val eh = (size * 1.25f).toInt()
            d.setBounds(0, 0, eh * bmp.width / bmp.height.coerceAtLeast(1), eh)
            sb.setSpan(ImageSpan(d, ImageSpan.ALIGN_BOTTOM), textStart + s0, textStart + s1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sb
    }

    private fun codeIndex(text: String, cp: Int): Int? = try {
        text.offsetByCodePoints(0, cp)
    } catch (_: Exception) {
        null
    }

    private fun nameColor(c: String?): Int {
        val parsed = try {
            if (c.isNullOrEmpty()) null else Color.parseColor(c)
        } catch (_: Exception) {
            null
        } ?: return 0xFFBF94FF.toInt()
        // Nomi troppo scuri si schiariscono, così si leggono sopra la fotocamera
        val hsv = FloatArray(3)
        Color.colorToHSV(parsed, hsv)
        if (hsv[2] < 0.65f) hsv[2] = 0.75f
        return Color.HSVToColor(hsv)
    }

    // ---------------------------------------------------------------- alert

    // Alert di prova: si vede anche con gli alert dell'app spenti.
    @Volatile private var forceAlert = false

    fun pushAlert(a: LiveAlert, force: Boolean = false) {
        if (!force) {
            WidgetInfo.onAlert(a)
            val g = alertGroup(a.kind)
            val kinds = alertKinds
            if (kinds != null && g in setOf("follow", "subs", "bits", "raid", "superchat") && g !in kinds) return
        }
        main.post {
            if (force) forceAlert = true
            alerts.addLast(a)
            if (layers[ALERT].startNs == 0L && !alertBusy) nextAlert()
        }
    }

    private var alertBusy = false
    private var currentAlert: LiveAlert? = null

    private fun nextAlert() {
        val a = alerts.removeFirstOrNull()
        if (a == null) {
            alertBusy = false
            currentAlert = null
            forceAlert = false
            return
        }
        alertBusy = true
        currentAlert = a
        val r = layers[ALERT].rect
        val w = (r.width() * outW).toInt().coerceAtLeast(32)
        val h = (r.height() * outH).toInt().coerceAtLeast(32)
        render.post {
            layers[ALERT].pending = drawAlert(a, w, h)
            layers[ALERT].startNs = System.nanoTime()
            main.post { onAlertShown?.invoke(a) }
            main.postDelayed({
                layers[ALERT].startNs = 0L
                main.postDelayed({ nextAlert() }, 500)
            }, ALERT_MS)
        }
    }

    private fun redrawAlert() {
        val a = currentAlert ?: return
        val r = layers[ALERT].rect
        val w = (r.width() * outW).toInt().coerceAtLeast(32)
        val h = (r.height() * outH).toInt().coerceAtLeast(32)
        render.post { layers[ALERT].pending = drawAlert(a, w, h) }
    }

    private fun alertColors(kind: String): Pair<Int, Int> = when (kind) {
        "follow" -> 0xFF2F6BFF.toInt() to 0xFF5AA0FF.toInt()
        "sub", "resub" -> 0xFF772CE8.toInt() to 0xFFB05CFF.toInt()
        "subgift" -> 0xFFC2185B.toInt() to 0xFFFF5C9A.toInt()
        "bits" -> 0xFFE65100.toInt() to 0xFFFFB300.toInt()
        "raid" -> 0xFF00897B.toInt() to 0xFF26D7AE.toInt()
        else -> 0xFF5C5C66.toInt() to 0xFF8C8C99.toInt()
    }

    private fun drawAlert(a: LiveAlert, w: Int, h: Int): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val st = alertStyle
        val radius = if (st == 1) h * 0.10f else h * 0.22f
        val (c1, c2) = alertColors(a.kind)
        val inset = if (st == 2) h * 0.08f else h * 0.04f
        val box = RectF(inset, inset, w - inset, h - inset)
        when (st) {
            2 -> {
                // Neon: fondo scuro e cornice luminosa del colore dell'avviso
                canvas.drawRoundRect(box, radius, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE60A0A12.toInt() })
                canvas.drawRoundRect(box, radius, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = h * 0.035f
                    color = c2
                    setShadowLayer(h * 0.08f, 0f, 0f, c2)
                })
            }
            else -> {
                val card = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = if (st == 1) LinearGradient(0f, 0f, w.toFloat(), 0f, c1, c2, Shader.TileMode.CLAMP)
                    else LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), c1, c2, Shader.TileMode.CLAMP)
                }
                canvas.drawRoundRect(box, radius, radius, card)
                canvas.drawRoundRect(box, radius, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = h * 0.03f
                    color = 0x55FFFFFF
                })
                if (st == 1) {
                    // Banner: striscia bianca a sinistra
                    canvas.drawRoundRect(RectF(inset, inset, inset + h * 0.06f, h - inset), h * 0.03f, h * 0.03f,
                        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
                }
            }
        }

        val hasMsg = a.message.isNotEmpty()
        val titleSize = h * (if (hasMsg) 0.20f else 0.24f)
        val nameSize = h * (if (hasMsg) 0.30f else 0.38f)
        val msgSize = h * 0.17f
        val maxW = w - h * 0.5f
        val title = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = titleSize
            color = 0xE6FFFFFF.toInt()
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
            letterSpacing = 0.08f
        }
        val name = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = nameSize
            color = Color.WHITE
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
            setShadowLayer(nameSize * 0.1f, 0f, nameSize * 0.05f, 0x88000000.toInt())
        }
        val msg = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = msgSize
            color = 0xF0FFFFFF.toInt()
            textAlign = Paint.Align.CENTER
        }
        fun fit(p: TextPaint, s: String): String {
            while (p.measureText(s) > maxW && p.textSize > 8f) p.textSize *= 0.92f
            return TextUtils.ellipsize(s, p, maxW, TextUtils.TruncateAt.END).toString()
        }
        val cx = if (st == 1) h * 0.25f else w / 2f
        if (st == 1) {
            title.textAlign = Paint.Align.LEFT
            name.textAlign = Paint.Align.LEFT
            msg.textAlign = Paint.Align.LEFT
        }
        if (st == 2) {
            title.color = c2
            name.setShadowLayer(name.textSize * 0.3f, 0f, 0f, c2)
        }
        val t = fit(title, a.title.uppercase())
        val n = fit(name, a.name)
        val block = title.textSize + name.textSize * 1.1f + (if (hasMsg) msg.textSize * 1.3f else 0f)
        var y = (h - block) / 2f + title.textSize * 0.85f
        canvas.drawText(t, cx, y, title)
        y += name.textSize * 1.1f
        canvas.drawText(n, cx, y, name)
        if (hasMsg) {
            y += msg.textSize * 1.3f
            canvas.drawText(fit(msg, a.message), cx, y, msg)
        }
        return bmp
    }

    // ---------------------------------------------------------------- OpenGL (thread della fotocamera)

    private var program = 0
    private val quad: FloatBuffer = floatBuffer(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
    private val uv: FloatBuffer = floatBuffer(0f, 1f, 1f, 1f, 0f, 0f, 1f, 0f) // bitmap: prima riga in alto

    private var programOes = 0
    private val uvCrop: FloatBuffer = floatBuffer(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)

    private fun drawWeb(x: Int, y: Int, w: Int, h: Int, preview: Boolean) {
        while (true) retired.poll()?.glRelease() ?: break
        val list = webLayers
        if (list.isEmpty()) return
        if (programOes == 0) programOes = buildProgram(VERTEX_OES, FRAGMENT_OES)
        GLES20.glUseProgram(programOes)
        for (l in list) {
            l.glUpdate()
            if (!l.hasFrame || !l.visible) continue
            val alpha = alphaOf(l.source.key, preview)
            if (alpha <= 0.001f) continue
            GLES20.glUniform1f(GLES20.glGetUniformLocation(programOes, "uAlpha"), alpha)
            val r = l.rect
            GLES20.glViewport(
                (x + r.left * w).toInt(), (y + h - r.bottom * h).toInt(),
                (r.width() * w).toInt().coerceAtLeast(1), (r.height() * h).toInt().coerceAtLeast(1)
            )
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, l.textureId)
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(programOes, "uTexMatrix"), 1, false, l.matrix, 0)
            val pos = GLES20.glGetAttribLocation(programOes, "aPosition")
            val tc = GLES20.glGetAttribLocation(programOes, "aTexCoord")
            GLES20.glEnableVertexAttribArray(pos)
            GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 0, quad)
            GLES20.glEnableVertexAttribArray(tc)
            val c = l.crop
            val u0 = c.left
            val u1 = 1f - c.right
            val v0 = c.bottom // le coordinate della texture partono dal basso
            val v1 = 1f - c.top
            uvCrop.position(0)
            uvCrop.put(floatArrayOf(u0, v0, u1, v0, u0, v1, u1, v1)).position(0)
            GLES20.glVertexAttribPointer(tc, 2, GLES20.GL_FLOAT, false, 0, uvCrop)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(pos)
            GLES20.glDisableVertexAttribArray(tc)
        }
    }

    // Maschera del passaggio telefono ↔ PC: un'immagine a tutto schermo sopra a tutto
    @Volatile private var maskPending: Bitmap? = null
    @Volatile var maskOn = false
    private var maskTex = 0

    fun setMask(bmp: Bitmap?) {
        if (bmp != null) maskPending = bmp
        maskOn = bmp != null
    }

    override fun glDraw(x: Int, y: Int, w: Int, h: Int, preview: Boolean) {
        if (program == 0) program = buildProgram(VERTEX, FRAGMENT)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA) // bitmap già premoltiplicate
        drawWeb(x, y, w, h, preview) // le pagine stanno sotto alla chat e agli alert dell'app
        GLES20.glUseProgram(program)
        val now = System.nanoTime()
        for ((i, layer) in layers.withIndex()) {
            layer.pending?.let { bmp ->
                layer.pending = null
                if (layer.tex == 0) {
                    val t = IntArray(1)
                    GLES20.glGenTextures(1, t, 0)
                    layer.tex = t[0]
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, layer.tex)
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
                }
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, layer.tex)
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
                layer.hasImage = true
                // l'anteprima e la diretta usano la stessa texture: la bitmap non serve più
                bmp.recycle()
            }
            if (!(layer.visible || (i == ALERT && forceAlert)) || !layer.hasImage) continue
            var alpha = when (i) {
                CHAT -> alphaOf("chat", preview)
                ALERT -> alphaOf("alert", preview)
                else -> 1f
            }
            if (alpha <= 0.001f) continue
            var scale = 1f
            var slide = 0f
            if (i == ALERT) {
                val start = layer.startNs
                if (start == 0L) continue
                val ms = (now - start) / 1_000_000L
                when {
                    ms < FADE_IN_MS -> {
                        val p = ms / FADE_IN_MS.toFloat()
                        val e = 1f - (1f - p) * (1f - p) * (1f - p)
                        alpha *= p
                        scale = 0.7f + 0.3f * e + kotlin.math.sin(p * Math.PI).toFloat() * 0.06f
                    }
                    ms > ALERT_MS - FADE_OUT_MS -> {
                        val p = ((ALERT_MS - ms) / FADE_OUT_MS.toFloat()).coerceIn(0f, 1f)
                        alpha *= p
                        slide = (1f - p) * 0.25f
                    }
                }
                if (ms > ALERT_MS) continue
            }
            val r = layer.rect
            val lw = r.width() * w * scale
            val lh = r.height() * h * scale
            val cx = x + (r.left + r.width() / 2f) * w
            val cyTop = (r.top + r.height() / 2f - slide * r.height()) * h
            val vx = (cx - lw / 2f).toInt()
            val vy = (y + h - cyTop - lh / 2f).toInt() // OpenGL conta dal basso
            GLES20.glViewport(vx, vy, lw.toInt().coerceAtLeast(1), lh.toInt().coerceAtLeast(1))
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, layer.tex)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "uAlpha"), alpha)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "sTexture"), 0)
            val pos = GLES20.glGetAttribLocation(program, "aPosition")
            val tc = GLES20.glGetAttribLocation(program, "aTexCoord")
            GLES20.glEnableVertexAttribArray(pos)
            GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 0, quad)
            GLES20.glEnableVertexAttribArray(tc)
            GLES20.glVertexAttribPointer(tc, 2, GLES20.GL_FLOAT, false, 0, uv)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(pos)
            GLES20.glDisableVertexAttribArray(tc)
        }
        maskPending?.let { bmp ->
            maskPending = null
            if (maskTex == 0) {
                val t = IntArray(1)
                GLES20.glGenTextures(1, t, 0)
                maskTex = t[0]
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, maskTex)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            }
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, maskTex)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
            bmp.recycle()
        }
        if (maskOn && maskTex != 0) {
            GLES20.glViewport(x, y, w, h)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, maskTex)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "uAlpha"), 1f)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "sTexture"), 0)
            val pos = GLES20.glGetAttribLocation(program, "aPosition")
            val tc = GLES20.glGetAttribLocation(program, "aTexCoord")
            GLES20.glEnableVertexAttribArray(pos)
            GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 0, quad)
            GLES20.glEnableVertexAttribArray(tc)
            GLES20.glVertexAttribPointer(tc, 2, GLES20.GL_FLOAT, false, 0, uv)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(pos)
            GLES20.glDisableVertexAttribArray(tc)
        }
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glViewport(x, y, w, h)
    }

    override fun glRelease() {
        for (l in layers) {
            if (l.tex != 0) GLES20.glDeleteTextures(1, intArrayOf(l.tex), 0)
            l.tex = 0
            l.hasImage = false
        }
        if (maskTex != 0) GLES20.glDeleteTextures(1, intArrayOf(maskTex), 0)
        maskTex = 0
        if (program != 0) GLES20.glDeleteProgram(program)
        program = 0
        if (programOes != 0) GLES20.glDeleteProgram(programOes)
        programOes = 0
        while (true) retired.poll()?.glRelease() ?: break
        webLayers.forEach { it.glRelease() }
        // Al prossimo collegamento le immagini vanno ricaricate
        redrawChat()
        redrawAlert()
    }

    private fun buildProgram(vs: String, fs: String): Int {
        fun shader(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src)
            GLES20.glCompileShader(s)
            return s
        }
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, shader(GLES20.GL_VERTEX_SHADER, vs))
        GLES20.glAttachShader(p, shader(GLES20.GL_FRAGMENT_SHADER, fs))
        GLES20.glLinkProgram(p)
        return p
    }

    private fun floatBuffer(vararg v: Float): FloatBuffer =
        ByteBuffer.allocateDirect(v.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(v)
            position(0)
        }

    fun release() {
        main.removeCallbacks(fadeTick)
        renderThread.quitSafely()
    }
}

// Immagini delle emote di Twitch e Kick (scaricate una volta e tenute in memoria).
object Emotes {
    private val cache = LruCache<String, Bitmap>(300)
    private val loading = ConcurrentHashMap.newKeySet<String>()
    private val client = OkHttpClient()

    // Null se non è ancora pronta: quando arriva viene chiamato onReady.
    fun get(id: String, onReady: () -> Unit): Bitmap? {
        cache.get(id)?.let { return it }
        if (!loading.add(id)) return null
        Thread {
            try {
                // emote di Kick: "kick:<id>"; le altre sono di Twitch
                val url = if (id.startsWith("kick:")) "https://files.kick.com/emotes/${id.removePrefix("kick:")}/fullsize"
                else "https://static-cdn.jtvnw.net/emoticons/v2/$id/static/dark/3.0"
                client.newCall(Request.Builder().url(url).build()).execute().use { res ->
                    val bytes = res.body?.bytes()
                    val bmp = if (res.isSuccessful && bytes != null) BitmapFactory.decodeByteArray(bytes, 0, bytes.size) else null
                    if (bmp != null) {
                        cache.put(id, bmp)
                        onReady()
                    }
                }
            } catch (_: Exception) {
            } finally {
                loading.remove(id)
            }
        }.start()
        return null
    }
}
