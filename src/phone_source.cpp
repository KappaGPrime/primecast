#include "i18n.hpp"
#include "phone_source.hpp"
#include <algorithm>
#include <util/platform.h>
#include <QColor>
#include <QFont>
#include <QPainter>
#include <QImage>
#include "auth.hpp"
#include "config.hpp"
#include "http.hpp"
#include "phone_receiver.hpp"
#include "phone_sync.hpp"
#include "switches.hpp"

#include <obs-module.h>
#include <plugin-support.h>

#include <QHostAddress>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QNetworkInterface>
#include <QRandomGenerator>
#include <QString>
#include <QSysInfo>
#include <QUrl>

#include <atomic>
#include <chrono>
#include <condition_variable>
#include <map>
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
	// (anche senza indirizzi sulla rete locale: in giro col 5G si passa dal ponte via internet)
	bool online() const { return streaming && age < 30.0 && !pass.empty(); }
};

// Ultimo elenco letto (serve alle proprietà, che non possono aspettare la rete).
std::mutex cacheMutex;
std::vector<Phone> cachedPhones;

struct PhoneSource;
std::mutex sourcesMutex;
std::set<PhoneSource *> sources;
// Il telefono accetta un solo collegamento: se più fonti vogliono lo stesso telefono (es. la stessa
// fotocamera in due scene), una sola si collega e passa le immagini anche alle altre.
// Protetta da sourcesMutex.
std::map<std::string, PhoneSource *> holders;

const char *T(const char *key)
{
	return obs_module_text(key);
}

// ------------------------------------------------------------------ PC in ascolto in SRT
// Rete IRL senza ponte: OBS aspetta il telefono in SRT sulla rete di casa e scrive nel cloud dove
// trovarlo (indirizzi, porta, parola d'ordine), nella stessa tabella dei telefoni, ogni 10 secondi.
// Così il collegamento parte dal telefono e il router non si tocca.
class SrtBeacon {
public:
	~SrtBeacon() { stop(); }

	void start(const std::string &phoneId, int port, const std::string &pass, const std::vector<std::string> &ips)
	{
		{
			std::lock_guard<std::mutex> lock(m);
			bool same = running && phoneId == phone && port == this->port && pass == this->pass && ips == this->ips;
			phone = phoneId;
			this->port = port;
			this->pass = pass;
			this->ips = ips;
			if (same)
				return;
			poke = true;
			if (running) {
				cv.notify_all();
				return;
			}
			running = true;
		}
		if (th.joinable())
			th.join();
		th = std::thread([this] { loop(); });
	}

	void stop()
	{
		{
			std::lock_guard<std::mutex> lock(m);
			if (!running)
				return;
			running = false;
		}
		cv.notify_all();
		if (th.joinable())
			th.join();
	}

	static std::string pcId()
	{
		QByteArray id = QSysInfo::machineUniqueId().toHex();
		if (id.isEmpty())
			id = QSysInfo::machineHostName().toUtf8().toHex();
		return "obs-" + id.left(40).toStdString();
	}

private:
	void loop()
	{
		while (true) {
			std::string ph, pa;
			int po;
			std::vector<std::string> ip;
			bool live;
			{
				std::unique_lock<std::mutex> lock(m);
				live = running;
				ph = phone;
				pa = pass;
				po = port;
				ip = ips;
				poke = false;
			}
			send(live, ph, po, pa, ip);
			if (!live)
				return;
			std::unique_lock<std::mutex> lock(m);
			cv.wait_for(lock, std::chrono::seconds(10), [this] { return !running || poke; });
		}
	}

