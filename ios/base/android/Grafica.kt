package android.graphics

import pb.ponte.Tela
import pb.ponte.sistema

object Color {
    const val BLACK = 0xFF000000.toInt()
    const val DKGRAY = 0xFF444444.toInt()
    const val GRAY = 0xFF888888.toInt()
    const val LTGRAY = 0xFFCCCCCC.toInt()
    const val WHITE = 0xFFFFFFFF.toInt()
    const val RED = 0xFFFF0000.toInt()
    const val GREEN = 0xFF00FF00.toInt()
    const val BLUE = 0xFF0000FF.toInt()
    const val YELLOW = 0xFFFFFF00.toInt()
    const val TRANSPARENT = 0
    fun alpha(c: Int) = c ushr 24
    fun red(c: Int) = (c shr 16) and 255
    fun green(c: Int) = (c shr 8) and 255
    fun blue(c: Int) = c and 255
    fun rgb(r: Int, g: Int, b: Int) = argb(255, r, g, b)
    fun argb(a: Int, r: Int, g: Int, b: Int) = (a shl 24) or (r shl 16) or (g shl 8) or b
    fun parseColor(s: String): Int {
        if (s.isEmpty()) throw IllegalArgumentException("Unknown color")
        if (s[0] == '#') {
            val h = s.substring(1)
            val v = h.toLongOrNull(16) ?: throw IllegalArgumentException("Unknown color")
            return when (h.length) {
                6 -> (v or 0xFF000000L).toInt()
                8 -> v.toInt()
                3 -> { val r = (v shr 8 and 15).toInt(); val g = (v shr 4 and 15).toInt(); val b = (v and 15).toInt(); rgb(r * 17, g * 17, b * 17) }
                else -> throw IllegalArgumentException("Unknown color")
            }
        }
        return when (s.lowercase()) {
            "black" -> BLACK; "white" -> WHITE; "red" -> RED; "green" -> GREEN; "blue" -> BLUE; "gray", "grey" -> GRAY; "yellow" -> YELLOW
            else -> throw IllegalArgumentException("Unknown color")
        }
    }
    fun colorToHSV(c: Int, hsv: FloatArray) {
        val r = red(c) / 255f; val g = green(c) / 255f; val b = blue(c) / 255f
        val mx = maxOf(r, g, b); val mn = minOf(r, g, b); val dl = mx - mn
        var h = 0f
        if (dl > 0) h = when (mx) { r -> 60 * (((g - b) / dl) % 6); g -> 60 * ((b - r) / dl + 2); else -> 60 * ((r - g) / dl + 4) }
        if (h < 0) h += 360f
        hsv[0] = h; hsv[1] = if (mx == 0f) 0f else dl / mx; hsv[2] = mx
    }
    fun HSVToColor(hsv: FloatArray): Int = HSVToColor(255, hsv)
    fun HSVToColor(a: Int, hsv: FloatArray): Int {
        val c = hsv[2] * hsv[1]; val x = c * (1 - kotlin.math.abs((hsv[0] / 60f) % 2 - 1)); val m = hsv[2] - c
        val (r, g, b) = when ((hsv[0] / 60f).toInt()) { 0 -> Triple(c, x, 0f); 1 -> Triple(x, c, 0f); 2 -> Triple(0f, c, x); 3 -> Triple(0f, x, c); 4 -> Triple(x, 0f, c); else -> Triple(c, 0f, x) }
        fun q(v: Float) = ((v + m) * 255 + 0.5f).toInt().coerceIn(0, 255)
        return argb(a, q(r), q(g), q(b))
    }
}

class Point(var x: Int = 0, var y: Int = 0)
class PointF(var x: Float = 0f, var y: Float = 0f)

class Rect(var left: Int = 0, var top: Int = 0, var right: Int = 0, var bottom: Int = 0) {
    constructor(r: Rect) : this(r.left, r.top, r.right, r.bottom)
    fun width() = right - left
    fun height() = bottom - top
    fun centerX() = (left + right) shr 1
    fun centerY() = (top + bottom) shr 1
    fun exactCenterX() = (left + right) * 0.5f
    fun exactCenterY() = (top + bottom) * 0.5f
    fun isEmpty() = left >= right || top >= bottom
    fun set(l: Int, t: Int, r: Int, b: Int) { left = l; top = t; right = r; bottom = b }
    fun set(r: Rect) = set(r.left, r.top, r.right, r.bottom)
    fun contains(x: Int, y: Int) = x in left until right && y in top until bottom
    fun offset(dx: Int, dy: Int) { left += dx; right += dx; top += dy; bottom += dy }
    fun inset(dx: Int, dy: Int) { left += dx; right -= dx; top += dy; bottom -= dy }
    fun intersect(r: Rect): Boolean {
        if (left < r.right && r.left < right && top < r.bottom && r.top < bottom) {
            set(maxOf(left, r.left), maxOf(top, r.top), minOf(right, r.right), minOf(bottom, r.bottom)); return true
        }
        return false
    }
    override fun equals(other: Any?) = other is Rect && other.left == left && other.top == top && other.right == right && other.bottom == bottom
    override fun hashCode() = ((left * 31 + top) * 31 + right) * 31 + bottom
}

