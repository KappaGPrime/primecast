#include "accounts.hpp"
#include "i18n.hpp"
#include "precheck.hpp"

#include "assistant.hpp"
#include "auth.hpp"
#include "claude_dock.hpp"
#include "extras.hpp"
#include "twitch.hpp"

#include <obs-frontend-api.h>
#include <obs-module.h>
#include <util/config-file.h>
#include <util/platform.h>

#include <QApplication>
#include <QDialog>
#include <QFrame>
#include <QStringList>
#include <QDir>
#include <QFile>
#include <QHBoxLayout>
#include <QJsonDocument>
#include <QJsonObject>
#include <QLabel>
#include <QPointer>
#include <QPushButton>
#include <QScrollArea>
#include <QStorageInfo>
#include <QVBoxLayout>

#include <cstring>
#include <memory>
#include <thread>

namespace {

void add(QJsonArray &out, const char *id, const QString &label, const char *status, const QString &detail)
{
	out.append(QJsonObject{{"id", id}, {"label", label}, {"status", status}, {"detail", detail}});
}

QString str(const char *s)
{
	return QString::fromUtf8(s ? s : "");
}

double pct(int part, int total)
{
	return total > 0 ? part * 100.0 / total : 0.0;
}

// Bitrate e encoder della diretta, da «Uscita» di OBS (semplice o avanzata)
void streamSettings(int &kbps, QString &encoder)
{
	kbps = 0;
	config_t *prof = obs_frontend_get_profile_config();
	if (!prof)
		return;
	const char *mode = config_get_string(prof, "Output", "Mode");
	bool adv = mode && strcmp(mode, "Advanced") == 0;
	if (!adv) {
		kbps = (int)config_get_uint(prof, "SimpleOutput", "VBitrate");
		encoder = str(config_get_string(prof, "SimpleOutput", "StreamEncoder"));
		return;
	}
	encoder = str(config_get_string(prof, "AdvOut", "Encoder"));
	char *dir = obs_frontend_get_current_profile_path();
	QFile f(QDir(str(dir)).filePath("streamEncoder.json"));
	bfree(dir);
	if (f.open(QIODevice::ReadOnly))
		kbps = QJsonDocument::fromJson(f.readAll()).object().value("bitrate").toInt(2500); // 2500 = valore base di OBS
	else
		kbps = 2500;
}

QString recordingPath()
{
	config_t *prof = obs_frontend_get_profile_config();
	if (!prof)
		return QString();
	const char *mode = config_get_string(prof, "Output", "Mode");
	bool adv = mode && strcmp(mode, "Advanced") == 0;
	return str(config_get_string(prof, adv ? "AdvOut" : "SimpleOutput", adv ? "RecFilePath" : "FilePath"));
}

bool isCamera(const char *id)
{
	return strcmp(id, "dshow_input") == 0 || strcmp(id, "av_capture_input") == 0 ||
	       strcmp(id, "av_capture_input_v2") == 0 || strcmp(id, "v4l2_input") == 0;
}

struct SceneScan {
	QStringList empty;   // fonti visibili ma senza immagine (0x0)
	QStringList cameras; // webcam in onda
};

void scanItems(obs_scene_t *scene, SceneScan &out)
{
	obs_scene_enum_items(
		scene,
		[](obs_scene_t *, obs_sceneitem_t *item, void *param) {
			auto *o = static_cast<SceneScan *>(param);
			if (!obs_sceneitem_visible(item))
				return true;
			obs_source_t *s = obs_sceneitem_get_source(item);
			if (obs_source_is_group(s)) {
				scanItems(obs_group_from_source(s), *o);
				return true;
			}
			if (obs_source_is_scene(s)) {
				scanItems(obs_scene_from_source(s), *o);
				return true;
			}
			uint32_t flags = obs_source_get_output_flags(s);
			const char *id = obs_source_get_id(s);
			QString name = str(obs_source_get_name(s));
			if (isCamera(id))
				o->cameras << name;
			if ((flags & OBS_SOURCE_VIDEO) && obs_source_get_width(s) == 0 && obs_source_get_height(s) == 0 &&
			    !o->empty.contains(name))
				o->empty << name;
			return true;
		},
		&out);
}

} // namespace

