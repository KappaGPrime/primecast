package android.media.audiofx
// I filtri del microfono (rumore, volume automatico): sull'iPhone li accende o li spegne la modalità del microfono
open class AudioEffect { var enabled = false; fun release() {} }
class NoiseSuppressor : AudioEffect() { companion object { fun isAvailable() = false; fun create(i: Int): NoiseSuppressor? = null } }
class AutomaticGainControl : AudioEffect() { companion object { fun isAvailable() = false; fun create(i: Int): AutomaticGainControl? = null } }
class AcousticEchoCanceler : AudioEffect() { companion object { fun isAvailable() = false; fun create(i: Int): AcousticEchoCanceler? = null } }
