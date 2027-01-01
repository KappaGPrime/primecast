// Finestre su iPhone: ogni finestra Android è una vista con il suo foglio disegnato dalla scheda grafica.
// Sotto il foglio c'è il video (fotocamera), sopra le caselle di testo e le pagine web vere.
@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
package pb.ios

import android.app.Activity
import android.view.MotionEvent
import android.view.Window
import kotlinx.cinterop.*
import org.jetbrains.skia.*
import platform.CoreGraphics.*
import platform.Foundation.*
import platform.Metal.*
import platform.QuartzCore.*
import platform.UIKit.*
import platform.darwin.NSObject
import pb.ponte.*

object Scheda { // scheda grafica
    val dev: MTLDeviceProtocol = MTLCreateSystemDefaultDevice()!!
    val coda: MTLCommandQueueProtocol = dev.newCommandQueue()!!
    val ctx: DirectContext by lazy { DirectContext.makeMetal(dev.objcPtr(), coda.objcPtr()).apply { resourceCacheLimit = 160L * 1024 * 1024 } }
}

@ExportObjCClass("PbFoglio")
class Foglio @OverrideInit constructor(frame: CValue<CGRect>) : UIView(frame) {
    companion object : UIViewMeta() { override fun layerClass() = CAMetalLayer }
    private val strato get() = layer as CAMetalLayer
    fun prepara() { val s = strato; s.device = Scheda.dev as objcnames.protocols.MTLDeviceProtocol; s.pixelFormat = MTLPixelFormatBGRA8Unorm; s.framebufferOnly = false; s.opaque = false; s.contentsScale = Ios.scala; opaque = false; backgroundColor = UIColor.clearColor; userInteractionEnabled = false; s.maximumDrawableCount = 2u; s.presentsWithTransaction = false
        val c = CGColorSpaceCreateWithName(platform.CoreGraphics.kCGColorSpaceSRGB); s.colorspace = c; CGColorSpaceRelease(c) }
    fun disegna(w: Window) {
        if (UIApplication.sharedApplication.applicationState == UIApplicationState.UIApplicationStateBackground) return
        val larga = Ios.larghezza; val alta = Ios.altezza; if (larga <= 0 || alta <= 0) return
        autoreleasepool {
            val s = strato; s.drawableSize = CGSizeMake(larga.toDouble(), alta.toDouble())
            val d = s.nextDrawable() ?: return@autoreleasepool
            val rt = BackendRenderTarget.makeMetal(larga, alta, d.texture.objcPtr())
            val f = Surface.makeFromBackendRenderTarget(Scheda.ctx, rt, SurfaceOrigin.TOP_LEFT, SurfaceColorFormat.BGRA_8888, ColorSpace.sRGB, SurfaceProps(pixelGeometry = PixelGeometry.UNKNOWN))
            if (f != null) { f.canvas.clear(0); w.disegna(android.graphics.Canvas(TelaIos(f.canvas), larga, alta)); f.flushAndSubmit(); val b = Scheda.coda.commandBuffer()!!; b.presentDrawable(d); b.commit(); f.close() }
            rt.close()
        }
    }
}

// contenitore che riceve i tocchi e li passa al codice Android
@ExportObjCClass("PbStanza")
class Stanza @OverrideInit constructor(frame: CValue<CGRect>) : UIView(frame) {
    var w: Window? = null
    private val dita = ArrayList<UITouch>(); private val numeri = ArrayList<Int>()
    private fun manda(azione: Int, t: Double) { val x = FloatArray(dita.size); val y = FloatArray(dita.size); for ((i, d) in dita.withIndex()) d.locationInView(this).useContents { x[i] = (this.x * Ios.scala).toFloat(); y[i] = (this.y * Ios.scala).toFloat() }; Ios.tocco(w ?: return, MotionEvent(azione, x, y, numeri.toIntArray(), x[0], y[0], (t * 1000).toLong())) }
    override fun touchesBegan(touches: Set<*>, withEvent: UIEvent?) { SchermoIos.toccato(); for (o in touches) { val t = o as UITouch; var n = 0; while (n in numeri) n++; dita.add(t); numeri.add(n); manda(if (dita.size == 1) 0 else 5 or ((dita.size - 1) shl 8), t.timestamp) } }
    override fun touchesMoved(touches: Set<*>, withEvent: UIEvent?) { if (dita.isNotEmpty()) manda(2, (touches.first() as UITouch).timestamp) }
    override fun touchesEnded(touches: Set<*>, withEvent: UIEvent?) { for (o in touches) { val t = o as UITouch; val i = dita.indexOf(t); if (i < 0) continue; manda(if (dita.size == 1) 1 else 6 or (i shl 8), t.timestamp); dita.removeAt(i); numeri.removeAt(i) } }
    override fun touchesCancelled(touches: Set<*>, withEvent: UIEvent?) { if (dita.isNotEmpty()) manda(3, (touches.first() as UITouch).timestamp); dita.clear(); numeri.clear() }
}

