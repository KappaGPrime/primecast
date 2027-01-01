package android.text

import android.graphics.*
import android.text.style.*

object InputType { const val TYPE_CLASS_TEXT = 1; const val TYPE_CLASS_NUMBER = 2; const val TYPE_CLASS_PHONE = 3; const val TYPE_TEXT_VARIATION_URI = 16; const val TYPE_TEXT_VARIATION_PASSWORD = 128; const val TYPE_TEXT_VARIATION_VISIBLE_PASSWORD = 144; const val TYPE_TEXT_FLAG_CAP_SENTENCES = 0x4000; const val TYPE_TEXT_FLAG_MULTI_LINE = 0x20000; const val TYPE_TEXT_FLAG_NO_SUGGESTIONS = 0x80000; const val TYPE_NUMBER_FLAG_DECIMAL = 0x2000; const val TYPE_NUMBER_FLAG_SIGNED = 0x1000; const val TYPE_TEXT_VARIATION_EMAIL_ADDRESS = 32; const val TYPE_TEXT_FLAG_AUTO_CORRECT = 0x8000; const val TYPE_TEXT_VARIATION_SHORT_MESSAGE = 64; const val TYPE_NULL = 0 }
interface Editable : Spannable { fun clear(); fun append(s: CharSequence): Editable; fun insert(i: Int, s: CharSequence): Editable; fun replace(a: Int, b: Int, s: CharSequence): Editable }
interface TextWatcher { fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int); fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int); fun afterTextChanged(s: Editable?) }
interface InputFilter { class LengthFilter(val max: Int) : InputFilter; class AllCaps : InputFilter }
object TextUtils { enum class TruncateAt { START, MIDDLE, END, MARQUEE }; fun isEmpty(s: CharSequence?) = s.isNullOrEmpty(); fun htmlEncode(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    fun ellipsize(s: CharSequence, p: TextPaint, w: Float, t: TruncateAt): CharSequence { val x = s.toString(); if (p.measureText(x) <= w) return s; var n = x.length; while (n > 0 && p.measureText(x.substring(0, n) + "…") > w) n--; return x.substring(0, n).trimEnd() + "…" }
    fun concat(vararg s: CharSequence?): CharSequence = SpannableStringBuilder().apply { for (x in s) if (x != null) append(x) } }
class TextPaint(f: Int = 0) : Paint(f) { constructor(p: Paint) : this() { set(p) }; var bgColor = 0; var linkColor = 0; val density = pb.ponte.sistema.density }

interface Spanned : CharSequence {
    fun <T : Any> getSpans(a: Int, b: Int, c: Class<T>): Array<T>; fun getSpanStart(s: Any): Int; fun getSpanEnd(s: Any): Int; fun getSpanFlags(s: Any): Int
    val spans: List<Tratto>
    companion object { const val SPAN_EXCLUSIVE_EXCLUSIVE = 33; const val SPAN_INCLUSIVE_EXCLUSIVE = 17; const val SPAN_INCLUSIVE_INCLUSIVE = 18; const val SPAN_EXCLUSIVE_INCLUSIVE = 34 }
}
class Tratto(val cosa: Any, var a: Int, var b: Int, val f: Int)
interface Spannable : Spanned { fun setSpan(s: Any, a: Int, b: Int, f: Int); fun removeSpan(s: Any) }
open class SpannableStringBuilder(t: CharSequence = "") : Editable {
    private val sb = StringBuilder(t.toString())
    private val lista = ArrayList<Tratto>()
    init { if (t is Spanned) for (x in t.spans) lista.add(Tratto(x.cosa, x.a, x.b, x.f)) }
    override val spans: List<Tratto> get() = lista
    override val length get() = sb.length
    override fun get(index: Int) = sb[index]
    override fun subSequence(startIndex: Int, endIndex: Int): CharSequence { val r = SpannableStringBuilder(sb.substring(startIndex, endIndex)); for (x in lista) { val a = maxOf(x.a, startIndex); val b = minOf(x.b, endIndex); if (a < b) r.lista.add(Tratto(x.cosa, a - startIndex, b - startIndex, x.f)) }; return r }
    override fun toString() = sb.toString()
    override fun append(s: CharSequence): SpannableStringBuilder { val n = sb.length; sb.append(s.toString()); if (s is Spanned) for (x in s.spans) lista.add(Tratto(x.cosa, x.a + n, x.b + n, x.f)); for (x in lista) if (x.b == n && x.f == Spanned.SPAN_INCLUSIVE_INCLUSIVE) x.b = sb.length; return this }
    fun append(c: Char): SpannableStringBuilder = append(c.toString())
    fun append(s: CharSequence, span: Any, f: Int): SpannableStringBuilder { val n = sb.length; append(s); setSpan(span, n, sb.length, f); return this }
    override fun insert(i: Int, s: CharSequence): SpannableStringBuilder = replace(i, i, s)
    override fun replace(a: Int, b: Int, s: CharSequence): SpannableStringBuilder { val d = s.length - (b - a); sb.deleteRange(a, b); sb.insert(a, s.toString()); val it = lista.iterator(); while (it.hasNext()) { val x = it.next(); if (x.a >= b) x.a += d else if (x.a > a) x.a = a + s.length; if (x.b >= b) x.b += d else if (x.b > a) x.b = a; if (x.a >= x.b) it.remove() }; if (s is Spanned) for (x in s.spans) lista.add(Tratto(x.cosa, x.a + a, x.b + a, x.f)); return this }
    fun delete(a: Int, b: Int) = replace(a, b, "")
    override fun clear() { sb.clear(); lista.clear() }
    override fun setSpan(s: Any, a: Int, b: Int, f: Int) { removeSpan(s); lista.add(Tratto(s, a, b, f)) }
    override fun removeSpan(s: Any) { lista.removeAll { it.cosa === s } }
    @Suppress("UNCHECKED_CAST") override fun <T : Any> getSpans(a: Int, b: Int, c: Class<T>): Array<T> = pb.ponte.arrayDi(c, lista.filter { c.isInstance(it.cosa) && it.a <= b && it.b >= a }.map { it.cosa as T })
    override fun getSpanStart(s: Any) = lista.firstOrNull { it.cosa === s }?.a ?: -1
    override fun getSpanEnd(s: Any) = lista.firstOrNull { it.cosa === s }?.b ?: -1
    override fun getSpanFlags(s: Any) = lista.firstOrNull { it.cosa === s }?.f ?: 0
    override fun equals(other: Any?) = other is CharSequence && other.toString() == toString()
    override fun hashCode() = toString().hashCode()
}
class SpannableString(t: CharSequence) : SpannableStringBuilder(t) { companion object { fun valueOf(c: CharSequence) = SpannableString(c) } }

object Html {
    const val FROM_HTML_MODE_LEGACY = 0; const val FROM_HTML_MODE_COMPACT = 63
    fun fromHtml(s: String, m: Int = 0): Spanned {
        val o = SpannableStringBuilder(); val pila = ArrayList<Triple<String, Int, Any>>(); var i = 0
        fun ent(t: String) = t.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&nbsp;", "\u00A0").replace("&amp;", "&")
        while (i < s.length) {
            if (s[i] != '<') { val e = s.indexOf('<', i).let { if (it < 0) s.length else it }; o.append(ent(s.substring(i, e).replace(Regex("\\s+"), " "))); i = e; continue }
            val e = s.indexOf('>', i); val t = s.substring(i + 1, e); i = e + 1
            val n = t.trimStart('/').substringBefore(' ').trimEnd('/').lowercase()
            if (t.startsWith("/")) { val k = pila.indexOfLast { it.first == n }; if (k >= 0) { val q = pila.removeAt(k); if (q.second < o.length) o.setSpan(q.third, q.second, o.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) } }
            else when (n) { "br" -> o.append("\n"); "a" -> pila.add(Triple(n, o.length, URLSpan(Regex("href=[\"']([^\"']*)").find(t)?.groupValues?.get(1) ?: ""))); "b", "strong" -> pila.add(Triple(n, o.length, StyleSpan(Typeface.BOLD))); "i", "em" -> pila.add(Triple(n, o.length, StyleSpan(Typeface.ITALIC))); "u" -> pila.add(Triple(n, o.length, UnderlineSpan())) }
        }
        return o
    }
}

object TextDirectionHeuristics { val LTR = 0 }
// Righe di testo: a capo, righe massime, puntini, interlinea. Stesse regole di Android.
open class Layout(val text: CharSequence, val paint: TextPaint, val width: Int, val alignment: Alignment, val mult: Float, val add: Float, val pad: Boolean, val maxLines: Int = Int.MAX_VALUE, val ell: TextUtils.TruncateAt? = null, ellW: Int = width, val ottimo: Boolean = false) {
    enum class Alignment { ALIGN_NORMAL, ALIGN_CENTER, ALIGN_OPPOSITE }
    class Pezzo(val s: String, val x: Float, val w: Float, val p: Paint, val a: Int, val bg: Int, val link: Any?, val sotto: Boolean, val cambio: ReplacementSpan? = null)
    class Riga(val a: Int, val b: Int, val pezzi: List<Pezzo>, val w: Float, var top: Int = 0, var base: Int = 0, var bottom: Int = 0, val ellissi: Boolean = false)
    val righe = ArrayList<Riga>()
    val lineCount get() = righe.size
    val height get() = righe.lastOrNull()?.bottom ?: 0
    private val t = text.toString()
    private val sp = (text as? Spanned)?.spans ?: emptyList()
    companion object { const val BREAK_STRATEGY_SIMPLE = 0; const val BREAK_STRATEGY_HIGH_QUALITY = 1; const val BREAK_STRATEGY_BALANCED = 2; const val HYPHENATION_FREQUENCY_NONE = 0
        fun getDesiredWidth(s: CharSequence, p: TextPaint): Float = Layout(s, p, 1 shl 28, Alignment.ALIGN_NORMAL, 1f, 0f, false).righe.maxOfOrNull { it.w } ?: 0f }

