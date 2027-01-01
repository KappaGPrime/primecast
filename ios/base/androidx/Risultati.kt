package androidx.activity.result
import android.content.Intent
class ActivityResult(val resultCode: Int, val data: Intent?)
fun interface ActivityResultCallback<O> { fun onActivityResult(r: O) }
class ActivityResultLauncher<I>(private val f: (I) -> Unit) { fun launch(i: I) = f(i); fun unregister() {} }