class RectF(var left: Float = 0f, var top: Float = 0f, var right: Float = 0f, var bottom: Float = 0f) {
    constructor(r: RectF) : this(r.left, r.top, r.right, r.bottom)
    constructor(r: Rect) : this(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat())
    fun width() = right - left
    fun height() = bottom - top
    fun centerX() = (left + right) * 0.5f
    fun centerY() = (top + bottom) * 0.5f
    fun isEmpty() = left >= right || top >= bottom
    fun set(l: Float, t: Float, r: Float, b: Float) { left = l; top = t; right = r; bottom = b }
    fun set(r: RectF) = set(r.left, r.top, r.right, r.bottom)
    fun contains(x: Float, y: Float) = x >= left && x < right && y >= top && y < bottom
    fun offset(dx: Float, dy: Float) { left += dx; right += dx; top += dy; bottom += dy }
    fun offsetTo(x: Float, y: Float) { right += x - left; bottom += y - top; left = x; top = y }
    fun inset(dx: Float, dy: Float) { left += dx; right -= dx; top += dy; bottom -= dy }
    fun union(r: RectF) { left = minOf(left, r.left); top = minOf(top, r.top); right = maxOf(right, r.right); bottom = maxOf(bottom, r.bottom) }
    companion object { fun intersects(a: RectF, b: RectF) = a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom }
}

class Matrix {
    val m = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
    fun reset() { for (i in 0 until 9) m[i] = if (i % 4 == 0) 1f else 0f }
    private fun pre(a: FloatArray) { mul(m.copyOf(), a) }
    private fun post(a: FloatArray) { mul(a, m.copyOf()) }
    private fun mul(a: FloatArray, b: FloatArray) { for (r in 0..2) for (c in 0..2) m[r * 3 + c] = a[r * 3] * b[c] + a[r * 3 + 1] * b[3 + c] + a[r * 3 + 2] * b[6 + c] }
    fun setScale(x: Float, y: Float) { reset(); m[0] = x; m[4] = y }
    fun setTranslate(x: Float, y: Float) { reset(); m[2] = x; m[5] = y }
    fun preScale(x: Float, y: Float): Boolean { pre(floatArrayOf(x, 0f, 0f, 0f, y, 0f, 0f, 0f, 1f)); return true }
    fun postScale(x: Float, y: Float): Boolean { post(floatArrayOf(x, 0f, 0f, 0f, y, 0f, 0f, 0f, 1f)); return true }
    fun preTranslate(x: Float, y: Float): Boolean { pre(floatArrayOf(1f, 0f, x, 0f, 1f, y, 0f, 0f, 1f)); return true }
    fun postTranslate(x: Float, y: Float): Boolean { post(floatArrayOf(1f, 0f, x, 0f, 1f, y, 0f, 0f, 1f)); return true }
    fun postRotate(d: Float): Boolean { val r = d * kotlin.math.PI / 180; val c = kotlin.math.cos(r).toFloat(); val s = kotlin.math.sin(r).toFloat(); post(floatArrayOf(c, -s, 0f, s, c, 0f, 0f, 0f, 1f)); return true }
    fun preRotate(d: Float): Boolean { val r = d * kotlin.math.PI / 180; val c = kotlin.math.cos(r).toFloat(); val s = kotlin.math.sin(r).toFloat(); pre(floatArrayOf(c, -s, 0f, s, c, 0f, 0f, 0f, 1f)); return true }
}

object PixelFormat { const val TRANSLUCENT = -3; const val OPAQUE = -1; const val RGBA_8888 = 1 }

object PorterDuff { enum class Mode { CLEAR, SRC, DST, SRC_OVER, DST_OVER, SRC_IN, DST_IN, SRC_OUT, DST_OUT, SRC_ATOP, DST_ATOP, XOR, ADD, MULTIPLY, SCREEN } }
open class Xfermode
class PorterDuffXfermode(val mode: PorterDuff.Mode) : Xfermode()
open class ColorFilter
class PorterDuffColorFilter(val color: Int, val mode: PorterDuff.Mode) : ColorFilter()
open class PathEffect
class DashPathEffect(val intervals: FloatArray, val phase: Float) : PathEffect()

