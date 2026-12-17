#include "discord.hpp"
#include "discord_tracker.hpp"

#include <obs-module.h>
#include <plugin-support.h>
#include <graphics/graphics.h>
#include <graphics/vec4.h>
#include <util/platform.h>

#include <QCoreApplication>
#include <QMetaObject>
#include <QObject>
#include <QDir>
#include <QFont>
#include <QImage>
#include <QPainter>
#include <QString>

#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <cstdlib>
#include <cstring>
#include <functional>
#include <map>
#include <memory>
#include <mutex>
#include <set>
#include <string>
#include <vector>

namespace discord {

const char *const SOURCE_ID = "prime_broadcaster_discord";

namespace {

using tracker::nowMs;

// Cosa mostrare quando la persona non c'è o ha la webcam spenta
enum Mode { MODE_AVATAR = 0, MODE_IMAGE = 1, MODE_COLOR = 2, MODE_TEXT = 3, MODE_NONE = 4 };

constexpr int RING = 4;           // fotogrammi tenuti in memoria (ritardo di sicurezza + controllo)
constexpr int SAFE_DELAY = 3;     // fotogrammi di ritardo quando il ritardo di sicurezza è acceso
constexpr int64_t HOLD_MS = 2000; // nel dubbio: ultima immagine giusta per 2 s, poi segnaposto
constexpr uint32_t AVATAR_W = 384, AVATAR_H = 216;

std::atomic<bool> g_delay{true};

void runOnUi(std::function<void()> fn)
{
	QMetaObject::invokeMethod(QCoreApplication::instance(), std::move(fn), Qt::QueuedConnection);
}

QString avatarDir()
{
	char *p = obs_module_config_path("discord-avatar");
	QString dir = p ? QString::fromUtf8(p) : QString();
	bfree(p);
	return dir;
}

QString avatarFile(const std::string &user)
{
	QString safe;
	for (QChar c : QString::fromStdString(user))
		safe += (c.isLetterOrNumber() || c == '_' || c == '.') ? c : QChar('_');
	return avatarDir() + "/" + safe + ".png";
}

// ---------------------------------------------------------------------------------------------
// Disegno

bool beginTR(gs_texrender_t *tr, uint32_t cx, uint32_t cy)
{
	gs_texrender_reset(tr);
	if (!gs_texrender_begin_with_color_space(tr, cx, cy, GS_CS_SRGB))
		return false;
	struct vec4 clear;
	vec4_zero(&clear);
	gs_clear(GS_CLEAR_COLOR, &clear, 0.0f, 0);
	gs_ortho(0.0f, (float)cx, 0.0f, (float)cy, -100.0f, 100.0f);
	gs_blend_state_push();
	gs_blend_function(GS_BLEND_ONE, GS_BLEND_ZERO);
	return true;
}

void endTR(gs_texrender_t *tr)
{
	gs_blend_state_pop();
	gs_texrender_end(tr);
}

// Disegna un pezzo (sx,sy,sw,sh) della texture in (x,y) ingrandito di (kx,ky)
void drawSub(gs_texture_t *tex, float x, float y, float kx, float ky, uint32_t sx, uint32_t sy, uint32_t sw,
	     uint32_t sh)
{
	if (!tex || !sw || !sh)
		return;
	gs_effect_t *effect = obs_get_base_effect(OBS_EFFECT_DEFAULT);
	gs_eparam_t *image = gs_effect_get_param_by_name(effect, "image");
	const bool prev = gs_framebuffer_srgb_enabled();
	gs_enable_framebuffer_srgb(true);
	gs_effect_set_texture_srgb(image, tex);
	gs_matrix_push();
	gs_matrix_translate3f(x, y, 0.0f);
	gs_matrix_scale3f(kx, ky, 1.0f);
	while (gs_effect_loop(effect, "Draw"))
		gs_draw_sprite_subregion(tex, 0, sx, sy, sw, sh);
	gs_matrix_pop();
	gs_enable_framebuffer_srgb(prev);
}

// Un rettangolo della texture dentro (cx,cy): riempi (taglia) o adatta (bande)
void drawFit(gs_texture_t *tex, float rx, float ry, float rw, float rh, uint32_t cx, uint32_t cy, bool cover)
{
	if (rw < 2.0f || rh < 2.0f)
		return;
	const float fcx = (float)cx, fcy = (float)cy;
	float k = cover ? std::max(fcx / rw, fcy / rh) : std::min(fcx / rw, fcy / rh);
	if (cover) {
		float vw = fcx / k, vh = fcy / k;
		float sx = rx + (rw - vw) / 2.0f, sy = ry + (rh - vh) / 2.0f;
		uint32_t isw = (uint32_t)std::lround(vw), ish = (uint32_t)std::lround(vh);
		drawSub(tex, 0.0f, 0.0f, fcx / (float)std::max(isw, 1u), fcy / (float)std::max(ish, 1u),
			(uint32_t)std::lround(std::max(sx, 0.0f)), (uint32_t)std::lround(std::max(sy, 0.0f)), isw, ish);
	} else {
		float ox = (fcx - rw * k) / 2.0f, oy = (fcy - rh * k) / 2.0f;
		drawSub(tex, ox, oy, k, k, (uint32_t)std::lround(rx), (uint32_t)std::lround(ry),
			(uint32_t)std::lround(rw), (uint32_t)std::lround(rh));
	}
}

void destroyTex(gs_texture_t *&t)
{
	if (t)
		gs_texture_destroy(t);
	t = nullptr;
}

void destroyTR(gs_texrender_t *&t)
{
	if (t)
		gs_texrender_destroy(t);
	t = nullptr;
}

void destroyStage(gs_stagesurf_t *&t)
{
	if (t)
		gs_stagesurface_destroy(t);
	t = nullptr;
}

gs_texture_t *textureFrom(const QImage &img)
{
	if (img.isNull())
		return nullptr;
	QImage rgba = img.convertToFormat(QImage::Format_RGBA8888);
	const uint8_t *bits = rgba.constBits();
	return gs_texture_create((uint32_t)rgba.width(), (uint32_t)rgba.height(), GS_RGBA, 1, &bits, 0);
}

// ---------------------------------------------------------------------------------------------
// Il centro: una cattura condivisa, il ritardo di sicurezza e il controllo dei riquadri

struct FrameSlot {
	gs_texrender_t *tr = nullptr;
	uint64_t frameNo = 0;
	uint32_t w = 0, h = 0;
	std::shared_ptr<const Snapshot> map; // chi era dove quando il fotogramma è stato catturato
	bool valid = false;
};

struct Doubt {
	uint64_t allFrom = UINT64_MAX;           // dal fotogramma N in poi: tutti in dubbio
	std::map<std::string, uint64_t> keyFrom; // dal fotogramma N in poi: questa persona in dubbio
};

struct Rgb {
	int r = 0, g = 0, b = 0;
};

struct TileRef { // riferimento di un riquadro nella lettura in corso
	bool have = false;
	std::array<std::array<Rgb, 16>, 4> ring{}; // fuori dal riquadro: alto, basso, sinistra, destra
	std::array<bool, 4> sideOk{};
	std::array<float, 192> thumb{}; // miniatura 8×8 a colori dell'interno
};

struct CamState {
	bool off = false;
	int uni = 0, notUni = 0;
	int64_t offSinceMs = 0;
	Rgb bg; // colore dello sfondo dietro l'avatar
};

struct Hub {
	std::mutex m; // capture, avatars in arrivo, count
	obs_source_t *capture = nullptr;
	int count = 0;
	std::string windowSetting;

