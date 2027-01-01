package android.widget

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.*
import android.text.*
import android.util.AttributeSet
import android.util.TypedValue
import android.view.*
import pb.ponte.sistema

// ------------------------------------------------------------------------------------------------ contenitori
open class FrameLayout(c: Context, a: AttributeSet? = null, d: Int = 0) : ViewGroup(c, a, d) {
    open class LayoutParams(w: Int, h: Int, var gravity: Int = -1) : MarginLayoutParams(w, h) { constructor(p: ViewGroup.LayoutParams) : this(p.width, p.height) { if (p is MarginLayoutParams) setMargins(p.leftMargin, p.topMargin, p.rightMargin, p.bottomMargin) }
        companion object { const val MATCH_PARENT = -1; const val WRAP_CONTENT = -2 } }
    var measureAllChildren = false
    override fun generateDefaultLayoutParams(): ViewGroup.LayoutParams = LayoutParams(-1, -1)
    override fun adatta(p: ViewGroup.LayoutParams) = if (p is LayoutParams) p else LayoutParams(p)
    override fun daXml(a: AttributeSet, r: android.content.res.Resources) = LayoutParams(0, 0).also { leggi(it, a, r); a["android:layout_gravity"]?.let { g -> it.gravity = Gravity.leggi(g) } }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val adattaM = MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.EXACTLY || MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.EXACTLY
        var mw = 0; var mh = 0; val poi = ArrayList<View>()
        for (v in figli.toTypedArray()) { if (v.visibility == GONE) continue
            misura(v, widthMeasureSpec, 0, heightMeasureSpec, 0); val p = v.layoutParams as LayoutParams
            mw = maxOf(mw, v.measuredWidth + p.leftMargin + p.rightMargin); mh = maxOf(mh, v.measuredHeight + p.topMargin + p.bottomMargin)
            if (adattaM && (p.width == -1 || p.height == -1)) poi.add(v) }
        mw = maxOf(mw + paddingLeft + paddingRight, suggestedMinimumWidth); mh = maxOf(mh + paddingTop + paddingBottom, suggestedMinimumHeight)
        setMeasuredDimension(resolveSize(mw, widthMeasureSpec), resolveSize(mh, heightMeasureSpec))
        if (poi.size > 1 || poi.size == 1) for (v in poi) { val p = v.layoutParams as LayoutParams
            val w = if (p.width == -1) MeasureSpec.makeMeasureSpec(maxOf(0, measuredWidth - paddingLeft - paddingRight - p.leftMargin - p.rightMargin), MeasureSpec.EXACTLY) else spec(widthMeasureSpec, paddingLeft + paddingRight + p.leftMargin + p.rightMargin, p.width)
            val h = if (p.height == -1) MeasureSpec.makeMeasureSpec(maxOf(0, measuredHeight - paddingTop - paddingBottom - p.topMargin - p.bottomMargin), MeasureSpec.EXACTLY) else spec(heightMeasureSpec, paddingTop + paddingBottom + p.topMargin + p.bottomMargin, p.height)
            v.measure(w, h) }
    }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val pl = paddingLeft; val pr = r - l - paddingRight; val pt = paddingTop; val pb = b - t - paddingBottom
        for (v in figli.toTypedArray()) { if (v.visibility == GONE) continue
            val p = v.layoutParams as LayoutParams; val w = v.measuredWidth; val h = v.measuredHeight; val g = if (p.gravity == -1) Gravity.TOP or Gravity.LEFT else p.gravity
            val x = when (Gravity.orizz(g)) { Gravity.CENTER_HORIZONTAL -> pl + (pr - pl - w) / 2 + p.leftMargin - p.rightMargin; Gravity.RIGHT -> pr - w - p.rightMargin; else -> pl + p.leftMargin }
            val y = when (Gravity.vert(g)) { Gravity.CENTER_VERTICAL -> pt + (pb - pt - h) / 2 + p.topMargin - p.bottomMargin; Gravity.BOTTOM -> pb - h - p.bottomMargin; else -> pt + p.topMargin }
            v.layout(x, y, x + w, y + h) }
    }
}

open class LinearLayout(c: Context, a: AttributeSet? = null, d: Int = 0) : ViewGroup(c, a, d) {
    companion object { const val HORIZONTAL = 0; const val VERTICAL = 1; const val SHOW_DIVIDER_NONE = 0; const val SHOW_DIVIDER_MIDDLE = 2 }
    open class LayoutParams(w: Int, h: Int, var weight: Float = 0f) : MarginLayoutParams(w, h) { var gravity = -1
        constructor(p: ViewGroup.LayoutParams) : this(p.width, p.height) { if (p is MarginLayoutParams) setMargins(p.leftMargin, p.topMargin, p.rightMargin, p.bottomMargin); if (p is LayoutParams) { weight = p.weight; gravity = p.gravity } }
        companion object { const val MATCH_PARENT = -1; const val WRAP_CONTENT = -2 } }
    var orientation = HORIZONTAL
        set(v) { if (field != v) { field = v; requestLayout() } }
    var gravity = Gravity.LEFT or Gravity.TOP
        set(v) { var g = v; if (g and 7 == 0) g = g or Gravity.LEFT; if (g and 0x70 == 0) g = g or Gravity.TOP; if (field != g) { field = g; requestLayout() } }
    fun setHorizontalGravity(g: Int) { gravity = (gravity and 7.inv()) or (g and 7) }
    fun setVerticalGravity(g: Int) { gravity = (gravity and 0x70.inv()) or (g and 0x70) }
    var isBaselineAligned = true
    var weightSum = -1f
    var showDividers = 0; var dividerDrawable: Drawable? = null; var dividerPadding = 0
    init { if (a != null) { a["android:orientation"]?.let { orientation = if (it == "vertical") 1 else 0 }; a["android:gravity"]?.let { gravity = Gravity.leggi(it) }; a["android:baselineAligned"]?.let { isBaselineAligned = it == "true" }; a["android:weightSum"]?.let { weightSum = it.toFloat() } } }
    override fun generateDefaultLayoutParams(): ViewGroup.LayoutParams = LayoutParams(if (orientation == VERTICAL) -1 else -2, -2)
    override fun adatta(p: ViewGroup.LayoutParams) = if (p is LayoutParams) p else LayoutParams(p)
    override fun daXml(a: AttributeSet, r: android.content.res.Resources) = LayoutParams(0, 0).also { leggi(it, a, r); a["android:layout_gravity"]?.let { g -> it.gravity = Gravity.leggi(g) }; a["android:layout_weight"]?.let { w -> it.weight = w.toFloat() } }
    private var tot = 0
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) { if (orientation == VERTICAL) vert(widthMeasureSpec, heightMeasureSpec) else oriz(widthMeasureSpec, heightMeasureSpec) }
    private fun vert(ws: Int, hs: Int) {
        tot = 0; var mw = 0; var alt = 0; var pesoW = 0; var tutti = true; var pesi = 0f
        val wm = MeasureSpec.getMode(ws); val hm = MeasureSpec.getMode(hs); var abbina = false; var saltata = false; var extra = 0
        for (v in figli.toTypedArray()) { if (v.visibility == GONE) continue
            val p = v.layoutParams as LayoutParams; pesi += p.weight
            val usa = p.height == 0 && p.weight > 0
            if (hm == MeasureSpec.EXACTLY && usa) { tot = maxOf(tot, tot + p.topMargin + p.bottomMargin); saltata = true }
            else { if (usa) p.height = -2
                misura(v, ws, 0, hs, if (pesi == 0f) tot else 0)
                if (usa) { p.height = 0; extra += v.measuredHeight }
                tot = maxOf(tot, tot + v.measuredHeight + p.topMargin + p.bottomMargin) }
            var qui = false; if (wm != MeasureSpec.EXACTLY && p.width == -1) { abbina = true; qui = true }
            val m = p.leftMargin + p.rightMargin; val w = v.measuredWidth + m; mw = maxOf(mw, w); tutti = tutti && p.width == -1
            if (p.weight > 0) pesoW = maxOf(pesoW, if (qui) m else w) else alt = maxOf(alt, if (qui) m else w) }
        tot += paddingTop + paddingBottom
        val alto = resolveSize(maxOf(tot, suggestedMinimumHeight), hs)
        var resto = alto - tot + extra
        if (saltata || (resto != 0 && pesi > 0f)) {
            var ps = if (weightSum > 0) weightSum else pesi; tot = 0
            for (v in figli.toTypedArray()) { if (v.visibility == GONE) continue
                val p = v.layoutParams as LayoutParams
                if (p.weight > 0) { val q = (p.weight * resto / ps).toInt(); resto -= q; ps -= p.weight
                    val h = if (p.height == 0) q else v.measuredHeight + q
                    v.measure(spec(ws, paddingLeft + paddingRight + p.leftMargin + p.rightMargin, p.width), MeasureSpec.makeMeasureSpec(maxOf(0, h), MeasureSpec.EXACTLY)) }
                val m = p.leftMargin + p.rightMargin; val w = v.measuredWidth + m; mw = maxOf(mw, w)
                alt = maxOf(alt, if (wm != MeasureSpec.EXACTLY && p.width == -1) m else w); tutti = tutti && p.width == -1
                tot = maxOf(tot, tot + v.measuredHeight + p.topMargin + p.bottomMargin) }
            tot += paddingTop + paddingBottom
        } else alt = maxOf(alt, pesoW)
        if (!tutti && wm != MeasureSpec.EXACTLY) mw = alt
        mw = maxOf(mw + paddingLeft + paddingRight, suggestedMinimumWidth)
        setMeasuredDimension(resolveSize(mw, ws), alto)
        if (abbina) { val u = MeasureSpec.makeMeasureSpec(measuredWidth, MeasureSpec.EXACTLY)
            for (v in figli.toTypedArray()) { if (v.visibility == GONE) continue; val p = v.layoutParams as LayoutParams
                if (p.width == -1) v.measure(spec(u, paddingLeft + paddingRight + p.leftMargin + p.rightMargin, -1), MeasureSpec.makeMeasureSpec(v.measuredHeight, MeasureSpec.EXACTLY)) } }
    }
    private fun conBase(p: LayoutParams) = isBaselineAligned && p.height != -1 && (Gravity.vert(if (p.gravity < 0) gravity else p.gravity)).let { it == Gravity.TOP || it == 0 }
    private var su = 0; private var giu = 0
    private fun oriz(ws: Int, hs: Int) {
        tot = 0; var mh = 0; var alt = 0; var pesoH = 0; var tutti = true; var pesi = 0f
        val wm = MeasureSpec.getMode(ws); val hm = MeasureSpec.getMode(hs); var abbina = false; var saltata = false; var extra = 0
        su = -1; giu = -1
        for (v in figli.toTypedArray()) { if (v.visibility == GONE) continue
            val p = v.layoutParams as LayoutParams; pesi += p.weight
            val usa = p.width == 0 && p.weight > 0
            if (wm == MeasureSpec.EXACTLY && usa) { tot += p.leftMargin + p.rightMargin
                if (isBaselineAligned) { v.measure(MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(ws), MeasureSpec.UNSPECIFIED), MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(hs), MeasureSpec.UNSPECIFIED)) } else saltata = true }
            else { if (usa) p.width = -2
                misura(v, ws, if (pesi == 0f) tot else 0, hs, 0)
                if (usa) { p.width = 0; extra += v.measuredWidth }
                tot = maxOf(tot, tot + v.measuredWidth + p.leftMargin + p.rightMargin) }
            var qui = false; if (hm != MeasureSpec.EXACTLY && p.height == -1) { abbina = true; qui = true }
            val m = p.topMargin + p.bottomMargin; val h = v.measuredHeight + m
            if (conBase(p)) { val b = v.baseline; if (b >= 0) { su = maxOf(su, b + p.topMargin); giu = maxOf(giu, h - b - p.topMargin) } }
            mh = maxOf(mh, h); tutti = tutti && p.height == -1
            if (p.weight > 0) pesoH = maxOf(pesoH, if (qui) m else h) else alt = maxOf(alt, if (qui) m else h) }
        if (su != -1) mh = maxOf(mh, su + giu)
        tot += paddingLeft + paddingRight
        val largo = resolveSize(maxOf(tot, suggestedMinimumWidth), ws)
        var resto = largo - tot + extra
        if (saltata || (resto != 0 && pesi > 0f) || (wm == MeasureSpec.EXACTLY && pesi > 0f)) {
            var ps = if (weightSum > 0) weightSum else pesi; su = -1; giu = -1; mh = -1; tot = 0
            for (v in figli.toTypedArray()) { if (v.visibility == GONE) continue
                val p = v.layoutParams as LayoutParams
                if (p.weight > 0) { val q = (p.weight * resto / ps).toInt(); resto -= q; ps -= p.weight
                    val w = if (p.width == 0) q else v.measuredWidth + q
                    v.measure(MeasureSpec.makeMeasureSpec(maxOf(0, w), MeasureSpec.EXACTLY), spec(hs, paddingTop + paddingBottom + p.topMargin + p.bottomMargin, p.height)) }
                tot = maxOf(tot, tot + v.measuredWidth + p.leftMargin + p.rightMargin)
                val qui = hm != MeasureSpec.EXACTLY && p.height == -1
                val m = p.topMargin + p.bottomMargin; val h = v.measuredHeight + m; mh = maxOf(mh, h); alt = maxOf(alt, if (qui) m else h); tutti = tutti && p.height == -1
                if (conBase(p)) { val b = v.baseline; if (b >= 0) { su = maxOf(su, b + p.topMargin); giu = maxOf(giu, h - b - p.topMargin) } } }
            tot += paddingLeft + paddingRight
            if (su != -1) mh = maxOf(mh, su + giu)
        } else alt = maxOf(alt, pesoH)
        if (!tutti && hm != MeasureSpec.EXACTLY) mh = alt.let { if (su != -1) maxOf(it, su + giu) else it }
        mh = maxOf(mh + paddingTop + paddingBottom, suggestedMinimumHeight)
        setMeasuredDimension(largo, resolveSize(mh, hs))
        if (abbina) { val u = MeasureSpec.makeMeasureSpec(measuredHeight, MeasureSpec.EXACTLY)
            for (v in figli.toTypedArray()) { if (v.visibility == GONE) continue; val p = v.layoutParams as LayoutParams
                if (p.height == -1) v.measure(MeasureSpec.makeMeasureSpec(v.measuredWidth, MeasureSpec.EXACTLY), spec(u, paddingTop + paddingBottom + p.topMargin + p.bottomMargin, -1)) } }
    }
    override val baseline: Int get() { if (orientation == HORIZONTAL) { val v = figli.firstOrNull { it.visibility != GONE } ?: return -1; val b = v.baseline; return if (b < 0) -1 else v.top + b }
        val v = figli.firstOrNull() ?: return -1; val b = v.baseline; if (b < 0) return -1; var y = paddingTop; if (Gravity.vert(gravity) == Gravity.BOTTOM) y = bottom - top - paddingBottom - tot; return y + (v.layoutParams as LayoutParams).topMargin + b }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        if (orientation == VERTICAL) {
            val w = r - l; val dr = w - paddingRight; val sp = w - paddingLeft - paddingRight
            var y = when (Gravity.vert(gravity)) { Gravity.BOTTOM -> paddingTop + b - t - tot; Gravity.CENTER_VERTICAL -> paddingTop + (b - t - tot) / 2; else -> paddingTop }
            for (v in figli.toTypedArray()) { if (v.visibility == GONE) continue
                val p = v.layoutParams as LayoutParams; val g = if (p.gravity < 0) gravity else p.gravity; val cw = v.measuredWidth
                val x = when (Gravity.orizz(g)) { Gravity.CENTER_HORIZONTAL -> paddingLeft + (sp - cw) / 2 + p.leftMargin - p.rightMargin; Gravity.RIGHT -> dr - cw - p.rightMargin; else -> paddingLeft + p.leftMargin }
                y += p.topMargin; v.layout(x, y, x + cw, y + v.measuredHeight); y += v.measuredHeight + p.bottomMargin }
        } else {
            val h = b - t; val fb = h - paddingBottom; val sp = h - paddingTop - paddingBottom
            var x = when (Gravity.orizz(gravity)) { Gravity.RIGHT -> paddingLeft + r - l - tot; Gravity.CENTER_HORIZONTAL -> paddingLeft + (r - l - tot) / 2; else -> paddingLeft }
            for (v in figli.toTypedArray()) { if (v.visibility == GONE) continue
                val p = v.layoutParams as LayoutParams; val g = if (p.gravity < 0) gravity else p.gravity; val ch = v.measuredHeight; val base = if (isBaselineAligned && p.height != -1) v.baseline else -1
                val y = when (Gravity.vert(g)) { Gravity.CENTER_VERTICAL -> paddingTop + (sp - ch) / 2 + p.topMargin - p.bottomMargin; Gravity.BOTTOM -> fb - ch - p.bottomMargin; else -> paddingTop + p.topMargin + (if (base != -1 && su != -1) su - base - p.topMargin else 0).let { maxOf(0, it) } }
                x += p.leftMargin; v.layout(x, y, x + v.measuredWidth, y + ch); x += v.measuredWidth + p.rightMargin }
        }
    }
}

