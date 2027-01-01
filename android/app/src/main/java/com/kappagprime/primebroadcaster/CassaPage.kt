package com.kappagprime.primebroadcaster

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.speech.tts.Voice
import android.text.Editable
import android.text.InputType
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ReplacementSpan
import android.view.Gravity
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject

// Pagina «Alert dalla cassa» (Impostazioni diretta), come la bozza AlertCassa.
class CassaPage(private val activity: AppCompatActivity) {
    private val d = activity.resources.displayMetrics.density
    private fun px(v: Float) = (v * d).toInt()
    private val inter = androidx.core.content.res.ResourcesCompat.getFont(activity, R.font.inter_regular)
    private val interMed = androidx.core.content.res.ResourcesCompat.getFont(activity, R.font.inter_semibold)
    private val interBold = androidx.core.content.res.ResourcesCompat.getFont(activity, R.font.inter_bold)
    private val grotesk = androidx.core.content.res.ResourcesCompat.getFont(activity, R.font.space_grotesk_semibold)
    private val main = Handler(Looper.getMainLooper())
    private lateinit var body: LinearLayout
    private var open: String? = Cassa.TIP
    private var voices: List<Voice> = emptyList()
    private var seLinked: Boolean? = null

    private fun round(color: Int, r: Float, stroke: Int = 0) = GradientDrawable().apply {
        cornerRadius = r * d
        setColor(color)
        if (stroke != 0) setStroke(px(1f), stroke)
    }

    private fun tv(t: String, sp: Float, color: Int, face: Typeface? = inter) = TextView(activity).apply {
        text = t
        textSize = sp
        setTextColor(color)
        typeface = face
        includeFontPadding = false
    }

    private fun save() {
        Cassa.save(activity)
        Cassa.refreshSources()
    }

