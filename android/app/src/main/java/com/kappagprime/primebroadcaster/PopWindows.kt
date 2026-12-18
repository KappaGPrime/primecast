package com.kappagprime.primebroadcaster

import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowManager
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

// Tutte le finestre che si aprono nell'app (avvisi, scelte, impostazioni, fogli dal basso) escono dal punto
// che hai toccato: un puntino minuscolo che cresce con un movimento a molla, supera appena la sua misura e
// si assesta con un rimbalzo morbido (come la bozza «Titolo e categoria»). Chiudendole rientrano nello stesso punto.
// Funziona per tutte insieme: si mette tra l'app e il gestore delle finestre di Android.
class PopWindows(private val base: WindowManager) : WindowManager by base {
    companion object {
        // ultimo tocco sullo schermo (lo registra l'activity)
        @JvmStatic var touchX = -1f
        @JvmStatic var touchY = -1f
        @JvmStatic var touchAt = 0L

        // molla uguale alla bozza: smorzamento 0,62, frequenza 8, 1,2 secondi
        private const val Z = 0.62
        private const val W = 8.0
        private val WD = W * sqrt(1 - Z * Z)
        fun spring(t: Double) = 1 - exp(-Z * W * t) * (cos(WD * t) + Z * W / WD * sin(WD * t))
        val SPRING = TimeInterpolator { f -> spring(f * 1.2).toFloat() }
        private const val SMALL = 0.025f
    }

    private class Pop(val dx: Float, val dy: Float, val dim: Float, var anim: ValueAnimator? = null)
    private val pops = HashMap<View, Pop>()
    private val leaving = HashMap<View, ValueAnimator>()

    private fun isDialog(p: ViewGroup.LayoutParams?) =
        p is WindowManager.LayoutParams && p.type == WindowManager.LayoutParams.TYPE_APPLICATION

    override fun addView(view: View, params: ViewGroup.LayoutParams) {
        // la stessa finestra riaperta mentre stava ancora rientrando: si toglie subito quella vecchia
        leaving.remove(view)?.let { it.cancel(); try { base.removeViewImmediate(view) } catch (_: Exception) {} }
        if (!isDialog(params)) return base.addView(view, params)
        val lp = params as WindowManager.LayoutParams
        lp.windowAnimations = 0 // niente animazione di Android: c'è la nostra
        val dim = if (lp.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND != 0) lp.dimAmount else 0f
        view.alpha = 0f
        base.addView(view, lp)
        view.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                view.viewTreeObserver.removeOnPreDrawListener(this)
                startIn(view, (view.layoutParams as? WindowManager.LayoutParams) ?: lp, dim)
                return false
            }
        })
    }

    private fun startIn(view: View, lp: WindowManager.LayoutParams, dim: Float) {
        val loc = IntArray(2)
        view.getLocationOnScreen(loc)
        val cx = loc[0] + view.width / 2f
        val cy = loc[1] + view.height / 2f
        val recent = SystemClock.uptimeMillis() - touchAt < 1500 && touchX >= 0
        val dx = if (recent) touchX - cx else 0f
        val dy = if (recent) touchY - cy else 0f
        val pop = Pop(dx, dy, dim)
        pops[view] = pop
        view.pivotX = view.width / 2f
        view.pivotY = view.height / 2f
        val x0 = lp.x
        val y0 = lp.y
        val ySign = if (lp.gravity and Gravity.VERTICAL_GRAVITY_MASK == Gravity.BOTTOM) -1 else 1
        fun frame(q: Float) {
            // sempre i parametri attuali della finestra (la finestra può averli cambiati dopo l'apertura)
            val lp = (view.layoutParams as? WindowManager.LayoutParams) ?: lp
            val s = SMALL + (1 - SMALL) * q
            view.scaleX = s; view.scaleY = s
            lp.x = x0 + (dx * (1 - q)).toInt()
            lp.y = y0 + (ySign * dy * (1 - q)).toInt()
            if (pop.dim > 0) lp.dimAmount = pop.dim * q.coerceIn(0f, 1f)
            try { base.updateViewLayout(view, lp) } catch (_: Exception) {}
        }
        frame(0f)
        view.alpha = 1f
        pop.anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1200
            interpolator = SPRING
            addUpdateListener { frame(it.animatedValue as Float) }
            start()
        }
    }

    private fun leave(view: View, remove: () -> Unit) {
        val pop = pops.remove(view)
        val lp = view.layoutParams as? WindowManager.LayoutParams
        if (pop == null || lp == null || !view.isAttachedToWindow) return remove()
        pop.anim?.cancel()
        // mentre rientra non si tocca più
        lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        val x1 = lp.x
        val y1 = lp.y
        val ySign = if (lp.gravity and Gravity.VERTICAL_GRAVITY_MASK == Gravity.BOTTOM) -1 else 1
        val a = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 400
            addUpdateListener {
                val lp = (view.layoutParams as? WindowManager.LayoutParams) ?: lp
                val f = it.animatedValue as Float
                val q = f * f * f // parte piano e accelera verso il punto da cui era uscita
                val s = 1 - (1 - SMALL) * q
                view.scaleX = s; view.scaleY = s
                lp.x = x1 + (pop.dx * q).toInt()
                lp.y = y1 + (ySign * pop.dy * q).toInt()
                if (pop.dim > 0) lp.dimAmount = pop.dim * (1 - f)
                try { base.updateViewLayout(view, lp) } catch (_: Exception) {}
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                private var done = false
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (done) return
                    done = true
                    view.alpha = 0f
                    if (leaving.remove(view) != null) remove()
                }
            })
        }
        leaving[view] = a
        a.start()
    }

    override fun removeViewImmediate(view: View) {
        if (!pops.containsKey(view)) return base.removeViewImmediate(view)
        leave(view) { try { base.removeViewImmediate(view) } catch (_: Exception) {} }
    }

    override fun removeView(view: View) {
        if (!pops.containsKey(view)) return base.removeView(view)
        leave(view) { try { base.removeView(view) } catch (_: Exception) {} }
    }
}
