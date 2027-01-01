package android.graphics.drawable

import android.content.res.ColorStateList
import android.graphics.*

abstract class Drawable {
    interface Callback { fun invalidateDrawable(who: Drawable); fun scheduleDrawable(who: Drawable, what: Runnable, at: Long) {}; fun unscheduleDrawable(who: Drawable, what: Runnable) {} }
    var callback: Callback? = null
    val bounds = Rect()
    protected var tinta: ColorStateList? = null
    var stato: IntArray = IntArray(0)
    open var alpha: Int = 255
        set(v) { field = v; invalidateSelf() }
    abstract fun draw(canvas: Canvas)
    fun setBounds(l: Int, t: Int, r: Int, b: Int) { if (bounds.left != l || bounds.top != t || bounds.right != r || bounds.bottom != b) { bounds.set(l, t, r, b); onBoundsChange(bounds) } }
    fun setBounds(r: Rect) = setBounds(r.left, r.top, r.right, r.bottom)
    open fun onBoundsChange(b: Rect) {}
    open val intrinsicWidth: Int get() = -1
    open val intrinsicHeight: Int get() = -1
    open fun getPadding(r: Rect): Boolean { r.set(0, 0, 0, 0); return false }
    fun invalidateSelf() { callback?.invalidateDrawable(this) }
    open fun setState(s: IntArray): Boolean { if (s.contentEquals(stato)) return false; stato = s; return onStateChange(s) }
    open fun onStateChange(s: IntArray): Boolean { if (tinta?.isStateful == true) { invalidateSelf(); return true }; return false }
    open fun setTint(c: Int) { setTintList(ColorStateList.valueOf(c)) }
    open fun setTintList(c: ColorStateList?) { tinta = c; invalidateSelf() }
    open fun setTintMode(m: PorterDuff.Mode?) {}
    protected var filtro: ColorFilter? = null
    open var colorFilter: ColorFilter?
        get() = filtro
        set(v) { filtro = v; invalidateSelf() }
    fun setColorFilter(c: Int, m: PorterDuff.Mode) { colorFilter = PorterDuffColorFilter(c, m) }
    open fun mutate(): Drawable = this
    open fun contorno(o: Outline) { o.setRect(bounds.left, bounds.top, bounds.right, bounds.bottom) }
    protected fun tintaOra(): Int? = (filtro as? PorterDuffColorFilter)?.color ?: tinta?.getColorForState(stato, tinta!!.defaultColor)
    protected fun conAlpha(c: Int): Int = if (alpha == 255) c else (c and 0xFFFFFF) or (((c ushr 24) * alpha / 255) shl 24)
    abstract fun copia(): Drawable
}

open class ColorDrawable(c: Int = 0) : Drawable() {
    var color: Int = c
        set(v) { field = v; invalidateSelf() }
    private val p = Paint()
    override fun draw(canvas: Canvas) { val c = conAlpha(tintaOra() ?: color); if (c ushr 24 == 0) return; p.color = c; canvas.drawRect(bounds, p) }
    override fun copia() = ColorDrawable(color)
}

