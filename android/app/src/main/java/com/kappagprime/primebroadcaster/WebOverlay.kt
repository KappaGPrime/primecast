package com.kappagprime.primebroadcaster

import android.annotation.SuppressLint
import android.app.Presentation
import android.content.Context
import android.graphics.Color
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.graphics.drawable.ColorDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import org.json.JSONObject

// Una fonte «Browser» delle scene di OBS (per esempio l'AlertBox di StreamElements).
class PcSource(val name: String, val url: String, val width: Int, val height: Int, val scene: String = "") {
    val key get() = "web:" + url.hashCode().toUInt().toString(16)

    fun toJson(): JSONObject = JSONObject().put("name", name).put("url", url).put("w", width).put("h", height)

    companion object {
        fun fromJson(o: JSONObject) = PcSource(o.optString("name"), o.optString("url"), o.optInt("w", 1920), o.optInt("h", 1080))

        fun listFromJson(s: String?): List<PcSource> = try {
            val a = JSONArray(s ?: "[]")
            (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(::fromJson) }.filter { it.url.isNotEmpty() }
        } catch (_: Exception) {
            emptyList()
        }

        fun listToJson(l: List<PcSource>) = JSONArray().apply { l.forEach { put(it.toJson()) } }.toString()

        // Le fonti «Browser» (con indirizzo internet) delle raccolte di scene caricate nel cloud dal plugin.
        fun fetchFromCloud(): List<PcSource> {
            val token = Auth.accessToken() ?: throw java.io.IOException("accesso scaduto")
            val res = Http.request(
                "GET", "${Config.SUPABASE_URL}/rest/v1/collections?select=name,sources:data->collection->sources&order=updated_at.desc",
                Http.supabaseHeaders(token)
            )
            if (!res.ok) throw java.io.IOException("errore ${res.status}")
            val rows = JSONArray(res.body)
            val out = LinkedHashMap<String, PcSource>()
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                val sources = row.optJSONArray("sources") ?: continue
                for (j in 0 until sources.length()) {
                    val s = sources.optJSONObject(j) ?: continue
                    if (s.optString("id") != "browser_source") continue
                    val st = s.optJSONObject("settings") ?: continue
                    if (st.optBoolean("is_local_file", false)) continue
                    val url = st.optString("url")
                    if (!url.startsWith("http")) continue
                    if (out.containsKey(url)) continue
                    out[url] = PcSource(
                        s.optString("name"), url, st.optInt("width", 800).coerceIn(16, 3840),
                        st.optInt("height", 600).coerceIn(16, 2160), row.optString("name")
                    )
                }
            }
            return out.values.toList()
        }
    }
}

// Pagina web (overlay) disegnata sopra la fotocamera: la pagina gira in un display virtuale
// privato dell'app, che finisce in una texture di OpenGL. Animazioni, GIF e video funzionano
// come nel Browser di OBS, anche con l'app in secondo piano.
class WebLayer(private val context: Context, val source: PcSource) {
    companion object {
        private const val TAG = "PB-Web"
    }

    @Volatile var rect = RectF()
    @Volatile var loadError: String? = null

    private val main = Handler(Looper.getMainLooper())
    private var tex = 0
    private var st: SurfaceTexture? = null
    private var surface: Surface? = null
    @Volatile private var frameReady = false
    val matrix = FloatArray(16)
    var hasFrame = false
        private set

    private var display: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var web: WebView? = null

    val textureId get() = tex

    // Thread di OpenGL: prepara la texture la prima volta, poi prende l'ultima immagine della pagina.
    fun glUpdate() {
        if (tex == 0) {
            val t = IntArray(1)
            GLES20.glGenTextures(1, t, 0)
            tex = t[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            val s = SurfaceTexture(tex)
            s.setDefaultBufferSize(source.width, source.height)
            s.setOnFrameAvailableListener { frameReady = true }
            st = s
            val sf = Surface(s)
            surface = sf
            main.post { attach(sf) }
            return
        }
        if (frameReady) {
            frameReady = false
            try {
                st?.updateTexImage()
                st?.getTransformMatrix(matrix)
                hasFrame = true
            } catch (e: Exception) {
                Log.w(TAG, "immagine della pagina: ${e.message}")
            }
        }
    }

    // Thread di OpenGL.
    fun glRelease() {
        if (tex != 0) GLES20.glDeleteTextures(1, intArrayOf(tex), 0)
        tex = 0
        hasFrame = false
        val s = st
        val sf = surface
        st = null
        surface = null
        main.post {
            detach()
            sf?.release()
            s?.release()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun attach(sf: Surface) {
        detach()
        try {
            val dm = context.getSystemService(DisplayManager::class.java)
            // 160 dpi: un pixel della pagina = un pixel dell'immagine (come nel Browser di OBS)
            val vd = dm.createVirtualDisplay("pb-overlay", source.width, source.height, 160, sf, 0)
            display = vd
            val p = Presentation(context, vd.display)
            p.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val w = WebView(p.context)
            w.setBackgroundColor(Color.TRANSPARENT)
            w.settings.javaScriptEnabled = true
            w.settings.domStorageEnabled = true
            w.settings.mediaPlaybackRequiresUserGesture = false // suoni e video degli alert
            w.settings.loadWithOverviewMode = false
            w.settings.useWideViewPort = false
            w.webViewClient = object : WebViewClient() {
                override fun onReceivedError(
                    view: WebView?, request: android.webkit.WebResourceRequest?, error: android.webkit.WebResourceError?
                ) {
                    if (request?.isForMainFrame == true) loadError = error?.description?.toString()
                }
            }
            w.webChromeClient = WebChromeClient()
            p.setContentView(w, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            p.show()
            w.loadUrl(source.url)
            web = w
            presentation = p
        } catch (e: Exception) {
            Log.w(TAG, "overlay ${source.name}: ${e.message}")
            loadError = e.message
        }
    }

    private fun detach() {
        try {
            web?.destroy()
        } catch (_: Exception) {
        }
        web = null
        try {
            presentation?.dismiss()
        } catch (_: Exception) {
        }
        presentation = null
        display?.release()
        display = null
    }

    fun reload() {
        main.post { web?.reload() }
    }
}
