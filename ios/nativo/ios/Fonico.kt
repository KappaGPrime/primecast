// Audio su iPhone: microfono, casse e AAC
@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
package pb.ios

import kotlinx.cinterop.*
import platform.AVFAudio.*
import platform.AudioToolbox.*
import platform.CoreAudioTypes.*
import platform.Foundation.*
import pb.ponte.*

// Serbatoio di campioni: chi scrive non aspetta, chi legge sì
internal class Serbatoio(n: Int) { private val d = ShortArray(n); private var p = 0; private var c = 0; private val m = Monitor(); private var chiuso = false
    fun metti(b: ShortArray, n: Int) = m.con { for (i in 0 until n) { d[(p + c) % d.size] = b[i]; if (c < d.size) c++ else p = (p + 1) % d.size }; m.sveglia() }
    fun prendi(b: ByteArray, o: Int, n: Int, ms: Long): Int = m.con { val f = System.nanoTime() + ms * 1_000_000; val q = n / 2; while (c < q) { if (chiuso) return -1; val r = (f - System.nanoTime()) / 1_000_000; if (r <= 0) return 0; m.attendi(r) }; for (i in 0 until q) { val v = d[p].toInt(); p = (p + 1) % d.size; b[o + i * 2] = v.toByte(); b[o + i * 2 + 1] = (v shr 8).toByte() }; c -= q; q * 2 }
    fun svuota() = m.con { c = 0 }
    fun chiudi() = m.con { chiuso = true; m.sveglia() } }

