// Componenti Material 3 usati dall'app, con le misure vere della libreria 1.12 (ricavate con strumenti/mat.py)
package com.google.android.material

import android.content.DialogInterface
import android.content.res.ColorStateList
import android.content.res.Resources
import android.graphics.*
import android.graphics.drawable.*
import android.text.TextUtils
import android.util.TypedValue
import android.view.*
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.ListView
import com.google.android.material.button.MaterialButton
import pb.ponte.sistema

object Stili {
    private val tema = mapOf("colorPrimary" to 0xFFFFC83D, "colorOnPrimary" to 0xFF14110A, "colorSecondary" to 0xFFFFC83D, "colorSurface" to 0xFF0A0A0F, "colorOnSurface" to 0xFFE6E0E9, "colorOnSurfaceVariant" to 0xFFCAC4D0, "colorOutline" to 0xFF938F99,
        "colorSecondaryContainer" to 0xFF4A4458, "colorOnSecondaryContainer" to 0xFFE8DEF8, "colorSurfaceContainer" to 0xFF211F26, "colorSurfaceContainerHigh" to 0xFF2B2930, "colorBackgroundFloating" to 0xFF424242, "colorControlHighlight" to 0x33FFFFFF, "colorError" to 0xFFF2B8B5, "colorBackground" to 0xFF0A0A0F)
    fun coloreTema(n: String): Int = (tema[n] ?: 0xFFFF00FFL).toInt()
    private val bottone = mapOf("android:insetTop" to "4dp", "android:insetBottom" to "4dp", "android:maxWidth" to "320dp", "android:minHeight" to "48dp", "android:minWidth" to "88dp", "android:paddingTop" to "6dp", "android:paddingBottom" to "6dp", "android:paddingLeft" to "24dp", "android:paddingRight" to "24dp",
        "android:fontFamily" to "sans-serif-medium", "android:letterSpacing" to "0.00714286", "android:textSize" to "14sp", "android:gravity" to "center", "android:clickable" to "true", "android:focusable" to "true", "iconPadding" to "8dp", "iconSize" to "18dp", "pb:tipo" to "pieno")
    private val testo = bottone + mapOf("android:paddingLeft" to "12dp", "android:paddingRight" to "12dp", "iconPadding" to "4dp", "iconSize" to "0dp", "pb:tipo" to "testo")
    // stili della libreria Material a cui si appoggiano quelli dell'app
    fun base(n: String): Map<String, String> = when (n) {
        "Widget.Material3.Button", "Widget.Material3.Button.UnelevatedButton" -> bottone
        "Widget.Material3.Button.TextButton" -> testo
        "Widget.Material3.Button.TextButton.Dialog" -> testo + mapOf("android:minWidth" to "64dp", "android:singleLine" to "true", "android:ellipsize" to "end")
        "Widget.Material3.Button.OutlinedButton" -> testo + mapOf("android:paddingLeft" to "24dp", "android:paddingRight" to "24dp", "strokeWidth" to "1dp", "pb:tipo" to "bordo")
        "Widget.Material3.Button.IconButton.Filled.Tonal" -> bottone + mapOf("android:insetLeft" to "4dp", "android:insetRight" to "4dp", "android:minWidth" to "20dp", "android:paddingLeft" to "10dp", "android:paddingRight" to "10dp", "android:paddingTop" to "10dp", "android:paddingBottom" to "10dp", "iconPadding" to "0dp", "iconSize" to "20dp", "pb:tipo" to "tonale")
        "TextAppearance.Material3.LabelSmall" -> mapOf("android:fontFamily" to "sans-serif-medium", "android:letterSpacing" to "0.04545455", "android:textSize" to "11sp", "android:textColor" to "#FFCAC4D0")
        "Widget.Material3.BottomNavigationView.ActiveIndicator" -> mapOf("android:width" to "64dp", "android:height" to "32dp")
        else -> emptyMap()
    }
    fun velo(c: Int, a: Float) = (c and 0xFFFFFF) or (((c ushr 24) * a + 0.5f).toInt() shl 24)
    fun stati(spento: Int, acceso: Int) = ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), IntArray(0)), intArrayOf(spento, acceso))
    // riga sotto le caselle di testo senza sfondo (EditText di AppCompat)
    fun rigaTesto(v: EditText): Drawable { val d = sistema.density
        class Riga : Drawable() { private val p = Paint(); override fun draw(canvas: Canvas) { val f = android.R.attr.state_focused in stato; p.color = coloreTema(if (f) "colorPrimary" else "colorOnSurfaceVariant"); val h = if (f) 2 * d else d; val y = bounds.bottom - 8 * d; canvas.drawRect(bounds.left + 4 * d, y - h, bounds.right - 4 * d, y, p) }
            override fun onStateChange(s: IntArray): Boolean { invalidateSelf(); return true }
            override fun getPadding(r: Rect): Boolean { r.set((4 * d).toInt(), (10 * d).toInt(), (4 * d).toInt(), (11 * d).toInt()); return true }
            override fun copia() = Riga() }
        return Riga() }
    fun iconaApp(): Drawable? = Resources.comune.let { it.getDrawable(it.getIdentifier("pb_logo", "drawable", null)) }

    // ---------------------------------------------------------------- finestre (abc_alert_dialog_material)
    fun finestra(dlg: AlertDialog, b: AlertDialog.Builder, tt: (TextView) -> Unit, tm: (TextView) -> Unit, tl: (ListView) -> Unit, tasti: HashMap<Int, Button>) {
        val c = b.context; val d = sistema.density; fun dp(f: Float) = (f * d + 0.5f).toInt()
        val w = dlg.window!!
        w.setBackgroundDrawable(InsetDrawable(GradientDrawable().apply { setColor(coloreTema("colorBackgroundFloating")); cornerRadius = 2 * d }, dp(16f), dp(16f), dp(16f), dp(16f)))
        w.decor.setPadding(dp(16f), dp(16f), dp(16f), dp(16f))
        w.attributes.dimAmount = 0.6f
        w.larghezzaMinima = 0.95f
        val pann = Pannello(c)
        val titolo = b.titolo; val conTitolo = !titolo.isNullOrEmpty() || b.titoloVista != null
        val lista = b.voci != null || b.adatta != null
        if (b.titoloVista != null) pann.addView(b.titoloVista!!, LinearLayout.LayoutParams(-1, -2))
        else if (conTitolo) {
            val riga = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT; setPadding(dp(24f), dp(18f), dp(24f), 0) }
            b.icona?.let { riga.addView(ImageView(c).apply { setImageDrawable(it) }, LinearLayout.LayoutParams(dp(32f), dp(32f)).apply { rightMargin = dp(8f) }) }
            riga.addView(TextView(c).apply { id = Resources.comune.idLibero("alertTitle"); text = titolo ?: ""; setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f); setTextColor(coloreTema("colorOnSurface")); typeface = Typeface.DEFAULT; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; titoloFinestra = true; tt(this) }, LinearLayout.LayoutParams(-1, -2))
            val su = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; addView(riga, LinearLayout.LayoutParams(-1, -2)) }
            if (b.testo != null || lista) su.addView(Space(c), LinearLayout.LayoutParams(-1, dp(8f)))
            pann.addView(su, LinearLayout.LayoutParams(-1, -2))
        }
        val conTasti = b.tasti.isNotEmpty()
        if (b.testo != null) {
            val dentro = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL
                if (!conTitolo) addView(Space(c), LinearLayout.LayoutParams(-1, dp(18f)))
                addView(TextView(c).apply { id = android.R.id.message; text = b.testo!!; setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f); setTextColor(coloreTema("colorOnSurface")); breakStrategy = 1; setPadding(dp(24f), 0, dp(24f), 0); tm(this) }, LinearLayout.LayoutParams(-1, -2))
                if (!conTasti) addView(Space(c), LinearLayout.LayoutParams(-1, dp(18f))) }
            val sc = ScrollView(c).apply { clipToPadding = false; addView(dentro) }
            pann.addView(FrameLayout(c).apply { minimumHeight = dp(48f); addView(sc, FrameLayout.LayoutParams(-1, -2)) }, LinearLayout.LayoutParams(-1, -2)); pann.centro = sc.parent as View
        } else if (lista) {
            val l = ListView(c).apply { orientation = LinearLayout.VERTICAL; setPadding(0, if (conTitolo) 0 else dp(8f), 0, if (conTasti) 0 else dp(8f)) }; tl(l)
            val sc = ScrollView(c).apply { addView(l) }
            val n = b.voci?.size ?: b.adatta!!.getCount()
            for (i in 0 until n) {
                val multi = b.spunte != null; val una = b.scelta != -2
                val r: View = if (b.adatta != null) b.adatta!!.getView(i, null, l) else TextView(c).apply {
                    text = b.voci!![i]; gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT; minimumHeight = dp(48f); setTextColor(Color.WHITE)
                    if (multi || una) { setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f); setPadding(dp(20f), 0, dp(24f), 0); val s = Scelta(multi); s.acceso = if (multi) b.spunte!![i] else b.scelta == i; setCompoundDrawablesWithIntrinsicBounds(s, null, null, null); compoundDrawablePadding = dp(20f) }
                    else { setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f); typeface = Typeface.create("sans-serif-medium", Typeface.BOLD); letterSpacing = 0.009375f; setPadding(dp(24f), 0, dp(24f), 0) }
                    l.righe.add(this) }
                r.background = RippleDrawable(ColorStateList.valueOf(coloreTema("colorControlHighlight")), r.background, ColorDrawable(Color.WHITE)); r.isClickable = true
                r.setOnClickListener {
                    if (multi) { val s = (r as TextView).compoundDrawables[0] as Scelta; s.acceso = !s.acceso; b.spunte!![i] = s.acceso; r.invalidate(); b.multi?.onClick(dlg, i, s.acceso) }
                    else if (una) { for ((k, x) in l.righe.withIndex()) { (x.compoundDrawables[0] as Scelta).acceso = k == i; x.invalidate() }; b.scelta = i; b.vclick?.onClick(dlg, i) }
                    else { b.vclick?.onClick(dlg, i); dlg.dismiss() }
                }
                l.addView(r, LinearLayout.LayoutParams(-1, -2))
            }
            pann.addView(FrameLayout(c).apply { minimumHeight = dp(48f); addView(sc, FrameLayout.LayoutParams(-1, -1)) }, LinearLayout.LayoutParams(-1, -2)); pann.centro = sc.parent as View
        }
        b.vista?.let { v -> (v.parent as? ViewGroup)?.removeView(v)
            val f = FrameLayout(c).apply { addView(v, FrameLayout.LayoutParams(-1, -1)) }
            val e = FrameLayout(c).apply { minimumHeight = dp(48f); addView(f, FrameLayout.LayoutParams(-1, -2)) }
            pann.addView(e, LinearLayout.LayoutParams(-1, -2)); if (pann.centro == null) pann.centro = e }
        if (conTasti) {
            val barra = Barra(c).apply { gravity = Gravity.BOTTOM; setPadding(dp(12f), dp(4f), dp(12f), dp(4f)) }
            for (k in intArrayOf(-3, 0, -2, -1)) {
                if (k == 0) { barra.addView(Space(c).apply { visibility = View.INVISIBLE }, LinearLayout.LayoutParams(0, 0, 1f)); continue }
                val t = b.tasti[k]; val m = MaterialButton(c, null, 0, "Widget.Material3.Button.TextButton.Dialog"); m.id = when (k) { -1 -> android.R.id.button1; -2 -> android.R.id.button2; else -> android.R.id.button3 }
                m.visibility = if (t == null) View.GONE else View.VISIBLE; m.text = t?.first ?: ""
                m.setOnClickListener { t?.second?.onClick(dlg, k); dlg.dismiss() }
                tasti[k] = m; barra.addView(m, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8f) })
            }
            pann.addView(barra, LinearLayout.LayoutParams(-1, -2)); pann.barra = barra
        }
        pann.layoutParams = FrameLayout.LayoutParams(-1, -2)
        dlg.setContentView(pann)
    }
    // pallino o quadratino a sinistra delle voci da scegliere
    class Scelta(val quadrato: Boolean) : Drawable() { var acceso = false; private val p = Paint(Paint.ANTI_ALIAS_FLAG); private val d = sistema.density
        override val intrinsicWidth get() = (32 * d).toInt()
        override val intrinsicHeight get() = (32 * d).toInt()
        override fun draw(canvas: Canvas) { val x = bounds.exactCenterX(); val y = bounds.exactCenterY(); p.color = coloreTema(if (acceso) "colorPrimary" else "colorOnSurfaceVariant")
            if (!quadrato) { p.style = Paint.Style.STROKE; p.strokeWidth = 2 * d; canvas.drawCircle(x, y, 9 * d, p); if (acceso) { p.style = Paint.Style.FILL; canvas.drawCircle(x, y, 5 * d, p) }; return }
            if (acceso) { p.style = Paint.Style.FILL; canvas.drawRoundRect(RectF(x - 9 * d, y - 9 * d, x + 9 * d, y + 9 * d), 2 * d, 2 * d, p); p.style = Paint.Style.STROKE; p.strokeWidth = 2 * d; p.color = coloreTema("colorBackgroundFloating"); canvas.drawPath(Path().apply { moveTo(x - 6.3f * d, y); lineTo(x - 2f * d, y + 4.3f * d); lineTo(x + 6.3f * d, y - 4f * d) }, p) }
            else { p.style = Paint.Style.STROKE; p.strokeWidth = 2 * d; canvas.drawRoundRect(RectF(x - 8 * d, y - 8 * d, x + 8 * d, y + 8 * d), d, d, p) } }
        override fun copia() = Scelta(quadrato).also { it.acceso = acceso } }
    // se lo spazio non basta si stringe la parte centrale (che scorre), i tasti restano visibili
    class Pannello(c: android.content.Context) : LinearLayout(c) { var centro: View? = null; var barra: View? = null
        init { orientation = VERTICAL }
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val m = centro
            if (m == null || MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) return super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            var usato = paddingTop + paddingBottom; val ws = MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.EXACTLY); val tot = MeasureSpec.getSize(heightMeasureSpec)
            for (i in 0 until childCount) { val v = getChildAt(i)!!; if (v === m || v.visibility == GONE) continue; v.measure(ws, MeasureSpec.makeMeasureSpec(tot - usato, MeasureSpec.AT_MOST)); usato += v.measuredHeight }
            m.measure(ws, MeasureSpec.makeMeasureSpec(maxOf(0, tot - usato), MeasureSpec.AT_MOST)); usato += m.measuredHeight
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), resolveSize(usato, heightMeasureSpec))
        }
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) { var y = paddingTop; for (i in 0 until childCount) { val v = getChildAt(i)!!; if (v.visibility == GONE) continue; v.layout(0, y, v.measuredWidth, y + v.measuredHeight); y += v.measuredHeight } } }
    // tasti in fila; se non ci stanno, uno sotto l'altro
    class Barra(c: android.content.Context) : LinearLayout(c) { private var pila = false
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            if (pila) { pila = false; metti(false) }
            val u = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED); var w = paddingLeft + paddingRight; for (i in 0 until childCount) { val v = getChildAt(i)!!; if (v is Space || v.visibility == GONE) continue; v.measure(u, u); w += v.measuredWidth + (v.layoutParams as LayoutParams).leftMargin }
            if (w > MeasureSpec.getSize(widthMeasureSpec)) { pila = true; metti(true) }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec) }
        private fun metti(p: Boolean) { orientation = if (p) VERTICAL else HORIZONTAL; gravity = if (p) Gravity.RIGHT or Gravity.BOTTOM else Gravity.BOTTOM; for (v in children) if (v is Space) v.visibility = if (p) GONE else INVISIBLE; val l = children.toList(); for (v in l.reversed()) v.bringToFront() } }
}
