package android.speech.tts
import pb.ponte.sistema
class Voice(val name: String, val locale: java.util.Locale, val quality: Int = 300, val isNetworkConnectionRequired: Boolean = false, val features: Set<String> = emptySet())
abstract class UtteranceProgressListener { abstract fun onStart(id: String?); abstract fun onDone(id: String?); abstract fun onError(id: String?); open fun onError(id: String?, c: Int) = onError(id); open fun onStop(id: String?, i: Boolean) {} }
// Voce che legge: quella dell'iPhone. Comandi: «voce» con una mappa
class TextToSpeech(c: android.content.Context, pronto: OnInitListener?) {
    fun interface OnInitListener { fun onInit(s: Int) }
    object Engine { const val KEY_PARAM_VOLUME = "volume"; const val KEY_FEATURE_NOT_INSTALLED = "notInstalled"; const val KEY_PARAM_STREAM = "s" }
    companion object { const val SUCCESS = 0; const val ERROR = -1; const val QUEUE_FLUSH = 0; const val QUEUE_ADD = 1; const val LANG_MISSING_DATA = -1; const val LANG_NOT_SUPPORTED = -2; const val LANG_AVAILABLE = 0 }
    private var l: UtteranceProgressListener? = null; private var vel = 1f; private var ton = 1f
    var voice: Voice? = null; var language: java.util.Locale? = null
    @Suppress("UNCHECKED_CAST") val voices: Set<Voice>? get() = (sistema.altro("voci") as? List<List<String>>)?.map { Voice(it[0], java.util.Locale.forLanguageTag(it[1])) }?.toSet()
    init { sistema.principale(0) { pronto?.onInit(SUCCESS) } }
    fun setLanguage(x: java.util.Locale): Int { language = x; return 0 }
    fun isLanguageAvailable(x: java.util.Locale) = 0
    fun setSpeechRate(f: Float): Int { vel = f; return 0 }
    fun setPitch(f: Float): Int { ton = f; return 0 }
    fun setAudioAttributes(a: android.media.AudioAttributes): Int = 0
    fun setOnUtteranceProgressListener(x: UtteranceProgressListener?): Int { l = x; return 0 }
    fun speak(t: CharSequence, q: Int, p: android.os.Bundle?, id: String?): Int { sistema.altro("voce", mapOf("testo" to t.toString(), "voce" to voice?.name, "lingua" to (voice?.locale ?: language)?.toLanguageTag(), "velocita" to vel, "tono" to ton, "volume" to (p?.getFloat(Engine.KEY_PARAM_VOLUME, 1f) ?: 1f), "subito" to (q == 0), "inizio" to { l?.onStart(id); Unit }, "fine" to { ok: Boolean -> if (ok) l?.onDone(id) else l?.onError(id); Unit })); return 0 }
    fun stop(): Int { sistema.altro("voce_ferma"); return 0 }
    fun shutdown() { stop() }
    val isSpeaking get() = sistema.altro("voce_parla") == true
}
