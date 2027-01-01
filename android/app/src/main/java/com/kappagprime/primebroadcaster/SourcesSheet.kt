package com.kappagprime.primebroadcaster

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog

// Foglio «Fonti» della Diretta (come la bozza): «Aggiungi» e «Sistema la scena» in due linguette.
class SourcesSheet(private val activity: AppCompatActivity, private val host: Host) {
    enum class Add { CAMERA, SCREEN, IMAGE, TEXT, WEB, OBS, MARATHON, LAST, GOAL, SPEED, CLOCK, LIVE_TIME, COUNTDOWN }

    // move = si può cambiare di posto; on = si vede in diretta
    class Item(val key: String, val name: String, val kind: String, val on: Boolean, val move: Boolean, val index: Int = -1)

    interface Host {
        fun sceneName(): String
        fun add(what: Add)
        fun items(): List<Item>               // dall'alto (chi sta sopra) al basso
        fun setOn(item: Item, on: Boolean): Boolean   // false = non si può
        fun reorder(order: List<Int>)         // indici delle fonti, dall'alto al basso
        fun more(item: Item, changed: () -> Unit)
        fun editor()
        fun style()
    }

    private val k = Kit(activity)
    private lateinit var sheet: BottomSheetDialog
    private lateinit var content: LinearLayout

