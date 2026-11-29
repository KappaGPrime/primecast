#include "handoff.hpp"

#include <obs-frontend-api.h>
#include <obs-module.h>
#include <plugin-support.h>

#include <QCheckBox>
#include <QDialog>
#include <QDialogButtonBox>
#include <QFile>
#include <QFileDialog>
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
	dlg.setWindowTitle(QString::fromUtf8("Passaggio telefono ↔ PC"));
	auto *lay = new QVBoxLayout(&dlg);
	auto *info = new QLabel(QString::fromUtf8(
		"Quando passi la diretta dal telefono al PC (o al contrario), OBS mostra questa immagine o "
		"questo video mentre uno si stacca e l'altro parte, così in diretta non si vede il buco.\n"
		"Il passaggio lo avvii dall'app, nella pagina Diretta."));
	info->setWordWrap(true);
	lay->addWidget(info);
	auto *row = new QHBoxLayout();
	auto *edit = new QLineEdit(c.file);
	edit->setPlaceholderText(QString::fromUtf8("Nessuna immagine o video scelti"));
	auto *pick = new QPushButton(QString::fromUtf8("Scegli…"));
	row->addWidget(edit, 1);
	row->addWidget(pick);
	lay->addLayout(row);
	QObject::connect(pick, &QPushButton::clicked, &dlg, [&]() {
		QString f = QFileDialog::getOpenFileName(
			&dlg, QString::fromUtf8("Immagine o video della maschera"), edit->text(),
			QString::fromUtf8("Immagini e video (*.png *.jpg *.jpeg *.webp *.gif *.mp4 *.mov *.mkv *.webm)"));
		if (!f.isEmpty())
			edit->setText(f);
	});
	auto *secRow = new QHBoxLayout();
	secRow->addWidget(new QLabel(QString::fromUtf8("Resta a schermo quando il PC riparte:")));
	auto *sec = new QSpinBox();
	sec->setRange(1, 60);
	sec->setSuffix(QString::fromUtf8(" secondi"));
	sec->setValue(c.seconds);
	secRow->addWidget(sec);
	secRow->addStretch(1);
	lay->addLayout(secRow);
	auto *box = new QDialogButtonBox(QDialogButtonBox::Save | QDialogButtonBox::Cancel);
	box->button(QDialogButtonBox::Save)->setText(QString::fromUtf8("Salva"));
	box->button(QDialogButtonBox::Cancel)->setText(QString::fromUtf8("Annulla"));
	lay->addWidget(box);
	QObject::connect(box, &QDialogButtonBox::accepted, &dlg, &QDialog::accept);
	QObject::connect(box, &QDialogButtonBox::rejected, &dlg, &QDialog::reject);
	dlg.resize(560, 0);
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
		*error = QString::fromUtf8("OBS è già in diretta");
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
		*error = QString::fromUtf8("OBS non è in diretta");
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

} // namespace handoff
