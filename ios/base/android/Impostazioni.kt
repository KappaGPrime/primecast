package android.provider
import android.content.ContentResolver
object Settings { const val ACTION_MANAGE_UNKNOWN_APP_SOURCES = "u"; const val ACTION_APPLICATION_DETAILS_SETTINGS = "d"; const val ACTION_MANAGE_OVERLAY_PERMISSION = "o"
    object System { const val ACCELEROMETER_ROTATION = "accelerometer_rotation"; fun getInt(c: ContentResolver, k: String, d: Int = 0) = if (k == ACCELEROMETER_ROTATION) 1 else d; fun getString(c: ContentResolver, k: String): String? = null }
    object Global { const val DEVICE_NAME = "device_name"; const val ANIMATOR_DURATION_SCALE = "a"; fun getString(c: ContentResolver, k: String): String? = pb.ponte.sistema.altro("nome") as? String; fun getInt(c: ContentResolver, k: String, d: Int) = d; fun getFloat(c: ContentResolver, k: String, d: Float) = d }
    object Secure { const val ANDROID_ID = "android_id"; fun getString(c: ContentResolver, k: String): String? = pb.ponte.sistema.altro("id") as? String }
    fun canDrawOverlays(c: android.content.Context) = false }
object MediaStore { const val ACTION_PICK_IMAGES = "p" }
object OpenableColumns { const val DISPLAY_NAME = "n"; const val SIZE = "s" }
