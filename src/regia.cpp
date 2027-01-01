#include "i18n.hpp"
#include "safe_file.hpp"
#include <algorithm>
#include <functional>
#include "regia.hpp"
#include "twitch.hpp"
#include "marathon.hpp"
#include "extras.hpp"
#include "music.hpp"
#include "precheck.hpp"
#include "intercom.hpp"
#include "claude_dock.hpp"
#include <thread>
#include <chrono>
#include <cmath>
#include <QUrl>
#include <QSysInfo>
#include "auth.hpp"
#include "http.hpp"
#include "assistant.hpp"
#include "feed.hpp"
#include "websocket.hpp"
#include "config.hpp"

#include <obs-frontend-api.h>
#include <obs-module.h>
#include <graphics/matrix4.h>
#include <graphics/vec3.h>
#include <plugin-support.h>
#include <util/platform.h>
#include <media-io/audio-math.h>
#include <media-io/video-io.h>

#include <QApplication>
#include <QBuffer>
#include <QImage>
#include <QDir>
#include <QFile>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QStringList>
#include <QMetaObject>
#include <QTimer>
#include <graphics/graphics.h>
#include <graphics/vec4.h>
#include "handoff.hpp"
#include <map>
#include <mutex>
#include <string>

#include <atomic>
#include <condition_variable>
#include <deque>
#include <mutex>
#include <string>
#include <thread>
#include <chrono>
#include <vector>
#include <algorithm>
#include <cstring>

#ifdef _WIN32
#include <windows.h>
#include <winhttp.h>
#endif

// ------------------------------------------------------------------------------------------------
// Collegamento WebSocket (WinHTTP, incluso in Windows: nessuna libreria in più)

using pbws::WebSocket;

namespace {

QString settingsPath()
{
	char *path = obs_module_config_path("regia.json");
	QString out = QString::fromUtf8(path ? path : "");
	bfree(path);
	return out;
}

QString sourceName(obs_source_t *s)
{
	const char *n = obs_source_get_name(s);
	return QString::fromUtf8(n ? n : "");
}

} // namespace

// ------------------------------------------------------------------------------------------------

struct RegiaPrivate {
	std::thread thread;
	std::thread sender;
	std::mutex mutex;
	std::condition_variable cv;
	bool stop = false;
	bool wake = false;
	std::atomic<bool> enabled{true};
	std::atomic<bool> connected{false};
	WebSocket *ws = nullptr; // protetto da mutex
	std::mutex sendMx;       // preso mentre si spedisce (il collegamento non si può distruggere)

	QTimer *timer = nullptr;
	QString lastState;
	uint64_t musicArtKey = 0;
	uint64_t lastSent = 0;
	// telefoni collegati alla regia (lo dice il cloud); -1 = non si sa: si manda come prima
	std::atomic<int> viewers{-1};
	uint64_t streamStart = 0;
	uint64_t recordStart = 0;
};

static RegiaPrivate *d = nullptr;

// ------------------------------------------------------------------------------------------------
// Posta in uscita: chi manda qualcosa la lascia qui e va avanti, un thread solo la spedisce. Prima si spediva dal
// thread dell'interfaccia: con la connessione lenta OBS si bloccava finché il pezzo non era partito.
// (sta fuori da RegiaPrivate: i thread dei comandi possono finire anche dopo la chiusura della regia)
struct OutMsg {
	int kind = 0; // 0 = messaggi (tutti, in ordine), 1 = stato, 2 e 3 = anteprime: di questi serve solo l'ultimo
	bool binary = false;
	std::string data;
	std::function<std::string()> make; // da preparare al momento (es. l'immagine JPG), fuori dall'interfaccia
	std::function<void()> done;
};
static std::mutex outMx;
static std::condition_variable outCv;
static std::deque<OutMsg> outQueue;
static bool outRunning = false;

static void post(OutMsg m)
{
	std::function<void()> dropped;
	{
		std::lock_guard<std::mutex> l(outMx);
		if (!outRunning) {
			dropped = m.done;
		} else {
			auto same = m.kind == 0 ? outQueue.end()
						: std::find_if(outQueue.begin(), outQueue.end(),
							       [&](const OutMsg &x) { return x.kind == m.kind; });
			if (same != outQueue.end()) {
				dropped = same->done;
				*same = std::move(m);
			} else {
				if (outQueue.size() > 1000) { // rete ferma da tanto: via il più vecchio
					dropped = outQueue.front().done;
					outQueue.pop_front();
				}
				outQueue.push_back(std::move(m));
			}
		}
	}
	if (dropped)
		dropped();
	outCv.notify_one();
}

static void post(const QJsonObject &o)
{
	OutMsg m;
	m.data = QJsonDocument(o).toJson(QJsonDocument::Compact).toStdString();
	post(std::move(m));
}

static void outLoop()
{
	while (true) {
		OutMsg m;
		{
			std::unique_lock<std::mutex> l(outMx);
			outCv.wait(l, [] { return !outRunning || !outQueue.empty(); });
			if (!outRunning)
				return;
			m = std::move(outQueue.front());
			outQueue.pop_front();
		}
		if (m.make && d->connected)
			m.data = m.make();
		if (!m.data.empty()) {
			// sendMx tiene in vita il collegamento durante l'invio (che può durare); d->mutex si tiene un attimo
			// solo, così chi deve chiudere la regia non aspetta
			std::lock_guard<std::mutex> sending(d->sendMx);
			WebSocket *ws = nullptr;
			{
				std::lock_guard<std::mutex> lock(d->mutex);
				ws = d->connected ? d->ws : nullptr;
			}
			// Se l'invio non riesce la rete è caduta: si chiude e il thread della regia si ricollega
			if (ws && !(m.binary ? ws->sendBinary(m.data.data(), m.data.size()) : ws->send(m.data)))
				ws->abort();
		}
		if (m.done)
			m.done();
	}
}

Regia &Regia::instance()
{
	static Regia r;
	return r;
}

bool Regia::enabled() const
{
	return d && d->enabled;
}

bool Regia::connected() const
{
	return d && d->connected;
}

void Regia::setEnabled(bool on)
{
	if (!d)
		return;
	d->enabled = on;
	QJsonObject o;
	o["enabled"] = on;
	pbSaveFile(settingsPath(), QJsonDocument(o).toJson());
	{
		std::lock_guard<std::mutex> lock(d->mutex);
		d->wake = true;
		if (!on && d->ws)
			d->ws->abort();
	}
	d->cv.notify_all();
	emit statusChanged();
}

static void frontendEvent(enum obs_frontend_event event, void *)
{
	if (!d)
		return;
	switch (event) {
	case OBS_FRONTEND_EVENT_STREAMING_STARTED:
		d->streamStart = os_gettime_ns();
		Regia::instance().sendRaw(QJsonObject{{"t", "active"}}); // questo PC è quello in diretta
		break;
	case OBS_FRONTEND_EVENT_STREAMING_STOPPED:
		d->streamStart = 0;
		break;
	case OBS_FRONTEND_EVENT_RECORDING_STARTED:
		d->recordStart = os_gettime_ns();
		break;
	case OBS_FRONTEND_EVENT_RECORDING_STOPPED:
		d->recordStart = 0;
		break;
	default:
		return;
	}
	Regia::instance().publish(true);
}

// modalità studio: immagine della scena «prossima» (anteprima di OBS) per la regia
static void studioSetScene(obs_source_t *scene);
static void studioRendered(void *);
static std::atomic<bool> studioOn{false};

