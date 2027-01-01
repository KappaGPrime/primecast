package android.view.animation

import android.animation.TimeInterpolator

typealias Interpolator = TimeInterpolator
class LinearInterpolator : TimeInterpolator { override fun getInterpolation(x: Float) = x }
class AccelerateDecelerateInterpolator : TimeInterpolator { override fun getInterpolation(x: Float) = (kotlin.math.cos((x + 1) * kotlin.math.PI) / 2).toFloat() + 0.5f }
class DecelerateInterpolator(val f: Float = 1f) : TimeInterpolator { override fun getInterpolation(x: Float) = if (f == 1f) 1 - (1 - x) * (1 - x) else (1 - kotlin.math.exp(2.0 * f * kotlin.math.ln(maxOf(1e-9, (1 - x).toDouble())))).toFloat() }
class AccelerateInterpolator(val f: Float = 1f) : TimeInterpolator { override fun getInterpolation(x: Float) = if (f == 1f) x * x else kotlin.math.exp(2.0 * f * kotlin.math.ln(maxOf(1e-9, x.toDouble()))).toFloat() }
class OvershootInterpolator(val t: Float = 2f) : TimeInterpolator { override fun getInterpolation(x: Float): Float { val q = x - 1; return q * q * ((t + 1) * q + t) + 1 } }
class PathInterpolator(val x1: Float, val y1: Float, val x2: Float, val y2: Float) : TimeInterpolator {
    private fun b(t: Float, a: Float, c: Float) = 3 * (1 - t) * (1 - t) * t * a + 3 * (1 - t) * t * t * c + t * t * t
    override fun getInterpolation(x: Float): Float { var lo = 0f; var hi = 1f; repeat(22) { val m = (lo + hi) / 2; if (b(m, x1, x2) < x) lo = m else hi = m }; return b((lo + hi) / 2, y1, y2) }
}
class BounceInterpolator : TimeInterpolator { private fun b(t: Float) = t * t * 8; override fun getInterpolation(x: Float): Float { val t = x * 1.1226f; return if (t < 0.3535f) b(t) else if (t < 0.7408f) b(t - 0.54719f) + 0.7f else if (t < 0.9644f) b(t - 0.8526f) + 0.9f else b(t - 1.0435f) + 0.95f } }
class CycleInterpolator(val c: Float) : TimeInterpolator { override fun getInterpolation(x: Float) = kotlin.math.sin(2 * c * kotlin.math.PI * x).toFloat() }
