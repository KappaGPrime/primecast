#include "marathon.hpp"
#include "feed.hpp"
#include "http.hpp"
#include "twitch.hpp"
#include "websocket.hpp"

#include <obs-frontend-api.h>
#include <obs-module.h>
#include <graphics/matrix4.h>
#include <graphics/vec3.h>
#include <cmath>
#include <cstring>

#include <QApplication>
#include <QCheckBox>
#include <QColorDialog>
#include <QComboBox>
#include <QDateTime>
#include <QDialog>
#include <QDoubleSpinBox>
#include <QFile>
#include <QFileDialog>
#include <QFileInfo>
#include <QFontComboBox>
#include <QFontDatabase>
#include <QFormLayout>
#include <QHBoxLayout>
#include <QJsonArray>
#include <QJsonDocument>
#include <QLabel>
#include <QLineEdit>
#include <QListWidget>
#include <QMessageBox>
#include <QPlainTextEdit>
#include <QPointer>
#include <QPushButton>
#include <QRegularExpression>
#include <QScrollArea>
#include <QSpinBox>
#include <QTabWidget>
#include <QTcpServer>
#include <QTcpSocket>
#include <QTimeEdit>
#include <QTimer>
#include <QVBoxLayout>

#include <algorithm>
#include <atomic>
#include <memory>
#include <QAbstractItemModel>
#include <mutex>
#include <QSet>
#include <map>
#include <thread>
#include <utility>

static const int PORT = 38458;
double toEuro(double amount, const QString &currency);

namespace {
qint64 nowMs()
{
	return QDateTime::currentMSecsSinceEpoch();
}
QString cfgPath(const char *name)
{
	char *p = obs_module_config_path(name);
	QString s = QString::fromUtf8(p ? p : "");
	bfree(p);
	return s;
}
QJsonObject defaults()
{
	QJsonObject ev{{"t1", 60.0},       {"t2", 120.0},     {"t3", 300.0},  {"prime", 60.0},
		       {"gift", 60.0},     {"gift2", 120.0},  {"gift3", 300.0},  {"pointsOn", false}, {"pointsReward", ""},
		       {"bitsSec", 6.0},  {"bitsPer", 100}, {"tipSec", 30.0},
		       {"follow", 0.0},    {"raidSec", 0.0},  {"raidViewer", 0.0}, {"points", 0.0}};
	QJsonObject look{{"font", "Arial"},  {"size", 96},          {"color", "#FFFFFF"}, {"outline", "#000000"},
			 {"outlineW", 4},    {"shadow", true},      {"bg", "none"},       {"bgColor", "#000000"},
			 {"bgOpacity", 60},  {"bgImage", ""},        {"top", ""},          {"bottom", ""},
			 {"radius", 16},     {"days", "auto"},       {"bgFit", "contain"}, {"bgZoom", 100},
			 {"bgX", 50},        {"bgY", 50},
			 {"labColor", "#FFFFFF"}, {"labBg", "#000000"}, {"labBgOpacity", 0}, {"labSize", 28}};
	QJsonArray rules{QJsonObject{{"kind", "below"}, {"sec", 3600}, {"color", "#FFC83D"}},
			 QJsonObject{{"kind", "below"}, {"sec", 0}, {"color", "#FF4D5E"}}};
	QJsonObject anim{{"timer", "trema"}, {"delta", "cade"}, {"zero", "lampeggia"}, {"goalFill", "liquido"}, {"flow", "bolle"},
			 {"cheerColor", "#FFC83D"}, {"cheerOutline", false}, {"cheerOutlineColor", "#000000"}};
	QJsonObject goal{{"on", false},         {"source", "subs"},   {"target", 100.0}, {"label", "Obiettivo"},
			 {"shape", "barra"},    {"fill", "#FFC83D"},  {"empty", "#2A2C36"}, {"text", "#FFFFFF"},
			 {"manual", 0.0},       {"pos", "sopra"},     {"labelSize", 34},  {"numSize", 26},
			 {"barLen", 92},        {"barThick", 14},       {"marks", QJsonArray()},
			 {"markColor", "#FFFFFF"}, {"markText", true},  {"markSize", 18}};
	return QJsonObject{{"ev", ev},        {"startHours", 24.0}, {"capHours", 0.0}, {"resume", "pause"},
			   {"look", look},    {"rules", rules},     {"anim", anim},    {"goal", goal},
			   {"mods", true}};
}
// unisce i valori salvati con quelli predefiniti (così le voci nuove hanno sempre un valore)
QJsonObject merge(QJsonObject base, const QJsonObject &over)
{
	for (auto it = over.begin(); it != over.end(); ++it) {
		if (it.value().isObject() && base.value(it.key()).isObject())
			base[it.key()] = merge(base.value(it.key()).toObject(), it.value().toObject());
		else
			base[it.key()] = it.value();
	}
	return base;
}

// «+10m», «-1h30m», «+45s», «+1.5s», «90» (secondi) → secondi con segno
bool parseDuration(QString s, double &out)
{
	s = s.trimmed().toLower().replace(',', '.');
	if (s.isEmpty())
		return false;
	double sign = 1;
	if (s.startsWith('+'))
		s = s.mid(1);
	else if (s.startsWith('-')) {
		sign = -1;
		s = s.mid(1);
	}
	QRegularExpression re("(\\d+(?:\\.\\d+)?)\\s*(g|d|h|m|s)?");
	auto it = re.globalMatch(s);
	double total = 0;
	int used = 0;
	while (it.hasNext()) {
		auto m = it.next();
		double v = m.captured(1).toDouble();
		QString u = m.captured(2);
		total += u == "g" || u == "d" ? v * 86400 : u == "h" ? v * 3600 : u == "m" ? v * 60 : v;
		used += m.capturedLength();
	}
	if (used != s.remove(' ').length() || used == 0)
		return false;
	out = sign * total;
	return true;
}

QString fmt(double sec)
{
	bool neg = sec < 0;
	qint64 t = (qint64)std::floor(std::abs(sec));
	qint64 d = t / 86400, h = (t % 86400) / 3600, m = (t % 3600) / 60, s = t % 60;
	QString r = d > 0 ? QString("%1g %2:%3:%4").arg(d).arg(h, 2, 10, QChar('0')).arg(m, 2, 10, QChar('0')).arg(s, 2, 10, QChar('0'))
			  : QString("%1:%2:%3").arg(h, 2, 10, QChar('0')).arg(m, 2, 10, QChar('0')).arg(s, 2, 10, QChar('0'));
	return (neg ? QString::fromUtf8("−") : QString()) + r;
}

// --- chat (anonima) per i comandi dei mod: !timer +10m ---------------------------------------
std::atomic<bool> chatStop{false};
std::thread chatThread;
std::mutex chatMutex;
pbws::WebSocket *chatWs = nullptr; // per chiuderla alla chiusura di OBS

void chatLoop()
{
	while (!chatStop) {
		QString login = Twitch::instance().login().toLower();
		if (login.isEmpty() || !Marathon::instance().config().value("mods").toBool(true)) {
			for (int i = 0; i < 20 && !chatStop; i++)
				std::this_thread::sleep_for(std::chrono::milliseconds(500));
			continue;
		}
		pbws::WebSocket ws;
		std::string err;
		bool opened = ws.open("wss://irc-ws.chat.twitch.tv:443", "", err);
		{
			std::lock_guard<std::mutex> lock(chatMutex);
			chatWs = opened ? &ws : nullptr;
		}
		if (!opened) {
			for (int i = 0; i < 20 && !chatStop; i++)
				std::this_thread::sleep_for(std::chrono::milliseconds(500));
			continue;
		}
		ws.send("CAP REQ :twitch.tv/tags");
		ws.send("PASS SCHMOOPIIE");
		ws.send("NICK justinfan" + std::to_string(10000 + (nowMs() % 80000)));
		ws.send("JOIN #" + login.toStdString());
		std::string text;
		while (!chatStop && ws.receive(text)) {
			for (const QString &line : QString::fromStdString(text).split("\r\n", Qt::SkipEmptyParts)) {
				if (line.startsWith("PING")) {
					ws.send(("PONG" + line.mid(4)).toStdString());
					continue;
				}
				int p = line.indexOf(" PRIVMSG #");
				if (p < 0 || !line.startsWith('@'))
					continue;
				QString tags = line.left(line.indexOf(' '));
				bool allowed = tags.contains("mod=1") || tags.contains("badges=broadcaster/") ||
					       tags.contains(",broadcaster/");
				int c = line.indexOf(" :", p);
				if (!allowed || c < 0)
					continue;
				QString msg = line.mid(c + 2).trimmed();
				if (!msg.startsWith("!timer", Qt::CaseInsensitive))
					continue;
				QString arg = msg.mid(6).trimmed();
				QMetaObject::invokeMethod(qApp, [arg]() {
					Marathon &m = Marathon::instance();
					QString a = arg.toLower();
					double s;
					if (a == "pausa" || a == "pause")
						m.pause(true);
					else if (a == "riprendi" || a == "play" || a == "resume")
						m.pause(false);
					else if (a.startsWith("avvia") || a.startsWith("start")) {
						if (parseDuration(a.section(' ', 1), s) && s > 0)
							m.begin(s);
					} else if (parseDuration(a, s))
						m.addSeconds(s, QString::fromUtf8("mod"));
				});
			}
		}
		{
			std::lock_guard<std::mutex> lock(chatMutex);
			chatWs = nullptr;
		}
		for (int i = 0; i < 6 && !chatStop; i++)
			std::this_thread::sleep_for(std::chrono::milliseconds(500));
	}
}

QPointer<QTcpServer> server;

QByteArray readModuleFile(const char *name)
{
	char *p = obs_module_file(name);
	QFile f(QString::fromUtf8(p ? p : ""));
	bfree(p);
	return f.open(QIODevice::ReadOnly) ? f.readAll() : QByteArray("pagina mancante");
}

void reply(QTcpSocket *s, const QByteArray &type, const QByteArray &body)
{
	s->write("HTTP/1.1 200 OK\r\nContent-Type: " + type + "\r\nCache-Control: no-store\r\n"
		 "Access-Control-Allow-Origin: *\r\nConnection: close\r\nContent-Length: " +
		 QByteArray::number(body.size()) + "\r\n\r\n" + body);
	s->disconnectFromHost();
}
} // namespace

Marathon &Marathon::instance()
{
	static Marathon m;
	return m;
}

