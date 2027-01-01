#include "accounts.hpp"
#include "settings_window.hpp"
#include <memory>
#include "i18n.hpp"
#include "handoff.hpp"
#include <QMessageBox>
#include "regia.hpp"
#include "assistant.hpp"
#include "auth.hpp"
#include "http.hpp"
#include "config.hpp"
#include <thread>
#include <QApplication>
#include <QUrl>

#include <obs-frontend-api.h>
#include <obs-module.h>
#include <plugin-support.h>

#include <QCheckBox>
#include <QDialog>
#include <QDialogButtonBox>
#include <QFile>
#include <QFileDialog>
#include <QFrame>
#include <QFileInfo>
#include <QHBoxLayout>
#include <QJsonDocument>
#include <QJsonObject>
#include <QLabel>
#include <QLayout>
#include <QLineEdit>
#include <QPushButton>
#include <QSpinBox>
#include <QTimer>
#include <QAbstractButton>
#include <QKeyEvent>
#include <QMainWindow>
#include <QMouseEvent>
#include <QPointer>
#include <QVBoxLayout>
#include <util/config-file.h>
#include <util/platform.h>

#include <cstring>
#include <memory>

namespace handoff {
namespace {

const char *SCENE = "Passaggio (Prime Broadcaster)";
const char *MEDIA = "Maschera del passaggio";

struct Cfg {
	QString file;
	int seconds = 5;
	bool viaServer = false; // la diretta di OBS passa sempre dalla VPS: passaggi al telefono senza stacchi
};

QString cfgPath()
{
	char *p = obs_module_config_path("handoff.json");
	QString s = QString::fromUtf8(p);
	bfree(p);
	return s;
}

Cfg load()
{
	Cfg c;
	QFile f(cfgPath());
	if (f.open(QIODevice::ReadOnly)) {
		QJsonObject o = QJsonDocument::fromJson(f.readAll()).object();
		c.file = o.value("file").toString();
		c.seconds = o.value("seconds").toInt(5);
		c.viaServer = o.value("via_server").toBool(false);
	}
	return c;
}

void save(const Cfg &c)
{
	char *dir = obs_module_config_path("");
	os_mkdirs(dir);
	bfree(dir);
	QFile f(cfgPath());
	if (f.open(QIODevice::WriteOnly)) {
		QJsonObject o;
		o["file"] = c.file;
		o["seconds"] = c.seconds;
		o["via_server"] = c.viaServer;
		f.write(QJsonDocument(o).toJson());
	}
}

bool isVideo(const QString &file)
{
	static const QStringList v = {"mp4", "mov", "mkv", "webm", "avi", "m4v", "gif"};
	return v.contains(QFileInfo(file).suffix().toLower());
}

// La scena della maschera: si crea (o si aggiorna) con il file scelto, a tutto schermo.
obs_source_t *maskScene()
{
	Cfg c = load();
	if (c.file.isEmpty() || !QFileInfo(c.file).isFile())
		return nullptr;
	obs_source_t *sceneSrc = obs_get_source_by_name(SCENE);
	if (!sceneSrc) {
		obs_scene_t *sc = obs_scene_create(SCENE);
		sceneSrc = obs_source_get_ref(obs_scene_get_source(sc));
		obs_scene_release(sc);
	}
	obs_scene_t *scene = obs_scene_from_source(sceneSrc);

	bool video = isVideo(c.file);
	const char *wantId = video ? "ffmpeg_source" : "image_source";
	obs_source_t *media = obs_get_source_by_name(MEDIA);
	if (media && strcmp(obs_source_get_unversioned_id(media), wantId) != 0) {
		obs_source_remove(media);
		obs_source_release(media);
		media = nullptr;
	}
	obs_data_t *s = obs_data_create();
	if (video) {
		obs_data_set_string(s, "local_file", c.file.toUtf8().constData());
		obs_data_set_bool(s, "looping", true);
		obs_data_set_bool(s, "restart_on_activate", true);
	} else {
		obs_data_set_string(s, "file", c.file.toUtf8().constData());
	}
	if (!media)
		media = obs_source_create(wantId, MEDIA, s, nullptr);
	else
		obs_source_update(media, s);
	obs_data_release(s);

	obs_sceneitem_t *item = obs_scene_find_source(scene, MEDIA);
	if (!item)
		item = obs_scene_add(scene, media);
	if (item) {
		obs_video_info ovi;
		obs_get_video_info(&ovi);
		obs_transform_info t;
		obs_sceneitem_get_info2(item, &t);
		t.bounds_type = OBS_BOUNDS_SCALE_OUTER; // riempie lo schermo senza deformare
		t.bounds_alignment = OBS_ALIGN_CENTER;
		t.alignment = OBS_ALIGN_LEFT | OBS_ALIGN_TOP;
		vec2_set(&t.pos, 0, 0);
		vec2_set(&t.bounds, (float)ovi.base_width, (float)ovi.base_height);
		obs_sceneitem_set_info2(item, &t);
		obs_sceneitem_set_visible(item, true);
	}
	obs_source_release(media);
	return sceneSrc; // con riferimento
}

QString vpsSlot; // posto sulla VPS usato da questa diretta: «pc» o «pcb» (vuoto: non ci passa)

const char *DIALOG_CSS =
	"QDialog { background: #1E2028; color: #E6E7EE; }"
	"QLabel { color: #E6E7EE; }"
	"QLabel#title { font-size: 15px; font-weight: 700; }"
	"QLabel#hint { color: #8A8D9A; font-size: 12px; }"
	"QLabel#sec { color: #8A8D9A; font-size: 11px; font-weight: 600; margin-top: 6px; }"
	"QPushButton { background: #272A34; border: 1px solid #3A3D4A; border-radius: 6px; padding: 8px 14px; color: #E6E7EE; }"
	"QPushButton:hover { background: #303440; }"
	"QPushButton#end { background: #E5484D; border: 0; color: #FFFFFF; font-weight: 700; }"
	"QPushButton#end:hover { background: #F05A5F; }"
	"QPushButton#pass { background: #FFC83D; border: 0; color: #14110A; font-weight: 700; }"
	"QPushButton#pass:hover { background: #FFD666; }"
	"QPushButton#pass:disabled { background: #22242C; color: #5C5F6B; border: 1px solid #2E313C; }"
	"QPushButton:disabled { background: #22242C; color: #5C5F6B; border: 1px solid #2E313C; }";

// Le scritte che vanno a capo non contano nell'altezza minima: senza questo i tasti finivano tagliati
void fit(QDialog *dlg, int width)
{
	dlg->setFixedWidth(width);
	dlg->layout()->activate();
	dlg->setMinimumHeight(0);
	const int h = dlg->layout()->totalHeightForWidth(width);
	dlg->setMinimumHeight(h);
	dlg->resize(width, h);
}

QString lastScene; // la scena a cui tornare dopo la maschera

} // namespace

QWidget *page()
{
	auto cfg = std::make_shared<Cfg>(load());
	const Cfg &c = *cfg;
	auto *dlg = new QWidget();
	dlg->setObjectName("page");
	auto *lay = new QVBoxLayout(dlg);
	lay->setContentsMargins(0, 0, 0, 0);
	lay->setSpacing(8);
	auto *s1 = new QLabel(TR("Immagine o video della maschera"));
	s1->setObjectName("hint");
	lay->addWidget(s1);
	auto *row = new QHBoxLayout();
	auto *edit = new QLineEdit(c.file);
	edit->setPlaceholderText(TR("Nessuna immagine o video scelti"));
	auto *pick = new QPushButton(TR("Scegli immagine o video…"));
	row->addWidget(edit, 1);
	row->addWidget(pick);
	lay->addLayout(row);
	QObject::connect(pick, &QPushButton::clicked, dlg, [dlg, edit]() {
		QString f = QFileDialog::getOpenFileName(
			dlg, TR("Immagine o video della maschera"), edit->text(),
			TR("Immagini e video (*.png *.jpg *.jpeg *.webp *.gif *.mp4 *.mov *.mkv *.webm)"));
		if (!f.isEmpty())
			edit->setText(f);
	});
	auto *secRow = new QHBoxLayout();
	secRow->addWidget(new QLabel(TR("Resta a schermo")));
	auto *sec = new QSpinBox();
	sec->setRange(1, 60);
	sec->setSuffix(QString::fromUtf8(" s"));
	sec->setValue(c.seconds);
	secRow->addWidget(sec);
	secRow->addStretch(1);
	lay->addLayout(secRow);
	auto *s3 = new QLabel(TR("Diretta dal server"));
	s3->setObjectName("hint");
	lay->addWidget(s3);
	auto *via = new QCheckBox(TR("Passa dal server (passaggi al telefono e a un altro PC senza stacchi)"));
	via->setChecked(c.viaServer);
	lay->addWidget(via);
	auto *viaHint = new QLabel(TR("Quando avvii la diretta da OBS, passa dal nostro server invece di andare dritta sulla piattaforma: "
				      "così il telefono o un altro PC possono prenderla senza che la live si stacchi. Con questa opzione "
				      "l'Enhanced Broadcasting di Twitch non si usa e gli spettatori hanno circa un secondo "
				      "di ritardo in più. Vale per il tasto «Avvia diretta» di OBS."));
	viaHint->setObjectName("hint");
	viaHint->setWordWrap(true);
	lay->addWidget(viaHint);
	auto *s2 = new QLabel(TR("Passa la diretta a"));
	s2->setObjectName("hint");
	lay->addWidget(s2);
	lay->addWidget(settingswin::row(TR("Telefono"),
					TR("Da qui: premi «Interrompi diretta» in OBS e scegli il telefono. Dal telefono: «Vai in diretta» "
					   "nella pagina Diretta, e la prende dal PC."),
					nullptr));
	// Un altro PC collegato con lo stesso account (es. iFoderi da un'altra città)
	{
		auto *f = new QFrame();
		f->setObjectName("card");
		auto *v = new QVBoxLayout(f);
		v->setContentsMargins(12, 9, 12, 9);
		v->addWidget(new QLabel(TR("<b>Un altro PC</b>")));
		auto *hint = new QLabel(TR("I PC con OBS aperto e lo stesso account di Prime Broadcaster."));
		hint->setObjectName("hint");
		hint->setWordWrap(true);
		v->addWidget(hint);
		auto *listBox = new QVBoxLayout();
		v->addLayout(listBox);
		auto *status = new QLabel();
		status->setObjectName("hint");
		status->setWordWrap(true);
		v->addWidget(status);
		auto refresh = [listBox, status, dlg]() {
			while (QLayoutItem *it = listBox->takeAt(0)) {
				delete it->widget();
				delete it;
			}
			const QStringList pcs = Regia::instance().otherPcs();
			if (!Regia::instance().connected())
				status->setText(TR("Regia non collegata: entra con il tuo account."));
			else if (pcs.isEmpty())
				status->setText(TR("Nessun altro PC collegato in questo momento."));
			else
				status->clear();
			for (const QString &pc : pcs) {
				auto *b = new QPushButton(TR("Passa la diretta a «%1»").arg(pc));
				b->setStyleSheet("QPushButton { background: #FFC83D; border: 0; color: #14110A; font-weight: 600; }");
				QObject::connect(b, &QPushButton::clicked, dlg, [pc, status, dlg]() {
					if (QMessageBox::question(dlg, QString::fromUtf8("Passaggio"),
								  (liveViaVps() ? TR("Passare la diretta a «%1»? La live non si stacca: "
										     "questo PC si ferma quando l'altro è in onda.")
										: TR("Passare la diretta a «%1»? Questo PC si stacca e "
										     "l'altro parte sulla maschera."))
									  .arg(pc)) !=
					    QMessageBox::Yes)
						return;
					status->setText(TR("Passo la diretta…"));
					Regia::instance().passToPc(pc);
				});
				listBox->addWidget(b);
			}
		};
		refresh();
		QObject::connect(&Regia::instance(), &Regia::pcsChanged, dlg, refresh);
		QObject::connect(&Regia::instance(), &Regia::passResult, dlg, [status](bool ok, const QString &err) {
			status->setText(ok ? TR("Fatto: la diretta è passata all'altro PC.")
					   : TR("Non riuscito: %1").arg(err));
		});
		Regia::instance().sendRaw(QJsonObject{{"t", "pcs"}});
		lay->addWidget(f);
	}
	lay->addStretch(1);
	// ogni modifica si salva da sola; la scena della maschera si rifà solo se cambia l'immagine
	auto store = [cfg, edit, sec, via]() {
		bool file = cfg->file != edit->text().trimmed();
		cfg->file = edit->text().trimmed();
		cfg->seconds = sec->value();
		cfg->viaServer = via->isChecked();
		save(*cfg);
		if (file)
			if (obs_source_t *s = maskScene())
				obs_source_release(s);
	};
	QObject::connect(edit, &QLineEdit::editingFinished, dlg, store);
	QObject::connect(pick, &QPushButton::clicked, dlg, store); // dopo la scelta del file (collegato per secondo)
	QObject::connect(sec, &QSpinBox::valueChanged, dlg, store);
	QObject::connect(via, &QCheckBox::toggled, dlg, store);
	return dlg;
}

bool toPc(QString *error, bool server)
{
	if (obs_frontend_streaming_active()) {
		*error = TR("OBS è già in diretta");
		return false;
	}
	obs_source_t *cur = obs_frontend_get_current_scene();
	QString curName = cur ? QString::fromUtf8(obs_source_get_name(cur)) : QString();
	obs_source_release(cur);
	obs_source_t *mask = maskScene();
	if (mask) {
		if (curName != SCENE)
			lastScene = curName;
		obs_frontend_set_current_scene(mask);
		obs_source_release(mask);
	}
	// Con Enhanced Broadcasting la velocità variabile fa uscire una finestra che blocca la partenza
	if (config_t *pc = obs_frontend_get_profile_config()) {
		if (config_get_bool(pc, "Stream1", "EnableMultitrackVideo") && config_get_bool(pc, "Output", "DynamicBitrate")) {
			config_set_bool(pc, "Output", "DynamicBitrate", false);
			config_save_safe(pc, "tmp", nullptr);
		}
	}
	if (server && viaServerOn())
		startViaServer();
	else
		obs_frontend_streaming_start();
	obs_log(LOG_INFO, "passaggio: la diretta arriva a questo PC%s", mask ? " (con la maschera)" : "");
	if (mask && !lastScene.isEmpty()) {
		int ms = load().seconds * 1000;
		// Si torna alla scena di prima quando la diretta di OBS è partita da qualche secondo
		auto *t = new QTimer();
		t->setInterval(500);
		auto onAir = std::make_shared<int>(0); // da quanto OBS è in onda
		auto total = std::make_shared<int>(0);
		QObject::connect(t, &QTimer::timeout, [t, onAir, total, ms]() {
			*total += 500;
			if (obs_frontend_streaming_active())
				*onAir += 500;
			if (*onAir >= ms || *total > 60000) {
				t->stop();
				t->deleteLater();
				if (obs_source_t *back = obs_get_source_by_name(lastScene.toUtf8().constData())) {
					obs_frontend_set_current_scene(back);
					obs_source_release(back);
				}
			}
		});
		t->start();
	}
	return true;
}

bool toPhone(QString *error)
{
	if (!obs_frontend_streaming_active()) {
		*error = TR("OBS non è in diretta");
		return false;
	}
	obs_source_t *cur = obs_frontend_get_current_scene();
	QString curName = cur ? QString::fromUtf8(obs_source_get_name(cur)) : QString();
	obs_source_release(cur);
	obs_source_t *mask = maskScene();
	int delay = 0;
	if (mask) {
		if (curName != SCENE)
			lastScene = curName;
		obs_frontend_set_current_scene(mask);
		obs_source_release(mask);
		delay = 1500; // il telefono è già partito: OBS mostra la maschera un attimo e si stacca
	}
	obs_log(LOG_INFO, "passaggio: dal PC al telefono");
	QTimer::singleShot(delay, []() {
		if (obs_frontend_streaming_active())
			obs_frontend_streaming_stop();
	});
	return true;
}

namespace {
QString backupPath()
{
	char *p = obs_module_config_path("servizio-prima-della-vps.json");
	QString s = QString::fromUtf8(p);
	bfree(p);
	return s;
}
} // namespace

void restoreService()
{
	QFile f(backupPath());
	if (obs_frontend_streaming_active())
		return; // si rimette quando la diretta finisce
	vpsSlot.clear();
	if (!f.exists())
		return;
	if (!f.open(QIODevice::ReadOnly))
		return;
	QJsonObject o = QJsonDocument::fromJson(f.readAll()).object();
	f.close();
	QByteArray type = o.value("type").toString().toUtf8();
	QByteArray json = QJsonDocument(o.value("settings").toObject()).toJson(QJsonDocument::Compact);
	obs_data_t *st = obs_data_create_from_json(json.constData());
	obs_service_t *svc = obs_service_create(type.constData(), "default_service", st, nullptr);
	obs_data_release(st);
	if (svc) {
		obs_frontend_set_streaming_service(svc);
		obs_frontend_save_streaming_service();
		obs_service_release(svc);
		obs_log(LOG_INFO, "passaggio: impostazioni di diretta di OBS rimesse come prima");
	}
	QFile::remove(backupPath());
}

bool toPcVps(const QString &srtUrl, QString *error, const char *why)
{
	if (obs_frontend_streaming_active()) {
		*error = TR("OBS è già in diretta");
		return false;
	}
	// copia del servizio di diretta attuale (Twitch...), da rimettere a fine diretta (anche dopo un crash)
	obs_service_t *cur = obs_frontend_get_streaming_service();
	if (!cur) {
		*error = TR("servizio di diretta di OBS non trovato");
		return false;
	}
	if (!QFile::exists(backupPath())) {
		obs_data_t *cs = obs_service_get_settings(cur);
		QJsonObject o{{"type", QString::fromUtf8(obs_service_get_type(cur))},
			      {"settings", QJsonDocument::fromJson(obs_data_get_json(cs)).object()}};
		obs_data_release(cs);
		QFile f(backupPath());
		if (!f.open(QIODevice::WriteOnly)) {
			*error = TR("non riesco a salvare le impostazioni di diretta");
			return false;
		}
		f.write(QJsonDocument(o).toJson());
		f.close();
	}
	obs_data_t *st = obs_data_create();
	obs_data_set_string(st, "server", srtUrl.toUtf8().constData());
	obs_data_set_string(st, "key", "");
	obs_service_t *svc = obs_service_create("rtmp_custom", "prime_broadcaster_vps", st, nullptr);
	obs_data_release(st);
	if (!svc) {
		QFile::remove(backupPath());
		*error = TR("non riesco a preparare la diretta verso la VPS");
		return false;
	}
	obs_frontend_set_streaming_service(svc);
	obs_service_release(svc);
	vpsSlot = srtUrl.contains("publish:pcb/") ? "pcb" : "pc";
	// Con Enhanced Broadcasting la velocità variabile fa uscire una finestra che blocca la partenza
	if (config_t *pc = obs_frontend_get_profile_config()) {
		if (config_get_bool(pc, "Stream1", "EnableMultitrackVideo") && config_get_bool(pc, "Output", "DynamicBitrate")) {
			config_set_bool(pc, "Output", "DynamicBitrate", false);
			config_save_safe(pc, "tmp", nullptr);
		}
	}
	obs_frontend_streaming_start();
	obs_log(LOG_INFO, "%s", why ? why : "passaggio: dal telefono al PC passando dalla VPS");
	return true;
}

bool viaServerOn()
{
	return load().viaServer;
}

bool liveViaVps()
{
	return !vpsSlot.isEmpty() && obs_frontend_streaming_active();
}

QString otherSlot()
{
	return vpsSlot == "pc" ? "pcb" : "pc";
}

namespace {
// Va in onda dalla VPS nel posto indicato e risponde quando la diretta è stabile da qualche secondo: se la VPS
// rifiuta, OBS risulta «in diretta» per un attimo e poi cade, e l'altro PC non deve staccarsi per questo.
void goLiveInSlot(const QString &slot, std::function<void(bool, const QString &)> done)
{
	std::thread([slot, done]() {
		QString terr;
		QString token = Auth::instance().accessToken(terr);
		HttpResponse res;
		if (!token.isEmpty())
			res = http_request("GET", std::string(PRIMECAST_FILES_URL) + "/v1/irl",
					   {{"Authorization", "Bearer " + token.toStdString()}}, "");
		QJsonObject o = res.ok() ? QJsonDocument::fromJson(QByteArray::fromStdString(res.body)).object() : QJsonObject();
		QString url;
		if (o.value("ready").toBool())
			url = QString("srt://%1:%2?streamid=publish:%3/%4&passphrase=%5&pbkeylen=16&latency=800000")
				      .arg(o.value("host").toString())
				      .arg(o.value("srt_port").toInt(9001))
				      .arg(slot)
				      .arg(o.value("key").toString())
				      .arg(QString::fromUtf8(QUrl::toPercentEncoding(o.value("pass").toString())));
		QMetaObject::invokeMethod(qApp, [url, done]() {
			QString err;
			if (url.isEmpty())
				return done(false, TR("il server non risponde"));
			if (!toPcVps(url, &err, "passaggio: la diretta arriva da un altro PC, passando dalla VPS"))
				return done(false, err);
			auto *t = new QTimer(qApp);
			auto good = std::make_shared<int>(0), total = std::make_shared<int>(0);
			QObject::connect(t, &QTimer::timeout, qApp, [t, good, total, done]() {
				*total += 250;
				bool ok = false;
				if (obs_output_t *out = obs_frontend_get_streaming_output()) {
					ok = obs_output_active(out) && !obs_output_reconnecting(out) && obs_output_get_total_bytes(out) > 0;
					obs_output_release(out);
				}
				*good = ok ? *good + 250 : 0;
				if (*good < 2500 && *total < 20000)
					return;
				t->stop();
				t->deleteLater();
				if (*good >= 2500)
					return done(true, QString());
				if (obs_frontend_streaming_active())
					obs_frontend_streaming_stop();
				else
					restoreService();
				done(false, TR("OBS non è riuscito a collegarsi al server"));
			});
			t->start(250);
		});
	}).detach();
}
} // namespace

void takeFromPc(const QString &from, const QString &slot, std::function<void(bool, const QString &)> done)
{
	static QPointer<QDialog> open;
	if (obs_frontend_streaming_active())
		return done(false, TR("è già in diretta"));
	if (open && open->isVisible())
		return done(false, TR("sta già ricevendo una diretta"));
	auto *mainWin = static_cast<QWidget *>(obs_frontend_get_main_window());
	auto *dlg = new QDialog(mainWin);
	open = dlg;
	dlg->setAttribute(Qt::WA_DeleteOnClose);
	dlg->setObjectName("pbTakeFromPc");
	dlg->setWindowTitle(TR("Passaggio della diretta · Prime Broadcaster"));
	dlg->setStyleSheet(DIALOG_CSS);
	auto *lay = new QVBoxLayout(dlg);
	lay->setContentsMargins(18, 16, 18, 16);
	lay->setSpacing(8);
	auto *title = new QLabel(TR("«%1» ti passa la diretta").arg(from));
	title->setObjectName("title");
	lay->addWidget(title);
	auto *hint = new QLabel();
	hint->setObjectName("hint");
	hint->setWordWrap(true);
	lay->addWidget(hint);
	auto *row = new QHBoxLayout();
	auto *no = new QPushButton(TR("Non ora"));
	no->setObjectName("no");
	auto *yes = new QPushButton(TR("Vai in onda subito"));
	yes->setObjectName("pass");
	row->addWidget(no);
	row->addStretch(1);
	row->addWidget(yes);
	lay->addLayout(row);
	auto left = std::make_shared<int>(10);
	auto answered = std::make_shared<bool>(false);
	auto text = [hint, left]() {
		hint->setText(TR("Tra %1 secondi questo PC va in onda con la scena che hai adesso in OBS. Chi guarda non vede stacchi.")
				      .arg(*left));
	};
	text();
	auto go = [dlg, answered, slot, done]() {
		if (*answered)
			return;
		*answered = true;
		dlg->close();
		Assistant::instance().toast(TR("Prendo la diretta…"));
		goLiveInSlot(slot, done);
	};
	auto *t = new QTimer(dlg);
	QObject::connect(t, &QTimer::timeout, dlg, [left, text, go]() {
		if (--*left <= 0)
			go();
		else
			text();
	});
	QObject::connect(yes, &QPushButton::clicked, dlg, go);
	QObject::connect(no, &QPushButton::clicked, dlg, &QDialog::close);
	QObject::connect(dlg, &QDialog::finished, qApp, [answered, done](int) {
		if (*answered)
			return;
		*answered = true;
		done(false, TR("dall'altro PC hanno risposto «Non ora»"));
	});
	dlg->ensurePolished();
	fit(dlg, 420);
	dlg->show();
	fit(dlg, 420);
	dlg->raise();
	dlg->activateWindow();
	QApplication::alert(mainWin);
	t->start(1000);
}

namespace {
// Dove la VPS deve mandare la diretta: il servizio di OBS di prima (Twitch, YouTube, Kick...) con la chiave
QString platformTarget()
{
	QString type, server, key, service;
	QFile f(backupPath());
	if (f.open(QIODevice::ReadOnly)) { // OBS è ancora impostato verso la VPS (diretta di prima finita male)
		QJsonObject o = QJsonDocument::fromJson(f.readAll()).object();
		QJsonObject st = o.value("settings").toObject();
		type = o.value("type").toString();
		server = st.value("server").toString();
		key = st.value("key").toString();
		service = st.value("service").toString();
	} else if (obs_service_t *svc = obs_frontend_get_streaming_service()) {
		obs_data_t *st = obs_service_get_settings(svc);
		type = QString::fromUtf8(obs_service_get_type(svc));
		server = QString::fromUtf8(obs_data_get_string(st, "server"));
		key = QString::fromUtf8(obs_data_get_string(st, "key"));
		service = QString::fromUtf8(obs_data_get_string(st, "service"));
		const char *url = obs_service_get_connect_info(svc, OBS_SERVICE_CONNECT_INFO_SERVER_URL);
		if (url && *url)
			server = QString::fromUtf8(url);
		const char *k = obs_service_get_connect_info(svc, OBS_SERVICE_CONNECT_INFO_STREAM_KEY);
		if (k && *k)
			key = QString::fromUtf8(k);
		obs_data_release(st);
	}
	if (key.isEmpty())
		return QString();
	if (service.compare("Twitch", Qt::CaseInsensitive) == 0 || server.contains("twitch.tv") || server.contains("live-video.net") ||
	    server == "auto")
		return "rtmps://ingest.global-contribute.live-video.net:443/app/" + key;
	if (!server.startsWith("rtmp"))
		return QString();
	return server.endsWith('/') ? server + key : server + "/" + key;
}
} // namespace

void startViaServer()
{
	if (obs_frontend_streaming_active())
		return;
	QString target = platformTarget();
	if (target.isEmpty()) {
		obs_log(LOG_WARNING, "diretta dal server: servizio di OBS senza chiave, parto normale");
		obs_frontend_streaming_start();
		return;
	}
	Assistant::instance().toast(TR("Avvio la diretta passando dal server…"));
	std::thread([target]() {
		QString terr;
		QString token = Auth::instance().accessToken(terr);
		QString url;
		if (!token.isEmpty()) {
			HttpResponse res = http_request("GET", std::string(PRIMECAST_FILES_URL) + "/v1/irl",
							{{"Authorization", "Bearer " + token.toStdString()}}, "");
			QJsonObject o = res.ok() ? QJsonDocument::fromJson(QByteArray::fromStdString(res.body)).object() : QJsonObject();
			QByteArray body = QJsonDocument(QJsonObject{{"url", target}}).toJson(QJsonDocument::Compact);
			HttpResponse out = o.value("ready").toBool()
						   ? http_request("POST", std::string(PRIMECAST_FILES_URL) + "/v1/irl/out",
								  {{"Authorization", "Bearer " + token.toStdString()},
								   {"Content-Type", "application/json"}},
								  body.toStdString())
						   : HttpResponse();
			if (out.ok())
				url = QString("srt://%1:%2?streamid=publish:pc/%3&passphrase=%4&pbkeylen=16&latency=800000")
					      .arg(o.value("host").toString())
					      .arg(o.value("srt_port").toInt(9001))
					      .arg(o.value("key").toString())
					      .arg(QString::fromUtf8(QUrl::toPercentEncoding(o.value("pass").toString())));
		}
		QMetaObject::invokeMethod(qApp, [url]() {
			if (obs_frontend_streaming_active())
				return;
			QString err;
			if (url.isEmpty() || !toPcVps(url, &err, "diretta di OBS passando dalla VPS")) {
				// il server non risponde: la diretta parte lo stesso, dritta come sempre
				obs_log(LOG_WARNING, "diretta dal server non disponibile (%s): parto dritto", err.toUtf8().constData());
				Assistant::instance().toast(TR("Server non raggiungibile: la diretta parte dritta a Twitch."));
				restoreService();
				obs_frontend_streaming_start();
			}
		});
	}).detach();
}

namespace {

// Sta sopra il tasto di OBS: in diretta un clic (o spazio/invio) non chiude subito, apre la scelta
class StopGuard : public QObject {
public:
	using QObject::QObject;

protected:
	bool eventFilter(QObject *o, QEvent *e) override
	{
		auto *b = qobject_cast<QAbstractButton *>(o);
		if (!b)
			return false;
		const QEvent::Type ty = e->type();
		if (ty != QEvent::MouseButtonPress && ty != QEvent::MouseButtonDblClick &&
		    ty != QEvent::MouseButtonRelease && ty != QEvent::KeyPress && ty != QEvent::KeyRelease)
			return false;
		const bool live = obs_frontend_streaming_active();
		if (!live && !viaServerOn() && accounts::problem().kind == accounts::Problem::None) {
			pressed = false;
			return false;
		}
		if (ty == QEvent::KeyPress || ty == QEvent::KeyRelease) {
			auto *k = static_cast<QKeyEvent *>(e);
			if (k->key() != Qt::Key_Space && k->key() != Qt::Key_Return && k->key() != Qt::Key_Enter &&
			    k->key() != Qt::Key_Select)
				return false;
			if (ty == QEvent::KeyRelease && !k->isAutoRepeat())
				open(b);
			return true;
		}
		auto *m = static_cast<QMouseEvent *>(e);
		if (m->button() != Qt::LeftButton)
			return false;
		if (ty == QEvent::MouseButtonRelease) {
			if (pressed && b->rect().contains(m->position().toPoint()))
				open(b);
			pressed = false;
		} else {
			pressed = true;
		}
		return true;
	}

private:
	bool pressed = false;
	void open(QAbstractButton *b)
	{
		QPointer<QAbstractButton> p(b);
		QTimer::singleShot(0, b, [p]() {
			if (!p)
				return;
			if (obs_frontend_streaming_active()) {
				stopDialog(p->window());
				return;
			}
			// OBS e Prime Broadcaster su due canali diversi: prima si chiede dove andare
			accounts::askBeforeLive(p->window(), [p]() {
				if (obs_frontend_streaming_active())
					return;
				if (viaServerOn())
					startViaServer(); // «Avvia diretta» con «Passa dal server» acceso
				else if (p)
					p->click(); // il clic da codice non passa da qui: parte come sempre
			});
		});
	}
};

} // namespace

void guardStopButton()
{
	static int tries = 0;
	auto *main = static_cast<QMainWindow *>(obs_frontend_get_main_window());
	QAbstractButton *b = main ? main->findChild<QAbstractButton *>("streamButton") : nullptr;
	if (!b) {
		if (++tries < 20)
			QTimer::singleShot(1000, []() { guardStopButton(); });
		return;
	}
	if (b->property("pbGuard").toBool())
		return;
	b->setProperty("pbGuard", true);
	b->installEventFilter(new StopGuard(b));
}

void stopDialog(QWidget *parent)
{
	static QPointer<QDialog> open;
	if (open) {
		open->raise();
		open->activateWindow();
		return;
	}
	auto *dlg = new QDialog(parent);
	open = dlg;
	dlg->setAttribute(Qt::WA_DeleteOnClose);
	dlg->setWindowTitle(TR("Diretta in corso · Prime Broadcaster"));
	dlg->setStyleSheet(
		DIALOG_CSS);
	auto *lay = new QVBoxLayout(dlg);
	lay->setContentsMargins(18, 16, 18, 16);
	lay->setSpacing(8);
	auto *title = new QLabel(TR("Cosa vuoi fare con la diretta?"));
	title->setObjectName("title");
	lay->addWidget(title);

	auto *end = new QPushButton(TR("Termina la diretta"));
	end->setObjectName("end");
	end->setCursor(Qt::PointingHandCursor);
	lay->addWidget(end);
	QObject::connect(end, &QPushButton::clicked, dlg, [dlg]() {
		dlg->close();
		if (obs_frontend_streaming_active())
			obs_frontend_streaming_stop();
	});

	auto *sec = new QLabel(TR("Passa la diretta a"));
	sec->setObjectName("sec");
	lay->addWidget(sec);
	auto *listBox = new QVBoxLayout();
	listBox->setSpacing(6);
	lay->addLayout(listBox);
	auto *status = new QLabel();
	status->setObjectName("hint");
	status->setWordWrap(true);
	lay->addWidget(status);

	auto busy = std::make_shared<bool>(false);
	auto refresh = [dlg, listBox, status, busy]() {
		while (QLayoutItem *it = listBox->takeAt(0)) {
			delete it->widget();
			delete it;
		}
		const auto phones = Regia::instance().readyPhones();
		const QStringList pcs = Regia::instance().connected() ? Regia::instance().otherPcs() : QStringList();
		for (const auto &ph : phones) {
			const QString id = ph.first;
			auto *b = new QPushButton(TR("📱  Telefono «%1»").arg(ph.second));
			b->setObjectName("pass");
			b->setCursor(Qt::PointingHandCursor);
			b->setEnabled(!*busy);
			QObject::connect(b, &QPushButton::clicked, dlg, [dlg, id, status, busy]() {
				*busy = true;
				for (QPushButton *x : dlg->findChildren<QPushButton *>())
					if (x->objectName() == "pass")
						x->setEnabled(false);
				status->setText(TR("Il telefono sta partendo: appena è in onda OBS si chiude da solo."));
				Regia::instance().passToPhone(id);
			});
			listBox->addWidget(b);
		}
		for (const QString &pc : pcs) {
			auto *b = new QPushButton(TR("🖥  PC «%1»").arg(pc));
			b->setObjectName("pass");
			b->setCursor(Qt::PointingHandCursor);
			b->setEnabled(!*busy);
			QObject::connect(b, &QPushButton::clicked, dlg, [dlg, pc, status, busy]() {
				*busy = true;
				const bool smooth = liveViaVps();
				for (QPushButton *x : dlg->findChildren<QPushButton *>())
					if (x->objectName() == "pass")
						x->setEnabled(false);
				status->setText(smooth ? TR("Aspetto che «%1» sia in onda: poi questo PC si ferma da solo.").arg(pc)
						       : TR("Passo la diretta all'altro PC…"));
				QTimer::singleShot(0, dlg, [dlg]() { fit(dlg, 420); });
				Regia::instance().passToPc(pc);
				if (!smooth)
					QTimer::singleShot(1200, dlg, [dlg]() { dlg->close(); });
			});
			listBox->addWidget(b);
		}
		QTimer::singleShot(0, dlg, [dlg]() { fit(dlg, 420); });
		if (*busy)
			return;
		if (!Regia::instance().connected())
			status->setText(TR("Per passarla al telefono serve la regia collegata: entra con il tuo account nel plugin."));
		else if (!pcs.isEmpty())
			status->setText(liveViaVps() ? TR("La live non si stacca.")
						     : TR("All'altro PC passa con un breve stacco. Per passarla senza stacchi accendi «Passa dal "
							  "server» (Impostazioni → Passaggio) prima di andare in diretta."));
		else if (phones.isEmpty())
			status->setText(TR("Nessun telefono pronto: apri l'app Prime Broadcaster sul telefono e il tasto compare qui in pochi secondi."));
		else
			status->clear();
	};
	refresh();
	QObject::connect(&Regia::instance(), &Regia::phonesChanged, dlg, refresh);
	QObject::connect(&Regia::instance(), &Regia::pcsChanged, dlg, refresh);
	QObject::connect(&Regia::instance(), &Regia::passResult, dlg, [dlg, status, busy, refresh](bool ok, const QString &err) {
		if (!*busy)
			return;
		if (ok) {
			QTimer::singleShot(800, dlg, [dlg]() { dlg->close(); });
			return;
		}
		*busy = false;
		refresh();
		status->setText(TR("Non riuscito: %1. La diretta resta su questo PC.").arg(err));
		QTimer::singleShot(0, dlg, [dlg]() { fit(dlg, 420); });
	});
	QObject::connect(&Regia::instance(), &Regia::phoneResult, dlg, [dlg, status, busy, refresh](bool ok, const QString &err) {
		if (!*busy)
			return;
		if (!ok) {
			*busy = false;
			refresh();
			status->setText(TR("Non riuscito: %1. La diretta resta su OBS.").arg(err));
			return;
		}
		// il telefono ha ricevuto: la finestra si chiude, OBS si stacca quando il telefono è in onda
		QTimer::singleShot(1500, dlg, [dlg]() { dlg->close(); });
		QTimer::singleShot(45000, []() {
			if (obs_frontend_streaming_active())
				Assistant::instance().toast(TR("Il telefono non ha preso la diretta: resta su OBS."));
		});
	});
	Regia::instance().sendRaw(QJsonObject{{"t", "pcs"}});
	Regia::instance().sendRaw(QJsonObject{{"t", "ic_devices"}});

	auto *cancel = new QPushButton(TR("Annulla"));
	cancel->setCursor(Qt::PointingHandCursor);
	QObject::connect(cancel, &QPushButton::clicked, dlg, &QDialog::close);
	auto *row = new QHBoxLayout();
	row->addStretch(1);
	row->addWidget(cancel);
	lay->addLayout(row);
	dlg->setModal(true);
	dlg->show();
	fit(dlg, 420);
}

} // namespace handoff

