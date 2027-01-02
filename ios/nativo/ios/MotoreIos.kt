// Motore della diretta su iPhone: fotocamera, immagini sommate con la scheda grafica, video H.264 e SRT
@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class, kotlin.experimental.ExperimentalNativeApi::class)
package pb.ios

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.view.Surface
import kotlinx.cinterop.*
import platform.AVFoundation.*
import platform.CoreFoundation.*
import platform.CoreGraphics.*
import platform.CoreMedia.*
import platform.CoreVideo.*
import platform.Foundation.*
import platform.Metal.*
import platform.QuartzCore.*
import platform.UIKit.*
import platform.VideoToolbox.*
import platform.WebKit.*
import platform.darwin.*
import pb.ponte.*

private fun c(k: CFStringRef?): Any = CFBridgingRelease(CFRetain(k))!!
private inline fun <T> diz(vararg p: Pair<Any, Any>, f: (CFDictionaryRef?) -> T): T { val d = CFBridgingRetain(mapOf<Any?, Any?>(*p)); try { return f(d?.reinterpret()) } finally { CFRelease(d) } }

// Immagine sulla scheda grafica. Quelle della fotocamera e del codificatore sono poche e vanno restituite subito a iOS
// (se no la fotocamera si ferma): si contano gli usi, «tieni» e «molla». Se qualcuno se ne dimentica ci pensa la pulizia di Kotlin.
class Tex(val t: MTLTextureProtocol, cv: CVMetalTextureRef? = null, val pb: CVPixelBufferRef? = null) { val numero = conta.addAndGet(1); var ver = 0; var schermo = false; val copiabile = cv == null
    private class Presa(val cv: CVMetalTextureRef, val pb: CVPixelBufferRef?) { private val via = kotlin.concurrent.AtomicInt(0); fun libera() { if (via.compareAndSet(0, 1)) { CFRelease(cv); pb?.let { CVPixelBufferRelease(it) } } } }
    private val presa = cv?.let { Presa(it, pb) }; private val usi = kotlin.concurrent.AtomicInt(1)
    @Suppress("unused") private val pulizia = presa?.let { kotlin.native.ref.createCleaner(it) { x -> x.libera() } }
    fun tieni(): Tex { usi.addAndGet(1); return this }
    fun molla() { if (usi.addAndGet(-1) == 0) presa?.libera() }
    companion object { private val conta = kotlin.concurrent.AtomicInt(0) } }

object MotoreIos : Motore {
    val conti = LongArray(8) // solo per le prove: giri, senza codificatore, senza immagine, microsecondi a disegnare, codificate, microsecondi a codificare, uscite, scartate
    private val dev get() = Scheda.dev
    private val coda: MTLCommandQueueProtocol by lazy { dev.newCommandQueue()!! }
    private val cache: CVMetalTextureCacheRef by lazy { memScoped { val p = alloc<CVMetalTextureCacheRefVar>(); CVMetalTextureCacheCreate(null, null, dev as objcnames.protocols.MTLDeviceProtocol, null, p.ptr); p.value!! } }
    private val codice = """
#include <metal_stdlib>
using namespace metal;
struct V { float4 p [[position]]; float2 uv; };
vertex V v(uint i [[vertex_id]], constant float4 *q [[buffer(0)]]) { V o; o.p = float4(q[i].xy, 0, 1); o.uv = q[i].zw; return o; }
fragment float4 f(V i [[stage_in]], texture2d<float> t [[texture(0)]], constant float &a [[buffer(0)]]) { constexpr sampler s(filter::linear, address::clamp_to_edge); return t.sample(s, i.uv) * a; }
"""
    private val tubo: MTLRenderPipelineStateProtocol by lazy { memScoped {
        val e = alloc<ObjCObjectVar<NSError?>>(); val l = dev.newLibraryWithSource(codice, null, e.ptr) ?: throw IllegalStateException("disegno: ${e.value?.localizedDescription}")
        val d = MTLRenderPipelineDescriptor(); d.vertexFunction = l.newFunctionWithName("v"); d.fragmentFunction = l.newFunctionWithName("f")
        d.colorAttachments.objectAtIndexedSubscript(0u).apply { pixelFormat = MTLPixelFormatBGRA8Unorm; blendingEnabled = true; sourceRGBBlendFactor = MTLBlendFactorOne; sourceAlphaBlendFactor = MTLBlendFactorOne; destinationRGBBlendFactor = MTLBlendFactorOneMinusSourceAlpha; destinationAlphaBlendFactor = MTLBlendFactorOneMinusSourceAlpha }
        dev.newRenderPipelineStateWithDescriptor(d, e.ptr) ?: throw IllegalStateException("disegno: ${e.value?.localizedDescription}") } }

