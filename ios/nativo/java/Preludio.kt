// Quello che in Java c'è da solo (java.lang, annotazioni, String.format, synchronized), rifatto per l'iPhone
@file:OptIn(ExperimentalForeignApi::class, ExperimentalNativeApi::class, ExperimentalContracts::class)
@file:Suppress("UNCHECKED_CAST", "NOTHING_TO_INLINE", "INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
package kotlin

import kotlin.contracts.*
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.concurrent.ThreadLocal
import kotlin.native.identityHashCode
import kotlin.native.ref.createCleaner
import kotlin.reflect.KClass
import kotlinx.cinterop.*
import platform.posix.*
import java.util.Locale

typealias Volatile = kotlin.concurrent.Volatile
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY, AnnotationTarget.PROPERTY_GETTER, AnnotationTarget.PROPERTY_SETTER) annotation class JvmStatic
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.FIELD) annotation class JvmField
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CONSTRUCTOR) annotation class JvmOverloads

open class InterruptedException(m: String? = null) : Exception(m)
open class ClassNotFoundException(m: String? = null) : Exception(m)
open class SecurityException(m: String? = null, c: Throwable? = null) : RuntimeException(m, c)
open class LinkageError(m: String? = null) : Error(m)
open class UnsatisfiedLinkError(m: String? = null) : LinkageError(m)

fun interface Runnable { fun run() }

// Serratura rientrante con attesa (il «monitor» di Java)
class Monitor {
    internal val m = nativeHeap.alloc<pthread_mutex_t>().also { x -> memScoped { val a = alloc<pthread_mutexattr_t>(); pthread_mutexattr_init(a.ptr); pthread_mutexattr_settype(a.ptr, PTHREAD_MUTEX_RECURSIVE); pthread_mutex_init(x.ptr, a.ptr) } }
    internal val c = nativeHeap.alloc<pthread_cond_t>().also { pthread_cond_init(it.ptr, null) }
    @Suppress("unused") private val via = createCleaner(m to c) { (m, c) -> pthread_cond_destroy(c.ptr); pthread_mutex_destroy(m.ptr); nativeHeap.free(m); nativeHeap.free(c) }
    fun lock() { pthread_mutex_lock(m.ptr) }
    fun tryLock() = pthread_mutex_trylock(m.ptr) == 0
    fun unlock() { pthread_mutex_unlock(m.ptr) }
    fun sveglia() { pthread_cond_broadcast(c.ptr) }
    // da chiamare con la serratura presa; ms <= 0 = senza limite. Falso se il tempo è finito
    fun attendi(ms: Long): Boolean {
        val t = Thread.currentThread(); t.controlla(); t.dorme = this
        try {
            if (t.interrotto) t.controlla()
            val r = if (ms <= 0) pthread_cond_wait(c.ptr, m.ptr) else memScoped { val q = alloc<timespec>(); q.tv_sec = ms / 1000; q.tv_nsec = (ms % 1000) * 1_000_000; pthread_cond_timedwait_relative_np(c.ptr, m.ptr, q.ptr) }
            t.controlla(); return r == 0
        } finally { t.dorme = null }
    }
    inline fun <T> con(f: () -> T): T { lock(); try { return f() } finally { unlock() } }
}

open class Object {
    val monitor = Monitor()
    fun wait(ms: Long = 0) { monitor.attendi(ms) }
    fun notify() = monitor.sveglia()
    fun notifyAll() = monitor.sveglia()
}

