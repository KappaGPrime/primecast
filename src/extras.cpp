#include "extras.hpp"

#include <obs-frontend-api.h>
#include <obs-module.h>
#include <util/platform.h>

#include <QDateTime>
#include <QJsonArray>
#include <QString>
#include <QStringList>

#include <algorithm>
#include <cstring>
#include <vector>

#ifdef _WIN32
#include <windows.h>
#include <dxgi.h>
#include <pdh.h>
#include <pdhmsg.h>
#endif

namespace {
const char *PAUSE_SCENE = "Torno subito (Prime Broadcaster)";
const char *BACKUP_SOURCE = "Telefono (webcam di riserva)";

bool emergencyActive = false;
QString previousScene;
QStringList mutedByUs;

bool backupActive = false;

obs_source_t *getScene(const char *name)
{
	obs_source_t *s = obs_get_source_by_name(name);
	if (s && !obs_source_is_scene(s)) {
		obs_source_release(s);
		return nullptr;
	}
	return s;
}

// scena «Torno subito»: sfondo scuro e scritta grande; si crea la prima volta, poi la si può personalizzare
obs_source_t *pauseScene()
{
	if (obs_source_t *s = getScene(PAUSE_SCENE))
		return s;
	obs_scene_t *scene = obs_scene_create(PAUSE_SCENE);
	obs_video_info ovi;
	obs_get_video_info(&ovi);
	obs_data_t *c = obs_data_create();
	obs_data_set_int(c, "color", 0xFF140F0B);
	obs_data_set_int(c, "width", ovi.base_width);
	obs_data_set_int(c, "height", ovi.base_height);
	obs_source_t *bg = obs_source_create("color_source_v3", "Sfondo torno subito", c, nullptr);
	obs_scene_add(scene, bg);
	obs_source_release(bg);
	obs_data_release(c);
	obs_data_t *t = obs_data_create();
	obs_data_set_string(t, "text", "Torno subito");
	obs_data_t *font = obs_data_create();
	obs_data_set_string(font, "face", "Arial");
	obs_data_set_int(font, "size", (int)(ovi.base_height / 7));
	obs_data_set_int(font, "flags", 1);
	obs_data_set_obj(t, "font", font);
	obs_data_set_int(t, "color", 0xFF3DC8FF); // giallo (ABGR)
	obs_source_t *txt = obs_source_create("text_gdiplus_v3", "Scritta torno subito", t, nullptr);
	obs_sceneitem_t *it = obs_scene_add(scene, txt);
	if (it) {
		vec2 pos;
		pos.x = ovi.base_width / 2.0f;
		pos.y = ovi.base_height / 2.0f;
		obs_sceneitem_set_alignment(it, 0); // centro
		obs_sceneitem_set_pos(it, &pos);
	}
	obs_source_release(txt);
	obs_data_release(font);
	obs_data_release(t);
	obs_source_t *src = obs_source_get_ref(obs_scene_get_source(scene));
	obs_scene_release(scene);
	return src;
}

// Mette in onda una scena anche in modalità studio (lì «scena corrente» cambierebbe solo l'anteprima)
void putOnAir(obs_source_t *scene)
{
	if (obs_frontend_preview_program_mode_active()) {
		obs_frontend_set_current_preview_scene(scene);
		obs_frontend_preview_program_trigger_transition();
	} else {
		obs_frontend_set_current_scene(scene);
	}
}
} // namespace

// MUTO: il microfono principale è quello delle impostazioni audio di OBS (Mic/Aux), altrimenti
// il primo microfono nella scena in onda. Tocca solo lui: video e altro audio restano come sono.
QString extras::mainMic()
{
	for (int ch = 1; ch <= 6; ch++) {
		obs_source_t *s = obs_get_output_source(ch);
		if (!s)
			continue;
		const char *id = obs_source_get_id(s);
		bool mic = strcmp(id, "wasapi_input_capture") == 0 || strcmp(id, "coreaudio_input_capture") == 0 ||
			   strcmp(id, "pulse_input_capture") == 0;
		QString name = QString::fromUtf8(obs_source_get_name(s));
		obs_source_release(s);
		if (mic)
			return name;
	}
	QString found;
	obs_source_t *cur = obs_frontend_get_current_scene();
	if (cur) {
		obs_scene_enum_items(
			obs_scene_from_source(cur),
			[](obs_scene_t *, obs_sceneitem_t *item, void *param) {
				auto *out = static_cast<QString *>(param);
				obs_source_t *s = obs_sceneitem_get_source(item);
				const char *id = obs_source_get_id(s);
				if (out->isEmpty() && obs_sceneitem_visible(item) &&
				    (strcmp(id, "wasapi_input_capture") == 0 || strcmp(id, "coreaudio_input_capture") == 0 ||
				     strcmp(id, "pulse_input_capture") == 0))
					*out = QString::fromUtf8(obs_source_get_name(s));
				return true;
			},
			&found);
		obs_source_release(cur);
	}
	return found;
}

