package com.kappagprime.primebroadcaster

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator

// Animazioni piccole e uguali in tutta l'app: tasti che si abbassano al tocco, cose che entrano con un «pop»,
// contenuti che salgono in dissolvenza, pulsazione mentre si parla all'interfono.
object Fx {
    // Il tasto si abbassa un attimo sotto il dito e torna su con un piccolo rimbalzo (il clic funziona come prima)
    @SuppressLint("ClickableViewAccessibility")
    fun press(v: View, depth: Float = 0.94f) {
        v.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> view.animate().scaleX(depth).scaleY(depth).setDuration(90)
                    .setInterpolator(DecelerateInterpolator()).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> view.animate().scaleX(1f).scaleY(1f).setDuration(260)
                    .setInterpolator(OvershootInterpolator(3f)).start()
            }
            false
        }
    }

    // Compare con un «pop» elastico
    fun popIn(v: View) {
        v.scaleX = 0.3f; v.scaleY = 0.3f; v.alpha = 0f
        v.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(380).setInterpolator(OvershootInterpolator(2.6f)).start()
    }

    // Sale dal basso in dissolvenza (contenuto delle schede)
    fun fadeUp(v: View) {
        v.alpha = 0f
        v.translationY = 14 * v.resources.displayMetrics.density
        v.animate().alpha(1f).translationY(0f).setDuration(240).setInterpolator(DecelerateInterpolator(1.6f)).start()
    }

    // Pulsazione continua (es. «Stai parlando…»): si ferma con stopPulse
    fun pulse(v: View) {
        if (v.getTag(R.id.fx_pulse) != null) return
        val a = ValueAnimator.ofFloat(1f, 1.035f).apply {
            duration = 520
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { v.scaleX = it.animatedValue as Float; v.scaleY = it.animatedValue as Float }
            start()
        }
        v.setTag(R.id.fx_pulse, a)
    }

    fun stopPulse(v: View) {
        (v.getTag(R.id.fx_pulse) as? ValueAnimator)?.cancel()
        v.setTag(R.id.fx_pulse, null)
        v.animate().scaleX(1f).scaleY(1f).setDuration(150).start()
    }
}
