// Pagine web vere dell'iPhone (WKWebView) dentro l'app
@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
package pb.ios

import android.webkit.WebView
import kotlinx.cinterop.*
import org.json.JSONArray
import platform.CoreGraphics.*
import platform.Foundation.*
import platform.UIKit.*
import platform.WebKit.*
import platform.darwin.NSObject
import pb.ponte.*

// Le funzioni window.PB.xxx() devono rispondere subito: passano da «prompt», che in una pagina web è l'unica domanda che aspetta la risposta
class AiutoWeb(private val w: WebView) : NSObject(), WKNavigationDelegateProtocol, WKUIDelegateProtocol {
    override fun webView(webView: WKWebView, runJavaScriptTextInputPanelWithPrompt: String, defaultText: String?, initiatedByFrame: WKFrameInfo, completionHandler: (String?) -> Unit) {
        val p = runJavaScriptTextInputPanelWithPrompt; if (!p.startsWith("pb:")) { completionHandler(null); return }
        val (o, n) = p.substring(3).split('.'); val a = try { JSONArray(defaultText ?: "[]") } catch (_: Exception) { JSONArray() }
        completionHandler(try { (w.interfacce[o] as? OggettoJs)?.chiama(n, (0 until a.length()).map { a.opt(it) }) } catch (e: Exception) { null })
    }
    override fun webView(webView: WKWebView, createWebViewWithConfiguration: WKWebViewConfiguration, forNavigationAction: WKNavigationAction, windowFeatures: WKWindowFeatures): WKWebView? { forNavigationAction.request.URL?.let { webView.loadRequest(forNavigationAction.request) }; return null }
    override fun webView(webView: WKWebView, decidePolicyForNavigationAction: WKNavigationAction, decisionHandler: (WKNavigationActionPolicy) -> Unit) {
        val u = decidePolicyForNavigationAction.request.URL?.absoluteString ?: ""; val pr = decidePolicyForNavigationAction.targetFrame?.mainFrame ?: true; val dito = decidePolicyForNavigationAction.navigationType == WKNavigationTypeLinkActivated
        val mia = decidePolicyForNavigationAction.navigationType == WKNavigationTypeOther && u == w.url
        decisionHandler(if (!mia && pr && u.isNotEmpty() && !u.startsWith("about:") && w.chiede(u, pr, dito)) WKNavigationActionPolicy.WKNavigationActionPolicyCancel else WKNavigationActionPolicy.WKNavigationActionPolicyAllow)
    }
    @ObjCSignatureOverride override fun webView(webView: WKWebView, didStartProvisionalNavigation: WKNavigation?) { w.inizia(webView.URL?.absoluteString) }
    @ObjCSignatureOverride override fun webView(webView: WKWebView, didFinishNavigation: WKNavigation?) { w.finita(webView.URL?.absoluteString) }
    @ObjCSignatureOverride override fun webView(webView: WKWebView, didFailProvisionalNavigation: WKNavigation?, withError: NSError) { if (withError.code != NSURLErrorCancelled) w.errore(w.url ?: "", withError.localizedDescription) }
    override fun webViewWebContentProcessDidTerminate(webView: WKWebView) { webView.reload() }
}
fun configura(w: WebView, largaFissa: Int = 0): WKWebViewConfiguration = WKWebViewConfiguration().apply {
    allowsInlineMediaPlayback = true; mediaTypesRequiringUserActionForPlayback = if (w.settings.mediaPlaybackRequiresUserGesture) WKAudiovisualMediaTypeAll else WKAudiovisualMediaTypeNone
    // senza questa riga l'iPhone impagina largo 980 e poi rimpicciolisce: Android usa la larghezza vera
    // (pagine della diretta: larghe quanto l'immagine, un punto della pagina = un punto dell'immagine)
    if (largaFissa > 0) userContentController.addUserScript(WKUserScript("(function(){var m=document.querySelector('meta[name=viewport]');if(!m){m=document.createElement('meta');m.name='viewport';(document.head||document.documentElement).appendChild(m)}m.content='width=$largaFissa,initial-scale=${1 / Ios.scala},minimum-scale=0.1'})()", WKUserScriptInjectionTime.WKUserScriptInjectionTimeAtDocumentEnd, true))
    else userContentController.addUserScript(WKUserScript("if(!document.querySelector('meta[name=viewport]')){var m=document.createElement('meta');m.name='viewport';m.content='width=device-width,initial-scale=1';(document.head||document.documentElement).appendChild(m)}", WKUserScriptInjectionTime.WKUserScriptInjectionTimeAtDocumentEnd, true))
    for ((n, o) in w.interfacce) if (o is OggettoJs) userContentController.addUserScript(WKUserScript("window.$n={" + o.nomi.joinToString(",") { "$it:function(){return prompt('pb:$n.$it',JSON.stringify([].slice.call(arguments)))}" } + "};", WKUserScriptInjectionTime.WKUserScriptInjectionTimeAtDocumentStart, false))
}
class WebIos(f: FinestraIos, private val w: WebView) : NativaIos(f, w, true) {
    private val scatola = UIView(CGRectMake(0.0, 0.0, 1.0, 1.0)); override val vista get() = scatola
    private var k: WKWebView? = null; private val aiuto = AiutoWeb(w); private var fondo = -1
    private fun web(): WKWebView = k ?: WKWebView(scatola.bounds, configura(w)).also { k = it; it.navigationDelegate = aiuto; it.UIDelegate = aiuto; it.autoresizingMask = UIViewAutoresizingFlexibleWidth or UIViewAutoresizingFlexibleHeight; it.scrollView.contentInsetAdjustmentBehavior = UIScrollViewContentInsetAdjustmentBehavior.UIScrollViewContentInsetAdjustmentNever; it.scrollView.bounces = false; w.settings.userAgentString?.let { u -> it.customUserAgent = u }; tinta(it); scatola.addSubview(it) }
    private fun tinta(x: WKWebView) { val c = colore(fondo); x.opaque = fondo ushr 24 == 255; x.backgroundColor = c; x.scrollView.backgroundColor = c }
    override fun comando(nome: String, a: Any?, b: Any?): Any? { when (nome) {
        "fondo" -> { fondo = a as Int; k?.let { tinta(it) } }
        "apri" -> { val u = NSURL.URLWithString(a as String) ?: return null; val r = NSMutableURLRequest(u); (b as? Map<*, *>)?.forEach { (x, y) -> r.setValue(y.toString(), x.toString()) }; web().loadRequest(r) }
        "html" -> web().loadHTMLString(a as String, (b as? String)?.let { NSURL.URLWithString(it) })
        "js" -> { @Suppress("UNCHECKED_CAST") val f = b as? (String) -> Unit; web().evaluateJavaScript(a as String) { r, _ -> f?.invoke(js(r)) } }
        "ricarica" -> k?.reload(); "ferma" -> k?.stopLoading(); "indietro" -> k?.goBack(); "puo_indietro" -> return k?.canGoBack == true
        "vuota" -> { k?.stopLoading(); k?.loadHTMLString("", null); k?.removeFromSuperview(); k = null }
    }; return null }
    private fun js(r: Any?): String = when (r) { null -> "null"; is String -> org.json.JSONObject.quote(r); else -> r.toString() }
    override fun via() { k?.stopLoading(); k?.navigationDelegate = null; k?.UIDelegate = null; super.via() }
}
