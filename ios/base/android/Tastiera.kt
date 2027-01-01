package android.view.inputmethod
import pb.ponte.sistema
object EditorInfo { const val IME_ACTION_DONE = 6; const val IME_ACTION_SEND = 4; const val IME_ACTION_GO = 2; const val IME_ACTION_NEXT = 5; const val IME_ACTION_SEARCH = 3; const val IME_ACTION_NONE = 1; const val IME_ACTION_UNSPECIFIED = 0; const val IME_FLAG_NO_EXTRACT_UI = 0x10000000; const val IME_FLAG_NO_FULLSCREEN = 0x2000000; const val IME_NULL = 0; const val IME_MASK_ACTION = 255 }
class InputMethodManager { companion object { const val SHOW_IMPLICIT = 1; const val HIDE_IMPLICIT_ONLY = 1; const val SHOW_FORCED = 2 }
    fun showSoftInput(v: android.view.View?, f: Int): Boolean { (v as? android.widget.EditText)?.mostraTastiera(); return true }
    fun hideSoftInputFromWindow(t: Any?, f: Int): Boolean { sistema.tastieraVia(); return true }
    fun restartInput(v: android.view.View) {}; val isAcceptingText get() = (android.view.Window.aperte.lastOrNull()?.tastiera ?: 0) > 0 }
