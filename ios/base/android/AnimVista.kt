package android.view

import android.animation.*
import pb.ponte.sistema

class ViewPropertyAnimator(private val v: View) {
    private class P(val nome: String, val a: Float)
    private val nuove = ArrayList<P>()
    private val vive = HashMap<String, ValueAnimator>()
    private var dur = 300L; private var rit = 0L; private var inter: TimeInterpolator? = null; private var fine: Runnable? = null; private var inizio: Runnable? = null; private var asc: Animator.AnimatorListener? = null; private var agg: ValueAnimator.AnimatorUpdateListener? = null
    private var pronta: Any? = null
    private fun p(n: String, a: Float): ViewPropertyAnimator { nuove.removeAll { it.nome == n }; nuove.add(P(n, a)); if (pronta == null) pronta = sistema.principale(0) { start() }; return this }
    fun alpha(f: Float) = p("alpha", f); fun scaleX(f: Float) = p("scaleX", f); fun scaleY(f: Float) = p("scaleY", f); fun translationX(f: Float) = p("translationX", f); fun translationY(f: Float) = p("translationY", f); fun rotation(f: Float) = p("rotation", f); fun rotationBy(f: Float) = p("rotation", v.rotation + f)
    fun translationYBy(f: Float) = p("translationY", v.translationY + f); fun x(f: Float) = p("translationX", f - v.left); fun y(f: Float) = p("translationY", f - v.top)
    fun setDuration(d: Long): ViewPropertyAnimator { dur = d; return this }
    fun setStartDelay(d: Long): ViewPropertyAnimator { rit = d; return this }
    fun setInterpolator(i: TimeInterpolator?): ViewPropertyAnimator { inter = i; return this }
    fun withEndAction(r: Runnable?): ViewPropertyAnimator { fine = r; return this }
    fun withStartAction(r: Runnable?): ViewPropertyAnimator { inizio = r; return this }
    fun setListener(l: Animator.AnimatorListener?): ViewPropertyAnimator { asc = l; return this }
    fun setUpdateListener(l: ValueAnimator.AnimatorUpdateListener?): ViewPropertyAnimator { agg = l; return this }
    fun withLayer() = this
    private fun ora(n: String) = when (n) { "alpha" -> v.alpha; "scaleX" -> v.scaleX; "scaleY" -> v.scaleY; "translationX" -> v.translationX; "translationY" -> v.translationY; else -> v.rotation }
    private fun metti(n: String, f: Float) { when (n) { "alpha" -> v.alpha = f; "scaleX" -> v.scaleX = f; "scaleY" -> v.scaleY = f; "translationX" -> v.translationX = f; "translationY" -> v.translationY = f; else -> v.rotation = f } }
    fun start() {
        pronta?.let { sistema.annulla(it) }; pronta = null
        if (nuove.isEmpty()) { return }
        val l = nuove.toList(); nuove.clear(); val f = fine; fine = null; val g = inizio; inizio = null; val u = agg; val q = asc; asc = null
        for (x in l) vive.remove(x.nome)?.let { it.removeAllListeners(); it.cancel() }
        val da = l.map { ora(it.nome) }
        var annullata = false
        val a = ValueAnimator.ofFloat(0f, 1f).apply { duration = dur; startDelay = rit; interpolator = inter ?: android.view.animation.AccelerateDecelerateInterpolator() }
        a.addUpdateListener { z -> val t = z.animatedValue as Float; for ((i, x) in l.withIndex()) if (vive[x.nome] === a) metti(x.nome, da[i] + (x.a - da[i]) * t); u?.onAnimationUpdate(z) }
        a.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationStart(animation: Animator) { g?.run(); q?.onAnimationStart(animation) }
            override fun onAnimationCancel(animation: Animator) { annullata = true; q?.onAnimationCancel(animation) }
            override fun onAnimationEnd(animation: Animator) { for (x in l) if (vive[x.nome] === a) vive.remove(x.nome); if (!annullata) f?.run(); q?.onAnimationEnd(animation) }
        })
        for (x in l) vive[x.nome] = a
        rit = 0
        a.start()
    }
    fun cancel() { pronta?.let { sistema.annulla(it) }; pronta = null; nuove.clear(); for (a in vive.values.toSet()) a.cancel(); vive.clear() }
}
