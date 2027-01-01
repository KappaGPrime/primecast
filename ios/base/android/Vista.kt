package android.view

import android.content.Context
import android.graphics.*
import android.graphics.drawable.Drawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.RippleDrawable
import android.util.AttributeSet
import pb.ponte.sistema

object Gravity {
    const val NO_GRAVITY = 0; const val TOP = 0x30; const val BOTTOM = 0x50; const val LEFT = 3; const val RIGHT = 5; const val CENTER_VERTICAL = 0x10; const val CENTER_HORIZONTAL = 1; const val CENTER = 0x11
    const val FILL_VERTICAL = 0x70; const val FILL_HORIZONTAL = 7; const val FILL = 0x77; const val START = 0x00800003; const val END = 0x00800005
    fun orizz(g: Int) = g and 7
    fun vert(g: Int) = g and 0x70
    fun leggi(s: String): Int = s.split('|').fold(0) { a, x -> a or when (x.trim()) { "top" -> TOP; "bottom" -> BOTTOM; "left" -> LEFT; "right" -> RIGHT; "start" -> START; "end" -> END; "center" -> CENTER; "center_vertical" -> CENTER_VERTICAL; "center_horizontal" -> CENTER_HORIZONTAL; "fill" -> FILL; "fill_horizontal" -> FILL_HORIZONTAL; "fill_vertical" -> FILL_VERTICAL; else -> 0 } }
}

object HapticFeedbackConstants { const val LONG_PRESS = 0; const val VIRTUAL_KEY = 1; const val KEYBOARD_TAP = 3; const val CLOCK_TICK = 4; const val CONTEXT_CLICK = 6; const val CONFIRM = 16; const val REJECT = 17; const val SEGMENT_TICK = 26; const val TOGGLE_ON = 21; const val TOGGLE_OFF = 22 }
class KeyEvent(val action: Int = 0, val keyCode: Int = 0) { companion object { const val KEYCODE_ENTER = 66; const val KEYCODE_BACK = 4; const val ACTION_DOWN = 0; const val ACTION_UP = 1; const val KEYCODE_VOLUME_UP = 24; const val KEYCODE_VOLUME_DOWN = 25 } }

class MotionEvent(val action: Int, val xs: FloatArray, val ys: FloatArray, val ids: IntArray, val rawX: Float, val rawY: Float, val eventTime: Long) {
    companion object { const val ACTION_DOWN = 0; const val ACTION_UP = 1; const val ACTION_MOVE = 2; const val ACTION_CANCEL = 3; const val ACTION_OUTSIDE = 4; const val ACTION_POINTER_DOWN = 5; const val ACTION_POINTER_UP = 6
        fun obtain(e: MotionEvent) = MotionEvent(e.action, e.xs.copyOf(), e.ys.copyOf(), e.ids, e.rawX, e.rawY, e.eventTime) }
    val actionMasked get() = action and 255
    val actionIndex get() = action shr 8
    val pointerCount get() = xs.size
    val x get() = xs[0]
    val y get() = ys[0]
    val downTime get() = eventTime
    fun getX(i: Int) = xs[i]
    fun getY(i: Int) = ys[i]
    fun getPointerId(i: Int) = ids[i]
    fun findPointerIndex(id: Int) = ids.indexOf(id)
    fun recycle() {}
    fun altra(a: Int) = MotionEvent(a, xs, ys, ids, rawX, rawY, eventTime)
    // lo stesso tocco, nelle coordinate di una vista figlia
    internal fun dentro(v: View): MotionEvent {
        val nx = FloatArray(xs.size); val ny = FloatArray(ys.size)
        val rad = -v.rotation * kotlin.math.PI / 180; val c = kotlin.math.cos(rad).toFloat(); val s = kotlin.math.sin(rad).toFloat()
        for (i in xs.indices) {
            var px = xs[i] - v.left - v.translationX - v.pivotX; var py = ys[i] - v.top - v.translationY - v.pivotY
            if (v.rotation != 0f) { val q = px * c - py * s; py = px * s + py * c; px = q }
            nx[i] = px / (if (v.scaleX == 0f) 1e-4f else v.scaleX) + v.pivotX; ny[i] = py / (if (v.scaleY == 0f) 1e-4f else v.scaleY) + v.pivotY
        }
        return MotionEvent(action, nx, ny, ids, rawX, rawY, eventTime)
    }
}
class ScaleGestureDetector(c: Context, val l: OnScaleGestureListener) {
    interface OnScaleGestureListener { fun onScale(d: ScaleGestureDetector): Boolean; fun onScaleBegin(d: ScaleGestureDetector): Boolean; fun onScaleEnd(d: ScaleGestureDetector) }
    open class SimpleOnScaleGestureListener : OnScaleGestureListener { override fun onScale(d: ScaleGestureDetector) = false; override fun onScaleBegin(d: ScaleGestureDetector) = true; override fun onScaleEnd(d: ScaleGestureDetector) {} }
    var scaleFactor = 1f; var focusX = 0f; var focusY = 0f; var isInProgress = false; private var prima = 0f
    fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.pointerCount >= 2 && e.actionMasked != MotionEvent.ACTION_POINTER_UP) {
            val d = kotlin.math.hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1)); focusX = (e.getX(0) + e.getX(1)) / 2; focusY = (e.getY(0) + e.getY(1)) / 2
            if (!isInProgress) { isInProgress = l.onScaleBegin(this); prima = d } else if (prima > 0) { scaleFactor = d / prima; if (l.onScale(this)) prima = d }
        } else if (isInProgress) { isInProgress = false; l.onScaleEnd(this) }
        return true
    }
}
class ViewConfiguration(c: Context?) { val scaledTouchSlop get() = (8 * sistema.density).toInt(); companion object { fun get(c: Context) = ViewConfiguration(c); fun getLongPressTimeout() = 400; fun getTapTimeout() = 100; fun getDoubleTapTimeout() = 300 } }
open class GestureDetector(c: Context, val l: SimpleOnGestureListener) { open class SimpleOnGestureListener { open fun onDown(e: MotionEvent) = false; open fun onSingleTapUp(e: MotionEvent) = false; open fun onSingleTapConfirmed(e: MotionEvent) = false; open fun onDoubleTap(e: MotionEvent) = false; open fun onLongPress(e: MotionEvent) {} }
    private var gx = 0f; private var gy = 0f; private var t0 = 0L; private var ultimo = 0L
    fun onTouchEvent(e: MotionEvent): Boolean { when (e.actionMasked) { MotionEvent.ACTION_DOWN -> { gx = e.x; gy = e.y; t0 = e.eventTime; return l.onDown(e) }
        MotionEvent.ACTION_UP -> if (kotlin.math.hypot(e.x - gx, e.y - gy) < 12 * sistema.density && e.eventTime - t0 < 400) { if (e.eventTime - ultimo < 300) { ultimo = 0; return l.onDoubleTap(e) }; ultimo = e.eventTime; val q = l.onSingleTapUp(e); val u = ultimo; sistema.principale(300) { if (ultimo == u) l.onSingleTapConfirmed(e) }; return q } }; return false } }

interface ViewParent { val parent: ViewParent?; fun requestLayout(); fun requestDisallowInterceptTouchEvent(b: Boolean) }
abstract class ViewOutlineProvider { abstract fun getOutline(v: View, o: Outline)
    companion object { val BACKGROUND = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) { val b = v.background; if (b != null) b.contorno(o) else o.setRect(0, 0, v.width, v.height) } }
        val BOUNDS = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) = o.setRect(0, 0, v.width, v.height) }; val PADDED_BOUNDS get() = BOUNDS } }

