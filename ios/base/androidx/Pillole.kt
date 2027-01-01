package com.google.android.material.chip
import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout
// fila di pillole che va a capo
open class ChipGroup(c: Context, a: AttributeSet? = null) : android.view.ViewGroup(c, a) {
    var chipSpacingHorizontal = (8 * pb.ponte.sistema.density).toInt(); var chipSpacingVertical = 0; var isSingleLine = false; var isSingleSelection = false; var isSelectionRequired = false
    fun setChipSpacing(s: Int) { chipSpacingHorizontal = s; chipSpacingVertical = s; requestLayout() }
    override fun generateDefaultLayoutParams(): LayoutParams = MarginLayoutParams(-2, -2)
    override fun adatta(p: LayoutParams): LayoutParams = p as? MarginLayoutParams ?: MarginLayoutParams(p)
    private fun giro(w: Int, posa: Boolean): Int { var x = paddingLeft; var y = paddingTop; var alta = 0; val max = w - paddingRight
        for (v in children) { if (v.visibility == GONE) continue; val p = v.layoutParams as MarginLayoutParams; if (!isSingleLine && x > paddingLeft && x + p.leftMargin + v.measuredWidth > max) { x = paddingLeft; y += alta + chipSpacingVertical; alta = 0 }; if (posa) v.layout(x + p.leftMargin, y, x + p.leftMargin + v.measuredWidth, y + v.measuredHeight); x += p.leftMargin + v.measuredWidth + p.rightMargin + chipSpacingHorizontal; alta = maxOf(alta, v.measuredHeight) }; return y + alta + paddingBottom }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) { for (v in children) if (v.visibility != GONE) misura(v, widthMeasureSpec, 0, heightMeasureSpec, 0); val w = MeasureSpec.getSize(widthMeasureSpec); setMeasuredDimension(w, View.resolveSize(giro(w, false), heightMeasureSpec)) }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) { giro(r - l, true) }
}
open class Chip(c: Context, a: AttributeSet? = null) : com.google.android.material.button.MaterialButton(c, a)
