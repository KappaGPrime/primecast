package android.text.style

import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextPaint
import android.view.View

abstract class CharacterStyle { open fun updateDrawState(tp: TextPaint) {} }
interface ParagraphStyle
open class ForegroundColorSpan(val foregroundColor: Int) : CharacterStyle()
open class BackgroundColorSpan(val backgroundColor: Int) : CharacterStyle()
open class StyleSpan(val style: Int) : CharacterStyle()
open class RelativeSizeSpan(val sizeChange: Float) : CharacterStyle()
open class AbsoluteSizeSpan(val size: Int, val dip: Boolean = false) : CharacterStyle()
open class TypefaceSpan(val family: String?, val typeface: Typeface? = null) : CharacterStyle() { constructor(t: Typeface) : this(null, t) }
open class UnderlineSpan : CharacterStyle()
class ScaleXSpan(val s: Float) : CharacterStyle()
abstract class ClickableSpan : CharacterStyle() { abstract fun onClick(widget: View); override fun updateDrawState(tp: TextPaint) { tp.color = tp.linkColor; tp.isUnderlineText = true } }
open class URLSpan(val url: String) : ClickableSpan() { override fun onClick(widget: View) { pb.ponte.sistema.apriLink(url) } }
interface LineHeightSpan : ParagraphStyle { fun chooseHeight(t: CharSequence, s: Int, e: Int, sv: Int, lh: Int, fm: Paint.FontMetricsInt) }
abstract class ReplacementSpan : CharacterStyle() { abstract fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int; abstract fun draw(c: android.graphics.Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) }
open class DynamicDrawableSpan { companion object { const val ALIGN_BOTTOM = 0; const val ALIGN_BASELINE = 1; const val ALIGN_CENTER = 2 } }
open class ImageSpan(val drawable: android.graphics.drawable.Drawable, val verticalAlignment: Int = 0) : ReplacementSpan() { companion object { const val ALIGN_BOTTOM = 0; const val ALIGN_BASELINE = 1; const val ALIGN_CENTER = 2 }
    constructor(c: android.content.Context, b: android.graphics.Bitmap, a: Int = 0) : this(android.graphics.drawable.BitmapDrawable(c.resources, b).apply { setBounds(0, 0, b.width, b.height) }, a)
    override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?) = drawable.bounds.right
    override fun draw(c: android.graphics.Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) { var ty = bottom - drawable.bounds.bottom; if (verticalAlignment == 1) ty -= paint.fontMetricsInt.descent else if (verticalAlignment == 2) ty = top + (bottom - top) / 2 - drawable.bounds.height() / 2; c.save(); c.translate(x, ty.toFloat()); drawable.draw(c); c.restore() } }