    private val lc = Monitor(); private var giri = 0
    fun daPixel(b: CVPixelBufferRef): Tex? = lc.con { memScoped { if (++giri % 30 == 0) CVMetalTextureCacheFlush(cache, 0u); val p = alloc<CVMetalTextureRefVar>(); val r = CVMetalTextureCacheCreateTextureFromImage(null, cache, b, null, MTLPixelFormatBGRA8Unorm, CVPixelBufferGetWidth(b), CVPixelBufferGetHeight(b), 0u, p.ptr); if (r != kCVReturnSuccess) null else (CVMetalTextureGetTexture(p.value) as? MTLTextureProtocol)?.let { Tex(it, p.value, CVPixelBufferRetain(b)) } } }
    fun daByte(w: Int, h: Int, b: CPointer<*>, riga: Int, vecchia: Tex? = null): Tex {
        val t = vecchia?.t?.takeIf { it.width.toInt() == w && it.height.toInt() == h } ?: dev.newTextureWithDescriptor(MTLTextureDescriptor.texture2DDescriptorWithPixelFormat(MTLPixelFormatBGRA8Unorm, w.convert(), h.convert(), false).apply { usage = MTLTextureUsageShaderRead })!!
        t.replaceRegion(MTLRegionMake2D(0u, 0u, w.convert(), h.convert()), 0u, b, riga.convert()); return if (t === vecchia?.t) { vecchia.ver++; vecchia } else Tex(t) }

    // ---- disegno: un giro = un'immagine dell'uscita
    // Ogni filo ha il suo: mentre una fotocamera si chiude e un'altra si apre, per un attimo disegnano in due
    @kotlin.native.concurrent.ThreadLocal private object Giro { var enc: MTLRenderCommandEncoderProtocol? = null; var cmd: MTLCommandBufferProtocol? = null; var uw = 1f; var uh = 1f; val usate = ArrayList<Tex>(); var fuori: ArrayList<SchermoIos.Riquadro>? = null }
    private var enc by Giro::enc; private var cmd by Giro::cmd; private var uw by Giro::uw; private var uh by Giro::uh; private val usate get() = Giro.usate
    private fun svuota() { for (x in usate) x.molla(); usate.clear() }
    internal fun usata(t: Tex): Tex { usate.add(t); return t } // tenuta fino alla fine di questo giro
    private fun comincia(t: MTLTextureProtocol, w: Int, h: Int) {
        enc?.endEncoding(); svuota() // un giro rimasto a metà per un errore
        val d = MTLRenderPassDescriptor.renderPassDescriptor(); d.colorAttachments.objectAtIndexedSubscript(0u).apply { texture = t; loadAction = MTLLoadActionClear; storeAction = MTLStoreActionStore; clearColor = MTLClearColorMake(0.0, 0.0, 0.0, 1.0) }
        val b = coda.commandBuffer()!!; cmd = b; enc = b.renderCommandEncoderWithDescriptor(d)!!.apply { setRenderPipelineState(tubo) }; uw = w.toFloat(); uh = h.toFloat()
    }
    private fun finisci(poi: (Boolean) -> Unit, prima: (MTLCommandBufferProtocol) -> Unit = {}) { val b = cmd ?: return; enc?.endEncoding(); enc = null; cmd = null; val u = usate.toList(); usate.clear(); prima(b); b.addCompletedHandler { x -> for (q in u) q.molla(); poi(x!!.status == MTLCommandBufferStatusCompleted) }; b.commit() }
    override val quadri = object : Quadri {
        override fun carica(vecchia: Any?, b: Bitmap): Any { val a = GraficaIos.byte(b, true); return autoreleasepool { a.usePinned { daByte(b.width, b.height, it.addressOf(0), b.width * 4) } } }
        override fun libera(t: Any) {}
        override fun disegna(t: Any, x: Int, y: Int, w: Int, h: Int, uv: FloatArray, alfa: Float) { t as Tex; fuori?.let { it.add(SchermoIos.Riquadro(if (t.schermo) null else t, x, y, w, h, uv.copyOf(), alfa)); return }; val e = enc ?: return; usate.add(t.tieni())
            val l = x / uw * 2 - 1; val r = (x + w) / uw * 2 - 1; val g = y / uh * 2 - 1; val s = (y + h) / uh * 2 - 1
            val q = floatArrayOf(l, g, uv[0], uv[1], r, g, uv[2], uv[3], l, s, uv[4], uv[5], r, s, uv[6], uv[7])
            q.usePinned { e.setVertexBytes(it.addressOf(0), 64u, 0u) }; memScoped { val a = alloc<FloatVar>(); a.value = alfa; e.setFragmentBytes(a.ptr, 4u, 0u) }; e.setFragmentTexture(t.t, 0u); e.drawPrimitives(MTLPrimitiveTypeTriangleStrip, 0u, 4u) }
    }
    @kotlin.concurrent.Volatile var dietro = false // app non visibile: iOS non lascia usare la scheda grafica
    private var fuori by Giro::fuori // riquadri da passare a PbSchermo invece di disegnarli qui
    private val lv = Monitor(); internal val video = ArrayList<Video>()
    // L'app va dietro: se c'è la trasmissione dello schermo compone PbSchermo; se no l'ultima immagine resta ferma in onda e la voce continua
    fun vaiDietro() { for (v in lv.con { video.toList() }) v.preparaFerma(); dietro = true
        Thread({ while (dietro) { for (v in lv.con { video.toList() }) v.ferma1(); Thread.sleep(250) } }, "ferma").start() }
    fun davanti() { dietro = false; cpuKo = false; Finestrella.davanti(); Sfondo.vuota() }
    // la fotocamera dà ancora immagini con l'app dietro? (sì solo con la finestrella aperta)
    @kotlin.concurrent.Volatile internal var ultFoto = 0L; private val fotoViva get() = System.nanoTime() - ultFoto < 700_000_000
    @kotlin.concurrent.Volatile private var cpuKo = false // iOS non codifica con l'app dietro: resta l'immagine ferma
    override fun uscita(dati: Any): Uscita = when (dati) {
        is VideoIos -> object : Uscita { private var d: CAMetalDrawableProtocol? = null
            override fun inizia(w: Int, h: Int): Boolean = autoreleasepool { if (dietro) return@autoreleasepool false; val x = dati.strato.nextDrawable() ?: return@autoreleasepool false; d = x; comincia(x.texture as MTLTextureProtocol, w, h); true }
            override fun fine(ns: Long) = autoreleasepool { val x = d; d = null; finisci({}) { b -> if (x != null) b.presentDrawable(x) } }
            override fun chiudi() {} }
        is Video -> dati
        else -> throw IllegalArgumentException("uscita")
    }
    override fun codVideo(w: Int, h: Int, fps: Int, bitrate: Int, chiaveSec: Float, costante: Boolean, testa: (ByteArray) -> Unit, pezzo: (ByteArray, Long, Boolean) -> Unit): CodVideo { val v = Video(w, h, fps, bitrate, chiaveSec, costante, testa, pezzo); return object : CodVideo by v.cod {} }