class FinestraIos(private val w: Window) : Finestra {
    val stanza = Stanza(Ios.radice.view.bounds); val sotto = UIView(stanza.bounds); val foglio = Foglio(stanza.bounds)
    private val native = ArrayList<NativaIos>()
    init {
        stanza.w = w; stanza.multipleTouchEnabled = true; stanza.backgroundColor = UIColor.clearColor; stanza.userInteractionEnabled = !w.avviso
        for (v in listOf(stanza, sotto, foglio)) v.autoresizingMask = UIViewAutoresizingFlexibleWidth or UIViewAutoresizingFlexibleHeight
        sotto.userInteractionEnabled = false; foglio.prepara(); stanza.addSubview(sotto); stanza.addSubview(foglio); Ios.radice.view.addSubview(stanza)
    }
    override fun ridisegna() = foglio.disegna(w)
    override fun chiudi() { for (n in native.toList()) n.via(); stanza.w = null; stanza.removeFromSuperview() }
    override fun fotogramma(f: () -> Unit) = Battito.prossimo(f)
    override fun nativa(tipo: String, v: android.view.View): Nativa { val n = when (tipo) { "testo" -> TestoIos(this, v as android.widget.EditText); "web" -> WebIos(this, v as android.webkit.WebView); else -> VideoIos(this, v) }; native.add(n); return n }
    fun tolta(n: NativaIos) { native.remove(n) }
}

// il ritmo dello schermo: gira solo quando qualcuno aspetta un fotogramma
object Battito {
    private val coda = ArrayList<() -> Unit>(); private var link: CADisplayLink? = null
    private class Bersaglio : NSObject() { @ObjCAction fun batti() { val l = coda.toList(); coda.clear(); for (f in l) Ios.prova(f); if (coda.isEmpty()) link?.paused = true } }
    private val b = Bersaglio()
    fun prossimo(f: () -> Unit) { coda.add(f); val k = link ?: CADisplayLink.displayLinkWithTarget(b, NSSelectorFromString("batti")).also { it.addToRunLoop(NSRunLoop.mainRunLoop, NSRunLoopCommonModes); link = it }; k.paused = false }
}

abstract class NativaIos(protected val f: FinestraIos, protected val v: android.view.View, private val sopra: Boolean) : Nativa {
    protected val guscio = UIView(CGRectMake(0.0, 0.0, 0.0, 0.0)) // ritaglia la parte che si vede davvero (dentro le pagine che scorrono)
    abstract val vista: UIView
    private val r = android.graphics.Rect(); private var messa = false
    override fun posizione(l: Int, t: Int, w: Int, h: Int, alpha: Float, visibile: Boolean) {
        if (!messa) { messa = true; guscio.clipsToBounds = true; guscio.addSubview(vista); (if (sopra) f.stanza else f.sotto).addSubview(guscio) }
        val s = Ios.scala; val si = visibile && v.getGlobalVisibleRect(r) && r.width() > 0 && r.height() > 0
        guscio.hidden = !si; if (!si) return
        CATransaction.begin(); CATransaction.setDisableActions(true)
        val x = maxOf(r.left, l); val y = maxOf(r.top, t); val a = minOf(r.right, l + w); val b = minOf(r.bottom, t + h)
        guscio.setFrame(CGRectMake(x / s, y / s, maxOf(0, a - x) / s, maxOf(0, b - y) / s)); metti((l - x) / s, (t - y) / s, w / s, h / s); guscio.alpha = alpha.toDouble()
        CATransaction.commit()
    }
    protected open fun metti(x: Double, y: Double, w: Double, h: Double) { vista.setFrame(CGRectMake(x, y, w, h)) }
    override fun comando(nome: String, a: Any?, b: Any?): Any? = null
    override fun via() { guscio.removeFromSuperview(); f.tolta(this) }
}

// Video (anteprima della fotocamera): ci disegna il motore
class VideoIos(f: FinestraIos, v: android.view.View) : NativaIos(f, v, false) {
    val strato = CAMetalLayer().also { it.device = Scheda.dev as objcnames.protocols.MTLDeviceProtocol; it.pixelFormat = MTLPixelFormatBGRA8Unorm; it.opaque = true; it.framebufferOnly = true; it.contentsScale = Ios.scala }
    override val vista = UIView(CGRectMake(0.0, 0.0, 1.0, 1.0)).also { it.backgroundColor = UIColor.blackColor; it.layer.addSublayer(strato) }
    override fun metti(x: Double, y: Double, w: Double, h: Double) { super.metti(x, y, w, h); strato.frame = CGRectMake(0.0, 0.0, w, h); strato.drawableSize = CGSizeMake(w * Ios.scala, h * Ios.scala) }
}
