package com.kappagprime.primebroadcaster

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.widget.TextView
import androidx.core.graphics.drawable.RoundedBitmapDrawableFactory
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

// Immagine del canale (avatar di Twitch/Kick/YouTube) nei cerchi dell'account: Home e barra in alto.
// Scaricata una volta e tenuta nella cartella dell'app; finché non c'è resta l'iniziale colorata.
object Avatar {
    private val main = Handler(Looper.getMainLooper())
    private var url = ""
    private var bitmap: Bitmap? = null
    private var loading = false
    private val waiting = mutableListOf<TextView>()

    private fun file(ctx: Context) = File(ctx.filesDir, "avatar.img")

    fun show(view: TextView, avatarUrl: String) {
        if (avatarUrl.isEmpty()) return
        if (avatarUrl != url) {
            url = avatarUrl
            bitmap = null
            loading = false
        }
        bitmap?.let { return apply(view, it) }
        if (view !in waiting) waiting += view
        if (loading) return
        loading = true
        val ctx = view.context.applicationContext
        val want = avatarUrl
        Thread({
            var b: Bitmap? = null
            val f = file(ctx)
            val tag = File(ctx.filesDir, "avatar.url")
            try {
                if (f.exists() && tag.exists() && tag.readText() == want) b = BitmapFactory.decodeFile(f.path)
            } catch (_: Exception) {
            }
            if (b == null) try {
                val c = URL(want).openConnection() as HttpURLConnection
                c.connectTimeout = 8000
                c.readTimeout = 8000
                val bytes = c.inputStream.use { it.readBytes() }
                b = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                if (b != null) {
                    f.writeBytes(bytes)
                    tag.writeText(want)
                }
            } catch (_: Exception) {
            }
            main.post {
                if (want != url) return@post
                loading = false
                bitmap = b
                if (b != null) waiting.forEach { apply(it, b) }
                waiting.clear()
            }
        }, "pb-avatar").start()
    }

    private fun apply(view: TextView, b: Bitmap) {
        val d = RoundedBitmapDrawableFactory.create(view.resources, b).apply { isCircular = true }
        view.backgroundTintList = null
        view.background = d
        view.text = ""
    }
}
