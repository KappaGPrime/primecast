// Accensione dell'app su iPhone
@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
package pb.ios

import com.kappagprime.primebroadcaster.Avvio
import kotlinx.cinterop.*
import platform.Foundation.*
import platform.UIKit.*
import platform.darwin.NSObject
import pb.ponte.*

@ExportObjCClass("PbApp")
class PbDelegato @OverrideInit constructor() : UIResponder(), UIApplicationDelegateProtocol {
    companion object : UIResponderMeta(), UIApplicationDelegateProtocolMeta
    override fun application(application: UIApplication, didFinishLaunchingWithOptions: Map<Any?, *>?): Boolean {
        sistema = Ios; vettore = { _, l -> l.toTypedArray<Any>() }; Ios.prepara(); Prove.prepara(); accendiMotore(); AvvisoIos.pronto(); return true
    }
    override fun application(application: UIApplication, configurationForConnectingSceneSession: UISceneSession, options: UISceneConnectionOptions): UISceneConfiguration = UISceneConfiguration(name = "Default", sessionRole = configurationForConnectingSceneSession.role).apply { delegateClass = PbScena }
}
@ExportObjCClass("PbScena")
class PbScena @OverrideInit constructor() : UIResponder(), UIWindowSceneDelegateProtocol {
    companion object : UIResponderMeta(), UIWindowSceneDelegateProtocolMeta
    private var w: UIWindow? = null
    override fun window() = w
    override fun setWindow(window: UIWindow?) { w = window }
    override fun scene(scene: UIScene, willConnectToSession: UISceneSession, options: UISceneConnectionOptions) {
        ((options.valueForKey("URLContexts") as? Set<*>)?.firstOrNull() as? UIOpenURLContext)?.URL?.absoluteString?.let { Ios.link(it) }
        val r = Radice(null, null); Ios.radice = r; r.completa(); r.view.backgroundColor = UIColor.blackColor
        w = UIWindow(windowScene = scene as UIWindowScene).apply { overrideUserInterfaceStyle = UIUserInterfaceStyle.UIUserInterfaceStyleDark; rootViewController = r; makeKeyAndVisible() }
        Prove.parti()
    }
    private var fuori = false
    @ObjCSignatureOverride override fun sceneWillEnterForeground(scene: UIScene) { MotoreIos.davanti(); if (fuori) { fuori = false; Ios.prova { Avvio.davanti() }; for (x in android.view.Window.aperte) x.chiediBordi() } }
    @ObjCSignatureOverride override fun sceneDidEnterBackground(scene: UIScene) { fuori = true; MotoreIos.vaiDietro(); Ios.prova { Avvio.dietro() } }
    override fun scene(scene: UIScene, openURLContexts: Set<*>) { (openURLContexts.firstOrNull() as? UIOpenURLContext)?.URL?.absoluteString?.let { Ios.link(it) } }
}
fun accendiMotore() { motore = MotoreIos; Ios.motoreAltro = { n, a -> MotoreIos.altro(n, a) } }

fun main(args: Array<String>) { memScoped { val a = (arrayOf("pb") + args).map { it.cstr.ptr }.toCValues(); autoreleasepool { UIApplicationMain((args.size + 1), a, null, NSStringFromClass(PbDelegato)) } } }
