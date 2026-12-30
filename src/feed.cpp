#include "i18n.hpp"
#include "safe_file.hpp"
#include <QMap>
#include <QRegularExpression>
#include "feed.hpp"
#include "config.hpp"
#include "auth.hpp"
#include "http.hpp"
#include "twitch.hpp"
#include "websocket.hpp"

#include <obs-frontend-api.h>
#include <obs-module.h>
#include <plugin-support.h>
#include <util/platform.h>

#include <QApplication>
#include <QCryptographicHash>
#include <QDateTime>
#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QJsonDocument>
#include <QLocale>
#include <QMetaObject>
#include <QPainter>
#include <QPainterPath>
#include <QImage>
#include <QTimer>
#include <QUrl>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <mutex>
#include <thread>

#ifdef _WIN32
#include <wincrypt.h>
#endif

namespace {

QString L(const char *key)
{
	return QString::fromUtf8(obs_module_text(key));
}

QString configFile(const char *name)
{
	char *path = obs_module_config_path(name);
	QString out = QString::fromUtf8(path ? path : "");
	bfree(path);
	return out;
}

QByteArray protect(const QByteArray &plain)
{
#ifdef _WIN32
	DATA_BLOB in{(DWORD)plain.size(), (BYTE *)plain.data()};
	DATA_BLOB out{};
	if (!CryptProtectData(&in, L"Prime Broadcaster", nullptr, nullptr, nullptr, CRYPTPROTECT_UI_FORBIDDEN, &out))
		return QByteArray();
	QByteArray r((const char *)out.pbData, (int)out.cbData);
	LocalFree(out.pbData);
	return r;
#else
	return plain;
#endif
}

QByteArray unprotect(const QByteArray &data)
{
#ifdef _WIN32
	DATA_BLOB in{(DWORD)data.size(), (BYTE *)data.data()};
	DATA_BLOB out{};
	if (!CryptUnprotectData(&in, nullptr, nullptr, nullptr, nullptr, CRYPTPROTECT_UI_FORBIDDEN, &out))
		return QByteArray();
	QByteArray r((const char *)out.pbData, (int)out.cbData);
	LocalFree(out.pbData);
	return r;
#else
	return data;
#endif
}

qint64 now()
{
	return QDateTime::currentSecsSinceEpoch();
}

qint64 parseTime(const QString &iso)
{
	QDateTime t = QDateTime::fromString(iso, Qt::ISODateWithMs);
	if (!t.isValid())
		t = QDateTime::fromString(iso, Qt::ISODate);
	return t.isValid() ? t.toSecsSinceEpoch() : now();
}

QString tierName(const QString &tier)
{
	if (tier == "2000")
		return "Tier 2";
	if (tier == "3000")
		return "Tier 3";
	if (tier.compare("prime", Qt::CaseInsensitive) == 0)
		return "Prime";
	return "Tier 1";
}

QString number(double v)
{
	return QLocale(QLocale::Italian).toString((qlonglong)v);
}

const QStringList KNOWN_BOTS = {"streamelements",
				"nightbot",
				"moobot",
				"streamlabs",
				"soundalerts",
				"commanderroot",
				"wizebot",
				"fossabot",
				"sery_bot",
				"kofistreambot",
				"botrixoficial",
				"streamstickers",
				"pokemoncommunitygame"};

struct Worker {
	std::mutex mutex;
	std::condition_variable cv;
	bool stop = false;
	std::thread eventsub;
	std::thread se;
	std::thread sl;
	std::thread stats;
	pbws::WebSocket *subWs = nullptr;
	pbws::WebSocket *seWs = nullptr;
	pbws::WebSocket *slWs = nullptr;
	std::atomic<bool> seWanted{false};
	std::atomic<bool> esActive{false}; // EventSub di Twitch attivo: follow/sub/bit/raid arrivano da lì
	QString seToken;
	QString slToken;
};

Worker *w = nullptr;

bool waitStop(int seconds)
{
	std::unique_lock<std::mutex> lock(w->mutex);
	w->cv.wait_for(lock, std::chrono::seconds(seconds), [] { return w->stop; });
	return w->stop;
}

} // namespace

Feed &Feed::instance()
{
	static Feed f;
	return f;
}

// --- impostazioni e storico ---------------------------------------------------------------------

void Feed::load()
{
	QFile f(configFile("feed.json"));
	if (f.open(QIODevice::ReadOnly)) {
		QJsonObject o = QJsonDocument::fromJson(f.readAll()).object();
		QJsonObject s = o.value("settings").toObject();
		cfg.hidden = s.value("hidden").toVariant().toStringList();
		cfg.minBits = s.value("minBits").toInt(1);
		cfg.minRaid = s.value("minRaid").toInt(1);
		cfg.minTip = s.value("minTip").toDouble(0);
		cfg.highlight = s.value("highlight").toDouble(5);
		cfg.hideBots = s.value("hideBots").toBool(true);
		cfg.groupGifts = s.value("groupGifts").toBool(true);
		cfg.sound = s.value("sound").toBool(false);
		cfg.showHeader = s.value("showHeader").toBool(true);
		cfg.showCounters = s.value("showCounters").toBool(true);
		cfg.onPhone = s.value("onPhone").toBool(true);
		cfg.seAsked = s.value("seAsked").toBool(false);
		cfg.noTips = s.value("noTips").toString();
		cfg.seName = s.value("seName").toString();
		cfg.slName = s.value("slName").toString();
		cfg.zoom = s.value("zoom").toDouble(1.0);
		owner = o.value("owner").toString();
		qint64 limit = now() - 30 * 24 * 3600;
		// Versione 2: regali raggruppati e testi puliti; gli eventi vecchi si riprendono da StreamElements
		const QJsonArray oldEvents = o.value("v").toInt() >= 4 ? o.value("events").toArray() : QJsonArray();
		if (o.value("v").toInt() < 4) // immagini vecchie salvate male (es. di chi riceveva il regalo): si riscaricano
			QDir(configFile("avatars")).removeRecursively();
		for (const auto &v : oldEvents) {
			QJsonObject e = v.toObject();
			FeedEvent ev;
			ev.id = e.value("id").toString();
			ev.type = e.value("type").toString();
			ev.userId = e.value("uid").toString();
			ev.login = e.value("login").toString();
			ev.name = e.value("name").toString();
			ev.what = e.value("what").toString();
			ev.msg = e.value("msg").toString();
			ev.avatarUrl = e.value("avatar").toString();
			ev.seId = e.value("se").toString();
			ev.seRaw = e.value("seRaw").toString();
			ev.value = e.value("value").toDouble();
			ev.time = (qint64)e.value("time").toDouble();
			if (ev.time >= limit)
				list.push_back(ev);
		}
	}
	QFile t(configFile("se.dat"));
	if (t.open(QIODevice::ReadOnly))
		cfg.seToken = QString::fromUtf8(unprotect(t.readAll()));
	QFile t2(configFile("sl.dat"));
	if (t2.open(QIODevice::ReadOnly))
		cfg.slToken = QString::fromUtf8(unprotect(t2.readAll()));
}

void Feed::save()
{
	QJsonObject s;
	s["hidden"] = QJsonArray::fromStringList(cfg.hidden);
	s["minBits"] = cfg.minBits;
	s["minRaid"] = cfg.minRaid;
	s["minTip"] = cfg.minTip;
	s["highlight"] = cfg.highlight;
	s["hideBots"] = cfg.hideBots;
	s["groupGifts"] = cfg.groupGifts;
	s["sound"] = cfg.sound;
	s["showHeader"] = cfg.showHeader;
	s["showCounters"] = cfg.showCounters;
	s["onPhone"] = cfg.onPhone;
	s["seAsked"] = cfg.seAsked;
	s["noTips"] = cfg.noTips;
	s["seName"] = cfg.seName;
	s["slName"] = cfg.slName;
	s["zoom"] = cfg.zoom;
	QJsonArray arr;
	for (const FeedEvent &e : list) {
		QJsonObject o;
		o["id"] = e.id;
		o["type"] = e.type;
		o["uid"] = e.userId;
		o["login"] = e.login;
		o["name"] = e.name;
		o["what"] = e.what;
		o["msg"] = e.msg;
		o["avatar"] = e.avatarUrl;
		o["se"] = e.seId;
		o["seRaw"] = e.seRaw;
		o["value"] = e.value;
		o["time"] = (double)e.time;
		arr.append(o);
	}
	QJsonObject o;
	o["settings"] = s;
	o["events"] = arr;
	o["v"] = 4;
	o["owner"] = owner;
	pbSaveFile(configFile("feed.json"), QJsonDocument(o).toJson(QJsonDocument::Compact));
	if (cfg.seToken.isEmpty())
		QFile::remove(configFile("se.dat"));
	else
		pbSaveFile(configFile("se.dat"), protect(cfg.seToken.toUtf8()));
	if (cfg.slToken.isEmpty())
		QFile::remove(configFile("sl.dat"));
	else
		pbSaveFile(configFile("sl.dat"), protect(cfg.slToken.toUtf8()));
}