void Regia::start()
{
	if (d)
		return;
	d = new RegiaPrivate();

	QFile f(settingsPath());
	if (f.open(QIODevice::ReadOnly)) {
		QJsonObject o = QJsonDocument::fromJson(f.readAll()).object();
		d->enabled = o.value("enabled").toBool(true);
	}
	if (obs_frontend_streaming_active())
		d->streamStart = os_gettime_ns();
	if (obs_frontend_recording_active())
		d->recordStart = os_gettime_ns();
	obs_frontend_add_event_callback(frontendEvent, nullptr);
	obs_add_main_rendered_callback(studioRendered, nullptr);

	// Lo stato si raccoglie nel thread dell'interfaccia (le API di OBS lo vogliono lì)
	d->timer = new QTimer(this);
	connect(d->timer, &QTimer::timeout, this, [this]() { publish(false); });
	d->timer->start(250); // anche per le stanghette dell'audio

	connect(&Assistant::instance(), &Assistant::alertsChanged, this, [this]() { publish(false); });
	{
		auto *ic = new QTimer(this);
		connect(ic, &QTimer::timeout, this, [this]() {
			if (d && d->connected)
				announceIntercom(false);
		});
		ic->start(10000);
		// uscita dell'interfono cambiata nel plugin: la regia (telefono e browser) lo vede subito
		intercom::onChanged([this]() {
			if (d && d->connected) {
				announceIntercom(true);
				publish(true);
			}
		});
	}
	connect(&Feed::instance(), &Feed::changed, this, [this]() { publish(false); });
	connect(&Marathon::instance(), &Marathon::changed, this, [this]() { publish(false); });
	connect(&Auth::instance(), &Auth::changed, this, [this]() {
		if (!d)
			return;
		{
			std::lock_guard<std::mutex> lock(d->mutex);
			d->wake = true;
			if (d->ws)
				d->ws->abort(); // nuovo accesso: ci si ricollega con il nuovo account
		}
		d->cv.notify_all();
	});

	{
		std::lock_guard<std::mutex> l(outMx);
		outRunning = true;
		outQueue.clear();
	}
	d->sender = std::thread(outLoop);
	d->thread = std::thread([this]() {
		int backoff = 2;
		while (true) {
			{
				std::unique_lock<std::mutex> lock(d->mutex);
				if (d->stop)
					break;
			}
			QString err;
			QString token;
			QString uid;
			if (d->enabled && Auth::instance().loggedIn()) {
				token = Auth::instance().accessToken(err);
				uid = Auth::instance().userId();
			}
			if (token.isEmpty() || uid.isEmpty()) {
				std::unique_lock<std::mutex> lock(d->mutex);
				d->cv.wait_for(lock, std::chrono::seconds(5), [] { return d->stop || d->wake; });
				d->wake = false;
				continue;
			}

			WebSocket ws;
			{
				std::lock_guard<std::mutex> lock(d->mutex);
				if (d->stop)
					break;
				d->ws = &ws; // così abort() può annullare anche il collegamento in corso
			}
			std::string error;
			std::string url = std::string(PRIMECAST_FILES_URL) +
					  "/v1/regia/connect?role=obs&owner=" + uid.toStdString() +
					  "&pc=" + QUrl::toPercentEncoding(Regia::instance().pcName()).toStdString();
			if (!ws.open(url, "Bearer " + token.toStdString(), error)) {
				{
					std::lock_guard<std::mutex> lock(d->mutex);
					d->ws = nullptr;
				}
				ws.close();
				obs_log(LOG_WARNING, "regia: collegamento non riuscito (%s)", error.c_str());
				std::unique_lock<std::mutex> lock(d->mutex);
				d->cv.wait_for(lock, std::chrono::seconds(backoff), [] { return d->stop || d->wake; });
				d->wake = false;
				backoff = std::min(backoff * 2, 60);
				continue;
			}
			backoff = 2;
			d->connected = true;
			obs_log(LOG_INFO, "regia: collegata");
			QMetaObject::invokeMethod(this, [this]() { announceIntercom(true); });
			QMetaObject::invokeMethod(this, [this]() {
				emit statusChanged();
				publish(true);
			});

			std::string text;
			while (ws.receive(text)) {
				QString json = QString::fromStdString(text);
				QMetaObject::invokeMethod(this, [this, json]() { runCommand(json); });
			}

			{
				std::lock_guard<std::mutex> lock(d->mutex);
				d->ws = nullptr;
				d->connected = false;
			}
			ws.abort(); // sblocca un invio in corso
			{
				std::lock_guard<std::mutex> sending(d->sendMx);
			}
			ws.close();
			obs_log(LOG_INFO, "regia: scollegata");
			QMetaObject::invokeMethod(this, [this]() { emit statusChanged(); });

			std::unique_lock<std::mutex> lock(d->mutex);
			d->cv.wait_for(lock, std::chrono::seconds(2), [] { return d->stop; });
		}
	});
}

static void freeMeters();
static void studioFree();

void Regia::shutdown()
{
	if (!d)
		return;
	{
		std::lock_guard<std::mutex> lock(d->mutex);
		d->stop = true;
		if (d->ws)
			d->ws->abort();
	}
	d->cv.notify_all();
	std::deque<OutMsg> left;
	{
		std::lock_guard<std::mutex> l(outMx);
		outRunning = false;
		left.swap(outQueue);
	}
	outCv.notify_all();
	if (d->sender.joinable())
		d->sender.join();
	for (OutMsg &m : left)
		if (m.done)
			m.done();
	if (d->thread.joinable())
		d->thread.join();
	delete d->timer;
	delete d;
	d = nullptr;
	freeMeters();
}

void Regia::unload()
{
	obs_remove_main_rendered_callback(studioRendered, nullptr);
	studioSetScene(nullptr);
	studioFree();
	shutdown();
	obs_frontend_remove_event_callback(frontendEvent, nullptr);
}

// ------------------------------------------------------------------------------------------------
// Stato di OBS per i telefoni

// Audio: i canali globali (Audio desktop, Mic/Aux) e le fonti con audio della scena attuale, anche
// se nascoste. L'elenco non cambia quando si accende/spegne una fonte, così sul telefono le righe
// non si spostano sotto il dito.
// Livello in tempo reale di ogni fonte audio (la "stanghetta" sul telefono): il picco più alto
// tra un invio e l'altro, in dB, dopo il volume impostato.
struct Meter {
	obs_volmeter_t *vm = nullptr;
	obs_weak_source_t *src = nullptr; // a quale fonte è attaccato
	float peak = -100.0f;
};
static std::mutex meterMx;
static std::map<std::string, Meter *> meters;

static void meterCb(void *param, const float[MAX_AUDIO_CHANNELS], const float peak[MAX_AUDIO_CHANNELS],
		    const float[MAX_AUDIO_CHANNELS])
{
	auto *m = static_cast<Meter *>(param);
	float p = -100.0f;
	for (int i = 0; i < MAX_AUDIO_CHANNELS; i++)
		if (peak[i] > p)
			p = peak[i];
	std::lock_guard<std::mutex> l(meterMx);
	if (p > m->peak)
		m->peak = p;
}

// In chiusura: si staccano dalle fonti e si restituiscono a OBS
static void freeMeters()
{
	for (auto &[name, m] : meters) {
		if (!m)
			continue;
		obs_volmeter_remove_callback(m->vm, meterCb, m);
		obs_volmeter_detach_source(m->vm);
		obs_volmeter_destroy(m->vm);
		obs_weak_source_release(m->src);
		delete m;
	}
	meters.clear();
}

// (solo dal thread dell'interfaccia: l'elenco dei misuratori lo tocca solo lui)
static double takeLevel(obs_source_t *src, const QString &name)
{
	Meter *&m = meters[name.toStdString()];
	if (!m) {
		m = new Meter();
		m->vm = obs_volmeter_create(OBS_FADER_LOG);
		obs_volmeter_add_callback(m->vm, meterCb, m);
	}
	// fonte nuova con lo stesso nome (raccolta di scene cambiata, fonte tolta e rimessa): prima il misuratore
	// restava attaccato a quella vecchia e la stanghetta sul telefono era morta fino al riavvio di OBS
	if (!m->src || !obs_weak_source_references_source(m->src, src)) {
		obs_volmeter_detach_source(m->vm);
		obs_weak_source_release(m->src);
		m->src = obs_source_get_weak_source(src);
		obs_volmeter_attach_source(m->vm, src);
	}
	std::lock_guard<std::mutex> l(meterMx);
	double v = m->peak;
	m->peak = -100.0f;
	return v;
}