    private fun tagli(a: Int, b: Int): List<Int> { if (sp.isEmpty()) return listOf(a, b); val l = sortedInsieme(a, b); for (x in sp) { if (x.a in (a + 1) until b) l.add(x.a); if (x.b in (a + 1) until b) l.add(x.b) }; return l.distinct().sorted() }
    private fun sortedInsieme(a: Int, b: Int) = arrayListOf(a, b)
    private fun penna(a: Int): Triple<Paint, Int, Any?> {
        if (sp.isEmpty()) return Triple(paint, 0, null)
        var p: Paint? = null; var bg = 0; var link: Any? = null
        for (x in sp) if (x.a <= a && x.b > a) { val c = x.cosa
            if (c is CharacterStyle || c is ParagraphStyle) { val q = p ?: Paint(paint).also { p = it }
                when (c) { is ForegroundColorSpan -> q.color = c.foregroundColor; is BackgroundColorSpan -> bg = c.backgroundColor; is StyleSpan -> q.typeface = Typeface.create(q.typeface, (q.typeface?.style ?: 0) or c.style); is RelativeSizeSpan -> q.textSize *= c.sizeChange; is AbsoluteSizeSpan -> q.textSize = if (c.dip) c.size * pb.ponte.sistema.density else c.size.toFloat()
                    is TypefaceSpan -> c.typeface?.let { q.typeface = it } ?: c.family?.let { q.typeface = Typeface.create(it, q.typeface?.style ?: 0) }; is UnderlineSpan -> q.isUnderlineText = true; is ClickableSpan -> { link = c; q.isUnderlineText = true; if (paint.linkColor != 0) q.color = paint.linkColor; val tp = TextPaint(q); tp.linkColor = q.color; c.updateDrawState(tp); q.color = tp.color; q.isUnderlineText = tp.isUnderlineText }
                    is ScaleXSpan -> q.textScaleX = c.s } } }
        return Triple(p ?: paint, bg, link)
    }
    private fun cambio(a: Int): Tratto? = if (sp.isEmpty()) null else sp.firstOrNull { it.cosa is ReplacementSpan && it.a <= a && it.b > a }
    private fun largo(a: Int, b: Int): Float { if (a >= b) return 0f; val g = tagli(a, b); var w = 0f; for (i in 0 until g.size - 1) { val r = cambio(g[i]); w += if (r != null) (if (r.a == g[i]) (r.cosa as ReplacementSpan).getSize(penna(g[i]).first, text, r.a, r.b, null).toFloat() else 0f) else penna(g[i]).first.measureText(t.substring(g[i], g[i + 1])) }; return w }
    private fun spazio(c: Char) = c == ' ' || c == '\t'
    private fun dopo(i: Int): Boolean { // si può andare a capo prima di i?
        if (sp.isNotEmpty() && sp.any { it.cosa is ReplacementSpan && it.a < i && it.b > i }) return false
        val p = t[i - 1]; val c = t[i]
        if (spazio(p) && !spazio(c)) return true
        if (spazio(c)) return false
        if (p == '-' || p == '–' || p == '—') return !c.isDigit() && i >= 2 && !spazio(t[i - 2])
        if (p == '/' && c.isLetter()) return true
        if (p.code >= 0x2E80 && p.code < 0xD800) return true
        if (c.isHighSurrogate() && !(p == '\u200D')) return true
        if (p.isLowSurrogate() && !c.isLowSurrogate() && c != '\u200D' && c != '\uFE0F' && !c.isHighSurrogate()) return c.isLetterOrDigit()
        return false
    }
    private fun riga(a: Int, b0: Int, taglia: Boolean): Riga {
        var b = b0; while (b > a && (t[b - 1] == '\n')) b--
        val l = ArrayList<Pezzo>(); var x = 0f
        var fine = b
        if (taglia) {
            val pw = Paint(penna(maxOf(a, b - 1)).first).measureText("…"); var n = b
            // quanto entra insieme ai puntini
            var lo = a; var hi = b; while (lo < hi) { val m = (lo + hi + 1) / 2; if (largo(a, m) + pw <= width) lo = m else hi = m - 1 }; n = lo
            if (n > a && n < t.length && t[n - 1].isHighSurrogate()) n--
            fine = n
        }
        val g = tagli(a, maxOf(a, fine))
        for (i in 0 until g.size - 1) { if (g[i] == g[i + 1]) continue; val (p, bg, link) = penna(g[i]); val cb = cambio(g[i]); if (cb != null) { if (cb.a == g[i]) { val w = (cb.cosa as ReplacementSpan).getSize(p, text, cb.a, cb.b, null).toFloat(); l.add(Pezzo(t.substring(cb.a, cb.b), x, w, p, g[i], bg, link, false, cb.cosa)); x += w }; continue }; val s = t.substring(g[i], g[i + 1]); val w = p.measureText(s); l.add(Pezzo(s, x, w, p, g[i], bg, link, p.isUnderlineText)); x += w }
        if (taglia) { val (p, _, _) = penna(maxOf(a, fine - 1)); val w = p.measureText("…"); l.add(Pezzo("…", x, w, p, fine, 0, null, false)); x += w }
        // gli spazi in fondo non contano nella larghezza
        var w = x; var k = fine; if (!taglia) while (k > a && spazio(t[k - 1])) k--; if (k < fine && !taglia) w = largo(a, k)
        return Riga(a, b0, l, w, ellissi = taglia)
    }
    init {
        var i = 0
        val fini = ArrayList<IntArray>()
        do {
            val e = t.indexOf('\n', i).let { if (it < 0) t.length else it }
            paragrafo(i, e, fini)
            if (e < t.length) { if (fini.isNotEmpty()) fini.last()[1] = e + 1; i = e + 1; if (i == t.length) fini.add(intArrayOf(i, i)) } else i = t.length + 1
        } while (i <= t.length && i < t.length + 1 && i != t.length)
        val n = minOf(fini.size, maxLines)
        for (k in 0 until n) {
            val (a, b) = fini[k]
            val resto = k == n - 1 && fini.size > n
            val largh = largo(a, b.let { var q = it; while (q > a && (t[q - 1] == '\n' || spazio(t[q - 1]))) q--; q })
            val taglia = ell != null && ell != TextUtils.TruncateAt.MARQUEE && ((resto && ell == TextUtils.TruncateAt.END) || (maxLines == 1 && largh > width))
            if (taglia && resto && maxLines > 1) { // l'ultima riga prende anche il testo che non ci sta
                val fe = t.indexOf('\n', a).let { if (it < 0) t.length else it }
                val piu = riga(a, fe, largo(a, fe) > width || fe < t.length); righe.add(if (piu.ellissi) piu else Riga(a, b, riga(a, fe, true).pezzi, piu.w, ellissi = true))
            } else righe.add(riga(a, b, taglia))
        }
        var y = 0
        for ((k, r) in righe.withIndex()) {
            var asc = 0; var desc = 0; var top = 0; var bot = 0
            val pz = if (r.pezzi.isEmpty()) listOf(paint) else r.pezzi.map { it.p }.distinctBy { it.textSize to it.typeface }
            for (p in pz) { val m = p.fontMetricsInt; asc = minOf(asc, m.ascent); desc = maxOf(desc, m.descent); top = minOf(top, m.top); bot = maxOf(bot, m.bottom) }
            for (q in r.pezzi) if (q.cambio == null && q.s.any { it.code > 0x2000 }) pb.ponte.sistema.grafica.ripiego(q.s, q.p)?.let { m -> asc = minOf(asc, kotlin.math.round(m.ascent).toInt()); desc = maxOf(desc, kotlin.math.round(m.descent).toInt()); top = minOf(top, kotlin.math.floor(m.top).toInt()); bot = maxOf(bot, kotlin.math.ceil(m.bottom).toInt()) }
            for (x in sp) if (x.cosa is LineHeightSpan && x.a < r.b && x.b > r.a) { val f = Paint.FontMetricsInt().apply { ascent = asc; descent = desc; this.top = top; bottom = bot }; (x.cosa as LineHeightSpan).chooseHeight(text, r.a, r.b, 0, 0, f); asc = f.ascent; desc = f.descent; top = f.top; bot = f.bottom }
            val sopra = if (k == 0 && pad) top else asc
            val ultima = k == righe.size - 1
            val sotto = if (ultima && pad) bot else desc
            val extra = if (!ultima && (mult != 1f || add != 0f)) ((sotto - sopra) * (mult - 1) + add).let { if (it >= 0) (it + 0.5f).toInt() else -(-it + 0.5f).toInt() } else 0
            r.top = y; r.base = y - sopra; y += sotto - sopra + extra; r.bottom = y
        }
    }
    private fun paragrafo(a: Int, e: Int, out: ArrayList<IntArray>) {
        if (a == e) { out.add(intArrayOf(a, a)); return }
        if (width >= (1 shl 26) || largo(a, e) <= width) { out.add(intArrayOf(a, e)); return }
        // punti dove si può andare a capo
        val pos = ArrayList<Int>(); pos.add(a); for (i in a + 1 until e) if (dopo(i)) pos.add(i); pos.add(e)
        fun netto(x: Int, y: Int): Float { var q = y; while (q > x && spazio(t[q - 1])) q--; return largo(x, q) }
        // parole più larghe della riga: si spezzano dove capita
        val tutti = ArrayList<Int>(); for (k in 0 until pos.size - 1) { tutti.add(pos[k]); if (netto(pos[k], pos[k + 1]) > width) { var s = pos[k]; while (true) { var n = s + 1; while (n < pos[k + 1] && largo(s, n + 1) <= width) n++; if (n < e && t[n].isLowSurrogate()) n++; if (n >= pos[k + 1]) break; tutti.add(n); s = n } } }; tutti.add(e)
        if (ottimo && tutti.size < 400) {
            // come Android («alta qualità»): si sceglie la divisione che lascia le righe più piene in modo uniforme
            val n = tutti.size; val costo = DoubleArray(n) { Double.MAX_VALUE }; val da = IntArray(n); costo[0] = 0.0
            val pena = paint.textSize.toDouble() * width
            for (j in 1 until n) for (i in j - 1 downTo 0) {
                val w = netto(tutti[i], tutti[j]); if (w > width && i < j - 1) break
                if (costo[i] == Double.MAX_VALUE) continue
                val d = (width - w).toDouble(); val c = costo[i] + (if (j == n - 1) 0.0 else d * d) + pena
                if (c < costo[j]) { costo[j] = c; da[j] = i }
            }
            val r = ArrayList<IntArray>(); var j = n - 1; while (j > 0) { r.add(intArrayOf(tutti[da[j]], tutti[j])); j = da[j] }
            r.reverse(); out.addAll(r); return
        }
        var s = 0; while (s < tutti.size - 1) { var f = s + 1; while (f < tutti.size - 1 && netto(tutti[s], tutti[f + 1]) <= width) f++; out.add(intArrayOf(tutti[s], tutti[f])); s = f }
    }
    fun getLineWidth(i: Int) = righe[i].w
    fun getLineMax(i: Int) = righe[i].w
    fun getLineTop(i: Int) = if (i >= righe.size) height else righe[i].top
    fun getLineBottom(i: Int) = righe[i].bottom
    fun getLineBaseline(i: Int) = righe[i].base
    fun getLineStart(i: Int) = if (i >= righe.size) t.length else righe[i].a
    fun getLineEnd(i: Int) = righe[i].b
    fun getLineAscent(i: Int) = righe[i].top - righe[i].base
    fun getLineDescent(i: Int) = righe[i].bottom - righe[i].base
    fun getEllipsisCount(i: Int) = if (righe[i].ellissi) 1 else 0
    fun getLineForVertical(y: Int) = righe.indexOfFirst { y < it.bottom }.let { if (it < 0) righe.size - 1 else it }
    fun getLineLeft(i: Int) = inizio(righe[i])
    fun getPrimaryHorizontal(i: Int): Float { val r = righe.lastOrNull { i >= it.a } ?: return 0f; return inizio(r) + largo(r.a, minOf(i, r.b)) }
    fun getLineForOffset(i: Int) = righe.indexOfLast { i >= it.a }.coerceAtLeast(0)
    fun getLineRight(i: Int) = inizio(righe[i]) + righe[i].w
    private fun inizio(r: Riga) = when (alignment) { Alignment.ALIGN_NORMAL -> 0f; Alignment.ALIGN_CENTER -> kotlin.math.floor((width - r.w) / 2); else -> width - r.w }
    fun linkIn(x: Float, y: Float): Any? { val r = righe.firstOrNull { y >= it.top && y < it.bottom } ?: return null; val q = x - inizio(r); return r.pezzi.firstOrNull { q >= it.x && q < it.x + it.w }?.link }
    private val riempi = Paint()
    fun draw(c: Canvas) {
        for (r in righe) { val x0 = inizio(r)
            for (p in r.pezzi) { if (p.bg != 0) { riempi.color = p.bg; c.drawRect(x0 + p.x, r.top.toFloat(), x0 + p.x + p.w, r.bottom.toFloat(), riempi) }
                if (p.cambio != null) { p.cambio.draw(c, text, p.a, p.a + p.s.length, x0 + p.x, r.top, r.base, r.bottom, p.p); continue }
                val al = p.p.textAlign; p.p.textAlign = Paint.Align.LEFT; c.drawText(p.s, x0 + p.x, r.base.toFloat(), p.p); p.p.textAlign = al
                if (p.sotto) { riempi.color = p.p.color; val s = p.p.textSize / 18f; c.drawRect(x0 + p.x, r.base + p.p.textSize / 9f, x0 + p.x + p.w, r.base + p.p.textSize / 9f + maxOf(1f, s), riempi) } } }
    }
}
class StaticLayout(t: CharSequence, p: TextPaint, w: Int, al: Alignment, mult: Float, add: Float, pad: Boolean, max: Int = Int.MAX_VALUE, e: TextUtils.TruncateAt? = null, o: Boolean = false) : Layout(t, p, w, al, mult, add, pad, max, e, w, o) {
    class Builder private constructor(val t: CharSequence, val p: TextPaint, val w: Int) {
        private var al = Alignment.ALIGN_NORMAL; private var m = 1f; private var a = 0f; private var pad = true; private var max = Int.MAX_VALUE; private var e: TextUtils.TruncateAt? = null; private var o = false
        fun setAlignment(x: Alignment): Builder { al = x; return this }; fun setLineSpacing(add: Float, mult: Float): Builder { a = add; m = mult; return this }; fun setIncludePad(b: Boolean): Builder { pad = b; return this }; fun setMaxLines(i: Int): Builder { max = i; return this }
        fun setEllipsize(x: TextUtils.TruncateAt?): Builder { e = x; return this }; fun setBreakStrategy(i: Int): Builder { o = i != 0; return this }; fun setEllipsizedWidth(i: Int): Builder = this; fun setHyphenationFrequency(i: Int): Builder = this
        fun build() = StaticLayout(t, p, w, al, m, a, pad, max, e, o)
        companion object { fun obtain(t: CharSequence, a: Int, b: Int, p: TextPaint, w: Int) = Builder(if (a == 0 && b == t.length) t else t.subSequence(a, b), p, w) }
    }
}
