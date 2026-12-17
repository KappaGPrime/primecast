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

#include <QTimer>

#include <algorithm>
#include <cmath>
#include <cstring>
#include <map>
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

// Quante condivisioni mostrare: quelle che guardi in Discord. Se una l'hai cliccata (molto più grande delle
// altre), solo quella.
int activeShares()
{
	auto snap = tracker::latest();
	if (!snap || snap->status != Status::InCall)
		return 0;
	auto v = sharesBySize(*snap);
	if (v.size() >= 2) {
		long long a0 = (long long)v[0]->w * v[0]->h, a1 = (long long)v[1]->w * v[1]->h;
		if (a0 >= 3 * a1)
			return 1;
	}
	return (int)v.size();
}

void arrangeScene(obs_source_t *sceneSrc, int shares, float W, float H)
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
	int nShares = std::min(shares, (int)shareItems.size());

	std::vector<Rect> shareR, camR;
	layout(nShares, (int)cams.size(), W, H, shareR, camR);

	std::string name = obs_source_get_name(sceneSrc);
	std::string sig = std::to_string((int)W) + "x" + std::to_string((int)H) + "|" + std::to_string(nShares);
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
		bool show = (int)i < nShares;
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

void recompute()
{
	obs_video_info ovi;
	if (!obs_get_video_info(&ovi))
		return;
	int shares = activeShares();
	struct obs_frontend_source_list scenes = {};
	obs_frontend_get_scenes(&scenes);
	for (size_t i = 0; i < scenes.sources.num; i++) {
		obs_source_t *s = scenes.sources.array[i];
		if (isGridScene(s))
			arrangeScene(s, shares, (float)ovi.base_width, (float)ovi.base_height);
	}
	obs_frontend_source_list_free(&scenes);
}

void tick()
{
	step();
	if (++g_tick % 8 == 0)
		recompute();
}

} // namespace

void gridStart()
{
	if (g_timer)
		return;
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
	recompute();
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