open class GradientDrawable() : Drawable() {
    enum class Orientation { TOP_BOTTOM, TR_BL, RIGHT_LEFT, BR_TL, BOTTOM_TOP, BL_TR, LEFT_RIGHT, TL_BR }
    companion object { const val RECTANGLE = 0; const val OVAL = 1; const val LINE = 2; const val RING = 3; const val LINEAR_GRADIENT = 0; const val RADIAL_GRADIENT = 1; const val SWEEP_GRADIENT = 2 }
    constructor(o: Orientation, c: IntArray?) : this() { orientation = o; colors = c }
    var orientation = Orientation.TOP_BOTTOM
        set(v) { field = v; rifai() }
    var colors: IntArray? = null
        set(v) { field = v; rifai() }
    var shape = RECTANGLE
        set(v) { field = v; invalidateSelf() }
    var cornerRadius = 0f
        set(v) { field = v; raggi = null; invalidateSelf() }
    private var raggi: FloatArray? = null
    var cornerRadii: FloatArray?
        get() = raggi
        set(v) { raggi = v; invalidateSelf() }
    var gradientType = LINEAR_GRADIENT
        set(v) { field = v; rifai() }
    var gradientRadius = 0f
        set(v) { field = v; rifai() }
    var gcx = 0.5f; var gcy = 0.5f; var raggioParte = false
    var posizioni: FloatArray? = null
    fun setGradientCenter(x: Float, y: Float) { gcx = x; gcy = y; rifai() }
    private var pieno: ColorStateList? = null
    val color: ColorStateList? get() = pieno
    fun setColors(c: IntArray, p: FloatArray?) { colors = c; posizioni = p; rifai() }
    fun setColor(c: Int) { pieno = ColorStateList.valueOf(c); colors = null; invalidateSelf() }
    fun setColor(c: ColorStateList?) { pieno = c; colors = null; invalidateSelf() }
    var spessore = 0; var coloreBordo: ColorStateList? = null; var tratto = 0f; var vuoto = 0f
    fun setStroke(w: Int, c: Int) = setStroke(w, ColorStateList.valueOf(c), 0f, 0f)
    fun setStroke(w: Int, c: ColorStateList?) = setStroke(w, c, 0f, 0f)
    fun setStroke(w: Int, c: Int, dw: Float, dg: Float) = setStroke(w, ColorStateList.valueOf(c), dw, dg)
    fun setStroke(w: Int, c: ColorStateList?, dw: Float, dg: Float) { spessore = w; coloreBordo = c; tratto = dw; vuoto = dg; invalidateSelf() }
    private var iw = -1; private var ih = -1
    fun setSize(w: Int, h: Int) { iw = w; ih = h }
    override val intrinsicWidth get() = iw
    override val intrinsicHeight get() = ih
    var margini: Rect? = null
    override fun getPadding(r: Rect): Boolean { val m = margini ?: return super.getPadding(r); r.set(m); return true }
    private var sfuma: Shader? = null
    private fun rifai() { sfuma = null; invalidateSelf() }
    override fun onBoundsChange(b: Rect) { sfuma = null }
    override fun onStateChange(s: IntArray): Boolean { invalidateSelf(); return true }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    private fun shader(): Shader? {
        val c = colors ?: return null
        sfuma?.let { return it }
        val l = bounds.left.toFloat(); val t = bounds.top.toFloat(); val rr = bounds.right.toFloat(); val b = bounds.bottom.toFloat()
        val cs = IntArray(c.size) { conAlpha(c[it]) }
        val s: Shader = if (gradientType == RADIAL_GRADIENT) {
            val g = if (raggioParte) gradientRadius * minOf(bounds.width(), bounds.height()) else gradientRadius
            RadialGradient(l + bounds.width() * gcx, t + bounds.height() * gcy, maxOf(g, 0.01f), cs, posizioni, Shader.TileMode.CLAMP)
        } else {
            val (x0, y0, x1, y1) = when (orientation) {
                Orientation.TOP_BOTTOM -> floatArrayOf(l, t, l, b); Orientation.TR_BL -> floatArrayOf(rr, t, l, b); Orientation.RIGHT_LEFT -> floatArrayOf(rr, t, l, t)
                Orientation.BR_TL -> floatArrayOf(rr, b, l, t); Orientation.BOTTOM_TOP -> floatArrayOf(l, b, l, t); Orientation.BL_TR -> floatArrayOf(l, b, rr, t)
                Orientation.LEFT_RIGHT -> floatArrayOf(l, t, rr, t); Orientation.TL_BR -> floatArrayOf(l, t, rr, b)
            }
            LinearGradient(x0, y0, x1, y1, cs, posizioni, Shader.TileMode.CLAMP)
        }
        sfuma = s
        return s
    }
    private fun giro(pp: Paint) {
        if (shape == OVAL) canvas!!.drawOval(r, pp)
        else {
            val rad = raggi
            val mx = minOf(r.width(), r.height()) / 2
            if (rad != null) { val path = Path(); path.addRoundRect(r, FloatArray(8) { rad.getOrElse(it) { 0f } }, Path.Direction.CW); canvas!!.drawPath(path, pp) }
            else if (cornerRadius > 0) { val q = minOf(cornerRadius, mx); canvas!!.drawRoundRect(r, q, q, pp) }
            else canvas!!.drawRect(r, pp)
        }
    }
    private var canvas: Canvas? = null
    override fun draw(canvas: Canvas) {
        this.canvas = canvas
        val m = spessore / 2f
        r.set(bounds.left + m, bounds.top + m, bounds.right - m, bounds.bottom - m)
        if (r.width() <= 0 && r.height() <= 0) return
        val sh = shader()
        val t = tintaOra()
        val c = if (sh != null) conAlpha(t ?: Color.BLACK) else pieno?.let { conAlpha(t ?: it.getColorForState(stato, it.defaultColor)) } ?: (if (t != null && pieno != null) conAlpha(t) else 0)
        if (sh != null || c ushr 24 != 0) {
            p.style = Paint.Style.FILL; p.shader = if (t == null) sh else null; p.color = c; p.pathEffect = null
            giro(p)
        }
        val b = coloreBordo
        if (spessore > 0 && b != null) {
            p.shader = null; p.style = Paint.Style.STROKE; p.strokeWidth = spessore.toFloat()
            p.color = conAlpha(t ?: b.getColorForState(stato, b.defaultColor))
            p.pathEffect = if (tratto > 0) DashPathEffect(floatArrayOf(tratto, vuoto), 0f) else null
            giro(p)
        }
        this.canvas = null
    }
    override fun contorno(o: Outline) {
        if (shape == OVAL) o.setOval(bounds.left, bounds.top, bounds.right, bounds.bottom)
        else o.setRoundRect(bounds.left, bounds.top, bounds.right, bounds.bottom, minOf(cornerRadius, minOf(bounds.width(), bounds.height()) / 2f))
    }
    override fun copia(): Drawable = GradientDrawable().also { g ->
        g.orientation = orientation; g.pieno = pieno; if (colors != null) g.colors = colors; g.shape = shape; g.cornerRadius = cornerRadius; g.raggi = raggi; g.gradientType = gradientType
        g.gradientRadius = gradientRadius; g.raggioParte = raggioParte; g.gcx = gcx; g.gcy = gcy; g.posizioni = posizioni; g.spessore = spessore; g.coloreBordo = coloreBordo; g.tratto = tratto; g.vuoto = vuoto
        g.iw = iw; g.ih = ih; g.margini = margini; g.tinta = tinta; g.alpha = alpha
    }
}

