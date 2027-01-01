// Disegno su iPhone: le stesse funzioni della libreria grafica di Android (Skia), sulla scheda grafica dell'iPhone
@file:OptIn(ExperimentalForeignApi::class)
package pb.ios

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuffColorFilter
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import kotlinx.cinterop.*
import org.jetbrains.skia.*
import org.jetbrains.skia.Paint as SPaint
import org.jetbrains.skia.Path as SPath
import org.jetbrains.skia.Canvas as SCanvas
import org.jetbrains.skia.shaper.Shaper
import org.jetbrains.skia.shaper.ShapingOptions
import pb.ponte.*

// Carattere: la faccia di Skia e le misure lette dal file, come fa Android
class Faccia(val t: Typeface, file: ByteArray?) {
    val top: Float; val asc: Float; val desc: Float; val bot: Float
    private val ha = HashMap<Int, Boolean>()
    fun ha(c: Int): Boolean = ha.getOrPut(c) { t.getUTF32Glyph(c).toInt() != 0 }
    private val font = HashMap<Int, Font>()
    fun font(dim: Float, finto: Boolean): Font = font.getOrPut(dim.toRawBits() * 2 + (if (finto) 1 else 0)) { if (font.size > 200) font.clear(); Font(t, dim).apply { isSubpixel = true; isLinearMetrics = true; hinting = FontHinting.NONE; edging = FontEdging.ANTI_ALIAS; isBaselineSnapped = false; isEmboldened = finto } }
    init {
        var r: FloatArray? = null
        if (file != null) try {
            fun u(i: Int) = (file[i].toInt() and 255 shl 8) or (file[i + 1].toInt() and 255)
            fun s(i: Int) = u(i)  .toShort().toFloat()
            val n = u(4); val tab = HashMap<String, Int>(); for (k in 0 until n) { val o = 12 + 16 * k; tab[file.decodeToString(o, o + 4)] = (u(o + 8) shl 16) or u(o + 10) }
            val head = tab["head"]!!; val hhea = tab["hhea"]!!; val os2 = tab["OS/2"]; val em = u(head + 18).toFloat()
            var a = s(hhea + 4); var d = s(hhea + 6)
            if (os2 != null && u(os2 + 62) and 128 != 0) { a = s(os2 + 68); d = s(os2 + 70) }
            r = floatArrayOf(-s(head + 42) / em, -a / em, -d / em, -s(head + 38) / em)
        } catch (_: Exception) {}
        if (r == null) { val m = Font(t, 1000f).metrics; r = floatArrayOf(m.top / 1000, m.ascent / 1000, m.descent / 1000, m.bottom / 1000) }
        top = r[0]; asc = r[1]; desc = r[2]; bot = r[3]
    }
}
class Immagine(val w: Int, val h: Int, private var img: Image?) { // immagine: pixel fermi, oppure un foglio su cui si disegna
    private var foglio: Surface? = null; private val l = Monitor()
    fun image(): Image = l.con { img ?: foglio().makeImageSnapshot().also { img = it } }
    private fun foglio(): Surface = foglio ?: Surface.makeRaster(ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.PREMUL, ColorSpace.sRGB)).also { s -> img?.let { s.canvas.drawImage(it, 0f, 0f) }; foglio = s }
    fun tela(): SCanvas = l.con { val f = foglio(); img = null; f.canvas }
}