open class View(val context: Context, attrs: AttributeSet? = null, def: Int = 0) : Drawable.Callback {
    companion object {
        const val VISIBLE = 0; const val INVISIBLE = 4; const val GONE = 8; const val NO_ID = -1
        const val LAYER_TYPE_NONE = 0; const val LAYER_TYPE_SOFTWARE = 1; const val LAYER_TYPE_HARDWARE = 2
        const val OVER_SCROLL_NEVER = 2; const val OVER_SCROLL_ALWAYS = 0; const val FOCUS_DOWN = 130; const val FOCUS_UP = 33; const val FOCUS_RIGHT = 66; const val FOCUS_LEFT = 17; const val TEXT_ALIGNMENT_CENTER = 4; const val TEXT_ALIGNMENT_VIEW_START = 5
        const val IMPORTANT_FOR_ACCESSIBILITY_NO = 2; const val SYSTEM_UI_FLAG_LAYOUT_STABLE = 256; const val LAYOUT_DIRECTION_LTR = 0; const val LAYOUT_DIRECTION_RTL = 1; const val HAPTIC = 0
        private var prossimo = 1
        private val SENZA = ViewGroup.LayoutParams(-2, -2)
        val SCALE_X = android.util.Property<View, Float>("scaleX"); val SCALE_Y = android.util.Property<View, Float>("scaleY"); val ALPHA = android.util.Property<View, Float>("alpha"); val ROTATION = android.util.Property<View, Float>("rotation"); val TRANSLATION_X = android.util.Property<View, Float>("translationX"); val TRANSLATION_Y = android.util.Property<View, Float>("translationY")
        fun generateViewId() = prossimo++
        fun resolveSize(s: Int, spec: Int) = when (MeasureSpec.getMode(spec)) { MeasureSpec.EXACTLY -> MeasureSpec.getSize(spec); MeasureSpec.AT_MOST -> minOf(s, MeasureSpec.getSize(spec)); else -> s }
        fun getDefaultSize(s: Int, spec: Int) = if (MeasureSpec.getMode(spec) == MeasureSpec.UNSPECIFIED) s else MeasureSpec.getSize(spec)
    }
    object MeasureSpec {
        const val UNSPECIFIED = 0; const val EXACTLY = 1 shl 30; const val AT_MOST = 2 shl 30
        fun makeMeasureSpec(s: Int, m: Int) = (s and 0x3FFFFFFF) or m
        fun getMode(s: Int) = s and (3 shl 30)
        fun getSize(s: Int) = s and 0x3FFFFFFF
    }
    fun interface OnClickListener { fun onClick(v: View) }
    fun interface OnLongClickListener { fun onLongClick(v: View): Boolean }
    fun interface OnTouchListener { fun onTouch(v: View, e: MotionEvent): Boolean }
    fun interface OnFocusChangeListener { fun onFocusChange(v: View, f: Boolean) }
    fun interface OnLayoutChangeListener { fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) }
    interface OnAttachStateChangeListener { fun onViewAttachedToWindow(v: View); fun onViewDetachedFromWindow(v: View) }
    fun interface OnScrollChangeListener { fun onScrollChange(v: View, x: Int, y: Int, ox: Int, oy: Int) }
    fun interface OnKeyListener { fun onKey(v: View, k: Int, e: KeyEvent): Boolean }
    fun interface OnApplyWindowInsetsListener { fun onApplyWindowInsets(v: View, i: WindowInsets): WindowInsets }

    open val resources get() = context.resources
    var id = NO_ID
    var parent: ViewParent? = null
        internal set
    internal var finestra: Window? = null
    val isAttachedToWindow get() = finestra != null
    val windowToken: Any? get() = finestra
    val rootView: View get() { var v: View = this; while (v.parent is View) v = v.parent as View; return v }
    private val segni = HashMap<Int, Any?>()
    var tag: Any? = null
    fun getTag(k: Int) = segni[k]
    fun setTag(k: Int, v: Any?) { if (v == null) segni.remove(k) else segni[k] = v }
    open var contentDescription: CharSequence? = null
    var tooltipText: CharSequence? = null
    var importantForAccessibility = 0
    var layoutDirection = 0
    var textAlignment = 0
    var overScrollMode = 0
    var fitsSystemWindows = false
    var isSaveEnabled = true
    var keepScreenOn = false
        set(v) { if (field != v) { field = v; sistema.schermoAcceso(v) } }
    var systemUiVisibility = 0
    var isHapticFeedbackEnabled = true
    var isVerticalScrollBarEnabled = false
    var isHorizontalScrollBarEnabled = false
    var isLongClickable = false

    // --- misure e posto
    var left = 0; var top = 0; var right = 0; var bottom = 0
    val width get() = right - left
    val height get() = bottom - top
    var measuredWidth = 0; var measuredHeight = 0
    internal var lp: ViewGroup.LayoutParams? = null
    @Suppress("SetterBackingFieldAssignment") var layoutParams: ViewGroup.LayoutParams
        get() = lp ?: SENZA
        set(v) { lp = v; requestLayout() }
    var paddingLeft = 0; private set
    var paddingTop = 0; private set
    var paddingRight = 0; private set
    var paddingBottom = 0; private set
    val paddingStart get() = paddingLeft
    val paddingEnd get() = paddingRight
    open fun setPadding(l: Int, t: Int, r: Int, b: Int) { if (l != paddingLeft || t != paddingTop || r != paddingRight || b != paddingBottom) { paddingLeft = l; paddingTop = t; paddingRight = r; paddingBottom = b; requestLayout(); invalidate() } }
    fun setPaddingRelative(l: Int, t: Int, r: Int, b: Int) = setPadding(l, t, r, b)
    open var minimumWidth = 0
        set(v) { field = v; requestLayout() }
    open var minimumHeight = 0
        set(v) { field = v; requestLayout() }
    protected open val suggestedMinimumWidth get() = maxOf(minimumWidth, background?.intrinsicWidth ?: 0)
    protected open val suggestedMinimumHeight get() = maxOf(minimumHeight, background?.intrinsicHeight ?: 0)
    var isLayoutRequested = true
    private var ultimaW = -1; private var ultimaH = -1
    open val baseline: Int get() = -1
    val isLaidOut get() = posata
    private var posata = false
    fun measure(w: Int, h: Int) {
        if (!isLayoutRequested && w == ultimaW && h == ultimaH) return
        ultimaW = w; ultimaH = h
        onMeasure(w, h)
        isLayoutRequested = true // finché non si fa il layout
    }
    protected open fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) { setMeasuredDimension(getDefaultSize(suggestedMinimumWidth, widthMeasureSpec), getDefaultSize(suggestedMinimumHeight, heightMeasureSpec)) }
    protected fun setMeasuredDimension(w: Int, h: Int) { measuredWidth = w; measuredHeight = h }
    private val ascoltaLayout = ArrayList<OnLayoutChangeListener>()
    fun addOnLayoutChangeListener(l: OnLayoutChangeListener) { ascoltaLayout.add(l) }
    fun removeOnLayoutChangeListener(l: OnLayoutChangeListener) { ascoltaLayout.remove(l) }
    fun layout(l: Int, t: Int, r: Int, b: Int) {
        val ol = left; val ot = top; val or = right; val ob = bottom
        val cambia = l != ol || t != ot || r != or || b != ob
        if (cambia) { left = l; top = t; right = r; bottom = b; if (r - l != or - ol || b - t != ob - ot) onSizeChanged(r - l, b - t, or - ol, ob - ot); sfondoPosto() }
        if (cambia || isLayoutRequested) { isLayoutRequested = false; posata = true; onLayout(cambia, l, t, r, b); for (x in ascoltaLayout.toList()) x.onLayoutChange(this, l, t, r, b, ol, ot, or, ob) }
        isLayoutRequested = false
    }
    protected open fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {}
    protected open fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {}
    open fun requestLayout() { ultimaW = -1; isLayoutRequested = true; val p = parent; if (p != null) p.requestLayout() else finestra?.pianifica(true) }
    fun forceLayout() { isLayoutRequested = true; ultimaW = -1 }
    fun offsetTopAndBottom(d: Int) { top += d; bottom += d; invalidate() }
    fun offsetLeftAndRight(d: Int) { left += d; right += d; invalidate() }

    // --- aspetto
    var visibility = VISIBLE
        set(v) { if (field == v) return; val era = field; field = v; if (era == GONE || v == GONE) requestLayout(); invalidate(); onVisibilityChanged(this, v); cambiataVista() }
    protected open fun onVisibilityChanged(v: View, vis: Int) {}
    internal open fun cambiataVista() {}
    val isShown: Boolean get() { var v: View? = this; while (v != null) { if (v.visibility != VISIBLE) return false; if (v.parent == null) return v.finestra != null; v = v.parent as? View }; return false }
    open var alpha = 1f
        set(v) { if (field != v) { field = v; invalidate() } }
    var translationX = 0f
        set(v) { if (field != v) { field = v; invalidate() } }
    var translationY = 0f
        set(v) { if (field != v) { field = v; invalidate() } }
    var translationZ = 0f
    var scaleX = 1f
        set(v) { if (field != v) { field = v; invalidate() } }
    var scaleY = 1f
        set(v) { if (field != v) { field = v; invalidate() } }
    var rotation = 0f
        set(v) { if (field != v) { field = v; invalidate() } }
    var rotationX = 0f
    var rotationY = 0f
    private var px = Float.NaN; private var py = Float.NaN
    var pivotX: Float
        get() = if (px.isNaN()) width / 2f else px
        set(v) { px = v; invalidate() }
    var pivotY: Float
        get() = if (py.isNaN()) height / 2f else py
        set(v) { py = v; invalidate() }
    var x: Float
        get() = left + translationX
        set(v) { translationX = v - left }
    var y: Float
        get() = top + translationY
        set(v) { translationY = v - top }
    open var elevation = 0f
        set(v) { field = v; invalidate() }
    var clipToOutline = false
        set(v) { field = v; invalidate() }
    var outlineProvider: ViewOutlineProvider? = ViewOutlineProvider.BACKGROUND
        set(v) { field = v; invalidate() }
    fun invalidateOutline() = invalidate()
    var clipBounds: Rect? = null
    fun setLayerType(t: Int, p: Paint?) {}
    fun setWillNotDraw(b: Boolean) {}

    private var sfondo: Drawable? = null
    open var background: Drawable?
        get() = sfondo
        set(v) {
            if (sfondo === v) return
            sfondo?.callback = null; sfondo = v
            if (v != null) { v.callback = this; tintaSfondo?.let { v.setTintList(it) }; v.setState(stato()); val r = Rect(); if (v.getPadding(r)) setPadding(r.left, r.top, r.right, r.bottom) }
            sfondoPosto(); requestLayout(); invalidate()
        }
    fun setBackgroundDrawable(d: Drawable?) { background = d }
    open fun setBackgroundColor(c: Int) { val b = sfondo; if (b is ColorDrawable) b.color = c else background = ColorDrawable(c) }
    fun setBackgroundResource(r: Int) { background = if (r == 0) null else resources.getDrawable(r) }
    private var tintaSfondo: android.content.res.ColorStateList? = null
    open var backgroundTintList: android.content.res.ColorStateList?
        get() = tintaSfondo
        set(v) { tintaSfondo = v; sfondo?.setTintList(v); invalidate() }
    private var davanti: Drawable? = null
    open var foreground: Drawable?
        get() = davanti
        set(v) { davanti?.callback = null; davanti = v; v?.callback = this; v?.setState(stato()); sfondoPosto(); invalidate() }
    protected fun sfondoPosto() { sfondo?.setBounds(0, 0, width, height); davanti?.setBounds(0, 0, width, height) }
    override fun invalidateDrawable(who: Drawable) = invalidate()

    open fun invalidate() { finestra?.pianifica(false) }
    fun postInvalidate() { if (sistema.sulPrincipale()) invalidate() else sistema.principale(0) { invalidate() } }
    fun postInvalidateOnAnimation() = invalidate()

    // --- stato
    var isEnabled = true
        set(v) { if (field != v) { field = v; refreshDrawableState(); invalidate(); onEnabled(v) } }
    protected open fun onEnabled(v: Boolean) {}
    var isPressed = false
        set(v) { if (field != v) { field = v; refreshDrawableState(); premuto(v) } }
    protected open fun premuto(v: Boolean) {}
    var isSelected = false
        set(v) { if (field != v) { field = v; refreshDrawableState(); invalidate(); selezionato(v) } }
    protected open fun selezionato(v: Boolean) {}
    var isActivated = false
        set(v) { if (field != v) { field = v; refreshDrawableState(); invalidate() } }
    var isClickable = false
    var isFocusable = false
    var isFocusableInTouchMode = false
    protected open fun statiExtra(l: MutableList<Int>) {}
    fun stato(): IntArray { val l = ArrayList<Int>(); if (isEnabled) l.add(android.R.attr.state_enabled); if (isPressed) l.add(android.R.attr.state_pressed); if (isSelected) l.add(android.R.attr.state_selected); if (isActivated) l.add(android.R.attr.state_activated); if (isFocused) l.add(android.R.attr.state_focused); statiExtra(l); return l.toIntArray() }
    val drawableState get() = stato()
    fun refreshDrawableState() { val s = stato(); sfondo?.setState(s); davanti?.setState(s); drawableStateChanged(); invalidate() }
    protected open fun drawableStateChanged() {}

    // --- fuoco (scrivere)
    private var suFuoco: OnFocusChangeListener? = null
    fun setOnFocusChangeListener(l: OnFocusChangeListener?) { suFuoco = l }
    var outlineSpotShadowColor = 0xFF000000.toInt()
    var outlineAmbientShadowColor = 0xFF000000.toInt()
    open val isFocused: Boolean get() = finestra?.fuoco === this
    fun hasFocus() = isFocused
    open fun requestFocus(): Boolean { if (!isFocusable && this !is android.widget.EditText) return false; finestra?.daiFuoco(this); return true }
    fun requestFocus(d: Int) = requestFocus()
    open fun clearFocus() { if (isFocused) finestra?.daiFuoco(null) }
    internal open fun fuocoCambiato(f: Boolean) { suFuoco?.onFocusChange(this, f); refreshDrawableState() }
    fun requestRectangleOnScreen(r: Rect, im: Boolean = false) = true

    // --- disegno
    open fun draw(c: Canvas) {
        sfondo?.draw(c)
        if (scrollX != 0 || scrollY != 0) { c.save(); c.translate(-scrollX.toFloat(), -scrollY.toFloat()); onDraw(c); dispatchDraw(c); c.restore() } else { onDraw(c); dispatchDraw(c) }
        davanti?.draw(c)
    }
    protected open fun onDraw(canvas: Canvas) {}
    protected open fun dispatchDraw(canvas: Canvas) {}
    private val contorno = Outline()
    internal fun disegnaIn(c: Canvas) {
        if (visibility != VISIBLE || alpha <= 0f || scaleX == 0f || scaleY == 0f) return
        c.save()
        c.translate(left + translationX, top + translationY)
        if (rotation != 0f || scaleX != 1f || scaleY != 1f) { c.translate(pivotX, pivotY); if (rotation != 0f) c.rotate(rotation); c.scale(scaleX, scaleY); c.translate(-pivotX, -pivotY) }
        if (elevation > 0f && sfondo != null) ombra(c)
        val velo = alpha < 1f
        if (velo) c.saveLayerAlpha(-8f * sistema.density, -8f * sistema.density, width + 8f * sistema.density, height + 8f * sistema.density, (alpha.coerceIn(0f, 1f) * 255).toInt())
        if (clipToOutline) { contorno.setEmpty(); outlineProvider?.getOutline(this, contorno); if (contorno.tipo != 0) { if (contorno.raggio > 0) { val p = Path(); p.addRoundRect(RectF(contorno.r), contorno.raggio, contorno.raggio, Path.Direction.CW); c.clipPath(p) } else c.clipRect(contorno.r) } }
        clipBounds?.let { c.clipRect(it) }
        draw(c)
        if (velo) c.restore()
        c.restore()
    }
    private fun ombra(c: Canvas) {
        contorno.setEmpty(); outlineProvider?.getOutline(this, contorno); if (contorno.tipo == 0) return
        val p = Paint(Paint.ANTI_ALIAS_FLAG); val r = RectF(contorno.r); p.color = 0
        // due ombre morbide, come quelle delle schede Android
        for ((k, a) in listOf(1.0f to 0x28, 0.45f to 0x20)) { p.setShadowLayer(elevation * k, 0f, elevation * k * 0.5f, a shl 24); p.color = 0x01000000; c.drawRoundRect(r, contorno.raggio, contorno.raggio, p) }
    }

    // --- scorrimento
    var scrollX = 0
        set(v) { if (field != v) { val o = field; field = v; onScrollChanged(v, scrollY, o, scrollY); invalidate() } }
    var scrollY = 0
        set(v) { if (field != v) { val o = field; field = v; onScrollChanged(scrollX, v, scrollX, o); invalidate() } }
    private var suScorri: OnScrollChangeListener? = null
    fun setOnScrollChangeListener(l: OnScrollChangeListener?) { suScorri = l }
    protected open fun onScrollChanged(l: Int, t: Int, ol: Int, ot: Int) { suScorri?.onScrollChange(this, l, t, ol, ot) }
    open fun scrollTo(x: Int, y: Int) { scrollX = x; scrollY = y }
    open fun scrollBy(x: Int, y: Int) = scrollTo(scrollX + x, scrollY + y)
    open fun canScrollVertically(d: Int) = false
    open fun canScrollHorizontally(d: Int) = false

    // --- tocco
    private var click: OnClickListener? = null
    private var lungo: OnLongClickListener? = null
    private var tocca: OnTouchListener? = null
    fun setOnClickListener(l: OnClickListener?) { click = l; isClickable = l != null }
    fun setOnLongClickListener(l: OnLongClickListener?) { lungo = l; isLongClickable = l != null }
    fun setOnTouchListener(l: OnTouchListener?) { tocca = l }
    fun setOnKeyListener(l: OnKeyListener?) {}
    fun hasOnClickListeners() = click != null
    open fun performClick(): Boolean { val c = click ?: return false; c.onClick(this); return true }
    open fun callOnClick() = performClick()
    protected fun soloClick() { click?.onClick(this) }
    open fun performLongClick(): Boolean = lungo?.onLongClick(this) ?: false
    fun performHapticFeedback(t: Int): Boolean { sistema.vibra(t == HapticFeedbackConstants.LONG_PRESS); return true }
    fun performHapticFeedback(t: Int, f: Int) = performHapticFeedback(t)
    fun playSoundEffect(i: Int) {}
    open fun dispatchTouchEvent(e: MotionEvent): Boolean { if (isEnabled && tocca?.onTouch(this, e) == true) return true; return onTouchEvent(e) }
    private var timerLungo: Any? = null; private var fattoLungo = false
    open fun onTouchEvent(e: MotionEvent): Boolean {
        val tocco = isClickable || isLongClickable
        if (!isEnabled) { if (isPressed) isPressed = false; return tocco }
        if (!tocco) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                fattoLungo = false
                (sfondo as? RippleDrawable)?.punto(e.x, e.y); (davanti as? RippleDrawable)?.punto(e.x, e.y)
                isPressed = true
                if (isLongClickable) timerLungo = sistema.principale(400) { if (isPressed && performLongClick()) { fattoLungo = true; sistema.vibra(true); isPressed = false } }
            }
            MotionEvent.ACTION_MOVE -> { val s = 8 * sistema.density; if (isPressed && (e.x < -s || e.y < -s || e.x > width + s || e.y > height + s)) { isPressed = false; timerLungo?.let { sistema.annulla(it) } } }
            MotionEvent.ACTION_UP -> { timerLungo?.let { sistema.annulla(it) }; val era = isPressed; isPressed = false; if (era && !fattoLungo) performClick() }
            MotionEvent.ACTION_CANCEL -> { timerLungo?.let { sistema.annulla(it) }; isPressed = false }
        }
        return true
    }

    // --- varie
    private var anim: ViewPropertyAnimator? = null
    fun animate(): ViewPropertyAnimator = anim ?: ViewPropertyAnimator(this).also { anim = it }
    fun clearAnimation() { anim?.cancel() }
    private val mano by lazy { android.os.Handler() }
    fun post(r: Runnable): Boolean = mano.post(r)
    fun postDelayed(r: Runnable, ms: Long): Boolean = mano.postDelayed(r, ms)
    fun postOnAnimation(r: Runnable) { val f = finestra; if (f != null) f.alFotogramma { r.run() } else mano.postDelayed(r, 16) }
    fun removeCallbacks(r: Runnable): Boolean { mano.removeCallbacks(r); return true }
    val handler: android.os.Handler? get() = mano
    private val attacca = ArrayList<OnAttachStateChangeListener>()
    fun addOnAttachStateChangeListener(l: OnAttachStateChangeListener) { attacca.add(l) }
    fun removeOnAttachStateChangeListener(l: OnAttachStateChangeListener) { attacca.remove(l) }
    protected open fun onAttachedToWindow() {}
    protected open fun onDetachedFromWindow() {}
    internal open fun attaccata(w: Window) { finestra = w; onAttachedToWindow(); for (l in attacca.toList()) l.onViewAttachedToWindow(this) }
    internal open fun staccata() { if (finestra == null) return; onDetachedFromWindow(); for (l in attacca.toList()) l.onViewDetachedFromWindow(this); if (isFocused) finestra?.daiFuoco(null); finestra = null }
    val viewTreeObserver: ViewTreeObserver get() = finestra?.osserva ?: (rootView.osservaMio ?: ViewTreeObserver().also { rootView.osservaMio = it })
    internal var osservaMio: ViewTreeObserver? = null
    @Suppress("UNCHECKED_CAST") open fun <T : View?> findViewById(i: Int): T = cerca(i) as T
    internal open fun cerca(i: Int): View? = if (i != NO_ID && i != 0 && id == i) this else null
    fun <T : View?> findViewWithTag(t: Any?): T = cercaSegno(t) as T
    internal open fun cercaSegno(t: Any?): View? = if (t != null && tag == t) this else null
    fun getLocationOnScreen(o: IntArray) { getLocationInWindow(o); finestra?.let { o[0] += it.posX; o[1] += it.posY } }
    fun getLocationInWindow(o: IntArray) {
        var a = 0f; var b = 0f; var v: View? = this
        while (v != null) {
            a = (a - v.pivotX) * v.scaleX + v.pivotX + v.left + v.translationX; b = (b - v.pivotY) * v.scaleY + v.pivotY + v.top + v.translationY
            v = v.parent as? View; if (v != null) { a -= v.scrollX; b -= v.scrollY }
        }
        o[0] = kotlin.math.round(a).toInt(); o[1] = kotlin.math.round(b).toInt()
    }
    fun getGlobalVisibleRect(r: Rect): Boolean { val o = IntArray(2); getLocationOnScreen(o); r.set(o[0], o[1], o[0] + width, o[1] + height); if (!isShown) return false
        var v = parent as? View; while (v != null) { v.getLocationOnScreen(o); r.set(maxOf(r.left, o[0]), maxOf(r.top, o[1]), minOf(r.right, o[0] + v.width), minOf(r.bottom, o[1] + v.height)); if (r.left >= r.right || r.top >= r.bottom) { r.set(0, 0, 0, 0); return false }; v = v.parent as? View }
        return true }
    fun getLocalVisibleRect(r: Rect): Boolean { r.set(0, 0, width, height); return isShown }
    fun getHitRect(r: Rect) = r.set(left, top, right, bottom)
    fun getWindowVisibleDisplayFrame(r: Rect) = r.set(0, 0, sistema.larghezza, sistema.altezza - (finestra?.tastiera ?: 0))
    fun bringToFront() { (parent as? ViewGroup)?.let { it.figli.remove(this); it.figli.add(this); it.requestLayout(); it.invalidate() } }
    val rootWindowInsets: WindowInsets? get() = finestra?.insets()
    internal var suBordi: ((View, WindowInsets) -> WindowInsets)? = null
    fun setOnApplyWindowInsetsListener(l: OnApplyWindowInsetsListener?) { suBordi = l?.let { q -> { v, i -> q.onApplyWindowInsets(v, i) } } }
    internal var suTastiera: androidx.core.view.WindowInsetsAnimationCompat.Callback? = null
    fun requestApplyInsets() { finestra?.chiediBordi() }
    open fun dispatchApplyWindowInsets(i: WindowInsets): WindowInsets { suBordi?.let { return it(this, i) }; return onApplyWindowInsets(i) }
    open fun onApplyWindowInsets(i: WindowInsets) = i
    fun startAnimation(a: Any?) {}
    val display: Display? get() = Display()
    fun setAccessibilityDelegate(a: Any?) {}
    fun announceForAccessibility(t: CharSequence) {}
    open fun onConfigurationChanged(c: android.content.res.Configuration?) {}
}

