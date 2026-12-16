#include "replay.hpp"

#include "assistant.hpp"

#include <obs-module.h>
#include <util/config-file.h>
#include <util/platform.h>

#include <QApplication>
#include <QDateTime>
#include <QFileInfo>
#include <QJsonArray>
#include <QMainWindow>
#include <QMessageBox>
#include <QPushButton>
#include <QMetaObject>
#include <QStringList>
#include <QTimer>
#include <QWidget>

#include <cstring>

namespace {
const char *SCENE = "Replay (Prime Broadcaster)";
const char *VIDEO = "Replay (Prime Broadcaster) · video";
const int BUFFER_SECONDS = 60;

struct Saved {
	QString path;
	qint64 time;
};
QList<Saved> saved; // ultimi replay salvati, il più recente per primo (massimo 10)
bool saving = false;
int pendingSeconds = 0;   // secondi da mandare in onda (letti quando il video parte)
QString sceneBefore;      // scena da rimettere alla fine del replay
bool playing = false;

bool advancedOutput(config_t *prof)
{
	const char *mode = config_get_string(prof, "Output", "Mode");
	return mode && strcmp(mode, "Advanced") == 0;
}

// Il buffer replay è abilitato nelle impostazioni di OBS, e per quanti secondi
bool bufferConfigured(int &seconds)
{
	config_t *prof = obs_frontend_get_profile_config();
	if (!prof)
		return false;
	const char *sec = advancedOutput(prof) ? "AdvOut" : "SimpleOutput";
	seconds = (int)config_get_int(prof, sec, "RecRBTime");
	return config_get_bool(prof, sec, "RecRB");
}

// Il tasto di OBS «Avvia il buffer di replay» con un nome che si capisce (OBS rimette il suo a ogni cambio)
void relabelButton()
{
	auto *main = static_cast<QMainWindow *>(obs_frontend_get_main_window());
	QPushButton *b = main ? main->findChild<QPushButton *>("replayBufferButton") : nullptr;
	if (!b)
		return;
	int seconds = 0;
	bufferConfigured(seconds);
	QString secs = seconds > 0 ? QString::fromUtf8(" (ultimi %1 s)").arg(seconds) : QString();
	QString text = (obs_frontend_replay_buffer_active() ? QString::fromUtf8("Replay attivo") : QString::fromUtf8("Replay")) + secs;
	if (b->text() == text)
		return;
	b->setText(text);
	b->setToolTip(QString::fromUtf8("Tiene in memoria gli ultimi secondi della diretta per i replay della regia e "
					"dell'app. Si accende da solo quando avvii la diretta: non serve premerlo."));
}

void relabelSoon()
{
	// dopo che OBS ha messo la sua scritta
	QTimer::singleShot(0, [] { relabelButton(); });
	QTimer::singleShot(400, [] { relabelButton(); });
}

obs_source_t *getScene()
{
	obs_source_t *s = obs_get_source_by_name(SCENE);
	if (s && !obs_source_is_scene(s)) {
		obs_source_release(s);
		return nullptr;
	}
	return s;
}

void putOnAir(obs_source_t *scene)
{
	if (obs_frontend_preview_program_mode_active()) {
		obs_frontend_set_current_preview_scene(scene);
		obs_frontend_preview_program_trigger_transition();
	} else {
		obs_frontend_set_current_scene(scene);
	}
}

void backToScene()
{
	playing = false;
	obs_source_t *cur = obs_frontend_get_current_scene();
	bool onReplay = cur && strcmp(obs_source_get_name(cur), SCENE) == 0;
	obs_source_release(cur);
	if (!onReplay || sceneBefore.isEmpty())
		return; // il regista ha già cambiato scena: non si tocca
	if (obs_source_t *s = obs_get_source_by_name(sceneBefore.toUtf8().constData())) {
		putOnAir(s);
		obs_source_release(s);
	}
}

// Il video è partito: si salta agli ultimi N secondi (OBS non sa partire da metà da solo).
// Il segnale arriva dal thread del video: il salto si fa dal thread dell'interfaccia.
void onStarted(void *, calldata_t *)
{
	QMetaObject::invokeMethod(
		qApp,
		[]() {
			if (pendingSeconds <= 0)
				return;
			obs_source_t *src = obs_get_source_by_name(VIDEO);
			if (!src)
				return;
			int64_t dur = obs_source_media_get_duration(src);
			int64_t from = dur - (int64_t)pendingSeconds * 1000;
			pendingSeconds = 0;
			if (from > 0)
				obs_source_media_set_time(src, from);
			obs_source_release(src);
		},
		Qt::QueuedConnection);
}

void onEnded(void *, calldata_t *)
{
	QMetaObject::invokeMethod(qApp, []() { backToScene(); }, Qt::QueuedConnection);
}

// Scena «Replay» con dentro la fonte video a tutto schermo; si crea la prima volta
obs_source_t *videoSource()
{
	obs_source_t *v = obs_get_source_by_name(VIDEO);
	if (!v) {
		obs_data_t *s = obs_data_create();
		obs_data_set_bool(s, "is_local_file", true);
		obs_data_set_bool(s, "restart_on_activate", true);
		obs_data_set_bool(s, "close_when_inactive", true);
		v = obs_source_create("ffmpeg_source", VIDEO, s, nullptr);
		obs_data_release(s);
	}
	// segnali agganciati una volta per fonte (cambiando raccolta di scene la fonte è un'altra)
	static obs_weak_source_t *hooked = nullptr;
	if (v && (!hooked || !obs_weak_source_references_source(hooked, v))) {
		signal_handler_t *sh = obs_source_get_signal_handler(v);
		signal_handler_connect(sh, "media_started", onStarted, nullptr);
		signal_handler_connect(sh, "media_ended", onEnded, nullptr);
		obs_weak_source_release(hooked);
		hooked = obs_source_get_weak_source(v);
	}
	obs_source_t *scene = getScene();
	if (!scene) {
		obs_scene_t *sc = obs_scene_create(SCENE);
		obs_sceneitem_t *it = obs_scene_add(sc, v);
		obs_video_info ovi;
		if (it && obs_get_video_info(&ovi)) {
			vec2 bounds;
			bounds.x = (float)ovi.base_width;
			bounds.y = (float)ovi.base_height;
			obs_sceneitem_set_bounds_type(it, OBS_BOUNDS_SCALE_INNER);
			obs_sceneitem_set_bounds(it, &bounds);
		}
		obs_scene_release(sc);
	} else {
		obs_source_release(scene);
	}
	return v;
}
} // namespace

