package com.kappagprime.primebroadcaster

import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.res.ResourcesCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.slider.Slider
import org.json.JSONObject

// Musica che suona sul PC (Spotify, YouTube nel browser…): mini lettore sotto l'audio della regia
// e finestra «Musica» aperta, come nella bozza. Comandi: music_toggle / next / prev / volume / select.
class MusicPanel(private val activity: AppCompatActivity, private val send: (JSONObject) -> Unit) {
    private val d = activity.resources.displayMetrics.density
    private fun px(v: Float) = (v * d).toInt()
    private val main = Handler(Looper.getMainLooper())
    private val regular = ResourcesCompat.getFont(activity, R.font.inter_regular)
    private val semi = ResourcesCompat.getFont(activity, R.font.inter_semibold)
    private val bold = ResourcesCompat.getFont(activity, R.font.inter_bold)
    private val grotesk = ResourcesCompat.getFont(activity, R.font.space_grotesk_semibold)

    private var music: JSONObject? = null
    private var musicAt = 0L
    private var art: Bitmap? = null
    private var artKey = ""
    private var volUntil = 0L // mentre si trascina il volume, lo stato di OBS non lo sposta
    // play/pausa appena premuto: vale la scelta fatta finché OBS non la conferma (niente scatto indietro)
    private var playWanted: Boolean? = null
    private var playUntil = 0L

