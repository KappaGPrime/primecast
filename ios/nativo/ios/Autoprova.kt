// Prova da sola le parti che non si vedono: rete, cifratura, fotocamera (finta) -> video -> RTMP e SRT. Solo sul simulatore, con PB_GIRO=motore
@file:OptIn(ExperimentalForeignApi::class)
package pb.ios

import android.graphics.SurfaceTexture
import com.kappagprime.primebroadcaster.*
import com.pedro.common.ConnectChecker
import com.pedro.rtmp.rtmp.RtmpClient
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.cinterop.*
import pb.ponte.*

object Autoprova {
    private val righe = StringBuilder()
    private fun p(n: String, f: () -> Any?) { val t = System.currentTimeMillis(); val r = try { val v = f(); if (v == false) "NO" else "ok $v" } catch (e: Throwable) { "ERRORE $e\n" + e.stackTraceToString().lines().take(12).joinToString("\n") }; righe.append("$n: $r (${System.currentTimeMillis() - t} ms)\n"); Ios.registro("I", "autoprova", "$n: $r") }
    private fun esige(si: Boolean, d: String = "") { if (!si) throw IllegalStateException("non torna $d") }
    fun tutto(): String {
        p("numeri") { esige("%.1f".format(java.util.Locale.ITALY, 2.25) == "2,3", "%.1f"); esige("%,d".format(java.util.Locale.ITALY, 1234567) == "1.234.567"); esige("%02d:%05.1f|%-4s|%x".format(java.util.Locale.US, 7, 3.14159, "ab", 255) == "07:003.1|ab  |ff"); esige(String.format(java.util.Locale.US, "%.0f", 2.5) == "3"); java.text.NumberFormat.getCurrencyInstance(java.util.Locale.ITALY).format(12.5) + " " + java.text.SimpleDateFormat("HH:mm", java.util.Locale.ITALY).format(java.util.Date()) }
        p("sha256") { java.security.MessageDigest.getInstance("SHA-256").digest("abc".encodeToByteArray()).joinToString("") { "%02x".format(it) }.also { esige(it.startsWith("ba7816bf")) }.take(8) }
        p("aes-gcm") { val k = ByteArray(16) { it.toByte() }; val iv = ByteArray(12) { 9 }; fun c(m: Int) = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding").also { it.init(m, javax.crypto.spec.SecretKeySpec(k, "AES"), javax.crypto.spec.GCMParameterSpec(128, iv)) }
            val d = ByteArray(1_000_000) { (it * 7).toByte() }; val t = System.nanoTime(); val s = c(1).doFinal(d); val ms = (System.nanoTime() - t) / 1_000_000; esige(s.size == d.size + 16); esige(c(2).doFinal(s).contentEquals(d)); s[5] = (s[5] + 1).toByte(); esige(try { c(2).doFinal(s); false } catch (_: Exception) { true }, "manomesso")
            s.copyOf(0); "1 MB in $ms ms, " + c(1).doFinal("prime".encodeToByteArray()).joinToString("") { "%02x".format(it) } }
        p("fili") { var n = 0; val l = Any(); val f = (1..8).map { Thread { repeat(20000) { synchronized(l) { n++ } } }.apply { start() } }; f.forEach { it.join() }; esige(n == 160000, "$n"); var preso = false; val t = Thread { try { Thread.sleep(20000) } catch (_: InterruptedException) { preso = true } }; t.start(); Thread.sleep(50); t.interrupt(); t.join(1000); esige(!t.isAlive && preso, "interrotto") }
        p("indirizzi") { Presence.localAddresses().joinToString() }
        p("https") { val r = sistema.rete.chiedi("GET", "${Config.FILES_URL}/v1/config", emptyMap(), null, 15000); esige(r.codice == 200, "${r.codice} ${r.errore}"); r.corpo.decodeToString().take(60) }
        p("tls") { val s = javax.net.ssl.SSLSocketFactory.getDefault().createSocket(); s.connect(java.net.InetSocketAddress("github.com", 443), 8000); s.soTimeout = 8000; s.getOutputStream().write("HEAD / HTTP/1.1\r\nHost: github.com\r\nConnection: close\r\n\r\n".encodeToByteArray()); val b = ByteArray(64); val n = s.getInputStream().read(b); s.close(); b.decodeToString(0, n).take(15) }
        p("chat twitch") { val ok = CountDownLatch(1); var d = ""; val w = sistema.rete.presa("wss://irc-ws.chat.twitch.tv:443", emptyMap(), object : PresaAscolta { override fun aperta() { d += "aperta " }; override fun testo(s: String) { d += s.take(40); ok.countDown() }; override fun dati(b: ByteArray) {}; override fun chiusa(codice: Int, motivo: String) { d += "chiusa $codice" }; override fun errore(e: String, codice: Int) { d += "errore $e $codice"; ok.countDown() } }); Thread.sleep(1500); w.testo("NICK justinfan12345"); esige(ok.await(8, TimeUnit.SECONDS), d); w.chiudi(1000, null); d.trim() }
        p("server sul telefono") { val s = java.net.ServerSocket(); s.bind(java.net.InetSocketAddress(47999), 2); var g = ""; val t = Thread { val c = s.accept(); val b = ByteArray(5); java.io.DataInputStream(c.getInputStream()).readFully(b); g = b.decodeToString(); c.getOutputStream().write(b); c.close() }; t.start(); val c = java.net.Socket(); c.connect(java.net.InetSocketAddress("127.0.0.1", 47999), 2000); c.getOutputStream().write("prime".encodeToByteArray()); val b = ByteArray(5); java.io.DataInputStream(c.getInputStream()).readFully(b); s.close(); esige(g == "prime" && b.decodeToString() == "prime"); g }
        p("udp") { val a = java.net.DatagramSocket(0, java.net.InetAddress.getByName("127.0.0.1")); val b = java.net.DatagramSocket(); val d = "ciao".encodeToByteArray(); b.send(java.net.DatagramPacket(d, 4, java.net.InetAddress.getByName("127.0.0.1"), a.localPort)); a.soTimeout = 2000; val r = java.net.DatagramPacket(ByteArray(100), 100); a.receive(r); esige(r.length == 4); "${r.address}:${r.port}".also { a.close(); b.close() } }
        p("pagina web nascosta") { val st = SurfaceTexture(1); var n = 0; val ok = CountDownLatch(3); st.setOnFrameAvailableListener { n++; ok.countDown() }; var w: android.webkit.WebView? = null
            sistema.principale(0) { w = android.webkit.WebView(Avvio.attivita).also { it.settings.javaScriptEnabled = true; it.addJavascriptInterface(object : OggettoJs { override val nomi = listOf("info"); override fun chiama(n: String, a: List<Any?>) = "{\"v\":42}" }, "PB"); MotoreIos.altro("pagina_nascosta", listOf(it, android.view.Surface(st), 1080, 1920)); it.loadDataWithBaseURL("https://example.com", "<body style='background:transparent'><h1 id=a style='color:red;font-size:80px'></h1><i id=b></i><script>document.getElementById('a').textContent=JSON.parse(PB.info()).v;setInterval(function(){document.getElementById('b').textContent=Date.now()},100)</script>", null, null, null) } }
            val t0 = System.currentTimeMillis(); var pronta = false; while (!pronta && System.currentTimeMillis() - t0 < 90_000) { val f = CountDownLatch(1); var t = ""; sistema.principale(0) { w!!.evaluateJavascript("document.getElementById('a').textContent") { t = it; f.countDown() } }; f.await(20, TimeUnit.SECONDS); pronta = "42" in t; if (!pronta) Thread.sleep(300) }
            val ms = System.currentTimeMillis() - t0; esige(pronta, "pagina non pronta, $n immagini"); val n0 = n; Thread.sleep(8000); val fps = (n - n0) / 8.0; val d = StringBuilder(); for (q in listOf("innerWidth+'x'+innerHeight", "typeof PB", "document.readyState", "document.body.innerHTML.length", "document.getElementById('a').textContent")) { var t = "(nessuna risposta)"; val f = CountDownLatch(1); sistema.principale(0) { w!!.evaluateJavascript(q) { t = it; f.countDown() } }; f.await(6, TimeUnit.SECONDS); d.append("$q=$t; ") }; val t = d.toString(); esige("1080x1920" in t, t); sistema.principale(0) { MotoreIos.altro("pagina_nascosta_via", w!!) }; esige("\"42\"" in t, t); "pronta in $ms ms, $fps immagini al secondo, $t" }
        for (u in listOf("rtmp://127.0.0.1:1935/live/prova")) p("diretta rtmp") { diretta(u) }
        p("srt") { srt() }
        p("audio acceso e spento 60 volte") { var letti = 0; val c = Fonico.cassa(48000, 2); var suona_ = true; val suona = Thread { val b = ShortArray(960); while (suona_) c.scrivi(b, 0, 960) }; suona.start()
            for (i in 0 until 60) { val m = Fonico.microfono(1)!!; m.avvia(); val b = ByteArray(960); for (k in 0 until i % 7) letti += m.leggi(b, 0, 960); m.ferma() }; val m = Fonico.microfono(2)!!; m.avvia(); val b = ByteArray(1920); val fine = m.leggi(b, 0, 1920); m.ferma(); suona_ = false; suona.join(2000); c.ferma(); esige(fine == 1920, "microfono muto alla fine: $fine"); "letti ${letti / 1024} KB" }
        p("invia al PC (fotocamera)") { versoPc("camera") }
        p("invia al PC (solo microfono)") { versoPc("mic") }
        p("live intera, con scena e scritte") { intera("rtmp://127.0.0.1:1936/live/intera") }
        return righe.toString()
    }
    var chiave = ""
    // fa la parte di OBS: si collega al telefono, si fa riconoscere e conta quello che arriva
    private fun versoPc(modo: String, salva: java.io.File? = null): String {
        chiave = ""; val act = Avvio.attivita
        sistema.principale(0) { act.startService(android.content.Intent(act, StreamService::class.java).setAction(StreamService.ACTION_START).putExtra(StreamService.EXTRA_MODE, modo).putExtra(StreamService.EXTRA_QUALITY, if (salva != null) "medium" else "low").also { if (salva != null) it.putExtra(StreamService.EXTRA_RESULT_CODE, -1).putExtra(StreamService.EXTRA_RESULT_DATA, android.content.Intent("schermo")) }) }
        var k = 0; while (chiave.isEmpty() && k++ < 100) Thread.sleep(50); esige(chiave.isNotEmpty(), "non parte"); Thread.sleep(1500)
        val s = java.net.Socket(); s.connect(java.net.InetSocketAddress("127.0.0.1", Config.FIRST_PORT), 3000); s.soTimeout = 5000
        val i = java.io.DataInputStream(java.io.BufferedInputStream(s.getInputStream())); val o = java.io.DataOutputStream(s.getOutputStream())
        val m = ByteArray(4); i.readFully(m); val np = ByteArray(16); i.readFully(np); val nc = ByteArray(16) { (it * 3).toByte() }
        val key = java.security.MessageDigest.getInstance("SHA-256").run { update(chiave.encodeToByteArray()); update(np); update(nc); digest() }.copyOf(16)
        fun iv(d: Int, n: Long) = java.nio.ByteBuffer.allocate(12).put(80.toByte()).put(66.toByte()).put(d.toByte()).put(0.toByte()).putLong(n).array()
        fun c(modo: Int, d: Int, n: Long) = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding").also { it.init(modo, javax.crypto.spec.SecretKeySpec(key, "AES"), javax.crypto.spec.GCMParameterSpec(128, iv(d, n))) }
        val h = c(1, 2, 0).doFinal("HELLO-OBS".encodeToByteArray()); o.write(nc); o.writeInt(h.size); o.write(h); o.flush()
        var nv = 0; var na = 0; var chiavi = 0; var byte = 0L; var n = 0L; val fine = System.currentTimeMillis() + (if (salva != null) 16_000 else 6000); val suoni = java.io.ByteArrayOutputStream(); val film = java.io.ByteArrayOutputStream()
        try { while (System.currentTimeMillis() < fine) { val b = ByteArray(i.readInt()); i.readFully(b); val p = c(2, 1, n++).doFinal(b); byte += p.size; if (p[0].toInt() == StreamServer.TYPE_VIDEO) { nv++; if (p[1].toInt() and 1 != 0) chiavi++; if (salva != null) { var j = 2; while (!(p[j].toInt() == 0 && p[j + 1].toInt() == 0 && p[j + 2].toInt() == 0 && p[j + 3].toInt() == 1)) j++; film.write(p, j, p.size - j) } } else if (p[0].toInt() == StreamServer.TYPE_AUDIO) { na++; if (salva != null) suoni.write(p, p.size - 1920, 1920) } } } catch (_: java.net.SocketTimeoutException) {}
        s.close(); sistema.principale(0) { StreamService.stop(act) }; Thread.sleep(1500); salva?.let { it.writeBytes(film.toByteArray()); java.io.File(it.path + ".pcm").writeBytes(suoni.toByteArray()) }; esige(nv > (if (modo != "mic") 60 else 1) && chiavi > 0, "video $nv, chiavi $chiavi, audio $na"); return "in ${if (salva != null) 16 else 6} s: video $nv (chiavi $chiavi), audio $na, ${byte / 1024} KB decifrati"
    }
    private fun intera(url: String): String {
        val l = CountDownLatch(1); sistema.principale(0) { Avvio.attivita.findViewById<com.google.android.material.navigation.NavigationBarView>(R.id.bottomNav).selectedItemId = R.id.navLive; l.countDown() }; l.await(); Thread.sleep(3000)
        sistema.principale(0) { Live.provaVerso(url) }; var k = 0; while (Live.phase != Live.Phase.LIVE && k++ < 200) Thread.sleep(50); val f = Live.phase; Thread.sleep(3000); val ow = Ios.cartella("prove"); java.io.File(ow, "live.chiedi").writeText("x"); k = 0; while (java.io.File(ow, "live.chiedi").exists() && k++ < 150) Thread.sleep(100); Thread.sleep(5000)
        val e = Live.error; val inviati = Live.bytesSent; sistema.principale(0) { Live.stopLive() }; Thread.sleep(2000); esige(f == Live.Phase.LIVE, "$f $e demo=${Demo.on} camera=${Ios.concesso("CAMERA")}"); return "fase $f, ${inviati / 1024} KB inviati, errore $e"
    }
    // ---- schermo e app in secondo piano (giro a parte, senza il programma che cerca gli errori: lui terrebbe sveglia l'app)
    private val dove by lazy { java.io.File(Ios.cartella("prove")) }
    private fun script(n: String, decimi: Int = 300) { val f = java.io.File(dove, "$n.vai"); f.writeText("x"); var k = 0; while (f.exists() && k++ < decimi) Thread.sleep(100) } // lo fa giro.sh
    private fun trasmissione(s: Int): Boolean { java.io.File(dove, "secondi.txt").writeText("$s"); val l = CountDownLatch(1); var ok = false; sistema.principale(0) { SchermoIos.chiedi { ok = it; l.countDown() } }; l.await(40, TimeUnit.SECONDS); return ok }
    fun finestra(): String { p("finestrella con la faccia") { faccia("rtmp://127.0.0.1:1940/live/finestra", true) }; return righe.toString() }
    fun sfondo(): String {
        p("schermo al PC") { esige(trasmissione(24), "non collegato"); Thread.sleep(500); versoPc("screen", java.io.File(dove, "pc.h264")).also { Thread.sleep(2500); esige(!SchermoIos.acceso, "non si spegne") } }
        p("live col gioco, app dietro") { dietro("rtmp://127.0.0.1:1937/live/gioco", true) }
        p("live con la fotocamera, app dietro") { dietro("rtmp://127.0.0.1:1938/live/ferma", false) }
        p("fotocamera viva con l'app dietro, e tasto Termina nell'avviso") { faccia("rtmp://127.0.0.1:1939/live/faccia") }
        return righe.toString()
    }
    private fun <T> su(f: () -> T): T { var r: T? = null; val l = CountDownLatch(1); sistema.principale(0) { try { r = f() } finally { l.countDown() } }; l.await(); @Suppress("UNCHECKED_CAST") return r as T }
    private fun senzaSchermo() { su { Live.overlay?.setWebSources(emptyList()) }; SchermoIos.ferma(); var k = 0; while (SchermoIos.acceso && k++ < 100) Thread.sleep(100); esige(!SchermoIos.acceso, "lo schermo non si spegne") }
    private fun dietro(url: String, schermo: Boolean): String { if (!schermo) senzaSchermo()
        val act = Avvio.attivita; val pr = act.getSharedPreferences("live", 0); val scene = PhoneScenes.load(pr); scene.first { it.id == PhoneScenes.BASE_ID }.sources = emptyList(); PhoneScenes.save(pr, scene)
        su { act.findViewById<com.google.android.material.navigation.NavigationBarView>(R.id.bottomNav).selectedItemId = R.id.navLive }; Thread.sleep(4000)
        if (schermo) { esige(trasmissione(170), "non collegato"); su { LiveService.start(act, -1, android.content.Intent("schermo")); Live.overlay?.setWebSources(listOf(PcSource("Schermo", "screen", null, "telefono", w = Live.screenSize().first, h = Live.screenSize().second))) } } else su { LiveService.start(act, 0, null) }
        Thread.sleep(2500); su { LiveService.start(act, 0, null); Live.provaVerso(url) }; var k = 0; while (Live.phase != Live.Phase.LIVE && k++ < 200) Thread.sleep(50); esige(Live.phase == Live.Phase.LIVE, "${Live.phase} ${Live.error}")
        script(if (schermo) "foto_prima" else "foto_prima2"); for (i in 0 until 3) su { Live.overlay?.addChat(ChatLine("Kappa", "#FFC83D", "messaggio prima $i")) }
        Thread.sleep(5000); val prima = Live.bytesSent; script("dietro"); val t0 = System.currentTimeMillis(); val m0 = Live.bytesSent; val giri = ArrayList<Long>(); for (i in 0 until 14) { val t = System.currentTimeMillis(); Thread.sleep(1000); giri.add(System.currentTimeMillis() - t); if (i == 5) su { Live.overlay?.addChat(ChatLine("Kappa", "#FFC83D", "messaggio con l'app dietro")) }; if (i == 8) script(if (schermo) "foto_dietro" else "foto_ferma") }
        val durante = Live.bytesSent - m0; val fase = Live.phase; val era = MotoreIos.dietro; val ms = System.currentTimeMillis() - t0; script("davanti"); Thread.sleep(5000); val dopo = Live.phase; script(if (schermo) "foto_tornata" else "foto_tornata2"); su { Live.stopLive() }; Thread.sleep(2500)
        esige(era, "l'app non era dietro"); esige(fase == Live.Phase.LIVE && dopo == Live.Phase.LIVE, "fase $fase, poi $dopo ${Live.error}"); esige(giri.max() < 3000, "app addormentata: $giri"); esige(durante > 100_000, "mandati solo $durante byte"); return "prima ${prima / 1024} KB, dietro per $ms ms ${durante / 1024} KB, pausa più lunga ${giri.max()} ms"
    }
    // come se iOS lasciasse accesa la fotocamera (finestrella aperta): la scena la compone il processore
    private fun faccia(url: String, soloFinestra: Boolean = false): String { val act = Avvio.attivita; senzaSchermo(); FotoFinta.dietroViva = true; Finestrella.fotocamera(true)
        su { act.findViewById<com.google.android.material.navigation.NavigationBarView>(R.id.bottomNav).selectedItemId = R.id.navLive }; Thread.sleep(3000); Thread.sleep(2000); su { LiveService.start(act, 0, null); Live.provaVerso(url) }; var k = 0; while (Live.phase != Live.Phase.LIVE && k++ < 200) Thread.sleep(50); esige(Live.phase == Live.Phase.LIVE, "${Live.phase} ${Live.error}")
        su { Live.overlay?.addChat(ChatLine("Kappa", "#FFC83D", "messaggio prima")) }; Thread.sleep(4000); val v0 = MotoreIos.conti[6]; val p0 = FotoFinta.senzaPosto; script("dietro"); val v1 = MotoreIos.conti[6]; val t1 = System.currentTimeMillis(); Thread.sleep(4000); su { Live.overlay?.addChat(ChatLine("Kappa", "#FFC83D", "messaggio con l'app dietro")) }; Thread.sleep(6000)
        val al = (MotoreIos.conti[6] - v1) * 1000.0 / (System.currentTimeMillis() - t1); if (soloFinestra) { script("foto_finestra"); val fase = Live.phase; script("davanti"); Thread.sleep(3000); script("foto_tornata"); su { Live.stopLive() }; Thread.sleep(1500); FotoFinta.dietroViva = false; Finestrella.fotocamera(false); esige(fase == Live.Phase.LIVE && al > 8, "fase $fase, video $al"); return "video con l'app dietro %.1f al secondo".format(al) }; script("avviso", 2400); k = 0; while (Live.phase == Live.Phase.LIVE && k++ < 50) Thread.sleep(100); val fine = Live.phase; script("davanti"); Thread.sleep(2000); FotoFinta.dietroViva = false; Finestrella.fotocamera(false)
        val s = "video con l'app dietro %.1f al secondo, fotocamera senza posto ${FotoFinta.senzaPosto - p0} volte, dopo «Sì» $fine".format(al); esige(al > 8, s); esige(fine != Live.Phase.LIVE, s); return s }
    private class Catena(val w: Int, val h: Int, val testa: (ByteArray) -> Unit, val video: (ByteArray, Long, Boolean) -> Unit, val audio: (ByteArray, Long) -> Unit) {
        val cam = CameraCapture(Avvio.attivita, false, 30) { e -> Ios.registro("E", "autoprova", e) }; val enc = VideoEncoder(w, h, 30, 2_500_000, false, false, testa, video, 2f); val aac = AacEncoder(48000, 2, 128000, audio); private var viva = true
        private val suono = Thread { var n = 0L; val t0 = System.nanoTime(); while (viva) { val b = ByteArray(480 * 4); for (i in 0 until 480) { val v = (kotlin.math.sin((n + i) * 2 * kotlin.math.PI * 440 / 48000) * 8000).toInt(); for (c in 0..1) { b[i * 4 + c * 2] = v.toByte(); b[i * 4 + c * 2 + 1] = (v shr 8).toByte() } }; aac.feed(b, (t0 + n * 1_000_000_000 / 48000) / 1000); n += 480; val m = (t0 + n * 1_000_000_000 / 48000 - System.nanoTime()) / 1_000_000; if (m > 0) Thread.sleep(m) } }
        fun parti() { aac.start(); enc.start(); val l = CountDownLatch(1); cam.open(1920) { l.countDown() }; l.await(5, TimeUnit.SECONDS); cam.setEncoderSurface(enc.inputSurface, w, h); cam.startTicking(); suono.start() }
        fun ferma() { viva = false; suono.join(1000); cam.close(); enc.stop(); aac.stop() }
    }
    private fun diretta(url: String): String {
        var nv = 0; var na = 0; var err = ""; var testa: ByteArray? = null; val su = CountDownLatch(1); var t0 = 0L
        val r = RtmpClient(object : ConnectChecker { override fun onConnectionStarted(url: String) {}; override fun onConnectionSuccess() { su.countDown() }; override fun onConnectionFailed(reason: String) { err = reason }; override fun onDisconnect() {}; override fun onAuthError() {}; override fun onAuthSuccess() {} })
        fun info(n: Int, us: Long, k: Boolean) = android.media.MediaCodec.BufferInfo().also { if (t0 == 0L) t0 = us; it.set(0, n, us - t0, if (k) 1 else 0) }
        val c = Catena(720, 1280, { testa = it }, { d, us, k -> nv++; r.sendVideo(java.nio.ByteBuffer.wrap(d), info(d.size, us, k)) }, { d, us -> na++; r.sendAudio(java.nio.ByteBuffer.wrap(d), info(d.size, us, false)) })
        c.parti(); var k = 0; while (testa == null && k++ < 500) Thread.sleep(50); val t = testa ?: run { c.ferma(); throw IllegalStateException("niente video (video $nv, audio $na)") }
        var j = 4; while (j + 3 < t.size && !(t[j].toInt() == 0 && t[j + 1].toInt() == 0 && t[j + 2].toInt() == 0 && t[j + 3].toInt() == 1)) j++
        r.setReTries(0); r.setVideoResolution(720, 1280); r.setFps(30); r.setAudioInfo(48000, true); r.setVideoInfo(java.nio.ByteBuffer.wrap(t.copyOf(j)), java.nio.ByteBuffer.wrap(t.copyOfRange(j, t.size)), null); r.connect(url)
        val ok = su.await(8, TimeUnit.SECONDS); if (ok) { nv = 0; na = 0; MotoreIos.conti.fill(0); c.enc.requestKeyFrame(); Thread.sleep(10_000) }; val s = "in 10 s: video $nv, audio $na, conti ${MotoreIos.conti.joinToString()}"; r.disconnect(); c.ferma(); esige(ok && err.isEmpty(), "collegamento $err"); return s
    }
    private fun srt(): String { val s = SrtIos(); s.opzione("TRANSTYPE", "LIVE"); s.opzione("LATENCY", 300); s.opzione("CONNTIMEO", 15000); s.opzione("PASSPHRASE", "primebroadcaster1"); s.collega("127.0.0.1", 9710); val b = ByteArray(1316) { if (it % 188 == 0) 0x47 else 1 }; repeat(300) { s.manda(b); Thread.sleep(3) }; val q = s.stato(); s.chiudi(); esige(q.pktSent >= 300, "${q.pktSent}"); return "pacchetti ${q.pktSent}, persi ${q.pktSndLoss}, ${q.msRTT} ms" }
}