static void addAudio(QJsonArray &arr, QStringList &seen, obs_source_t *src)
{
	if (!src || !(obs_source_get_output_flags(src) & OBS_SOURCE_AUDIO))
		return;
	QString name = sourceName(src);
	if (name.isEmpty() || seen.contains(name))
		return;
	seen << name;
	QJsonObject a;
	a["name"] = name;
	a["muted"] = obs_source_muted(src);
	float mul = obs_source_get_volume(src);
	a["db"] = mul > 0 ? (double)mul_to_db(mul) : -100.0;
	a["level"] = obs_source_muted(src) ? -100.0 : takeLevel(src, name);
	arr.append(a);
}

struct AudioCollect {
	QJsonArray *arr;
	QStringList *seen;
};

static bool collectSceneAudio(obs_scene_t *, obs_sceneitem_t *item, void *param)
{
	auto *c = static_cast<AudioCollect *>(param);
	addAudio(*c->arr, *c->seen, obs_sceneitem_get_source(item));
	return true;
}

static bool collectItem(obs_scene_t *, obs_sceneitem_t *item, void *param)
{
	auto *arr = static_cast<QJsonArray *>(param);
	QJsonObject o;
	o["id"] = (double)obs_sceneitem_get_id(item);
	o["name"] = sourceName(obs_sceneitem_get_source(item));
	o["visible"] = obs_sceneitem_visible(item);
	// riquadro della fonte sulla tela (per spostarla dal telefono sopra l'anteprima)
	matrix4 m;
	obs_sceneitem_get_box_transform(item, &m);
	float xs[4], ys[4];
	const float cx[4] = {0, 1, 0, 1}, cy[4] = {0, 0, 1, 1};
	for (int i = 0; i < 4; i++) {
		vec3 p;
		vec3_set(&p, cx[i], cy[i], 0);
		vec3_transform(&p, &p, &m);
		xs[i] = p.x;
		ys[i] = p.y;
	}
	float x0 = *std::min_element(xs, xs + 4), x1 = *std::max_element(xs, xs + 4);
	float y0 = *std::min_element(ys, ys + 4), y1 = *std::max_element(ys, ys + 4);
	o["box"] = QJsonArray{std::round(x0), std::round(y0), std::round(x1 - x0), std::round(y1 - y0)};
	o["locked"] = obs_sceneitem_locked(item);
	// fonti della maratona (il telefono apre i loro comandi invece delle proprietà)
	obs_source_t *src = obs_sceneitem_get_source(item);
	if (strcmp(obs_source_get_id(src), "browser_source") == 0) {
		obs_data_t *st = obs_source_get_settings(src);
		QString url = QString::fromUtf8(obs_data_get_string(st, "url"));
		obs_data_release(st);
		if (url.contains(":38458/")) {
			if (url.endsWith("/timer"))
				o["pb"] = "timer";
			else if (url.endsWith("/goal"))
				o["pb"] = "goal";
			else if (url.endsWith("/effetti"))
				o["pb"] = "effetti";
		}
	}
	arr->append(o);
	return true;
}

// la fonte di una scena: prima col suo numero, poi (se nel frattempo è cambiato) col nome, anche dentro i gruppi
static obs_sceneitem_t *findItem(obs_scene_t *scene, const QJsonObject &m)
{
	if (!scene)
		return nullptr;
	obs_sceneitem_t *it = obs_scene_find_sceneitem_by_id(scene, (int64_t)m.value("id").toDouble());
	QString name = m.value("name").toString();
	if (!it && !name.isEmpty())
		it = obs_scene_find_source_recursive(scene, name.toUtf8().constData());
	return it;
}

static QJsonArray boxOf(obs_sceneitem_t *item)
{
	QJsonArray tmp;
	collectItem(nullptr, item, &tmp);
	return tmp[0].toObject().value("box").toArray();
}

void Regia::publish(bool force)
{
	if (!d || !d->connected)
		return;
	// nessun telefono guarda la regia: niente stato (prima partiva 4 volte al secondo sempre)
	if (!force && d->viewers.load() == 0)
		return;

	QJsonObject st;

	QJsonArray scenes;
	struct obs_frontend_source_list list = {};
	obs_frontend_get_scenes(&list);
	// codici fissi delle scene: la disposizione della regia non si perde se una scena viene rinominata
	QJsonArray sceneIds;
	for (size_t i = 0; i < list.sources.num; i++) {
		scenes.append(sourceName(list.sources.array[i]));
		sceneIds.append(QString::fromUtf8(obs_source_get_uuid(list.sources.array[i])));
	}
	obs_frontend_source_list_free(&list);
	st["scenes"] = scenes;
	st["sceneIds"] = sceneIds;
	{
		char *coll = obs_frontend_get_current_scene_collection();
		st["collection"] = QString::fromUtf8(coll ? coll : "");
		bfree(coll);
	}

	obs_source_t *current = obs_frontend_get_current_scene();
	QJsonArray items;
	if (current) {
		st["current"] = sourceName(current);
		obs_scene_t *scene = obs_scene_from_source(current);
		if (scene) {
			// Dall'ultima alla prima, come nella lista delle fonti di OBS
			QJsonArray tmp;
			obs_scene_enum_items(scene, collectItem, &tmp);
			for (int i = (int)tmp.size() - 1; i >= 0; i--)
				items.append(tmp[i]);
		}
		obs_source_release(current);
	}
	st["items"] = items;
	// modalità studio: la scena «prossima» (anteprima di OBS) e le sue fonti, che si modificano prima di mandarle in onda
	{
		bool studio = obs_frontend_preview_program_mode_active();
		obs_source_t *pv = studio ? obs_frontend_get_current_preview_scene() : nullptr;
		if (pv) {
			st["previewScene"] = sourceName(pv);
			QJsonArray pitems, tmp;
			if (obs_scene_t *ps = obs_scene_from_source(pv))
				obs_scene_enum_items(ps, collectItem, &tmp);
			for (int i = (int)tmp.size() - 1; i >= 0; i--)
				pitems.append(tmp[i]);
			st["previewItems"] = pitems;
		}
		studioSetScene(pv);
		studioOn = pv != nullptr;
		obs_source_release(pv);
	}
	{
		obs_video_info ovi;
		if (obs_get_video_info(&ovi))
			st["canvas"] = QJsonArray{(int)ovi.base_width, (int)ovi.base_height};
	}

	QJsonArray audio;
	QStringList seen;
	for (int ch = 1; ch <= 6; ch++) {
		obs_source_t *g = obs_get_output_source(ch);
		addAudio(audio, seen, g);
		obs_source_release(g);
	}
	if (obs_source_t *cur = obs_frontend_get_current_scene()) {
		if (obs_scene_t *sc = obs_scene_from_source(cur)) {
			AudioCollect c{&audio, &seen};
			obs_scene_enum_items(sc, collectSceneAudio, &c);
		}
		obs_source_release(cur);
	}
	st["audio"] = audio;

	bool streaming = obs_frontend_streaming_active();
	bool recording = obs_frontend_recording_active();
	uint64_t now = os_gettime_ns();
	st["streaming"] = streaming;
	st["recording"] = recording;
	// I secondi si mandano come istante di inizio rispetto a ora, così il telefono li conta da sé
	st["streamSecs"] = streaming && d->streamStart ? (double)((now - d->streamStart) / 1000000000ULL) : 0.0;
	st["recordSecs"] = recording && d->recordStart ? (double)((now - d->recordStart) / 1000000000ULL) : 0.0;

	if (obs_output_t *out = obs_frontend_get_streaming_output()) {
		int total = obs_output_get_total_frames(out);
		int dropped = obs_output_get_frames_dropped(out);
		st["dropped"] = total > 0 ? (double)dropped * 100.0 / total : 0.0;
		obs_output_release(out);
	}
	st["fps"] = obs_get_active_fps();
	st["alerts"] = QJsonArray::fromStringList(Assistant::instance().alerts());
	{
		Marathon &mt = Marathon::instance();
		st["timer"] = QJsonObject{{"active", mt.running()}, {"paused", mt.paused()}, {"remaining", mt.remaining()}};
	}
	st["feed"] = Feed::instance().recentJson(25);
	st["emergency"] = extras::emergencyOn();
	st["intercom"] = intercom::stateJson();
	{
		QString mic = extras::mainMic();
		bool micMuted = false;
		if (obs_source_t *s = mic.isEmpty() ? nullptr : obs_get_source_by_name(mic.toUtf8().constData())) {
			micMuted = obs_source_muted(s);
			obs_source_release(s);
		}
		st["micMain"] = QJsonObject{{"name", mic}, {"muted", micMuted}};
	}
	st["studioMode"] = obs_frontend_preview_program_mode_active();
	st["backupCam"] = extras::backupCamOn();
	st["vcam"] = obs_frontend_virtualcam_active();
	st["webcamDown"] = extras::webcamDown();
	st["pc"] = extras::pcStatus();

	// Musica che suona sul PC (Spotify, YouTube nel browser…): la copertina va a parte, solo quando cambia
	{
		music::Snapshot ms = music::snapshot();
		QJsonObject mo;
		mo["any"] = ms.any;
		if (ms.any) {
			QJsonArray pl;
			for (const music::Player &p : ms.players)
				pl.append(QJsonObject{{"id", QString::fromStdString(p.id)}, {"app", QString::fromStdString(p.app)}});
			mo["players"] = pl;
			mo["cur"] = QString::fromStdString(ms.cur);
			mo["app"] = QString::fromStdString(ms.app);
			mo["title"] = QString::fromStdString(ms.title);
			mo["artist"] = QString::fromStdString(ms.artist);
			mo["album"] = QString::fromStdString(ms.album);
			mo["playing"] = ms.playing;
			mo["canPrev"] = ms.canPrev;
			mo["canNext"] = ms.canNext;
			mo["canToggle"] = ms.canToggle;
			mo["pos"] = std::round(ms.pos);
			mo["dur"] = std::round(ms.dur);
			mo["vol"] = ms.vol;
			mo["art"] = ms.artKey ? QString::number(ms.artKey, 36) : QString();
		}
		st["music"] = mo;
		uint64_t key = 0;
		std::string img = music::artBase64(key);
		if (key && key != d->musicArtKey) {
			d->musicArtKey = key;
			QJsonObject a{{"t", "music_art"}, {"key", QString::number(key, 36)}, {"img", QString::fromStdString(img)}};
			post(a);
		}
	}

	// Si manda solo se cambia qualcosa (i secondi li conta il telefono), più un segnale ogni 5 s
	QJsonObject cmp = st;
	cmp.remove("streamSecs");
	cmp.remove("recordSecs");
	cmp.remove("fps");
	cmp.remove("dropped");
	{
		QJsonObject mc = cmp.value("music").toObject();
		mc.remove("pos"); // il punto del brano lo fa avanzare il telefono
		cmp["music"] = mc;
	}
	cmp.remove("pc"); // processore e scheda video cambiano sempre: vanno col segnale dei 5 secondi, non 4 volte al secondo
	QString key = QString::fromUtf8(QJsonDocument(cmp).toJson(QJsonDocument::Compact));
	bool changed = key != d->lastState;
	if (!force && !changed && now - d->lastSent < 5000000000ULL)
		return;
	d->lastState = key;
	d->lastSent = now;

	// "t" per primo: il cloud riconosce lo stato senza doverlo leggere tutto
	QByteArray body = QJsonDocument(st).toJson(QJsonDocument::Compact);
	std::string text = "{\"t\":\"state\"" + std::string(body.size() > 2 ? "," : "") + body.mid(1).toStdString();
	OutMsg m;
	m.kind = 1;
	m.data = std::move(text);
	post(std::move(m));
}