    private fun round(color: Int, radius: Float, stroke: Int = 0) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius * d
        if (stroke != 0) setStroke(px(1f), stroke)
    }

    private fun text(sp: Float, color: Int, face: Typeface?) = TextView(activity).apply {
        textSize = sp
        setTextColor(color)
        typeface = face
        includeFontPadding = false
    }

    private fun oneLine(t: TextView) = t.apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun appColor(app: String): Int = when (app.lowercase()) {
        "spotify" -> 0xFF1ED760.toInt()
        "chrome", "edge", "firefox", "opera", "brave", "vivaldi" -> 0xFFFF4E45.toInt()
        else -> 0xFFFFC83D.toInt()
    }

    private fun placeholder(radius: Float) = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        intArrayOf(0xFFFF7A59.toInt(), 0xFF8A3FFC.toInt(), 0xFF1E1B2E.toInt()),
    ).apply { cornerRadius = radius * d }

    private fun cover(size: Float, radius: Float) = ImageView(activity).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        background = placeholder(radius)
        clipToOutline = true
        layoutParams = LinearLayout.LayoutParams(px(size), px(size))
    }

    private fun roundButton(size: Float, icon: Int, iconSize: Float, bg: Int, tint: Int) = ImageButton(activity).apply {
        setImageResource(icon)
        imageTintList = ColorStateList.valueOf(tint)
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(bg) }
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        val pad = px((size - iconSize) / 2f)
        setPadding(pad, pad, pad, pad)
        layoutParams = LinearLayout.LayoutParams(px(size), px(size))
    }

    private fun cmd(name: String) = JSONObject().put("cmd", "music_$name")

    // ------------------------------------------------------------------ mini lettore

    private val barCover = cover(44f, 10f).apply { elevation = 4 * d }
    private val barTitle = oneLine(text(14f, 0xFFF4F4F7.toInt(), semi))
    private val barSub = oneLine(text(12f, 0xFF9C9CAC.toInt(), regular))
    private val barPrev = roundButton(36f, R.drawable.ic_music_prev, 18f, Color.TRANSPARENT, 0xFFF4F4F7.toInt())
    private val barPlay = roundButton(42f, R.drawable.ic_music_playpause, 18f, 0xFFFFC83D.toInt(), 0xFF14110A.toInt())
    private val barNext = roundButton(36f, R.drawable.ic_music_next, 18f, Color.TRANSPARENT, 0xFFF4F4F7.toInt())

    val bar: LinearLayout = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(px(12f), px(10f), px(12f), px(10f))
        visibility = View.GONE
        isClickable = true
        setOnClickListener { open() }
        addView(barCover)
        val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        col.addView(barTitle)
        col.addView(barSub, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(3f) })
        addView(col, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(12f); marginEnd = px(12f) })
        addView(barPrev)
        addView(barPlay, LinearLayout.LayoutParams(px(42f), px(42f)).apply { marginStart = px(12f); marginEnd = px(12f) })
        addView(barNext)
        Fx.press(this, 0.98f)
        Fx.press(barPrev, 0.85f); Fx.press(barPlay, 0.85f); Fx.press(barNext, 0.85f)
        barPrev.setOnClickListener { send(cmd("prev")) }
        barPlay.setOnClickListener { toggle() }
        barNext.setOnClickListener { send(cmd("next")) }
    }

    private fun paintBar(app: String) {
        val tint = appColor(app)
        bar.background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, null).apply {
            setColors(intArrayOf((tint and 0x00FFFFFF) or 0x24000000, 0x0AFFFFFF, 0x0AFFFFFF), floatArrayOf(0f, 0.7f, 1f))
            cornerRadius = 20 * d
            setStroke(px(1f), 0x17FFFFFF)
        }
    }

    private fun toggle() {
        // risposta subito sul tasto, poi arriva lo stato vero da OBS
        music?.let {
            val want = !it.optBoolean("playing")
            it.put("playing", want)
            playWanted = want
            playUntil = System.currentTimeMillis() + 3_000
            musicAt = System.currentTimeMillis()
            paint()
        }
        send(cmd("toggle"))
    }

    // ------------------------------------------------------------------ finestra aperta

    private var sheet: BottomSheetDialog? = null
    private var sCover: ImageView? = null
    private var sTitle: TextView? = null
    private var sSub: TextView? = null
    private var sFill: View? = null
    private var sTrack: FrameLayout? = null
    private var sPos: TextView? = null
    private var sDur: TextView? = null
    private var sPlay: ImageButton? = null
    private var sPrev: ImageButton? = null
    private var sNext: ImageButton? = null
    private var sPlayer: TextView? = null
    private var sVol: Slider? = null
    private var sVolText: TextView? = null
    private var sVolRow: View? = null

    private val tick = object : Runnable {
        override fun run() {
            if (sheet == null) return
            paintProgress()
            main.postDelayed(this, 500)
        }
    }

    private fun open() {
        if (sheet != null) return
        val dlg = BottomSheetDialog(activity)
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(0xFF121219.toInt())
                cornerRadii = floatArrayOf(28 * d, 28 * d, 28 * d, 28 * d, 0f, 0f, 0f, 0f)
                setStroke(px(1f), 0x14FFFFFF)
            }
            setPadding(px(22f), px(10f), px(22f), px(24f))
        }
        box.addView(View(activity).apply { background = round(0x2EFFFFFF, 3f) },
            LinearLayout.LayoutParams(px(40f), px(5f)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = px(16f) })

        val head = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(text(22f, 0xFFF4F4F7.toInt(), grotesk).apply { text = L.t("Musica") })
        head.addView(View(activity), LinearLayout.LayoutParams(0, 1, 1f))
        val player = text(13f, 0xFFF4F4F7.toInt(), regular).apply {
            gravity = Gravity.CENTER
            background = round(0x0DFFFFFF, 17f, 0x1FFFFFFF)
            setPadding(px(12f), 0, px(12f), 0)
            setOnClickListener { choosePlayer(this) }
        }
        head.addView(player, LinearLayout.LayoutParams(-2, px(34f)))
        box.addView(head)

        val big = cover(230f, 22f).apply { elevation = 18 * d }
        box.addView(big, LinearLayout.LayoutParams(px(230f), px(230f)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = px(22f) })

        val title = text(20f, 0xFFF4F4F7.toInt(), bold).apply { gravity = Gravity.CENTER; maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        box.addView(title, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(22f) })
        val sub = oneLine(text(14f, 0xFF9C9CAC.toInt(), regular)).apply { gravity = Gravity.CENTER }
        box.addView(sub, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(4f) })

        val track = FrameLayout(activity).apply { background = round(0x1AFFFFFF, 3f) }
        val fill = View(activity).apply { background = round(0xFFF4F4F7.toInt(), 3f) }
        track.addView(fill, FrameLayout.LayoutParams(0, -1))
        box.addView(track, LinearLayout.LayoutParams(-1, px(5f)).apply { topMargin = px(18f) })
        val times = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        val pos = text(11f, 0xFF9C9CAC.toInt(), regular)
        val dur = text(11f, 0xFF9C9CAC.toInt(), regular)
        times.addView(pos)
        times.addView(View(activity), LinearLayout.LayoutParams(0, 1, 1f))
        times.addView(dur)
        box.addView(times, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(6f) })

        val keys = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        val prev = roundButton(54f, R.drawable.ic_music_prev, 24f, 0x0FFFFFFF, 0xFFF4F4F7.toInt())
        val play = roundButton(74f, R.drawable.ic_music_playpause, 28f, 0xFFFFC83D.toInt(), 0xFF14110A.toInt()).apply {
            elevation = 8 * d
            outlineSpotShadowColor = 0x40FFC83D
        }
        val next = roundButton(54f, R.drawable.ic_music_next, 24f, 0x0FFFFFFF, 0xFFF4F4F7.toInt())
        keys.addView(prev)
        keys.addView(play, LinearLayout.LayoutParams(px(74f), px(74f)).apply { marginStart = px(26f); marginEnd = px(26f) })
        keys.addView(next)
        Fx.press(prev, 0.88f); Fx.press(play, 0.88f); Fx.press(next, 0.88f); Fx.press(player, 0.95f)
        prev.setOnClickListener { send(cmd("prev")) }
        play.setOnClickListener { toggle() }
        next.setOnClickListener { send(cmd("next")) }
        box.addView(keys, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(10f) })

        val volRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        volRow.addView(ImageView(activity).apply { setImageResource(R.drawable.ic_music_volume) }, LinearLayout.LayoutParams(px(20f), px(20f)))
        val slider = Slider(activity).apply {
            valueFrom = 0f
            valueTo = 100f
            stepSize = 1f
            trackHeight = px(6f)
            trackActiveTintList = ColorStateList.valueOf(0xFFFFC83D.toInt())
            trackInactiveTintList = ColorStateList.valueOf(0x1AFFFFFF)
            thumbTintList = ColorStateList.valueOf(Color.WHITE)
            thumbRadius = px(9f)
            haloRadius = 0
            labelBehavior = com.google.android.material.slider.LabelFormatter.LABEL_GONE
            isTickVisible = false
        }
        var lastSent = 0L
        slider.addOnChangeListener { _, v, fromUser ->
            if (!fromUser) return@addOnChangeListener
            volUntil = System.currentTimeMillis() + 2_500
            sVolText?.text = "${v.toInt()}%"
            val now = System.currentTimeMillis()
            if (now - lastSent > 150) {
                lastSent = now
                send(cmd("volume").put("value", v.toInt()))
            }
        }
        slider.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(s: Slider) {}
            override fun onStopTrackingTouch(s: Slider) {
                volUntil = System.currentTimeMillis() + 2_500
                send(cmd("volume").put("value", s.value.toInt()))
            }
        })
        volRow.addView(slider, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(4f); marginEnd = px(4f) })
        val volText = text(13f, 0xFF9C9CAC.toInt(), regular).apply { gravity = Gravity.END }
        volRow.addView(volText, LinearLayout.LayoutParams(px(36f), -2))
        box.addView(volRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(20f) })
        box.addView(text(12f, 0xFF6E6E80.toInt(), regular).apply {
            text = L.t("Volume della sola musica sul PC: microfono e gioco non cambiano.")
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8f) })

        sCover = big; sTitle = title; sSub = sub; sFill = fill; sTrack = track; sPos = pos; sDur = dur
        sPlay = play; sPrev = prev; sNext = next; sPlayer = player; sVol = slider; sVolText = volText; sVolRow = volRow
        dlg.setContentView(box)
        dlg.window?.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.setBackgroundColor(Color.TRANSPARENT)
        dlg.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        dlg.behavior.skipCollapsed = true
        dlg.setOnDismissListener {
            sheet = null
            main.removeCallbacks(tick)
        }
        sheet = dlg
        paint()
        dlg.show()
        main.post(tick)
        // la copertina entra con uno zoom morbido
        big.scaleX = 0.82f; big.scaleY = 0.82f; big.alpha = 0f
        big.animate().scaleX(1f).scaleY(1f).alpha(1f).setStartDelay(120).setDuration(420)
            .setInterpolator(android.view.animation.OvershootInterpolator(1.4f)).start()
    }

    private fun choosePlayer(anchor: View) {
        val m = music ?: return
        val list = m.optJSONArray("players") ?: return
        val pop = PopupMenu(activity, anchor)
        for (i in 0 until list.length()) {
            val p = list.optJSONObject(i) ?: continue
            val item = pop.menu.add(0, i, i, p.optString("app"))
            item.isCheckable = true
            item.isChecked = p.optString("id") == m.optString("cur")
        }
        pop.setOnMenuItemClickListener { item ->
            list.optJSONObject(item.itemId)?.let { send(cmd("select").put("player", it.optString("id"))) }
            true
        }
        pop.show()
    }

    private fun clock(s: Double): String {
        val t = s.toLong().coerceAtLeast(0)
        return if (t >= 3600) "%d:%02d:%02d".format(t / 3600, t / 60 % 60, t % 60) else "%d:%02d".format(t / 60, t % 60)
    }

    private fun nowPos(m: JSONObject): Double {
        val dur = m.optDouble("dur", 0.0)
        var p = m.optDouble("pos", 0.0)
        if (m.optBoolean("playing")) p += (System.currentTimeMillis() - musicAt) / 1000.0
        return if (dur > 0) p.coerceAtMost(dur) else p
    }

    private fun paintProgress() {
        val m = music ?: return
        val dur = m.optDouble("dur", 0.0)
        val track = sTrack ?: return
        val visible = if (dur > 0) View.VISIBLE else View.INVISIBLE
        track.visibility = visible
        sPos?.visibility = visible
        sDur?.visibility = visible
        if (dur <= 0) return
        val p = nowPos(m)
        sPos?.text = clock(p)
        sDur?.text = clock(dur)
        val w = track.width
        if (w > 0) sFill?.layoutParams = (sFill?.layoutParams as FrameLayout.LayoutParams).apply { width = (w * (p / dur)).toInt().coerceIn(0, w) }
        else track.post { paintProgress() }
    }

    private fun paint() {
        val m = music
        val app = m?.optString("app").orEmpty()
        val title = m?.optString("title").orEmpty().ifEmpty { app }
        val artist = m?.optString("artist").orEmpty()
        val playing = m?.optBoolean("playing") == true
        val icon = if (playing) R.drawable.ic_music_playpause else R.drawable.ic_music_play

        paintBar(app)
        barTitle.text = title
        barSub.text = SpannableStringBuilder().apply {
            if (artist.isNotEmpty()) append("$artist · ")
            val s = length
            append(app)
            setSpan(ForegroundColorSpan(appColor(app)), s, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        barPlay.setImageResource(icon)
        val pic = if (m != null && m.optString("art") == artKey) art else null // copertina del brano giusto
        barCover.setImageBitmap(pic)
        fun enable(b: View, on: Boolean) { b.isEnabled = on; b.alpha = if (on) 1f else 0.35f }
        enable(barPrev, m?.optBoolean("canPrev") != false)
        enable(barNext, m?.optBoolean("canNext") != false)

        if (sheet == null || m == null) return
        sCover?.setImageBitmap(pic)
        sTitle?.text = title
        val album = m.optString("album")
        sSub?.text = listOf(artist, album).filter { it.isNotEmpty() }.joinToString(" · ")
        sSub?.visibility = if (sSub?.text.isNullOrEmpty()) View.GONE else View.VISIBLE
        sPlay?.setImageResource(icon)
        sPrev?.let { enable(it, m.optBoolean("canPrev", true)) }
        sNext?.let { enable(it, m.optBoolean("canNext", true)) }
        sPlayer?.text = SpannableStringBuilder().apply {
            append("● ")
            setSpan(ForegroundColorSpan(appColor(app)), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            append(app)
            if ((m.optJSONArray("players")?.length() ?: 0) > 1) append(" ▾")
        }
        val vol = m.optInt("vol", -1)
        sVolRow?.alpha = if (vol < 0) 0.4f else 1f
        sVol?.isEnabled = vol >= 0
        if (vol >= 0 && System.currentTimeMillis() > volUntil) {
            sVol?.value = vol.coerceIn(0, 100).toFloat()
            sVolText?.text = "$vol%"
        } else if (vol < 0) sVolText?.text = "–"
        paintProgress()
    }

    // Stato da OBS (ogni volta che cambia qualcosa, più un segnale ogni 5 s)
    fun update(m: JSONObject?, allowed: Boolean, show: Boolean) {
        val any = m?.optBoolean("any") == true
        if (any) {
            playWanted?.let { want ->
                if (m!!.optBoolean("playing") == want || System.currentTimeMillis() > playUntil) playWanted = null
                else m.put("playing", want)
            }
            music = m
            musicAt = System.currentTimeMillis()
        }
        bar.visibility = if (allowed && show && any) View.VISIBLE else View.GONE
        if (!any || !allowed) sheet?.dismiss()
        if (any) paint()
    }

    fun setArt(key: String, b64: String) {
        if (key == artKey) return
        val changed = artKey.isNotEmpty()
        artKey = key
        if (changed) Fx.popIn(barCover)
        art = try {
            val bytes = Base64.decode(b64, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Exception) {
            null
        }
        paint()
    }

    fun close() {
        sheet?.dismiss()
    }
}