open class Shader {
    enum class TileMode { CLAMP, REPEAT, MIRROR }
    var local: Matrix? = null
    fun setLocalMatrix(m: Matrix?) { local = m }
}
class LinearGradient(val x0: Float, val y0: Float, val x1: Float, val y1: Float, val colors: IntArray, val positions: FloatArray?, val tile: TileMode) : Shader() {
    constructor(x0: Float, y0: Float, x1: Float, y1: Float, c0: Int, c1: Int, tile: TileMode) : this(x0, y0, x1, y1, intArrayOf(c0, c1), null, tile)
}
class RadialGradient(val cx: Float, val cy: Float, val r: Float, val colors: IntArray, val positions: FloatArray?, val tile: TileMode) : Shader() {
    constructor(cx: Float, cy: Float, r: Float, c0: Int, c1: Int, tile: TileMode) : this(cx, cy, r, intArrayOf(c0, c1), null, tile)
}
class BitmapShader(val bitmap: Bitmap, val tx: TileMode, val ty: TileMode) : Shader()

class Typeface internal constructor(val nome: String, val dati: Any, val style: Int = NORMAL) {
    val isBold get() = style and BOLD != 0
    companion object {
        const val NORMAL = 0; const val BOLD = 1; const val ITALIC = 2; const val BOLD_ITALIC = 3
        private val noti = HashMap<String, Typeface>()
        private fun famiglia(n: String, style: Int): Typeface = noti.getOrPut("$n/$style") {
            // pesi veri di Roboto, come fa Android: il grassetto vale «peso della famiglia + 300»
            val base = when (n) { "sans-serif-thin" -> 100; "sans-serif-light", "sans-serif-condensed-light" -> 300; "sans-serif-medium", "sans-serif-condensed-medium" -> 500; "sans-serif-black" -> 900; else -> 400 }
            val peso = minOf(900, if (style and BOLD != 0) base + 300 else base)
            val file = (if (n.startsWith("sans-serif-condensed")) "stretto" else if (n == "monospace") "fisso" else "roboto") + "@" + peso + (if (style and ITALIC != 0) "i" else "")
            Typeface(n, sistema.grafica.typeface(file, null), style)
        }
        val DEFAULT: Typeface get() = famiglia("sans-serif", NORMAL)
        val DEFAULT_BOLD: Typeface get() = famiglia("sans-serif", BOLD)
        val SANS_SERIF: Typeface get() = DEFAULT
        val MONOSPACE: Typeface get() = famiglia("monospace", NORMAL)
        fun create(family: String?, style: Int): Typeface = famiglia(family ?: "sans-serif", style)
        fun create(t: Typeface?, style: Int): Typeface {
            if (t == null) return famiglia("sans-serif", style)
            if (t.nome.startsWith("file:")) return if (t.style == style) t else Typeface(t.nome, t.dati, style)
            return famiglia(t.nome, style)
        }
        fun create(t: Typeface?, weight: Int, italic: Boolean): Typeface = create(t, if (weight >= 600) BOLD else NORMAL)
        private val file = HashMap<String, Typeface>()
        fun daRisorsa(r: android.content.res.Resources, nome: String): Typeface = daFile(nome.substringBefore('.').let { n -> r.fileFont(n) })
        fun daFile(nome: String): Typeface = file.getOrPut(nome) { Typeface("file:$nome", sistema.grafica.typeface(nome, sistema.risorsa(nome))) }
    }
}

open class Paint(flags: Int = 0) {
    constructor(p: Paint) : this() { set(p) }
    enum class Style { FILL, STROKE, FILL_AND_STROKE }
    enum class Cap { BUTT, ROUND, SQUARE }
    enum class Join { MITER, ROUND, BEVEL }
    enum class Align { LEFT, CENTER, RIGHT }
    class FontMetrics { var top = 0f; var ascent = 0f; var descent = 0f; var bottom = 0f; var leading = 0f }
    class FontMetricsInt { var top = 0; var ascent = 0; var descent = 0; var bottom = 0; var leading = 0 }

    var color: Int = Color.BLACK
    var style = Style.FILL
    var strokeWidth = 0f
    var strokeCap = Cap.BUTT
    var strokeJoin = Join.MITER
    var textAlign = Align.LEFT
    var textSize = 12f
    var letterSpacing = 0f
    var textScaleX = 1f
    var isAntiAlias = true
    var isFilterBitmap = true
    var isDither = false
    var isFakeBoldText = false
    var isUnderlineText = false
    var isSubpixelText = true
    var shader: Shader? = null
    var xfermode: Xfermode? = null
    var colorFilter: ColorFilter? = null
    var pathEffect: PathEffect? = null
    private var face: Typeface? = null
    var typeface: Typeface?
        get() = face
        set(v) { face = v; fmDi = null }
    // ombra del testo
    var ombraR = 0f; var ombraX = 0f; var ombraY = 0f; var ombraC = 0
    fun setShadowLayer(r: Float, dx: Float, dy: Float, c: Int) { ombraR = r; ombraX = dx; ombraY = dy; ombraC = c }
    fun clearShadowLayer() { ombraR = 0f }

