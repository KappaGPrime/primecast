package com.kappagprime.primebroadcaster

import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.res.ResourcesCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.materialswitch.MaterialSwitch
import org.json.JSONArray
import org.json.JSONObject

// «Nuova scena» e «Scena pronta», uguali alle bozze della tela 2027.
class ReadyScene(private val activity: AppCompatActivity, private val host: Host) {
    interface Host {
        fun createReadyScene(name: String, camera: String, look: JSONObject, sources: List<PcSource>)
        fun copyFromObs()
        fun emptyScene()
        fun pickImage(done: (PcSource) -> Unit)
        fun askLocation()
        fun restorePreview()
    }

    private val d = activity.resources.displayMetrics.density
    private fun px(v: Float) = (v * d).toInt()
    private val bold: Typeface? = ResourcesCompat.getFont(activity, R.font.inter_bold)
    private val semi: Typeface? = ResourcesCompat.getFont(activity, R.font.inter_semibold)
    private val regular: Typeface? = ResourcesCompat.getFont(activity, R.font.inter_regular)
    private val grotesk: Typeface? = ResourcesCompat.getFont(activity, R.font.space_grotesk_semibold)

    private fun round(color: Int, radius: Float, stroke: Int = 0, strokeW: Float = 1f) = GradientDrawable().apply {
        cornerRadius = radius * d
        setColor(color)
        if (stroke != 0) setStroke(px(strokeW), stroke)
    }

    private fun text(t: String, sp: Float, color: Int, face: Typeface? = regular) = TextView(activity).apply {
        text = t
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(color)
        typeface = face
        includeFontPadding = false
    }

    private fun icon(res: Int, size: Float, tint: Int) = ImageView(activity).apply {
        setImageResource(res)
        setColorFilter(tint)
        layoutParams = LinearLayout.LayoutParams(px(size), px(size))
    }

    // ================================================================ Nuova scena (foglio dal basso)

