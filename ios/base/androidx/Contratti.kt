package androidx.activity.result.contract
import android.content.Intent
import android.net.Uri
import androidx.activity.result.ActivityResult
import pb.ponte.sistema
abstract class ActivityResultContract<I, O> { abstract fun lancia(i: I, fatto: (O) -> Unit) }
object ActivityResultContracts {
    class RequestPermission : ActivityResultContract<String, Boolean>() { override fun lancia(i: String, fatto: (Boolean) -> Unit) = sistema.chiedi(listOf(i)) { fatto(it[i] == true) } }
    class RequestMultiplePermissions : ActivityResultContract<Array<String>, Map<String, Boolean>>() { override fun lancia(i: Array<String>, fatto: (Map<String, Boolean>) -> Unit) = sistema.chiedi(i.toList(), fatto) }
    class GetContent : ActivityResultContract<String, Uri?>() { override fun lancia(i: String, fatto: (Uri?) -> Unit) = sistema.scegliImmagine(i.startsWith("video")) { b, n -> fatto(if (b == null) null else android.content.Scelte.metti(b, n)) } }
    class OpenDocument : ActivityResultContract<Array<String>, Uri?>() { override fun lancia(i: Array<String>, fatto: (Uri?) -> Unit) = sistema.scegliImmagine(false) { b, n -> fatto(if (b == null) null else android.content.Scelte.metti(b, n)) } }
    class StartActivityForResult : ActivityResultContract<Intent, ActivityResult>() { override fun lancia(i: Intent, fatto: (ActivityResult) -> Unit) { android.widget.Toast.makeText(android.app.Activity.davanti!!, com.kappagprime.primebroadcaster.L.t("Lo schermo dell’iPhone non si può ancora mandare: usa la fotocamera."), 1).show(); fatto(ActivityResult(0, null)) } }
}
