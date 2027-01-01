// Prova delle schermate sul computer: fa girare il codice dell'app e salva le immagini (nessun iPhone, nessuna rete vera)
package pb.anteprima

import android.graphics.*
import android.view.MotionEvent
import android.view.Window
import pb.ponte.*
import java.io.*
import java.util.PriorityQueue
import java.util.concurrent.CountDownLatch

class Skia(script: String, font: String) : Grafica {
    private val p = ProcessBuilder("python3", "-I", script, font).redirectError(ProcessBuilder.Redirect.INHERIT).start()
    val o = DataOutputStream(BufferedOutputStream(p.outputStream, 1 shl 16)); val i = DataInputStream(BufferedInputStream(p.inputStream))
    private var n = 0; private var nf = 0
    fun txt(s: String) { val b = s.toByteArray(); o.writeInt(b.size); o.write(b) }
    override fun typeface(name: String, bytes: ByteArray?): Any = synchronized(this) { val k = ++nf; o.write(1); o.writeInt(k); txt(name); o.writeInt(bytes?.size ?: 0); bytes?.let { o.write(it) }; k }
    private val met = HashMap<Pair<Any, Float>, Metrica>()
    override fun metrica(t: Any, size: Float, bold: Boolean) = synchronized(this) { met.getOrPut(t to size) { o.write(3); o.writeInt(t as Int); o.writeFloat(size); o.flush(); Metrica(i.readFloat(), i.readFloat(), i.readFloat(), i.readFloat()) } }
    private val lar = HashMap<String, Float>()
    override fun larghezza(s: String, p: Paint): Float = synchronized(this) { lar.getOrPut("${p.faccia.dati}/${p.textSize}/${p.letterSpacing}/$s") { o.write(2); o.writeInt(p.faccia.dati as Int); o.writeFloat(p.textSize); o.writeFloat(p.letterSpacing); txt(s); o.flush(); i.readFloat() } * p.textScaleX }
    private val rip = HashMap<String, Metrica?>()
    override fun ripiego(s: String, p: Paint): Metrica? = synchronized(this) { rip.getOrPut("${p.faccia.dati}/${p.textSize}/$s") { o.write(10); o.writeInt(p.faccia.dati as Int); o.writeFloat(p.textSize); txt(s); o.flush(); val m = Metrica(i.readFloat(), i.readFloat(), i.readFloat(), i.readFloat()); if (m.bottom == 0f) null else m } }
    override fun bitmap(w: Int, h: Int): Any = synchronized(this) { val k = ++n; o.write(4); o.writeInt(k); o.writeInt(w); o.writeInt(h); k }
    override fun telaPer(b: Bitmap): Tela = TelaS(this, b.dati as Int)
    override fun decode(bytes: ByteArray): Bitmap? = synchronized(this) { val k = ++n; o.write(5); o.writeInt(k); o.writeInt(bytes.size); o.write(bytes); o.flush(); val w = i.readInt(); val h = i.readInt(); if (w == 0) null else Bitmap(w, h, k) }
    override fun encode(b: Bitmap, png: Boolean, quality: Int): ByteArray { val f = File.createTempFile("pb", ".png"); salva(b.dati as Int, f.path); return f.readBytes().also { f.delete() } }
    fun salva(k: Int, f: String) = synchronized(this) { o.write(6); o.writeInt(k); txt(f); o.flush(); i.readByte() }
    override fun pixels(b: Bitmap): IntArray = synchronized(this) { o.write(7); o.writeInt(b.dati as Int); o.flush(); val a = ByteArray(b.width * b.height * 4); i.readFully(a); IntArray(b.width * b.height) { (a[it * 4].toInt() and 255) or ((a[it * 4 + 1].toInt() and 255) shl 8) or ((a[it * 4 + 2].toInt() and 255) shl 16) or (a[it * 4 + 3].toInt() shl 24) } }
    override fun setPixels(b: Bitmap, px: IntArray) { synchronized(this) { o.write(8); o.writeInt(b.dati as Int); o.writeInt(b.width); o.writeInt(b.height); for (c in px) { o.write(c); o.write(c ushr 8); o.write(c ushr 16); o.write(c ushr 24) } } }
}
class TelaS(val s: Skia, val k: Int) : Tela {
    private val o get() = s.o
    private inline fun op(c: Int, f: () -> Unit) = synchronized(s) { o.write(c); o.writeInt(k); f() }
    private fun fl(vararg f: Float) { for (x in f) o.writeFloat(x) }
    private var liv = 1
    override fun save(): Int { op(20) {}; return liv++ }
    override fun saveLayer(l: Float, t: Float, r: Float, b: Float, alpha: Float): Int { op(21) { fl(l, t, r, b, alpha) }; return liv++ }
    override fun restore() { op(22) {}; liv-- }
    override fun restoreTo(n: Int) { while (liv > n) restore() }
    override fun translate(x: Float, y: Float) { op(24) { fl(x, y) } }
    override fun scale(x: Float, y: Float) { op(25) { fl(x, y) } }
    override fun rotate(deg: Float) { op(26) { fl(deg) } }
    override fun concat(m: FloatArray) { op(29) { fl(*m) } }
    override fun clipRect(l: Float, t: Float, r: Float, b: Float) { op(27) { fl(l, t, r, b) } }
    private fun path(p: Path) { o.writeInt(if (p.fillType == Path.FillType.EVEN_ODD) 1 else 0); o.writeInt(p.ops.size); for (x in p.ops) o.write(x); o.writeInt(p.n); for (x in 0 until p.n) o.writeFloat(p.pts[x]) }
    override fun clipPath(p: Path) { op(28) { path(p) } }
    private fun paint(p: Paint) {
        val sh = p.shader; val cf = p.colorFilter as? PorterDuffColorFilter; val d = p.pathEffect as? DashPathEffect; val x = p.xfermode as? PorterDuffXfermode
        o.writeInt(p.style.ordinal or (if (sh != null) 4 else 0) or (if (x != null) 8 else 0) or (if (cf != null) 16 else 0) or (if (d != null) 32 else 0) or (if (sh?.local != null) 64 else 0) or (if (p.ombraR > 0) 128 else 0))
        o.writeInt(p.color); o.writeFloat(p.strokeWidth); o.writeInt(p.strokeCap.ordinal); o.writeInt(p.strokeJoin.ordinal)
        if (sh != null) { o.writeInt(when (sh) { is LinearGradient -> 1; is RadialGradient -> 2; else -> 3 }); sh.local?.let { fl(*it.m) }
            fun c(a: IntArray, q: FloatArray?, t: Shader.TileMode) { o.writeInt(a.size); for (v in a) o.writeInt(v); o.writeInt(if (q != null) 1 else 0); q?.let { fl(*it) }; o.writeInt(t.ordinal) }
            when (sh) { is LinearGradient -> { fl(sh.x0, sh.y0, sh.x1, sh.y1); c(sh.colors, sh.positions, sh.tile) }; is RadialGradient -> { fl(sh.cx, sh.cy, sh.r); c(sh.colors, sh.positions, sh.tile) }; is BitmapShader -> { o.writeInt(sh.bitmap.dati as Int); o.writeInt(sh.tx.ordinal); o.writeInt(sh.ty.ordinal) } } }
        if (x != null) o.writeInt(x.mode.ordinal); if (cf != null) { o.writeInt(cf.color); o.writeInt(cf.mode.ordinal) }; if (d != null) { o.writeInt(d.intervals.size); fl(*d.intervals); fl(d.phase) }; if (p.ombraR > 0) { fl(p.ombraR, p.ombraX, p.ombraY); o.writeInt(p.ombraC) }
    }
    override fun rect(l: Float, t: Float, r: Float, b: Float, p: Paint) { op(30) { fl(l, t, r, b); paint(p) } }
    override fun roundRect(l: Float, t: Float, r: Float, b: Float, radii: FloatArray, p: Paint) { op(31) { fl(l, t, r, b); fl(*radii); paint(p) } }
    override fun oval(l: Float, t: Float, r: Float, b: Float, p: Paint) { op(32) { fl(l, t, r, b); paint(p) } }
    override fun arc(l: Float, t: Float, r: Float, b: Float, start: Float, sweep: Float, center: Boolean, p: Paint) { op(33) { fl(l, t, r, b, start, sweep); o.writeInt(if (center) 1 else 0); paint(p) } }
    override fun line(x0: Float, y0: Float, x1: Float, y1: Float, p: Paint) { op(34) { fl(x0, y0, x1, y1); paint(p) } }
    override fun path(path: Path, p: Paint) { op(35) { path(path); paint(p) } }
    override fun text(s: String, x: Float, y: Float, p: Paint) { op(36) { o.writeInt(p.faccia.dati as Int); fl(p.textSize, p.letterSpacing); o.writeInt(if (p.finto) 1 else 0); fl(x, y); this.s.txt(s); paint(p) } }
    override fun bitmap(b: Bitmap, sl: Float, st: Float, sr: Float, sb: Float, l: Float, t: Float, r: Float, bb: Float, p: Paint?) { if (b.dati == null) return; op(37) { o.writeInt(b.dati as Int); o.writeInt(if (p != null) 1 else 0); fl(sl, st, sr, sb, l, t, r, bb); p?.let { paint(it) } } }
    override fun clear() { op(38) {} }
}

