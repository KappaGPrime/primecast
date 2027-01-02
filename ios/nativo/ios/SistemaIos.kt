// Tutto quello che l'app chiede al sistema, fatto con le funzioni dell'iPhone
@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
package pb.ios

import android.app.Activity
import android.view.MotionEvent
import android.view.Window
import com.kappagprime.primebroadcaster.Avvio
import kotlinx.cinterop.*
import platform.AVFAudio.*
import platform.AVFoundation.*
import platform.AuthenticationServices.*
import platform.CoreGraphics.*
import platform.CoreLocation.*
import platform.Foundation.*
import platform.Network.*
import platform.PhotosUI.*
import platform.UIKit.*
import platform.UserNotifications.*
import platform.WebKit.*
import platform.darwin.*
import platform.objc.sel_registerName
import platform.posix.*
import pb.ponte.*

@ExportObjCClass("PbRadice")
class Radice @OverrideInit constructor(nibName: String?, bundle: NSBundle?) : UIViewController(nibName, bundle) {
    var maschera: UIInterfaceOrientationMask = UIInterfaceOrientationMaskAllButUpsideDown; var nascoste = false
    override fun prefersStatusBarHidden() = nascoste
    override fun preferredStatusBarStyle() = UIStatusBarStyleLightContent
    override fun viewDidLayoutSubviews() { super.viewDidLayoutSubviews(); Ios.misura() }
    // queste domande di iOS non si possono riscrivere da Kotlin: si aggiungono alla classe quando parte l'app
    fun completa() { val c = platform.objc.object_getClass(this)
        platform.objc.class_addMethod(c, sel_registerName("supportedInterfaceOrientations"), staticCFunction<COpaquePointer?, COpaquePointer?, ULong> { _, _ -> Ios.radice.maschera }.reinterpret(), "Q@:")
        platform.objc.class_addMethod(c, sel_registerName("prefersHomeIndicatorAutoHidden"), staticCFunction<COpaquePointer?, COpaquePointer?, Boolean> { _, _ -> Ios.radice.nascoste }.reinterpret(), "B@:")
        platform.objc.class_addMethod(c, sel_registerName("viewSafeAreaInsetsDidChange"), staticCFunction<COpaquePointer?, COpaquePointer?, Unit> { _, _ -> Ios.misura() }.reinterpret(), "v@:") }
}

object Ios : Sistema {
    lateinit var radice: Radice
    val scala: Double by lazy { UIScreen.mainScreen.scale }
    override val grafica get() = GraficaIos
    override val rete get() = ReteIos
    override val density get() = scala.toFloat()
    override var larghezza = 0; private set
    override var altezza = 0; private set
    override var bordi = IntArray(4); private set
    var bordiFinti: IntArray? = null // solo per i confronti con le foto di Android
    override val lingua get() = java.util.Locale.getDefault().language
    private var acceso = false

    fun prova(f: () -> Unit) { try { f() } catch (e: Throwable) { registro("E", "errore", e.stackTraceToString()); Thread.getDefaultUncaughtExceptionHandler()?.uncaughtException(Thread.currentThread(), e) } }

    // misure dello schermo: alla prima volta parte l'app, poi a ogni rotazione la schermata si rifà (come su Android)
    fun misura() {
        val v = radice.view; var w = 0; var h = 0; v.bounds.useContents { w = (size.width * scala + 0.5).toInt(); h = (size.height * scala + 0.5).toInt() }
        val b = bordiFinti ?: v.safeAreaInsets.useContents { intArrayOf((left * scala + 0.5).toInt(), (top * scala + 0.5).toInt(), (right * scala + 0.5).toInt(), (bottom * scala + 0.5).toInt()) }
        if (w <= 0 || h <= 0) return
        val girata = w != larghezza || h != altezza; val nuovi = !b.contentEquals(bordi); larghezza = w; altezza = h; bordi = b
        if (!acceso) { acceso = true; prova { Avvio.accendi(primoLink) }; primoLink = null }
        else if (girata) prova { Avvio.rifai() } else if (nuovi) for (x in Window.aperte) x.chiediBordi()
    }
    var primoLink: String? = null
    fun link(u: String) { if (!acceso) primoLink = u else prova { Avvio.link(u) } }