open class LayerDrawable(val strati: Array<Drawable>) : Drawable(), Drawable.Callback {
    val inset = Array(strati.size) { Rect() }
    init { for (s in strati) s.callback = this }
    val numberOfLayers get() = strati.size
    fun getDrawable(i: Int) = strati[i]
    fun setLayerInset(i: Int, l: Int, t: Int, r: Int, b: Int) = inset[i].set(l, t, r, b)
    override fun invalidateDrawable(who: Drawable) = invalidateSelf()
    override fun onBoundsChange(b: Rect) { for ((i, s) in strati.withIndex()) s.setBounds(b.left + inset[i].left, b.top + inset[i].top, b.right - inset[i].right, b.bottom - inset[i].bottom) }
    override fun onStateChange(s: IntArray): Boolean { for (x in strati) x.setState(s); return true }
    override val intrinsicWidth get() = strati.maxOfOrNull { it.intrinsicWidth } ?: -1
    override val intrinsicHeight get() = strati.maxOfOrNull { it.intrinsicHeight } ?: -1
    override fun draw(canvas: Canvas) { for (s in strati) { s.alpha = alpha; s.draw(canvas) } }
    override fun setTintList(c: ColorStateList?) { for (s in strati) s.setTintList(c) }
    override fun contorno(o: Outline) { strati.firstOrNull()?.contorno(o) }
    override fun copia(): Drawable = LayerDrawable(Array(strati.size) { strati[it].copia() }).also { for (i in inset.indices) it.inset[i].set(inset[i]) }
}

