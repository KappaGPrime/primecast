// Ponte per la parte «diretta»: microfono, casse, immagini che si sommano, SRT
package pb.ponte

import android.graphics.Bitmap

interface Micro { val frequenza: Int; val canali: Int; fun avvia(); fun leggi(b: ByteArray, o: Int, n: Int): Int; fun ferma(); fun filtri(si: Boolean) }
interface Cassa { fun scrivi(b: ShortArray, o: Int, n: Int): Int; fun volume(v: Float); fun ferma() }
// Un disegno è sempre: un'immagine, in un rettangolo dell'uscita, con una parte e una trasparenza (le stesse chiamate OpenGL di Android)
interface Quadri {
    fun carica(vecchia: Any?, b: Bitmap): Any
    fun libera(t: Any)
    // x,y dal basso a sinistra come OpenGL; uv: 4 punti (basso-sx, basso-dx, alto-sx, alto-dx) già nelle coordinate dell'immagine
    fun disegna(t: Any, x: Int, y: Int, w: Int, h: Int, uv: FloatArray, alfa: Float)
}
class StatoSrt(val pktSent: Long, val pktSndLoss: Int, val msSndBuf: Int, val msRTT: Double)
interface PresaSrt { fun opzione(nome: String, v: Any); fun collega(host: String, porta: Int); fun manda(b: ByteArray): Int; fun stato(): StatoSrt; fun chiudi() }
// Pagina web disegnata di nascosto per la diretta (widget, overlay): dà un'immagine nuova ogni tanto
interface PaginaNascosta { fun chiudi() }

// Dove si disegna: l'immagine da mandare in diretta o l'anteprima
interface Uscita { fun inizia(w: Int, h: Int): Boolean; fun fine(ns: Long); fun chiudi() }
class DatiFoto(val larga: Int, val alta: Int, val zoomMin: Float, val zoomMax: Float, val flash: Boolean, val espMin: Int, val espMax: Int, val fuocoMin: Float)
// La fotocamera dell'iPhone: immagini già dritte col telefono in verticale (davanti: come allo specchio)
interface Foto {
    fun apri(davanti: Boolean, lungo: Int, fps: Int, pronta: (DatiFoto) -> Unit, persa: (Boolean) -> Unit, errore: (String) -> Unit, nuova: () -> Unit)
    fun chiudi()
    fun immagine(): Any? // l'ultima, per «Quadri»
    fun controlli(zoom: Float, torcia: Boolean, esposizione: Int, fuocoAuto: Boolean, fuoco: Float)
}
interface CodVideo { val ingresso: Any; fun avvia(); fun chiave(); fun bitrate(b: Int); fun ferma() }
interface CodAudio { fun dai(pcm: ByteArray, us: Long); fun ferma() }

// Lo schermo del telefono (giochi e altre app compresi): su iPhone lo prende una parte separata dell'app, che iOS accende con «Avvia trasmissione»
interface Schermo {
    fun chiedi(esito: (Boolean) -> Unit)
    val acceso: Boolean
    fun segui(misura: (Int, Int) -> Unit, fine: () -> Unit)
    fun mostraSu(dati: Any?, w: Int, h: Int) // dove va lo schermo: un codificatore (invio al PC) o un'immagine della scena
    fun suono(): Micro? // quello che si sente dal telefono
    fun ferma()
}

interface Motore {
    fun foto(): Foto
    fun uscita(dati: Any): Uscita
    fun codVideo(w: Int, h: Int, fps: Int, bitrate: Int, chiaveSec: Float, costante: Boolean, testa: (ByteArray) -> Unit, pezzo: (ByteArray, Long, Boolean) -> Unit): CodVideo
    fun codAudio(frequenza: Int, canali: Int, bitrate: Int, pezzo: (ByteArray, Long) -> Unit): CodAudio
    fun microfono(naturale: Boolean, canali: Int): Micro?
    fun casse(frequenza: Int, canali: Int, chiamata: Boolean): Cassa?
    val quadri: Quadri?
    fun srt(): PresaSrt
    val schermo: Schermo? get() = null
}
var motore: Motore? = null
