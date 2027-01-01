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
