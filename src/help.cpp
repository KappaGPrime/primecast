#include "i18n.hpp"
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
	dlg.setWindowTitle(TR("Come funziona · Prime Broadcaster"));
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
		return QString::fromUtf8(sec).arg(TR(t), TR(b));
	};
	QString html = TR("<p style='font-size:15px'><b>Prime Broadcaster</b> rende la diretta più semplice: "
					 "ti avvisa quando qualcosa non va, ti dà chat e attività dentro OBS e collega il "
					 "telefono al PC.</p>");
	html += s("Dove si trova tutto",
		  "<b>Pannelli → Prime Broadcaster</b> (in fondo ai pannelli di OBS): Stato, Attività, Chat e Assistente (con «Apri tutto»).<br>"
		  "<b>Strumenti → Prime Broadcaster</b>: Passaggio telefono / PC, Discord, Interfono, Assistente, Timer maratona, "
		  "Sincronizza webcam e microfono, Controlla se sono pronto per la live, Impostazioni consigliate, Segnala un "
		  "problema e questa guida.");
	html += s("Pannello Stato",
		  "Avvisi quando c'è un problema (microfono muto mentre parli, audio del gioco spento, immagine ferma, live "
		  "saltata…): in rosso gli errori, in giallo le cose da sapere. Sotto: lo stato di account, regia e cloud, e i "
		  "tasti Registi, Passaggio, Cloud, Impostazioni, Controlla le fonti, Come funziona e Sincronizza webcam e microfono.");
	html += s("Più account",
		  "Impostazioni › Account e piattaforme › Cambia account: aggiungi i tuoi canali una volta e poi passi dall'uno "
		  "all'altro con un clic. OBS cambia insieme (canale della live, chiave e pannelli di Twitch), perché ogni account "
		  "ha il suo profilo di OBS. Le scene restano le stesse; bitrate, risoluzione e audio sono di ogni profilo.");
	html += s("Pausa",
		  "Accanto ad «Avvia la trasmissione» c'è il tasto Pausa: mette la scena «Torno subito» e spegne l'audio, la "
		  "diretta resta collegata. «Riprendi» rimette tutto com'era.");
	html += s("Controlla le fonti",
		  "Prima della live controlla microfono, audio del gioco, camere, scena, titolo e categoria. Si apre una "
		  "finestra: in rosso le cose da sistemare, in giallo quelle da guardare (la live funziona lo stesso), in verde "
		  "quelle a posto.");
	html += s("Sincronizza webcam e microfono",
		  "Se in diretta le labbra non vanno a tempo con la voce: inquadri col telefono il codice nella finestra, tieni "
		  "il telefono davanti alla webcam e lui fa lampi e bip. OBS misura di quanto il microfono è avanti o indietro "
		  "e, se premi «Applica», imposta da solo il ritardo del microfono.");
	html += s("Attività",
		  "Follow, sub, gift, bit, raid, donazioni, punti canale e il resto, degli ultimi 30 giorni. Filtri a colori, "
		  "pausa e muto degli avvisi di StreamElements, e il tasto ⟳ per ripetere un avviso in diretta.");
	html += s("Donazioni",
		  "Follow, sub, bit e raid arrivano da Twitch con l'accesso a Prime Broadcaster. Le donazioni in euro arrivano da "
		  "StreamElements o Streamlabs: si collegano dalla riga «Donazioni» del pannello Stato o da Impostazioni → «Account e "
		  "piattaforme», una volta sola per tutti i tuoi PC. Se la riga è rossa l'accesso è scaduto: premi «Rientra». Nightbot, "
		  "Fossabot e gli altri bot della chat non ricevono donazioni e non vanno collegati.");
	html += s("Chat",
		  "La chat del canale dentro OBS, con le emote (anche 7TV, BTTV, FFZ), la lista degli utenti e i comandi "
		  "come /mod, /ban, /annuncio che si eseguono senza finire in chat.");
	html += s("Cloud: scene sul tuo Drive",
		  "Le scene si salvano sul <b>tuo</b> Google Drive o Dropbox (collegalo in Cloud → «VOD nel cloud»), nella "
		  "cartella «Prime Broadcaster» → «Scene»: le ritrovi su ogni PC e sul telefono. Se OBS non trova un file "
		  "(immagine, video), il plugin lo riprende dal cloud da solo. «Elimina dal cloud» mette nel cestino del Drive "
		  "solo i file creati dal plugin che nessun salvataggio usa più.");
	html += s("VOD nel cloud",
		  "Quando avvii una registrazione ti chiede se salvarla nel cloud: finita, si carica da sola nella cartella "
		  "«Prime Broadcaster» → «VOD» (o su YouTube), col titolo della live e la data. Dal PC non si cancella niente da "
		  "solo: solo se spunti «Cancella dal PC dopo 3 giorni». Se la cancelli dal cloud compare un cerchio giallo; "
		  "ricaricandola torna verde.");
	html += s("Timer maratona",
		  "Timer per le subathon (Strumenti → Timer maratona): sub, sub regalate, bit, donazioni, follow, raid e punti "
		  "canale aggiungono o tolgono i secondi che scegli tu (anche col segno meno, e può andare in negativo). Tetto "
		  "massimo, ripresa dopo un crash, aspetto, colori che cambiano, animazioni, barra obiettivo a forme (cuore, "
		  "clessidra, fucile…) con traguardi intermedi a tacche, ed effetti (bolle, tifosi, monete, stelle cadenti, fuochi d'artificio, cuoricini, numeri volanti). I mod lo comandano in chat con !timer +10m, !timer -30s, "
		  "!timer pausa, !timer riprendi.");
	html += s("Account collegati, chat unificata e multistream",
		  "In Impostazioni → «Account e piattaforme» colleghi anche le altre piattaforme (Twitch, Kick, YouTube) col loro "
		  "login. Il pannello «Chat unificata» mostra le loro chat insieme (con i filtri per piattaforma) e ci scrivi "
		  "su una o su tutte. Con «Manda la diretta anche qui», quando avvii la diretta in OBS parte anche su quelle "
		  "piattaforme, con la stessa codifica (al PC non pesa di più, serve solo più connessione in uscita).");
	html += s("TikTok",
		  "In Impostazioni → «Account e piattaforme» premi «Imposta» accanto a TikTok. Quando avvii la diretta il plugin ti "
		  "chiede se vuoi andare anche lì: apri TikTok, copia l'URL del server e la chiave e incollali. TikTok riceve la stessa "
		  "immagine di OBS. Serve un account abilitato da TikTok alle live da PC con la chiave, e i codici cambiano a ogni live "
		  "(il plugin non li salva). Puoi chiudere solo TikTok e lasciare accese le altre.");
	html += s("Assistente",
		  "Gli scrivi il problema (es. «la webcam è nera») e lui controlla il tuo OBS e ti dice come risolvere, o lo "
		  "sistema da solo. Usa Claude con una chiave API (si collega dal tasto «Chiave»).");
	html += s("Discord",
		  "Ogni amico in chiamata su Discord compare in OBS sempre nel suo riquadro fisso (anche con la webcam spenta, "
		  "con cornice e immagine del profilo). Gli amici non devono installare niente. «Crea griglia automatica» fa "
		  "una scena con i posti numerati: la condivisione che guardi in Discord va grande e le webcam piccole "
		  "intorno. Con «Posti automatici» chi non rientra entro i minuti scelti lascia il posto a chi è appena "
		  "entrato; i posti «Bloccati» restano sempre alla stessa persona.");
	html += s("Regia dal telefono e dal browser",
		  "Dall'app o dal browser (anche iPhone, iPad, Mac) cambi scena, alzi o abbassi l'audio, accendi e spegni "
		  "fonti, avvii e fermi diretta e registrazione, cambi titolo e categoria, leggi e scrivi in chat (con i tasti "
		  "per sospendere e bannare), comandi il timer maratona e usi l'assistente. Puoi dare la regia anche ad altre "
		  "persone (Registi), ognuna con i suoi permessi: entrano col loro account.");
	html += s("Interfono",
		  "Il regista ti parla in privato tenendo premuto un tasto: lo senti solo tu (nelle cuffie che scegli), non va "
		  "in diretta.");
	html += s("Telefono come fonte",
		  "La fonte «Telefono (Prime Broadcaster)» mostra in OBS la fotocamera o lo schermo del telefono (anche un "
		  "gioco), senza indirizzi IP da scrivere: si trovano da soli con il tuo account. Nell'app scegli la rete: "
		  "«Diretto» (quasi istantaneo, con rete stabile) o «IRL» (quando sei in giro). Nelle proprietà della fonte c'è anche "
		  "«Sincronizza audio e video (lampo e bip)» per il telefono.");
	html += s("Passaggio telefono ↔ PC",
		  "Passi la diretta dal telefono al PC e al contrario. Mentre uno si stacca e l'altro parte, il pubblico vede "
		  "l'immagine o il video che scegli tu, così non sembra una disconnessione.");
	html += s("Impostazioni consigliate",
		  "Controlla il tuo PC e la connessione e imposta OBS da solo (encoder, bitrate, risoluzione, FPS).");
	html += s("Segnala un problema",
		  "Se qualcosa non va, Strumenti → Segnala un problema: scrivi cosa stavi facendo e ci arriva insieme al log "
		  "di OBS. Se OBS crasha, la segnalazione parte da sola al riavvio.");
	html += s("Consiglio",
		  "Scarica l'app <b>Prime Broadcaster</b> sul telefono: con lo stesso account hai regia, diretta "
		  "dal telefono e invio al PC.");
	text->setText(html);
	sa->setWidget(text);
	lay->addWidget(sa, 1);
	scrollhint::attach(sa);
	auto *foot = new QHBoxLayout();
	auto *app = new QPushButton(TR("Scarica l'app per Android"));
	app->setObjectName("main");
	QObject::connect(app, &QPushButton::clicked, &dlg, []() {
		QDesktopServices::openUrl(
			QUrl("https://github.com/KappaGPrime/primecast/releases/download/ultima/PrimeBroadcaster-Android.apk"));
	});
	auto *close = new QPushButton(TR("Chiudi"));
	QObject::connect(close, &QPushButton::clicked, &dlg, &QDialog::accept);
	foot->addWidget(app);
	foot->addStretch(1);
	foot->addWidget(close);
	lay->addLayout(foot);
	dlg.exec();
}

} // namespace pbhelp
