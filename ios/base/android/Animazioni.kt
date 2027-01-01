package android.animation

import pb.ponte.sistema

fun interface TimeInterpolator { fun getInterpolation(x: Float): Float }

// Un solo orologio per tutte le animazioni: batte a ogni fotogramma
object Orologio {
    private val vive = ArrayList<Animator>()
    private var atteso = false
    internal fun aggiungi(a: Animator) { if (a !in vive) vive.add(a); pianifica() }
    internal fun togli(a: Animator) { vive.remove(a) }
    private fun pianifica() { if (atteso || vive.isEmpty()) return; atteso = true; val f = android.view.Window.aperte.lastOrNull()?.nativa; if (f != null) f.fotogramma { batti() } else sistema.principale(16) { batti() } }
    fun batti() { atteso = false; val t = sistema.adesso(); for (a in vive.toList()) a.passo(t); pianifica() }
}

abstract class Animator {
    interface AnimatorListener { fun onAnimationStart(animation: Animator); fun onAnimationEnd(animation: Animator); fun onAnimationCancel(animation: Animator); fun onAnimationRepeat(animation: Animator) }
    internal val ascolta = ArrayList<AnimatorListener>()
    fun addListener(l: AnimatorListener) { ascolta.add(l) }
    fun removeListener(l: AnimatorListener) { ascolta.remove(l) }
    fun removeAllListeners() { ascolta.clear() }
    abstract var duration: Long
    open var startDelay = 0L
    abstract val isRunning: Boolean
    open val isStarted get() = isRunning
    abstract fun start(); abstract fun cancel(); abstract fun end()
    internal abstract fun passo(t: Long)
}
open class AnimatorListenerAdapter : Animator.AnimatorListener { override fun onAnimationStart(animation: Animator) {}; override fun onAnimationEnd(animation: Animator) {}; override fun onAnimationCancel(animation: Animator) {}; override fun onAnimationRepeat(animation: Animator) {} }

