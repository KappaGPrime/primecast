// Casella di testo vera dell'iPhone (tastiera, correzione, copia e incolla) sopra quella disegnata
@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
package pb.ios

import android.text.InputType
import android.view.Gravity
import android.widget.EditText
import kotlinx.cinterop.*
import platform.CoreFoundation.*
import platform.CoreGraphics.*
import platform.CoreText.*
import platform.Foundation.*
import platform.UIKit.*
import platform.darwin.NSObject
import pb.ponte.*

fun colore(c: Int): UIColor = UIColor.colorWithRed(((c shr 16) and 255) / 255.0, ((c shr 8) and 255) / 255.0, (c and 255) / 255.0, (c ushr 24) / 255.0)
fun ByteArray.nsdata(): NSData = if (isEmpty()) NSData() else usePinned { NSData.dataWithBytes(it.addressOf(0), size.convert()) }
fun NSData.byte(): ByteArray { val n = length.toInt(); val b = ByteArray(n); if (n > 0) b.usePinned { platform.posix.memcpy(it.addressOf(0), bytes, n.convert()) }; return b }

object CaratteriIos { // gli stessi caratteri dell'app, per la casella vera
    private val fatti = HashMap<String, CTFontDescriptorRef?>()
    private fun desc(nome: String): CTFontDescriptorRef? = fatti.getOrPut(nome) { val b = sistema.risorsa(nome) ?: return@getOrPut null; val d = CFBridgingRetain(b.nsdata()); CTFontManagerCreateFontDescriptorFromData(d?.reinterpret()).also { CFRelease(d) } }
    fun font(t: android.graphics.Typeface, dim: Double): UIFont {
        val d = if (t.nome.startsWith("file:")) desc(t.nome.substring(5)) else desc("fonts/Roboto-Regular.ttf")
        if (d == null) return UIFont.systemFontOfSize(dim)
        val f = if (t.nome.startsWith("file:")) CTFontCreateWithFontDescriptor(d, dim, null) else {
            val peso = when { t.nome.endsWith("medium") -> 500; t.nome.endsWith("light") -> 300; else -> 400 } + (if (t.isBold) 300 else 0)
            fun tag(s: String): Long { var v = 0L; for (c in s) v = v * 256 + c.code; return v }
            val v = mapOf<Any?, Any?>(NSNumber(longLong = tag("wght")) to NSNumber(double = peso.toDouble()), NSNumber(longLong = tag("wdth")) to NSNumber(double = if ("condensed" in t.nome) 75.0 else 100.0))
            val a = CFBridgingRetain(mapOf<Any?, Any?>(CFBridgingRelease(CFRetain(kCTFontVariationAttribute)) to v)); val x = CTFontDescriptorCreateCopyWithAttributes(d, a?.reinterpret()); CFRelease(a)
            CTFontCreateWithFontDescriptor(x, dim, null).also { CFRelease(x) } }
        return CFBridgingRelease(f) as UIFont
    }
}

