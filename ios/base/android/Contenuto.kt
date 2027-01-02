package android.content

import android.content.pm.PackageManager
import android.content.res.Resources
import android.net.Uri
import pb.ponte.sistema

object ActivityNotFound
class ActivityNotFoundException : RuntimeException()
class ComponentName(val p: String, val c: String)

interface SharedPreferences {
    interface Editor {
        fun putString(k: String, v: String?): Editor; fun putInt(k: String, v: Int): Editor; fun putBoolean(k: String, v: Boolean): Editor; fun putLong(k: String, v: Long): Editor; fun putFloat(k: String, v: Float): Editor
        fun putStringSet(k: String, v: Set<String>?): Editor; fun remove(k: String): Editor; fun clear(): Editor; fun apply(); fun commit(): Boolean
    }
    fun getString(k: String, d: String?): String?; fun getInt(k: String, d: Int): Int; fun getBoolean(k: String, d: Boolean): Boolean; fun getLong(k: String, d: Long): Long; fun getFloat(k: String, d: Float): Float
    fun getStringSet(k: String, d: Set<String>?): Set<String>?; fun contains(k: String): Boolean; fun edit(): Editor; val all: Map<String, *>
}

internal class Archivio(val nome: String) : SharedPreferences {
    private val m = HashMap<String, Any>()
    init { try { sistema.leggi(nome)?.let { t -> val j = org.json.JSONObject(t); for (k in j.keys()) { val v = j.getJSONArray(k); m[k] = when (v.getString(0)) { "i" -> v.getInt(1); "b" -> v.getBoolean(1); "l" -> v.getLong(1); "f" -> v.getDouble(1).toFloat(); "s" -> v.getString(1); else -> v.getJSONArray(1).let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } } } } } catch (_: Throwable) {} }
    private fun salva() { val j = org.json.JSONObject(); for ((k, v) in m) { val a = org.json.JSONArray(); when (v) { is Int -> a.put("i").put(v); is Boolean -> a.put("b").put(v); is Long -> a.put("l").put(v); is Float -> a.put("f").put(v.toDouble()); is String -> a.put("s").put(v); is Set<*> -> a.put("x").put(org.json.JSONArray(v.toList())) }; j.put(k, a) }; sistema.scrivi(nome, j.toString()) }
    override fun getString(k: String, d: String?) = synchronized(m) { m[k] as? String ?: d }
    override fun getInt(k: String, d: Int) = synchronized(m) { m[k] as? Int ?: d }
    override fun getBoolean(k: String, d: Boolean) = synchronized(m) { m[k] as? Boolean ?: d }
    override fun getLong(k: String, d: Long) = synchronized(m) { m[k] as? Long ?: d }
    override fun getFloat(k: String, d: Float) = synchronized(m) { m[k] as? Float ?: d }
    @Suppress("UNCHECKED_CAST") override fun getStringSet(k: String, d: Set<String>?) = synchronized(m) { m[k] as? Set<String> ?: d }
    override fun contains(k: String) = synchronized(m) { k in m }
    override val all: Map<String, *> get() = synchronized(m) { HashMap(m) }
    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val c = LinkedHashMap<String, Any?>(); private var via = false
        private fun p(k: String, v: Any?): SharedPreferences.Editor { c[k] = v; return this }
        override fun putString(k: String, v: String?) = p(k, v); override fun putInt(k: String, v: Int) = p(k, v); override fun putBoolean(k: String, v: Boolean) = p(k, v); override fun putLong(k: String, v: Long) = p(k, v)
        override fun putFloat(k: String, v: Float) = p(k, v); override fun putStringSet(k: String, v: Set<String>?) = p(k, v); override fun remove(k: String) = p(k, null)
        override fun clear(): SharedPreferences.Editor { via = true; return this }
        override fun apply() { commit() }
        override fun commit(): Boolean { synchronized(m) { if (via) m.clear(); for ((k, v) in c) if (v == null) m.remove(k) else m[k] = v; salva() }; return true }
    }
}

abstract class BroadcastReceiver { abstract fun onReceive(c: Context, i: Intent) }
class IntentFilter(val a: String = "")

