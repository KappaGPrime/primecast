package java.util.concurrent

enum class TimeUnit(private val ns: Long) { NANOSECONDS(1), MICROSECONDS(1000), MILLISECONDS(1_000_000), SECONDS(1_000_000_000), MINUTES(60_000_000_000), HOURS(3_600_000_000_000), DAYS(86_400_000_000_000);
    fun toMillis(n: Long) = n * ns / 1_000_000; fun toSeconds(n: Long) = n * ns / 1_000_000_000; fun sleep(n: Long) = Thread.sleep(toMillis(n)) }
fun interface Executor { fun execute(r: Runnable) }
fun interface Callable<V> { fun call(): V }
open class CancellationException(m: String? = null) : IllegalStateException(m)
open class TimeoutException(m: String? = null) : Exception(m)

// Attesa con un tempo massimo: «finché» pronto() non è vero. Con la serratura presa
internal inline fun Monitor.finche(ms: Long, pronto: () -> Boolean): Boolean {
    val f = System.nanoTime() + ms * 1_000_000
    while (!pronto()) { if (ms < 0) attendi(0) else { val m = (f - System.nanoTime() + 999_999) / 1_000_000; if (m <= 0) return false; attendi(m) } }
    return true
}
class CountDownLatch(n: Int) {
    private val m = Monitor(); private var n = n.toLong(); val count: Long get() = m.con { n }
    fun countDown() = m.con { if (n > 0 && --n == 0L) m.sveglia() }
    fun await() { m.con { m.finche(-1) { n == 0L } } }
    fun await(t: Long, u: TimeUnit): Boolean = m.con { m.finche(maxOf(0, u.toMillis(t))) { n == 0L } }
}
open class LinkedBlockingDeque<E>(private val max: Int = Int.MAX_VALUE) : AbstractMutableCollection<E>() {
    private val m = Monitor(); private val q = ArrayDeque<E>()
    override val size: Int get() = m.con { q.size }
    override fun isEmpty() = m.con { q.isEmpty() }
    override fun add(element: E): Boolean { if (!offer(element)) throw IllegalStateException("coda piena"); return true }
    open fun offer(e: E): Boolean = offerLast(e)
    fun offerLast(e: E): Boolean = m.con { if (q.size >= max) false else { q.addLast(e); m.sveglia(); true } }
    fun offerFirst(e: E): Boolean = m.con { if (q.size >= max) false else { q.addFirst(e); m.sveglia(); true } }
    fun put(e: E) { m.con { m.finche(-1) { q.size < max }; q.addLast(e); m.sveglia() } }
    fun addFirst(e: E) { offerFirst(e) }; fun addLast(e: E) { offerLast(e) }; fun putFirst(e: E) { offerFirst(e) }
    fun poll(): E? = m.con { q.removeFirstOrNull().also { m.sveglia() } }
    fun pollFirst() = poll(); fun pollLast(): E? = m.con { q.removeLastOrNull().also { m.sveglia() } }
    fun poll(t: Long, u: TimeUnit): E? = m.con { if (m.finche(maxOf(0, u.toMillis(t))) { q.isNotEmpty() }) q.removeFirst().also { m.sveglia() } else null }
    fun take(): E = m.con { m.finche(-1) { q.isNotEmpty() }; q.removeFirst().also { m.sveglia() } }
    fun peek(): E? = m.con { q.firstOrNull() }; fun peekFirst() = peek(); fun peekLast(): E? = m.con { q.lastOrNull() }
    override fun clear() { m.con { q.clear(); m.sveglia() } }
    override fun remove(element: E): Boolean = m.con { q.remove(element) }
    fun removeIf(f: (E) -> Boolean): Boolean = m.con { q.removeAll(f) }
    override fun iterator(): MutableIterator<E> { val c = m.con { q.toList() }.iterator(); var u: E? = null; return object : MutableIterator<E> { override fun hasNext() = c.hasNext(); override fun next(): E = c.next().also { u = it }; override fun remove() { m.con { val i = q.indexOfFirst { it === u }; if (i >= 0) q.removeAt(i) } } } }
}
class LinkedBlockingQueue<E>(max: Int = Int.MAX_VALUE) : LinkedBlockingDeque<E>(max)
class ArrayBlockingQueue<E>(max: Int) : LinkedBlockingDeque<E>(max)
class ConcurrentLinkedQueue<E> : LinkedBlockingDeque<E>()
class CopyOnWriteArrayList<E> : AbstractMutableList<E>() {
    private val m = Monitor(); @kotlin.concurrent.Volatile private var l: List<E> = emptyList()
    override val size get() = l.size; override fun get(index: Int) = l[index]
    override fun add(index: Int, element: E) { m.con { l = ArrayList(l).also { it.add(index, element) } } }
    override fun removeAt(index: Int): E = m.con { val n = ArrayList(l); val r = n.removeAt(index); l = n; r }
    override fun set(index: Int, element: E): E = m.con { val n = ArrayList(l); val r = n.set(index, element); l = n; r }
    override fun iterator(): MutableIterator<E> = ArrayList(l).iterator()
}
class ConcurrentHashMap<K, V>(n: Int = 16) : MutableMap<K, V> {
    private val m = Monitor(); private val h = HashMap<K, V>()
    override val size get() = m.con { h.size }; override fun isEmpty() = size == 0
    override fun containsKey(key: K) = m.con { key in h }; override fun containsValue(value: V) = m.con { h.containsValue(value) }; override fun get(key: K): V? = m.con { h[key] }
    override fun put(key: K, value: V): V? = m.con { h.put(key, value) }; override fun remove(key: K): V? = m.con { h.remove(key) }; override fun putAll(from: Map<out K, V>) = m.con { h.putAll(from) }; override fun clear() = m.con { h.clear() }
    fun putIfAbsent(k: K, v: V): V? = m.con { h[k] ?: run { h[k] = v; null } }
    fun getOrPut(k: K, f: () -> V): V { get(k)?.let { return it }; val v = f(); return putIfAbsent(k, v) ?: v }
    override val keys: MutableSet<K> get() = m.con { LinkedHashSet(h.keys) }; override val values: MutableCollection<V> get() = m.con { ArrayList(h.values) }
    override val entries: MutableSet<MutableMap.MutableEntry<K, V>> get() = m.con { LinkedHashMap(h).entries }
    companion object { fun <T> newKeySet(): MutableSet<T> = Insieme() }
}
class Insieme<T> : AbstractMutableSet<T>() { private val m = Monitor(); private val s = HashSet<T>(); override val size get() = m.con { s.size }; override fun contains(element: T) = m.con { element in s }; override fun add(element: T) = m.con { s.add(element) }; override fun remove(element: T) = m.con { s.remove(element) }; override fun clear() = m.con { s.clear() }; override fun iterator(): MutableIterator<T> = m.con { HashSet(s) }.iterator() }