// ------------------------------------------------------------------------------------------------
// Proprietà di una fonte (come la finestra «Proprietà» di OBS), per cambiarle dal telefono

static QJsonValue dataValue(obs_data_t *settings, const char *name, enum obs_property_type type,
			    enum obs_combo_format fmt)
{
	switch (type) {
	case OBS_PROPERTY_BOOL:
		return obs_data_get_bool(settings, name);
	case OBS_PROPERTY_INT:
		return (double)obs_data_get_int(settings, name);
	case OBS_PROPERTY_FLOAT:
		return obs_data_get_double(settings, name);
	case OBS_PROPERTY_LIST:
		if (fmt == OBS_COMBO_FORMAT_INT)
			return (double)obs_data_get_int(settings, name);
		if (fmt == OBS_COMBO_FORMAT_FLOAT)
			return obs_data_get_double(settings, name);
		if (fmt == OBS_COMBO_FORMAT_BOOL)
			return obs_data_get_bool(settings, name);
		return QString::fromUtf8(obs_data_get_string(settings, name));
	default:
		return QString::fromUtf8(obs_data_get_string(settings, name));
	}
}

void Regia::sendProps(obs_source_t *src, const QJsonValue &id)
{
	obs_properties_t *props = obs_source_properties(src);
	obs_data_t *settings = obs_source_get_settings(src);
	QJsonArray list;
	if (props) {
		// Fa scattare i controlli di OBS che mostrano/nascondono campi (es. metodo di cattura)
		obs_properties_apply_settings(props, settings);
		for (obs_property_t *p = obs_properties_first(props); p; obs_property_next(&p)) {
			if (!obs_property_visible(p))
				continue;
			enum obs_property_type type = obs_property_get_type(p);
			const char *name = obs_property_name(p);
			QJsonObject o;
			o["name"] = QString::fromUtf8(name);
			o["label"] =
				QString::fromUtf8(obs_property_description(p) ? obs_property_description(p) : name);
			o["enabled"] = obs_property_enabled(p);
			enum obs_combo_format fmt = OBS_COMBO_FORMAT_INVALID;
			bool info = false;
			switch (type) {
			case OBS_PROPERTY_BOOL:
				o["type"] = "bool";
				break;
			case OBS_PROPERTY_INT:
				o["type"] = "int";
				o["min"] = obs_property_int_min(p);
				o["max"] = obs_property_int_max(p);
				o["step"] = obs_property_int_step(p);
				break;
			case OBS_PROPERTY_FLOAT:
				o["type"] = "float";
				o["min"] = obs_property_float_min(p);
				o["max"] = obs_property_float_max(p);
				o["step"] = obs_property_float_step(p);
				break;
			case OBS_PROPERTY_TEXT:
				if (obs_property_text_type(p) == OBS_TEXT_INFO) {
					o["type"] = "info";
					info = true;
				} else if (obs_property_text_type(p) == OBS_TEXT_PASSWORD) {
					continue; // le password non escono dal PC
				} else {
					o["type"] = "text";
				}
				break;
			case OBS_PROPERTY_LIST: {
				o["type"] = "list";
				fmt = obs_property_list_format(p);
				o["format"] = fmt == OBS_COMBO_FORMAT_INT     ? "int"
					      : fmt == OBS_COMBO_FORMAT_FLOAT ? "float"
					      : fmt == OBS_COMBO_FORMAT_BOOL  ? "bool"
									      : "string";
				QJsonArray items;
				size_t n = obs_property_list_item_count(p);
				for (size_t i = 0; i < n; i++) {
					if (obs_property_list_item_disabled(p, i))
						continue;
					QJsonObject it;
					const char *iname = obs_property_list_item_name(p, i);
					it["label"] = QString::fromUtf8(iname ? iname : "");
					if (fmt == OBS_COMBO_FORMAT_INT)
						it["value"] = (double)obs_property_list_item_int(p, i);
					else if (fmt == OBS_COMBO_FORMAT_FLOAT)
						it["value"] = obs_property_list_item_float(p, i);
					else if (fmt == OBS_COMBO_FORMAT_BOOL)
						it["value"] = obs_property_list_item_bool(p, i);
					else {
						const char *v = obs_property_list_item_string(p, i);
						it["value"] = QString::fromUtf8(v ? v : "");
					}
					items.append(it);
				}
				o["items"] = items;
				break;
			}
			default:
				continue; // percorsi, colori, caratteri, pulsanti…: si cambiano dal PC
			}
			if (!info)
				o["value"] = dataValue(settings, name, type, fmt);
			list.append(o);
		}
		obs_properties_destroy(props);
	}
	obs_data_release(settings);

	QJsonObject r;
	r["t"] = "props";
	r["id"] = id;
	r["source"] = sourceName(src);
	r["list"] = list;
	post(r);
}