void extras::muteMainMic(bool muted)
{
	QString n = mainMic();
	if (n.isEmpty())
		return;
	if (obs_source_t *s = obs_get_source_by_name(n.toUtf8().constData())) {
		obs_source_set_muted(s, muted);
		obs_source_release(s);
	}
}

bool extras::emergencyOn()
{
	return emergencyActive;
}

// Pausa: scena «Torno subito» e silenzio su tutto quello che potrebbe andare in onda (microfoni,
// audio del desktop, giochi, video, avvisi), tranne l'audio messo apposta nella scena di pausa.
// Alla ripresa si riaccende solo ciò che la pausa ha spento ed è ancora spento, e si torna alla
// scena di prima solo se è ancora in onda «Torno subito» (se il regista ha cambiato scena, si rispetta).
void extras::emergency(bool on)
{
	if (on == emergencyActive)
		return;
	if (on) {
		obs_source_t *cur = obs_frontend_get_current_scene();
		previousScene = cur ? QString::fromUtf8(obs_source_get_name(cur)) : QString();
		obs_source_release(cur);
		obs_source_t *ps = pauseScene();
		// l'audio messo nella scena di pausa (es. musica d'attesa) resta acceso
		QStringList keep;
		obs_scene_enum_items(
			obs_scene_from_source(ps),
			[](obs_scene_t *, obs_sceneitem_t *item, void *param) {
				static_cast<QStringList *>(param)->append(
					QString::fromUtf8(obs_source_get_name(obs_sceneitem_get_source(item))));
				return true;
			},
			&keep);
		putOnAir(ps);
		obs_source_release(ps);
		mutedByUs.clear();
		struct Ctx {
			QStringList *keep;
		} ctx{&keep};
		obs_enum_sources(
			[](void *param, obs_source_t *s) {
				auto *c = static_cast<Ctx *>(param);
				const QString name = QString::fromUtf8(obs_source_get_name(s));
				bool hasAudio = (obs_source_get_output_flags(s) & OBS_SOURCE_AUDIO) != 0;
				if (hasAudio && !obs_source_muted(s) && !c->keep->contains(name)) {
					obs_source_set_muted(s, true);
					mutedByUs << name;
				}
				return true;
			},
			&ctx);
	} else {
		for (const QString &n : mutedByUs)
			if (obs_source_t *s = obs_get_source_by_name(n.toUtf8().constData())) {
				if (obs_source_muted(s)) // se qualcuno l'ha già riacceso a mano, non lo si tocca
					obs_source_set_muted(s, false);
				obs_source_release(s);
			}
		mutedByUs.clear();
		obs_source_t *cur = obs_frontend_get_current_scene();
		bool stillPaused = cur && strcmp(obs_source_get_name(cur), PAUSE_SCENE) == 0;
		obs_source_release(cur);
		if (stillPaused)
			if (obs_source_t *s = getScene(previousScene.toUtf8().constData())) {
				putOnAir(s);
				obs_source_release(s);
			}
	}
	emergencyActive = on;
}

bool extras::backupCamOn()
{
	return backupActive;
}

bool extras::webcamDown()
{
	bool down = false;
	obs_enum_sources(
		[](void *p, obs_source_t *s) {
			if (strcmp(obs_source_get_id(s), "dshow_input") == 0 && obs_source_showing(s) &&
			    obs_source_get_width(s) == 0)
				*static_cast<bool *>(p) = true;
			return true;
		},
		&down);
	return down;
}

