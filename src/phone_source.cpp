#include "phone_source.hpp"
#include "auth.hpp"
#include "config.hpp"
#include "http.hpp"

#include <obs-module.h>
#include <plugin-support.h>

#include <QHostAddress>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QNetworkInterface>
#include <QString>

#include <atomic>
#include <chrono>
#include <condition_variable>
#include <mutex>
#include <set>
#include <string>
#include <thread>
#include <vector>

namespace {

// Un telefono come risulta dal cloud (funzione my_phones del database).
struct Phone {
	std::string id;
	std::string name;
	std::string mode;
	std::vector<std::string> ips;
	int port = 0;
	std::string pass;
	bool streaming = false;
	double age = 1e9; // secondi dall'ultimo segnale

	// Il telefono manda un segnale ogni 10 secondi mentre trasmette.
	bool online() const { return streaming && age < 30.0 && port > 0 && !ips.empty() && !pass.empty(); }
};

// Ultimo elenco letto (serve alle proprietà, che non possono aspettare la rete).
std::mutex cacheMutex;
std::vector<Phone> cachedPhones;

struct PhoneSource;
std::mutex sourcesMutex;
std::set<PhoneSource *> sources;

const char *T(const char *key)
{
	return obs_module_text(key);
}

struct PhoneSource {
	obs_source_t *self = nullptr;
	obs_source_t *media = nullptr;

	std::mutex mutex;
	std::condition_variable cv;
	bool stop = false;
	bool poke = false;
	std::string wanted;  // id del telefono scelto ("" = il primo che trasmette)
	std::string url;     // indirizzo SRT attuale della fonte interna
	std::string status;  // stato da mostrare nelle proprietà
	std::string current; // nome del telefono collegato

	std::atomic<uint32_t> lastWidth{0};
	std::atomic<uint32_t> lastHeight{0};