// synchronized(qualunque oggetto): una serratura per oggetto, tenuta solo finché qualcuno la usa
@PublishedApi internal object Serrature {
    private class Chiave(val o: Any) { private val h = o.identityHashCode(); override fun hashCode() = h; override fun equals(other: Any?) = other is Chiave && other.o === o }
    class Voce { val m = Monitor(); var n = 0 }
    private val g = Monitor(); private val usate = HashMap<Any, Voce>(); private val libere = ArrayList<Voce>()
    fun prendi(o: Any): Voce {
        val v: Voce
        g.lock(); try { v = usate.getOrPut(Chiave(o)) { libere.removeLastOrNull() ?: Voce() }; v.n++ } finally { g.unlock() }
        v.m.lock(); return v
    }
    fun lascia(o: Any, v: Voce) {
        v.m.unlock()
        g.lock(); try { if (--v.n == 0) { usate.remove(Chiave(o)); if (libere.size < 64) libere.add(v) } } finally { g.unlock() }
    }
}
inline fun <R> synchronized(lock: Any, block: () -> R): R {
    contract { callsInPlace(block, InvocationKind.EXACTLY_ONCE) }
    if (lock is Object) { lock.monitor.lock(); try { return block() } finally { lock.monitor.unlock() } }
    val v = Serrature.prendi(lock)
    try { return block() } finally { Serrature.lascia(lock, v) }
}

@ThreadLocal private var ilFilo: Thread? = null
private val contaFili = kotlin.concurrent.AtomicInt(0)

open class Thread(private val r: Runnable?, nome: String?) : Runnable {
    constructor() : this(null, null)
    constructor(r: Runnable) : this(r, null)
    constructor(nome: String) : this(null, nome)
    fun interface UncaughtExceptionHandler { fun uncaughtException(t: Thread, e: Throwable) }
    val id = contaFili.incrementAndGet().toLong()
    @kotlin.concurrent.Volatile var name: String = nome ?: "Thread-$id"
    var priority = 5
    var isDaemon = false
    private val fine = Monitor()
    @kotlin.concurrent.Volatile private var stato = 0 // 0 nuovo, 1 acceso, 2 finito
    @kotlin.concurrent.Volatile internal var interrotto = false
    @kotlin.concurrent.Volatile internal var dorme: Monitor? = null
    val isAlive get() = stato == 1
    val isInterrupted get() = interrotto
    override fun run() { r?.run() }
    fun start() {
        check(stato == 0) { "filo già partito" }
        stato = 1
        val me = StableRef.create(this)
        memScoped {
            val a = alloc<pthread_attr_t>(); pthread_attr_init(a.ptr); pthread_attr_setstacksize(a.ptr, (2 * 1024 * 1024).convert()); pthread_attr_setdetachstate(a.ptr, PTHREAD_CREATE_DETACHED)
            if (priority >= 8) pthread_attr_set_qos_class_np(a.ptr, QOS_CLASS_USER_INTERACTIVE, 0)
            val p = alloc<pthread_tVar>()
            val e = pthread_create(p.ptr, a.ptr, staticCFunction { x -> val s = x!!.asStableRef<Thread>(); val t = s.get(); s.dispose(); t.corri(); null }, me.asCPointer())
            pthread_attr_destroy(a.ptr)
            if (e != 0) { me.dispose(); stato = 2; throw Error("impossibile creare un filo ($e)") }
        }
    }
    private fun corri() {
        ilFilo = this
        pthread_setname_np(name.take(60))
        try { autoreleasepool { run() } } catch (e: Throwable) {
            val h = predefinito
            if (h != null) h.uncaughtException(this, e) else e.printStackTrace()
        }
        fine.con { stato = 2; fine.sveglia() }
    }
    fun interrupt() { interrotto = true; val d = dorme; if (d != null) d.con { d.sveglia() } }
    internal fun controlla() { if (interrotto) { interrotto = false; throw InterruptedException("interrotto") } }
    fun join(ms: Long = 0) { if (stato == 0) return; val f = System.currentTimeMillis() + ms; fine.con { while (stato != 2) { if (ms <= 0) fine.attendi(0) else { val m = f - System.currentTimeMillis(); if (m <= 0) return; fine.attendi(m) } } } }
    companion object {
        const val MAX_PRIORITY = 10; const val MIN_PRIORITY = 1; const val NORM_PRIORITY = 5
        private var predefinito: UncaughtExceptionHandler? = null
        fun currentThread(): Thread = ilFilo ?: Thread(if (pthread_main_np() != 0) "main" else "esterno").also { it.stato = 1; ilFilo = it }
        fun interrupted(): Boolean { val t = currentThread(); val x = t.interrotto; t.interrotto = false; return x }
        fun sleep(ms: Long) { val t = currentThread(); if (ms <= 0) { t.controlla(); return }; val f = System.nanoTime() + ms * 1_000_000; t.sonno.con { while (true) { val m = (f - System.nanoTime() + 999_999) / 1_000_000; if (m <= 0) { t.controlla(); return }; t.sonno.attendi(m) } } }
        fun yield() { sched_yield() }
        fun setDefaultUncaughtExceptionHandler(h: UncaughtExceptionHandler?) { predefinito = h }
        fun getDefaultUncaughtExceptionHandler() = predefinito
    }
    private val sonno = Monitor()
}

