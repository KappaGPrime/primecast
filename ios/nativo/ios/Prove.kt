// Giro automatico sul simulatore: tocca le stesse cose del giro su Android e chiede una foto a ogni schermata (solo con PB_GIRO)
@file:OptIn(ExperimentalForeignApi::class)
package pb.ios

import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import java.io.File
import kotlinx.cinterop.*
import platform.Foundation.*

object Prove {
    val attive get() = e("PB_GIRO") != null
    private val env get() = NSProcessInfo.processInfo.environment
    private fun e(n: String) = env[n] as? String
    private lateinit var out: File
    fun prepara() {
        e("PB_BORDI")?.takeIf { it.isNotEmpty() }?.let { b -> Ios.bordiFinti = b.split(',').map { it.toInt() }.toIntArray() }
        if (e("PB_GIRO") != null) { out = File(Ios.cartella("prove")); out.deleteRecursively(); out.mkdirs(); Ios.diario = File(out, "diario.log"); Ios.diario!!.writeText("") }
    }
    fun scrivi(n: String, t: String) { File(out, n).writeText(t) }
    fun parti() { val g = e("PB_GIRO") ?: return; Thread({ try { giro(g) } catch (x: Throwable) { Ios.registro("E", "giro", x.stackTraceToString()) }; File(out, "finito").writeText("ok") }, "giro").start() }
    private fun <T> su(f: () -> T): T { var r: T? = null; val l = java.util.concurrent.CountDownLatch(1); pb.ponte.sistema.principale(0) { try { r = f() } finally { l.countDown() } }; l.await(); @Suppress("UNCHECKED_CAST") return r as T }
    private fun nome(v: View): String = try { v.resources.getResourceEntryName(v.id) } catch (_: Exception) { "" }.ifEmpty { "-" }
    private fun viste(v: View, x: Float, y: Float, vis: Boolean, l: Int, o: StringBuilder) { val a = x + v.left; val b = y + v.top; val s = vis && v.visibility == View.VISIBLE; o.append("  ".repeat(l)).append("${nome(v)} ${v::class.simpleName} ${a.toInt()},${b.toInt()} ${a.toInt() + v.width},${b.toInt() + v.height} ${if (s) "V" else "G"}\n"); if (v is ViewGroup) for (c in v.children) viste(c, a, b, s, l + 1, o) }
    private fun foto(n: String) { val o = StringBuilder(); su { viste(Window.aperte.first().decorView, 0f, 0f, true, 0, o) }; File(out, "$n.txt").writeText(o.toString()); val r = File(out, "$n.chiedi"); r.writeText("x"); var k = 0; while (r.exists() && k++ < 900) Thread.sleep(100) }
    private fun trova(n: String): IntArray? = su { var r: IntArray? = null; fun cerca(v: View) { if (r != null || v.visibility != View.VISIBLE) return; if (if (n.startsWith("=")) v is android.widget.TextView && v.text.toString() == n.substring(1) else nome(v) == n) { val o = IntArray(2); v.getLocationOnScreen(o); r = intArrayOf(o[0] + v.width / 2, o[1] + v.height / 2); return }; if (v is ViewGroup) for (c in v.children) cerca(c) }; Window.aperte.lastOrNull { !it.avviso }?.let { cerca(it.decorView) }; r }
    private fun dito(a: Int, x: Int, y: Int) = su { Window.aperte.lastOrNull { !it.avviso }?.let { Ios.tocco(it, MotionEvent(a, floatArrayOf(x.toFloat()), floatArrayOf(y.toFloat()), intArrayOf(0), x.toFloat(), y.toFloat(), pb.ponte.sistema.adesso())) } }
    private fun tocca(n: String, t: Long = 1600): Boolean { val p = trova(n); if (p == null) { Ios.registro("W", "giro", "non trovato $n"); return false }; dito(0, p[0], p[1]); Thread.sleep(60); dito(1, p[0], p[1]); Thread.sleep(t); return true }
    private fun scorri(d: Int) { val n = 25; dito(0, 590, 1700); for (k in 1..n) { Thread.sleep(16); dito(2, 590, 1700 - d * k / n) }; dito(1, 590, 1700 - d); Thread.sleep(1500) }
    private fun chiudi() { var k = 0; while (Window.aperte.size > 1 && k++ < 5) { su { val w = Window.aperte.last(); val d = w.dialogo; if (d != null) d.onBackPressed() else { w.fuori?.invoke() ?: w.chiudi() }; Unit }; Thread.sleep(700) } }
    private fun trovaCampo(): IntArray? { var r: IntArray? = null; fun cerca(v: View) { if (r != null || v.visibility != View.VISIBLE) return; if (v is android.widget.EditText) { val o = IntArray(2); v.getLocationOnScreen(o); r = intArrayOf(o[0] + v.width / 2, o[1] + v.height / 2); return }; if (v is ViewGroup) for (c in v.children) cerca(c) }; cerca(Window.aperte.last().decorView); return r }
    private fun finestra(a: String, n: String) { if (tocca(a, 2200)) foto(n); chiudi() }
    private fun giro(g: String) {
        if (g == "motore") { Thread.sleep(2500); tocca("welcomeDemo", 3000); File(out, "motore.txt").writeText(Autoprova.tutto()); return }
        if (g == "finestra") { Thread.sleep(2500); tocca("welcomeDemo", 3000); File(out, "finestra.txt").writeText(Autoprova.finestra()); return } // su iPad: il simulatore dell'iPhone non ha le finestrelle
        if (g == "sfondo") { Thread.sleep(2500); tocca("welcomeDemo", 3000); File(out, "sfondo.txt").writeText(Autoprova.sfondo()); return }
        if (g == "vere") { // coi bordi veri dell'iPhone: tastiera, orizzontale, scrittura in diretta
            Thread.sleep(2500); foto("benvenuto"); tocca("welcomeDemo", 3500); foto("home"); tocca("navSend", 2000); foto("invia"); tocca("navRegia", 3000); foto("regia"); tocca("viewChat", 2000); foto("regia_chat")
            su { trovaCampo() }?.let { q -> dito(0, q[0], q[1]); Thread.sleep(50); dito(1, q[0], q[1]); Thread.sleep(1800) }; foto("regia_scrivi"); su { Ios.tastieraVia() }; Thread.sleep(1200)
            tocca("navLive", 4000); foto("diretta"); finestra("fsSettings", "impostazioni"); tocca("fsTitle", 1500); val c = su { trovaCampo() }; if (c != null) { dito(0, c[0], c[1]); Thread.sleep(50); dito(1, c[0], c[1]); Thread.sleep(1800); foto("diretta_titolo") }; chiudi()
            if (tocca("fsChatBtn", 2500)) { foto("diretta_scrivi"); tocca("fsChatBtn", 1500) }
            su { Ios.gira(0) }; Thread.sleep(4000); foto("orizz_diretta"); tocca("navRegia", 2500); foto("orizz_regia"); tocca("navHome", 2000); foto("orizz_home"); su { Ios.gira(1) }; Thread.sleep(3000); foto("di_nuovo_dritto"); return }
        fun vuoi(s: String) = g == "1" || g.split(',').any { s.startsWith(it) }
        Thread.sleep(2500); foto("benvenuto"); tocca("welcomeDemo", 3500); foto("home")
        if (vuoi("home")) { scorri(900); foto("home2"); scorri(-900); finestra("homeAccount", "home_account") }
        if (vuoi("invia")) { tocca("navSend", 2000); foto("invia"); scorri(1200); foto("invia2"); scorri(-1400); scorri(-1400) }
        if (vuoi("regia")) { tocca("navRegia", 3000); foto("regia"); for (v in listOf("viewChat", "viewFeed", "viewPos", "viewControls", "viewBoth")) if (tocca(v, 2000)) foto("regia_$v")
            for ((x, n) in listOf("regiaChannel" to "regia_canale", "regiaStream" to "regia_stop", "regiaProgram" to "regia_programma", "regiaRecord" to "regia_registra")) finestra(x, n) }
        if (vuoi("diretta")) { tocca("navLive", 4000); foto("diretta"); for ((x, n) in listOf("fsSettings" to "diretta_impostazioni", "fsTitle" to "diretta_titolo", "fsSources" to "diretta_fonti", "fsCenter" to "diretta_vai", "fsMic" to "diretta_mic")) finestra(x, n)
            su { Ios.bordiFinti = intArrayOf(0, 72, 0, 72); Ios.gira(0) }; Thread.sleep(5000); foto("orizz_diretta"); for ((x, n) in listOf("navHome" to "orizz_home", "navSend" to "orizz_invia", "navRegia" to "orizz_regia")) if (tocca(x, 2500)) foto(n) }
    }
}
