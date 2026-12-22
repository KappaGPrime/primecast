package com.kappagprime.primebroadcaster

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatDialog
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

// Pezzi comuni delle pagine di impostazioni e dei fogli (uguali alle bozze), con una regola sola per i colori:
// giallo = tasto principale o acceso, bianco = scelta attiva in una fila, rosso = in onda, errore o elimina,
// verde = collegato, viola = solo il marchio di Twitch.
class Kit(val activity: Activity) {
    companion object {
        const val YELLOW = 0xFFFFC83D.toInt()
        const val ON_YELLOW = 0xFF14110A.toInt()
        const val TEXT = 0xFFF4F4F7.toInt()
        const val DIM = 0xFF9C9CAC.toInt()
        const val BG = 0xFF0A0A0F.toInt()
        const val DANGER = 0xFFFF8098.toInt()
    }

    private val d = activity.resources.displayMetrics.density
    fun px(v: Float) = (v * d).toInt()
    val inter: Typeface? = ResourcesCompat.getFont(activity, R.font.inter_regular)
    val semi: Typeface? = ResourcesCompat.getFont(activity, R.font.inter_semibold)
    val bold: Typeface? = ResourcesCompat.getFont(activity, R.font.inter_bold)
    val grotesk: Typeface? = ResourcesCompat.getFont(activity, R.font.space_grotesk_semibold)

    fun round(color: Int, r: Float, stroke: Int = 0) = GradientDrawable().apply {
        cornerRadius = r * d
        setColor(color)
        if (stroke != 0) setStroke(px(1f), stroke)
    }

    fun tv(t: CharSequence, sp: Float, color: Int = TEXT, face: Typeface? = inter) = TextView(activity).apply {
        text = t
        textSize = sp
        setTextColor(color)
        typeface = face
        includeFontPadding = false
    }

    fun icon(res: Int, size: Float, tint: Int) = ImageView(activity).apply {
        setImageResource(res)
        setColorFilter(tint)
        layoutParams = LinearLayout.LayoutParams(px(size), px(size))
    }

    fun section(t: String) = tv(t.uppercase(), 12f, DIM).apply {
        letterSpacing = 0.06f
        setPadding(px(18f), px(16f), px(18f), px(6f))
    }