open class Intent(var action: String? = null, var data: Uri? = null) {
    constructor(c: Context, k: Class<*>) : this() { classe = k }
    constructor(i: Intent) : this(i.action, i.data)
    var classe: Class<*>? = null; var type: String? = null; var flags = 0
    val extra = HashMap<String, Any?>()
    fun setAction(a: String?): Intent { action = a; return this }
    fun setData(u: Uri?): Intent { data = u; return this }
    fun setType(t: String?): Intent { type = t; return this }
    fun setPackage(p: String?): Intent = this
    fun addFlags(f: Int): Intent { flags = flags or f; return this }
    fun addCategory(c: String): Intent = this
    fun putExtra(k: String, v: String?): Intent { extra[k] = v; return this }
    fun putExtra(k: String, v: Int): Intent { extra[k] = v; return this }
    fun putExtra(k: String, v: Boolean): Intent { extra[k] = v; return this }
    fun putExtra(k: String, v: Long): Intent { extra[k] = v; return this }
    fun putExtra(k: String, v: Array<String>): Intent { extra[k] = v; return this }
    fun putExtra(k: String, v: Intent?): Intent { extra[k] = v; return this }
    @Suppress("UNCHECKED_CAST") fun <T> getParcelableExtra(k: String): T? = extra[k] as? T
    fun getStringExtra(k: String) = extra[k] as? String
    fun getIntExtra(k: String, d: Int) = extra[k] as? Int ?: d
    fun getBooleanExtra(k: String, d: Boolean) = extra[k] as? Boolean ?: d
    fun getLongExtra(k: String, d: Long) = extra[k] as? Long ?: d
    companion object {
        const val ACTION_VIEW = "android.intent.action.VIEW"; const val ACTION_SENDTO = "android.intent.action.SENDTO"; const val ACTION_SEND = "android.intent.action.SEND"; const val ACTION_MAIN = "android.intent.action.MAIN"
        const val ACTION_GET_CONTENT = "android.intent.action.GET_CONTENT"; const val ACTION_OPEN_DOCUMENT = "android.intent.action.OPEN_DOCUMENT"; const val ACTION_BATTERY_CHANGED = "android.intent.action.BATTERY_CHANGED"
        const val EXTRA_EMAIL = "email"; const val EXTRA_SUBJECT = "subject"; const val EXTRA_TEXT = "text"; const val FLAG_ACTIVITY_NEW_TASK = 1; const val FLAG_ACTIVITY_CLEAR_TOP = 2; const val FLAG_ACTIVITY_SINGLE_TOP = 4
        const val FLAG_ACTIVITY_NO_HISTORY = 8; const val CATEGORY_BROWSABLE = "b"; const val CATEGORY_OPENABLE = "o"; const val CATEGORY_LAUNCHER = "l"; const val FLAG_GRANT_READ_URI_PERMISSION = 16
    }
}

class ClipData(val t: String) { companion object { fun newPlainText(l: CharSequence, t: CharSequence) = ClipData(t.toString()) } }
class ClipboardManager { fun setPrimaryClip(c: ClipData) = sistema.copia(c.t) }
class ContentResolver { fun openInputStream(u: Uri): java.io.InputStream? = Scelte.dati[u.toString()]?.let { java.io.ByteArrayInputStream(it) }; fun getType(u: Uri): String? = Scelte.tipi[u.toString()]; fun takePersistableUriPermission(u: Uri, f: Int) {} }
object Scelte { val dati = HashMap<String, ByteArray>(); val tipi = HashMap<String, String>(); private var n = 0; fun metti(b: ByteArray, t: String): Uri { val u = "content://scelta/${++n}"; dati[u] = b; tipi[u] = t; return Uri.parse(u) } }

interface DialogInterface {
    fun dismiss(); fun cancel()
    fun interface OnClickListener { fun onClick(d: DialogInterface, which: Int) }
    fun interface OnMultiChoiceClickListener { fun onClick(d: DialogInterface, which: Int, on: Boolean) }
    fun interface OnDismissListener { fun onDismiss(d: DialogInterface) }
    fun interface OnCancelListener { fun onCancel(d: DialogInterface) }
    fun interface OnShowListener { fun onShow(d: DialogInterface) }
    companion object { const val BUTTON_POSITIVE = -1; const val BUTTON_NEGATIVE = -2; const val BUTTON_NEUTRAL = -3 }
}

