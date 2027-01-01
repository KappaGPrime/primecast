package com.google.android.material.bottomsheet

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.*
import android.widget.FrameLayout
import com.google.android.material.Stili
import pb.ponte.sistema

class BottomSheetBehavior<V : View>(internal val f: BottomSheetDialog?) {
    companion object { const val STATE_EXPANDED = 3; const val STATE_COLLAPSED = 4; const val STATE_HIDDEN = 5; const val STATE_HALF_EXPANDED = 6; const val STATE_DRAGGING = 1; const val STATE_SETTLING = 2; const val PEEK_HEIGHT_AUTO = -1
        @Suppress("UNCHECKED_CAST") fun <V : View> from(v: V): BottomSheetBehavior<V> = v.getTag(-77) as BottomSheetBehavior<V> }
    var state = STATE_COLLAPSED
        set(v) { if (field == v) return; field = v; f?.statoCambiato() }
    var skipCollapsed = false; var isDraggable = true; var isHideable = true; var peekHeight = -1; var isFitToContents = true; var expandedOffset = 0
    var maxHeight = -1; var maxWidth = -1
    abstract class BottomSheetCallback { abstract fun onStateChanged(v: View, s: Int); abstract fun onSlide(v: View, o: Float) }
    fun addBottomSheetCallback(c: BottomSheetCallback) {}
}
// Foglio che sale dal basso: si trascina giù per chiuderlo
open class BottomSheetDialog(c: Context, s: Int = 0) : androidx.appcompat.app.AppCompatDialog(c, s) {
    private val d = sistema.density
    val behavior = BottomSheetBehavior<FrameLayout>(this)
    var dismissWithAnimation = false
    private val foglio = object : FrameLayout(c) {}.apply { id = com.google.android.material.R.id.design_bottom_sheet; setTag(-77, behavior); background = GradientDrawable().apply { setColor(0xFF1D1B20.toInt()); cornerRadii = floatArrayOf(28 * d, 28 * d, 28 * d, 28 * d, 0f, 0f, 0f, 0f) }; clipToOutline = false; isClickable = true }
    private val campo = Campo(c)
    init { val w = window!!; w.foglio = true; w.attributes = WindowManager.LayoutParams(-1, -1).apply { dimAmount = 0.32f }; w.decorView.background = null
        campo.addView(foglio, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)); super.setContentView(campo, ViewGroup.LayoutParams(-1, -1)) }
    override fun setContentView(v: View) { foglio.removeAllViews(); foglio.addView(v, v.lp ?: ViewGroup.LayoutParams(-1, -2)) }
    override fun setContentView(v: View, lp: ViewGroup.LayoutParams?) { foglio.removeAllViews(); foglio.addView(v, lp ?: ViewGroup.LayoutParams(-1, -2)) }
    override fun setContentView(id: Int) = setContentView(layoutInflater.inflate(id, foglio, false))
    internal fun statoCambiato() { if (behavior.state == BottomSheetBehavior.STATE_HIDDEN) cancel() else campo.requestLayout() }
    // parte che resta nascosta sotto quando il foglio è «a metà» (altezza automatica di Android)
    private fun nascosta(h: Int, w: Int): Int { if (behavior.state != BottomSheetBehavior.STATE_COLLAPSED) return 0; val p = if (behavior.peekHeight >= 0) behavior.peekHeight else maxOf((64 * d).toInt(), h - w * 9 / 16); return maxOf(0, foglio.measuredHeight - p) }
    private inner class Campo(c: Context) : FrameLayout(c) {
        private var y0 = 0f; private var x0 = 0f; private var t0 = 0L; private var trascina = false; private var sotto = 0; private var giu = 0f
        override fun dispatchApplyWindowInsets(i: WindowInsets): WindowInsets { val b = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime()); setPadding(b.left, 0, b.right, 0); foglio.setPadding(0, 0, 0, maxOf(b.bottom, i.getInsets(8).bottom)); su = b.top; return super.dispatchApplyWindowInsets(i) }
        private var su = 0
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) { super.onMeasure(widthMeasureSpec, heightMeasureSpec); val m = (640 * d).toInt(); if (foglio.measuredWidth > m) foglio.measure(MeasureSpec.makeMeasureSpec(m, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(measuredHeight, MeasureSpec.AT_MOST)) }
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) { super.onLayout(changed, l, t, r, b); sotto = nascosta(b - t, r - l); if (sotto > 0) foglio.layout(foglio.left, foglio.top + sotto, foglio.right, foglio.bottom + sotto) }
        private fun puoSu(v: View, e: MotionEvent): Boolean { val o = IntArray(2); if (v.visibility != VISIBLE) return false; v.getLocationOnScreen(o); if (e.rawX < o[0] || e.rawY < o[1] || e.rawX > o[0] + v.width || e.rawY > o[1] + v.height) return false; if (v.canScrollVertically(-1)) return true; if (v is ViewGroup) for (x in v.children) if (puoSu(x, e)) return true; return false }
        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) { MotionEvent.ACTION_DOWN -> { y0 = e.rawY; x0 = e.rawX; t0 = e.eventTime; trascina = false; giu = foglio.translationY }
                MotionEvent.ACTION_MOVE -> if (behavior.isDraggable && y0 > foglio.top) { val dy = e.rawY - y0; if (kotlin.math.abs(dy) > 8 * d && kotlin.math.abs(dy) > kotlin.math.abs(e.rawX - x0) && (dy > 0 && !puoSu(foglio, e) || dy < 0 && sotto > 0)) { trascina = true; y0 = e.rawY; return true } } }
            return false }
        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_MOVE -> if (trascina) foglio.translationY = (giu + e.rawY - y0).coerceAtLeast(-sotto.toFloat())
                MotionEvent.ACTION_UP -> if (trascina) { trascina = false; val y = foglio.translationY; val v = (e.rawY - y0) / maxOf(1, e.eventTime - t0) * 1000
                    if (y > (foglio.height - sotto) * 0.5f || v > 500 * d && y > 0) foglio.animate().translationY((foglio.height - sotto).toFloat()).setDuration(200).withEndAction { cancel(); foglio.translationY = 0f }.start()
                    else if (y < -sotto * 0.3f) foglio.animate().translationY(-sotto.toFloat()).setDuration(200).withEndAction { foglio.translationY = 0f; behavior.state = BottomSheetBehavior.STATE_EXPANDED }.start()
                    else foglio.animate().translationY(0f).setDuration(200).start() }
                    else if (e.y < foglio.top) toccoFuori()
                MotionEvent.ACTION_CANCEL -> { trascina = false; foglio.translationY = 0f }
            }
            return true }
    }
}