    // Scheda con le righe divise da un filo
    fun card(rows: List<View>) = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        background = round(0x0AFFFFFF, 20f, 0x14FFFFFF)
        for ((i, r) in rows.withIndex()) {
            if (i > 0) addView(View(activity).apply { setBackgroundColor(0x0FFFFFFF) }, LinearLayout.LayoutParams(-1, px(1f)))
            addView(r)
        }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { marginStart = px(14f); marginEnd = px(14f) }
    }

    fun texts(title: String, sub: String?) = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        addView(tv(title, 14f, TEXT, semi))
        if (!sub.isNullOrEmpty()) addView(tv(sub, 11.5f, DIM).apply { setLineSpacing(0f, 1.3f) },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(3f) })
    }

    private fun line(v: Float) = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(px(14f), px(v), px(14f), px(v))
        minimumHeight = px(48f)
    }

    // Riga che apre qualcosa: icona gialla (facoltativa), titolo, valore a destra, freccia
    fun row(ic: Int, title: String, sub: String? = null, value: TextView? = null, click: () -> Unit) = line(11f).apply {
        if (ic != 0) addView(icon(ic, 18f, YELLOW), LinearLayout.LayoutParams(px(18f), px(18f)).apply { marginEnd = px(12f) })
        addView(texts(title, sub), LinearLayout.LayoutParams(0, -2, 1f))
        if (value != null) addView(value, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(8f) })
        addView(icon(R.drawable.st_chev, 16f, DIM), LinearLayout.LayoutParams(px(16f), px(16f)).apply { marginStart = px(8f) })
        setOnClickListener { click() }
    }

    fun value(t: String) = tv(t, 12.5f, DIM)

    fun toggle(on: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit): FrameLayout {
        var state = on
        val v = FrameLayout(activity)
        val knob = View(activity)
        v.addView(knob, FrameLayout.LayoutParams(px(18f), px(18f)))
        fun paint() {
            v.background = round(if (state) YELLOW else 0x24FFFFFF, 999f)
            knob.background = round(if (state) Color.WHITE else 0xFFC9C9D3.toInt(), 999f)
            (knob.layoutParams as FrameLayout.LayoutParams).apply {
                gravity = (if (state) Gravity.END else Gravity.START) or Gravity.CENTER_VERTICAL
                leftMargin = px(3f); rightMargin = px(3f)
            }
            knob.requestLayout()
        }
        paint()
        if (enabled) v.setOnClickListener { state = !state; paint(); change(state) }
        return v
    }

    fun switchRow(title: String, sub: String?, on: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) = line(11f).apply {
        val t = toggle(on, enabled, change)
        addView(texts(title, sub), LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = px(12f) })
        addView(t, LinearLayout.LayoutParams(px(40f), px(24f)))
        alpha = if (enabled) 1f else 0.45f
        if (enabled) setOnClickListener { t.performClick() }
    }

    // Fila di scelte: quella attiva è bianca
    fun seg(opts: List<String>, sel: Int, enabled: Boolean = true, pick: (Int) -> Unit) = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        background = round(0x0DFFFFFF, 16f)
        setPadding(px(4f), px(4f), px(4f), px(4f))
        alpha = if (enabled) 1f else 0.45f
        val views = ArrayList<TextView>()
        fun paint(s: Int) {
            for ((i, v) in views.withIndex()) {
                v.background = if (i == s) round(TEXT, 12f) else null
                v.setTextColor(if (i == s) BG else 0xFFB4B4C2.toInt())
                v.typeface = if (i == s) semi else inter
            }
        }
        for ((i, o) in opts.withIndex()) {
            val v = tv(o, 13f).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                if (enabled) setOnClickListener { paint(i); pick(i) }
            }
            views += v
            addView(v, LinearLayout.LayoutParams(0, px(38f), 1f).apply { if (i > 0) marginStart = px(4f) })
        }
        paint(sel)
    }

    // Una fila di scelte dentro una scheda, con la spiegazione sotto
    fun segBlock(opts: List<String>, sel: Int, note: String, enabled: Boolean = true, pick: (Int) -> Unit) = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(px(12f), px(12f), px(12f), px(12f))
        addView(seg(opts, sel, enabled, pick))
        addView(tv(note, 12f, DIM).apply { setLineSpacing(0f, 1.35f) },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(9f); marginStart = px(4f); marginEnd = px(4f) })
    }

    // Pagina intera con freccia e titolo. build riempie il contenuto.
    fun page(title: String, onClose: (() -> Unit)? = null, build: (LinearLayout, AppCompatDialog) -> Unit): AppCompatDialog {
        val dialog = AppCompatDialog(activity, R.style.PB_FullDialog)
        val page = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(BG) }
        val head = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(14f), px(18f), px(14f), px(10f))
        }
        val back = FrameLayout(activity).apply {
            background = round(0x0DFFFFFF, 999f)
            contentDescription = L.t("Indietro")
            addView(icon(R.drawable.st_back, 20f, TEXT), FrameLayout.LayoutParams(px(20f), px(20f), Gravity.CENTER))
            setOnClickListener { dialog.dismiss() }
        }
        head.addView(back, LinearLayout.LayoutParams(px(36f), px(36f)))
        head.addView(tv(title, 22f, TEXT, grotesk), LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(10f) })
        page.addView(head)
        val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, px(24f)) }
        page.addView(ScrollView(activity).apply { isVerticalScrollBarEnabled = false; addView(body) }, LinearLayout.LayoutParams(-1, 0, 1f))
        build(body, dialog)
        dialog.setContentView(page)
        dialog.window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        ViewCompat.setOnApplyWindowInsetsListener(page) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            insets
        }
        if (onClose != null) dialog.setOnDismissListener { onClose() }
        return dialog.pop()
    }
}
