package com.kappagprime.primebroadcaster

import android.app.Activity
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.FileProvider
import androidx.core.content.res.ResourcesCompat
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

// Aggiornamenti dell'app installata fuori dal Play Store (versioni di prova).
// Appena si apre l'app si controlla la release del suo canale: se c'è una versione nuova compare sopra a tutto
// la schermata «Devi aggiornare l'app» con il tasto Aggiorna e la barra di avanzamento; scaricata, si apre
// l'installazione di Android e poi si rientra nell'app nuova. Se lo scaricamento non riesce si riprova
// (riprende da dove si era fermato); dopo un errore compare anche «Entra senza aggiornare», così non si
// resta mai chiusi fuori (es. in diretta con la rete che non va).
// Dal Play Store gli aggiornamenti li fa Google: lì non si controlla niente.
object Updater {
    private const val STABLE_NAME = "PrimeBroadcaster-Android-%s.apk"
    @Volatile private var checking = false
    private var skippedSha: String? = null
    private var screen: View? = null
    // Dopo «Installa»: se si torna nell'app e questa è ancora la versione vecchia, l'installazione non c'è stata
    // (quando Android aggiorna l'app chiude per forza quella vecchia, quindi qui non si tornerebbe).
    private var installAt = 0L
    private var msgView: TextView? = null
    private var goView: TextView? = null

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    fun check(activity: Activity) {
        if (BuildConfig.PLAY) return // versione del Play Store: gli aggiornamenti li fa Google Play
        if (checking || BuildConfig.COMMIT.isEmpty()) return
        val fromPlay = try {
            @Suppress("DEPRECATION")
            activity.packageManager.getInstallerPackageName(activity.packageName) == "com.android.vending"
        } catch (_: Exception) {
            false
        }
        if (fromPlay) return
        if (screen?.isAttachedToWindow == true) return
        checking = true
        Thread {
            val ch = BuildConfig.CHANNEL
            val info = try {
                val r = Http.request("GET", "https://github.com/KappaGPrime/primecast/releases/download/$ch/app-$ch.json", emptyMap())
                if (r.ok) JSONObject(r.body) else null
            } catch (_: Exception) {
                null
            }
            checking = false
            info ?: return@Thread
            val sha = info.optString("sha")
            val url = info.optString("url")
            if (sha.isEmpty() || url.isEmpty() || sha == BuildConfig.COMMIT || sha == skippedSha) return@Thread
            val fallback = "https://github.com/KappaGPrime/primecast/releases/download/$ch/" + STABLE_NAME.format(ch)
            activity.runOnUiThread {
                if (!activity.isFinishing && !activity.isDestroyed) show(activity, sha, listOf(url, fallback))
            }
        }.start()
    }