class Space(c: Context, a: AttributeSet? = null) : View(c, a) { override fun draw(c: Canvas) {}
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) { fun g(s: Int, m: Int) = when (MeasureSpec.getMode(m)) { MeasureSpec.AT_MOST -> minOf(s, MeasureSpec.getSize(m)); MeasureSpec.EXACTLY -> MeasureSpec.getSize(m); else -> s }
        setMeasuredDimension(g(suggestedMinimumWidth, widthMeasureSpec), g(suggestedMinimumHeight, heightMeasureSpec)) } }

open class GridLayout(c: Context, a: AttributeSet? = null) : ViewGroup(c, a) {
    class Spec(val da: Int, val n: Int, val peso: Float)
    class LayoutParams(w: Int = -2, h: Int = -2) : MarginLayoutParams(w, h) { var columnSpec = Spec(-1, 1, 0f); var rowSpec = Spec(-1, 1, 0f); private var g = -1; fun setGravity(x: Int) { g = x }; val grav get() = g
        constructor(r: Spec, c: Spec) : this() { rowSpec = r; columnSpec = c }
        constructor(p: ViewGroup.LayoutParams) : this(p.width, p.height) { if (p is MarginLayoutParams) setMargins(p.leftMargin, p.topMargin, p.rightMargin, p.bottomMargin) } }
    companion object { const val UNDEFINED = Int.MIN_VALUE; val FILL = 0; fun spec(a: Int) = Spec(a, 1, 0f); fun spec(a: Int, w: Float) = Spec(a, 1, w); fun spec(a: Int, n: Int) = Spec(a, n, 0f); fun spec(a: Int, n: Int, w: Float) = Spec(a, n, w) }
    var columnCount = a?.get("android:columnCount")?.toInt() ?: 1
    var rowCount = 0; var useDefaultMargins = false
    override fun generateDefaultLayoutParams(): ViewGroup.LayoutParams = LayoutParams()
    override fun adatta(p: ViewGroup.LayoutParams) = if (p is LayoutParams) p else LayoutParams(p)
    override fun daXml(a: AttributeSet, r: android.content.res.Resources) = LayoutParams().also { leggi(it, a, r); val w = a["android:layout_columnWeight"]?.toFloat() ?: 0f; val n = a["android:layout_columnSpan"]?.toInt() ?: 1; it.columnSpec = Spec(-1, n, w) }
    // in ogni riga le celle si allineano sulla linea del testo, come GridLayout di Android
    private val su = ArrayList<Int>()
    private var cw = IntArray(0); private val posti = ArrayList<IntArray>(); private val alte = ArrayList<Int>()
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val nc = maxOf(1, columnCount); posti.clear(); alte.clear(); var r = 0; var c = 0
        val vv = figli.filter { it.visibility != GONE }
        for (v in vv) { val p = v.layoutParams as LayoutParams; val n = minOf(nc, p.columnSpec.n); if (c + n > nc) { c = 0; r++ }; posti.add(intArrayOf(r, c, n)); c += n; if (c >= nc) { c = 0; r++ } }
        val minimi = IntArray(nc); val pesi = FloatArray(nc); val un = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        for ((i, v) in vv.withIndex()) { val p = v.layoutParams as LayoutParams; val q = posti[i]; v.measure(if (p.width >= 0) MeasureSpec.makeMeasureSpec(p.width, MeasureSpec.EXACTLY) else un, if (p.height >= 0) MeasureSpec.makeMeasureSpec(p.height, MeasureSpec.EXACTLY) else un)
            if (q[2] == 1) { minimi[q[1]] = maxOf(minimi[q[1]], (if (p.width == 0 && p.columnSpec.peso > 0) 0 else v.measuredWidth) + p.leftMargin + p.rightMargin); pesi[q[1]] = maxOf(pesi[q[1]], p.columnSpec.peso) } }
        val disp = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight; cw = minimi
        if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED && pesi.any { it > 0 }) { var re = disp - minimi.sum(); var ps = pesi.sum(); for (k in 0 until nc) if (pesi[k] > 0) { val q = (re * pesi[k] / ps).toInt(); cw[k] += q; re -= q; ps -= pesi[k] } }
        val nr = (posti.maxOfOrNull { it[0] } ?: -1) + 1; repeat(nr) { alte.add(0) }
        for ((i, v) in vv.withIndex()) { val p = v.layoutParams as LayoutParams; val q = posti[i]; var w = 0; for (k in q[1] until q[1] + q[2]) w += cw[k]; w -= p.leftMargin + p.rightMargin
            val empi = p.width == -1 || p.width == 0 || p.columnSpec.peso > 0 && p.width <= 0
            v.measure(MeasureSpec.makeMeasureSpec(maxOf(0, if (p.width > 0) p.width else w), if (empi || p.width > 0) MeasureSpec.EXACTLY else MeasureSpec.AT_MOST), if (p.height >= 0) MeasureSpec.makeMeasureSpec(p.height, MeasureSpec.EXACTLY) else un)
            }
        su.clear(); for (r0 in 0 until nr) { var a = -1; var g = -1; var h = 0; for ((i, v) in vv.withIndex()) { if (posti[i][0] != r0) continue; val p = v.layoutParams as LayoutParams; val b = if (p.height == -1) -1 else v.baseline; if (b >= 0) { a = maxOf(a, b + p.topMargin); g = maxOf(g, v.measuredHeight - b + p.bottomMargin) } else h = maxOf(h, v.measuredHeight + p.topMargin + p.bottomMargin) }; su.add(a); alte[r0] = maxOf(h, if (a >= 0) a + g else 0) }
        for ((i, v) in vv.withIndex()) { val p = v.layoutParams as LayoutParams; if (p.height == -1) v.measure(MeasureSpec.makeMeasureSpec(v.measuredWidth, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(alte[posti[i][0]] - p.topMargin - p.bottomMargin, MeasureSpec.EXACTLY)) }
        setMeasuredDimension(resolveSize(cw.sum() + paddingLeft + paddingRight, widthMeasureSpec), resolveSize(alte.sum() + paddingTop + paddingBottom, heightMeasureSpec))
    }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) { val vv = figli.filter { it.visibility != GONE }
        for ((i, v) in vv.withIndex()) { val q = posti.getOrNull(i) ?: continue; val p = v.layoutParams as LayoutParams; val x = paddingLeft + cw.take(q[1]).sum() + p.leftMargin; val b0 = if (p.height == -1) -1 else v.baseline; val y = paddingTop + alte.take(q[0]).sum() + (if (b0 >= 0 && su[q[0]] >= 0) su[q[0]] - b0 else p.topMargin); v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight) } }
}