object GraficaIos : Grafica {
    private fun file(n: String) = sistema.risorsa("fonts/$n")
    private val robotoB by lazy { file("Roboto-Regular.ttf")!! }
    private val roboto0 by lazy { FontMgr.default.makeFromData(Data.makeFromBytes(robotoB))!! }
    private fun roboto(peso: Float, largo: Float, ital: Boolean) = Faccia(roboto0.makeClone(arrayOf(FontVariation("wght", peso), FontVariation("wdth", largo), FontVariation("ital", if (ital) 1f else 0f))), robotoB)
    private val base by lazy { roboto(400f, 100f, false) }
    private val simboli by lazy { listOf("NotoSansSymbols-Regular-Subsetted.ttf", "NotoSansSymbols-Regular-Subsetted2.ttf").mapNotNull { n -> file(n)?.let { b -> FontMgr.default.makeFromData(Data.makeFromBytes(b))?.let { Faccia(it, b) } } } }
    private val faccine by lazy { FontMgr.default.matchFamilyStyle("Apple Color Emoji", FontStyle.NORMAL)?.let { t -> Faccia(t, null) } ?: base }
    private val altri = HashMap<Int, Faccia>()
    private fun sistema(c: Int): Faccia? = altri.getOrPut(c) { FontMgr.default.matchFamilyStyleCharacter(null, FontStyle.NORMAL, arrayOf("it"), c)?.let { Faccia(it, null) } ?: base }

    override fun typeface(name: String, bytes: ByteArray?): Any = l.con {
        if ('@' in name) { val (f, p) = name.split('@'); val i = p.endsWith("i"); val w = p.trimEnd('i').toFloat()
            if (f == "fisso") Faccia(FontMgr.default.matchFamilyStyle("Menlo", FontStyle.NORMAL) ?: roboto0, null) else roboto(w, if (f == "stretto") 75f else 100f, i) }
        else FontMgr.default.makeFromData(Data.makeFromBytes(bytes!!))?.let { Faccia(it, bytes) } ?: base
    }
    override fun metrica(t: Any, size: Float, bold: Boolean): Metrica { t as Faccia; return Metrica(t.top * size, t.asc * size, t.desc * size, t.bot * size) }

    // ---- testo: pezzi con lo stesso carattere, misurati con HarfBuzz come su Android
    private class Pezzo(val f: Faccia, val t: String)
    private fun pezzi(f: Faccia, s: String): List<Pezzo> {
        val o = ArrayList<Pezzo>(); var cur: Faccia? = null; val b = StringBuilder(); var i = 0; var unito = false
        while (i < s.length) {
            val c = s.codePointAt(i); val n = if (c > 0xFFFF) 2 else 1
            val g = if (cur != null && (unito || c == 0xFE0F || c == 0x200D || c == 0x20E3 || c in 0x1F3FB..0x1F3FF)) cur
                else if (c >= 0x1F000 || (i + n < s.length && s[i + n].code == 0xFE0F)) faccine
                else if (c < 32 || f.ha(c)) f else if (base.ha(c)) base else simboli.firstOrNull { it.ha(c) } ?: if (faccine.ha(c)) faccine else sistema(c) ?: f
            unito = c == 0x200D
            if (g !== cur) { if (b.isNotEmpty()) o.add(Pezzo(cur!!, b.toString())); b.clear(); cur = g }
            for (k in 0 until n) b.append(s[i + k]); i += n
        }
        if (b.isNotEmpty()) o.add(Pezzo(cur!!, b.toString()))
        return o
    }
    class Riga(val larga: Float, val blob: TextBlob?)
    private data class Chiave(val f: Faccia, val s: String, val dim: Float, val sp: Float, val finto: Boolean)
    private val righe = HashMap<Chiave, Riga>(); private val l = Monitor()
    private val forma by lazy { Shaper.makeShapeThenWrap() }
    private val senzaLegami = ShapingOptions.DEFAULT.withFeatures(arrayOf(FontFeature("liga", 0), FontFeature("clig", 0)))
    fun riga(f: Faccia, s: String, dim: Float, sp: Float, finto: Boolean): Riga = l.con { righe.getOrPut(Chiave(f, s, dim, sp, finto)) {
        if (righe.size > 6000) righe.clear()
        val k = TextBlobBuilder(); var x = 0f; var glifi = 0
        for (p in pezzi(f, s)) {
            val fo = p.f.font(dim, finto && p.f === f)
            val r = forma.shapeLine(p.t, fo, if (sp != 0f) senzaLegami else ShapingOptions.DEFAULT)
            val g = r.glyphs; val q = r.positions; if (g.isEmpty()) continue
            val pos = Array(g.size) { i -> Point(x + q[i * 2] + i * sp * dim, q[i * 2 + 1]) }
            k.appendRunPos(fo, g, pos); glifi += g.size
            x += r.width + g.size * sp * dim
        }
        if (glifi > 0) x -= sp * dim // come Android 15: niente spazio ai bordi
        Riga(x, if (glifi > 0) k.build() else null)
    } }
    override fun larghezza(s: String, p: Paint): Float = riga(p.faccia.dati as Faccia, s, p.textSize, p.letterSpacing, p.finto).larga * p.textScaleX
    override fun ripiego(s: String, p: Paint): Metrica? { val f = p.faccia.dati as Faccia; var a = 0f; var d = 0f; var b = 0f; var t = 0f; for (x in l.con { pezzi(f, s) }) if (x.f !== f) { a = minOf(a, if (x.f === faccine) base.asc else x.f.asc); d = maxOf(d, if (x.f === faccine) base.desc else x.f.desc); t = a; b = d }; return if (b == 0f) null else Metrica(t * p.textSize, a * p.textSize, d * p.textSize, b * p.textSize) }

