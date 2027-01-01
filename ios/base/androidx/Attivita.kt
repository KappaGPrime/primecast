package androidx.activity
abstract class OnBackPressedCallback(var isEnabled: Boolean) { abstract fun handleOnBackPressed(); fun remove() { isEnabled = false; lista?.remove(this) }; internal var lista: MutableList<OnBackPressedCallback>? = null }
class OnBackPressedDispatcher(private val fine: () -> Unit) { private val l = ArrayList<OnBackPressedCallback>()
    fun addCallback(o: Any?, c: OnBackPressedCallback) { c.lista = l; l.add(c) }
    fun addCallback(c: OnBackPressedCallback) = addCallback(null, c)
    fun onBackPressed() { val c = l.lastOrNull { it.isEnabled }; if (c != null) c.handleOnBackPressed() else fine() }
    fun puo() = l.any { it.isEnabled } }