// ------------------------------------------------------------------------------------------------ scorrimento
abstract class Scorri(c: Context, a: AttributeSet?, private val vert: Boolean) : FrameLayout(c, a) {
    var isFillViewport = a?.get("android:fillViewport") == "true"
    var isSmoothScrollingEnabled = true
    private var giuX = 0f; private var giuY = 0f; private var ultimo = 0f; private var trascina = false
    private val tempi = ArrayList<LongArray>(); private var volo: android.animation.ValueAnimator? = null
    private val dito get() = 8 * sistema.density
    private fun misuraFiglio(v: View, w: Int, h: Int) { val p = v.layoutParams as LayoutParams
        if (vert) v.measure(spec(w, paddingLeft + paddingRight + p.leftMargin + p.rightMargin, p.width), if (p.height >= 0) MeasureSpec.makeMeasureSpec(p.height, MeasureSpec.EXACTLY) else MeasureSpec.makeMeasureSpec(maxOf(0, MeasureSpec.getSize(h)), MeasureSpec.UNSPECIFIED))
        else v.measure(if (p.width >= 0) MeasureSpec.makeMeasureSpec(p.width, MeasureSpec.EXACTLY) else MeasureSpec.makeMeasureSpec(maxOf(0, MeasureSpec.getSize(w)), MeasureSpec.UNSPECIFIED), spec(h, paddingTop + paddingBottom + p.topMargin + p.bottomMargin, p.height)) }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        var mw = 0; var mh = 0
        for (v in figli.toTypedArray()) { if (v.visibility == GONE) continue; misuraFiglio(v, widthMeasureSpec, heightMeasureSpec); val p = v.layoutParams as LayoutParams; mw = maxOf(mw, v.measuredWidth + p.leftMargin + p.rightMargin); mh = maxOf(mh, v.measuredHeight + p.topMargin + p.bottomMargin) }
        setMeasuredDimension(resolveSize(maxOf(mw + paddingLeft + paddingRight, suggestedMinimumWidth), widthMeasureSpec), resolveSize(maxOf(mh + paddingTop + paddingBottom, suggestedMinimumHeight), heightMeasureSpec))
        val v = figli.firstOrNull() ?: return; val p = v.layoutParams as LayoutParams
        if (isFillViewport && MeasureSpec.getMode(if (vert) heightMeasureSpec else widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            if (vert) { val d = measuredHeight - paddingTop - paddingBottom - p.topMargin - p.bottomMargin; if (v.measuredHeight < d) v.measure(spec(widthMeasureSpec, paddingLeft + paddingRight + p.leftMargin + p.rightMargin, p.width), MeasureSpec.makeMeasureSpec(d, MeasureSpec.EXACTLY)) }
            else { val d = measuredWidth - paddingLeft - paddingRight - p.leftMargin - p.rightMargin; if (v.measuredWidth < d) v.measure(MeasureSpec.makeMeasureSpec(d, MeasureSpec.EXACTLY), spec(heightMeasureSpec, paddingTop + paddingBottom + p.topMargin + p.bottomMargin, p.height)) } }
        else if (!vert && MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.EXACTLY && p.height == -1) v.measure(MeasureSpec.makeMeasureSpec(v.measuredWidth, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(measuredHeight - paddingTop - paddingBottom - p.topMargin - p.bottomMargin, MeasureSpec.EXACTLY))
    }
    private fun massimo(): Int { val v = figli.firstOrNull() ?: return 0; val p = v.layoutParams as LayoutParams; return if (vert) maxOf(0, v.height + p.topMargin + p.bottomMargin + paddingTop + paddingBottom - height) else maxOf(0, v.width + p.leftMargin + p.rightMargin + paddingLeft + paddingRight - width) }
    private var ora: Int get() = if (vert) scrollY else scrollX; set(v) { if (vert) scrollY = v else scrollX = v }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (!vert) { val v = figli.firstOrNull(); if (v != null && v.measuredWidth + paddingLeft + paddingRight > r - l) { val p = v.layoutParams as LayoutParams; v.layout(paddingLeft + p.leftMargin, v.top, paddingLeft + p.leftMargin + v.measuredWidth, v.bottom) } }
        else { val v = figli.firstOrNull(); if (v != null && v.measuredHeight + paddingTop + paddingBottom > b - t) { val p = v.layoutParams as LayoutParams; v.layout(v.left, paddingTop + p.topMargin, v.right, paddingTop + p.topMargin + v.measuredHeight) } }
        ora = ora.coerceIn(0, massimo())
    }
    override fun scrollTo(x: Int, y: Int) { if (vert) scrollY = y.coerceIn(0, massimo()) else scrollX = x.coerceIn(0, massimo()) }
    fun smoothScrollTo(x: Int, y: Int) { val a = ora; val z = (if (vert) y else x).coerceIn(0, massimo()); volo?.cancel(); if (a == z) return; volo = android.animation.ValueAnimator.ofInt(a, z).apply { duration = 250; interpolator = android.view.animation.DecelerateInterpolator(1.6f); addUpdateListener { ora = it.animatedValue as Int }; start() } }
    fun smoothScrollBy(x: Int, y: Int) = smoothScrollTo(scrollX + x, scrollY + y)
    fun fullScroll(d: Int): Boolean { val fine = d == FOCUS_DOWN || d == FOCUS_RIGHT; if (vert) smoothScrollTo(0, if (fine) massimo() else 0) else smoothScrollTo(if (fine) massimo() else 0, 0); return true }
    fun computeVerticalScrollRange() = figli.firstOrNull()?.height ?: 0
    override fun canScrollVertically(d: Int) = vert && (if (d > 0) ora < massimo() else ora > 0)
    override fun canScrollHorizontally(d: Int) = !vert && (if (d > 0) ora < massimo() else ora > 0)
    override fun onInterceptTouchEvent(e: MotionEvent): Boolean { when (e.actionMasked) {
        MotionEvent.ACTION_DOWN -> { giuX = e.rawX; giuY = e.rawY; ultimo = if (vert) e.rawY else e.rawX; tempi.clear(); nota(e); trascina = volo?.isRunning == true; volo?.cancel(); if (trascina) return true }
        MotionEvent.ACTION_MOVE -> { nota(e); val dx = e.rawX - giuX; val dy = e.rawY - giuY; val mio = if (vert) dy else dx; if (kotlin.math.abs(mio) > dito && (kotlin.math.abs(mio) > kotlin.math.abs(if (vert) dx else dy)) && massimo() > 0) { trascina = true; ultimo = if (vert) e.rawY else e.rawX; parent?.requestDisallowInterceptTouchEvent(true); return true } } }
        return false }
    private fun nota(e: MotionEvent) { tempi.add(longArrayOf(e.eventTime, ((if (vert) e.rawY else e.rawX) * 100).toLong())); while (tempi.size > 2 && e.eventTime - tempi[0][0] > 100) tempi.removeAt(0) }
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (massimo() == 0 && !trascina) return super.onTouchEvent(e) || e.actionMasked != MotionEvent.ACTION_DOWN
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { ultimo = if (vert) e.rawY else e.rawX; return true }
            MotionEvent.ACTION_MOVE -> { nota(e); val q = if (vert) e.rawY else e.rawX; if (!trascina && kotlin.math.abs(q - (if (vert) giuY else giuX)) > dito && kotlin.math.abs(q - (if (vert) giuY else giuX)) > kotlin.math.abs(if (vert) e.rawX - giuX else e.rawY - giuY)) { trascina = true; ultimo = q; parent?.requestDisallowInterceptTouchEvent(true) }
                if (trascina) { val d = (ultimo - q).toInt(); if (d != 0) { ora = (ora + d).coerceIn(0, massimo()); ultimo -= d } } }
            MotionEvent.ACTION_UP -> { nota(e); if (trascina && tempi.size >= 2) { val a = tempi.first(); val z = tempi.last(); val dt = z[0] - a[0]; if (dt > 0) vola(-(z[1] - a[1]) / 100f / dt * 1000) }; trascina = false }
            MotionEvent.ACTION_CANCEL -> trascina = false
        }
        return true
    }
    // stessa frenata di Android (OverScroller)
    private fun vola(v: Float) {
        if (kotlin.math.abs(v) < 50 * sistema.density) return
        val fis = 9.80665f * 39.37f * sistema.density * 160f * 0.84f; val rate = kotlin.math.ln(0.78) / kotlin.math.ln(0.9); val l = kotlin.math.ln(0.35 * kotlin.math.abs(v) / (0.015f * fis))
        val dur = (1000.0 * kotlin.math.exp(l / (rate - 1))).toLong(); val dist = 0.015f * fis * kotlin.math.exp(rate / (rate - 1) * l)
        val a = ora.toFloat(); val z = a + (dist * (if (v > 0) 1 else -1)).toFloat(); val m = massimo()
        volo = android.animation.ValueAnimator.ofFloat(0f, 1f).apply { duration = dur; interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { val t = it.animatedValue as Float; val q = 1 - kotlin.math.exp(-4.6 * t) ; val k = (a + (z - a) * (q / 0.98995).coerceAtMost(1.0)).toInt(); ora = k.coerceIn(0, m); if (k < 0 || k > m) it.cancel() }; start() }
    }
    override fun onDetachedFromWindow() { volo?.cancel() }
}
open class ScrollView(c: Context, a: AttributeSet? = null) : Scorri(c, a, true)
open class HorizontalScrollView(c: Context, a: AttributeSet? = null) : Scorri(c, a, false)

