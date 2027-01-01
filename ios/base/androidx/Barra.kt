package com.google.android.material.navigation

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.*
import android.util.AttributeSet
import android.view.*
import android.widget.*
import com.google.android.material.Stili
import pb.ponte.sistema

// Barra in basso (o di lato, col telefono girato) con l'indicatore dietro l'icona scelta
open class NavigationBarView(c: Context, a: AttributeSet?, val lato: Boolean) : FrameLayout(c, a) {
    fun interface OnItemSelectedListener { fun onNavigationItemSelected(i: MenuItem): Boolean }
    fun interface OnItemReselectedListener { fun onNavigationItemReselected(i: MenuItem) }
    private val d = sistema.density
    private fun dp(f: Float) = (f * d + 0.5f).toInt()
    val menu = Menu()
    private val voci = ArrayList<VoceVista>()
    private var l: OnItemSelectedListener? = null; private var r: OnItemReselectedListener? = null
    fun setOnItemSelectedListener(x: OnItemSelectedListener?) { l = x }
    fun setOnItemReselectedListener(x: OnItemReselectedListener?) { r = x }
    private val ind: Map<String, String> = a?.get("app:itemActiveIndicatorStyle")?.let { resources.stile(it.substringAfter('/')) } ?: Stili.base("Widget.Material3.BottomNavigationView.ActiveIndicator")
    private val su = a?.get("app:itemPaddingTop")?.let { resources.pixel(it) } ?: dp(if (lato) 4f else 12f)
    private val giu = a?.get("app:itemPaddingBottom")?.let { resources.pixel(it) } ?: dp(if (lato) 12f else 16f)
    var itemIconTintList: ColorStateList? = a?.get("app:itemIconTint")?.let { resources.coloreStati(it) }
        set(v) { field = v; for (x in voci) x.icona.imageTintList = v }
    var itemTextColor: ColorStateList? = a?.get("app:itemTextColor")?.let { resources.coloreStati(it) }
        set(v) { field = v; for (x in voci) x.nome.setTextColor(v) }
    private val testo: Map<String, String> = (a?.get("app:itemTextAppearanceInactive") ?: a?.get("app:itemTextAppearanceActive"))?.let { resources.stile(it.substringAfter('/')) } ?: (Stili.base("TextAppearance.Material3.LabelSmall") + mapOf("android:textSize" to "12sp", "android:letterSpacing" to "0.04166667"))
    private val centro = a?.get("app:menuGravity")?.contains("center") == true
    private val riga = LinearLayout(c).apply { orientation = if (lato) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL; gravity = if (lato) Gravity.CENTER_HORIZONTAL else Gravity.CENTER_HORIZONTAL }
    private val minAltezza = if (lato) 0 else a?.get("android:minHeight")?.let { resources.pixel(it) } ?: dp(80f)
    init {
        if (a?.get("android:background") == null) background = ColorDrawable(if (lato) 0xFF0A0A0F.toInt() else 0xFF211F26.toInt())
        if (!lato) minimumHeight = minAltezza else minimumWidth = dp(80f)
        a?.get("app:menu")?.let { m -> for (n in resources.nodo(resources.id(m)).figli) { val id = resources.id(n["android:id"]!!); val q = menu.add(0, id, 0, resources.testoXml(n["android:title"] ?: "")); q.icon = resources.sfondo(n["android:icon"]!!); aggiungi(q as Voce) } }
        addView(riga, FrameLayout.LayoutParams(if (lato) -2 else -1, -2, if (lato) (if (centro) Gravity.CENTER_VERTICAL else Gravity.TOP) or Gravity.CENTER_HORIZONTAL else Gravity.CENTER))
    }
    // la barra si allunga sotto la riga di sistema (e quella di lato sotto la barra di stato), come su Android
    private var extra = 0
    override fun onApplyWindowInsets(i: WindowInsets): WindowInsets { val b = i.getInsets(WindowInsets.Type.systemBars()); if (!lato) { setPadding(paddingLeft, paddingTop, paddingRight, paddingBottom - extra + b.bottom); extra = b.bottom } else { setPadding(paddingLeft, paddingTop - extra + b.top, paddingRight, paddingBottom); extra = b.top }; return i }
    private inner class VoceVista(val v: Voce) : ViewGroup(context) {
        val tondo = View(context).apply { background = GradientDrawable().apply { setColor(resources.coloreStati(ind["android:color"] ?: "#FF4A4458")); cornerRadius = ind["shapeAppearance"]?.let { resources.stile(it.substringAfter('/'))["cornerSize"] }?.let { resources.misura(it) } ?: 999f * d }; alpha = 0f }
        val icona = ImageView(context).apply { setImageDrawable(v.icon); imageTintList = itemIconTintList }
        val nome = TextView(context).apply { text = v.title ?: ""; stileTesto(testo); itemTextColor?.let { setTextColor(it) }; maxLines = 1 }
        val iw = ind["android:width"]?.let { resources.pixel(it) } ?: dp(64f); val ih = ind["android:height"]?.let { resources.pixel(it) } ?: dp(32f)
        init { addView(tondo); addView(icona); addView(nome); isClickable = true; id = v.itemId; contentDescription = v.title }
        // sotto la linea del testo c'è il margine (o la parte bassa delle lettere, se è più grande): BaselineLayout
        private fun sotto(): Int { val b = nome.baseline; return b + maxOf(nome.measuredHeight - b, giu) }
        var scelto = false
        fun scegli(s: Boolean, piano: Boolean) { if (scelto == s) return; scelto = s; icona.isSelected = s; nome.isSelected = s; icona.segnato = s; nome.segnato = s; isSelected = s
            if (!piano) { tondo.alpha = if (s) 1f else 0f; tondo.scaleX = 1f }
            else if (s) { tondo.scaleX = 0.4f; tondo.animate().scaleX(1f).alpha(1f).setDuration(300).setInterpolator(android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)).start() } else tondo.animate().alpha(0f).setDuration(100).start() }
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) { nome.measure(MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(widthMeasureSpec), if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) MeasureSpec.UNSPECIFIED else MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)); val e = MeasureSpec.EXACTLY
            val w = if (MeasureSpec.getMode(widthMeasureSpec) == e) MeasureSpec.getSize(widthMeasureSpec) else maxOf(iw, nome.measuredWidth); tondo.measure(MeasureSpec.makeMeasureSpec(minOf(iw, w - dp(8f)), e), MeasureSpec.makeMeasureSpec(ih, e)); icona.measure(MeasureSpec.makeMeasureSpec(dp(24f), e), MeasureSpec.makeMeasureSpec(dp(24f), e))
            setMeasuredDimension(w, resolveSize(maxOf(if (lato) dp(60f) else minAltezza, su + ih + sotto()), heightMeasureSpec)) }
        // icona in alto a «su», scritta in fondo a «giu», come NavigationBarItemView
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) { val w = r - l; val h = b - t; val ty = su; val tw = tondo.measuredWidth; tondo.layout((w - tw) / 2, ty, (w - tw) / 2 + tw, ty + ih); val q = dp(24f); icona.layout((w - q) / 2, ty + (ih - q) / 2, (w - q) / 2 + q, ty + (ih - q) / 2 + q)
            val nw = nome.measuredWidth; val nh = nome.measuredHeight; val ny = h - sotto(); nome.layout((w - nw) / 2, ny, (w - nw) / 2 + nw, ny + nh) }
    }
    private fun aggiungi(v: Voce) { val x = VoceVista(v); voci.add(x); x.setOnClickListener { if (selectedItemId == v.itemId) { val q = r; if (q != null) q.onNavigationItemReselected(v) else l?.onNavigationItemSelected(v) } else if (l == null || l!!.onNavigationItemSelected(v)) metti(v.itemId, true) }
        riga.addView(x, if (lato) LinearLayout.LayoutParams(dp(80f), -2) else LinearLayout.LayoutParams(0, -2, 1f)); if (voci.size == 1) metti(v.itemId, false) }
    private var ora = 0
    private fun metti(id: Int, piano: Boolean) { ora = id; for (x in voci) x.scegli(x.v.itemId == id, piano) }
    var selectedItemId: Int get() = ora; set(v) { if (v == ora) { voci.firstOrNull { it.v.itemId == v }?.let { l?.onNavigationItemSelected(it.v) }; return }; val x = voci.firstOrNull { it.v.itemId == v } ?: return; if (l == null || l!!.onNavigationItemSelected(x.v)) metti(v, isShown) }
}