void Regia::applyProp(obs_source_t *src, const QJsonObject &m)
{
	QByteArray name = m.value("name").toString().toUtf8();
	QJsonValue v = m.value("value");
	QString type = m.value("type").toString();
	QString fmt = m.value("format").toString();
	if (name.isEmpty())
		return;
	obs_data_t *data = obs_data_create();
	if (type == "bool" || (type == "list" && fmt == "bool"))
		obs_data_set_bool(data, name.constData(), v.toBool());
	else if (type == "int" || (type == "list" && fmt == "int"))
		obs_data_set_int(data, name.constData(), (long long)v.toDouble());
	else if (type == "float" || (type == "list" && fmt == "float"))
		obs_data_set_double(data, name.constData(), v.toDouble());
	else
		obs_data_set_string(data, name.constData(), v.toString().toUtf8().constData());
	obs_source_update(src, data);
	obs_data_release(data);
	obs_log(LOG_INFO, "regia: proprietà %s cambiata", name.constData());
}

// ---- anteprima per il telefono e il browser: un'immagine dell'uscita di OBS, solo mentre qualcuno la guarda
// (la chiede di continuo; se smette, dopo qualche secondo si ferma). La misura la sceglie chi guarda
// (dalla rotellina della regia nel browser): si usa la più grande chiesta negli ultimi secondi.
namespace {
std::atomic<qint64> previewUntil{0};
std::atomic<qint64> previewLast{0};
std::atomic<bool> previewBusy{false};
bool previewOn = false;
video_scale_info previewInfo{};
std::atomic<int> previewInterval{80};
std::atomic<int> previewQuality{50};
int wantW = 448;
qint64 wantUntil = 0;
QTimer *previewTimer = nullptr;

qint64 msNow()
{
	return (qint64)(os_gettime_ns() / 1000000);
}

// Immagine per chi guarda: il JPG si prepara e parte nel thread della posta; finché non è partita non se ne fa
// un'altra (così con la rete lenta calano le immagini al secondo, non si accumula ritardo)
void postImage(int kind, const char *tag, const QImage &img, int quality, std::atomic<bool> &busy)
{
	OutMsg m;
	m.kind = kind;
	m.binary = true;
	m.make = [img, quality, tag]() {
		QByteArray jpg(tag);
		QBuffer buf(&jpg);
		buf.open(QIODevice::WriteOnly | QIODevice::Append);
		img.save(&buf, "JPG", quality);
		return std::string(jpg.constData(), (size_t)jpg.size());
	};
	m.done = [&busy]() { busy = false; };
	post(std::move(m));
}

void previewFrame(void *, struct video_data *frame)
{
	qint64 now = msNow();
	if (now > previewUntil.load() || now - previewLast.load() < previewInterval.load() || previewBusy.load())
		return;
	previewLast = now;
	previewBusy = true;
	QImage img(frame->data[0], (int)previewInfo.width, (int)previewInfo.height, (int)frame->linesize[0],
		   QImage::Format_RGBA8888);
	QImage copy = img.convertToFormat(QImage::Format_RGB888); // copia: il fotogramma non resta valido
	postImage(2, "PBTH", copy, previewQuality.load(), previewBusy); // binario: niente base64 né JSON da leggere
}

void previewStop()
{
	if (previewOn)
		obs_remove_raw_video_callback(previewFrame, nullptr);
	previewOn = false;
}

void previewRequest(int w)
{
	static const int sizes[] = {448, 640, 960, 1280, 1920};
	int pick = 448;
	for (int s : sizes)
		if (w >= s)
			pick = s;
	qint64 now = msNow();
	if (pick >= wantW || now > wantUntil) {
		wantW = pick;
		wantUntil = now + 9000;
	}
	previewUntil = now + 9000;
	obs_video_info ovi;
	if (!obs_get_video_info(&ovi) || !ovi.base_width || !ovi.base_height)
		return;
	uint32_t width = std::min<uint32_t>((uint32_t)wantW, ovi.base_width) & ~1u;
	if (previewOn && previewInfo.width == width)
		return;
	previewStop();
	previewInfo = {};
	previewInfo.format = VIDEO_FORMAT_RGBA;
	previewInfo.width = width;
	previewInfo.height = std::max<uint32_t>(2, (uint32_t)((double)width * ovi.base_height / ovi.base_width) & ~1u);
	previewInfo.range = VIDEO_RANGE_FULL;
	previewInfo.colorspace = VIDEO_CS_DEFAULT;
	// più grande = meno immagini al secondo (la connessione del PC non deve soffrire)
	previewInterval = width <= 640 ? 80 : width <= 960 ? 120 : width <= 1280 ? 180 : 250;
	previewQuality = width <= 640 ? 50 : 72;
	obs_add_raw_video_callback(&previewInfo, previewFrame, nullptr);
	previewOn = true;
	// quando nessuno la guarda più, si toglie (niente lavoro inutile per il PC)
	if (!previewTimer) {
		previewTimer = new QTimer(qApp);
		QObject::connect(previewTimer, &QTimer::timeout, []() {
			if (previewOn && msNow() > previewUntil.load())
				previewStop();
		});
		previewTimer->start(2000);
	}
}
} // namespace

// --- modalità studio: la scena «prossima» si disegna in piccolo e va alla regia come immagine «PBTP»
static std::mutex studioMx;
static obs_weak_source_t *studioScene = nullptr; // scena in anteprima (aggiornata dal thread dell'interfaccia)
static gs_texrender_t *studioTr = nullptr;
static gs_stagesurf_t *studioStage = nullptr;
static uint32_t studioW = 0, studioH = 0;
static bool studioStaged = false;
static qint64 studioLast = 0;
static std::atomic<bool> studioBusy{false};

static void studioSetScene(obs_source_t *scene)
{
	std::lock_guard<std::mutex> l(studioMx);
	if (scene && studioScene && obs_weak_source_references_source(studioScene, scene))
		return;
	obs_weak_source_release(studioScene);
	studioScene = scene ? obs_source_get_weak_source(scene) : nullptr;
}

// in chiusura, quando OBS non chiama più studioRendered
static void studioFree()
{
	if (!studioTr && !studioStage)
		return;
	obs_enter_graphics();
	gs_texrender_destroy(studioTr);
	gs_stagesurface_destroy(studioStage);
	obs_leave_graphics();
	studioTr = nullptr;
	studioStage = nullptr;
	studioStaged = false;
}