// ------------------------------------------------------------------------------------------------ immagini
open class ImageView(c: Context, a: AttributeSet? = null, d: Int = 0) : View(c, a, d) {
    enum class ScaleType { MATRIX, FIT_XY, FIT_START, FIT_CENTER, FIT_END, CENTER, CENTER_CROP, CENTER_INSIDE }
    private var dr: Drawable? = null
    var scaleType: ScaleType? = ScaleType.FIT_CENTER
        set(v) { field = v; invalidate() }
    var adjustViewBounds = false; var maxWidth = Int.MAX_VALUE; var maxHeight = Int.MAX_VALUE
    var imageMatrix: Matrix? = null
        set(v) { field = v; invalidate() }
    var imageTintList: ColorStateList? = null
        set(v) { field = v; dr?.setTintList(v); invalidate() }
    var imageAlpha = 255
        set(v) { field = v; dr?.alpha = v; invalidate() }
    val drawable: Drawable? get() = dr
    init { if (a != null) { a["android:src"]?.let { dr = resources.sfondo(it); dr?.callback = this }; a["app:srcCompat"]?.let { dr = resources.sfondo(it); dr?.callback = this }
        (a["app:tint"] ?: a["android:tint"])?.let { imageTintList = resources.coloreStati(it) }
        a["android:scaleType"]?.let { scaleType = when (it) { "centerCrop" -> ScaleType.CENTER_CROP; "centerInside" -> ScaleType.CENTER_INSIDE; "center" -> ScaleType.CENTER; "fitXY" -> ScaleType.FIT_XY; "fitStart" -> ScaleType.FIT_START; "fitEnd" -> ScaleType.FIT_END; "matrix" -> ScaleType.MATRIX; else -> ScaleType.FIT_CENTER } }
        a["android:adjustViewBounds"]?.let { adjustViewBounds = it == "true" } } }
    fun setImageDrawable(d: Drawable?) { if (dr === d) return; val ow = dr?.intrinsicWidth; val oh = dr?.intrinsicHeight; dr?.callback = null; dr = d; d?.callback = this; imageTintList?.let { d?.setTintList(it) }; d?.setState(stato()); if (imageAlpha != 255) d?.alpha = imageAlpha; if (ow != d?.intrinsicWidth || oh != d?.intrinsicHeight) requestLayout(); invalidate() }
    fun setImageResource(r: Int) = setImageDrawable(if (r == 0) null else resources.getDrawable(r))
    fun setImageBitmap(b: Bitmap?) = setImageDrawable(if (b == null) null else BitmapDrawable(resources, b))
    fun setColorFilter(c: Int) { imageTintList = ColorStateList.valueOf(c) }
    fun setColorFilter(c: Int, m: PorterDuff.Mode) = setColorFilter(c)
    fun setColorFilter(f: ColorFilter?) { imageTintList = (f as? PorterDuffColorFilter)?.let { ColorStateList.valueOf(it.color) } }
    fun clearColorFilter() { imageTintList = null }
    internal var segnato = false
        set(v) { field = v; refreshDrawableState() }
    override fun statiExtra(l: MutableList<Int>) { if (segnato) l.add(android.R.attr.state_checked) }
    override fun drawableStateChanged() { dr?.setState(stato()) }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val iw = maxOf(0, dr?.intrinsicWidth ?: 0); val ih = maxOf(0, dr?.intrinsicHeight ?: 0); val pw = paddingLeft + paddingRight; val ph = paddingTop + paddingBottom
        var w = maxOf(iw + pw, suggestedMinimumWidth); var h = maxOf(ih + ph, suggestedMinimumHeight); if (w > maxWidth) w = maxWidth; if (h > maxHeight) h = maxHeight
        w = resolveSize(w, widthMeasureSpec); h = resolveSize(h, heightMeasureSpec)
        if (adjustViewBounds && iw > 0 && ih > 0) { val rw = MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.EXACTLY; val rh = MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.EXACTLY; val q = iw.toFloat() / ih
            if (rh) h = minOf(((w - pw) / q).toInt() + ph, if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.AT_MOST) MeasureSpec.getSize(heightMeasureSpec) else Int.MAX_VALUE, maxHeight) else if (rw) w = ((h - ph) * q).toInt() + pw }
        setMeasuredDimension(w, h)
    }
    override fun onDraw(canvas: Canvas) {
        val d = dr ?: return; val vw = width - paddingLeft - paddingRight; val vh = height - paddingTop - paddingBottom; val iw = d.intrinsicWidth; val ih = d.intrinsicHeight
        canvas.save(); canvas.clipRect(0, 0, width, height); canvas.translate(paddingLeft.toFloat(), paddingTop.toFloat())
        if (iw <= 0 || ih <= 0 || scaleType == ScaleType.FIT_XY) { d.setBounds(0, 0, vw, vh); d.draw(canvas); canvas.restore(); return }
        var s = 1f; var x = 0f; var y = 0f
        when (scaleType) {
            ScaleType.CENTER -> { x = kotlin.math.round((vw - iw) * 0.5f); y = kotlin.math.round((vh - ih) * 0.5f) }
            ScaleType.CENTER_CROP -> { s = maxOf(vw.toFloat() / iw, vh.toFloat() / ih); x = kotlin.math.round((vw - iw * s) * 0.5f); y = kotlin.math.round((vh - ih * s) * 0.5f) }
            ScaleType.CENTER_INSIDE -> { s = minOf(1f, minOf(vw.toFloat() / iw, vh.toFloat() / ih)); x = kotlin.math.round((vw - iw * s) * 0.5f); y = kotlin.math.round((vh - ih * s) * 0.5f) }
            ScaleType.MATRIX -> imageMatrix?.let { canvas.concat(it) }
            else -> { s = minOf(vw.toFloat() / iw, vh.toFloat() / ih); val k = when (scaleType) { ScaleType.FIT_START -> 0f; ScaleType.FIT_END -> 1f; else -> 0.5f }; x = (vw - iw * s) * k; y = (vh - ih * s) * k }
        }
        canvas.translate(x, y)
        // i disegni vettoriali si rifanno alla misura giusta, non si stirano
        if (s != 1f) canvas.scale(s, s)
        d.setBounds(0, 0, iw, ih); d.draw(canvas); canvas.restore()
    }
    override val baseline: Int get() = -1
}
open class ImageButton(c: Context, a: AttributeSet? = null) : ImageView(c, a) { init { isClickable = true; isFocusable = true; scaleType = if (a?.get("android:scaleType") == null) ScaleType.CENTER else scaleType } }

// ------------------------------------------------------------------------------------------------ testo
open class TextView(c: Context, a: AttributeSet? = null, d: Int = 0) : View(c, a, d) {
    enum class BufferType { NORMAL, SPANNABLE, EDITABLE }
    fun interface OnEditorActionListener { fun onEditorAction(v: TextView, a: Int, e: KeyEvent?): Boolean }
    companion object { const val AUTO_SIZE_TEXT_TYPE_NONE = 0; const val AUTO_SIZE_TEXT_TYPE_UNIFORM = 1 }
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private var testo: CharSequence = ""
    private var colori: ColorStateList = ColorStateList.valueOf(0xFFCAC4D0.toInt())
    private var coloriHint: ColorStateList? = null
    protected var lay: Layout? = null
    private var autoMin = 0f; private var autoMax = 0f; private var autoPasso = 0f
    var gravity = Gravity.TOP or Gravity.LEFT
        set(v) { var g = v; if (g and 7 == 0) g = g or Gravity.LEFT; if (g and 0x70 == 0) g = g or Gravity.TOP; if (field != g) { field = g; lay = null; requestLayout(); invalidate() } }
    var maxLines = Int.MAX_VALUE
        set(v) { if (field != v) { field = v; rifai() } }
    open var minLines = 0
        set(v) { field = v; rifai() }
    fun setLines(n: Int) { minLines = n; maxLines = n }
    fun setSingleLine() { isSingleLine = true }
    var isSingleLine = false
        set(v) { field = v; maxLines = if (v) 1 else Int.MAX_VALUE; setHorizontallyScrolling(v) }
    private var largo = false
    fun setHorizontallyScrolling(b: Boolean) { if (largo != b) { largo = b; rifai() } }
    var maxWidth = Int.MAX_VALUE
        set(v) { field = v; rifai() }
    var minWidth: Int get() = minimumWidth; set(v) { minimumWidth = v }
    var minHeight: Int get() = minimumHeight; set(v) { minimumHeight = v }
    var maxHeight = Int.MAX_VALUE
        set(v) { field = v; rifai() }
    fun setMaxEms(n: Int) { maxWidth = (n * textSize).toInt() }
    fun setMinEms(n: Int) { minimumWidth = (n * textSize).toInt() }
    fun setEms(n: Int) { setMinEms(n); setMaxEms(n) }
    var ellipsize: TextUtils.TruncateAt? = null
        set(v) { field = v; rifai() }
    var includeFontPadding = true
        set(v) { field = v; rifai() }
    var lineSpacingMultiplier = 1f; private set
    var lineSpacingExtra = 0f; private set
    fun setLineSpacing(add: Float, mult: Float) { lineSpacingExtra = add; lineSpacingMultiplier = mult; rifai() }
    var lineHeight: Int
        get() { val m = paint.fontMetricsInt; return kotlin.math.round((m.descent - m.ascent) * lineSpacingMultiplier + lineSpacingExtra).toInt() }
        set(v) { val m = paint.fontMetricsInt; setLineSpacing((v - (m.descent - m.ascent)).toFloat(), 1f) }
    var letterSpacing: Float get() = paint.letterSpacing; set(v) { if (paint.letterSpacing != v) { paint.letterSpacing = v; rifai() } }
    var textScaleX: Float get() = paint.textScaleX; set(v) { paint.textScaleX = v; rifai() }
    var paintFlags: Int get() = paint.flags; set(v) { paint.flags = v; rifai() }
    var fontFeatureSettings: String? = null
        set(v) { field = v; paint.fontFeatureSettings = v; rifai() }
    var breakStrategy = 0
        set(v) { field = v; rifai() }
    var hyphenationFrequency = 0
    var justificationMode = 0
    var isAllCaps = false
        set(v) { field = v; rifai() }
    var linksClickable = true
    var autoLinkMask = 0
    var movementMethod: Any? = null
        set(v) { field = v; if (v != null) isClickable = true }
    var highlightColor = 0x6633B5E5
    var inputType = 0
        set(v) { field = v; tipoCambiato() }
    protected open fun tipoCambiato() {}
    var imeOptions = 0
    var isCursorVisible = true
    fun setTextIsSelectable(b: Boolean) {}
    val isTextSelectable get() = false
    var filters: Array<InputFilter> = emptyArray()
    var compoundDrawablePadding = 0
        set(v) { field = v; rifai() }
    protected val lati = arrayOfNulls<Drawable>(4)
    val compoundDrawables: Array<Drawable?> get() = lati
    var compoundDrawableTintList: ColorStateList? = null
        set(v) { field = v; for (x in lati) x?.setTintList(v); invalidate() }
    fun setCompoundDrawablesWithIntrinsicBounds(l: Drawable?, t: Drawable?, r: Drawable?, b: Drawable?) { for (x in listOf(l, t, r, b)) x?.setBounds(0, 0, x.intrinsicWidth, x.intrinsicHeight); setCompoundDrawables(l, t, r, b) }
    fun setCompoundDrawablesRelativeWithIntrinsicBounds(l: Drawable?, t: Drawable?, r: Drawable?, b: Drawable?) = setCompoundDrawablesWithIntrinsicBounds(l, t, r, b)
    fun setCompoundDrawablesWithIntrinsicBounds(l: Int, t: Int, r: Int, b: Int) { fun g(i: Int) = if (i == 0) null else resources.getDrawable(i)
        setCompoundDrawablesWithIntrinsicBounds(g(l), g(t), g(r), g(b)) }
    fun setCompoundDrawablesRelativeWithIntrinsicBounds(l: Int, t: Int, r: Int, b: Int) = setCompoundDrawablesWithIntrinsicBounds(l, t, r, b)
    fun setCompoundDrawablesRelative(l: Drawable?, t: Drawable?, r: Drawable?, b: Drawable?) = setCompoundDrawables(l, t, r, b)
    fun setCompoundDrawables(l: Drawable?, t: Drawable?, r: Drawable?, b: Drawable?) { lati[0] = l; lati[1] = t; lati[2] = r; lati[3] = b; for (x in lati) { x?.callback = this; compoundDrawableTintList?.let { x?.setTintList(it) } }; rifai() }
    val compoundPaddingLeft get() = paddingLeft + (lati[0]?.let { it.bounds.width() + compoundDrawablePadding } ?: 0)
    val compoundPaddingTop get() = paddingTop + (lati[1]?.let { it.bounds.height() + compoundDrawablePadding } ?: 0)
    protected open val spazioDestro: Int get() = 0
    val compoundPaddingRight get() = paddingRight + spazioDestro + (lati[2]?.let { it.bounds.width() + compoundDrawablePadding } ?: 0)
    val compoundPaddingBottom get() = paddingBottom + (lati[3]?.let { it.bounds.height() + compoundDrawablePadding } ?: 0)
    val totalPaddingLeft get() = compoundPaddingLeft
    val totalPaddingTop get() = compoundPaddingTop + spostaY()
    protected fun rifai() { lay = null; requestLayout(); invalidate() }
    private val ascolti = ArrayList<TextWatcher>()
    fun addTextChangedListener(w: TextWatcher) { ascolti.add(w) }
    fun removeTextChangedListener(w: TextWatcher) { ascolti.remove(w) }
    protected var azione: OnEditorActionListener? = null
    fun setOnEditorActionListener(l: OnEditorActionListener?) { azione = l }
    fun onEditorAction(a: Int) { azione?.onEditorAction(this, a, null) }

