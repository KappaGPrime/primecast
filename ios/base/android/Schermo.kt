package android.hardware.display
class DisplayManager { interface DisplayListener { fun onDisplayAdded(i: Int); fun onDisplayRemoved(i: Int); fun onDisplayChanged(i: Int) }
    private val l = ArrayList<DisplayListener>()
    fun registerDisplayListener(x: DisplayListener, h: android.os.Handler?) { l.add(x) }
    fun unregisterDisplayListener(x: DisplayListener) { l.remove(x) }
    fun getDisplay(i: Int): android.view.Display = android.view.Display()
    fun createVirtualDisplay(n: String, w: Int, h: Int, dpi: Int, s: android.view.Surface?, f: Int) = VirtualDisplay(s, w, h)
    fun girato() { for (x in l.toList()) x.onDisplayChanged(0) }
    companion object { const val VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR = 16; const val VIRTUAL_DISPLAY_FLAG_PRESENTATION = 2; const val VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY = 8 } }
class VirtualDisplay(s: android.view.Surface?, private var w: Int, private var h: Int, private val schermo: Boolean = false) { val display = android.view.Display(s, w, h)
    var surface: android.view.Surface? = s; set(v) { field = v; if (schermo) pb.ponte.motore?.schermo?.mostraSu(v?.dati, w, h) }
    fun release() { surface = null }
    fun resize(w: Int, h: Int, d: Int) { if (w == this.w && h == this.h) return; this.w = w; this.h = h; surface = surface } }