    var alpha: Int
        get() = color ushr 24
        set(v) { color = (color and 0xFFFFFF) or (v.coerceIn(0, 255) shl 24) }

    var fontFeatureSettings: String? = null
    var flags: Int
        get() = (if (isAntiAlias) 1 else 0) or (if (isUnderlineText) 8 else 0) or (if (isBarrato) 16 else 0) or (if (isFakeBoldText) 32 else 0)
        set(v) { isAntiAlias = v and 1 != 0; isUnderlineText = v and 8 != 0; isBarrato = v and 16 != 0; isFakeBoldText = v and 32 != 0 }
    var isBarrato = false
    fun reset() { set(Paint()) }
    fun set(p: Paint) {
        color = p.color; style = p.style; strokeWidth = p.strokeWidth; strokeCap = p.strokeCap; strokeJoin = p.strokeJoin; textAlign = p.textAlign
        textSize = p.textSize; letterSpacing = p.letterSpacing; shader = p.shader; xfermode = p.xfermode; colorFilter = p.colorFilter; pathEffect = p.pathEffect
        typeface = p.typeface; isFakeBoldText = p.isFakeBoldText; isUnderlineText = p.isUnderlineText; isAntiAlias = p.isAntiAlias
        ombraR = p.ombraR; ombraX = p.ombraX; ombraY = p.ombraY; ombraC = p.ombraC
    }

    val faccia: Typeface get() = face ?: Typeface.DEFAULT
    // grassetto finto: solo per i caratteri caricati da file, come su Android
    val finto: Boolean get() = isFakeBoldText || (face?.let { it.isBold && it.nome.startsWith("file:") && !it.nome.contains("bold") } ?: false)
    private var fmDi: pb.ponte.Metrica? = null
    private var fmSize = 0f
    fun metrica(): pb.ponte.Metrica {
        val m = fmDi
        if (m != null && fmSize == textSize) return m
        return sistema.grafica.metrica(faccia.dati, textSize, finto).also { fmDi = it; fmSize = textSize }
    }
    val fontMetrics: FontMetrics get() = metrica().let { m -> FontMetrics().apply { top = m.top; ascent = m.ascent; descent = m.descent; bottom = m.bottom } }
    val fontMetricsInt: FontMetricsInt get() = metrica().let { m ->
        FontMetricsInt().apply { top = kotlin.math.floor(m.top).toInt(); ascent = kotlin.math.round(m.ascent).toInt(); descent = kotlin.math.round(m.descent).toInt(); bottom = kotlin.math.ceil(m.bottom).toInt() }
    }
    fun ascent() = metrica().ascent
    fun descent() = metrica().descent
    val fontSpacing: Float get() = metrica().let { it.descent - it.ascent }
    fun measureText(s: String) = if (s.isEmpty()) 0f else sistema.grafica.larghezza(s, this)
    fun measureText(s: CharSequence, a: Int, b: Int) = measureText(s.subSequence(a, b).toString())
    fun getTextBounds(s: String, a: Int, b: Int, r: Rect) {
        val w = measureText(s.substring(a, b)); val m = metrica()
        r.set(0, kotlin.math.floor(m.ascent * 0.78f).toInt(), kotlin.math.ceil(w).toInt(), 0)
    }
    companion object {
        const val ANTI_ALIAS_FLAG = 1; const val FILTER_BITMAP_FLAG = 2; const val DITHER_FLAG = 4; const val SUBPIXEL_TEXT_FLAG = 128
    }
}