	// --- solo thread grafico ---
	uint64_t lastFrameTime = 0;
	uint64_t frameNo = 0;
	std::array<FrameSlot, RING> ring;
	int display = -1; // fotogramma da mostrare (indice nel ring)

	gs_texrender_t *small = nullptr;
	std::array<gs_stagesurf_t *, 3> stage{};
	std::array<uint64_t, 3> stageFrame{};
	std::array<std::shared_ptr<const Snapshot>, 3> stageMap;
	std::array<uint32_t, 3> stageTexW{}, stageTexH{};
	std::array<bool, 3> staged{};
	uint32_t sw = 0, sh = 0;

	std::shared_ptr<const Snapshot> applied = std::make_shared<Snapshot>();
	uint32_t appliedTexW = 0, appliedTexH = 0;
	std::map<uint64_t, Doubt> doubts;
	int64_t lastEventMs = 0;
	int64_t lastRequestMs = 0;
	uint64_t refsGen = 0;
	std::map<std::string, TileRef> refs;
	std::map<std::string, CamState> cams;
	int mismatchStreak = 0;

	// istantanee dell'avatar (per chi esce dalla chiamata)
	gs_texrender_t *snapTR = nullptr;
	gs_stagesurf_t *snapStage = nullptr;
	std::string snapUser;
	bool snapPending = false;
	std::map<std::string, int64_t> lastSnapMs;
	std::map<std::string, gs_texture_t *> avatars;
	std::set<std::string> avatarAsked;
	std::map<std::string, QImage> avatarsIn; // sotto m: caricate dal disco o appena salvate

	void event(uint64_t gen, uint64_t fromFrame, const std::string *key)
	{
		Doubt &d = doubts[gen];
		if (key) {
			auto it = d.keyFrom.find(*key);
			if (it == d.keyFrom.end() || it->second > fromFrame)
				d.keyFrom[*key] = fromFrame;
		} else {
			d.allFrom = std::min(d.allFrom, fromFrame);
			// da qui si confronta con la griglia nuova: si segnala solo un ALTRO cambio (altrimenti ogni
			// fotogramma rifarebbe scadere la lettura in corso e il dubbio non finirebbe mai)
			for (auto &r : refs)
				r.second.have = false;
		}
		lastEventMs = nowMs();
		requestRead(true);
	}

	void requestRead(bool force)
	{
		int64_t now = nowMs();
		if (force || now - lastRequestMs > 300) {
			lastRequestMs = now;
			tracker::requestRead();
		}
	}

	bool doubtful(const FrameSlot &slot, const std::string &key) const
	{
		if (!slot.map)
			return true;
		auto it = doubts.find(slot.map->gen);
		if (it == doubts.end())
			return false;
		if (it->second.allFrom <= slot.frameNo)
			return true;
		auto k = it->second.keyFrom.find(key);
		return k != it->second.keyFrom.end() && k->second <= slot.frameNo;
	}

	// Rettangolo del riquadro in pixel della cattura (false se fuori dalla finestra)
	static bool tileRect(const Snapshot &map, const Tile &t, uint32_t w, uint32_t h, float &x, float &y, float &rw,
			     float &rh)
	{
		const float fw = (float)w, fh = (float)h;
		float kx = map.clientW > 0 ? fw / (float)map.clientW : 1.0f;
		float ky = map.clientH > 0 ? fh / (float)map.clientH : 1.0f;
		x = (float)t.x * kx;
		y = (float)t.y * ky;
		rw = (float)t.w * kx;
		rh = (float)t.h * ky;
		const float slack = 3.0f;
		return x >= -slack && y >= -slack && x + rw <= fw + slack && y + rh <= fh + slack && rw > 16 && rh > 9;
	}

	void applySnapshot()
	{
		auto snap = tracker::latest();
		if (!snap || snap->gen == applied->gen)
			return;
		// una lettura iniziata prima dell'ultimo cambio della griglia non è più valida: se ne aspetta un'altra
		if (snap->readStartMs <= lastEventMs) {
			requestRead(false);
			return;
		}
		applied = snap;
		appliedTexW = appliedTexH = 0;
		if (!snap->windowSetting.empty() && snap->windowSetting != windowSetting) {
			windowSetting = snap->windowSetting;
			std::string ws = windowSetting;
			runOnUi([this, ws]() {
				obs_source_t *cap = nullptr;
				{
					std::lock_guard<std::mutex> lk(m);
					if (capture)
						cap = obs_source_get_ref(capture);
				}
				if (!cap)
					return;
				// fuori dal lucchetto: la cattura può chiedere la scheda video mentre si aggiorna
				obs_data_t *st = obs_source_get_settings(cap);
				if (std::string(obs_data_get_string(st, "window")) != ws) {
					obs_data_set_string(st, "window", ws.c_str());
					obs_source_update(cap, st);
				}
				obs_data_release(st);
				obs_source_release(cap);
			});
		}
	}

	void ensureStage(uint32_t w, uint32_t h)
	{
		if (sw == w && sh == h && stage[0])
			return;
		for (auto &s : stage) {
			destroyStage(s);
			s = gs_stagesurface_create(w, h, GS_RGBA);
		}
		staged.fill(false);
		sw = w;
		sh = h;
	}

