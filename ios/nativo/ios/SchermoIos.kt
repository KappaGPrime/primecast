// Schermo, giochi e suoni delle altre app. Li prende la parte «PbSchermo» (accesa da iOS con «Avvia trasmissione») e qui si ricevono.
// Con l'app dietro iOS non lascia usare la scheda grafica all'app: in quel caso è PbSchermo a comporre la scena e a codificarla,
// l'app le manda solo le scritte quando cambiano e continua a tenere rete, chat e microfono.
@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
package pb.ios

import android.graphics.SurfaceTexture
import java.io.DataInputStream
import kotlinx.cinterop.*
import platform.Foundation.*
import platform.ReplayKit.*
import platform.UIKit.*
import platform.CoreGraphics.*
import pb.ponte.*

const val GRUPPO = "group.com.kappagprime.primebroadcaster"

object SchermoIos : Schermo {
    private val l = Monitor(); private var porta: java.net.ServerSocket? = null; private var presa: java.net.Socket? = null; private var chiave = ""
    private var esito: ((Boolean) -> Unit)? = null; private var misura: ((Int, Int) -> Unit)? = null; private var fine: (() -> Unit)? = null
    @kotlin.concurrent.Volatile override var acceso = false; private set
    var larga = 0; private set; var alta = 0; private set

    // ---- avvio: la finestra di iOS con «Avvia trasmissione»
    override fun chiedi(esito: (Boolean) -> Unit) {
        if (acceso) { esito(true); return }
        try { apri() } catch (e: Exception) { sistema.registro("E", "schermo", "porta: $e"); esito(false); return }
        this.esito?.invoke(false); this.esito = esito; annulla = null; toccati = 0
        if (Prove.attive) return // nelle prove la parte separata la accende lo script
        val p = RPSystemBroadcastPickerView(CGRectMake(0.0, 0.0, 44.0, 44.0)); p.preferredExtension = "com.kappagprime.primebroadcaster.schermo"; p.showsMicrophoneButton = false
        Ios.radice.view.insertSubview(p, 0); val b = p.subviews.firstOrNull { it is UIButton } as? UIButton
        if (b == null) { sistema.registro("E", "schermo", "manca il tasto di iOS"); rispondi(false); return }
        b.sendActionsForControlEvents(UIControlEventTouchUpInside); sistema.principale(1500) { p.removeFromSuperview() }
    }
    // Se si chiude la finestra di iOS senza partire non arriva nessun avviso: lo si capisce quando si torna a toccare l'app
    private var annulla: Any? = null; private var toccati = 0
    fun toccato() { if (esito == null || acceso || annulla != null || Prove.attive) return; if (UIApplication.sharedApplication.keyWindow?.rootViewController?.presentedViewController != null) return; annulla = sistema.principale(5000) { annulla = null; if (!acceso) rispondi(false) } }
    private fun rispondi(si: Boolean) { val e = esito; esito = null; annulla?.let { sistema.annulla(it) }; annulla = null; if (!si && !acceso) chiudiPorta(); e?.invoke(si) }

