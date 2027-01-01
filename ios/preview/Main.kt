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
fun tocca(n: String, t: Long = 1600): Boolean { val p = if (n.startsWith("=")) trovaTesto(n.substring(1)) else trova(n); if (p == null) { println("!! non trovato $n"); return false }; P.tocco(p[0], p[1]); P.gira(t); return true }
fun chiudi() { var k = 0; while (Window.aperte.size > 1 && k++ < 5) { val w = Window.aperte.last(); val d = w.dialogo; if (d != null) d.onBackPressed() else { w.fuori?.invoke() ?: w.chiudi() }; P.gira(700) } }
fun finestra(a: String, n: String) { if (tocca(a, 2200)) foto(n); chiudi() }
fun su(d: Int = 900) { P.scorri(590, 1700, 1700 - d) }

fun main(a: Array<String>) {
    java.util.Locale.setDefault(java.util.Locale.ITALY)
    val b = a[3].split(',').map { it.toInt() }.toIntArray(); OUT = File(a[1]).apply { mkdirs() }; val dati = File(OUT, "dati"); dati.deleteRecursively()
    P = Prova(File(a[0]), a[4], a[2], 1179, 2556, 3f, b, dati); sistema = P
    vettore = { c, l -> val r = java.lang.reflect.Array.newInstance(c, l.size); for ((i, x) in l.withIndex()) java.lang.reflect.Array.set(r, i, x); r }
    Avvio.accendi(); P.gira(1500)
    val solo = a.drop(5)
    fun vuoi(s: String) = solo.isEmpty() || solo.any { s.startsWith(it) }
    foto("benvenuto"); tocca("welcomeDemo", 3500); foto("home")
    if (vuoi("home")) { su(); foto("home2"); su(-900); finestra("homeAccount", "home_account") }
    if (vuoi("invia")) { tocca("navSend", 2000); foto("invia"); su(1200); foto("invia2"); su(-1400); su(-1400) }
    if (vuoi("regia")) { tocca("navRegia", 3000); foto("regia"); for (v in listOf("viewChat", "viewFeed", "viewPos", "viewControls", "viewBoth")) if (tocca(v, 2000)) foto("regia_$v")
        for ((x, n) in listOf("regiaChannel" to "regia_canale", "regiaTeam" to "regia_team", "regiaAlerts" to "regia_avvisi", "regiaStream" to "regia_stop", "regiaProgram" to "regia_programma", "regiaRecord" to "regia_registra")) finestra(x, n) }
    if (vuoi("diretta")) { tocca("navLive", 4000); foto("diretta"); for ((x, n) in listOf("liveSettings" to "diretta_impostazioni", "liveAccount" to "diretta_account", "liveSources" to "diretta_fonti", "liveLayout" to "diretta_menu", "liveChatToggle" to "diretta_chat", "liveGo" to "diretta_vai")) finestra(x, n) }
    if (vuoi("intero")) { tocca("navLive"); tocca("liveFullBtn", 3000); foto("intero"); for ((x, n) in listOf("fsSettings" to "intero_impostazioni", "fsSources" to "intero_fonti", "fsTitle" to "intero_titolo", "fsAlerts" to "intero_avvisi")) finestra(x, n) }
    kotlin.system.exitProcess(0)
}