void extras::backupCam(bool on)
{
	if (on == backupActive)
		return;
	obs_frontend_source_list scenes = {};
	obs_frontend_get_scenes(&scenes);
	obs_source_t *phone = nullptr;
	if (on) {
		phone = obs_get_source_by_name(BACKUP_SOURCE);
		if (!phone)
			phone = obs_source_create("prime_broadcaster_phone", BACKUP_SOURCE, nullptr, nullptr);
	}
	for (size_t i = 0; i < scenes.sources.num; i++) {
		obs_scene_t *scene = obs_scene_from_source(scenes.sources.array[i]);
		struct Ctx {
			obs_scene_t *scene;
			obs_source_t *phone;
			bool on;
			std::vector<obs_sceneitem_t *> cams;
			std::vector<obs_sceneitem_t *> phones;
		} ctx{scene, phone, on, {}, {}};
		obs_scene_enum_items(
			scene,
			[](obs_scene_t *, obs_sceneitem_t *it, void *p) {
				auto *c = static_cast<Ctx *>(p);
				obs_source_t *s = obs_sceneitem_get_source(it);
				if (strcmp(obs_source_get_id(s), "dshow_input") == 0)
					c->cams.push_back(it);
				if (strcmp(obs_source_get_name(s), BACKUP_SOURCE) == 0)
					c->phones.push_back(it);
				return true;
			},
			&ctx);
		if (on) {
			for (obs_sceneitem_t *cam : ctx.cams) {
				if (!obs_sceneitem_visible(cam))
					continue;
				// il telefono prende posto, misura e ritaglio della webcam
				obs_sceneitem_t *ph = obs_scene_add(scene, phone);
				obs_transform_info info;
				obs_sceneitem_get_info2(cam, &info);
				obs_sceneitem_crop crop;
				obs_sceneitem_get_crop(cam, &crop);
				if (info.bounds_type == OBS_BOUNDS_NONE) {
					obs_source_t *cs = obs_sceneitem_get_source(cam);
					info.bounds_type = OBS_BOUNDS_SCALE_INNER;
					info.bounds.x = obs_source_get_width(cs) * info.scale.x;
					info.bounds.y = obs_source_get_height(cs) * info.scale.y;
					if (info.bounds.x <= 0 || info.bounds.y <= 0) { // webcam già spenta: misura della tela
						obs_video_info ovi;
						obs_get_video_info(&ovi);
						info.bounds.x = ovi.base_width / 3.0f;
						info.bounds.y = ovi.base_height / 3.0f;
					}
					info.scale.x = info.scale.y = 1.0f;
				}
				obs_sceneitem_set_info2(ph, &info);
				obs_sceneitem_set_crop(ph, &crop);
				obs_sceneitem_set_order_position(ph, obs_sceneitem_get_order_position(cam) + 1);
				obs_sceneitem_set_visible(cam, false);
			}
		} else {
			for (obs_sceneitem_t *ph : ctx.phones)
				obs_sceneitem_remove(ph);
			if (!ctx.phones.empty())
				for (obs_sceneitem_t *cam : ctx.cams)
					obs_sceneitem_set_visible(cam, true);
		}
	}
	obs_frontend_source_list_free(&scenes);
	obs_source_release(phone);
	backupActive = on;
}

// ---- stato del PC ---------------------------------------------------------------------------