// thread grafico, dopo ogni fotogramma di OBS: solo in modalità studio e mentre qualcuno guarda la regia
static void studioRendered(void *)
{
	if (studioStaged) {
		studioStaged = false;
		uint8_t *data = nullptr;
		uint32_t ls = 0;
		if (!studioBusy.load() && gs_stagesurface_map(studioStage, &data, &ls)) {
			QImage img((int)studioW, (int)studioH, QImage::Format_RGB888);
			for (uint32_t y = 0; y < studioH; y++) {
				const uint8_t *src = data + (size_t)y * ls;
				uchar *dst = img.scanLine((int)y);
				for (uint32_t x = 0; x < studioW; x++) {
					dst[x * 3] = src[x * 4];
					dst[x * 3 + 1] = src[x * 4 + 1];
					dst[x * 3 + 2] = src[x * 4 + 2];
				}
			}
			gs_stagesurface_unmap(studioStage);
			studioBusy = true;
			postImage(3, "PBTP", img, previewQuality.load(), studioBusy);
		}
	}
	qint64 now = msNow();
	if (!studioOn.load() || now > previewUntil.load() || now - studioLast < previewInterval.load())
		return;
	obs_source_t *sc = nullptr;
	{
		std::lock_guard<std::mutex> l(studioMx);
		sc = studioScene ? obs_weak_source_get_source(studioScene) : nullptr;
	}
	if (!sc)
		return;
	studioLast = now;
	obs_video_info ovi;
	if (obs_get_video_info(&ovi) && ovi.base_width && ovi.base_height) {
		uint32_t w = std::min<uint32_t>(previewInfo.width ? previewInfo.width : 448, ovi.base_width) & ~1u;
		uint32_t h = std::max<uint32_t>(2, (uint32_t)((double)w * ovi.base_height / ovi.base_width) & ~1u);
		if (!studioTr)
			studioTr = gs_texrender_create(GS_RGBA, GS_ZS_NONE);
		gs_texrender_reset(studioTr);
		if (gs_texrender_begin_with_color_space(studioTr, w, h, GS_CS_SRGB)) {
			struct vec4 clear;
			vec4_set(&clear, 0.0f, 0.0f, 0.0f, 1.0f);
			gs_clear(GS_CLEAR_COLOR, &clear, 0.0f, 0);
			gs_ortho(0.0f, (float)ovi.base_width, 0.0f, (float)ovi.base_height, -100.0f, 100.0f);
			gs_blend_state_push();
			gs_reset_blend_state();
			obs_source_video_render(sc);
			gs_blend_state_pop();
			gs_texrender_end(studioTr);
			if (!studioStage || studioW != w || studioH != h) {
				if (studioStage)
					gs_stagesurface_destroy(studioStage);
				studioStage = gs_stagesurface_create(w, h, GS_RGBA);
				studioW = w;
				studioH = h;
			}
			gs_stage_texture(studioStage, gs_texrender_get_texture(studioTr));
			studioStaged = true;
		}
	}
	obs_source_release(sc);
}

