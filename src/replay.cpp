#include "replay.hpp"

#include <obs-module.h>
#include <util/config-file.h>

#include <QMainWindow>
#include <QPushButton>
#include <QTimer>

namespace {

void removeSource(const char *name, bool scene)
{
	obs_source_t *s = obs_get_source_by_name(name);
	if (!s)
		return;
	if (!scene || obs_source_is_scene(s))
		obs_source_remove(s);
	obs_source_release(s);
}

// Scena e video dei replay di prima
void removeScene()
{
	removeSource("Replay (Prime Broadcaster)", true);
	removeSource("Replay (Prime Broadcaster) · video", false);
}

// Il buffer replay di OBS l'avevamo acceso noi (dalla domanda della prima apertura): si rispegne una volta
void disableBuffer()
{
	config_t *prof = obs_frontend_get_profile_config();
	if (!prof || !config_get_bool(prof, "PrimeBroadcaster", "ReplayAsked") ||
	    config_get_bool(prof, "PrimeBroadcaster", "ReplayRemoved"))
		return;
	config_set_bool(prof, "SimpleOutput", "RecRB", false);
	config_set_bool(prof, "AdvOut", "RecRB", false);
	config_set_bool(prof, "PrimeBroadcaster", "ReplayRemoved", true);
	config_save_safe(prof, "tmp", nullptr);
	if (obs_frontend_replay_buffer_active())
		obs_frontend_replay_buffer_stop();
	// il tasto di OBS sparisce subito (OBS lo ricontrolla da solo alla prossima apertura)
	auto *main = static_cast<QMainWindow *>(obs_frontend_get_main_window());
	if (QPushButton *b = main ? main->findChild<QPushButton *>("replayBufferButton") : nullptr)
		b->setVisible(false);
	blog(LOG_INFO, "[prime-broadcaster] replay tolti: buffer replay di OBS rispento");
}

} // namespace

namespace replay {

void onEvent(enum obs_frontend_event event)
{
	switch (event) {
	case OBS_FRONTEND_EVENT_FINISHED_LOADING:
	case OBS_FRONTEND_EVENT_PROFILE_CHANGED:
		QTimer::singleShot(1500, [] { disableBuffer(); });
		QTimer::singleShot(1500, [] { removeScene(); });
		break;
	case OBS_FRONTEND_EVENT_SCENE_COLLECTION_CHANGED:
		QTimer::singleShot(1500, [] { removeScene(); });
		break;
	default:
		break;
	}
}

} // namespace replay
