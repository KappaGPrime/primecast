package com.kappagprime.primebroadcaster

import android.animation.ArgbEvaluator
import android.app.Activity
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.view.ViewGroup
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsAnimationCompat
import androidx.core.view.WindowInsetsCompat

// Tasto «Scrivi» della chat della regia: toccandolo si allunga (con un rimbalzo elastico in fondo)
// e diventa la barra per scrivere; ✕ la richiude all'indietro, la freccia manda il messaggio.
// Aperta, la barra esce dalla scheda della chat e sta appoggiata subito sopra la tastiera (la segue mentre
// sale e scende); se si gira il telefono resta aperta col testo scritto.
class ChatComposer(context: Context, private val onSend: (String) -> Unit) : FrameLayout(context) {
    companion object {
        // barra aperta mentre il telefono gira (l'activity si ricrea): testo da rimettere
        private var savedText: String? = null
    }

    private val d = resources.displayMetrics.density
    private fun px(v: Float) = (v * d).toInt()
    private val closedW = px(112f)
    var isOpen = false
        private set
    private var anim: ValueAnimator? = null

    private val bg = GradientDrawable().apply {
        cornerRadius = 23 * d
        setColor(0xFFFFC83D.toInt())
    }

    private val closedBox = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_rg_chat)
            imageTintList = ColorStateList.valueOf(0xFF14110A.toInt())
        }, LinearLayout.LayoutParams(px(18f), px(18f)))
        addView(TextView(context).apply {
            text = L.t("Scrivi")
            textSize = 14f
            setTextColor(0xFF14110A.toInt())
            typeface = ResourcesCompat.getFont(context, R.font.inter_semibold)
        }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(8f) })
    }

    private fun circle(icon: Int, fill: Int, tint: Int) = ImageButton(context).apply {
        setImageResource(icon)
        imageTintList = ColorStateList.valueOf(tint)
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(fill) }
        val p = px(9f)
        setPadding(p, p, p, p)
        scaleType = ImageView.ScaleType.FIT_CENTER
    }

    val input = EditText(context).apply {
        hint = L.t("Scrivi in chat…")
        setHintTextColor(0xFF6E6E80.toInt())
        setTextColor(0xFFF4F4F7.toInt())
        textSize = 14f
        background = null
        isSingleLine = true
        imeOptions = EditorInfo.IME_ACTION_SEND
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        setPadding(0, 0, 0, 0)
        setOnEditorActionListener { _, id, ev ->
            if (id == EditorInfo.IME_ACTION_SEND || ev?.keyCode == KeyEvent.KEYCODE_ENTER) { sendNow(); true } else false
        }
    }
    private val closeBtn = circle(R.drawable.ic_rg_close, 0x0FFFFFFF, 0xFFB4B4C2.toInt())
    private val sendBtn = circle(R.drawable.ic_rg_send, 0xFFFFC83D.toInt(), 0xFF14110A.toInt())

    private val openBox = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(px(16f), 0, px(5f), 0)
        addView(input, LinearLayout.LayoutParams(0, -2, 1f))
        addView(closeBtn, LinearLayout.LayoutParams(px(36f), px(36f)).apply { marginStart = px(8f) })
        addView(sendBtn, LinearLayout.LayoutParams(px(36f), px(36f)).apply { marginStart = px(8f) })
        alpha = 0f
        visibility = View.GONE
    }

    init {
        background = bg
        elevation = 10 * d
        addView(closedBox, LayoutParams(-1, -1))
        addView(openBox, LayoutParams(-1, -1))
        isClickable = true
        setOnClickListener { if (!isOpen) open() }
        Fx.press(this, 0.95f)
        closeBtn.setOnClickListener { close() }
        sendBtn.setOnClickListener { sendNow() }
        Fx.press(sendBtn, 0.85f)
        Fx.press(closeBtn, 0.85f)
    }

    private fun sendNow() {
        val t = input.text.toString().trim()
        if (t.isEmpty()) return
        onSend(t)
        input.setText("")
        // piccolo salto della freccia: messaggio partito
        sendBtn.animate().translationX(px(6f).toFloat()).setDuration(90).withEndAction {
            sendBtn.animate().translationX(0f).setDuration(260).setInterpolator(OvershootInterpolator(3f)).start()
        }.start()
    }

    private fun stretch(to: Int, opening: Boolean) {
        anim?.cancel()
        val from = layoutParams.width.takeIf { it > 0 } ?: closedW
        val colors = ArgbEvaluator()
        anim = ValueAnimator.ofInt(from, to).apply {
            duration = if (opening) 520 else 360
            interpolator = if (opening) OvershootInterpolator(1.6f) else AccelerateDecelerateInterpolator()
            addUpdateListener {
                layoutParams = layoutParams.apply { width = it.animatedValue as Int }
                val f = (it.animatedFraction).coerceIn(0f, 1f)
                val k = if (opening) f else 1f - f
                bg.setColor(colors.evaluate(k, 0xFFFFC83D.toInt(), 0xFF1C1D25.toInt()) as Int)
                bg.setStroke(px(1.5f), colors.evaluate(k, 0x00FFC83D, 0xFFFFC83D.toInt()) as Int)
            }
            start()
        }
    }

    // dove sta la barra da chiusa (nella scheda della chat) e il livello sopra tutto dove va da aperta
    private var home: ViewGroup? = null
    private var homeIndex = 0
    private var homeLp: ViewGroup.LayoutParams? = null
    private var host: FrameLayout? = null
    private var imeBottom = 0

    private fun hostFor(act: Activity): FrameLayout {
        host?.let { return it }
        val h = FrameLayout(act)
        h.clipChildren = false
        (act.window.decorView as ViewGroup).addView(h, ViewGroup.LayoutParams(-1, -1))
        fun place(insets: WindowInsetsCompat) {
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            imeBottom = maxOf(ime, bars.bottom)
            (layoutParams as? LayoutParams)?.let { lp ->
                if (parent === h) {
                    lp.bottomMargin = imeBottom + px(8f)
                    lp.rightMargin = bars.right + px(10f)
                    lp.leftMargin = bars.left + px(10f)
                    layoutParams = lp
                }
            }
        }
        ViewCompat.setOnApplyWindowInsetsListener(h) { _, insets -> place(insets); insets }
        // mentre la tastiera sale o scende la barra la segue passo passo
        ViewCompat.setWindowInsetsAnimationCallback(h, object : WindowInsetsAnimationCompat.Callback(DISPATCH_MODE_STOP) {
            override fun onProgress(insets: WindowInsetsCompat, running: MutableList<WindowInsetsAnimationCompat>): WindowInsetsCompat {
                place(insets)
                return insets
            }
        })
        host = h
        return h
    }

    private fun toHost(): Boolean {
        val act = context as? Activity ?: return false
        if (parent === host && host != null) return true
        val p = parent as? ViewGroup ?: return false
        home = p
        homeIndex = p.indexOfChild(this)
        homeLp = layoutParams
        val w = width
        p.removeView(this)
        val h = hostFor(act)
        h.addView(this, LayoutParams(w, px(46f), Gravity.BOTTOM or Gravity.END))
        ViewCompat.getRootWindowInsets(h)?.let { ViewCompat.dispatchApplyWindowInsets(h, it) }
        return true
    }

    private fun toHome() {
        val p = home ?: return
        val h = host
        if (parent === h) {
            h?.removeView(this)
            translationX = 0f
            translationY = 0f
            p.addView(this, homeIndex.coerceAtMost(p.childCount), homeLp ?: LayoutParams(closedW, px(46f)))
        }
        h?.let { (it.parent as? ViewGroup)?.removeView(it) }
        host = null
    }

    private var pillRect: IntArray? = null

    private fun pillLook() {
        bg.setColor(0xFFFFC83D.toInt())
        bg.setStroke(0, Color.TRANSPARENT)
        closedBox.visibility = View.VISIBLE; closedBox.alpha = 1f
        openBox.visibility = View.GONE
    }

    private fun barLook() {
        bg.setColor(0xFF1C1D25.toInt())
        bg.setStroke(px(1.5f), 0xFFFFC83D.toInt())
        closedBox.visibility = View.GONE
        openBox.visibility = View.VISIBLE; openBox.alpha = 1f
    }

    // Come la bozza: il tasto si stringe in un puntino, il puntino vola sopra la tastiera, una linea scivola
    // da destra a sinistra, si gonfia nella barra e la barra si compone (freccia, ✕, poi il testo)
    fun open(text: String? = null) {
        if (isOpen) return
        val act = context as? Activity ?: return
        isOpen = true
        if (text != null) input.setText(text)
        input.setSelection(input.text.length)
        pillRect = IntArray(2).let { l -> getLocationOnScreen(l); intArrayOf(l[0], l[1], width, height) }
        input.requestFocus()
        postDelayed({
            (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(input, 0)
        }, 120)
        pivotX = width.toFloat(); pivotY = height / 2f
        closedBox.animate().alpha(0f).setDuration(140).start()
        animate().scaleX(0.6f).scaleY(0.6f).alpha(0f).setDuration(240).setStartDelay(60).withEndAction {
            if (!isOpen) return@withEndAction
            if (!toHost()) return@withEndAction
            val ins = ViewCompat.getRootWindowInsets(act.window.decorView)?.getInsets(WindowInsetsCompat.Type.systemBars())
            layoutParams = layoutParams.apply { width = act.window.decorView.width - px(20f) - (ins?.left ?: 0) - (ins?.right ?: 0) }
            scaleX = 1f; scaleY = 1f
            barLook()
            ChatBarFx.open(this, null, listOf(closeBtn, sendBtn), input, pillRect)
        }.start()
    }

    fun close() {
        if (!isOpen) return
        isOpen = false
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(input.windowToken, 0)
        input.clearFocus()
        animate().cancel()
        ChatBarFx.close(this, null, pillRect, listOf(closeBtn, sendBtn), input) {
            if (isOpen) return@close
            toHome()
            layoutParams?.let { it.width = closedW; layoutParams = it }
            pillLook()
            pivotX = closedW.toFloat(); pivotY = px(23f).toFloat()
            scaleX = 0.6f; scaleY = 0.6f; alpha = 0f
            animate().scaleX(1f).scaleY(1f).alpha(1f).setStartDelay(0).setDuration(260).setInterpolator(OvershootInterpolator(2.5f)).start()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // il telefono è stato girato con la barra aperta: si riapre col testo di prima
        val t = savedText ?: return
        if (parent === host) return
        savedText = null
        postDelayed({ if (isAttachedToWindow && isShown) open(t) }, 250)
    }

    override fun onDetachedFromWindow() {
        val act = context as? Activity
        if (isOpen && act?.isChangingConfigurations == true) savedText = input.text.toString()
        super.onDetachedFromWindow()
    }

    // Subito chiuso, senza animazione (quando si lascia la scheda)
    fun reset() {
        anim?.cancel()
        animate().cancel()
        ChatBarFx.cancel(this)
        scaleX = 1f; scaleY = 1f; alpha = 1f
        if (isOpen) {
            (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(input.windowToken, 0)
            input.clearFocus()
        }
        isOpen = false
        toHome()
        translationX = 0f
        translationY = 0f
        layoutParams?.let { it.width = closedW; layoutParams = it }
        bg.setColor(0xFFFFC83D.toInt())
        bg.setStroke(0, Color.TRANSPARENT)
        closedBox.visibility = View.VISIBLE; closedBox.alpha = 1f
        openBox.visibility = View.GONE; openBox.alpha = 0f
    }

    val closedWidth get() = closedW
}