object System {
    fun currentTimeMillis(): Long = memScoped { val t = alloc<timeval>(); gettimeofday(t.ptr, null); t.tv_sec * 1000L + t.tv_usec / 1000 }
    fun nanoTime(): Long = clock_gettime_nsec_np(CLOCK_UPTIME_RAW.convert()).toLong()
    fun identityHashCode(x: Any?) = x?.identityHashCode() ?: 0
    fun gc() {}
    fun arraycopy(a: Any, ai: Int, b: Any, bi: Int, n: Int) { when (a) {
        is ByteArray -> a.copyInto(b as ByteArray, bi, ai, ai + n); is ShortArray -> a.copyInto(b as ShortArray, bi, ai, ai + n); is IntArray -> a.copyInto(b as IntArray, bi, ai, ai + n)
        is FloatArray -> a.copyInto(b as FloatArray, bi, ai, ai + n); is LongArray -> a.copyInto(b as LongArray, bi, ai, ai + n); is DoubleArray -> a.copyInto(b as DoubleArray, bi, ai, ai + n)
        else -> (a as Array<Any?>).copyInto(b as Array<Any?>, bi, ai, ai + n) } }
}
object Math {
    const val PI = kotlin.math.PI
    fun max(a: Int, b: Int) = if (a > b) a else b; fun max(a: Long, b: Long) = if (a > b) a else b; fun max(a: Float, b: Float) = maxOf(a, b); fun max(a: Double, b: Double) = maxOf(a, b)
    fun min(a: Int, b: Int) = if (a < b) a else b; fun min(a: Long, b: Long) = if (a < b) a else b; fun min(a: Float, b: Float) = minOf(a, b); fun min(a: Double, b: Double) = minOf(a, b)
    fun abs(a: Int) = kotlin.math.abs(a); fun abs(a: Long) = kotlin.math.abs(a); fun abs(a: Float) = kotlin.math.abs(a); fun abs(a: Double) = kotlin.math.abs(a)
    fun round(a: Float): Int = if (a.isNaN()) 0 else kotlin.math.floor(a + 0.5).toInt(); fun round(a: Double): Long = if (a.isNaN()) 0 else kotlin.math.floor(a + 0.5).toLong()
    fun floor(a: Double) = kotlin.math.floor(a); fun ceil(a: Double) = kotlin.math.ceil(a); fun sin(a: Double) = kotlin.math.sin(a); fun cos(a: Double) = kotlin.math.cos(a); fun sqrt(a: Double) = kotlin.math.sqrt(a); fun pow(a: Double, b: Double) = a.pow(b)
    fun random() = kotlin.random.Random.nextDouble(); fun toRadians(a: Double) = a / 180 * PI
    private fun Double.pow(b: Double): Double = platform.posix.pow(this, b)
}