	static void send(bool live, const std::string &phoneId, int port, const std::string &pass,
			 const std::vector<std::string> &ips)
	{
		QString err;
		QString token = Auth::instance().accessToken(err);
		if (token.isEmpty())
			return;
		QJsonArray arr;
		for (const std::string &i : ips)
			arr.append(QString::fromStdString(i));
		QJsonObject body{{"device_id", QString::fromStdString(pcId())},
				 {"name", QSysInfo::machineHostName().left(100)},
				 {"ips", arr},
				 {"port", live ? port : 0},
				 {"passphrase", live ? QString::fromStdString(pass) : QString()},
				 {"mode", QString::fromStdString("obs-srt:" + phoneId)},
				 {"streaming", live},
				 {"app_version", QString::fromUtf8(PLUGIN_VERSION)}};
		HttpResponse res = http_request(
			"POST", std::string(PRIMECAST_SUPABASE_URL) + "/rest/v1/phones?on_conflict=user_id,device_id",
			{{"apikey", PRIMECAST_SUPABASE_KEY},
			 {"Authorization", "Bearer " + token.toStdString()},
			 {"Content-Type", "application/json"},
			 {"Prefer", "resolution=merge-duplicates,return=minimal"}},
			QJsonDocument(body).toJson(QJsonDocument::Compact).toStdString());
		if (!res.ok())
			obs_log(LOG_WARNING, "SRT: il cloud non ha salvato dove trovare il PC (%d)", res.status);
	}

	std::mutex m;
	std::condition_variable cv;
	std::thread th;
	bool running = false;
	bool poke = false;
	std::string phone, pass;
	int port = 0;
	std::vector<std::string> ips;
};

// Indirizzi IPv4 di questo PC; prima quelli sulla stessa rete del telefono.
std::vector<std::string> pcAddresses(const std::vector<std::string> &phoneIps)
{
	std::vector<std::string> same, other;
	for (const QNetworkInterface &iface : QNetworkInterface::allInterfaces()) {
		if (!(iface.flags() & QNetworkInterface::IsUp) || (iface.flags() & QNetworkInterface::IsLoopBack))
			continue;
		for (const QNetworkAddressEntry &e : iface.addressEntries()) {
			if (e.ip().protocol() != QAbstractSocket::IPv4Protocol || e.ip().isLinkLocal())
				continue;
			bool match = false;
			for (const std::string &p : phoneIps)
				if (QHostAddress(QString::fromStdString(p)).isInSubnet(e.ip(), e.prefixLength()))
					match = true;
			(match ? same : other).push_back(e.ip().toString().toStdString());
		}
	}
	same.insert(same.end(), other.begin(), other.end());
	return same;
}

std::string randomPass()
{
	static const char chars[] = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";
	std::string out;
	for (int i = 0; i < 24; i++)
		out += chars[QRandomGenerator::system()->bounded((int)sizeof(chars) - 1)];
	return out;
}

struct PhoneSource {
	obs_source_t *self = nullptr;
	PhoneReceiver receiver;

	std::mutex mutex;
	std::condition_variable cv;
	bool stop = false;
	bool poke = false;
	std::string wanted;    // id del telefono scelto ("" = il primo che trasmette)
	std::string status;    // stato da mostrare nelle proprietà
	std::string following; // telefono ricevuto tramite un'altra fonte (sotto sourcesMutex)

	std::thread worker;
	SrtBeacon beacon;           // rete IRL: dove il telefono trova questo PC
	std::string srtPass;        // parola d'ordine SRT (nuova a ogni avvio di OBS)
	int srtPort = 0;            // porta su cui si ascolta (la prima libera da 9710)
	std::atomic<uint32_t> lastW{0}, lastH{0}; // misura dell'ultima immagine ricevuta
	std::atomic<uint32_t> savedW{0}, savedH{0}; // misura del riquadro vuoto nelle impostazioni
	std::atomic<bool> receiving{false};         // l'immagine del telefono sta arrivando
	std::string syncKey = "sync_home_ms";       // dove si ricorda la sincronia: rete + telefono (sotto mutex)
	std::string appliedSync;                    // quella già messa
	std::atomic<uint64_t> lostAt{0};          // quando è comparso «Segnale perso» (0 = non c'è)
};