abstract class Context {
    companion object { const val MODE_PRIVATE = 0; const val LAYOUT_INFLATER_SERVICE = "layout_inflater"; const val INPUT_METHOD_SERVICE = "input_method"; const val CONNECTIVITY_SERVICE = "connectivity"; const val WIFI_SERVICE = "wifi"; const val POWER_SERVICE = "power"
        const val AUDIO_SERVICE = "audio"; const val CAMERA_SERVICE = "camera"; const val NOTIFICATION_SERVICE = "notification"; const val WINDOW_SERVICE = "window"; const val VIBRATOR_SERVICE = "vibrator"; const val BATTERY_SERVICE = "batterymanager"; const val LOCATION_SERVICE = "location"
        const val MEDIA_PROJECTION_SERVICE = "media_projection"; const val DISPLAY_SERVICE = "display"; const val RECEIVER_NOT_EXPORTED = 4; const val RECEIVER_EXPORTED = 2; const val CLIPBOARD_SERVICE = "clipboard"
        private val archivi = HashMap<String, SharedPreferences>()
        val risorse: Resources by lazy { Resources() }
        val tema = Resources.Theme()
        val servizi = HashMap<String, Any>()
        val perClasse: HashMap<Class<*>, Any> = HashMap() }
    open val resources: Resources get() = risorse
    val theme: Resources.Theme get() = tema
    val assets get() = resources.assets
    open val applicationContext: Context get() = android.app.Application.unica
    val packageName get() = "com.kappagprime.primebroadcaster"
    val packageManager get() = PackageManager
    val contentResolver = ContentResolver()
    val filesDir: java.io.File get() = java.io.File(sistema.cartella("files"))
    val cacheDir: java.io.File get() = java.io.File(sistema.cartella("cache"))
    fun getExternalFilesDir(t: String?): java.io.File? = filesDir
    val mainLooper get() = android.os.Looper.getMainLooper()
    val mainExecutor = java.util.concurrent.Executor { r -> sistema.principale(0) { r.run() } }
    fun getSharedPreferences(n: String, m: Int): SharedPreferences = synchronized(archivi) { archivi.getOrPut(n) { Archivio(n) } }
    fun getString(id: Int, vararg a: Any?) = resources.getString(id)
    fun getColor(id: Int) = resources.getColor(id)
    fun getDrawable(id: Int) = resources.getDrawable(id)
    fun checkSelfPermission(p: String) = if (sistema.concesso(p)) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED
    open fun startActivity(i: Intent) {
        val u = i.data?.toString() ?: throw ActivityNotFoundException()
        if (i.action == Intent.ACTION_SENDTO) { val e = (i.extra[Intent.EXTRA_EMAIL] as? Array<*>)?.firstOrNull() ?: ""
            fun c(s: Any?) = java.net.URLEncoder.encode(s?.toString() ?: "", "UTF-8").replace("+", "%20")
            if (!sistema.apriLink("mailto:$e?subject=${c(i.extra[Intent.EXTRA_SUBJECT])}&body=${c(i.extra[Intent.EXTRA_TEXT])}")) throw ActivityNotFoundException(); return }
        if (!sistema.apriLink(u)) throw ActivityNotFoundException()
    }
    // I «servizi» qui sono oggetti normali: su iPhone non serve una parte separata dell'app
    open fun startService(i: Intent): ComponentName? { android.app.Service.avvia(i); return null }
    fun startForegroundService(i: Intent): ComponentName? = startService(i)
    fun stopService(i: Intent): Boolean { android.app.Service.fermaDopo(i.classe!!); return true }
    fun registerReceiver(r: BroadcastReceiver?, f: IntentFilter, fl: Int = 0): Intent? { if (f.a == Intent.ACTION_BATTERY_CHANGED) return Intent(f.a).putExtra("level", sistema.altro("batteria") as? Int ?: 100).putExtra("scale", 100).putExtra("status", if (sistema.altro("carica") == true) 2 else 3).putExtra("temperature", 300); return null }
    fun unregisterReceiver(r: BroadcastReceiver) {}
    open fun getSystemService(n: String): Any? = servizi.getOrPut(n) { when (n) {
        LAYOUT_INFLATER_SERVICE -> return android.view.LayoutInflater(this); INPUT_METHOD_SERVICE -> android.view.inputmethod.InputMethodManager(); POWER_SERVICE -> android.os.PowerManager(); CLIPBOARD_SERVICE -> ClipboardManager()
        VIBRATOR_SERVICE -> android.os.Vibrator(); BATTERY_SERVICE -> android.os.BatteryManager(); WINDOW_SERVICE -> android.view.WindowManager(); NOTIFICATION_SERVICE -> android.app.NotificationManager(); AUDIO_SERVICE -> android.media.AudioManager()
        CONNECTIVITY_SERVICE -> android.net.ConnectivityManager(); WIFI_SERVICE -> android.net.wifi.WifiManager(); LOCATION_SERVICE -> android.location.LocationManager(); DISPLAY_SERVICE -> android.hardware.display.DisplayManager(); MEDIA_PROJECTION_SERVICE -> android.media.projection.MediaProjectionManager()
        else -> return null } }
    @Suppress("UNCHECKED_CAST") fun <T : Any> getSystemService(c: Class<T>): T = getSystemService(when (c.simpleName) { "InputMethodManager" -> INPUT_METHOD_SERVICE; "PowerManager" -> POWER_SERVICE; "ClipboardManager" -> CLIPBOARD_SERVICE; "Vibrator" -> VIBRATOR_SERVICE; "BatteryManager" -> BATTERY_SERVICE
        "WindowManager" -> WINDOW_SERVICE; "NotificationManager" -> NOTIFICATION_SERVICE; "AudioManager" -> AUDIO_SERVICE; "ConnectivityManager" -> CONNECTIVITY_SERVICE; "WifiManager" -> WIFI_SERVICE; "LocationManager" -> LOCATION_SERVICE; "DisplayManager" -> DISPLAY_SERVICE
        "MediaProjectionManager" -> MEDIA_PROJECTION_SERVICE; else -> c.simpleName }) as T
}
open class ContextWrapper(val baseContext: Context?) : Context()
