#include "setup_wizard.hpp"
#include "auth.hpp"
#include "config.hpp"
#include "http.hpp"

#include <obs-frontend-api.h>
#include <obs-module.h>
#include <plugin-support.h>
#include <util/config-file.h>
#include <util/platform.h>

#include <QApplication>
#include <QDialog>
#include <QDialogButtonBox>
#include <QElapsedTimer>
#include <QFile>
#include <QGuiApplication>
#include <QJsonDocument>
#include <QJsonObject>
#include <QLabel>
#include <QMessageBox>
#include <QPointer>
#include <QProgressDialog>
#include <QPushButton>
#include <QScreen>
#include <QThread>
#include <QVBoxLayout>

#include <algorithm>
#include <cstring>
#include <random>
#include <string>
#include <thread>

namespace {

struct Analysis {
	QString gpu;
	int cores = 0;
	int monitorW = 1920, monitorH = 1080;
	double uploadKbps = 0; // 0 = non misurata
	QString speedError;
	QString encoder;     // id dell'encoder scelto
	QString encoderName; // nome leggibile
	bool hardware = false;
};

struct Plan {
	int outW = 1280, outH = 720, fps = 30, bitrate = 3000;
	int baseW = 1920, baseH = 1080;
};

QString flagPath()
{
	char *p = obs_module_config_path("setup.json");
	QString s = QString::fromUtf8(p);
	bfree(p);
	return s;
}

bool alreadyAsked()
{
	QFile f(flagPath());
	if (!f.open(QIODevice::ReadOnly))
		return false;
	return QJsonDocument::fromJson(f.readAll()).object().value("asked").toBool();
}

void markAsked()
{
	char *dir = obs_module_config_path("");
	os_mkdirs(dir);
	bfree(dir);
	QFile f(flagPath());
	if (f.open(QIODevice::WriteOnly | QIODevice::Truncate)) {
		QJsonObject o;
		o["asked"] = true;
		f.write(QJsonDocument(o).toJson());
	}
}

bool encoderUsable(const char *id)
{
	const char *t = nullptr;
	for (size_t i = 0; obs_enum_encoder_types(i, &t); i++) {
		if (t && strcmp(t, id) == 0)
			return (obs_get_encoder_caps(id) & OBS_ENCODER_CAP_DEPRECATED) == 0;
	}
	return false;
}

void pickEncoder(Analysis &a)
{
	// In ordine: NVIDIA, AMD, Intel (scheda video: il PC resta libero per il gioco), poi processore.
	struct C {
		const char *id;
		const char *name;
		bool hw;
	};
	const C list[] = {{"obs_nvenc_h264_tex", "NVIDIA NVENC H.264", true},
			  {"jim_nvenc", "NVIDIA NVENC H.264", true},
			  {"h264_texture_amf", "AMD AMF H.264", true},
			  {"obs_qsv11_v2", "Intel Quick Sync H.264", true},
			  {"obs_qsv11", "Intel Quick Sync H.264", true},
			  {"obs_x264", "x264 (processore)", false}};
	for (const C &c : list) {
		if (encoderUsable(c.id)) {
			a.encoder = c.id;
			a.encoderName = c.name;
			a.hardware = c.hw;
			return;
		}
	}
	a.encoder = "obs_x264";
	a.encoderName = "x264 (processore)";
}

// Velocità di invio: manda dati sempre più grandi al server finché un invio dura almeno 3 secondi.
void measureUpload(Analysis &a)
{
	QString err;
	QString token = Auth::instance().accessToken(err);
	HttpHeaders h = {{"Content-Type", "application/octet-stream"}};
	if (!token.isEmpty())
		h.push_back({"Authorization", "Bearer " + token.toStdString()});
	std::mt19937 rng(1234);
	std::string data;
	size_t size = 512 * 1024;
	for (int round = 0; round < 5; round++) {
		data.resize(size);
		for (size_t i = 0; i < size; i += 4) {
			uint32_t v = rng();
			memcpy(&data[i], &v, std::min<size_t>(4, size - i));
		}
		QElapsedTimer t;
		t.start();
		HttpResponse r = http_request("POST", std::string(PRIMECAST_FILES_URL) + "/v1/speedtest", h, data);
		qint64 ms = t.elapsed();
		if (!r.ok()) {
			a.speedError = r.error.empty() ? QString("errore %1").arg(r.status) : QString::fromStdString(r.error);
			return;
		}
		if (ms <= 0)
			ms = 1;
		a.uploadKbps = size * 8.0 / ms; // kbit/s
		if (ms >= 3000 || size >= 32u * 1024 * 1024)
			return;
		// prossimo giro: grandezza per stare sui 4 secondi
		double next = size * 4000.0 / ms;
		size = (size_t)std::min(next, 32.0 * 1024 * 1024);
	}
}

Analysis analyze()
{
	Analysis a;
	obs_enter_graphics();
	const char *dev = gs_get_device_name();
	a.gpu = dev ? QString::fromUtf8(dev) : QString();
	obs_leave_graphics();
	a.cores = QThread::idealThreadCount();
	pickEncoder(a);
	measureUpload(a);
	return a;
}

Plan plan(const Analysis &a)
{
	Plan p;
	p.baseW = a.monitorW;
	p.baseH = a.monitorH;
	// Twitch: massimo 6000 kbps; si usa il 75% della velocità di invio (margine per i cali)
	int avail = a.uploadKbps > 0 ? (int)(a.uploadKbps * 0.75) : 4500;
	int cap = 6000;
	if (!a.hardware)
		cap = a.cores >= 12 ? 6000 : 4500; // col processore il 1080p60 pesa troppo
	int b = std::min(avail, cap);
	if (b >= 6000 && a.hardware) {
		p.outW = 1920;
		p.outH = 1080;
		p.fps = 60;
		p.bitrate = 6000;
	} else if (b >= 4500) {
		p.outW = 1280;
		p.outH = 720;
		p.fps = 60;
		p.bitrate = 4500;
	} else if (b >= 3000) {
		p.outW = 1280;
		p.outH = 720;
		p.fps = 30;
		p.bitrate = std::min(b, 4000);
	} else {
		p.outW = 852;
		p.outH = 480;
		p.fps = 30;
		p.bitrate = std::max(1000, b);
	}
	// mai più grande della scena
	if (p.outH > p.baseH) {
		p.outW = p.baseW;
		p.outH = p.baseH;
	}
	return p;
}

QJsonObject encoderSettings(const Analysis &a, const Plan &p)
{
	QJsonObject o;
	o["rate_control"] = "CBR";
	o["bitrate"] = p.bitrate;
	o["keyint_sec"] = 2; // Twitch chiede un fotogramma chiave ogni 2 secondi
	o["profile"] = "high";
	if (a.encoder.contains("nvenc")) {
		o["preset2"] = "p5";
		o["tune"] = "hq";
		o["multipass"] = "qres";
		o["bf"] = 2;
	} else if (a.encoder.contains("amf")) {
		o["preset"] = "quality";
		o["bf"] = 2;
	} else if (a.encoder.contains("qsv")) {
		o["target_usage"] = "TU2";
	} else {
		o["preset"] = p.fps == 60 && p.outH >= 1080 ? "superfast" : "veryfast";
	}
	return o;
}

bool apply(const Analysis &a, const Plan &p, QString &error)
{
	if (obs_frontend_streaming_active() || obs_frontend_recording_active()) {
		error = "Ferma prima la diretta e la registrazione.";
		return false;
	}
	config_t *c = obs_frontend_get_profile_config();
	if (!c) {
		error = "Profilo di OBS non trovato.";
		return false;
	}
	// Video: scena grande come il monitor, uscita ridotta con lo scalatore migliore
	config_set_uint(c, "Video", "BaseCX", p.baseW);
	config_set_uint(c, "Video", "BaseCY", p.baseH);
	config_set_uint(c, "Video", "OutputCX", p.outW);
	config_set_uint(c, "Video", "OutputCY", p.outH);
	config_set_uint(c, "Video", "FPSType", 0);
	config_set_string(c, "Video", "FPSCommon", p.fps == 60 ? "60" : "30");
	config_set_string(c, "Video", "ScaleType", "lanczos");
	config_set_string(c, "Video", "ColorFormat", "NV12");
	config_set_string(c, "Video", "ColorSpace", "709");
	config_set_string(c, "Video", "ColorRange", "Partial");
	// Audio
	config_set_uint(c, "Audio", "SampleRate", 48000);
	config_set_string(c, "Audio", "ChannelSetup", "Stereo");
	// Uscita avanzata
	config_set_string(c, "Output", "Mode", "Advanced");
	config_set_bool(c, "Output", "Reconnect", true);
	config_set_uint(c, "Output", "RetryDelay", 2);
	config_set_uint(c, "Output", "MaxRetries", 25);
	// Abbassa da solo se la rete cala; con Enhanced Broadcasting di Twitch non si può (OBS blocca la diretta)
	config_set_bool(c, "Output", "DynamicBitrate", !config_get_bool(c, "Stream1", "EnableMultitrackVideo"));
	config_set_string(c, "AdvOut", "Encoder", a.encoder.toUtf8().constData());
	config_set_bool(c, "AdvOut", "ApplyServiceSettings", true);
	config_set_bool(c, "AdvOut", "Rescale", false);
	config_set_uint(c, "AdvOut", "TrackIndex", 1);
	config_set_uint(c, "AdvOut", "Track1Bitrate", 160);
	config_save_safe(c, "tmp", nullptr);

	char *dir = obs_frontend_get_current_profile_path();
	if (dir) {
		QFile f(QString::fromUtf8(dir) + "/streamEncoder.json");
		bfree(dir);
		if (f.open(QIODevice::WriteOnly | QIODevice::Truncate))
			f.write(QJsonDocument(encoderSettings(a, p)).toJson());
		else {
			error = "Non riesco a salvare le impostazioni dell'encoder.";
			return false;
		}
	}
	obs_frontend_reset_video();
	return true;
}

QString row(const QString &k, const QString &v)
{
	return "<tr><td style='padding:2px 14px 2px 0;color:#a9abb8'>" + k + "</td><td><b>" + v + "</b></td></tr>";
}

void showProposal(QWidget *parent, const Analysis &a)
{
	Plan p = plan(a);
	QString speed = a.uploadKbps > 0 ? QString("%1 Mbit/s").arg(a.uploadKbps / 1000.0, 0, 'f', 1)
					 : "non misurata (" + a.speedError + ")";
	QString html = "<h3>Cosa ho trovato</h3><table>" + row("Scheda video", a.gpu.isEmpty() ? "?" : a.gpu.toHtmlEscaped()) +
		       row("Processore", QString("%1 thread").arg(a.cores)) +
		       row("Monitor", QString("%1×%2").arg(a.monitorW).arg(a.monitorH)) + row("Velocità di invio", speed) +
		       "</table><h3>Impostazioni consigliate</h3><table>" +
		       row("Uscita", "Avanzata, riconnessione automatica, bitrate dinamico") +
		       row("Encoder", a.encoderName + (a.hardware ? " (scheda video)" : "")) +
		       row("Controllo frequenza", "CBR") + row("Bitrate video", QString("%1 kbps").arg(p.bitrate)) +
		       row("Fotogramma chiave", "ogni 2 secondi") + row("Profilo", "high") +
		       row("Risoluzione di base", QString("%1×%2").arg(p.baseW).arg(p.baseH)) +
		       row("Risoluzione in uscita", QString("%1×%2").arg(p.outW).arg(p.outH)) +
		       row("Scalatore", "Lanczos (il più nitido)") + row("FPS", QString::number(p.fps)) +
		       row("Audio", "48 kHz stereo, 160 kbps") + row("Colori", "NV12, Rec. 709, gamma parziale") + "</table>";

	QDialog dlg(parent);
	dlg.setWindowTitle("Prime Broadcaster - impostazioni consigliate");
	auto *lay = new QVBoxLayout(&dlg);
	auto *label = new QLabel(html, &dlg);
	label->setTextFormat(Qt::RichText);
	label->setWordWrap(true);
	lay->addWidget(label);
	auto *note = new QLabel("Le scene non vengono toccate. Per l'encoder nuovo serve riavviare OBS.", &dlg);
	note->setWordWrap(true);
	note->setStyleSheet("color:#a9abb8");
	lay->addWidget(note);
	auto *buttons = new QDialogButtonBox(&dlg);
	QPushButton *ok = buttons->addButton("Usa queste impostazioni", QDialogButtonBox::AcceptRole);
	buttons->addButton("Annulla", QDialogButtonBox::RejectRole);
	ok->setDefault(true);
	QObject::connect(buttons, &QDialogButtonBox::accepted, &dlg, &QDialog::accept);
	QObject::connect(buttons, &QDialogButtonBox::rejected, &dlg, &QDialog::reject);
	lay->addWidget(buttons);
	if (dlg.exec() != QDialog::Accepted)
		return;
	QString err;
	if (!apply(a, p, err)) {
		QMessageBox::warning(parent, "Prime Broadcaster", err);
		return;
	}
	obs_log(LOG_INFO, "impostazioni consigliate applicate: %dx%d %dfps %dkbps %s", p.outW, p.outH, p.fps, p.bitrate,
		a.encoder.toUtf8().constData());
	QMessageBox::information(parent, "Prime Broadcaster",
				 "Fatto! Chiudi e riapri OBS per usare l'encoder nuovo (risoluzione e FPS sono già attivi).");
}

} // namespace