    // ---- immagini
    override fun bitmap(w: Int, h: Int): Any = Immagine(w, h, null)
    override fun telaPer(b: Bitmap): Tela = TelaIos((b.dati as? Immagine ?: Immagine(b.width, b.height, null)).tela())
    override fun decode(bytes: ByteArray): Bitmap? = try { val i = Image.makeFromEncoded(bytes); val v = Immagine(i.width, i.height, null); v.tela().drawImage(i, 0f, 0f); Bitmap(i.width, i.height, v) } catch (_: Throwable) { null }
    override fun encode(b: Bitmap, png: Boolean, quality: Int): ByteArray = (b.dati as Immagine).image().encodeToData(if (png) EncodedImageFormat.PNG else EncodedImageFormat.JPEG, quality)?.bytes ?: ByteArray(0)
    private fun nudo(w: Int, h: Int) = ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL, ColorSpace.sRGB)
    fun byte(b: Bitmap, premolt: Boolean): ByteArray { val m = org.jetbrains.skia.Bitmap(); val i = if (premolt) ImageInfo(b.width, b.height, ColorType.BGRA_8888, ColorAlphaType.PREMUL, ColorSpace.sRGB) else nudo(b.width, b.height); m.allocPixels(i); (b.dati as Immagine).image().readPixels(m); return (m.readPixels(i, b.width * 4, 0, 0) ?: ByteArray(b.width * b.height * 4)).also { m.close() } }
    override fun pixels(b: Bitmap): IntArray { val a = byte(b, false); return IntArray(b.width * b.height) { (a[it * 4].toInt() and 255) or ((a[it * 4 + 1].toInt() and 255) shl 8) or ((a[it * 4 + 2].toInt() and 255) shl 16) or (a[it * 4 + 3].toInt() shl 24) } }
    override fun setPixels(b: Bitmap, px: IntArray) { val a = ByteArray(px.size * 4); for (i in px.indices) { val c = px[i]; a[i * 4] = c.toByte(); a[i * 4 + 1] = (c ushr 8).toByte(); a[i * 4 + 2] = (c ushr 16).toByte(); a[i * 4 + 3] = (c ushr 24).toByte() }; b.dati = Immagine(b.width, b.height, Image.makeRaster(nudo(b.width, b.height), a, b.width * 4)) }
}