// I collegamenti a StreamElements («se») e Streamlabs («sl») sono salvati anche nell'account (server nostro),
// così su ogni PC basta entrare con Prime Broadcaster e il feed funziona senza ricollegare niente.
static void pushSecret(const char *which, const QString &value)
{
	std::string name = which;
	std::thread([name, value]() {
		QString err;
		QString token = Auth::instance().accessToken(err);
		if (token.isEmpty())
			return;
		HttpHeaders h = {{"Authorization", "Bearer " + token.toStdString()}, {"Content-Type", "application/json"}};
		std::string url = std::string(PRIMECAST_FILES_URL) + "/v1/secret/" + name;
		HttpResponse r = value.isEmpty()
					 ? http_request("DELETE", url, h)
					 : http_request("PUT", url, h,
							QJsonDocument(QJsonObject{{"value", value}}).toJson(QJsonDocument::Compact).toStdString());
		if (!r.ok())
			obs_log(LOG_WARNING, "feed: collegamento %s non salvato nell'account (%d)", name.c_str(), r.status);
	}).detach();
}

// Quello che si salva nell'account per Streamlabs quando c'è solo il codice (incollato a mano)
static QString streamlabsSecret(const FeedSettings &s)
{
	return QString::fromUtf8(QJsonDocument(QJsonObject{{"socket", s.slToken}, {"name", s.slName}}).toJson(QJsonDocument::Compact));
}

void Feed::checkOwner()
{
	QString me = Auth::instance().userId();
	if (me.isEmpty() || me == owner)
		return;
	bool hadOwner = !owner.isEmpty() || !list.empty();
	owner = me;
	if (!hadOwner) { // prima volta: gli eventi già salvati sono di questo account
		save();
		return;
	}
	obs_log(LOG_INFO, "feed: cambiato account, tolgo gli eventi e StreamElements dell'account di prima");
	list.clear();
	FeedSettings s = cfg;
	s.seToken.clear(); // quelli giusti (se ci sono) arrivano dall'account nuovo con syncDonations
	s.seName.clear();
	s.slToken.clear();
	s.slName.clear();
	setSettings(s, false);
	if (w) {
		std::lock_guard<std::mutex> lock(w->mutex);
		if (w->subWs)
			w->subWs->abort(); // si ricollega agli eventi del canale nuovo
	}
	emit changed();
	reloadHistory();
}

void Feed::syncDonations(std::function<void(bool)> done)
{
	checkOwner();
	const QString who = Auth::instance().userId();
	std::thread([this, done, who]() {
		QString err;
		QString token = Auth::instance().accessToken(err);
		HttpResponse r, r2;
		HttpHeaders h{{"Authorization", "Bearer " + token.toStdString()}};
		if (!token.isEmpty()) {
			r = http_request("GET", std::string(PRIMECAST_FILES_URL) + "/v1/secret/se", h);
			r2 = http_request("GET", std::string(PRIMECAST_FILES_URL) + "/v1/secret/sl", h);
		}
		if (token.isEmpty() || !r.ok()) {
			QMetaObject::invokeMethod(this, [this, done]() {
				seSynced = true;
				if (done)
					done(false);
			});
			return;
		}
		auto valueOf = [](const HttpResponse &x) {
			return QJsonDocument::fromJson(QByteArray::fromStdString(x.body)).object().value("value").toString();
		};
		QString remote = valueOf(r);
		// StreamElements salvato nell'account ma di un altro canale (prima un errore lo copiava dall'account
		// usato prima su questo PC): si toglie, così non arrivano gli eventi di un altro canale
		// (subito dopo un accesso il collegamento a Twitch è ancora per un attimo quello di prima: fa fede l'accesso)
		QString twitchId = Auth::instance().platformUserId();
		if (twitchId.isEmpty())
			twitchId = Twitch::instance().broadcasterId();
		if (!remote.isEmpty() && !twitchId.isEmpty() && Auth::instance().platform() == "twitch") {
			HttpResponse me = http_request("GET", "https://api.streamelements.com/kappa/v2/channels/me",
						       {{"Authorization", "Bearer " + remote.toStdString()}});
			QString provider = QJsonDocument::fromJson(QByteArray::fromStdString(me.body)).object().value("providerId").toString();
			if (me.ok() && !provider.isEmpty() && provider != twitchId && who == Auth::instance().userId()) {
				obs_log(LOG_INFO, "feed: StreamElements salvato nell'account è di un altro canale, lo tolgo");
				pushSecret("se", "");
				remote.clear();
			}
		}
		bool slKnown = r2.ok();
		QJsonObject sl = QJsonDocument::fromJson(valueOf(r2).toUtf8()).object();
		QMetaObject::invokeMethod(this, [this, remote, slKnown, sl, done, who]() {
			if (who != Auth::instance().userId())
				return; // intanto si è passati a un altro account: queste sono le donazioni di quello di prima
			seSynced = true;
			FeedSettings s = cfg;
			bool mine = owner == Auth::instance().userId();
			// c'era solo su questo PC: lo salvo anche nell'account (solo se è di questo account)
			if (!remote.isEmpty())
				s.seToken = remote;
			else if (!cfg.seToken.isEmpty() && mine)
				pushSecret("se", cfg.seToken);
			QString socket = sl.value("socket").toString();
			if (!socket.isEmpty()) {
				s.slToken = socket;
				s.slName = sl.value("name").toString();
			} else if (slKnown && !cfg.slToken.isEmpty() && mine) {
				pushSecret("sl", streamlabsSecret(cfg));
			}
			if (s.seToken != cfg.seToken || s.slToken != cfg.slToken || s.slName != cfg.slName) {
				setSettings(s, false);
				reloadHistory();
			}
			if (done)
				done(true);
		});
	}).detach();
}

void Feed::linkStreamlabs(const QJsonObject &link)
{
	FeedSettings s = cfg;
	s.slToken = link.value("socket").toString();
	s.slName = link.value("name").toString();
	pushSecret("sl", s.slToken.isEmpty() ? QString() : QString::fromUtf8(QJsonDocument(link).toJson(QJsonDocument::Compact)));
	setSettings(s, false);
	if (!s.slToken.isEmpty() && !link.value("access").toString().isEmpty())
		QTimer::singleShot(4000, this, [this]() { reloadHistory(); }); // prima si salva nell'account, poi lo storico
}

void Feed::setSettings(const FeedSettings &s, bool share)
{
	bool seChanged = s.seToken != cfg.seToken;
	bool slChanged = s.slToken != cfg.slToken;
	if (seChanged && share)
		pushSecret("se", s.seToken);
	cfg = s;
	if (seChanged)
		seExpired = false;
	if (slChanged)
		slExpired = false;
	save();
	if ((seChanged || slChanged) && w) {
		std::lock_guard<std::mutex> lock(w->mutex);
		w->seToken = cfg.seToken;
		w->slToken = cfg.slToken;
		w->seWanted = !cfg.seToken.isEmpty();
		if (seChanged && w->seWs)
			w->seWs->abort();
		if (slChanged && w->slWs)
			w->slWs->abort();
		if (seChanged && w->subWs) // con StreamElements gli eventi arrivano da lì (e si possono rimandare)
			w->subWs->abort();
	}
	emit changed();
}

