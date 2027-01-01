package androidx.core.graphics.drawable
import android.graphics.*
import android.graphics.drawable.Drawable
// Immagine con gli angoli tondi (o tutta tonda)
class RoundedBitmapDrawable(val b: Bitmap?) : Drawable() {
    var isCircular = false; var cornerRadius = 0f
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    fun setAntiAlias(x: Boolean) {}
    override val intrinsicWidth get() = b?.width ?: -1
    override val intrinsicHeight get() = b?.height ?: -1
    override fun draw(canvas: Canvas) { val x = b ?: return; canvas.save(); val r = RectF(bounds); val q = if (isCircular) minOf(r.width(), r.height()) / 2 else cornerRadius; if (q > 0) canvas.clipPath(Path().apply { addRoundRect(r, q, q, Path.Direction.CW) })
        if (isCircular && x.width != x.height) { val s = minOf(x.width, x.height); val l = (x.width - s) / 2; val t = (x.height - s) / 2; canvas.drawBitmap(x, Rect(l, t, l + s, t + s), r, p) } else canvas.drawBitmap(x, null, r, p); canvas.restore() }
    override fun contorno(o: Outline) { if (isCircular) o.setOval(bounds.left, bounds.top, bounds.right, bounds.bottom) else o.setRoundRect(bounds.left, bounds.top, bounds.right, bounds.bottom, cornerRadius) }
    override fun copia() = RoundedBitmapDrawable(b).also { it.isCircular = isCircular; it.cornerRadius = cornerRadius }
}
object RoundedBitmapDrawableFactory { fun create(r: android.content.res.Resources, b: Bitmap?) = RoundedBitmapDrawable(b) }
