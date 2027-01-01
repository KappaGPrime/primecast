package android.webkit

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.AttributeSet
import android.view.VistaNativa
import pb.ponte.sistema

@Target(AnnotationTarget.FUNCTION) annotation class JavascriptInterface
class WebResourceRequest(val url: Uri, val isForMainFrame: Boolean = true, val method: String = "GET", val requestHeaders: Map<String, String> = emptyMap(), private val g: Boolean = true) { fun hasGesture() = g; val isRedirect = false }
class WebResourceResponse(val mimeType: String?, val encoding: String?, val data: java.io.InputStream?) { constructor(m: String?, e: String?, c: Int, r: String, h: Map<String, String>?, d: java.io.InputStream?) : this(m, e, d) }
class WebResourceError(val errorCode: Int = -1, val description: CharSequence = "")
class ConsoleMessage(private val m: String) { fun message() = m; fun lineNumber() = 0; fun sourceId() = "" }
class RenderProcessGoneDetail { fun didCrash() = true }
open class WebViewClient { open fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean = false; open fun onPageStarted(v: WebView, u: String?, b: Bitmap?) {}; open fun onPageFinished(v: WebView?, u: String?) {}; open fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {}; open fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? = null; open fun onRenderProcessGone(v: WebView?, d: RenderProcessGoneDetail?): Boolean = false; open fun onReceivedHttpError(v: WebView?, r: WebResourceRequest?, e: WebResourceResponse?) {} }
open class WebChromeClient { open fun onConsoleMessage(m: ConsoleMessage?): Boolean = false; open fun onProgressChanged(v: WebView?, p: Int) {}; open fun onPermissionRequest(r: PermissionRequest?) {} }
class PermissionRequest { val resources = arrayOf<String>(); fun grant(a: Array<String>) {}; fun deny() {} }
class CookieManager private constructor() { companion object { private val u = CookieManager(); fun getInstance() = u }; fun setAcceptCookie(b: Boolean) {}; fun setAcceptThirdPartyCookies(v: WebView, b: Boolean) {}; fun flush() {}; fun getCookie(s: String): String? = sistema.altro("cookie", s) as? String; fun removeAllCookies(f: ValueCallback<Boolean>?) { sistema.altro("cookie_via"); f?.onReceiveValue(true) }; fun setCookie(a: String, b: String) {} }
fun interface ValueCallback<T> { fun onReceiveValue(v: T) }
class WebSettings { var javaScriptEnabled = false; var domStorageEnabled = false; var databaseEnabled = false; var mediaPlaybackRequiresUserGesture = true; var allowFileAccess = false; var allowContentAccess = false; var allowFileAccessFromFileURLs = false; var allowUniversalAccessFromFileURLs = false; var loadWithOverviewMode = false; var useWideViewPort = false; var mixedContentMode = 0; var cacheMode = 0; var userAgentString: String? = null; var textZoom = 100; var builtInZoomControls = false; var displayZoomControls = false; var blockNetworkLoads = false; var defaultTextEncodingName = ""; var javaScriptCanOpenWindowsAutomatically = false; var setSupportZoom = false; var standardFontFamily = ""; var offscreenPreRaster = false; var defaultFontSize = 16
    fun setSupportZoom(b: Boolean) {}; fun setSupportMultipleWindows(b: Boolean) {}; fun setGeolocationEnabled(b: Boolean) {}
    companion object { const val MIXED_CONTENT_ALWAYS_ALLOW = 0; const val LOAD_DEFAULT = -1; const val LOAD_NO_CACHE = 2; const val LOAD_CACHE_ELSE_NETWORK = 1
        fun getDefaultUserAgent(c: Context) = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1" } }
// Pagina web: sotto c'è quella vera dell'iPhone (WKWebView), nel posto giusto
open class WebView(c: Context, a: AttributeSet? = null) : VistaNativa(c, a, "web") {
    val settings = WebSettings()
    var webViewClient: WebViewClient = WebViewClient(); var webChromeClient: WebChromeClient? = null
    private val dopo = ArrayList<() -> Unit>(); private var html: String? = null; private var base: String? = null
    var url: String? = null; internal set
    val title: String? get() = null
    var progress = 100
    private val oggetti = LinkedHashMap<String, Any>()
    val interfacce: Map<String, Any> get() = oggetti
    fun addJavascriptInterface(o: Any, n: String) { oggetti[n] = o; nativa?.comando("oggetto", n) }
    fun removeJavascriptInterface(n: String) { oggetti.remove(n) }
    private fun fai(f: () -> Unit) { if (nativa == null) { dopo.add(f); creaSubito() } else f() }
    override fun nativaPronta(n: pb.ponte.Nativa) { n.comando("prepara", this); for (k in oggetti.keys) n.comando("oggetto", k); n.comando("fondo", fondo); val l = dopo.toList(); dopo.clear(); for (f in l) sistema.principale(0) { f() } }
    private var fondo = -1
    override fun setBackgroundColor(c: Int) { fondo = c; nativa?.comando("fondo", c) }
    fun loadUrl(u: String) { if (u.startsWith("javascript:")) { evaluateJavascript(u.substring(11), null); return }; url = u; fai { nativa?.comando("apri", u) } }
    fun loadUrl(u: String, h: Map<String, String>) { url = u; fai { nativa?.comando("apri", u, h) } }
    fun postUrl(u: String, d: ByteArray) = loadUrl(u)
    fun loadData(d: String, m: String?, e: String?) = loadDataWithBaseURL(null, d, m, e, null)
    fun loadDataWithBaseURL(b: String?, d: String, m: String?, e: String?, h: String?) { html = d; base = b; url = b; fai { nativa?.comando("html", d, b) } }
    fun evaluateJavascript(s: String, r: ValueCallback<String>?) { fai { nativa?.comando("js", s, { v: String -> r?.onReceiveValue(v); Unit }) } }
    fun reload() { nativa?.comando("ricarica") }; fun stopLoading() { nativa?.comando("ferma") }; fun goBack() { nativa?.comando("indietro") }; fun canGoBack() = nativa?.comando("puo_indietro") == true
    fun clearCache(b: Boolean) {}; fun clearHistory() {}; fun clearFormData() {}; fun onPause() {}; fun onResume() {}; fun pauseTimers() {}; fun resumeTimers() {}
    fun destroy() { dopo.clear(); nativa?.comando("vuota") }
    fun setInitialScale(i: Int) {}; fun setLayerTypeVuoto() {}
    override fun serve() = super.serve()
    override fun draw(c: android.graphics.Canvas) { background?.draw(c) }
    companion object { fun setWebContentsDebuggingEnabled(b: Boolean) {} }
    // avvisi dalla pagina vera
    fun inizia(u: String?) { url = u; webViewClient.onPageStarted(this, u, null) }
    fun finita(u: String?) { url = u; webViewClient.onPageFinished(this, u) }
    fun chiede(u: String, principale: Boolean, dito: Boolean): Boolean = webViewClient.shouldOverrideUrlLoading(this, WebResourceRequest(Uri.parse(u), principale, g = dito))
    fun errore(u: String, t: String) { webViewClient.onReceivedError(this, WebResourceRequest(Uri.parse(u)), WebResourceError(-2, t)) }
}