class Prova(val ris: File, script: String, font: String, override val larghezza: Int, override val altezza: Int, override val density: Float, override val bordi: IntArray, val dati: File) : Sistema {
    override val grafica = Skia(script, font)
    override val lingua = "it"
    override val rete = object : Rete {
        override fun chiedi(metodo: String, url: String, testa: Map<String, String>, corpo: ByteArray?, attesaMs: Int): Risposta { registro("I", "rete", "$metodo $url"); return Risposta(0, ByteArray(0), "niente rete nella prova") }
        override fun presa(url: String, testa: Map<String, String>, a: PresaAscolta): Presa { principale(50) { a.errore("niente rete", 0) }; return object : Presa { override fun testo(s: String) = false; override fun dati(b: ByteArray) = false; override fun chiudi(codice: Int, motivo: String?) {}; override fun taglia() {} } }
    }
    override fun risorsa(nome: String): ByteArray? = File(ris, nome).takeIf { it.isFile }?.readBytes()
    override fun elenco(cartella: String) = File(ris, cartella).list()?.sorted() ?: emptyList()
    private class C(val t: Long, val n: Long, val f: () -> Unit)
    private val coda = PriorityQueue<C> { a, b -> if (a.t != b.t) a.t.compareTo(b.t) else a.n.compareTo(b.n) }
    private var num = 0L; private val filo = Thread.currentThread()
    override fun principale(dopoMs: Long, f: () -> Unit): Any = synchronized(coda) { C(adesso() + dopoMs, num++, f).also { coda.add(it); (coda as Object).notifyAll() } }
    override fun annulla(x: Any) { synchronized(coda) { coda.remove(x) } }
    override fun sulPrincipale() = Thread.currentThread() === filo
    override fun adesso() = System.nanoTime() / 1_000_000
    fun aspetta(ms: Long) { val fine = adesso() + ms; while (true) { val c = synchronized(coda) { val p = coda.peek(); val ora = adesso(); if (ora >= fine && (p == null || p.t > ora)) return; if (p != null && p.t <= ora) coda.poll() else { (coda as Object).wait(maxOf(1, minOf(fine, p?.t ?: fine) - ora)); null } } ?: continue
        try { c.f() } catch (e: Throwable) { System.err.println("ERRORE: $e"); e.printStackTrace() } } }
    override fun apri(radice: Window): Finestra = object : Finestra { private var att = false
        override fun ridisegna() {}
        override fun chiudi() {}
        override fun fotogramma(f: () -> Unit) { principale(16, f) }
        override fun nativa(tipo: String, v: android.view.View): Nativa = object : Nativa { override fun posizione(l: Int, t: Int, w: Int, h: Int, alpha: Float, visibile: Boolean) {}; override fun comando(nome: String, a: Any?, b: Any?): Any? = null; override fun via() {} } }
    override fun leggi(archivio: String) = File(dati, "$archivio.json").takeIf { it.isFile }?.readText()
    override fun scrivi(archivio: String, testo: String) { dati.mkdirs(); File(dati, "$archivio.json").writeText(testo) }
    override fun registro(livello: String, tag: String, testo: String) { System.err.println("$livello/$tag: $testo") }
    override fun apriLink(url: String): Boolean { registro("I", "link", url); return true }
    override fun copia(testo: String) {}; override fun appunti() = ""; override fun vibra(forte: Boolean) {}; override fun tastieraVia() {}
    override fun cartella(nome: String) = File(dati, nome).apply { mkdirs() }.path
    override fun chiedi(permessi: List<String>, fatto: (Map<String, Boolean>) -> Unit) { principale(0) { fatto(permessi.associateWith { true }) } }
    override fun concesso(permesso: String) = true
    override fun scegliImmagine(video: Boolean, fatto: (ByteArray?, String) -> Unit) { fatto(null, "") }
    override fun gira(orientamento: Int) { registro("I", "gira", "$orientamento") }
    override fun schermoAcceso(si: Boolean) {}; override fun barreNascoste(si: Boolean) {}
    override fun altro(nome: String, a: Any?): Any? = when (nome) { "nome" -> "Pixel"; "batteria" -> 100; else -> null }

