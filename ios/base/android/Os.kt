package android.os

import pb.ponte.sistema

object SystemClock { fun uptimeMillis() = sistema.adesso(); fun elapsedRealtime() = sistema.adesso(); fun sleep(ms: Long) = Thread.sleep(ms) }

class Message { var what = 0; var obj: Any? = null; var arg1 = 0; var arg2 = 0 }

// Solo il filo dell'interfaccia e i fili con una coda (HandlerThread)
class Looper internal constructor(val coda: Coda?) {
    val thread: Thread get() = Thread.currentThread()
    val isCurrentThread get() = if (coda == null) sistema.sulPrincipale() else Thread.currentThread() === coda.filo
    fun quitSafely() { coda?.fine() }
    fun quit() { coda?.fine() }
    internal fun manda(ms: Long, f: () -> Unit): Any = coda?.metti(ms, f) ?: sistema.principale(ms, f)
    internal fun togli(x: Any) { if (coda != null) coda.togli(x) else sistema.annulla(x) }
    companion object { private val main = Looper(null); fun getMainLooper() = main; fun myLooper(): Looper? = if (sistema.sulPrincipale()) main else null }
}

class Coda(val nome: String) {
    private class Voce(val quando: Long, val n: Long, val f: () -> Unit)
    private val voci = ArrayList<Voce>()
    private val lucchetto = java.util.concurrent.locks.ReentrantLock()
    private val sveglia = lucchetto.newCondition()
    private var finita = false
    private var n = 0L
    var filo: Thread? = null
    fun metti(ms: Long, f: () -> Unit): Any {
        lucchetto.lock()
        try { val v = Voce(SystemClock.uptimeMillis() + ms, n++, f); if (!finita) { voci.add(v); sveglia.signalAll() }; return v } finally { lucchetto.unlock() }
    }
    fun togli(x: Any) { lucchetto.lock(); try { voci.remove(x) } finally { lucchetto.unlock() } }
    fun fine() { lucchetto.lock(); try { finita = true; sveglia.signalAll() } finally { lucchetto.unlock() } }
    fun gira() {
        filo = Thread.currentThread()
        while (true) {
            var v: Voce? = null
            lucchetto.lock()
            try {
                while (v == null) {
                    val p = voci.minWithOrNull(compareBy<Voce> { it.quando }.thenBy { it.n })
                    if (p == null) { if (finita) return; sveglia.await(); continue }
                    val m = p.quando - SystemClock.uptimeMillis()
                    if (m <= 0) { voci.remove(p); v = p } else if (finita) return else sveglia.await(m, java.util.concurrent.TimeUnit.MILLISECONDS)
                }
            } finally { lucchetto.unlock() }
            try { v!!.f() } catch (e: Throwable) { android.util.Log.e("Handler", nome, e) }
        }
    }
}

open class HandlerThread(nome: String, prio: Int = 0) {
    private val coda = Coda(nome)
    private val t = Thread { coda.gira() }.apply { name = nome }
    val looper = Looper(coda)
    fun start() { t.start() }
    fun quitSafely(): Boolean { coda.fine(); return true }
    fun quit(): Boolean { coda.fine(); return true }
    fun join(ms: Long = 0) { t.join(ms) }
}

open class Handler(val looper: Looper = Looper.getMainLooper(), private val cb: ((Message) -> Boolean)? = null) {
    private class V(val r: Runnable, val token: Any?) { var x: Any? = null }
    private val attesa = ArrayList<V>()
    private val l = Any()
    open fun handleMessage(m: Message) {}
    private fun metti(r: Runnable, ms: Long, t: Any? = null): Boolean {
        val v = V(r, t)
        synchronized(l) { attesa.add(v) }
        v.x = looper.manda(maxOf(0L, ms)) { val vivo = synchronized(l) { attesa.remove(v) }; if (vivo) r.run() }
        return true
    }
    fun post(r: Runnable) = metti(r, 0)
    fun postDelayed(r: Runnable, ms: Long) = metti(r, ms)
    fun postDelayed(r: Runnable, t: Any?, ms: Long) = metti(r, ms, t)
    fun postAtTime(r: Runnable, t: Any?, quando: Long) = metti(r, quando - SystemClock.uptimeMillis(), t)
    fun postAtTime(r: Runnable, quando: Long) = metti(r, quando - SystemClock.uptimeMillis())
    fun postAtFrontOfQueue(r: Runnable) = metti(r, 0)
    private fun togli(f: (V) -> Boolean) { val via = synchronized(l) { attesa.filter(f).also { attesa.removeAll(it.toSet()) } }; for (v in via) v.x?.let { looper.togli(it) } }
    fun removeCallbacks(r: Runnable) = togli { it.r === r }
    fun removeCallbacks(r: Runnable, t: Any?) = togli { it.r === r && it.token === t }
    fun removeCallbacksAndMessages(t: Any?) = togli { t == null || it.token === t }
    fun hasCallbacks(r: Runnable) = synchronized(l) { attesa.any { it.r === r } }
    fun sendEmptyMessage(w: Int) = post(Runnable { val m = Message().apply { what = w }; if (cb?.invoke(m) != true) handleMessage(m) })
}