    @set:JvmName("mettiTesto") var text: CharSequence
        get() = testo
        set(v) = setText(v, BufferType.NORMAL)
    val editableText: Editable get() = (testo as? Editable) ?: SpannableStringBuilder(testo)
    fun setText(v: CharSequence?) = setText(v, BufferType.NORMAL)
    fun setText(r: Int) { text = resources.getString(r) }
    open fun setText(v: CharSequence?, t: BufferType) {
        var n: CharSequence = v ?: ""; val mx = filters.filterIsInstance<InputFilter.LengthFilter>().firstOrNull(); if (mx != null && n.length > mx.max) n = n.subSequence(0, mx.max)
        val o = testo; if (o == n && o !is Spanned && n !is Spanned && ascolti.isEmpty()) return
        cambiaTesto(if (this is EditText) SpannableStringBuilder(n.toString()) else if (n is Spanned) SpannableStringBuilder(n) else n.toString(), o)
    }
    protected fun cambiaTesto(n: CharSequence, o: CharSequence) { for (w in ascolti.toList()) w.beforeTextChanged(o, 0, o.length, n.length)
        testo = n; lay = null
        // se la misura non cambia non serve rifare tutta la schermata
        val p = layoutParams; if (p == null || p.width == -2 || p.height == -2 || !isLaidOut) requestLayout(); invalidate()
        for (w in ascolti.toList()) w.onTextChanged(n, 0, o.length, n.length)
        if (ascolti.isNotEmpty()) { val e = (n as? Editable) ?: SpannableStringBuilder(n); for (w in ascolti.toList()) w.afterTextChanged(e) } }
    fun append(s: CharSequence?) { if (s == null) return; text = SpannableStringBuilder(testo).append(s) }
    fun length() = testo.length
    open var hint: CharSequence? = null
        set(v) { field = v; rifai() }
    fun setHint(r: Int) { hint = resources.getString(r) }
    fun setHintTextColor(c: Int) { coloriHint = ColorStateList.valueOf(c); invalidate() }
    fun setHintTextColor(c: ColorStateList?) { coloriHint = c; invalidate() }
    val hintTextColors get() = coloriHint
    fun setTextColor(c: Int) { colori = ColorStateList.valueOf(c); coloreOra(); invalidate() }
    fun setTextColor(c: ColorStateList?) { if (c != null) { colori = c; coloreOra(); invalidate() } }
    val textColors get() = colori
    val currentTextColor get() = colori.getColorForState(stato(), colori.defaultColor)
    fun setLinkTextColor(c: Int) { paint.linkColor = c; rifai() }
    private fun coloreOra() { val c = currentTextColor; if (paint.color != c) { paint.color = c; if (testo is Spanned) lay = null; invalidate() } }
    override fun drawableStateChanged() { coloreOra(); val s = stato(); for (x in lati) x?.setState(s) }
    var textSize: Float
        get() = paint.textSize
        set(v) = setTextSize(TypedValue.COMPLEX_UNIT_SP, v)
    fun setTextSize(u: Int, v: Float) { val p = TypedValue.applyDimension(u, v, resources.displayMetrics); if (autoMax > 0f) return; if (paint.textSize != p) { paint.textSize = p; rifai() } }
    open var typeface: Typeface?
        get() = paint.typeface
        set(v) { if (paint.typeface !== v) { paint.typeface = v; rifai() } }
    fun setTypeface(t: Typeface?, s: Int) { typeface = Typeface.create(t, s) }
    fun setShadowLayer(r: Float, x: Float, y: Float, c: Int) { paint.setShadowLayer(r, x, y, c); invalidate() }
    fun setTextAppearance(r: Int) { stileTesto(resources.stile(resources.nomeStile(r))) }
    fun setTextAppearance(c: Context, r: Int) = setTextAppearance(r)
    fun setAutoSizeTextTypeWithDefaults(t: Int) { if (t == 0) { autoMax = 0f } else auto(12 * sistema.density, 112 * sistema.density, sistema.density) }
    fun setAutoSizeTextTypeUniformWithConfiguration(a: Int, b: Int, s: Int, u: Int) { val m = resources.displayMetrics; auto(TypedValue.applyDimension(u, a.toFloat(), m), TypedValue.applyDimension(u, b.toFloat(), m), TypedValue.applyDimension(u, s.toFloat(), m)) }
    private fun auto(a: Float, b: Float, s: Float) { autoMin = a; autoMax = b; autoPasso = s; rifai() }
    fun stileTesto(a: Map<String, String>) {
        a["android:textColor"]?.let { setTextColor(resources.coloreStati(it)) }; a["android:textSize"]?.let { paint.textSize = resources.misura(it) }; a["android:letterSpacing"]?.let { paint.letterSpacing = it.toFloat() }
        val st = a["android:textStyle"]; val fam = a["android:fontFamily"]
        if (fam != null || st != null) { var s = 0; if (st?.contains("bold") == true) s = s or 1; if (st?.contains("italic") == true) s = s or 2
            val base = if (fam != null) (if (fam.startsWith("@font/")) Typeface.daRisorsa(resources, fam.substring(6)) else Typeface.create(fam, 0)) else paint.typeface; paint.typeface = Typeface.create(base, s) }
        a["android:textAllCaps"]?.let { isAllCaps = it == "true" }; rifai()
    }
    init {
        paint.textSize = 14 * sistema.density; paint.typeface = Typeface.DEFAULT
        if (a != null) {
            a["android:textAppearance"]?.let { stileTesto(resources.stile(it.substringAfterLast('/'))) }
            stileTesto(a.v)
            a["android:gravity"]?.let { gravity = Gravity.leggi(it) }; a["android:maxLines"]?.let { maxLines = it.toInt() }; a["android:minLines"]?.let { minLines = it.toInt() }; a["android:lines"]?.let { setLines(it.toInt()) }; a["android:singleLine"]?.let { if (it == "true") isSingleLine = true }
            a["android:ellipsize"]?.let { ellipsize = when (it) { "end" -> TextUtils.TruncateAt.END; "start" -> TextUtils.TruncateAt.START; "middle" -> TextUtils.TruncateAt.MIDDLE; "marquee" -> TextUtils.TruncateAt.MARQUEE; else -> null } }
            a["android:includeFontPadding"]?.let { includeFontPadding = it == "true" }; a["android:maxWidth"]?.let { maxWidth = resources.pixel(it) }
            val lm = a["android:lineSpacingMultiplier"]; val le = a["android:lineSpacingExtra"]; if (lm != null || le != null) setLineSpacing(le?.let { resources.misura(it) } ?: 0f, lm?.toFloat() ?: 1f)
            a["android:maxLength"]?.let { filters = arrayOf(InputFilter.LengthFilter(it.toInt())) }
            a["android:textColorHint"]?.let { coloriHint = resources.coloreStati(it) }; a["android:hint"]?.let { hint = resources.testoXml(it) }
            a["android:inputType"]?.let { s -> inputType = s.split('|').fold(0) { q, x -> q or when (x) { "text" -> 1; "textCapSentences" -> 0x4001; "textMultiLine" -> 0x20001; "textNoSuggestions" -> 0x80001; "number" -> 2; "numberDecimal" -> 0x2002; "textUri" -> 17; "textPassword" -> 129; "phone" -> 3; "textShortMessage" -> 65; else -> 1 } } }
            a["android:imeOptions"]?.let { s -> imeOptions = s.split('|').fold(0) { q, x -> q or when (x) { "actionDone" -> 6; "actionSend" -> 4; "actionGo" -> 2; "actionNext" -> 5; "actionSearch" -> 3; "flagNoExtractUi" -> 0x10000000; "flagNoFullscreen" -> 0x2000000; else -> 0 } } }
            fun dr(k: String) = a["android:$k"]?.let { resources.sfondo(it) }
            val l = dr("drawableLeft") ?: dr("drawableStart"); val t = dr("drawableTop"); val r = dr("drawableRight") ?: dr("drawableEnd"); val b = dr("drawableBottom"); if (l != null || t != null || r != null || b != null) setCompoundDrawablesWithIntrinsicBounds(l, t, r, b)
            a["android:drawablePadding"]?.let { compoundDrawablePadding = resources.pixel(it) }
            if (a["app:autoSizeTextType"] == "uniform") auto(a["app:autoSizeMinTextSize"]?.let { resources.misura(it) } ?: (12 * sistema.density), a["app:autoSizeMaxTextSize"]?.let { resources.misura(it) } ?: (112 * sistema.density), a["app:autoSizeStepGranularity"]?.let { resources.misura(it) } ?: 1f)
            a["android:text"]?.let { text = resources.testoXml(it) }
        }
        coloreOra()
    }

