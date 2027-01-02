package com.kappagprime.primebroadcaster

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.navigation.NavigationBarView
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch

class MainActivity : AppCompatActivity() {
    // Le pagine (Invia, Diretta, Regia, e la versione girata) hanno viste con lo stesso nome in punti diversi:
    // Android, riaprendo l'app o girando il telefono, provava a rimettere lo stato di una vista dentro un'altra
    // e l'app si chiudeva. Lo stato delle schermate lo ricostruiamo noi dalle impostazioni salvate.
    override fun onRestoreInstanceState(savedInstanceState: android.os.Bundle) {
        savedInstanceState.remove("android:viewHierarchyState")
        super.onRestoreInstanceState(savedInstanceState)
    }

    override fun dispatchTouchEvent(e: android.view.MotionEvent): Boolean {
        if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN || e.actionMasked == android.view.MotionEvent.ACTION_UP) {
            Fx.touchX = e.rawX
            Fx.touchY = e.rawY
            Fx.touchAt = android.os.SystemClock.uptimeMillis()
        }
        return super.dispatchTouchEvent(e)
    }

    companion object {
        private var crashGuard = false
        private const val LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }

    private lateinit var accountText: TextView
    private lateinit var loginButton: MaterialButton
    private lateinit var modeGroup: RadioGroup
    private lateinit var qualityGroup: RadioGroup
    private lateinit var frontSwitch: MaterialSwitch
    private lateinit var naturalSwitch: MaterialSwitch
    private lateinit var naturalHint: TextView
    private lateinit var hevcSwitch: MaterialSwitch
    private lateinit var screenHint: TextView
    private lateinit var startButton: MaterialButton
    private lateinit var switchButton: MaterialButton
    private lateinit var statusText: TextView
    private lateinit var previewBox: View
    private lateinit var preview: SurfaceView

    private val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }
    private var loggingIn = false
    private var previewAttached = false
    private var started = false
    // Anteprima della fotocamera prima di inviare (così si vede cosa si sta inquadrando)
    private var idleCam: CameraCapture? = null
    private var idleWasRunning = false
    private var idleNotBefore = 0L // appena fermato l'invio, la fotocamera si sta ancora chiudendo
    private var wasRunning = false
    private val stateListener: () -> Unit = { refresh() }
    private lateinit var regia: RegiaController
    private lateinit var live: LiveController
    private lateinit var home: HomeController
    // Impostazioni, tutte in una pagina: dal nome dell'account e dalla rotellina della Diretta
    private val settings by lazy {
        SettingsPage(this, object : SettingsPage.Host {
            override fun isLive() = live.live()
            override fun signOut() { loginButton.performClick() }
            override fun deleteAccount() = askAccountDeletion()
            override fun demoMenu() = this@MainActivity.demoMenu()
            override fun openTeam() = regia.openTeam()
            override fun teamCount(done: (Int?) -> Unit) = regia.teamCount(done)
            override fun pickMask() = live.pickMask()
            override fun styleMenu() = live.styleMenu()
            override fun qualityChanged() = live.qualityChanged()
            override fun openLink(url: String) = this@MainActivity.openLink(url)
            override fun licenses() = showLicenses()
        })
    }
    private var onAir = false
    private var fullScreen = false
    private var navOver = false
    private var navVia = false // la Diretta ha tolto la barra

    // Nella Diretta la barra dell'app è quasi trasparente e sta sopra all'immagine (restano solo i tasti):
    // la pagina passa sotto la barra, e i tasti della Diretta si spostano per non finirci dietro.
    private fun navOverLive(nav: View, on: Boolean) {
        val pages = findViewById<View>(R.id.pages)
        val lp = pages.layoutParams as android.widget.LinearLayout.LayoutParams
        val navLp = nav.layoutParams as ViewGroup.MarginLayoutParams
        val land = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        navOver = on
        if (on && nav.width > 0) {
            nav.background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0x26000000)
                cornerRadius = 22 * resources.displayMetrics.density
            }
            val bottom = if (land) 0 else nav.height + navLp.topMargin + navLp.bottomMargin
            val end = if (land) nav.width + navLp.leftMargin + navLp.rightMargin else 0
            // in verticale Android non conta i margini negativi quando divide lo spazio: l'altezza va data intera,
            // se no sotto la barra resta una fascia nera alta quanto la barra
            val full = (pages.parent as View).height
            if (!land && full > 0 && (lp.height != full || lp.weight != 0f)) {
                lp.height = full
                lp.weight = 0f
                pages.layoutParams = lp
            }
            if (lp.bottomMargin != -bottom || lp.rightMargin != -end) {
                lp.bottomMargin = -bottom
                lp.rightMargin = -end
                pages.layoutParams = lp
            }
            live.setNavSpace(bottom, end)
        } else {
            nav.setBackgroundResource(R.drawable.nav_island)
            if (lp.bottomMargin != 0 || lp.rightMargin != 0 || (!land && lp.weight == 0f)) {
                lp.bottomMargin = 0
                lp.rightMargin = 0
                if (!land) {
                    lp.height = 0
                    lp.weight = 1f
                }
                pages.layoutParams = lp
            }
            live.setNavSpace(0, 0)
        }
    }
    private var navInset = 0

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            val camera = isCamera()
            if (camera && result[Manifest.permission.CAMERA] == false) {
                showError(L.t("Senza il permesso della fotocamera non posso mandarla al PC."))
                return@registerForActivityResult
            }
            if (result[LOCAL_NETWORK] == false) {
                showError(L.t("Senza il permesso «Dispositivi sulla rete locale» OBS non può collegarsi al telefono."))
                return@registerForActivityResult
            }
            if (result[Manifest.permission.RECORD_AUDIO] == false) {
                Toast.makeText(
                    this, if (camera) L.t("Senza microfono arriva solo il video.") else L.t("Senza il permesso dell'audio arriva solo il video."),
                    Toast.LENGTH_LONG
                ).show()
            }
            if (camera) startService(null, 0) else askScreen()
        }

    private val screenLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val data = result.data
            if (result.resultCode == RESULT_OK && data != null) startService(data, result.resultCode)
            else statusText.text = L.t("Condivisione dello schermo annullata.")
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        L.install(this) // scritte nella lingua del telefono
        super.onCreate(savedInstanceState)
        // Se l'app si chiude per un errore: si salva il motivo, e alla riapertura si riparte
        // dalla pagina «Invia al PC» in verticale (così non resta bloccata) e lo si mostra.
        val crashPrefs = getSharedPreferences("crash", MODE_PRIVATE)
        val app = applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        // una volta sola (prima a ogni rotazione se ne aggiungeva uno, e la schermata vecchia restava in memoria)
        if (!crashGuard) Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val sw = java.io.StringWriter()
                e.printStackTrace(java.io.PrintWriter(sw))
                crashPrefs.edit().putString("last", sw.toString().take(6000)).commit()
                app.getSharedPreferences("settings", MODE_PRIVATE).edit().putString("page", "home").commit()
                app.getSharedPreferences("live", MODE_PRIVATE).edit().putBoolean("landscape", false).commit()
            } catch (_: Throwable) {
            }
            previous?.uncaughtException(t, e)
        }
        crashGuard = true
        Auth.init(this)
        Demo.init(this)
        setContentView(R.layout.activity_main)
        crashPrefs.getString("last", null)?.let { trace ->
            crashPrefs.edit().remove("last").apply()
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle(L.t("L'app si era chiusa per un errore"))
                .setMessage(trace.take(1500))
                .setPositiveButton(L.t("Copia il dettaglio")) { _, _ ->
                    getSystemService(android.content.ClipboardManager::class.java)
                        .setPrimaryClip(android.content.ClipData.newPlainText("errore", trace))
                }
                .setNegativeButton(L.t("Chiudi"), null)
                .pop()
        }
        accountText = findViewById(R.id.accountText)
        loginButton = findViewById(R.id.loginButton)
        modeGroup = findViewById(R.id.modeGroup)
        qualityGroup = findViewById(R.id.qualityGroup)
        frontSwitch = findViewById(R.id.frontSwitch)
        naturalSwitch = findViewById(R.id.naturalSwitch)
        naturalHint = findViewById(R.id.naturalHint)
        hevcSwitch = findViewById(R.id.hevcSwitch)
        screenHint = findViewById(R.id.screenHint)
        startButton = findViewById(R.id.startButton)
        switchButton = findViewById(R.id.switchButton)
        statusText = findViewById(R.id.statusText)
        setupSendExtras()
        previewBox = findViewById(R.id.previewBox)
        preview = findViewById(R.id.preview)

        // Margini per barra di stato e barra di navigazione (Android 15+ disegna a tutto schermo).
        // La barra in basso si occupa da sé della barra di navigazione di Android.
        val pages = findViewById<View>(R.id.pages)
        ViewCompat.setOnApplyWindowInsetsListener(pages) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            navInset = bars.bottom
            // diretta a tutto schermo: l'immagine arriva fino ai bordi (anche sotto il foro della fotocamera)
            if (fullScreen) v.setPadding(0, 0, 0, 0)
            else v.setPadding(bars.left, bars.top, bars.right, if (onAir) navInset else 0)
            insets
        }

        // Sezioni: "Home", "Invia al PC", "Diretta" e "Regia"
        regia = RegiaController(this, findViewById(R.id.pageRegia))
        val pageHome = findViewById<View>(R.id.pageHome)
        val pageSend = findViewById<View>(R.id.pageSend)
        val pageLive = findViewById<View>(R.id.pageLive)
        val pageRegia = findViewById<View>(R.id.pageRegia)
        val nav = findViewById<NavigationBarView>(R.id.bottomNav)
        // In diretta la barra in basso sparisce (niente cambi di pagina per sbaglio)
        live = LiveController(this, pageLive) { air ->
            onAir = air
            nav.visibility = if (air) View.GONE else View.VISIBLE
            if (!fullScreen) pages.setPadding(pages.paddingLeft, pages.paddingTop, pages.paddingRight, if (air) navInset else 0)
        }
        live.openSettings = { settings.open() }
        live.onMaskChanged = { settings.maskChanged() }
        // Diretta a tutto schermo: via la barra in basso e le barre di Android (si riaprono scorrendo dal bordo)
        // Diretta: barre di Android sempre nascoste (tornano scorrendo dal bordo);
        // la barra dell'app sparisce solo in diretta
        live.onFullChanged = { on, hideNav ->
            fullScreen = on
            navVia = hideNav
            nav.visibility = if (hideNav || onAir) View.GONE else View.VISIBLE
            navOverLive(nav, on && !(hideNav || onAir))
            val ctl = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
            if (on) {
                ctl.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                ctl.hide(WindowInsetsCompat.Type.systemBars())
            } else ctl.show(WindowInsetsCompat.Type.systemBars())
            if (Build.VERSION.SDK_INT >= 28) window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = if (on) android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                else android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
            }
            ViewCompat.requestApplyInsets(pages)
        }
        nav.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> if (navOver) navOverLive(nav, true) }
        home = HomeController(this, pageHome, { page ->
            nav.selectedItemId = when (page) {
                "regia" -> R.id.navRegia
                "live" -> R.id.navLive
                else -> R.id.navSend
            }
        }) { if (Demo.on) demoMenu() else if (Auth.loggedIn) accountMenu() }
        nav.setOnItemSelectedListener { item ->
            val page = when (item.itemId) {
                R.id.navRegia -> "regia"
                R.id.navLive -> "live"
                R.id.navSend -> "send"
                else -> "home"
            }
            pageHome.visibility = if (page == "home") View.VISIBLE else View.GONE
            pageSend.visibility = if (page == "send") View.VISIBLE else View.GONE
            pageLive.visibility = if (page == "live") View.VISIBLE else View.GONE
            pageRegia.visibility = if (page == "regia") View.VISIBLE else View.GONE
            prefs.edit().putString("page", page).apply()
            // in Diretta la Regia resta collegata: serve al timer maratona (e agli avvisi del PC)
            regia.setVisible(page == "regia" || page == "live")
            live.setVisible(page == "live")
            home.setVisible(page == "home")
            true
        }
        // Aprendo l'app si parte sempre dalla Home (anche dopo averla chiusa a forza).
        // Si resta dove si era solo quando Android ricrea la schermata (es. rotazione) o se c'è
        // una diretta dal telefono in corso (si riapre su «Diretta», per non perderla di vista).
        val savedPage = when {
            savedInstanceState != null -> prefs.getString("page", null) ?: "home"
            Live.phase != Live.Phase.OFF && Live.phase != Live.Phase.PREVIEW -> "live"
            else -> "home"
        }
        // all'apertura la Diretta parte dalla «Scena base» (fotocamera e chat pronte)
        if (savedInstanceState == null && savedPage == "home")
            getSharedPreferences("live", MODE_PRIVATE).edit().putString("scene_current", PhoneScenes.BASE_ID).apply()
        nav.selectedItemId = when (savedPage) {
            "regia" -> R.id.navRegia
            "live" -> R.id.navLive
            "send" -> R.id.navSend
            else -> R.id.navHome
        }

        modeGroup.check(when (prefs.getString("mode", "screen")) { "camera" -> R.id.modeCamera; "mic" -> R.id.modeMic; else -> R.id.modeScreen })
        qualityGroup.check(
            when (prefs.getString("quality", "medium")) {
                "high" -> R.id.qualityHigh
                "low" -> R.id.qualityLow
                else -> R.id.qualityMedium
            }
        )
        frontSwitch.isChecked = prefs.getBoolean("front", false)
        naturalSwitch.isChecked = !prefs.getBoolean("natural", true) // acceso = Noise canceling
        hevcSwitch.isChecked = prefs.getBoolean("hevc", false)
        // Rete: «Diretto» = collegamento diretto di sempre; «IRL» = SRT (regge reti che cambiano e perdono pacchetti)
        val netGroup = findViewById<RadioGroup>(R.id.netGroup)
        val netHint = findViewById<TextView>(R.id.netHint)
        fun netText() {
            netHint.text = if (netGroup.checkedRadioButtonId == R.id.netIrl)
                L.t("IRL: per quando sei in giro col 4G/5G. Il video arriva con un attimo di ritardo in più ma regge i buchi di rete.")
            else L.t("Diretto: il telefono va dritto al PC, quasi senza ritardo. Funziona sulla stessa rete e anche fuori, se la rete è stabile.")
        }
        netGroup.check(if (prefs.getString("net", "home") == "irl") R.id.netIrl else R.id.netHome)
        netText()
        netGroup.setOnCheckedChangeListener { _, id ->
            prefs.edit().putString("net", if (id == R.id.netIrl) "irl" else "home").apply()
            netText()
        }

        modeGroup.setOnCheckedChangeListener { _, _ -> saveSettings(); refresh() }
        qualityGroup.setOnCheckedChangeListener { _, _ -> saveSettings() }
        frontSwitch.setOnCheckedChangeListener { _, _ -> saveSettings(); updateIdlePreview() }
        findViewById<MaterialSwitch>(R.id.landscapeSwitch).apply {
            isChecked = prefs.getBoolean("send_landscape", true)
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean("send_landscape", on).apply() }
        }
        naturalSwitch.setOnCheckedChangeListener { _, _ -> saveSettings() }
        hevcSwitch.setOnCheckedChangeListener { _, _ -> saveSettings() }

        // Benvenuto: si sceglie la piattaforma (Twitch, Kick o YouTube) e si entra con quella
        findViewById<View>(R.id.welcomeTwitch).setOnClickListener { startLogin(Platform.TWITCH) }
        findViewById<View>(R.id.welcomeKick).setOnClickListener { startLogin(Platform.KICK) }
        findViewById<View>(R.id.welcomeYoutube).setOnClickListener { startLogin(Platform.YOUTUBE) }
        // Entrando si accettano Termini di servizio e Informativa sulla privacy (link toccabili)
        findViewById<TextView>(R.id.welcomeLegal).apply {
            text = android.text.Html.fromHtml(L.t("Entrando accetti i <a href=\"${Config.FILES_URL}/v1/termini\">Termini di servizio</a> e l'<a href=\"${Config.FILES_URL}/v1/privacy\">Informativa sulla privacy</a>."),
                android.text.Html.FROM_HTML_MODE_LEGACY)
            setLinkTextColor(0xFFFFC83D.toInt())
            movementMethod = android.text.method.LinkMovementMethod.getInstance()
        }
        // Prova senza account: regia e diretta di esempio, senza Twitch
        findViewById<View>(R.id.welcomeDemo).setOnClickListener {
            Demo.set(this, true)
            refresh()
            regia.accountChanged()
        }
        loginButton.setOnClickListener {
            if (Auth.loggedIn) {
                AlertDialog.Builder(this)
                    .setMessage(L.t("Vuoi uscire dall'account?"))
                    .setPositiveButton(L.t("Esci")) { _, _ ->
                        if (StreamState.running) StreamService.stop(this)
                        Live.stopAll()
                        Auth.logout()
                        refresh()
                        regia.accountChanged()
                        home.accountChanged()
                    }
                    .setNeutralButton(L.t("Cambia account")) { _, _ -> chooseLogin() }
                    .setNegativeButton(L.t("Annulla"), null)
                    .pop()
            } else chooseLogin()
        }

        startButton.setOnClickListener {
            if (StreamState.running) {
                StreamService.stop(this)
            } else {
                begin()
            }
        }

        findViewById<MaterialButton>(R.id.orientButton).setOnClickListener {
            val on = !prefs.getBoolean("send_landscape", true)
            prefs.edit().putBoolean("send_landscape", on).apply()
            findViewById<MaterialSwitch>(R.id.landscapeSwitch).isChecked = on
            if (StreamState.running) startService(Intent(this, StreamService::class.java).setAction(StreamService.ACTION_ORIENTATION))
            refresh()
        }

        switchButton.setOnClickListener {
            if (!StreamState.running) {
                frontSwitch.isChecked = !frontSwitch.isChecked
                saveSettings(); refresh(); return@setOnClickListener
            }
            startService(Intent(this, StreamService::class.java).setAction(StreamService.ACTION_SWITCH_CAMERA))
        }

        preview.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {}
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                previewAttached = true
                StreamService.camera?.setPreviewSurface(holder.surface, width, height)
                idleCam?.setPreviewSurface(holder.surface, width, height)
                updateIdlePreview()
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                previewAttached = false
                StreamService.camera?.setPreviewSurface(null, 0, 0)
                idleCam?.setPreviewSurface(null, 0, 0)
                updateIdlePreview()
            }
        })

        handleLoginRedirect(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleLoginRedirect(intent)
    }

    override fun onStart() {
        super.onStart()
        started = true
        StreamState.listen(stateListener)
        refresh()
        regia.onStart()
        live.onStart()
        Cassa.attach(this) // il video delle donazioni si vede sopra la schermata
        // App aperta: il plugin in OBS vede il telefono e gli può passare la diretta
        Pronto.start(this) { pc ->
            if (!started) return@start
            findViewById<NavigationBarView>(R.id.bottomNav).selectedItemId = R.id.navLive
            live.takeFromPc(pc)
        }
        if (prefs.getString("page", "home") == "home") home.setVisible(true)
        AppConfig.refresh { checkSwitches() }
        Updater.onStart(this) // «App aggiornata», oppure installazione non avvenuta
        Updater.check(this) // versione di prova più nuova?
    }

    private fun demoMenu() {
        AlertDialog.Builder(this)
            .setTitle(L.t("Stai provando l'app"))
            .setMessage(L.t("Nella prova la regia e la chat sono di esempio e non si va in diretta. Entra con Twitch, Kick o YouTube per usare il tuo canale."))
            .setPositiveButton(L.t("Accedi")) { _, _ ->
                Demo.set(this, false)
                refresh()
                regia.accountChanged()
                home.accountChanged()
            }
            .setNeutralButton(L.t("Esci dalla prova")) { _, _ ->
                if (StreamState.running) StreamService.stop(this)
                Live.stopAll()
                Demo.set(this, false)
                refresh()
                regia.accountChanged()
            }
            .setNegativeButton(L.t("Chiudi"), null)
            .pop()
    }

    private fun accountMenu() = settings.open()

    private fun openLink(url: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))) } catch (_: Exception) {}
    }

    // Licenze dei componenti open source usati dall'app (obbligatorie per Apache, MPL e OFL)
    private fun showLicenses() {
        val dlg = androidx.appcompat.app.AppCompatDialog(this, R.style.PB_FullDialog)
        val web = android.webkit.WebView(this)
        web.setBackgroundColor(0xFF0A0A0F.toInt())
        web.webViewClient = object : android.webkit.WebViewClient() {
            override fun shouldOverrideUrlLoading(v: android.webkit.WebView, r: android.webkit.WebResourceRequest): Boolean {
                openLink(r.url.toString()); return true
            }
        }
        web.loadUrl("file:///android_asset/licenze.html")
        dlg.setContentView(web)
        dlg.setOnDismissListener { web.destroy() }
        dlg.show()
    }

    // Cancellazione dell'account e di tutti i dati, subito, dal server (con conferma).
    // Se il server non risponde resta la richiesta via mail all'assistenza.
    private fun askAccountDeletion() {
        AlertDialog.Builder(this)
            .setTitle(L.t("Eliminare l'account?"))
            .setMessage(L.t("Cancelliamo subito il tuo account Prime Broadcaster e tutti i dati collegati: file caricati, chiavi di streaming, collegamenti a Drive e StreamElements, regia e segnalazioni. Non si può annullare. Il tuo account ${Auth.platformLabel} non viene toccato."))
            .setPositiveButton(L.t("Elimina per sempre")) { _, _ -> deleteAccountNow() }
            .setNegativeButton(L.t("Annulla"), null)
            .pop()
    }

    private fun deleteAccountNow() {
        statusText.text = L.t("Elimino l'account…")
        Thread {
            val ok = try {
                val token = Auth.accessToken()
                token != null && Http.request("DELETE", "${Config.FILES_URL}/v1/account",
                    mapOf("Authorization" to "Bearer $token"), null).let { it.ok && it.body.contains("\"ok\":true") }
            } catch (_: Exception) { false }
            runOnUiThread {
                if (ok) {
                    if (StreamState.running) StreamService.stop(this)
                    Live.stopAll()
                    Pronto.stop()
                    Auth.logout()
                    refresh()
                    regia.accountChanged()
                    home.accountChanged()
                    statusText.text = ""
                    AlertDialog.Builder(this)
                        .setMessage(L.t("Account eliminato. Tutti i tuoi dati sono stati cancellati."))
                        .setPositiveButton("OK", null)
                        .pop()
                } else {
                    statusText.text = ""
                    AlertDialog.Builder(this)
                        .setMessage(L.t("Non riesco a eliminare l'account adesso (controlla la connessione). Puoi riprovare, oppure mandare la richiesta all'assistenza: lo cancelliamo entro 30 giorni."))
                        .setPositiveButton(L.t("Riprova")) { _, _ -> deleteAccountNow() }
                        .setNeutralButton(L.t("Scrivi all'assistenza")) { _, _ -> mailAccountDeletion() }
                        .setNegativeButton(L.t("Annulla"), null)
                        .pop()
                }
            }
        }.start()
    }

    private fun mailAccountDeletion() {
        val body = L.t("Chiedo la cancellazione del mio account Prime Broadcaster e di tutti i dati collegati.\n\nAccount ${Auth.platformLabel}: ${Auth.login}\nID: ${Auth.userId}")
        val i = Intent(Intent.ACTION_SENDTO, android.net.Uri.parse("mailto:")).apply {
            putExtra(Intent.EXTRA_EMAIL, arrayOf(Config.SUPPORT_EMAIL))
            putExtra(Intent.EXTRA_SUBJECT, L.t("Cancellazione account Prime Broadcaster"))
            putExtra(Intent.EXTRA_TEXT, body)
        }
        try { startActivity(i) } catch (_: Exception) {
            statusText.text = L.t("Scrivi a ${Config.SUPPORT_EMAIL} per chiedere la cancellazione.")
        }
    }

    // Interruttori del server: aggiornamento obbligatorio e avvisi per tutti
    private var shownMessage = ""
    private fun checkSwitches() {
        if (isFinishing) return
        if (AppConfig.minAndroid > BuildConfig.VERSION_CODE) {
            val fromPlay = try {
                @Suppress("DEPRECATION")
                packageManager.getInstallerPackageName(packageName) == "com.android.vending"
            } catch (_: Exception) { false }
            val url = if (fromPlay) "https://play.google.com/store/apps/details?id=$packageName"
                else "https://github.com/KappaGPrime/primecast/releases/download/ultima/PrimeBroadcaster-Android.apk"
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle(L.t("Aggiornamento necessario"))
                .setMessage(L.t("Questa versione di Prime Broadcaster non funziona più. Installa quella nuova per continuare."))
                .setCancelable(false)
                .setPositiveButton(L.t("Aggiorna")) { _, _ ->
                    startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)))
                    finish()
                }
                .pop()
            return
        }
        val msg = AppConfig.message
        if (msg.isNotBlank() && msg != shownMessage && getPreferences(MODE_PRIVATE).getString("lastNotice", "") != msg) {
            shownMessage = msg
            getPreferences(MODE_PRIVATE).edit().putString("lastNotice", msg).apply()
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle(L.t("Avviso"))
                .setMessage(msg)
                .setPositiveButton("OK", null)
                .pop()
        }
    }

    // Entrare o cambiare account: si chiede sempre con quale piattaforma. L'account di adesso resta finché non è
    // entrato quello nuovo, così chi ci ripensa non resta fuori.
    fun chooseLogin() {
        if (live.live() || StreamState.running) {
            Toast.makeText(this, L.t("Prima termina la diretta o l'invio al PC, poi cambi account."), Toast.LENGTH_LONG).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle(L.t("Con quale account vuoi entrare?"))
            .setItems(Platform.ALL.map { p ->
                android.text.SpannableString("●  " + Platform.label(p)).apply {
                    setSpan(android.text.style.ForegroundColorSpan(Platform.color(p)), 0, 1, 0)
                }
            }.toTypedArray<CharSequence>()) { _, i -> startLogin(Platform.ALL[i]) }
            .setNegativeButton(L.t("Annulla"), null)
            .pop()
    }

    // Apre il browser per entrare con la piattaforma scelta; si torna qui da soli
    private fun startLogin(platform: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Auth.loginUrl(platform)))
            statusText.text = L.t("Accedi con ${Platform.label(platform)} nel browser: poi si torna qui da solo.")
        } catch (e: Exception) {
            Toast.makeText(this, L.t("Non trovo un browser per l'accesso."), Toast.LENGTH_LONG).show()
        }
    }

    override fun onStop() {
        started = false
        stopIdlePreview()
        home.onStop()
        live.onStop()
        regia.onStop()
        Cassa.detach(this)
        Pronto.stop()
        StreamState.unlisten(stateListener)
        super.onStop()
    }

    private fun handleLoginRedirect(intent: Intent?) {
        val uri: Uri = intent?.data ?: return
        if (!uri.toString().startsWith(Config.LOGIN_REDIRECT)) return
        intent.data = null
        if (loggingIn) return
        loggingIn = true
        statusText.text = L.t("Accesso in corso…")
        Thread {
            val error = Auth.completeLogin(uri)
            runOnUiThread {
                loggingIn = false
                if (error != null) showError(L.t("Accesso non riuscito: $error"))
                else { statusText.text = L.t("Accesso completato."); Demo.set(this, false) }
                refresh()
                regia.accountChanged()
                home.accountChanged()
                if (error == null) live.accountChanged()
            }
        }.start()
    }

    private fun isCamera() = modeGroup.checkedRadioButtonId == R.id.modeCamera
    // «Solo microfono»: il telefono fa da microfono di emergenza per OBS
    private fun isMic() = modeGroup.checkedRadioButtonId == R.id.modeMic

    private fun saveSettings() {
        prefs.edit()
            .putString("mode", if (isCamera()) "camera" else if (isMic()) "mic" else "screen")
            .putString(
                "quality", when (qualityGroup.checkedRadioButtonId) {
                    R.id.qualityHigh -> "high"
                    R.id.qualityLow -> "low"
                    else -> "medium"
                }
            )
            .putBoolean("front", frontSwitch.isChecked)
            .putBoolean("natural", !naturalSwitch.isChecked)
            .putBoolean("hevc", hevcSwitch.isChecked)
            .apply()
    }

    private fun begin() {
        if (!Demo.usable) {
            showError(L.t("Prima accedi: serve per far trovare il telefono a OBS."))
            return
        }
        if (Live.phase != Live.Phase.OFF && Live.phase != Live.Phase.PREVIEW) {
            showError(L.t("Sei in diretta dal telefono: termina prima la diretta."))
            return
        }
        saveSettings()
        // la fotocamera passa all'invio: l'anteprima «ferma» la lascia libera
        stopIdlePreview()
        val wanted = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (isCamera()) wanted += Manifest.permission.CAMERA
        if (Build.VERSION.SDK_INT >= 33) wanted += Manifest.permission.POST_NOTIFICATIONS
        if (Build.VERSION.SDK_INT >= 37) wanted += LOCAL_NETWORK
        val missing = wanted.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
        } else if (isCamera() || isMic()) {
            startService(null, 0)
        } else {
            askScreen()
        }
    }

    private fun askScreen() {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        screenLauncher.launch(mpm.createScreenCaptureIntent())
    }

    private fun startService(projectionData: Intent?, resultCode: Int) {
        val i = Intent(this, StreamService::class.java)
            .setAction(StreamService.ACTION_START)
            .putExtra(StreamService.EXTRA_MODE, prefs.getString("mode", "screen"))
            .putExtra(StreamService.EXTRA_QUALITY, prefs.getString("quality", "medium"))
            .putExtra(StreamService.EXTRA_HEVC, prefs.getBoolean("hevc", false))
            .putExtra(StreamService.EXTRA_FRONT, prefs.getBoolean("front", false))
            .putExtra(StreamService.EXTRA_NATURAL, prefs.getBoolean("natural", true))
            .putExtra(StreamService.EXTRA_NET, prefs.getString("net", "home"))
        if (projectionData != null) {
            i.putExtra(StreamService.EXTRA_RESULT_CODE, resultCode)
            i.putExtra(StreamService.EXTRA_RESULT_DATA, projectionData)
        }
        ContextCompat.startForegroundService(this, i)
        statusText.text = L.t("Avvio…")
        // L'anteprima si aggancia appena la fotocamera è pronta.
        preview.postDelayed({ attachPreview() }, 800)
        preview.postDelayed({ attachPreview() }, 2000)
    }

    // Prima di inviare, con «Fotocamera» scelta: si vede già l'inquadratura (frontale o posteriore).
    private fun updateIdlePreview() {
        val want = started && !StreamState.running && isCamera() && previewAttached &&
            preview.holder.surface.isValid &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val front = frontSwitch.isChecked
        val cur = idleCam
        if (!want) {
            stopIdlePreview()
            return
        }
        if (cur != null && cur.front == front) return
        if (System.currentTimeMillis() < idleNotBefore) return
        stopIdlePreview()
        val cam = CameraCapture(this, front, 30) { msg -> runOnUiThread { showError(msg) } }
        idleCam = cam
        @Suppress("DEPRECATION")
        val rot = (if (Build.VERSION.SDK_INT >= 30) display?.rotation else windowManager.defaultDisplay.rotation) ?: 0
        cam.setRotation(rot * 90)
        cam.open(1920) {
            runOnUiThread {
                if (idleCam === cam && previewAttached && preview.holder.surface.isValid)
                    cam.setPreviewSurface(preview.holder.surface, preview.width, preview.height)
            }
        }
    }

    private fun stopIdlePreview() {
        val cam = idleCam ?: return
        idleCam = null
        cam.close()
    }

    private fun attachPreview() {
        val cam = StreamService.camera ?: return
        if (previewAttached && preview.holder.surface.isValid) {
            cam.setPreviewSurface(preview.holder.surface, preview.width, preview.height)
        }
    }

    private fun showError(message: String) {
        statusText.text = message
        statusText.setTextColor(ContextCompat.getColor(this, R.color.pb_live))
    }

    private fun refresh() {
        val logged = Demo.usable
        accountText.text = if (logged) "● Collegato" else L.t("Non collegato")
        findViewById<TextView>(R.id.accountName).text = if (Demo.on) L.t("Prova") else if (logged) Auth.displayName else L.t("Prime Broadcaster")
        // account collegato visibile anche su Invia al PC e Diretta (in Regia c'è già)
        val who = if (Demo.on) "● Prova  ▾" else if (logged) "● " + Auth.displayName + "  ▾" else ""
        // toccando il nome dell'account: Esci o Elimina account (nella prova: entra o esci dalla prova)
        for (id in listOf(R.id.sendAccount, R.id.liveAccount)) findViewById<TextView?>(id)?.apply {
            text = who
            setOnClickListener { if (Demo.on) demoMenu() else if (Auth.loggedIn) accountMenu() }
        }
        findViewById<TextView>(R.id.accountAvatar).text = if (Demo.on) "P" else if (logged) Auth.displayName.take(1).uppercase() else "?"
        loginButton.text = if (Auth.loggedIn) L.t("Esci") else L.t("Accedi")
        // Schermata di benvenuto col logo finché non si entra; niente barra in basso
        findViewById<View>(R.id.welcome).visibility = if (logged) View.GONE else View.VISIBLE
        // in diretta la barra resta nascosta anche quando si rientra nell'app
        findViewById<View>(R.id.bottomNav).visibility = if (logged && !navVia && !onAir) View.VISIBLE else View.GONE
        if (::home.isInitialized) home.render()

        val running = StreamState.running
        val camera = isCamera()
        frontSwitch.visibility = View.GONE // la fotocamera si cambia solo con il tasto sotto l'anteprima
        findViewById<View>(R.id.landscapeSwitch).visibility = View.GONE // ora è il tasto accanto alla fotocamera
        val orient = findViewById<MaterialButton>(R.id.orientButton)
        orient.visibility = if (camera) View.VISIBLE else View.GONE
        orient.text = if (prefs.getBoolean("send_landscape", true)) L.t("Passa a verticale") else L.t("Passa a orizzontale")
        naturalSwitch.visibility = if (camera) View.VISIBLE else View.GONE
        naturalHint.visibility = if (camera) View.VISIBLE else View.GONE
        naturalSwitch.isEnabled = !running
        screenHint.visibility = if (camera) View.GONE else View.VISIBLE
        for (g in listOf(modeGroup, qualityGroup)) for (i in 0 until g.childCount) g.getChildAt(i).isEnabled = !running
        frontSwitch.isEnabled = !running
        hevcSwitch.visibility = View.GONE

        startButton.text = if (running) L.t("Ferma") else L.t("Invia al PC")
        startButton.setBackgroundColor(
            if (running) ContextCompat.getColor(this, R.color.pb_live) else ContextCompat.getColor(this, R.color.pb_purple)
        )
        startButton.setTextColor(if (running) Color.WHITE else ContextCompat.getColor(this, R.color.pb_on_yellow))
        // L'anteprima c'è sempre, come nella bozza: dice cosa sta succedendo
        previewBox.visibility = View.VISIBLE
        findViewById<TextView>(R.id.previewLabel).text = when {
            running && StreamState.mode == "camera" -> L.t("Anteprima · come arriva in OBS")
            running -> L.t("Sto mandando lo schermo al PC")
            else -> L.t("Anteprima · ferma")
        }
        findViewById<TextView>(R.id.previewRes).text = when (qualityGroup.checkedRadioButtonId) {
            R.id.qualityHigh -> "1080p · 60 fps"
            R.id.qualityLow -> "720p · 30 fps"
            else -> "1080p · 30 fps"
        }
        // Pillola in alto: stato del collegamento col PC, come nella bozza
        findViewById<TextView>(R.id.sendPill).apply {
            val pc = StreamState.pcAddress
            if (running && pc != null) {
                text = L.t("PC collegato"); setTextColor(Color.parseColor("#9FE7C0")); setBackgroundResource(R.drawable.ok_pill)
            } else {
                text = if (running) L.t("In attesa del PC…") else L.t("Pronto")
                setTextColor(Color.parseColor("#B4B4C2")); setBackgroundResource(R.drawable.dim_pill)
            }
        }
        switchButton.visibility = if (camera) View.VISIBLE else View.GONE
        switchButton.text = if ((if (running) StreamService.camera?.front else null) ?: frontSwitch.isChecked) L.t("Passa a posteriore") else L.t("Passa a frontale")
        if (!running || StreamState.mode != "camera") frontSwitch.isChecked = prefs.getBoolean("front", false)
        if (running && StreamState.mode == "camera") attachPreview()
        if (idleWasRunning && !running) {
            idleNotBefore = System.currentTimeMillis() + 1500
            preview.postDelayed({ refresh() }, 1600)
        }
        idleWasRunning = running
        updateIdlePreview()
        if (!running && idleCam != null)
            findViewById<TextView>(R.id.previewLabel).text = L.t("Anteprima · non stai ancora inviando")

        if (running) {
            val pc = StreamState.pcAddress
            statusText.setTextColor(if (pc != null) ContextCompat.getColor(this, R.color.pb_ok) else Color.WHITE)
            statusText.text = if (pc != null) L.t("● In diretta su OBS ($pc)") else StreamState.status.ifEmpty { L.t("In attesa di OBS sul PC…") }
        } else if (StreamState.status.isNotEmpty()) {
            showError(StreamState.status)
            StreamState.status = ""
        } else if (wasRunning) {
            statusText.setTextColor(Color.WHITE)
            statusText.text = L.t("Trasmissione fermata.")
        }
        wasRunning = running
    }

    // «Invia al PC» usato come diretta dal telefono (es. ti allontani e OBS continua la live):
    // microfono da accendere/spegnere al volo e la chat da leggere sotto.
    private fun setupSendExtras() {
        val parent = statusText.parent as? android.widget.LinearLayout ?: return
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(dp(16), dp(6), dp(12), dp(6))
            setBackgroundResource(R.drawable.card)
        }
        val mic = MaterialSwitch(this).apply {
            text = L.t("Microfono acceso")
            textSize = 14f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.pb_text))
            isChecked = !StreamState.micMuted
            setOnCheckedChangeListener { _, on ->
                StreamState.micMuted = !on
                text = if (on) L.t("Microfono acceso") else L.t("Microfono spento (su OBS arriva silenzio)")
            }
        }
        val chatSwitch = MaterialSwitch(this).apply {
            text = L.t("Mostra la chat")
            textSize = 14f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.pb_text))
        }
        val web = android.webkit.WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            visibility = View.GONE
            // la chat scorre da sola dentro la pagina
            setOnTouchListener { v, _ -> v.parent?.requestDisallowInterceptTouchEvent(true); false }
        }
        chatSwitch.setOnCheckedChangeListener { _, on ->
            getPreferences(MODE_PRIVATE).edit().putBoolean("sendChat", on).apply()
            if (on) {
                val login = Auth.login
                if (!Demo.on && Auth.platform == Platform.KICK) {
                    // Kick: la nostra pagina della chat di Kick, in sola lettura
                    if (web.url == null) web.loadUrl("${Config.CHAT_URL}?platform=kick&ro=1&channel=" +
                        java.net.URLEncoder.encode(Auth.platformChannelId, "UTF-8") + "&name=" + java.net.URLEncoder.encode(Auth.login, "UTF-8"))
                    web.visibility = View.VISIBLE
                    return@setOnCheckedChangeListener
                }
                if (!Demo.on && Auth.platform == Platform.YOUTUBE) {
                    // YouTube: la nostra pagina della chat in sola lettura; il token serve al server per leggerla
                    if (web.url == null) {
                        web.loadUrl("${Config.CHAT_URL}?platform=youtube&ro=1&channel=" +
                            java.net.URLEncoder.encode(Auth.platformChannelId, "UTF-8") + "&name=" + java.net.URLEncoder.encode(Auth.login, "UTF-8"))
                        listOf(2500L, 8000L).forEach { delay ->
                            web.postDelayed({
                                Thread {
                                    val t = Auth.platformToken() ?: return@Thread
                                    web.post { web.evaluateJavascript("window.pbAuth&&window.pbAuth({token:'$t'})", null) }
                                }.start()
                            }, delay)
                        }
                    }
                    web.visibility = View.VISIBLE
                    return@setOnCheckedChangeListener
                }
                if (!Demo.on && Auth.platform != Platform.TWITCH) {
                    statusText.text = L.t("La chat di ${Auth.platformLabel} qui arriva con il prossimo aggiornamento.")
                    chatSwitch.isChecked = false
                    return@setOnCheckedChangeListener
                }
                if (login.isNullOrEmpty()) {
                    statusText.text = L.t("Entra per vedere la chat.")
                    chatSwitch.isChecked = false
                    return@setOnCheckedChangeListener
                }
                if (web.url == null) web.loadUrl("${Config.CHAT_URL}?ro=1&channel=${java.net.URLEncoder.encode(login, "UTF-8")}")
                web.visibility = View.VISIBLE
            } else web.visibility = View.GONE
        }
        box.addView(mic)
        box.addView(chatSwitch)
        box.addView(web, android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.MATCH_PARENT, dp(360)).apply { topMargin = dp(6) })
        parent.addView(box, parent.indexOfChild(statusText), android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.MATCH_PARENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        if (getPreferences(MODE_PRIVATE).getBoolean("sendChat", false)) chatSwitch.isChecked = true
    }
}