class Path {
    enum class Direction { CW, CCW }
    enum class FillType { WINDING, EVEN_ODD }
    enum class Op { DIFFERENCE, INTERSECT, UNION, XOR, REVERSE_DIFFERENCE }
    var fillType = FillType.WINDING
    // comandi: 0 muovi, 1 linea, 2 quadratica, 3 cubica, 4 chiudi
    val ops = ArrayList<Int>()
    var pts = FloatArray(32)
    var nativo: Any? = null; var nativoV = -1 // forma già pronta per il disegno, e a quale versione
    var n = 0
    private var x = 0f; private var y = 0f; private var sx = 0f; private var sy = 0f
    var versione = 0
    var cache: Any? = null
    var cacheV = -1
    private fun p(vararg f: Float) { if (n + f.size > pts.size) pts = pts.copyOf(maxOf(pts.size * 2, n + f.size)); for (v in f) pts[n++] = v; versione++ }
    fun isEmpty() = ops.isEmpty()
    fun reset() { ops.clear(); n = 0; x = 0f; y = 0f; versione++ }
    fun rewind() = reset()
    fun moveTo(a: Float, b: Float) { ops.add(0); p(a, b); x = a; y = b; sx = a; sy = b }
    fun rMoveTo(a: Float, b: Float) = moveTo(x + a, y + b)
    private fun via() { if (ops.isEmpty() || ops.last() == 4) moveTo(x, y) }
    fun lineTo(a: Float, b: Float) { via(); ops.add(1); p(a, b); x = a; y = b }
    fun rLineTo(a: Float, b: Float) = lineTo(x + a, y + b)
    fun quadTo(a: Float, b: Float, c: Float, d: Float) { via(); ops.add(2); p(a, b, c, d); x = c; y = d }
    fun cubicTo(a: Float, b: Float, c: Float, d: Float, e: Float, f: Float) { via(); ops.add(3); p(a, b, c, d, e, f); x = e; y = f }
    fun close() { if (ops.isNotEmpty() && ops.last() != 4) { ops.add(4); versione++ }; x = sx; y = sy }
    fun addRect(l: Float, t: Float, r: Float, b: Float, d: Direction) { moveTo(l, t); if (d == Direction.CW) { lineTo(r, t); lineTo(r, b); lineTo(l, b) } else { lineTo(l, b); lineTo(r, b); lineTo(r, t) }; close() }
    fun addRect(r: RectF, d: Direction) = addRect(r.left, r.top, r.right, r.bottom, d)
    fun addCircle(cx: Float, cy: Float, r: Float, d: Direction) = addOval(RectF(cx - r, cy - r, cx + r, cy + r), d)
    fun addOval(o: RectF, d: Direction) { val rx = o.width() / 2; val ry = o.height() / 2; addRoundRect(o, floatArrayOf(rx, ry, rx, ry, rx, ry, rx, ry), d) }
    fun addRoundRect(r: RectF, rx: Float, ry: Float, d: Direction) = addRoundRect(r, floatArrayOf(rx, ry, rx, ry, rx, ry, rx, ry), d)
    fun addRoundRect(l: Float, t: Float, r: Float, b: Float, rx: Float, ry: Float, d: Direction) = addRoundRect(RectF(l, t, r, b), rx, ry, d)
    fun addRoundRect(o: RectF, rr: FloatArray, d: Direction) {
        val k = 0.5522848f; val w = o.width(); val h = o.height()
        val q = FloatArray(8) { if (it % 2 == 0) minOf(rr[it], w / 2) else minOf(rr[it], h / 2) }
        val l = o.left; val t = o.top; val r = o.right; val b = o.bottom
        moveTo(l + q[0], t)
        lineTo(r - q[2], t); cubicTo(r - q[2] + k * q[2], t, r, t + q[3] - k * q[3], r, t + q[3])
        lineTo(r, b - q[5]); cubicTo(r, b - q[5] + k * q[5], r - q[4] + k * q[4], b, r - q[4], b)
        lineTo(l + q[6], b); cubicTo(l + q[6] - k * q[6], b, l, b - q[7] + k * q[7], l, b - q[7])
        lineTo(l, t + q[1]); cubicTo(l, t + q[1] - k * q[1], l + q[0] - k * q[0], t, l + q[0], t)
        close()
    }
    fun arcTo(o: RectF, start: Float, sweep: Float, force: Boolean) {
        val cx = o.centerX(); val cy = o.centerY(); val rx = o.width() / 2; val ry = o.height() / 2
        val pezzi = kotlin.math.ceil(kotlin.math.abs(sweep) / 90.0).toInt().coerceAtLeast(1)
        var a = start * kotlin.math.PI / 180; val da = sweep * kotlin.math.PI / 180 / pezzi
        val x0 = (cx + rx * kotlin.math.cos(a)).toFloat(); val y0 = (cy + ry * kotlin.math.sin(a)).toFloat()
        if (force || ops.isEmpty()) moveTo(x0, y0) else lineTo(x0, y0)
        val k = 4.0 / 3 * kotlin.math.tan(da / 4)
        repeat(pezzi) {
            val b = a + da
            cubicTo((cx + rx * (kotlin.math.cos(a) - k * kotlin.math.sin(a))).toFloat(), (cy + ry * (kotlin.math.sin(a) + k * kotlin.math.cos(a))).toFloat(),
                (cx + rx * (kotlin.math.cos(b) + k * kotlin.math.sin(b))).toFloat(), (cy + ry * (kotlin.math.sin(b) - k * kotlin.math.cos(b))).toFloat(),
                (cx + rx * kotlin.math.cos(b)).toFloat(), (cy + ry * kotlin.math.sin(b)).toFloat())
            a = b
        }
    }
    fun arcTo(o: RectF, start: Float, sweep: Float) = arcTo(o, start, sweep, false)
    fun addArc(o: RectF, start: Float, sweep: Float) = arcTo(o, start, sweep, true)
    fun addPath(p: Path) { var k = 0; for (op in p.ops) when (op) {
        0 -> { moveTo(p.pts[k], p.pts[k + 1]); k += 2 }; 1 -> { lineTo(p.pts[k], p.pts[k + 1]); k += 2 }
        2 -> { quadTo(p.pts[k], p.pts[k + 1], p.pts[k + 2], p.pts[k + 3]); k += 4 }
        3 -> { cubicTo(p.pts[k], p.pts[k + 1], p.pts[k + 2], p.pts[k + 3], p.pts[k + 4], p.pts[k + 5]); k += 6 }; else -> close() } }
    fun offset(dx: Float, dy: Float) { var i = 0; while (i < n) { pts[i] += dx; pts[i + 1] += dy; i += 2 }; versione++ }
    // arco delle immagini vettoriali (SVG)
    fun arcoSvg(rx0: Float, ry0: Float, rot: Float, grande: Boolean, verso: Boolean, x1: Float, y1: Float) {
        val x0 = x.toDouble(); val y0 = y.toDouble(); var rx = kotlin.math.abs(rx0).toDouble(); var ry = kotlin.math.abs(ry0).toDouble()
        if (rx == 0.0 || ry == 0.0 || (x0 == x1.toDouble() && y0 == y1.toDouble())) return lineTo(x1, y1)
        val ph = rot * kotlin.math.PI / 180; val c = kotlin.math.cos(ph); val s = kotlin.math.sin(ph)
        val dx = (x0 - x1) / 2; val dy = (y0 - y1) / 2; val xp = c * dx + s * dy; val yp = -s * dx + c * dy
        val la = xp * xp / (rx * rx) + yp * yp / (ry * ry)
        if (la > 1) { rx *= kotlin.math.sqrt(la); ry *= kotlin.math.sqrt(la) }
        val num = (rx * rx * ry * ry - rx * rx * yp * yp - ry * ry * xp * xp).coerceAtLeast(0.0)
        var co = kotlin.math.sqrt(num / (rx * rx * yp * yp + ry * ry * xp * xp)); if (grande == verso) co = -co
        val cxp = co * rx * yp / ry; val cyp = -co * ry * xp / rx
        val cx = c * cxp - s * cyp + (x0 + x1) / 2; val cy = s * cxp + c * cyp + (y0 + y1) / 2
        val a0 = kotlin.math.atan2((yp - cyp) / ry, (xp - cxp) / rx); var da = kotlin.math.atan2((-yp - cyp) / ry, (-xp - cxp) / rx) - a0
        if (verso && da < 0) da += 2 * kotlin.math.PI; if (!verso && da > 0) da -= 2 * kotlin.math.PI
        val pz = kotlin.math.ceil(kotlin.math.abs(da) / (kotlin.math.PI / 2) - 1e-6).toInt().coerceAtLeast(1); val d = da / pz; val k = 4.0 / 3 * kotlin.math.tan(d / 4)
        fun px(u: Double, v: Double) = (c * rx * u - s * ry * v + cx).toFloat()
        fun py(u: Double, v: Double) = (s * rx * u + c * ry * v + cy).toFloat()
        var a = a0
        repeat(pz) { val b = a + d
            val ca = kotlin.math.cos(a); val sa = kotlin.math.sin(a); val cb = kotlin.math.cos(b); val sb = kotlin.math.sin(b)
            cubicTo(px(ca - k * sa, sa + k * ca), py(ca - k * sa, sa + k * ca), px(cb + k * sb, sb - k * cb), py(cb + k * sb, sb - k * cb), px(cb, sb), py(cb, sb)); a = b }
    }
}

