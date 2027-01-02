// App dietro: la fotocamera resta accesa solo se iOS mostra la finestrella (come nelle videochiamate), e la scheda grafica non si può usare.
// «Finestrella» è quel riquadro con la tua faccia; «Sfondo» compone la scena senza scheda grafica, così la live con la sola fotocamera continua.
@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
package pb.ios

import kotlinx.cinterop.*
import org.jetbrains.skia.*
import platform.CoreMedia.CMSampleBufferRef
import platform.CoreVideo.*
import platform.posix.dlsym
import pb.ponte.*

object Finestrella {
    private inline fun <reified T : CPointed> f(n: String): CPointer<T>? = AvvisoIos.libro?.let { dlsym(it, n) }?.reinterpret()
    private val accendi by lazy { f<CFunction<(COpaquePointer?) -> Int>>("pb_finestrella") }
    private val dai by lazy { f<CFunction<(COpaquePointer?) -> Unit>>("pb_finestrella_dai") }
    private val giraF by lazy { f<CFunction<(Int) -> Unit>>("pb_finestrella_gira") }
    private val chiudi by lazy { f<CFunction<() -> Unit>>("pb_finestrella_chiudi") }
    private var foto = false; private var lavoro = false; private var c = false; private var n = 0
    @kotlin.concurrent.Volatile private var accesa = false

    // serve una fotocamera che iOS lascia accesa dietro alle altre app, e una live o un invio in corso
    fun fotocamera(si: Boolean) { sistema.principale(0) { foto = si; aggiorna() } }
    fun lavoro(si: Boolean) { sistema.principale(0) { lavoro = si; aggiorna() } }
    private fun aggiorna() { val si = foto && lavoro; if (si == c) return; c = si; val g = accendi
        val r = if (g == null) -1 else if (si) { val v = Ios.radice.view; val p = kotlinx.cinterop.interpretCPointer<COpaque>(v.objcPtr()); g(p) } else g(null)
        accesa = si && r == 1; if (si) sistema.registro("I", "finestrella", if (r == 1) "pronta" else "questo iPhone non la permette") }
    fun immagine(b: CMSampleBufferRef?) { if (!accesa || b == null) return; if (!MotoreIos.dietro && n++ % 6 != 0) return; val g = dai; if (g != null) g(b) } // con l'app davanti basta ogni tanto, per averne una pronta
    fun gira(verso: Int) { val g = giraF; if (g != null) g(verso) } // gioco in orizzontale: la faccia va girata con lo schermo
    fun davanti() { if (c) { val g = chiudi; if (g != null) g() } }
}

// La scena composta dal processore: fotocamera e scritte una sopra l'altra, dritte nell'immagine che poi si codifica
internal object Sfondo {
    private class Tenuta(val ver: Int, val i: Image)
    private val tenute = HashMap<Int, Tenuta>(); private val l = Monitor()
    fun componi(b: CVPixelBufferRef, w: Int, h: Int, r: List<SchermoIos.Riquadro>): Unit = l.con {
        CVPixelBufferLockBaseAddress(b, 0u); val info = ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.PREMUL)
        val s = Surface.makeRasterDirect(info, CVPixelBufferGetBaseAddress(b)!!.rawValue, CVPixelBufferGetBytesPerRow(b).toInt())
        try { val c = s.canvas; c.clear(0xFF000000.toInt()); val viste = HashSet<Int>()
            for (q in r) { val t = q.t ?: continue; if (q.w < 1 || q.h < 1 || q.alfa <= 0f) continue; val foto = t.pb != null
                val i = if (foto) daFoto(t.pb!!) else { viste.add(t.numero); val v = tenute[t.numero]; if (v != null && v.ver == t.ver) v.i else { v?.i?.close(); daTex(t).also { tenute[t.numero] = Tenuta(t.ver, it) } } }
                try { disegna(c, i, q, h) } finally { if (foto) i.close() } }
            for (k in tenute.keys.filter { it !in viste }) tenute.remove(k)?.i?.close()
        } finally { s.close(); CVPixelBufferUnlockBaseAddress(b, 0u) } }
    fun vuota(): Unit = l.con { for (t in tenute.values) t.i.close(); tenute.clear() }
    // gli angoli sono dati come alla scheda grafica (y dal basso): si trova il passaggio dall'immagine al posto sullo schermo
    private fun disegna(c: Canvas, i: Image, q: SchermoIos.Riquadro, h: Int) { val x = q.x.toFloat(); val su = (h - q.y - q.h).toFloat(); val uv = q.uv; val iw = i.width; val ih = i.height
        val a = (uv[6] - uv[4]) * iw / q.w; val d = (uv[7] - uv[5]) * ih / q.w; val b = (uv[0] - uv[4]) * iw / q.h; val e = (uv[1] - uv[5]) * ih / q.h; val u0 = uv[4] * iw; val v0 = uv[5] * ih; val det = a * e - b * d; if (det == 0f) return
        // posto -> immagine: u = a·dx + b·dy + u0, v = d·dx + e·dy + v0; qui serve il contrario
        val ia = e / det; val ib = -b / det; val id = -d / det; val ie = a / det
        c.save(); c.clipRect(Rect.makeXYWH(x, su, q.w.toFloat(), q.h.toFloat()), ClipMode.INTERSECT, false); c.concat(Matrix33(ia, ib, x - ia * u0 - ib * v0, id, ie, su - id * u0 - ie * v0, 0f, 0f, 1f))
        val p = Paint().apply { alpha = (q.alfa * 255 + 0.5f).toInt().coerceIn(0, 255); isAntiAlias = false }; c.drawImageRect(i, Rect.makeWH(iw.toFloat(), ih.toFloat()), Rect.makeWH(iw.toFloat(), ih.toFloat()), SamplingMode.LINEAR, p, true); p.close(); c.restore() }
    private fun daFoto(b: CVPixelBufferRef): Image { CVPixelBufferLockBaseAddress(b, kCVPixelBufferLock_ReadOnly); try { val p = Pixmap.make(ImageInfo(CVPixelBufferGetWidth(b).toInt(), CVPixelBufferGetHeight(b).toInt(), ColorType.BGRA_8888, ColorAlphaType.OPAQUE), CVPixelBufferGetBaseAddress(b)!!.rawValue, CVPixelBufferGetBytesPerRow(b).toInt()); try { return Image.makeFromPixmap(p) } finally { p.close() } } finally { CVPixelBufferUnlockBaseAddress(b, kCVPixelBufferLock_ReadOnly) } }
    private fun daTex(t: Tex): Image { val w = t.t.width.toInt(); val h = t.t.height.toInt(); val d = ByteArray(w * h * 4); d.usePinned { t.t.getBytes(it.addressOf(0), (w * 4).convert(), platform.Metal.MTLRegionMake2D(0u, 0u, w.convert(), h.convert()), 0u) }; return Image.makeRaster(ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.PREMUL), d, w * 4) }
}