    // ---------------------------------------------------------------- schermata
    private fun show(activity: Activity, sha: String, urls: List<String>) {
        if (screen?.isAttachedToWindow == true) return
        val d = activity.resources.displayMetrics.density
        fun px(v: Float) = (v * d).toInt()
        val grotesk = ResourcesCompat.getFont(activity, R.font.space_grotesk_semibold)
        val inter = ResourcesCompat.getFont(activity, R.font.inter_regular)
        val interBold = ResourcesCompat.getFont(activity, R.font.inter_bold)
        fun round(color: Int, r: Float) = GradientDrawable().apply { cornerRadius = r * d; setColor(color) }

        val root = FrameLayout(activity).apply {
            setBackgroundColor(0xF20A0A0F.toInt())
            isClickable = true // sotto non si tocca niente
            isFocusable = true
            elevation = 100 * d
        }
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(px(28f), px(28f), px(28f), px(24f))
            background = round(0xFF14141B.toInt(), 28f).apply { setStroke(px(1f), 0x1AFFFFFF) }
        }
        val logo = TextView(activity).apply {
            text = "⬆"
            textSize = 26f
            setTextColor(0xFF14110A.toInt())
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFFFFC83D.toInt()) }
        }
        box.addView(logo, LinearLayout.LayoutParams(px(64f), px(64f)))
        box.addView(TextView(activity).apply {
            text = L.t("Devi aggiornare l'app")
            textSize = 22f
            typeface = grotesk
            setTextColor(0xFFF4F4F7.toInt())
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(18f) })
        val msg = TextView(activity).apply {
            text = L.t("C'è una versione nuova di Prime Broadcaster. Aggiornala e poi entri.")
            textSize = 14f
            typeface = inter
            setTextColor(0xFFA6A6B5.toInt())
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.2f)
        }
        box.addView(msg, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8f) })
        val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progress = 0
            progressTintList = android.content.res.ColorStateList.valueOf(0xFFFFC83D.toInt())
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(0x22FFFFFF)
            visibility = View.INVISIBLE
        }
        box.addView(bar, LinearLayout.LayoutParams(-1, px(8f)).apply { topMargin = px(22f) })
        val pct = TextView(activity).apply {
            textSize = 12f
            typeface = inter
            setTextColor(0xFFA6A6B5.toInt())
            gravity = Gravity.CENTER
            visibility = View.INVISIBLE
        }
        box.addView(pct, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(6f) })
        val go = TextView(activity).apply {
            text = L.t("Aggiorna")
            textSize = 16f
            typeface = interBold
            setTextColor(0xFF14110A.toInt())
            gravity = Gravity.CENTER
            background = round(0xFFFFC83D.toInt(), 18f)
            isClickable = true
        }
        box.addView(go, LinearLayout.LayoutParams(-1, px(54f)).apply { topMargin = px(14f) })
        Fx.press(go)
        val skip = TextView(activity).apply {
            text = L.t("Entra senza aggiornare")
            textSize = 13f
            typeface = inter
            setTextColor(0xFF8C8C9C.toInt())
            gravity = Gravity.CENTER
            setPadding(0, px(12f), 0, px(2f))
            visibility = View.GONE
            isClickable = true
        }
        box.addView(skip, LinearLayout.LayoutParams(-1, -2))
        msgView = msg
        goView = go
        root.addView(box, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).apply { leftMargin = px(24f); rightMargin = px(24f) })
        (activity.window.decorView as ViewGroup).addView(root, ViewGroup.LayoutParams(-1, -1))
        screen = root
        root.alpha = 0f
        root.animate().alpha(1f).setDuration(220).start()
        box.scaleX = 0.9f; box.scaleY = 0.9f
        box.animate().scaleX(1f).scaleY(1f).setDuration(420).setInterpolator(android.view.animation.OvershootInterpolator(1.6f)).start()

        var busy = false
        fun close() {
            root.animate().alpha(0f).setDuration(180).withEndAction { (root.parent as? ViewGroup)?.removeView(root) }.start()
            screen = null
        }
        skip.setOnClickListener {
            skippedSha = sha // per questa volta; alla prossima apertura dell'app si richiede
            close()
        }
        go.setOnClickListener {
            if (busy) return@setOnClickListener
            busy = true
            go.alpha = 0.5f
            go.text = L.t("Scarico…")
            bar.visibility = View.VISIBLE
            pct.visibility = View.VISIBLE
            pct.text = "0%"
            msg.text = L.t("Non chiudere l'app: ci vuole poco.")
            Thread {
                val dir = File(activity.cacheDir, "updates").apply { mkdirs() }
                // via i file delle versioni vecchie (23 MB l'uno)
                dir.listFiles()?.filter { !it.name.startsWith("PrimeBroadcaster-$sha") }?.forEach { it.delete() }
                val apk = File(dir, "PrimeBroadcaster-$sha.apk")
                val err = download(urls, apk) { done, total ->
                    activity.runOnUiThread {
                        if (total > 0) {
                            bar.progress = (done * 1000 / total).toInt()
                            pct.text = "${done * 100 / total}% · ${"%.1f".format(done / 1048576.0)} di ${"%.1f".format(total / 1048576.0)} MB"
                        } else pct.text = "${"%.1f".format(done / 1048576.0)} MB"
                    }
                }
                activity.runOnUiThread {
                    busy = false
                    go.alpha = 1f
                    if (err != null) {
                        go.text = L.t("Riprova")
                        msg.text = L.t("Aggiornamento non scaricato ($err). Premi Riprova: riparte da dove si era fermato.")
                        skip.visibility = View.VISIBLE
                        return@runOnUiThread
                    }
                    bar.progress = 1000
                    pct.text = "100%"
                    go.text = L.t("Installa")
                    msg.text = L.t("Scaricato. Ora conferma l'installazione di Android.")
                    go.setOnClickListener { install(activity, apk) }
                    install(activity, apk)
                }
            }.start()
        }
    }

    // Scarica con ripresa: se la rete si interrompe riprende dal punto in cui era arrivato (fino a 5 volte);
    // se l'indirizzo con la data non c'è più (versione appena sostituita) usa quello fisso della release.
    private fun download(urls: List<String>, dest: File, progress: (Long, Long) -> Unit): String? {
        val part = File(dest.path + ".part")
        var lastErr = "rete"
        for (url in urls) {
            var tries = 0
            while (tries < 5) {
                tries++
                val have = if (part.exists()) part.length() else 0L
                val req = Request.Builder().url(url).apply { if (have > 0) header("Range", "bytes=$have-") }.build()
                try {
                    http.newCall(req).execute().use { res ->
                        if (res.code == 404 || res.code == 410) { lastErr = "file non trovato"; tries = 99; return@use }
                        if (res.code == 416) { part.delete(); return@use } // pezzo vecchio di un'altra versione: da capo
                        if (!res.isSuccessful) throw IOException("errore ${res.code}")
                        val resumed = res.code == 206 && have > 0
                        if (!resumed && have > 0) part.delete()
                        val body = res.body ?: throw IOException("risposta vuota")
                        val total = if (resumed) have + body.contentLength() else body.contentLength()
                        var done = if (resumed) have else 0L
                        var lastTick = 0L
                        FileOutputStream(part, resumed).use { out ->
                            body.byteStream().use { input ->
                                val buf = ByteArray(64 * 1024)
                                while (true) {
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    out.write(buf, 0, n)
                                    done += n
                                    val now = System.currentTimeMillis()
                                    if (now - lastTick > 150) { lastTick = now; progress(done, total) }
                                }
                            }
                        }
                        progress(done, total)
                        if (total > 0 && done < total) throw IOException("interrotto")
                        dest.delete()
                        if (!part.renameTo(dest)) throw IOException("file non salvato")
                        return null
                    }
                } catch (e: Exception) {
                    lastErr = e.message ?: "rete"
                    try { Thread.sleep(1500L * tries) } catch (_: InterruptedException) {}
                }
            }
            // con l'altro indirizzo si riparte da capo (potrebbe essere un file diverso)
            part.delete()
        }
        return lastErr
    }

    private fun install(activity: Activity, apk: File) {
        // la prima volta Android chiede il permesso di installare app da Prime Broadcaster
        if (Build.VERSION.SDK_INT >= 26 && !activity.packageManager.canRequestPackageInstalls()) {
            androidx.appcompat.app.AlertDialog.Builder(activity)
                .setTitle(L.t("Un permesso, una volta sola"))
                .setMessage(L.t("Per installare l'aggiornamento Android chiede di permettere a Prime Broadcaster di installare app. Accendi l'interruttore, torna indietro e premi «Installa»."))
                .setPositiveButton(L.t("Apri")) { _, _ ->
                    activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")))
                }
                .setNegativeButton(L.t("Annulla"), null)
                .pop()
            return
        }
        installAt = System.currentTimeMillis()
        activity.getSharedPreferences("updater", Activity.MODE_PRIVATE).edit().putLong("install_at", installAt).apply()
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.updates", apk)
        val i = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        activity.startActivity(i)
    }

    // All'apertura (anche al ritorno dalla finestra di installazione di Android):
    // - versione vecchia ancora aperta dopo «Installa» → l'installazione non è avvenuta: si dice chiaro;
    // - prima apertura di una versione nuova → «App aggiornata», così si vede che l'aggiornamento è andato.
    fun onStart(activity: Activity) {
        val prefs = activity.getSharedPreferences("updater", Activity.MODE_PRIVATE)
        if (installAt > 0 && screen?.isAttachedToWindow == true && System.currentTimeMillis() - installAt > 1500) {
            installAt = 0
            msgView?.text = L.t("L'aggiornamento non è stato installato. Premi «Installa» e nella finestra di Android premi «Aggiorna».")
            goView?.text = L.t("Installa")
        }
        UpdatedReceiver.clearNotice(activity)
        val last = prefs.getString("last_commit", "") ?: ""
        val now = BuildConfig.COMMIT
        if (now.isEmpty() || last == now) return
        prefs.edit().putString("last_commit", now).remove("install_at").apply()
        if (last.isEmpty()) return // primo avvio in assoluto: niente da dire
        showUpdated(activity)
    }

    private fun showUpdated(activity: Activity) {
        val d = activity.resources.displayMetrics.density
        val root = FrameLayout(activity).apply {
            setBackgroundColor(0xF20A0A0F.toInt())
            isClickable = true
            elevation = 100 * d
        }
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding((28 * d).toInt(), (28 * d).toInt(), (28 * d).toInt(), (26 * d).toInt())
            background = GradientDrawable().apply { cornerRadius = 28 * d; setColor(0xFF14141B.toInt()); setStroke((1 * d).toInt(), 0x1AFFFFFF) }
        }
        box.addView(TextView(activity).apply {
            text = "✓"
            textSize = 28f
            setTextColor(0xFF0A1A10.toInt())
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFF3DDC84.toInt()) }
        }, LinearLayout.LayoutParams((64 * d).toInt(), (64 * d).toInt()))
        box.addView(TextView(activity).apply {
            text = L.t("App aggiornata")
            textSize = 22f
            typeface = ResourcesCompat.getFont(activity, R.font.space_grotesk_semibold)
            setTextColor(0xFFF4F4F7.toInt())
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = (18 * d).toInt() })
        box.addView(TextView(activity).apply {
            text = L.t("Stai usando la versione nuova di Prime Broadcaster.")
            textSize = 14f
            typeface = ResourcesCompat.getFont(activity, R.font.inter_regular)
            setTextColor(0xFFA6A6B5.toInt())
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (8 * d).toInt() })
        root.addView(box, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).apply { leftMargin = (24 * d).toInt(); rightMargin = (24 * d).toInt() })
        (activity.window.decorView as ViewGroup).addView(root, ViewGroup.LayoutParams(-1, -1))
        root.alpha = 0f
        root.animate().alpha(1f).setDuration(220).start()
        box.scaleX = 0.9f; box.scaleY = 0.9f
        box.animate().scaleX(1f).scaleY(1f).setDuration(420).setInterpolator(android.view.animation.OvershootInterpolator(1.6f)).start()
        fun close() {
            if (root.parent == null) return
            root.animate().alpha(0f).setDuration(200).withEndAction { (root.parent as? ViewGroup)?.removeView(root) }.start()
        }
        root.setOnClickListener { close() }
        root.postDelayed({ close() }, 2200)
    }
}
