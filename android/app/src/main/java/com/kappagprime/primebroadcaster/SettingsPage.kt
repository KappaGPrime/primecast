package com.kappagprime.primebroadcaster

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDialog
import org.json.JSONObject

// Impostazioni dell'app, tutte in una pagina (come la bozza). Ogni modifica si salva da sola.
// Si apre toccando il nome dell'account e con la rotellina della Diretta.
class SettingsPage(private val activity: AppCompatActivity, private val host: Host) {
    interface Host {
        fun isLive(): Boolean
        fun signOut()            // chiede conferma
        fun deleteAccount()      // chiede conferma
        fun demoMenu()
        fun openTeam()
        fun teamCount(done: (Int?) -> Unit)
        fun pickMask()
        fun styleMenu()
        fun qualityChanged()     // qualità o microfono cambiati: l'anteprima riparte
        fun openLink(url: String)
        fun licenses()
    }

    private val k = Kit(activity)
    private val main = Handler(Looper.getMainLooper())
    private val prefs = activity.getSharedPreferences("live", Context.MODE_PRIVATE)
    private var dialog: AppCompatDialog? = null

    private fun toast(s: String) = Toast.makeText(activity, s, Toast.LENGTH_LONG).show()

    fun open() {
        if (dialog?.isShowing == true) return
        Cassa.load(activity)
        dialog = k.page(L.t("Impostazioni"), { dialog = null }) { body, d -> fill(body, d) }
    }

    private fun qualityName() = when (prefs.getString("quality", "medium")) { "high" -> "1080p"; "low" -> "480p"; else -> "720p" }
    private fun maskName() = if (java.io.File(activity.filesDir, "handoff_mask.img").isFile) L.t("Scelta") else L.t("Nessuna")

