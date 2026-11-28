#include "regia.hpp"
#include "auth.hpp"
#include "assistant.hpp"
#include "config.hpp"

#include <obs-frontend-api.h>
#include <obs-module.h>
#include <plugin-support.h>
#include <util/platform.h>
#include <media-io/audio-math.h>

#include <QApplication>
#include <QDir>
#include <QFile>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QMetaObject>
#include <QTimer>

#include <atomic>
#include <condition_variable>
#include <deque>
#include <mutex>
#include <string>
#include <thread>
#include <vector>
#include <algorithm>

#ifdef _WIN32
#include <windows.h>
#include <winhttp.h>
#endif

// ------------------------------------------------------------------------------------------------
// Collegamento WebSocket (WinHTTP, incluso in Windows: nessuna libreria in più)

namespace {

std::wstring widen(const std::string &s)
{
#ifdef _WIN32
	int n = MultiByteToWideChar(CP_UTF8, 0, s.c_str(), (int)s.size(), nullptr, 0);
	std::wstring out(n, L'\0');
	MultiByteToWideChar(CP_UTF8, 0, s.c_str(), (int)s.size(), out.data(), n);
	return out;
#else
	return std::wstring(s.begin(), s.end());
#endif
}

#ifdef _WIN32
// Tutte le maniglie si possono chiudere da un altro thread (abort): le chiamate bloccanti in corso
// vengono annullate subito, così OBS non resta mai appeso in chiusura.
class WebSocket {
public:
	~WebSocket() { close(); }

	bool open(const std::string &url, const std::string &authorization, std::string &error)
	{
		std::wstring wurl = widen(url);
		URL_COMPONENTS uc{};
		uc.dwStructSize = sizeof(uc);
		uc.dwHostNameLength = (DWORD)-1;
		uc.dwUrlPathLength = (DWORD)-1;
		uc.dwExtraInfoLength = (DWORD)-1;
		if (!WinHttpCrackUrl(wurl.c_str(), 0, 0, &uc)) {
			error = "indirizzo non valido";
			return false;
		}
		std::wstring host(uc.lpszHostName, uc.dwHostNameLength);
		std::wstring path(uc.lpszUrlPath, uc.dwUrlPathLength);
		if (uc.lpszExtraInfo)
			path.append(uc.lpszExtraInfo, uc.dwExtraInfoLength);

		HINTERNET ses = WinHttpOpen(L"PrimeBroadcaster/regia", WINHTTP_ACCESS_TYPE_AUTOMATIC_PROXY,
					    WINHTTP_NO_PROXY_NAME, WINHTTP_NO_PROXY_BYPASS, 0);
		if (!ses)
			ses = WinHttpOpen(L"PrimeBroadcaster/regia", WINHTTP_ACCESS_TYPE_DEFAULT_PROXY,
					  WINHTTP_NO_PROXY_NAME, WINHTTP_NO_PROXY_BYPASS, 0);
		if (!ses) {
			error = "WinHTTP non disponibile";
			return false;
		}
		// Ricezione senza limite (la stanza può restare zitta a lungo); il resto al massimo 8 s.
		WinHttpSetTimeouts(ses, 8000, 8000, 8000, 0);
		if (!keep(session, ses)) {
			error = "annullato";
			return false;
		}
		HINTERNET con = WinHttpConnect(ses, host.c_str(), uc.nPort, 0);
		if (!con || !keep(connection, con)) {
			error = "connessione non riuscita";
			return false;
		}
		HINTERNET req = WinHttpOpenRequest(con, L"GET", path.c_str(), nullptr, WINHTTP_NO_REFERER,
						   WINHTTP_DEFAULT_ACCEPT_TYPES,
						   uc.nScheme == INTERNET_SCHEME_HTTPS ? WINHTTP_FLAG_SECURE : 0);
		if (!req || !keep(request, req)) {
			error = "richiesta non creata";
			return false;
		}
		WinHttpSetOption(req, WINHTTP_OPTION_UPGRADE_TO_WEB_SOCKET, nullptr, 0);
		std::wstring headers = L"Authorization: " + widen(authorization) + L"\r\n";
		bool ok = WinHttpSendRequest(req, headers.c_str(), (DWORD)-1L, WINHTTP_NO_REQUEST_DATA, 0, 0, 0) &&
			  WinHttpReceiveResponse(req, nullptr);
		DWORD status = 0;
		DWORD size = sizeof(status);
		if (ok)
			WinHttpQueryHeaders(req, WINHTTP_QUERY_STATUS_CODE | WINHTTP_QUERY_FLAG_NUMBER,
					    WINHTTP_HEADER_NAME_BY_INDEX, &status, &size, WINHTTP_NO_HEADER_INDEX);
		if (!ok || status != 101) {
			error = ok ? "risposta " + std::to_string(status) : "nessuna risposta";
			return false;
		}
		HINTERNET ws = WinHttpWebSocketCompleteUpgrade(req, 0);
		closeOne(request);
		if (!ws || !keep(socket, ws)) {
			error = "WebSocket non riuscito";
			return false;
		}
		return true;
	}