// Le accensioni e gli spegnimenti del motore audio si fanno solo in «fila», uno alla volta e senza tenere serrature: il motore, mentre si ferma,
// aspetta che finiscano le funzioni che chiama lui (arriva, fine di un pezzo), e se quelle aspettassero una serratura presa da chi lo ferma l'app si bloccherebbe.
object Fonico {
    private val l = Monitor(); @kotlin.concurrent.Volatile private var mici: List<MicroIos> = emptyList(); @kotlin.concurrent.Volatile private var casse: List<CassaIos> = emptyList() // elenchi mai modificati: si sostituiscono
    @kotlin.concurrent.Volatile private var filtri = false; @kotlin.concurrent.Volatile private var sveglio = false; private var daFare = false
    private val fila = platform.darwin.dispatch_queue_create("pb.suono", null)
    private fun infila(ms: Long = 0, f: () -> Unit) { platform.darwin.dispatch_after(platform.darwin.dispatch_time(platform.darwin.DISPATCH_TIME_NOW, ms * 1_000_000), fila) { f() } }
    private fun cambia() { l.con { if (daFare) return; daFare = true }; infila { l.con { daFare = false }; rifai() } }
    // trasmissione in corso: l'audio resta acceso anche senza microfono, così iOS non addormenta l'app quando si passa a un gioco
    fun sveglio(si: Boolean) { l.con { if (sveglio == si) return; sveglio = si }; if (mici.isEmpty() && casse.isEmpty()) cambia() }
    fun microfono(canali: Int): Micro? = if (!Ios.concesso("RECORD_AUDIO")) null else MicroIos(canali)
    fun cassa(f: Int, c: Int): Cassa = CassaIos(f, c).also { l.con { casse = casse + it }; cambia() }
    // ---- da qui solo in «fila»
    @kotlin.concurrent.Volatile private var e: AVAudioEngine? = null; private var ascolta = false; private var oss = false
    // Un solo motore per microfono e casse: così l'eco delle casse si può togliere dalla voce
    private fun rifai(): Unit = autoreleasepool { val mm = mici; val cc = casse; val v = e; e = null
        v?.let { if (ascolta) it.inputNode.removeTapOnBus(0u); it.stop() }; ascolta = false
        if (mm.isEmpty() && cc.isEmpty() && !sveglio) return@autoreleasepool
        SuonoIos.modo(mm.isNotEmpty(), filtri); val x = AVAudioEngine()
        if (mm.isNotEmpty()) { val n = x.inputNode; if (filtri) memScoped { n.setVoiceProcessingEnabled(true, null) }
            val f = n.outputFormatForBus(0u); if (f.sampleRate > 0 && f.channelCount > 0u) { ascolta = true; n.installTapOnBus(0u, 960u, null) { b, _ -> if (b != null) arriva(b, b.format.sampleRate) } } else sistema.registro("W", "suono", "nessun microfono") }
        for (c in cc) { c.nodo = AVAudioPlayerNode(); x.attachNode(c.nodo); x.connect(c.nodo, x.mainMixerNode, c.formato) }
        if (cc.isEmpty()) x.mainMixerNode.outputVolume = 0f
        x.prepare(); val ok = memScoped { val r = alloc<ObjCObjectVar<NSError?>>(); x.startAndReturnError(r.ptr).also { if (!it) sistema.registro("W", "suono", r.value?.localizedDescription ?: "audio non partito") } }
        if (ok && x.running) for (c in cc) { c.nodo.volume = c.vol; c.riparti() }; e = x
        if (!oss) { oss = true; NSNotificationCenter.defaultCenter.addObserverForName(AVAudioEngineConfigurationChangeNotification, null, null) { _ -> infila(300) { if (e?.running == false) rifai() } }
            // telefonata o altra app che si prende l'audio: appena finisce si riparte
            for (n in listOf(AVAudioSessionInterruptionNotification, AVAudioSessionMediaServicesWereResetNotification)) NSNotificationCenter.defaultCenter.addObserverForName(n, null, null) { x -> val t = (x?.userInfo?.get(AVAudioSessionInterruptionTypeKey) as? NSNumber)?.intValue; if (t != 1) { sistema.registro("I", "suono", "audio di nuovo libero"); riprova(0) } } }
    }
    private fun riprova(n: Int) { infila(if (n == 0) 200 else 1500) { if ((mici.isNotEmpty() || casse.isNotEmpty() || sveglio) && e?.running != true) { rifai(); if (e?.running != true && n < 20) riprova(n + 1) } } }
    private var resto = 0.0; private var ultimo = 0f
    private fun arriva(b: AVAudioPCMBuffer, sr: Double) { val n = b.frameLength.toInt(); if (n == 0) return; val p = b.floatChannelData?.get(0) ?: return; val passo = sr / 48000.0
        val o = ShortArray((n / passo).toInt() + 2); var k = 0; var x = resto
        while (x < n && k < o.size) { val i = x.toInt(); val a = if (i == 0) ultimo else p[i - 1]; val v = if (passo == 1.0) p[i] else a + (p[i] - a) * (x - i).toFloat(); o[k++] = (v * 32767f).coerceIn(-32768f, 32767f).toInt().toShort(); x += passo }
        resto = x - n; ultimo = p[n - 1]; for (m in mici) m.arriva(o, k) }
    class MicroIos(override val canali: Int) : Micro { override val frequenza = 48000; private val s = Serbatoio(48000 * canali); private var acceso = false; @kotlin.concurrent.Volatile private var sentito = false
        override fun avvia() { l.con { if (acceso) return; acceso = true; mici = mici + this }; cambia() }
        internal fun arriva(b: ShortArray, n: Int) { sentito = true; if (canali == 1) s.metti(b, n) else { val d = ShortArray(n * 2); for (i in 0 until n) { d[i * 2] = b[i]; d[i * 2 + 1] = b[i] }; s.metti(d, n * 2) } }
        override fun leggi(b: ByteArray, o: Int, n: Int): Int = s.prendi(b, o, n, if (sentito) 200 else 3000) // il motore audio ci mette un attimo ad accendersi: come su Android la prima lettura aspetta
        override fun ferma() { val era = l.con { val a = acceso; acceso = false; mici = mici - this; a }; if (era) cambia(); s.chiudi() }
        override fun filtri(si: Boolean) { l.con { if (Fonico.filtri == si) return; Fonico.filtri = si }; if (acceso) cambia() } }
    // il nodo è nuovo per ogni motore: staccare quello in uso mentre qualcuno ci scrive farebbe chiudere l'app
    class CassaIos(private val f: Int, private val c: Int) : Cassa { @kotlin.concurrent.Volatile var nodo = AVAudioPlayerNode(); val formato = AVAudioFormat(standardFormatWithSampleRate = f.toDouble(), channels = c.convert()); var vol = 1f; private val m = Monitor(); private var dentro = 0; private var via = false
        fun riparti() { m.con { dentro = 0; m.sveglia() }; nodo.play() }
        override fun scrivi(b: ShortArray, o: Int, n: Int): Int = autoreleasepool { val q = n / c; if (q == 0 || via) return@autoreleasepool n
            m.con { val t = System.nanoTime() + 400_000_000L; while (dentro > f / 10 && !via) { val r = (t - System.nanoTime()) / 1_000_000; if (r <= 0) { dentro = 0; break }; m.attendi(r) } }
            if (e?.running != true) { Thread.sleep(q * 1000L / f); return@autoreleasepool n }
            val u = AVAudioPCMBuffer(pCMFormat = formato, frameCapacity = q.convert()); u.frameLength = q.convert(); for (k in 0 until c) { val p = u.floatChannelData!![k]!!; for (i in 0 until q) p[i] = b[o + i * c + k] / 32768f }
            m.con { dentro += q }; nodo.scheduleBuffer(u) { m.con { dentro = maxOf(0, dentro - q); m.sveglia() } }; n }
        override fun volume(v: Float) { vol = v; nodo.volume = v }
        override fun ferma() { if (via) return; via = true; m.con { m.sveglia() }; l.con { casse = casse - this }; cambia() } }
}

