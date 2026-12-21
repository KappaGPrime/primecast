#include "i18n.hpp"
#include "handoff.hpp"
#include <QMessageBox>
#include "regia.hpp"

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
#include <QLineEdit>
#include <QPushButton>
#include <QSpinBox>
#include <QTimer>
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

QString lastScene; // la scena a cui tornare dopo la maschera

} // namespace

void settings(QWidget *parent)
{
	Cfg c = load();
	QDialog dlg(parent);
	dlg.setWindowTitle(TR("Passaggio della diretta · Prime Broadcaster"));
	dlg.setStyleSheet(
		"QDialog { background: #1E2028; color: #E6E7EE; }"
		"QLabel#hint { color: #8A8D9A; font-size: 12px; }"
		"QLabel#sec { color: #8A8D9A; font-size: 11px; font-weight: 600; margin-top: 6px; }"
		"QFrame#card { background: #16171D; border: 1px solid #2E313C; border-radius: 6px; }"
		"QFrame#cardOn { background: #221D33; border: 1px solid #FFC83D; border-radius: 6px; }"
		"QLineEdit, QSpinBox { background: #16171D; border: 1px solid #3A3D4A; border-radius: 6px; padding: 6px 10px; color: #E6E7EE; }"
		"QPushButton { background: #272A34; border: 1px solid #3A3D4A; border-radius: 6px; padding: 6px 14px; color: #E6E7EE; }");
	auto *lay = new QVBoxLayout(&dlg);
	lay->setSpacing(8);
	auto *info = new QLabel(TR("Cosa vede il pubblico mentre la diretta passa da un dispositivo all'altro."));
	info->setObjectName("hint");
	info->setWordWrap(true);
	lay->addWidget(info);
	auto *s1 = new QLabel(TR("Immagine o video della maschera"));
	s1->setObjectName("sec");
	lay->addWidget(s1);
	auto *row = new QHBoxLayout();
	auto *edit = new QLineEdit(c.file);
	edit->setPlaceholderText(TR("Nessuna immagine o video scelti"));
	auto *pick = new QPushButton(TR("Scegli immagine o video…"));
	row->addWidget(edit, 1);
	row->addWidget(pick);
	lay->addLayout(row);
	QObject::connect(pick, &QPushButton::clicked, &dlg, [&]() {
		QString f = QFileDialog::getOpenFileName(
			&dlg, TR("Immagine o video della maschera"), edit->text(),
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
	auto *s2 = new QLabel(TR("Passa la diretta a"));
	s2->setObjectName("sec");
	lay->addWidget(s2);
	auto card = [&](const char *title, const char *sub, bool on) {
		auto *f = new QFrame();
		f->setObjectName(on ? "cardOn" : "card");
		auto *v = new QVBoxLayout(f);
		v->setContentsMargins(12, 9, 12, 9);
		v->setSpacing(1);
		v->addWidget(new QLabel(QString::fromUtf8("<b>%1</b>").arg(QString::fromUtf8(title))));
		auto *l = new QLabel(QString::fromUtf8(sub));
		l->setObjectName("hint");
		v->addWidget(l);
		f->setEnabled(on);
		lay->addWidget(f);
	};
	card("Telefono", "Il passaggio si avvia dall'app, nella pagina Diretta", true);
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
		auto refresh = [listBox, status, &dlg]() {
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
				QObject::connect(b, &QPushButton::clicked, &dlg, [pc, status, &dlg]() {
					if (QMessageBox::question(&dlg, QString::fromUtf8("Passaggio"),
								  TR("Passare la diretta a «%1»? Questo PC si stacca e "
										    "l'altro parte sulla maschera.").arg(pc)) !=
					    QMessageBox::Yes)
						return;
					status->setText(TR("Passo la diretta…"));
					Regia::instance().passToPc(pc);
				});
				listBox->addWidget(b);
			}
		};
		refresh();
		QObject::connect(&Regia::instance(), &Regia::pcsChanged, &dlg, refresh);
		QObject::connect(&Regia::instance(), &Regia::passResult, &dlg, [status](bool ok, const QString &err) {
			status->setText(ok ? TR("Fatto: la diretta è passata all'altro PC.")
					   : TR("Non riuscito: %1").arg(err));
		});
		Regia::instance().sendRaw(QJsonObject{{"t", "pcs"}});
		lay->addWidget(f);
	}
	lay->addStretch(1);
	auto *box = new QDialogButtonBox(QDialogButtonBox::Save | QDialogButtonBox::Cancel);
	box->button(QDialogButtonBox::Save)->setText(TR("Salva"));
	box->button(QDialogButtonBox::Cancel)->setText(TR("Annulla"));
	lay->addWidget(box);
	QObject::connect(box, &QDialogButtonBox::accepted, &dlg, &QDialog::accept);
	QObject::connect(box, &QDialogButtonBox::rejected, &dlg, &QDialog::reject);
	dlg.resize(460, 0);
	if (dlg.exec() != QDialog::Accepted)
		return;
	c.file = edit->text().trimmed();
	c.seconds = sec->value();
	save(c);
	if (obs_source_t *s = maskScene())
		obs_source_release(s);
}

bool toPc(QString *error)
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
	obs_frontend_streaming_start();
	obs_log(LOG_INFO, "passaggio: dal telefono al PC%s", mask ? " (con la maschera)" : "");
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
	if (!f.exists())
		return;
	if (obs_frontend_streaming_active())
		return; // si rimette quando la diretta finisce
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

bool toPcVps(const QString &srtUrl, QString *error)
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
	// Con Enhanced Broadcasting la velocità variabile fa uscire una finestra che blocca la partenza
	if (config_t *pc = obs_frontend_get_profile_config()) {
		if (config_get_bool(pc, "Stream1", "EnableMultitrackVideo") && config_get_bool(pc, "Output", "DynamicBitrate")) {
			config_set_bool(pc, "Output", "DynamicBitrate", false);
			config_save_safe(pc, "tmp", nullptr);
		}
	}
	obs_frontend_streaming_start();
	obs_log(LOG_INFO, "passaggio: dal telefono al PC passando dalla VPS");
	return true;
}

} // namespace handoff
