package com.google.android.material.button

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.*
import android.util.AttributeSet
import android.view.*
import android.widget.*
import com.google.android.material.Stili
import pb.ponte.sistema

open class MaterialButton(c: Context, a: AttributeSet? = null, d: Int = com.google.android.material.R.attr.materialButtonStyle, base: String? = null) :
    Button(c, AttributeSet(attributi(a, d, base))), android.widget.Checkable {
    companion object { const val ICON_GRAVITY_START = 1; const val ICON_GRAVITY_TEXT_START = 2; const val ICON_GRAVITY_END = 3; const val ICON_GRAVITY_TEXT_END = 4; const val ICON_GRAVITY_TOP = 16; const val ICON_GRAVITY_TEXT_TOP = 32
        private fun attributi(a: AttributeSet?, d: Int, base: String?): Map<String, String> { val m = HashMap<String, String>()
            val s = base ?: when (d) { com.google.android.material.R.attr.materialButtonOutlinedStyle -> "Widget.Material3.Button.OutlinedButton"; com.google.android.material.R.attr.borderlessButtonStyle -> "Widget.Material3.Button.TextButton"; else -> "Widget.Material3.Button" }
            if (a == null || a["pb:tipo"] == null) m.putAll(Stili.base(s)); if (a != null) { if (a["android:padding"] != null) for (k in listOf("Left", "Top", "Right", "Bottom")) m.remove("android:padding$k"); for ((k, v) in a.v) { m[k] = v; if (k.startsWith("app:")) m[k.substring(4)] = v; if (k == "android:paddingStart") m["android:paddingLeft"] = v; if (k == "android:paddingEnd") m["android:paddingRight"] = v } }
            return m } }
    private val at = attributi(a, d, base)
    private fun px(k: String, x: Int = 0) = at[k]?.let { resources.pixel(it) } ?: x
    private val tipo = at["pb:tipo"] ?: "pieno"
    private val forma = GradientDrawable()
    private val onda: RippleDrawable
    private val dentro: InsetDrawable
    private val il = px("android:insetLeft"); private val ir = px("android:insetRight")
    var insetTop = px("android:insetTop"); set(v) { if (field != v) { setPadding(paddingLeft, paddingTop - field + v, paddingRight, paddingBottom); field = v; posa() } }
    var insetBottom = px("android:insetBottom"); set(v) { if (field != v) { setPadding(paddingLeft, paddingTop, paddingRight, paddingBottom - field + v); field = v; posa() } }
    private var raggio = at["cornerRadius"]?.takeIf { it != "@null" }?.let { resources.pixel(it) } ?: -1
    var cornerRadius: Int get() = if (raggio < 0) height / 2 else raggio; set(v) { raggio = v; angoli = null; posa() }
    internal var angoli: FloatArray? = null
        set(v) { field = v; posa() }
    private var pieno: ColorStateList? = at["backgroundTint"]?.let { resources.coloreStati(it) } ?: when (tipo) { "pieno" -> Stili.stati(Stili.velo(Stili.coloreTema("colorOnSurface"), 0.12f), Stili.coloreTema("colorPrimary")); "tonale" -> Stili.stati(Stili.velo(Stili.coloreTema("colorOnSurface"), 0.12f), Stili.coloreTema("colorSecondaryContainer"))
        else -> ColorStateList(arrayOf(intArrayOf(android.R.attr.state_enabled, android.R.attr.state_checked), IntArray(0)), intArrayOf(Stili.coloreTema("colorSecondaryContainer"), 0)) }
    override var backgroundTintList: ColorStateList?
        get() = pieno
        set(v) { pieno = v; posa() }
    override fun setBackgroundColor(c: Int) { backgroundTintList = ColorStateList.valueOf(c) }
    private var proprio = false
    override var background: Drawable?
        get() = super.background
        set(v) { if (pronto && v !== dentro) proprio = true; super.background = v }
    private val pronto: Boolean
    var strokeWidth = px("strokeWidth"); set(v) { field = v; posa() }
    var strokeColor: ColorStateList? = at["strokeColor"]?.let { resources.coloreStati(it) } ?: if (tipo == "bordo") Stili.stati(Stili.velo(Stili.coloreTema("colorOnSurface"), 0.12f), Stili.coloreTema("colorOutline")) else null
        set(v) { field = v; posa() }
    fun setStrokeColorResource(r: Int) { strokeColor = resources.getColorStateList(r) }
    fun setStrokeWidthResource(r: Int) {}
    var rippleColor: ColorStateList? = null
        set(v) { field = v; v?.let { onda.setColor(it) } }
    // --- icona
    var icon: Drawable? = null
        set(v) { field = v?.mutate(); mettiIcona() }
    fun setIconResource(r: Int) { icon = if (r == 0) null else resources.getDrawable(r) }
    var iconTint: ColorStateList? = null
        set(v) { field = v; mettiIcona() }
    fun setIconTintResource(r: Int) { iconTint = resources.getColorStateList(r) }
    var iconSize = px("iconSize"); set(v) { field = v; mettiIcona() }
    var iconPadding: Int get() = compoundDrawablePadding; set(v) { compoundDrawablePadding = v }
    var iconGravity = when (at["iconGravity"]) { "top" -> 16; "textTop" -> 32; "textStart" -> 2; "end" -> 3; "textEnd" -> 4; else -> 1 }
        set(v) { field = v; mettiIcona() }
    private var ix = 0; private var iy = 0
    private fun mettiIcona() {
        val d = icon ?: run { if (compoundDrawables.any { it != null }) setCompoundDrawables(null, null, null, null); return }
        d.setTintList(iconTint)
        val w = if (iconSize != 0) iconSize else d.intrinsicWidth; val h = if (iconSize != 0) iconSize else d.intrinsicHeight
        d.setBounds(ix, iy, ix + w, iy + h)
        val k = when (iconGravity) { 1, 2 -> 0; 3, 4 -> 2; else -> 1 }
        if (compoundDrawables[k] !== d) setCompoundDrawables(if (k == 0) d else null, if (k == 1) d else null, if (k == 2) d else null, null) else invalidate()
    }
    private fun postoIcona(w: Int, h: Int) { val d = icon ?: return; val s = if (iconSize != 0) iconSize else d.intrinsicWidth
        var nx = 0; var ny = 0
        if (iconGravity == 16 || iconGravity == 32) { if (iconGravity == 32) { val th = minOf(layout?.height ?: 0, h); ny = maxOf(0, (h - th - paddingTop - s - iconPadding - paddingBottom) / 2) } }
        else if (iconGravity == 2 || iconGravity == 4) { val tw = kotlin.math.ceil((0 until (layout?.lineCount ?: 0)).maxOfOrNull { layout!!.getLineWidth(it) } ?: 0f).toInt(); nx = maxOf(0, (w - tw - paddingRight - s - iconPadding - paddingLeft) / 2); if (iconGravity == 4) nx = -nx }
        if (nx != ix || ny != iy) { ix = nx; iy = ny; mettiIcona() } }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { super.onSizeChanged(w, h, oldw, oldh); posa(); postoIcona(w, h) }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) { super.onLayout(changed, l, t, r, b); postoIcona(r - l, b - t) }
    // --- acceso/spento (nei gruppi)
    var isCheckable = at["android:checkable"] == "true"
        set(v) { field = v; refreshDrawableState() }
    private var acceso = false
    override var isChecked: Boolean
        get() = acceso
        set(v) { if (isCheckable && acceso != v) { acceso = v; refreshDrawableState(); val g = parent as? MaterialButtonToggleGroup; g?.cambiato(this, v); for (x in ascolta.toList()) x.onCheckedChanged(this, v) } }
    override fun toggle() { isChecked = !isChecked }
    fun interface OnCheckedChangeListener { fun onCheckedChanged(b: MaterialButton, c: Boolean) }
    private val ascolta = ArrayList<OnCheckedChangeListener>()
    fun addOnCheckedChangeListener(l: OnCheckedChangeListener) { ascolta.add(l) }
    override fun statiExtra(l: MutableList<Int>) { super.statiExtra(l); if (isCheckable) l.add(android.R.attr.state_checkable); if (acceso) l.add(android.R.attr.state_checked) }
    override fun performClick(): Boolean { if (isCheckable) toggle(); return super.performClick() }
    private fun posa() {
        if (!pronto) return
        val h = height - insetTop - insetBottom; val m = if (raggio < 0) h / 2f else raggio.toFloat()
        val a = angoli; if (a != null) forma.cornerRadii = FloatArray(8) { if (a[it] != 0f) m else 0f } else { forma.cornerRadii = null; forma.cornerRadius = m }
        forma.setColor(pieno); forma.setStroke(strokeWidth, strokeColor)
        dentro.inset(il, insetTop, ir, insetBottom); dentro.setBounds(0, 0, width, height); invalidate()
    }
    init {
        val on = Stili.coloreTema(if (tipo == "pieno") "colorOnPrimary" else if (tipo == "tonale") "colorOnSecondaryContainer" else "colorPrimary")
        if (at["android:textColor"] == null) setTextColor(if (tipo == "pieno" || tipo == "tonale") Stili.stati(Stili.velo(Stili.coloreTema("colorOnSurface"), 0.38f), on)
            else ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf(-android.R.attr.state_checkable), intArrayOf(android.R.attr.state_checked), IntArray(0)), intArrayOf(Stili.velo(Stili.coloreTema("colorOnSurface"), 0.38f), on, Stili.coloreTema("colorOnSecondaryContainer"), Stili.coloreTema("colorOnSurface"))))
        iconTint = at["iconTint"]?.let { resources.coloreStati(it) } ?: textColors
        onda = RippleDrawable(ColorStateList.valueOf(Stili.velo(on, 0.1f)), forma, null); dentro = InsetDrawable(onda, il, insetTop, ir, insetBottom)
        minimumWidth = px("android:minWidth"); minimumHeight = px("android:minHeight"); compoundDrawablePadding = px("iconPadding")
        val p = at["android:padding"]?.let { resources.pixel(it) }
        setPadding((at["android:paddingLeft"]?.let { resources.pixel(it) } ?: p ?: 0) + il, (at["android:paddingTop"]?.let { resources.pixel(it) } ?: p ?: 0) + insetTop, (at["android:paddingRight"]?.let { resources.pixel(it) } ?: p ?: 0) + ir, (at["android:paddingBottom"]?.let { resources.pixel(it) } ?: p ?: 0) + insetBottom)
        super.background = dentro
        pronto = true; posa()
        at["icon"]?.let { icon = resources.sfondo(it) }
        if (at["android:checked"] == "true") acceso = true
    }
}