namespace setupwizard {

void run(QWidget *parent)
{
	QPointer<QWidget> p(parent);
	auto *progress = new QProgressDialog("Controllo il PC e misuro la connessione…", QString(), 0, 0, parent);
	progress->setWindowTitle("Prime Broadcaster");
	progress->setWindowModality(Qt::WindowModal);
	progress->setMinimumDuration(0);
	progress->show();
	Analysis base;
	if (QScreen *s = QGuiApplication::primaryScreen()) {
		QSize px = s->size() * s->devicePixelRatio();
		base.monitorW = px.width() / 2 * 2;
		base.monitorH = px.height() / 2 * 2;
	}
	std::thread([p, progress, base]() {
		Analysis a = analyze();
		a.monitorW = base.monitorW;
		a.monitorH = base.monitorH;
		QMetaObject::invokeMethod(qApp, [p, progress, a]() {
			progress->close();
			progress->deleteLater();
			showProposal(p, a);
		});
	}).detach();
}

void askOnFirstRun(QWidget *parent)
{
	if (alreadyAsked())
		return;
	markAsked();
	QMessageBox box(parent);
	box.setWindowTitle("Prime Broadcaster");
	box.setText("Vuoi usare le impostazioni consigliate?");
	box.setInformativeText("Controllo la scheda video, il processore e la velocità della connessione e ti preparo OBS "
			       "per la diretta su Twitch (encoder, bitrate, risoluzione, scalatore, FPS, audio). "
			       "Prima di cambiare qualcosa ti mostro cosa metto. Puoi rifarlo quando vuoi da "
			       "Strumenti → Prime Broadcaster: impostazioni consigliate.");
	QPushButton *yes = box.addButton("Sì, controlla", QMessageBox::AcceptRole);
	box.addButton("No, grazie", QMessageBox::RejectRole);
	box.exec();
	if (box.clickedButton() == yes)
		run(parent);
}

} // namespace setupwizard