void Marathon::load()
{
	cfg = defaults();
	QFile f(cfgPath("marathon.json"));
	if (!f.open(QIODevice::ReadOnly))
		return;
	QJsonObject o = QJsonDocument::fromJson(f.readAll()).object();
	cfg = merge(cfg, o.value("cfg").toObject());
	QJsonObject st = o.value("state").toObject();
	active = st.value("active").toBool();
	isPaused = st.value("paused").toBool();
	endAt = (qint64)st.value("endAt").toDouble();
	pauseRemain = (qint64)st.value("pauseRemain").toDouble();
	capEnd = (qint64)st.value("capEnd").toDouble();
	goalSubs = st.value("subs").toDouble();
	goalBits = st.value("bits").toDouble();
	goalEuro = st.value("euro").toDouble();
	testSubs = st.value("testSubs").toDouble();
	testBits = st.value("testBits").toDouble();
	testEuro = st.value("testEuro").toDouble();
	testSecs = st.value("testSecs").toDouble();
	qint64 lastSeen = (qint64)st.value("lastSeen").toDouble();
	// OBS era chiuso: si riprende da dov'era (il tempo «non passa»), oppure il timer è andato avanti lo stesso
	if (active && !isPaused && lastSeen > 0 && cfg.value("resume").toString() == "pause") {
		qint64 gap = std::max<qint64>(0, nowMs() - lastSeen);
		endAt += gap;
	}
	applyCap(); // il tetto è una data e un'ora fisse
}

void Marathon::persistState()
{
	QJsonObject st{{"active", active},          {"paused", isPaused},       {"endAt", (double)endAt},
		       {"pauseRemain", (double)pauseRemain}, {"capEnd", (double)capEnd}, {"subs", goalSubs},
		       {"bits", goalBits},          {"euro", goalEuro},         {"lastSeen", (double)nowMs()},
		       {"testSubs", testSubs},      {"testBits", testBits},     {"testEuro", testEuro},
		       {"testSecs", testSecs}};
	QFile f(cfgPath("marathon.json"));
	if (f.open(QIODevice::WriteOnly | QIODevice::Truncate))
		f.write(QJsonDocument(QJsonObject{{"cfg", cfg}, {"state", st}}).toJson(QJsonDocument::Compact));
}

void Marathon::save()
{
	persistState();
	emit changed();
}

void Marathon::setConfig(const QJsonObject &c)
{
	cfg = merge(defaults(), c);
	save();
}

double Marathon::remaining()
{
	if (!active)
		return cfg.value("startHours").toDouble() * 3600;
	return (isPaused ? pauseRemain : endAt - nowMs()) / 1000.0;
}

void Marathon::applyCap()
{
	if (!capEnd)
		return;
	// Il tetto è una data e un'ora fisse: superato, non si sale più (neanche quando il tempo passa)
	if (isPaused) {
		qint64 limit = capEnd - pausedAt;
		pauseRemain = std::min(pauseRemain, limit);
	} else {
		endAt = std::min(endAt, capEnd);
	}
}

void Marathon::begin(double seconds)
{
	active = true;
	isPaused = false;
	endAt = nowMs() + (qint64)(seconds * 1000);
	double cap = cfg.value("capHours").toDouble();
	capEnd = cap > 0 ? nowMs() + (qint64)(cap * 3600 * 1000) : 0;
	goalSubs = goalBits = goalEuro = 0;
	testSubs = testBits = testEuro = testSecs = 0;
	applyCap();
	save();
}

void Marathon::addSeconds(double s, const QString &why)
{
	(void)why;
	if (!active || s == 0)
		return;
	qint64 ms = (qint64)std::llround(s * 1000);
	double before = remaining();
	if (isPaused)
		pauseRemain += ms;
	else
		endAt += ms;
	applyCap();
	if (inTest || why == "prova")
		testSecs += remaining() - before; // quanto è cambiato davvero (il tetto può tagliare)
	if (batching) { // più eventi insieme (es. prova con 10 sub): un solo «+» alla fine
		batchSum += s;
		return;
	}
	deltas.append(QJsonObject{{"id", ++deltaId}, {"s", s}});
	while (deltas.size() > 10)
		deltas.removeFirst();
	save();
}

void Marathon::pause(bool on)
{
	if (!active || on == isPaused)
		return;
	if (on) {
		pauseRemain = endAt - nowMs();
		pausedAt = nowMs();
	} else {
		endAt = nowMs() + pauseRemain;
		applyCap(); // il tetto è una data fissa: la pausa non lo sposta
	}
	isPaused = on;
	save();
}

void Marathon::reset()
{
	active = isPaused = false;
	endAt = pauseRemain = capEnd = 0;
	goalSubs = goalBits = goalEuro = 0;
	testSubs = testBits = testEuro = testSecs = 0;
	save();
}

void Marathon::onEvent(const FeedEvent &e)
{
	if (e.time < QDateTime::currentSecsSinceEpoch() - 120)
		return; // storico, non eventi nuovi
	QJsonObject ev = cfg.value("ev").toObject();
	auto v = [&](const char *k) { return ev.value(k).toDouble(); };
	qint64 t = e.time;
	QString who = e.login.toLower();
	// Lo stesso evento può arrivare due volte (Twitch e StreamElements): una volta sola
	static std::map<QString, qint64> seen;
	auto once = [&](const QString &key, qint64 window) {
		auto it = seen.find(key);
		if (it != seen.end() && std::llabs(it->second - t) < window)
			return false;
		seen[key] = t;
		return true;
	};
	double add = 0;
	const bool test = e.id.startsWith("prova-");
	const double s0 = goalSubs, b0 = goalBits, e0 = goalEuro;
	struct TestFlag {
		bool &f;
		TestFlag(bool &x, bool v) : f(x) { f = v; }
		~TestFlag() { f = false; }
	} flag(inTest, test);
	auto noteTest = [&]() {
		if (test) {
			testSubs += goalSubs - s0;
			testBits += goalBits - b0;
			testEuro += goalEuro - e0;
		}
	};
	if (e.type == "sub") {
		if (!once("sub:" + who, 300))
			return;
		QString w = e.what, t = e.tier.toLower();
		add = (t == "prime" || w.contains("Prime"))      ? v("prime")
		      : (t == "3000" || w.contains("Tier 3")) ? v("t3")
		      : (t == "2000" || w.contains("Tier 2")) ? v("t2")
							      : v("t1");
		goalSubs += 1;
	} else if (e.type == "gift") {
		// pacchetti di regali: i singoli e il pacchetto si contano una volta sola
		struct Burst {
			qint64 time = 0;
			int counted = 0;
			bool pack = false;
		};
		static std::map<QString, Burst> bursts;
		Burst &b = bursts[who];
		if (std::llabs(b.time - t) > 20)
			b = Burst{t, 0, false};
		b.time = t;
		bool single = e.value <= 1 && (e.what.contains(QString::fromUtf8("→")) || e.what.contains("abbonamento a "));
		int n = 0;
		if (single) {
			if (b.pack)
				return;
			n = 1;
			b.counted++;
		} else {
			n = std::max(0, (int)e.value - b.counted);
			b.counted = std::max(b.counted, (int)e.value);
			b.pack = true;
		}
		QString gt = e.tier;
		add = n * (gt == "3000" ? v("gift3") : gt == "2000" ? v("gift2") : v("gift"));
		goalSubs += n;
	} else if (e.type == "bits") {
		if (!once(QString("bits:%1:%2").arg(who).arg(e.value), 30))
			return;
		double per = std::max(1.0, v("bitsPer"));
		add = e.value / per * v("bitsSec");
		goalBits += e.value;
	} else if (e.type == "tip") {
		if (!once(QString("tip:%1:%2").arg(who).arg(e.value), 30))
			return;
		double euro = toEuro(e.value, e.currency); // donazioni in altre valute convertite in euro
		add = euro * v("tipSec");
		goalEuro += euro;
	} else if (e.type == "follow") {
		static QSet<QString> followers;
		if (followers.contains(who))
			return;
		followers.insert(who);
		add = v("follow");
	} else if (e.type == "raid") {
		if (!once("raid:" + who, 120))
			return;
		add = v("raidSec") + e.value * v("raidViewer");
	} else if (e.type == "points") {
		if (!ev.value("pointsOn").toBool() || !once("pt:" + e.id, 5))
			return;
		// solo il premio scelto (se scritto), altrimenti tutti
		QString want = ev.value("pointsReward").toString().trimmed();
		if (!want.isEmpty() && !e.what.contains(want, Qt::CaseInsensitive))
			return;
		add = v("points");
	} else {
		return;
	}
	noteTest();
	if (add != 0)
		addSeconds(add, e.type);
	else
		save(); // la barra obiettivo cambia comunque
}

namespace {
void addBrowserSource(const QString &name, const QString &url, int w, int h); // più sotto
}

void Marathon::addSource(const QString &what)
{
	if (what == "timer") {
		addBrowserSource(QString::fromUtf8("Timer maratona"), QString("http://localhost:%1/timer").arg(PORT), 1000, 400);
	} else if (what == "goal") {
		addBrowserSource(QString::fromUtf8("Barra obiettivo"), QString("http://localhost:%1/goal").arg(PORT), 1000, 300);
	} else if (what == "effetti") {
		obs_video_info ovi;
		int w = 1920, h = 1080;
		if (obs_get_video_info(&ovi)) {
			w = (int)ovi.base_width;
			h = (int)ovi.base_height;
		}
		addBrowserSource(QString::fromUtf8("Effetti maratona"), QString("http://localhost:%1/effetti").arg(PORT), w, h);
	}
}

void Marathon::clearTests(bool alsoTime)
{
	goalSubs = std::max(0.0, goalSubs - testSubs);
	goalBits = std::max(0.0, goalBits - testBits);
	goalEuro = std::max(0.0, goalEuro - testEuro);
	if (alsoTime && active && testSecs != 0) {
		qint64 ms = (qint64)std::llround(testSecs * 1000);
		if (isPaused)
			pauseRemain -= ms;
		else
			endAt -= ms;
		applyCap();
	}
	testSubs = testBits = testEuro = testSecs = 0;
	save();
}

// Dove stanno il timer e la barra nella scena (in pixel della tela di OBS): servono all'effetto
// che va dal timer alla barra, ovunque siano messi.
static int n = 0; // persone finte delle prove