	std::thread worker;
};

std::vector<Phone> fetchPhones(bool &ok, std::string &error)
{
	ok = false;
	std::vector<Phone> out;
	QString err;
	QString token = Auth::instance().accessToken(err);
	if (token.isEmpty()) {
		error = err.toStdString();
		return out;
	}
	HttpResponse res = http_request("POST", std::string(PRIMECAST_SUPABASE_URL) + "/rest/v1/rpc/my_phones",
					{{"apikey", PRIMECAST_SUPABASE_KEY},
					 {"Authorization", "Bearer " + token.toStdString()},
					 {"Content-Type", "application/json"}},
					"{}");
	if (!res.error.empty()) {
		error = res.error;
		return out;
	}
	if (!res.ok()) {
		error = "HTTP " + std::to_string(res.status);
		return out;
	}
	QJsonArray arr = QJsonDocument::fromJson(QByteArray::fromStdString(res.body)).array();
	for (const QJsonValue &v : arr) {
		QJsonObject o = v.toObject();
		Phone p;
		p.id = o.value("device_id").toString().toStdString();
		p.name = o.value("name").toString().toStdString();
		p.mode = o.value("mode").toString().toStdString();
		for (const QJsonValue &ip : o.value("ips").toArray()) {
			QString s = ip.toString();
			if (!s.isEmpty())
				p.ips.push_back(s.toStdString());
		}
		p.port = o.value("port").toInt();
		p.pass = o.value("passphrase").toString().toStdString();
		p.streaming = o.value("streaming").toBool();
		p.age = o.value("age_seconds").toDouble(1e9);
		if (!p.id.empty())
			out.push_back(std::move(p));
	}
	ok = true;
	return out;
}

// Fra gli indirizzi del telefono sceglie quello sulla stessa rete di questo PC.
std::string chooseIp(const std::vector<std::string> &ips)
{
	const QList<QNetworkInterface> ifaces = QNetworkInterface::allInterfaces();
	for (const std::string &candidate : ips) {
		QHostAddress phone(QString::fromStdString(candidate));
		if (phone.protocol() != QAbstractSocket::IPv4Protocol)
			continue;
		for (const QNetworkInterface &iface : ifaces) {
			if (!(iface.flags() & QNetworkInterface::IsUp) || (iface.flags() & QNetworkInterface::IsLoopBack))
				continue;
			for (const QNetworkAddressEntry &entry : iface.addressEntries()) {
				if (entry.ip().protocol() != QAbstractSocket::IPv4Protocol)
					continue;
				int prefix = entry.prefixLength();
				if (prefix <= 0 || prefix > 32)
					continue;
				if (phone.isInSubnet(entry.ip(), prefix))
					return candidate;
			}
		}
	}
	return ips.empty() ? std::string() : ips.front();
}

void setStatus(PhoneSource *s, const std::string &status, const std::string &current)
{
	std::lock_guard<std::mutex> lock(s->mutex);
	s->status = status;
	s->current = current;
}

struct PendingUpdate {
	obs_weak_source_t *media;
	std::string url;
};

// Applicata dal thread dell'interfaccia di OBS, come quando l'utente cambia le proprietà a mano:
// le impostazioni delle fonti non vanno toccate da altri thread.
void applyUrl(void *param)
{
	auto *u = static_cast<PendingUpdate *>(param);
	obs_source_t *media = obs_weak_source_get_source(u->media);
	if (media) {
		obs_data_t *settings = obs_data_create();
		obs_data_set_bool(settings, "is_local_file", false);
		obs_data_set_string(settings, "input", u->url.c_str());
		obs_data_set_string(settings, "input_format", "mpegts");
		obs_source_update(media, settings);
		obs_data_release(settings);
		obs_source_release(media);
	}
	obs_weak_source_release(u->media);
	delete u;
}

// Cambia l'indirizzo della fonte interna (la fonte multimediale di OBS, che sa leggere l'SRT).
void setUrl(PhoneSource *s, const std::string &url)
{
	{
		std::lock_guard<std::mutex> lock(s->mutex);
		if (s->url == url)
			return;
		s->url = url;
	}

	auto *u = new PendingUpdate{obs_source_get_weak_source(s->media), url};
	obs_queue_task(OBS_TASK_UI, applyUrl, u, false);

	if (url.empty())
		obs_log(LOG_INFO, "telefono scollegato");
	else
		obs_log(LOG_INFO, "collegamento al telefono (%s)", url.substr(0, url.find('?')).c_str());
}

void workerLoop(PhoneSource *s)
{
	while (true) {
		std::string wanted;
		{
			std::lock_guard<std::mutex> lock(s->mutex);
			if (s->stop)
				break;
			wanted = s->wanted;
		}

		bool connected = false;
		if (!Auth::instance().loggedIn()) {
			setStatus(s, T("Phone.Status.NotLogged"), "");
			setUrl(s, "");
		} else {
			bool ok = false;
			std::string error;
			std::vector<Phone> phones = fetchPhones(ok, error);
			if (!ok) {
				// Rete assente o momentanea: si lascia com'è e si riprova.
				setStatus(s, std::string(T("Phone.Status.Error")) + " " + error, "");
			} else {
				{
					std::lock_guard<std::mutex> lock(cacheMutex);
					cachedPhones = phones;
				}
				const Phone *chosen = nullptr;
				const Phone *wantedOffline = nullptr;
				for (const Phone &p : phones) {
					if (!wanted.empty() && p.id != wanted)
						continue;
					if (p.online()) {
						chosen = &p;
						break;
					}
					if (!wanted.empty())
						wantedOffline = &p;
				}
				if (chosen) {
					std::string ip = chooseIp(chosen->ips);
					std::string url = "srt://" + ip + ":" + std::to_string(chosen->port) +
							  "?mode=caller&transtype=live&latency=150000&pbkeylen=16&passphrase=" +
							  chosen->pass;
					setUrl(s, url);
					setStatus(s, std::string(T("Phone.Status.Connected")) + " " + chosen->name + " (" + ip + ")",
						  chosen->name);
					connected = true;
				} else {
					// L'indirizzo resta quello di prima: la fonte multimediale riprova da sola e si
					// ricollega appena il telefono riparte. Così OBS non smonta niente mentre è in uso.
					if (phones.empty())
						setStatus(s, T("Phone.Status.NoPhones"), "");
					else if (wantedOffline)
						setStatus(s, std::string(T("Phone.Status.WaitingFor")) + " " + wantedOffline->name, "");
					else
						setStatus(s, T("Phone.Status.Waiting"), "");
				}
			}
		}

		std::unique_lock<std::mutex> lock(s->mutex);
		s->cv.wait_for(lock, std::chrono::seconds(connected ? 4 : 2), [s] { return s->stop || s->poke; });
		s->poke = false;
	}
}

void audioForward(void *param, obs_source_t *, const struct audio_data *data, bool muted)
{
	auto *s = static_cast<PhoneSource *>(param);
	if (muted || !data || !data->frames)
		return;
	const struct audio_output_info *info = audio_output_get_info(obs_get_audio());
	if (!info)
		return;
	struct obs_source_audio out = {};
	for (size_t i = 0; i < MAX_AV_PLANES; i++)
		out.data[i] = data->data[i];
	out.frames = data->frames;
	out.speakers = info->speakers;
	out.format = info->format;
	out.samples_per_sec = info->samples_per_sec;
	out.timestamp = data->timestamp;
	obs_source_output_audio(s->self, &out);
}

void wake(PhoneSource *s)
{
	{
		std::lock_guard<std::mutex> lock(s->mutex);
		s->poke = true;
	}
	s->cv.notify_all();
}

// --------------------------------------------------------------------------------------------

const char *phone_get_name(void *)
{
	return T("Phone.Name");
}

void phone_update(void *data, obs_data_t *settings)
{
	auto *s = static_cast<PhoneSource *>(data);
	{
		std::lock_guard<std::mutex> lock(s->mutex);
		s->wanted = obs_data_get_string(settings, "phone");
	}
	if (!s->lastWidth && !s->lastHeight) {
		s->lastWidth = (uint32_t)obs_data_get_int(settings, "last_width");
		s->lastHeight = (uint32_t)obs_data_get_int(settings, "last_height");
	}
	wake(s);
}

void *phone_create(obs_data_t *settings, obs_source_t *source)
{
	auto *s = new PhoneSource();
	s->self = source;

	obs_data_t *ms = obs_data_create();
	obs_data_set_bool(ms, "is_local_file", false);
	obs_data_set_string(ms, "input", "");
	obs_data_set_string(ms, "input_format", "mpegts");
	obs_data_set_bool(ms, "hw_decode", true);
	obs_data_set_bool(ms, "restart_on_activate", false);
	obs_data_set_bool(ms, "close_when_inactive", false);
	obs_data_set_bool(ms, "clear_on_media_end", true);
	obs_data_set_int(ms, "reconnect_delay_sec", 1);
	// Nessun buffer e analisi iniziale corta: l'immagine arriva subito invece che con secondi di ritardo.
	obs_data_set_int(ms, "buffering_mb", 0);
	obs_data_set_string(ms, "ffmpeg_options", "probesize=500000 analyzeduration=500000");
	obs_data_set_bool(ms, "log_changes", false);
	s->media = obs_source_create_private("ffmpeg_source", "Prime Broadcaster - telefono", ms);
	obs_data_release(ms);

	if (!s->media) {
		obs_log(LOG_ERROR, "impossibile creare la fonte multimediale interna");
		delete s;
		return nullptr;
	}
	obs_source_add_audio_capture_callback(s->media, audioForward, s);

	phone_update(s, settings);
	{
		std::lock_guard<std::mutex> lock(sourcesMutex);
		sources.insert(s);
	}
	s->worker = std::thread(workerLoop, s);
	return s;
}

void phone_destroy(void *data)
{
	auto *s = static_cast<PhoneSource *>(data);
	{
		std::lock_guard<std::mutex> lock(sourcesMutex);
		sources.erase(s);
	}
	{
		std::lock_guard<std::mutex> lock(s->mutex);
		s->stop = true;
	}
	s->cv.notify_all();
	if (s->worker.joinable())
		s->worker.join();

	obs_source_remove_audio_capture_callback(s->media, audioForward, s);
	obs_source_release(s->media);
	delete s;
}

void phone_defaults(obs_data_t *settings)
{
	obs_data_set_default_string(settings, "phone", "");
}

bool phone_refresh_clicked(obs_properties_t *, obs_property_t *, void *data)
{
	auto *s = static_cast<PhoneSource *>(data);
	wake(s);
	// Un attimo per lasciare arrivare la risposta prima di ridisegnare le proprietà.
	std::this_thread::sleep_for(std::chrono::milliseconds(700));
	return true;
}

obs_properties_t *phone_properties(void *data)
{
	auto *s = static_cast<PhoneSource *>(data);
	obs_properties_t *props = obs_properties_create();

	obs_property_t *list =
		obs_properties_add_list(props, "phone", T("Phone.Device"), OBS_COMBO_TYPE_LIST, OBS_COMBO_FORMAT_STRING);
	obs_property_list_add_string(list, T("Phone.Auto"), "");

	std::string wanted;
	std::string status;
	if (s) {
		std::lock_guard<std::mutex> lock(s->mutex);
		wanted = s->wanted;
		status = s->status;
	}

	bool wantedListed = wanted.empty();
	{
		std::lock_guard<std::mutex> lock(cacheMutex);
		for (const Phone &p : cachedPhones) {
			std::string label = p.name + (p.online() ? std::string("  —  ") + T("Phone.Live") : "");
			obs_property_list_add_string(list, label.c_str(), p.id.c_str());
			if (p.id == wanted)
				wantedListed = true;
		}
	}
	if (!wantedListed)
		obs_property_list_add_string(list, T("Phone.Unknown"), wanted.c_str());

	if (status.empty())
		status = T("Phone.Status.Waiting");
	obs_property_t *info = obs_properties_add_text(props, "status", status.c_str(), OBS_TEXT_INFO);
	obs_property_text_set_info_word_wrap(info, true);

	obs_properties_add_button(props, "refresh", T("Phone.Refresh"), phone_refresh_clicked);

	obs_property_t *help = obs_properties_add_text(props, "help", T("Phone.Help"), OBS_TEXT_INFO);
	obs_property_text_set_info_word_wrap(help, true);
	return props;
}

void phone_render(void *data, gs_effect_t *)
{
	auto *s = static_cast<PhoneSource *>(data);
	obs_source_video_render(s->media);
}

// Se il telefono non trasmette si tiene l'ultima misura, così la fonte non sparisce dalla scena.
uint32_t phone_width(void *data)
{
	auto *s = static_cast<PhoneSource *>(data);
	uint32_t w = obs_source_get_width(s->media);
	uint32_t h = obs_source_get_height(s->media);
	if (w && h) {
		s->lastWidth = w;
		s->lastHeight = h;
	}
	return w ? w : s->lastWidth.load();
}

uint32_t phone_height(void *data)
{
	auto *s = static_cast<PhoneSource *>(data);
	uint32_t h = obs_source_get_height(s->media);
	return h ? h : s->lastHeight.load();
}

// La misura si salva insieme alla scena (dal thread giusto), così alla riapertura di OBS resta.
void phone_save(void *data, obs_data_t *settings)
{
	auto *s = static_cast<PhoneSource *>(data);
	obs_data_set_int(settings, "last_width", s->lastWidth.load());
	obs_data_set_int(settings, "last_height", s->lastHeight.load());
}

void phone_enum_sources(void *data, obs_source_enum_proc_t cb, void *param)
{
	auto *s = static_cast<PhoneSource *>(data);
	if (s->media)
		cb(s->self, s->media, param);
}

} // namespace

void phone_sources_poke()
{
	std::lock_guard<std::mutex> lock(sourcesMutex);
	for (PhoneSource *s : sources)
		wake(s);
}

void register_phone_source()
{
	struct obs_source_info info = {};
	info.id = "prime_broadcaster_phone";
	info.type = OBS_SOURCE_TYPE_INPUT;
	info.output_flags = OBS_SOURCE_VIDEO | OBS_SOURCE_AUDIO | OBS_SOURCE_DO_NOT_DUPLICATE;
	info.icon_type = OBS_ICON_TYPE_CAMERA;
	info.get_name = phone_get_name;
	info.create = phone_create;
	info.destroy = phone_destroy;
	info.update = phone_update;
	info.get_defaults = phone_defaults;
	info.get_properties = phone_properties;
	info.video_render = phone_render;
	info.get_width = phone_width;
	info.get_height = phone_height;
	info.save = phone_save;
	info.enum_active_sources = phone_enum_sources;
	info.enum_all_sources = phone_enum_sources;
	obs_register_source(&info);
}
