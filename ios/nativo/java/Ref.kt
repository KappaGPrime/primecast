@file:OptIn(kotlin.experimental.ExperimentalNativeApi::class)
package java.lang.ref
class WeakReference<T : Any>(x: T) { private val w = kotlin.native.ref.WeakReference(x); fun get(): T? = w.get(); fun clear() = w.clear() }
