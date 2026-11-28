package com.kappagprime.primebroadcaster

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

class HttpResult(val status: Int, val body: String) {
    val ok get() = status in 200..299
}

// Richieste HTTP semplici e bloccanti: da usare solo fuori dal thread dell'interfaccia.
object Http {
    @Throws(IOException::class)
    fun request(method: String, url: String, headers: Map<String, String>, body: String? = null): HttpResult {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            for ((k, v) in headers) conn.setRequestProperty(k, v)
            if (body != null) {
                conn.doOutput = true
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val status = conn.responseCode
            val stream = if (status >= 400) conn.errorStream else conn.inputStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            return HttpResult(status, text)
        } finally {
            conn.disconnect()
        }
    }

    fun supabaseHeaders(token: String? = null): Map<String, String> {
        val h = mutableMapOf("apikey" to Config.SUPABASE_KEY, "Content-Type" to "application/json")
        if (token != null) h["Authorization"] = "Bearer $token"
        return h
    }
}