class InsetDrawable(val dentro: Drawable, var l: Int, var t: Int, var r: Int, var b: Int) : Drawable(), Drawable.Callback {
    constructor(d: Drawable, i: Int) : this(d, i, i, i, i)
    init { dentro.callback = this }
    fun inset(a: Int, c: Int, d: Int, e: Int) { l = a; t = c; r = d; b = e; onBoundsChange(bounds) }
    override fun invalidateDrawable(who: Drawable) = invalidateSelf()
    override fun onBoundsChange(b: Rect) = dentro.setBounds(b.left + l, b.top + t, b.right - r, b.bottom - this.b)
    override fun onStateChange(s: IntArray) = dentro.setState(s)
    override fun draw(canvas: Canvas) = dentro.draw(canvas)
    override fun contorno(o: Outline) = dentro.contorno(o)
    override fun setTintList(c: ColorStateList?) = dentro.setTintList(c)
    override fun copia() = InsetDrawable(dentro.copia(), l, t, r, b)
}

open class StateListDrawable : Drawable(), Drawable.Callback {
    val voci = ArrayList<Pair<IntArray, Drawable>>()
    private var ora: Drawable? = null
    fun addState(s: IntArray, d: Drawable) { voci.add(s to d); d.callback = this; if (ora == null) scegli() }
    override fun invalidateDrawable(who: Drawable) = invalidateSelf()
    private fun scegli() { val d = voci.firstOrNull { ColorStateList.vale(it.first, stato) }?.second; if (d !== ora) { ora = d; d?.setBounds(bounds); invalidateSelf() } }
    override fun onBoundsChange(b: Rect) { ora?.setBounds(b) }
    override fun onStateChange(s: IntArray): Boolean { scegli(); ora?.setState(s); return true }
    override fun draw(canvas: Canvas) { ora?.let { it.alpha = alpha; it.draw(canvas) } }
    override val intrinsicWidth get() = ora?.intrinsicWidth ?: -1
    override val intrinsicHeight get() = ora?.intrinsicHeight ?: -1
    override fun contorno(o: Outline) { ora?.contorno(o) ?: super.contorno(o) }
    override fun copia(): Drawable = StateListDrawable().also { for ((s, d) in voci) it.addState(s, d.copia()) }
}

open class BitmapDrawable(r: android.content.res.Resources?, val bitmap: Bitmap?) : Drawable() {
    constructor(b: Bitmap?) : this(null, b)
    private val p = Paint(Paint.FILTER_BITMAP_FLAG)
    override val intrinsicWidth get() = bitmap?.width ?: -1
    override val intrinsicHeight get() = bitmap?.height ?: -1
    override fun draw(canvas: Canvas) { val b = bitmap ?: return; if (b.isRecycled) return; p.alpha = alpha; p.colorFilter = tintaOra()?.let { PorterDuffColorFilter(it, PorterDuff.Mode.SRC_IN) }; canvas.drawBitmap(b, null, bounds, p) }
    override fun copia() = BitmapDrawable(null, bitmap)
}

// Immagini vettoriali (le icone dell'app)
class VectorDrawable : Drawable() {
    class Pezzo(val path: Path, val fill: Int, val stroke: Int, val w: Float, val cap: Paint.Cap, val join: Paint.Join, val sfuma: Shader?)
    var w = 24; var h = 24; var vw = 24f; var vh = 24f
    val pezzi = ArrayList<Pezzo>()
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override val intrinsicWidth get() = w
    override val intrinsicHeight get() = h
    fun tintaBase(c: Int) { tinta = ColorStateList.valueOf(c) }
    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty()) return
        canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(bounds.width() / vw, bounds.height() / vh)
        val t = tintaOra()
        fun c(x: Int): Int { if (t == null) return conAlpha(x); return conAlpha((t and 0xFFFFFF) or (((t ushr 24) * (x ushr 24) / 255) shl 24)) }
        for (q in pezzi) {
            if (q.fill ushr 24 != 0 || q.sfuma != null) { p.style = Paint.Style.FILL; p.shader = if (t == null) q.sfuma else null; p.color = if (q.sfuma != null) c(Color.BLACK) else c(q.fill); canvas.drawPath(q.path, p); p.shader = null }
            if (q.stroke ushr 24 != 0 && q.w > 0) { p.style = Paint.Style.STROKE; p.color = c(q.stroke); p.strokeWidth = q.w; p.strokeCap = q.cap; p.strokeJoin = q.join; canvas.drawPath(q.path, p) }
        }
        canvas.restore()
    }
    override fun copia(): Drawable = VectorDrawable().also { it.w = w; it.h = h; it.vw = vw; it.vh = vh; it.pezzi.addAll(pezzi); it.tinta = tinta }
}

