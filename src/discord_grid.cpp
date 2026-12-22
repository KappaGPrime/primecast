// Griglia automatica di Discord: una scena «Discord · Griglia» con i posti numerati (uno per persona) e le
// condivisioni dello schermo che si aggiungono da sole. Senza condivisioni: griglia normale. Con una
// condivisione guardata in Discord: lei grande e le webcam piccole a L (a destra e sotto). Con due o più:
// condivisioni affiancate in alto e webcam sotto. I cambi sono animati.

#include "discord.hpp"
#include "discord_tracker.hpp"

#include <obs-frontend-api.h>
#include <obs-module.h>
#include <graphics/vec2.h>
#include <util/platform.h>

#include <QJsonObject>
#include <QTimer>

#include <algorithm>
#include <cmath>
#include <cstring>
#include <map>
#include <mutex>
#include <string>
#include <vector>

namespace discord {

namespace {

const char *const GRID_FLAG = "pb_discord_grid";
const int64_t ANIM_MS = 450;

struct Rect {
	float x = 0, y = 0, w = 0, h = 0;
};

struct Item {
	obs_sceneitem_t *item;
	int order;
};

struct Anim {
	std::string scene;
	int64_t id = 0;
	Rect from, to;
	int64_t start = 0;
};

QTimer *g_timer = nullptr;
std::mutex g_shareM;
std::map<std::string, int> g_shareMode; // username -> 0 non mostrare, 1 piccola, 2 grande
int g_shareDefault = 1;
bool g_autoOn = false;
int g_autoMin = 2;
std::map<std::string, int64_t> g_absent; // posto -> da quando la sua persona non è in chiamata
int64_t g_lastAssign = 0;
int g_tick = 0;
std::map<std::string, std::string> g_lastSig; // scena -> disposizione applicata
std::vector<Anim> g_anims;

int64_t nowMs()
{
	return (int64_t)(os_gettime_ns() / 1000000ULL);
}

int intSetting(obs_source_t *src, const char *key)
{
	obs_data_t *st = obs_source_get_settings(src);
	int v = (int)obs_data_get_int(st, key);
	obs_data_release(st);
	return v;
}

std::string strSetting(obs_source_t *src, const char *key)
{
	obs_data_t *st = obs_source_get_settings(src);
	std::string v = obs_data_get_string(st, key);
	obs_data_release(st);
	return v;
}

// Tiene il posto bloccato o lo riassegna? (assign_mode: 0 come tutti, 1 automatico, 2 bloccato)
bool isAuto(obs_source_t *src)
{
	int m = intSetting(src, "assign_mode");
	return m == 1 || (m == 0 && g_autoOn);
}

// Posti con webcam (non le condivisioni automatiche), in ordine di numero e poi di nome
std::vector<obs_source_t *> camPlaces()
{
	std::vector<obs_source_t *> v;
	obs_enum_sources(
		[](void *p, obs_source_t *s) {
			if (std::strcmp(obs_source_get_id(s), SOURCE_ID) == 0 && intSetting(s, "share_auto") <= 0 &&
			    intSetting(s, "kind") == 0)
				if (obs_source_t *r = obs_source_get_ref(s))
					static_cast<std::vector<obs_source_t *> *>(p)->push_back(r);
			return true;
		},
		&v);
	std::stable_sort(v.begin(), v.end(), [](obs_source_t *a, obs_source_t *b) {
		int sa = intSetting(a, "slot"), sb = intSetting(b, "slot");
		sa = sa > 0 ? sa : 100000;
		sb = sb > 0 ? sb : 100000;
		if (sa != sb)
			return sa < sb;
		return std::strcmp(obs_source_get_name(a), obs_source_get_name(b)) < 0;
	});
	return v;
}

// Posti automatici: chi non rientra entro i minuti scelti lascia il posto a chi è in chiamata senza posto;
// i posti vuoti si riempiono subito. Con Discord non visibile il conto si ferma.
void autoAssign()
{
	auto snap = tracker::latest();
	if (!snap || snap->status != Status::InCall) {
		g_absent.clear();
		return;
	}
	std::vector<std::string> inCall; // nell'ordine di Discord
	for (const Tile &t : snap->tiles)
		if (!t.stream && std::find(inCall.begin(), inCall.end(), t.username) == inCall.end())
			inCall.push_back(t.username);
	auto here = [&](const std::string &u) { return std::find(inCall.begin(), inCall.end(), u) != inCall.end(); };

	int64_t now = nowMs();
	std::vector<obs_source_t *> places = camPlaces();
	std::vector<std::string> placed;
	std::vector<obs_source_t *> free;
	std::map<std::string, int64_t> absent;
	for (obs_source_t *s : places) {
		std::string name = obs_source_get_name(s);
		std::string user = tracker::normalizeUser(strSetting(s, "user"));
		if (!user.empty())
			placed.push_back(user);
		if (!isAuto(s))
			continue;
		if (user.empty()) {
			free.push_back(s);
		} else if (!here(user)) {
			auto it = g_absent.find(name);
			int64_t since = it != g_absent.end() ? it->second : now;
			absent[name] = since;
			if (now - since >= (int64_t)g_autoMin * 60000)
				free.push_back(s);
		}
	}
	g_absent.swap(absent);

	size_t next = 0;
	for (obs_source_t *s : free) {
		while (next < inCall.size() &&
		       std::find(placed.begin(), placed.end(), inCall[next]) != placed.end())
			next++;
		if (next >= inCall.size())
			break;
		obs_data_t *st = obs_data_create();
		obs_data_set_string(st, "user", inCall[next].c_str());
		obs_source_update(s, st);
		obs_data_release(st);
		placed.push_back(inCall[next]);
		g_absent.erase(obs_source_get_name(s));
		blog(LOG_INFO, "[Prime Broadcaster] Discord: posto «%s» assegnato a %s", obs_source_get_name(s),
		     inCall[next].c_str());
	}
	for (obs_source_t *s : places)
		obs_source_release(s);
}

bool isGridScene(obs_source_t *sceneSrc)
{
	obs_data_t *ps = obs_source_get_private_settings(sceneSrc);
	bool on = obs_data_get_bool(ps, GRID_FLAG);
	obs_data_release(ps);
	return on;
}

QString uniqueName(const QString &base)
{
	QString name = base;
	for (int i = 2;; i++) {
		obs_source_t *s = obs_get_source_by_name(name.toUtf8().constData());
		if (!s)
			return name;
		obs_source_release(s);
		name = base + " " + QString::number(i);
	}
}

// n riquadri 16:9 il più grandi possibile dentro r, centrati
std::vector<Rect> fitGrid(const Rect &r, int n)
{
	std::vector<Rect> out;
	if (n <= 0 || r.w <= 0 || r.h <= 0)
		return out;
	int bestCols = 1;
	float bestW = 0;
	for (int cols = 1; cols <= n; cols++) {
		int rows = (n + cols - 1) / cols;
		float w = std::min(r.w / cols, (r.h / rows) * 16.0f / 9.0f);
		if (w > bestW + 0.5f) {
			bestW = w;
			bestCols = cols;
		}
	}
	int cols = bestCols, rows = (n + cols - 1) / cols;
	float tw = bestW, th = bestW * 9.0f / 16.0f;
	float oy = r.y + (r.h - th * rows) / 2.0f;
	for (int i = 0; i < n; i++) {
		int row = i / cols, col = i % cols;
		int inRow = std::min(cols, n - row * cols); // l'ultima riga si centra
		float ox = r.x + (r.w - tw * inRow) / 2.0f;
		out.push_back({ox + col * tw, oy + row * th, tw, th});
	}
	return out;
}

// Disposizione: prima le condivisioni, poi le webcam
void layout(int shares, int cams, float W, float H, std::vector<Rect> &shareR, std::vector<Rect> &camR)
{
	shareR.clear();
	camR.clear();
	if (shares <= 0) {
		camR = fitGrid({0, 0, W, H}, cams);
		return;
	}
	if (cams <= 0) {
		shareR = fitGrid({0, 0, W, H}, shares);
		return;
	}
	if (shares == 1) {
		// condivisione grande in alto a sinistra, webcam a L: colonna a destra e riga sotto
		int k = std::max(4, (cams + 2) / 2);
		float tw = W / k, th = H / k;
		shareR.push_back({0, 0, tw * (k - 1), th * (k - 1)});
		for (int j = 0; j < k - 1 && (int)camR.size() < cams; j++)
			camR.push_back({tw * (k - 1), th * j, tw, th});
		for (int j = k - 1; j >= 0 && (int)camR.size() < cams; j--)
			camR.push_back({tw * j, th * (k - 1), tw, th});
		return;
	}
	shareR = fitGrid({0, 0, W, H * 2.0f / 3.0f}, shares);
	camR = fitGrid({0, H * 2.0f / 3.0f, W, H / 3.0f}, cams);
}

Rect currentRect(obs_sceneitem_t *item, bool &valid)
{
	struct vec2 pos, b;
	obs_sceneitem_get_pos(item, &pos);
	obs_sceneitem_get_bounds(item, &b);
	valid = obs_sceneitem_get_bounds_type(item) == OBS_BOUNDS_SCALE_INNER &&
		obs_sceneitem_get_alignment(item) == (OBS_ALIGN_LEFT | OBS_ALIGN_TOP) && b.x > 1 && b.y > 1;
	return {pos.x, pos.y, b.x, b.y};
}

void setRect(obs_sceneitem_t *item, const Rect &r)
{
	struct vec2 pos, b;
	pos.x = std::round(r.x);
	pos.y = std::round(r.y);
	b.x = std::max(1.0f, std::round(r.w));
	b.y = std::max(1.0f, std::round(r.h));
	obs_sceneitem_defer_update_begin(item);
	if (obs_sceneitem_get_bounds_type(item) != OBS_BOUNDS_SCALE_INNER)
		obs_sceneitem_set_bounds_type(item, OBS_BOUNDS_SCALE_INNER);
	obs_sceneitem_set_bounds_alignment(item, OBS_ALIGN_CENTER);
	obs_sceneitem_set_alignment(item, OBS_ALIGN_LEFT | OBS_ALIGN_TOP);
	obs_sceneitem_set_bounds(item, &b);
	obs_sceneitem_set_pos(item, &pos);
	obs_sceneitem_defer_update_end(item);
}

void arrangeScene(obs_source_t *sceneSrc, int nBig, int nSmall, float W, float H)
{
	obs_scene_t *scene = obs_scene_from_source(sceneSrc);
	if (!scene)
		return;
	std::vector<Item> cams, shareItems;
	std::pair<std::vector<Item> *, std::vector<Item> *> lists(&cams, &shareItems);
	obs_scene_enum_items(
		scene,
		[](obs_scene_t *, obs_sceneitem_t *item, void *p) {
			auto *lists = static_cast<std::pair<std::vector<Item> *, std::vector<Item> *> *>(p);
			obs_source_t *s = obs_sceneitem_get_source(item);
			if (!s || std::strcmp(obs_source_get_id(s), SOURCE_ID) != 0)
				return true;
			int sa = intSetting(s, "share_auto");
			if (sa > 0)
				lists->second->push_back({item, sa});
			else if (obs_sceneitem_visible(item))
				lists->first->push_back({item, intSetting(s, "slot") > 0 ? intSetting(s, "slot") : 1000});
			return true;
		},
		&lists);
	auto byOrder = [](const Item &a, const Item &b) { return a.order < b.order; };
	std::stable_sort(cams.begin(), cams.end(), byOrder);
	std::stable_sort(shareItems.begin(), shareItems.end(), byOrder);
	// le condivisioni si mostrano nelle prime fonti «Condivisione» (prima le grandi, poi le piccole);
	// le piccole vanno in fondo alla griglia come le webcam
	nBig = std::min(nBig, (int)shareItems.size());
	nSmall = std::min(nSmall, (int)shareItems.size() - nBig);
	int nShares = nBig + nSmall;

	std::vector<Rect> shareR, camR;
	layout(nBig, (int)cams.size() + nSmall, W, H, shareR, camR);
	for (int i = 0; i < nSmall && (int)camR.size() > (int)cams.size(); i++) {
		shareR.push_back(camR[cams.size()]);
		camR.erase(camR.begin() + (long)cams.size());
	}

	std::string name = obs_source_get_name(sceneSrc);
	std::string sig = std::to_string((int)W) + "x" + std::to_string((int)H) + "|" + std::to_string(nBig) + "+" +
			  std::to_string(nSmall);
	for (const Item &c : cams)
		sig += "|" + std::to_string(obs_sceneitem_get_id(c.item));
	if (g_lastSig[name] == sig)
		return;
	g_lastSig[name] = sig;

	int64_t now = nowMs();
	auto animate = [&](obs_sceneitem_t *item, const Rect &to, bool fresh) {
		int64_t id = obs_sceneitem_get_id(item);
		g_anims.erase(std::remove_if(g_anims.begin(), g_anims.end(),
					     [&](const Anim &a) { return a.scene == name && a.id == id; }),
			      g_anims.end());
		bool valid = false;
		Rect from = currentRect(item, valid);
		if (fresh || !valid) {
			setRect(item, to);
			return;
		}
		g_anims.push_back({name, id, from, to, now});
	};
	for (size_t i = 0; i < shareItems.size(); i++) {
		obs_sceneitem_t *it = shareItems[i].item;
		bool show = (int)i < nShares && i < shareR.size();
		bool wasVisible = obs_sceneitem_visible(it);
		if (show) {
			animate(it, shareR[i], !wasVisible);
			if (!wasVisible)
				obs_sceneitem_set_visible(it, true);
		} else if (wasVisible) {
			obs_sceneitem_set_visible(it, false);
		}
	}
	for (size_t i = 0; i < cams.size() && i < camR.size(); i++)
		animate(cams[i].item, camR[i], false);
}

void step()
{
	if (g_anims.empty())
		return;
	int64_t now = nowMs();
	std::vector<Anim> keep;
	for (const Anim &a : g_anims) {
		obs_source_t *src = obs_get_source_by_name(a.scene.c_str());
		obs_scene_t *scene = src ? obs_scene_from_source(src) : nullptr;
		obs_sceneitem_t *item = scene ? obs_scene_find_sceneitem_by_id(scene, a.id) : nullptr;
		if (item) {
			float t = std::clamp((float)(now - a.start) / (float)ANIM_MS, 0.0f, 1.0f);
			float e = 1.0f - (1.0f - t) * (1.0f - t) * (1.0f - t);
			Rect r{a.from.x + (a.to.x - a.from.x) * e, a.from.y + (a.to.y - a.from.y) * e,
			       a.from.w + (a.to.w - a.from.w) * e, a.from.h + (a.to.h - a.from.h) * e};
			setRect(item, r);
			if (t < 1.0f)
				keep.push_back(a);
		}
		if (src)
			obs_source_release(src);
	}
	g_anims.swap(keep);
}

// true = c'è almeno una scena con la griglia da tenere in ordine
bool recompute()
{
	obs_video_info ovi;
	if (!obs_get_video_info(&ovi))
		return false;
	bool any = false;
	int nBig = 0, nSmall = 0;
	auto snap = tracker::latest();
	if (snap && snap->status == Status::InCall)
		for (const ShownShare &sh : shownShares(*snap))
			(sh.big ? nBig : nSmall)++;
	struct obs_frontend_source_list scenes = {};
	obs_frontend_get_scenes(&scenes);
	for (size_t i = 0; i < scenes.sources.num; i++) {
		obs_source_t *s = scenes.sources.array[i];
		if (isGridScene(s)) {
			any = true;
			arrangeScene(s, nBig, nSmall, (float)ovi.base_width, (float)ovi.base_height);
		}
	}
	obs_frontend_source_list_free(&scenes);
	return any;
}

bool g_anyGrid = false;

// 30 volte al secondo solo mentre qualcosa si muove; se no 4 al secondo (1 se nessuna scena ha la griglia):
// prima girava sempre alla massima velocità, anche per chi non usa Discord
void tick()
{
	step();
	if (g_anims.empty() || ++g_tick % 8 == 0)
		g_anyGrid = recompute();
	int every = !g_anims.empty() ? 33 : g_anyGrid ? 250 : 1000;
	if (g_timer && g_timer->interval() != every)
		g_timer->setInterval(every);
	int64_t now = nowMs();
	if (now - g_lastAssign >= 1000) {
		g_lastAssign = now;
		autoAssign();
	}
}

} // namespace

int shareMode(const std::string &user)
{
	std::lock_guard<std::mutex> lk(g_shareM);
	auto it = g_shareMode.find(user);
	return it != g_shareMode.end() ? it->second : g_shareDefault;
}

void setShareMode(const std::string &user, int mode)
{
	{
		std::lock_guard<std::mutex> lk(g_shareM);
		g_shareMode[user] = std::clamp(mode, 0, 2);
	}
	QJsonObject cfg = loadConfig();
	QJsonObject m = cfg.value("share_modes").toObject();
	m[QString::fromStdString(user)] = std::clamp(mode, 0, 2);
	cfg["share_modes"] = m;
	saveConfig(cfg);
	gridKick();
}

int shareDefault()
{
	std::lock_guard<std::mutex> lk(g_shareM);
	return g_shareDefault;
}

void setShareDefault(int mode)
{
	{
		std::lock_guard<std::mutex> lk(g_shareM);
		g_shareDefault = std::clamp(mode, 0, 2);
	}
	QJsonObject cfg = loadConfig();
	cfg["share_default"] = std::clamp(mode, 0, 2);
	saveConfig(cfg);
	gridKick();
}

std::vector<ShownShare> shownShares(const Snapshot &s)
{
	std::vector<ShownShare> big, small;
	for (const Tile *t : sharesBySize(s)) {
		int m = shareMode(t->username);
		if (m == 2)
			big.push_back({t->username, true});
		else if (m == 1)
			small.push_back({t->username, false});
	}
	big.insert(big.end(), small.begin(), small.end());
	return big;
}

bool autoAssignOn()
{
	return g_autoOn;
}

int autoAssignMinutes()
{
	return g_autoMin;
}

void setAutoAssign(bool on, int minutes)
{
	g_autoOn = on;
	g_autoMin = std::clamp(minutes, 0, 120);
	QJsonObject cfg = loadConfig();
	cfg["auto_assign"] = on;
	cfg["auto_minutes"] = g_autoMin;
	saveConfig(cfg);
}

int freeInSeconds(obs_source_t *src)
{
	if (!src || !isAuto(src))
		return -1;
	auto it = g_absent.find(obs_source_get_name(src));
	if (it == g_absent.end())
		return -1;
	int64_t left = (int64_t)g_autoMin * 60000 - (nowMs() - it->second);
	return (int)std::max<int64_t>(0, (left + 999) / 1000);
}

void gridStart()
{
	if (g_timer)
		return;
	{
		QJsonObject cfg = loadConfig();
		g_autoOn = cfg.value("auto_assign").toBool(false);
		g_autoMin = cfg.value("auto_minutes").toInt(2);
		std::lock_guard<std::mutex> lk(g_shareM);
		g_shareDefault = cfg.value("share_default").toInt(1);
		QJsonObject m = cfg.value("share_modes").toObject();
		for (auto it = m.begin(); it != m.end(); ++it)
			g_shareMode[it.key().toStdString()] = it.value().toInt(1);
	}
	g_timer = new QTimer();
	QObject::connect(g_timer, &QTimer::timeout, [] { tick(); });
	g_timer->start(33);
}

void gridStop()
{
	if (g_timer) {
		g_timer->stop();
		delete g_timer;
		g_timer = nullptr;
	}
	g_anims.clear();
	g_lastSig.clear();
}

void gridKick()
{
	g_lastSig.clear();
	g_anyGrid = recompute();
	if (g_timer)
		g_timer->setInterval(33); // il primo giro rimette la velocità giusta
}

bool createAutoGrid(const std::vector<std::string> &users, QString &sceneName)
{
	sceneName = uniqueName(QString::fromUtf8("Discord · Griglia"));
	obs_scene_t *scene = obs_scene_create(sceneName.toUtf8().constData());
	if (!scene)
		return false;
	obs_source_t *sceneSrc = obs_scene_get_source(scene);
	obs_data_t *ps = obs_source_get_private_settings(sceneSrc);
	obs_data_set_bool(ps, GRID_FLAG, true);
	obs_data_release(ps);

	for (size_t i = 0; i < users.size(); i++) {
		obs_data_t *st = obs_data_create();
		obs_data_set_string(st, "user", users[i].c_str());
		obs_data_set_int(st, "kind", 0);
		obs_data_set_int(st, "slot", (int)i + 1);
		QString n = uniqueName(QString::fromUtf8("Discord · Posto %1").arg(i + 1));
		obs_source_t *src = obs_source_create(SOURCE_ID, n.toUtf8().constData(), st, nullptr);
		obs_data_release(st);
		if (src) {
			obs_scene_add(scene, src);
			obs_source_release(src);
		}
	}
	for (int j = 1; j <= 3; j++) {
		obs_data_t *st = obs_data_create();
		obs_data_set_int(st, "kind", 1);
		obs_data_set_int(st, "share_auto", j);
		obs_data_set_int(st, "width", 1920);
		obs_data_set_int(st, "height", 1080);
		obs_data_set_int(st, "fit", 1);
		obs_data_set_int(st, "absent_mode", 4); // niente: trasparente
		QString n = uniqueName(QString::fromUtf8("Discord · Condivisione %1").arg(j));
		obs_source_t *src = obs_source_create(SOURCE_ID, n.toUtf8().constData(), st, nullptr);
		obs_data_release(st);
		if (src) {
			if (obs_sceneitem_t *item = obs_scene_add(scene, src))
				obs_sceneitem_set_visible(item, false);
			obs_source_release(src);
		}
	}
	gridKick();
	// OBS aggiunge la scena al suo elenco un attimo dopo: il nostro riferimento si lascia più tardi
	QTimer::singleShot(3000, [scene] { obs_scene_release(scene); });
	return true;
}

bool isAutoGridSource(obs_source_t *src)
{
	return src && intSetting(src, "share_auto") > 0;
}

} // namespace discord