// Cambi delle valute (BCE), aggiornati una volta al giorno: 1 € = rate[valuta]
static QMap<QString, double> rates;
static qint64 ratesAt = 0;
static void refreshRates()
{
	if (QDateTime::currentSecsSinceEpoch() - ratesAt < 12 * 3600)
		return;
	ratesAt = QDateTime::currentSecsSinceEpoch();
	std::thread([]() {
		HttpResponse r = http_request("GET", "https://api.frankfurter.app/latest?from=EUR", {});
		QJsonObject o = QJsonDocument::fromJson(QByteArray::fromStdString(r.body)).object().value("rates").toObject();
		if (o.isEmpty())
			return;
		QMap<QString, double> m;
		for (auto it = o.begin(); it != o.end(); ++it)
			m[it.key()] = it.value().toDouble();
		QMetaObject::invokeMethod(qApp, [m]() { rates = m; });
	}).detach();
}
double toEuro(double amount, const QString &currency)
{
	QString c = currency.toUpper();
	if (c.isEmpty() || c == "EUR")
		return amount;
	double r = rates.value(c, 0);
	return r > 0 ? amount / r : amount;
}

static QJsonObject sceneRects()
{
	QJsonObject out;
	obs_video_info ovi;
	if (obs_get_video_info(&ovi))
		out["canvas"] = QJsonArray{(int)ovi.base_width, (int)ovi.base_height};
	obs_source_t *cur = obs_frontend_get_current_scene();
	obs_scene_t *scene = cur ? obs_scene_from_source(cur) : nullptr;
	if (scene)
		obs_scene_enum_items(
			scene,
			[](obs_scene_t *, obs_sceneitem_t *item, void *param) {
				auto *o = static_cast<QJsonObject *>(param);
				obs_source_t *src = obs_sceneitem_get_source(item);
				if (!obs_sceneitem_visible(item) || strcmp(obs_source_get_id(src), "browser_source") != 0)
					return true;
				obs_data_t *st = obs_source_get_settings(src);
				QString url = QString::fromUtf8(obs_data_get_string(st, "url"));
				obs_data_release(st);
				QString base = QString(":%1/").arg(PORT);
				QString key = url.contains(base + "goal")      ? "goal"
					      : url.contains(base + "effetti") ? "effetti"
					      : url.contains(base)             ? "timer"
									       : QString();
				if (key.isEmpty() || o->contains(key))
					return true;
				matrix4 m;
				obs_sceneitem_get_box_transform(item, &m);
				vec3 a, b, p0, p1;
				vec3_set(&a, 0, 0, 0);
				vec3_set(&b, 1, 1, 0);
				vec3_transform(&p0, &a, &m);
				vec3_transform(&p1, &b, &m);
				(*o)[key] = QJsonArray{std::min(p0.x, p1.x), std::min(p0.y, p1.y), std::abs(p1.x - p0.x), std::abs(p1.y - p0.y)};
				return true;
			},
			&out);
	obs_source_release(cur);
	return out;
}

// Rettangolo della sola forma (cuore, barra…) nella scena, dalla posizione della fonte e da goalBox
QJsonObject Marathon::withShape(QJsonObject r)
{
	QJsonArray g = r.value("goal").toArray();
	if (g.size() == 4 && goalBox.size() == 4) {
		double x = g[0].toDouble(), y = g[1].toDouble(), w = g[2].toDouble(), h = g[3].toDouble();
		r["goalShape"] = QJsonArray{x + goalBox[0].toDouble() * w, y + goalBox[1].toDouble() * h, goalBox[2].toDouble() * w,
					    goalBox[3].toDouble() * h};
		auto pts = [&](const QJsonArray &in) {
			QJsonArray out;
			for (const QJsonValue &v : in) {
				QJsonArray q = v.toArray();
				out.append(QJsonArray{x + q[0].toDouble() * w, y + q[1].toDouble() * h});
			}
			return out;
		};
		if (goalGeo.contains("a"))
			r["goalAim"] = pts(goalGeo.value("a").toArray());
		if (goalGeo.contains("p")) {
			r["goalPerch"] = pts(goalGeo.value("p").toArray());
			r["goalPerchSize"] = goalGeo.value("s").toDouble() * h;
		}
	}
	return r;
}

// «1.000 Nuova webcam» / «2500,5 Qualcosa» → {v, t}; righe senza numero ignorate
static QJsonArray parseMarks(const QString &text)
{
	QJsonArray out;
	static const QRegularExpression re(QStringLiteral("^\\s*([0-9][0-9.,]*)\\s*[-:]?\\s*(.*)$"));
	for (const QString &line : text.split('\n')) {
		auto m = re.match(line);
		if (!m.hasMatch())
			continue;
		QString num = m.captured(1);
		// punto come separatore delle migliaia (1.000), virgola per i decimali
		static const QRegularExpression thousands(QStringLiteral("\\.(?=\\d{3}(\\D|$))"));
		num.remove(thousands);
		num.replace(',', '.');
		bool ok = false;
		double v = num.toDouble(&ok);
		if (ok && v > 0)
			out.append(QJsonObject{{"v", v}, {"t", m.captured(2).trimmed()}});
	}
	return out;
}

QJsonObject Marathon::state()
{
	QJsonObject g = cfg.value("goal").toObject();
	QString src = g.value("source").toString();
	double gv = src == "bits"    ? goalBits
		    : src == "euro"  ? goalEuro
		    : src == "tempo" ? std::max(0.0, remaining() / 3600.0)
		    : src == "manuale" ? g.value("manual").toDouble()
				       : goalSubs;
	g["value"] = gv;
	return QJsonObject{{"active", active},       {"paused", isPaused},      {"remaining", remaining()},
			   {"endAt", (double)endAt}, {"now", (double)nowMs()},  {"capEnd", (double)capEnd},
			   {"look", cfg.value("look")}, {"rules", cfg.value("rules")}, {"anim", cfg.value("anim")},
			   {"deltas", deltas},       {"goal", g},               {"text", fmt(remaining())},
			   {"rects", withShape(sceneRects())}};
}

void Marathon::start()
{
	load();
	refreshRates();
	auto *rt = new QTimer(qApp);
	QObject::connect(rt, &QTimer::timeout, [] { refreshRates(); });
	rt->start(3600 * 1000);
	// salvataggio periodico: serve a sapere quando OBS si è chiuso
	auto *t = new QTimer(qApp);
	connect(t, &QTimer::timeout, [this]() {
		if (active)
			persistState();
	});
	t->start(5000);

	server = new QTcpServer(qApp);
	if (server->listen(QHostAddress::LocalHost, PORT)) {
		connect(server, &QTcpServer::newConnection, [this]() {
			while (QTcpSocket *s = server->nextPendingConnection()) {
				connect(s, &QTcpSocket::disconnected, s, &QObject::deleteLater);
				connect(s, &QTcpSocket::readyRead, s, [this, s]() {
					QByteArray req = s->readAll();
					QByteArray path = req.mid(4, req.indexOf(' ', 4) - 4);
					int q = path.indexOf('?');
					if (q >= 0)
						path = path.left(q);
					if (path == "/state")
						reply(s, "application/json", QJsonDocument(state()).toJson(QJsonDocument::Compact));
					else if (path == "/goalbox") {
						// dove sta la forma della barra dentro la sua pagina (frazioni)
						QByteArray full = req.mid(4, req.indexOf(' ', 4) - 4);
						QByteArray arg = full.mid(full.indexOf('=') + 1);
						if (full.contains("?j=")) {
							QJsonObject o = QJsonDocument::fromJson(QByteArray::fromPercentEncoding(arg)).object();
							QJsonArray f = o.value("f").toArray();
							if (f.size() == 4) {
								goalBox = f;
								goalGeo = o;
							}
						} else {
							QList<QByteArray> f = arg.split(',');
							if (f.size() == 4)
								goalBox = QJsonArray{f[0].toDouble(), f[1].toDouble(), f[2].toDouble(), f[3].toDouble()};
						}
						reply(s, "text/plain", "ok");
					} else if (path == "/effetti")
						reply(s, "text/html; charset=utf-8", readModuleFile("marathon/effects.html"));
					else if (path == "/goal")
						reply(s, "text/html; charset=utf-8", readModuleFile("marathon/goal.html"));
					else if (path == "/bg") {
						QFile f(cfg.value("look").toObject().value("bgImage").toString());
						QByteArray body = f.open(QIODevice::ReadOnly) ? f.readAll() : QByteArray();
						QString ext = QFileInfo(f.fileName()).suffix().toLower();
						reply(s, ext == "gif" ? "image/gif" : ext == "png" ? "image/png" : ext == "webp" ? "image/webp" : "image/jpeg", body);
					} else
						reply(s, "text/html; charset=utf-8", readModuleFile("marathon/timer.html"));
				});
			}
		});
	} else {
		blog(LOG_WARNING, "[prime-broadcaster] timer maratona: porta %d occupata", PORT);
	}
	connect(&Feed::instance(), &Feed::incoming, this, [this](FeedEvent e) {
		QMetaObject::invokeMethod(this, [this, e]() { onEvent(e); });
	}, Qt::DirectConnection);
	chatStop = false;
	chatThread = std::thread(chatLoop);
}

void Marathon::shutdown()
{
	if (active)
		persistState();
	chatStop = true;
	{
		std::lock_guard<std::mutex> lock(chatMutex);
		if (chatWs)
			chatWs->close(); // sblocca la ricezione
	}
	if (chatThread.joinable())
		chatThread.join();
}

// --- finestra del timer (Strumenti → Prime Broadcaster → Timer maratona) ----------------------