class TestoIos(f: FinestraIos, private val e: EditText) : NativaIos(f, e, true) {
    private val multi = e.multiriga
    private val carattere = CaratteriIos.font(e.paint.faccia, e.textSize.toDouble() / Ios.scala)
    private inner class Aiuto : NSObject(), UITextFieldDelegateProtocol, UITextViewDelegateProtocol {
        @ObjCAction fun cambiato() { e.scritto(campo!!.text ?: "") }
        override fun textFieldShouldReturn(textField: UITextField): Boolean { e.invio(); return false }
        override fun textField(textField: UITextField, shouldChangeCharactersInRange: CValue<NSRange>, replacementString: String): Boolean = ok(textField.text ?: "", shouldChangeCharactersInRange, replacementString)
        override fun textViewDidChange(textView: UITextView) { e.scritto(textView.text) }
        override fun textView(textView: UITextView, shouldChangeTextInRange: CValue<NSRange>, replacementText: String): Boolean { if (replacementText == "\n" && (e.imeOptions and 255).let { it == 4 || it == 6 } && e.imeOptions and 0x40000000 == 0 && !e.multiriga) { e.invio(); return false }; return ok(textView.text, shouldChangeTextInRange, replacementText) }
        private fun ok(t: String, r: CValue<NSRange>, n: String): Boolean = t.length - r.useContents { length.toInt() } + n.length <= e.massimo()
    }
    private val aiuto = Aiuto()
    private var campo: UITextField? = null; private var area: UITextView? = null
    override val vista: UIView = if (multi) UITextView(CGRectMake(0.0, 0.0, 10.0, 10.0), null).also { area = it; it.textContainerInset = UIEdgeInsetsMake(0.0, 0.0, 0.0, 0.0); it.textContainer.lineFragmentPadding = 0.0; it.delegate = aiuto; it.font = carattere; it.textColor = colore(e.currentTextColor); it.scrollEnabled = true }
        else UITextField(CGRectMake(0.0, 0.0, 10.0, 10.0)).also { campo = it; it.delegate = aiuto; it.addTarget(aiuto, NSSelectorFromString("cambiato"), UIControlEventEditingChanged); it.font = carattere; it.textColor = colore(e.currentTextColor); it.borderStyle = UITextBorderStyle.UITextBorderStyleNone; it.contentVerticalAlignment = UIControlContentVerticalAlignmentCenter
            it.textAlignment = if (Gravity.orizz(e.gravity) == Gravity.LEFT) NSTextAlignmentLeft else if (Gravity.orizz(e.gravity) == Gravity.RIGHT) NSTextAlignmentRight else NSTextAlignmentCenter }
    private val tratti: UITextInputTraitsProtocol get() = (campo ?: area) as UITextInputTraitsProtocol
    private val scrittura: UITextInputProtocol get() = (campo ?: area) as UITextInputProtocol
    init {
        vista.backgroundColor = UIColor.clearColor; vista.tintColor = colore(android.graphics.Color.parseColor("#FFC83D"))
        val k = e.inputType; val classe = k and 15; val var_ = k and 0xff0; val x = tratti
        campo?.apply { secureTextEntry = e.isPassword; keyboardAppearance = UIKeyboardAppearanceDark; returnKeyType = tasto(); keyboardType = tipo(classe, var_); if (k and InputType.TYPE_TEXT_FLAG_CAP_SENTENCES == 0) autocapitalizationType = UITextAutocapitalizationType.UITextAutocapitalizationTypeNone; if (k and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0 || var_ == 0x10 || classe != 1) { autocorrectionType = UITextAutocorrectionType.UITextAutocorrectionTypeNo; spellCheckingType = UITextSpellCheckingType.UITextSpellCheckingTypeNo } }
        area?.apply { keyboardAppearance = UIKeyboardAppearanceDark; if (k and InputType.TYPE_TEXT_FLAG_CAP_SENTENCES == 0) autocapitalizationType = UITextAutocapitalizationType.UITextAutocapitalizationTypeNone }
    }
    private fun tasto() = when (e.imeOptions and 255) { 4 -> UIReturnKeyType.UIReturnKeySend; 2 -> UIReturnKeyType.UIReturnKeyGo; 5 -> UIReturnKeyType.UIReturnKeyNext; 3 -> UIReturnKeyType.UIReturnKeySearch; else -> UIReturnKeyType.UIReturnKeyDone }
    private fun tipo(c: Int, v: Int): UIKeyboardType = when { c == 2 -> if (e.inputType and 0x2000 != 0) UIKeyboardTypeDecimalPad else UIKeyboardTypeNumberPad; c == 3 -> UIKeyboardTypePhonePad; v == 0x10 -> UIKeyboardTypeURL; v == 0x20 -> UIKeyboardTypeEmailAddress; else -> UIKeyboardTypeDefault }
    private fun posto(p: UITextPosition?) = if (p == null) 0 else scrittura.offsetFromPosition(scrittura.beginningOfDocument, p).toInt()
    override fun comando(nome: String, a: Any?, b: Any?): Any? { when (nome) {
        "testo" -> { val t = a as String; campo?.let { if (it.text != t) it.text = t }; area?.let { if (it.text != t) it.text = t } }
        "da" -> return posto(scrittura.selectedTextRange?.start); "a" -> return posto(scrittura.selectedTextRange?.end)
        "selezione" -> { val s = scrittura; val p = s.positionFromPosition(s.beginningOfDocument, (a as Int).toLong()); val q = s.positionFromPosition(s.beginningOfDocument, (b as Int).toLong()); if (p != null && q != null) s.selectedTextRange = s.textRangeFromPosition(p, q) }
        "fuoco" -> vista.becomeFirstResponder()
    }; return null }
    override fun via() { vista.resignFirstResponder(); super.via() }
}