void Feed::toggleType(const QString &type)
{
	if (cfg.hidden.contains(type))
		cfg.hidden.removeAll(type);
	else
		cfg.hidden << type;
	save();
	emit changed();
}

bool Feed::isBig(const FeedEvent &e) const
{
	double h = std::max(0.5, cfg.highlight);
	if (e.type == "bits")
		return e.value / 100.0 >= h;
	if (e.type == "tip")
		return e.value >= h;
	if (e.type == "gift")
		return e.value * 4.0 >= h;
	if (e.type == "raid")
		return e.value >= 10;
	return false;
}

std::vector<FeedEvent> Feed::visible() const
{
	std::vector<FeedEvent> out;
	for (auto it = list.rbegin(); it != list.rend(); ++it) {
		const FeedEvent &e = *it;
		if (cfg.hidden.contains(e.type))
			continue;
		if (e.type == "bits" && e.value < cfg.minBits)
			continue;
		if (e.type == "raid" && e.value < cfg.minRaid)
			continue;
		if (e.type == "tip" && e.value < cfg.minTip)
			continue;
		if (cfg.hideBots && e.type == "follow") {
			QString l = e.login.toLower();
			if (KNOWN_BOTS.contains(l) || l.endsWith("bot") || l.endsWith("_bot"))
				continue;
		}
		FeedEvent c = e;
		c.big = isBig(e);
		out.push_back(c);
	}
	return out;
}

static bool isSingleGift(const FeedEvent &x)
{
	return x.value <= 1 && (x.what.contains(QString::fromUtf8("→")) || x.what.contains("abbonamento a "));
}

void Feed::add(FeedEvent e)
{
	if (e.id.isEmpty())
		e.id = QString::number(QDateTime::currentMSecsSinceEpoch()) + e.type + e.login;
	for (const FeedEvent &x : list)
		if (x.id == e.id)
			return;
	if (e.time == 0)
		e.time = now();
	// Dallo storico contano (timer maratona, subgoal) solo quelli successi da quando OBS è aperto. Prima, mentre lo
	// storico si ricaricava, non partiva nessun avviso: una sub arrivata in quei secondi non veniva contata.
	if (!inPast || e.time >= startedAt)
		emit incoming(e);
	// Regali: ogni «pacchetto» resta una riga sua, come su StreamElements.
	// Un regalo di 5 sub arriva come una riga «ha regalato 5 sub» più 5 singoli (uno per chi lo riceve):
	// i singoli che appartengono al pacchetto non si mostrano. Un regalo a una persona sola resta
	// «ha regalato una sub → Nome». Pacchetti diversi (anche della stessa persona) non si sommano mai.
	if (e.type == "gift" && !e.login.isEmpty()) {
		bool single = isSingleGift(e);
		// stesso pacchetto = stessa persona e regali arrivati a pochi secondi l'uno dall'altro
		auto sameBurst = [&](const FeedEvent &x) {
			return x.type == "gift" && x.login.compare(e.login, Qt::CaseInsensitive) == 0 &&
			       std::llabs(x.time - e.time) <= 20;
		};
		if (single) {
			for (FeedEvent &x : list) {
				if (!sameBurst(x))
					continue;
				if (x.giftsMerged < 0) { // pacchetto ricostruito dai singoli: uno in più
					x.value += 1;
					x.what = L("Feed.Gift").arg((int)x.value);
				} else if (!isSingleGift(x)) { // pacchetto vero di Twitch: già contato
					if (x.giftsMerged >= (int)x.value)
						continue;
					x.giftsMerged++;
				} else { // due singoli insieme: diventano un pacchetto da 2
					x.value = 2;
					x.giftsMerged = -1;
					x.what = L("Feed.Gift").arg(2);
					x.msg.clear();
				}
				touched();
				return;
			}
		} else {
			// arriva il pacchetto vero: sostituisce quello ricostruito o i singoli dello stesso momento
			int counted = 0;
			for (auto it = list.begin(); it != list.end();) {
				if (sameBurst(*it) && (isSingleGift(*it) || it->giftsMerged < 0)) {
					counted += it->giftsMerged < 0 ? (int)it->value : 1;
					it = list.erase(it);
				} else {
					++it;
				}
			}
			e.giftsMerged = std::min(counted, (int)e.value); // singoli già arrivati di questo pacchetto
		}
	}
	// Un follow per persona: arriva sia da Twitch sia da StreamElements
	if (e.type == "follow" && !e.login.isEmpty())
		for (const FeedEvent &x : list)
			if (x.type == "follow" && x.login.compare(e.login, Qt::CaseInsensitive) == 0)
				return;
	// La stessa sub arriva spesso due volte (Twitch manda «sub» e «messaggio di sub», e anche StreamElements):
	// se lo stesso utente ha già una sub a pochi minuti, si tiene una riga sola con le informazioni più complete.
	if (e.type == "sub" && !e.login.isEmpty()) {
		for (FeedEvent &x : list) {
			// Twitch manda la «sub» al rinnovo e il «messaggio di sub» (con i mesi) quando la persona lo
			// condivide, anche ore dopo: se una delle due è la sub semplice, si uniscono entro 2 giorni.
			bool plain = (x.value <= 1 && x.msg.isEmpty()) || (e.value <= 1 && e.msg.isEmpty());
			qint64 window = plain ? 48 * 3600 : 300;
			if (x.type == "sub" && x.login.compare(e.login, Qt::CaseInsensitive) == 0 &&
			    std::llabs(x.time - e.time) < window) {
				if (e.value > x.value || (x.msg.isEmpty() && !e.msg.isEmpty())) {
					x.value = std::max(x.value, e.value);
					if (e.value >= x.value)
						x.what = e.what;
					if (!e.msg.isEmpty())
						x.msg = e.msg;
				}
				if (x.seId.isEmpty())
					x.seId = e.seId;
				if (x.seRaw.isEmpty())
					x.seRaw = e.seRaw;
				touched();
				return;
			}
		}
	}
	list.insert(std::upper_bound(list.begin(), list.end(), e, [](const FeedEvent &a, const FeedEvent &b) { return a.time < b.time; }), e);
	qint64 limit = now() - 30 * 24 * 3600;
	while (!list.empty() && (list.front().time < limit || list.size() > 2000))
		list.erase(list.begin());
	// contatori della sessione (dall'inizio della live, o da quando OBS è aperto)
	if (e.time >= (liveSince ? liveSince : now() - 60)) {
		if (e.type == "follow")
			sessionFollows++;
		else if (e.type == "sub")
			sessionSubs++;
		else if (e.type == "gift")
			sessionSubs += (int)e.value;
		else if (e.type == "bits")
			sessionBits += (int)e.value;
	}
	if (!e.avatarUrl.isEmpty() || !e.userId.isEmpty() || e.type == "gift")
		fetchAvatar(e.userId.isEmpty() ? e.login : e.userId, e.avatarUrl);
	touched();
	if (!inPast)
		emit statsChanged();
}

// Tutto lo storico insieme: un salvataggio e un ridisegno soli. Uno per evento (100 volte il file intero) bloccava OBS
// per più di mezzo secondo a ogni avvio.
void Feed::addPast(const std::vector<FeedEvent> &past)
{
	inPast = true;
	for (const FeedEvent &e : past)
		add(e);
	inPast = false;
	if (!pastTouched)
		return;
	pastTouched = false;
	touched();
	emit statsChanged();
}

// Qualcosa è cambiato: si avvisa subito e si salva tra un attimo, una volta sola anche se arrivano in tanti
void Feed::touched()
{
	if (inPast) {
		pastTouched = true;
		return;
	}
	if (!saveTimer) {
		saveTimer = new QTimer(this);
		saveTimer->setSingleShot(true);
		connect(saveTimer, &QTimer::timeout, this, [this]() { save(); });
	}
	if (!saveTimer->isActive())
		saveTimer->start(1500);
	emit changed();
}

void Feed::setStatus(const QString &s)
{
	statusText = s;
	emit changed();
}