	void frame();
	void analyze(const uint8_t *data, uint32_t linesize, uint64_t f, const std::shared_ptr<const Snapshot> &map,
		     uint32_t texW, uint32_t texH);
	void takeSnapshot(const FrameSlot &slot);
	void finishSnapshot();
	gs_texture_t *avatar(const std::string &user);
	void freeGraphics();
};

Hub &hub()
{
	static Hub h;
	return h;
}

// --- lettura dei pixel (immagine ridotta, RGBA) ---
struct Img {
	const uint8_t *d;
	uint32_t ls, w, h;
	bool at(float fx, float fy, Rgb &c) const
	{
		int x = (int)fx, y = (int)fy;
		if (x < 0 || y < 0 || x >= (int)w || y >= (int)h)
			return false;
		const uint8_t *p = d + (size_t)y * ls + (size_t)x * 4;
		c.r = p[0];
		c.g = p[1];
		c.b = p[2];
		return true;
	}
};

int diff(const Rgb &a, const Rgb &b)
{
	return std::max(std::abs(a.r - b.r), std::max(std::abs(a.g - b.g), std::abs(a.b - b.b)));
}

// Il verde di chi parla (bordo del riquadro) non deve sembrare un cambio della griglia
bool greenish(const Rgb &c)
{
	return c.g > c.r + 60 && c.g > c.b + 30;
}

void Hub::analyze(const uint8_t *data, uint32_t linesize, uint64_t f, const std::shared_ptr<const Snapshot> &map,
		  uint32_t texW, uint32_t texH)
{
	if (!map || map->status != Status::InCall)
		return;
	Img img{data, linesize, sw, sh};
	float s = (float)texW / (float)sw; // da pixel della cattura a pixel dell'immagine ridotta
	bool baseline = refsGen != map->gen;
	if (baseline) {
		refs.clear();
		refsGen = map->gen;
	}
	bool mismatch = false;
	for (const Tile &t : map->tiles) {
		float x, y, rw, rh;
		if (!tileRect(*map, t, texW, texH, x, y, rw, rh))
			continue;
		x /= s;
		y /= s;
		rw /= s;
		rh /= s;
		const std::string key = t.key();
		TileRef &ref = refs[key];

		// anello appena fuori dal riquadro (lo spazio tra i riquadri)
		float d = std::max(1.0f, 4.0f * (texW / (float)std::max(map->clientW, 1)) / s);
		std::array<std::array<Rgb, 16>, 4> ring{};
		std::array<bool, 4> sideOk{};
		for (int side = 0; side < 4; side++) {
			bool ok = true;
			for (int i = 0; i < 16; i++) {
				float u = (i + 0.5f) / 16.0f;
				float px = side < 2 ? x + rw * u : (side == 2 ? x - d : x + rw + d);
				float py = side >= 2 ? y + rh * u : (side == 0 ? y - d : y + rh + d);
				if (!img.at(px, py, ring[side][i]))
					ok = false;
			}
			sideOk[side] = ok;
		}
		// miniatura 8×8 dell'interno (senza i bordi)
		std::array<float, 192> thumb{};
		float ix = x + rw * 0.15f, iy = y + rh * 0.15f, iw = rw * 0.7f, ih = rh * 0.7f;
		for (int by = 0; by < 8; by++)
			for (int bx = 0; bx < 8; bx++) {
				int sr = 0, sg = 0, sb = 0, n = 0;
				for (int sy2 = 0; sy2 < 2; sy2++)
					for (int sx2 = 0; sx2 < 2; sx2++) {
						Rgb c;
						if (img.at(ix + iw * (bx + 0.25f + 0.5f * sx2) / 8.0f,
							   iy + ih * (by + 0.25f + 0.5f * sy2) / 8.0f, c)) {
							sr += c.r;
							sg += c.g;
							sb += c.b;
							n++;
						}
					}
				int i = (by * 8 + bx) * 3;
				if (n) {
					thumb[i] = sr / (float)n;
					thumb[i + 1] = sg / (float)n;
					thumb[i + 2] = sb / (float)n;
				}
			}
		// webcam spenta: bordo interno del riquadro a tinta unita (Discord mette l'avatar su uno sfondo pieno)
		if (!t.stream) {
			std::vector<Rgb> band;
			// punti lontani dagli angoli (arrotondati) e dalle icone del microfono: nei riquadri piccoli
			// (striscia sotto la condivisione a fuoco) gli angoli prendevano lo sfondo della chiamata
			float ex = std::max(rw * 0.06f, 2.5f), ey = std::max(rh * 0.06f, 2.5f);
			for (int i = 0; i < 32; i++) {
				float u = 0.25f + 0.5f * (i % 8 + 0.5f) / 8.0f;
				int side = i / 8;
				float px = side < 2 ? x + rw * u : (side == 2 ? x + ex : x + rw - ex);
				float py = side >= 2 ? y + rh * u : (side == 0 ? y + ey : y + rh - ey);
				Rgb c;
				if (img.at(px, py, c))
					band.push_back(c);
			}
			if (band.size() >= 16) {
				auto med = [&band](int Rgb::*ch) {
					std::vector<int> v;
					for (const Rgb &c : band)
						v.push_back(c.*ch);
					std::nth_element(v.begin(), v.begin() + (long)(v.size() / 2), v.end());
					return v[v.size() / 2];
				};
				Rgb m{med(&Rgb::r), med(&Rgb::g), med(&Rgb::b)};
				size_t close = 0;
				for (const Rgb &c : band)
					if (diff(c, m) <= 16)
						close++;
				CamState &cs = cams[key];
				if (close * 100 >= band.size() * 85) {
					cs.bg = m;
					cs.notUni = 0;
					if (++cs.uni >= 6 && !cs.off) {
						cs.off = true;
						cs.offSinceMs = nowMs();
					}
				} else {
					cs.uni = 0;
					if (++cs.notUni >= 6)
						cs.off = false;
				}
			}
		}

		if (!ref.have) {
			// primo fotogramma con questa lettura: si controlla che il rettangolo corrisponda ai pixel
			// (attorno al riquadro deve esserci lo sfondo della chiamata, tutto dello stesso colore)
			std::vector<Rgb> all;
			for (int side = 0; side < 4; side++)
				if (sideOk[side])
					for (const Rgb &c : ring[side])
						all.push_back(c);
			if (all.size() >= 16) {
				Rgb m = all[all.size() / 2];
				size_t close = 0;
				for (const Rgb &c : all)
					if (diff(c, m) <= 30 || greenish(c))
						close++;
				if (close * 100 < all.size() * 55)
					mismatch = true;
			}
			ref.have = true;
			ref.ring = ring;
			ref.sideOk = sideOk;
			ref.thumb = thumb;
			continue;
		}
		// la griglia si è mossa? (due lati dell'anello cambiati; un lato solo = mouse sopra, non conta)
		int valid = 0, changed = 0;
		for (int side = 0; side < 4; side++) {
			if (!sideOk[side] || !ref.sideOk[side])
				continue;
			valid++;
			int n = 0;
			for (int i = 0; i < 16; i++)
				if (diff(ring[side][i], ref.ring[side][i]) > 40 && !greenish(ring[side][i]) &&
				    !greenish(ref.ring[side][i]))
					n++;
			if (n > 8)
				changed++;
		}
		if ((valid >= 2 && changed >= 2) || (valid == 1 && changed == 1)) {
			event(map->gen, f, nullptr);
			return;
		}
		// cambio improvviso di tutto il contenuto (due persone che si scambiano di posto, webcam accesa/spenta)
		float mad = 0.0f;
		for (size_t i = 0; i < thumb.size(); i++)
			mad += std::fabs(thumb[i] - ref.thumb[i]);
		mad /= (float)thumb.size();
		if (mad > 55.0f)
			event(map->gen, f, &key);
		ref.thumb = thumb;
	}
	if (baseline) {
		if (mismatch && mismatchStreak < 2) {
			// i rettangoli letti non tornano con l'immagine: si rilegge (dopo 2 volte uguali si accetta,
			// es. sfondo della chiamata personalizzato)
			mismatchStreak++;
			event(map->gen, f, nullptr);
		} else if (!mismatch) {
			mismatchStreak = 0;
		}
	}
}

void Hub::frame()
{
	uint64_t t = obs_get_video_frame_time();
	if (t == lastFrameTime)
		return; // già fatto per questo fotogramma (anteprima, programma e proiettori lo condividono)
	lastFrameTime = t;

	obs_source_t *cap;
	{
		std::lock_guard<std::mutex> lk(m);
		cap = capture;
		for (auto &a : avatarsIn) {
			destroyTex(avatars[a.first]);
			avatars[a.first] = textureFrom(a.second);
		}
		avatarsIn.clear();
	}
	finishSnapshot();
	applySnapshot();
	uint32_t w = cap ? obs_source_get_width(cap) : 0;
	uint32_t h = cap ? obs_source_get_height(cap) : 0;
	if (!w || !h) {
		display = -1;
		return;
	}
	if (appliedTexW == 0) {
		appliedTexW = w;
		appliedTexH = h;
	} else if (appliedTexW != w || appliedTexH != h) {
		// la finestra ha cambiato misura: la griglia si ridispone, tutti in dubbio fino alla prossima lettura
		event(applied->gen, frameNo + 1, nullptr);
		appliedTexW = w;
		appliedTexH = h;
	}

	frameNo++;
	int idx = (int)(frameNo % RING);
	FrameSlot &slot = ring[idx];
	if (!slot.tr)
		slot.tr = gs_texrender_create(GS_RGBA, GS_ZS_NONE);
	slot.valid = false;
	if (beginTR(slot.tr, w, h)) {
		obs_source_video_render(cap);
		endTR(slot.tr);
		slot.valid = true;
	}
	slot.frameNo = frameNo;
	slot.w = w;
	slot.h = h;
	slot.map = applied;

	// controllo: immagine ridotta (al massimo 960 di larghezza) letta dalla CPU due fotogrammi dopo
	if (slot.valid) {
		float s = std::max(1.0f, w / 960.0f);
		uint32_t nw = std::max(1u, (uint32_t)std::lround(w / s)),
			 nh = std::max(1u, (uint32_t)std::lround(h / s));
		ensureStage(nw, nh);
		if (!small)
			small = gs_texrender_create(GS_RGBA, GS_ZS_NONE);
		if (beginTR(small, nw, nh)) {
			drawSub(gs_texrender_get_texture(slot.tr), 0.0f, 0.0f, nw / (float)w, nh / (float)h, 0, 0, w,
				h);
			endTR(small);
			int si = (int)(frameNo % 3);
			gs_stage_texture(stage[si], gs_texrender_get_texture(small));
			stageFrame[si] = frameNo;
			stageMap[si] = applied;
			stageTexW[si] = w;
			stageTexH[si] = h;
			staged[si] = true;
		}
	}
	int ri = (int)((frameNo + 1) % 3); // quello di due fotogrammi fa
	if (staged[ri]) {
		uint8_t *data = nullptr;
		uint32_t ls = 0;
		if (gs_stagesurface_map(stage[ri], &data, &ls)) {
			analyze(data, ls, stageFrame[ri], stageMap[ri], stageTexW[ri], stageTexH[ri]);
			gs_stagesurface_unmap(stage[ri]);
			// istantanea dell'avatar di chi ha la webcam spenta (dal fotogramma appena controllato)
			for (const FrameSlot &old : ring)
				if (old.valid && old.frameNo == stageFrame[ri]) {
					takeSnapshot(old);
					break;
				}
		}
		staged[ri] = false;
	}

	// fotogramma da mostrare: SAFE_DELAY indietro se il ritardo di sicurezza è acceso
	int delay = g_delay.load() ? SAFE_DELAY : 0;
	int di = (int)((frameNo + RING - (uint64_t)delay) % RING);
	display = ring[di].valid ? di : idx;

	// via i dubbi delle letture vecchie
	uint64_t oldest = UINT64_MAX;
	for (const FrameSlot &r : ring)
		if (r.valid && r.map)
			oldest = std::min(oldest, r.map->gen);
	for (auto it = doubts.begin(); it != doubts.end();)
		it = it->first < oldest ? doubts.erase(it) : std::next(it);
}

void Hub::takeSnapshot(const FrameSlot &slot)
{
	if (snapPending || !slot.map || slot.map->status != Status::InCall)
		return;
	int64_t now = nowMs();
	for (const Tile &t : slot.map->tiles) {
		if (t.stream)
			continue;
		auto c = cams.find(t.key());
		if (c == cams.end() || !c->second.off || now - c->second.offSinceMs < 1500)
			continue;
		auto ls = lastSnapMs.find(t.username);
		if (ls != lastSnapMs.end() && now - ls->second < 60000)
			continue;
		if (doubtful(slot, t.key()))
			continue;
		float x, y, rw, rh;
		if (!tileRect(*slot.map, t, slot.w, slot.h, x, y, rw, rh))
			continue;
		if (!snapTR)
			snapTR = gs_texrender_create(GS_RGBA, GS_ZS_NONE);
		if (!snapStage)
			snapStage = gs_stagesurface_create(AVATAR_W, AVATAR_H, GS_RGBA);
		if (!beginTR(snapTR, AVATAR_W, AVATAR_H))
			return;
		float in = 4.0f * slot.w / (float)std::max(slot.map->clientW, 1);
		drawFit(gs_texrender_get_texture(slot.tr), x + in, y + in, rw - 2 * in, rh - 2 * in, AVATAR_W, AVATAR_H,
			true);
		endTR(snapTR);
		gs_stage_texture(snapStage, gs_texrender_get_texture(snapTR));
		snapUser = t.username;
		snapPending = true;
		lastSnapMs[t.username] = now;
		return;
	}
}

void Hub::finishSnapshot()
{
	if (!snapPending)
		return;
	snapPending = false;
	uint8_t *data = nullptr;
	uint32_t ls = 0;
	if (!gs_stagesurface_map(snapStage, &data, &ls))
		return;
	QImage img((int)AVATAR_W, (int)AVATAR_H, QImage::Format_RGBA8888);
	for (uint32_t y = 0; y < AVATAR_H; y++)
		memcpy(img.scanLine((int)y), data + (size_t)y * ls, AVATAR_W * 4);
	gs_stagesurface_unmap(snapStage);
	for (int y = 0; y < img.height(); y++) { // l'immagine è piena: niente trasparenza
		uchar *line = img.scanLine(y);
		for (int x = 0; x < img.width(); x++)
			line[x * 4 + 3] = 255;
	}
	destroyTex(avatars[snapUser]);
	avatars[snapUser] = textureFrom(img);
	avatarAsked.insert(snapUser);
	QString file = avatarFile(snapUser);
	runOnUi([img, file]() {
		QDir().mkpath(avatarDir());
		img.save(file, "PNG");
	});
}

gs_texture_t *Hub::avatar(const std::string &user)
{
	auto it = avatars.find(user);
	if (it != avatars.end() && it->second)
		return it->second;
	if (!avatarAsked.count(user)) {
		avatarAsked.insert(user);
		QString file = avatarFile(user);
		runOnUi([this, user, file]() {
			QImage img(file);
			if (img.isNull())
				return;
			std::lock_guard<std::mutex> lk(m);
			avatarsIn[user] = img;
		});
	}
	return nullptr;
}

void Hub::freeGraphics()
{
	for (FrameSlot &s : ring) {
		destroyTR(s.tr);
		s = FrameSlot();
	}
	destroyTR(small);
	for (auto &s : stage)
		destroyStage(s);
	staged.fill(false);
	for (auto &sm : stageMap)
		sm.reset();
	sw = sh = 0;
	destroyTR(snapTR);
	destroyStage(snapStage);
	snapPending = false;
	for (auto &a : avatars)
		destroyTex(a.second);
	avatars.clear();
	avatarAsked.clear();
	display = -1;
	doubts.clear();
	refs.clear();
	refsGen = 0;
	lastFrameTime = 0;
}

// ---------------------------------------------------------------------------------------------
// La fonte «Discord (Prime Broadcaster)»

struct Cfg {
	std::string user;
	int kind = 0; // 0 webcam/avatar, 1 condivisione dello schermo
	uint32_t cx = 1280, cy = 720;
	bool cover = true;
	int inset = 4;
	int absentMode = MODE_AVATAR, camoffMode = MODE_AVATAR;
	std::string absentImage, camoffImage, text;
	uint32_t color = 0xFF2B2B2B;
	int slot = 0;      // numero del posto (si vede quando il posto è vuoto)
	int shareAuto = 0; // >0: la condivisione che guardi in Discord (1 = la più grande)

