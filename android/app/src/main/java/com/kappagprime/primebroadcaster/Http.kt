package com.kappagprime.primebroadcaster

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

class HttpResult(val status: Int, val body: String) {
    val ok get() = status in 200..299
}

// Richieste HTTP semplici e bloccanti: da usare solo fuori dal thread dell'interfaccia.
// Con OkHttp: il metodo PATCH (titolo e categoria su Twitch) con HttpURLConnection non esiste.
object Http {
    // Base unica: tutti i collegamenti dell'app usano gli stessi thread e la stessa memoria (prima ogni parte
    // dell'app se ne creava una copia intera)
    val base = OkHttpClient()

    private val client = base.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    @Throws(IOException::class)
    fun request(method: String, url: String, headers: Map<String, String>, body: String? = null): HttpResult {
        val b = Request.Builder().url(url)
        for ((k, v) in headers) b.header(k, v)
        val type = (headers["Content-Type"] ?: "application/json").toMediaType()
        val rb = when {
            body != null -> body.toRequestBody(type)
            method == "POST" || method == "PUT" || method == "PATCH" -> ByteArray(0).toRequestBody(null)
            else -> null
        }
        b.method(method, rb)
        client.newCall(b.build()).execute().use { res ->
            return HttpResult(res.code, res.body?.string() ?: "")
        }
    }

    // Scarica un file (overlay delle scene) senza tenerlo tutto in memoria.
    @Throws(IOException::class)
    fun download(url: String, headers: Map<String, String>, dest: File) {
        val b = Request.Builder().url(url)
        for ((k, v) in headers) b.header(k, v)
        val long = client.newBuilder().readTimeout(120, TimeUnit.SECONDS).build()
        long.newCall(b.build()).execute().use { res ->
            if (!res.isSuccessful) throw IOException("errore ${res.code}")
            val tmp = File(dest.path + ".part")
            dest.parentFile?.mkdirs()
            res.body!!.byteStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
            if (!tmp.renameTo(dest)) throw IOException(L.t("file non salvato"))
        }
    }

    fun supabaseHeaders(token: String? = null): Map<String, String> {
        val h = mutableMapOf("apikey" to Config.SUPABASE_KEY, "Content-Type" to "application/json")
        if (token != null) h["Authorization"] = "Bearer $token"
        return h
    }
}
