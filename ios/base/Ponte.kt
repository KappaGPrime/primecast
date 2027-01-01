// Ponte tra le schermate (codice Android) e l'iPhone: tutto quello che serve dal sistema passa di qui.
// La stessa interfaccia ha anche una versione per il computer, che serve a provare le schermate senza iPhone.
package pb.ponte

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Typeface

class Metrica(val top: Float, val ascent: Float, val descent: Float, val bottom: Float)

// Disegno vero e proprio (Skia su iPhone)
interface Tela {
    fun save(): Int
    fun saveLayer(l: Float, t: Float, r: Float, b: Float, alpha: Float): Int
    fun restore()
    fun restoreTo(n: Int)
    fun translate(x: Float, y: Float)
    fun scale(x: Float, y: Float)
    fun rotate(deg: Float)
    fun concat(m: FloatArray) // matrice 3x3, per righe
    fun clipRect(l: Float, t: Float, r: Float, b: Float)
    fun clipPath(p: android.graphics.Path)
    fun rect(l: Float, t: Float, r: Float, b: Float, p: Paint)
    fun roundRect(l: Float, t: Float, r: Float, b: Float, radii: FloatArray, p: Paint) // 8 raggi, come Android
    fun oval(l: Float, t: Float, r: Float, b: Float, p: Paint)
    fun arc(l: Float, t: Float, r: Float, b: Float, start: Float, sweep: Float, center: Boolean, p: Paint)
    fun line(x0: Float, y0: Float, x1: Float, y1: Float, p: Paint)
    fun path(path: android.graphics.Path, p: Paint)
    fun text(s: String, x: Float, y: Float, p: Paint)
    fun bitmap(b: Bitmap, sl: Float, st: Float, sr: Float, sb: Float, l: Float, t: Float, r: Float, bb: Float, p: Paint?)
    fun clear() // buco trasparente nella zona ritagliata (sotto c'è il video)
}

interface Grafica {
    fun typeface(name: String, bytes: ByteArray?): Any // «sans-serif», «sans-serif-condensed»... oppure un file
    fun metrica(t: Any, size: Float, bold: Boolean): Metrica
    fun larghezza(s: String, p: Paint): Float
    fun ripiego(s: String, p: Paint): Metrica? // misure dei caratteri di riserva usati (simboli, emoji), se ce ne sono
    fun bitmap(w: Int, h: Int): Any
    fun telaPer(b: Bitmap): Tela
    fun decode(bytes: ByteArray): Bitmap?
    fun encode(b: Bitmap, png: Boolean, quality: Int): ByteArray
    fun pixels(b: Bitmap): IntArray
    fun setPixels(b: Bitmap, px: IntArray)
}

// Una finestra: la schermata, una finestra di dialogo, un foglio dal basso, un avviso
interface Finestra {
    fun ridisegna()
    fun chiudi()
    fun fotogramma(f: () -> Unit) // al prossimo fotogramma
    // viste native dentro la finestra (testo da scrivere, pagine web, video)
    fun nativa(tipo: String, v: android.view.View): Nativa
}

// Oggetto che una pagina web può chiamare (window.PB)
interface OggettoJs { val nomi: List<String>; fun chiama(n: String, a: List<Any?>): String? }

interface Nativa {
    fun posizione(l: Int, t: Int, w: Int, h: Int, alpha: Float, visibile: Boolean)
    fun comando(nome: String, a: Any? = null, b: Any? = null): Any?
    fun via()
}

interface Sistema {
    val grafica: Grafica
    val density: Float
    val larghezza: Int
    val altezza: Int
    val bordi: IntArray // sinistra, sopra, destra, sotto: barra di stato, isola, barra in fondo
    val lingua: String // es. «it»
    val rete: Rete
    fun risorsa(nome: String): ByteArray?
    fun elenco(cartella: String): List<String>
    fun principale(dopoMs: Long, f: () -> Unit): Any // sul filo dell'interfaccia
    fun annulla(x: Any)
    fun sulPrincipale(): Boolean
    fun adesso(): Long // millisecondi dall'accensione
    fun apri(radice: android.view.Window): Finestra
    fun leggi(archivio: String): String?
    fun scrivi(archivio: String, testo: String)
    fun registro(livello: String, tag: String, testo: String)
    fun apriLink(url: String): Boolean
    fun copia(testo: String)
    fun appunti(): String
    fun vibra(forte: Boolean)
    fun tastieraVia()
    fun cartella(nome: String): String
    fun chiedi(permessi: List<String>, fatto: (Map<String, Boolean>) -> Unit)
    fun concesso(permesso: String): Boolean
    fun scegliImmagine(video: Boolean, fatto: (ByteArray?, String) -> Unit)
    fun gira(orientamento: Int) // come Activity.requestedOrientation
    fun schermoAcceso(si: Boolean)
    fun barreNascoste(si: Boolean)
    fun altro(nome: String, a: Any? = null): Any?
}