#ifdef _WIN32
namespace {
typedef int (*nvmlInit_t)();
typedef int (*nvmlGetHandle_t)(unsigned int, void **);
typedef int (*nvmlGetTemp_t)(void *, int, unsigned int *);
struct NvUtil {
	unsigned int gpu, memory;
};
typedef int (*nvmlGetUtil_t)(void *, NvUtil *);
struct Nvml {
	bool ok = false;
	void *dev = nullptr;
	nvmlGetTemp_t temp = nullptr;
	nvmlGetUtil_t util = nullptr;
	Nvml()
	{
		HMODULE h = LoadLibraryA("nvml.dll"); // c'è con i driver NVIDIA
		if (!h)
			return;
		auto init = (nvmlInit_t)GetProcAddress(h, "nvmlInit_v2");
		auto get = (nvmlGetHandle_t)GetProcAddress(h, "nvmlDeviceGetHandleByIndex_v2");
		temp = (nvmlGetTemp_t)GetProcAddress(h, "nvmlDeviceGetTemperature");
		util = (nvmlGetUtil_t)GetProcAddress(h, "nvmlDeviceGetUtilizationRates");
		ok = init && get && temp && util && init() == 0 && get(0, &dev) == 0;
	}
};

// Scheda video di qualsiasi marca (AMD, Intel, NVIDIA senza nvml): temperatura chiesta a Windows come fa
// Gestione attività (D3DKMT, driver WDDM 2.4 e successivi) e uso letto dai contatori «GPU Engine».
typedef UINT D3DKMT_HANDLE_PB;
struct OpenFromLuid {
	LUID luid;
	D3DKMT_HANDLE_PB h;
};
struct QueryInfo {
	D3DKMT_HANDLE_PB h;
	UINT type;
	void *data;
	UINT size;
};
struct AdapterPerf {
	UINT32 index;
	ULONGLONG memFreq, maxMemFreq, maxMemFreqOc, memBandwidth, pcieBandwidth;
	ULONG fanRpm, power, temperature; // temperatura in decimi di grado
	UCHAR powerOverride;
};
typedef LONG(APIENTRY *OpenFromLuid_t)(OpenFromLuid *);
typedef LONG(APIENTRY *QueryInfo_t)(const QueryInfo *);
struct WinGpu {
	bool ok = false;
	D3DKMT_HANDLE_PB h = 0;
	QueryInfo_t query = nullptr;
	PDH_HQUERY pdh = nullptr;
	PDH_HCOUNTER counter = nullptr;
	QString luidTag; // «luid_0x00000000_0x0000XXXX» nei nomi dei contatori
	WinGpu()
	{
		HMODULE g = LoadLibraryA("gdi32.dll");
		auto open = g ? (OpenFromLuid_t)GetProcAddress(g, "D3DKMTOpenAdapterFromLuid") : nullptr;
		query = g ? (QueryInfo_t)GetProcAddress(g, "D3DKMTQueryAdapterInfo") : nullptr;
		// la scheda con più memoria dedicata (quella che usa OBS per i giochi)
		IDXGIFactory1 *f = nullptr;
		LUID best{};
		SIZE_T bestMem = 0;
		if (SUCCEEDED(CreateDXGIFactory1(__uuidof(IDXGIFactory1), (void **)&f))) {
			IDXGIAdapter1 *a = nullptr;
			for (UINT i = 0; f->EnumAdapters1(i, &a) != DXGI_ERROR_NOT_FOUND; i++) {
				DXGI_ADAPTER_DESC1 d{};
				if (SUCCEEDED(a->GetDesc1(&d)) && !(d.Flags & DXGI_ADAPTER_FLAG_SOFTWARE) && d.DedicatedVideoMemory > bestMem) {
					bestMem = d.DedicatedVideoMemory;
					best = d.AdapterLuid;
				}
				a->Release();
			}
			f->Release();
		}
		if (!bestMem)
			return;
		luidTag = QString::asprintf("luid_0x%08X_0x%08X", (unsigned)best.HighPart, (unsigned)best.LowPart).toLower();
		if (open && query) {
			OpenFromLuid o{best, 0};
			if (open(&o) == 0)
				h = o.h;
		}
		if (PdhOpenQueryW(nullptr, 0, &pdh) == ERROR_SUCCESS &&
		    PdhAddEnglishCounterW(pdh, L"\\GPU Engine(*engtype_3D)\\Utilization Percentage", 0, &counter) == ERROR_SUCCESS)
			PdhCollectQueryData(pdh); // la prima lettura serve solo da partenza
		ok = true;
	}
	int temperature()
	{
		if (!h || !query)
			return -1;
		AdapterPerf p{};
		QueryInfo q{h, 62 /* KMTQAITYPE_ADAPTERPERFDATA */, &p, sizeof(p)};
		if (query(&q) != 0 || p.temperature == 0)
			return -1;
		return (int)(p.temperature / 10);
	}
	int usage()
	{
		if (!pdh || !counter || PdhCollectQueryData(pdh) != ERROR_SUCCESS)
			return -1;
		DWORD size = 0, count = 0;
		if (PdhGetFormattedCounterArrayW(counter, PDH_FMT_DOUBLE, &size, &count, nullptr) != PDH_MORE_DATA)
			return -1;
		std::vector<unsigned char> buf(size);
		auto *items = (PDH_FMT_COUNTERVALUE_ITEM_W *)buf.data();
		if (PdhGetFormattedCounterArrayW(counter, PDH_FMT_DOUBLE, &size, &count, items) != ERROR_SUCCESS)
			return -1;
		double total = 0;
		for (DWORD i = 0; i < count; i++)
			if (QString::fromWCharArray(items[i].szName).toLower().contains(luidTag))
				total += items[i].FmtValue.doubleValue;
		return (int)std::min(100.0, total + 0.5);
	}
};
} // namespace
#endif