    private fun apri() { l.con { if (porta != null) return
        val s = java.net.ServerSocket(); s.bind(java.net.InetSocketAddress(java.net.InetAddress.getByName("127.0.0.1"), 0), 2); val k = ByteArray(24); java.security.SecureRandom().nextBytes(k); chiave = k.joinToString("") { "%02x".format(it) }; porta = s
        val t = "${s.localPort}:$chiave"; val u = NSFileManager.defaultManager.containerURLForSecurityApplicationGroupIdentifier(GRUPPO)?.path
        if (u != null) java.io.File("$u/schermo.txt").writeText(t) else sistema.registro("W", "schermo", "cartella in comune non disponibile"); if (Prove.attive) { Prove.scrivi("schermo.txt", t); sistema.registro("I", "schermo", "cartella in comune: ${u != null}") }
        Thread({ while (true) { val c = try { s.accept() } catch (_: Exception) { break }; try { accogli(c) } catch (e: Exception) { sistema.registro("W", "schermo", "collegamento: $e"); try { c.close() } catch (_: Exception) {} } } }, "schermo-porta").start() } }
    private fun chiudiPorta() { l.con { try { porta?.close() } catch (_: Exception) {}; porta = null; val u = NSFileManager.defaultManager.containerURLForSecurityApplicationGroupIdentifier(GRUPPO)?.path; if (u != null) java.io.File("$u/schermo.txt").delete(); Unit } }
    private fun impronta(chi: String, caso: ByteArray) = java.security.MessageDigest.getInstance("SHA-256").digest(chiave.encodeToByteArray() + chi.encodeToByteArray() + caso)
    private fun accogli(c: java.net.Socket) {
        c.tcpNoDelay = true; c.soTimeout = 4000; c.receiveBufferSize = 1 shl 20; val i = DataInputStream(java.io.BufferedInputStream(c.getInputStream(), 1 shl 17)); val loro = ByteArray(16); i.readFully(loro); val mio = ByteArray(16); java.security.SecureRandom().nextBytes(mio)
        c.getOutputStream().write(impronta("app", loro) + mio); val r = ByteArray(32); i.readFully(r); if (!r.contentEquals(impronta("est", mio)) || acceso) { c.close(); return }
        c.soTimeout = 0; l.con { presa = c; coda.clear(); inCoda = 0; mandate.clear(); ultimaLista = null; su = null; remoto = null }; acceso = true; suoni.svuota(); filo(c)
        sistema.registro("I", "schermo", "collegato"); sistema.principale(0) { if (esito != null) rispondi(true) else sistema.principale(8000) { if (acceso && misura == null) ferma() } } // accesa da sola: senza nessuno che la usa si spegne
        Thread({ try { leggi(i) } catch (_: Exception) {}; finita(c) }, "schermo").start()
    }
    private fun finita(c: java.net.Socket) { l.con { if (presa !== c) return; presa = null; l.sveglia() }; acceso = false; Finestrella.gira(1); try { c.close() } catch (_: Exception) {}; remoto = null; su = null; val f = fine; misura = null; fine = null; chiudiPorta(); sistema.registro("I", "schermo", "finita"); f?.invoke() }
    override fun segui(misura: (Int, Int) -> Unit, fine: () -> Unit) { this.misura = misura; this.fine = fine; if (larga > 0 && acceso) misura(larga, alta) }
    override fun ferma() { if (!acceso) return; val c = presa ?: return; manda(9, ByteArray(0)); Thread({ Thread.sleep(700); if (presa === c) try { c.close() } catch (_: Exception) {} }, "schermo-fine").start() }

    // ---- verso PbSchermo
    private val coda = ArrayDeque<ByteArray>(); private var inCoda = 0
    private fun n(vararg v: Int): ByteArray { val b = ByteArray(v.size * 4); for ((i, x) in v.withIndex()) for (k in 0 until 4) b[i * 4 + k] = (x shr (8 * k)).toByte(); return b }
    private fun manda(tipo: Int, b: ByteArray, c: ByteArray? = null) { l.con { if (presa == null) return; val h = n(1 + b.size + (c?.size ?: 0)) + tipo.toByte() + b; coda.addLast(h); inCoda += h.size; if (c != null) { coda.addLast(c); inCoda += c.size }; l.sveglia() } }
    private fun filo(c: java.net.Socket) { Thread({ try { val o = c.getOutputStream(); while (true) { val b = l.con { while (coda.isEmpty() && presa === c) l.attendi(500); if (presa !== c) null else coda.removeFirst().also { inCoda -= it.size } } ?: break; o.write(b) } } catch (_: Exception) { try { c.close() } catch (_: Exception) {} } }, "schermo-invio").start() }