namespace replay {

bool setup(QWidget *parent)
{
	int seconds = 0;
	if (bufferConfigured(seconds) && seconds >= BUFFER_SECONDS)
		return true;
	if (QMessageBox::question(parent, QString::fromUtf8("Replay istantanei"),
				  QString::fromUtf8("Per i replay OBS deve tenere in memoria gli ultimi %1 secondi della diretta "
						    "(«Buffer replay» nelle impostazioni di Uscita, circa 45 MB di memoria).\n\n"
						    "Lo imposto io? Vale da quando riapri OBS.")
					  .arg(BUFFER_SECONDS)) != QMessageBox::Yes)
		return false;
	config_t *prof = obs_frontend_get_profile_config();
	if (!prof)
		return false;
	const char *sec = advancedOutput(prof) ? "AdvOut" : "SimpleOutput";
	config_set_bool(prof, sec, "RecRB", true);
	if (config_get_int(prof, sec, "RecRBTime") < BUFFER_SECONDS)
		config_set_int(prof, sec, "RecRBTime", BUFFER_SECONDS);
	config_save_safe(prof, "tmp", nullptr);
	Assistant::instance().toast(QString::fromUtf8("Buffer replay impostato a %1 secondi: riapri OBS una volta e poi parte da solo con la diretta.")
					    .arg(BUFFER_SECONDS));
	return false;
}

void onEvent(enum obs_frontend_event event)
{
	switch (event) {
	case OBS_FRONTEND_EVENT_REPLAY_BUFFER_STARTING:
	case OBS_FRONTEND_EVENT_REPLAY_BUFFER_STARTED:
	case OBS_FRONTEND_EVENT_REPLAY_BUFFER_STOPPING:
	case OBS_FRONTEND_EVENT_REPLAY_BUFFER_STOPPED:
	case OBS_FRONTEND_EVENT_PROFILE_CHANGED:
		relabelSoon();
		break;
	default:
		break;
	}
	switch (event) {
	case OBS_FRONTEND_EVENT_FINISHED_LOADING: {
		relabelSoon();
		{
			// OBS rimette la sua scritta anche dopo le Impostazioni: si ricontrolla ogni 2 secondi
			auto *t = new QTimer(static_cast<QWidget *>(obs_frontend_get_main_window()));
			QObject::connect(t, &QTimer::timeout, [] { relabelButton(); });
			t->start(2000);
		}
		// la prima volta (per profilo di OBS) si chiede se impostare il buffer a 60 s, a OBS aperto e fuori diretta
		config_t *prof = obs_frontend_get_profile_config();
		if (prof && !config_get_bool(prof, "PrimeBroadcaster", "ReplayAsked")) {
			// dopo le altre domande della prima apertura (impostazioni consigliate, file mancanti)
			QTimer::singleShot(
				20000,
				[]() {
					config_t *p = obs_frontend_get_profile_config();
					if (!p || obs_frontend_streaming_active())
						return;
					config_set_bool(p, "PrimeBroadcaster", "ReplayAsked", true);
					config_save_safe(p, "tmp", nullptr);
					setup(static_cast<QWidget *>(obs_frontend_get_main_window()));
				});
		}
		break;
	}
	case OBS_FRONTEND_EVENT_STREAMING_STARTED: {
		// il buffer si accende da solo con la diretta, se è abilitato in OBS
		int seconds = 0;
		if (bufferConfigured(seconds) && !obs_frontend_replay_buffer_active())
			obs_frontend_replay_buffer_start();
		break;
	}
	case OBS_FRONTEND_EVENT_REPLAY_BUFFER_SAVED: {
		saving = false;
		char *path = obs_frontend_get_last_replay();
		if (path && *path) {
			saved.prepend({QString::fromUtf8(path), QDateTime::currentSecsSinceEpoch()});
			while (saved.size() > 10)
				saved.removeLast();
			Assistant::instance().toast(QString::fromUtf8("Replay salvato: %1").arg(QFileInfo(QString::fromUtf8(path)).fileName()));
		}
		bfree(path);
		break;
	}
	default:
		break;
	}
}

QJsonObject state()
{
	int seconds = 0;
	bool configured = bufferConfigured(seconds);
	QJsonArray list;
	for (const Saved &s : saved)
		list.append(QJsonObject{{"name", QFileInfo(s.path).fileName()}, {"time", s.time}});
	return QJsonObject{{"configured", configured},
			   {"seconds", seconds},
			   {"active", obs_frontend_replay_buffer_active()},
			   {"saving", saving},
			   {"playing", playing},
			   {"saved", list}};
}

bool save(QString &error)
{
	if (!obs_frontend_replay_buffer_active()) {
		error = QString::fromUtf8("il buffer replay è spento: niente da salvare");
		return false;
	}
	saving = true;
	obs_frontend_replay_buffer_save();
	return true;
}

bool play(int seconds, bool slow, QString &error)
{
	if (saved.isEmpty()) {
		error = QString::fromUtf8("nessun replay salvato");
		return false;
	}
	if (!QFileInfo(saved.first().path).isFile()) {
		error = QString::fromUtf8("il file del replay non c'è più");
		return false;
	}
	obs_source_t *v = videoSource();
	if (!v) {
		error = QString::fromUtf8("non riesco a creare la fonte del replay");
		return false;
	}
	obs_data_t *s = obs_data_create();
	obs_data_set_string(s, "local_file", saved.first().path.toUtf8().constData());
	obs_data_set_int(s, "speed_percent", slow ? 50 : 100);
	obs_source_update(v, s);
	obs_data_release(s);
	obs_source_release(v);

	obs_source_t *cur = obs_frontend_get_current_scene();
	QString now = cur ? QString::fromUtf8(obs_source_get_name(cur)) : QString();
	obs_source_release(cur);
	if (now != SCENE)
		sceneBefore = now;
	pendingSeconds = seconds;
	playing = true;
	if (obs_source_t *scene = getScene()) {
		putOnAir(scene);
		obs_source_release(scene);
	}
	if (obs_source_t *v2 = obs_get_source_by_name(VIDEO)) {
		obs_source_media_restart(v2); // anche se la scena era già in onda
		obs_source_release(v2);
	}
	return true;
}

} // namespace replay