QJsonObject extras::pcStatus()
{
	static os_cpu_usage_info_t *cpu = os_cpu_usage_info_start();
	QJsonObject o;
	o["cpu"] = cpu ? os_cpu_usage_info_query(cpu) : -1.0;
	o["obs_ram_mb"] = (double)(os_get_proc_resident_size() / (1024 * 1024));
#ifdef _WIN32
	MEMORYSTATUSEX m{};
	m.dwLength = sizeof(m);
	if (GlobalMemoryStatusEx(&m))
		o["ram_percent"] = (int)m.dwMemoryLoad;
	static Nvml nv;
	if (nv.ok) {
		unsigned int t = 0;
		NvUtil u{};
		if (nv.temp(nv.dev, 0, &t) == 0)
			o["gpu_temp"] = (int)t;
		if (nv.util(nv.dev, &u) == 0)
			o["gpu_use"] = (int)u.gpu;
	}
	static WinGpu wg;
	if (wg.ok) {
		if (!o.contains("gpu_temp")) {
			int t = wg.temperature();
			if (t > 0)
				o["gpu_temp"] = t;
		}
		if (!o.contains("gpu_use")) {
			int u = wg.usage();
			if (u >= 0)
				o["gpu_use"] = u;
		}
	}
#endif
	o["fps"] = obs_get_active_fps();
	o["render_ms"] = (double)obs_get_average_frame_time_ns() / 1000000.0; // tempo medio per disegnare un fotogramma
	o["render_lagged"] = (int)obs_get_lagged_frames();
	o["render_total"] = (int)obs_get_total_frames();
	video_t *v = obs_get_video();
	o["encoder_skipped"] = (int)video_output_get_skipped_frames(v);
	o["encoder_total"] = (int)video_output_get_total_frames(v);
	if (obs_output_t *out = obs_frontend_get_streaming_output()) {
		o["stream_dropped"] = obs_output_get_frames_dropped(out);
		o["stream_total"] = obs_output_get_total_frames(out);
		// velocità di invio: differenza dei byte mandati dall'ultima lettura
		static uint64_t lastBytes = 0, lastNs = 0;
		uint64_t bytes = obs_output_get_total_bytes(out), now = os_gettime_ns();
		if (obs_output_active(out)) {
			o["stream_mb"] = (double)bytes / 1048576.0;
			if (lastNs && bytes >= lastBytes && now > lastNs)
				o["stream_kbps"] = (int)((bytes - lastBytes) * 8.0 / ((now - lastNs) / 1e9) / 1000.0);
		}
		lastBytes = bytes;
		lastNs = now;
		obs_output_release(out);
	}
	o["stream_reconnecting"] = obs_frontend_streaming_active() && [] {
		obs_output_t *out = obs_frontend_get_streaming_output();
		bool r = out && obs_output_reconnecting(out);
		obs_output_release(out);
		return r;
	}();
	// Registrazione, come nella tabella delle Statistiche di OBS
	o["recording"] = obs_frontend_recording_active();
	int recKbps = 0;
	if (obs_output_t *rec = obs_frontend_get_recording_output()) {
		static uint64_t lastRec = 0, lastRecNs = 0;
		uint64_t bytes = obs_output_get_total_bytes(rec), now = os_gettime_ns();
		if (obs_output_active(rec)) {
			o["rec_mb"] = (double)bytes / 1048576.0;
			if (lastRecNs && bytes >= lastRec && now > lastRecNs) {
				recKbps = (int)((bytes - lastRec) * 8.0 / ((now - lastRecNs) / 1e9) / 1000.0);
				o["rec_kbps"] = recKbps;
			}
		}
		lastRec = bytes;
		lastRecNs = now;
		obs_output_release(rec);
	}
	// Spazio su disco disponibile e «disco pieno in» (solo mentre registra)
	if (char *path = obs_frontend_get_current_record_output_path()) {
		uint64_t free = os_get_free_disk_space(path);
		if (free) {
			o["disk_free_gb"] = (double)free / 1073741824.0;
			if (recKbps > 0)
				o["disk_full_min"] = (int)((double)free * 8.0 / (recKbps * 1000.0) / 60.0);
		}
		bfree(path);
	}
	return o;
}