open class ValueAnimator : Animator() {
    fun interface AnimatorUpdateListener { fun onAnimationUpdate(a: ValueAnimator) }
    companion object { const val RESTART = 1; const val REVERSE = 2; const val INFINITE = -1
        fun ofFloat(vararg v: Float) = ValueAnimator().apply { f = v }
        fun ofInt(vararg v: Int) = ValueAnimator().apply { f = FloatArray(v.size) { v[it].toFloat() }; intero = true }
        fun ofArgb(vararg v: Int) = ValueAnimator().apply { c = v }
        fun areAnimatorsEnabled() = true }
    internal var f = FloatArray(0); internal var intero = false; internal var c: IntArray? = null
    override var duration = 300L
    fun setDuration(d: Long): ValueAnimator { duration = d; return this }
    var interpolator: TimeInterpolator? = android.view.animation.AccelerateDecelerateInterpolator()
    var repeatMode = RESTART; var repeatCount = 0
    private val agg = ArrayList<AnimatorUpdateListener>()
    fun addUpdateListener(l: AnimatorUpdateListener) { agg.add(l) }
    fun removeAllUpdateListeners() { agg.clear() }
    var animatedFraction = 0f; private set
    var animatedValue: Any = 0f; private set
    private var t0 = -1L; private var on = false; private var giro = 0; private var partita = false
    override val isRunning get() = on
    var currentPlayTime: Long
        get() = if (t0 < 0) 0 else sistema.adesso() - t0
        set(v) { t0 = sistema.adesso() - v; metti((v.toFloat() / maxOf(1, duration)).coerceIn(0f, 1f)) }
    protected open fun applica(v: Any) {}
    private fun metti(x: Float) {
        val q = interpolator?.getInterpolation(x) ?: x; animatedFraction = q
        val cc = c
        animatedValue = if (cc != null) { val (i, r) = tratto(cc.size, q); misto(cc[i], cc[minOf(i + 1, cc.size - 1)], r) }
            else if (f.size == 1) f[0].let { if (intero) it.toInt() else it } else { val (i, r) = tratto(f.size, q); val v = f[i] + (f[minOf(i + 1, f.size - 1)] - f[i]) * r; if (intero) v.toInt() else v }
        applica(animatedValue); for (l in agg.toList()) l.onAnimationUpdate(this)
    }
    private fun tratto(n: Int, q: Float): Pair<Int, Float> { if (n <= 2) return 0 to q; val p = q * (n - 1); val i = p.toInt().coerceIn(0, n - 2); return i to (p - i) }
    private fun misto(a: Int, b: Int, r: Float): Int { var o = 0; for (s in intArrayOf(24, 16, 8, 0)) { val x = (a ushr s) and 255; val y = (b ushr s) and 255; o = o or ((x + (y - x) * r).toInt().coerceIn(0, 255) shl s) }; return o }
    override fun start() { Orologio.togli(this); on = true; giro = 0; partita = false; t0 = sistema.adesso() + startDelay; if (startDelay == 0L) { inizia(); metti(0f) }; Orologio.aggiungi(this) }
    private fun inizia() { if (!partita) { partita = true; for (l in ascolta.toList()) l.onAnimationStart(this) } }
    override fun passo(t: Long) {
        if (!on) { Orologio.togli(this); return }
        if (t < t0) return
        inizia()
        val d = maxOf(1L, duration); var n = ((t - t0) / d).toInt(); var x = ((t - t0) % d) / d.toFloat()
        val max = if (repeatCount < 0) Int.MAX_VALUE else repeatCount
        if (n > max) { metti(if (repeatMode == REVERSE && max % 2 == 1) 0f else 1f); on = false; Orologio.togli(this); for (l in ascolta.toList()) l.onAnimationEnd(this); return }
        if (n > giro) { giro = n; for (l in ascolta.toList()) l.onAnimationRepeat(this) }
        if (repeatMode == REVERSE && n % 2 == 1) x = 1 - x
        metti(x)
    }
    override fun cancel() { if (!on) return; on = false; Orologio.togli(this); for (l in ascolta.toList()) l.onAnimationCancel(this); for (l in ascolta.toList()) l.onAnimationEnd(this) }
    override fun end() { if (!on) start(); metti(1f); on = false; Orologio.togli(this); for (l in ascolta.toList()) l.onAnimationEnd(this) }
    fun reverse() { val g = f.reversedArray(); f = g; start() }
}
class ObjectAnimator private constructor(val v: android.view.View, val prop: String) : ValueAnimator() {
    override fun applica(v: Any) { val x = v as? Float ?: return; val o = this.v; when (prop) { "alpha" -> o.alpha = x; "translationX" -> o.translationX = x; "translationY" -> o.translationY = x; "scaleX" -> o.scaleX = x; "scaleY" -> o.scaleY = x; "rotation" -> o.rotation = x } }
    companion object { fun ofFloat(v: Any?, p: String, vararg f: Float): ObjectAnimator = ObjectAnimator(v as android.view.View, p).apply { this.f = if (f.size == 1) floatArrayOf(when (p) { "alpha" -> v.alpha; "translationX" -> v.translationX; "translationY" -> v.translationY; "scaleX" -> v.scaleX; "scaleY" -> v.scaleY; else -> v.rotation }, f[0]) else f }
        fun ofFloat(v: Any?, p: android.util.Property<*, *>, vararg f: Float) = ofFloat(v, p.name, *f) }
}
class AnimatorSet : Animator() {
    private val l = ArrayList<Animator>(); private var insieme = true; private var k = 0; private var on = false; private var d = -1L
    override var duration: Long get() = d; set(v) { d = v }
    fun setDuration(v: Long): AnimatorSet { d = v; return this }
    var interpolator: TimeInterpolator? = null
    override val isRunning get() = on
    fun playTogether(vararg a: Animator) { l.clear(); l.addAll(a); insieme = true }
    fun playTogether(a: Collection<Animator>) { l.clear(); l.addAll(a); insieme = true }
    fun playSequentially(vararg a: Animator) { l.clear(); l.addAll(a); insieme = false }
    fun playSequentially(a: List<Animator>) { l.clear(); l.addAll(a); insieme = false }
    private var resta = 0
    override fun start() { on = true; if (d >= 0) for (a in l) a.duration = d; if (interpolator != null) for (a in l) (a as? ValueAnimator)?.interpolator = interpolator; if (startDelay > 0) for (a in (if (insieme) l else l.take(1))) a.startDelay += startDelay
        for (x in ascolta.toList()) x.onAnimationStart(this); if (insieme) { resta = l.size; for (a in l) parti(a) { if (--resta == 0) finita() } } else { k = 0; avanti() } }
    private fun parti(a: Animator, f: () -> Unit) { val z = object : AnimatorListenerAdapter() { override fun onAnimationEnd(animation: Animator) { a.removeListener(this); if (on) f() } }; a.addListener(z); a.start() }
    private fun avanti() { if (!on) return; if (k >= l.size) return finita(); parti(l[k++]) { avanti() } }
    private fun finita() { on = false; for (x in ascolta.toList()) x.onAnimationEnd(this) }
    override fun cancel() { if (!on) return; on = false; for (a in l) a.cancel(); for (x in ascolta.toList()) x.onAnimationCancel(this); for (x in ascolta.toList()) x.onAnimationEnd(this) }
    override fun end() { for (a in l) a.end(); finita() }
    override fun passo(t: Long) {}
}
class ArgbEvaluator { fun evaluate(r: Float, a: Any, b: Any): Any = ValueAnimator.ofArgb(a as Int, b as Int).let { var o = 0; for (s in intArrayOf(24, 16, 8, 0)) { val x = (a ushr s) and 255; val y = (b ushr s) and 255; o = o or ((x + (y - x) * r).toInt() shl s) }; o } }
class LayoutTransition