// ---------------------------------------------------------------------------------------------
// Annulla: istantanea di tutti i posti Discord (impostazioni, posizioni nelle scene, griglie automatiche)

namespace discord {
namespace {

struct SavedItem {
	std::string scene, source;
	obs_transform_info info{};
	obs_sceneitem_crop crop{};
	bool visible = true;
};

struct Snap {
	QString what;
	std::vector<std::pair<std::string, std::string>> sources; // nome, impostazioni in json
	std::vector<SavedItem> items;
	std::vector<std::string> gridScenes;
};

std::vector<Snap> g_undo;

std::vector<obs_source_t *> allDiscordSources()
{
	std::vector<obs_source_t *> v;
	obs_enum_sources(
		[](void *p, obs_source_t *s) {
			if (std::strcmp(obs_source_get_id(s), SOURCE_ID) == 0)
				if (obs_source_t *r = obs_source_get_ref(s))
					static_cast<std::vector<obs_source_t *> *>(p)->push_back(r);
			return true;
		},
		&v);
	return v;
}

Snap takeSnap(const QString &what)
{
	Snap sn;
	sn.what = what;
	std::vector<obs_source_t *> srcs = allDiscordSources();
	for (obs_source_t *s : srcs) {
		obs_data_t *st = obs_source_get_settings(s);
		sn.sources.push_back({obs_source_get_name(s), obs_data_get_json(st)});
		obs_data_release(st);
		obs_source_release(s);
	}
	struct obs_frontend_source_list scenes = {};
	obs_frontend_get_scenes(&scenes);
	for (size_t i = 0; i < scenes.sources.num; i++) {
		obs_source_t *sc = scenes.sources.array[i];
		if (isGridScene(sc))
			sn.gridScenes.push_back(obs_source_get_name(sc));
		std::pair<Snap *, std::string> ctx(&sn, obs_source_get_name(sc));
		obs_scene_enum_items(
			obs_scene_from_source(sc),
			[](obs_scene_t *, obs_sceneitem_t *item, void *p) {
				auto *c = static_cast<std::pair<Snap *, std::string> *>(p);
				obs_source_t *s = obs_sceneitem_get_source(item);
				if (!s || std::strcmp(obs_source_get_id(s), SOURCE_ID) != 0)
					return true;
				SavedItem it;
				it.scene = c->second;
				it.source = obs_source_get_name(s);
				obs_sceneitem_get_info2(item, &it.info);
				obs_sceneitem_get_crop(item, &it.crop);
				it.visible = obs_sceneitem_visible(item);
				c->first->items.push_back(it);
				return true;
			},
			&ctx);
	}
	obs_frontend_source_list_free(&scenes);
	return sn;
}

} // namespace

void undoPush(const QString &what)
{
	g_undo.push_back(takeSnap(what));
	if (g_undo.size() > 10)
		g_undo.erase(g_undo.begin());
}

QString undoLabel()
{
	return g_undo.empty() ? QString() : g_undo.back().what;
}

void undoClear()
{
	g_undo.clear();
}

bool undoPop()
{
	if (g_undo.empty())
		return false;
	Snap sn = g_undo.back();
	g_undo.pop_back();
	g_anims.clear();

	auto inSnap = [&](const std::string &name) {
		for (const auto &p : sn.sources)
			if (p.first == name)
				return true;
		return false;
	};
	// via i posti e le griglie automatiche nati dopo
	std::vector<obs_source_t *> now = allDiscordSources();
	for (obs_source_t *s : now) {
		if (!inSnap(obs_source_get_name(s)))
			obs_source_remove(s);
		obs_source_release(s);
	}
	{
		struct obs_frontend_source_list scenes = {};
		obs_frontend_get_scenes(&scenes);
		for (size_t i = 0; i < scenes.sources.num; i++) {
			obs_source_t *sc = scenes.sources.array[i];
			std::string n = obs_source_get_name(sc);
			if (isGridScene(sc) &&
			    std::find(sn.gridScenes.begin(), sn.gridScenes.end(), n) == sn.gridScenes.end())
				obs_source_remove(sc);
		}
		obs_frontend_source_list_free(&scenes);
	}
	// impostazioni come prima (e i posti tolti si ricreano)
	for (const auto &p : sn.sources) {
		obs_data_t *st = obs_data_create_from_json(p.second.c_str());
		obs_source_t *s = obs_get_source_by_name(p.first.c_str());
		if (s) {
			obs_source_reset_settings(s, st);
		} else {
			s = obs_source_create(SOURCE_ID, p.first.c_str(), st, nullptr);
		}
		obs_data_release(st);
		// posizioni nelle scene
		for (const SavedItem &it : sn.items) {
			if (it.source != p.first || !s)
				continue;
			obs_source_t *sc = obs_get_source_by_name(it.scene.c_str());
			obs_scene_t *scene = sc ? obs_scene_from_source(sc) : nullptr;
			if (scene) {
				obs_sceneitem_t *item = obs_scene_find_source(scene, it.source.c_str());
				if (!item)
					item = obs_scene_add(scene, s);
				if (item) {
					obs_sceneitem_defer_update_begin(item);
					obs_sceneitem_set_info2(item, &it.info);
					obs_sceneitem_set_crop(item, &it.crop);
					obs_sceneitem_defer_update_end(item);
					obs_sceneitem_set_visible(item, it.visible);
				}
			}
			if (sc)
				obs_source_release(sc);
		}
		if (s)
			obs_source_release(s);
	}
	g_lastSig.clear();
	return true;
}

} // namespace discord