class Outline {
    var tipo = 0; val r = Rect(); var raggio = 0f; var alpha = 1f
    fun setEmpty() { tipo = 0 }
    fun setRoundRect(l: Int, t: Int, rr: Int, b: Int, rad: Float) { tipo = 2; r.set(l, t, rr, b); raggio = rad }
    fun setRoundRect(q: Rect, rad: Float) = setRoundRect(q.left, q.top, q.right, q.bottom, rad)
    fun setRect(l: Int, t: Int, rr: Int, b: Int) = setRoundRect(l, t, rr, b, 0f)
    fun setOval(l: Int, t: Int, rr: Int, b: Int) = setRoundRect(l, t, rr, b, minOf(rr - l, b - t) / 2f)
}

class Bitmap(val width: Int, val height: Int, var dati: Any?) {
    enum class Config { ALPHA_8, RGB_565, ARGB_8888, HARDWARE }
    enum class CompressFormat { JPEG, PNG, WEBP }
    val config: Config? get() = Config.ARGB_8888
    val isMutable get() = true
    var generazione = 0 // cambia quando ci si disegna sopra
    val isRecycled get() = dati == null
    fun recycle() { dati = null }
    fun hasAlpha() = true
    val byteCount get() = width * height * 4
    fun eraseColor(c: Int) { Canvas(this).drawColor(c, PorterDuff.Mode.SRC) }
    fun getPixel(x: Int, y: Int) = sistema.grafica.pixels(this)[y * width + x]
    fun getPixels(px: IntArray, off: Int, stride: Int, x: Int, y: Int, w: Int, h: Int) { val a = sistema.grafica.pixels(this); for (r in 0 until h) a.copyInto(px, off + r * stride, (y + r) * width + x, (y + r) * width + x + w) }
    fun compress(f: CompressFormat, q: Int, o: java.io.OutputStream): Boolean { o.write(sistema.grafica.encode(this, f == CompressFormat.PNG, q)); return true }
    fun copy(c: Config, m: Boolean): Bitmap = createBitmap(width, height, c).also { Canvas(it).drawBitmap(this, 0f, 0f, null) }
    companion object {
        fun createBitmap(w: Int, h: Int, c: Config): Bitmap { require(w > 0 && h > 0) { "width and height must be > 0" }; return Bitmap(w, h, sistema.grafica.bitmap(w, h)) }
        fun createBitmap(px: IntArray, w: Int, h: Int, c: Config): Bitmap = createBitmap(w, h, c).also { sistema.grafica.setPixels(it, px) }
        fun createBitmap(b: Bitmap, x: Int, y: Int, w: Int, h: Int): Bitmap = createBitmap(w, h, Config.ARGB_8888).also { Canvas(it).drawBitmap(b, Rect(x, y, x + w, y + h), RectF(0f, 0f, w.toFloat(), h.toFloat()), null) }
        fun createScaledBitmap(b: Bitmap, w: Int, h: Int, filter: Boolean): Bitmap = createBitmap(w, h, Config.ARGB_8888).also { Canvas(it).drawBitmap(b, null, RectF(0f, 0f, w.toFloat(), h.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG)) }
    }
}

