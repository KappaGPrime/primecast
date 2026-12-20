package com.kappagprime.primebroadcaster

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout

// Apertura della barra per scrivere in chat, come la bozza approvata (regia e diretta):
// un puntino giallo vola dal tasto al bordo destro della barra, da lì una linea luminosa scivola verso
// sinistra per tutta la larghezza, la linea si gonfia con un rimbalzo e diventa la barra, poi la barra
// si compone un pezzo alla volta (prima i tasti a destra, poi il testo che entra da sinistra).
// Chiudendo si fa al contrario: i pezzi spariscono, la barra rientra verso destra nel puntino, il
// puntino torna al tasto. Il puntino e la linea seguono la barra anche mentre la tastiera la sposta.
object ChatBarFx {
    private const val YELLOW = 0xFFFFC83D.toInt()
    private val easeOut = PathInterpolator(0.2f, 0.8f, 0.2f, 1f)
    private val sweep = PathInterpolator(0.55f, 0f, 0.15f, 1f)

    private class Run(val layer: FrameLayout, val anims: MutableList<Animator> = mutableListOf())

    private val runs = HashMap<View, Run>()

    private fun activityOf(c: Context?): Activity? {
        var x = c
        while (x is ContextWrapper) {
            if (x is Activity) return x
            x = x.baseContext
        }
        return null
    }

    private fun rectOf(v: View): IntArray {
        val l = IntArray(2)
        v.getLocationOnScreen(l)
        return intArrayOf(l[0], l[1], v.width, v.height)
    }

    private fun stop(bar: View) {
        runs.remove(bar)?.let { r ->
            r.anims.forEach { it.cancel() }
            (r.layer.parent as? ViewGroup)?.removeView(r.layer)
        }
    }

    private fun layerFor(bar: View): Run? {
        stop(bar)
        val act = activityOf(bar.context) ?: return null
        val decor = act.window.decorView as ViewGroup
        val layer = FrameLayout(act).apply { isClickable = false; isFocusable = false }
        decor.addView(layer, ViewGroup.LayoutParams(-1, -1))
        return Run(layer).also { runs[bar] = it }
    }