    fun tocco(w: Window, e: MotionEvent) = prova { if (w.principale) Activity.davanti?.dispatchTouchEvent(e) else w.tocco(e) }

    override fun risorsa(nome: String): ByteArray? { val f = java.io.File(NSBundle.mainBundle.resourcePath!! + "/pb/" + nome); return if (f.isFile) f.readBytes() else null }
    override fun elenco(cartella: String): List<String> = java.io.File(NSBundle.mainBundle.resourcePath!! + "/pb/" + cartella).list()?.sorted() ?: emptyList()

    private class Impegno(var f: (() -> Unit)?)
    override fun principale(dopoMs: Long, f: () -> Unit): Any { val i = Impegno(f); val b = { val g = i.f; i.f = null; if (g != null) prova(g) }; if (dopoMs <= 0) dispatch_async(dispatch_get_main_queue(), b) else dispatch_after(dispatch_time(DISPATCH_TIME_NOW, dopoMs * 1_000_000), dispatch_get_main_queue(), b); return i }
    override fun annulla(x: Any) { (x as Impegno).f = null }
    override fun sulPrincipale() = NSThread.isMainThread
    override fun adesso() = System.nanoTime() / 1_000_000
    override fun apri(radice: Window): Finestra = FinestraIos(radice)

    private val casa: String by lazy { (NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true).first() as String).also { java.io.File(it).mkdirs() } }
    override fun leggi(archivio: String) = java.io.File("$casa/prefs/$archivio.json").let { if (it.isFile) it.readText() else null }
    override fun scrivi(archivio: String, testo: String) { val d = java.io.File("$casa/prefs"); d.mkdirs(); val t = java.io.File(d, "$archivio.tmp"); t.writeText(testo); t.renameTo(java.io.File(d, "$archivio.json")) }
    override fun registro(livello: String, tag: String, testo: String) { if (livello == "V" || livello == "D") return; platform.Foundation.NSLog("%@", "PB $livello/$tag: ${testo.take(4000)}".replace("%", "%%") as NSString); diario?.appendText("$livello/$tag: $testo\n") }
    var diario: java.io.File? = null

    // ---- link: gli accessi (Twitch, Kick, YouTube) si aprono nella finestra sicura di iOS e tornano da soli nell'app
    private var accesso: ASWebAuthenticationSession? = null
    private class Posto : NSObject(), ASWebAuthenticationPresentationContextProvidingProtocol { override fun presentationAnchorForWebAuthenticationSession(session: ASWebAuthenticationSession): ASPresentationAnchor = radice.view.window!! }
    private val posto = Posto()
    override fun apriLink(url: String): Boolean {
        val u = NSURL.URLWithString(url) ?: return false
        if ("com.kappagprime.primebroadcaster" in url && url.startsWith("http")) {
            accesso?.cancel()
            accesso = ASWebAuthenticationSession(u, "com.kappagprime.primebroadcaster") { r, _ -> dispatch_async(dispatch_get_main_queue()) { accesso = null; r?.absoluteString?.let { link(it) } } }.apply { presentationContextProvider = posto; prefersEphemeralWebBrowserSession = false; start() }
            return true
        }
        UIApplication.sharedApplication.openURL(u, emptyMap<Any?, Any?>(), null); return true
    }
    override fun copia(testo: String) { UIPasteboard.generalPasteboard.string = testo }
    override fun appunti() = UIPasteboard.generalPasteboard.string ?: ""
    override fun vibra(forte: Boolean) { UIImpactFeedbackGenerator(if (forte) UIImpactFeedbackStyle.UIImpactFeedbackStyleMedium else UIImpactFeedbackStyle.UIImpactFeedbackStyleLight).impactOccurred() }
    override fun tastieraVia() { radice.view.endEditing(true) }
    override fun cartella(nome: String) = (if (nome == "cache") (NSSearchPathForDirectoriesInDomains(NSCachesDirectory, NSUserDomainMask, true).first() as String) + "/pb" else "$casa/$nome").also { java.io.File(it).mkdirs() }

    // ---- permessi
    private val luogo by lazy { CLLocationManager() }
    override fun concesso(permesso: String): Boolean = when (permesso.substringAfterLast('.')) {
        "CAMERA" -> AVCaptureDevice.authorizationStatusForMediaType(AVMediaTypeVideo) == AVAuthorizationStatusAuthorized
        "RECORD_AUDIO" -> AVCaptureDevice.authorizationStatusForMediaType(AVMediaTypeAudio) == AVAuthorizationStatusAuthorized
        "ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION" -> luogo.authorizationStatus.let { it == kCLAuthorizationStatusAuthorizedWhenInUse || it == kCLAuthorizationStatusAuthorizedAlways }
        else -> true }
    private class AscoltaLuogo : NSObject(), CLLocationManagerDelegateProtocol { var permesso: (() -> Unit)? = null; var velocita: ((Float) -> Unit)? = null
        override fun locationManagerDidChangeAuthorization(manager: CLLocationManager) { if (manager.authorizationStatus != kCLAuthorizationStatusNotDetermined) { permesso?.invoke(); permesso = null } }
        override fun locationManager(manager: CLLocationManager, didUpdateLocations: List<*>) { (didUpdateLocations.lastOrNull() as? CLLocation)?.let { velocita?.invoke(it.speed.toFloat()) } }
        override fun locationManager(manager: CLLocationManager, didFailWithError: NSError) {} }
    private val ascoltaLuogo = AscoltaLuogo()
    override fun chiedi(permessi: List<String>, fatto: (Map<String, Boolean>) -> Unit) {
        val r = LinkedHashMap<String, Boolean>()
        fun poi(i: Int) { if (i == permessi.size) { principale(0) { fatto(r) }; return }; val p = permessi[i]
            fun ok(si: Boolean) { principale(0) { r[p] = si; poi(i + 1) } }
            when (p.substringAfterLast('.')) {
                "CAMERA" -> AVCaptureDevice.requestAccessForMediaType(AVMediaTypeVideo) { ok(it) }
                "RECORD_AUDIO" -> AVCaptureDevice.requestAccessForMediaType(AVMediaTypeAudio) { ok(it) }
                "ACCESS_FINE_LOCATION" -> if (luogo.authorizationStatus != kCLAuthorizationStatusNotDetermined) ok(concesso(p)) else { ascoltaLuogo.permesso = { ok(concesso(p)) }; luogo.delegate = ascoltaLuogo; luogo.requestWhenInUseAuthorization() }
                else -> ok(true) } }
        poi(0)
    }

    private class Scelta(val fatto: (ByteArray?, String) -> Unit) : NSObject(), PHPickerViewControllerDelegateProtocol {
        override fun picker(picker: PHPickerViewController, didFinishPicking: List<*>) { picker.dismissViewControllerAnimated(true, null); scelta = null
            val p = (didFinishPicking.firstOrNull() as? PHPickerResult)?.itemProvider; if (p == null) { fatto(null, ""); return }
            val tipi = p.registeredTypeIdentifiers.map { it.toString() }; val t = tipi.firstOrNull { it == "com.compuserve.gif" } ?: tipi.firstOrNull { it == "public.png" } ?: tipi.firstOrNull { it == "public.jpeg" } ?: tipi.firstOrNull { "mpeg" in it || "movie" in it || "quicktime" in it } ?: "public.image"
            val n = when { "gif" in t -> "image/gif"; "png" in t -> "image/png"; "mpeg" in t || "movie" in t || "quicktime" in t -> "video/mp4"; else -> "image/jpeg" }
            p.loadDataRepresentationForTypeIdentifier(t) { d, _ -> var b = d?.byte(); if (b != null && n == "image/jpeg" && t != "public.jpeg") b = UIImage.imageWithData(d!!)?.let { UIImageJPEGRepresentation(it, 0.92) }?.byte(); principale(0) { fatto(b, n) } } } }
    private var scelta: Scelta? = null
    override fun scegliImmagine(video: Boolean, fatto: (ByteArray?, String) -> Unit) { val c = PHPickerConfiguration(); c.selectionLimit = 1; c.filter = if (video) PHPickerFilter.videosFilter else PHPickerFilter.imagesFilter; val p = PHPickerViewController(c); scelta = Scelta(fatto); p.delegate = scelta; radice.presentViewController(p, true, null) }

    override fun gira(orientamento: Int) {
        val m = when (orientamento) { 1, 7, 12 -> UIInterfaceOrientationMaskPortrait; 9 -> UIInterfaceOrientationMaskPortrait; 0, 6, 11 -> UIInterfaceOrientationMaskLandscape; 8 -> UIInterfaceOrientationMaskLandscapeLeft
            5, 14 -> when (radice.view.window?.windowScene?.interfaceOrientation) { UIInterfaceOrientationLandscapeLeft -> UIInterfaceOrientationMaskLandscapeLeft; UIInterfaceOrientationLandscapeRight -> UIInterfaceOrientationMaskLandscapeRight; else -> UIInterfaceOrientationMaskPortrait }
            else -> UIInterfaceOrientationMaskAllButUpsideDown }
        if (radice.maschera == m) return; radice.maschera = m; radice.setNeedsUpdateOfSupportedInterfaceOrientations()
        radice.view.window?.windowScene?.requestGeometryUpdateWithPreferences(UIWindowSceneGeometryPreferencesIOS(interfaceOrientations = m)) { e -> registro("W", "gira", e?.localizedDescription ?: "") }
    }
    override fun schermoAcceso(si: Boolean) { UIApplication.sharedApplication.idleTimerDisabled = si }
    override fun barreNascoste(si: Boolean) { radice.nascoste = si; radice.setNeedsStatusBarAppearanceUpdate(); radice.setNeedsUpdateOfHomeIndicatorAutoHidden() }

    // ---- il resto
    private val filoRete by lazy { dispatch_queue_create("pb.rete", null) }
    @kotlin.concurrent.Volatile private var tipoRete = "wifi"; private var seguiRete: ((Boolean) -> Unit)? = null
    private val guardia by lazy { nw_path_monitor_create().also { m -> nw_path_monitor_set_queue(m, filoRete); nw_path_monitor_set_update_handler(m) { p -> val ok = nw_path_get_status(p) == nw_path_status_satisfied; tipoRete = if (!ok) "no" else if (nw_path_uses_interface_type(p, nw_interface_type_wired)) "cavo" else if (nw_path_uses_interface_type(p, nw_interface_type_wifi)) "wifi" else if (nw_path_uses_interface_type(p, nw_interface_type_cellular)) "cell" else "wifi"; principale(0) { seguiRete?.invoke(ok) } }; nw_path_monitor_start(m) } }
    private fun retePrecisa(tipo: Int, f: (String, Boolean) -> Unit): Any {
        val t = when (tipo) { 0 -> nw_interface_type_cellular; 1 -> nw_interface_type_wifi; else -> nw_interface_type_wired }; val m = nw_path_monitor_create_with_type(t)!!; var era: String? = null
        nw_path_monitor_set_queue(m, filoRete); nw_path_monitor_set_update_handler(m) { p -> var n: String? = null; if (nw_path_get_status(p) == nw_path_status_satisfied) nw_path_enumerate_interfaces(p) { i -> if (n == null && nw_interface_get_type(i) == t) n = nw_interface_get_name(i)?.toKString(); true }
            val prima = era; if (n != prima) { era = n; prima?.let { f(it, false) }; n?.let { f(it, true) } } }; nw_path_monitor_start(m); return m }
    private val osserva = ArrayList<Any>(); private var orienta: ((Int) -> Unit)? = null; private var uscite: (() -> Unit)? = null
    private fun avviso(n: String, f: () -> Unit) { osserva.add(NSNotificationCenter.defaultCenter.addObserverForName(n, null, NSOperationQueue.mainQueue) { _ -> prova(f) }) }
    fun prepara() {
        signal(SIGPIPE, SIG_IGN); UIDevice.currentDevice.batteryMonitoringEnabled = true; guardia
        avviso(UIDeviceOrientationDidChangeNotification!!) { val g = when (UIDevice.currentDevice.orientation) { UIDeviceOrientation.UIDeviceOrientationPortrait -> 0; UIDeviceOrientation.UIDeviceOrientationLandscapeLeft -> 270; UIDeviceOrientation.UIDeviceOrientationLandscapeRight -> 90; UIDeviceOrientation.UIDeviceOrientationPortraitUpsideDown -> 180; else -> -1 }; if (g >= 0) orienta?.invoke(g) }
        avviso(AVAudioSessionRouteChangeNotification!!) { uscite?.invoke() }
        osserva.add(NSNotificationCenter.defaultCenter.addObserverForName(UIKeyboardWillChangeFrameNotification, null, NSOperationQueue.mainQueue) { n -> prova { tastiera(n!!.userInfo!!) } })
    }
    private fun tastiera(i: Map<Any?, *>) {
        val r = (i[UIKeyboardFrameEndUserInfoKey] as NSValue).CGRectValue(); val q = radice.view.convertRect(r, fromView = null); val alta = q.useContents { maxOf(0.0, altezza / scala - origin.y) }; val h = (alta * scala).toInt(); val ms = ((i[UIKeyboardAnimationDurationUserInfoKey] as? NSNumber)?.doubleValue ?: 0.25) * 1000
        val su = Window.aperte.lastOrNull { !it.avviso }
        for (w in Window.aperte.toList()) { val x = if (w === su) h else 0; if (w.tastiera != x) w.tastieraAlta(x, ms.toLong()) }
    }
    private val modello by lazy { memScoped { val u = alloc<utsname>(); uname(u.ptr); u.machine.toKString() }.let { if (it == "arm64" || it == "x86_64") "iPhone" else it } }
    @Suppress("UNCHECKED_CAST")
    override fun altro(nome: String, a: Any?): Any? { when (nome) {
        "nome" -> return UIDevice.currentDevice.name; "modello" -> return modello; "versione" -> return UIDevice.currentDevice.systemVersion; "id" -> return UIDevice.currentDevice.identifierForVendor?.UUIDString
        "batteria" -> return UIDevice.currentDevice.batteryLevel.let { if (it < 0) 100 else (it * 100 + 0.5f).toInt() }; "carica" -> return UIDevice.currentDevice.batteryState.let { it == UIDeviceBatteryState.UIDeviceBatteryStateCharging || it == UIDeviceBatteryState.UIDeviceBatteryStateFull }
        "calore" -> return when (NSProcessInfo.processInfo.thermalState) { NSProcessInfoThermalState.NSProcessInfoThermalStateNominal -> 0; NSProcessInfoThermalState.NSProcessInfoThermalStateFair -> 1; NSProcessInfoThermalState.NSProcessInfoThermalStateSerious -> 3; else -> 4 }
        "spazio" -> return (NSFileManager.defaultManager.attributesOfFileSystemForPath(casa, null)?.get(NSFileSystemFreeSize) as? NSNumber)?.longLongValue ?: 0L
        "rete" -> { guardia; return tipoRete }; "segui_rete" -> { seguiRete = a as? (Boolean) -> Unit; guardia }
        "rete_precisa" -> { val l = a as List<Any>; return retePrecisa(l[0] as Int, l[1] as (String, Boolean) -> Unit) }; "rete_precisa_via" -> nw_path_monitor_cancel(a as nw_path_monitor_t)
        "lega" -> { val l = a as List<Any>; val s = l[0] as java.net.DatagramSocket; memScoped { val x = alloc<UIntVar>(); x.value = if_nametoindex(l[1] as String); setsockopt(s.fd, IPPROTO_IPV6, IPV6_BOUND_IF, x.ptr, 4u); setsockopt(s.fd, IPPROTO_IP, IP_BOUND_IF, x.ptr, 4u) } }
        "orienta" -> { orienta = a as? (Int) -> Unit; if (a != null) UIDevice.currentDevice.beginGeneratingDeviceOrientationNotifications() else UIDevice.currentDevice.endGeneratingDeviceOrientationNotifications() }
        "ricrea" -> principale(0) { Avvio.rifai() }
        "posizione" -> { ascoltaLuogo.velocita = a as? (Float) -> Unit; luogo.delegate = ascoltaLuogo; if (a != null) { luogo.desiredAccuracy = kCLLocationAccuracyBestForNavigation; luogo.startUpdatingLocation() } else luogo.stopUpdatingLocation() }
        "voci" -> return VoceIos.voci(); "voce" -> VoceIos.di(a as Map<String, Any?>); "voce_ferma" -> VoceIos.ferma(); "voce_parla" -> return VoceIos.parla()
        "uscite" -> return SuonoIos.uscite(); "uscita" -> SuonoIos.uscita(a as Int); "segui_uscite" -> uscite = a as? () -> Unit
        "cookie_via" -> WKWebsiteDataStore.defaultDataStore().let { s -> s.removeDataOfTypes(WKWebsiteDataStore.allWebsiteDataTypes(), NSDate.dateWithTimeIntervalSince1970(0.0)) {} }
        "sfondo" -> SuonoIos.sfondo(a == true)
        "avviso" -> { val l = a as List<*>; @Suppress("UNCHECKED_CAST") AvvisoIos.mostra(l[1] as String, l[2] as String, l[3] as String?, l[4] as (() -> Unit)?) }; "avviso_via" -> AvvisoIos.via()
        else -> return motoreAltro?.invoke(nome, a)
    }; return null }
    var motoreAltro: ((String, Any?) -> Any?)? = null
}