// Senza telefono la fonte non resta «vuota» (in OBS sarebbe un puntino rosso che non si può
// spostare né ridimensionare): mostra un riquadro trasparente della misura dell'ultima immagine
// (o di quella scelta nelle proprietà). In diretta non si vede niente.
void showEmpty(PhoneSource *s)
{
	uint32_t w = std::clamp<uint32_t>(s->lastW.load(), 16, 7680), h = std::clamp<uint32_t>(s->lastH.load(), 16, 7680);
	std::vector<uint8_t> zeros((size_t)w * h * 4, 0);
	struct obs_source_frame frame = {};
	frame.format = VIDEO_FORMAT_BGRA;
	frame.width = w;
	frame.height = h;
	frame.data[0] = zeros.data();
	frame.linesize[0] = w * 4;
	frame.timestamp = os_gettime_ns();
	frame.full_range = true;
	obs_source_output_video(s->self, &frame);
}

// Il segnale del telefono è caduto per un problema di rete: al posto dell'immagine ferma o del vuoto
// si mostra un riquadro «Segnale perso, mi ricollego…» della stessa misura, finché l'immagine non torna.
void showLost(PhoneSource *s, const std::string &phoneName)
{
	uint32_t w = s->lastW.load(), h = s->lastH.load();
	if (!w || !h) {
		showEmpty(s);
		return;
	}
	QImage img((int)w, (int)h, QImage::Format_ARGB32);
	img.fill(QColor(11, 15, 20));
	{
		QPainter p(&img);
		p.setRenderHint(QPainter::Antialiasing);
		QFont f("Segoe UI");
		f.setBold(true);
		f.setPixelSize(std::max(18, (int)std::min(w, h) / 11));
		p.setFont(f);
		p.setPen(QColor(255, 200, 61));
		p.drawText(img.rect().adjusted(0, -(int)h / 10, 0, 0), Qt::AlignCenter, QString::fromUtf8("Segnale perso"));
		f.setBold(false);
		f.setPixelSize(std::max(14, (int)std::min(w, h) / 22));
		p.setFont(f);
		p.setPen(QColor(230, 231, 238));
		p.drawText(img.rect().adjusted(0, (int)h / 8, 0, 0), Qt::AlignCenter,
			   TR("%1 si sta ricollegando…").arg(QString::fromStdString(phoneName)));
	}
	struct obs_source_frame frame = {};
	frame.format = VIDEO_FORMAT_BGRA;
	frame.width = w;
	frame.height = h;
	frame.data[0] = img.bits();
	frame.linesize[0] = (uint32_t)img.bytesPerLine();
	frame.timestamp = os_gettime_ns();
	frame.full_range = true;
	obs_source_output_video(s->self, &frame);
}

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
		// le righe «obs-...» sono i PC in ascolto in SRT (le scrive il plugin), non telefoni
		if (!p.id.empty() && p.mode.rfind("obs-", 0) != 0)
			out.push_back(std::move(p));
	}
	ok = true;
	return out;
}

// Fra gli indirizzi del telefono sceglie quello sulla stessa rete di questo PC.
std::string chooseIp(const std::vector<std::string> &ips, bool *same = nullptr)
{
	if (same)
		*same = false;
	const QList<QNetworkInterface> ifaces = QNetworkInterface::allInterfaces();
	for (const std::string &candidate : ips) {
		QHostAddress phone(QString::fromStdString(candidate));
		if (phone.protocol() != QAbstractSocket::IPv4Protocol)
			continue;
		for (const QNetworkInterface &iface : ifaces) {
			if (!(iface.flags() & QNetworkInterface::IsUp) ||
			    (iface.flags() & QNetworkInterface::IsLoopBack))
				continue;
			for (const QNetworkAddressEntry &entry : iface.addressEntries()) {
				if (entry.ip().protocol() != QAbstractSocket::IPv4Protocol)
					continue;
				int prefix = entry.prefixLength();
				if (prefix <= 0 || prefix > 32)
					continue;
				if (phone.isInSubnet(entry.ip(), prefix)) {
					if (same)
						*same = true;
					return candidate;
				}
			}
		}
	}
	return ips.empty() ? std::string() : ips.front();
}