    fun foto(f: String) {
        for (w in Window.aperte.toList()) w.posa()
        val b = Bitmap.createBitmap(larghezza, altezza, Bitmap.Config.ARGB_8888); val c = Canvas(b); c.drawColor(Color.BLACK)
        for (w in Window.aperte.toList()) w.disegna(c)
        grafica.salva(b.dati as Int, f); println("foto $f")
    }
    fun tocco(x: Int, y: Int, giu: Long = 60) {
        fun e(a: Int) { val w = Window.aperte.lastOrNull { !it.avviso } ?: return; val m = MotionEvent(a, floatArrayOf(x.toFloat()), floatArrayOf(y.toFloat()), intArrayOf(0), x.toFloat(), y.toFloat(), adesso()); if (w.principale) android.app.Activity.davanti!!.dispatchTouchEvent(m) else w.tocco(m) }
        e(0); aspetta(giu); e(1); aspetta(30)
    }
    fun scorri(x: Int, y0: Int, y1: Int, ms: Int = 400) { val n = ms / 16; fun e(a: Int, y: Int) { val w = Window.aperte.last { !it.avviso }; val m = MotionEvent(a, floatArrayOf(x.toFloat()), floatArrayOf(y.toFloat()), intArrayOf(0), x.toFloat(), y.toFloat(), adesso()); if (w.principale) android.app.Activity.davanti!!.dispatchTouchEvent(m) else w.tocco(m) }
        e(0, y0); for (k in 1..n) { aspetta(16); e(2, y0 + (y1 - y0) * k / n) }; e(1, y1); aspetta(1500) }
}
