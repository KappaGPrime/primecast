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
    // ultimo tocco sullo schermo (lo registra l'activity): da lì escono le finestre
    @JvmStatic var touchX = -1f
    @JvmStatic var touchY = -1f
    @JvmStatic var touchAt = 0L

    // molla uguale alla bozza «Titolo e categoria»: smorzamento 0,62, frequenza 8, 1,2 secondi
    private const val Z = 0.62
    private const val W = 8.0
    private val WD = W * kotlin.math.sqrt(1 - Z * Z)
    private fun spring(t: Double) = 1 - kotlin.math.exp(-Z * W * t) * (kotlin.math.cos(WD * t) + Z * W / WD * kotlin.math.sin(WD * t))
    val SPRING = android.animation.TimeInterpolator { f -> spring(f * 1.2).toFloat() }
    private const val SMALL = 0.025f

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

    // ------------------------------------------------------------------------------------------------
    // Finestre (avvisi, scelte, fogli dal basso): escono come un puntino dal punto toccato, crescono a molla
    // e si assestano con un rimbalzo; chiudendole rientrano rimpicciolendosi nello stesso punto.
    fun pop(d: android.app.Dialog) {
        val win = d.window ?: return d.show()
        win.setWindowAnimations(0)
        d.show()
        val decor = win.decorView
        if (decor.getTag(R.id.fx_pop) != null) { // già preparata (riaperta): ripete solo l'entrata
            (decor.getTag(R.id.fx_pop) as PopState).pending = true
            decor.alpha = 0f
            return
        }
        val st = PopState(win)
        decor.setTag(R.id.fx_pop, st)
        st.pending = true
        decor.alpha = 0f
        decor.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (!decor.isAttachedToWindow) return true
                if (st.pending) {
                    st.pending = false
                    popIn(decor, st)
                    return false
                }
                if (st.anim?.isRunning != true) {
                    val l = IntArray(2); decor.getLocationOnScreen(l)
                    st.screenX = l[0]; st.screenY = l[1]
                }
                return true
            }
        })
        decor.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) { popOut(decor, st) }
        })
    }

    private class PopState(val win: android.view.Window) {
        var pending = false
        var dx = 0f
        var dy = 0f
        var dim = 0f
        var screenX = 0
        var screenY = 0
        var anim: ValueAnimator? = null
    }

    private fun popIn(decor: View, st: PopState) {
        val lp = st.win.attributes
        val l = IntArray(2); decor.getLocationOnScreen(l)
        st.screenX = l[0]; st.screenY = l[1]
        val cx = l[0] + decor.width / 2f
        val cy = l[1] + decor.height / 2f
        val recent = android.os.SystemClock.uptimeMillis() - touchAt < 1500 && touchX >= 0
        st.dx = if (recent) touchX - cx else 0f
        st.dy = if (recent) touchY - cy else 0f
        st.dim = if (lp.flags and android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND != 0) lp.dimAmount else 0f
        val x0 = lp.x
        val y0 = lp.y
        val ySign = if (lp.gravity and android.view.Gravity.VERTICAL_GRAVITY_MASK == android.view.Gravity.BOTTOM) -1 else 1
        decor.pivotX = decor.width / 2f
        decor.pivotY = decor.height / 2f
        fun frame(q: Float) {
            val s = SMALL + (1 - SMALL) * q
            decor.scaleX = s; decor.scaleY = s
            val a = st.win.attributes
            a.x = x0 + (st.dx * (1 - q)).toInt()
            a.y = y0 + (ySign * st.dy * (1 - q)).toInt()
            if (st.dim > 0) a.dimAmount = st.dim * q.coerceIn(0f, 1f)
            st.win.attributes = a
        }
        frame(0f)
        decor.alpha = 1f
        st.anim?.cancel()
        st.anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1200
            interpolator = SPRING
            addUpdateListener { if (decor.isAttachedToWindow) frame(it.animatedValue as Float) }
            start()
        }
    }

    // La finestra è già chiusa: al suo posto una «foto» identica rientra nel punto da cui era uscita
    private fun popOut(decor: View, st: PopState) {
        st.anim?.cancel()
        val act = activityOf(decor.context) ?: return
        if (act.isFinishing || act.isDestroyed || decor.width <= 0 || decor.height <= 0) return
        val bmp = try {
            android.graphics.Bitmap.createBitmap(decor.width, decor.height, android.graphics.Bitmap.Config.ARGB_8888).also {
                val c = android.graphics.Canvas(it)
                c.scale(1f / decor.scaleX.coerceAtLeast(0.01f), 1f / decor.scaleY.coerceAtLeast(0.01f), decor.width / 2f, decor.height / 2f)
                decor.draw(c)
            }
        } catch (_: Throwable) { return }
        val root = act.window.decorView as? android.view.ViewGroup ?: return
        val rl = IntArray(2); root.getLocationOnScreen(rl)
        val layer = android.widget.FrameLayout(act)
        val dim = View(act).apply { setBackgroundColor(android.graphics.Color.BLACK); alpha = st.dim }
        layer.addView(dim, android.widget.FrameLayout.LayoutParams(-1, -1))
        val img = android.widget.ImageView(act).apply { setImageBitmap(bmp) }
        layer.addView(img, android.widget.FrameLayout.LayoutParams(decor.width, decor.height).apply {
            leftMargin = st.screenX - rl[0]; topMargin = st.screenY - rl[1]
        })
        root.addView(layer, android.view.ViewGroup.LayoutParams(-1, -1))
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 400
            addUpdateListener {
                val f = it.animatedValue as Float
                val q = f * f * f // parte piano e accelera verso il punto da cui era uscita
                val s = 1 - (1 - SMALL) * q
                img.scaleX = s; img.scaleY = s
                img.translationX = st.dx * q
                img.translationY = st.dy * q
                dim.alpha = st.dim * (1 - f)
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    root.removeView(layer)
                    bmp.recycle()
                }
            })
            start()
        }
    }

    private fun activityOf(c: android.content.Context?): android.app.Activity? {
        var x = c
        while (x is android.content.ContextWrapper) {
            if (x is android.app.Activity) return x
            x = x.baseContext
        }
        return null
    }
}

// .pop() al posto di .show(): la finestra si apre con il movimento a molla
fun androidx.appcompat.app.AlertDialog.Builder.pop(): androidx.appcompat.app.AlertDialog = create().also { Fx.pop(it) }
fun <T : android.app.Dialog> T.pop(): T = also { Fx.pop(it) }
