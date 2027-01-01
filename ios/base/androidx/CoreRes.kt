package androidx.core.content.res
import android.content.Context
object ResourcesCompat { fun getFont(c: Context, id: Int): android.graphics.Typeface? = android.graphics.Typeface.daRisorsa(c.resources, c.resources.getResourceEntryName(id)); fun getDrawable(r: android.content.res.Resources, id: Int, t: Any?) = r.getDrawable(id); fun getColor(r: android.content.res.Resources, id: Int, t: Any?) = r.getColor(id) }