// Onda al tocco: un velo chiaro che cresce dal dito
class RippleDrawable(var coloreOnda: ColorStateList, val contenuto: Drawable?, val maschera: Drawable?) : Drawable(), Drawable.Callback {
    init { contenuto?.callback = this }
    private var x = 0f; private var y = 0f; private var inizio = 0L; private var fine = 0L; private var premuto = false
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val forma = Outline()
    fun setColor(c: ColorStateList) { coloreOnda = c; invalidateSelf() }
    fun punto(a: Float, b: Float) { x = a; y = b }
    override fun invalidateDrawable(who: Drawable) = invalidateSelf()
    override val intrinsicWidth get() = contenuto?.intrinsicWidth ?: -1
    override val intrinsicHeight get() = contenuto?.intrinsicHeight ?: -1
    override fun getPadding(r: Rect) = contenuto?.getPadding(r) ?: super.getPadding(r)
    override fun onBoundsChange(b: Rect) { contenuto?.setBounds(b); maschera?.setBounds(b) }
    override fun setTintList(c: ColorStateList?) { contenuto?.setTintList(c) }
    override fun contorno(o: Outline) { (maschera ?: contenuto)?.contorno(o) ?: super.contorno(o) }
    override fun onStateChange(s: IntArray): Boolean {
        contenuto?.setState(s)
        val giu = android.R.attr.state_pressed in s && android.R.attr.state_enabled in s
        val ora = pb.ponte.sistema.adesso()
        if (giu && !premuto) { premuto = true; inizio = ora; fine = 0 } else if (!giu && premuto) { premuto = false; fine = maxOf(ora, inizio + 90) }
        invalidateSelf(); return true
    }
    override fun draw(canvas: Canvas) {
        contenuto?.let { it.alpha = alpha; it.draw(canvas) }
        if (inizio == 0L) return
        val ora = pb.ponte.sistema.adesso()
        val cresce = ((ora - inizio) / 225f).coerceIn(0f, 1f)
        val via = if (fine == 0L) 1f else 1f - ((ora - fine) / 150f).coerceIn(0f, 1f)
        if (via <= 0f) { inizio = 0; return }
        val c = coloreOnda.getColorForState(stato, coloreOnda.defaultColor)
        p.color = (c and 0xFFFFFF) or ((((c ushr 24) * via * minOf(1f, cresce * 3)).toInt()) shl 24)
        canvas.save()
        contorno(forma)
        if (forma.raggio > 0) { val path = Path(); path.addRoundRect(RectF(forma.r), forma.raggio, forma.raggio, Path.Direction.CW); canvas.clipPath(path) } else canvas.clipRect(bounds)
        val dx = maxOf(bounds.width() / 2f, 1f); val dy = maxOf(bounds.height() / 2f, 1f)
        val rmax = kotlin.math.hypot(dx, dy); val e = 1 - (1 - cresce) * (1 - cresce)
        canvas.drawCircle(bounds.left + x + (dx - x) * e, bounds.top + y + (dy - y) * e, rmax * (0.3f + 0.7f * e), p)
        canvas.restore()
        if (cresce < 1f || fine != 0L) invalidateSelf()
    }
    override fun copia(): Drawable = RippleDrawable(coloreOnda, contenuto?.copia(), maschera?.copia())
}
