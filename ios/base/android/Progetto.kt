package android.media.projection
import android.hardware.display.VirtualDisplay
class MediaProjection { open class Callback { open fun onStop() {}; open fun onCapturedContentResize(width: Int, height: Int) {} }; fun registerCallback(c: Callback, h: android.os.Handler?) {}; fun unregisterCallback(c: Callback) {}; fun stop() {}
    fun createVirtualDisplay(n: String, w: Int, h: Int, d: Int, f: Int, s: android.view.Surface?, c: Any?, x: Any?): VirtualDisplay = VirtualDisplay(s, w, h) }
class MediaProjectionConfig { companion object { fun createConfigForDefaultDisplay() = MediaProjectionConfig(); fun createConfigForUserChoice() = MediaProjectionConfig() } }
class MediaProjectionManager { fun createScreenCaptureIntent(c: MediaProjectionConfig? = null) = android.content.Intent("schermo"); fun getMediaProjection(c: Int, i: android.content.Intent): MediaProjection? = null }
