package android.app

import android.content.*
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.*
import pb.ponte.sistema

open class Application : ContextWrapper(null) {
    open fun onCreate() {}
    override val applicationContext: Context get() = this
    interface ActivityLifecycleCallbacks { fun onActivityCreated(a: Activity, b: Bundle?); fun onActivityStarted(a: Activity); fun onActivityResumed(a: Activity); fun onActivityPaused(a: Activity); fun onActivityStopped(a: Activity); fun onActivitySaveInstanceState(a: Activity, b: Bundle); fun onActivityDestroyed(a: Activity) }
    fun registerActivityLifecycleCallbacks(c: ActivityLifecycleCallbacks) { cicli.add(c) }
    internal val cicli = ArrayList<ActivityLifecycleCallbacks>()
    companion object { lateinit var unica: Application }
}

open class Activity : ContextWrapper(null) {
    val display: Display? get() = Display()
    companion object { const val MODE_PRIVATE = 0; const val RESULT_OK = -1; const val RESULT_CANCELED = 0
        var davanti: Activity? = null }
    val window: Window = Window(this, true)
    var intent = Intent()
    var isFinishing = false; var isDestroyed = false
    var isChangingConfigurations = false
    val layoutInflater get() = LayoutInflater(this)
    val windowManager = WindowManager()
    val application: Application get() = Application.unica
    var requestedOrientation: Int = -1
        set(v) { if (field != v) { field = v; sistema.gira(v) } }
    open fun onCreate(b: Bundle?) {}
    open fun onStart() {}
    open fun onResume() {}
    open fun onPause() {}
    open fun onStop() {}
    open fun onDestroy() {}
    open fun onNewIntent(i: Intent) {}
    open fun onRestoreInstanceState(b: Bundle) {}
    open fun onSaveInstanceState(b: Bundle) {}
    open fun onWindowFocusChanged(f: Boolean) {}
    open fun onConfigurationChanged(c: android.content.res.Configuration) {}
    open fun onUserLeaveHint() {}
    open fun onBackPressed() {}
    open fun dispatchTouchEvent(e: MotionEvent): Boolean = window.tocco(e)
    fun setContentView(id: Int) { window.metti(layoutInflater.inflate(id, null)) }
    fun setContentView(v: View) { window.metti(v) }
    fun <T : View?> findViewById(id: Int): T = window.decorView.findViewById(id)
    fun runOnUiThread(r: Runnable) { if (sistema.sulPrincipale()) r.run() else sistema.principale(0) { r.run() } }
    fun finish() { isFinishing = true }
    fun recreate() { sistema.altro("ricrea") }
    fun getPreferences(m: Int) = getSharedPreferences("MainActivity", m)
    fun requestPermissions(p: Array<String>, c: Int) { sistema.chiedi(p.toList()) { m -> onRequestPermissionsResult(c, p, IntArray(p.size) { if (m[p[it]] == true) 0 else -1 }) } }
    open fun onRequestPermissionsResult(c: Int, p: Array<String>, r: IntArray) {}
    fun shouldShowRequestPermissionRationale(p: String) = false
    fun setTurnScreenOn(b: Boolean) {}
    fun setShowWhenLocked(b: Boolean) {}
    val isInPictureInPictureMode = false
}

abstract class Service : ContextWrapper(null) {
    companion object { const val START_NOT_STICKY = 2; const val START_STICKY = 1; const val STOP_FOREGROUND_REMOVE = 1
        private val vivi = HashMap<Class<*>, Service>()
        val fabbriche = HashMap<Class<*>, () -> Service>()
        // come su Android partono un attimo dopo la richiesta: l'avviso della diretta prende il titolo giusto
        fun avvia(i: Intent) { sistema.principale(0) { parti(i) } }
        private fun parti(i: Intent) { val k = i.classe!!; val s = vivi[k] ?: (fabbriche[k] ?: throw IllegalStateException("servizio sconosciuto"))().also { vivi[k] = it; it.onCreate() }; s.onStartCommand(i, 0, 1) }
        fun fermaDopo(k: Class<*>) { sistema.principale(0) { ferma(k) } }
        fun ferma(k: Class<*>) { vivi.remove(k)?.let { s -> s.onDestroy(); s.spenta() } } }
    private var avviso = 0
    private fun spenta() { if (avviso != 0) { sistema.altro("avviso_via", avviso); avviso = 0; sistema.altro("sfondo", false) } }
    open fun onCreate() {}
    open fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY
    open fun onDestroy() {}
    abstract fun onBind(intent: Intent?): android.os.IBinder?
    open fun onTaskRemoved(i: Intent?) {}
    fun stopSelf() { vivi.entries.firstOrNull { it.value === this }?.let { ferma(it.key) } }
    fun startForeground(id: Int, n: Notification, t: Int = 0) { avviso = id; sistema.altro("sfondo", true); sistema.altro("avviso", n.perAvviso(id)) }
    fun stopForeground(f: Int) { spenta() }
}

