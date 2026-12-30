#include "subgoal.hpp"
#include "auth.hpp"
#include "feed.hpp"
#include "i18n.hpp"
#include "safe_file.hpp"
#include "settings_window.hpp"
#include "twitch.hpp"
#include "twitch_web.hpp"

#include <obs-frontend-api.h>
#include <obs-module.h>
#include <plugin-support.h>

#include <QApplication>
#include <QCheckBox>
#include <QColorDialog>
#include <QComboBox>
#include <QDateTime>
#include <QDialog>
#include <QDoubleSpinBox>
#include <QEvent>
#include <QFile>
#include <QGridLayout>
#include <QHBoxLayout>
#include <QJsonArray>
#include <QJsonDocument>
#include <QLabel>
#include <QLineEdit>
#include <QMessageBox>
#include <QPointer>
#include <QPushButton>
#include <QScreen>
#include <QScrollArea>
#include <QSpinBox>
#include <QTimer>
#include <QVBoxLayout>

#include <algorithm>
#include <cmath>
#include <map>
#include <memory>
#include <thread>

double toEuro(double amount, const QString &currency); // marathon.cpp

namespace subgoal {

namespace {

constexpr int PORT = 38458;
const char *STYLES[] = {"fumetto", "pulito", "arcade", "neon", "cerchio", "minimo", "blocco", "riquadro"};
const char *KINDS[] = {"prime", "t1", "t2", "t3", "bits", "tips"};
enum { PRIME, T1, T2, T3, BITS, TIPS };

qint64 nowMs()
{
	return QDateTime::currentMSecsSinceEpoch();
}

QJsonObject colors(const char *fill, const char *text, const char *edge)
{
	return QJsonObject{{"fill", fill}, {"text", text}, {"edge", edge}};
}

QJsonObject styleColors(const QString &style)
{
	static const std::map<QString, QJsonObject> all = {
		{"fumetto", colors("#FFC83D", "#E8322E", "#101014")}, {"pulito", colors("#FFC83D", "#FFFFFF", "#0F1016")},
		{"arcade", colors("#5CFF6B", "#FFFFFF", "#FFFFFF")},  {"neon", colors("#C21FA0", "#FFFFFF", "#FF7AE0")},
		{"cerchio", colors("#FFC83D", "#FFFFFF", "#0F1016")}, {"minimo", colors("#FFFFFF", "#FFFFFF", "#000000")},
		{"blocco", colors("#F5222D", "#FFFFFF", "#000000")},  {"riquadro", colors("#F5222D", "#FFFFFF", "#E0262F")}};
	auto it = all.find(style);
	return it == all.end() ? all.at("fumetto") : it->second;
}

QJsonObject defaults()
{
	QJsonObject cols;
	for (const char *s : STYLES)
		cols[s] = styleColors(s);
	return QJsonObject{{"style", "fumetto"},
			   {"colors", cols},
			   {"kinds", QJsonObject{{"prime", true}, {"t1", true}, {"t2", true}, {"t3", true}, {"bits", false}, {"tips", false}}},
			   {"bitsPer", 500},
			   {"euroPer", 5},
			   {"from", "all"}, // all = tutti gli abbonati del canale, live = solo questa diretta, reset = da «Azzera»
			   {"goals", QJsonArray{QJsonObject{{"v", 50}, {"t", ""}}, QJsonObject{{"v", 75}, {"t", ""}}, QJsonObject{{"v", 100}, {"t", ""}}}},
			   {"names", true},
			   {"party", true},
			   {"sound", true}};
}

QJsonObject merge(QJsonObject base, const QJsonObject &over)
{
	for (auto it = over.begin(); it != over.end(); ++it)
		if (it.value().isObject() && base.value(it.key()).isObject())
			base[it.key()] = merge(base.value(it.key()).toObject(), it.value().toObject());
		else
			base[it.key()] = it.value();
	return base;
}

QString filePath()
{
	char *p = obs_module_config_path("subgoal.json");
	QString s = QString::fromUtf8(p ? p : "");
	bfree(p);
	return s;
}

QByteArray moduleFile(const QString &name)
{
	char *p = obs_module_file(("subgoal/" + name).toUtf8().constData());
	QFile f(QString::fromUtf8(p ? p : ""));
	bfree(p);
	return f.open(QIODevice::ReadOnly) ? f.readAll() : QByteArray();
}

// ---- quello che si conta (tutto dal thread dell'interfaccia) ----------------------------------------------
struct Count {
	double n[6] = {0, 0, 0, 0, 0, 0}; // dall'ultimo azzeramento
	QString last;
	qint64 liveSeen = 0;           // ultima volta in diretta (secondi)
	std::map<double, qint64> done; // obiettivi già festeggiati