    private fun dot(c: Context, d: Float) = View(c).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(YELLOW)
            setStroke((3 * d).toInt(), 0x55FFC83D)
        }
        elevation = 8 * d
    }

    // cx, cy: centro sullo schermo -> posizione nel livello
    private fun place(v: View, layer: View, cx: Float, cy: Float) {
        val l = IntArray(2)
        layer.getLocationOnScreen(l)
        v.x = cx - l[0] - v.width / 2f
        v.y = cy - l[1] - v.height / 2f
    }

    fun open(bar: View, from: View?, pops: List<View>, slide: View?, fromRect: IntArray? = null, onEnd: () -> Unit = {}) {
        val d = bar.resources.displayMetrics.density
        // pezzi nascosti e barra «spenta» finché non arriva la linea
        bar.alpha = 0f
        pops.forEach { it.scaleX = 0f; it.scaleY = 0f }
        slide?.let { it.alpha = 0f; it.translationX = -24 * d }
        val fromR = from?.takeIf { it.isShown && it.width > 0 }?.let { rectOf(it) } ?: fromRect
        bar.post {
            val run = layerFor(bar) ?: run { bar.alpha = 1f; pops.forEach { it.scaleX = 1f; it.scaleY = 1f }; slide?.let { it.alpha = 1f; it.translationX = 0f }; onEnd(); return@post }
            val layer = run.layer
            val size = (14 * d).toInt()
            val dt = dot(bar.context, d)
            layer.addView(dt, FrameLayout.LayoutParams(size, size))
            val line = View(bar.context).apply {
                background = GradientDrawable().apply { cornerRadius = 2 * d; setColor(YELLOW) }
                elevation = 8 * d
                alpha = 0f
            }
            layer.addView(line, FrameLayout.LayoutParams(bar.width, (4 * d).toInt()))
            fun barEnd(): FloatArray {
                val r = rectOf(bar)
                return floatArrayOf(r[0] + r[2] - 23 * d, r[1] + r[3] / 2f)
            }
            val start = fromR?.let { floatArrayOf(it[0] + it[2] / 2f, it[1] + it[3] / 2f) } ?: barEnd()
            dt.alpha = 0f
            layer.post {
                place(dt, layer, start[0], start[1])
                // 1) il puntino vola al bordo destro della barra (che intanto può salire con la tastiera)
                val fly = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 420
                    interpolator = easeOut
                    addUpdateListener {
                        val f = it.animatedValue as Float
                        val e = barEnd()
                        dt.alpha = (f * 6).coerceAtMost(1f)
                        place(dt, layer, start[0] + (e[0] - start[0]) * f, start[1] + (e[1] - start[1]) * f)
                    }
                }
                // 2) la linea scivola da destra verso sinistra per tutta la barra
                val line1 = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 360
                    interpolator = sweep
                    addUpdateListener {
                        val f = it.animatedValue as Float
                        val r = rectOf(bar)
                        line.layoutParams.width.let { w -> if (w != r[2]) { line.layoutParams = line.layoutParams.apply { width = r[2] } } }
                        place(line, layer, r[0] + r[2] / 2f, r[1] + r[3] / 2f)
                        line.pivotX = r[2].toFloat()
                        line.scaleX = f
                        line.alpha = 1f
                        dt.alpha = 1f - f
                        place(dt, layer, barEnd()[0], barEnd()[1])
                    }
                }
                // 3) la linea si gonfia con un rimbalzo e diventa la barra
                val grow = ValueAnimator.ofFloat(0.08f, 1f).apply {
                    duration = 380
                    interpolator = OvershootInterpolator(2.2f)
                    addUpdateListener {
                        bar.pivotY = bar.height / 2f
                        bar.pivotX = bar.width.toFloat()
                        bar.scaleY = it.animatedValue as Float
                        bar.alpha = 1f
                        line.alpha = (1f - it.animatedFraction * 2.5f).coerceAtLeast(0f)
                        val r = rectOf(bar)
                        place(line, layer, r[0] + r[2] / 2f, r[1] + r[3] / 2f)
                    }
                    addListener(object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            bar.scaleY = 1f
                            stop(bar)
                        }
                    })
                }
                run.anims += listOf(fly, line1, grow)
                fly.addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) { if (runs[bar] === run) line1.start() }
                })
                line1.addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (runs[bar] !== run) return
                        grow.start()
                        // 4) i pezzi uno alla volta: tasti da destra, poi il testo da sinistra
                        pops.reversed().forEachIndexed { i, p ->
                            p.animate().scaleX(1f).scaleY(1f).setStartDelay(260L + i * 160L).setDuration(320)
                                .setInterpolator(OvershootInterpolator(3f)).start()
                        }
                        slide?.animate()?.alpha(1f)?.translationX(0f)?.setStartDelay(260L + pops.size * 160L)?.setDuration(360)
                            ?.setInterpolator(DecelerateInterpolator(2f))?.withEndAction(onEnd)?.start() ?: bar.postDelayed(onEnd, 700)
                    }
                })
                fly.start()
            }
        }
    }

    fun close(bar: View, to: View?, toRect: IntArray?, pops: List<View>, slide: View?, onEnd: () -> Unit) {
        val d = bar.resources.displayMetrics.density
        if (!bar.isShown || bar.width <= 0) { onEnd(); return }
        val target = (to?.takeIf { it.isShown && it.width > 0 }?.let { rectOf(it) } ?: toRect)
        // 1) i pezzi spariscono
        pops.forEach { it.animate().scaleX(0f).scaleY(0f).setStartDelay(0).setDuration(150).start() }
        slide?.animate()?.alpha(0f)?.setStartDelay(0)?.setDuration(150)?.start()
        val run = layerFor(bar) ?: run { onEnd(); return }
        val layer = run.layer
        val size = (14 * d).toInt()
        val dt = dot(bar.context, d).apply { alpha = 0f }
        layer.addView(dt, FrameLayout.LayoutParams(size, size))
        var endX = 0f
        var endY = 0f
        // 2) la barra rientra verso destra fino a diventare il puntino
        val shrink = ValueAnimator.ofFloat(1f, 0f).apply {
            startDelay = 120
            duration = 280
            interpolator = PathInterpolator(0.6f, 0f, 0.8f, 0.4f)
            addUpdateListener {
                val f = it.animatedValue as Float
                bar.pivotX = bar.width.toFloat()
                bar.pivotY = bar.height / 2f
                bar.scaleX = f.coerceAtLeast(0.02f)
                bar.scaleY = 0.3f + 0.7f * f
                val r = rectOf(bar)
                endX = r[0] + r[2] - 7 * d
                endY = r[1] + r[3] / 2f
                if (f < 0.25f) dt.alpha = 1f
                place(dt, layer, endX, endY)
            }
        }
        // 3) il puntino torna al tasto da cui era partito
        val back = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 320
            interpolator = PathInterpolator(0.5f, 0f, 0.3f, 1f)
            addUpdateListener {
                val f = it.animatedValue as Float
                val tx = target?.let { t -> t[0] + t[2] / 2f } ?: endX
                val ty = target?.let { t -> t[1] + t[3] / 2f } ?: endY
                place(dt, layer, endX + (tx - endX) * f, endY + (ty - endY) * f)
                if (f > 0.85f) dt.alpha = (1f - f) / 0.15f
            }
        }
        shrink.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                bar.alpha = 0f
                bar.scaleX = 1f
                bar.scaleY = 1f
                if (runs[bar] === run) back.start()
            }
        })
        back.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                stop(bar)
                bar.alpha = 1f
                pops.forEach { it.scaleX = 1f; it.scaleY = 1f }
                slide?.let { it.alpha = 1f; it.translationX = 0f }
                onEnd()
            }
        })
        run.anims += listOf(shrink, back)
        shrink.start()
    }

    // subito pulito (si lascia la scheda, si gira il telefono)
    fun cancel(bar: View) {
        stop(bar)
        bar.alpha = 1f
        bar.scaleX = 1f
        bar.scaleY = 1f
    }
}