    // ---- video H.264 (codificatore dell'iPhone)
    class Video(val w: Int, val h: Int, val fps: Int, var bit: Int, val chiaveSec: Float, val costante: Boolean, val testa: (ByteArray) -> Unit, val pezzo: (ByteArray, Long, Boolean) -> Unit) : Uscita {
        private var s: VTCompressionSessionRef? = null; private val l = Monitor(); private var chiave = true; private var finito = false; private var me: StableRef<Video>? = null; private var ultimaTesta: ByteArray? = null
        private var pb: CVPixelBufferRef? = null
        val numero = conta.addAndGet(1); @kotlin.concurrent.Volatile var soloSchermo = false; private val lu = Monitor(); private var ultUs = 0L; private var aspettaChiave = false
        @kotlin.concurrent.Volatile private var contaChiavi = 0; private val ferme = ArrayList<ByteArray>(); private var contaFerme = 0; private var ultFerma = 0L
        private val remoto get() = SchermoIos.remoto === this
        // tutte le immagini escono da qui, in ordine di tempo: da questo codificatore, da PbSchermo o quella ferma
        private fun esce(a: ByteArray, us: Long, k: Boolean, t: ByteArray?): Unit = lu.con { if (finito) return; if (us <= ultUs || (aspettaChiave && !k)) { conti[7]++; return }; aspettaChiave = false; ultUs = us; if (k && t != null) { ultimaTesta = t; testa(t) }; pezzo(a, us, k) }
        private var testaFuori: ByteArray? = null
        fun daFuori(t: ByteArray) { testaFuori = t }
        fun daFuori(a: ByteArray, ns: Long, k: Boolean) { if (k) lu.con { if (ferme.size >= 2) ferme.removeAt(0); ferme.add(a) }; esce(a, ns / 1000, k, testaFuori) }
        // appena prima di andare dietro: due immagini chiave fresche (la fotocamera in quel momento va ancora)
        fun preparaFerma() { if (soloSchermo || finito || s == null) return; for (i in 0 until 2) { val n = contaChiavi; chiave = true; var k = 0; while (contaChiavi == n && k++ < 25) Thread.sleep(10) } }
        // due immagini chiave uguali, alternate: per chi guarda è un'immagine ferma, ma la live non si interrompe
        fun ferma1() { if (soloSchermo || finito || remoto) return; val ora = System.nanoTime(); if (ora - ultFerma < 950_000_000 || ora / 1000 - ultUs < 950_000) return; val a = lu.con { if (ferme.size < 2) null else ferme[contaFerme++ % 2] } ?: return; ultFerma = ora; esce(a.copyOf(), ora / 1000, true, ultimaTesta) }
        private fun chiudiFuori() { if (remoto) { SchermoIos.lascia(this); lu.con { aspettaChiave = true }; chiave = true } }
        val cod = object : CodVideo { override val ingresso: Any get() = this@Video; override fun avvia() { l.con { crea() }; lv.con { video.add(this@Video) } }; override fun chiave() { chiave = true; SchermoIos.chiave(this@Video) }
            override fun bitrate(b: Int) { l.con { bit = b; s?.let { ritmo(it) } }; SchermoIos.bitrate(this@Video) }
            override fun ferma() { lv.con { video.remove(this@Video) }; SchermoIos.lascia(this@Video); l.con { finito = true; butta() } } }
        private fun butta() { s?.let { VTCompressionSessionInvalidate(it); CFRelease(it) }; s = null }
        // i sì/no vanno dati come li vuole Apple: quelli di Kotlin venivano ignorati (e il video usciva con le immagini in disordine)
        private fun metti(x: VTCompressionSessionRef, k: CFStringRef?, v: Any) { val r = if (v is Boolean) VTSessionSetProperty(x, k, if (v) kCFBooleanTrue else kCFBooleanFalse) else { val q = CFBridgingRetain(v); VTSessionSetProperty(x, k, q).also { CFRelease(q) } }; if (r != 0) sistema.registro("W", "video", "opzione ${CFBridgingRelease(CFRetain(k))}: $r") }
        private fun ritmo(x: VTCompressionSessionRef) { metti(x, kVTCompressionPropertyKey_AverageBitRate, NSNumber(int = bit)); metti(x, kVTCompressionPropertyKey_DataRateLimits, listOf(NSNumber(double = bit / 8.0 * (if (costante) 1.15 else 1.5)), NSNumber(double = 1.0))) }
        private fun crea() { if (finito) return; butta(); val r = me ?: StableRef.create(this).also { me = it }
            memScoped { val p = alloc<VTCompressionSessionRefVar>()
                val e = diz(c(kCVPixelBufferPixelFormatTypeKey) to NSNumber(unsignedInt = kCVPixelFormatType_32BGRA), c(kCVPixelBufferMetalCompatibilityKey) to NSNumber(bool = true), c(kCVPixelBufferIOSurfacePropertiesKey) to emptyMap<Any?, Any?>()) { a ->
                    VTCompressionSessionCreate(null, w, h, kCMVideoCodecType_H264, null, a, null, staticCFunction { rif, _, st, _, sb -> if (st == 0 && sb != null) rif!!.asStableRef<Video>().get().uscito(sb) }, r.asCPointer(), p.ptr) }
                if (e != 0) { sistema.registro("E", "video", "codificatore: $e"); return }; val x = p.value!!; s = x
                metti(x, kVTCompressionPropertyKey_RealTime, true); metti(x, kVTCompressionPropertyKey_AllowFrameReordering, false); VTSessionSetProperty(x, kVTCompressionPropertyKey_ProfileLevel, kVTProfileLevel_H264_High_AutoLevel); metti(x, kVTCompressionPropertyKey_ExpectedFrameRate, NSNumber(int = fps))
                metti(x, kVTCompressionPropertyKey_MaxKeyFrameIntervalDuration, NSNumber(double = chiaveSec.toDouble())); metti(x, kVTCompressionPropertyKey_MaxKeyFrameInterval, NSNumber(int = maxOf(1, (fps * chiaveSec).toInt()))); ritmo(x)
                VTSessionSetProperty(x, kVTCompressionPropertyKey_ColorPrimaries, kCVImageBufferColorPrimaries_ITU_R_709_2); VTSessionSetProperty(x, kVTCompressionPropertyKey_TransferFunction, kCVImageBufferTransferFunction_ITU_R_709_2); VTSessionSetProperty(x, kVTCompressionPropertyKey_YCbCrMatrix, kCVImageBufferYCbCrMatrix_ITU_R_709_2)
                VTCompressionSessionPrepareToEncodeFrames(x); chiave = true } }
        override fun inizia(w: Int, h: Int): Boolean = autoreleasepool { if (soloSchermo) return@autoreleasepool false
            if (dietro) { if (finito) return@autoreleasepool false; svuota(); fuori = ArrayList(); return@autoreleasepool true }; chiudiFuori()
            val pool = l.con { if (s == null) crea(); s?.let { VTCompressionSessionGetPixelBufferPool(it) } }; conti[0]++; if (pool == null) { conti[1]++; return@autoreleasepool false }
            val b = memScoped { val p = alloc<CVPixelBufferRefVar>(); if (CVPixelBufferPoolCreatePixelBuffer(null, pool, p.ptr) != kCVReturnSuccess) null else p.value }; if (b == null) { conti[2]++; return@autoreleasepool false }
            val t = daPixel(b); if (t == null) { CVPixelBufferRelease(b); return@autoreleasepool false }
            pb = b; comincia(t.t, this.w, this.h); usate.add(t); true }
        override fun fine(ns: Long) = autoreleasepool { fuori?.let { fuori = null; try { fuoriGpu(it, ns) } finally { svuota() }; return@autoreleasepool }; val b = pb ?: return@autoreleasepool; pb = null; finisci({ ok -> if (ok) codifica(b, ns); CVPixelBufferRelease(b) }) }
        // App dietro. Se nella scena c'è lo schermo compone PbSchermo (che ce l'ha); se no si compone qui senza scheda grafica, finché la fotocamera va
        private fun fuoriGpu(r: List<SchermoIos.Riquadro>, ns: Long) {
            if (SchermoIos.acceso && r.any { it.t == null }) { if (!remoto) { lu.con { aspettaChiave = true }; SchermoIos.prendi(this) }; SchermoIos.lista(r); return }
            chiudiFuori(); if (cpuKo || !fotoViva) return
            val pool = l.con { if (s == null) crea(); s?.let { VTCompressionSessionGetPixelBufferPool(it) } } ?: return
            val b = memScoped { val p = alloc<CVPixelBufferRefVar>(); if (CVPixelBufferPoolCreatePixelBuffer(null, pool, p.ptr) != kCVReturnSuccess) null else p.value } ?: return
            try { Sfondo.componi(b, w, h, r); codifica(b, ns) } finally { CVPixelBufferRelease(b) }
            val ora = System.nanoTime(); if (primaCpu == 0L || ora - ultCpu > 2_000_000_000) primaCpu = ora; ultCpu = ora
            if (ora - primaCpu > 4_000_000_000 && ora / 1000 - ultUs > 3_000_000) { cpuKo = true; sistema.registro("W", "video", "iOS non codifica con l'app dietro: resta l'immagine ferma") }
        }
        private var primaCpu = 0L; private var ultCpu = 0L
        private fun codifica(b: CVPixelBufferRef, ns: Long): Unit = l.con { val x = s ?: return@con; if (finito) return@con
            val k = chiave; if (k) chiave = false; val ini = System.nanoTime(); conti[4]++; conti[3] += (ini - ns) / 1000
            val t = CMTimeMake(ns, 1_000_000_000); val e = if (k) diz(c(kVTEncodeFrameOptionKey_ForceKeyFrame) to NSNumber(bool = true)) { o -> VTCompressionSessionEncodeFrame(x, b, t, kCMTimeInvalid.readValue(), o, null, null) } else VTCompressionSessionEncodeFrame(x, b, t, kCMTimeInvalid.readValue(), null, null, null)
            val ora = System.nanoTime(); conti[5] += (ora - ini) / 1000; if (e == 0 && ora - ultima > 200_000_000) VTCompressionSessionCompleteFrames(x, kCMTimeInvalid.readValue()); ultima = ora // poche immagini al secondo: escono subito
            if (e != 0) { sistema.registro("W", "video", "immagine non codificata: $e"); crea() } }
        private var ultima = 0L
        // dal formato di Apple (lunghezza davanti) a quello di Android (00 00 00 01 davanti)
        fun uscito(sb: CMSampleBufferRef) { if (finito) return; conti[6]++
            val at = CMSampleBufferGetSampleAttachmentsArray(sb, false); var key = true
            if (at != null && CFArrayGetCount(at) > 0) { val d: CFDictionaryRef? = CFArrayGetValueAtIndex(at, 0)?.reinterpret(); if (CFDictionaryContainsKey(d, kCMSampleAttachmentKey_NotSync)) key = CFDictionaryGetValue(d, kCMSampleAttachmentKey_NotSync) != kCFBooleanTrue?.reinterpret<COpaque>() }
            var mia: ByteArray? = null
            if (key) memScoped { val f = CMSampleBufferGetFormatDescription(sb); val o = java.io.ByteArrayOutputStream(); val p = alloc<CPointerVar<UByteVar>>(); val n = alloc<ULongVar>(); val q = alloc<ULongVar>()
                for (i in 0 until 2) if (CMVideoFormatDescriptionGetH264ParameterSetAtIndex(f, i.convert(), p.ptr, n.ptr, q.ptr, null) == 0) { o.write(inizio); o.write(p.value!!.readBytes(n.value.toInt())) }
                mia = o.toByteArray() }
            val bb = CMSampleBufferGetDataBuffer(sb) ?: return; val tot = CMBlockBufferGetDataLength(bb).toInt(); val a = ByteArray(tot); a.usePinned { CMBlockBufferCopyDataBytes(bb, 0u, tot.convert(), it.addressOf(0)) }
            var i = 0; while (i + 4 <= tot) { val n = ((a[i].toInt() and 255) shl 24) or ((a[i + 1].toInt() and 255) shl 16) or ((a[i + 2].toInt() and 255) shl 8) or (a[i + 3].toInt() and 255); a[i] = 0; a[i + 1] = 0; a[i + 2] = 0; a[i + 3] = 1; i += 4 + n; if (n < 0) return }
            val us = CMSampleBufferGetPresentationTimeStamp(sb).useContents { if (timescale == 1_000_000_000) value / 1000 else value * 1_000_000 / timescale }
            if (key) lu.con { if (ferme.size >= 2) ferme.removeAt(0); ferme.add(a.copyOf()); contaChiavi++ }; esce(a, us, key, mia) }
        override fun chiudi() {}
        companion object { private val inizio = byteArrayOf(0, 0, 0, 1); private val conta = kotlin.concurrent.AtomicInt(0) }
    }