    // ---- da PbSchermo
    private fun leggi(i: DataInputStream) { fun q(b: ByteArray, o: Int) = (b[o].toInt() and 255) or ((b[o + 1].toInt() and 255) shl 8) or ((b[o + 2].toInt() and 255) shl 16) or (b[o + 3].toInt() shl 24)
        val h = ByteArray(5); while (true) { i.readFully(h); val n = q(h, 0) - 1; if (n < 0 || n > 64_000_000) break; val b = ByteArray(n); i.readFully(b)
            when (h[4].toInt()) {
                1 -> { larga = q(b, 0); alta = q(b, 4); misura?.invoke(larga, alta); Finestrella.gira(q(b, 8)) }
                2 -> remoto?.takeIf { it.numero == q(b, 0) }?.daFuori(b.copyOfRange(4, n))
                3 -> remoto?.takeIf { it.numero == q(b, 0) }?.daFuori(b.copyOfRange(13, n), (q(b, 4).toLong() and 0xffffffffL) or (q(b, 8).toLong() shl 32), b[12].toInt() != 0)
                4 -> suoni.arriva(b)
                5 -> { val st = su; if (st != null && !MotoreIos.dietro) autoreleasepool { val t = b.usePinned { MotoreIos.daByte(q(b, 0), q(b, 4), it.addressOf(8), q(b, 0) * 4) }; t.schermo = true; st.metti(t) } }
                6 -> sistema.registro("W", "schermo", b.decodeToString())
            } } }

    // ---- dove va lo schermo
    @kotlin.concurrent.Volatile private var su: SurfaceTexture? = null
    @kotlin.concurrent.Volatile internal var remoto: MotoreIos.Video? = null
    override fun mostraSu(dati: Any?, w: Int, h: Int) { when (dati) {
        is MotoreIos.Video -> { su = null; manda(8, n(0, 0)); dati.soloSchermo = true; prendi(dati); lista(listOf(Riquadro(null, 0, 0, dati.w, dati.h, floatArrayOf(0f, 1f, 1f, 1f, 0f, 0f, 1f, 0f), 1f))) }
        is SurfaceTexture -> { val k = 540.0 / minOf(w, h); su = dati; manda(8, n((w * k).toInt() / 2 * 2, (h * k).toInt() / 2 * 2)) }
        else -> { su = null; manda(8, n(0, 0)); remoto?.takeIf { it.soloSchermo }?.let { lascia(it) } } } }