void Regia::runCommand(const QString &json)
{
	QJsonObject m = QJsonDocument::fromJson(json.toUtf8()).object();
	QString t = m.value("t").toString();
	if (t == "viewers") {
		int n = m.value("n").toInt();
		int before = d ? d->viewers.exchange(n) : 0;
		if (n > 0 && before <= 0)
			publish(true);
		return;
	}
	// Interfono: voce del regista per questo PC (solo se l'uscita scelta non va in diretta)
	if (t == "ic") {
		intercom::play(QByteArray::fromBase64(m.value("pcm").toString().toLatin1()));
		if (!m.value("pcm").toString().isEmpty())
			Assistant::instance().toast(TR("🎧 %1 ti parla").arg(m.value("from").toString()));
		return;
	}
	if (t == "ic_devices") {
		// i telefoni con l'app aperta: a loro si può passare la diretta da «Interrompi diretta»
		QList<QPair<QString, QString>> list;
		for (const QJsonValue &v : m.value("list").toArray()) {
			QJsonObject o = v.toObject();
			if (o.value("kind").toString() == "pronto")
				list.append({o.value("id").toString(), o.value("label").toString()});
		}
		if (list != phoneList) {
			phoneList = list;
			emit phonesChanged();
		}
		return;
	}
	if (t == "take_live_result") {
		emit phoneResult(m.value("ok").toBool(), m.value("error").toString());
		return;
	}
	if (t == "need_state") {
		d->musicArtKey = 0; // un telefono nuovo: si rimanda anche la copertina
		publish(true);
		return;
	}
	if (t == "preview") {
		previewRequest(m.value("w").toInt(448));
		return;
	}
	if (t == "pcs") {
		QStringList list;
		for (const QJsonValue &v : m.value("list").toArray())
			if (v.toString() != pcName())
				list << v.toString();
		pcList = list;
		emit pcsChanged();
		return;
	}
	if (t == "handoff_pc_result" && (passing || m.value("done").toBool())) {
		// passaggio senza stacchi: l'altro PC è in onda da qualche secondo (o non ce l'ha fatta)
		passing = false;
		const bool done = m.value("ok").toBool();
		const QString err = m.value("error").toString();
		obs_log(LOG_INFO, "passaggio all'altro PC: %s", done ? "è in onda, questo si ferma" : err.toUtf8().constData());
		if (done && handoff::liveViaVps())
			obs_frontend_streaming_stop();
		if (done)
			Assistant::instance().toast(TR("Fatto: la diretta è passata all'altro PC."));
		emit passResult(done, err);
		return;
	}
	if (t == "handoff_pc_result") {
		emit passResult(m.value("ok").toBool(), m.value("error").toString());
		return;
	}
	if (t != "cmd")
		return;

	QString cmd = m.value("cmd").toString();
	bool ok = true;
	QString error;

	auto byName = [](const QString &name) {
		return obs_get_source_by_name(name.toUtf8().constData());
	};

	if (cmd == "transition") {
		// modalità studio: la scena «prossima» va in onda con la transizione scelta in OBS
		if (obs_frontend_preview_program_mode_active())
			obs_frontend_preview_program_trigger_transition();
		else
			ok = false, error = "la modalità studio è spenta";
		publish(true);
	} else if (cmd == "scene") {
		obs_source_t *s = byName(m.value("name").toString());
		if (s && obs_source_is_scene(s) && m.value("preview").toBool() && obs_frontend_preview_program_mode_active())
			obs_frontend_set_current_preview_scene(s);
		else if (s && obs_source_is_scene(s))
			obs_frontend_set_current_scene(s);
		else
			ok = false, error = "scena non trovata";
		obs_source_release(s);
	} else if (cmd == "mute") {
		obs_source_t *s = byName(m.value("source").toString());
		if (s)
			obs_source_set_muted(s, m.value("muted").toBool());
		else
			ok = false, error = "fonte non trovata";
		obs_source_release(s);
	} else if (cmd == "volume") {
		obs_source_t *s = byName(m.value("source").toString());
		if (s)
			obs_source_set_volume(s, db_to_mul((float)m.value("db").toDouble()));
		else
			ok = false, error = "fonte non trovata";
		obs_source_release(s);
	} else if (cmd == "item") {
		obs_source_t *s = byName(m.value("scene").toString());
		obs_scene_t *scene = s ? obs_scene_from_source(s) : nullptr;
		obs_sceneitem_t *item = findItem(scene, m);
		if (item)
			obs_sceneitem_set_visible(item, m.value("visible").toBool());
		else
			ok = false, error = "fonte non trovata";
		obs_source_release(s);
	} else if (cmd == "lock") {
		obs_source_t *s = byName(m.value("scene").toString());
		obs_sceneitem_t *item = findItem(s ? obs_scene_from_source(s) : nullptr, m);
		if (item) {
			obs_sceneitem_set_locked(item, m.value("locked").toBool());
			publish(true);
		} else
			ok = false, error = "fonte non trovata";
		obs_source_release(s);
	} else if (cmd == "move" || cmd == "scale" || cmd == "center") {
		// Posizioni: sposta (dx, dy in pixel della tela), ingrandisce/rimpicciolisce dal centro, mette al centro
		obs_source_t *s = byName(m.value("scene").toString());
		obs_scene_t *scene = s ? obs_scene_from_source(s) : nullptr;
		obs_sceneitem_t *item = findItem(scene, m);
		if (!item) {
			ok = false, error = "fonte non trovata";
		} else if (obs_sceneitem_locked(item)) {
			ok = false, error = "la fonte ha il lucchetto: tienila premuta in Posizioni per sbloccarla";
		} else {
			vec2 pos;
			obs_sceneitem_get_pos(item, &pos);
			if (cmd == "move") {
				pos.x += (float)m.value("dx").toDouble();
				pos.y += (float)m.value("dy").toDouble();
				obs_sceneitem_set_pos(item, &pos);
			} else {
				QJsonArray b0 = boxOf(item);
				if (cmd == "scale") {
					float f = (float)m.value("factor").toDouble(1.0);
					if (obs_sceneitem_get_bounds_type(item) != OBS_BOUNDS_NONE) {
						vec2 bd;
						obs_sceneitem_get_bounds(item, &bd);
						bd.x *= f;
						bd.y *= f;
						obs_sceneitem_set_bounds(item, &bd);
					} else {
						vec2 sc;
						obs_sceneitem_get_scale(item, &sc);
						sc.x *= f;
						sc.y *= f;
						obs_sceneitem_set_scale(item, &sc);
					}
					obs_sceneitem_force_update_transform(item);
				}
				QJsonArray b1 = boxOf(item);
				obs_video_info ovi;
				obs_get_video_info(&ovi);
				// centro di prima (per la grandezza) o centro della tela (per «al centro»)
				double wantX = cmd == "scale" ? b0[0].toDouble() + b0[2].toDouble() / 2 : ovi.base_width / 2.0;
				double wantY = cmd == "scale" ? b0[1].toDouble() + b0[3].toDouble() / 2 : ovi.base_height / 2.0;
				QString axis = m.value("axis").toString(); // "x", "y" o vuoto (tutti e due)
				if (cmd == "scale" || axis != "y")
					pos.x += (float)(wantX - (b1[0].toDouble() + b1[2].toDouble() / 2));
				if (cmd == "scale" || axis != "x")
					pos.y += (float)(wantY - (b1[1].toDouble() + b1[3].toDouble() / 2));
				obs_sceneitem_set_pos(item, &pos);
			}
			publish(true);
		}
		obs_source_release(s);
	} else if (cmd == "props" || cmd == "setprop") {
		obs_source_t *src = byName(m.value("source").toString());
		if (!src) {
			ok = false, error = "fonte non trovata";
		} else {
			if (cmd == "setprop")
				applyProp(src, m);
			sendProps(src, m.value("id"));
		}
		obs_source_release(src);
	} else if (cmd == "stream") {
		bool on = m.value("on").toBool();
		if (on && !obs_frontend_streaming_active())
			obs_frontend_streaming_start();
		else if (!on && obs_frontend_streaming_active())
			obs_frontend_streaming_stop();
	} else if (cmd == "handoff_to_pc") {
		ok = handoff::toPc(&error, m.value("id").toString().startsWith("pc-")); // «pc-»: arriva da un altro PC
	} else if (cmd == "pc_take_vps") {
		const QString from = m.value("by").toString();
		handoff::takeFromPc(from, m.value("slot").toString() == "pcb" ? "pcb" : "pc", [this, from](bool on, const QString &err) {
			sendRaw(QJsonObject{{"t", "handoff_pc_done"}, {"to", from}, {"ok", on}, {"error", err}});
			Assistant::instance().toast(on ? TR("La diretta è passata a questo PC: sei in onda.")
						       : TR("La diretta resta a «%1»: %2").arg(from, err));
		});
		return;
	} else if (cmd == "handoff_to_phone") {
		ok = handoff::toPhone(&error);
	} else if (cmd == "handoff_to_pc_vps") {
		// la diretta del telefono passa dalla VPS: OBS manda lì e la VPS cambia sorgente senza buchi.
		// I dati della VPS arrivano dalla rete: si risponde dopo.
		QJsonValue id = m.value("id");
		std::thread([id]() {
			QJsonObject r{{"t", "result"}, {"id", id}, {"ok", false}};
			QString terr;
			QString token = Auth::instance().accessToken(terr);
			HttpResponse res;
			if (!token.isEmpty())
				res = http_request("GET", std::string(PRIMECAST_FILES_URL) + "/v1/irl",
						   {{"Authorization", "Bearer " + token.toStdString()}}, "");
			QJsonObject o = res.ok() ? QJsonDocument::fromJson(QByteArray::fromStdString(res.body)).object() : QJsonObject();
			if (!o.value("ready").toBool()) {
				r["error"] = TR("VPS non pronta");
			} else {
				QString url = QString("srt://%1:%2?streamid=publish:pc/%3&passphrase=%4&pbkeylen=16&latency=800000")
						      .arg(o.value("host").toString())
						      .arg(o.value("srt_port").toInt(9001))
						      .arg(o.value("key").toString())
						      .arg(QString::fromUtf8(QUrl::toPercentEncoding(o.value("pass").toString())));
				bool done = false;
				QString err;
				QMetaObject::invokeMethod(
					qApp, [&]() { done = handoff::toPcVps(url, &err); }, Qt::BlockingQueuedConnection);
				// si risponde quando OBS è davvero in onda (il telefono esce solo dopo)
				for (int i = 0; done && i < 32; i++) {
					bool on = false;
					QMetaObject::invokeMethod(
						qApp, [&]() { on = obs_frontend_streaming_active(); }, Qt::BlockingQueuedConnection);
					if (on)
						break;
					if (i == 31) {
						done = false;
						err = TR("OBS non è partito in tempo");
					}
					std::this_thread::sleep_for(std::chrono::milliseconds(250));
				}
				r["ok"] = done;
				if (!done)
					r["error"] = err;
			}
			post(r);
		}).detach();
		return;
	} else if (cmd == "channel_get" || cmd == "channel_set" || cmd == "chat_send" || cmd == "chat_mod") {
		// Twitch passa dalla rete: si risponde dopo, da un thread
		QJsonValue id = m.value("id");
		std::thread([cmd, m, id]() {
			QJsonObject r{{"t", "result"}, {"id", id}, {"ok", true}};
			Twitch &tw = Twitch::instance();
			if (!tw.linked()) {
				r["ok"] = false;
				r["error"] = TR("OBS non è collegato a Twitch");
			} else if (cmd == "channel_get") {
				Twitch::Channel c = tw.channel();
				r["ok"] = c.ok;
				r["title"] = c.title;
				r["game"] = c.gameName;
			} else if (cmd == "channel_set") {
				QString title = m.value("title").toString(), game = m.value("game").toString();
				bool ok = true;
				if (!title.isEmpty())
					ok = tw.setTitle(title);
				if (ok && !game.isEmpty()) {
					Twitch::Category cat = tw.search(game);
					ok = !cat.id.isEmpty() && tw.setCategory(cat.id);
					if (!ok)
						r["error"] = TR("categoria non trovata");
				}
				r["ok"] = ok;
				r["channelSaved"] = ok;
				if (!ok && !r.contains("error"))
					r["error"] = TR("Twitch non ha accettato la modifica");
			} else if (cmd == "chat_mod") {
				// Tasti da moderatore della chat nella regia: sospendi, banna, togli ban
				QString me = tw.broadcasterId();
				QString login = m.value("login").toString().trimmed().toLower();
				if (login.startsWith('@'))
					login.remove(0, 1);
				QString action = m.value("action").toString();
				QJsonObject u;
				bool ok = !me.isEmpty() && !login.isEmpty() &&
					  tw.helix("GET", "users?login=" + QString::fromUtf8(QUrl::toPercentEncoding(login)), {}, &u);
				QJsonObject user = u.value("data").toArray().first().toObject();
				QString uid = user.value("id").toString(), name = user.value("display_name").toString(login);
				if (!ok || uid.isEmpty()) {
					r["ok"] = false;
					r["error"] = TR("utente non trovato: ") + login;
				} else {
					QString q = "moderation/bans?broadcaster_id=" + me + "&moderator_id=" + me;
					QJsonObject out;
					QString done;
					if (action == "unban") {
						ok = tw.helix("DELETE", q + "&user_id=" + uid, {}, &out);
						done = name + TR(" non è più sospeso o bannato");
					} else if (action == "ban") {
						ok = tw.helix("POST", q, QJsonObject{{"data", QJsonObject{{"user_id", uid}}}}, &out);
						done = name + QString::fromUtf8(" bannato");
					} else {
						int secs = std::clamp(m.value("seconds").toInt(600), 1, 1209600);
						ok = tw.helix("POST", q,
							      QJsonObject{{"data", QJsonObject{{"user_id", uid}, {"duration", secs}}}}, &out);
						done = name + TR(" sospeso per ") +
						       (secs % 60 == 0 ? QString::number(secs / 60) + " min" : QString::number(secs) + " s");
					}
					r["ok"] = ok;
					if (ok)
						r["chatMod"] = done;
					else
						r["error"] = out.value("message").toString(TR("Twitch ha rifiutato il comando"));
				}
			} else {
				QString bid = tw.broadcasterId();
				QJsonObject out;
				// (il percorso va senza «/» davanti: con la barra Twitch rispondeva «non trovato»)
				bool ok = tw.helix("POST", "chat/messages",
						   QJsonObject{{"broadcaster_id", bid}, {"sender_id", bid}, {"message", m.value("text").toString()}},
						   &out);
				QJsonObject sent = out.value("data").toArray().first().toObject();
				if (ok && sent.contains("is_sent") && !sent.value("is_sent").toBool()) {
					ok = false;
					r["error"] = TR("Twitch l'ha bloccato: ") +
						     sent.value("drop_reason").toObject().value("message").toString();
				}
				r["ok"] = ok;
				r["chatSent"] = ok;
				if (!ok && !r.contains("error"))
					r["error"] = out.value("message").toString(TR("messaggio non inviato"));
			}
			post(r);
		}).detach();
		return;
	} else if (cmd == "assistant_ask") {
		ClaudeDock::window(nullptr); // la crea se non esiste
		if (ClaudeDock *a = ClaudeDock::instance())
			a->ask(m.value("text").toString());
		else
			ok = false, error = "assistente non disponibile";
	} else if (cmd == "ic_output") {
		// uscita dell'interfono scelta dalla regia (telefono o browser)
		QString e;
		if (!intercom::choose(m.value("id").toString(), e))
			ok = false, error = e;
		announceIntercom(true);
		publish(true);
	} else if (cmd == "emergency") {
		extras::emergency(m.value("on").toBool());
	} else if (cmd == "precheck") {
		// risultato al telefono che l'ha chiesto, come per l'assistente
		QJsonArray items = precheck::run();
		sendRaw(QJsonObject{{"t", "result"}, {"id", m.value("id")}, {"ok", true}, {"precheck", items}});
		return;
	} else if (cmd == "mic_main") {
		extras::muteMainMic(m.value("muted").toBool());
	} else if (cmd == "backup_cam") {
		extras::backupCam(m.value("on").toBool());
	} else if (cmd == "obs_action") {
		QString a = m.value("action").toString();
		if (a == "studio_on" || a == "studio_off")
			obs_frontend_set_preview_program_mode(a == "studio_on");
		else if (a == "screenshot")
			obs_frontend_take_screenshot();
		else if (a == "vcam_on")
			obs_frontend_start_virtualcam();
		else if (a == "vcam_off")
			obs_frontend_stop_virtualcam();
		else
			ok = false, error = "azione sconosciuta";
	} else if (cmd == "timer") {
		Marathon &mt = Marathon::instance();
		QString a = m.value("action").toString();
		double sec = m.value("seconds").toDouble();
		if (a == "add")
			mt.addSeconds(sec, "telefono");
		else if (a == "pause")
			mt.pause(true);
		else if (a == "resume")
			mt.pause(false);
		else if (a == "start" && sec > 0)
			mt.begin(sec);
		else if (a == "add_source")
			mt.addSource(m.value("what").toString());
		else
			ok = false, error = "azione sconosciuta";
	} else if (cmd.startsWith("music_")) {
		// Comandi al lettore: in un thread a parte (un lettore bloccato non deve fermare OBS)
		std::string action = cmd.mid(6).toStdString();
		double value = m.value("value").toDouble();
		std::string player = m.value("player").toString().toStdString();
		QJsonValue id = m.value("id");
		std::thread([this, action, value, player, id, cmd]() {
			std::string err;
			bool good = music::command(action, value, player, err);
			obs_log(LOG_INFO, "regia: comando %s %s", cmd.toUtf8().constData(), good ? "eseguito" : "non riuscito");
			QJsonObject r{{"t", "result"}, {"id", id}, {"ok", good}};
			if (!good)
				r["error"] = QString::fromStdString(err);
			{
				post(r);
			}
			std::this_thread::sleep_for(std::chrono::milliseconds(350)); // il lettore aggiorna titolo e stato
			QMetaObject::invokeMethod(this, [this]() { publish(true); });
		}).detach();
		return;
	} else if (cmd == "record") {
		bool on = m.value("on").toBool();
		if (on && !obs_frontend_recording_active())
			obs_frontend_recording_start();
		else if (!on && obs_frontend_recording_active())
			obs_frontend_recording_stop();
	} else {
		ok = false;
		error = "comando sconosciuto";
	}

	obs_log(LOG_INFO, "regia: comando %s %s", cmd.toUtf8().constData(), ok ? "eseguito" : "non riuscito");

	QJsonObject r;
	r["t"] = "result";
	r["id"] = m.value("id");
	r["ok"] = ok;
	if (!ok)
		r["error"] = error;
	{
		post(r);
	}
	publish(true);
}

