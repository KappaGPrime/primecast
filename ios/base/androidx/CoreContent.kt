package androidx.core.content
import android.content.Context
object ContextCompat {
    fun getColor(c: Context, id: Int) = c.resources.getColor(id)
    fun getColorStateList(c: Context, id: Int): android.content.res.ColorStateList? = c.resources.getColorStateList(id)
    fun getDrawable(c: Context, id: Int) = c.resources.getDrawable(id)
    fun checkSelfPermission(c: Context, p: String) = c.checkSelfPermission(p)
    fun startForegroundService(c: Context, i: android.content.Intent) { c.startForegroundService(i) }
    fun getMainExecutor(c: Context): java.util.concurrent.Executor = java.util.concurrent.Executor { r -> pb.ponte.sistema.principale(0) { r.run() } }
    fun registerReceiver(c: Context, r: android.content.BroadcastReceiver?, f: android.content.IntentFilter, x: Int): android.content.Intent? = c.registerReceiver(r, f)
    const val RECEIVER_NOT_EXPORTED = 4; const val RECEIVER_EXPORTED = 2
}
object FileProvider { fun getUriForFile(c: Context, a: String, f: java.io.File): android.net.Uri = android.net.Uri.fromFile(f) }