    // ---- immagine composta da PbSchermo
    internal class Riquadro(val t: Tex?, val x: Int, val y: Int, val w: Int, val h: Int, val uv: FloatArray, val alfa: Float)
    private class Mandata(val ver: Int, val quando: Long, var usata: Long)
    private val mandate = HashMap<Int, Mandata>(); private var ultimaLista: ByteArray? = null
    internal fun prendi(v: MotoreIos.Video): Unit = lm.con { if (remoto === v) return; remoto = v; ultimaLista = null; mandate.clear(); manda(2, ByteArray(0)); manda(1, n(v.numero, v.w, v.h, v.fps, v.bit, v.chiaveSec.toRawBits(), if (v.costante) 1 else 0)) }
    internal fun lascia(v: MotoreIos.Video): Unit = lm.con { if (remoto !== v) return; remoto = null; manda(2, ByteArray(0)); mandate.clear(); ultimaLista = null }
    internal fun chiave(v: MotoreIos.Video) { if (remoto === v) manda(7, ByteArray(0)) }
    internal fun bitrate(v: MotoreIos.Video) { if (remoto === v) manda(6, n(v.bit)) }
    private val lm = Monitor()
    internal fun lista(r: List<Riquadro>): Unit = lm.con { if (remoto == null) return; val ora = sistema.adesso(); val o = java.io.ByteArrayOutputStream()
        for (q in r) { val t = q.t; if (t != null) { if (!t.copiabile) continue; val m = mandate[t.numero]
                if (m == null || (m.ver != t.ver && ora - m.quando > 120 && inCoda < 3_000_000)) { if (!spedisci(t)) continue; mandate[t.numero] = Mandata(t.ver, ora, ora) } else m.usata = ora }
            o.write(n(t?.numero ?: 0, q.x, q.y, q.w, q.h)); for (f in q.uv) o.write(n(f.toRawBits())); o.write(n(q.alfa.toRawBits())) }
        val b = o.toByteArray(); if (!b.contentEquals(ultimaLista)) { ultimaLista = b; manda(5, b) }
        for (k in mandate.filterValues { ora - it.usata > 5000 }.keys.toList()) { mandate.remove(k); manda(4, n(k)) } }
    // solo la parte non trasparente, e dimezzata se è grande: PbSchermo ha poca memoria (limite di iOS)
    private fun spedisci(t: Tex): Boolean { val w = t.t.width.toInt(); val h = t.t.height.toInt(); if (w < 1 || h < 1) return false; val d = IntArray(w * h)
        d.usePinned { t.t.getBytes(it.addressOf(0), (w * 4).convert(), platform.Metal.MTLRegionMake2D(0u, 0u, w.convert(), h.convert()), 0u) }
        var y0 = 0; while (y0 < h) { var v = false; val f = y0 * w; for (x in 0 until w) if (d[f + x] != 0) { v = true; break }; if (v) break; y0++ }
        if (y0 == h) { manda(3, n(t.numero, 1, 1, 0f.toRawBits(), 0f.toRawBits(), 1f.toRawBits(), 1f.toRawBits()), ByteArray(4)); return true }
        var y1 = h; while (y1 > y0 + 1) { var v = false; val f = (y1 - 1) * w; for (x in 0 until w) if (d[f + x] != 0) { v = true; break }; if (v) break; y1-- }
        var x0 = w; var x1 = 0; for (y in y0 until y1) { val f = y * w; var x = 0; while (x < x0) { if (d[f + x] != 0) { x0 = x; break }; x++ }; x = w - 1; while (x >= x1) { if (d[f + x] != 0) { x1 = x + 1; break }; x-- } }
        x0 = maxOf(0, x0 - 2) and 1.inv(); y0 = maxOf(0, y0 - 2) and 1.inv(); x1 = minOf(w, x1 + 2); y1 = minOf(h, y1 + 2)
        val p = if ((x1 - x0) * (y1 - y0) > 900_000) 2 else 1; val a = maxOf(1, (x1 - x0) / p); val b = maxOf(1, (y1 - y0) / p); val o = ByteArray(a * b * 4)
        o.usePinned { q -> val z = q.addressOf(0).reinterpret<IntVar>(); if (p == 1) for (y in 0 until b) d.usePinned { platform.posix.memcpy(z + y * a, it.addressOf((y0 + y) * w + x0), (a * 4).convert()) }
            else for (y in 0 until b) for (x in 0 until a) { val i = (y0 + y * 2) * w + x0 + x * 2; val c1 = d[i]; val c2 = d[i + 1]; val c3 = d[i + w]; val c4 = d[i + w + 1]; val m = 0x00ff00ff
                val lo = ((c1 and m) + (c2 and m) + (c3 and m) + (c4 and m)) ushr 2 and m; val hi = (((c1 ushr 8) and m) + ((c2 ushr 8) and m) + ((c3 ushr 8) and m) + ((c4 ushr 8) and m)) ushr 2 and m; z[y * a + x] = lo or (hi shl 8) } }
        manda(3, n(t.numero, a, b, (x0.toFloat() / w).toRawBits(), (y0.toFloat() / h).toRawBits(), (a * p.toFloat() / w).toRawBits(), (b * p.toFloat() / h).toRawBits()), o); return true }

    // ---- suoni del telefono: 48 kHz stereo; quando non suona niente si dà silenzio, così il tempo non si ferma
    private class Suoni { val s = Serbatoio(48000 * 2); fun arriva(b: ByteArray) { val n = b.size / 2; val x = ShortArray(n); for (i in 0 until n) x[i] = ((b[i * 2].toInt() and 255) or (b[i * 2 + 1].toInt() shl 8)).toShort(); s.metti(x, n) }; fun svuota() = s.svuota() }
    private val suoni = Suoni()
    override fun suono(): Micro? = if (!acceso) null else object : Micro { override val frequenza = 48000; override val canali = 2; private var t = 0L; @kotlin.concurrent.Volatile private var via = false
        override fun avvia() { suoni.svuota(); t = System.nanoTime() }
        override fun leggi(b: ByteArray, o: Int, n: Int): Int { if (via) return -1; val d = n / 4 * 1_000_000_000L / 48000; if (t == 0L) t = System.nanoTime(); val ora = System.nanoTime()
            val k = suoni.s.prendi(b, o, n, maxOf(1, (t + d + 80_000_000 - ora) / 1_000_000)); t = if (k > 0) maxOf(t + d, ora - 60_000_000) else t + d; if (k > 0) return k; b.fill(0, o, o + n); return n }
        override fun ferma() { via = true }
        override fun filtri(si: Boolean) {} }
}
