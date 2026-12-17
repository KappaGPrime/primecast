package com.kappagprime.primebroadcaster

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File

// Aggiornamenti dell'app installata fuori dal Play Store (versioni di prova): all'apertura controlla se nella
// release del suo canale c'è un APK più nuovo; se sì chiede se aggiornare, lo scarica e apre l'installazione.
// Dal Play Store gli aggiornamenti li fa Google: lì non si controlla niente.
object Updater {
    private var askedThisRun = false

    fun check(activity: Activity) {
        if (askedThisRun || BuildConfig.COMMIT.isEmpty()) return
        val fromPlay = try {
            @Suppress("DEPRECATION")
            activity.packageManager.getInstallerPackageName(activity.packageName) == "com.android.vending"
        } catch (_: Exception) {
            false
        }
        if (fromPlay) return
        askedThisRun = true
        Thread {
            val ch = BuildConfig.CHANNEL
            val info = try {
                val r = Http.request("GET", "https://github.com/KappaGPrime/primecast/releases/download/$ch/app-$ch.json", emptyMap())
                if (r.ok) JSONObject(r.body) else null
            } catch (_: Exception) {
                null
            } ?: return@Thread
            val sha = info.optString("sha")
            val url = info.optString("url")
            if (sha.isEmpty() || url.isEmpty() || sha == BuildConfig.COMMIT) return@Thread
            activity.runOnUiThread {
                if (activity.isFinishing) return@runOnUiThread
                AlertDialog.Builder(activity)
                    .setTitle(L.t("Versione nuova"))
                    .setMessage(L.t("C'è una versione nuova di Prime Broadcaster. Aggiorno adesso?"))
                    .setPositiveButton(L.t("Aggiorna")) { _, _ -> download(activity, url) }
                    .setNegativeButton(L.t("Più tardi"), null)
                    .show()
            }
        }.start()
    }

    private fun download(activity: Activity, url: String) {
        Toast.makeText(activity, "Scarico l'aggiornamento…", Toast.LENGTH_SHORT).show()
        Thread {
            val dir = File(activity.cacheDir, "updates").apply { mkdirs() }
            val apk = File(dir, "PrimeBroadcaster-aggiornamento.apk")
            val ok = try {
                apk.delete()
                Http.download(url, emptyMap(), apk)
                true
            } catch (_: Exception) {
                false
            }
            activity.runOnUiThread {
                if (!ok) {
                    Toast.makeText(activity, L.t("Aggiornamento non scaricato: riprovo alla prossima apertura."), Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                install(activity, apk)
            }
        }.start()
    }

    private fun install(activity: Activity, apk: File) {
        // la prima volta Android chiede il permesso di installare app da Prime Broadcaster
        if (Build.VERSION.SDK_INT >= 26 && !activity.packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(activity)
                .setTitle(L.t("Un permesso, una volta sola"))
                .setMessage(L.t("Per installare l'aggiornamento Android chiede di permettere a Prime Broadcaster di installare app. Accendi l'interruttore, torna indietro e premi di nuovo «Aggiorna»."))
                .setPositiveButton(L.t("Apri")) { _, _ ->
                    askedThisRun = false
                    activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")))
                }
                .setNegativeButton(L.t("Annulla"), null)
                .show()
            return
        }
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.updates", apk)
        val i = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        activity.startActivity(i)
    }
}