	QJsonObject json() const
	{
		QJsonArray a;
		for (double x : n)
			a.append(x);
		QJsonArray d;
		for (const auto &[v, t] : done)
			d.append(QJsonArray{v, (double)t});
		return QJsonObject{{"n", a}, {"last", last}, {"liveSeen", (double)liveSeen}, {"done", d}};
	}
	static Count from(const QJsonObject &o)
	{
		Count c;
		const QJsonArray a = o.value("n").toArray();
		for (int i = 0; i < 6 && i < a.size(); i++)
			c.n[i] = std::max(0.0, a[i].toDouble());
		c.last = o.value("last").toString();
		c.liveSeen = (qint64)o.value("liveSeen").toDouble();
		for (const QJsonValue &v : o.value("done").toArray())
			c.done[v.toArray()[0].toDouble()] = (qint64)v.toArray()[1].toDouble();
		return c;
	}
};

QJsonObject cfg;     // quella che si usa: con la finestra aperta è la bozza che si sta modificando
QJsonObject liveCfg; // quella salvata: la barra in scena e gli arrivi veri usano sempre questa
int liveDepth = 0;

// Finché c'è, cfg è quella salvata
struct LiveScope {
	LiveScope()
	{
		if (liveDepth++ == 0)
			std::swap(cfg, liveCfg);
	}
	~LiveScope()
	{
		if (--liveDepth == 0)
			std::swap(cfg, liveCfg);
	}
};
QJsonObject saved; // conteggi degli altri account
QString owner;     // account di adesso
Count count;
bool started = false;

// Totale vero del canale, da Twitch
bool totalsOk = false;
QString totalsProblem;
double snap[4] = {0, 0, 0, 0};
double hold[4] = {0, 0, 0, 0}; // un abbonamento nuovo si vede subito, anche se Twitch ci mette un po' ad aggiungerlo
qint64 holdUntil[4] = {0, 0, 0, 0};
bool fetching = false;
qint64 fetchedAt = 0;
qint64 polledAt = 0; // ultima volta che la barra in scena ha chiesto i dati

QJsonArray events; // ultimi arrivi, per le animazioni
int eventId = 0;
int fakeSeq = 0;
QJsonArray fakes; // prove: solo per l'anteprima
double extra = 0;  // quanto hanno aggiunto le prove nell'anteprima
double sceneExtra = 0; // e nella scena
void endSceneFakes();
bool inScene();
QString fakeLast;
QPointer<QWidget> window;
std::function<void()> refreshWindow;

// La finestra si aggiorna dopo, fuori da LiveScope: lei guarda la bozza
void poke()
{
	QMetaObject::invokeMethod(qApp, []() {
		if (refreshWindow)
			refreshWindow();
	}, Qt::QueuedConnection);
}

void save()
{
	if (!started)
		return;
	if (!owner.isEmpty())
		saved[owner] = count.json();
	pbSaveFile(filePath(), QJsonDocument(QJsonObject{{"cfg", liveDepth ? cfg : liveCfg}, {"counts", saved}}).toJson(QJsonDocument::Compact));
}

bool on(int kind)
{
	return cfg.value("kinds").toObject().value(KINDS[kind]).toBool();
}

bool anySub()
{
	return on(PRIME) || on(T1) || on(T2) || on(T3);
}

bool wholeChannel()
{
	return cfg.value("from").toString() == "all" && anySub();
}

// Solo bit o solo donazioni: la barra va in bit o in euro. Mescolati: si trasformano in sub
QString unit()
{
	if (anySub() || (on(BITS) && on(TIPS)))
		return "sub";
	return on(BITS) ? "bits" : on(TIPS) ? "euro" : "sub";
}

double tier(int i)
{
	return std::max(snap[i], nowMs() < holdUntil[i] ? hold[i] : 0.0);
}

double value()
{
	const QString u = unit();
	if (u == "bits")
		return count.n[BITS];
	if (u == "euro")
		return count.n[TIPS];
	double v = 0;
	if (wholeChannel() && totalsOk) {
		// nel totale Twitch non distingue le Prime dalle Tier 1: stanno insieme
		v = (on(PRIME) || on(T1) ? tier(T1) : 0) + (on(T2) ? tier(T2) : 0) + (on(T3) ? tier(T3) : 0);
	} else {
		for (int i = PRIME; i <= T3; i++)
			v += on(i) ? count.n[i] : 0;
	}
	if (on(BITS))
		v += count.n[BITS] / std::max(1.0, cfg.value("bitsPer").toDouble());
	if (on(TIPS))
		v += count.n[TIPS] / std::max(0.01, cfg.value("euroPer").toDouble());
	return v;
}

std::vector<std::pair<double, QString>> goals()
{
	std::vector<std::pair<double, QString>> g;
	for (const QJsonValue &v : cfg.value("goals").toArray()) {
		const double n = v.toObject().value("v").toDouble();
		if (n > 0)
			g.push_back({n, v.toObject().value("t").toString().trimmed()});
	}
	std::sort(g.begin(), g.end(), [](const auto &a, const auto &b) { return a.first < b.first; });
	g.erase(std::unique(g.begin(), g.end(), [](const auto &a, const auto &b) { return a.first == b.first; }), g.end());
	if (g.empty())
		g.push_back({50, QString()});
	return g;
}

double targetFor(double v)
{
	const auto g = goals();
	for (const auto &x : g)
		if (v < x.first - 1e-9)
			return x.first;
	// raggiunti tutti: si va da soli verso la prossima cifra tonda (253 → 300)
	double step = 25;
	while (v >= step * 10 || (step == 25 && v >= 100))
		step = step == 25 ? 50 : step * 10;
	return std::max(g.back().first, 0.0) < (std::floor(v / step + 1e-9) + 1) * step ? (std::floor(v / step + 1e-9) + 1) * step : g.back().first;
}

QString number(double v)
{
	const QLocale l = pbItalian() ? QLocale(QLocale::Italian) : QLocale(QLocale::English);
	return std::abs(v - std::round(v)) < 0.005 ? l.toString((qlonglong)std::llround(v)) : l.toString(v, 'f', 2);
}

// Obiettivi già superati senza un arrivo (es. il totale letto all'avvio): niente festa.
// changed: è cambiato cosa si conta (o gli obiettivi), quindi quelli di prima non valgono più
void settleGoals(bool changed = false)
{
	if (changed)
		count.done.clear();
	const double v = value();
	const qint64 t = QDateTime::currentSecsSinceEpoch();
	for (const auto &g : goals()) {
		auto it = count.done.find(g.first);
		if (v >= g.first - 1e-9) {
			if (it == count.done.end())
				count.done[g.first] = t;
		} else if (it != count.done.end() && t - it->second > 24 * 3600) {
			count.done.erase(it); // sceso di nuovo sotto: la prossima volta si festeggia ancora
		}
	}
}

// Obiettivo superato passando da before ad after (vuoto se nessuno). Il più alto, con le scritte di tutti.
QJsonObject crossed(double before, double after, bool real)
{
	auto all = goals();
	const double next = targetFor(before);
	if (next > all.back().first)
		all.push_back({next, QString()}); // la cifra tonda dopo l'ultimo
	double v = 0;
	QStringList texts;
	for (const auto &g : all) {
		if (after < g.first - 1e-9 || (real ? count.done.count(g.first) > 0 : before >= g.first - 1e-9))
			continue;
		if (real)
			count.done[g.first] = QDateTime::currentSecsSinceEpoch();
		v = g.first;
		if (!g.second.isEmpty())
			texts << g.second;
	}
	return v > 0 ? QJsonObject{{"v", v}, {"t", texts.join(" + ")}} : QJsonObject();
}

// ---- arrivi -------------------------------------------------------------------------------------------------

// kind: cosa è arrivato; n: quanti; isNew: un abbonato in più nel canale (i rinnovi c'erano già)
void arrived(int kind, double n, const QString &name, bool isNew, bool gift, int months)
{
	LiveScope live;
	if (sceneExtra > 0)
		endSceneFakes(); // arriva una sub vera: si torna ai numeri veri
	const double before = value(), target = targetFor(before);
	if (!on(kind) && !(wholeChannel() && totalsOk && (kind == PRIME || kind == T1) && (on(PRIME) || on(T1)))) {
		count.n[kind] += n; // contato lo stesso: se poi si mette la spunta c'è già
		save();
		return;
	}
	if (kind <= T3 && isNew) {
		const int k = kind == PRIME ? T1 : kind;
		hold[k] = tier(k) + n;
		holdUntil[k] = nowMs() + 5 * 60 * 1000;
	}
	count.n[kind] += n;
	const double after = value();
	QString text;
	const QString u = unit();
	if (kind == BITS)
		text = u == "bits" ? TR("+%1 da %2").arg(number(n), name) : TR("%1 bit da %2").arg(number(n), name);
	else if (kind == TIPS)
		text = TR("%1 € da %2").arg(number(n), name);
	else if (gift)
		text = TR("+%1 da %2").arg(number(n), name);
	else if (after > before + 1e-9)
		text = "+1 " + name;
	else
		text = months > 1 ? TR("%1 · %2 mesi").arg(name).arg(months) : name;
	count.last = name;
	QJsonObject e{{"id", ++eventId}, {"after", after}, {"target", target}, {"name", name}};
	if (cfg.value("names").toBool())
		e["text"] = text;
	else if (after > before + 1e-9 && kind <= T3)
		e["text"] = "+" + number(n);
	const QJsonObject r = crossed(before, after, true);
	if (!r.isEmpty()) {
		e["reach"] = r;
		// la barra si riempie sull'obiettivo raggiunto, poi passa al prossimo
		e["target"] = r.value("v");
	}
	events.append(e);
	while (events.size() > 60)
		events.removeFirst();
	save();
	poke();
}

std::map<QString, qint64> primes; // chi si è abbonato con Prime, dalla chat

void onEvent(const FeedEvent &e)
{
	LiveScope live;
	const qint64 t = e.time;
	if (t < QDateTime::currentSecsSinceEpoch() - 120)
		return; // storico, non eventi nuovi
	const QString who = e.login.toLower(), name = e.name.isEmpty() ? e.login : e.name;
	// lo stesso evento può arrivare da Twitch e da StreamElements: una volta sola
	static std::map<QString, qint64> seen;
	auto once = [&](const QString &key, qint64 window) {
		auto it = seen.find(key);
		if (it != seen.end() && std::llabs(it->second - t) < window)
			return false;
		seen[key] = t;
		return true;
	};
	if (e.type == "sub") {
		const QString tr = e.tier.toLower();
		if (tr == "prime" || e.what.contains("Prime"))
			primeHint(who); // vale anche se arriva dopo quello di Twitch
		if (!once("sub:" + who, 300))
			return;
		const int kind = tr == "3000" || e.what.contains("Tier 3")   ? T3
				 : tr == "2000" || e.what.contains("Tier 2") ? T2
									     : T1;
		const int months = (int)e.value;
		auto go = [who, name, kind, months]() {
			auto p = primes.find(who);
			const bool prime = kind == T1 && p != primes.end() && nowMs() - p->second < 5 * 60 * 1000;
			arrived(prime ? PRIME : kind, 1, name, months <= 1, false, months);
		};
		// Twitch chiama «Tier 1» anche le Prime: se contano in modo diverso si aspetta un attimo la chat, che lo dice
		if (kind == T1 && on(PRIME) != on(T1) && !(wholeChannel() && totalsOk))
			QTimer::singleShot(4000, qApp, go);
		else
			QTimer::singleShot(800, qApp, go);
	} else if (e.type == "gift") {
		// pacchetti di regali: i singoli e il pacchetto si contano una volta sola, e in live escono insieme
		struct Burst {
			qint64 time = 0;
			int counted = 0;
			bool pack = false;
			int waiting = 0;
		};
		static std::map<QString, Burst> bursts;
		Burst &b = bursts[who];
		if (std::llabs(b.time - t) > 20) {
			const int waiting = b.waiting;
			b = Burst{};
			b.waiting = waiting;
		}
		b.time = t;
		const bool single = e.value <= 1 && (e.what.contains(QString::fromUtf8("→")) || e.what.contains("abbonamento a "));
		int n;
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
		if (n <= 0)
			return;
		const int kind = e.tier == "3000" ? T3 : e.tier == "2000" ? T2 : T1;
		const bool first = b.waiting == 0;
		b.waiting += n;
		if (first)
			QTimer::singleShot(1500, qApp, [who, name, kind]() {
				Burst &x = bursts[who];
				const int all = x.waiting;
				x.waiting = 0;
				if (all > 0)
					arrived(kind, all, name, true, true, 0);
			});
	} else if (e.type == "bits") {
		if (once(QString("bits:%1:%2").arg(who).arg(e.value), 30))
			arrived(BITS, e.value, name, false, false, 0);
	} else if (e.type == "tip") {
		if (once(QString("tip:%1:%2").arg(who).arg(e.value), 30))
			arrived(TIPS, toEuro(e.value, e.currency), name, false, false, 0);
	}
}

// ---- totale degli abbonati, da Twitch -------------------------------------------------------------------------

void fetchTotals()
{
	if (fetching || !wholeChannel() || Auth::instance().platform() != "twitch" || !Twitch::instance().linked())
		return;
	fetching = true;
	fetchedAt = nowMs();
	const QString forWho = owner;
	std::thread([forWho]() {
		const QString id = Twitch::instance().broadcasterId();
		double n[4] = {0, 0, 0, 0};
		bool ok = !id.isEmpty();
		QString cursor, why;
		for (int page = 0; ok && page < 300; page++) {
			QJsonObject o;
			ok = Twitch::instance().helix("GET", "subscriptions?first=100&broadcaster_id=" + id + (cursor.isEmpty() ? QString() : "&after=" + cursor), {}, &o);
			if (!ok) {
				why = o.value("message").toString();
				break;
			}
			const QJsonArray data = o.value("data").toArray();
			for (const QJsonValue &v : data) {
				const QJsonObject s = v.toObject();
				if (s.value("user_id").toString() == id)
					continue; // il canale risulta abbonato a sé stesso
				const QString tr = s.value("tier").toString();
				n[tr == "3000" ? T3 : tr == "2000" ? T2 : T1]++;
			}
			cursor = o.value("pagination").toObject().value("cursor").toString();
			if (cursor.isEmpty() || data.isEmpty())
				break;
		}
		QMetaObject::invokeMethod(qApp, [forWho, ok, why, n0 = n[1], n1 = n[2], n2 = n[3]]() {
			LiveScope live;
			fetching = false;
			if (forWho != owner)
				return fetchTotals(); // nel frattempo è cambiato account
			if (ok) {
				if (!totalsOk || snap[T1] != n0 || snap[T2] != n1 || snap[T3] != n2)
					obs_log(LOG_INFO, "subgoal: abbonati del canale %d (Tier 1 e Prime %d, Tier 2 %d, Tier 3 %d)",
						(int)(n0 + n1 + n2), (int)n0, (int)n1, (int)n2);
				totalsOk = true;
				totalsProblem.clear();
				snap[T1] = n0;
				snap[T2] = n1;
				snap[T3] = n2;
				settleGoals();
			} else if (!totalsOk) {
				totalsProblem = why.isEmpty() ? QString("?") : why;
				obs_log(LOG_WARNING, "subgoal: abbonati del canale non letti (%s)", totalsProblem.toUtf8().constData());
			}
			poke();
		});
	}).detach();
}

void resetCount()
{
	LiveScope live;
	const qint64 seen = count.liveSeen;
	count = Count{};
	count.liveSeen = seen;
	settleGoals();
	save();
	poke();
}

void checkOwner()
{
	const QString now = Auth::instance().loggedIn() ? Auth::instance().userId() : QString();
	if (now == owner)
		return;
	save();
	owner = now;
	count = Count::from(saved.value(owner).toObject());
	totalsOk = false;
	totalsProblem.clear();
	for (int i = 0; i < 4; i++)
		snap[i] = hold[i] = 0, holdUntil[i] = 0;
	events = QJsonArray();
	fetchTotals();
	poke();
}

void onFrontend(enum obs_frontend_event ev, void *)
{
	if (ev == OBS_FRONTEND_EVENT_STREAMING_STARTING || ev == OBS_FRONTEND_EVENT_RECORDING_STARTING)
		endSceneFakes(); // mai una prova in live
	if (ev != OBS_FRONTEND_EVENT_STREAMING_STARTED)
		return;
	endSceneFakes();
	LiveScope live;
	// ripartita entro un'ora (caduta, passaggio al telefono): è la stessa diretta
	const qint64 t = QDateTime::currentSecsSinceEpoch();
	const bool fresh = t - count.liveSeen > 3600;
	count.liveSeen = t;
	if (fresh && cfg.value("from").toString() == "live")
		resetCount();
	else
		save();
}

// Sotto o accanto al numero, negli stili che hanno posto per scriverlo
QString caption()
{
	const QString u = unit();
	if (u == "bits")
		return "bit";
	if (u == "euro")
		return QString::fromUtf8("€");
	if (on(BITS) || on(TIPS))
		return "sub";
	return wholeChannel() && totalsOk ? TR("abbonati totali") : TR("nuovi abbonati");
}

QJsonObject state(bool preview)
{
	const QString style = cfg.value("style").toString();
	const double v = value() + (preview ? extra : sceneExtra);
	QJsonArray g;
	for (const auto &x : goals())
		g.append(QJsonObject{{"v", x.first}, {"t", x.second}});
	QJsonArray evs = events;
	int id = eventId;
	if (preview) {
		// le prove hanno numeri loro
		QJsonArray only;
		for (const QJsonValue &f : fakes)
			only.append(f);
		evs = only;
		id = fakeSeq;
	}
	return QJsonObject{{"style", style},
			   {"colors", merge(styleColors(style), cfg.value("colors").toObject().value(style).toObject())},
			   {"label", "Subgoal"}, // obiettivo senza scritta
			   {"names", cfg.value("names")},
			   {"party", cfg.value("party")},
			   {"sound", cfg.value("sound")},
			   {"unit", unit()},
			   {"lang", pbItalian() ? "it-IT" : "en-US"},
			   {"value", v},
			   {"target", targetFor(v)},
			   {"goals", g},
			   {"last", (preview || sceneExtra > 0) && !fakeLast.isEmpty() ? fakeLast : count.last},
			   {"events", evs},
			   {"eid", id},
			   {"words", QJsonObject{{"of", TR("su %1")}, {"last", TR("Ultima:")}, {"cap", caption()}}}};
}

// Prove: il conteggio vero non cambia. Si sommano una all'altra, così si vede tutto il percorso: obiettivo
// raggiunto, festa, scritta e obiettivo dopo. n = 0: arriva subito al prossimo.
QJsonObject fakeEvent(int n, double &sum)
{
	const double before = value() + sum;
	const double target = targetFor(before);
	const bool jump = n == 0;
	const double after = jump ? target : before + n;
	QJsonObject e{{"after", after}, {"target", target}};
	if (!jump) {
		const QString name = n == 1 ? "Luca_92" : "Marta";
		e["name"] = name;
		e["text"] = !cfg.value("names").toBool() ? "+" + number(n) : n == 1 ? "+1 " + name : TR("+%1 da %2").arg(number(n), name);
	}
	const QJsonObject reach = crossed(before, after, false);
	if (!reach.isEmpty()) {
		e["reach"] = reach;
		e["target"] = reach.value("v");
	}
	sum += after - before;
	return e;
}

bool onAir()
{
	return obs_frontend_streaming_active() || obs_frontend_recording_active();
}

// La scena torna ai numeri veri
void endSceneFakes()
{
	sceneExtra = 0;
	QJsonArray keep;
	for (const QJsonValue &v : events)
		if (!v.toObject().value("test").toBool())
			keep.append(v);
	events = keep;
}

void fake(int n)
{
	const bool scene = !onAir(); // in diretta le prove non escono mai dalla finestra
	QJsonObject e = fakeEvent(n, extra);
	e["id"] = ++fakeSeq;
	e["fake"] = true;
	e["quiet"] = scene && inScene(); // la fanfara la suona già la scena
	if (n > 0)
		fakeLast = e.value("name").toString();
	fakes.append(e);
	while (fakes.size() > 60)
		fakes.removeFirst();
	if (scene) {
		LiveScope live;
		QJsonObject v = fakeEvent(n, sceneExtra);
		v["id"] = ++eventId;
		v["test"] = true;
		events.append(v);
		while (events.size() > 60)
			events.removeFirst();
	}
	poke();
}

void endFakes()
{
	extra = 0;
	fakeLast.clear();
	fakes = QJsonArray();
	endSceneFakes();
	poke();
}

constexpr const char *URL_MARK = ":38458/subgoal";

bool isSubgoal(obs_source_t *src)
{
	const char *id = src ? obs_source_get_unversioned_id(src) : nullptr;
	if (!id || strcmp(id, "browser_source") != 0)
		return false;
	obs_data_t *s = obs_source_get_settings(src);
	const bool yes = strstr(obs_data_get_string(s, "url"), URL_MARK) != nullptr;
	obs_data_release(s);
	return yes;
}

// È già nella scena di adesso? (Anche dentro un gruppo.)
bool inScene()
{
	bool found = false;
	auto look = [](obs_scene_t *, obs_sceneitem_t *it, void *p) {
		bool &yes = *static_cast<bool *>(p);
		if (obs_sceneitem_is_group(it))
			obs_sceneitem_group_enum_items(it, [](obs_scene_t *, obs_sceneitem_t *in, void *q) {
				*static_cast<bool *>(q) |= isSubgoal(obs_sceneitem_get_source(in));
				return true;
			}, p);
		yes |= isSubgoal(obs_sceneitem_get_source(it));
		return !yes;
	};
	if (obs_source_t *scene = obs_frontend_get_current_scene()) {
		if (obs_scene_t *sc = obs_scene_from_source(scene))
			obs_scene_enum_items(sc, look, &found);
		obs_source_release(scene);
	}
	return found;
}

void addToScene()
{
	obs_source_t *scene = obs_frontend_get_current_scene();
	if (!scene)
		return;
	const char *name = "Subgoal";
	obs_data_t *s = obs_data_create();
	obs_data_set_string(s, "url", QString("http://localhost:%1/subgoal").arg(PORT).toUtf8().constData());
	obs_data_set_int(s, "width", 1000);
	obs_data_set_int(s, "height", 575);
	obs_source_t *existing = obs_get_source_by_name(name);
	bool mine = false;
	if (existing) {
		// una fonte «Subgoal» sua, con un altro indirizzo, non si tocca
		obs_data_t *old = obs_source_get_settings(existing);
		mine = strstr(obs_data_get_string(old, "url"), ":38458/subgoal") != nullptr;
		obs_data_release(old);
		if (!mine) {
			obs_source_release(existing);
			existing = nullptr;
			name = "Subgoal (Prime Broadcaster)";
			existing = obs_get_source_by_name(name);
		}
	}
	obs_source_t *src = existing ? existing : obs_source_create("browser_source", name, s, nullptr);
	obs_scene_t *sc = obs_scene_from_source(scene);
	if (src && !obs_scene_find_source(sc, name)) {
		obs_sceneitem_t *it = obs_scene_add(sc, src);
		obs_video_info ovi;
		if (it && obs_get_video_info(&ovi)) {
			// in basso al centro, larga circa un terzo dello schermo
			const float k = ovi.base_width * 0.36f / 1000.0f;
			vec2 sz, pos;
			vec2_set(&sz, k, k);
			vec2_set(&pos, (ovi.base_width - 1000 * k) / 2, ovi.base_height - 575 * k);
			obs_sceneitem_set_scale(it, &sz);
			obs_sceneitem_set_pos(it, &pos);
		}
	}
	obs_source_release(src);
	obs_data_release(s);
	obs_source_release(scene);
}

// ---- finestra -------------------------------------------------------------------------------------------------

QLabel *lab(const QString &t)
{
	auto *l = new QLabel(t);
	l->setStyleSheet("font-size: 12px; font-weight: 600;");
	return l;
}

void paintPill(QPushButton *b, bool on)
{
	b->setStyleSheet(QString("QPushButton { min-height: 32px; max-height: 32px; padding: 0 8px; border-radius: 6px; font-size: 12px; %1 }")
				 .arg(on ? "font-weight: 600; background: #332F28; border: 1px solid #FFC83D; color: #FFC83D;"
					 : "background: #16171D; border: 1px solid #2E313C; color: #C9CBD6;"));
}

} // namespace

namespace {
struct NoWheel : QObject {
	using QObject::QObject;
	bool eventFilter(QObject *o, QEvent *e) override
	{
		if (e->type() != QEvent::Wheel)
			return QObject::eventFilter(o, e);
		e->ignore();
		return true;
	}
};
} // namespace

namespace {
// Chiudendo (X, Esc) con modifiche non salvate prima si chiede
struct Dialog : QDialog {
	using QDialog::QDialog;
	std::function<bool()> mayClose;
	void reject() override
	{
		if (!mayClose || mayClose())
			QDialog::reject();
	}
};
} // namespace

void open(QWidget *parent)
{
	if (window) {
		window->raise();
		window->activateWindow();
		return;
	}
	auto *dlg = new Dialog(parent);
	window = dlg;
	dlg->setAttribute(Qt::WA_DeleteOnClose);
	dlg->setWindowTitle(TR("Subgoal · Prime Broadcaster"));
	settingswin::dress(dlg);
	auto *root = new QVBoxLayout(dlg);
	root->setContentsMargins(0, 0, 0, 0);
	root->setSpacing(0);
	auto *body = new QHBoxLayout();
	body->setContentsMargins(20, 18, 20, 18);
	body->setSpacing(22);
	root->addLayout(body, 1);
	auto *left = new QVBoxLayout(), *right = new QVBoxLayout();
	left->setSpacing(14);
	right->setSpacing(14);
	auto *leftBox = new QWidget();
	leftBox->setFixedWidth(400);
	leftBox->setLayout(left);
	left->setContentsMargins(0, 0, 0, 0);
	body->addWidget(leftBox);
	body->addLayout(right, 1);
	auto group = [](const QString &title, QLayout *l) {
		auto *v = new QVBoxLayout();
		v->setSpacing(6);
		v->addWidget(lab(title));
		v->addLayout(l);
		return v;
	};

	cfg = liveCfg;
	auto change = [](const QString &key, const QJsonValue &v) {
		cfg[key] = v;
		poke();
	};

	// anteprima: è la pagina vera
	auto *pv = new QVBoxLayout();
	auto *frame = new QWidget();
	frame->setFixedSize(400, 230);
	frame->setStyleSheet("background: #22303A;");
	auto *fl = new QVBoxLayout(frame);
	fl->setContentsMargins(0, 0, 0, 0);
	auto *wait = new QLabel(TR("Preparo l'anteprima…"));
	wait->setAlignment(Qt::AlignCenter);
	fl->addWidget(wait);
	// il browser di OBS si accende la prima volta che serve: ci mette un attimo
	auto web = std::make_shared<QPointer<QWidget>>();
	auto *boot = new QTimer(dlg);
	auto tries = std::make_shared<int>(0);
	auto tryWeb = [web, frame, fl, wait, boot, tries]() {
		if (twitchweb::browserReady())
			*web = twitchweb::createBrowser(frame, QString("http://localhost:%1/subgoal?anteprima").arg(PORT));
		if (*web) {
			wait->hide();
			fl->addWidget(*web);
			(*web)->show();
			boot->stop();
		} else if (++*tries > 40) {
			wait->setText(TR("Anteprima non disponibile"));
			boot->stop();
		}
	};
	QObject::connect(boot, &QTimer::timeout, dlg, tryWeb);
	boot->start(500);
	tryWeb();
	pv->addWidget(frame);
	left->addLayout(group(TR("Anteprima dal vivo"), pv));
	auto *tests = new QHBoxLayout();
	tests->setSpacing(8);
	for (auto [text, n] : {std::pair<QString, int>{TR("Prova +1"), 1}, {TR("Prova +5"), 5}, {TR("Prova la festa"), 0}}) {
		auto *b = new QPushButton(text);
		b->setToolTip(TR("Il conteggio vero non cambia e in diretta non esce"));
		QObject::connect(b, &QPushButton::clicked, dlg, [n]() { fake(n); });
		tests->addWidget(b, 1);
	}
	auto *testBox = new QVBoxLayout();
	testBox->setSpacing(8);
	testBox->addLayout(tests);
	auto *testNote = new QLabel();
	testNote->setObjectName("cardHint");
	testNote->setWordWrap(true);
	testNote->setTextFormat(Qt::RichText);
	QObject::connect(testNote, &QLabel::linkActivated, dlg, []() { endFakes(); });
	testBox->addWidget(testNote);
	left->addLayout(testBox);

	// stile e colori
	auto *grid = new QGridLayout();
	grid->setSpacing(8);
	auto pills = std::make_shared<std::vector<QPushButton *>>();
	auto swatches = std::make_shared<std::vector<QPushButton *>>();
	static const char *COLOR[] = {"fill", "text", "edge"};
	auto paintStyle = [pills, swatches]() {
		const QString s = cfg.value("style").toString();
		for (QPushButton *b : *pills)
			paintPill(b, b->property("id").toString() == s);
		const QJsonObject c = merge(styleColors(s), cfg.value("colors").toObject().value(s).toObject());
		for (size_t i = 0; i < swatches->size(); i++)
			(*swatches)[i]->setStyleSheet(QString("QPushButton { min-width: 28px; max-width: 28px; min-height: 28px; max-height: 28px; "
							      "padding: 0; border-radius: 6px; border: 1px solid #3A3D4A; background: %1; }")
							      .arg(c.value(COLOR[i]).toString()));
	};
	const QString names[] = {TR("Fumetto"), TR("Pulito"), "Arcade", "Neon", TR("Cerchio"), TR("Minimo"), TR("Blocco"), TR("Riquadro")};
	for (int i = 0; i < 8; i++) {
		auto *b = new QPushButton(names[i]);
		b->setProperty("id", STYLES[i]);
		pills->push_back(b);
		grid->addWidget(b, i / 4, i % 4);
		QObject::connect(b, &QPushButton::clicked, dlg, [i, change, paintStyle]() {
			change("style", STYLES[i]);
			paintStyle();
		});
	}
	left->addLayout(group(TR("Stile"), grid));
	auto *colorRow = new QHBoxLayout();
	colorRow->setSpacing(8);
	const QString colorNames[] = {TR("Barra"), TR("Numeri"), TR("Bordo")};
	for (int i = 0; i < 3; i++) {
		auto *b = new QPushButton();
		b->setAccessibleName(colorNames[i]);
		swatches->push_back(b);
		colorRow->addWidget(b);
		auto *l = new QLabel(colorNames[i]);
		colorRow->addWidget(l);
		colorRow->addSpacing(10);
		QObject::connect(b, &QPushButton::clicked, dlg, [i, dlg, change, paintStyle]() {
			const QString s = cfg.value("style").toString();
			QJsonObject all = cfg.value("colors").toObject();
			QJsonObject mine = merge(styleColors(s), all.value(s).toObject());
			const QColor c = QColorDialog::getColor(QColor(mine.value(COLOR[i]).toString()), dlg, TR("Colore"));
			if (!c.isValid())
				return;
			mine[COLOR[i]] = c.name().toUpper();
			all[s] = mine;
			change("colors", all);
			paintStyle();
		});
	}
	colorRow->addStretch();
	auto *original = new QPushButton(TR("Originali"));
	original->setToolTip(TR("Rimette i colori di partenza di questo stile"));
	QObject::connect(original, &QPushButton::clicked, dlg, [change, paintStyle]() {
		QJsonObject all = cfg.value("colors").toObject();
		const QString s = cfg.value("style").toString();
		all[s] = styleColors(s);
		change("colors", all);
		paintStyle();
	});
	colorRow->addWidget(original);
	left->addLayout(group(TR("Colori"), colorRow));
	left->addStretch();
	paintStyle();

	// cosa conta
	auto *kinds = new QGridLayout();
	kinds->setHorizontalSpacing(12);
	kinds->setVerticalSpacing(9);
	const QString kindNames[] = {"Sub Prime", "Sub Tier 1", "Sub Tier 2", "Sub Tier 3", TR("Bit"), TR("Donazioni")};
	std::vector<QCheckBox *> boxes;
	for (int i = 0; i < 6; i++) {
		auto *c = new QCheckBox(kindNames[i]);
		c->setChecked(on(i));
		boxes.push_back(c);
		kinds->addWidget(c, i / 3, i % 3);
	}
	auto *what = new QVBoxLayout();
	what->setSpacing(10);
	what->addLayout(kinds);
	auto rate = [&](const QString &pre, const QString &post, QAbstractSpinBox *box) {
		auto *w = new QWidget();
		auto *h = new QHBoxLayout(w);
		h->setContentsMargins(0, 0, 0, 0);
		h->setSpacing(8);
		h->addWidget(new QLabel(pre));
		box->setFixedWidth(96);
		h->addWidget(box);
		h->addWidget(new QLabel(post));
		h->addStretch();
		what->addWidget(w);
		return w;
	};
	auto *bitsPer = new QSpinBox();
	bitsPer->setRange(1, 1000000);
	bitsPer->setValue(cfg.value("bitsPer").toInt());
	auto *euroPer = new QDoubleSpinBox();
	euroPer->setRange(0.5, 100000);
	euroPer->setDecimals(2);
	euroPer->setValue(cfg.value("euroPer").toDouble());
	QWidget *bitsRow = rate(TR("Ogni"), TR("bit valgono 1 sub"), bitsPer);
	QWidget *euroRow = rate(TR("Ogni"), TR("€ donati valgono 1 sub"), euroPer);
	QObject::connect(bitsPer, &QSpinBox::valueChanged, dlg, [change](int v) { change("bitsPer", v); });
	QObject::connect(euroPer, &QDoubleSpinBox::valueChanged, dlg, [change](double v) { change("euroPer", v); });
	right->addLayout(group(TR("Cosa conta"), what));

	auto *fromRow = new QHBoxLayout();
	fromRow->setSpacing(8);
	auto *from = new QComboBox();
	from->addItem(TR("Tutti gli abbonati del canale"), "all");
	from->addItem(TR("Solo quelli di questa live"), "live");
	from->addItem(TR("Da quando premo Azzera"), "reset");
	from->setCurrentIndex(std::max(0, from->findData(cfg.value("from").toString())));
	auto *zero = new QPushButton(TR("Azzera"));
	fromRow->addWidget(from, 1);
	fromRow->addWidget(zero);
	auto *fromBox = new QVBoxLayout();
	fromBox->setSpacing(6);
	fromBox->addLayout(fromRow);
	auto *note = new QLabel();
	note->setObjectName("cardHint");
	note->setWordWrap(true);
	note->setTextFormat(Qt::PlainText);
	fromBox->addWidget(note);
	right->addLayout(group(TR("Da dove parte"), fromBox));

	// obiettivi e premi
	auto *list = new QWidget();
	auto *rows = new QVBoxLayout(list);
	rows->setContentsMargins(0, 0, 0, 0);
	rows->setSpacing(8);
	rows->addStretch();
	auto *scroll = new QScrollArea();
	scroll->setWidgetResizable(true);
	scroll->setFrameShape(QFrame::NoFrame);
	scroll->setHorizontalScrollBarPolicy(Qt::ScrollBarAlwaysOff);
	// sugli schermi bassi la lista si accorcia, così i tasti in fondo restano visibili
	const bool low = parent && parent->screen() && parent->screen()->availableGeometry().height() < 800;
	scroll->setMinimumHeight(low ? 92 : 144);
	scroll->setWidget(list);
	auto store = [rows]() {
		QJsonArray a;
		for (int i = 0; i < rows->count(); i++) {
			QWidget *w = rows->itemAt(i)->widget();
			auto *n = w ? w->findChild<QSpinBox *>() : nullptr;
			auto *t = w ? w->findChild<QLineEdit *>("prize") : nullptr;
			if (n && t && !w->property("gone").toBool())
				a.append(QJsonObject{{"v", n->value()}, {"t", t->text()}});
		}
		cfg["goals"] = a;
		poke();
	};
	// i numeri valgono mentre si scrivono, senza Invio: si aspetta solo che si finisca di battere le cifre
	auto *later = new QTimer(dlg);
	later->setSingleShot(true);
	later->setInterval(500);
	QObject::connect(later, &QTimer::timeout, dlg, store);
	auto addRow = [rows, store, later, dlg](int v, const QString &t) {
		auto *w = new QWidget();
		auto *h = new QHBoxLayout(w);
		h->setContentsMargins(0, 0, 0, 0);
		h->setSpacing(8);
		auto *n = new QSpinBox();
		n->setButtonSymbols(QAbstractSpinBox::NoButtons);
		n->setRange(1, 10000000);
		n->setValue(v);
		n->setAlignment(Qt::AlignCenter);
		n->setFixedWidth(66);
		auto *p = new QLineEdit(t);
		p->setObjectName("prize");
		p->setMaxLength(60);
		p->setPlaceholderText("Subgoal");
		auto *x = new QPushButton(QString::fromUtf8("✕"));
		x->setStyleSheet("QPushButton { min-width: 28px; max-width: 28px; padding: 5px 0; border: 0; background: transparent; color: #A9ABB8; }"
				 "QPushButton:hover { color: #FF8098; }");
		x->setAccessibleName(TR("Togli"));
		x->setAutoDefault(false);
		h->addWidget(n);
		h->addWidget(p, 1);
		auto *tag = new QLabel();
		tag->setObjectName("goalState");
		tag->setFixedWidth(tag->fontMetrics().horizontalAdvance(TR("Si sblocca a %1").arg("1.000")) + 4);
		h->addWidget(tag);
		h->addWidget(x);
		rows->insertWidget(rows->count() - 1, w); // l'ultimo è lo spazio vuoto
		n->setFocusPolicy(Qt::StrongFocus);
		n->installEventFilter(new NoWheel(n)); // scorrendo la lista con la rotella i numeri non cambiano
		QObject::connect(n, &QSpinBox::valueChanged, later, [later]() { later->start(); });
		QObject::connect(p, &QLineEdit::textChanged, w, store);
		QObject::connect(x, &QPushButton::clicked, w, [w, store]() {
			w->setProperty("gone", true);
			w->hide();
			w->deleteLater();
			store();
		});
		return n;
	};
	for (const QJsonValue &g : cfg.value("goals").toArray())
		addRow(g.toObject().value("v").toInt(), g.toObject().value("t").toString());
	auto *more = new QPushButton(TR("Aggiungi un obiettivo"));
	more->setStyleSheet("QPushButton { min-height: 32px; border-radius: 6px; border: 1px dashed #3A3D4A; background: transparent; font-weight: 600; }"
			    "QPushButton:hover { border-color: #FFC83D; }");
	QObject::connect(more, &QPushButton::clicked, dlg, [addRow, store, scroll]() {
		const auto g = goals();
		const double top = g.back().first, step = g.size() > 1 ? top - g[g.size() - 2].first : 25;
		auto *n = addRow((int)std::max(top + std::max(1.0, step), targetFor(value())), QString());
		store();
		QTimer::singleShot(0, scroll, [scroll, n]() { scroll->ensureWidgetVisible(n); });
	});
	auto *goalBox = new QVBoxLayout();
	goalBox->setSpacing(8);
	auto *steps = new QLabel();
	steps->setObjectName("cardHint");
	steps->setWordWrap(true);
	goalBox->addWidget(steps);
	auto *head = new QHBoxLayout();
	head->setContentsMargins(0, 2, 0, 0);
	head->setSpacing(8);
	auto *headN = new QLabel(TR("Quanti"));
	headN->setFixedWidth(76);
	headN->setAlignment(Qt::AlignCenter);
	auto *headT = new QLabel(TR("Scritta sulla barra"));
	for (QLabel *l : {headN, headT})
		l->setStyleSheet("font-size: 12px; color: #C9CBD6;");
	head->addWidget(headN);
	head->addWidget(headT, 1);
	goalBox->addLayout(head);
	goalBox->addWidget(scroll, 1);
	goalBox->addWidget(more);
	right->addLayout(group(TR("Obiettivi"), goalBox), 1);

	auto *checks = new QVBoxLayout();
	checks->setSpacing(9);
	for (auto [key, text, tip] : {std::tuple<const char *, QString, QString>{"names", TR("Mostra il nome di chi si abbona"), QString()},
				      {"party", TR("Festa quando si raggiunge un obiettivo"), QString()},
				      {"sound", TR("Suono"), TR("Una fanfara durante la festa")}}) {
		auto *c = new QCheckBox(text);
		c->setChecked(cfg.value(key).toBool());
		c->setToolTip(tip);
		const QString k = key;
		QObject::connect(c, &QCheckBox::toggled, dlg, [k, change](bool v) { change(k, v); });
		checks->addWidget(c);
	}
	right->addLayout(checks);

	auto refresh = [bitsRow, euroRow, note, steps, rows, testNote, zero, dlg]() {
		const QString u = unit();
		bitsRow->setVisible(on(BITS) && u == "sub");
		euroRow->setVisible(on(TIPS) && u == "sub");
		const bool all = cfg.value("from").toString() == "all";
		const bool more_ = on(BITS) || on(TIPS);
		QString t;
		if (all && anySub()) {
			if (!Auth::instance().loggedIn())
				t = TR("Prima entra col tuo account dal pannello Stato.");
			else if (Auth::instance().platform() != "twitch")
				t = TR("Il totale degli abbonati lo dà solo Twitch: qui si contano quelli che arrivano da adesso.");
			else if (totalsOk) {
				t = TR("Parte da tutti gli abbonati che hai già: la barra segna %1 su %2.").arg(number(std::floor(value() + 1e-9)), number(targetFor(value())));
				if (on(PRIME) != on(T1))
					t += " " + TR("Nel totale Twitch non separa Prime e Tier 1, quindi contano insieme.");
			} else if (!totalsProblem.isEmpty())
				t = TR("Twitch non dà il totale degli abbonati di questo canale: si contano quelli che arrivano da adesso.");
			else
				t = TR("Leggo gli abbonati da Twitch…");
			if (more_)
				t += " " + TR("Bit e donazioni si sommano da quando premi Azzera.");
		} else {
			t = TR("Parte da zero: la barra segna %1 su %2.").arg(number(u == "sub" ? std::floor(value() + 1e-9) : value()), number(targetFor(value())));
			if (cfg.value("from").toString() == "live")
				t += " " + TR("Riparte da zero a ogni diretta; se cade e riparte entro un'ora continua.");
		}
		note->setText(t);
		// accanto a ogni obiettivo il suo stato: in live se ne vede uno alla volta
		const double v = value(), now = targetFor(v);
		const auto all_ = goals();
		for (int i = 0; i < rows->count(); i++) {
			QWidget *w = rows->itemAt(i)->widget();
			auto *n = w ? w->findChild<QSpinBox *>() : nullptr;
			auto *tag = w ? w->findChild<QLabel *>("goalState") : nullptr;
			if (!n || !tag)
				continue;
			const double g = n->value();
			double prev = 0;
			for (const auto &x : all_)
				if (x.first < g - 1e-9)
					prev = x.first;
			const bool done = v >= g - 1e-9, live = !done && std::abs(g - now) < 1e-9;
			tag->setText(done ? TR("✓ Raggiunto") : live ? TR("In live adesso") : TR("Si sblocca a %1").arg(number(prev)));
			tag->setStyleSheet(QString("font-size: 12px; %1").arg(done ? "color: #6FD08C;" : live ? "color: #FFC83D; font-weight: 600;" : "color: #8A8D9A;"));
		}
		steps->setText(now > all_.back().first + 1e-9 ? TR("Li hai raggiunti tutti: la barra va da sola verso %1. Aggiungi un obiettivo per scegliere tu.").arg(number(now))
					       : TR("In live si vede un obiettivo alla volta. Quando lo raggiungi parte la festa e si sblocca quello dopo."));
		const QString back = " <a href='x' style='color: #FFC83D;'>" + TR("Torna ai numeri veri") + "</a>";
		testNote->setText(extra <= 0 ? TR("Le prove si sommano. In diretta non escono mai.")
				  : sceneExtra > 0 ? TR("Stai provando, anche nella scena.") + back
						   : TR("Stai provando: si vede solo qui.") + back);
		zero->setVisible(!all || more_ || !anySub() || !totalsOk);
		dlg->setProperty("ready", true);
	};
	for (int i = 0; i < 6; i++)
		QObject::connect(boxes[i], &QCheckBox::toggled, dlg, [i, change, refresh](bool v) {
			QJsonObject k = cfg.value("kinds").toObject();
			k[KINDS[i]] = v;
			change("kinds", k);
			fetchTotals();
			refresh();
		});
	QObject::connect(from, &QComboBox::currentIndexChanged, dlg, [from, change, refresh]() {
		change("from", from->currentData().toString());
		fetchTotals();
		refresh();
	});
	QObject::connect(zero, &QPushButton::clicked, dlg, []() { resetCount(); });

	// fondo
	auto *foot = new QFrame();
	foot->setObjectName("sgFoot");
	foot->setStyleSheet("QFrame#sgFoot { border: 0; border-top: 1px solid #2E313C; }");
	auto *fh = new QHBoxLayout(foot);
	fh->setContentsMargins(20, 11, 20, 11);
	fh->setSpacing(8);
	auto *hint = new QLabel();
	auto *put = new QPushButton(TR("Metti nella scena"));
	auto *undo = new QPushButton(TR("Annulla le modifiche"));
	auto *keep = new QPushButton(TR("Salva le modifiche"));
	put->setObjectName("tkButton");
	undo->setObjectName("tkButton");
	keep->setObjectName("tkMain");
	fh->addWidget(hint, 1);
	fh->addWidget(put);
	fh->addWidget(undo);
	fh->addWidget(keep);
	root->addWidget(foot);
	auto flush = [later, store]() { // l'ultimo numero che si stava scrivendo vale lo stesso
		if (later->isActive()) {
			later->stop();
			store();
		}
	};
	auto keepAll = [flush]() {
		flush();
		if (cfg == liveCfg)
			return;
		liveCfg = cfg;
		endFakes();
		settleGoals(true);
		save();
	};
	auto footer = [hint, put, undo, keep]() {
		const bool dirty = cfg != liveCfg;
		hint->setText(dirty ? TR("Modifiche non salvate: in live c'è ancora la versione di prima") : TR("Tutto salvato"));
		hint->setStyleSheet(dirty ? "font-size: 12px; color: #FFC83D;" : "font-size: 12px; color: #9A9DAA;");
		undo->setVisible(dirty);
		keep->setEnabled(dirty);
		put->setVisible(!inScene());
	};
	QObject::connect(keep, &QPushButton::clicked, dlg, [keepAll]() {
		keepAll();
		poke();
	});
	QObject::connect(put, &QPushButton::clicked, dlg, [keepAll]() {
		keepAll();
		addToScene();
		poke();
	});
	QObject::connect(undo, &QPushButton::clicked, dlg, [dlg, parent, later]() {
		later->stop();
		cfg = liveCfg;
		const QPoint at = dlg->pos();
		dlg->close();
		QTimer::singleShot(0, qApp, [parent, at]() { // la finestra si rifà coi valori salvati
			window = nullptr;
			open(parent);
			if (window)
				window->move(at);
		});
	});
	dlg->mayClose = [dlg, flush, keepAll]() {
		flush();
		if (cfg == liveCfg)
			return true;
		QMessageBox box(QMessageBox::Question, TR("Subgoal · Prime Broadcaster"), TR("Vuoi salvare le modifiche al subgoal?"), QMessageBox::NoButton, dlg);
		auto *yes = box.addButton(TR("Salva"), QMessageBox::AcceptRole);
		auto *no = box.addButton(TR("Non salvare"), QMessageBox::DestructiveRole);
		auto *stay = box.addButton(TR("Continua a modificare"), QMessageBox::RejectRole);
		box.setDefaultButton(yes);
		box.setEscapeButton(stay);
		box.exec();
		if (box.clickedButton() == yes)
			keepAll();
		return box.clickedButton() == yes || box.clickedButton() == no;
	};
	// cambiando scena il tasto «Metti nella scena» va e viene
	auto *watch = new QTimer(dlg);
	QObject::connect(watch, &QTimer::timeout, dlg, footer);
	watch->start(1000);
	// il browser interno si chiude solo distruggendolo, prima della finestra
	QObject::connect(dlg, &QDialog::finished, dlg, [web, boot, watch, later]() {
		boot->stop();
		watch->stop();
		later->stop();
		cfg = liveCfg;
		refreshWindow = nullptr;
		window = nullptr;
		endFakes();
		if (*web)
			delete web->data();
	});
	// Invio in una casella non deve premere un tasto (di suo Qt preme il primo che trova)
	for (QPushButton *b : dlg->findChildren<QPushButton *>())
		b->setAutoDefault(false);
	refreshWindow = [refresh, footer]() {
		refresh();
		footer();
	};
	refreshWindow();
	fetchTotals();
	dlg->resize(860, low ? 600 : 680);
	dlg->show();
}

void primeHint(const QString &login)
{
	primes[login.toLower()] = nowMs();
}

bool serve(const QByteArray &path, const QByteArray &query, QByteArray &type, QByteArray &body)
{
	if (path == "/subgoal") {
		type = "text/html; charset=utf-8";
		body = moduleFile("subgoal.html");
		return true;
	}
	if (path == "/subgoal/state") {
		const bool preview = query.contains("anteprima");
		std::unique_ptr<LiveScope> live;
		if (!preview)
			live = std::make_unique<LiveScope>();
		if (!preview) {
			// la barra è in una scena: il totale si tiene aggiornato (ogni 5 minuti, gli arrivi si vedono subito)
			const bool woke = nowMs() - polledAt > 60 * 1000;
			polledAt = nowMs();
			if (nowMs() - fetchedAt > (woke ? 30 : 300) * 1000)
				fetchTotals();
		}
		type = "application/json";
		body = QJsonDocument(state(preview)).toJson(QJsonDocument::Compact);
		return true;
	}
	if (!path.startsWith("/subgoal/"))
		return false;
	static const char *files[] = {"bangers.woff2",  "bangers-ext.woff2",  "pixel.woff2",    "pixel-ext.woff2",   "sora-600.woff2",
				      "sora-600-ext.woff2", "sora-800.woff2", "sora-800-ext.woff2", "comic.woff2", "festa.ogg"};
	const QByteArray name = path.mid(9);
	for (const char *f : files)
		if (name == f) {
			type = name.endsWith(".ogg") ? "audio/ogg" : "font/woff2";
			body = moduleFile(f);
			return true;
		}
	type = "text/plain";
	body = "pagina mancante";
	return true;
}

void start()
{
	cfg = defaults();
	QFile f(filePath());
	if (f.open(QIODevice::ReadOnly)) {
		const QJsonObject o = QJsonDocument::fromJson(f.readAll()).object();
		cfg = merge(cfg, o.value("cfg").toObject());
		saved = o.value("counts").toObject();
		// prima c'era anche una scritta generale: se nessun obiettivo ne ha una sua, passa a loro
		const QString old = cfg.value("label").toString().trimmed();
		cfg.remove("label");
		QJsonArray list = cfg.value("goals").toArray();
		bool own = false;
		for (const QJsonValue &g : list)
			own |= !g.toObject().value("t").toString().trimmed().isEmpty();
		if (!own && !old.isEmpty() && old != "Subgoal") {
			for (int i = 0; i < list.size(); i++) {
				QJsonObject g = list[i].toObject();
				g["t"] = old;
				list[i] = g;
			}
			cfg["goals"] = list;
		}
	}
	liveCfg = cfg;
	started = true;
	QObject::connect(&Feed::instance(), &Feed::incoming, qApp, [](FeedEvent e) { QMetaObject::invokeMethod(qApp, [e]() { onEvent(e); }, Qt::QueuedConnection); }, Qt::DirectConnection);
	QObject::connect(&Auth::instance(), &Auth::changed, qApp, []() { checkOwner(); });
	QObject::connect(&Twitch::instance(), &Twitch::changed, qApp, []() {
		checkOwner();
		if (!totalsOk && nowMs() - polledAt < 60 * 1000)
			fetchTotals();
	});
	obs_frontend_add_event_callback(onFrontend, nullptr);
	auto *t = new QTimer(qApp);
	QObject::connect(t, &QTimer::timeout, []() {
		if (!obs_frontend_streaming_active())
			return;
		count.liveSeen = QDateTime::currentSecsSinceEpoch();
		save();
	});
	t->start(60 * 1000);
	checkOwner();
}

void shutdown()
{
	if (!started)
		return;
	obs_frontend_remove_event_callback(onFrontend, nullptr);
	save();
	started = false;
}

} // namespace subgoal