namespace {
QDoubleSpinBox *secBox(double v)
{
	auto *b = new QDoubleSpinBox();
	b->setRange(-86400, 86400);
	b->setDecimals(1);
	b->setSingleStep(1);
	b->setSuffix(" s");
	b->setValue(v);
	b->setToolTip(QString::fromUtf8("Secondi aggiunti (positivi) o tolti (negativi). Anche con la virgola, es. 1,5"));
	return b;
}
QPushButton *colorButton(const QString &color)
{
	auto *b = new QPushButton(color);
	b->setProperty("color", color);
	auto paint = [b]() {
		QString c = b->property("color").toString();
		b->setText(c);
		b->setStyleSheet(QString("QPushButton { background: %1; color: %2; border-radius: 4px; padding: 4px 10px; }")
					 .arg(c, QColor(c).lightness() > 140 ? "#000" : "#fff"));
	};
	paint();
	QObject::connect(b, &QPushButton::clicked, b, [b, paint]() {
		QColor c = QColorDialog::getColor(QColor(b->property("color").toString()), b, QString::fromUtf8("Colore"));
		if (c.isValid()) {
			b->setProperty("color", c.name());
			paint();
		}
	});
	return b;
}
QComboBox *choice(const QStringList &labels, const QStringList &ids, const QString &cur)
{
	auto *c = new QComboBox();
	for (int i = 0; i < labels.size(); i++)
		c->addItem(labels[i], ids[i]);
	c->setCurrentIndex(std::max(0, (int)ids.indexOf(cur)));
	return c;
}
QWidget *scrollPage(QWidget *inner)
{
	auto *sa = new QScrollArea();
	sa->setWidgetResizable(true);
	sa->setFrameShape(QFrame::NoFrame);
	sa->setWidget(inner);
	return sa;
}
void addBrowserSource(const QString &name, const QString &url, int w, int h)
{
	obs_source_t *scene = obs_frontend_get_current_scene();
	if (!scene)
		return;
	obs_data_t *s = obs_data_create();
	obs_data_set_string(s, "url", url.toUtf8().constData());
	obs_data_set_int(s, "width", w);
	obs_data_set_int(s, "height", h);
	obs_source_t *existing = obs_get_source_by_name(name.toUtf8().constData());
	obs_source_t *src = existing ? existing : obs_source_create("browser_source", name.toUtf8().constData(), s, nullptr);
	if (existing)
		obs_source_update(existing, s);
	// se la fonte c'è già (in un'altra scena) si mette anche in questa
	if (!obs_scene_find_source(obs_scene_from_source(scene), name.toUtf8().constData()))
		obs_scene_add(obs_scene_from_source(scene), src);
	obs_source_release(src);
	obs_data_release(s);
	obs_source_release(scene);
}
} // namespace