class ViewTreeObserver {
    fun interface OnPreDrawListener { fun onPreDraw(): Boolean }
    fun interface OnGlobalLayoutListener { fun onGlobalLayout() }
    fun interface OnScrollChangedListener { fun onScrollChanged() }
    internal val pre = ArrayList<OnPreDrawListener>(); internal val glob = ArrayList<OnGlobalLayoutListener>()
    val isAlive = true
    fun addOnPreDrawListener(l: OnPreDrawListener) { pre.add(l) }
    fun removeOnPreDrawListener(l: OnPreDrawListener) { pre.remove(l) }
    fun addOnGlobalLayoutListener(l: OnGlobalLayoutListener) { glob.add(l) }
    fun removeOnGlobalLayoutListener(l: OnGlobalLayoutListener) { glob.remove(l) }
    fun addOnScrollChangedListener(l: OnScrollChangedListener) {}
}

open class ViewGroup(c: Context, a: AttributeSet? = null, d: Int = 0) : View(c, a, d), ViewParent {
    open class LayoutParams(var width: Int, var height: Int) { constructor(p: LayoutParams) : this(p.width, p.height)
        companion object { const val MATCH_PARENT = -1; const val WRAP_CONTENT = -2; const val FILL_PARENT = -1 } }
    open class MarginLayoutParams(w: Int, h: Int) : LayoutParams(w, h) {
        constructor(p: LayoutParams) : this(p.width, p.height) { if (p is MarginLayoutParams) setMargins(p.leftMargin, p.topMargin, p.rightMargin, p.bottomMargin) }
        var leftMargin = 0; var topMargin = 0; var rightMargin = 0; var bottomMargin = 0
        var marginStart: Int get() = leftMargin; set(v) { leftMargin = v }
        var marginEnd: Int get() = rightMargin; set(v) { rightMargin = v }
        fun setMargins(l: Int, t: Int, r: Int, b: Int) { leftMargin = l; topMargin = t; rightMargin = r; bottomMargin = b }
        fun setMarginsRelative(l: Int, t: Int, r: Int, b: Int) = setMargins(l, t, r, b)
    }
    internal val figli = ArrayList<View>()
    val childCount get() = figli.size
    fun getChildAt(i: Int): View = figli.getOrNull(i) ?: fantasma
    private val fantasma: View get() = throw IndexOutOfBoundsException("figlio")
    fun indexOfChild(v: View?) = figli.indexOf(v)
    var clipChildren = true
    var clipToPadding = true
    var layoutTransition: Any? = null
    var isMotionEventSplittingEnabled = true
    var descendantFocusability = 0
    open fun generateDefaultLayoutParams(): LayoutParams = LayoutParams(-2, -2)
    open fun adatta(p: LayoutParams): LayoutParams = p
    open fun daXml(a: AttributeSet, r: android.content.res.Resources): LayoutParams = MarginLayoutParams(0, 0).also { leggi(it, a, r) }
    protected fun leggi(p: MarginLayoutParams, a: AttributeSet, r: android.content.res.Resources) {
        fun m(k: String) = a["android:$k"]?.let { dim(it, r) }
        p.width = m("layout_width") ?: -2; p.height = m("layout_height") ?: -2
        m("layout_margin")?.let { p.setMargins(it, it, it, it) }
        m("layout_marginLeft")?.let { p.leftMargin = it }; m("layout_marginStart")?.let { p.leftMargin = it }; m("layout_marginTop")?.let { p.topMargin = it }; m("layout_marginRight")?.let { p.rightMargin = it }; m("layout_marginEnd")?.let { p.rightMargin = it }; m("layout_marginBottom")?.let { p.bottomMargin = it }
    }
    private fun dim(v: String, r: android.content.res.Resources) = when (v) { "match_parent", "fill_parent" -> -1; "wrap_content" -> -2; else -> r.pixel(v) }
    fun addView(v: View) = addView(v, -1)
    fun addView(v: View, i: Int) = addView(v, i, v.lp ?: generateDefaultLayoutParams())
    fun addView(v: View, p: LayoutParams) = addView(v, -1, p)
    fun addView(v: View, w: Int, h: Int) = addView(v, -1, generateDefaultLayoutParams().apply { width = w; height = h })
    open fun addView(v: View, i: Int, p: LayoutParams) {
        check(v.parent == null) { "The specified child already has a parent. You must call removeView() on the child's parent first." }
        v.layoutParams = adatta(p); if (i < 0 || i > figli.size) figli.add(v) else figli.add(i, v); v.parent = this
        finestra?.let { v.attaccata(it) }
        onViewAdded(v); requestLayout(); invalidate()
    }
    protected open fun onViewAdded(v: View) {}
    protected open fun onViewRemoved(v: View) {}
    open fun removeView(v: View?) { if (v != null && figli.remove(v)) togli(v) }
    fun removeViewAt(i: Int) { togli(figli.removeAt(i)) }
    private fun togli(v: View) { if (toccata === v) toccata = null; v.staccata(); v.parent = null; onViewRemoved(v); requestLayout(); invalidate() }
    fun removeViews(s: Int, n: Int) { repeat(n) { removeViewAt(s) } }
    open fun removeAllViews() { val l = figli.toList(); figli.clear(); for (v in l) togli(v) }
    override fun attaccata(w: Window) { super.attaccata(w); for (v in figli.toList()) v.attaccata(w) }
    override fun staccata() { for (v in figli.toList()) v.staccata(); super.staccata() }
    override fun cambiataVista() { for (v in figli) v.cambiataVista() }
    override fun cerca(i: Int): View? { if (i == NO_ID || i == 0) return null; if (id == i) return this; for (v in figli) v.cerca(i)?.let { return it }; return null }
    override fun cercaSegno(t: Any?): View? { super.cercaSegno(t)?.let { return it }; for (v in figli) v.cercaSegno(t)?.let { return it }; return null }
    override fun dispatchDraw(canvas: Canvas) { val taglia = clipChildren && figli.isNotEmpty() && serveTaglio(); if (taglia) { canvas.save(); canvas.clipRect(scrollX, scrollY, scrollX + width, scrollY + height) }; for (v in figli.toTypedArray()) disegnaFiglio(canvas, v); if (taglia) canvas.restore() }
    protected open fun disegnaFiglio(c: Canvas, v: View) { v.disegnaIn(c) }
    private fun serveTaglio(): Boolean { for (v in figli) if (v.visibility == VISIBLE && (v.left < 0 || v.top < 0 || v.right > width || v.bottom > height || v.scaleX > 1f || v.scaleY > 1f || v.translationX != 0f || v.translationY != 0f || v.rotation != 0f || scrollX != 0 || scrollY != 0)) return true; return false }
    override fun dispatchApplyWindowInsets(i: WindowInsets): WindowInsets { val r = super.dispatchApplyWindowInsets(i); for (v in figli.toList()) v.dispatchApplyWindowInsets(r); return r }

