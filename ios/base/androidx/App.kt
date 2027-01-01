package androidx.appcompat.app

import android.content.Context
import android.content.DialogInterface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.text.TextUtils
import android.view.*
import android.widget.*
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.result.ActivityResultCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContract
import com.google.android.material.Stili
import pb.ponte.sistema

open class AppCompatActivity : android.app.Activity() {
    val onBackPressedDispatcher = OnBackPressedDispatcher { }
    companion object { const val MODE_PRIVATE = 0; const val RESULT_OK = -1; const val RESULT_CANCELED = 0 }
    val supportActionBar: Any? = null
    // la traduzione delle schermate (L.kt) chiede qui le viste: le crea il lettore degli XML
    val delegate = Delegato()
    class Delegato { fun createView(p: View?, n: String, c: Context, a: android.util.AttributeSet): View? = LayoutInflater.from(c).createView(c, n, null, a) }
    override fun onBackPressed() = onBackPressedDispatcher.onBackPressed()
    fun <I, O> registerForActivityResult(c: ActivityResultContract<I, O>, f: ActivityResultCallback<O>) = ActivityResultLauncher<I> { i -> c.lancia(i) { o -> f.onActivityResult(o) } }
}
open class AppCompatDialog(c: Context, s: Int = 0) : android.app.Dialog(c, s) { fun supportRequestWindowFeature(f: Int) = true }
object AppCompatDelegate { const val MODE_NIGHT_YES = 2; fun setDefaultNightMode(m: Int) {} }

// Finestra con titolo, testo, elenco e tasti: stesse misure del tema Material 3 scuro di Android
class AlertDialog internal constructor(c: Context, private val b: Builder) : AppCompatDialog(c) {
    companion object { const val BUTTON_POSITIVE = -1; const val BUTTON_NEGATIVE = -2; const val BUTTON_NEUTRAL = -3 }
    private val tasti = HashMap<Int, Button>()
    fun getButton(w: Int): Button { crea(); return tasti.getOrPut(w) { Button(context) } }
    val listView: ListView get() { crea(); return lista!! }
    private var lista: ListView? = null
    private var tt: TextView? = null; private var tm: TextView? = null
    override fun setTitle(t: CharSequence?) { b.titolo = t; tt?.setText(t) }
    fun setMessage(t: CharSequence?) { b.testo = t; tm?.setText(t) }
    fun setView(v: View) { b.vista = v }
    fun setButton(w: Int, t: CharSequence, l: DialogInterface.OnClickListener?) { b.tasti[w] = t to l }
    private fun dp(f: Float) = (f * sistema.density + 0.5f).toInt()
    override fun onCreate(b: android.os.Bundle?) { Stili.finestra(this, this.b, { tt = it }, { tm = it }, { lista = it }, tasti) }

    class Builder(val context: Context, val stile: Int = 0) {
        internal var titolo: CharSequence? = null; internal var testo: CharSequence? = null; internal var vista: View? = null; internal var titoloVista: View? = null; internal var icona: Drawable? = null
        internal val tasti = HashMap<Int, Pair<CharSequence, DialogInterface.OnClickListener?>>()
        internal var voci: Array<out CharSequence>? = null; internal var vclick: DialogInterface.OnClickListener? = null; internal var spunte: BooleanArray? = null; internal var multi: DialogInterface.OnMultiChoiceClickListener? = null; internal var scelta = -2
        internal var adatta: ArrayAdapter<*>? = null
        private var chiudi = true; private var od: DialogInterface.OnDismissListener? = null; private var oc: DialogInterface.OnCancelListener? = null
        fun setTitle(t: CharSequence?): Builder { titolo = t; return this }
        fun setTitle(r: Int): Builder = setTitle(context.getString(r))
        fun setCustomTitle(v: View?): Builder { titoloVista = v; return this }
        fun setMessage(t: CharSequence?): Builder { testo = t; return this }
        fun setMessage(r: Int): Builder = setMessage(context.getString(r))
        fun setView(v: View?): Builder { vista = v; return this }
        fun setIcon(r: Int): Builder { icona = context.resources.getDrawable(r); return this }
        fun setPositiveButton(t: CharSequence?, l: DialogInterface.OnClickListener?): Builder { if (t != null) tasti[-1] = t to l; return this }
        fun setNegativeButton(t: CharSequence?, l: DialogInterface.OnClickListener?): Builder { if (t != null) tasti[-2] = t to l; return this }
        fun setNeutralButton(t: CharSequence?, l: DialogInterface.OnClickListener?): Builder { if (t != null) tasti[-3] = t to l; return this }
        fun setPositiveButton(r: Int, l: DialogInterface.OnClickListener?) = setPositiveButton(context.getString(r), l)
        fun setNegativeButton(r: Int, l: DialogInterface.OnClickListener?) = setNegativeButton(context.getString(r), l)
        fun setItems(v: Array<out CharSequence>, l: DialogInterface.OnClickListener?): Builder { voci = v; vclick = l; return this }
        fun setAdapter(a: ArrayAdapter<*>, l: DialogInterface.OnClickListener?): Builder { adatta = a; vclick = l; return this }
        fun setSingleChoiceItems(v: Array<out CharSequence>, s: Int, l: DialogInterface.OnClickListener?): Builder { voci = v; scelta = s; vclick = l; return this }
        fun setMultiChoiceItems(v: Array<out CharSequence>, s: BooleanArray?, l: DialogInterface.OnMultiChoiceClickListener?): Builder { voci = v; spunte = s ?: BooleanArray(v.size); multi = l; return this }
        fun setCancelable(b: Boolean): Builder { chiudi = b; return this }
        fun setOnDismissListener(l: DialogInterface.OnDismissListener?): Builder { od = l; return this }
        fun setOnCancelListener(l: DialogInterface.OnCancelListener?): Builder { oc = l; return this }
        fun create() = AlertDialog(context, this).also { it.setCancelable(chiudi); it.setOnDismissListener(od); it.setOnCancelListener(oc) }
        fun show() = create().also { it.show() }
    }
}
// Elenco dentro una finestra
class ListView(val c: Context) : LinearLayout(c) { val righe = ArrayList<TextView>(); fun setItemChecked(i: Int, b: Boolean) { righe.getOrNull(i)?.isSelected = b } }
