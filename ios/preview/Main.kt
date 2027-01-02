package pb.anteprima

import android.view.View
import android.view.ViewGroup
import android.view.Window
import com.kappagprime.primebroadcaster.Avvio
import pb.ponte.*
import java.io.File

// Stesso giro di riferimento/foto.py, sullo stesso schermo finto
lateinit var P: Prova; lateinit var OUT: File
fun nome(v: View): String { val n = try { v.resources.getResourceEntryName(v.id) } catch (_: Exception) { "" }; return n.ifEmpty { "-" } }
fun giro(v: View, x: Float, y: Float, vis: Boolean, l: Int, f: (View, Int, Int, Boolean, Int) -> Unit) { val a = x + v.left; val b = y + v.top; val s = vis && v.visibility == View.VISIBLE; f(v, a.toInt(), b.toInt(), s, l); if (v is ViewGroup) for (c in v.children) giro(c, a, b, s, l + 1, f) }
fun foto(n: String) { P.foto(File(OUT, "$n.png").path); val o = StringBuilder(); giro(Window.aperte.first().decorView, 0f, 0f, true, 0) { v, x, y, s, l -> o.append("  ".repeat(l)).append("${nome(v)} ${v::class.simpleName} $x,$y ${x + v.width},${y + v.height} ${if (s) "V" else "G"}\n") }; File(OUT, "$n.txt").writeText(o.toString()) }
fun trova(n: String): IntArray? { var r: IntArray? = null; val w = Window.aperte.lastOrNull { !it.avviso } ?: return null; fun cerca(v: View) { if (r != null || v.visibility != View.VISIBLE) return; if (nome(v) == n) { val o = IntArray(2); v.getLocationOnScreen(o); r = intArrayOf(o[0] + v.width / 2, o[1] + v.height / 2); return }; if (v is ViewGroup) for (c in v.children) cerca(c) }; cerca(w.decorView); return r }
fun trovaTesto(t: String): IntArray? { var r: IntArray? = null; for (w in Window.aperte.reversed()) { fun cerca(v: View) { if (r != null || v.visibility != View.VISIBLE) return; if (v is android.widget.TextView && v.text.toString() == t) { val o = IntArray(2); v.getLocationOnScreen(o); r = intArrayOf(o[0] + v.width / 2, o[1] + v.height / 2); return }; if (v is ViewGroup) for (c in v.children) cerca(c) }; cerca(w.decorView) }; return r }
fun sottoDito(x: Int, y: Int) { fun g(v: View, ax: Float, ay: Float, l: Int) { val a = ax + v.left + v.translationX; val b = ay + v.top + v.translationY; if (v.visibility == View.VISIBLE && x >= a && x < a + v.width && y >= b && y < b + v.height) { println("  ".repeat(l) + nome(v) + " " + v::class.simpleName + " click=${v.isClickable} scroll=${v.scrollY}"); if (v is ViewGroup) for (c in v.children) g(c, a - v.scrollX, b - v.scrollY, l + 1) } }; g(Window.aperte.last().decorView, 0f, 0f, 0) }
fun tocca(n: String, t: Long = 1600): Boolean { val p = if (n.startsWith("=")) trovaTesto(n.substring(1)) else trova(n); if (p == null) { println("!! non trovato $n"); return false }; if (System.getenv("SPIA") == n) sottoDito(p[0], p[1]); P.tocco(p[0], p[1]); P.aspetta(t); return true }
fun chiudi() { var k = 0; while (Window.aperte.size > 1 && k++ < 5) { val w = Window.aperte.last(); val d = w.dialogo; if (d != null) d.onBackPressed() else { w.fuori?.invoke() ?: w.chiudi() }; P.aspetta(700L) } }
fun spia() { for (w in Window.aperte) println("finestra principale=${w.principale} pos=${w.posX},${w.posY} ${w.decorView.width}x${w.decorView.height} alpha=${w.decorView.alpha} scala=${w.decorView.scaleX}") }
fun finestra(a: String, n: String) { if (tocca(a, 2200)) { spia(); foto(n) }; chiudi() }
fun su(d: Int = 900) { P.scorri(590, 1700, 1700 - d) }