namespace precheck {

QJsonArray run()
{
	QJsonArray out;
	const QString platform = Auth::instance().platform();
	const QString platformName = Auth::platformLabel(platform);

	// 1) Account e servizio di diretta
	if (!Auth::instance().loggedIn())
		add(out, "account", "Account Prime Broadcaster", "yellow", "Non hai fatto l'accesso: regia, chat e cloud non funzionano.");
	else
		add(out, "account", "Account Prime Broadcaster", "green", QString("Collegato con %1.").arg(platformName));
	{
		obs_service_t *svc = obs_frontend_get_streaming_service();
		const char *key = svc ? obs_service_get_connect_info(svc, OBS_SERVICE_CONNECT_INFO_STREAM_KEY) : nullptr;
		const char *url = svc ? obs_service_get_connect_info(svc, OBS_SERVICE_CONNECT_INFO_SERVER_URL) : nullptr;
		if (!svc)
			add(out, "service", "Servizio di diretta", "grey", "OBS non dice quale servizio è impostato.");
		else if (!url || !*url || !key || !*key)
			add(out, "service", "Servizio di diretta", "red",
			    "Manca il server o la chiave di trasmissione (Impostazioni › Trasmissione).");
		else
			add(out, "service", "Servizio di diretta", "green", QString("Server impostato: %1").arg(str(url)));
		const accounts::Problem wrong = accounts::problem();
		if (wrong.kind == accounts::Problem::OtherChannel)
			add(out, "channel", "Canale della diretta", "red",
			    QString("OBS va in live su %1, ma qui sei entrato con %2.").arg(wrong.obs, wrong.me));
	}

	// 2) Video: risoluzione e fotogrammi al secondo
	obs_video_info ovi;
	if (obs_get_video_info(&ovi)) {
		double fps = ovi.fps_den ? (double)ovi.fps_num / ovi.fps_den : 0.0;
		QString d = QString("Uscita %1×%2 a %3 FPS.").arg(ovi.output_width).arg(ovi.output_height).arg(fps, 0, 'f', 0);
		bool odd = ovi.output_height > 1080 && platform != "youtube";
		bool lowFps = fps < 29.5;
		add(out, "video", "Risoluzione e FPS", odd || lowFps ? "yellow" : "green",
		    odd ? d + " Oltre 1080p su " + platformName + " di solito non serve e pesa di più."
			: lowFps ? d + " Sotto i 30 FPS la diretta sembra a scatti." : d);
	} else {
		add(out, "video", "Risoluzione e FPS", "grey", "Impostazioni video non leggibili.");
	}

	// 3) Encoder e bitrate
	int kbps = 0;
	QString encoder;
	streamSettings(kbps, encoder);
	bool software = encoder.contains("x264", Qt::CaseInsensitive);
	{
		QJsonObject pc = extras::pcStatus();
		double cpu = pc.value("cpu").toDouble(-1);
		if (software && cpu > 60)
			add(out, "encoder", "Encoder", "yellow",
			    QString("Codifica col processore (x264) e CPU già al %1%: meglio quella della scheda video (NVENC, AMF o QuickSync).")
				    .arg(cpu, 0, 'f', 0));
		else
			add(out, "encoder", "Encoder", "green",
			    software ? "Codifica col processore (x264): va bene se il PC regge."
				     : QString("Codifica con la scheda video (%1).").arg(encoder));
	}
	{
		int max = platform == "youtube" ? 51000 : platform == "kick" ? 8000 : 8000;
		const char *st = kbps <= 0 ? "grey" : kbps > max ? "yellow" : kbps < 2500 ? "yellow" : "green";
		QString d = kbps <= 0 ? "Bitrate non leggibile."
			    : kbps > max ? QString("%1 kbps: oltre il massimo consigliato da %2 (%3 kbps).").arg(kbps).arg(platformName).arg(max)
			    : kbps < 2500 ? QString("%1 kbps: basso, l'immagine verrà sgranata nei movimenti.").arg(kbps)
					  : QString("%1 kbps.").arg(kbps);
		add(out, "bitrate", "Bitrate", st, d);
	}

	// 4) Prestazioni: CPU e fotogrammi persi da quando OBS è aperto
	{
		QJsonObject pc = extras::pcStatus();
		double cpu = pc.value("cpu").toDouble(-1);
		if (cpu < 0)
			add(out, "cpu", "Processore", "grey", "Uso del processore non disponibile.");
		else
			add(out, "cpu", "Processore", cpu > 85 ? "red" : cpu > 65 ? "yellow" : "green",
			    QString("In uso al %1%.").arg(cpu, 0, 'f', 0));
		int rl = pc.value("render_lagged").toInt(), rt = pc.value("render_total").toInt();
		int es = pc.value("encoder_skipped").toInt(), et = pc.value("encoder_total").toInt();
		double r = pct(rl, rt), e = pct(es, et);
		if (rt < 300 && et < 300)
			add(out, "frames", "Fotogrammi persi", "grey", "OBS è aperto da troppo poco per dirlo.");
		else
			add(out, "frames", "Fotogrammi persi", (r > 5 || e > 5) ? "red" : (r > 1 || e > 1) ? "yellow" : "green",
			    QString("Scheda video (troppa grafica): %1% · Codifica (PC troppo carico): %2%")
				    .arg(r, 0, 'f', 1)
				    .arg(e, 0, 'f', 1));
	}

	// 5) Microfono
	{
		QString mic = extras::mainMic();
		QStringList alerts = Assistant::instance().alerts();
		QString micAlert;
		for (const QString &a : alerts)
			if (a.contains(QString::fromUtf8("🎤")) || a.contains("microfono", Qt::CaseInsensitive))
				micAlert = a;
		if (mic.isEmpty()) {
			add(out, "mic", "Microfono", "red", "Nessun microfono in OBS (né nelle impostazioni audio né nella scena in onda).");
		} else if (!micAlert.isEmpty()) {
			add(out, "mic", "Microfono", "red", micAlert);
		} else {
			bool muted = false;
			if (obs_source_t *s = obs_get_source_by_name(mic.toUtf8().constData())) {
				muted = obs_source_muted(s);
				obs_source_release(s);
			}
			add(out, "mic", "Microfono", muted ? "yellow" : "green",
			    muted ? QString("«%1» è mutato in OBS.").arg(mic) : QString("«%1» acceso.").arg(mic));
		}
	}

	// 6) Scena in onda: webcam e fonti vuote
	SceneScan scan;
	if (obs_source_t *cur = obs_frontend_get_current_scene()) {
		scanItems(obs_scene_from_source(cur), scan);
		obs_source_release(cur);
	}
	if (extras::webcamDown())
		add(out, "camera", "Webcam", "red", "Una webcam in scena non manda immagine (staccata o usata da un altro programma).");
	else if (scan.cameras.isEmpty())
		add(out, "camera", "Webcam", "grey", "Nella scena in onda non c'è una webcam.");
	else
		add(out, "camera", "Webcam", "green", QString("Funziona: %1").arg(scan.cameras.join(", ")));
	add(out, "empty", "Fonti vuote nella scena in onda", scan.empty.isEmpty() ? "green" : "yellow",
	    scan.empty.isEmpty() ? "Nessuna." : QString("Senza immagine: %1").arg(scan.empty.join(", ")));

	// audio del gioco, microfono muto in Windows, webcam ferma
	for (const QJsonValue &v : Assistant::instance().sourceChecks())
		out.append(v);

	// 7) File mancanti in tutte le scene
	{
		QStringList missing;
		obs_enum_sources(
			[](void *param, obs_source_t *s) {
				obs_missing_files_t *mf = obs_source_get_missing_files(s);
				if (mf) {
					if (obs_missing_files_count(mf) > 0)
						static_cast<QStringList *>(param)->append(QString::fromUtf8(obs_source_get_name(s)));
					obs_missing_files_destroy(mf);
				}
				return true;
			},
			&missing);
		add(out, "files", "File delle scene", missing.isEmpty() ? "green" : "red",
		    missing.isEmpty() ? "Nessun file mancante." : QString("File non trovati in: %1").arg(missing.join(", ")));
	}

	// 8) Spazio su disco per la registrazione
	{
		QString path = recordingPath();
		QStorageInfo si(path);
		if (path.isEmpty() || !si.isValid()) {
			add(out, "disk", "Spazio per le registrazioni", "grey", "Cartella delle registrazioni non trovata.");
		} else {
			double gb = si.bytesAvailable() / 1073741824.0;
			add(out, "disk", "Spazio per le registrazioni", gb < 5 ? "red" : gb < 20 ? "yellow" : "green",
			    QString("%1 GB liberi in %2").arg(gb, 0, 'f', 1).arg(QDir::toNativeSeparators(path)));
		}
	}

	// 9) Connessione: si misura solo trasmettendo
	if (obs_output_t *o = obs_frontend_get_streaming_output()) {
		bool live = obs_output_active(o);
		int dropped = obs_output_get_frames_dropped(o), total = obs_output_get_total_frames(o);
		obs_output_release(o);
		if (live && total > 300) {
			double p = pct(dropped, total);
			add(out, "network", "Connessione", p > 5 ? "red" : p > 1 ? "yellow" : "green",
			    QString("Fotogrammi persi per la rete: %1%").arg(p, 0, 'f', 1));
		} else {
			add(out, "network", "Connessione", "grey", "La velocità si misura solo in diretta: la controlliamo appena parti.");
		}
	} else {
		add(out, "network", "Connessione", "grey", "La velocità si misura solo in diretta: la controlliamo appena parti.");
	}

	// 10) Altri avvisi già trovati dal plugin (gioco senza audio, immagine ferma, ecc.)
	for (const QString &a : Assistant::instance().alerts())
		if (!a.contains(QString::fromUtf8("🎤")) && !a.contains("microfono", Qt::CaseInsensitive))
			add(out, "alert", "Avviso", "red", a);
	return out;
}

QString asText(const QJsonArray &items)
{
	QStringList lines;
	for (const QJsonValue &v : items) {
		QJsonObject o = v.toObject();
		QString st = o.value("status").toString();
		QString word = st == "green" ? "OK" : st == "yellow" ? "AVVISO" : st == "red" ? "PROBLEMA" : "NON VERIFICATO";
		lines << QString("[%1] %2: %3").arg(word, o.value("label").toString(), o.value("detail").toString());
	}
	return lines.join("\n");
}

void showWindow(QWidget *parent)
{
	static QPointer<QDialog> dlg;
	if (dlg) {
		dlg->close();
		dlg->deleteLater();
	}
	dlg = new QDialog(parent);
	dlg->setAttribute(Qt::WA_DeleteOnClose);
	dlg->setWindowTitle(TR("Sono pronto per la diretta?") + QString::fromUtf8(" · Prime Broadcaster"));
	dlg->setMinimumWidth(520);
	dlg->setStyleSheet("QDialog { background: #16171D; color: #E6E7EE; }"
			   "QLabel { color: #E6E7EE; }"
			   "QLabel#detail { color: #A3A6B4; font-size: 12px; }"
			   "QFrame#row { background: #1E2028; border-radius: 8px; }"
			   "QPushButton { background: #272A34; border: 1px solid #3A3D4A; border-radius: 6px; padding: 7px 14px; color: #E6E7EE; }"
			   "QPushButton#main { background: #FFC83D; border: 0; color: #14110A; font-weight: 600; }");
	auto *lay = new QVBoxLayout(dlg);
	auto *title = new QLabel;
	lay->addWidget(title);
	auto *scroll = new QScrollArea;
	scroll->setWidgetResizable(true);
	scroll->setFrameShape(QFrame::NoFrame);
	auto *list = new QWidget;
	auto *ll = new QVBoxLayout(list);
	ll->setContentsMargins(0, 0, 0, 0);
	ll->setSpacing(6);
	scroll->setWidget(list);
	lay->addWidget(scroll, 1);

	auto items = std::make_shared<QJsonArray>(run());
	auto fill = [title, ll, items]() {
		while (QLayoutItem *it = ll->takeAt(0)) {
			delete it->widget();
			delete it;
		}
		int red = 0, yellow = 0;
		for (const QJsonValue &v : *items) {
			QJsonObject o = v.toObject();
			QString st = o.value("status").toString();
			red += st == "red";
			yellow += st == "yellow";
			const char *color = st == "green" ? "#3CDC8C" : st == "yellow" ? "#FFC83D" : st == "red" ? "#FF4D6A" : "#6B6F7E";
			auto *row = new QFrame;
			row->setObjectName("row");
			auto *rl = new QHBoxLayout(row);
			auto *dot = new QLabel(QString::fromUtf8("●"));
			dot->setStyleSheet(QString("color: %1; font-size: 18px;").arg(color));
			rl->addWidget(dot, 0, Qt::AlignTop);
			auto *texts = new QVBoxLayout;
			texts->setSpacing(1);
			texts->addWidget(new QLabel("<b>" + o.value("label").toString().toHtmlEscaped() + "</b>"));
			auto *d = new QLabel(o.value("detail").toString());
			d->setObjectName("detail");
			d->setWordWrap(true);
			texts->addWidget(d);
			rl->addLayout(texts, 1);
			ll->addWidget(row);
		}
		ll->addStretch(1);
		title->setText(red ? TR("<h3 style='color:#FF4D6A'>%1 problemi da sistemare prima di partire</h3>").arg(red)
			       : yellow ? TR("<h3 style='color:#FFC83D'>Puoi partire, ma guarda gli avvisi</h3>")
					: TR("<h3 style='color:#3CDC8C'>Tutto pronto: puoi andare in live</h3>"));
	};
	fill();
	// Titolo e categoria arrivano da Twitch un attimo dopo
	QPointer<QDialog> self(dlg);
	auto channel = [self, items, fill]() {
		if (!Twitch::instance().linked())
			return;
		std::thread([self, items, fill]() {
			Twitch::Channel ch = Twitch::instance().channel();
			QMetaObject::invokeMethod(qApp, [self, items, fill, ch]() {
				if (!self || !ch.ok)
					return;
				bool empty = ch.title.trimmed().isEmpty();
				add(*items, "title", TR("Titolo e categoria"), empty ? "yellow" : "green",
				    empty ? TR("Titolo della live vuoto")
					  : QString::fromUtf8("%1 · %2").arg(ch.title, ch.gameName.isEmpty() ? QString::fromUtf8("—") : ch.gameName));
				fill();
			});
		}).detach();
	};
	channel();

	auto *buttons = new QHBoxLayout;
	auto *again = new QPushButton(TR("Ricontrolla"));
	auto *claude = new QPushButton(TR("Chiedi a Claude come risolvere"));
	claude->setObjectName("main");
	auto *close = new QPushButton(TR("Chiudi"));
	buttons->addWidget(again);
	buttons->addStretch(1);
	buttons->addWidget(claude);
	buttons->addWidget(close);
	lay->addLayout(buttons);
	QObject::connect(again, &QPushButton::clicked, dlg, [items, fill, channel]() {
		*items = run();
		fill();
		channel();
	});
	QObject::connect(close, &QPushButton::clicked, dlg, &QDialog::close);
	QObject::connect(claude, &QPushButton::clicked, dlg, [items, parent]() {
		QWidget *w = ClaudeDock::window(parent);
		w->show();
		w->raise();
		if (ClaudeDock *a = ClaudeDock::instance())
			a->ask(TR("Ho fatto il controllo prima della live. Spiegami in modo semplice cosa non va e "
						 "come lo sistemo, partendo dai problemi rossi:\n\n") +
			       asText(*items));
	});
	dlg->resize(560, 620);
	dlg->show();
}

} // namespace precheck