    // ---- fotocamera
    override fun foto(): Foto = if (FotoFinta.serve) FotoFinta() else FotoVera()
    private class FotoVera : Foto {
        private val s = AVCaptureSession(); private val fila = dispatch_queue_create("pb.foto", null); private var d: AVCaptureDevice? = null; private val l = Monitor(); private var ult: Tex? = null; private var nuova: (() -> Unit)? = null; private val oss = ArrayList<Any>(); private var base = 1.0; private var chiusa = false
        private val orecchio = object : NSObject(), AVCaptureVideoDataOutputSampleBufferDelegateProtocol {
            @ObjCSignatureOverride override fun captureOutput(output: AVCaptureOutput, didOutputSampleBuffer: CMSampleBufferRef?, fromConnection: AVCaptureConnection) { autoreleasepool { val b = CMSampleBufferGetImageBuffer(didOutputSampleBuffer) ?: return@autoreleasepool; ultFoto = System.nanoTime(); val t = daPixel(b) ?: return@autoreleasepool; l.con { val v = ult; ult = t; v }?.molla(); Finestrella.immagine(didOutputSampleBuffer); nuova?.invoke() } } }
        override fun apri(davanti: Boolean, lungo: Int, fps: Int, pronta: (DatiFoto) -> Unit, persa: (Boolean) -> Unit, errore: (String) -> Unit, nuova: () -> Unit) { this.nuova = nuova; dispatch_async(fila) { autoreleasepool { try { if (!chiusa) avvia(davanti, lungo, fps, pronta, persa) } catch (e: Exception) { errore(e.message ?: "fotocamera") } } } }
        private fun avvia(davanti: Boolean, lungo: Int, fps: Int, pronta: (DatiFoto) -> Unit, persa: (Boolean) -> Unit) {
            val lato = if (davanti) AVCaptureDevicePositionFront else AVCaptureDevicePositionBack
            val tipi = if (davanti) listOf(AVCaptureDeviceTypeBuiltInWideAngleCamera) else listOf(AVCaptureDeviceTypeBuiltInTripleCamera, AVCaptureDeviceTypeBuiltInDualWideCamera, AVCaptureDeviceTypeBuiltInDualCamera, AVCaptureDeviceTypeBuiltInWideAngleCamera)
            val x = tipi.firstNotNullOfOrNull { AVCaptureDevice.defaultDeviceWithDeviceType(it!!, AVMediaTypeVideo, lato) } ?: throw IllegalStateException("fotocamera non trovata"); d = x
            val corto = lungo * 9 / 16
            // la misura giusta alla velocità giusta; se non c'è, la più vicina più grande
            class F(val f: AVCaptureDeviceFormat, val w: Int, val h: Int, val max: Double)
            val fs = x.formats.map { it as AVCaptureDeviceFormat }.map { f -> val (w, h) = CMVideoFormatDescriptionGetDimensions(f.formatDescription).useContents { width to height }; F(f, w, h, f.videoSupportedFrameRateRanges.maxOf { (it as AVFrameRateRange).maxFrameRate }) }.filter { it.w * 9 == it.h * 16 }
            val g = fs.filter { it.w >= lungo && it.max >= fps }.minWithOrNull(compareBy({ it.w }, { it.max })) ?: fs.filter { it.max >= fps }.maxByOrNull { it.w } ?: fs.maxByOrNull { it.w } ?: throw IllegalStateException("fotocamera senza formati")
            memScoped { val e = alloc<ObjCObjectVar<NSError?>>()
                val i = AVCaptureDeviceInput.deviceInputWithDevice(x, e.ptr) ?: throw IllegalStateException(e.value?.localizedDescription ?: "fotocamera")
                s.beginConfiguration(); s.automaticallyConfiguresApplicationAudioSession = false; if (s.canSetSessionPreset(AVCaptureSessionPresetInputPriority)) s.sessionPreset = AVCaptureSessionPresetInputPriority
                if (s.canAddInput(i)) s.addInput(i); val o = AVCaptureVideoDataOutput(); o.videoSettings = mapOf<Any?, Any?>(c(kCVPixelBufferPixelFormatTypeKey) to NSNumber(unsignedInt = kCVPixelFormatType_32BGRA), c(kCVPixelBufferMetalCompatibilityKey) to NSNumber(bool = true)); o.alwaysDiscardsLateVideoFrames = true; o.setSampleBufferDelegate(orecchio, fila); if (s.canAddOutput(o)) s.addOutput(o)
                o.connectionWithMediaType(AVMediaTypeVideo)?.let { k -> if (k.supportsVideoOrientation) k.videoOrientation = AVCaptureVideoOrientationPortrait; if (k.supportsVideoMirroring) { k.automaticallyAdjustsVideoMirroring = false; k.videoMirrored = davanti } }
                // con un'altra app davanti iOS la lascia accesa solo nelle app di videochiamata e con la finestrella aperta (da iOS 18)
                val resta = s.multitaskingCameraAccessSupported; if (resta) s.multitaskingCameraAccessEnabled = true
                s.commitConfiguration(); Finestrella.fotocamera(resta)
                if (x.lockForConfiguration(e.ptr)) { x.activeFormat = g.f; val t = CMTimeMake(1, minOf(fps, g.max.toInt())); x.activeVideoMinFrameDuration = t; x.activeVideoMaxFrameDuration = t; x.unlockForConfiguration() } }
            base = (x.virtualDeviceSwitchOverVideoZoomFactors.firstOrNull() as? NSNumber)?.doubleValue?.takeIf { x.deviceType != AVCaptureDeviceTypeBuiltInDualCamera } ?: 1.0
            val n = NSNotificationCenter.defaultCenter; oss.add(n.addObserverForName(AVCaptureSessionWasInterruptedNotification, s, null) { _ -> persa(true) }); oss.add(n.addObserverForName(AVCaptureSessionInterruptionEndedNotification, s, null) { _ -> persa(false) }); oss.add(n.addObserverForName(AVCaptureSessionRuntimeErrorNotification, s, null) { _ -> dispatch_async(fila) { if (!chiusa) s.startRunning() } })
            s.startRunning()
            pronta(DatiFoto(g.h, g.w, (1.0 / base).toFloat(), (minOf(x.activeFormat.videoMaxZoomFactor, 12.0 * base) / base).toFloat(), x.hasTorch, -12, 12, if (x.isFocusModeSupported(AVCaptureFocusModeLocked)) 10f else 0f))
        }
        override fun chiudi() { nuova = null; dispatch_async(fila) { chiusa = true; for (o in oss) NSNotificationCenter.defaultCenter.removeObserver(o); oss.clear(); if (s.running) s.stopRunning(); Finestrella.fotocamera(false); l.con { val v = ult; ult = null; v }?.molla() } }
        override fun immagine(): Any? = l.con { ult?.tieni() }?.let { usata(it) }
        override fun controlli(zoom: Float, torcia: Boolean, esposizione: Int, fuocoAuto: Boolean, fuoco: Float) { dispatch_async(fila) { autoreleasepool { val x = d ?: return@autoreleasepool; if (!x.lockForConfiguration(null)) return@autoreleasepool
            x.videoZoomFactor = (zoom * base).coerceIn(1.0, x.activeFormat.videoMaxZoomFactor)
            if (x.hasTorch && x.torchAvailable) x.torchMode = if (torcia) AVCaptureTorchModeOn else AVCaptureTorchModeOff
            x.setExposureTargetBias((esposizione / 6f).coerceIn(x.minExposureTargetBias, x.maxExposureTargetBias)) { _ -> }
            if (fuocoAuto) { if (x.isFocusModeSupported(AVCaptureFocusModeContinuousAutoFocus)) x.focusMode = AVCaptureFocusModeContinuousAutoFocus } else if (x.isFocusModeSupported(AVCaptureFocusModeLocked)) x.setFocusModeLockedWithLensPosition((1f - fuoco / 10f).coerceIn(0f, 1f)) { _ -> }
            x.unlockForConfiguration() } } }
    }