    protected fun spec(padre: Int, pad: Int, d: Int): Int {
        val m = MeasureSpec.getMode(padre); val s = maxOf(0, MeasureSpec.getSize(padre) - pad)
        return when {
            d >= 0 -> MeasureSpec.makeMeasureSpec(d, MeasureSpec.EXACTLY)
            d == -1 -> when (m) { MeasureSpec.EXACTLY -> MeasureSpec.makeMeasureSpec(s, MeasureSpec.EXACTLY); MeasureSpec.AT_MOST -> MeasureSpec.makeMeasureSpec(s, MeasureSpec.AT_MOST); else -> MeasureSpec.makeMeasureSpec(s, MeasureSpec.UNSPECIFIED) }
            else -> when (m) { MeasureSpec.UNSPECIFIED -> MeasureSpec.makeMeasureSpec(s, MeasureSpec.UNSPECIFIED); else -> MeasureSpec.makeMeasureSpec(s, MeasureSpec.AT_MOST) }
        }
    }
    protected fun misura(v: View, w: Int, uw: Int, h: Int, uh: Int) {
        val p = v.layoutParams as MarginLayoutParams
        v.measure(spec(w, paddingLeft + paddingRight + p.leftMargin + p.rightMargin + uw, p.width), spec(h, paddingTop + paddingBottom + p.topMargin + p.bottomMargin + uh, p.height))
    }

