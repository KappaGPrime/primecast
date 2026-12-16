#include "help.hpp"
#include "scroll_hint.hpp"

#include <QDesktopServices>
#include <QDialog>
#include <QHBoxLayout>
#include <QLabel>
#include <QPushButton>
#include <QScrollArea>
#include <QUrl>
#include <QVBoxLayout>

namespace pbhelp {

void open(QWidget *parent)
{
	QDialog dlg(parent);
	dlg.setWindowTitle(QString::fromUtf8("Come funziona · Prime Broadcaster"));
	dlg.setStyleSheet("QDialog { background: #1E2028; color: #E6E7EE; }"
			  "QPushButton { background: #272A34; border: 1px solid #3A3D4A; border-radius: 6px; padding: 6px 14px; color: #E6E7EE; }"
			  "QPushButton#main { background: #FFC83D; border: 0; color: #14110A; font-weight: 600; }");
	dlg.resize(520, 640);
	auto *lay = new QVBoxLayout(&dlg);
	auto *sa = new QScrollArea(&dlg);
	sa->setWidgetResizable(true);
	sa->setFrameShape(QFrame::NoFrame);
	auto *text = new QLabel();
	text->setWordWrap(true);
	text->setTextFormat(Qt::RichText);
	text->setContentsMargins(6, 6, 6, 6);
	const char *sec = "<p style='margin-top:14px'><b style='color:#FFC83D'>%1</b><br>%2</p>";
	auto s = [&](const char *t, const char *b) {
		return QString::fromUtf8(sec).arg(QString::fromUtf8(t), QString::fromUtf8(b));
	};
	QString html = QString::fromUtf8("<p style='font-size:15px'><b>Prime Broadcaster</b> rende la diretta più semplice: "
					 "ti avvisa quando qualcosa non va, ti dà chat e attività dentro OBS e collega il "
					 "telefono al PC.</p>");
	html += s("Dove si trova tutto",
		  "<b>Pannelli → Prime Broadcaster</b> (in fondo ai pannelli di OBS): Stato, Attività, Chat e Assistente (con «Apri tutto»).<br>"
		  "<b>Strumenti → Prime Broadcaster</b>: Assistente, Timer maratona, Passaggio telefono / PC, Impostazioni "
		  "consigliate, Segnala un problema e questa guida.");
	html += s("Pannello Stato",
		  "Avvisi in rosso quando c'è un problema (microfono muto mentre parli, audio del gioco spento, immagine "
		  "ferma, live saltata…), lo stato di account, regia e cloud, e i tasti per Registi, Passaggio, Cloud e Impostazioni.");
	html += s("Attività",
		  "Follow, sub, gift, bit, raid, donazioni, punti canale e il resto, degli ultimi 30 giorni. Filtri a colori, "
		  "pausa e muto degli avvisi di StreamElements, e il tasto ⟳ per ripetere un avviso in diretta.");
	html += s("Chat",
		  "La chat del canale dentro OBS, con le emote (anche 7TV, BTTV, FFZ), la lista degli utenti e i comandi "
		  "come /mod, /ban, /annuncio che si eseguono senza finire in chat.");
	html += s("Cloud",
		  "Salva le tue scene nel cloud e le ritrovi su un altro PC. Se OBS non trova un file (immagine, video), "
		  "il plugin lo riprende dal cloud da solo.");
	html += s("VOD nel cloud",
		  "Nella finestra Cloud colleghi Google Drive, YouTube o Dropbox. Quando avvii una registrazione ti chiede se "
		  "salvarla nel cloud: finita, si carica da sola (con la barra di avanzamento) nella cartella «Prime Broadcaster VOD». "
		  "Dopo 3 giorni si cancella dal PC, a meno che spunti «Non cancellare dal PC». Se la cancelli dal cloud compare un "
		  "cerchio giallo.");
	html += s("Timer maratona",
		  "Timer per le subathon (Strumenti → Timer maratona): sub, sub regalate, bit, donazioni, follow, raid e punti "
		  "canale aggiungono o tolgono i secondi che scegli tu (anche col segno meno, e può andare in negativo). Tetto "
		  "massimo, ripresa dopo un crash, aspetto, colori che cambiano, animazioni, barra obiettivo a forme (cuore, "
		  "clessidra, fucile…) con traguardi intermedi a tacche, ed effetti (bolle, tifosi, monete, stelle cadenti, fuochi d'artificio, cuoricini, numeri volanti). I mod lo comandano in chat con !timer +10m, !timer -30s, "
		  "!timer pausa, !timer riprendi.");
	html += s("Assistente",
		  "Gli scrivi il problema (es. «la webcam è nera») e lui controlla il tuo OBS e ti dice come risolvere, o lo "
		  "sistema da solo. Usa Claude con una chiave API (si collega dal tasto «Chiave»).");
	html += s("Regia dal telefono",
		  "Dall'app cambi scena, alzi o abbassi l'audio, accendi e spegni fonti, avvii e fermi diretta e "
		  "registrazione, cambi titolo e categoria, scrivi in chat, comandi il timer maratona e usi l'assistente. "
		  "Puoi dare la regia anche ad altre persone (Registi), ognuna con i suoi permessi.");
	html += s("Telefono come fonte",
		  "La fonte «Telefono (Prime Broadcaster)» mostra in OBS la fotocamera o lo schermo del telefono "
		  "(anche un gioco), senza indirizzi IP da scrivere: si trovano da soli con il tuo account.");
	html += s("Passaggio telefono ↔ PC",
		  "Passi la diretta dal telefono al PC e al contrario. Mentre uno si stacca e l'altro parte, il pubblico vede "
		  "l'immagine o il video che scegli tu, così non sembra una disconnessione.");
	html += s("Impostazioni consigliate",
		  "Controlla il tuo PC e la connessione e imposta OBS da solo (encoder, bitrate, risoluzione, FPS).");
	html += s("Segnala un problema",
		  "Se qualcosa non va, Strumenti → Segnala un problema: scrivi cosa stavi facendo e ci arriva insieme al log "
		  "di OBS. Se OBS crasha, la segnalazione parte da sola al riavvio.");
	html += s("Consiglio",
		  "Scarica l'app <b>Prime Broadcaster</b> sul telefono: con lo stesso account Twitch hai regia, diretta "
		  "dal telefono e invio al PC.");
	text->setText(html);
	sa->setWidget(text);
	lay->addWidget(sa, 1);
	scrollhint::attach(sa);
	auto *foot = new QHBoxLayout();
	auto *app = new QPushButton(QString::fromUtf8("Scarica l'app per Android"));
	app->setObjectName("main");
	QObject::connect(app, &QPushButton::clicked, &dlg, []() {
		QDesktopServices::openUrl(
			QUrl("https://github.com/KappaGPrime/primecast/releases/download/ultima/PrimeBroadcaster-Android.apk"));
	});
	auto *close = new QPushButton(QString::fromUtf8("Chiudi"));
	QObject::connect(close, &QPushButton::clicked, &dlg, &QDialog::accept);
	foot->addWidget(app);
	foot->addStretch(1);
	foot->addWidget(close);
	lay->addLayout(foot);
	dlg.exec();
}

} // namespace pbhelp