    private fun mostrato(): CharSequence { val t = testo.ifEmpty { hint ?: "" }; return if (isAllCaps) t.toString().uppercase() else trasforma(t) }
    protected open fun trasforma(t: CharSequence): CharSequence = t
    private fun crea(w: Int): Layout { val al = when (Gravity.orizz(gravity)) { Gravity.CENTER_HORIZONTAL -> Layout.Alignment.ALIGN_CENTER; Gravity.RIGHT -> Layout.Alignment.ALIGN_OPPOSITE; else -> Layout.Alignment.ALIGN_NORMAL }
        val un = largo && ellipsize == null
        return Layout(mostrato(), paint, if (un) maxOf(w, 1 shl 26) else maxOf(0, w), if (un) Layout.Alignment.ALIGN_NORMAL else al, lineSpacingMultiplier, lineSpacingExtra, includeFontPadding, maxLines, ellipsize, w, breakStrategy != 0) }
    val layout: Layout? get() = lay
    val lineCount get() = lay?.lineCount ?: 0
    fun onPreDraw() = true
    private var autoW = -1; private var autoH = -1
    private fun adattaMisura(w: Int, h: Int) { if (autoMax <= 0f || w <= 0 || h <= 0) return
        val n = ((autoMax - autoMin) / autoPasso).toInt(); var lo = 0; var hi = n; var best = 0
        while (lo <= hi) { val m = (lo + hi) / 2; paint.textSize = kotlin.math.round(autoMin + m * autoPasso); val l = Layout(mostrato(), paint, w, Layout.Alignment.ALIGN_NORMAL, lineSpacingMultiplier, lineSpacingExtra, includeFontPadding, Int.MAX_VALUE, null, w, breakStrategy != 0); if ((maxLines == Int.MAX_VALUE || l.lineCount <= maxLines) && l.height <= h) { best = m; lo = m + 1 } else hi = m - 1 }
        paint.textSize = kotlin.math.round(autoMin + best * autoPasso) }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val wm = MeasureSpec.getMode(widthMeasureSpec); val ws = MeasureSpec.getSize(widthMeasureSpec); val hm = MeasureSpec.getMode(heightMeasureSpec); val hs = MeasureSpec.getSize(heightMeasureSpec)
        val pw = compoundPaddingLeft + compoundPaddingRight
        if (autoMax > 0f) paint.textSize = autoMax
        var w: Int
        if (wm == MeasureSpec.EXACTLY) w = ws
        else { w = kotlin.math.ceil(Layout.getDesiredWidth(mostrato(), paint)).toInt() + pw
            lati[1]?.let { w = maxOf(w, it.bounds.width()) }; lati[3]?.let { w = maxOf(w, it.bounds.width()) }
            w = minOf(w, maxWidth); w = maxOf(w, suggestedMinimumWidth); if (wm == MeasureSpec.AT_MOST) w = minOf(w, ws) }
        if (autoMax > 0f) adattaMisura(w - pw, if (hm == MeasureSpec.UNSPECIFIED) 1 shl 20 else hs - compoundPaddingTop - compoundPaddingBottom)
        val dentro = w - pw
        if (titoloFinestra && maxLines == 1 && Layout.getDesiredWidth(mostrato(), paint) > minOf(dentro.toFloat(), 240 * sistema.density)) { /* Android prova prima con una finestra larga 320dp */ paint.textSize = 18 * sistema.density; maxLines = 2; lay = null }
        var l = lay; if (l == null || l.paint !== paint || (l.width != maxOf(0, dentro) && !(largo && ellipsize == null))) { l = crea(dentro); lay = l } else if (autoMax > 0f) { l = crea(dentro); lay = l }
        val h = if (hm == MeasureSpec.EXACTLY) hs else { var q = altezzaVoluta(l); if (hm == MeasureSpec.AT_MOST) q = minOf(q, hs); q }
        setMeasuredDimension(w, h)
    }
    private fun altezzaVoluta(l: Layout): Int { var h = l.height; if (l.lineCount < minLines) h += lineHeight * (minLines - l.lineCount)
        h += compoundPaddingTop + compoundPaddingBottom; for (i in intArrayOf(0, 2)) lati[i]?.let { h = maxOf(h, it.bounds.height() + compoundPaddingTop + compoundPaddingBottom) }; return maxOf(minOf(h, maxHeight), suggestedMinimumHeight) }
    private fun pronto(): Layout { var l = lay; if (l == null) { if (autoMax > 0f) adattaMisura(width - compoundPaddingLeft - compoundPaddingRight, height - compoundPaddingTop - compoundPaddingBottom); l = crea(width - compoundPaddingLeft - compoundPaddingRight); lay = l }; return l }
    private fun spostaY(): Int { val l = pronto(); val box = height - compoundPaddingTop - compoundPaddingBottom; return when (Gravity.vert(gravity)) { Gravity.CENTER_VERTICAL -> if (l.height < box) (box - l.height) shr 1 else 0; Gravity.BOTTOM -> if (l.height < box) box - l.height else 0; else -> 0 } }
    override val baseline: Int get() { val l = lay ?: return -1; val box = (if (isLayoutRequested) measuredHeight else height).let { if (it == 0) measuredHeight else it } - compoundPaddingTop - compoundPaddingBottom
        val y = when (Gravity.vert(gravity)) { Gravity.CENTER_VERTICAL -> if (l.height < box) (box - l.height) shr 1 else 0; Gravity.BOTTOM -> if (l.height < box) box - l.height else 0; else -> 0 }; return if (l.lineCount == 0) -1 else compoundPaddingTop + y + l.getLineBaseline(0) }
    internal var segnato = false
        set(v) { field = v; refreshDrawableState() }
    override fun statiExtra(l: MutableList<Int>) { if (segnato) l.add(android.R.attr.state_checked) }
    // titolo di una finestra: se è troppo lungo per una riga diventa più piccolo e va su due (DialogTitle)
    internal var titoloFinestra = false
    protected open fun testoNascosto() = false
    override fun onDraw(canvas: Canvas) {
        val vs = width - compoundPaddingLeft - compoundPaddingRight; val hh = height - compoundPaddingTop - compoundPaddingBottom
        lati[0]?.let { canvas.save(); canvas.translate(paddingLeft.toFloat(), (compoundPaddingTop + (hh - it.bounds.height()) / 2).toFloat()); it.draw(canvas); canvas.restore() }
        lati[2]?.let { canvas.save(); canvas.translate((width - paddingRight - it.bounds.width()).toFloat(), (compoundPaddingTop + (hh - it.bounds.height()) / 2).toFloat()); it.draw(canvas); canvas.restore() }
        lati[1]?.let { canvas.save(); canvas.translate((compoundPaddingLeft + (vs - it.bounds.width()) / 2).toFloat(), paddingTop.toFloat()); it.draw(canvas); canvas.restore() }
        lati[3]?.let { canvas.save(); canvas.translate((compoundPaddingLeft + (vs - it.bounds.width()) / 2).toFloat(), (height - paddingBottom - it.bounds.height()).toFloat()); it.draw(canvas); canvas.restore() }
        if (testoNascosto() && testo.isNotEmpty()) return
        val l = pronto(); val y = spostaY()
        canvas.save()
        canvas.clipRect(compoundPaddingLeft - 0f, if (y == 0 && l.height > hh) compoundPaddingTop.toFloat() else -1000f, (width - compoundPaddingRight).toFloat() + 1, if (l.height > hh) (height - compoundPaddingBottom).toFloat() else 100000f)
        canvas.translate(compoundPaddingLeft.toFloat() - scorriTesto(l, vs), (compoundPaddingTop + y).toFloat())
        val vuoto = testo.isEmpty()
        if (vuoto) { val c = paint.color; paint.color = coloriHint?.let { it.getColorForState(stato(), it.defaultColor) } ?: 0x80CAC4D0.toInt(); l.draw(canvas); paint.color = c } else l.draw(canvas)
        canvas.restore()
    }
    private fun scorriTesto(l: Layout, vs: Int): Float { if (!(largo && ellipsize == null) || l.lineCount == 0) return 0f; val w = l.getLineWidth(0); return if (w <= vs) when (Gravity.orizz(gravity)) { Gravity.CENTER_HORIZONTAL -> -(vs - w) / 2; Gravity.RIGHT -> -(vs - w); else -> 0f } else 0f }
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (movementMethod != null && e.actionMasked == MotionEvent.ACTION_UP && isEnabled) { val l = lay; if (l != null) { val s = l.linkIn(e.x - compoundPaddingLeft, e.y - compoundPaddingTop - spostaY()); if (s is android.text.style.ClickableSpan) { isPressed = false; s.onClick(this); return true } } }
        return super.onTouchEvent(e)
    }
}