object BitmapFactory {
    class Options { var inJustDecodeBounds = false; var inSampleSize = 1; var outWidth = 0; var outHeight = 0; var inPreferredConfig = Bitmap.Config.ARGB_8888; var inMutable = false }
    fun decodeByteArray(b: ByteArray, off: Int, len: Int, o: Options? = null): Bitmap? {
        val m = try { sistema.grafica.decode(if (off == 0 && len == b.size) b else b.copyOfRange(off, off + len)) } catch (_: Throwable) { null } ?: return null
        if (o != null) { o.outWidth = m.width; o.outHeight = m.height; if (o.inJustDecodeBounds) return null
            if (o.inSampleSize > 1) return Bitmap.createScaledBitmap(m, maxOf(1, m.width / o.inSampleSize), maxOf(1, m.height / o.inSampleSize), true) }
        return m
    }
    fun decodeFile(p: String, o: Options? = null): Bitmap? = try { java.io.File(p).readBytes().let { decodeByteArray(it, 0, it.size, o) } } catch (_: Throwable) { null }
    fun decodeStream(s: java.io.InputStream?, r: Rect? = null, o: Options? = null): Bitmap? = try { s?.readBytes()?.let { decodeByteArray(it, 0, it.size, o) } } catch (_: Throwable) { null }
    fun decodeResource(r: android.content.res.Resources, id: Int, o: Options? = null): Bitmap? = r.immagine(id)
}

