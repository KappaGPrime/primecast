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
        val st = (decor.getTag(R.id.fx_pop) as? PopState) ?: PopState(win).also { s0 ->
            decor.setTag(R.id.fx_pop, s0)
            // una volta sola per finestra: quando si chiude, rientra nel punto da cui è uscita
            decor.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {}
                override fun onViewDetachedFromWindow(v: View) { popOut(decor, s0) }
            })
        }
        decor.alpha = 0f
        val a = win.attributes
        st.dim = if (a.flags and android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND != 0) a.dimAmount else if (st.dim > 0) st.dim else 0f
        if (st.dim > 0) win.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        // a ogni apertura (anche della stessa finestra) si aspetta che sia misurata, poi parte la molla
        decor.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                decor.viewTreeObserver.removeOnPreDrawListener(this)
                if (!decor.isAttachedToWindow) { decor.alpha = 1f; return true }
                // finestre a tutto schermo (es. Impostazioni diretta): si anima la finestra vera, che copre
                // già tutto. Con la «foto» sotto, la finestra vuota davanti restava nera per un secondo e mezzo.
                val dm = decor.resources.displayMetrics
                if (decor.width >= dm.widthPixels * 0.95f && decor.height >= dm.heightPixels * 0.85f) {
                    popInFull(decor, st)
                    return true
                }
                // la «foto» si fa dopo due fotogrammi (ancora invisibili): prima i tasti e le scritte
                // della finestra non erano tutti al loro posto e comparivano un attimo dopo
                decor.postOnAnimation { decor.postOnAnimation { if (decor.isAttachedToWindow) popIn(decor, st) } }
                return true
            }
        })
    }

    private class PopState(val win: android.view.Window) {
        var dx = 0f
        var dy = 0f
        var dim = 0f
        var screenX = 0
        var screenY = 0
        var anim: ValueAnimator? = null
        var layer: View? = null
    }

    private fun popInFull(decor: View, st: PopState) {
        // la finestra deve lasciar vedere l'app dietro mentre cresce (lo sfondo vero torna alla fine)
        val oldBg = decor.background
        st.win.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
        st.win.setFormat(android.graphics.PixelFormat.TRANSLUCENT)
        val l = IntArray(2); decor.getLocationOnScreen(l)
        st.screenX = l[0]; st.screenY = l[1]
        val recent = android.os.SystemClock.uptimeMillis() - touchAt < 1500 && touchX >= 0
        st.dx = if (recent) touchX - (l[0] + decor.width / 2f) else 0f
        st.dy = if (recent) touchY - (l[1] + decor.height / 2f) else 0f
        decor.pivotX = decor.width / 2f; decor.pivotY = decor.height / 2f
        decor.scaleX = SMALL; decor.scaleY = SMALL
        decor.translationX = st.dx; decor.translationY = st.dy
        decor.alpha = 1f
        st.anim?.cancel()
        st.anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1200
            interpolator = SPRING
            addUpdateListener {
                val q = it.animatedValue as Float
                val sc = SMALL + (1 - SMALL) * q
                decor.scaleX = sc; decor.scaleY = sc
                decor.translationX = st.dx * (1 - q)
                decor.translationY = st.dy * (1 - q)
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    decor.scaleX = 1f; decor.scaleY = 1f; decor.translationX = 0f; decor.translationY = 0f
                    if (decor.isAttachedToWindow && oldBg != null) st.win.setBackgroundDrawable(oldBg)
                }
            })
            start()
        }
    }

    // Entrata: una «foto» della finestra vola fluida dal punto toccato (come la chiusura), poi al suo posto
    // compare la finestra vera. Spostare la finestra vera fotogramma per fotogramma faceva gli scatti.
    private fun popIn(decor: View, st: PopState) {
        val act = activityOf(decor.context)
        val root = act?.window?.decorView as? android.view.ViewGroup
        val l = IntArray(2); decor.getLocationOnScreen(l)
        st.screenX = l[0]; st.screenY = l[1]
        val cx = l[0] + decor.width / 2f
        val cy = l[1] + decor.height / 2f
        val recent = android.os.SystemClock.uptimeMillis() - touchAt < 1500 && touchX >= 0
        st.dx = if (recent) touchX - cx else 0f
        st.dy = if (recent) touchY - cy else 0f
        fun showReal() {
            decor.alpha = 1f
            if (st.dim > 0) { st.win.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND); st.win.setDimAmount(st.dim) }
        }
        val bmp = if (root == null || decor.width <= 0 || decor.height <= 0) null else try {
            android.graphics.Bitmap.createBitmap(decor.width, decor.height, android.graphics.Bitmap.Config.ARGB_8888).also { decor.draw(android.graphics.Canvas(it)) }
        } catch (_: Throwable) { null }
        if (bmp == null || root == null) return showReal()
        val rl = IntArray(2); root.getLocationOnScreen(rl)
        val layer = android.widget.FrameLayout(act)
        val dim = View(act).apply { setBackgroundColor(android.graphics.Color.BLACK); alpha = 0f }
        layer.addView(dim, android.widget.FrameLayout.LayoutParams(-1, -1))
        val img = android.widget.ImageView(act).apply {
            setImageBitmap(bmp)
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
            pivotX = decor.width / 2f; pivotY = decor.height / 2f
            scaleX = SMALL; scaleY = SMALL
            translationX = st.dx; translationY = st.dy
        }
        layer.addView(img, android.widget.FrameLayout.LayoutParams(decor.width, decor.height).apply {
            leftMargin = l[0] - rl[0]; topMargin = l[1] - rl[1]
        })
        root.addView(layer, android.view.ViewGroup.LayoutParams(-1, -1))
        st.layer = layer
        st.anim?.cancel()
        st.anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1200
            interpolator = SPRING
            addUpdateListener {
                val q = it.animatedValue as Float
                val sc = SMALL + (1 - SMALL) * q
                img.scaleX = sc; img.scaleY = sc
                img.translationX = st.dx * (1 - q)
                img.translationY = st.dy * (1 - q)
                dim.alpha = st.dim * q.coerceIn(0f, 1f)
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: android.animation.Animator) { cancelled = true }
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (!cancelled && decor.isAttachedToWindow) showReal()
                    // la foto si toglie un fotogramma dopo, quando la finestra vera è già disegnata
                    decor.postOnAnimation { root.removeView(layer); if (st.layer === layer) st.layer = null }
                }
            })
            start()
        }
    }

    // La finestra è già chiusa: al suo posto una «foto» identica rientra nel punto da cui era uscita
    private fun popOut(decor: View, st: PopState) {
        st.anim?.cancel()
        st.layer?.let { (it.parent as? android.view.ViewGroup)?.removeView(it); st.layer = null }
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
