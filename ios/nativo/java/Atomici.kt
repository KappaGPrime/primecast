@file:OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
package java.util.concurrent.atomic
import kotlin.concurrent.atomics.*
class AtomicInteger(v: Int = 0) { private val a = AtomicInt(v); fun get() = a.load(); fun set(v: Int) = a.store(v); fun getAndSet(v: Int) = a.exchange(v); fun incrementAndGet() = a.addAndFetch(1); fun decrementAndGet() = a.addAndFetch(-1); fun getAndIncrement() = a.fetchAndAdd(1); fun addAndGet(n: Int) = a.addAndFetch(n); fun getAndAdd(n: Int) = a.fetchAndAdd(n); fun compareAndSet(x: Int, y: Int) = a.compareAndSet(x, y) }
class AtomicLong(v: Long = 0) { private val a = kotlin.concurrent.atomics.AtomicLong(v); fun get() = a.load(); fun set(v: Long) = a.store(v); fun getAndSet(v: Long) = a.exchange(v); fun incrementAndGet() = a.addAndFetch(1); fun getAndIncrement() = a.fetchAndAdd(1); fun addAndGet(n: Long) = a.addAndFetch(n); fun compareAndSet(x: Long, y: Long) = a.compareAndSet(x, y) }
class AtomicBoolean(v: Boolean = false) { private val a = kotlin.concurrent.atomics.AtomicBoolean(v); fun get() = a.load(); fun set(v: Boolean) = a.store(v); fun getAndSet(v: Boolean) = a.exchange(v); fun compareAndSet(x: Boolean, y: Boolean) = a.compareAndSet(x, y) }
class AtomicReference<T>(v: T) { private val a = kotlin.concurrent.atomics.AtomicReference(v); fun get() = a.load(); fun set(v: T) = a.store(v); fun getAndSet(v: T) = a.exchange(v) }