class Class<T : Any>(val k: KClass<T>) {
    val name: String get() = k.qualifiedName ?: k.simpleName ?: "?"; val simpleName: String get() = k.simpleName ?: ""
    fun isInstance(x: Any?) = k.isInstance(x); fun cast(x: Any?): T = x as T
    override fun equals(other: Any?) = other is Class<*> && other.k == k; override fun hashCode() = k.hashCode(); override fun toString() = "class $name"
    fun getMethod(n: String): Metodo = if (n == "getJavaSocket") Metodo { (it as? com.pedro.rtmp.rtmp.RtmpClient)?.javaSocket } else throw ClassNotFoundException(n)
}
class Metodo(private val f: (Any?) -> Any?) { fun invoke(x: Any?): Any? = f(x) }
inline val <T : Any> KClass<T>.java: Class<T> get() = Class(this)
inline val <T : Any> T.javaClass: Class<T> get() = Class(this::class as KClass<T>)

object Charsets { val UTF_8 = java.nio.charset.Charset("UTF-8"); val US_ASCII = java.nio.charset.Charset("US-ASCII"); val ISO_8859_1 = java.nio.charset.Charset("ISO-8859-1") }
fun String.toByteArray(c: java.nio.charset.Charset = Charsets.UTF_8): ByteArray = if (c.nome == "UTF-8") encodeToByteArray() else ByteArray(length) { this[it].code.toByte() }
fun String(b: ByteArray, c: java.nio.charset.Charset = Charsets.UTF_8): String = if (c.nome == "UTF-8") b.decodeToString() else b.concatToStringLatino()
fun String(b: ByteArray, o: Int, n: Int, c: java.nio.charset.Charset = Charsets.UTF_8): String = String(b.copyOfRange(o, o + n), c)
private fun ByteArray.concatToStringLatino() = CharArray(size) { (this[it].toInt() and 255).toChar() }.concatToString()
fun ByteArray.toString(c: java.nio.charset.Charset) = String(this, c)

fun String.lowercase(l: Locale) = lowercase(); fun String.uppercase(l: Locale) = uppercase()
fun Throwable.printStackTrace(w: java.io.PrintWriter) { w.print(stackTraceToString()) }
val Throwable.localizedMessage: String? get() = message

fun String.format(vararg a: Any?): String = Formato.fai(Locale.getDefault(), this, a)
fun String.format(l: Locale?, vararg a: Any?): String = Formato.fai(l ?: Locale.ROOT, this, a)
fun String.Companion.format(f: String, vararg a: Any?): String = Formato.fai(Locale.getDefault(), f, a)
fun String.Companion.format(l: Locale?, f: String, vararg a: Any?): String = Formato.fai(l ?: Locale.ROOT, f, a)

