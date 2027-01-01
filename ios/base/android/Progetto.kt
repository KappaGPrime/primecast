package android.media.projection
import android.hardware.display.VirtualDisplay
import pb.ponte.motore
import pb.ponte.sistema
// Permesso di prendere lo schermo: su iPhone è la trasmissione avviata da chi usa il telefono
class MediaProjection { open class Callback { open fun onStop() {}; open fun onCapturedContentResize(width: Int, height: Int) {} }
    companion object { private var ultima: MediaProjection? = null }
    private val ascolta = ArrayList<Callback>()
    init { ultima = this; motore?.schermo?.segui({ w, h -> sistema.principale(0) { for (c in ascolta.toList()) c.onCapturedContentResize(w, h) } }, { sistema.principale(0) { for (c in ascolta.toList()) c.onStop() } }) }
    fun registerCallback(c: Callback, h: android.os.Handler?) { ascolta.add(c) }; fun unregisterCallback(c: Callback) { ascolta.remove(c) }; fun stop() { if (ultima === this) { ultima = null; motore?.schermo?.ferma() } }
    fun createVirtualDisplay(n: String, w: Int, h: Int, d: Int, f: Int, s: android.view.Surface?, c: Any?, x: Any?): VirtualDisplay = VirtualDisplay(s, w, h, true).also { motore?.schermo?.mostraSu(s?.dati, w, h) } }
class MediaProjectionConfig { companion object { fun createConfigForDefaultDisplay() = MediaProjectionConfig(); fun createConfigForUserChoice() = MediaProjectionConfig() } }
class MediaProjectionManager { fun createScreenCaptureIntent(c: MediaProjectionConfig? = null) = android.content.Intent("schermo"); fun getMediaProjection(c: Int, i: android.content.Intent): MediaProjection? = if (motore?.schermo?.acceso == true) MediaProjection() else null }