	std::string key() const { return (kind == 1 ? "s:" : "c:") + user; }
};

enum Shown { SHOWN_NONE, SHOWN_LIVE, SHOWN_CAMOFF, SHOWN_ABSENT };

struct DSource {
	obs_source_t *self = nullptr;
	std::mutex m;
	Cfg cfg;
	QImage absentImg, camoffImg; // segnaposto pronti alla misura della fonte (fatti nel thread dell'interfaccia)
	bool imgDirty = false;
	std::string shownName; // nome usato nella scritta
	uint64_t buildSeq = 0;

	// thread grafico
	gs_texture_t *absentTex = nullptr, *camoffTex = nullptr;
	gs_texrender_t *lastGood = nullptr;
	gs_texture_t *bgTex = nullptr; // 1×1 del colore dietro l'avatar
	uint32_t bgColor = 0;
	int64_t lastGoodMs = 0;
	Shown shown = SHOWN_NONE;
	int64_t doubtSinceMs = 0;

	std::atomic<int> state{(int)SourceState::NoUser};
	std::atomic<int64_t> lastRenderMs{0};
};

std::mutex sourcesMutex;
std::set<DSource *> allSources;

QImage buildStyle(int mode, const std::string &imageFile, uint32_t color, const QString &text, uint32_t cx, uint32_t cy,
		  bool big = false)
{
	QImage img((int)cx, (int)cy, QImage::Format_ARGB32_Premultiplied);
	img.fill(Qt::transparent);
	if (mode == MODE_NONE)
		return img;
	QColor bg((int)(color & 0xFF), (int)((color >> 8) & 0xFF), (int)((color >> 16) & 0xFF),
		  (int)((color >> 24) & 0xFF));
	QPainter p(&img);
	p.setRenderHint(QPainter::Antialiasing);
	p.setRenderHint(QPainter::SmoothPixmapTransform);
	if (mode == MODE_IMAGE) {
		QImage pic(QString::fromStdString(imageFile));
		if (!pic.isNull()) {
			double k = std::max(cx / (double)pic.width(), cy / (double)pic.height());
			double w = pic.width() * k, h = pic.height() * k;
			p.drawImage(QRectF((cx - w) / 2.0, (cy - h) / 2.0, w, h), pic);
			return img;
		}
		mode = MODE_TEXT; // immagine non trovata: si scrive il nome
	}
	p.fillRect(img.rect(), bg);
	if (mode == MODE_TEXT || mode == MODE_AVATAR) {
		QFont f;
		f.setBold(true);
		f.setPixelSize(std::max(12, (int)cy / (big ? 2 : 9)));
		p.setFont(f);
		int lum = (bg.red() * 299 + bg.green() * 587 + bg.blue() * 114) / 1000;
		p.setPen(lum > 150 ? QColor(20, 20, 20) : QColor(240, 240, 240));
		p.drawText(img.rect().adjusted((int)cx / 20, 0, -(int)cx / 20, 0), Qt::AlignCenter | Qt::TextWordWrap,
			   text);
	}
	return img;
}

std::string displayNameFor(const std::string &user)
{
	auto snap = tracker::latest();
	for (const Tile &t : snap->tiles)
		if (t.username == user && !t.display.empty())
			return t.display;
	return user;
}

// Rifà i segnaposto (nel thread dell'interfaccia)
void rebuildStyles(DSource *s)
{
	Cfg c;
	uint64_t seq;
	{
		std::lock_guard<std::mutex> lk(s->m);
		c = s->cfg;
		seq = ++s->buildSeq;
	}
	std::string name = c.user.empty() ? std::string() : displayNameFor(c.user);
	QString text = QString::fromStdString(c.text);
	text.replace("{nome}", c.user.empty() ? QString::fromUtf8("Scegli la persona") : QString::fromStdString(name));
	// posto vuoto: solo il suo numero, grande
	bool number = c.user.empty() && c.slot > 0 && !c.shareAuto;
	if (number)
		text = QString::number(c.slot);
	int absentMode = number && c.absentMode != MODE_NONE && c.absentMode != MODE_COLOR ? MODE_TEXT : c.absentMode;
	QImage absent = buildStyle(absentMode, c.absentImage, c.color, text, c.cx, c.cy, number);
	QImage camoff = buildStyle(c.camoffMode, c.camoffImage, c.color, text, c.cx, c.cy);
	std::lock_guard<std::mutex> lk(s->m);
	if (seq != s->buildSeq)
		return;
	s->absentImg = absent;
	s->camoffImg = camoff;
	s->shownName = name;
	s->imgDirty = true;
}

const char *ds_name(void *)
{
	return "Discord (Prime Broadcaster)";
}

void ds_defaults(obs_data_t *st)
{
	obs_data_set_default_string(st, "user", "");
	obs_data_set_default_int(st, "kind", 0);
	obs_data_set_default_int(st, "width", 1280);
	obs_data_set_default_int(st, "height", 720);
	obs_data_set_default_int(st, "fit", 0);
	obs_data_set_default_int(st, "inset", 4);
	obs_data_set_default_int(st, "absent_mode", MODE_AVATAR);
	obs_data_set_default_int(st, "camoff_mode", MODE_AVATAR);
	obs_data_set_default_int(st, "color", 0xFF2B2B2B);
	obs_data_set_default_string(st, "text", "{nome}");
}

void ds_update(void *data, obs_data_t *st)
{
	auto *s = static_cast<DSource *>(data);
	Cfg c;
	c.user = tracker::normalizeUser(obs_data_get_string(st, "user"));
	c.kind = (int)obs_data_get_int(st, "kind");
	c.cx = (uint32_t)std::clamp((int)obs_data_get_int(st, "width"), 64, 3840);
	c.cy = (uint32_t)std::clamp((int)obs_data_get_int(st, "height"), 36, 2160);
	c.cover = obs_data_get_int(st, "fit") == 0;
	c.inset = std::clamp((int)obs_data_get_int(st, "inset"), 0, 60);
	c.absentMode = (int)obs_data_get_int(st, "absent_mode");
	c.camoffMode = (int)obs_data_get_int(st, "camoff_mode");
	c.absentImage = obs_data_get_string(st, "absent_image");
	c.camoffImage = obs_data_get_string(st, "camoff_image");
	c.text = obs_data_get_string(st, "text");
	c.color = (uint32_t)obs_data_get_int(st, "color");
	c.slot = (int)obs_data_get_int(st, "slot");
	c.shareAuto = (int)obs_data_get_int(st, "share_auto");
	if (c.shareAuto > 0) {
		c.kind = 1;
		c.user.clear();
	}
	{
		std::lock_guard<std::mutex> lk(s->m);
		s->cfg = c;
	}
	rebuildStyles(s);
}

void *ds_create(obs_data_t *settings, obs_source_t *source)
{
	auto *s = new DSource();
	s->self = source;
	Hub &h = hub();
	bool needCapture;
	{
		std::lock_guard<std::mutex> lk(h.m);
		needCapture = h.count++ == 0 && !h.capture;
	}
	if (needCapture) {
		// la cattura si crea fuori dal lucchetto (può chiedere la scheda video)
		auto snap = tracker::latest();
		std::string ws = snap->windowSetting.empty() ? "Discord:Chrome_WidgetWin_1:Discord.exe"
							     : snap->windowSetting;
		obs_data_t *st = obs_data_create();
		obs_data_set_string(st, "window", ws.c_str());
		obs_data_set_int(st, "method",
				 2); // Windows 10+ (l'unico che vede Discord, disegnato dalla scheda video)
		obs_data_set_int(st, "priority", 2); // se cambia il titolo: stessa finestra dello stesso programma
		obs_data_set_bool(st, "cursor", false);
		obs_data_set_bool(st, "client_area", true);
		obs_data_set_bool(st, "force_sdr", true);
		obs_data_set_bool(st, "capture_audio", false);
		obs_source_t *cap =
			obs_source_create_private("window_capture", "Discord (cattura di Prime Broadcaster)", st);
		obs_data_release(st);
		{
			std::lock_guard<std::mutex> lk(h.m);
			if (!h.capture) {
				h.capture = cap;
				h.windowSetting = ws;
				cap = nullptr;
			}
		}
		if (cap)
			obs_source_release(cap);
	}
	{
		std::lock_guard<std::mutex> lk(sourcesMutex);
		allSources.insert(s);
	}
	tracker::retain();
	ds_update(s, settings);
	return s;
}

void ds_destroy(void *data)
{
	auto *s = static_cast<DSource *>(data);
	{
		std::lock_guard<std::mutex> lk(sourcesMutex);
		allSources.erase(s);
	}
	tracker::release();
	obs_enter_graphics();
	destroyTex(s->absentTex);
	destroyTex(s->camoffTex);
	destroyTR(s->lastGood);
	destroyTex(s->bgTex);
	Hub &h = hub();
	obs_source_t *release = nullptr;
	{
		std::lock_guard<std::mutex> lk(h.m);
		if (--h.count <= 0) {
			h.count = 0;
			release = h.capture;
			h.capture = nullptr;
			h.windowSetting.clear();
		}
	}
	if (release)
		h.freeGraphics();
	obs_leave_graphics();
	if (release)
		obs_source_release(release);
	delete s;
}

uint32_t ds_width(void *data)
{
	auto *s = static_cast<DSource *>(data);
	std::lock_guard<std::mutex> lk(s->m);
	return s->cfg.cx;
}

uint32_t ds_height(void *data)
{
	auto *s = static_cast<DSource *>(data);
	std::lock_guard<std::mutex> lk(s->m);
	return s->cfg.cy;
}

void ds_enum_active(void *data, obs_source_enum_proc_t cb, void *param)
{
	auto *s = static_cast<DSource *>(data);
	// Si tiene un riferimento mentre OBS la usa: questo elenco lo chiede anche il thread dell'audio, e
	// chiudendo OBS la cattura poteva sparire a metà (crash in audio_callback alla chiusura)
	obs_source_t *cap = nullptr;
	{
		std::lock_guard<std::mutex> lk(hub().m);
		if (hub().capture)
			cap = obs_source_get_ref(hub().capture);
	}
	if (cap) {
		cb(s->self, cap, param);
		obs_source_release(cap);
	}
}

void ds_tick(void *data, float)
{
	auto *s = static_cast<DSource *>(data);
	std::string user, shown;
	{
		std::lock_guard<std::mutex> lk(s->m);
		user = s->cfg.user;
		shown = s->shownName;
	}
	// il nome della persona nella scritta segue il nome visualizzato in Discord
	if (!user.empty() && displayNameFor(user) != shown) {
		{
			std::lock_guard<std::mutex> lk(s->m);
			s->shownName = displayNameFor(user); // una volta sola, poi si rifà la scritta
		}
		obs_source_t *ref = obs_source_get_ref(s->self);
		if (ref)
			runOnUi([ref]() {
				if (auto *ds = static_cast<DSource *>(obs_obj_get_data(ref)))
					rebuildStyles(ds);
				obs_source_release(ref);
			});
	}
}

void drawStyle(DSource *s, Shown which, const Cfg &c)
{
	int mode = which == SHOWN_CAMOFF ? c.camoffMode : c.absentMode;
	if (which == SHOWN_ABSENT && mode == MODE_AVATAR && !c.user.empty()) {
		// ultima immagine del suo avatar vista in chiamata (salvata sul PC)
		if (gs_texture_t *a = hub().avatar(c.user)) {
			drawFit(a, 0.0f, 0.0f, (float)gs_texture_get_width(a), (float)gs_texture_get_height(a), c.cx,
				c.cy, c.cover);
			return;
		}
	}
	gs_texture_t *tex = which == SHOWN_CAMOFF ? s->camoffTex : s->absentTex;
	if (tex)
		drawSub(tex, 0.0f, 0.0f, 1.0f, 1.0f, 0, 0, gs_texture_get_width(tex), gs_texture_get_height(tex));
}

void ds_render(void *data, gs_effect_t *)
{
	auto *s = static_cast<DSource *>(data);
	Hub &h = hub();
	h.frame();
	int64_t now = nowMs();
	s->lastRenderMs = now;

	Cfg c;
	{
		std::lock_guard<std::mutex> lk(s->m);
		c = s->cfg;
		if (s->imgDirty) {
			s->imgDirty = false;
			destroyTex(s->absentTex);
			destroyTex(s->camoffTex);
			s->absentTex = textureFrom(s->absentImg);
			s->camoffTex = textureFrom(s->camoffImg);
		}
	}

	// cosa c'è nel fotogramma da mostrare
	SourceState st = SourceState::Live;
	const Tile *tile = nullptr;
	const FrameSlot *slot = h.display >= 0 ? &h.ring[h.display] : nullptr;
	float rx = 0, ry = 0, rw = 0, rh = 0;
	if (c.shareAuto > 0 && slot && slot->valid && slot->map) {
		// la condivisione che stai guardando in Discord (la n-esima per grandezza)
		auto shares = shownShares(*slot->map);
		if ((size_t)c.shareAuto <= shares.size())
			c.user = shares[(size_t)c.shareAuto - 1].user;
	}
	if (c.user.empty() && c.shareAuto > 0) {
		st = SourceState::Absent;
	} else if (c.user.empty()) {
		st = SourceState::NoUser;
	} else if (!slot || !slot->valid || !slot->map ||
		   (slot->map->status != Status::InCall && slot->map->status != Status::NoCall)) {
		st = SourceState::NoDiscord;
	} else if (!(tile = slot->map->find(c.key())) ||
		   !Hub::tileRect(*slot->map, *tile, slot->w, slot->h, rx, ry, rw, rh)) {
		st = SourceState::Absent;
	} else if (h.doubtful(*slot, c.key())) {
		st = SourceState::Waiting;
	} else if (c.kind == 0) {
		auto cam = h.cams.find(c.key());
		if (cam != h.cams.end() && cam->second.off)
			st = SourceState::CamOff;
	}
	s->state = (int)st;

	if (st != SourceState::Waiting)
		s->doubtSinceMs = 0;
	bool live = st == SourceState::Live || (st == SourceState::CamOff && c.camoffMode == MODE_AVATAR);
	if (live) {
		if (!s->lastGood)
			s->lastGood = gs_texrender_create(GS_RGBA, GS_ZS_NONE);
		float in = c.inset * slot->w / (float)std::max(slot->map->clientW, 1);
		auto cam = h.cams.find(c.key());
		bool avatar = st == SourceState::CamOff && cam != h.cams.end();
		if (avatar) {
			// colore dello sfondo dell'avatar (per allungarlo su tutto il posto)
			const Rgb &b = cam->second.bg;
			uint32_t col = 0xFF000000u | ((uint32_t)b.r << 16) | ((uint32_t)b.g << 8) | (uint32_t)b.b;
			if (!s->bgTex || s->bgColor != col) {
				QImage px(1, 1, QImage::Format_ARGB32);
				px.setPixel(0, 0, col);
				destroyTex(s->bgTex);
				s->bgTex = textureFrom(px);
				s->bgColor = col;
			}
		}
		if (beginTR(s->lastGood, c.cx, c.cy)) {
			if (avatar && s->bgTex) {
				// webcam spenta: l'avatar intero, mai tagliato, sullo sfondo del suo colore che riempie il
				// posto (dal riquadro si prende solo il quadrato al centro, tutto sfondo pieno attorno al tondo)
				drawSub(s->bgTex, 0.0f, 0.0f, (float)c.cx, (float)c.cy, 0, 0, 1, 1);
				// tutto il riquadro intero (mai tagliato), tolti solo ai lati gli angoli arrotondati
				float scale = slot->w / (float)std::max(slot->map->clientW, 1);
				float cr = std::min(12.0f * scale, rw * 0.1f);
				float iw = rw - 2 * in - 2 * cr, ih = rh - 2 * in;
				drawFit(gs_texrender_get_texture(slot->tr), rx + in + cr, ry + in, iw, ih, c.cx, c.cy, false);
			} else {
				drawFit(gs_texrender_get_texture(slot->tr), rx + in, ry + in, rw - 2 * in, rh - 2 * in,
					c.cx, c.cy, c.cover);
			}
			endTR(s->lastGood);
			s->lastGoodMs = now;
			s->shown = SHOWN_LIVE;
		}
	} else if (st == SourceState::Waiting) {
		if (!s->doubtSinceMs)
			s->doubtSinceMs = now;
		if (now - s->doubtSinceMs > HOLD_MS)
			s->shown = SHOWN_ABSENT; // troppo a lungo nel dubbio: segnaposto
	} else if (st == SourceState::CamOff) {
		s->shown = SHOWN_CAMOFF;
	} else {
		s->shown = SHOWN_ABSENT;
	}

	if (s->shown == SHOWN_LIVE && s->lastGood) {
		gs_texture_t *tex = gs_texrender_get_texture(s->lastGood);
		if (tex)
			drawSub(tex, 0.0f, 0.0f, 1.0f, 1.0f, 0, 0, c.cx, c.cy);
	} else if (s->shown == SHOWN_CAMOFF) {
		drawStyle(s, SHOWN_CAMOFF, c);
	} else {
		drawStyle(s, SHOWN_ABSENT, c);
	}
}

// --- proprietà ---

bool modeChanged(obs_properties_t *props, obs_property_t *, obs_data_t *st)
{
	int a = (int)obs_data_get_int(st, "absent_mode"), c = (int)obs_data_get_int(st, "camoff_mode");
	obs_property_set_visible(obs_properties_get(props, "absent_image"), a == MODE_IMAGE);
	obs_property_set_visible(obs_properties_get(props, "camoff_image"), c == MODE_IMAGE);
	bool kind0 = obs_data_get_int(st, "kind") == 0;
	obs_property_set_visible(obs_properties_get(props, "camoff_mode"), kind0);
	if (!kind0)
		obs_property_set_visible(obs_properties_get(props, "camoff_image"), false);
	return true;
}

void addModes(obs_property_t *p, bool absent)
{
	obs_property_list_add_int(
		p, absent ? "Avatar di Discord (l'ultimo visto in chiamata)" : "Avatar di Discord (come in chiamata)",
		MODE_AVATAR);
	obs_property_list_add_int(p, "Immagine mia", MODE_IMAGE);
	obs_property_list_add_int(p, "Sfondo colorato", MODE_COLOR);
	obs_property_list_add_int(p, "Scritta su sfondo", MODE_TEXT);
	obs_property_list_add_int(p, "Niente (trasparente)", MODE_NONE);
}

bool openPanelClicked(obs_properties_t *, obs_property_t *, void *)
{
	runOnUi([]() { openPanel(nullptr); });
	return false;
}

obs_properties_t *ds_properties(void *data)
{
	auto *s = static_cast<DSource *>(data);
	obs_properties_t *props = obs_properties_create();

	obs_property_t *kind =
		obs_properties_add_list(props, "kind", "Cosa mostrare", OBS_COMBO_TYPE_LIST, OBS_COMBO_FORMAT_INT);
	obs_property_list_add_int(kind, "Webcam (o avatar) della persona", 0);
	obs_property_list_add_int(kind, "Condivisione dello schermo della persona", 1);
	obs_property_set_modified_callback(kind, modeChanged);

	obs_property_t *user = obs_properties_add_list(props, "user", "Persona (username Discord)",
						       OBS_COMBO_TYPE_EDITABLE, OBS_COMBO_FORMAT_STRING);
	std::string current;
	if (s) {
		std::lock_guard<std::mutex> lk(s->m);
		current = s->cfg.user;
	}
	bool listed = current.empty();
	auto snap = tracker::latest();
	std::set<std::string> seen;
	for (const Tile &t : snap->tiles) {
		if (!seen.insert(t.username).second)
			continue;
		std::string label = t.display.empty() ? t.username : t.display + " (" + t.username + ")";
		obs_property_list_add_string(user, label.c_str(), t.username.c_str());
		if (t.username == current)
			listed = true;
	}
	if (!listed)
		obs_property_list_add_string(user, current.c_str(), current.c_str());
	obs_property_set_long_description(
		user,
		"Scegli dall'elenco di chi è in chiamata adesso, oppure scrivi lo username Discord prima che entri.");

	obs_properties_add_int(props, "width", "Larghezza della fonte", 64, 3840, 1);
	obs_properties_add_int(props, "height", "Altezza della fonte", 36, 2160, 1);
	obs_property_t *fit = obs_properties_add_list(props, "fit", "Come riempire la fonte", OBS_COMBO_TYPE_LIST,
						      OBS_COMBO_FORMAT_INT);
	obs_property_list_add_int(fit, "Riempi tutto (taglia un po' i bordi)", 0);
	obs_property_list_add_int(fit, "Intera (con bande trasparenti)", 1);
	obs_properties_add_int_slider(props, "inset", "Ritaglio del bordo del riquadro (bordo verde di chi parla)", 0,
				      40, 1);

	obs_property_t *cm = obs_properties_add_list(props, "camoff_mode", "Se ha la webcam spenta",
						     OBS_COMBO_TYPE_LIST, OBS_COMBO_FORMAT_INT);
	addModes(cm, false);
	obs_property_set_modified_callback(cm, modeChanged);
	obs_properties_add_path(props, "camoff_image", "Immagine (webcam spenta)", OBS_PATH_FILE,
				"Immagini (*.png *.jpg *.jpeg *.bmp *.gif *.webp)", nullptr);

	obs_property_t *am = obs_properties_add_list(props, "absent_mode", "Se non è in chiamata (o nel dubbio)",
						     OBS_COMBO_TYPE_LIST, OBS_COMBO_FORMAT_INT);
	addModes(am, true);
	obs_property_set_modified_callback(am, modeChanged);
	obs_properties_add_path(props, "absent_image", "Immagine (non in chiamata)", OBS_PATH_FILE,
				"Immagini (*.png *.jpg *.jpeg *.bmp *.gif *.webp)", nullptr);

	obs_properties_add_color_alpha(props, "color", "Colore dello sfondo");
	obs_properties_add_text(props, "text", "Scritta ({nome} = nome della persona)", OBS_TEXT_DEFAULT);

	if (s) {
		QString st = stateText((SourceState)s->state.load());
		obs_property_t *info = obs_properties_add_text(props, "state", st.toUtf8().constData(), OBS_TEXT_INFO);
		obs_property_text_set_info_word_wrap(info, true);
	}
	obs_properties_add_button(props, "panel", "Apri il pannello Discord", openPanelClicked);
	return props;
}

} // namespace

// ---------------------------------------------------------------------------------------------

SourceState sourceState(obs_source_t *src)
{
	if (!src || std::string(obs_source_get_id(src)) != SOURCE_ID)
		return SourceState::NoUser;
	auto *s = static_cast<DSource *>(obs_obj_get_data(src));
	if (!s)
		return SourceState::NoUser;
	if (nowMs() - s->lastRenderMs.load() > 1500)
		return SourceState::Hidden;
	return (SourceState)s->state.load();
}

QString stateText(SourceState st)
{
	switch (st) {
	case SourceState::NoUser:
		return QString::fromUtf8("Nessuna persona scelta");
	case SourceState::Live:
		return QString::fromUtf8("In onda");
	case SourceState::CamOff:
		return QString::fromUtf8("Webcam spenta");
	case SourceState::Absent:
		return QString::fromUtf8("Non è in chiamata");
	case SourceState::Waiting:
		return QString::fromUtf8("Griglia in movimento: in attesa di conferma");
	case SourceState::NoDiscord:
		return QString::fromUtf8("Discord non visibile (chiuso o ridotto a icona)");
	case SourceState::Hidden:
		return QString::fromUtf8("Non è in una scena visibile");
	}
	return QString();
}

bool safetyDelay()
{
	return g_delay.load();
}

void setSafetyDelay(bool on)
{
	g_delay = on;
	QJsonObject cfg = loadConfig();
	cfg["delay"] = on;
	saveConfig(cfg);
}

void readNow()
{
	tracker::requestRead();
}

void registerSource()
{
	QJsonObject cfg = loadConfig();
	g_delay = cfg.value("delay").toBool(true);

	struct obs_source_info info = {};
	info.id = SOURCE_ID;
	info.type = OBS_SOURCE_TYPE_INPUT;
	info.output_flags = OBS_SOURCE_VIDEO | OBS_SOURCE_CUSTOM_DRAW | OBS_SOURCE_SRGB;
	info.icon_type = OBS_ICON_TYPE_WINDOW_CAPTURE;
	info.get_name = ds_name;
	info.create = ds_create;
	info.destroy = ds_destroy;
	info.update = ds_update;
	info.get_defaults = ds_defaults;
	info.get_properties = ds_properties;
	info.get_width = ds_width;
	info.get_height = ds_height;
	info.video_render = ds_render;
	info.video_tick = ds_tick;
	info.enum_active_sources = ds_enum_active;
	obs_register_source(&info);
}

void shutdown()
{
	tracker::stop();
}

} // namespace discord