fun main(a: Array<String>) {
    java.util.Locale.setDefault(java.util.Locale.ITALY)
    val b = a[3].split(',').map { it.toInt() }.toIntArray(); OUT = File(a[1]).apply { mkdirs() }; val dati = File(OUT, "dati"); dati.deleteRecursively()
    P = Prova(File(a[0]), a[4], a[2], (System.getenv("MISURA") ?: "1179x2556").substringBefore('x').toInt(), (System.getenv("MISURA") ?: "1179x2556").substringAfter('x').toInt(), 3f, b, dati); sistema = P
    vettore = { c, l -> val r = java.lang.reflect.Array.newInstance(c, l.size); for ((i, x) in l.withIndex()) java.lang.reflect.Array.set(r, i, x); r }
    motore = object : Motore {
        override fun foto(): Foto = object : Foto { override fun apri(davanti: Boolean, lungo: Int, fps: Int, pronta: (DatiFoto) -> Unit, persa: (Boolean) -> Unit, errore: (String) -> Unit, nuova: () -> Unit) { P.principale(300) { pronta(DatiFoto(1080, 1920, if (davanti) 1f else 0.5f, 8f, !davanti, -12, 12, 10f)) } }; override fun chiudi() {}; override fun immagine(): Any? = null; override fun controlli(zoom: Float, torcia: Boolean, esposizione: Int, fuocoAuto: Boolean, fuoco: Float) {} }
        override fun uscita(dati: Any): Uscita = object : Uscita { override fun inizia(w: Int, h: Int) = true; override fun fine(ns: Long) {}; override fun chiudi() {} }
        override fun codVideo(w: Int, h: Int, fps: Int, bitrate: Int, chiaveSec: Float, costante: Boolean, testa: (ByteArray) -> Unit, pezzo: (ByteArray, Long, Boolean) -> Unit): CodVideo = throw Exception("no")
        override fun codAudio(frequenza: Int, canali: Int, bitrate: Int, pezzo: (ByteArray, Long) -> Unit): CodAudio = throw Exception("no")
        override fun microfono(naturale: Boolean, canali: Int): Micro? = null; override fun casse(frequenza: Int, canali: Int, chiamata: Boolean): Cassa? = null; override val quadri: Quadri? = null; override fun srt(): PresaSrt = throw Exception("no") }
    Avvio.accendi(); Thread.setDefaultUncaughtExceptionHandler { _, e -> e.printStackTrace(); kotlin.system.exitProcess(1) }; P.aspetta(1500)
    val solo = a.drop(5)
    fun vuoi(s: String) = solo.isEmpty() || solo.any { s.startsWith(it) }
    foto("benvenuto"); tocca("welcomeDemo", 3500); foto("home"); if (solo.firstOrNull() == "x") { finestra("homeAccount", "home_account") }
    if (solo.firstOrNull() == "gira") { tocca("navRegia", 2000); val lw = P.larghezza; val lh = P.altezza; P.larghezza = lh; P.altezza = lw; P.bordi = (System.getenv("BO") ?: "136,72,0,72").split(",").map { it.toInt() }.toIntArray(); Avvio.rifai(); P.aspetta(3000); tocca("navLive", 3000); foto("orizz_diretta"); tocca("navHome", 2000); foto("orizz_home"); tocca("navSend", 2000); foto("orizz_invia"); tocca("navRegia", 2500); foto("orizz_regia"); P.larghezza = lw; P.altezza = lh; P.bordi = b; Avvio.rifai(); P.aspetta(3000); foto("gira_dritta") }
    if (vuoi("home")) { su(); foto("home2"); su(-900); finestra("homeAccount", "home_account") }
    if (vuoi("invia")) { tocca("navSend", 2000); foto("invia"); su(1200); foto("invia2"); su(-1400); su(-1400) }
    if (vuoi("regia")) { tocca("navRegia", 3000); foto("regia"); for (v in listOf("viewChat", "viewFeed", "viewPos", "viewControls", "viewBoth")) if (tocca(v, 2000)) foto("regia_$v")
        for ((x, n) in listOf("regiaChannel" to "regia_canale", "regiaTeam" to "regia_team", "regiaAlerts" to "regia_avvisi", "regiaStream" to "regia_stop", "regiaProgram" to "regia_programma", "regiaRecord" to "regia_registra")) finestra(x, n) }
    if (vuoi("diretta")) { tocca("navLive", 4000); Window.aperte.first().decorView.findViewById<View?>(com.kappagprime.primebroadcaster.R.id.fsRoot)?.let { com.kappagprime.primebroadcaster.stringiTasti(it) }; P.aspetta(300); foto("diretta"); for ((x, n) in listOf("fsSettings" to "diretta_impostazioni", "fsTitle" to "diretta_titolo", "fsSources" to "diretta_fonti", "fsCenter" to "diretta_vai", "fsMic" to "diretta_mic")) finestra(x, n)
        for ((x, n) in listOf("fsAlerts" to "diretta_avvisi", "fsExposure" to "diretta_luce")) if (tocca(x, 2000)) { foto(n); tocca(x) }
        if (tocca("fsPositions", 2500)) foto("diretta_sposta") }
    kotlin.system.exitProcess(0)
}