    fun open(tab: Int = 0) {
        sheet = BottomSheetDialog(activity)
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(0xFF101016.toInt())
                val r = k.px(26f).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                setStroke(k.px(1f), 0x1AFFFFFF)
            }
        }
        box.addView(View(activity).apply { background = k.round(0x33FFFFFF, 2f) },
            LinearLayout.LayoutParams(k.px(40f), k.px(4f)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = k.px(10f) })
        box.addView(k.tv(L.t("Fonti di «${host.sceneName()}»"), 21f, Kit.TEXT, k.grotesk).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = k.px(14f); marginStart = k.px(18f); marginEnd = k.px(18f) })
        box.addView(k.seg(listOf(L.t("Aggiungi"), L.t("Sistema la scena")), tab) { show(it) },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = k.px(12f); marginStart = k.px(14f); marginEnd = k.px(14f) })
        content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(activity).apply { isVerticalScrollBarEnabled = false; addView(content) }
        // stessa altezza per le due linguette: passando dall'una all'altra il foglio non salta
        val h = (activity.resources.displayMetrics.heightPixels * 0.78f).toInt()
        box.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        ViewCompat.setOnApplyWindowInsetsListener(box) { v, insets ->
            v.setPadding(0, 0, 0, insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom)
            insets
        }
        sheet.setContentView(box, ViewGroup.LayoutParams(-1, h.coerceAtMost(k.px(760f))))
        sheet.window?.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.setBackgroundColor(Color.TRANSPARENT)
        sheet.behavior.apply { state = BottomSheetBehavior.STATE_EXPANDED; skipCollapsed = true }
        show(tab)
        sheet.pop()
    }

    private fun show(tab: Int) {
        content.removeAllViews()
        // nella lista il dito serve per spostare le fonti, non il foglio
        sheet.behavior.isDraggable = tab == 0
        if (tab == 0) addTab() else fixTab()
        content.addView(View(activity), LinearLayout.LayoutParams(1, k.px(20f)))
    }

    // ---------------------------------------------------------------- Aggiungi
    private fun addTab() {
        fun tile(ic: Int, name: String, what: Add) = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = k.round(0x0AFFFFFF, 18f, 0x14FFFFFF)
            setPadding(k.px(4f), 0, k.px(4f), 0)
            addView(k.icon(ic, 20f, Kit.YELLOW))
            addView(k.tv(name, 12f, Kit.TEXT, k.semi).apply { gravity = Gravity.CENTER; maxLines = 2 },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = k.px(8f) })
            Fx.press(this)
            setOnClickListener { sheet.dismiss(); host.add(what) }
        }
        fun grid(title: String, tiles: List<View>) {
            content.addView(k.section(title))
            for (r in tiles.chunked(3)) {
                val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
                for (i in 0..2) row.addView(r.getOrNull(i) ?: View(activity),
                    LinearLayout.LayoutParams(0, k.px(76f), 1f).apply { if (i > 0) marginStart = k.px(8f) })
                content.addView(row, LinearLayout.LayoutParams(-1, -2).apply { marginStart = k.px(14f); marginEnd = k.px(14f); bottomMargin = k.px(8f) })
            }
        }
        grid(L.t("Dal telefono"), listOf(
            tile(R.drawable.st_video, L.t("Fotocamera"), Add.CAMERA), tile(R.drawable.st_screen, L.t("Schermo e giochi"), Add.SCREEN),
            tile(R.drawable.st_img, L.t("Immagine o GIF"), Add.IMAGE), tile(R.drawable.st_text, L.t("Testo"), Add.TEXT),
            tile(R.drawable.st_web, L.t("Pagina web"), Add.WEB)))
        grid(L.t("Dal PC"), listOf(
            tile(R.drawable.st_obs, L.t("Fonti da OBS"), Add.OBS), tile(R.drawable.st_timer, L.t("Timer maratona"), Add.MARATHON)))
        grid(L.t("Riquadri pronti"), listOf(
            tile(R.drawable.st_star, L.t("Ultimo follower"), Add.LAST), tile(R.drawable.st_goal, L.t("Obiettivo sub"), Add.GOAL),
            tile(R.drawable.st_gps, L.t("Velocità"), Add.SPEED), tile(R.drawable.st_clock, L.t("Ora"), Add.CLOCK),
            tile(R.drawable.st_timer, L.t("Tempo di live"), Add.LIVE_TIME), tile(R.drawable.st_down, L.t("Conto alla rovescia"), Add.COUNTDOWN)))
    }

    // ---------------------------------------------------------------- Sistema la scena
    private fun fixTab() {
        content.addView(k.section(L.t("In questa scena · trascina per cambiare ordine")))
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; clipChildren = false }
        for (it in host.items()) list.addView(row(it, list))
        content.addView(FrameLayout(activity).apply {
            background = k.round(0x0AFFFFFF, 20f, 0x14FFFFFF)
            clipChildren = false
            addView(list, FrameLayout.LayoutParams(-1, -2))
        }, LinearLayout.LayoutParams(-1, -2).apply { marginStart = k.px(14f); marginEnd = k.px(14f) })
        content.addView(k.section(L.t("Aspetto")))
        content.addView(k.card(listOf(
            k.row(R.drawable.st_move, L.t("Editor"), L.t("Sposta, ingrandisci, trasparenza")) { sheet.dismiss(); host.editor() },
            k.row(R.drawable.st_brush, L.t("Stile di chat e avvisi"), L.t("Classica, bolle, neon, pulita")) { host.style() },
        )))
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun row(item: Item, list: LinearLayout): View {
        val r = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            tag = item
            setPadding(k.px(4f), 0, k.px(4f), 0)
            minimumHeight = k.px(58f)
        }
        fun box(ic: Int, size: Float, tint: Int, label: String) = FrameLayout(activity).apply {
            contentDescription = label
            addView(k.icon(ic, size, tint), FrameLayout.LayoutParams(k.px(size), k.px(size), Gravity.CENTER))
        }
        val grip = box(R.drawable.st_sort, 16f, Kit.DIM, L.t("Sposta"))
        if (!item.move) grip.alpha = 0f
        r.addView(grip, LinearLayout.LayoutParams(k.px(40f), k.px(48f)))
        val texts = k.texts(item.name, item.kind)
        r.addView(texts, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = k.px(2f) })
        var on = item.on
        val eye = box(R.drawable.st_eye, 19f, Kit.TEXT, L.t("Mostra o nascondi"))
        fun paint() { texts.alpha = if (on) 1f else 0.5f; eye.alpha = if (on) 1f else 0.35f }
        paint()
        eye.setOnClickListener { if (host.setOn(item, !on)) { on = !on; paint() } }
        r.addView(eye, LinearLayout.LayoutParams(k.px(44f), k.px(48f)))
        r.addView(box(R.drawable.st_more, 20f, Kit.DIM, L.t("Altro")).apply {
            setOnClickListener { host.more(item) { show(1) } }
        }, LinearLayout.LayoutParams(k.px(44f), k.px(48f)))
        if (item.move) grip.setOnTouchListener(Drag(r, list))
        return r
    }

    // Si prende la fonte dalle righette e si porta su o giù: le altre le fanno posto
    private inner class Drag(private val row: View, private val list: LinearLayout) : View.OnTouchListener {
        private var lastY = 0f
        private var moved = false
        private fun canPass(i: Int) = ((list.getChildAt(i)?.tag as? Item)?.move == true)

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastY = e.rawY
                    moved = false
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    row.background = k.round(0xFF24242E.toInt(), 14f, 0x33FFFFFF)
                    row.translationZ = k.px(6f).toFloat()
                    row.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                }
                MotionEvent.ACTION_MOVE -> {
                    row.translationY += e.rawY - lastY
                    lastY = e.rawY
                    val i = list.indexOfChild(row)
                    val h = row.height
                    val to = if (row.translationY > h * 0.6f && canPass(i + 1)) i + 1
                    else if (row.translationY < -h * 0.6f && canPass(i - 1)) i - 1 else -1
                    if (to >= 0) {
                        // si sposta la vicina, non quella sotto il dito (togliendola si perderebbe il tocco)
                        val other = list.getChildAt(to)
                        list.removeView(other)
                        list.addView(other, i)
                        row.translationY += if (to > i) -h else h
                        moved = true
                        row.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    row.animate().translationY(0f).setDuration(160).start()
                    row.translationZ = 0f
                    row.background = null
                    if (moved) host.reorder((0 until list.childCount).mapNotNull { (list.getChildAt(it).tag as? Item)?.takeIf { x -> x.move }?.index })
                    if (moved) list.post { show(1) }
                }
            }
            return true
        }
    }
}