    fun open(closed: () -> Unit = {}) {
        Cassa.load(activity)
        val dialog = androidx.appcompat.app.AppCompatDialog(activity, R.style.PB_FullDialog)
        val page = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF0A0A0F.toInt())
        }
        val head = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(14f), px(18f), px(14f), px(6f))
        }
        head.addView(tv("‹", 22f, 0xFFF4F4F7.toInt()).apply {
            gravity = Gravity.CENTER
            background = round(0x0DFFFFFF, 999f)
            contentDescription = L.t("Indietro")
            setOnClickListener { dialog.dismiss() }
        }, LinearLayout.LayoutParams(px(36f), px(36f)))
        head.addView(tv(L.t("Alert dalla cassa"), 22f, 0xFFF4F4F7.toInt(), grotesk),
            LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(8f) })
        page.addView(head)
        val scroll = ScrollView(activity).apply { isVerticalScrollBarEnabled = false }
        body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, px(20f)) }
        scroll.addView(body)
        page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        dialog.setContentView(page)
        dialog.setOnDismissListener { Cassa.onStatus = null; closed() }
        dialog.show()

        render()
        Cassa.voices(activity) { v -> voices = v; render() }
        Thread {
            val linked = Cassa.seToken(force = true).isNotEmpty()
            main.post { seLinked = linked; render() }
        }.start()
    }

    // ---------------------------------------------------------------- pezzi della bozza
    private inner class Switch(var on: Boolean, val change: (Boolean) -> Unit) {
        val view = FrameLayout(activity)
        private val knob = View(activity)
        init {
            view.addView(knob, FrameLayout.LayoutParams(px(18f), px(18f)))
            paint()
            view.setOnClickListener { on = !on; paint(); change(on) }
        }
        fun paint() {
            view.background = round(if (on) 0xFFFFC83D.toInt() else 0x24FFFFFF, 999f)
            knob.background = round(if (on) Color.WHITE else 0xFFC9C9D3.toInt(), 999f)
            (knob.layoutParams as FrameLayout.LayoutParams).apply {
                gravity = (if (on) Gravity.END else Gravity.START) or Gravity.CENTER_VERTICAL
                leftMargin = px(3f); rightMargin = px(3f)
            }
            knob.requestLayout()
        }
    }

    private fun section(t: String) = body.addView(tv(t.uppercase(), 12f, 0xFF9C9CAC.toInt()).apply {
        letterSpacing = 0.06f
        setPadding(px(18f), px(16f), px(18f), px(6f))
    })

    private fun card(highlight: Boolean = false, top: Float = 0f) = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        background = round(0x0AFFFFFF, 20f, if (highlight) 0x73FFC83D else 0x14FFFFFF)
        body.addView(this, LinearLayout.LayoutParams(-1, -2).apply {
            marginStart = px(14f); marginEnd = px(14f); topMargin = px(top)
        })
    }

    private fun line() = View(activity).apply { setBackgroundColor(0x0FFFFFFF) }

    private fun texts(title: String, sub: String?, titleSp: Float = 14f) = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        addView(tv(title, titleSp, 0xFFF4F4F7.toInt(), interMed))
        if (sub != null) addView(tv(sub, 11.5f, 0xFF9C9CAC.toInt()).apply { setLineSpacing(0f, 1.3f) },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(3f) })
    }

    private fun field(label: String, value: String, click: () -> Unit) = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(px(14f), px(9f), px(14f), px(9f))
        addView(tv(label, 13f, 0xFFD6D6DE.toInt()), LinearLayout.LayoutParams(0, -2, 1f))
        addView(tv(value, 13f, 0xFFF4F4F7.toInt(), interMed).apply {
            gravity = Gravity.CENTER
            minWidth = px(76f)
            setPadding(px(12f), 0, px(12f), 0)
            background = round(0x0FFFFFFF, 12f, 0x1FFFFFFF)
            setOnClickListener { click() }
        }, LinearLayout.LayoutParams(-2, px(34f)))
    }

    // ---------------------------------------------------------------- pagina
    private fun render() {
        if (!::body.isInitialized) return
        body.removeAllViews()

        // Interruttore generale e volume
        val c0 = card(top = 8f)
        c0.setPadding(px(14f), px(12f), px(14f), px(12f))
        val r0 = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        r0.addView(texts(L.t("Fai parlare la cassa"), L.t("Esce dall'audio del telefono: cassa Bluetooth, cavo o altoparlante.")),
            LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = px(12f) })
        r0.addView(Switch(Cassa.on) { Cassa.on = it; save() }.view, LinearLayout.LayoutParams(px(40f), px(24f)))
        c0.addView(r0)
        val vol = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        vol.addView(ImageView(activity).apply { setImageResource(R.drawable.ic_cassa_volume) }, LinearLayout.LayoutParams(px(16f), px(16f)))
        val pct = tv("${Cassa.volume}%", 12f, 0xFF9C9CAC.toInt())
        vol.addView(FsSlider(activity, 0xFFFFC83D.toInt()).apply {
            value = Cassa.volume
            onChange = { v -> Cassa.volume = v; pct.text = "$v%" }
            setOnTouchListener { v, e ->
                if (e.actionMasked == android.view.MotionEvent.ACTION_UP) Cassa.save(activity)
                v.onTouchEvent(e)
            }
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(4f); marginEnd = px(4f) })
        vol.addView(pct, LinearLayout.LayoutParams(px(36f), -2))
        c0.addView(vol, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(10f) })

        // Da dove arrivano
        section(L.t("Da dove arrivano"))
        val c1 = card()
        c1.addView(source("StreamElements", L.t("Donazioni"), seLinked, { connectSe() }, { unlinkSe() }))
        c1.addView(line(), LinearLayout.LayoutParams(-1, px(1f)))
        c1.addView(source("Streamlabs", L.t("Donazioni"), Cassa.slToken.isNotEmpty(), { connectSl() }, {
            Cassa.slToken = ""; save(); render()
        }))
        c1.addView(line(), LinearLayout.LayoutParams(-1, px(1f)))
        val (pName, pSub) = when (Auth.platform) {
            Platform.KICK -> "Kick" to L.t("KICKs, sub, sub regalate, follow")
            Platform.YOUTUBE -> "YouTube" to L.t("Super Chat, membri, abbonamenti regalati")
            else -> "Twitch" to L.t("Bit, sub, sub regalate, raid, follow")
        }
        c1.addView(source(pName, pSub, Auth.loggedIn, null, null))

        // Alert
        section(L.t("Alert"))
        alertBlock(card(highlight = open == Cassa.TIP), Cassa.TIP, "💶", L.t("Donazioni"), first = true)
        val c3 = card(highlight = open != null && open != Cassa.TIP, top = 8f)
        val rest = listOf(Cassa.BITS to ("💎" to L.t("Bit")), Cassa.SUB to ("⭐" to L.t("Sub")),
            Cassa.GIFT to ("🎁" to L.t("Sub regalate")), Cassa.RAID to ("🚀" to L.t("Raid")), Cassa.FOLLOW to ("💜" to L.t("Follow")))
        for ((i, k) in rest.withIndex()) alertBlock(c3, k.first, k.second.first, k.second.second, first = i == 0)
    }

    private fun source(name: String, sub: String, linked: Boolean?, connect: (() -> Unit)?, unlink: (() -> Unit)?) =
        LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(14f), px(11f), px(14f), px(11f))
            addView(texts(name, sub), LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = px(12f) })
            when {
                linked == null -> addView(tv("…", 12f, 0xFF9C9CAC.toInt()))
                linked -> addView(tv(L.t("● Collegato"), 12f, 0xFF3CDC8C.toInt(), interMed).apply {
                    if (unlink != null) setOnClickListener {
                        AlertDialog.Builder(activity).setTitle(name)
                            .setMessage(L.t("Vuoi scollegare $name dagli alert dalla cassa?"))
                            .setPositiveButton(L.t("Scollega")) { _, _ -> unlink() }
                            .setNegativeButton(L.t("Annulla"), null).show()
                    }
                })
                connect != null -> addView(tv(L.t("Collega"), 12f, 0xFF14110A.toInt(), interBold).apply {
                    gravity = Gravity.CENTER
                    setPadding(px(14f), 0, px(14f), 0)
                    background = round(0xFFFFC83D.toInt(), 999f)
                    setOnClickListener { connect() }
                }, LinearLayout.LayoutParams(-2, px(32f)))
                else -> addView(tv(L.t("Entra con il tuo account"), 12f, 0xFF9C9CAC.toInt()))
            }
        }

    private fun summary(kind: String): String {
        val r = Cassa.rule(kind)
        if (!r.on) return L.t("Spento")
        val ex = Cassa.fill(r.text, mapOf("Nome" to L.t("Nome"), "Cifra" to "5 €", "Messaggio" to "", "Bit" to "100",
            "Mesi" to "6", "Sub" to "5", "Spettatori" to "25"))
        fun n(v: Double) = if (v % 1.0 == 0.0) v.toLong().toString() else Cassa.money(v, "EUR")
        return when (kind) {
            Cassa.TIP -> L.t("Voce da ${Cassa.money(r.min, "EUR")}") +
                (if (Cassa.ytOn) L.t(" · video da ${Cassa.money(Cassa.ytMin, "EUR")}") else "")
            Cassa.BITS -> L.t("Voce da ${n(r.min)} bit")
            Cassa.SUB -> if (r.text.contains("[Messaggio]")) L.t("Legge il messaggio della sub") else L.t("Solo «$ex»")
            Cassa.GIFT -> if (r.min > 1) L.t("Da ${n(r.min)} sub · «$ex»") else L.t("Solo «$ex»")
            Cassa.RAID -> L.t("Da ${n(r.min)} spettatori")
            else -> L.t("Legge «$ex»")
        }
    }

    private fun alertBlock(c: LinearLayout, kind: String, icon: String, name: String, first: Boolean) {
        val r = Cassa.rule(kind)
        val isOpen = open == kind
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(14f), px(11f), px(14f), px(11f))
            setOnClickListener { open = if (isOpen) null else kind; render() }
        }
        if (!first) c.addView(line(), LinearLayout.LayoutParams(-1, px(1f)))
        row.addView(tv(icon, 16f, Color.WHITE).apply {
            gravity = Gravity.CENTER
            background = round(0x1FFFC83D, 10f)
        }, LinearLayout.LayoutParams(px(32f), px(32f)))
        row.addView(texts(name, summary(kind)), LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(12f); marginEnd = px(12f) })
        row.addView(Switch(r.on) { r.on = it; save(); render() }.view, LinearLayout.LayoutParams(px(40f), px(24f)))
        row.addView(tv(if (isOpen) "⌄" else "›", 18f, if (isOpen) 0xFFFFC83D.toInt() else 0xFF9C9CAC.toInt()).apply {
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(px(20f), -2).apply { marginStart = px(8f) })
        c.addView(row)
        if (!isOpen) return

        // soglia
        when (kind) {
            Cassa.TIP -> c.addView(field(L.t("Legge a voce da"), Cassa.money(r.min, "EUR")) {
                askNumber(L.t("Legge a voce da (€)"), r.min, true) { r.min = it; save(); render() }
            })
            Cassa.BITS -> c.addView(field(L.t("Legge a voce da"), L.t("${r.min.toLong()} bit")) {
                askNumber(L.t("Legge a voce da (bit)"), r.min, false) { r.min = it; save(); render() }
            })
            Cassa.GIFT -> c.addView(field(L.t("Legge a voce da"), L.t("${r.min.toLong()} sub")) {
                askNumber(L.t("Legge a voce da (sub regalate)"), r.min, false) { r.min = it.coerceAtLeast(1.0); save(); render() }
            })
            Cassa.RAID -> c.addView(field(L.t("Legge a voce da"), L.t("${r.min.toLong()} spettatori")) {
                askNumber(L.t("Legge a voce da (spettatori)"), r.min, false) { r.min = it; save(); render() }
            })
        }
        // testo letto, con i segnaposto come pillole gialle
        c.addView(tv(L.t("Cosa legge"), 13f, 0xFFD6D6DE.toInt()).apply { setPadding(px(14f), px(4f), px(14f), px(2f)) })
        val edit = EditText(activity).apply {
            setText(r.text)
            textSize = 13f
            typeface = inter
            setTextColor(0xFFF4F4F7.toInt())
            setLineSpacing(0f, 1.5f)
            background = round(0x0DFFFFFF, 12f, 0x1AFFFFFF)
            setPadding(px(12f), px(10f), px(12f), px(10f))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        pills(edit.editableText, kind)
        edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c2: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c2: Int) {}
            override fun afterTextChanged(s: Editable?) { if (s == null) return; pills(s, kind); r.text = s.toString(); Cassa.save(activity) }
        })
        c.addView(edit, LinearLayout.LayoutParams(-1, -2).apply { marginStart = px(14f); marginEnd = px(14f); topMargin = px(6f); bottomMargin = px(4f) })
        val chips = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; setPadding(px(14f), px(4f), px(14f), px(8f)) }
        for (t in Cassa.tags(kind)) chips.addView(tv("+ ${L.t(t)}", 12f, 0xFFD6D6DE.toInt()).apply {
            gravity = Gravity.CENTER
            setPadding(px(12f), 0, px(12f), 0)
            background = round(0x0FFFFFFF, 999f, 0x1AFFFFFF)
            setOnClickListener {
                val at = edit.selectionStart.coerceAtLeast(0)
                val before = if (at > 0 && edit.text[at - 1] != ' ') " " else ""
                edit.editableText.insert(at, "$before[$t] ")
            }
        }, LinearLayout.LayoutParams(-2, px(30f)).apply { marginEnd = px(6f) })
        c.addView(chips)
        // voce
        val vrow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(14f), px(6f), px(14f), px(10f))
        }
        vrow.addView(tv(L.t("Voce"), 13f, 0xFFD6D6DE.toInt()), LinearLayout.LayoutParams(0, -2, 1f))
        vrow.addView(tv(Cassa.voiceLabel(activity, r.voice, voices) + " ▾", 13f, 0xFFF4F4F7.toInt(), interMed).apply {
            gravity = Gravity.CENTER
            setPadding(px(12f), 0, px(12f), 0)
            background = round(0x0FFFFFFF, 12f, 0x1FFFFFFF)
            setOnClickListener { pickVoice(r) }
        }, LinearLayout.LayoutParams(-2, px(34f)))
        vrow.addView(tv(L.t("▶ Prova"), 12f, 0xFFFFC83D.toInt(), interBold).apply {
            gravity = Gravity.CENTER
            setPadding(px(12f), 0, px(12f), 0)
            background = round(0x24FFC83D, 12f)
            setOnClickListener { Cassa.tryVoice(activity, kind, r.text, r.voice) }
        }, LinearLayout.LayoutParams(-2, px(34f)).apply { marginStart = px(10f) })
        c.addView(vrow)

        if (kind == Cassa.TIP) {
            c.addView(line(), LinearLayout.LayoutParams(-1, px(1f)))
            val yt = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(px(14f), px(11f), px(14f), px(11f))
            }
            yt.addView(texts(L.t("Video di YouTube nel messaggio"),
                L.t("Se chi dona mette un link di YouTube, parte dalla cassa e si vede sul telefono."), 13f),
                LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = px(12f) })
            yt.addView(Switch(Cassa.ytOn) { Cassa.ytOn = it; save(); render() }.view, LinearLayout.LayoutParams(px(40f), px(24f)))
            c.addView(yt)
            if (Cassa.ytOn) {
                c.addView(field(L.t("Parte da"), Cassa.money(Cassa.ytMin, "EUR")) {
                    askNumber(L.t("Il video parte da (€)"), Cassa.ytMin, true) { Cassa.ytMin = it; save(); render() }
                })
                c.addView(field(L.t("Durata massima"), "${Cassa.ytMaxSec} s") {
                    askNumber(L.t("Durata massima del video (secondi)"), Cassa.ytMaxSec.toDouble(), false) {
                        Cassa.ytMaxSec = it.toInt().coerceIn(10, 600); save(); render()
                    }
                })
                c.addView(tv(L.t("Il video si vede sempre sul telefono, sopra la diretta, col tasto «Salta»: YouTube non permette di sentirlo senza vederlo."),
                    11.5f, 0xFF9C9CAC.toInt()).apply { setLineSpacing(0f, 1.3f); setPadding(px(14f), px(2f), px(14f), px(6f)) })
            }
        }
        c.addView(View(activity), LinearLayout.LayoutParams(-1, px(6f)))
    }

    // Segnaposto [Nome], [Cifra]... disegnati come pillole gialle senza parentesi
    private fun pills(s: Editable, kind: String) {
        for (old in s.getSpans(0, s.length, TagSpan::class.java)) s.removeSpan(old)
        val names = Cassa.tags(kind).joinToString("|")
        for (m in Regex("\\[($names)]").findAll(s)) s.setSpan(TagSpan(L.t(m.groupValues[1])), m.range.first, m.range.last + 1,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    private inner class TagSpan(val label: String) : ReplacementSpan() {
        private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x29FFC83D }
        private val r = RectF()
        override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
            val p = Paint(paint).apply { typeface = interMed }
            return (p.measureText(label) + 14 * d + 4 * d).toInt()
        }
        override fun draw(c: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
            val p = Paint(paint).apply { typeface = interMed; color = 0xFFFFC83D.toInt() }
            val w = p.measureText(label)
            val fm = p.fontMetrics
            r.set(x + 2 * d, y + fm.ascent - 2 * d, x + 2 * d + w + 14 * d, y + fm.descent + 2 * d)
            c.drawRoundRect(r, 6 * d, 6 * d, bg)
            c.drawText(label, x + 2 * d + 7 * d, y.toFloat(), p)
        }
    }

    private fun askNumber(title: String, now: Double, decimals: Boolean, done: (Double) -> Unit) {
        val e = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or (if (decimals) InputType.TYPE_NUMBER_FLAG_DECIMAL else 0)
            setText(if (decimals) String.format(java.util.Locale.ITALY, "%.2f", now) else now.toLong().toString())
            selectAll()
        }
        val box = FrameLayout(activity).apply { setPadding(px(20f), px(8f), px(20f), 0); addView(e) }
        AlertDialog.Builder(activity).setTitle(title).setView(box)
            .setPositiveButton(L.t("OK")) { _, _ ->
                e.text.toString().replace(",", ".").trim().toDoubleOrNull()?.let { if (it >= 0) done(it) }
            }
            .setNegativeButton(L.t("Annulla"), null).show()
    }

    private fun pickVoice(r: Cassa.Rule) {
        if (voices.isEmpty()) {
            Toast.makeText(activity, L.t("Nessuna voce trovata: installa «Servizi di sintesi vocale di Google» dal Play Store."), Toast.LENGTH_LONG).show()
            return
        }
        val labels = voices.mapIndexed { i, v ->
            Cassa.voiceLabel(activity, v.name, voices) + if (v.isNetworkConnectionRequired) L.t(" (serve internet)") else ""
        }.toTypedArray()
        AlertDialog.Builder(activity).setTitle(L.t("Voce"))
            .setSingleChoiceItems(labels, voices.indexOfFirst { it.name == r.voice }) { dlg, i ->
                r.voice = voices[i].name
                Cassa.save(activity)
                Cassa.tryVoice(activity, Cassa.TIP, L.t("Ciao, questa è la mia voce."), r.voice)
                dlg.dismiss()
                render()
            }.show()
    }

    // ---------------------------------------------------------------- StreamElements: si entra e il codice si prende da solo
    @SuppressLint("SetJavaScriptEnabled")
    private fun connectSe() {
        val dlg = androidx.appcompat.app.AppCompatDialog(activity, R.style.PB_FullDialog)
        val box = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(0xFF0A0A0F.toInt()) }
        val top = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(14f), px(12f), px(14f), px(10f))
        }
        top.addView(tv("‹", 22f, 0xFFF4F4F7.toInt()).apply {
            gravity = Gravity.CENTER
            background = round(0x0DFFFFFF, 999f)
            setOnClickListener { dlg.dismiss() }
        }, LinearLayout.LayoutParams(px(36f), px(36f)))
        top.addView(tv(L.t("Entra in StreamElements (anche con Twitch): il collegamento si fa da solo."), 12.5f, 0xFFD6D6DE.toInt()).apply {
            setLineSpacing(0f, 1.3f)
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(10f) })
        box.addView(top)
        val web = WebView(activity)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.webViewClient = WebViewClient()
        box.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
        dlg.setContentView(box)
        var done = false
        val tried = HashSet<String>()
        val script = """(function(){try{
var re=/eyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}/g, found={};
function scan(s){if(typeof s!=='string')return;var m=s.match(re);if(m)m.forEach(function(x){found[x]=1;});}
[localStorage,sessionStorage].forEach(function(st){try{for(var i=0;i<st.length;i++)scan(st.getItem(st.key(i)));}catch(e){}});
scan(document.cookie);
if(location.hostname.indexOf('streamelements.com')>=0&&location.pathname.indexOf('/dashboard')===0){
 if(location.pathname.indexOf('/account/channels')<0){var n=+(sessionStorage.getItem('pbTries')||0)+1;sessionStorage.setItem('pbTries',n);
  if(n>3&&!Object.keys(found).length)location.href='https://streamelements.com/dashboard/account/channels';}
 else{if(!window.__pbShown){var b=[].slice.call(document.querySelectorAll('button,a,span,div')).filter(function(x){return /show secrets|mostra/i.test(x.textContent)&&x.children.length<3;})[0];if(b){window.__pbShown=1;b.click();}}
  scan(document.body?document.body.innerText:'');[].forEach.call(document.querySelectorAll('input,textarea'),function(i){scan(i.value);});}}
return Object.keys(found).join('|');}catch(e){return '';}})()"""
        val tick = object : Runnable {
            override fun run() {
                if (done || !dlg.isShowing) return
                web.evaluateJavascript(script) { res ->
                    val list = (res ?: "").trim('"').split('|').filter { it.length > 40 && tried.add(it) }
                    if (list.isNotEmpty()) Thread {
                        for (cand in list) {
                            val ok = try {
                                Http.request("GET", "https://api.streamelements.com/kappa/v2/channels/me",
                                    mapOf("Authorization" to "Bearer $cand")).ok
                            } catch (_: Exception) { false }
                            if (!ok) continue
                            val tok = Auth.accessToken()
                            val saved = tok != null && try {
                                Http.request("PUT", "${Config.FILES_URL}/v1/secret/se", mapOf("Authorization" to "Bearer $tok"),
                                    JSONObject().put("value", cand).toString()).ok
                            } catch (_: Exception) { false }
                            main.post {
                                if (done) return@post
                                done = true
                                if (saved) {
                                    Cassa.setSeCache(cand)
                                    seLinked = true
                                    Toast.makeText(activity, L.t("StreamElements collegato."), Toast.LENGTH_SHORT).show()
                                } else Toast.makeText(activity, L.t("Collegamento non salvato: riprova."), Toast.LENGTH_LONG).show()
                                dlg.dismiss()
                                render()
                            }
                            return@Thread
                        }
                    }.start()
                }
                main.postDelayed(this, 1500)
            }
        }
        dlg.setOnDismissListener { done = true; web.destroy() }
        dlg.show()
        web.loadUrl("https://streamelements.com/dashboard")
        main.postDelayed(tick, 2000)
    }

    private fun unlinkSe() {
        Thread {
            val tok = Auth.accessToken()
            val ok = tok != null && try {
                Http.request("DELETE", "${Config.FILES_URL}/v1/secret/se", mapOf("Authorization" to "Bearer $tok")).ok
            } catch (_: Exception) { false }
            main.post {
                if (ok) { Cassa.setSeCache(""); seLinked = false; render() }
                else Toast.makeText(activity, L.t("Non riesco a scollegare: controlla la connessione."), Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    // ---------------------------------------------------------------- Streamlabs: si incolla il «Socket API token»
    private fun connectSl() {
        val wrap = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(px(20f), px(8f), px(20f), 0) }
        wrap.addView(TextView(activity).apply {
            text = L.t("1. Premi «Apri Streamlabs» ed entra.\n2. Vai su «API Tokens».\n3. Copia «Your Socket API Token» e incollalo qui sotto.")
            setLineSpacing(0f, 1.3f)
        })
        val e = EditText(activity).apply { hint = L.t("Socket API Token"); setSingleLine() }
        wrap.addView(e)
        val dlg = AlertDialog.Builder(activity).setTitle("Streamlabs").setView(wrap)
            .setPositiveButton(L.t("Salva")) { _, _ ->
                val t = e.text.toString().trim()
                if (t.length < 30) Toast.makeText(activity, L.t("Il codice non sembra giusto: copialo tutto."), Toast.LENGTH_LONG).show()
                else { Cassa.slToken = t; save(); render() }
            }
            .setNeutralButton(L.t("Apri Streamlabs"), null)
            .setNegativeButton(L.t("Annulla"), null).create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                try {
                    activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://streamlabs.com/dashboard#/settings/api-settings")))
                } catch (_: Exception) {}
            }
        }
        dlg.show()
    }
}
