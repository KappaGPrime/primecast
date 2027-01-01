package com.google.android.material.materialswitch

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.*
import android.util.AttributeSet
import android.widget.CompoundButton
import com.google.android.material.Stili
import pb.ponte.sistema

// Interruttore Material 3: binario 52x32, pallino 16/24/28
class MaterialSwitch(c: Context, a: AttributeSet? = null) : CompoundButton(c, a) {
    private val d = sistema.density
    private val st = resources.stile("PB.Switch")
    var trackTintList: ColorStateList? = st["trackTint"]?.let { resources.coloreStati(it) }
        set(v) { field = v; invalidate() }
    var thumbTintList: ColorStateList? = st["thumbTint"]?.let { resources.coloreStati(it) }
        set(v) { field = v; invalidate() }
    var trackDecorationTintList: ColorStateList? = null; var thumbIconTintList: ColorStateList? = null; var thumbIconDrawable: android.graphics.drawable.Drawable? = null; var showText = false; var switchPadding = (16 * d).toInt(); var switchMinWidth = 0
    private var pos = if (isChecked) 1f else 0f; private var grande = 0f; private var an: android.animation.ValueAnimator? = null
    init { minimumHeight = maxOf(minimumHeight, if (a?.get("android:minHeight") == null) (48 * d).toInt() else 0); isClickable = true; isFocusable = true
        if (a?.get("android:textColor") == null) setTextColor(Stili.coloreTema("colorOnSurface")); if (a?.get("android:textSize") == null) { textSize = 14f; letterSpacing = 0.01785714f } }
    private val w get() = (52 * d + 0.5f).toInt()
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) { super.onMeasure(widthMeasureSpec, heightMeasureSpec); if (measuredHeight < (32 * d).toInt()) setMeasuredDimension(measuredWidth, resolveSize((32 * d).toInt(), heightMeasureSpec)) }
    override fun setPadding(l: Int, t: Int, r: Int, b: Int) = super.setPadding(l, t, r, b)
    override val spazioDestro: Int get() = w + if (length() > 0) switchPadding else 0
    override fun cambiata(v: Boolean) { an?.cancel(); if (!isLaidOut || !isShown) { pos = if (v) 1f else 0f; invalidate(); return }
        an = android.animation.ValueAnimator.ofFloat(pos, if (v) 1f else 0f).apply { duration = 250; addUpdateListener { pos = it.animatedValue as Float; invalidate() }; start() } }
    override fun premuto(v: Boolean) { android.animation.ValueAnimator.ofFloat(grande, if (v) 1f else 0f).apply { duration = 120; addUpdateListener { grande = it.animatedValue as Float; invalidate() }; start() } }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(canvas: Canvas) { super.onDraw(canvas); val r = (width - paddingRight).toFloat(); val l = r - w; val cy = paddingTop + (height - paddingTop - paddingBottom) / 2f; val s = stato()
        val tr = RectF(l, cy - 16 * d, r, cy + 16 * d); trackTintList?.let { p.color = it.getColorForState(s, it.defaultColor) }; if (an?.isRunning == true) p.color = misto(trackTintList, false); canvas.drawRoundRect(tr, 16 * d, 16 * d, p)
        thumbTintList?.let { p.color = it.getColorForState(s, it.defaultColor) }; if (an?.isRunning == true) p.color = misto(thumbTintList, true)
        val rr = (8 + 4 * pos) * (1 - grande) + 14 * grande; canvas.drawCircle(l + (16 + 20 * pos) * d, cy, rr * d, p) }
    private fun misto(c: ColorStateList?, x: Boolean): Int { val a = c?.getColorForState(intArrayOf(android.R.attr.state_enabled), 0) ?: 0; val b = c?.getColorForState(intArrayOf(android.R.attr.state_enabled, android.R.attr.state_checked), 0) ?: 0; return android.animation.ArgbEvaluator().evaluate(pos, a, b) as Int }
}