	bool send(const std::string &text)
	{
		std::lock_guard<std::mutex> lock(mutex);
		if (!socket || aborted)
			return false;
		return WinHttpWebSocketSend(socket, WINHTTP_WEB_SOCKET_UTF8_MESSAGE_BUFFER_TYPE, (PVOID)text.data(),
					    (DWORD)text.size()) == NO_ERROR;
	}

	// Bloccante: un messaggio di testo intero. False se il collegamento si è chiuso.
	bool receive(std::string &text)
	{
		text.clear();
		std::vector<char> buf(64 * 1024);
		for (;;) {
			HINTERNET s;
			{
				std::lock_guard<std::mutex> lock(mutex);
				s = socket;
			}
			DWORD read = 0;
			WINHTTP_WEB_SOCKET_BUFFER_TYPE type;
			if (!s || WinHttpWebSocketReceive(s, buf.data(), (DWORD)buf.size(), &read, &type) != NO_ERROR)
				return false;
			if (type == WINHTTP_WEB_SOCKET_CLOSE_BUFFER_TYPE)
				return false;
			text.append(buf.data(), read);
			if (type == WINHTTP_WEB_SOCKET_UTF8_MESSAGE_BUFFER_TYPE ||
			    type == WINHTTP_WEB_SOCKET_BINARY_MESSAGE_BUFFER_TYPE)
				return true;
			if (text.size() > 4 * 1024 * 1024)
				return false;
		}
	}

	void close()
	{
		{
			std::lock_guard<std::mutex> lock(mutex);
			if (socket && !aborted)
				WinHttpWebSocketClose(socket, WINHTTP_WEB_SOCKET_SUCCESS_CLOSE_STATUS, nullptr, 0);
		}
		closeAll();
	}

	// Da un altro thread: annulla subito qualunque chiamata in corso.
	void abort()
	{
		{
			std::lock_guard<std::mutex> lock(mutex);
			aborted = true;
		}
		closeAll();
	}

private:
	bool keep(HINTERNET &slot, HINTERNET h)
	{
		std::lock_guard<std::mutex> lock(mutex);
		if (aborted) {
			WinHttpCloseHandle(h);
			return false;
		}
		slot = h;
		return true;
	}

	void closeOne(HINTERNET &slot)
	{
		std::lock_guard<std::mutex> lock(mutex);
		if (slot) {
			WinHttpCloseHandle(slot);
			slot = nullptr;
		}
	}

	void closeAll()
	{
		closeOne(socket);
		closeOne(request);
		closeOne(connection);
		closeOne(session);
	}

	HINTERNET session = nullptr;
	HINTERNET connection = nullptr;
	HINTERNET request = nullptr;
	HINTERNET socket = nullptr;
	bool aborted = false;
	std::mutex mutex;
};
#else
class WebSocket {
public:
	bool open(const std::string &, const std::string &, std::string &error)
	{
		error = "solo Windows";
		return false;
	}
	bool send(const std::string &) { return false; }
	bool receive(std::string &) { return false; }
	void close() {}
	void abort() {}
};
#endif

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
	std::mutex mutex;
	std::condition_variable cv;
	bool stop = false;
	bool wake = false;
	std::atomic<bool> enabled{true};
	std::atomic<bool> connected{false};
	WebSocket *ws = nullptr; // protetto da mutex

	QTimer *timer = nullptr;
	QString lastState;
	uint64_t lastSent = 0;
	uint64_t streamStart = 0;
	uint64_t recordStart = 0;
};

