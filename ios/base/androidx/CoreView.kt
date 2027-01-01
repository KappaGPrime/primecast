package androidx.core.view

import android.view.View
import android.view.Window
import android.view.WindowInsets
import androidx.core.graphics.Insets

class WindowInsetsCompat(val vere: WindowInsets) {
    object Type { fun statusBars() = 1; fun navigationBars() = 2; fun systemBars() = 7; fun ime() = 8; fun displayCutout() = 128; fun systemGestures() = 16; fun tappableElement() = 64 }
    fun getInsets(t: Int): Insets = vere.getInsets(t)
    fun getInsetsIgnoringVisibility(t: Int): Insets = WindowInsets(pb.ponte.sistema.bordi, 0).getInsets(t)
    fun isVisible(t: Int) = vere.isVisible(t)
    fun toWindowInsets(): WindowInsets? = vere
    companion object { val CONSUMED = WindowInsetsCompat(WindowInsets(intArrayOf(0, 0, 0, 0), 0)); fun toWindowInsetsCompat(w: WindowInsets, v: View? = null) = WindowInsetsCompat(w) }
}
class WindowInsetsAnimationCompat(val typeMask: Int, val interpolator: Any?, val durationMillis: Long) { var fraction = 0f; val interpolatedFraction get() = fraction; var alpha = 1f
    class BoundsCompat(val lowerBound: Insets, val upperBound: Insets)
    abstract class Callback(val dispatchMode: Int) { companion object { const val DISPATCH_MODE_STOP = 0; const val DISPATCH_MODE_CONTINUE_ON_SUBTREE = 1 }
        open fun onPrepare(animation: WindowInsetsAnimationCompat) {}
        open fun onStart(animation: WindowInsetsAnimationCompat, bounds: BoundsCompat): BoundsCompat = bounds
        abstract fun onProgress(insets: WindowInsetsCompat, runningAnimations: MutableList<WindowInsetsAnimationCompat>): WindowInsetsCompat
        open fun onEnd(animation: WindowInsetsAnimationCompat) {} } }
fun interface OnApplyWindowInsetsListener { fun onApplyWindowInsets(v: View, i: WindowInsetsCompat): WindowInsetsCompat }
object ViewCompat {
    fun setOnApplyWindowInsetsListener(v: View, l: OnApplyWindowInsetsListener?) { v.suBordi = l?.let { q -> { x, i -> q.onApplyWindowInsets(x, WindowInsetsCompat(i)).vere } } }
    fun setWindowInsetsAnimationCallback(v: View, c: WindowInsetsAnimationCompat.Callback?) { v.suTastiera = c }
    fun dispatchApplyWindowInsets(v: View, i: WindowInsetsCompat): WindowInsetsCompat = WindowInsetsCompat(v.dispatchApplyWindowInsets(i.vere))
    fun requestApplyInsets(v: View) = v.requestApplyInsets()
    fun getRootWindowInsets(v: View): WindowInsetsCompat? = v.rootWindowInsets?.let { WindowInsetsCompat(it) }
    fun setBackgroundTintList(v: View, c: android.content.res.ColorStateList?) { v.backgroundTintList = c }
    fun generateViewId() = View.generateViewId()
    fun setElevation(v: View, f: Float) { v.elevation = f }
}
object WindowCompat { fun setDecorFitsSystemWindows(w: Window, b: Boolean) {}; fun getInsetsController(w: Window, v: View) = WindowInsetsControllerCompat(w, v); fun enableEdgeToEdge(w: Window) {} }
class WindowInsetsControllerCompat(val w: Window, val v: View) { var systemBarsBehavior = 0; var isAppearanceLightStatusBars = false; var isAppearanceLightNavigationBars = false
    fun hide(t: Int) { if (t and 8 != 0) pb.ponte.sistema.tastieraVia(); if (t and 7 != 0) w.barreVia = true }
    fun show(t: Int) { if (t and 7 != 0) w.barreVia = false }
    companion object { const val BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE = 2; const val BEHAVIOR_DEFAULT = 1 } }
object LayoutInflaterCompat { fun setFactory2(l: android.view.LayoutInflater, f: android.view.LayoutInflater.Factory2) { l.factory2 = f } }
object GravityCompat { const val START = 0x00800003; const val END = 0x00800005 }
var View.isVisible: Boolean get() = visibility == View.VISIBLE; set(v) { visibility = if (v) View.VISIBLE else View.GONE }
var View.isGone: Boolean get() = visibility == View.GONE; set(v) { visibility = if (v) View.GONE else View.VISIBLE }