    // --- tocco: il dito resta alla vista che l'ha preso, salvo che un contenitore (es. lo scorrimento) lo voglia
    private var toccata: View? = null; private var vietato = false
    override fun requestDisallowInterceptTouchEvent(b: Boolean) { vietato = b; parent?.requestDisallowInterceptTouchEvent(b) }
    open fun onInterceptTouchEvent(e: MotionEvent) = false
    private fun sotto(v: View, e: MotionEvent, i: Int): Boolean { val q = MotionEvent(e.action, floatArrayOf(e.getX(i)), floatArrayOf(e.getY(i)), intArrayOf(0), 0f, 0f, 0).dentro(v); return q.x >= 0 && q.y >= 0 && q.x < v.width && q.y < v.height }
    private fun scorso(e: MotionEvent) = if (scrollX == 0 && scrollY == 0) e else MotionEvent(e.action, FloatArray(e.xs.size) { e.xs[it] + scrollX }, FloatArray(e.ys.size) { e.ys[it] + scrollY }, e.ids, e.rawX, e.rawY, e.eventTime)
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        val a = e.actionMasked
        if (a == MotionEvent.ACTION_DOWN) { toccata = null; vietato = false }
        var prende = false
        if (a == MotionEvent.ACTION_DOWN || toccata != null) { if (!vietato || a == MotionEvent.ACTION_DOWN) prende = onInterceptTouchEvent(e) } else prende = true
        val s = scorso(e)
        if (a == MotionEvent.ACTION_DOWN && !prende) {
            for (i in figli.indices.reversed()) { val v = figli.getOrNull(i) ?: continue
                if (v.visibility != VISIBLE || !sotto(v, s, 0)) continue
                if (v.dispatchTouchEvent(s.dentro(v))) { toccata = v; return true } }
            return super.dispatchTouchEvent(e)
        }
        val t = toccata ?: return super.dispatchTouchEvent(e)
        if (prende) { t.dispatchTouchEvent(s.altra(MotionEvent.ACTION_CANCEL).dentro(t)); toccata = null; return true }
        val r = t.dispatchTouchEvent(s.dentro(t))
        if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) toccata = null
        return r
    }
    fun setOnHierarchyChangeListener(l: Any?) {}
    override fun requestLayout() { super<View>.requestLayout() }
    val children: Sequence<View> get() = figli.toList().asSequence()
}

class WindowInsets(val barre: IntArray, val tastiera: Int, val tagli: IntArray = barre) { // tagli: foro della fotocamera, resta anche con le barre nascoste
    object Type { const val IME = 8; fun statusBars() = 1; fun navigationBars() = 2; fun systemBars() = 7; fun ime() = 8; fun displayCutout() = 128; fun systemGestures() = 16; fun tappableElement() = 64 }
    fun getInsets(t: Int): androidx.core.graphics.Insets {
        var l = 0; var s = 0; var r = 0; var g = 0
        if (t and 1 != 0) s = maxOf(s, barre[1]); if (t and 2 != 0) g = maxOf(g, barre[3]); if (t and 2 != 0) { l = maxOf(l, barre[0]); r = maxOf(r, barre[2]) }; if (t and 128 != 0) { l = maxOf(l, tagli[0]); r = maxOf(r, tagli[2]); s = maxOf(s, tagli[1]) }; if (t and 8 != 0) g = maxOf(g, tastiera)
        return androidx.core.graphics.Insets.of(l, s, r, g)
    }
    fun isVisible(t: Int) = if (t and 8 != 0) tastiera > 0 else barre[1] > 0
    val displayCutout: Any? get() = null
}