    // ---- SRT (libsrt, la stessa di Android)
    override fun srt(): PresaSrt = SrtIos()
    override val schermo: Schermo get() = SchermoIos

    // ---- pagine web nascoste (widget e overlay): si fotografano di continuo
    private val pagine = HashMap<android.webkit.WebView, Nascosta>()
    fun altro(n: String, a: Any?): Any? { when (n) {
        "pagina_nascosta" -> { val l = a as List<*>; val w = l[0] as android.webkit.WebView; pagine.remove(w)?.via(); pagine[w] = Nascosta(w, (l[1] as Surface).dati as SurfaceTexture, l[2] as Int, l[3] as Int).also { w.daFuori(it) } }
        "fotogramma_nero" -> (a as? Video)?.let { if (it.inizia(it.w, it.h)) it.fine(System.nanoTime()) } // «Solo microfono»: un'immagine ferma
        "pagina_nascosta_via" -> { val w = a as android.webkit.WebView; pagine.remove(w)?.via(); w.daFuori(null) }
    }; return null }
    private class Nascosta(private val w: android.webkit.WebView, private val st: SurfaceTexture, private val larga: Int, private val alta: Int) : Nativa {
        private val k = Ios.scala; private val aiuto = AiutoWeb(w); private val guscio = UIView(CGRectMake(0.0, 0.0, larga / k, alta / k)); private var v: WKWebView? = null; private var viva = true; private var prima = 0; private var ferme = 0 // pagina che non cambia: si fotografa più di rado
        private fun web(): WKWebView = v ?: WKWebView(guscio.bounds, configura(w, larga)).also { x -> v = x; x.navigationDelegate = aiuto; x.UIDelegate = aiuto; x.opaque = false; x.backgroundColor = UIColor.clearColor; x.scrollView.backgroundColor = UIColor.clearColor; x.scrollView.contentInsetAdjustmentBehavior = UIScrollViewContentInsetAdjustmentBehavior.UIScrollViewContentInsetAdjustmentNever; w.settings.userAgentString?.let { u -> x.customUserAgent = u }; guscio.userInteractionEnabled = false; guscio.addSubview(x); Ios.radice.view.insertSubview(guscio, 0); scatta() }
        private fun scatta() { if (!viva) return; val t0 = sistema.adesso(); val x = v ?: return
            if (dietro) { sistema.principale(500) { scatta() }; return }
            x.takeSnapshotWithConfiguration(WKSnapshotConfiguration().apply { snapshotWidth = NSNumber(double = larga / k); afterScreenUpdates = false }) { i, _ -> i?.CGImage?.let { copia(it) }; val d = sistema.adesso() - t0; sistema.principale(if (ferme > 20) maxOf(200L, d) else maxOf(8L, 66 - d, d)) { scatta() } } }
        private fun copia(i: CGImageRef) = autoreleasepool { val iw = larga; val ih = alta; val d = ByteArray(iw * ih * 4); d.usePinned { p -> val sp = CGColorSpaceCreateDeviceRGB(); val c = CGBitmapContextCreate(p.addressOf(0), iw.convert(), ih.convert(), 8u, (iw * 4).convert(), sp, CGImageAlphaInfo.kCGImageAlphaPremultipliedFirst.value or kCGBitmapByteOrder32Little); CGContextDrawImage(c, CGRectMake(0.0, 0.0, iw.toDouble(), ih.toDouble()), i); CGContextRelease(c); CGColorSpaceRelease(sp); val h = d.contentHashCode(); if (h == prima && ferme > 0) ferme++ else { ferme = if (h == prima) 1 else 0; prima = h; st.metti(daByte(iw, ih, p.addressOf(0), iw * 4)) } } }
        override fun posizione(l: Int, t: Int, w: Int, h: Int, alpha: Float, visibile: Boolean) {}
        override fun comando(nome: String, a: Any?, b: Any?): Any? { when (nome) {
            "apri" -> { val u = a as String; val n = NSURL.URLWithString(u) ?: return null; if (n.fileURL) web().loadFileURL(n, NSURL.fileURLWithPath(Ios.cartella("files"))) else web().loadRequest(NSURLRequest(n)) }
            "html" -> web().loadHTMLString(a as String, (b as? String)?.let { NSURL.URLWithString(it) })
            "js" -> { @Suppress("UNCHECKED_CAST") val f = b as? (String) -> Unit; web().evaluateJavaScript(a as String) { r, _ -> f?.invoke(when (r) { null -> "null"; is String -> org.json.JSONObject.quote(r); else -> r.toString() }) } }
            "ricarica" -> v?.reload(); "ferma" -> v?.stopLoading(); "vuota" -> v?.loadHTMLString("", null) }; return null }
        override fun via() { viva = false; v?.stopLoading(); v?.navigationDelegate = null; v?.UIDelegate = null; guscio.removeFromSuperview(); v = null }
    }