void setStatus(PhoneSource *s, const std::string &status)
{
	std::lock_guard<std::mutex> lock(s->mutex);
	s->status = status;
}

bool waitOrStop(PhoneSource *s, int ms)
{
	std::unique_lock<std::mutex> lock(s->mutex);
	s->cv.wait_for(lock, std::chrono::milliseconds(ms), [s] { return s->stop || s->poke; });
	s->poke = false;
	return s->stop;
}

void outputAudio(PhoneSource *s, const uint8_t *pcm, uint32_t frames, int channels, uint64_t ts)
{
	struct obs_source_audio a = {};
	a.data[0] = pcm;
	a.frames = frames;
	a.speakers = channels == 1 ? SPEAKERS_MONO : SPEAKERS_STEREO;
	a.format = AUDIO_FORMAT_16BIT;
	a.samples_per_sec = 48000;
	a.timestamp = ts;
	obs_source_output_audio(s->self, &a);
}

void workerLoop(PhoneSource *s)
{
	while (true) {
		// «Segnale perso» resta al massimo 15 secondi: se il telefono non torna, la fonte si svuota
		// (vuol dire che la trasmissione è stata fermata, non che la rete ha avuto un singhiozzo)
		if (s->lostAt && os_gettime_ns() - s->lostAt > 15000000000ULL) {
			s->lostAt = 0;
			showEmpty(s);
		}
		std::string wanted;
		{
			// Controllo e azzeramento insieme: phone_destroy imposta stop e interrompe sotto lo
			// stesso lucchetto, così un'interruzione non va mai persa.
			std::lock_guard<std::mutex> lock(s->mutex);
			if (s->stop)
				break;
			s->receiver.reset();
			wanted = s->wanted;
		}

		if (!Auth::instance().loggedIn()) {
			setStatus(s, T("Phone.Status.NotLogged"));
			if (waitOrStop(s, 3000))
				break;
			continue;
		}

		bool ok = false;
		std::string error;
		std::vector<Phone> phones = fetchPhones(ok, error);
		if (!ok) {
			setStatus(s, std::string(T("Phone.Status.Error")) + " " + error);
			if (waitOrStop(s, 3000))
				break;
			continue;
		}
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

		if (!chosen) {
			s->beacon.stop(); // nessun telefono da aspettare in SRT
			if (phones.empty())
				setStatus(s, T("Phone.Status.NoPhones"));
			else if (wantedOffline)
				setStatus(s, std::string(T("Phone.Status.WaitingFor")) + " " + wantedOffline->name);
			else
				setStatus(s, T("Phone.Status.Waiting"));
			if (waitOrStop(s, 2000))
				break;
			continue;
		}

		// Se un'altra fonte è già collegata a questo telefono, si usano le sue immagini.
		bool shared = false;
		{
			std::lock_guard<std::mutex> lock(sourcesMutex);
			auto h = holders.find(chosen->id);
			if (h != holders.end() && h->second != s) {
				s->following = chosen->id;
				shared = true;
			} else {
				holders[chosen->id] = s;
				s->following.clear();
			}
		}
		if (shared) {
			s->beacon.stop();
			setStatus(s, std::string(T("Phone.Status.Connected")) + " " + chosen->name);
			if (waitOrStop(s, 3000))
				break;
			continue;
		}

		// Prima l'indirizzo sulla stessa rete del PC, poi gli altri.
		Phone phone = *chosen;
		std::vector<std::string> ips;
		bool sameNet = false;
		std::string best = chooseIp(phone.ips, &sameNet);
		if (!best.empty())
			ips.push_back(best);
		for (const std::string &ip : phone.ips)
			if (ip != best)
				ips.push_back(ip);

		setStatus(s, std::string(T("Phone.Status.Connecting")) + " " + phone.name + "…");
		ReceiverCallbacks cb;
		cb.connected = [s, phone]() {
			setStatus(s, std::string(T("Phone.Status.Connected")) + " " + phone.name);
			obs_log(LOG_INFO, "collegato al telefono %s", phone.name.c_str());
		};
		std::string phoneId = phone.id;
		bool micOnly = phone.mode == "mic" || phone.mode == "mic:srt" ||
			       phone.mode == "mic:vps"; // microfono di emergenza: solo voce, niente a schermo
		if (micOnly)
			showEmpty(s);
		cb.video = [s, phoneId, micOnly](struct obs_source_frame *frame) {
			if (micOnly)
				return;
			s->lostAt = 0;
			s->receiving = true;
			s->lastW = frame->width;
			s->lastH = frame->height;
			obs_source_output_video(s->self, frame);
			std::lock_guard<std::mutex> lock(sourcesMutex);
			for (PhoneSource *f : sources)
				if (f != s && f->following == phoneId)
					obs_source_output_video(f->self, frame);
		};
		cb.audio = [s, phoneId](const uint8_t *pcm, uint32_t frames, int channels, uint64_t ts) {
			outputAudio(s, pcm, frames, channels, ts);
			std::lock_guard<std::mutex> lock(sourcesMutex);
			for (PhoneSource *f : sources)
				if (f != s && f->following == phoneId)
					outputAudio(f, pcm, frames, channels, ts);
		};

		std::string runError;
		bool connected = false;
		bool srtMode = phone.mode.size() > 4 && phone.mode.compare(phone.mode.size() - 4, 4, ":srt") == 0;
		// IRL tramite la nostra VPS (il telefono manda lì col bonding, OBS la prende da lì)
		bool vpsMode = phone.mode.size() > 4 && phone.mode.compare(phone.mode.size() - 4, 4, ":vps") == 0;
		bool srtWaited = false;
		// Se la VPS IRL dell'account è pronta, il telefono in IRL manda sempre lì (la prova per prima):
		// si va subito sulla VPS anche se l'app dice ancora «:srt» (lo cambia in «:vps» dopo qualche
		// secondo, e intanto OBS restava fermo ad aspettarlo in ascolto per 20 secondi)
		QJsonObject irlInfo;
		if (srtMode || vpsMode) {
			QString terr;
			QString token = Auth::instance().accessToken(terr);
			HttpResponse res;
			if (!token.isEmpty())
				res = http_request("GET", std::string(PRIMECAST_FILES_URL) + "/v1/irl",
						   {{"Authorization", "Bearer " + token.toStdString()}}, "");
			if (res.ok())
				irlInfo = QJsonDocument::fromJson(QByteArray::fromStdString(res.body)).object();
			else
				obs_log(LOG_WARNING, "IRL: dati della VPS non letti (%d %s)", res.status, res.error.c_str());
			if (srtMode && irlInfo.value("ready").toBool()) {
				srtMode = false;
				vpsMode = true;
			}
		}
		obs_log(LOG_INFO, "telefono %s: modo «%s»%s", phone.name.c_str(), phone.mode.c_str(),
			vpsMode ? " → VPS IRL" : srtMode ? " → SRT diretto" : "");
		// Sincronia audio-video: ogni rete ha la sua (in IRL il video arriva più tardi). Quella misurata
		// con «lampo e bip» si rimette da sola quando il telefono passa da Casa a IRL e viceversa.
		// (ogni telefono ha fotocamera e microfono con tempi diversi: si ricorda per telefono e per rete)
		std::string netKey = (srtMode || vpsMode) ? "sync_irl_ms" : "sync_home_ms";
		std::string key = netKey + ":" + phone.id;
		{
			std::lock_guard<std::mutex> lock(s->mutex);
			s->syncKey = key;
		}
		if (s->appliedSync != key) {
			s->appliedSync = key;
			obs_data_t *st = obs_source_get_settings(s->self);
			if (st && obs_data_has_user_value(st, key.c_str()))
				obs_source_set_sync_offset(s->self, obs_data_get_int(st, key.c_str()) * 1000000LL);
			else if (st && obs_data_has_user_value(st, netKey.c_str())) // misura fatta prima, senza telefono
				obs_source_set_sync_offset(s->self, obs_data_get_int(st, netKey.c_str()) * 1000000LL);
			obs_data_release(st);
		}
		if (srtMode) {
			// Rete IRL (SRT): OBS si mette in ascolto e il telefono si collega (porta libera da 9710)
			if (s->srtPass.empty())
				s->srtPass = randomPass();
			if (!s->srtPort)
				s->srtPort = 9710;
			for (int tries = 0; tries < 6; tries++) {
				s->beacon.start(phone.id, s->srtPort, s->srtPass, pcAddresses(phone.ips));
				setStatus(s, std::string(T("Phone.Status.Connecting")) + " " + phone.name + " (SRT, porta " +
						     std::to_string(s->srtPort) + ")…");
				std::string url = "srt://0.0.0.0:" + std::to_string(s->srtPort) +
						  "?mode=listener&passphrase=" + s->srtPass +
						  "&pbkeylen=16&latency=200000&listen_timeout=20000000";
				connected = s->receiver.runSrt(url, cb, runError, &srtWaited);
				bool stop;
				{
					std::lock_guard<std::mutex> lock(s->mutex);
					stop = s->stop;
				}
				if (connected || srtWaited || stop)
					break;
				// porta occupata (es. un'altra fonte o un altro programma): si prova la successiva
				s->srtPort = s->srtPort >= 9719 ? 9710 : s->srtPort + 1;
			}
		} else {
			s->beacon.stop();
		}
		if (vpsMode) {
			const QJsonObject &o = irlInfo;
			std::string host = o.value("host").toString().toStdString();
			std::string key = o.value("key").toString().toStdString();
			std::string pass = o.value("pass").toString().toStdString();
			if (o.value("ready").toBool() && !host.empty() && !key.empty() && pass.size() >= 10) {
				setStatus(s, std::string(T("Phone.Status.Connecting")) + " " + phone.name + " (IRL)…");
				// verso OBS basta poco margine (rete fissa); il telefono usa il suo («latency»)
				int latencyUs = o.value("read_latency").toInt(o.value("latency").toInt(1500)) * 1000;
				std::string url = "srt://" + host + ":" + std::to_string(o.value("srt_port").toInt(9001)) +
						  "?streamid=read:irl/" + key + "&passphrase=" + pass +
						  "&pbkeylen=16&latency=" + std::to_string(latencyUs) +
						  "&connect_timeout=5000";
				obs_log(LOG_INFO, "IRL: prendo la diretta dalla VPS %s", host.c_str());
				connected = s->receiver.runSrt(url, cb, runError);
				if (!connected)
					obs_log(LOG_WARNING, "IRL: VPS non collegata: %s", runError.c_str());
			} else {
				runError = "VPS IRL non raggiungibile";
				obs_log(LOG_WARNING, "IRL: VPS non pronta nei dati del cloud");
			}
		}
		// Sulla stessa rete: collegamento diretto (il più veloce). Altrimenti, o se non risponde,
		// attraverso il ponte via internet (telefono col 5G / 4G o su un'altra rete).
		if (!srtMode && !vpsMode && sameNet && phone.port > 0)
			connected = s->receiver.run(ips, phone.port, phone.pass, cb, runError);
		bool stopping;
		{
			std::lock_guard<std::mutex> lock(s->mutex);
			stopping = s->stop;
		}
		if (!srtMode && !vpsMode && !connected && !stopping && switches::relay) {
			QString terr;
			QString token = Auth::instance().accessToken(terr);
			if (!token.isEmpty()) {
				setStatus(s, std::string(T("Phone.Status.Connecting")) + " " + phone.name + " (via internet)…");
				std::string relayError;
				std::string devEnc = QUrl::toPercentEncoding(QString::fromStdString(phone.id)).toStdString();
				// Prima il ponte sulla nostra VPS (più diretto e senza i limiti di Cloudflare): il telefono
				// aspetta su tutti e due. Se lì il telefono non c'è o la VPS non risponde, Cloudflare.
				HttpResponse pr = http_request("GET", std::string(PRIMECAST_FILES_URL) + "/v1/irl/pipe?dev=" + devEnc,
							       {{"Authorization", "Bearer " + token.toStdString()}}, "");
				QJsonObject po = pr.ok() ? QJsonDocument::fromJson(QByteArray::fromStdString(pr.body)).object()
							 : QJsonObject();
				if (po.value("ready").toBool() && !po.value("url").toString().isEmpty()) {
					std::string vurl = po.value("url").toString().toStdString() + "?role=pc&dev=" + devEnc +
							   "&t=" + QUrl::toPercentEncoding(po.value("ticket").toString()).toStdString();
					obs_log(LOG_INFO, "via internet: provo il ponte sulla VPS");
					connected = s->receiver.runRelay(vurl, "", phone.pass, cb, relayError);
					if (!connected)
						obs_log(LOG_INFO, "ponte VPS non usato (%s): provo Cloudflare", relayError.c_str());
				}
				{
					std::lock_guard<std::mutex> lock(s->mutex);
					stopping = s->stop;
				}
				if (!connected && !stopping) {
					relayError.clear();
					std::string url = std::string(PRIMECAST_FILES_URL) + "/v1/pipe?role=pc&dev=" + devEnc;
					obs_log(LOG_INFO, "via internet: ponte Cloudflare");
					connected = s->receiver.runRelay(url, "Bearer " + token.toStdString(), phone.pass, cb,
									 relayError);
				}
				if (!connected)
					runError = runError.empty() ? relayError : runError + " / " + relayError;
			}
		}
		// Il telefono si è fermato: l'immagine si toglie. Se invece la rete è caduta a metà, si mostra
		// «Segnale perso» finché non torna (meglio di un'immagine bloccata o di un buco nella scena).
		bool stoppedNow;
		{
			std::lock_guard<std::mutex> lock(s->mutex);
			stoppedNow = s->stop;
		}
		s->receiving = false;
		if (connected && !stoppedNow && !micOnly) {
			showLost(s, phone.name);
			s->lostAt = os_gettime_ns();
		} else {
			showEmpty(s);
		}
		{
			// Si lascia il telefono: le fonti che lo ricevevano da qui se lo riprendono da sole.
			std::lock_guard<std::mutex> lock(sourcesMutex);
			auto h = holders.find(phoneId);
			if (h != holders.end() && h->second == s)
				holders.erase(h);
			for (PhoneSource *f : sources)
				if (f != s && f->following == phoneId) {
					f->following.clear();
					obs_source_output_video(f->self, nullptr);
				}
		}
		if (connected) {
			obs_log(LOG_INFO, "telefono scollegato");
			setStatus(s, T("Phone.Status.Waiting"));
		} else if (srtWaited) {
			// in ascolto senza che il telefono arrivasse: si ricontrolla e si torna ad aspettare
		} else {
			setStatus(s, std::string(T("Phone.Status.CantConnect")) + " " + phone.name + ": " + runError);
		}
		if (waitOrStop(s, connected ? 500 : 2000))
			break;
	}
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
	bool changed;
	{
		std::lock_guard<std::mutex> lock(s->mutex);
		std::string w = obs_data_get_string(settings, "phone");
		changed = w != s->wanted;
		s->wanted = w;
	}
	// misura scelta a mano: vale finché il telefono non manda la sua immagine
	uint32_t ew = (uint32_t)obs_data_get_int(settings, "empty_w"), eh = (uint32_t)obs_data_get_int(settings, "empty_h");
	if (ew && eh && (ew != s->savedW || eh != s->savedH)) {
		s->savedW = ew;
		s->savedH = eh;
		if (!s->receiving) {
			s->lastW = ew;
			s->lastH = eh;
			showEmpty(s);
		}
	}
	if (changed) {
		std::lock_guard<std::mutex> lock(s->mutex);
		s->receiver.abort(); // si ricollega al telefono scelto
	}
	wake(s);
}