static RegiaPrivate *d = nullptr;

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
	QFile f(settingsPath());
	if (f.open(QIODevice::WriteOnly | QIODevice::Truncate))
		f.write(QJsonDocument(o).toJson());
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

	// Lo stato si raccoglie nel thread dell'interfaccia (le API di OBS lo vogliono lì)
	d->timer = new QTimer(this);
	connect(d->timer, &QTimer::timeout, this, [this]() { publish(false); });
	d->timer->start(500);

	connect(&Assistant::instance(), &Assistant::alertsChanged, this, [this]() { publish(false); });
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
					  "/v1/regia/connect?role=obs&owner=" + uid.toStdString();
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
			}
			ws.close();
			d->connected = false;
			obs_log(LOG_INFO, "regia: scollegata");
			QMetaObject::invokeMethod(this, [this]() { emit statusChanged(); });

			std::unique_lock<std::mutex> lock(d->mutex);
			d->cv.wait_for(lock, std::chrono::seconds(2), [] { return d->stop; });
		}
	});
}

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
	if (d->thread.joinable())
		d->thread.join();
	delete d->timer;
	delete d;
	d = nullptr;
}

void Regia::unload()
{
	shutdown();
	obs_frontend_remove_event_callback(frontendEvent, nullptr);
}

// ------------------------------------------------------------------------------------------------
// Stato di OBS per i telefoni

static bool collectAudio(void *param, obs_source_t *src)
{
	auto *arr = static_cast<QJsonArray *>(param);
	uint32_t flags = obs_source_get_output_flags(src);
	if (!(flags & OBS_SOURCE_AUDIO) || !obs_source_active(src))
		return true;
	QJsonObject a;
	a["name"] = sourceName(src);
	a["muted"] = obs_source_muted(src);
	float mul = obs_source_get_volume(src);
	a["db"] = mul > 0 ? (double)mul_to_db(mul) : -100.0;
	arr->append(a);
	return true;
}

static bool collectItem(obs_scene_t *, obs_sceneitem_t *item, void *param)
{
	auto *arr = static_cast<QJsonArray *>(param);
	QJsonObject o;
	o["id"] = (double)obs_sceneitem_get_id(item);
	o["name"] = sourceName(obs_sceneitem_get_source(item));
	o["visible"] = obs_sceneitem_visible(item);
	arr->append(o);
	return true;
}

void Regia::publish(bool force)
{
	if (!d || !d->connected)
		return;

	QJsonObject st;
	st["t"] = "state";

	QJsonArray scenes;
	struct obs_frontend_source_list list = {};
	obs_frontend_get_scenes(&list);
	for (size_t i = 0; i < list.sources.num; i++)
		scenes.append(sourceName(list.sources.array[i]));
	obs_frontend_source_list_free(&list);
	st["scenes"] = scenes;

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

	QJsonArray audio;
	obs_enum_sources(collectAudio, &audio);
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

	// Si manda solo se cambia qualcosa (i secondi li conta il telefono), più un segnale ogni 5 s
	QJsonObject cmp = st;
	cmp.remove("streamSecs");
	cmp.remove("recordSecs");
	cmp.remove("fps");
	cmp.remove("dropped");
	QString key = QString::fromUtf8(QJsonDocument(cmp).toJson(QJsonDocument::Compact));
	bool changed = key != d->lastState;
	if (!force && !changed && now - d->lastSent < 5000000000ULL)
		return;
	d->lastState = key;
	d->lastSent = now;

	std::string text = QJsonDocument(st).toJson(QJsonDocument::Compact).toStdString();
	std::lock_guard<std::mutex> lock(d->mutex);
	// Se l'invio non riesce la rete è caduta: si chiude e il thread si ricollega.
	if (d->ws && !d->ws->send(text))
		d->ws->abort();
}

void Regia::runCommand(const QString &json)
{
	QJsonObject m = QJsonDocument::fromJson(json.toUtf8()).object();
	QString t = m.value("t").toString();
	if (t == "need_state") {
		publish(true);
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

	if (cmd == "scene") {
		obs_source_t *s = byName(m.value("name").toString());
		if (s && obs_source_is_scene(s))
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
		obs_sceneitem_t *item = scene ? obs_scene_find_sceneitem_by_id(scene, (int64_t)m.value("id").toDouble())
					      : nullptr;
		if (item)
			obs_sceneitem_set_visible(item, m.value("visible").toBool());
		else
			ok = false, error = "fonte non trovata";
		obs_source_release(s);
	} else if (cmd == "stream") {
		bool on = m.value("on").toBool();
		if (on && !obs_frontend_streaming_active())
			obs_frontend_streaming_start();
		else if (!on && obs_frontend_streaming_active())
			obs_frontend_streaming_stop();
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
		std::lock_guard<std::mutex> lock(d->mutex);
		if (d->ws)
			d->ws->send(QJsonDocument(r).toJson(QJsonDocument::Compact).toStdString());
	}
	publish(true);
}