class Display(val superficie: Surface? = null, val larga: Int = 0, val alta: Int = 0) { companion object { const val DEFAULT_DISPLAY = 0 }; class Mode { val physicalWidth get() = minOf(sistema.larghezza, sistema.altezza); val physicalHeight get() = maxOf(sistema.larghezza, sistema.altezza) }; val mode get() = Mode(); val rotation: Int get() = if (sistema.larghezza > sistema.altezza) 1 else 0; fun getRealSize(p: Point) { p.x = sistema.larghezza; p.y = sistema.altezza }; fun getRealMetrics(m: android.util.DisplayMetrics) { m.density = sistema.density; m.widthPixels = sistema.larghezza; m.heightPixels = sistema.altezza }; val refreshRate get() = 60f }
class WindowMetrics { val bounds get() = Rect(0, 0, sistema.larghezza, sistema.altezza) }
class WindowManager {
    val defaultDisplay = Display()
    val currentWindowMetrics get() = WindowMetrics()
    private val aggiunte = HashMap<View, Window>()
    fun addView(v: View, p: ViewGroup.LayoutParams) { val w = Window(v.context, false); w.attributes = p as LayoutParams; w.metti(v); aggiunte[v] = w; w.apri() }
    fun removeView(v: View) { aggiunte.remove(v)?.chiudi() }
    fun updateViewLayout(v: View, p: ViewGroup.LayoutParams) { aggiunte[v]?.attributes = p as LayoutParams }
    class LayoutParams(w: Int = -1, h: Int = -1) : ViewGroup.MarginLayoutParams(w, h) {
        constructor(w: Int, h: Int, t: Int, f: Int, fmt: Int) : this(w, h) { type = t; flags = f }
        var type = 0; var flags = FLAG_DIM_BEHIND; var dimAmount = 0.6f; var gravity = Gravity.CENTER; var x = 0; var y = 0; var softInputMode = 0; var layoutInDisplayCutoutMode = 0; var screenBrightness = -1f; var token: Any? = null; var alpha = 1f; var windowAnimations = 0; var format = 0
        companion object { const val MATCH_PARENT = -1; const val WRAP_CONTENT = -2; const val FLAG_DIM_BEHIND = 2; const val FLAG_NOT_FOCUSABLE = 8; const val FLAG_NOT_TOUCHABLE = 16; const val FLAG_KEEP_SCREEN_ON = 128; const val FLAG_LAYOUT_NO_LIMITS = 512; const val FLAG_LAYOUT_IN_SCREEN = 256; const val FLAG_SECURE = 8192; const val FLAG_NOT_TOUCH_MODAL = 32; const val FLAG_FULLSCREEN = 1024; const val FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS = Int.MIN_VALUE
            const val SOFT_INPUT_ADJUST_RESIZE = 16; const val SOFT_INPUT_ADJUST_PAN = 32; const val SOFT_INPUT_ADJUST_NOTHING = 48; const val SOFT_INPUT_STATE_VISIBLE = 4; const val SOFT_INPUT_STATE_ALWAYS_VISIBLE = 5; const val SOFT_INPUT_STATE_HIDDEN = 2; const val LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES = 1; const val LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT = 0; const val LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS = 3
            const val TYPE_APPLICATION_OVERLAY = 2038; const val TYPE_APPLICATION_PANEL = 1000 }
    }
}

open class ContextThemeWrapper(c: Context, val stile: Int) : android.content.ContextWrapper(c)

// ---------------------------------------------------------------------------------------------------------
// Finestra: misura, disegna e riceve i tocchi. La più in basso è la schermata; sopra ci sono dialoghi e fogli.
class Window(val context: Context, val principale: Boolean) {
    companion object { const val FEATURE_NO_TITLE = 1; val aperte = ArrayList<Window>() }
    var dialogo: android.app.Dialog? = null
    var galleggia = true
    var foglio = false
    var larghezzaMinima = 0f // parte dello schermo (finestre di dialogo)
    var avviso = false // avviso a comparsa: non prende i tocchi
    var daSopra = false; var fuori: (() -> Unit)? = null
    private var vera: pb.ponte.Finestra? = null
    val nativa: pb.ponte.Finestra? get() = vera
    internal val osserva = ViewTreeObserver()
    internal var fuoco: View? = null
    internal var posX = 0; internal var posY = 0
    var tastiera = 0
    var statusBarColor = 0; var navigationBarColor = 0
    var isStatusBarContrastEnforced = false; var isNavigationBarContrastEnforced = false
    val decorView: View get() = decor
    val decor = object : android.widget.FrameLayout(context) {
        override fun dispatchApplyWindowInsets(i: WindowInsets) = super.dispatchApplyWindowInsets(i)
    }.apply { id = android.R.id.content }
    var attributes: WindowManager.LayoutParams = WindowManager.LayoutParams().apply { if (principale) flags = 0 else { width = -2; height = -2 } }
        set(v) { field = v; decor.requestLayout(); pianifica(true) }
    val context2 get() = context
    fun peekDecorView(): View = decor
    fun setLayout(w: Int, h: Int) { attributes.width = w; attributes.height = h; pianifica(true) }
    fun setGravity(g: Int) { attributes.gravity = g; pianifica(true) }
    fun setBackgroundDrawable(d: Drawable?) { decor.background = d }
    fun setBackgroundDrawableResource(r: Int) { decor.background = context.resources.getDrawable(r) ?: ColorDrawable(0) }
    fun setDimAmount(f: Float) { attributes.dimAmount = f; pianifica(false) }
    fun addFlags(f: Int) { attributes.flags = attributes.flags or f; if (f and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0) sistema.schermoAcceso(true); pianifica(false) }
    fun clearFlags(f: Int) { attributes.flags = attributes.flags and f.inv(); if (f and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0) sistema.schermoAcceso(false); pianifica(false) }
    fun setFlags(f: Int, m: Int) { attributes.flags = (attributes.flags and m.inv()) or (f and m); pianifica(false) }
    fun setFormat(f: Int) {}
    fun setWindowAnimations(a: Int) {}
    fun setSoftInputMode(m: Int) { attributes.softInputMode = m }
    fun setDecorFitsSystemWindows(b: Boolean) {}
    val insetsController: Any? get() = null
    fun requestFeature(f: Int) = true
    fun <T : View?> findViewById(i: Int): T = decor.findViewById(i)

    fun metti(v: View) { decor.removeAllViews(); val p = v.lp; decor.addView(v, if (p is android.widget.FrameLayout.LayoutParams) p else android.widget.FrameLayout.LayoutParams(p?.width ?: -1, p?.height ?: (if (principale || !galleggia) -1 else -2))) }
    fun apri() { if (vera != null) return; aperte.add(this); vera = sistema.apri(this); decor.attaccata(this); bordiDaDare = true; pianifica(true) }
    fun chiudi() { val f = vera ?: return; decor.staccata(); aperte.remove(this); vera = null; f.chiudi(); aperte.lastOrNull()?.pianifica(false) }