object Build {
    object VERSION { const val SDK_INT = 36; val RELEASE: String get() = sistema.altro("versione") as? String ?: "16" }
    object VERSION_CODES { const val O = 26; const val P = 28; const val Q = 29; const val R = 30; const val S = 31; const val TIRAMISU = 33; const val UPSIDE_DOWN_CAKE = 34; const val VANILLA_ICE_CREAM = 35 }
    val MODEL: String get() = sistema.altro("modello") as? String ?: "iPhone"
    val MANUFACTURER = "Apple"
    val DEVICE = "iphone"
    val SUPPORTED_ABIS = arrayOf("arm64")
}

class Bundle {
    private val m = HashMap<String, Any?>()
    fun remove(k: String) { m.remove(k) }
    fun putFloat(k: String, v: Float) { m[k] = v }
    fun getFloat(k: String, d: Float = 0f) = m[k] as? Float ?: d
    fun putString(k: String, v: String?) { m[k] = v }
    fun getString(k: String): String? = m[k] as? String
    fun getString(k: String, d: String): String = m[k] as? String ?: d
    fun putBoolean(k: String, v: Boolean) { m[k] = v }
    fun getBoolean(k: String, d: Boolean = false) = m[k] as? Boolean ?: d
    fun putInt(k: String, v: Int) { m[k] = v }
    fun getInt(k: String, d: Int = 0) = m[k] as? Int ?: d
    fun containsKey(k: String) = k in m
}
interface Parcelable
interface IBinder
open class Binder : IBinder

class PowerManager { 
    companion object { const val PARTIAL_WAKE_LOCK = 1; const val THERMAL_STATUS_NONE = 0; const val THERMAL_STATUS_LIGHT = 1; const val THERMAL_STATUS_MODERATE = 2; const val THERMAL_STATUS_SEVERE = 3; const val THERMAL_STATUS_CRITICAL = 4 }
    inner class WakeLock { private var on = false; val isHeld get() = on; fun acquire() { on = true }; fun acquire(ms: Long) { on = true }; fun release() { on = false }; fun setReferenceCounted(b: Boolean) {} }
    fun newWakeLock(f: Int, t: String) = WakeLock()
    val currentThermalStatus: Int get() = sistema.altro("calore") as? Int ?: 0
}
class BatteryManager {
    companion object { const val BATTERY_PROPERTY_CAPACITY = 4; const val EXTRA_LEVEL = "level"; const val EXTRA_SCALE = "scale"; const val EXTRA_STATUS = "status"; const val EXTRA_TEMPERATURE = "temperature"; const val EXTRA_PLUGGED = "plugged"; const val BATTERY_STATUS_CHARGING = 2; const val BATTERY_STATUS_FULL = 5 }
    fun getIntProperty(p: Int) = sistema.altro("batteria") as? Int ?: 100
    val isCharging get() = sistema.altro("carica") as? Boolean ?: false
}
class Vibrator { fun vibrate(e: VibrationEffect) = sistema.vibra(false); fun hasVibrator() = true }
class VibratorManager { val defaultVibrator = Vibrator() }
class VibrationEffect { companion object { const val EFFECT_TICK = 2; const val EFFECT_CLICK = 0; const val DEFAULT_AMPLITUDE = -1; fun createOneShot(ms: Long, a: Int) = VibrationEffect(); fun createPredefined(i: Int) = VibrationEffect() } }
object Process { fun myPid() = 1; fun killProcess(p: Int) {}; fun setThreadPriority(p: Int) {}; const val THREAD_PRIORITY_URGENT_AUDIO = -19; const val THREAD_PRIORITY_DISPLAY = -4; const val THREAD_PRIORITY_AUDIO = -16; fun myUid() = 0 }
object Environment { const val DIRECTORY_DOWNLOADS = "Download" }
class StatFs(p: String) { val availableBytes: Long get() = sistema.altro("spazio") as? Long ?: 0L }
object Trace { fun beginSection(s: String) {}; fun endSection() {} }
