package com.kappagprime.primebroadcaster

import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Passi del passaggio della diretta (telefono ↔ PC) con l'ora: se il passaggio non riesce partono
// a noi come segnalazione, così si vede dove si è fermato senza chiedere niente a chi lo usa.
object Diag {
    private val steps = ArrayList<String>()
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.ITALY)
    private var kind = ""

    @Synchronized
    fun start(what: String) {
        kind = what
        steps.clear()
        step("inizio: $what")
    }

    @Synchronized
    fun step(s: String) {
        if (steps.size > 60) steps.removeAt(0)
        steps.add(fmt.format(Date()) + " " + s)
    }

    @Synchronized
    fun fail(error: String) {
        step("non riuscito: $error")
        val body = JSONObject()
            .put("kind", "passaggio")
            .put("error", "$kind: $error")
            .put("app", BuildConfig.VERSION_NAME)
            .put("build", BuildConfig.VERSION_CODE)
            .put("commit", BuildConfig.COMMIT)
            .put("device", Build.MODEL)
            .put("steps", JSONArray(steps.toList()))
            .toString()
        Thread {
            try {
                val token = Auth.accessToken()
                val h = mutableMapOf("Content-Type" to "application/json")
                if (token != null) h["Authorization"] = "Bearer $token"
                Http.request("POST", Config.FILES_URL + "/v1/report", h, body)
            } catch (_: Exception) {
            }
        }.start()
    }
}