// AAC del sistema, 1024 campioni per volta
class Aac(private val f: Int, private val c: Int, private val bit: Int, private val pezzo: (ByteArray, Long) -> Unit) : CodAudio {
    private val l = Monitor(); private var conv: AudioConverterRef? = null; private val giro = 1024 * 2 * c; private val coda = ByteArray(giro * 64); private var n = 0; private var us0 = -1L; private var usciti = 0L
    internal val dati = nativeHeap.allocArray<ByteVar>(giro); internal var pronti = false; private val me = StableRef.create(this)
    init { memScoped { val i = alloc<AudioStreamBasicDescription>(); i.mSampleRate = f.toDouble(); i.mFormatID = kAudioFormatLinearPCM; i.mFormatFlags = kAudioFormatFlagIsSignedInteger or kAudioFormatFlagIsPacked; i.mBitsPerChannel = 16u; i.mChannelsPerFrame = c.convert(); i.mFramesPerPacket = 1u; i.mBytesPerFrame = (2 * c).convert(); i.mBytesPerPacket = (2 * c).convert()
        val o = alloc<AudioStreamBasicDescription>(); o.mSampleRate = f.toDouble(); o.mFormatID = kAudioFormatMPEG4AAC; o.mFramesPerPacket = 1024u; o.mChannelsPerFrame = c.convert()
        val r = alloc<AudioConverterRefVar>(); val e = AudioConverterNew(i.ptr, o.ptr, r.ptr); if (e != 0) throw IllegalStateException("audio AAC: $e"); conv = r.value
        val b = alloc<UIntVar>(); b.value = bit.convert(); AudioConverterSetProperty(conv, kAudioConverterEncodeBitRate, 4u, b.ptr) } }
    override fun dai(pcm: ByteArray, us: Long) { l.con { if (conv == null) return; val attesi = if (us0 < 0) us else us0 + (usciti * 1024 + n / (2 * c)) * 1_000_000 / f
        if (us0 < 0 || kotlin.math.abs(attesi - us) > 100_000) { us0 = us - n / (2 * c) * 1_000_000L / f; usciti = 0 }
        var p = 0; while (p < pcm.size) { val q = minOf(pcm.size - p, coda.size - n); pcm.copyInto(coda, n, p, p + q); n += q; p += q; while (n >= giro) { uno(); coda.copyInto(coda, 0, giro, n); n -= giro } } } }
    private fun uno() = memScoped { coda.usePinned { platform.posix.memcpy(dati, it.addressOf(0), giro.convert()) }; pronti = true
        val b = ByteArray(2048 * c); val np = alloc<UIntVar>(); np.value = 1u; val al = alloc<AudioBufferList>(); al.mNumberBuffers = 1u
        val t = us0 + usciti * 1024 * 1_000_000 / f; usciti++
        b.usePinned { q -> al.mBuffers[0].mNumberChannels = c.convert(); al.mBuffers[0].mDataByteSize = b.size.convert(); al.mBuffers[0].mData = q.addressOf(0); val d = alloc<AudioStreamPacketDescription>()
            val e = AudioConverterFillComplexBuffer(conv, staticCFunction { _, quanti, lista, _, rif -> val a = rif!!.asStableRef<Aac>().get(); if (!a.pronti) { quanti!!.pointed.value = 0u; 1 } else { a.pronti = false; quanti!!.pointed.value = 1024u; val x = lista!!.pointed.mBuffers[0]; x.mData = a.dati; x.mDataByteSize = (1024 * 2 * a.c).convert(); x.mNumberChannels = a.c.convert(); 0 } }, me.asCPointer(), np.ptr, al.ptr, d.ptr)
            if ((e == 0 || e == 1) && np.value > 0u) pezzo(b.copyOf(al.mBuffers[0].mDataByteSize.toInt()), t) } }
    override fun ferma() { l.con { conv?.let { AudioConverterDispose(it) }; if (conv != null) { nativeHeap.free(dati); me.dispose() }; conv = null } }
}