    override fun codAudio(frequenza: Int, canali: Int, bitrate: Int, pezzo: (ByteArray, Long) -> Unit): CodAudio = Aac(frequenza, canali, bitrate, pezzo)
    override fun microfono(naturale: Boolean, canali: Int): Micro? = Fonico.microfono(canali)
    override fun casse(frequenza: Int, canali: Int, chiamata: Boolean): Cassa? = Fonico.cassa(frequenza, canali)
}

// Fotocamera finta per il simulatore, che non ne ha una: strisce colorate che si muovono
class FotoFinta : Foto {
    private var viva = false; private var n = 0; private var t: Tex? = null; private val l = Monitor()
    override fun apri(davanti: Boolean, lungo: Int, fps: Int, pronta: (DatiFoto) -> Unit, persa: (Boolean) -> Unit, errore: (String) -> Unit, nuova: () -> Unit) { viva = true; passo(); pronta(DatiFoto(1080, 1920, if (davanti) 1f else 0.5f, 8f, !davanti, -12, 12, 10f)); Thread({ while (viva) { Thread.sleep(33); if (MotoreIos.dietro && !dietroViva) continue; MotoreIos.ultFoto = System.nanoTime(); autoreleasepool { passo() }; nuova() } }, "foto-finta").start() }
    // come quella vera ha pochi posti (12): se le immagini non tornano indietro subito resta senza
    private val pool: CVPixelBufferPoolRef by lazy { memScoped { val p = alloc<CVPixelBufferPoolRefVar>(); diz(c(kCVPixelBufferPixelFormatTypeKey) to NSNumber(unsignedInt = kCVPixelFormatType_32BGRA), c(kCVPixelBufferWidthKey) to NSNumber(int = W), c(kCVPixelBufferHeightKey) to NSNumber(int = H), c(kCVPixelBufferMetalCompatibilityKey) to NSNumber(bool = true), c(kCVPixelBufferIOSurfacePropertiesKey) to emptyMap<Any?, Any?>()) { a -> CVPixelBufferPoolCreate(null, null, a, p.ptr) }; p.value!! } }
    private fun passo() { n++; val b = memScoped { val p = alloc<CVPixelBufferRefVar>(); val e = diz(c(kCVPixelBufferPoolAllocationThresholdKey) to NSNumber(int = 12)) { a -> CVPixelBufferPoolCreatePixelBufferWithAuxAttributes(null, pool, a, p.ptr) }; if (e != kCVReturnSuccess) null else p.value }
        if (b == null) { senzaPosto++; return }; CVPixelBufferLockBaseAddress(b, 0u); val d = CVPixelBufferGetBaseAddress(b)!!.reinterpret<IntVar>(); val r = CVPixelBufferGetBytesPerRow(b).toInt() / 4
        for (y in 0 until H) for (x in 0 until W) d[y * r + x] = (255 shl 24) or ((if ((y + n) / 12 % 2 == 0) 90 else 60) shl 16) or ((40 + y) shl 8) or (60 + (x + n) % W * 2)
        CVPixelBufferUnlockBaseAddress(b, 0u); val k = MotoreIos.daPixel(b); if (dietroViva) allaFinestrella(b); CVPixelBufferRelease(b); l.con { val v = t; t = k; v }?.molla() }
    override fun chiudi() { viva = false; l.con { val v = t; t = null; v }?.molla() }
    override fun immagine(): Any? = l.con { t?.tieni() }?.let { MotoreIos.usata(it) }
    override fun controlli(zoom: Float, torcia: Boolean, esposizione: Int, fuocoAuto: Boolean, fuoco: Float) {}
    private fun allaFinestrella(b: CVPixelBufferRef) = memScoped { val f = alloc<CMVideoFormatDescriptionRefVar>(); if (CMVideoFormatDescriptionCreateForImageBuffer(null, b, f.ptr) != 0) return@memScoped; val t = alloc<CMSampleTimingInfo>(); CMTimeMake(1, 30).place(t.duration.ptr); CMClockGetTime(CMClockGetHostTimeClock()).place(t.presentationTimeStamp.ptr); kCMTimeInvalid.readValue().place(t.decodeTimeStamp.ptr)
        val s = alloc<CMSampleBufferRefVar>(); if (CMSampleBufferCreateReadyWithImageBuffer(null, b, f.value, t.ptr, s.ptr) == 0) { Finestrella.immagine(s.value); CFRelease(s.value) }; CFRelease(f.value) }
    companion object { val serve: Boolean by lazy { Prove.attive }; var dietroViva = false; var senzaPosto = 0; private const val W = 54; private const val H = 96 }
}