// Avviso fisso «sei in diretta»: sta in un pezzo a parte (scritto in Swift, come vuole iOS)
object AvvisoIos {
    internal val libro: COpaquePointer? by lazy { dlopen(NSBundle.mainBundle.privateFrameworksPath + "/PbAttivita.framework/PbAttivita", RTLD_NOW).also { if (it == null) sistema.registro("W", "avviso", dlerror()?.toKString() ?: "manca") } }
    private val f by lazy { libro?.let { dlsym(it, "pb_avviso") }?.reinterpret<CFunction<(CPointer<kotlinx.cinterop.ByteVar>?, CPointer<kotlinx.cinterop.ByteVar>?, CPointer<kotlinx.cinterop.ByteVar>?) -> Unit>>() }
    private var tasto: (() -> Unit)? = null
    // il tasto dell'avviso («Termina la diretta», «Ferma») chiede conferma lì stesso, poi fa quello che fa la notifica di Android
    fun mostra(titolo: String, testo: String, nome: String?, azione: (() -> Unit)?) { tasto = azione; memScoped { val g = f; if (g != null) g(titolo.cstr.ptr, testo.cstr.ptr, nome?.cstr?.ptr) } }
    fun via() { tasto = null; val g = f; if (g != null) g(null, null, null) }
    fun pronto() { val g = libro?.let { dlsym(it, "pb_avviso_tasto") }?.reinterpret<CFunction<(CPointer<CFunction<() -> Unit>>) -> Unit>>(); if (g != null) g(staticCFunction<Unit> { premuto() }); via() } // «via»: eventuale avviso rimasto da un'app chiusa male
    private fun premuto() { sistema.principale(0) { val t = tasto; sistema.registro("I", "avviso", "tasto premuto"); t?.invoke() } }
}