void *phone_create(obs_data_t *settings, obs_source_t *source)
{
	auto *s = new PhoneSource();
	s->self = source;
	// Ogni immagine si mostra appena arriva: niente attesa per allinearle (bassa latenza).
	obs_source_set_async_unbuffered(source, true);
	{
		std::lock_guard<std::mutex> lock(s->mutex);
		s->wanted = obs_data_get_string(settings, "phone");
	}
	s->lastW = (uint32_t)obs_data_get_int(settings, "empty_w");
	s->lastH = (uint32_t)obs_data_get_int(settings, "empty_h");
	showEmpty(s); // la fonte ha subito la sua misura, anche prima che il telefono si colleghi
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
		for (auto it = holders.begin(); it != holders.end();)
			it = it->second == s ? holders.erase(it) : std::next(it);
	}
	{
		std::lock_guard<std::mutex> lock(s->mutex);
		s->stop = true;
		s->receiver.abort();
	}
	s->cv.notify_all();
	if (s->worker.joinable())
		s->worker.join();
	delete s;
}

// Al salvataggio la misura dell'ultima immagine del telefono diventa quella del riquadro vuoto
void phone_save(void *data, obs_data_t *settings)
{
	auto *s = static_cast<PhoneSource *>(data);
	uint32_t w = s->lastW.load(), h = s->lastH.load();
	if (w >= 16 && h >= 16) {
		obs_data_set_int(settings, "empty_w", w);
		obs_data_set_int(settings, "empty_h", h);
		s->savedW = w;
		s->savedH = h;
	}
}

