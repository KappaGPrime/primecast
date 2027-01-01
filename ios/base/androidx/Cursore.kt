package com.google.android.material.slider

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.*
import android.util.AttributeSet
import android.view.*
import com.google.android.material.Stili
import pb.ponte.sistema

class Slider(c: Context, a: AttributeSet? = null) : View(c, a) {
    fun interface OnChangeListener { fun onValueChange(s: Slider, v: Float, u: Boolean) }
    interface OnSliderTouchListener { fun onStartTrackingTouch(s: Slider); fun onStopTrackingTouch(s: Slider) }
    private val l1 = ArrayList<OnChangeListener>(); private val l2 = ArrayList<OnSliderTouchListener>()
    fun addOnChangeListener(l: OnChangeListener) { l1.add(l) }
    fun addOnSliderTouchListener(l: OnSliderTouchListener) { l2.add(l) }
    private val d = sistema.density
    var valueFrom = 0f; var valueTo = 1f; var stepSize = 0f; var isTickVisible = true; var labelBehavior = 0
    var value = 0f
        set(v) { if (field != v) { field = v; invalidate(); for (x in l1.toList()) x.onValueChange(this, v, suo) } }
    private var suo = false
    var trackHeight = (16 * d).toInt(); set(v) { field = v; invalidate() }
    var thumbRadius = (10 * d).toInt(); set(v) { field = v; thumbWidth = 2 * v; thumbHeight = 2 * v; invalidate() }
    var thumbWidth = (4 * d).toInt(); var thumbHeight = (44 * d).toInt(); var thumbTrackGapSize = (6 * d).toInt(); set(v) { field = v; invalidate() }
    var trackStopIndicatorSize = (4 * d).toInt(); var trackInsideCornerSize = (2 * d).toInt(); var haloRadius = 0; var thumbElevation = 0f
    var trackActiveTintList: ColorStateList = ColorStateList.valueOf(Stili.coloreTema("colorPrimary")); set(v) { field = v; invalidate() }
    var trackInactiveTintList: ColorStateList = ColorStateList.valueOf(Stili.coloreTema("colorSecondaryContainer")); set(v) { field = v; invalidate() }
    var thumbTintList: ColorStateList = ColorStateList.valueOf(Stili.coloreTema("colorPrimary")); set(v) { field = v; invalidate() }
    var haloTintList: ColorStateList? = null; var trackTintList: ColorStateList? = null
    fun setLabelFormatter(f: Any?) {}
    private val lato get() = maxOf(0, maxOf(thumbWidth / 2 - (10 * d).toInt(), (trackHeight - (4 * d).toInt()) / 2, 0)) + (16 * d).toInt()
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(getDefaultSize(0, widthMeasureSpec), resolveSize(maxOf((48 * d).toInt(), trackHeight, thumbHeight), heightMeasureSpec).let { if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(heightMeasureSpec) else it })
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(canvas: Canvas) { val s = lato.toFloat(); val w = width - 2 * s; val cy = height / 2f; val q = if (valueTo > valueFrom) ((value - valueFrom) / (valueTo - valueFrom)).coerceIn(0f, 1f) else 0f; val x = s + q * w; val h = trackHeight / 2f; val st = stato()
        val gap = if (thumbTrackGapSize > 0) thumbTrackGapSize + thumbWidth / 2f else 0f
        fun tratto(a: Float, b: Float, c: Int, ra: Float, rb: Float) { if (b <= a) return; p.color = c; canvas.drawPath(Path().apply { addRoundRect(RectF(a, cy - h, b, cy + h), floatArrayOf(ra, ra, rb, rb, rb, rb, ra, ra), Path.Direction.CW) }, p) }
        val dentro = if (gap > 0) trackInsideCornerSize.toFloat() else h
        if (q < 1) tratto(if (gap > 0) x + gap else s - h + (if (q == 0f) 0f else x - s), s + w + h, trackInactiveTintList.getColorForState(st, trackInactiveTintList.defaultColor), dentro, h)
        if (q > 0) tratto(s - h, if (gap > 0) x - gap else x, trackActiveTintList.getColorForState(st, trackActiveTintList.defaultColor), h, if (gap > 0) dentro else 0f)
        p.color = thumbTintList.getColorForState(st, thumbTintList.defaultColor); canvas.drawRoundRect(RectF(x - thumbWidth / 2f, cy - thumbHeight / 2f, x + thumbWidth / 2f, cy + thumbHeight / 2f), thumbWidth / 2f, thumbWidth / 2f, p) }
    private var x0 = 0f; private var y0 = 0f; private var tiene = false
    override fun onTouchEvent(e: MotionEvent): Boolean { if (!isEnabled) return false
        fun metti() { val s = lato.toFloat(); var v = valueFrom + ((e.x - s) / (width - 2 * s)).coerceIn(0f, 1f) * (valueTo - valueFrom); if (stepSize > 0) v = valueFrom + kotlin.math.round((v - valueFrom) / stepSize) * stepSize; suo = true; value = v; suo = false }
        fun inizia() { tiene = true; parent?.requestDisallowInterceptTouchEvent(true); isPressed = true; for (x in l2.toList()) x.onStartTrackingTouch(this) }
        when (e.actionMasked) { MotionEvent.ACTION_DOWN -> { x0 = e.x; y0 = e.y; tiene = false }
            MotionEvent.ACTION_MOVE -> { if (!tiene && kotlin.math.abs(e.x - x0) > 8 * d && kotlin.math.abs(e.x - x0) > kotlin.math.abs(e.y - y0)) inizia(); if (tiene) metti() }
            MotionEvent.ACTION_UP -> { if (!tiene) inizia(); metti(); tiene = false; isPressed = false; for (x in l2.toList()) x.onStopTrackingTouch(this) }
            MotionEvent.ACTION_CANCEL -> { if (tiene) for (x in l2.toList()) x.onStopTrackingTouch(this); tiene = false; isPressed = false } }
        return true }
}
class LabelFormatter { companion object { const val LABEL_FLOATING = 0; const val LABEL_WITHIN_BOUNDS = 1; const val LABEL_GONE = 2; const val LABEL_VISIBLE = 3 } }