// --- avatar --------------------------------------------------------------------------------------

QPixmap Feed::avatar(const FeedEvent &e)
{
	QString key = e.userId.isEmpty() ? e.login : e.userId;
	return avatars.value(key);
}

QPixmap Feed::channelAvatar(const QString &key, const QString &url)
{
	fetchAvatar(key, url);
	return avatars.value(key);
}

void Feed::fetchAvatar(const QString &key, const QString &knownUrl)
{
	if (key.isEmpty() || avatars.contains(key) || avatarPending.contains(key))
		return;
	avatarPending << key;
	QString dir = configFile("avatars");
	QDir().mkpath(dir);
	QString file = dir + "/" +
		       QString::fromLatin1(QCryptographicHash::hash(key.toUtf8(), QCryptographicHash::Sha1).toHex()) +
		       ".img";
	std::thread([this, key, knownUrl, file]() {
		QString url = knownUrl;
		if (!QFileInfo(file).isFile() ||
		    QFileInfo(file).lastModified().secsTo(QDateTime::currentDateTime()) > 7 * 24 * 3600) {
			if (url.isEmpty() && Twitch::instance().linked()) {
				QJsonObject out;
				bool numeric = false;
				key.toLongLong(&numeric);
				if (Twitch::instance().helix("GET", (numeric ? "users?id=" : "users?login=") + key, {},
							     &out)) {
					QJsonArray d = out.value("data").toArray();
					if (!d.isEmpty())
						url = d.at(0).toObject().value("profile_image_url").toString();
				}
			}
			if (!url.isEmpty())
				http_download(url.toStdString(), {}, QDir::toNativeSeparators(file).toStdWString(),
					      nullptr);
		}
		// Si prepara qui, fuori dall'interfaccia: con cento foto insieme OBS si fermava
		const int size = 72; // nitida anche su schermi ad alta densità
		QImage round;
		const QImage src(file);
		if (!src.isNull()) {
			round = QImage(size, size, QImage::Format_ARGB32_Premultiplied);
			round.fill(Qt::transparent);
			QPainter p(&round);
			p.setRenderHint(QPainter::Antialiasing);
			QPainterPath path;
			path.addEllipse(0, 0, size, size);
			p.setClipPath(path);
			// rimpicciolita con la media dei pixel, non a scalini; se non è quadrata si tiene il centro
			const QImage fit = src.scaled(size, size, Qt::KeepAspectRatioByExpanding, Qt::SmoothTransformation);
			p.drawImage((size - fit.width()) / 2, (size - fit.height()) / 2, fit);
		}
		QMetaObject::invokeMethod(this, [this, key, round]() {
			avatarPending.removeAll(key);
			if (round.isNull())
				return;
			avatars[key] = QPixmap::fromImage(round);
			if (avatarsWaiting) // le foto arrivano a gruppi: un avviso solo
				return;
			avatarsWaiting = true;
			QTimer::singleShot(150, this, [this]() {
				avatarsWaiting = false;
				emit changed();
			});
		});
	}).detach();
}

// --- Twitch: EventSub (WebSocket) ------------------------------------------------------------------

static bool subscribe(const QString &session, const char *type, const char *version, const QJsonObject &condition)
{
	QJsonObject transport;
	transport["method"] = "websocket";
	transport["session_id"] = session;
	QJsonObject body;
	body["type"] = type;
	body["version"] = version;
	body["condition"] = condition;
	body["transport"] = transport;
	return Twitch::instance().helix("POST", "eventsub/subscriptions", body, nullptr);
}

static FeedEvent fromEventSub(const QString &type, const QJsonObject &ev, const QString &msgId)
{
	FeedEvent e;
	e.id = "es-" + msgId;
	e.userId = ev.value("user_id").toString();
	e.login = ev.value("user_login").toString();
	e.name = ev.value("user_name").toString();
	if (type == "channel.follow") {
		e.type = "follow";
		e.what = L("Feed.Follow");
		e.time = parseTime(ev.value("followed_at").toString());
	} else if (type == "channel.subscribe") {
		e.type = "sub";
		e.value = 1;
		e.what = L("Feed.Sub").arg(tierName(ev.value("tier").toString()));
		e.tier = ev.value("tier").toString();
		if (ev.value("is_gift").toBool())
			e.type = "giftsub"; // il singolo sub regalato (di solito raggruppato)
	} else if (type == "channel.subscription.message") {
		e.type = "sub";
		int months = ev.value("cumulative_months").toInt(1);
		e.value = months;
		e.what = L("Feed.Resub").arg(tierName(ev.value("tier").toString())).arg(months);
		e.tier = ev.value("tier").toString();
		e.msg = ev.value("message").toObject().value("text").toString();
	} else if (type == "channel.subscription.gift") {
		e.type = "gift";
		int total = ev.value("total").toInt(1);
		e.value = total;
		e.tier = ev.value("tier").toString();
		e.what = L("Feed.Gift").arg(total);
		if (ev.value("is_anonymous").toBool() || e.name.isEmpty())
			e.name = L("Feed.Anonymous");
	} else if (type == "channel.cheer") {
		e.type = "bits";
		int bits = ev.value("bits").toInt();
		e.value = bits;
		e.what = L("Feed.Bits").arg(number(bits));
		e.msg = ev.value("message").toString();
		if (ev.value("is_anonymous").toBool() || e.name.isEmpty())
			e.name = L("Feed.Anonymous");
	} else if (type == "channel.raid") {
		e.type = "raid";
		e.userId = ev.value("from_broadcaster_user_id").toString();
		e.login = ev.value("from_broadcaster_user_login").toString();
		e.name = ev.value("from_broadcaster_user_name").toString();
		int viewers = ev.value("viewers").toInt();
		e.value = viewers;
		e.what = L("Feed.Raid").arg(viewers);
	}
	return e;
}

static void eventSubLoop()
{
	Feed &feed = Feed::instance();
	QString url = "wss://eventsub.wss.twitch.tv/ws";
	int backoff = 3;
	while (!w->stop) {
		// Gli eventi di Twitch arrivano sempre da Twitch (dal canale collegato); StreamElements serve
		// per le donazioni, e per tutto il resto solo se Twitch non è collegato.
		w->esActive = false;
		if (!Twitch::instance().linked() || !Twitch::instance().hasFeedScopes()) {
			if (!w->seWanted)
				QMetaObject::invokeMethod(&feed, [&feed]() {
					if (!Twitch::instance().linked() || !Twitch::instance().hasFeedScopes())
						feed.setStatus(L("Feed.NeedTwitch") + "\n" + Twitch::instance().feedScopesInfo());
				});
			if (waitStop(10))
				break;
			continue;
		}
		pbws::WebSocket ws;
		{
			std::lock_guard<std::mutex> lock(w->mutex);
			if (w->stop)
				break;
			w->subWs = &ws;
		}
		std::string err;
		bool reconnecting = false;
		if (ws.open(url.toStdString(), "", err)) {
			std::string text;
			while (ws.receive(text)) {
				QJsonObject m = QJsonDocument::fromJson(QByteArray::fromStdString(text)).object();
				QJsonObject meta = m.value("metadata").toObject();
				QJsonObject payload = m.value("payload").toObject();
				QString kind = meta.value("message_type").toString();
				if (kind == "session_welcome") {
					backoff = 3;
					if (reconnecting)
						continue; // le iscrizioni passano da sole alla nuova sessione
					QString session = payload.value("session").toObject().value("id").toString();
					QString me = Twitch::instance().broadcasterId();
					QJsonObject cond;
					cond["broadcaster_user_id"] = me;
					QJsonObject followCond = cond;
					followCond["moderator_user_id"] = me;
					QJsonObject raidCond;
					raidCond["to_broadcaster_user_id"] = me;
					bool ok = subscribe(session, "channel.follow", "2", followCond);
					ok = subscribe(session, "channel.subscribe", "1", cond) && ok;
					ok = subscribe(session, "channel.subscription.message", "1", cond) && ok;
					ok = subscribe(session, "channel.subscription.gift", "1", cond) && ok;
					ok = subscribe(session, "channel.cheer", "1", cond) && ok;
					ok = subscribe(session, "channel.raid", "1", raidCond) && ok;
					w->esActive = true;
					obs_log(LOG_INFO, "feed: eventi Twitch del canale %s %s",
						Twitch::instance().login().toUtf8().constData(),
						ok ? "attivi" : "attivi in parte (mancano permessi)");
					QMetaObject::invokeMethod(&feed, [&feed, ok]() {
						feed.setStatus(ok ? QString() : L("Feed.PartialTwitch"));
					});
				} else if (kind == "session_reconnect") {
					url = payload.value("session").toObject().value("reconnect_url").toString();
					reconnecting = true;
					break;
				} else if (kind == "notification") {
					QString type = meta.value("subscription_type").toString();
					FeedEvent e = fromEventSub(type, payload.value("event").toObject(),
								   meta.value("message_id").toString());
					if (!e.type.isEmpty() && e.type != "giftsub") {
						obs_log(LOG_INFO, "feed: %s da %s (Twitch)",
							e.type.toUtf8().constData(), e.name.toUtf8().constData());
						QMetaObject::invokeMethod(&feed, [&feed, e]() { feed.add(e); });
					}
				} else if (kind == "revocation") {
					obs_log(LOG_WARNING, "feed: iscrizione revocata (%s)",
						payload.value("subscription")
							.toObject()
							.value("type")
							.toString()
							.toUtf8()
							.constData());
				}
			}
		} else {
			obs_log(LOG_WARNING, "feed: EventSub non raggiungibile (%s)", err.c_str());
		}
		{
			std::lock_guard<std::mutex> lock(w->mutex);
			w->subWs = nullptr;
		}
		ws.close();
		w->esActive = false;
		if (!reconnecting) {
			url = "wss://eventsub.wss.twitch.tv/ws";
			if (waitStop(backoff))
				break;
			backoff = std::min(backoff * 2, 60);
		}
	}
}

