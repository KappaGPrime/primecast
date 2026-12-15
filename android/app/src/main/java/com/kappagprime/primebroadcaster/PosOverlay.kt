package com.kappagprime.primebroadcaster

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View

// Sopra l'anteprima della regia: i riquadri delle fonti della scena.
// Con la scheda Posizioni aperta si tocca una fonte per sceglierla e la si trascina col dito.
class PosOverlay(context: Context) : View(context) {
    data class Box(val id: Long, val name: String, val r: RectF)

    var canvasW = 1920f
    var canvasH = 1080f
    var boxes: List<Box> = emptyList()
        set(v) { field = v; invalidate() }
    var selected: Long = -1
        set(v) { field = v; invalidate() }
    var active = false
        set(v) { field = v; invalidate() }
    var onPick: (Long) -> Unit = {}
    var onDrag: (Float, Float) -> Unit = { _, _ -> } // spostamento in pixel della tela

    // mentre si trascina il riquadro scelto segue il dito (lo stato del PC arriva un attimo dopo)
    private var dragBase: RectF? = null // riquadro scelto com'era quando si è appoggiato il dito
    private var dragDx = 0f
    private var dragDy = 0f
    var dragging = false
        private set

    private val d = resources.displayMetrics.density
    private val sel = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f * d; color = Color.parseColor("#FFC83D") }
    private val selFill = Paint().apply { color = Color.parseColor("#33FFC83D") }
    private val other = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1f * d; color = Color.parseColor("#AAFFFFFF")
        pathEffect = DashPathEffect(floatArrayOf(6 * d, 4 * d), 0f)
    }
    private val handle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FFC83D") }

    private fun scale(): FloatArray {
        val s = minOf(width / canvasW, height / canvasH)
        return floatArrayOf(s, (width - canvasW * s) / 2f, (height - canvasH * s) / 2f)
    }

    override fun onDraw(c: Canvas) {
        if (!active) return
        val (s, ox, oy) = scale().let { Triple(it[0], it[1], it[2]) }
        for (b in boxes.asReversed()) {
            val isSel = b.id == selected
            val dx = if (isSel && dragBase != null) dragDx else 0f
            val dy = if (isSel && dragBase != null) dragDy else 0f
            val br = if (isSel) dragBase ?: b.r else b.r
            val r = RectF(ox + (br.left + dx) * s, oy + (br.top + dy) * s, ox + (br.right + dx) * s, oy + (br.bottom + dy) * s)
            if (isSel) {
                c.drawRect(r, selFill)
                c.drawRect(r, sel)
                val h = 3.5f * d
                for (p in listOf(r.left to r.top, r.right to r.top, r.left to r.bottom, r.right to r.bottom)) c.drawCircle(p.first, p.second, h, handle)
            } else c.drawRect(r, other)
        }
    }

    private var lastX = 0f
    private var lastY = 0f

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!active) return false
        val (s, ox, oy) = scale().let { Triple(it[0], it[1], it[2]) }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val cx = (e.x - ox) / s
                val cy = (e.y - oy) / s
                // la fonte più in alto sotto il dito (se si tocca quella scelta, resta quella)
                val cur = boxes.firstOrNull { it.id == selected && it.r.contains(cx, cy) }
                val hit = cur ?: boxes.firstOrNull { it.r.contains(cx, cy) }
                if (hit != null && hit.id != selected) onPick(hit.id)
                if (hit == null) return true
                dragging = true
                dragBase = RectF(hit.r)
                dragDx = 0f; dragDy = 0f
                lastX = e.x; lastY = e.y
            }
            MotionEvent.ACTION_MOVE -> if (dragging) {
                val dx = (e.x - lastX) / s
                val dy = (e.y - lastY) / s
                lastX = e.x; lastY = e.y
                dragDx += dx; dragDy += dy
                onDrag(dx, dy)
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                // il riquadro resta dov'è finché arriva la posizione vera dal PC
                postDelayed({ if (!dragging) { dragBase = null; dragDx = 0f; dragDy = 0f; invalidate() } }, 900)
            }
        }
        return true
    }

    // posizione vera arrivata dal PC: lo spostamento provvisorio non serve più
    fun settle() {
        invalidate()
    }
}