class Notification(val titolo: String = "", val testo: String = "", private val tasto: Action? = null) { internal fun perAvviso(id: Int): List<Any?> = listOf(id, titolo, testo, tasto?.nome, tasto?.p?.let { p -> { p.manda() } })
    class Builder(c: Context, canale: String) { private var ultimo: Action? = null; private var a = ""; private var b = ""; fun setContentTitle(s: CharSequence?): Builder { a = s?.toString() ?: ""; return this }; fun setContentText(s: CharSequence?): Builder { b = s?.toString() ?: ""; return this }; fun setSmallIcon(i: Int) = this; fun setOngoing(b: Boolean) = this; fun setContentIntent(p: PendingIntent?) = this
    fun addAction(a: Action): Builder { ultimo = a; return this }; // su iPhone c'è posto per un tasto: l'ultimo, che è sempre quello che ferma
     fun setCategory(s: String) = this; fun setVisibility(i: Int) = this; fun setOnlyAlertOnce(b: Boolean) = this; fun setShowWhen(b: Boolean) = this; fun setAutoCancel(b: Boolean) = this; fun setColor(i: Int) = this; fun setForegroundServiceBehavior(i: Int) = this; fun build() = Notification(a, b, ultimo) }
    class Action(val nome: String, internal val p: PendingIntent?) { class Builder(i: android.graphics.drawable.Icon?, private val t: CharSequence, private val p: PendingIntent?) { fun build() = Action(t.toString(), p) } }
    companion object { const val CATEGORY_SERVICE = "service"; const val FOREGROUND_SERVICE_IMMEDIATE = 1 } }
class NotificationChannel(id: String, n: CharSequence, i: Int) { var description: String? = null; fun setShowBadge(b: Boolean) {}; fun setSound(u: android.net.Uri?, a: android.media.AudioAttributes?) {} }
class NotificationManager { fun getNotificationChannel(s: String): NotificationChannel? = null; companion object { const val IMPORTANCE_LOW = 2; const val IMPORTANCE_DEFAULT = 3; const val IMPORTANCE_HIGH = 4 }; fun createNotificationChannel(c: NotificationChannel) {}; fun notify(i: Int, n: Notification) { sistema.altro("avviso", n.perAvviso(i)) }; fun cancel(i: Int) { sistema.altro("avviso_via", i) }; fun deleteNotificationChannel(s: String) {} }
class PendingIntent(private val servizio: Intent? = null) { internal fun manda() { servizio?.let { Service.avvia(it) } }
    companion object { const val FLAG_IMMUTABLE = 1; const val FLAG_UPDATE_CURRENT = 2; const val FLAG_MUTABLE = 4; fun getActivity(c: Context, r: Int, i: Intent, f: Int) = PendingIntent(); fun getService(c: Context, r: Int, i: Intent, f: Int) = PendingIntent(i); fun getBroadcast(c: Context, r: Int, i: Intent, f: Int) = PendingIntent() } }

// Finestra di dialogo: una finestra sopra la schermata, col fondo scurito
open class Dialog(val context: Context, stile: Int = 0) : DialogInterface {
    val voci: Map<String, String> = if (stile != 0) context.resources.stile(context.resources.nomeStile(stile)) else emptyMap()
    private val win = Window(context, false).also { w -> w.dialogo = this; if (voci["android:windowIsFloating"] == "false") { w.galleggia = false; w.attributes.width = -1; w.attributes.height = -1; w.attributes.flags = 0
        voci["android:windowBackground"]?.let { b -> w.setBackgroundDrawable(context.resources.sfondo(b)) } } }
    val window: Window? get() = win
    private var chiudibile = true; private var fuori = true
    private var onDismiss: DialogInterface.OnDismissListener? = null; private var onCancel: DialogInterface.OnCancelListener? = null; private var onShow: DialogInterface.OnShowListener? = null
    var isShowing = false
        private set
    val ownerActivity: Activity? get() = context as? Activity
    val layoutInflater get() = LayoutInflater(context)
    private var creata = false
    protected open fun onCreate(b: Bundle?) {}
    protected open fun onStart() {}
    fun crea() { if (!creata) { creata = true; onCreate(null) } }
    open fun create() { crea() }
    open fun show() {
        if (isShowing) return
        crea()
        isShowing = true
        onStart()
        win.apri()
        onShow?.onShow(this)
    }
    fun hide() { win.decorView.visibility = View.GONE }
    override fun dismiss() {
        if (!sistema.sulPrincipale()) { sistema.principale(0) { dismiss() }; return }
        if (!isShowing) return
        isShowing = false
        win.chiudi()
        onDismiss?.onDismiss(this)
    }
    override fun cancel() { if (isShowing) { onCancel?.onCancel(this); dismiss() } }
    open fun toccoFuori() { if (chiudibile && fuori) cancel() }
    open fun onBackPressed() { if (chiudibile) cancel() }
    open fun setCancelable(b: Boolean) { chiudibile = b }
    fun setCanceledOnTouchOutside(b: Boolean) { fuori = b; if (b) chiudibile = true }
    open fun setContentView(v: View) { win.metti(v) }
    open fun setContentView(id: Int) { win.metti(layoutInflater.inflate(id, null)) }
    open fun setContentView(v: View, lp: ViewGroup.LayoutParams?) { if (lp != null) v.layoutParams = lp; win.metti(v) }
    fun <T : View?> findViewById(id: Int): T = win.decorView.findViewById(id)
    fun setOnDismissListener(l: DialogInterface.OnDismissListener?) { onDismiss = l }
    fun setOnCancelListener(l: DialogInterface.OnCancelListener?) { onCancel = l }
    fun setOnShowListener(l: DialogInterface.OnShowListener?) { onShow = l }
    fun requestWindowFeature(f: Int) = true
    open fun setTitle(t: CharSequence?) {}
}
typealias AlertDialogVecchio = androidx.appcompat.app.AlertDialog