void Marathon::openWindow(QWidget *parent)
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
	dlg->setWindowTitle(QString::fromUtf8("Timer maratona · Prime Broadcaster"));
	dlg->resize(560, 680);
	auto *root = new QVBoxLayout(dlg);
	auto *tabs = new QTabWidget();
	tabs->setUsesScrollButtons(true);
	root->addWidget(tabs);
	QWidget *effectsPage = nullptr;
	QJsonObject c = cfg;
	QJsonObject ev = c.value("ev").toObject(), look = c.value("look").toObject(), anim = c.value("anim").toObject(),
		    goal = c.value("goal").toObject();

	// ---- Controlli
	auto *pc = new QWidget();
	auto *lc = new QVBoxLayout(pc);
	auto *big = new QLabel();
	big->setAlignment(Qt::AlignCenter);
	big->setStyleSheet("font-size: 40px; font-weight: bold; padding: 10px;");
	auto *info = new QLabel();
	info->setAlignment(Qt::AlignCenter);
	info->setStyleSheet("color: #8a8d9a;");
	lc->addWidget(big);
	lc->addWidget(info);
	auto *startRow = new QHBoxLayout();
	auto *startHours = new QDoubleSpinBox();
	startHours->setRange(0.01, 9000 * 24);
	startHours->setDecimals(2);
	startHours->setSuffix(QString::fromUtf8(" ore"));
	startHours->setValue(c.value("startHours").toDouble());
	auto *startBtn = new QPushButton(QString::fromUtf8("▶ Avvia da capo"));
	startRow->addWidget(new QLabel(QString::fromUtf8("Durata iniziale")));
	startRow->addWidget(startHours, 1);
	startRow->addWidget(startBtn);
	lc->addLayout(startRow);
	auto *pauseBtn = new QPushButton();
	lc->addWidget(pauseBtn);
	auto *quick = new QHBoxLayout();
	for (int m : {-10, -1, 1, 10}) {
		auto *b = new QPushButton(QString("%1%2 min").arg(m > 0 ? "+" : QString::fromUtf8("−")).arg(std::abs(m)));
		connect(b, &QPushButton::clicked, dlg, [this, m]() { addSeconds(m * 60.0, "manuale"); });
		quick->addWidget(b);
	}
	lc->addLayout(quick);
	auto *customRow = new QHBoxLayout();
	auto *custom = new QLineEdit();
	custom->setPlaceholderText(QString::fromUtf8("es. +45s, -1h30m, +2.5m, 90"));
	auto *customAdd = new QPushButton(QString::fromUtf8("Aggiungi / togli"));
	customRow->addWidget(custom, 1);
	customRow->addWidget(customAdd);
	lc->addLayout(customRow);
	auto *resetBtn = new QPushButton(QString::fromUtf8("Azzera timer"));
	lc->addWidget(resetBtn);
	auto *srcRow = new QHBoxLayout();
	auto *srcTitle = new QLabel(QString::fromUtf8("<b>Aggiungi alla scena attuale</b>"));
	lc->addWidget(srcTitle);
	auto *addTimer = new QPushButton(QString::fromUtf8("Metti il timer"));
	auto *addGoal = new QPushButton(QString::fromUtf8("Metti la barra obiettivo"));
	srcRow->addWidget(addTimer);
	srcRow->addWidget(addGoal);
	lc->addLayout(srcRow);
	auto *help = new QLabel(QString::fromUtf8(
		"Comandi in chat per te e i mod: <b>!timer +10m</b>, <b>!timer -30s</b>, <b>!timer pausa</b>, "
		"<b>!timer riprendi</b>, <b>!timer avvia 24h</b>. Dal telefono: Regia → Fonti → tocca il timer."));
	help->setWordWrap(true);
	help->setStyleSheet("color: #8a8d9a;");
	lc->addWidget(help);
	lc->addStretch();
	tabs->addTab(pc, QString::fromUtf8("Controlli"));

	// ---- Eventi
	auto *pe = new QWidget();
	auto *fe = new QFormLayout(pe);
	auto *eT1 = secBox(ev.value("t1").toDouble()), *eT2 = secBox(ev.value("t2").toDouble()),
	     *eT3 = secBox(ev.value("t3").toDouble()), *ePrime = secBox(ev.value("prime").toDouble()),
	     *eGift = secBox(ev.value("gift").toDouble()), *eGift2 = secBox(ev.value("gift2").toDouble()),
	     *eGift3 = secBox(ev.value("gift3").toDouble()), *eBits = secBox(ev.value("bitsSec").toDouble()),
	     *eTip = secBox(ev.value("tipSec").toDouble()), *eFollow = secBox(ev.value("follow").toDouble()),
	     *eRaid = secBox(ev.value("raidSec").toDouble()), *eRaidV = secBox(ev.value("raidViewer").toDouble()),
	     *ePoints = secBox(ev.value("points").toDouble());
	auto *bitsPer = new QSpinBox();
	bitsPer->setRange(1, 100000);
	bitsPer->setValue(ev.value("bitsPer").toInt(100));
	bitsPer->setSuffix(" bit");
	fe->addRow(new QLabel(QString::fromUtf8("Secondi per ogni evento: positivi aggiungono, negativi tolgono (anche 1,5 s). 0 = spento.")));
	fe->addRow(QString::fromUtf8("Sub Tier 1"), eT1);
	fe->addRow(QString::fromUtf8("Sub Tier 2"), eT2);
	fe->addRow(QString::fromUtf8("Sub Tier 3"), eT3);
	fe->addRow(QString::fromUtf8("Sub Prime"), ePrime);
	fe->addRow(QString::fromUtf8("Ogni sub regalata Tier 1"), eGift);
	fe->addRow(QString::fromUtf8("Ogni sub regalata Tier 2"), eGift2);
	fe->addRow(QString::fromUtf8("Ogni sub regalata Tier 3"), eGift3);
	auto *bitsRow = new QHBoxLayout();
	bitsRow->addWidget(eBits);
	bitsRow->addWidget(new QLabel(QString::fromUtf8("ogni")));
	bitsRow->addWidget(bitsPer);
	fe->addRow(QString::fromUtf8("Bit"), bitsRow);
	fe->addRow(QString::fromUtf8("Donazioni (ogni 1 €, le altre valute convertite)"), eTip);
	fe->addRow(QString::fromUtf8("Follow (una volta a persona)"), eFollow);
	fe->addRow(QString::fromUtf8("Raid (fisso)"), eRaid);
	fe->addRow(QString::fromUtf8("Raid (ogni spettatore)"), eRaidV);
	auto *pointsOn = new QCheckBox(QString::fromUtf8("I punti canale cambiano il timer"));
	pointsOn->setChecked(ev.value("pointsOn").toBool());
	auto *pointsReward = new QLineEdit(ev.value("pointsReward").toString());
	pointsReward->setPlaceholderText(QString::fromUtf8("nome del premio (vuoto = tutti i premi)"));
	fe->addRow(pointsOn);
	fe->addRow(QString::fromUtf8("Solo il premio"), pointsReward);
	fe->addRow(QString::fromUtf8("Punti canale (ogni riscatto)"), ePoints);
	auto *testTitle = new QLabel(QString::fromUtf8("<b>Prova</b> (il timer deve essere avviato: la prova cambia davvero il timer e la barra)"));
	testTitle->setWordWrap(true);
	auto *testKind = choice({QString::fromUtf8("Tempo a mano"), QString::fromUtf8("Sub Tier 1"), QString::fromUtf8("Sub Tier 2"),
				 QString::fromUtf8("Sub Tier 3"), QString::fromUtf8("Sub Prime"), QString::fromUtf8("Sub regalate"),
				 QString::fromUtf8("Bit"), QString::fromUtf8("Donazione in euro"), QString::fromUtf8("Raid (spettatori)")},
				{"time", "t1", "t2", "t3", "prime", "gift", "bits", "tip", "raid"}, "time");
	auto *testValue = new QLineEdit();
	testValue->setPlaceholderText(QString::fromUtf8("tempo: +30s, -5m, +1h · sub: quante (es. 10) · regalate/bit/euro/raid: quantità"));
	auto *testBtn = new QPushButton(QString::fromUtf8("Prova"));
	auto *testRow = new QHBoxLayout();
	testRow->addWidget(testKind);
	testRow->addWidget(testValue, 1);
	testRow->addWidget(testBtn);
	tabs->addTab(scrollPage(pe), QString::fromUtf8("Eventi"));
	{
		auto *w = new QWidget();
		auto *f = new QVBoxLayout(w);
		testTitle->setText(QString::fromUtf8(
			"Simula un evento per vedere timer, barra ed effetti. Il timer deve essere avviato: la prova cambia "
			"davvero il tempo e la barra (poi li sistemi da «Controlli»)."));
		f->addWidget(testTitle);
		f->addLayout(testRow);
		// le prove non devono falsare la barra vera: si tolgono con un tasto
		auto *clearInfo = new QLabel();
		clearInfo->setWordWrap(true);
		clearInfo->setStyleSheet("color: #8a8d9a;");
		auto *clearTime = new QCheckBox(QString::fromUtf8("Togli anche il tempo che le prove hanno aggiunto al timer"));
		clearTime->setChecked(true);
		auto *clearBtn = new QPushButton(QString::fromUtf8("Togli le prove dalla barra"));
		auto refreshInfo = [this, clearInfo, clearBtn]() {
			QStringList parts;
			if (testSubs > 0)
				parts << QString::fromUtf8("%1 sub").arg(testSubs);
			if (testBits > 0)
				parts << QString::fromUtf8("%1 bit").arg(testBits);
			if (testEuro > 0)
				parts << QString::fromUtf8("%1 €").arg(testEuro, 0, 'f', 2);
			if (testSecs != 0)
				parts << QString::fromUtf8("%1 di tempo").arg(fmt(std::fabs(testSecs)));
			clearBtn->setEnabled(!parts.isEmpty());
			clearInfo->setText(parts.isEmpty()
						   ? QString::fromUtf8("Nessuna prova da togliere: la barra conta solo gli eventi veri.")
						   : QString::fromUtf8("Le prove hanno messo: %1. Toglile per riportare la barra ai soli eventi veri "
								       "(quelli veri arrivati nel frattempo restano).")
							     .arg(parts.join(", ")));
		};
		refreshInfo();
		connect(this, &Marathon::changed, clearInfo, refreshInfo);
		connect(clearBtn, &QPushButton::clicked, clearInfo, [this, clearTime]() { clearTests(clearTime->isChecked()); });
		f->addSpacing(12);
		f->addWidget(new QLabel(QString::fromUtf8("<b>Togli le prove</b>")));
		f->addWidget(clearInfo);
		f->addWidget(clearTime);
		f->addWidget(clearBtn);
		f->addStretch();
		tabs->addTab(w, QString::fromUtf8("Prova"));
	}

	// ---- Limite e ripresa
	auto *pl = new QWidget();
	auto *fl = new QFormLayout(pl);
	auto *cap = new QDoubleSpinBox();
	cap->setRange(0, 9000 * 24);
	cap->setDecimals(2);
	cap->setSuffix(QString::fromUtf8(" ore"));
	cap->setValue(c.value("capHours").toDouble());
	fl->addRow(QString::fromUtf8("Tetto massimo (0 = nessuno)"), cap);
	auto *capInfo = new QLabel(QString::fromUtf8(
		"Il tetto si conta dall'avvio: con 72 ore la maratona non può finire dopo quella data e ora, "
		"nemmeno mettendo in pausa. Arrivati al tetto il timer non sale più, nemmeno quando passa il tempo."));
	capInfo->setWordWrap(true);
	capInfo->setStyleSheet("color: #8a8d9a;");
	fl->addRow(capInfo);
	auto *resume = choice({QString::fromUtf8("Riprende da dov'era (il tempo a OBS chiuso non conta)"),
			       QString::fromUtf8("Va avanti lo stesso anche a OBS chiuso")},
			      {"pause", "run"}, c.value("resume").toString());
	fl->addRow(QString::fromUtf8("Se OBS si chiude o crasha"), resume);
	auto *mods = new QCheckBox(QString::fromUtf8("I mod possono usare !timer in chat"));
	mods->setChecked(c.value("mods").toBool(true));
	tabs->addTab(pl, QString::fromUtf8("Tetto e ripresa"));
	lc->insertWidget(lc->count() - 1, mods); // sotto ai comandi della chat

	// ---- Aspetto
	auto *pa = new QWidget();
	auto *fa = new QFormLayout(pa);
	// caratteri: prima quelli belli da internet (li carica la pagina del timer), poi quelli del PC
	auto *font = new QComboBox();
	font->setEditable(true);
	font->addItems({"Russo One", "Bebas Neue", "Anton", "Orbitron", "Bungee", "Rubik Mono One", "Press Start 2P"});
	font->insertSeparator(font->count());
	font->addItems(QFontDatabase::families());
	font->setCurrentText(look.value("font").toString());
	auto *size = new QSpinBox();
	size->setRange(10, 600);
	size->setValue(look.value("size").toInt(96));
	auto *color = colorButton(look.value("color").toString());
	auto *outline = colorButton(look.value("outline").toString());
	auto *outlineW = new QSpinBox();
	outlineW->setRange(0, 30);
	outlineW->setValue(look.value("outlineW").toInt(4));
	auto *shadow = new QCheckBox(QString::fromUtf8("Ombra"));
	shadow->setChecked(look.value("shadow").toBool(true));
	auto *bg = choice({QString::fromUtf8("Trasparente"), QString::fromUtf8("Colore"), QString::fromUtf8("Immagine o GIF")},
			  {"none", "color", "image"}, look.value("bg").toString());
	auto *bgColor = colorButton(look.value("bgColor").toString());
	auto *bgOpacity = new QSpinBox();
	bgOpacity->setRange(0, 100);
	bgOpacity->setSuffix(" %");
	bgOpacity->setValue(look.value("bgOpacity").toInt(60));
	auto *bgImage = new QLineEdit(look.value("bgImage").toString());
	auto *bgPick = new QPushButton(QString::fromUtf8("Scegli…"));
	connect(bgPick, &QPushButton::clicked, dlg, [dlg, bgImage]() {
		QString f = QFileDialog::getOpenFileName(dlg, QString::fromUtf8("Sfondo del timer"), QString(),
							 "Immagini (*.png *.jpg *.jpeg *.gif *.webp)");
		if (!f.isEmpty())
			bgImage->setText(f);
	});
	auto *imgRow = new QHBoxLayout();
	imgRow->addWidget(bgImage, 1);
	imgRow->addWidget(bgPick);
	auto *imgHint = new QLabel(QString::fromUtf8("Consigliata: 1000 × 400 px (la misura della fonte del timer). Se è diversa, regolala qui sotto."));
	imgHint->setWordWrap(true);
	imgHint->setStyleSheet("color: #8a8d9a;");
	auto *bgFit = choice({QString::fromUtf8("Intera, senza tagli"), QString::fromUtf8("Riempie tutto (taglia i bordi)"),
			      QString::fromUtf8("Stirata alla misura")},
			     {"contain", "cover", "stretch"}, look.value("bgFit").toString());
	auto *bgZoom = new QSpinBox();
	bgZoom->setRange(10, 400);
	bgZoom->setSuffix(" %");
	bgZoom->setValue(look.value("bgZoom").toInt(100));
	auto *bgX = new QSpinBox();
	bgX->setRange(0, 100);
	bgX->setSuffix(QString::fromUtf8(" % (0 = sinistra, 100 = destra)"));
	bgX->setValue(look.value("bgX").toInt(50));
	auto *bgY = new QSpinBox();
	bgY->setRange(0, 100);
	bgY->setSuffix(QString::fromUtf8(" % (0 = in alto, 100 = in basso)"));
	bgY->setValue(look.value("bgY").toInt(50));
	auto *radius = new QSpinBox();
	radius->setRange(0, 200);
	radius->setValue(look.value("radius").toInt(16));
	auto *top = new QLineEdit(look.value("top").toString());
	top->setPlaceholderText(QString::fromUtf8("es. MARATONA iFoderi"));
	auto *bottom = new QLineEdit(look.value("bottom").toString());
	auto *days = choice({QString::fromUtf8("I giorni (es. 1g 02:30:00)"), QString::fromUtf8("Solo le ore (es. 26:30:00)")},
			    {"auto", "hours"}, look.value("days").toString());
	auto *labColor = colorButton(look.value("labColor").toString());
	auto *labBg = colorButton(look.value("labBg").toString());
	auto *labBgOpacity = new QSpinBox();
	labBgOpacity->setRange(0, 100);
	labBgOpacity->setSuffix(QString::fromUtf8(" % (0 = senza sfondo)"));
	labBgOpacity->setValue(look.value("labBgOpacity").toInt(0));
	auto *labSize = new QSpinBox();
	labSize->setRange(5, 300);
	labSize->setSuffix(QString::fromUtf8(" % della grandezza del timer"));
	labSize->setValue(look.value("labSize").toInt(28));
	// regole di colore
	auto *rules = new QListWidget();
	rules->setMinimumHeight(110);
	auto ruleText = [](const QJsonObject &r) {
		return r.value("kind").toString() == "clock"
			       ? QString::fromUtf8("Alle %1 → %2").arg(r.value("time").toString(), r.value("color").toString())
			       : QString::fromUtf8("Sotto %1 → %2").arg(fmt(r.value("sec").toDouble()), r.value("color").toString());
	};
	QJsonArray ruleArr = c.value("rules").toArray();
	for (const QJsonValue &r : ruleArr) {
		auto *it = new QListWidgetItem(ruleText(r.toObject()));
		it->setData(Qt::UserRole, r.toObject());
		rules->addItem(it);
	}
	auto *ruleRow = new QHBoxLayout();
	auto *ruleKind = choice({QString::fromUtf8("Quando il timer scende sotto"), QString::fromUtf8("A un orario")},
				{"below", "clock"}, "below");
	auto *ruleSec = new QLineEdit();
	ruleSec->setPlaceholderText(QString::fromUtf8("es. 1h, 10m, 0, -30m"));
	auto *ruleTime = new QTimeEdit();
	ruleTime->setDisplayFormat("HH:mm");
	ruleTime->hide();
	auto *ruleColor = colorButton("#FF4D5E");
	auto *ruleAdd = new QPushButton("+");
	auto *ruleDel = new QPushButton(QString::fromUtf8("Togli"));
	connect(ruleKind, &QComboBox::currentIndexChanged, dlg, [ruleKind, ruleSec, ruleTime]() {
		bool clock = ruleKind->currentData().toString() == "clock";
		ruleSec->setVisible(!clock);
		ruleTime->setVisible(clock);
	});
	connect(ruleAdd, &QPushButton::clicked, dlg, [=]() {
		QJsonObject r{{"kind", ruleKind->currentData().toString()}, {"color", ruleColor->property("color").toString()}};
		if (r.value("kind").toString() == "clock")
			r["time"] = ruleTime->time().toString("HH:mm");
		else {
			double s;
			if (!parseDuration(ruleSec->text(), s))
				return;
			r["sec"] = s;
		}
		auto *it = new QListWidgetItem(ruleText(r));
		it->setData(Qt::UserRole, r);
		rules->addItem(it);
	});
	connect(ruleDel, &QPushButton::clicked, dlg, [rules]() { delete rules->currentItem(); });
	ruleRow->addWidget(ruleKind);
	ruleRow->addWidget(ruleSec, 1);
	ruleRow->addWidget(ruleTime, 1);
	ruleRow->addWidget(ruleColor);
	ruleRow->addWidget(ruleAdd);
	ruleRow->addWidget(ruleDel);
	delete pa; // diviso in schede più piccole: Timer, Sfondo, Scritte, Colori automatici
	auto formPage = [](const QString &intro) {
		auto *w = new QWidget();
		auto *f = new QFormLayout(w);
		if (!intro.isEmpty()) {
			auto *l = new QLabel(intro);
			l->setWordWrap(true);
			l->setStyleSheet("color: #8a8d9a;");
			f->addRow(l);
		}
		return std::make_pair(w, f);
	};
	{
		auto [w, f] = formPage(QString::fromUtf8("Come appaiono i numeri del timer."));
		f->addRow(QString::fromUtf8("Carattere"), font);
		f->addRow(QString::fromUtf8("Grandezza"), size);
		f->addRow(QString::fromUtf8("Colore"), color);
		f->addRow(QString::fromUtf8("Colore del contorno"), outline);
		f->addRow(QString::fromUtf8("Spessore del contorno"), outlineW);
		f->addRow(shadow);
		f->addRow(QString::fromUtf8("Oltre le 24 ore mostra"), days);
		tabs->addTab(scrollPage(w), QString::fromUtf8("Timer"));
	}
	{
		auto [w, f] = formPage(QString::fromUtf8("Il riquadro dietro al timer."));
		f->addRow(QString::fromUtf8("Tipo di sfondo"), bg);
		f->addRow(QString::fromUtf8("Colore"), bgColor);
		f->addRow(QString::fromUtf8("Opacità"), bgOpacity);
		f->addRow(QString::fromUtf8("Angoli arrotondati"), radius);
		f->addRow(QString::fromUtf8("Immagine o GIF"), imgRow);
		f->addRow(imgHint);
		f->addRow(QString::fromUtf8("Come sta l'immagine"), bgFit);
		f->addRow(QString::fromUtf8("Ingrandimento"), bgZoom);
		f->addRow(QString::fromUtf8("Spostamento orizzontale"), bgX);
		f->addRow(QString::fromUtf8("Spostamento verticale"), bgY);
		tabs->addTab(scrollPage(w), QString::fromUtf8("Sfondo"));
	}
	{
		auto [w, f] = formPage(QString::fromUtf8("Le due scritte facoltative sopra e sotto il timer."));
		f->addRow(QString::fromUtf8("Scritta sopra"), top);
		f->addRow(QString::fromUtf8("Scritta sotto"), bottom);
		f->addRow(QString::fromUtf8("Colore"), labColor);
		f->addRow(QString::fromUtf8("Grandezza"), labSize);
		f->addRow(QString::fromUtf8("Colore dello sfondo"), labBg);
		f->addRow(QString::fromUtf8("Opacità dello sfondo"), labBgOpacity);
		tabs->addTab(scrollPage(w), QString::fromUtf8("Scritte"));
	}
	{
		auto [w, f] = formPage(QString::fromUtf8(
			"Il timer cambia colore da solo: quando scende sotto un tempo (anche negativo) o a un orario. "
			"Se più regole valgono insieme, vince l'ultima della lista."));
		f->addRow(rules);
		f->addRow(ruleRow);
		tabs->addTab(scrollPage(w), QString::fromUtf8("Colori automatici"));
	}

	// ---- Animazioni
	auto *pn = new QWidget();
	auto *fn = new QFormLayout(pn);
	auto *aTimer = choice({QString::fromUtf8("Nessuna"), QString::fromUtf8("Trema"), QString::fromUtf8("Salto"),
			       QString::fromUtf8("Pulsa"), QString::fromUtf8("Bagliore"), QString::fromUtf8("Rimbalzo")},
			      {"none", "trema", "salto", "pulsa", "bagliore", "rimbalzo"}, anim.value("timer").toString());
	auto *aDelta = choice({QString::fromUtf8("Nessuna"), QString::fromUtf8("Cade dentro al timer"),
			       QString::fromUtf8("Sale e svanisce"), QString::fromUtf8("Esplode (pop)"),
			       QString::fromUtf8("Scivola da destra"), QString::fromUtf8("Pioggia di numeri")},
			      {"none", "cade", "sale", "pop", "scivola", "pioggia"}, anim.value("delta").toString());
	auto *aZero = choice({QString::fromUtf8("Niente"), QString::fromUtf8("Lampeggia"), QString::fromUtf8("Trema forte")},
			     {"none", "lampeggia", "tremaforte"}, anim.value("zero").toString());
	fn->addRow(QString::fromUtf8("Il timer quando cambia"), aTimer);
	fn->addRow(QString::fromUtf8("Scritta dei secondi aggiunti o tolti (es. +20s)"), aDelta);
	fn->addRow(QString::fromUtf8("Quando arriva a zero"), aZero);
	auto *aGoal = choice({QString::fromUtf8("Liscia"), QString::fromUtf8("Liquido con onde"), QString::fromUtf8("Rimbalzo"),
			      QString::fromUtf8("A scatti")},
			     {"liscia", "liquido", "rimbalzo", "scatti"}, anim.value("goalFill").toString());
	auto *aFlow = choice({QString::fromUtf8("Nessuno"), QString::fromUtf8("Bolle dal timer alla barra"),
			      QString::fromUtf8("Tifosi che esultano sopra la barra"), QString::fromUtf8("Monete e gemme che volano nella barra"),
			      QString::fromUtf8("Stelle cadenti dal timer alla barra"), QString::fromUtf8("Fuochi d'artificio sopra la barra"),
			      QString::fromUtf8("Cuoricini che volano nella barra"), QString::fromUtf8("Il tempo aggiunto vola nella barra")},
			     {"none", "bolle", "tifosi", "monete", "stelle", "fuochi", "cuori", "numeri"}, anim.value("flow").toString());
	auto *aFlowSize = choice({QString::fromUtf8("Molto piccolo"), QString::fromUtf8("Piccolo"), QString::fromUtf8("Normale"),
				  QString::fromUtf8("Grande")},
				 {"0.4", "0.65", "1", "1.4"}, anim.value("flowSize").toString("1"));
	auto *flowHint = new QLabel(QString::fromUtf8(
		"Parte a ogni evento che aggiunge tempo. Serve la fonte «Effetti maratona» (tasto in «Controlli»): "
		"trova da sola il timer e la barra ovunque siano nella scena. Lasciala grande come lo schermo, "
		"sopra alle altre fonti."));
	flowHint->setWordWrap(true);
	flowHint->setStyleSheet("color: #8a8d9a;");
	auto *cheerColor = colorButton(anim.value("cheerColor").toString("#FFC83D"));
	auto *cheerOutline = new QCheckBox(QString::fromUtf8("Contorno attorno agli omini"));
	cheerOutline->setChecked(anim.value("cheerOutline").toBool());
	auto *cheerOutlineColor = colorButton(anim.value("cheerOutlineColor").toString("#000000"));
	auto *addFx = new QPushButton(QString::fromUtf8("Metti gli effetti"));
	addFx->setToolTip(QString::fromUtf8("Aggiunge la fonte «Effetti maratona», grande come lo schermo"));
	connect(addFx, &QPushButton::clicked, dlg, []() {
		obs_video_info ovi;
		int w = 1920, h = 1080;
		if (obs_get_video_info(&ovi)) {
			w = (int)ovi.base_width;
			h = (int)ovi.base_height;
		}
		addBrowserSource(QString::fromUtf8("Effetti maratona"), QString("http://localhost:%1/effetti").arg(PORT), w, h);
	});
	auto *test = new QPushButton(QString::fromUtf8("Prova l'animazione (+20 s finti)"));
	connect(test, &QPushButton::clicked, dlg, [this]() {
		deltas.append(QJsonObject{{"id", ++deltaId}, {"s", 20.0}, {"test", true}});
		emit changed();
	});
	fn->addRow(test);
	fn->insertRow(0, new QLabel(QString::fromUtf8("Movimenti del timer.")));
	tabs->addTab(pn, QString::fromUtf8("Animazioni"));
	{
		auto *w = new QWidget();
		auto *f = new QFormLayout(w);
		f->addRow(QString::fromUtf8("Effetto"), aFlow);
		f->addRow(QString::fromUtf8("Grandezza"), aFlowSize);
		f->addRow(new QLabel(QString::fromUtf8("<b>Tifosi</b>")));
		f->addRow(QString::fromUtf8("Colore degli omini"), cheerColor);
		f->addRow(cheerOutline);
		f->addRow(QString::fromUtf8("Colore del contorno"), cheerOutlineColor);
		f->addRow(flowHint);
		effectsPage = w;
	}
	srcRow->addWidget(addFx);

	// ---- Barra obiettivo
	auto *pg = new QWidget();
	auto *fg = new QFormLayout(pg);
	auto *gOn = new QCheckBox(QString::fromUtf8("Barra obiettivo attiva"));
	gOn->setChecked(goal.value("on").toBool());
	auto *gSrc = choice({QString::fromUtf8("Sub (anche regalate)"), QString::fromUtf8("Bit"), QString::fromUtf8("Euro donati"),
			     QString::fromUtf8("Ore rimaste sul timer"), QString::fromUtf8("A mano")},
			    {"subs", "bits", "euro", "tempo", "manuale"}, goal.value("source").toString());
	auto *gTarget = new QDoubleSpinBox();
	gTarget->setRange(0.01, 1e9);
	gTarget->setDecimals(2);
	gTarget->setValue(goal.value("target").toDouble(100));
	auto *gManual = new QDoubleSpinBox();
	gManual->setRange(-1e9, 1e9);
	gManual->setDecimals(2);
	gManual->setValue(goal.value("manual").toDouble());
	auto *gLabel = new QLineEdit(goal.value("label").toString());
	auto *gShape = choice({QString::fromUtf8("Barra"), QString::fromUtf8("Cerchio"), QString::fromUtf8("Clessidra"),
			       QString::fromUtf8("Batteria"), QString::fromUtf8("Fucile"), QString::fromUtf8("Controller"),
			       QString::fromUtf8("Cuore")},
			      {"barra", "cerchio", "clessidra", "batteria", "fucile", "controller", "cuore"},
			      goal.value("shape").toString());
	auto *gFill = colorButton(goal.value("fill").toString());
	auto *gEmpty = colorButton(goal.value("empty").toString());
	auto *gText = colorButton(goal.value("text").toString());
	auto *gPos = choice({QString::fromUtf8("Sopra"), QString::fromUtf8("Sotto"), QString::fromUtf8("A sinistra"),
			     QString::fromUtf8("A destra"), QString::fromUtf8("Dentro la forma")},
			    {"sopra", "sotto", "sinistra", "destra", "dentro"}, goal.value("pos").toString());
	auto *gLabelSize = new QSpinBox();
	gLabelSize->setRange(6, 300);
	gLabelSize->setSuffix(" px");
	gLabelSize->setValue(goal.value("labelSize").toInt(34));
	auto *gNumSize = new QSpinBox();
	gNumSize->setRange(6, 300);
	gNumSize->setSuffix(" px");
	gNumSize->setValue(goal.value("numSize").toInt(26));
	auto *gLen = new QSpinBox();
	gLen->setRange(10, 100);
	gLen->setSuffix(QString::fromUtf8(" % della larghezza della fonte"));
	gLen->setValue(goal.value("barLen").toInt(92));
	auto *gThick = new QSpinBox();
	gThick->setRange(2, 100);
	gThick->setSuffix(QString::fromUtf8(" % dell'altezza della fonte"));
	gThick->setValue(goal.value("barThick").toInt(14));
	// traguardi intermedi: uno per riga, «numero scritta» (la scritta si può lasciare vuota)
	auto *gMarks = new QPlainTextEdit();
	{
		QStringList lines;
		for (const QJsonValue &v : goal.value("marks").toArray()) {
			QJsonObject m = v.toObject();
			double n = m.value("v").toDouble();
			QString num = n == std::floor(n) ? QString::number((qint64)n) : QString::number(n, 'f', 2).replace('.', ',');
			lines << (num + " " + m.value("t").toString()).trimmed();
		}
		gMarks->setPlainText(lines.join("\n"));
	}
	gMarks->setPlaceholderText(QString::fromUtf8("Uno per riga, prima il numero e poi la scritta:\n1000 Nuova webcam\n2500 Giornata in piscina\n4860 Tatuaggio"));
	gMarks->setMinimumHeight(110);
	auto *gMarkColor = colorButton(goal.value("markColor").toString("#FFFFFF"));
	auto *gMarkText = new QCheckBox(QString::fromUtf8("Mostra la scritta accanto alle tacche"));
	gMarkText->setChecked(goal.value("markText").toBool(true));
	auto *gMarkSize = new QSpinBox();
	gMarkSize->setRange(6, 200);
	gMarkSize->setSuffix(" px");
	gMarkSize->setValue(goal.value("markSize").toInt(18));
	fg->addRow(gOn);
	fg->addRow(new QLabel(QString::fromUtf8("<b>Cosa conta</b>")));
	fg->addRow(QString::fromUtf8("Conta"), gSrc);
	fg->addRow(QString::fromUtf8("Obiettivo da raggiungere"), gTarget);
	fg->addRow(QString::fromUtf8("Valore (solo «A mano»)"), gManual);
	fg->addRow(new QLabel(QString::fromUtf8("<b>Forma</b>")));
	fg->addRow(QString::fromUtf8("Forma"), gShape);
	fg->addRow(QString::fromUtf8("Lunghezza (solo barra)"), gLen);
	fg->addRow(QString::fromUtf8("Spessore (solo barra)"), gThick);
	fg->addRow(QString::fromUtf8("Colore pieno"), gFill);
	fg->addRow(QString::fromUtf8("Colore vuoto"), gEmpty);
	fg->addRow(QString::fromUtf8("Come si riempie"), aGoal);
	fg->addRow(new QLabel(QString::fromUtf8("<b>Traguardi intermedi</b>")));
	{
		auto *h = new QLabel(QString::fromUtf8(
			"Tacche dentro la forma con la loro scritta (es. su 10000 sub: 1000, 2500, 4860…). "
			"Quando il riempimento ci arriva, la tacca si illumina."));
		h->setWordWrap(true);
		h->setStyleSheet("color: #8a8d9a;");
		fg->addRow(h);
	}
	fg->addRow(gMarks);
	fg->addRow(gMarkText);
	fg->addRow(QString::fromUtf8("Colore delle tacche"), gMarkColor);
	fg->addRow(QString::fromUtf8("Grandezza delle scritte"), gMarkSize);
	fg->addRow(new QLabel(QString::fromUtf8("<b>Scritta</b>")));
	fg->addRow(QString::fromUtf8("Testo"), gLabel);
	fg->addRow(QString::fromUtf8("Posizione"), gPos);
	fg->addRow(QString::fromUtf8("Grandezza del testo"), gLabelSize);
	fg->addRow(QString::fromUtf8("Grandezza dei numeri"), gNumSize);
	fg->addRow(QString::fromUtf8("Colore"), gText);
	tabs->addTab(scrollPage(pg), QString::fromUtf8("Barra obiettivo"));
	tabs->addTab(effectsPage, QString::fromUtf8("Effetti"));

	// ---- salvataggio
	auto collect = [=]() {
		QJsonObject n = cfg;
		n["ev"] = QJsonObject{{"t1", eT1->value()},       {"t2", eT2->value()},      {"t3", eT3->value()},
				      {"prime", ePrime->value()}, {"gift", eGift->value()}, {"gift2", eGift2->value()},
				      {"gift3", eGift3->value()}, {"pointsOn", pointsOn->isChecked()},
				      {"pointsReward", pointsReward->text()},  {"bitsSec", eBits->value()},
				      {"bitsPer", bitsPer->value()}, {"tipSec", eTip->value()}, {"follow", eFollow->value()},
				      {"raidSec", eRaid->value()}, {"raidViewer", eRaidV->value()}, {"points", ePoints->value()}};
		n["startHours"] = startHours->value();
		n["capHours"] = cap->value();
		n["resume"] = resume->currentData().toString();
		n["mods"] = mods->isChecked();
		n["look"] = QJsonObject{{"font", font->currentText()},
					{"size", size->value()},
					{"color", color->property("color").toString()},
					{"outline", outline->property("color").toString()},
					{"outlineW", outlineW->value()},
					{"shadow", shadow->isChecked()},
					{"bg", bg->currentData().toString()},
					{"bgColor", bgColor->property("color").toString()},
					{"bgOpacity", bgOpacity->value()},
					{"bgImage", bgImage->text()},
					{"radius", radius->value()},
					{"top", top->text()},
					{"bottom", bottom->text()},
					{"days", days->currentData().toString()},
					{"bgFit", bgFit->currentData().toString()},
					{"bgZoom", bgZoom->value()},
					{"bgX", bgX->value()},
					{"bgY", bgY->value()},
					{"labColor", labColor->property("color").toString()},
					{"labBg", labBg->property("color").toString()},
					{"labBgOpacity", labBgOpacity->value()},
					{"labSize", labSize->value()}};
		QJsonArray ra;
		for (int i = 0; i < rules->count(); i++)
			ra.append(rules->item(i)->data(Qt::UserRole).toJsonObject());
		n["rules"] = ra;
		n["anim"] = QJsonObject{{"timer", aTimer->currentData().toString()},
					{"delta", aDelta->currentData().toString()},
					{"zero", aZero->currentData().toString()},
					{"goalFill", aGoal->currentData().toString()},
					{"flow", aFlow->currentData().toString()},
					{"flowSize", aFlowSize->currentData().toString()},
					{"cheerColor", cheerColor->property("color").toString()},
					{"cheerOutline", cheerOutline->isChecked()},
					{"cheerOutlineColor", cheerOutlineColor->property("color").toString()}};
		n["goal"] = QJsonObject{{"on", gOn->isChecked()},
					{"source", gSrc->currentData().toString()},
					{"target", gTarget->value()},
					{"manual", gManual->value()},
					{"label", gLabel->text()},
					{"shape", gShape->currentData().toString()},
					{"fill", gFill->property("color").toString()},
					{"empty", gEmpty->property("color").toString()},
					{"text", gText->property("color").toString()},
					{"pos", gPos->currentData().toString()},
					{"labelSize", gLabelSize->value()},
					{"numSize", gNumSize->value()},
					{"barLen", gLen->value()},
					{"barThick", gThick->value()},
					{"marks", parseMarks(gMarks->toPlainText())},
					{"markColor", gMarkColor->property("color").toString()},
					{"markText", gMarkText->isChecked()},
					{"markSize", gMarkSize->value()}};
		return n;
	};
	auto *saveRow = new QHBoxLayout();
	auto *undoBtn = new QPushButton(QString::fromUtf8("Annulla le modifiche"));
	auto *saveBtn = new QPushButton(QString::fromUtf8("Salva impostazioni"));
	saveBtn->setDefault(true);
	auto *liveHint = new QLabel(QString::fromUtf8("Le modifiche si vedono subito"));
	liveHint->setStyleSheet("color: #8a8d9a;");
	saveRow->addWidget(liveHint);
	saveRow->addStretch();
	auto *presetBtn = new QPushButton(QString::fromUtf8("Impostazioni consigliate"));
	presetBtn->setToolTip(QString::fromUtf8("Timer giallo su nero con un bel carattere, 24 ore, tetto di una settimana, "
						"eventi calcolati sul prezzo (1 sub = 5 minuti)"));
	saveRow->addWidget(presetBtn);
	saveRow->addWidget(undoBtn);
	saveRow->addWidget(saveBtn);
	root->addLayout(saveRow);
	// Ogni modifica si applica subito (anteprima dal vivo); «Annulla» torna all'ultimo salvataggio
	// «Annulla» torna all'ultimo «Salva» (anche dopo le impostazioni consigliate, che riaprono la finestra)
	if (lastSaved.isEmpty())
		lastSaved = cfg;
	auto saved = std::make_shared<QJsonObject>(lastSaved);
	auto *apply = new QTimer(dlg);
	apply->setSingleShot(true);
	apply->setInterval(120);
	connect(apply, &QTimer::timeout, dlg, [this, collect]() { setConfig(collect()); });
	auto kick = [apply]() { apply->start(); };
	for (QWidget *w : dlg->findChildren<QWidget *>()) {
		if (auto *x = qobject_cast<QDoubleSpinBox *>(w))
			connect(x, &QDoubleSpinBox::valueChanged, dlg, kick);
		else if (auto *x = qobject_cast<QSpinBox *>(w))
			connect(x, &QSpinBox::valueChanged, dlg, kick);
		else if (auto *x = qobject_cast<QComboBox *>(w))
			connect(x, &QComboBox::currentIndexChanged, dlg, kick);
		else if (auto *x = qobject_cast<QCheckBox *>(w))
			connect(x, &QCheckBox::toggled, dlg, kick);
		else if (auto *x = qobject_cast<QPlainTextEdit *>(w))
			connect(x, &QPlainTextEdit::textChanged, dlg, kick);
		else if (auto *x = qobject_cast<QLineEdit *>(w)) {
			if (x != custom && x != testValue && x != ruleSec)
				connect(x, &QLineEdit::textChanged, dlg, kick);
		} else if (auto *x = qobject_cast<QPushButton *>(w)) {
			if (x->property("color").isValid())
				connect(x, &QPushButton::clicked, dlg, kick); // colori: dopo la scelta
		}
	}
	connect(rules->model(), &QAbstractItemModel::rowsInserted, dlg, kick);
	connect(rules->model(), &QAbstractItemModel::rowsRemoved, dlg, kick);
	connect(saveBtn, &QPushButton::clicked, dlg, [this, collect, saved]() {
		setConfig(collect());
		*saved = cfg;
		lastSaved = cfg;
	});
	connect(presetBtn, &QPushButton::clicked, dlg, [this, dlg]() {
		if (QMessageBox::question(dlg, QString::fromUtf8("Timer maratona"),
					  QString::fromUtf8("Metto le impostazioni consigliate (aspetto, durata, tetto ed eventi)? "
							    "Con «Annulla le modifiche» puoi tornare indietro.")) != QMessageBox::Yes)
			return;
		// 1 sub Tier 1 (4,99 €) = 5 minuti → circa 1 minuto per ogni euro; il resto in proporzione
		QJsonObject n = cfg;
		n["ev"] = QJsonObject{{"t1", 300.0},   {"t2", 600.0},    {"t3", 1500.0},  {"prime", 300.0},
				      {"gift", 300.0}, {"gift2", 600.0}, {"gift3", 1500.0}, {"bitsSec", 60.0},
				      {"bitsPer", 100}, {"tipSec", 60.0},  {"follow", 0.0},  {"raidSec", 120.0},
				      {"raidViewer", 0.0}, {"pointsOn", false}, {"pointsReward", ""}, {"points", 0.0}};
		n["startHours"] = 24.0;
		n["capHours"] = 168.0;
		QJsonObject look = n.value("look").toObject();
		for (auto [k, v] : std::initializer_list<std::pair<const char *, QJsonValue>>{
			     {"font", "Russo One"}, {"size", 110},       {"color", "#FFC83D"},  {"outline", "#000000"},
			     {"outlineW", 0},       {"shadow", true},     {"bg", "color"},       {"bgColor", "#0B0B0F"},
			     {"bgOpacity", 88},     {"radius", 26},       {"top", "MARATONA"},   {"bottom", ""},
			     {"labColor", "#FFFFFF"}, {"labBgOpacity", 0}, {"labSize", 26},    {"days", "auto"}})
			look[k] = v;
		n["look"] = look;
		n["rules"] = QJsonArray{QJsonObject{{"kind", "below"}, {"sec", 3600}, {"color", "#FF9F43"}},
					QJsonObject{{"kind", "below"}, {"sec", 0}, {"color", "#FF4D5E"}}};
		QJsonObject an = n.value("anim").toObject();
		an["timer"] = "pulsa";
		an["delta"] = "cade";
		an["zero"] = "lampeggia";
		an["goalFill"] = "liquido";
		an["flow"] = "tifosi";
		an["flowSize"] = "0.65";
		an["cheerColor"] = "#FFC83D";
		n["anim"] = an;
		setConfig(n);
		QWidget *parent = dlg->parentWidget();
		dlg->close(); // si riapre con i valori nuovi
		QTimer::singleShot(150, parent, [this, parent]() { openWindow(parent); });
	});
	connect(undoBtn, &QPushButton::clicked, dlg, [this, dlg, saved]() {
		setConfig(*saved);
		QWidget *parent = dlg->parentWidget();
		dlg->close(); // si riapre con i valori salvati
		QTimer::singleShot(150, parent, [this, parent]() { openWindow(parent); });
	});
	connect(testBtn, &QPushButton::clicked, dlg, [this, dlg, collect, testKind, testValue]() {
		if (!active) {
			QMessageBox::information(dlg, QString::fromUtf8("Timer maratona"),
						 QString::fromUtf8("Avvia prima il timer (scheda Controlli), poi fai la prova."));
			return;
		}
		setConfig(collect()); // la prova usa i valori appena scritti
		QString k = testKind->currentData().toString();
		QString txt = testValue->text().trimmed();
		if (k == "time") {
			double sec;
			if (!parseDuration(txt, sec)) {
				QMessageBox::information(dlg, QString::fromUtf8("Timer maratona"), QString::fromUtf8("Scrivi per esempio +30s, -5m o +1h."));
				return;
			}
			addSeconds(sec, "prova");
			return;
		}
		FeedEvent e;
		e.login = QString("prova%1").arg(++n); // ogni prova conta come persona diversa
		e.name = e.login;
		e.id = "prova-" + e.login;
		e.time = QDateTime::currentSecsSinceEpoch();
		double amount = txt.isEmpty() ? 1 : txt.replace(',', '.').toDouble();
		if (k == "gift") {
			e.type = "gift";
			e.value = std::max(1.0, amount);
			e.what = QString::fromUtf8("ha regalato %1 sub").arg((int)e.value);
		} else if (k == "bits" || k == "tip" || k == "raid") {
			e.type = k;
			e.value = amount;
		} else {
			e.type = "sub";
			e.value = 1;
			e.what = k == "prime" ? "Prime" : k == "t3" ? "Tier 3" : k == "t2" ? "Tier 2" : "Tier 1";
		}
		if (k == "gift" || k == "bits" || k == "tip" || k == "raid") {
			onEvent(e);
			return;
		}
		// sub: tante quante ne scrivi, una dopo l'altra come in live (ognuna col suo «+»)
		int count = std::clamp((int)std::lround(amount), 1, 1000);
		int spaced = std::min(count, 20); // le prime 20 una alla volta, le altre tutte insieme
		for (int i = 0; i < spaced; i++) {
			FeedEvent one = e;
			one.login = QString("prova%1").arg(++n);
			one.id = "prova-" + one.login;
			QTimer::singleShot(i * 450, this, [this, one]() {
				FeedEvent ev = one;
				ev.time = QDateTime::currentSecsSinceEpoch();
				onEvent(ev);
			});
		}
		if (count > spaced) {
			QTimer::singleShot(spaced * 450, this, [this, e, count, spaced]() {
				batching = true;
				batchSum = 0;
				for (int i = spaced; i < count; i++) {
					FeedEvent one = e;
					one.login = QString("prova%1").arg(++n);
					one.id = "prova-" + one.login;
					one.time = QDateTime::currentSecsSinceEpoch();
					onEvent(one);
				}
				batching = false;
				if (batchSum != 0) {
					deltas.append(QJsonObject{{"id", ++deltaId}, {"s", batchSum}});
					while (deltas.size() > 10)
						deltas.removeFirst();
				}
				save();
			});
		}
	});

	connect(startBtn, &QPushButton::clicked, dlg, [this, dlg, collect, startHours]() {
		if (active && QMessageBox::question(dlg, QString::fromUtf8("Timer maratona"),
						    QString::fromUtf8("Il timer è già in corso. Lo riparto da capo?")) != QMessageBox::Yes)
			return;
		setConfig(collect());
		begin(startHours->value() * 3600);
	});
	connect(pauseBtn, &QPushButton::clicked, dlg, [this]() { pause(!isPaused); });
	auto doCustom = [this, custom, dlg]() {
		double s;
		if (!parseDuration(custom->text(), s)) {
			QMessageBox::information(dlg, QString::fromUtf8("Timer maratona"),
						 QString::fromUtf8("Scrivi per esempio +45s, -10m, +1h30m o 90 (secondi)."));
			return;
		}
		addSeconds(s, "manuale");
		custom->clear();
	};
	connect(customAdd, &QPushButton::clicked, dlg, doCustom);
	connect(custom, &QLineEdit::returnPressed, dlg, doCustom);
	connect(resetBtn, &QPushButton::clicked, dlg, [this, dlg]() {
		if (QMessageBox::question(dlg, QString::fromUtf8("Timer maratona"), QString::fromUtf8("Azzerare il timer?")) ==
		    QMessageBox::Yes)
			reset();
	});
	connect(addTimer, &QPushButton::clicked, dlg, [this, collect]() {
		setConfig(collect());
		addBrowserSource(QString::fromUtf8("Timer maratona"), QString("http://localhost:%1/timer").arg(PORT), 1000, 400);
	});
	connect(addGoal, &QPushButton::clicked, dlg, [this, collect]() {
		setConfig(collect());
		addBrowserSource(QString::fromUtf8("Barra obiettivo"), QString("http://localhost:%1/goal").arg(PORT), 1000, 300);
	});

	auto *tick = new QTimer(dlg);
	auto refresh = [this, big, info, pauseBtn]() {
		double r = remaining();
		big->setText(fmt(r));
		big->setStyleSheet(QString("font-size: 40px; font-weight: bold; padding: 10px; color: %1;").arg(r < 0 ? "#FF4D5E" : "#FFFFFF"));
		pauseBtn->setText(!active ? QString::fromUtf8("(il timer non è avviato)")
				  : isPaused ? QString::fromUtf8("▶ Riprendi")
					     : QString::fromUtf8("⏸ Pausa"));
		pauseBtn->setEnabled(active);
		QString s = !active ? QString::fromUtf8("Fermo") : isPaused ? QString::fromUtf8("In pausa") : QString::fromUtf8("In corso");
		if (active && capEnd)
			s += QString::fromUtf8(" · tetto: %1").arg(QDateTime::fromMSecsSinceEpoch(capEnd).toString("dd/MM HH:mm"));
		if (active && !isPaused)
			s += QString::fromUtf8(" · finisce: %1").arg(QDateTime::fromMSecsSinceEpoch(endAt).toString("dd/MM HH:mm:ss"));
		info->setText(s);
	};
	connect(tick, &QTimer::timeout, dlg, refresh);
	tick->start(200);
	refresh();
	dlg->show();
}