// --- passaggio tra PC dello stesso account ---------------------------------------------------------

QString Regia::pcName() const
{
	QString n = QSysInfo::machineHostName();
	return n.isEmpty() ? QStringLiteral("PC") : n;
}

QStringList Regia::otherPcs() const
{
	return pcList;
}

QList<QPair<QString, QString>> Regia::readyPhones() const
{
	return connected() ? phoneList : QList<QPair<QString, QString>>();
}

void Regia::passToPhone(const QString &id)
{
	sendRaw(QJsonObject{{"t", "take_live"}, {"to", id}});
}

// Dice alla stanza se questo PC può ascoltare l'interfono in privato (e perché no); si ricontrolla
// ogni 10 secondi perché le fonti audio di OBS possono cambiare.
void Regia::announceIntercom(bool force)
{
	static QString last = "?";
	QString why;
	bool ok = intercom::canHear(why);
	QString now = ok ? QString() : why;
	if (!force && now == last)
		return;
	last = now;
	sendRaw(QJsonObject{{"t", "ic_ready"}, {"canHear", ok}, {"why", why}});
}

void Regia::sendRaw(const QJsonObject &o)
{
	post(o);
}

void Regia::passToPc(const QString &pc)
{
	// La diretta passa dal nostro server: prima va in onda l'altro PC, poi si ferma questo (niente stacco)
	if (handoff::liveViaVps()) {
		if (passing)
			return;
		passing = true;
		const int turn = ++passTurn;
		// 10 secondi per prepararsi + il collegamento: oltre, l'altro PC non ha risposto
		QTimer::singleShot(45000, this, [this, turn]() {
			if (!passing || turn != passTurn)
				return;
			passing = false;
			emit passResult(false, TR("l'altro PC non risponde (il plugin lì è aggiornato?)"));
		});
		std::thread([this, pc]() {
			QString terr;
			QString token = Auth::instance().accessToken(terr);
			HttpResponse res;
			if (!token.isEmpty())
				res = http_request("GET", std::string(PRIMECAST_FILES_URL) + "/v1/irl?pc2=1",
						   {{"Authorization", "Bearer " + token.toStdString()}}, "");
			const QJsonObject o = res.ok() ? QJsonDocument::fromJson(QByteArray::fromStdString(res.body)).object() : QJsonObject();
			const bool can = o.value("pc2").toBool();
			QMetaObject::invokeMethod(this, [this, pc, can]() {
				if (!passing)
					return;
				if (can) {
					sendRaw(QJsonObject{{"t", "handoff_pc"}, {"to", pc}, {"via", "vps"}, {"slot", handoff::otherSlot()}});
					return;
				}
				passing = false; // la VPS non è ancora aggiornata: si passa come prima, con la maschera
				obs_log(LOG_INFO, "passaggio all'altro PC: la VPS non lo sa fare senza stacchi, uso la maschera");
				passToPcMask(pc);
			});
		}).detach();
		return;
	}
	passToPcMask(pc);
}

void Regia::passToPcMask(const QString &pc)
{
	// Come col telefono: maschera, poi la diretta di questo PC si chiude e l'altro parte sulla maschera
	QString err;
	if (obs_frontend_streaming_active() && !handoff::toPhone(&err)) {
		emit passResult(false, err);
		return;
	}
	QTimer::singleShot(obs_frontend_streaming_active() ? 3000 : 0, this,
			   [this, pc]() { sendRaw(QJsonObject{{"t", "handoff_pc"}, {"to", pc}}); });
}