class MaterialButtonToggleGroup(c: Context, a: AttributeSet? = null) : LinearLayout(c, a) {
    fun interface OnButtonCheckedListener { fun onButtonChecked(g: MaterialButtonToggleGroup, id: Int, c: Boolean) }
    private val l = ArrayList<OnButtonCheckedListener>()
    fun addOnButtonCheckedListener(x: OnButtonCheckedListener) { l.add(x) }
    fun clearOnButtonCheckedListeners() { l.clear() }
    var isSingleSelection = a?.get("app:singleSelection") == "true"
    var isSelectionRequired = a?.get("app:selectionRequired") == "true"
    private var fermo = false
    private val accesi = LinkedHashSet<Int>()
    init { a?.get("app:checkedButton")?.let { accesi.add(resources.id(it)) } }
    val checkedButtonId get() = if (isSingleSelection && accesi.size > 0) accesi.first() else -1
    val checkedButtonIds get() = accesi.toList()
    override fun onViewAdded(v: View) { if (v is MaterialButton) { if (v.id == -1) v.id = generateViewId(); v.maxLines = 1; v.ellipsize = android.text.TextUtils.TruncateAt.END; v.isCheckable = true; if (v.id in accesi) { fermo = true; v.isChecked = true; fermo = false } } }
    fun check(id: Int) { (findViewById<View?>(id) as? MaterialButton)?.isChecked = true }
    fun uncheck(id: Int) { (findViewById<View?>(id) as? MaterialButton)?.isChecked = false }
    fun clearChecked() { fermo = true; for (v in children) (v as? MaterialButton)?.isChecked = false; fermo = false; accesi.clear() }
    internal fun cambiato(b: MaterialButton, c: Boolean) { if (fermo) return
        if (c) { if (isSingleSelection) { for (v in children) if (v is MaterialButton && v !== b && v.isChecked) { fermo = true; v.isChecked = false; fermo = false; accesi.remove(v.id); for (x in l.toList()) x.onButtonChecked(this, v.id, false) } }; accesi.add(b.id) }
        else { if (isSelectionRequired && accesi.size == 1 && b.id in accesi) { fermo = true; b.isChecked = true; fermo = false; return }; accesi.remove(b.id) }
        for (x in l.toList()) x.onButtonChecked(this, b.id, c) }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val vv = children.filter { it.visibility != GONE && it is MaterialButton }.map { it as MaterialButton }.toList()
        for ((i, b) in vv.withIndex()) { val p = b.layoutParams as LayoutParams; val q = if (i == 0) 0 else -minOf(b.strokeWidth, vv[i - 1].strokeWidth); if (orientation == HORIZONTAL) { p.leftMargin = q; p.rightMargin = 0 } else { p.topMargin = q; p.bottomMargin = 0 }
            val s = vv.size == 1; val pr = i == 0; val ul = i == vv.size - 1; val A = if (s || pr) 1f else 0f; val B = if (s || ul) 1f else 0f; val n = floatArrayOf(A, A, B, B, B, B, A, A); if (b.angoli?.contentEquals(n) != true) b.angoli = n }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec) }
}