    // --- un giro per fotogramma
    private var inAttesa = false; private var layoutDaFare = true; private var bordiDaDare = true
    private var prossimi = ArrayList<() -> Unit>()
    internal fun pianifica(layout: Boolean) { if (layout) layoutDaFare = true; if (inAttesa || vera == null) return; if (!sistema.sulPrincipale()) { sistema.principale(0) { pianifica(layout) }; return }; inAttesa = true; vera!!.fotogramma { giro() } }
    internal fun alFotogramma(f: () -> Unit) { prossimi.add(f); pianifica(false) }
    fun chiediBordi() { bordiDaDare = true; pianifica(true) }
    internal fun insets(): WindowInsets { val b = sistema.bordi
        return if (principale || !galleggia || foglio) WindowInsets(if (barreVia) intArrayOf(0, 0, 0, 0) else b, tastiera, b) else WindowInsets(intArrayOf(0, 0, 0, 0), tastiera) }
    var barreVia = false
        set(v) { if (field != v) { field = v; sistema.barreNascoste(v); chiediBordi() } }
    private fun giro() {
        inAttesa = false
        val f = vera ?: return
        val l = prossimi; prossimi = ArrayList(); for (x in l) x()
        android.animation.Orologio.batti()
        posa()
        for (p in osserva.pre.toList()) p.onPreDraw()
        if (layoutDaFare) posa()
        f.ridisegna()
    }
    fun posa() {
        if (bordiDaDare) { bordiDaDare = false; decor.dispatchApplyWindowInsets(insets()) }
        var giri = 0
        while (layoutDaFare && giri++ < 3) {
            layoutDaFare = false
            val W = sistema.larghezza; val H = sistema.altezza
            val a = attributes
            if (principale || (!galleggia && !foglio)) { posX = 0; posY = 0; decor.measure(View.MeasureSpec.makeMeasureSpec(W, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(H, View.MeasureSpec.EXACTLY)); decor.layout(0, 0, W, H) }
            else {
                val b = sistema.bordi
                val disp = H - b[1] - maxOf(b[3], tastiera)
                fun s(d: Int, tot: Int) = if (d >= 0) View.MeasureSpec.makeMeasureSpec(minOf(d, tot), View.MeasureSpec.EXACTLY) else if (d == -1) View.MeasureSpec.makeMeasureSpec(tot, View.MeasureSpec.EXACTLY) else View.MeasureSpec.makeMeasureSpec(tot, View.MeasureSpec.AT_MOST)
                decor.measure(s(a.width, W), s(a.height, if (a.height == -1) H else disp))
                if (larghezzaMinima > 0 && a.width == -2) decor.measure(View.MeasureSpec.makeMeasureSpec((W * (if (W > H) 0.65f else larghezzaMinima)).toInt(), View.MeasureSpec.EXACTLY), s(a.height, disp))
                val w = decor.measuredWidth; val h = decor.measuredHeight
                posX = when (Gravity.orizz(a.gravity)) { Gravity.LEFT -> a.x; Gravity.RIGHT -> W - w - a.x; else -> (W - w) / 2 + a.x }
                posY = when (Gravity.vert(a.gravity)) { Gravity.TOP -> b[1] + a.y; Gravity.BOTTOM -> H - maxOf(b[3], tastiera) - h - a.y; else -> b[1] + (disp - h) / 2 + a.y }
                if (a.height == -1) posY = 0
                decor.layout(0, 0, w, h)
            }
            for (x in osserva.glob.toList()) x.onGlobalLayout()
        }
    }
    fun disegna(c: Canvas) {
        val a = attributes
        if (!principale && a.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND != 0 && a.dimAmount > 0) c.drawColor((a.dimAmount * 255).toInt().coerceIn(0, 255) shl 24)
        c.save(); c.translate(posX.toFloat(), posY.toFloat()); decor.disegnaIn(c); c.restore()
    }
    // tocco in coordinate dello schermo
    private var dentro = false
    fun tocco(e: MotionEvent): Boolean {
        val q = MotionEvent(e.action, FloatArray(e.xs.size) { e.xs[it] - posX }, FloatArray(e.ys.size) { e.ys[it] - posY }, e.ids, e.rawX, e.rawY, e.eventTime)
        if (e.actionMasked == MotionEvent.ACTION_DOWN) { dentro = q.x >= 0 && q.y >= 0 && q.x < decor.width && q.y < decor.height
            val f = fuoco; if (f != null && dentro && principale.not()) {} }
        if (!dentro) { if (e.actionMasked == MotionEvent.ACTION_UP && !principale) { dialogo?.toccoFuori(); fuori?.invoke() }; return true }
        decor.dispatchTouchEvent(q)
        return true
    }
    internal fun daiFuoco(v: View?) { if (fuoco === v) return; val o = fuoco; fuoco = v; o?.fuocoCambiato(false); v?.fuocoCambiato(true) }
    // la tastiera sale o scende
    fun tastieraAlta(h: Int, durata: Long) {
        if (h == tastiera) return
        val prima = tastiera; tastiera = h
        val a = androidx.core.view.WindowInsetsAnimationCompat(WindowInsets.Type.IME, null, durata)
        val cb = ArrayList<Pair<View, androidx.core.view.WindowInsetsAnimationCompat.Callback>>()
        fun cerca(v: View) { v.suTastiera?.let { cb.add(v to it) }; if (v is ViewGroup) for (x in v.figli) cerca(x) }
        cerca(decor)
        for ((_, x) in cb) x.onPrepare(a)
        chiediBordi()
        if (cb.isEmpty()) return
        android.animation.ValueAnimator.ofFloat(prima.toFloat(), h.toFloat()).apply { duration = maxOf(1, durata); addUpdateListener { u ->
            val i = androidx.core.view.WindowInsetsCompat(WindowInsets(sistema.bordi, (u.animatedValue as Float).toInt())); a.fraction = u.animatedFraction
            for ((_, x) in cb) x.onProgress(i, mutableListOf(a)) }
            addListener(object : android.animation.AnimatorListenerAdapter() { override fun onAnimationEnd(animation: android.animation.Animator) { for ((_, x) in cb) x.onEnd(a) } }); start() }
    }
}

// Superficie per il video (fotocamera): un buco nella schermata, sotto c'è il video vero
class Surface(val dati: Any?) { val isValid get() = dati != null; fun release() {}
    fun lockHardwareCanvas(): Canvas = Canvas(Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)); fun unlockCanvasAndPost(c: Canvas) { pb.ponte.sistema.altro("fotogramma_nero", dati) }
    companion object { const val ROTATION_0 = 0; const val ROTATION_90 = 1; const val ROTATION_180 = 2; const val ROTATION_270 = 3 } }
interface SurfaceHolder { val surface: Surface; fun addCallback(c: Callback); fun removeCallback(c: Callback); fun setFixedSize(w: Int, h: Int); fun setFormat(f: Int); fun setKeepScreenOn(b: Boolean) {}
    interface Callback { fun surfaceCreated(holder: SurfaceHolder); fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int); fun surfaceDestroyed(holder: SurfaceHolder) } }

open class SurfaceView(c: Context, a: AttributeSet? = null) : VistaNativa(c, a, "video") {
    private val cb = ArrayList<SurfaceHolder.Callback>(); private var su: Surface? = null; private var fw = 0; private var fh = 0
    val holder: SurfaceHolder = object : SurfaceHolder {
        override val surface get() = su ?: Surface(null)
        override fun addCallback(c: SurfaceHolder.Callback) { cb.add(c); if (su != null) { c.surfaceCreated(this); c.surfaceChanged(this, 0, width, height) } }
        override fun removeCallback(c: SurfaceHolder.Callback) { cb.remove(c) }
        override fun setFixedSize(w: Int, h: Int) { fw = w; fh = h }
        override fun setFormat(f: Int) {}
    }
    fun setZOrderMediaOverlay(b: Boolean) {}
    fun setZOrderOnTop(b: Boolean) {}
    fun setSecure(b: Boolean) {}
    private var uw = 0; private var uh = 0
    override fun nativaPronta(n: pb.ponte.Nativa) { su = Surface(n); for (c in cb.toList()) c.surfaceCreated(holder); uw = 0 }
    override fun nativaVia() { if (su != null) { for (c in cb.toList()) c.surfaceDestroyed(holder); su = null } }
    override fun nativaMossa(w: Int, h: Int) { if (su != null && w > 0 && h > 0 && (w != uw || h != uh)) { uw = w; uh = h; for (c in cb.toList()) c.surfaceChanged(holder, 0, w, h) } }
    override fun draw(c: Canvas) { c.save(); c.clipRect(0, 0, width, height); c.tela.clear(); c.restore() }
}
class TextureView(c: Context, a: AttributeSet? = null) : View(c, a)

// Vista che sotto ha un pezzo vero dell'iPhone (testo da scrivere, pagina web, video)
abstract class VistaNativa(c: Context, a: AttributeSet?, val tipo: String) : View(c, a) {
    var nativa: pb.ponte.Nativa? = null
        private set
    protected open fun serve() = isShown && width > 0 && height > 0
    private val guarda = ViewTreeObserver.OnPreDrawListener { aggiorna(); true }
    private var tana: ViewTreeObserver? = null
    protected open fun nativaPronta(n: pb.ponte.Nativa) {}
    protected open fun nativaVia() {}
    protected open fun nativaMossa(w: Int, h: Int) {}
    private val o = IntArray(2)
    open fun opacita(): Float { var f = 1f; var v: View? = this; while (v != null) { f *= v.alpha; v = v.parent as? View }; return f }
    fun aggiorna() {
        val w = finestra?.nativa ?: return
        if (serve() && nativa == null) { nativa = w.nativa(tipo, this); nativaPronta(nativa!!) }
        val n = nativa ?: return
        getLocationOnScreen(o)
        n.posizione(o[0], o[1], width, height, opacita(), serve())
        if (serve()) nativaMossa(width, height) else if (tipo == "video") { nativaVia(); n.via(); nativa = null }
    }
    // pagina senza finestra (fonti web della diretta): la vista vera la dà il motore
    fun daFuori(n: pb.ponte.Nativa?) { nativa = n; if (n != null) nativaPronta(n) }
    protected fun creaSubito() { val w = finestra?.nativa ?: return; if (nativa == null) { nativa = w.nativa(tipo, this); nativaPronta(nativa!!) } }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); tana = finestra!!.osserva; tana!!.addOnPreDrawListener(guarda) }
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); tana?.removeOnPreDrawListener(guarda); nativaVia(); nativa?.via(); nativa = null }
}