    private fun fill(body: LinearLayout, dlg: AppCompatDialog) {
        body.removeAllViews()
        body.addView(account(dlg))

        // i valori a destra si aggiornano tornando dalla pagina aperta
        val quality = k.value(qualityName())
        val cassa = k.value("")
        fun cassaText() { cassa.text = if (Cassa.on) L.t("Accesi") else L.t("Spenti") }
        cassaText()
        body.addView(k.section(L.t("Diretta dal telefono")))
        body.addView(k.card(listOf(
            k.row(R.drawable.st_video, L.t("Qualità"), L.t("Quanto è nitida la diretta"), quality) { openQuality { quality.text = qualityName() } },
            k.row(R.drawable.st_mirror, L.t("Fotocamera davanti"), L.t("Specchiata o dritta")) { openMirror() },
            k.row(R.drawable.st_audio, L.t("Audio"), L.t("Riduzione del rumore, suoni degli overlay")) { openAudio() },
            k.row(R.drawable.st_chat, L.t("Chat e avvisi a schermo"), L.t("Grandezza, stile, durata")) { openChat() },
            k.row(R.drawable.st_cassa, L.t("Alert dalla cassa"), L.t("Voce e video delle donazioni"), cassa) { CassaPage(activity).open { cassaText() } },
        )))

        val team = k.value("")
        val mask = k.value(maskName())
        if (!Demo.on) host.teamCount { n -> team.text = if (n == null) "" else n.toString() }
        body.addView(k.section(L.t("Insieme al PC")))
        body.addView(k.card(listOf(
            k.row(R.drawable.st_team, L.t("Registi"), L.t("Chi può comandare il tuo OBS"), team) { if (Demo.on) host.demoMenu() else host.openTeam() },
            k.row(R.drawable.st_swap, L.t("Passaggio telefono ↔ PC"), L.t("Immagine che vede il pubblico"), mask) { host.pickMask() },
            k.row(R.drawable.st_layers, L.t("Overlay da OBS"), L.t("Ricaricali se non si aggiornano")) {
                Live.overlay?.reloadWeb()
                toast(if (Live.overlay != null) L.t("Overlay ricaricati.") else L.t("Si ricaricano da soli aprendo la Diretta."))
            },
        )))

        body.addView(k.section(L.t("App")))
        body.addView(k.card(listOf(
            k.row(R.drawable.st_bug, L.t("Segnala un problema")) { report() },
            k.row(R.drawable.st_lock, L.t("Privacy e termini")) {
                AlertDialog.Builder(activity).setItems(arrayOf(L.t("Informativa sulla privacy"), L.t("Termini di servizio"))) { _, i ->
                    host.openLink(Config.FILES_URL + if (i == 0) "/v1/privacy" else "/v1/termini")
                }.pop()
            },
            k.row(R.drawable.st_code, L.t("Licenze open source")) { host.licenses() },
        )))

        val foot = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(k.px(18f), k.px(12f), k.px(18f), 0)
        }
        val del = k.tv(L.t("Elimina account"), 13f, Kit.DANGER, k.semi).apply {
            gravity = Gravity.CENTER_VERTICAL
            setOnClickListener { dlg.dismiss(); host.deleteAccount() }
            visibility = if (Demo.on) View.INVISIBLE else View.VISIBLE
        }
        foot.addView(del, LinearLayout.LayoutParams(0, k.px(44f), 1f))
        foot.addView(k.tv(L.t("Versione ${BuildConfig.VERSION_NAME}"), 12f, Kit.DIM))
        body.addView(foot)
        onMask = { mask.text = maskName() }
    }

    // l'immagine del passaggio si sceglie fuori dalla pagina: al ritorno si aggiorna la scritta
    private var onMask: (() -> Unit)? = null
    fun maskChanged() { onMask?.invoke() }

    private fun account(dlg: AppCompatDialog) = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = k.round(0x0AFFFFFF, 20f, 0x14FFFFFF)
        setPadding(k.px(14f), k.px(12f), k.px(14f), k.px(12f))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { marginStart = k.px(14f); marginEnd = k.px(14f) }
        val name = if (Demo.on) L.t("Prova") else Auth.displayName
        val av = k.tv(name.take(1).uppercase(), 17f, Kit.ON_YELLOW, k.bold).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Kit.YELLOW) }
            if (!Demo.on) Avatar.show(this, Auth.avatarUrl)
        }
        addView(av, LinearLayout.LayoutParams(k.px(42f), k.px(42f)))
        val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        col.addView(k.tv(name, 15f, Kit.TEXT, k.bold))
        val pl = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        if (!Demo.on) pl.addView(View(activity).apply { background = k.round(Platform.color(Auth.platform), 2f) },
            LinearLayout.LayoutParams(k.px(8f), k.px(8f)).apply { marginEnd = k.px(6f) })
        pl.addView(k.tv(if (Demo.on) L.t("Stai provando l'app senza account") else Auth.platformLabel, 12f, Kit.DIM))
        col.addView(pl, LinearLayout.LayoutParams(-2, -2).apply { topMargin = k.px(3f) })
        addView(col, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = k.px(12f); marginEnd = k.px(8f) })
        addView(k.tv(L.t("Esci"), 12.5f, Kit.TEXT, k.semi).apply {
            gravity = Gravity.CENTER
            background = k.round(0, 999f, 0x24FFFFFF)
            setPadding(k.px(16f), 0, k.px(16f), 0)
            setOnClickListener { dlg.dismiss(); if (Demo.on) host.demoMenu() else host.signOut() }
        }, LinearLayout.LayoutParams(-2, k.px(36f)))
    }

    // ---------------------------------------------------------------- pagine

    private fun openQuality(done: () -> Unit) {
        val keys = listOf("high", "medium", "low")
        val before = prefs.getString("quality", "medium")
        k.page(L.t("Qualità"), {
            done()
            if (prefs.getString("quality", "medium") != before) host.qualityChanged()
        }) { b, _ ->
            b.addView(k.card(listOf(k.segBlock(listOf("1080p", "720p", "480p"), keys.indexOf(before).coerceAtLeast(0),
                L.t("1080p con un buon Wi-Fi o il 5G, 720p va bene quasi ovunque, 480p quando la rete è debole. Se la rete peggiora, la qualità scende da sola.") + "\n" +
                    L.t("Si sceglie prima di andare in diretta: durante la live non si può cambiare."), !host.isLive()) {
                prefs.edit().putString("quality", keys[it]).apply()
            })))
        }
    }

    // Specchio della fotocamera davanti: quello che vedi tu e quello che vede il pubblico si scelgono a parte
    private fun openMirror() {
        k.page(L.t("Fotocamera davanti"), {}) { b, _ ->
            b.addView(k.card(listOf(
                k.switchRow(L.t("Specchia quello che vedi tu"), L.t("Accesa ti vedi come allo specchio. Spenta ti vedi come ti vedono gli altri."),
                    prefs.getBoolean("mirror_preview", true)) {
                    prefs.edit().putBoolean("mirror_preview", it).apply()
                    CameraCapture.mirrorPreview = it
                },
                k.switchRow(L.t("Specchia quello che vede il pubblico"), L.t("Vale in diretta e verso OBS. Attenzione: le scritte (magliette, cartelli) si leggono al contrario."),
                    prefs.getBoolean("mirror_output", false)) {
                    prefs.edit().putBoolean("mirror_output", it).apply()
                    CameraCapture.mirrorOutput = it
                },
            )))
        }
    }

    private fun openAudio() {
        val before = prefs.getBoolean("natural", true)
        k.page(L.t("Audio"), { if (prefs.getBoolean("natural", true) != before) host.qualityChanged() }) { b, _ ->
            b.addView(k.card(listOf(
                k.switchRow(L.t("Riduzione del rumore"), L.t("Toglie il rumore di fondo dal microfono (vento, traffico)."), !before, !host.isLive()) {
                    prefs.edit().putBoolean("natural", !it).apply()
                },
                k.switchRow(L.t("Suoni degli overlay in diretta"), L.t("Fa sentire in live i suoni degli avvisi del tuo bot (es. StreamElements)."),
                    prefs.getBoolean("web_sound", true)) { prefs.edit().putBoolean("web_sound", it).apply() },
                k.switchRow(L.t("Bip sul telefono per gli avvisi"), L.t("Solo per te: suona quando arriva un follow, un abbonamento…"),
                    prefs.getBoolean("chime", true)) {
                    prefs.edit().putBoolean("chime", it).apply()
                    Live.chimeOn = it
                },
            )))
        }
    }

    private fun openChat() {
        val scale = Live.overlay?.textScale ?: prefs.getFloat("textScale", 1f)
        val fade = Live.overlay?.chatFade ?: prefs.getBoolean("chatFade", false)
        // prova e posizioni si vedono sull'anteprima: servono con la Diretta aperta
        fun onScreen(run: (LiveOverlay) -> Unit) { Live.overlay?.let(run) ?: toast(L.t("Apri prima la pagina Diretta: si vede lì.")) }
        k.page(L.t("Chat e avvisi a schermo")) { b, _ ->
            b.addView(k.card(listOf(
                k.segBlock(listOf(L.t("Piccolo"), L.t("Medio"), L.t("Grande")), if (scale < 0.9f) 0 else if (scale > 1.15f) 2 else 1,
                    L.t("Grandezza del testo di chat e avvisi.")) {
                    val v = when (it) { 0 -> 0.8f; 2 -> 1.3f; else -> 1f }
                    Live.overlay?.let { o -> o.textScale = v } ?: prefs.edit().putFloat("textScale", v).apply()
                },
                k.switchRow(L.t("I messaggi spariscono dopo 30 secondi"), L.t("Se è spento, restano gli ultimi messaggi."), fade) {
                    Live.overlay?.let { o -> o.chatFade = it } ?: prefs.edit().putBoolean("chatFade", it).apply()
                },
                k.row(R.drawable.st_brush, L.t("Stile di chat e avvisi"), L.t("Classica, bolle, neon, pulita")) { host.styleMenu() },
                k.row(R.drawable.st_bell, L.t("Prova un avviso"), L.t("Per vedere come appare in diretta.")) {
                    onScreen { Live.testAlert(); toast(L.t("Avviso mandato: torna sulla Diretta per vederlo.")) }
                },
                k.row(R.drawable.st_move, L.t("Rimetti chat e avvisi al posto iniziale")) {
                    onScreen { it.resetPositions(); it.onLayoutChanged?.invoke(); toast(L.t("Chat e avvisi rimessi al posto iniziale.")) }
                },
            )))
        }
    }

    // Due righe scritte dall'utente, con versione e modello del telefono (niente altro)
    private fun report() {
        val input = EditText(activity).apply {
            hint = L.t("Cosa è successo? Cosa stavi facendo?")
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 4
            gravity = Gravity.TOP
        }
        val box = LinearLayout(activity).apply { setPadding(k.px(20f), k.px(8f), k.px(20f), 0); addView(input, LinearLayout.LayoutParams(-1, -2)) }
        AlertDialog.Builder(activity).setTitle(L.t("Segnala un problema")).setView(box)
            .setPositiveButton(L.t("Invia")) { _, _ ->
                val text = input.text.toString().trim()
                if (text.isEmpty()) return@setPositiveButton
                val body = JSONObject().put("kind", "segnalazione_android").put("text", text.take(4000)).put("error", text.take(200))
                    .put("login", Auth.login).put("app", BuildConfig.VERSION_NAME).put("build", BuildConfig.VERSION_CODE)
                    .put("device", "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
                    .put("android", android.os.Build.VERSION.RELEASE).toString()
                Thread {
                    val ok = try {
                        val h = mutableMapOf("Content-Type" to "application/json")
                        Auth.accessToken()?.let { h["Authorization"] = "Bearer $it" }
                        Http.request("POST", Config.FILES_URL + "/v1/report", h, body).ok
                    } catch (_: Exception) { false }
                    main.post { toast(if (ok) L.t("Grazie! Segnalazione inviata.") else L.t("Non inviata: controlla la connessione e riprova.")) }
                }.start()
            }
            .setNegativeButton(L.t("Annulla"), null).pop()
    }
}
