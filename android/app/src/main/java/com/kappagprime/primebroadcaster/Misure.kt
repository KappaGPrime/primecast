// Telefoni con lo schermo più basso del Pixel, Android e iPhone: in diretta i tasti a destra si stringono quanto basta per non finire sotto il microfono
package com.kappagprime.primebroadcaster

import android.view.View
import android.view.ViewGroup

fun stringiTasti(root: View) {
    val col = root.findViewById<ViewGroup?>(R.id.fsRightBtns) ?: return; val cam = root.findViewById<ViewGroup?>(R.id.fsCamBtns) ?: return
    val mic = root.findViewById<View?>(R.id.fsMic) ?: return; val info = root.findViewById<View?>(R.id.fsInfo) ?: return
    if (root.width > root.height || root.height == 0 || mic.height == 0 || col.tag == "stretti") return
    val d = root.resources.displayMetrics.density; val o = IntArray(2); root.getLocationOnScreen(o); val y0 = o[1]; mic.getLocationOnScreen(o)
    val su = info.top + 142 * d; val giu = o[1] - y0 - 8 * d; val serve = 492 * d // dall'ingranaggio all'ultimo tasto della fotocamera, obiettivi compresi
    if (giu - (root.paddingTop + 164 * d) >= 496 * d) return // ci stanno tutti, obiettivi compresi
    // telefoni molto bassi (iPhone SE): i tasti della fotocamera vanno in una seconda colonna, come in orizzontale, e restano grandi
    if ((giu - su) / serve < 0.8f) { col.tag = "stretti"; for ((v, x) in listOf(col to 12f, cam to 66f)) { val p = v.layoutParams as ViewGroup.MarginLayoutParams; p.topMargin = (su - root.paddingTop).toInt(); p.marginEnd = (x * d).toInt(); v.layoutParams = p }; root.requestLayout(); return }
    val f = ((giu - su) / serve).coerceIn(0.7f, 1f); col.tag = "stretti"
    fun s(v: View, primo: Boolean) { val p = v.layoutParams; if (!primo && p.height > 0) { p.width = if (p.width > 0) (p.width * f).toInt() else p.width; p.height = (p.height * f).toInt() }
        if (!primo && p is ViewGroup.MarginLayoutParams) { p.topMargin = (p.topMargin * f).toInt(); p.bottomMargin = (p.bottomMargin * f).toInt() }
        if (!primo) v.setPadding((v.paddingLeft * f).toInt(), (v.paddingTop * f).toInt(), (v.paddingRight * f).toInt(), (v.paddingBottom * f).toInt())
        v.layoutParams = p; if (v is ViewGroup) for (i in 0 until v.childCount) s(v.getChildAt(i), false) }
    s(col, true); s(cam, true)
    (col.layoutParams as ViewGroup.MarginLayoutParams).topMargin = (su - root.paddingTop).toInt(); (cam.layoutParams as ViewGroup.MarginLayoutParams).topMargin = (su - root.paddingTop + 216 * d * f).toInt()
    root.requestLayout()
}
