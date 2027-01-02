@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
package pb.ios

import kotlinx.cinterop.*
import platform.AVFAudio.*
import platform.Foundation.*
import platform.darwin.NSObject
import pb.ponte.*

// Voce che legge (donazioni, messaggi): quella dell'iPhone
object VoceIos {
    private class Detto(val u: AVSpeechUtterance, val inizio: () -> Unit, val fine: (Boolean) -> Unit)
    private val detti = ArrayList<Detto>()
    private class Aiuto : NSObject(), AVSpeechSynthesizerDelegateProtocol {
        private fun d(u: AVSpeechUtterance, via: Boolean) = detti.firstOrNull { it.u == u }?.also { if (via) detti.remove(it) }
        @ObjCSignatureOverride override fun speechSynthesizer(synthesizer: AVSpeechSynthesizer, didStartSpeechUtterance: AVSpeechUtterance) { d(didStartSpeechUtterance, false)?.inizio?.invoke() }
        @ObjCSignatureOverride override fun speechSynthesizer(synthesizer: AVSpeechSynthesizer, didFinishSpeechUtterance: AVSpeechUtterance) { d(didFinishSpeechUtterance, true)?.fine?.invoke(true) }
        @ObjCSignatureOverride override fun speechSynthesizer(synthesizer: AVSpeechSynthesizer, didCancelSpeechUtterance: AVSpeechUtterance) { d(didCancelSpeechUtterance, true)?.fine?.invoke(false) }
    }
    private val aiuto = Aiuto(); private val s by lazy { AVSpeechSynthesizer().also { it.delegate = aiuto; it.usesApplicationAudioSession = true } }
    fun voci(): List<List<String>> = AVSpeechSynthesisVoice.speechVoices().map { it as AVSpeechSynthesisVoice }.map { listOf(it.identifier, it.language) }
    @Suppress("UNCHECKED_CAST") fun di(m: Map<String, Any?>) = sistema.principale(0) {
        if (m["subito"] == true) s.stopSpeakingAtBoundary(AVSpeechBoundary.AVSpeechBoundaryImmediate)
        val u = AVSpeechUtterance(string = m["testo"] as String); u.voice = (m["voce"] as? String)?.let { AVSpeechSynthesisVoice.voiceWithIdentifier(it) } ?: AVSpeechSynthesisVoice.voiceWithLanguage(m["lingua"] as? String ?: "it-IT")
        u.rate = (AVSpeechUtteranceDefaultSpeechRate * (0.5f + (m["velocita"] as Float) / 2)).coerceIn(AVSpeechUtteranceMinimumSpeechRate, AVSpeechUtteranceMaximumSpeechRate); u.pitchMultiplier = (m["tono"] as Float).coerceIn(0.5f, 2f); u.volume = (m["volume"] as Float).coerceIn(0f, 1f)
        detti.add(Detto(u, m["inizio"] as () -> Unit, m["fine"] as (Boolean) -> Unit)); SuonoIos.pronto(); s.speakUtterance(u) }
    fun ferma() { sistema.principale(0) { s.stopSpeakingAtBoundary(AVSpeechBoundary.AVSpeechBoundaryImmediate) } }
    fun parla() = s.speaking
}

// Sessione audio dell'iPhone: casse, cuffie, microfono, e audio che continua ad app chiusa
object SuonoIos {
    private val ses get() = AVAudioSession.sharedInstance(); private var registra = false; private var chiamata = false; private var acceso = false
    private val l = Monitor()
    fun modo(mic: Boolean, voce: Boolean) = l.con { registra = mic; chiamata = voce; applica() }
    fun pronto() = l.con { if (!acceso) applica() }
    private fun applica() = memScoped { val e = alloc<ObjCObjectVar<NSError?>>()
        if (registra) ses.setCategory(AVAudioSessionCategoryPlayAndRecord, if (chiamata) AVAudioSessionModeVideoChat else AVAudioSessionModeDefault, AVAudioSessionCategoryOptionMixWithOthers or AVAudioSessionCategoryOptionDefaultToSpeaker or AVAudioSessionCategoryOptionAllowBluetoothA2DP or AVAudioSessionCategoryOptionAllowBluetooth, e.ptr)
        else ses.setCategory(AVAudioSessionCategoryPlayback, AVAudioSessionModeDefault, AVAudioSessionCategoryOptionMixWithOthers, e.ptr)
        e.value?.let { sistema.registro("W", "suono", it.localizedDescription) }; e.value = null
        ses.setActive(true, e.ptr); acceso = e.value == null; e.value?.let { sistema.registro("W", "suono", it.localizedDescription) } }
    fun sfondo(si: Boolean) { Fonico.sveglio(si); Finestrella.lavoro(si) }
    fun uscite(): List<List<String>> { val o = ArrayList<List<String>>(); o.add(listOf("1", "2", "iPhone")); for (x in ses.currentRoute.outputs) { val p = x as AVAudioSessionPortDescription; val t = when (p.portType) { AVAudioSessionPortHeadphones -> 4; AVAudioSessionPortBluetoothA2DP -> 8; AVAudioSessionPortBluetoothHFP -> 7; AVAudioSessionPortBluetoothLE -> 26; AVAudioSessionPortUSBAudio -> 22; else -> 0 }; if (t != 0) o.add(listOf("2", "$t", p.portName)) }; return o }
    fun uscita(i: Int) { ses.overrideOutputAudioPort(if (i == 1) AVAudioSessionPortOverrideSpeaker else AVAudioSessionPortOverrideNone, null) }
}