class OrientationHelper
abstract class OrientationEventListener(val c: Context, rate: Int = 0) { companion object { const val ORIENTATION_UNKNOWN = -1 }; abstract fun onOrientationChanged(o: Int); fun enable() { sistema.altro("orienta", { g: Int -> onOrientationChanged(g) }) }; fun disable() { sistema.altro("orienta", null) }; fun canDetectOrientation() = true }

interface MenuItem { var isCheckable: Boolean; val itemId: Int; var title: CharSequence?; var isChecked: Boolean; var isEnabled: Boolean; var isVisible: Boolean; fun setIcon(i: Int): MenuItem; fun setOnMenuItemClickListener(l: OnMenuItemClickListener?): MenuItem
    var icon: Drawable?
    fun interface OnMenuItemClickListener { fun onMenuItemClick(i: MenuItem): Boolean } }
class Voce(override val itemId: Int, override var title: CharSequence?) : MenuItem { override var isCheckable = false; override var isChecked = false; override var isEnabled = true; override var isVisible = true; override var icon: Drawable? = null; var click: MenuItem.OnMenuItemClickListener? = null
    override fun setIcon(i: Int): MenuItem = this; override fun setOnMenuItemClickListener(l: MenuItem.OnMenuItemClickListener?): MenuItem { click = l; return this } }
class Menu { val voci = ArrayList<Voce>(); fun add(t: CharSequence) = add(0, voci.size, 0, t); fun add(g: Int, id: Int, o: Int, t: CharSequence): MenuItem = Voce(id, t).also { voci.add(it) }; fun size() = voci.size; fun getItem(i: Int): MenuItem = voci[i]; fun findItem(id: Int): MenuItem? = voci.firstOrNull { it.itemId == id }; fun clear() = voci.clear(); companion object { const val NONE = 0 } }

// ---------------------------------------------------------------------------------------------------------
class LayoutInflater(val context: Context) {
    interface Factory2 { fun onCreateView(parent: View?, name: String, context: Context, attrs: AttributeSet): View?; fun onCreateView(name: String, context: Context, attrs: AttributeSet): View? }
    var factory2: Factory2? = null
    companion object { fun from(c: Context) = (c as? android.app.Activity)?.layoutInflater ?: LayoutInflater(c)
        // viste scritte da noi nell'app (es. AspectFrame): su iPhone vanno elencate
        val nostre = HashMap<String, (Context, AttributeSet) -> View>() }
    fun createView(c: Context, n: String, p: String?, a: AttributeSet): View? = nuova(n, a)
    fun inflate(id: Int, root: ViewGroup?): View = inflate(id, root, root != null)
    fun inflate(id: Int, root: ViewGroup?, attacca: Boolean): View {
        val v = crea(context.resources.nodo(id), root)
        if (root != null && attacca) { root.addView(v, v.lp ?: root.generateDefaultLayoutParams()); return root }
        return v
    }
    private fun attributi(n: pb.ponte.Nodo): Map<String, String> { val s = n["style"]; return if (s != null) context.resources.stile(s.removePrefix("@style/")) + n.attr else n.attr }
    private fun crea(n: pb.ponte.Nodo, padre: ViewGroup?): View {
        if (n.nome == "include") {
            val v = crea(context.resources.nodo(context.resources.id(n["layout"]!!)), padre)
            val a = AttributeSet(n.attr)
            n["android:id"]?.let { v.id = context.resources.id(it) }
            if (n["android:layout_width"] != null && padre != null) v.layoutParams = padre.daXml(a, context.resources)
            n["android:visibility"]?.let { v.visibility = vis(it) }
            return v
        }
        val a = AttributeSet(attributi(n))
        val v = factory2?.onCreateView(padre, n.nome, context, a) ?: nuova(n.nome, a)
        applica(v, a, context.resources)
        if (padre != null) v.layoutParams = padre.daXml(a, context.resources)
        else { fun d(k: String) = when (val q = a["android:$k"]) { null, "wrap_content" -> -2; "match_parent" -> -1; else -> context.resources.pixel(q) }
            v.layoutParams = ViewGroup.LayoutParams(d("layout_width"), d("layout_height")) }
        if (v is ViewGroup) for (f in n.figli) { val c = crea(f, v); v.addView(c) }
        return v
    }
    private fun vis(s: String) = when (s) { "gone" -> View.GONE; "invisible" -> View.INVISIBLE; else -> View.VISIBLE }
    private fun nuova(n: String, a: AttributeSet): View = when (n) {
        "View" -> View(context, a); "TextView" -> android.widget.TextView(context, a); "ImageView" -> android.widget.ImageView(context, a); "ImageButton" -> android.widget.ImageButton(context, a); "LinearLayout" -> android.widget.LinearLayout(context, a); "FrameLayout" -> android.widget.FrameLayout(context, a)
        "ScrollView" -> android.widget.ScrollView(context, a); "HorizontalScrollView" -> android.widget.HorizontalScrollView(context, a); "RadioGroup" -> android.widget.RadioGroup(context, a); "RadioButton" -> android.widget.RadioButton(context, a); "EditText" -> android.widget.EditText(context, a)
        "Space" -> android.widget.Space(context, a); "SurfaceView" -> SurfaceView(context, a); "WebView" -> android.webkit.WebView(context, a); "GridLayout" -> android.widget.GridLayout(context, a); "ProgressBar" -> android.widget.ProgressBar(context, a); "CheckBox" -> android.widget.CheckBox(context, a); "Button" -> android.widget.Button(context, a)
        "com.google.android.material.button.MaterialButton" -> com.google.android.material.button.MaterialButton(context, a); "com.google.android.material.button.MaterialButtonToggleGroup" -> com.google.android.material.button.MaterialButtonToggleGroup(context, a)
        "com.google.android.material.materialswitch.MaterialSwitch" -> com.google.android.material.materialswitch.MaterialSwitch(context, a)
        "com.google.android.material.bottomnavigation.BottomNavigationView" -> com.google.android.material.navigation.NavigationBarView(context, a, false)
        "com.google.android.material.navigationrail.NavigationRailView" -> com.google.android.material.navigation.NavigationBarView(context, a, true)
        else -> nostre[n.substringAfterLast('.')]?.invoke(context, a) ?: throw IllegalStateException("vista sconosciuta: $n")
    }
    private fun applica(v: View, a: AttributeSet, r: android.content.res.Resources) {
        fun m(k: String) = a["android:$k"]?.let { r.pixel(it) }
        a["android:id"]?.let { v.id = r.id(it) }
        if (a["android:background"] != null && v !is com.google.android.material.button.MaterialButton) v.background = r.sfondo(a["android:background"]!!)
        val p = m("padding")
        // su Android «padding» vince su quelli dei singoli lati (non su inizio e fine)
        val po = p ?: m("paddingHorizontal"); val pv = p ?: m("paddingVertical")
        val l = m("paddingStart") ?: po ?: m("paddingLeft"); val t = pv ?: m("paddingTop"); val d = m("paddingEnd") ?: po ?: m("paddingRight"); val b = pv ?: m("paddingBottom")
        if (l != null || t != null || d != null || b != null) v.setPadding(l ?: v.paddingLeft, t ?: v.paddingTop, d ?: v.paddingRight, b ?: v.paddingBottom)
        m("minWidth")?.let { v.minimumWidth = it }; m("minHeight")?.let { v.minimumHeight = it }
        a["android:visibility"]?.let { v.visibility = vis(it) }
        a["android:clickable"]?.let { v.isClickable = it == "true" }; a["android:focusable"]?.let { v.isFocusable = it == "true" }; a["android:enabled"]?.let { v.isEnabled = it == "true" }
        a["android:contentDescription"]?.let { v.contentDescription = it }; a["android:alpha"]?.let { v.alpha = it.toFloat() }; a["android:rotation"]?.let { v.rotation = it.toFloat() }; a["android:elevation"]?.let { v.elevation = r.misura(it) }
        a["android:clipToOutline"]?.let { v.clipToOutline = it == "true" }; a["android:foreground"]?.let { v.foreground = r.sfondo(it) }; a["android:tag"]?.let { v.tag = it }
        if (v is ViewGroup) { a["android:clipChildren"]?.let { v.clipChildren = it == "true" }; a["android:clipToPadding"]?.let { v.clipToPadding = it == "true" } }
    }
}