// Casella di testo: ferma la disegniamo noi (uguale ad Android); mentre si scrive sopra c'è quella vera dell'iPhone, con la sua tastiera
open class EditText(c: Context, a: AttributeSet? = null) : TextView(c, a) {
    private var n: pb.ponte.Nativa? = null
    private var sel = 0
    init { isFocusable = true; isFocusableInTouchMode = true; isClickable = true
        if (a?.get("android:background") == null) background = com.google.android.material.Stili.rigaTesto(this)
        if (a?.get("android:textSize") == null) setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f); if (a?.get("android:textColor") == null) setTextColor(com.google.android.material.Stili.coloreTema("colorOnSurface")); gravity = gravity.let { if (a?.get("android:gravity") == null) Gravity.CENTER_VERTICAL or Gravity.LEFT else it } }
    override fun setText(v: CharSequence?, t: BufferType) { super.setText(v, t); sel = minOf(sel, length()); n?.comando("testo", v?.toString() ?: "") }
    val selectionStart get() = (n?.comando("da") as? Int) ?: sel
    val selectionEnd get() = (n?.comando("a") as? Int) ?: sel
    fun setSelection(i: Int) { sel = i; n?.comando("selezione", i, i) }
    fun setSelection(a: Int, b: Int) { sel = b; n?.comando("selezione", a, b) }
    fun selectAll() { setSelection(0, length()) }
    var textCursorDrawable: Drawable? = null
    var isPassword = false
    val multiriga get() = inputType and 0x20000 != 0 && inputType and 15 == 1 || (inputType == 0 && maxLines > 1)
    override fun tipoCambiato() { if (inputType != 0 && !(inputType and 0x20000 != 0)) { maxLines = 1; setHorizontallyScrolling(true) } else if (inputType and 0x20000 != 0) { setHorizontallyScrolling(false); if (maxLines == 1) maxLines = Int.MAX_VALUE }; isPassword = inputType and 0xfff == 129 || inputType and 0xfff == 18 }
    override fun trasforma(t: CharSequence) = if (isPassword && length() > 0) "•".repeat(t.length) else t
    override fun testoNascosto() = n != null
    private val segui = ViewTreeObserver.OnPreDrawListener { posto(); true }
    private val o = IntArray(2)
    private fun posto() { val q = n ?: return; getLocationOnScreen(o); var f = alpha; q.posizione(o[0] + compoundPaddingLeft, o[1] + compoundPaddingTop, width - compoundPaddingLeft - compoundPaddingRight, height - compoundPaddingTop - compoundPaddingBottom, f, isShown) }
    private var oss: ViewTreeObserver? = null
    override fun fuocoCambiato(f: Boolean) {
        if (f) { val w = finestra?.nativa; if (w != null && n == null) { n = w.nativa("testo", this); oss = finestra!!.osserva; oss!!.addOnPreDrawListener(segui); posto(); n!!.comando("testo", text.toString()); n!!.comando("selezione", sel, sel); n!!.comando("fuoco") } }
        else { oss?.removeOnPreDrawListener(segui); sel = selectionEnd; n?.via(); n = null }
        super.fuocoCambiato(f); invalidate()
    }
    override fun requestFocus(): Boolean { finestra?.daiFuoco(this); return true }
    fun mostraTastiera() { requestFocus(); n?.comando("fuoco") }
    // chiamate dalla casella vera
    fun scritto(t: String) { val v = text; if (t == v.toString()) return; cambiaTesto(SpannableStringBuilder(t), v) }
    fun massimo() = filters.filterIsInstance<InputFilter.LengthFilter>().firstOrNull()?.max ?: Int.MAX_VALUE
    fun invio(): Boolean { val k = azione; val a = (imeOptions and 255).let { if (it == 0) 6 else it }; if (k != null && k.onEditorAction(this, a, null)) return true; if (!multiriga) { clearFocus(); sistema.tastieraVia(); return true }; return false }
    override fun onTouchEvent(e: MotionEvent): Boolean { if (e.actionMasked == MotionEvent.ACTION_UP && isEnabled && e.x >= 0 && e.y >= 0 && e.x < width && e.y < height && isFocusable) { if (!isFocused) { sel = length(); requestFocus() } else n?.comando("fuoco") }; super.onTouchEvent(e); return true }
}
typealias AutoCompleteTextView = EditText

// ------------------------------------------------------------------------------------------------ bottoni e spunte
interface Checkable { var isChecked: Boolean; fun toggle() }
open class Button(c: Context, a: AttributeSet? = null, d: Int = 0) : TextView(c, a, d) { init { isClickable = true; isFocusable = true; if (a?.get("android:gravity") == null) gravity = Gravity.CENTER } }
abstract class CompoundButton(c: Context, a: AttributeSet? = null, d: Int = 0) : Button(c, a, d) {
    fun interface OnCheckedChangeListener { fun onCheckedChanged(b: CompoundButton, c: Boolean) }
    private var ascolta: OnCheckedChangeListener? = null; internal var gruppo: ((CompoundButton, Boolean) -> Unit)? = null
    fun setOnCheckedChangeListener(l: OnCheckedChangeListener?) { ascolta = l }
    open var isChecked = false
        set(v) { if (field != v) { field = v; refreshDrawableState(); cambiata(v); gruppo?.invoke(this, v); ascolta?.onCheckedChanged(this, v) } }
    protected open fun cambiata(v: Boolean) {}
    var buttonTintList: ColorStateList? = null
        set(v) { field = v; buttonDrawable?.setTintList(v); invalidate() }
    open var buttonDrawable: Drawable? = null
        set(v) { field = v; v?.callback = this; v?.setState(stato()); rifai() }
    fun toggle() { isChecked = !isChecked }
    override fun statiExtra(l: MutableList<Int>) { super.statiExtra(l); if (isChecked) l.add(android.R.attr.state_checked); l.add(android.R.attr.state_checkable) }
    override fun performClick(): Boolean { toggle(); super.performClick(); return true }
    init { gravity = if (a?.get("android:gravity") == null) Gravity.LEFT or Gravity.CENTER_VERTICAL else gravity; if (a?.get("android:checked") == "true") isChecked = true }
}
open class RadioButton(c: Context, a: AttributeSet? = null) : CompoundButton(c, a) { private val conTondo = a?.v?.containsKey("android:button") != true
    init { if (conTondo) { isSaveEnabled = true } }
    override fun performClick(): Boolean { if (!isChecked) isChecked = true; callClick(); return true }
    private fun callClick() { soloClick() } }
open class CheckBox(c: Context, a: AttributeSet? = null) : CompoundButton(c, a) {
    // quadratino Material 3: 18dp dentro una zona da 32dp
    private val zona get() = (32 * sistema.density).toInt()
    init { setPadding(0, 0, 0, 0); minimumHeight = (48 * sistema.density).toInt(); if (a?.get("android:textColor") == null) setTextColor(com.google.android.material.Stili.coloreTema("colorOnSurface")) }
    override fun setPadding(l: Int, t: Int, r: Int, b: Int) = super.setPadding(l + zona, t, r, b)
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(canvas: Canvas) { super.onDraw(canvas); val d = sistema.density; val cx = zona / 2f; val cy = height / 2f; val r = RectF(cx - 9 * d, cy - 9 * d, cx + 9 * d, cy + 9 * d); val t = buttonTintList
        val pieno = t?.getColorForState(stato(), t.defaultColor) ?: com.google.android.material.Stili.coloreTema(if (isChecked) "colorPrimary" else "colorOnSurfaceVariant")
        p.color = pieno; if (isChecked) { p.style = Paint.Style.FILL; canvas.drawRoundRect(r, 2 * d, 2 * d, p); p.style = Paint.Style.STROKE; p.strokeWidth = 2 * d; p.color = com.google.android.material.Stili.coloreTema("colorOnPrimary"); val q = Path(); q.moveTo(cx - 5.2f * d, cy + 0.2f * d); q.lineTo(cx - 1.8f * d, cy + 3.6f * d); q.lineTo(cx + 5.2f * d, cy - 3.4f * d); canvas.drawPath(q, p); p.style = Paint.Style.FILL }
        else { p.style = Paint.Style.STROKE; p.strokeWidth = 2 * d; r.inset(d, d); canvas.drawRoundRect(r, d, d, p); p.style = Paint.Style.FILL } }
}
open class RadioGroup(c: Context, a: AttributeSet? = null) : LinearLayout(c, a) {
    class LayoutParams(w: Int, h: Int, p: Float = 0f) : LinearLayout.LayoutParams(w, h, p)
    fun interface OnCheckedChangeListener { fun onCheckedChanged(g: RadioGroup, id: Int) }
    private var l: OnCheckedChangeListener? = null; var checkedRadioButtonId = -1; private set; private var fermo = false
    init { if (a?.get("android:orientation") == null) orientation = VERTICAL; a?.get("android:checkedButton")?.let { checkedRadioButtonId = resources.id(it) } }
    fun setOnCheckedChangeListener(x: OnCheckedChangeListener?) { l = x }
    override fun onViewAdded(v: View) { if (v is RadioButton) { if (v.id == -1) v.id = generateViewId(); if (v.isChecked || v.id == checkedRadioButtonId) { fermo = true; (figli.firstOrNull { it !== v && it.id == checkedRadioButtonId } as? RadioButton)?.isChecked = false; fermo = false; checkedRadioButtonId = v.id; v.isChecked = true }
        v.gruppo = { b, c -> if (!fermo) { if (c) { fermo = true; for (x in figli) if (x is RadioButton && x !== b) x.isChecked = false; fermo = false; metti(b.id) } } } } }
    private fun metti(id: Int) { if (checkedRadioButtonId == id) return; checkedRadioButtonId = id; l?.onCheckedChanged(this, id) }
    fun check(id: Int) { if (id != -1 && id == checkedRadioButtonId) return; if (id == -1) { clearCheck(); return }; (findViewById<View?>(id) as? RadioButton)?.isChecked = true }
    fun clearCheck() { fermo = true; for (x in figli) if (x is RadioButton) x.isChecked = false; fermo = false; metti(-1) }
}

