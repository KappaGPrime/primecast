# Ritocchi al codice Android che Kotlin per iPhone non capisce: @Synchronized (funzione intera dentro synchronized)
import sys, re, glob
for f in glob.glob(sys.argv[1] + '/*.kt'):
    s = open(f, encoding='utf8').read(); o = s
    while True:
        m = re.search(r'@Synchronized\s+((?:private |internal |override )*fun [^\n]*?\{)', s)
        if not m: break
        i = m.end(); n = 1
        while n: n += {'{': 1, '}': -1}.get(s[i], 0); i += 1
        corpo = s[m.end():i - 1]; testa = m.group(1); ret = re.search(r'\)\s*:\s*[\w<>?]+\s*\{$', testa)
        s = s[:m.start()] + testa + (' return' if ret else '') + ' synchronized(this) {' + (re.sub(r'\breturn\s+(?=[^\n])', 'return@synchronized ', corpo) if ret else re.sub(r'\breturn\b', 'return@synchronized', corpo)) + '} }' + s[i:]
    s = s.replace('object : LinkedHashMap<String, String>(256', 'object : java.util.MappaRecente<String, String>(256')
    if s != o: open(f, 'w', encoding='utf8').write(s)

# Oggetti chiamati dalle pagine web: su Android li trova il sistema, qui li elenchiamo
def sost(file, *cambi):
    p = sys.argv[1] + '/' + file; s = open(p, encoding='utf8').read()
    for a, b in cambi:
        assert a in s, (file, a); s = s.replace(a, b, 1)
    open(p, 'w', encoding='utf8').write(s)
sost('Cassa.kt', ('inner class Bridge {', '''inner class Bridge : pb.ponte.OggettoJs {
            override val nomi = listOf("onState", "onTime", "onError")
            override fun chiama(n: String, a: List<Any?>): String? { fun d(i: Int) = (a.getOrNull(i) as? Number)?.toDouble() ?: 0.0
                when (n) { "onState" -> onState(d(0).toInt()); "onTime" -> onTime(d(0), d(1), a.getOrNull(2)?.toString() ?: ""); "onError" -> onError(d(0).toInt()) }; return null }'''))
sost('WebOverlay.kt', ('w.addJavascriptInterface(object {', '''w.addJavascriptInterface(object : pb.ponte.OggettoJs {
                override val nomi = listOf("timer", "info", "bounds")
                override fun chiama(n: String, a: List<Any?>): String? { fun d(i: Int) = (a.getOrNull(i) as? Number)?.toFloat() ?: 0f
                    return when (n) { "timer" -> timer(); "info" -> info(); else -> { bounds(d(0), d(1), d(2), d(3)); null } } }'''))

sost('CassaPage.kt', ('Nessuna voce trovata: installa «Servizi di sintesi vocale di Google» dal Play Store.', 'Nessuna voce trovata: scaricala da Impostazioni, Accessibilità, Contenuto letto ad alta voce.'))
sost('LiveService.kt', ('Android non ha permesso', "L'iPhone non ha permesso")); sost('StreamService.kt', ('Android non ha permesso', "L'iPhone non ha permesso"))
sost('LiveFull.kt', ('        scenesKey = ""\n        showKeys(true)\n', '        scenesKey = ""\n        showKeys(true)\n        for (t in longArrayOf(60, 300, 900, 2500)) root.postDelayed({ stringiTasti(root) }, t)\n'))
sost('PbApp.kt', ('"crash_android"', '"crash_ios"'), ('fun sendPending(c: Context) {', 'fun sendPending(c: Context) {\n        if (pb.ios.Prove.attive) return'))

# iOS non ha «una singola app»: si avvia la trasmissione di tutto lo schermo
sost('LiveController.kt', ("Android chiede questo permesso a ogni diretta (è una regola del telefono, non si può dare una volta per sempre): serve solo per far sentire in diretta i suoni degli overlay, come gli avvisi. Lo schermo non viene registrato.", "L'iPhone chiede di avviare la trasmissione a ogni diretta (è una regola del telefono, non si può dare una volta per sempre): serve solo per far sentire in diretta i suoni degli overlay, come gli avvisi. Lo schermo non va in onda."))

# iPhone piccoli in orizzontale: più posto per il nome nei tasti delle scene
sost('RegiaController.kt', ('            lp.width = 0\n            lp.height = dp(when (size)', '            activity.resources.displayMetrics.let { if (it.widthPixels > it.heightPixels && it.heightPixels < 380 * it.density) b.setPadding(dp(5), b.paddingTop, dp(5), b.paddingBottom) }\n            lp.width = 0\n            lp.height = dp(when (size)'))

# agganci per le prove automatiche sul simulatore (fuori dalle prove non fanno niente)
sost('Live.kt', ('    private fun startEncoders() {', '    fun provaVerso(u: String) { if (!pb.ios.Prove.attive || phase != Phase.PREVIEW) return; phase = Phase.STARTING; error = null; userStopped = false; bytesSent = 0L; url = u; viaVps = false; notifyChanged(); startEncoders() }\n    private fun startEncoders() {'))
sost('StreamServer.kt', ('    fun start() {\n        var lastError', '    fun start() {\n        if (pb.ios.Prove.attive) pb.ios.Autoprova.chiave = passphrase\n        var lastError'))