open class Canvas(val tela: Tela, val width: Int = 0, val height: Int = 0) {
    constructor(b: Bitmap) : this(sistema.grafica.telaPer(b), b.width, b.height) { b.generazione++; su = b }
    private var su: Bitmap? = null
    private var livello = 1
    val saveCount get() = livello
    private fun q(p: Paint) = p
    fun save(): Int { tela.save(); return livello++ }
    fun saveLayer(r: RectF?, p: Paint?): Int { tela.saveLayer(r?.left ?: 0f, r?.top ?: 0f, r?.right ?: width.toFloat(), r?.bottom ?: height.toFloat(), (p?.alpha ?: 255) / 255f); return livello++ }
    fun saveLayer(l: Float, t: Float, r: Float, b: Float, p: Paint?): Int { tela.saveLayer(l, t, r, b, (p?.alpha ?: 255) / 255f); return livello++ }
    fun saveLayerAlpha(l: Float, t: Float, r: Float, b: Float, a: Int): Int { tela.saveLayer(l, t, r, b, a / 255f); return livello++ }
    fun restore() { if (livello > 1) { tela.restore(); livello-- } }
    fun restoreToCount(n: Int) { while (livello > n) restore() }
    fun translate(x: Float, y: Float) = tela.translate(x, y)
    fun scale(x: Float, y: Float) = tela.scale(x, y)
    fun scale(x: Float, y: Float, px: Float, py: Float) { tela.translate(px, py); tela.scale(x, y); tela.translate(-px, -py) }
    fun rotate(d: Float) = tela.rotate(d)
    fun rotate(d: Float, px: Float, py: Float) { tela.translate(px, py); tela.rotate(d); tela.translate(-px, -py) }
    fun concat(m: Matrix?) { if (m != null) tela.concat(m.m) }
    fun clipRect(l: Float, t: Float, r: Float, b: Float): Boolean { tela.clipRect(l, t, r, b); return true }
    fun clipRect(l: Int, t: Int, r: Int, b: Int): Boolean = clipRect(l.toFloat(), t.toFloat(), r.toFloat(), b.toFloat())
    fun clipRect(r: RectF) = clipRect(r.left, r.top, r.right, r.bottom)
    fun clipRect(r: Rect) = clipRect(r.left, r.top, r.right, r.bottom)
    fun clipPath(p: Path): Boolean { tela.clipPath(p); return true }
    fun drawColor(c: Int) = drawColor(c, PorterDuff.Mode.SRC_OVER)
    fun drawColor(c: Int, m: PorterDuff.Mode) { tela.rect(-100000f, -100000f, 100000f, 100000f, Paint().apply { color = c; if (m != PorterDuff.Mode.SRC_OVER) xfermode = PorterDuffXfermode(m) }) }
    fun drawPaint(p: Paint) = tela.rect(-100000f, -100000f, 100000f, 100000f, p)
    fun drawRect(l: Float, t: Float, r: Float, b: Float, p: Paint) = tela.rect(l, t, r, b, q(p))
    fun drawRect(r: RectF, p: Paint) = drawRect(r.left, r.top, r.right, r.bottom, p)
    fun drawRect(r: Rect, p: Paint) = drawRect(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat(), p)
    fun drawRoundRect(r: RectF, rx: Float, ry: Float, p: Paint) = drawRoundRect(r.left, r.top, r.right, r.bottom, rx, ry, p)
    fun drawRoundRect(l: Float, t: Float, r: Float, b: Float, rx: Float, ry: Float, p: Paint) = tela.roundRect(l, t, r, b, floatArrayOf(rx, ry, rx, ry, rx, ry, rx, ry), p)
    fun drawCircle(x: Float, y: Float, r: Float, p: Paint) = tela.oval(x - r, y - r, x + r, y + r, p)
    fun drawOval(r: RectF, p: Paint) = tela.oval(r.left, r.top, r.right, r.bottom, p)
    fun drawOval(l: Float, t: Float, r: Float, b: Float, p: Paint) = tela.oval(l, t, r, b, p)
    fun drawArc(r: RectF, s: Float, w: Float, c: Boolean, p: Paint) = tela.arc(r.left, r.top, r.right, r.bottom, s, w, c, p)
    fun drawArc(l: Float, t: Float, r: Float, b: Float, s: Float, w: Float, c: Boolean, p: Paint) = tela.arc(l, t, r, b, s, w, c, p)
    fun drawLine(a: Float, b: Float, c: Float, d: Float, p: Paint) = tela.line(a, b, c, d, p)
    fun drawPath(path: Path, p: Paint) = tela.path(path, p)
    fun drawText(s: String, x: Float, y: Float, p: Paint) { if (s.isNotEmpty()) tela.text(s, when (p.textAlign) { Paint.Align.LEFT -> x; Paint.Align.CENTER -> x - p.measureText(s) / 2; else -> x - p.measureText(s) }, y, p) }
    fun drawText(s: CharSequence, a: Int, b: Int, x: Float, y: Float, p: Paint) = drawText(s.subSequence(a, b).toString(), x, y, p)
    fun drawBitmap(b: Bitmap, x: Float, y: Float, p: Paint?) = tela.bitmap(b, 0f, 0f, b.width.toFloat(), b.height.toFloat(), x, y, x + b.width, y + b.height, p)
    fun drawBitmap(b: Bitmap, s: Rect?, d: RectF, p: Paint?) = tela.bitmap(b, (s?.left ?: 0).toFloat(), (s?.top ?: 0).toFloat(), (s?.right ?: b.width).toFloat(), (s?.bottom ?: b.height).toFloat(), d.left, d.top, d.right, d.bottom, p)
    fun drawBitmap(b: Bitmap, s: Rect?, d: Rect, p: Paint?) = drawBitmap(b, s, RectF(d), p)
}