object Formato {
    // numero con «n» cifre dopo la virgola, arrotondato come Java (0,5 verso l'alto)
    fun virgola(x: Double, n: Int): String {
        if (x.isNaN()) return "NaN"; if (x.isInfinite()) return if (x > 0) "Infinity" else "-Infinity"
        val neg = x < 0 || (x == 0.0 && 1 / x < 0); var s = kotlin.math.abs(x).toString(); var e = 0
        val k = s.indexOf('E'); if (k >= 0) { e = s.substring(k + 1).toInt(); s = s.substring(0, k) }
        val p = s.indexOf('.'); var c = if (p < 0) s else s.removeRange(p, p + 1); var pos = (if (p < 0) s.length else p) + e
        if (pos <= 0) { c = "0".repeat(1 - pos) + c; pos = 1 }
        if (c.length < pos) c += "0".repeat(pos - c.length)
        val q = pos + n
        if (c.length > q) { val su = c[q] >= '5'; val d = c.substring(0, q).toCharArray(); c = if (!su) d.concatToString() else { var j = d.size - 1; while (j >= 0 && d[j] == '9') { d[j] = '0'; j-- }; if (j >= 0) { d[j] = d[j] + 1; d.concatToString() } else { pos++; "1" + d.concatToString() } } } else c += "0".repeat(q - c.length)
        return (if (neg) "-" else "") + c.substring(0, pos) + (if (n > 0) "." + c.substring(pos) else "")
    }
    fun gruppi(s: String, sep: String): String { val neg = s.startsWith("-"); val t = if (neg) s.substring(1) else s; val b = StringBuilder(); for (i in t.indices) { if (i > 0 && (t.length - i) % 3 == 0) b.append(sep); b.append(t[i]) }; return (if (neg) "-" else "") + b }
    fun fai(l: Locale, f: String, a: Array<out Any?>): String {
        val o = StringBuilder(); var i = 0; var n = 0
        while (i < f.length) {
            val c = f[i++]
            if (c != '%') { o.append(c); continue }
            var j = i; while (j < f.length && f[j].isDigit()) j++
            var quale = -1; if (j < f.length && f[j] == '$') { quale = f.substring(i, j).toInt() - 1; i = j + 1 }
            val seg = HashSet<Char>(); while (i < f.length && f[i] in "-+ 0,#(") seg.add(f[i++])
            j = i; while (i < f.length && f[i].isDigit()) i++; val largo = if (i > j) f.substring(j, i).toInt() else 0
            var pr = -1; if (i < f.length && f[i] == '.') { j = ++i; while (i < f.length && f[i].isDigit()) i++; pr = f.substring(j, i).toInt() }
            val t = f[i++]
            if (t == '%') { o.append('%'); continue }; if (t == 'n') { o.append('\n'); continue }
            val x = a[if (quale >= 0) quale else n++]
            var s = when (t) {
                'd' -> { val v = when (x) { null -> null; is Int, is Long, is Short, is Byte -> (x as Number).toLong(); else -> throw IllegalArgumentException("d != $x") }; if (v == null) "null" else v.toString().let { if (',' in seg) gruppi(it, l.gruppi) else it } }
                'f' -> if (x == null) "null" else { val v = virgola(if (x is Float) x.toString().toDouble() else (x as Number).toDouble(), if (pr < 0) 6 else pr); val p = v.indexOf('.'); val int = if (p < 0) v else v.substring(0, p); (if (',' in seg) gruppi(int, l.gruppi) else int) + (if (p < 0) "" else l.decimali + v.substring(p + 1)) }
                'x', 'X' -> { val v = when (x) { is Int -> x.toUInt().toString(16); is Long -> x.toULong().toString(16); is Byte -> x.toUByte().toString(16); else -> "$x" }; if (t == 'X') v.uppercase() else v }
                'c' -> if (x is Int) x.toChar().toString() else x.toString()
                's', 'S' -> x.toString().let { if (pr >= 0) it.take(pr) else it }.let { if (t == 'S') it.uppercase() else it }
                'b' -> (if (x is Boolean) x else x != null).toString()
                else -> throw IllegalArgumentException("formato %$t")
            }
            if ('+' in seg && (t == 'd' || t == 'f') && !s.startsWith("-")) s = "+$s"
            if (s.length < largo) s = if ('-' in seg) s.padEnd(largo) else if ('0' in seg) { val g = if (s.startsWith("-") || s.startsWith("+")) 1 else 0; s.substring(0, g) + "0".repeat(largo - s.length) + s.substring(g) } else s.padStart(largo)
            o.append(s)
        }
        return o.toString()
    }
}
object Integer { const val MAX_VALUE = Int.MAX_VALUE; fun parseInt(s: String) = s.toInt(); fun toHexString(i: Int) = i.toUInt().toString(16) }

// Conteggio dei caratteri «interi» (le faccine ne occupano due)
fun CharSequence.codePointCount(da: Int, a: Int): Int { var n = 0; var i = da; while (i < a) { i += if (this[i].isHighSurrogate() && i + 1 < a && this[i + 1].isLowSurrogate()) 2 else 1; n++ }; return n }
fun String.offsetByCodePoints(i: Int, n: Int): Int { var k = i; repeat(n) { if (k >= length) throw IndexOutOfBoundsException(); k += if (this[k].isHighSurrogate() && k + 1 < length && this[k + 1].isLowSurrogate()) 2 else 1 }; return k }
fun String.codePointAt(i: Int): Int = if (this[i].isHighSurrogate() && i + 1 < length && this[i + 1].isLowSurrogate()) 0x10000 + ((this[i].code - 0xD800) shl 10) + (this[i + 1].code - 0xDC00) else this[i].code