void phone_defaults(obs_data_t *settings)
{
	obs_data_set_default_string(settings, "phone", "");
	obs_data_set_default_int(settings, "empty_w", 1920);
	obs_data_set_default_int(settings, "empty_h", 1080);
}

bool phone_refresh_clicked(obs_properties_t *, obs_property_t *, void *data)
{
	auto *s = static_cast<PhoneSource *>(data);
	wake(s);
	// Un attimo per lasciare arrivare la risposta prima di ridisegnare le proprietà.
	std::this_thread::sleep_for(std::chrono::milliseconds(700));
	return true;
}

// Lampo e bip: misura e corregge da sola la sincronia audio-video di questa fonte
bool phone_sync_clicked(obs_properties_t *, obs_property_t *, void *data)
{
	auto *s = static_cast<PhoneSource *>(data);
	if (!s || !s->self)
		return false;
	std::string key;
	{
		std::lock_guard<std::mutex> lock(s->mutex);
		key = s->syncKey;
	}
	phoneSyncOpen(s->self, key.c_str());
	return false;
}

obs_properties_t *phone_properties(void *data)
{
	auto *s = static_cast<PhoneSource *>(data);
	obs_properties_t *props = obs_properties_create();

	obs_property_t *list = obs_properties_add_list(props, "phone", T("Phone.Device"), OBS_COMBO_TYPE_LIST,
						       OBS_COMBO_FORMAT_STRING);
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
	obs_properties_add_button(props, "avsync", T("Phone.Sync"), phone_sync_clicked);
	obs_properties_add_int(props, "empty_w", T("Phone.EmptyW"), 16, 7680, 1);
	obs_properties_add_int(props, "empty_h", T("Phone.EmptyH"), 16, 7680, 1);

	obs_property_t *help = obs_properties_add_text(props, "help", T("Phone.Help"), OBS_TEXT_INFO);
	obs_property_text_set_info_word_wrap(help, true);
	return props;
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
	info.output_flags = OBS_SOURCE_ASYNC_VIDEO | OBS_SOURCE_AUDIO | OBS_SOURCE_DO_NOT_DUPLICATE;
	info.icon_type = OBS_ICON_TYPE_CAMERA;
	info.get_name = phone_get_name;
	info.create = phone_create;
	info.destroy = phone_destroy;
	info.update = phone_update;
	info.get_defaults = phone_defaults;
	info.save = phone_save;
	info.get_properties = phone_properties;
	obs_register_source(&info);
}