    fun showNewScene() {
        val sheet = BottomSheetDialog(activity)
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(0xFF111218.toInt())
                cornerRadii = floatArrayOf(28 * d, 28 * d, 28 * d, 28 * d, 0f, 0f, 0f, 0f)
                setStroke(px(1f), 0x1AFFFFFF)
            }
            setPadding(px(18f), px(10f), px(18f), px(26f))
        }
        box.addView(View(activity).apply { background = round(0x2EFFFFFF, 3f) },
            LinearLayout.LayoutParams(px(40f), px(5f)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        box.addView(text(L.t("Nuova scena"), 22f, 0xFFF4F4F7.toInt(), grotesk),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(16f) })
        fun card(title: String, sub: String, ic: Int, accent: Boolean, badge: String?, click: () -> Unit) {
            val c = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = if (accent) round(0x1AFFC83D, 18f, 0xFFFFC83D.toInt(), 2f) else round(0x0AFFFFFF, 18f, 0x1AFFFFFF)
                setPadding(px(16f), px(16f), px(16f), px(16f))
                isClickable = true
                setOnClickListener {
                    sheet.dismiss()
                    click()
                }
            }
            val ib = FrameLayout(activity).apply { background = round(if (accent) 0xFFFFC83D.toInt() else 0x14FFFFFF, 14f) }
            ib.addView(icon(ic, 22f, if (accent) 0xFF14110A.toInt() else 0xFFF4F4F7.toInt()),
                FrameLayout.LayoutParams(px(22f), px(22f), Gravity.CENTER))
            c.addView(ib, LinearLayout.LayoutParams(px(46f), px(46f)))
            val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            val head = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            head.addView(text(title, 15f, 0xFFF4F4F7.toInt(), bold))
            if (badge != null) head.addView(text(badge, 10f, 0xFF14110A.toInt(), bold).apply {
                background = round(0xFFFFC83D.toInt(), 999f)
                setPadding(px(8f), px(3f), px(8f), px(3f))
            }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(8f) })
            col.addView(head)
            col.addView(text(sub, 12f, 0xFFB4B4C2.toInt()).apply { setLineSpacing(0f, 1.35f) },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(4f) })
            c.addView(col, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(14f) })
            box.addView(c, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(12f) })
        }
        card(L.t("Scena pronta"), L.t("Fatta da noi: fotocamera, chat con lo stile che scegli, avvisi animati e timer. Pronta in un attimo, senza OBS."),
            R.drawable.fs_w_star, true, L.t("CONSIGLIATA")) { showBuilder() }
        card(L.t("Copia da OBS"), L.t("Prendi una scena della tua raccolta di OBS con le sue fonti (chat, avvisi, overlay)."),
            R.drawable.fs_w_obs, false, null) { host.copyFromObs() }
        card(L.t("Vuota"), L.t("La prepari tu: dopo aggiungi le fonti col tasto Fonti."),
            R.drawable.fs_w_empty, false, null) { host.emptyScene() }
        box.addView(text(L.t("Annulla"), 14f, 0xFFB4B4C2.toInt()).apply {
            gravity = Gravity.CENTER
            background = round(0, 16f, 0x1AFFFFFF)
            setOnClickListener { sheet.dismiss() }
        }, LinearLayout.LayoutParams(-1, px(46f)).apply { topMargin = px(14f) })
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(box) { v, insets ->
            val b = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            v.setPadding(px(18f), px(10f), px(18f), px(26f) + b.bottom)
            insets
        }
        sheet.setContentView(box)
        sheet.window?.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.setBackgroundColor(Color.TRANSPARENT)
        sheet.show()
    }

    // ================================================================ Scena pronta

    private var camera = 0 // 0 posteriore, 1 frontale, 2 nessuna
    private var chatOn = true
    private var chatStyle = 0
    private var alertsOn = true
    private var alertStyle = 0
    private val kinds = linkedSetOf("follow", "subs", "bits", "raid", "superchat")
    private var paypal = false
    private var timer = 1 // 0 nessuno, 1 tempo di live, 2 maratona
    // widget scelti: come crearli e come mostrarli nell'anteprima
    private class Sel(val make: () -> PcSource?, val sample: String, val image: String? = null)
    private val widgets = LinkedHashMap<String, Sel>()
    // dove stanno nell'anteprima (centro, in frazioni dell'immagine): si spostano trascinandoli
    private val pos = HashMap<String, Pair<Float, Float>>()
    private fun defaultPos(key: String) = when (key) {
        "timer" -> 0.5f to 0.07f
        "countdown" -> 0.5f to 0.15f
        "clock" -> 0.15f to 0.07f
        "text" -> 0.5f to 0.6f
        "lastfs" -> 0.7f to 0.88f
        "speed" -> 0.82f to 0.15f
        "goal" -> 0.35f to 0.24f
        "image" -> 0.5f to 0.4f
        else -> 0.5f to 0.5f
    }

    private val chatNames = listOf("Classica", "Bolle", "Neon", "Pulita")
    private val alertNames = listOf("Pop", "Banner", "Neon")

    private fun label(t: String, right: View? = null) = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(text(t.uppercase(), 12f, 0xFFA6A6B5.toInt(), semi).apply { letterSpacing = 0.06f },
            LinearLayout.LayoutParams(0, -2, 1f))
        if (right != null) addView(right)
    }

    private fun seg(opts: List<String>, on: Int, pick: (Int) -> Unit): LinearLayout {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            background = round(0x0FFFFFFF, 14f)
            setPadding(px(4f), px(4f), px(4f), px(4f))
        }
        val views = ArrayList<TextView>()
        fun paint(sel: Int) {
            for ((i, v) in views.withIndex()) {
                val a = i == sel
                v.background = if (a) round(0xFFFFC83D.toInt(), 10f) else null
                v.setTextColor(if (a) 0xFF14110A.toInt() else 0xFFD6D6DE.toInt())
                v.typeface = if (a) bold else regular
            }
        }
        for ((i, o) in opts.withIndex()) {
            val v = text(o, 12.5f, 0xFFD6D6DE.toInt()).apply {
                gravity = Gravity.CENTER
                setOnClickListener {
                    paint(i)
                    pick(i)
                }
            }
            views += v
            row.addView(v, LinearLayout.LayoutParams(0, px(36f), 1f).apply { if (i > 0) marginStart = px(4f) })
        }
        paint(on)
        return row
    }

    private fun toggle(on: Boolean, change: (Boolean) -> Unit) = MaterialSwitch(activity).apply {
        isChecked = on
        setOnCheckedChangeListener { _, v -> change(v) }
    }

    // Esempi piccoli dentro le schede degli stili
    private fun chatSample(style: Int, small: Boolean): View {
        val sz = if (small) 9f else 11f
        val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val lines = listOf(Triple("mimmo", 0xFF7FD3FF.toInt(), "ciao!"), Triple("dkdi", 0xFFFFB86B.toInt(), "grande"))
            .let { if (small) it else it + Triple("x_hiro", 0xFFC9A8FF.toInt(), "spettacolo") }
        for ((i, l) in lines.withIndex()) {
            val sb = android.text.SpannableStringBuilder(l.first)
            val nameColor = when (style) {
                1 -> Color.WHITE
                2 -> if (i % 2 == 0) 0xFF00E5FF.toInt() else 0xFFFF4FD8.toInt()
                3 -> if (i % 2 == 0) 0xFF9FE7C0.toInt() else 0xFFC9A8FF.toInt()
                else -> l.second
            }
            sb.setSpan(android.text.style.ForegroundColorSpan(nameColor), 0, l.first.length, 0)
            sb.setSpan(android.text.style.StyleSpan(Typeface.BOLD), 0, l.first.length, 0)
            sb.append(" ").append(l.third)
            val t = text("", sz, if (style == 1 && i % 2 == 1) 0xFF14110A.toInt() else Color.WHITE).apply { this.text = sb }
            when (style) {
                1 -> {
                    t.background = GradientDrawable().apply {
                        setColor(if (i % 2 == 0) 0xFF9146FF.toInt() else 0xFFFF8FA8.toInt())
                        val r = 9 * d
                        cornerRadii = floatArrayOf(r, r, r, r, r, r, 2 * d, 2 * d)
                    }
                    t.setPadding(px(6f), px(3f), px(6f), px(3f))
                }
                2 -> t.setShadowLayer(6 * d, 0f, 0f, nameColor)
                3 -> t.setShadowLayer(2 * d, 0f, d, Color.BLACK)
            }
            col.addView(t, LinearLayout.LayoutParams(-2, -2).apply { if (i > 0) topMargin = px(if (style == 1) 3f else 2f) })
        }
        if (style == 0) {
            col.background = round(0xA60A0A0F.toInt(), 8f)
            col.setPadding(px(6f), px(5f), px(6f), px(5f))
        }
        return col
    }

    private fun alertSample(style: Int, small: Boolean, label: String = "★ mimmo segue!"): View {
        val sz = if (small) 9f else 12f
        return text(label, sz, Color.WHITE, bold).apply {
            gravity = Gravity.CENTER
            when (style) {
                0 -> {
                    setTextColor(0xFF14110A.toInt())
                    background = round(0xFFFFC83D.toInt(), if (small) 10f else 12f)
                    setPadding(px(8f), px(5f), px(8f), px(5f))
                }
                1 -> {
                    background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0xFF9146FF.toInt(), 0xFFC9A8FF.toInt())).apply { cornerRadius = 6 * d }
                    setPadding(px(6f), px(5f), px(6f), px(5f))
                    gravity = Gravity.START
                }
                else -> {
                    setTextColor(0xFF00E5FF.toInt())
                    background = round(0, 8f, 0xFF00E5FF.toInt(), 1.5f)
                    setShadowLayer(6 * d, 0f, 0f, 0xFF00E5FF.toInt())
                    setPadding(px(7f), px(4f), px(7f), px(4f))
                }
            }
        }
    }

    private fun styleCards(names: List<String>, sel: Int, sample: (Int) -> View, pick: (Int) -> Unit): View {
        val sc = HorizontalScrollView(activity).apply { isHorizontalScrollBarEnabled = false }
        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        val cards = ArrayList<LinearLayout>()
        val labels = ArrayList<TextView>()
        fun paint(s: Int) {
            for ((i, c) in cards.withIndex()) {
                c.background = if (i == s) round(0x0AFFFFFF, 14f, 0xFFFFC83D.toInt(), 2f) else round(0x0AFFFFFF, 14f, 0x1AFFFFFF)
                labels[i].typeface = if (i == s) bold else regular
            }
        }
        for ((i, n) in names.withIndex()) {
            val c = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(px(6f), px(6f), px(6f), px(6f))
                setOnClickListener {
                    paint(i)
                    pick(i)
                }
            }
            val prev = FrameLayout(activity).apply {
                background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF2B3A4A.toInt(), 0xFF141A21.toInt())).apply { cornerRadius = 9 * d }
                setPadding(px(6f), px(6f), px(6f), px(6f))
                clipToOutline = true
            }
            prev.addView(sample(i), FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL))
            c.addView(prev, LinearLayout.LayoutParams(-1, px(58f)))
            val lb = text(L.t(n), 12f, 0xFFF4F4F7.toInt()).apply { gravity = Gravity.CENTER }
            labels += lb
            c.addView(lb, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(6f) })
            cards += c
            row.addView(c, LinearLayout.LayoutParams(px(96f), -2).apply { if (i > 0) marginStart = px(8f) })
        }
        paint(sel)
        sc.addView(row)
        return sc
    }

    private fun checkRow(t: String, sub: String?, on: Boolean, change: (Boolean) -> Unit): View {
        var state = on
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = round(0x0AFFFFFF, 12f)
            setPadding(px(10f), px(8f), px(10f), px(8f))
        }
        val box = FrameLayout(activity)
        val tick = icon(R.drawable.fs_w_check, 13f, 0xFF14110A.toInt())
        box.addView(tick, FrameLayout.LayoutParams(px(13f), px(13f), Gravity.CENTER))
        fun paint() {
            box.background = if (state) round(0xFFFFC83D.toInt(), 6f) else round(0, 6f, 0x59FFFFFF, 1.5f)
            tick.visibility = if (state) View.VISIBLE else View.INVISIBLE
        }
        paint()
        row.addView(box, LinearLayout.LayoutParams(px(20f), px(20f)))
        val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        col.addView(text(t, 13f, 0xFFF4F4F7.toInt()))
        if (sub != null) col.addView(text(sub, 11f, 0xFFA6A6B5.toInt()), LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(1f) })
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(8f) })
        row.setOnClickListener {
            state = !state
            paint()
            change(state)
        }
        return row
    }

    fun showBuilder() {
        camera = 0; chatOn = true; chatStyle = 0; alertsOn = true; alertStyle = 0
        kinds.clear(); kinds.addAll(listOf("follow", "subs", "bits", "raid", "superchat"))
        paypal = false; timer = 1; widgets.clear(); pos.clear()
        val dialog = Dialog(activity, R.style.PB_FullDialog)
        val page = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF0A0A0F.toInt())
        }
        // in alto: indietro e titolo
        val head = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(18f), px(16f), px(18f), px(10f))
        }
        val back = FrameLayout(activity).apply {
            background = round(0x0DFFFFFF, 14f, 0x14FFFFFF)
            setOnClickListener { dialog.dismiss() }
            contentDescription = L.t("Indietro")
        }
        back.addView(icon(R.drawable.fs_w_back, 18f, 0xFFF4F4F7.toInt()), FrameLayout.LayoutParams(px(18f), px(18f), Gravity.CENTER))
        head.addView(back, LinearLayout.LayoutParams(px(40f), px(40f)))
        head.addView(text(L.t("Scena pronta"), 20f, 0xFFF4F4F7.toInt(), grotesk), LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(10f) })
        page.addView(head)

        // anteprima
        val prev = FrameLayout(activity).apply {
            background = GradientDrawable().apply {
                gradientType = GradientDrawable.RADIAL_GRADIENT
                gradientRadius = 260 * d
                setGradientCenter(0.5f, 0.4f)
                colors = intArrayOf(0xFF3A4A5C.toInt(), 0xFF1F2833.toInt(), 0xFF0B0F14.toInt())
                cornerRadius = 22 * d
                setStroke(px(1f), 0x14FFFFFF)
            }
            clipToOutline = true
        }
        val outW = maxOf(1, Live.outW)
        val outH = maxOf(1, Live.outH)
        val screenW = activity.resources.displayMetrics.widthPixels
        val prevW: Int
        val prevH: Int
        if (outH > outW) {
            prevH = px(300f)
            prevW = prevH * outW / outH
        } else {
            prevW = screenW - px(36f)
            prevH = prevW * outH / outW
        }
        page.addView(prev, LinearLayout.LayoutParams(prevW, prevH).apply { gravity = Gravity.CENTER_HORIZONTAL })
        // la fotocamera vera (senza gli overlay della scena attuale); «Nessuna» = nero
        val cam = Live.camera
        val origFront = cam?.front
        if (cam != null) {
            val sv = android.view.SurfaceView(activity)
            sv.holder.addCallback(object : android.view.SurfaceHolder.Callback {
                override fun surfaceCreated(h: android.view.SurfaceHolder) {}
                override fun surfaceChanged(h: android.view.SurfaceHolder, f: Int, w: Int, hh: Int) {
                    cam.previewRaw = true
                    Live.setPreviewSurface(h.surface, w, hh)
                }
                override fun surfaceDestroyed(h: android.view.SurfaceHolder) {}
            })
            prev.addView(sv, FrameLayout.LayoutParams(-1, -1))
        }
        val black = View(activity).apply { setBackgroundColor(Color.BLACK); visibility = View.GONE }
        prev.addView(black, FrameLayout.LayoutParams(-1, -1))
        camera = when {
            cam == null -> 0
            cam.front -> 1
            else -> 0
        }
        dialog.setOnDismissListener {
            cam?.previewRaw = false
            if (cam != null && origFront != null && cam.front != origFront) Live.switchCamera(remember = false)
            host.restorePreview()
        }
        fun showCamera(which: Int) {
            black.visibility = if (which == 2) View.VISIBLE else View.GONE
            val c = Live.camera ?: return
            // in diretta non si gira la fotocamera solo per guardare: la vedrebbero anche gli spettatori
            val onAir = Live.phase == Live.Phase.LIVE || Live.phase == Live.Phase.RECONNECTING || Live.phase == Live.Phase.STARTING
            if (onAir) return
            if (which != 2 && c.front != (which == 1)) Live.switchCamera(remember = false)
        }
        prev.addView(text(L.t("ANTEPRIMA"), 10f, 0xFF14110A.toInt(), bold).apply {
            background = round(0xFFFFC83D.toInt(), 999f)
            setPadding(px(8f), px(3f), px(8f), px(3f))
        }, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { leftMargin = px(10f); topMargin = px(10f) })
        val pChat = FrameLayout(activity)
        prev.addView(pChat, FrameLayout.LayoutParams(px(170f), -2, Gravity.BOTTOM or Gravity.START).apply { leftMargin = px(12f); bottomMargin = px(14f) })
        val pAlert = FrameLayout(activity)
        prev.addView(pAlert, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = px(52f) })
        // widget sopra a tutto, con lo stile della chat; si trascinano col dito
        val wLayer = FrameLayout(activity)
        prev.addView(wLayer, FrameLayout.LayoutParams(-1, -1))
        val scale = prevW.toFloat() / outW
        val minSide = minOf(outW, outH)
        fun place(v: View, key: String) {
            val (fx, fy) = pos[key] ?: defaultPos(key)
            v.x = (fx * prevW - v.width / 2f).coerceIn(-v.width / 2f, prevW - v.width / 2f)
            v.y = (fy * prevH - v.height / 2f).coerceIn(-v.height / 2f, prevH - v.height / 2f)
        }
        @android.annotation.SuppressLint("ClickableViewAccessibility")
        fun draggable(v: View, key: String) {
            var dx = 0f
            var dy = 0f
            v.setOnTouchListener { view, e ->
                when (e.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        dx = e.rawX - view.x
                        dy = e.rawY - view.y
                        view.parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    android.view.MotionEvent.ACTION_MOVE -> {
                        val nx = (e.rawX - dx).coerceIn(-view.width / 2f, prevW - view.width / 2f)
                        val ny = (e.rawY - dy).coerceIn(-view.height / 2f, prevH - view.height / 2f)
                        view.x = nx
                        view.y = ny
                        pos[key] = (nx + view.width / 2f) / prevW to (ny + view.height / 2f) / prevH
                    }
                }
                true
            }
            v.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ -> place(view, key) }
        }
        fun styledText(t: String, frac: Double): TextView = TextView(activity).apply {
            text = t
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, (minSide * frac * scale).toFloat().coerceAtLeast(6f))
            includeFontPadding = false
            val sz = textSize
            when (chatStyle) {
                0 -> {
                    background = GradientDrawable().apply { setColor(0xA60A0A0F.toInt()); cornerRadius = sz * 0.35f }
                    setPadding((sz * 0.5f).toInt(), (sz * 0.18f).toInt(), (sz * 0.5f).toInt(), (sz * 0.18f).toInt())
                }
                1 -> {
                    background = GradientDrawable().apply {
                        setColor(0xFF9146FF.toInt())
                        val r = sz * 0.7f
                        cornerRadii = floatArrayOf(r, r, r, r, r, r, sz * 0.15f, sz * 0.15f)
                    }
                    setPadding((sz * 0.6f).toInt(), (sz * 0.18f).toInt(), (sz * 0.6f).toInt(), (sz * 0.18f).toInt())
                }
                2 -> setShadowLayer(sz * 0.4f, 0f, 0f, 0xFF00E5FF.toInt())
                else -> setShadowLayer(sz * 0.15f, 0f, sz * 0.05f, Color.BLACK)
            }
        }
        fun sampleFor(key: String, sel: Sel?): View? = when (key) {
            "goal" -> LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                val w = (minSide * Widgets.GOAL_W * scale).toInt()
                val h = (w * 0.15f)
                val head = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
                val parts = sel?.sample?.split('|') ?: listOf("", "")
                head.addView(TextView(activity).apply {
                    text = parts.getOrElse(0) { "" }; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, h * 0.3f); setShadowLayer(4f, 0f, 2f, Color.BLACK)
                }, LinearLayout.LayoutParams(0, -2, 1f))
                head.addView(TextView(activity).apply {
                    text = parts.getOrElse(1) { "" }; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, h * 0.3f); setShadowLayer(4f, 0f, 2f, Color.BLACK)
                })
                addView(head)
                val bar = FrameLayout(activity).apply { background = GradientDrawable().apply { setColor(0xA60A0A0F.toInt()); cornerRadius = h * 0.2f; setStroke(2, 0x40FFFFFF) } }
                bar.addView(View(activity).apply { background = GradientDrawable().apply { setColor(0xFFFFC83D.toInt()); cornerRadius = h * 0.2f } },
                    FrameLayout.LayoutParams((w * 0.3f).toInt(), -1))
                addView(bar, LinearLayout.LayoutParams(w, (h * 0.4f).toInt()).apply { topMargin = (h * 0.12f).toInt() })
            }
            "image" -> ImageView(activity).apply {
                val path = sel?.image
                val bmp = path?.let {
                    val o = android.graphics.BitmapFactory.Options().apply { inSampleSize = 4 }
                    android.graphics.BitmapFactory.decodeFile(it, o)
                }
                if (bmp != null) {
                    setImageBitmap(bmp)
                    // l'immagine va in diretta alla sua grandezza vera
                    val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    android.graphics.BitmapFactory.decodeFile(path, o)
                    layoutParams = FrameLayout.LayoutParams((o.outWidth * scale).toInt().coerceAtLeast(px(24f)), (o.outHeight * scale).toInt().coerceAtLeast(px(24f)))
                    scaleType = ImageView.ScaleType.FIT_XY
                }
            }
            "web" -> null // la pagina web copre tutta l'immagine: si sistema dopo con l'Editor
            "lastfs" -> styledText(sel?.sample ?: "", Widgets.SIZE_SMALL)
            "text" -> styledText(sel?.sample ?: "", Widgets.SIZE_TEXT)
            else -> styledText(sel?.sample ?: "", Widgets.SIZE_NORMAL)
        }
        fun refresh() {
            pChat.removeAllViews()
            if (chatOn) pChat.addView(chatSample(chatStyle, false))
            pAlert.removeAllViews()
            if (alertsOn) pAlert.addView(alertSample(alertStyle, false, "★ lucia_b " + L.t("ti segue!")))
            wLayer.removeAllViews()
            val items = ArrayList<Pair<String, Sel?>>()
            if (timer != 0) items += "timer" to Sel({ null }, if (timer == 2) "47:59:12" else "01:24:07")
            for ((k, v) in widgets) items += k to v
            for ((k, sel) in items) {
                val v = sampleFor(k, sel) ?: continue
                val lp = (v.layoutParams as? FrameLayout.LayoutParams) ?: FrameLayout.LayoutParams(-2, -2)
                wLayer.addView(v, lp)
                draggable(v, k)
            }
        }

        // le scelte
        val scroll = ScrollView(activity).apply { isVerticalScrollBarEnabled = false }
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(18f), px(14f), px(18f), px(8f))
        }
        scroll.addView(body)
        page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        fun section(v: View, top: Float = 14f) = body.addView(v, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(top) })
        fun group(vararg vs: View): LinearLayout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            for ((i, v) in vs.withIndex()) addView(v, LinearLayout.LayoutParams(-1, -2).apply { if (i > 0) topMargin = px(8f) })
        }

        // Nome: campo alto con la matita, si scrive con un tocco
        val name = EditText(activity).apply {
            setText(L.t("Scena") + " " + PhoneScenes.load(activity.getSharedPreferences("live", android.content.Context.MODE_PRIVATE)).size)
            setSingleLine()
            setTextColor(0xFFF4F4F7.toInt())
            typeface = semi
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            background = null
            setPadding(0, 0, 0, 0)
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
        }
        val nameBox = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = round(0x0FFFFFFF, 14f, 0x80FFC83D.toInt(), 1.5f)
            setPadding(px(14f), 0, px(12f), 0)
            addView(name, LinearLayout.LayoutParams(0, -1, 1f))
            addView(icon(R.drawable.fs_ic_edit, 18f, 0xFFFFC83D.toInt()))
            setOnClickListener {
                name.requestFocus()
                name.setSelection(name.text.length)
                (activity.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                    .showSoftInput(name, 0)
            }
        }
        name.setOnClickListener { nameBox.performClick() }
        nameBox.layoutParams = LinearLayout.LayoutParams(-1, px(52f))
        section(group(label(L.t("Nome")), nameBox), 0f)
        section(group(label(L.t("Fotocamera della scena")), seg(listOf(L.t("Posteriore"), L.t("Frontale"), L.t("Nessuna")), camera) {
            camera = it
            showCamera(it)
        }))
        section(group(label(L.t("Stile della chat"), toggle(chatOn) { chatOn = it; refresh() }),
            styleCards(chatNames, chatStyle, { chatSample(it, true) }) { chatStyle = it; refresh() }))
        section(group(label(L.t("Avvisi animati"), toggle(alertsOn) { alertsOn = it; refresh() }),
            styleCards(alertNames, alertStyle, { alertSample(it, true, listOf("★ mimmo segue!", "mimmo si abbona", "RAID da x_hiro")[it]) }) { alertStyle = it; refresh() }))

        // quali avvisi (con PayPal: link dell'overlay del bot)
        val grid = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val paypalBox = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = round(0x14FFC83D, 14f, 0x73FFC83D)
            setPadding(px(12f), px(10f), px(12f), px(10f))
            visibility = View.GONE
        }
        val paypalLink = EditText(activity).apply {
            hint = "https://streamelements.com/overlay/…"
            setSingleLine()
            inputType = InputType.TYPE_TEXT_VARIATION_URI
            setTextColor(0xFFF4F4F7.toInt())
            setHintTextColor(0xFFA6A6B5.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            background = round(0x990A0A0F.toInt(), 12f, 0x1FFFFFFF)
            setPadding(px(12f), 0, px(12f), 0)
        }
        paypalBox.addView(text(L.t("Per le donazioni PayPal incolla il link dell'overlay degli avvisi del tuo bot (es. StreamElements). Nessun accesso da fare."), 12f, 0xFFFFE08A.toInt()).apply { setLineSpacing(0f, 1.35f) })
        paypalBox.addView(paypalLink, LinearLayout.LayoutParams(-1, px(40f)).apply { topMargin = px(8f) })
        val items = listOf(
            Triple("follow", L.t("Follow"), null), Triple("subs", L.t("Abbonamenti"), null),
            Triple("bits", L.t("Bit"), null), Triple("raid", L.t("Raid"), null),
            Triple("superchat", L.t("Super Chat"), "YouTube"), Triple("paypal", "PayPal", L.t("dal tuo bot")),
        )
        for (r in 0 until 3) {
            val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            for (c in 0 until 2) {
                val (k, t, sub) = items[r * 2 + c]
                val on = if (k == "paypal") paypal else k in kinds
                row.addView(checkRow(t, sub, on) { v ->
                    if (k == "paypal") {
                        paypal = v
                        paypalBox.visibility = if (v) View.VISIBLE else View.GONE
                    } else if (v) kinds += k else kinds -= k
                }, LinearLayout.LayoutParams(0, -2, 1f).apply { if (c > 0) marginStart = px(6f) })
            }
            grid.addView(row, LinearLayout.LayoutParams(-1, -2).apply { if (r > 0) topMargin = px(6f) })
        }
        section(group(label(L.t("Quali avvisi")), grid, paypalBox), 16f)
        section(group(label(L.t("Timer")), seg(listOf(L.t("Nessuno"), L.t("Tempo di live"), L.t("Maratona")), timer) { timer = it; refresh() }), 16f)

        // widget in più
        data class W(val key: String, val name: String, val icon: Int)
        val ws = listOf(
            W("countdown", L.t("Conto alla rovescia"), R.drawable.fs_w_count), W("text", L.t("Testo"), R.drawable.fs_w_text),
            W("goal", L.t("Obiettivo abbonati"), R.drawable.fs_w_goal), W("web", L.t("Pagina web (link)"), R.drawable.fs_w_web),
            W("image", L.t("Immagine dalla galleria"), R.drawable.fs_w_img), W("lastfs", L.t("Ultimo follower e abbonato"), R.drawable.fs_w_user),
            W("speed", L.t("Velocità (IRL)"), R.drawable.fs_w_speed), W("clock", L.t("Ora"), R.drawable.fs_w_clock),
        )
        val tiles = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        for (r in 0 until 2) {
            val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            for (c in 0 until 4) {
                val w = ws[r * 4 + c]
                val tile = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    setPadding(px(4f), px(4f), px(4f), px(4f))
                }
                fun paint() {
                    tile.background = if (widgets.containsKey(w.key)) round(0x1AFFC83D, 14f, 0xFFFFC83D.toInt(), 2f)
                    else round(0x0AFFFFFF, 14f, 0x1AFFFFFF)
                }
                paint()
                tile.addView(icon(w.icon, 20f, 0xFFF4F4F7.toInt()))
                tile.addView(text(w.name, 11.5f, 0xFFF4F4F7.toInt()).apply {
                    gravity = Gravity.CENTER
                    setLineSpacing(0f, 1.2f)
                }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(6f) })
                tile.setOnClickListener {
                    if (widgets.remove(w.key) != null) {
                        paint()
                        refresh()
                        return@setOnClickListener
                    }
                    askWidget(w.key) { make, sample, image ->
                        widgets[w.key] = Sel(make, sample, image)
                        paint()
                        refresh()
                    }
                }
                row.addView(tile, LinearLayout.LayoutParams(0, px(74f), 1f).apply { if (c > 0) marginStart = px(6f) })
            }
            tiles.addView(row, LinearLayout.LayoutParams(-1, -2).apply { if (r > 0) topMargin = px(6f) })
        }
        section(group(label(L.t("Widget in più")), tiles), 16f)

        // crea scena
        val create = text(L.t("Crea scena"), 15f, 0xFF14110A.toInt(), grotesk).apply {
            gravity = Gravity.CENTER
            background = round(0xFFFFC83D.toInt(), 18f)
        }
        page.addView(create, LinearLayout.LayoutParams(-1, px(54f)).apply {
            marginStart = px(18f); marginEnd = px(18f); topMargin = px(12f); bottomMargin = px(18f)
        })
        create.setOnClickListener {
            val n = name.text.toString().trim().ifEmpty { L.t("Scena pronta") }
            val link = paypalLink.text.toString().trim()
            if (paypal && !link.startsWith("http")) {
                toast(L.t("Incolla il link dell'overlay del tuo bot per le donazioni PayPal (o togli la spunta)."))
                return@setOnClickListener
            }
            val sources = ArrayList<PcSource>()
            fun placed(key: String, src: PcSource): PcSource {
                if (key == "web") return src
                val (fx, fy) = pos[key] ?: defaultPos(key)
                return Widgets.placeAt(src, fx.toDouble(), fy.toDouble())
            }
            when (timer) {
                1 -> sources += placed("timer", Widgets.liveTime())
                2 -> sources += placed("timer", Widgets.marathon())
            }
            for ((k, sel) in widgets) sel.make()?.let { sources += placed(k, it) }
            if (paypal) sources += Widgets.web(L.t("Avvisi PayPal"), link)
            val look = JSONObject().put("chat", chatOn).put("cs", chatStyle).put("alerts", alertsOn).put("as", alertStyle)
                .put("kinds", JSONArray(kinds.toList()))
            host.createReadyScene(n, listOf("back", "front", "none")[camera], look, sources)
            dialog.dismiss()
        }
        refresh()
        dialog.setContentView(page)
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(page) { v, insets ->
            val b = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.ime())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            insets
        }
        dialog.show()
    }

    private fun toast(msg: String) = android.widget.Toast.makeText(activity, msg, android.widget.Toast.LENGTH_LONG).show()

    // Alcuni widget chiedono qualcosa prima (minuti, testo, obiettivo, link, immagine)
    private fun askWidget(key: String, done: (() -> PcSource?, String, String?) -> Unit) {
        fun input(hint: String, value: String = "", number: Boolean = false) = EditText(activity).apply {
            this.hint = hint
            setText(value)
            setSingleLine()
            if (number) inputType = InputType.TYPE_CLASS_NUMBER
        }
        fun form(vararg fields: View) = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(20f), px(8f), px(20f), 0)
            for (f in fields) addView(f)
        }
        when (key) {
            "countdown" -> {
                val m = input(L.t("Minuti"), "10", true)
                AlertDialog.Builder(activity).setTitle(L.t("Conto alla rovescia")).setView(form(m))
                    .setPositiveButton("OK") { _, _ ->
                        val mins = m.text.toString().toIntOrNull()?.coerceIn(1, 24 * 60) ?: 10
                        done({ Widgets.countdown(mins) }, "%02d:%02d:00".format(mins / 60, mins % 60), null)
                    }.setNegativeButton(L.t("Annulla"), null).show()
            }
            "text" -> {
                val t = input(L.t("Scritta da mostrare"))
                AlertDialog.Builder(activity).setTitle(L.t("Testo")).setView(form(t))
                    .setPositiveButton("OK") { _, _ ->
                        val s = t.text.toString().trim()
                        if (s.isNotEmpty()) done({ Widgets.customText(s) }, s, null)
                    }.setNegativeButton(L.t("Annulla"), null).show()
            }
            "goal" -> {
                val title = input(L.t("Titolo"), L.t("Obiettivo abbonati"))
                val start = input(L.t("Abbonati che hai adesso"), "0", true)
                val target = input(L.t("Obiettivo"), "50", true)
                AlertDialog.Builder(activity).setTitle(L.t("Obiettivo abbonati")).setView(form(title, start, target))
                    .setPositiveButton("OK") { _, _ ->
                        val tt = title.text.toString().trim().ifEmpty { L.t("Obiettivo abbonati") }
                        val s = start.text.toString().toIntOrNull() ?: 0
                        val g = target.text.toString().toIntOrNull()?.coerceAtLeast(1) ?: 50
                        done({ Widgets.subGoal(tt, s, g) }, "$tt|$s / $g", null)
                    }.setNegativeButton(L.t("Annulla"), null).show()
            }
            "web" -> {
                val n = input(L.t("Nome (es. Sub goal di StreamElements)"))
                val u = input("https://…").apply { inputType = InputType.TYPE_TEXT_VARIATION_URI }
                AlertDialog.Builder(activity).setTitle(L.t("Pagina web (link)")).setView(form(n, u))
                    .setPositiveButton("OK") { _, _ ->
                        val url = u.text.toString().trim()
                        if (url.startsWith("http")) done({ Widgets.web(n.text.toString().trim().ifEmpty { L.t("Pagina web") }, url) }, "", null)
                        else toast(L.t("Il link deve iniziare con https://"))
                    }.setNegativeButton(L.t("Annulla"), null).show()
            }
            "image" -> host.pickImage { src ->
                val path = src.spec?.optJSONArray("items")?.optJSONObject(0)?.optString("src")?.removePrefix("file://")
                done({ src }, "", path)
            }
            "speed" -> {
                host.askLocation()
                done({ Widgets.speed() }, "42 km/h", null)
            }
            "lastfs" -> done({ Widgets.lastFollowSub() }, L.t("Ultimo follower") + ": mimmo\n" + L.t("Ultimo abbonato") + ": x_hiro", null)
            "clock" -> done({ Widgets.clock() }, java.text.SimpleDateFormat("HH:mm", java.util.Locale.ITALY).format(java.util.Date()), null)
        }
    }
}