// --- StreamElements (socket.io) ---------------------------------------------------------------------

// StreamElements manda alcuni testi con i caratteri speciali codificati (&#39; al posto dell'apostrofo, ecc.)
static QString decodeHtml(QString t)
{
	static const QRegularExpression num("&#(x?)([0-9a-fA-F]+);");
	QRegularExpressionMatch m;
	int pos = 0;
	while ((m = num.match(t, pos)).hasMatch()) {
		bool ok = false;
		uint code = m.captured(2).toUInt(&ok, m.captured(1).isEmpty() ? 10 : 16);
		QString rep = ok ? QString::fromUcs4(reinterpret_cast<const char32_t *>(&code), 1) : m.captured(0);
		t.replace(m.capturedStart(), m.capturedLength(), rep);
		pos = m.capturedStart() + rep.size();
	}
	t.replace("&quot;", "\"").replace("&apos;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
	return t;
}

static FeedEvent fromStreamElements(const QJsonObject &a)
{
	FeedEvent e;
	QString type = a.value("type").toString();
	QJsonObject d = a.value("data").toObject();
	e.seId = a.value("_id").toString();
	e.seRaw = QString::fromUtf8(QJsonDocument(a).toJson(QJsonDocument::Compact));
	e.id = "se-" + e.seId;
	e.time = parseTime(a.value("createdAt").toString());
	e.name = d.value("displayName").toString(d.value("username").toString());
	e.login = d.value("username").toString().toLower();
	e.avatarUrl = d.value("avatar").toString();
	e.msg = decodeHtml(d.value("message").toString());
	double amount = d.value("amount").toDouble();
	if (type == "follower") {
		e.type = "follow";
		e.what = L("Feed.Follow");
	} else if (type == "subscriber") {
		if (d.value("gifted").toBool() && !d.value("sender").toString().isEmpty() && amount <= 1) {
			// sub regalata a una persona: «Sender ha regalato una sub a Nome»
			e.type = "gift";
			e.value = 1;
			QString to = e.name;
			e.name = d.value("sender").toString();
			e.login = e.name.toLower();
			e.what = TR("ha regalato un abbonamento a ") + to;
			e.tier = d.value("tier").toString();
			e.avatarUrl.clear(); // l'immagine nei dati è di chi la riceve, non di chi la regala
			if (e.msg.contains(" gifted a ", Qt::CaseInsensitive))
				e.msg.clear(); // è solo il testo automatico di Twitch
		} else if (d.value("bulkGifted").toBool() || (d.value("gifted").toBool() && amount > 1)) {
			e.type = "gift";
			e.name = d.value("sender").toString(e.name);
			e.value = std::max(1.0, amount);
			e.what = L("Feed.Gift").arg((int)e.value);
			e.tier = d.value("tier").toString();
		} else {
			e.type = "sub";
			e.value = std::max(1.0, amount);
			QString tier = tierName(d.value("tier").toString());
			e.tier = d.value("tier").toString();
			e.what = amount > 1 ? L("Feed.Resub").arg(tier).arg((int)amount) : L("Feed.Sub").arg(tier);
		}
	} else if (type == "cheer") {
		e.type = "bits";
		e.value = amount;
		e.what = L("Feed.Bits").arg(number(amount));
	} else if (type == "tip") {
		e.type = "tip";
		e.value = amount;
		QString cur = d.value("currency").toString("EUR");
		e.currency = cur;
		e.what =
			QLocale(QLocale::Italian).toCurrencyString(amount, cur == "EUR" ? QString::fromUtf8("€") : cur);
	} else if (type == "raid" || type == "host") {
		e.type = "raid";
		e.value = amount;
		e.what = L("Feed.Raid").arg((int)amount);
	} else if (type.contains("point", Qt::CaseInsensitive)) {
		// Punti canale riscattati
		e.type = "points";
		QString reward;
		for (const char *k : {"redemption", "rewardTitle", "title", "item", "reward"}) {
			QJsonValue v = d.value(k);
			reward = v.isObject() ? v.toObject().value("title").toString() : v.toString();
			if (!reward.isEmpty())
				break;
		}
		e.value = amount;
		e.what = reward.isEmpty() ? TR("ha riscattato un premio")
					  : TR("ha riscattato «%1»").arg(reward);
	} else if (!type.isEmpty() && !type.contains("gift", Qt::CaseInsensitive)) {
		// Tutto il resto (sponsorizzazioni, giveaway, merch, acquisti, beneficenza...) va in «Altro»
		static const QMap<QString, QString> names = {
			{"redemption", "riscatto nel negozio"}, {"merch", "merch"},       {"purchase", "acquisto"},
			{"charity", "beneficenza"},             {"giveaway", "giveaway"}, {"sponsorship", "sponsorizzazione"},
			{"perk", "premio"},                     {"grabtap", "GrabTap"}};
		e.type = "other";
		e.value = amount;
		QString what = names.value(type.toLower(), type);
		QString item = d.value("item").toString(d.value("title").toString());
		e.what = item.isEmpty() ? what : what + QString::fromUtf8(" · ") + item;
	}
	return e;
}

static void streamElementsLoop()
{
	Feed &feed = Feed::instance();
	int backoff = 3;
	while (!w->stop) {
		QString token;
		{
			std::lock_guard<std::mutex> lock(w->mutex);
			token = w->seToken;
		}
		if (token.isEmpty()) {
			if (waitStop(5))
				break;
			continue;
		}
		pbws::WebSocket ws;
		{
			std::lock_guard<std::mutex> lock(w->mutex);
			if (w->stop)
				break;
			w->seWs = &ws;
		}
		std::string err;
		std::atomic<bool> alive{true};
		std::thread pinger;
		if (ws.open("wss://realtime.streamelements.com/socket.io/?cluster=main&EIO=3&transport=websocket", "",
			    err)) {
			// socket.io: «2» ogni 20 secondi tiene vivo il collegamento
			pinger = std::thread([&]() {
				while (alive && !w->stop) {
					for (int i = 0; i < 20 && alive && !w->stop; i++)
						std::this_thread::sleep_for(std::chrono::seconds(1));
					if (alive && !ws.send("2"))
						break;
				}
			});
			std::string text;
			while (ws.receive(text)) {
				QString t = QString::fromStdString(text);
				if (t.startsWith("40")) {
					QJsonObject auth;
					auth["method"] = "jwt";
					auth["token"] = token;
					QJsonArray msg{QString("authenticate"), auth};
					ws.send("42" + QJsonDocument(msg).toJson(QJsonDocument::Compact).toStdString());
				} else if (t.startsWith("42")) {
					QJsonArray arr = QJsonDocument::fromJson(t.mid(2).toUtf8()).array();
					QString name = arr.at(0).toString();
					if (name == "authenticated") {
						backoff = 3;
						obs_log(LOG_INFO, "feed: StreamElements collegato (canale %s)",
							arr.at(1)
								.toObject()
								.value("channelId")
								.toString()
								.toUtf8()
								.constData());
						QMetaObject::invokeMethod(&feed, [&feed]() {
							feed.seOnline = true;
							feed.seExpired = false;
							feed.setStatus(QString());
						});
						// Storico: le attività degli ultimi 30 giorni (così il feed non parte vuoto)
						QString channel = arr.at(1).toObject().value("channelId").toString();
						std::thread([token, channel]() {
							QString after = QDateTime::currentDateTimeUtc().addDays(-30).toString(Qt::ISODate);
							std::string url = "https://api.streamelements.com/kappa/v2/activities/" +
									  channel.toStdString() + "?limit=100&after=" +
									  after.toStdString() +
									  "&types=follower&types=subscriber&types=tip&types=cheer&types=raid";
							HttpResponse r = http_request(
								"GET", url, {{"Authorization", "Bearer " + token.toStdString()}});
							QJsonArray list = QJsonDocument::fromJson(QByteArray::fromStdString(r.body)).array();
							obs_log(LOG_INFO, "feed: storico StreamElements %d attività (%d)", (int)list.size(),
								r.status);
							std::vector<FeedEvent> past;
							for (const QJsonValue &v : list) {
								FeedEvent e = fromStreamElements(v.toObject());
								// i follow arrivano già dallo storico di Twitch (niente doppioni)
								if (!e.type.isEmpty() && e.type != "giftsub" &&
								    true)
									past.push_back(e);
							}
							Feed &f = Feed::instance();
							int code = r.status;
							QMetaObject::invokeMethod(&f, [&f, past, code]() {
								f.addPast(past);
								if (past.empty())
									f.setStatus(TR(
										"Storico di StreamElements: nessuna attività negli ultimi 30 giorni (risposta %1).")
											    .arg(code));
							});
						}).detach();
					} else if (name == "unauthorized") {
						QMetaObject::invokeMethod(&feed, [&feed]() {
							feed.seOnline = false;
							feed.seExpired = !feed.settings().seToken.isEmpty();
							feed.setStatus(L("Feed.SeBadToken"));
						});
						break;
					} else if (name == "event") {
						FeedEvent e = fromStreamElements(arr.at(1).toObject());
						// Con Twitch collegato, da StreamElements si prendono solo le donazioni
						// (il resto arriva già da Twitch: niente doppioni né canali sbagliati)
						bool take = !e.type.isEmpty() && e.type != "giftsub" &&
							    (e.type == "tip" || !w->esActive);
						if (take) {
							obs_log(LOG_INFO, "feed: %s da %s (StreamElements)",
								e.type.toUtf8().constData(),
								e.name.toUtf8().constData());
							QMetaObject::invokeMethod(&feed, [&feed, e]() { feed.add(e); });
						}
					}
				}
			}
		}
		alive = false;
		if (pinger.joinable())
			pinger.join();
		{
			std::lock_guard<std::mutex> lock(w->mutex);
			w->seWs = nullptr;
		}
		ws.close();
		QMetaObject::invokeMethod(&feed, [&feed]() { feed.seOnline = false; });
		if (waitStop(backoff))
			break;
		backoff = std::min(backoff * 2, 60);
	}
}

// --- Streamlabs (socket.io): solo le donazioni, il resto arriva da Twitch ---------------------------------

static FeedEvent fromStreamlabs(const QJsonObject &d, qint64 time)
{
	FeedEvent e;
	auto text = [&](const char *k) { return d.value(k).toVariant().toString(); };
	e.type = "tip";
	e.id = "sl-" + (text("id").isEmpty() ? text("_id") : text("id"));
	e.time = time;
	e.name = text("from").isEmpty() ? text("name") : text("from");
	if (e.name.isEmpty())
		e.name = TR("Anonimo");
	e.login = e.name.toLower();
	e.msg = decodeHtml(text("message"));
	e.value = text("amount").replace(',', '.').toDouble();
	e.currency = text("currency").isEmpty() ? QString("EUR") : text("currency").toUpper();
	e.what = QLocale(QLocale::Italian)
			 .toCurrencyString(e.value, e.currency == "EUR" ? QString::fromUtf8("€") : e.currency);
	return e;
}

static void streamlabsLoop()
{
	Feed &feed = Feed::instance();
	int backoff = 3;
	int refused = 0; // collegamenti chiusi subito, uno dopo l'altro
	QString last;
	while (!w->stop) {
		QString token;
		{
			std::lock_guard<std::mutex> lock(w->mutex);
			token = w->slToken;
		}
		if (token != last) {
			last = token;
			refused = 0;
			backoff = 3;
		}
		if (token.isEmpty()) {
			if (waitStop(5))
				break;
			continue;
		}
		pbws::WebSocket ws;
		{
			std::lock_guard<std::mutex> lock(w->mutex);
			if (w->stop)
				break;
			w->slWs = &ws;
		}
		std::string err;
		std::atomic<bool> alive{true};
		std::thread pinger;
		bool denied = false, good = false;
		const qint64 t0 = now();
		if (ws.open("wss://sockets.streamlabs.com/socket.io/?token=" +
				    QUrl::toPercentEncoding(token).toStdString() + "&EIO=3&transport=websocket",
			    "", err)) {
			pinger = std::thread([&]() {
				while (alive && !w->stop) {
					for (int i = 0; i < 20 && alive && !w->stop; i++)
						std::this_thread::sleep_for(std::chrono::seconds(1));
					if (alive && !ws.send("2"))
						break;
				}
			});
			std::string raw;
			while (ws.receive(raw)) {
				QString t = QString::fromStdString(raw);
				if (t.startsWith("44")) { // errore di accesso di socket.io
					denied = true;
					break;
				}
				if (t.startsWith("40"))
					obs_log(LOG_INFO, "feed: Streamlabs collegato");
				if (!good && (t.startsWith("3") || t.startsWith("42"))) { // risponde: l'accesso è buono
					good = true;
					backoff = 3;
					refused = 0;
					QMetaObject::invokeMethod(&feed, [&feed]() {
						if (feed.slExpired) {
							feed.slExpired = false;
							emit feed.changed();
						}
					});
				}
				if (!t.startsWith("42"))
					continue;
				QJsonArray arr = QJsonDocument::fromJson(t.mid(2).toUtf8()).array();
				QJsonObject ev = arr.at(1).toObject();
				if (arr.at(0).toString() != "event" || ev.value("type").toString() != "donation")
					continue;
				QJsonArray items = ev.value("message").toArray();
				if (ev.value("message").isObject())
					items.append(ev.value("message"));
				for (const QJsonValue &v : items) {
					FeedEvent e = fromStreamlabs(v.toObject(), now());
					obs_log(LOG_INFO, "feed: donazione da %s (Streamlabs)", e.name.toUtf8().constData());
					QMetaObject::invokeMethod(&feed, [&feed, e]() { feed.add(e); });
				}
			}
		} else if (err == "risposta 400" || err == "risposta 401" || err == "risposta 403") {
			denied = true;
		}
		alive = false;
		if (pinger.joinable())
			pinger.join();
		bool same;
		{
			std::lock_guard<std::mutex> lock(w->mutex);
			w->slWs = nullptr;
			same = w->slToken == token;
		}
		ws.close();
		if (!err.empty())
			obs_log(LOG_WARNING, "feed: Streamlabs non si collega (%s)", err.c_str());
		// Aperto e richiuso subito più volte di seguito: il codice non vale più
		if (!denied && err.empty() && !good && same && now() - t0 < 10 && ++refused >= 3)
			denied = true;
		if (denied && same)
			QMetaObject::invokeMethod(&feed, [&feed]() {
				if (!feed.slExpired && !feed.settings().slToken.isEmpty()) {
					feed.slExpired = true;
					emit feed.changed();
				}
			});
		if (waitStop(denied ? 60 : backoff))
			break;
		backoff = std::min(backoff * 2, 60);
	}
}

// Donazioni arrivate con OBS chiuso: le chiede il nostro server a Streamlabs (solo se collegato col suo accesso)
static void streamlabsHistory(const QString &socket)
{
	if (socket.isEmpty())
		return;
	QString err;
	QString token = Auth::instance().accessToken(err);
	if (token.isEmpty())
		return;
	HttpResponse r = http_request("GET", std::string(PRIMECAST_FILES_URL) + "/v1/streamlabs/donations",
				      {{"Authorization", "Bearer " + token.toStdString()}});
	std::vector<FeedEvent> past;
	const qint64 limit = now() - 30 * 24 * 3600;
	for (const QJsonValue &v : QJsonDocument::fromJson(QByteArray::fromStdString(r.body)).object().value("data").toArray()) {
		QJsonObject d = v.toObject();
		qint64 at = d.value("at").toVariant().toLongLong(); // secondi
		if (at <= 0)
			at = parseTime(d.value("at").toString());
		if (at >= limit)
			past.push_back(fromStreamlabs(d, at));
	}
	obs_log(LOG_INFO, "feed: storico Streamlabs %d donazioni (%d)", (int)past.size(), r.status);
	Feed &f = Feed::instance();
	QMetaObject::invokeMethod(&f, [&f, past]() {
		std::vector<FeedEvent> fresh;
		for (const FeedEvent &e : past) {
			// la stessa donazione può essere già arrivata dal vivo con un altro numero
			bool known = false;
			for (const FeedEvent &x : f.events())
				known = known || (x.type == "tip" && x.id.startsWith("sl-") && x.login == e.login &&
						  std::abs(x.value - e.value) < 0.005 && std::llabs(x.time - e.time) < 120);
			if (!known)
				fresh.push_back(e);
		}
		f.addPast(fresh);
	});
}

void Feed::replay(const FeedEvent &e)
{
	if ((e.seId.isEmpty() && e.type != "follow") || cfg.seToken.isEmpty())
		return;
	QString token = cfg.seToken;
	QString id = e.seId;
	QString raw = e.seRaw;
	QString who = e.login.isEmpty() ? e.name : e.login;
	std::thread([token, id, raw, who]() {
		HttpHeaders h{{"Authorization", "Bearer " + token.toStdString()}, {"Content-Type", "application/json"}};
		HttpResponse me = http_request("GET", "https://api.streamelements.com/kappa/v2/channels/me", h);
		QString channel =
			QJsonDocument::fromJson(QByteArray::fromStdString(me.body)).object().value("_id").toString();
		if (channel.isEmpty())
			return;
		// Come il tasto «ripeti» del sito di StreamElements: si rimanda l'attività intera come prova
		QJsonObject act = QJsonDocument::fromJson(raw.toUtf8()).object();
		if (act.isEmpty()) {
			// Non c'è un indirizzo per una sola attività: si cerca nell'elenco degli ultimi 30 giorni
			QString after = QDateTime::currentDateTimeUtc().addDays(-30).toString(Qt::ISODateWithMs);
			QString before = QDateTime::currentDateTimeUtc().addSecs(60).toString(Qt::ISODateWithMs);
			HttpResponse g = http_request(
				"GET",
				"https://api.streamelements.com/kappa/v2/activities/" + channel.toStdString() +
					"?limit=100&after=" + after.toStdString() + "&before=" + before.toStdString() +
					"&mincheer=0&minhost=0&minsub=0&mintip=0&origin=feed"
					"&types=follower&types=subscriber&types=tip&types=cheer&types=raid",
				h);
			for (const QJsonValue &v : QJsonDocument::fromJson(QByteArray::fromStdString(g.body)).array())
				if (id.isEmpty() ? (v.toObject().value("type").toString() == "follower" &&
						    v.toObject().value("data").toObject().value("username").toString().compare(who, Qt::CaseInsensitive) == 0)
						 : v.toObject().value("_id").toString() == id) {
					act = v.toObject();
					break;
				}
		}
		act["isMock"] = true;
		if (act.value("provider").toString().isEmpty())
			act["provider"] = "twitch";
		act["channel"] = channel;
		if (act.value("type").toString().isEmpty()) {
			obs_log(LOG_WARNING, "feed: attivita %s non trovata su StreamElements", id.toUtf8().constData());
			return;
		}
		HttpResponse r = http_request("POST",
					      "https://api.streamelements.com/kappa/v2/activities/" + channel.toStdString() +
						      "/mock",
					      h, QJsonDocument(act).toJson(QJsonDocument::Compact).toStdString());
		obs_log(LOG_INFO, "feed: avviso rimandato (attivita %s, risposta %d) %s", id.toUtf8().constData(),
			r.status, r.body.substr(0, 200).c_str());
	}).detach();
}

void Feed::seControl(const char *event, bool on)
{
	if (cfg.seToken.isEmpty()) {
		setStatus(TR("Per pausa e muto serve StreamElements collegato."));
		return;
	}
	QString token = cfg.seToken;
	std::string ev = event;
	std::thread([token, ev, on]() {
		HttpHeaders h{{"Authorization", "Bearer " + token.toStdString()}, {"Content-Type", "application/json"}};
		HttpResponse me = http_request("GET", "https://api.streamelements.com/kappa/v2/channels/me", h);
		QString channel =
			QJsonDocument::fromJson(QByteArray::fromStdString(me.body)).object().value("_id").toString();
		if (channel.isEmpty())
			return;
		// Come i tasti pausa e muto del sito di StreamElements
		std::string action = ev == "overlay:mute" ? (on ? "mute" : "unmute") : (on ? "pause" : "unpause");
		HttpResponse r = http_request("PUT",
					      "https://api.streamelements.com/kappa/v3/overlays/" + channel.toStdString() +
						      "/action",
					      h, "{\"action\":\"" + action + "\"}");
		obs_log(LOG_INFO, "feed: %s %s (risposta %d) %s", ev.c_str(), on ? "si" : "no", r.status,
			r.body.substr(0, 800).c_str());
	}).detach();
}

// --- spettatori e live --------------------------------------------------------------------------------

static void statsLoop()
{
	Feed &feed = Feed::instance();
	while (!w->stop) {
		if (Twitch::instance().linked()) {
			QJsonObject out;
			QString me = Twitch::instance().broadcasterId();
			if (!me.isEmpty() && Twitch::instance().helix("GET", "streams?user_id=" + me, {}, &out)) {
				QJsonArray d = out.value("data").toArray();
				bool live = !d.isEmpty();
				int viewers = live ? d.at(0).toObject().value("viewer_count").toInt() : 0;
				qint64 since = live ? parseTime(d.at(0).toObject().value("started_at").toString()) : 0;
				QMetaObject::invokeMethod(&feed, [&feed, live, viewers, since]() {
					if (live && !feed.live) { // nuova live: contatori da zero
						feed.sessionFollows = feed.sessionSubs = feed.sessionBits = 0;
						feed.peak = 0;
					}
					feed.live = live;
					feed.liveSince = since;
					feed.viewers = viewers;
					feed.peak = std::max(feed.peak, viewers);
					emit feed.statsChanged();
				});
			}
		}
		if (waitStop(30))
			break;
	}
}

QJsonArray Feed::recentJson(int n) const
{
	QJsonArray arr;
	if (!cfg.onPhone)
		return arr;
	std::vector<FeedEvent> v = visible();
	for (int i = 0; i < (int)v.size() && i < n; i++) {
		QJsonObject o;
		o["t"] = v[i].type;
		o["n"] = v[i].name;
		o["w"] = v[i].what;
		o["m"] = v[i].msg;
		o["at"] = (double)v[i].time;
		o["b"] = v[i].big;
		arr.append(o);
	}
	return arr;
}

// Storico di StreamElements (REST, senza aspettare il collegamento live): sub, Prime, regali, bit, raid, donazioni
static void seHistory(const QString &token)
{
	if (token.isEmpty())
		return;
	HttpHeaders h{{"Authorization", "Bearer " + token.toStdString()}};
	HttpResponse me = http_request("GET", "https://api.streamelements.com/kappa/v2/channels/me", h);
	QString channel = QJsonDocument::fromJson(QByteArray::fromStdString(me.body)).object().value("_id").toString();
	Feed &feed = Feed::instance();
	if (channel.isEmpty()) {
		obs_log(LOG_WARNING, "feed: StreamElements non risponde (%d)", me.status);
		if (me.status == 401 || me.status == 403)
			QMetaObject::invokeMethod(&feed, [&feed, token]() {
				if (feed.settings().seToken == token) {
					feed.seExpired = true;
					emit feed.changed();
				}
			});
		return;
	}
	{
		QJsonObject mo = QJsonDocument::fromJson(QByteArray::fromStdString(me.body)).object();
		QString shown = mo.value("displayName").toString(mo.value("username").toString());
		QMetaObject::invokeMethod(&feed, [&feed, token, shown]() {
			FeedSettings s = feed.settings();
			if (s.seToken != token || s.seName == shown)
				return;
			s.seName = shown;
			feed.setSettings(s, false);
		});
	}
	QString after = QDateTime::currentDateTimeUtc().addDays(-30).toString(Qt::ISODateWithMs);
	QString before = QDateTime::currentDateTimeUtc().addSecs(60).toString(Qt::ISODateWithMs);
	QString seName = QJsonDocument::fromJson(QByteArray::fromStdString(me.body)).object().value("username").toString();
	obs_log(LOG_INFO, "feed: StreamElements account %s", seName.toUtf8().constData());
	std::string url = "https://api.streamelements.com/kappa/v2/activities/" + channel.toStdString() +
			  "?limit=100&after=" + after.toStdString() + "&before=" + before.toStdString() +
			  "&mincheer=0&minhost=0&minsub=0&mintip=0&origin=feed"
			  "&types=follower&types=subscriber&types=tip&types=cheer&types=raid";
	HttpResponse r = http_request("GET", url, h);
	QJsonArray list = QJsonDocument::fromJson(QByteArray::fromStdString(r.body)).array();
	obs_log(LOG_INFO, "feed: storico StreamElements %d attività (%d)", (int)list.size(), r.status);
	// Seconda richiesta a parte per punti canale e «Altro»: se StreamElements la rifiuta, il resto resta
	{
		std::string url2 = "https://api.streamelements.com/kappa/v2/activities/" + channel.toStdString() +
				   "?limit=100&after=" + after.toStdString() + "&before=" + before.toStdString() +
				   "&origin=feed&types=redemption&types=merch&types=purchase&types=charity&types=sponsorship"
				   "&types=giveaway&types=perk&types=channelPointsRedemption";
		HttpResponse r2 = http_request("GET", url2, h);
		QJsonArray extra = QJsonDocument::fromJson(QByteArray::fromStdString(r2.body)).array();
		obs_log(LOG_INFO, "feed: altre attività StreamElements %d (%d)", (int)extra.size(), r2.status);
		if (r2.ok())
			for (const QJsonValue &v : extra)
				list.append(v);
	}
	std::vector<FeedEvent> past;
	for (const QJsonValue &v : list) {
		FeedEvent e = fromStreamElements(v.toObject());
		if (!e.type.isEmpty() && true)
			past.push_back(e);
	}
	Feed &f = Feed::instance();
	int code = r.status;
	QMetaObject::invokeMethod(&f, [&f, past, code, seName]() {
		f.addPast(past);
		if (past.empty())
			f.setStatus(TR("Storico di StreamElements vuoto (account StreamElements: %1, risposta %2).")
					    .arg(seName, QString::number(code)));
	});
}

// Storico dei follow da Twitch (ultimi 100, con la data): il feed non parte vuoto anche senza StreamElements
static void followHistory()
{
	std::this_thread::sleep_for(std::chrono::seconds(5)); // l'accesso a Twitch si carica all'avvio
	if (!Twitch::instance().linked())
		return;
	QString me = Twitch::instance().broadcasterId();
	QJsonObject out;
	if (me.isEmpty() || !Twitch::instance().helix("GET", "channels/followers?first=100&broadcaster_id=" + me, {}, &out)) {
		obs_log(LOG_WARNING, "feed: storico dei follow non disponibile");
		return;
	}
	std::vector<FeedEvent> past;
	for (const QJsonValue &v : out.value("data").toArray()) {
		QJsonObject o = v.toObject();
		FeedEvent e;
		e.type = "follow";
		e.userId = o.value("user_id").toString();
		e.login = o.value("user_login").toString();
		e.name = o.value("user_name").toString();
		e.time = parseTime(o.value("followed_at").toString());
		e.id = "tw-follow-" + e.userId + "-" + QString::number(e.time);
		e.what = L("Feed.Follow");
		past.push_back(e);
	}
	obs_log(LOG_INFO, "feed: storico follow da Twitch %d", (int)past.size());
	Feed &f = Feed::instance();
	QMetaObject::invokeMethod(&f, [&f, past]() {
		f.addPast(past);
	});
}

void Feed::reloadHistory()
{
	if (loading > 0)
		return;
	loading = 3; // in parallelo: follow da Twitch, storico di StreamElements e donazioni di Streamlabs
	emit loadingChanged(true);
	auto done = [this]() {
		QMetaObject::invokeMethod(this, [this]() {
			if (--loading > 0)
				return;
			// un solo salvataggio e un solo ridisegno alla fine, così OBS non si blocca
			save();
			emit changed();
			emit loadingChanged(false);
		}, Qt::QueuedConnection);
	};
	std::thread([done]() { followHistory(); done(); }).detach();
	QString t = cfg.seToken;
	std::thread([t, done]() { seHistory(t); done(); }).detach();
	QString sl = cfg.slToken;
	std::thread([sl, done]() { streamlabsHistory(sl); done(); }).detach();
}

void Feed::start()
{
	if (w)
		return;
	startedAt = now();
	load();
	std::thread(followHistory).detach();
	{
		QString t = cfg.seToken;
		std::thread([t]() { seHistory(t); }).detach();
		QString sl = cfg.slToken;
		std::thread([sl]() { streamlabsHistory(sl); }).detach();
	}
	w = new Worker();
	w->seToken = cfg.seToken;
	w->slToken = cfg.slToken;
	w->seWanted = !cfg.seToken.isEmpty();
	w->eventsub = std::thread(eventSubLoop);
	w->se = std::thread(streamElementsLoop);
	w->sl = std::thread(streamlabsLoop);
	w->stats = std::thread(statsLoop);
	connect(&Twitch::instance(), &Twitch::changed, this, [this]() {
		checkOwner();
		if (w) {
			std::lock_guard<std::mutex> lock(w->mutex);
			if (w->subWs)
				w->subWs->abort();
		}
		emit changed();
	});
	for (const FeedEvent &e : list)
		fetchAvatar(e.userId.isEmpty() ? e.login : e.userId, e.avatarUrl);
}

void Feed::shutdown()
{
	if (saveTimer && saveTimer->isActive()) { // eventi degli ultimi istanti
		saveTimer->stop();
		save();
	}
	if (!w)
		return;
	{
		std::lock_guard<std::mutex> lock(w->mutex);
		w->stop = true;
		if (w->subWs)
			w->subWs->abort();
		if (w->seWs)
			w->seWs->abort();
		if (w->slWs)
			w->slWs->abort();
	}
	w->cv.notify_all();
	for (std::thread *t : {&w->eventsub, &w->se, &w->sl, &w->stats})
		if (t->joinable())
			t->join();
	delete w;
	w = nullptr;
}