class TelaIos(val c: SCanvas) : Tela {
    override fun save() = c.save()
    override fun saveLayer(l: Float, t: Float, r: Float, b: Float, alpha: Float): Int { q.reset(); q.color = (alpha * 255).toInt().coerceIn(0, 255) shl 24; return c.saveLayer(l, t, r, b, q) }
    override fun restore() { c.restore() }
    override fun restoreTo(n: Int) { c.restoreToCount(n) }
    override fun translate(x: Float, y: Float) { c.translate(x, y) }
    override fun scale(x: Float, y: Float) { c.scale(x, y) }
    override fun rotate(deg: Float) { c.rotate(deg) }
    override fun concat(m: FloatArray) { c.concat(Matrix33(m[0], m[1], m[2], m[3], m[4], m[5], m[6], m[7], m[8])) }
    override fun clipRect(l: Float, t: Float, r: Float, b: Float) { c.clipRect(l, t, maxOf(l, r), maxOf(t, b), true) }
    private fun strada(p: android.graphics.Path): SPath {
        (p.nativo as? SPath)?.let { if (p.nativoV == p.versione * 2 + p.fillType.ordinal) return it else it.close() }
        val o = SPath(); var k = 0; val f = p.pts
        for (x in p.ops) when (x) { 0 -> { o.moveTo(f[k], f[k + 1]); k += 2 }; 1 -> { o.lineTo(f[k], f[k + 1]); k += 2 }; 2 -> { o.quadTo(f[k], f[k + 1], f[k + 2], f[k + 3]); k += 4 }; 3 -> { o.cubicTo(f[k], f[k + 1], f[k + 2], f[k + 3], f[k + 4], f[k + 5]); k += 6 }; else -> o.closePath() }
        o.fillMode = if (p.fillType == android.graphics.Path.FillType.EVEN_ODD) PathFillMode.EVEN_ODD else PathFillMode.WINDING
        p.nativo = o; p.nativoV = p.versione * 2 + p.fillType.ordinal; return o
    }
    override fun clipPath(p: android.graphics.Path) { c.clipPath(strada(p), true) }
    private val q = SPaint()
    private val modi = arrayOf(BlendMode.CLEAR, BlendMode.SRC, BlendMode.DST, BlendMode.SRC_OVER, BlendMode.DST_OVER, BlendMode.SRC_IN, BlendMode.DST_IN, BlendMode.SRC_OUT, BlendMode.DST_OUT, BlendMode.SRC_ATOP, BlendMode.DST_ATOP, BlendMode.XOR, BlendMode.PLUS, BlendMode.MODULATE, BlendMode.SCREEN)
    private val tm = arrayOf(FilterTileMode.CLAMP, FilterTileMode.REPEAT, FilterTileMode.MIRROR)
    private fun forma(q: SPaint, p: Paint) { q.isAntiAlias = true; q.mode = when (p.style) { Paint.Style.FILL -> PaintMode.FILL; Paint.Style.STROKE -> PaintMode.STROKE; else -> PaintMode.STROKE_AND_FILL }; q.strokeWidth = p.strokeWidth; q.strokeCap = when (p.strokeCap) { Paint.Cap.BUTT -> PaintStrokeCap.BUTT; Paint.Cap.ROUND -> PaintStrokeCap.ROUND; else -> PaintStrokeCap.SQUARE }; q.strokeJoin = when (p.strokeJoin) { Paint.Join.MITER -> PaintStrokeJoin.MITER; Paint.Join.ROUND -> PaintStrokeJoin.ROUND; else -> PaintStrokeJoin.BEVEL } }
    // disegna con il pennello di Android (colore, sfumature, filtri, ombra)
    private inline fun con(p: Paint, f: (SPaint) -> Unit) {
        if (p.ombraR > 0) { q.reset(); forma(q, p); q.color = p.ombraC; val m = MaskFilter.makeBlur(FilterBlurMode.NORMAL, p.ombraR * 0.57735f + 0.5f); q.maskFilter = m; c.save(); c.translate(p.ombraX, p.ombraY); f(q); c.restore(); q.maskFilter = null; m.close() }
        q.reset(); forma(q, p); q.color = p.color
        val sh = p.shader; var s: Shader? = null
        if (sh != null) { val m = sh.local?.m?.let { Matrix33(it[0], it[1], it[2], it[3], it[4], it[5], it[6], it[7], it[8]) }
            s = when (sh) {
                is LinearGradient -> Shader.makeLinearGradient(sh.x0, sh.y0, sh.x1, sh.y1, sh.colors, sh.positions, GradientStyle(tm[sh.tile.ordinal], false, m))
                is RadialGradient -> Shader.makeRadialGradient(sh.cx, sh.cy, maxOf(sh.r, 0.01f), sh.colors, sh.positions, GradientStyle(tm[sh.tile.ordinal], false, m))
                is BitmapShader -> (sh.bitmap.dati as? Immagine)?.image()?.makeShader(tm[sh.tx.ordinal], tm[sh.ty.ordinal], SamplingMode.LINEAR, m)
                else -> null }; q.shader = s }
        (p.xfermode as? PorterDuffXfermode)?.let { q.blendMode = modi[it.mode.ordinal] }
        val cf = (p.colorFilter as? PorterDuffColorFilter)?.let { ColorFilter.makeBlend(it.color, modi[it.mode.ordinal]) }; q.colorFilter = cf
        val pe = (p.pathEffect as? DashPathEffect)?.let { PathEffect.makeDash(it.intervals, it.phase) }; q.pathEffect = pe
        f(q)
        if (s != null) { q.shader = null; s.close() }; if (cf != null) { q.colorFilter = null; cf.close() }; if (pe != null) { q.pathEffect = null; pe.close() }
    }
    override fun rect(l: Float, t: Float, r: Float, b: Float, p: Paint) = con(p) { if (r >= l && b >= t) c.drawRect(l, t, r, b, it) }
    override fun roundRect(l: Float, t: Float, r: Float, b: Float, radii: FloatArray, p: Paint) = con(p) { if (r >= l && b >= t) c.drawRRect(l, t, r, b, radii, it) }
    override fun oval(l: Float, t: Float, r: Float, b: Float, p: Paint) = con(p) { if (r >= l && b >= t) c.drawOval(l, t, r, b, it) }
    override fun arc(l: Float, t: Float, r: Float, b: Float, start: Float, sweep: Float, center: Boolean, p: Paint) = con(p) { if (r >= l && b >= t) c.drawArc(l, t, r, b, start, sweep, center, it) }
    override fun line(x0: Float, y0: Float, x1: Float, y1: Float, p: Paint) = con(p) { c.drawLine(x0, y0, x1, y1, it) }
    override fun path(path: android.graphics.Path, p: Paint) { val s = strada(path); con(p) { c.drawPath(s, it) } }
    override fun text(s: String, x: Float, y: Float, p: Paint) { val b = GraficaIos.riga(p.faccia.dati as Faccia, s, p.textSize, p.letterSpacing, p.finto).blob ?: return; if (p.textScaleX != 1f) { c.save(); c.translate(x, y); c.scale(p.textScaleX, 1f); con(p) { c.drawTextBlob(b, 0f, 0f, it) }; c.restore() } else con(p) { c.drawTextBlob(b, x, y, it) } }
    override fun bitmap(b: Bitmap, sl: Float, st: Float, sr: Float, sb: Float, l: Float, t: Float, r: Float, bb: Float, p: Paint?) { val i = (b.dati as? Immagine)?.image() ?: return; if (r <= l || bb <= t) return
        fun f(q: SPaint) { c.drawImageRect(i, Rect(sl, st, sr, sb), Rect(l, t, r, bb), SamplingMode.LINEAR, q, false) }
        if (p != null) con(p) { f(it) } else { q.reset(); q.isAntiAlias = true; f(q) } }
    override fun clear() { q.reset(); q.blendMode = BlendMode.CLEAR; c.drawPaint(q) }
}