open class ProgressBar(c: Context, a: AttributeSet? = null, d: Int = 0) : View(c, a, d) {
    private val oriz = d == android.R.attr.progressBarStyleHorizontal || a?.get("style")?.contains("Horizontal") == true
    open var max = 100
        set(v) { field = v; invalidate() }
    open var progress = 0
        set(v) { field = v.coerceIn(0, max); invalidate() }
    fun setProgress(p: Int, a: Boolean) { progress = p }
    var isIndeterminate = !oriz; var secondaryProgress = 0
    var progressTintList: ColorStateList? = null
        set(v) { field = v; invalidate() }
    var progressBackgroundTintList: ColorStateList? = null
        set(v) { field = v; invalidate() }
    var indeterminateTintList: ColorStateList? = null
        set(v) { field = v; invalidate() }
    var progressDrawable: Drawable? = null; var indeterminateDrawable: Drawable? = null
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) { val d = sistema.density; setMeasuredDimension(resolveSize(((if (oriz) 0f else 48 * d).toInt() + paddingLeft + paddingRight).let { maxOf(it, minimumWidth) }, widthMeasureSpec), resolveSize(((if (oriz) 16 else 48) * d).toInt() + paddingTop + paddingBottom, heightMeasureSpec)) }
    override fun onDraw(canvas: Canvas) {
        val d = sistema.density
        if (oriz) { val pd = progressDrawable; if (pd != null) { pd.setBounds(paddingLeft, paddingTop, width - paddingRight, height - paddingBottom); pd.draw(canvas); return }
            val cy = height / 2f; val h = 2 * d; p.color = progressBackgroundTintList?.defaultColor ?: 0x42FFFFFF; canvas.drawRect(paddingLeft.toFloat(), cy - h, (width - paddingRight).toFloat(), cy + h, p); p.color = progressTintList?.defaultColor ?: com.google.android.material.Stili.coloreTema("colorPrimary"); canvas.drawRect(paddingLeft.toFloat(), cy - h, paddingLeft + (width - paddingLeft - paddingRight) * (progress.toFloat() / maxOf(1, max)), cy + h, p) }
        else { val t = (sistema.adesso() % 1333) / 1333f; val g = (sistema.adesso() % 6000) / 6000f; val r = minOf(width - paddingLeft - paddingRight, height - paddingTop - paddingBottom) * 0.39f; val cx = width / 2f; val cy = height / 2f; val sw = if (t < 0.5f) t * 2 else 2 - t * 2; p.style = Paint.Style.STROKE; p.strokeWidth = r * 0.22f; p.strokeCap = Paint.Cap.SQUARE; p.color = indeterminateTintList?.defaultColor ?: com.google.android.material.Stili.coloreTema("colorPrimary")
            canvas.drawArc(RectF(cx - r, cy - r, cx + r, cy + r), -90 + g * 720 + t * 360, 10 + sw * 260, false, p); postInvalidateOnAnimation() }
    }
}
open class SeekBar(c: Context, a: AttributeSet? = null) : ProgressBar(c, a, android.R.attr.progressBarStyleHorizontal) {
    interface OnSeekBarChangeListener { fun onProgressChanged(s: SeekBar, p: Int, u: Boolean); fun onStartTrackingTouch(s: SeekBar); fun onStopTrackingTouch(s: SeekBar) }
    private var l: OnSeekBarChangeListener? = null
    fun setOnSeekBarChangeListener(x: OnSeekBarChangeListener?) { l = x }
    var thumbTintList: ColorStateList? = null
        set(v) { field = v; invalidate() }
    var thumb: Drawable? = null; var min = 0; var splitTrack = false; var thumbOffset = 0
    override var progress: Int get() = super.progress; set(v) { val o = super.progress; super.progress = v; if (super.progress != o) l?.onProgressChanged(this, super.progress, false) }
    init { val q = (16 * sistema.density).toInt(); setPadding(q, 0, q, 0); isClickable = true }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(resolveSize(minimumWidth, widthMeasureSpec), resolveSize((32 * sistema.density).toInt(), heightMeasureSpec))
    override fun onDraw(canvas: Canvas) { val d = sistema.density; val cy = height / 2f; val l = paddingLeft.toFloat(); val r = (width - paddingRight).toFloat(); val x = l + (r - l) * progress / maxOf(1, max)
        p.color = progressBackgroundTintList?.defaultColor ?: 0x42FFFFFF; canvas.drawRect(l, cy - d, r, cy + d, p); val c = progressTintList?.defaultColor ?: com.google.android.material.Stili.coloreTema("colorPrimary"); p.color = c; canvas.drawRect(l, cy - d, x, cy + d, p); p.color = thumbTintList?.defaultColor ?: c; canvas.drawCircle(x, cy, (if (isPressed) 9 else 6) * d, p) }
    override fun onTouchEvent(e: MotionEvent): Boolean { if (!isEnabled) return false
        when (e.actionMasked) { MotionEvent.ACTION_DOWN -> { isPressed = true; parent?.requestDisallowInterceptTouchEvent(true); l?.onStartTrackingTouch(this); a(e.x) }; MotionEvent.ACTION_MOVE -> a(e.x); MotionEvent.ACTION_UP -> { a(e.x); isPressed = false; l?.onStopTrackingTouch(this) }; MotionEvent.ACTION_CANCEL -> { isPressed = false; l?.onStopTrackingTouch(this) } }; return true }
    private fun a(x: Float) { val v = kotlin.math.round(((x - paddingLeft) / maxOf(1, width - paddingLeft - paddingRight)).coerceIn(0f, 1f) * max).toInt(); if (v != super.progress) { super.progress = v; l?.onProgressChanged(this, v, true) } }
}

// ------------------------------------------------------------------------------------------------ avvisi e menu
class Toast(val c: Context) {
    private var t: CharSequence = ""; var duration = 0; private var vista: View? = null; private var g = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL; private var gy = (64 * sistema.density).toInt()
    fun setGravity(a: Int, x: Int, y: Int) { g = a; gy = y }
    fun setText(s: CharSequence) { t = s }
    fun cancel() { ora?.let { it.chiudi() }; ora = null }
    fun show() { sistema.principale(0) { mostra() } }
    private fun mostra() { ora?.chiudi(); val d = sistema.density
        // come gli avvisi di Android 12+: pillola scura con l'icona dell'app
        val r = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL; background = GradientDrawable().apply { setColor(0xFF2B2930.toInt()); cornerRadius = 28 * d }; elevation = 4 * d; setPadding((16 * d).toInt(), 0, (16 * d).toInt(), 0); minimumHeight = (48 * d).toInt()
            addView(ImageView(c).apply { setImageDrawable(com.google.android.material.Stili.iconaApp()) }, LinearLayout.LayoutParams((24 * d).toInt(), (24 * d).toInt()).apply { rightMargin = (12 * d).toInt(); topMargin = (10 * d).toInt(); bottomMargin = (10 * d).toInt() })
            addView(TextView(c).apply { text = t; textSize = 14f; setTextColor(0xFFE6E0E9.toInt()); maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(0, (12 * d).toInt(), 0, (12 * d).toInt()); maxWidth = sistema.larghezza - (120 * d).toInt() }) }
        val w = Window(c, false); w.avviso = true; w.attributes = WindowManager.LayoutParams(-2, -2).apply { flags = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE; gravity = g; y = gy }
        w.metti(FrameLayout(c).apply { clipChildren = false; val m = (8 * d).toInt(); addView(r, FrameLayout.LayoutParams(-2, -2).apply { setMargins(m, m, m, m) }) }); w.apri(); ora = w
        r.alpha = 0f; r.animate().alpha(1f).setDuration(150).start()
        sistema.principale(if (duration == LENGTH_LONG) 3500 else 2000) { if (ora === w) { r.animate().alpha(0f).setDuration(75).withEndAction { w.chiudi() }.start(); ora = null } } }
    companion object { const val LENGTH_SHORT = 0; const val LENGTH_LONG = 1; private var ora: Window? = null
        fun makeText(c: Context, s: CharSequence?, d: Int) = Toast(c).apply { t = s ?: ""; duration = d }
        fun makeText(c: Context, r: Int, d: Int) = makeText(c, c.resources.getString(r), d) }
}
open class PopupWindow(var contentView: View? = null, var width: Int = -2, var height: Int = -2, var isFocusable: Boolean = false) {
    private var w: Window? = null; private var giu: (() -> Unit)? = null; var isOutsideTouchable = false; var elevation = 0f; var animationStyle = 0; var inputMethodMode = 0; var isClippingEnabled = true
    fun setBackgroundDrawable(d: Drawable?) {}
    val isShowing get() = w != null
    fun interface OnDismissListener { fun onDismiss() }
    fun setOnDismissListener(l: OnDismissListener?) { giu = l?.let { { it.onDismiss() } } }
    fun showAtLocation(p: View, g: Int, x: Int, y: Int) { val v = contentView ?: return; val f = Window(v.context, false); f.attributes = WindowManager.LayoutParams(width, height).apply { flags = 0; gravity = g; this.x = x; this.y = y }; f.daSopra = true; f.fuori = { dismiss() }; f.metti(v); f.apri(); w = f }
    fun showAsDropDown(a: View, x: Int = 0, y: Int = 0, g: Int = Gravity.TOP or Gravity.LEFT) { val o = IntArray(2); a.getLocationOnScreen(o); val v = contentView ?: return
        v.measure(if (width > 0) View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY) else View.MeasureSpec.makeMeasureSpec(sistema.larghezza, View.MeasureSpec.AT_MOST), View.MeasureSpec.makeMeasureSpec(sistema.altezza, View.MeasureSpec.AT_MOST))
        var py = o[1] + a.height + y; if (py + v.measuredHeight > sistema.altezza - sistema.bordi[3]) py = maxOf(sistema.bordi[1], o[1] - v.measuredHeight - y); var px = if (Gravity.orizz(g) == Gravity.RIGHT) o[0] + a.width - v.measuredWidth - x else o[0] + x; px = px.coerceIn(0, maxOf(0, sistema.larghezza - v.measuredWidth)); showAtLocation(a, Gravity.TOP or Gravity.LEFT, px, py) }
    fun dismiss() { val f = w ?: return; w = null; f.chiudi(); giu?.invoke() }
    fun update(x: Int, y: Int, ww: Int, hh: Int) { w?.attributes = WindowManager.LayoutParams(ww, hh).apply { flags = 0; gravity = Gravity.TOP or Gravity.LEFT; this.x = x; this.y = y } }
}
open class PopupMenu(val c: Context, val ancora: View, val g: Int = 0) {
    fun interface OnMenuItemClickListener { fun onMenuItemClick(i: MenuItem): Boolean }
    fun interface OnDismissListener { fun onDismiss(m: PopupMenu) }
    val menu = Menu(); private var l: OnMenuItemClickListener? = null; private var f: PopupWindow? = null; private var d: OnDismissListener? = null
    fun setOnMenuItemClickListener(x: OnMenuItemClickListener?) { l = x }
    fun setOnDismissListener(x: OnDismissListener?) { d = x }
    fun dismiss() { f?.dismiss() }
    fun show() { val dp = sistema.density; val corpo = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(0, (8 * dp).toInt(), 0, (8 * dp).toInt()); minimumWidth = (112 * dp).toInt() }
        for (v in menu.voci) { if (!v.isVisible) continue; corpo.addView(TextView(c).apply { text = v.title ?: ""; textSize = 16f; setTextColor(com.google.android.material.Stili.coloreTema("colorOnSurface")); alpha = if (v.isEnabled) 1f else 0.38f; gravity = Gravity.CENTER_VERTICAL; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding((16 * dp).toInt(), 0, (16 * dp).toInt(), 0); minimumHeight = (48 * dp).toInt(); background = resources.getDrawable(android.R.attr.selectableItemBackground); isEnabled = v.isEnabled
            setOnClickListener { f?.dismiss(); if (v.click?.onMenuItemClick(v) != true) l?.onMenuItemClick(v) } }, LinearLayout.LayoutParams(-1, (48 * dp).toInt())) }
        val s = ScrollView(c).apply { background = GradientDrawable().apply { setColor(com.google.android.material.Stili.coloreTema("colorSurfaceContainer")); cornerRadius = 4 * dp }; clipToOutline = true; elevation = 3 * dp; addView(corpo) }
        val m = (8 * dp).toInt(); val t = FrameLayout(c).apply { clipChildren = false; clipToPadding = false; setPadding(m, 0, m, m); addView(s, FrameLayout.LayoutParams(-2, -2)) }
        f = PopupWindow(t, -2, -2, true).apply { setOnDismissListener { d?.onDismiss(this@PopupMenu) }; showAsDropDown(ancora, 0, 0, if (g and 0x00800007 == Gravity.END || g and 7 == Gravity.RIGHT) Gravity.RIGHT else Gravity.LEFT) } }
}
open class ArrayAdapter<T>(val context: Context, val res: Int, val voci: MutableList<T> = ArrayList()) { constructor(c: Context, r: Int, a: Array<T>) : this(c, r, a.toMutableList()); open fun getView(p: Int, v: View?, g: ViewGroup): View = TextView(context).apply { text = voci[p].toString() }; open fun getCount() = voci.size; fun getItem(i: Int): T? = voci.getOrNull(i) }