class Risposta(val codice: Int, val corpo: ByteArray, val errore: String?, val intestazioni: Map<String, String> = emptyMap())
interface Presa { fun testo(s: String): Boolean; fun dati(b: ByteArray): Boolean; fun chiudi(codice: Int, motivo: String?); fun taglia() }
interface PresaAscolta { fun aperta(); fun testo(s: String); fun dati(b: ByteArray); fun chiusa(codice: Int, motivo: String); fun errore(e: String, codice: Int) }
interface Rete {
    fun chiedi(metodo: String, url: String, testa: Map<String, String>, corpo: ByteArray?, attesaMs: Int): Risposta // ferma il filo che chiama
    fun presa(url: String, testa: Map<String, String>, a: PresaAscolta): Presa
}

// i vettori tipizzati di Java: su iPhone non c'è differenza
lateinit var vettore: (Class<*>, List<Any>) -> Any
@Suppress("UNCHECKED_CAST") fun <T : Any> arrayDi(c: Class<T>, l: List<T>): Array<T> = vettore(c, l) as Array<T>
lateinit var sistema: Sistema

// Albero XML piccolo piccolo, per schermate, sfondi e stili
class Nodo(val nome: String, val attr: Map<String, String>, val figli: MutableList<Nodo> = ArrayList(), var testo: String = "") {
    operator fun get(k: String): String? = attr[k]
}

object Xml {
    fun leggi(s: String): Nodo {
        var i = 0
        val n = s.length
        val pila = ArrayList<Nodo>()
        var radice: Nodo? = null
        fun ent(t: String): String {
            if (t.indexOf('&') < 0) return t
            val o = StringBuilder(); var k = 0
            while (k < t.length) {
                if (t[k] == '&') {
                    val e = t.indexOf(';', k)
                    if (e > 0) {
                        when (val q = t.substring(k + 1, e)) {
                            "amp" -> o.append('&'); "lt" -> o.append('<'); "gt" -> o.append('>'); "quot" -> o.append('"'); "apos" -> o.append('\'')
                            else -> if (q.startsWith("#x")) o.append(q.substring(2).toInt(16).toChar()) else if (q.startsWith("#")) o.append(q.substring(1).toInt().toChar())
                        }
                        k = e + 1; continue
                    }
                }
                o.append(t[k]); k++
            }
            return o.toString()
        }
        while (i < n) {
            if (s[i] != '<') {
                val e = s.indexOf('<', i).let { if (it < 0) n else it }
                if (pila.isNotEmpty()) pila.last().testo += ent(s.substring(i, e))
                i = e; continue
            }
            if (s.startsWith("<!--", i)) { i = s.indexOf("-->", i) + 3; continue }
            if (s.startsWith("<?", i)) { i = s.indexOf("?>", i) + 2; continue }
            if (s.startsWith("</", i)) { i = s.indexOf('>', i) + 1; pila.removeAt(pila.size - 1); continue }
            i++
            var j = i
            while (!s[j].isWhitespace() && s[j] != '>' && s[j] != '/') j++
            val nome = s.substring(i, j)
            val attr = LinkedHashMap<String, String>()
            i = j
            var chiuso = false
            while (true) {
                while (s[i].isWhitespace()) i++
                if (s[i] == '>') { i++; break }
                if (s[i] == '/') { chiuso = true; i++; continue }
                j = i
                while (s[j] != '=' && !s[j].isWhitespace()) j++
                val k = s.substring(i, j)
                i = s.indexOf('=', j) + 1
                while (s[i].isWhitespace()) i++
                val q = s[i]; val e = s.indexOf(q, i + 1)
                attr[k] = ent(s.substring(i + 1, e))
                i = e + 1
            }
            val nodo = Nodo(nome, attr)
            if (pila.isNotEmpty()) pila.last().figli.add(nodo) else radice = nodo
            if (!chiuso) pila.add(nodo)
        }
        return radice!!
    }
}
