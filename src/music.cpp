#include "music.hpp"

#ifdef _WIN32
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#include <mmdeviceapi.h>
#include <audiopolicy.h>
#include <psapi.h>

#include <winrt/Windows.Foundation.h>
#include <winrt/Windows.Foundation.Collections.h>
#include <winrt/Windows.Media.Control.h>
#include <winrt/Windows.Storage.Streams.h>
#include <winrt/Windows.Graphics.Imaging.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <deque>
#include <functional>
#include <mutex>
#include <thread>

using namespace winrt;
using namespace winrt::Windows::Media::Control;
using namespace winrt::Windows::Storage::Streams;
using namespace winrt::Windows::Graphics::Imaging;

namespace music {
namespace {

std::string lower(std::string s)
{
	std::transform(s.begin(), s.end(), s.begin(), [](unsigned char c) { return (char)tolower(c); });
	return s;
}

// Nome leggibile e nome del programma (per il volume) a partire dall'identificativo di Windows
void appNames(const std::string &aumid, std::string &name, std::string &exe)
{
	std::string l = lower(aumid);
	struct Known {
		const char *part, *name, *exe;
	};
	static const Known known[] = {
		{"spotify", "Spotify", "spotify"},          {"msedge", "Edge", "msedge"},
		{"chrome", "Chrome", "chrome"},             {"308046b0af4a39cb", "Firefox", "firefox"},
		{"firefox", "Firefox", "firefox"},          {"opera", "Opera", "opera"},
		{"brave", "Brave", "brave"},                {"vivaldi", "Vivaldi", "vivaldi"},
		{"vlc", "VLC", "vlc"},                      {"zunemusic", "Lettore multimediale", "microsoft.media.player"},
		{"microsoft.media.player", "Lettore multimediale", "microsoft.media.player"},
		{"applemusic", "Apple Music", "applemusic"}, {"itunes", "iTunes", "itunes"},
		{"deezer", "Deezer", "deezer"},             {"tidal", "TIDAL", "tidal"},
		{"amazonmusic", "Amazon Music", "amazon music"}, {"youtube", "YouTube Music", "youtube music"},
	};
	for (const Known &k : known)
		if (l.find(k.part) != std::string::npos) {
			name = k.name;
			exe = k.exe;
			return;
		}
	std::string base = aumid;
	size_t p = base.find_last_of("\\/!");
	if (p != std::string::npos)
		base = base.substr(p + 1);
	size_t dot = lower(base).rfind(".exe");
	if (dot != std::string::npos)
		base = base.substr(0, dot);
	name = base.empty() ? "Lettore" : base;
	exe = lower(base);
}

std::string b64(const std::vector<uint8_t> &d)
{
	static const char *t = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
	std::string o;
	o.reserve((d.size() + 2) / 3 * 4);
	for (size_t i = 0; i < d.size(); i += 3) {
		uint32_t v = (uint32_t)d[i] << 16 | (i + 1 < d.size() ? (uint32_t)d[i + 1] << 8 : 0) | (i + 2 < d.size() ? d[i + 2] : 0);
		o += t[(v >> 18) & 63];
		o += t[(v >> 12) & 63];
		o += i + 1 < d.size() ? t[(v >> 6) & 63] : '=';
		o += i + 2 < d.size() ? t[v & 63] : '=';
	}
	return o;
}

// Volume del lettore (sessioni audio di Windows del suo programma)
template<typename F> void forEachVolume(const std::string &exe, F f)
{
	if (exe.empty())
		return;
	IMMDeviceEnumerator *en = nullptr;
	if (FAILED(CoCreateInstance(__uuidof(MMDeviceEnumerator), nullptr, CLSCTX_ALL, IID_PPV_ARGS(&en))))
		return;
	IMMDevice *dev = nullptr;
	if (SUCCEEDED(en->GetDefaultAudioEndpoint(eRender, eConsole, &dev))) {
		IAudioSessionManager2 *mgr = nullptr;
		if (SUCCEEDED(dev->Activate(__uuidof(IAudioSessionManager2), CLSCTX_ALL, nullptr, (void **)&mgr))) {
			IAudioSessionEnumerator *list = nullptr;
			if (SUCCEEDED(mgr->GetSessionEnumerator(&list))) {
				int n = 0;
				list->GetCount(&n);
				for (int i = 0; i < n; i++) {
					IAudioSessionControl *c = nullptr;
					if (FAILED(list->GetSession(i, &c)))
						continue;
					IAudioSessionControl2 *c2 = nullptr;
					DWORD pid = 0;
					if (SUCCEEDED(c->QueryInterface(IID_PPV_ARGS(&c2)))) {
						c2->GetProcessId(&pid);
						c2->Release();
					}
					std::string name;
					if (pid) {
						if (HANDLE h = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, FALSE, pid)) {
							wchar_t path[MAX_PATH];
							DWORD len = MAX_PATH;
							if (QueryFullProcessImageNameW(h, 0, path, &len)) {
								std::wstring w(path, len);
								size_t s = w.find_last_of(L"\\/");
								w = s == std::wstring::npos ? w : w.substr(s + 1);
								name = lower(to_string(w));
								size_t dot = name.rfind(".exe");
								if (dot != std::string::npos)
									name = name.substr(0, dot);
							}
							CloseHandle(h);
						}
					}
					if (!name.empty() && name == exe) {
						ISimpleAudioVolume *v = nullptr;
						if (SUCCEEDED(c->QueryInterface(IID_PPV_ARGS(&v)))) {
							f(v);
							v->Release();
						}
					}
					c->Release();
				}
				list->Release();
			}
			mgr->Release();
		}
		dev->Release();
	}
	en->Release();
}

struct Worker {
	std::mutex m;
	std::condition_variable cv;
	std::deque<std::function<void()>> jobs;
	std::thread th;
	std::atomic<bool> stop{false};
	std::atomic<int64_t> lastAsk{0}; // l'ultima volta che la regia ha chiesto lo stato
	bool started = false;

	Snapshot snap;
	std::string selected; // lettore scelto dalla regia (vuoto = quello di Windows)
	std::string art;
	uint64_t artKey = 0, artWanted = 0;
	int artTries = 0;

	GlobalSystemMediaTransportControlsSessionManager mgr{nullptr};

	void ensure()
	{
		std::lock_guard<std::mutex> l(m);
		if (started)
			return;
		started = true;
		th = std::thread([this] { run(); });
	}

	GlobalSystemMediaTransportControlsSession session()
	{
		if (!mgr)
			return nullptr;
		auto list = mgr.GetSessions();
		if (!selected.empty())
			for (auto s : list)
				if (to_string(s.SourceAppUserModelId()) == selected)
					return s;
		if (auto c = mgr.GetCurrentSession())
			return c;
		return list.Size() ? list.GetAt(0) : nullptr;
	}

	void refresh()
	{
		Snapshot s;
		try {
			if (!mgr)
				mgr = GlobalSystemMediaTransportControlsSessionManager::RequestAsync().get();
			for (auto x : mgr.GetSessions()) {
				Player p;
				p.id = to_string(x.SourceAppUserModelId());
				std::string exe;
				appNames(p.id, p.app, exe);
				s.players.push_back(p);
			}
			auto ses = session();
			if (ses) {
				s.any = true;
				s.cur = to_string(ses.SourceAppUserModelId());
				std::string exe;
				appNames(s.cur, s.app, exe);
				auto props = ses.TryGetMediaPropertiesAsync().get();
				if (props) {
					s.title = to_string(props.Title());
					s.artist = to_string(props.Artist());
					s.album = to_string(props.AlbumTitle());
				}
				auto pb = ses.GetPlaybackInfo();
				s.playing = pb.PlaybackStatus() == GlobalSystemMediaTransportControlsSessionPlaybackStatus::Playing;
				auto c = pb.Controls();
				s.canPrev = c.IsPreviousEnabled();
				s.canNext = c.IsNextEnabled();
				s.canToggle = c.IsPlayPauseToggleEnabled() || c.IsPlayEnabled() || c.IsPauseEnabled();
				auto tl = ses.GetTimelineProperties();
				double end = std::chrono::duration<double>(tl.EndTime()).count();
				double pos = std::chrono::duration<double>(tl.Position()).count();
				if (end > 0) {
					if (s.playing) {
						auto updated = winrt::clock::to_sys(tl.LastUpdatedTime());
						double since = std::chrono::duration<double>(std::chrono::system_clock::now() - updated).count();
						if (since > 0 && since < 3600)
							pos += since;
					}
					s.dur = end;
					s.pos = std::min(pos, end);
				}
				float best = -1;
				forEachVolume(exe, [&](ISimpleAudioVolume *v) {
					float f = 0;
					if (SUCCEEDED(v->GetMasterVolume(&f)))
						best = std::max(best, f);
				});
				s.vol = best < 0 ? -1 : (int)(best * 100 + 0.5f);
				// copertina: si rilegge quando cambia brano (Spotify a volte la dà un attimo dopo)
				uint64_t want = std::hash<std::string>{}(s.cur + "|" + s.title + "|" + s.artist + "|" + s.album);
				if (want != artWanted) {
					artWanted = want;
					artTries = 0;
					art.clear();
				}
				if (art.empty() && artTries < 4 && props && props.Thumbnail()) {
					artTries++;
					loadArt(props.Thumbnail());
				}
				s.artKey = art.empty() ? 0 : artWanted;
			}
		} catch (...) {
			mgr = nullptr; // si riprova al giro dopo
		}
		std::lock_guard<std::mutex> l(m);
		snap = s;
		artKey = s.artKey;
	}

	void loadArt(const IRandomAccessStreamReference &ref)
	{
		try {
			auto in = ref.OpenReadAsync().get();
			auto dec = BitmapDecoder::CreateAsync(in).get();
			uint32_t w = dec.PixelWidth(), h = dec.PixelHeight();
			if (!w || !h)
				return;
			double k = std::min(1.0, 240.0 / std::max(w, h));
			BitmapTransform tr;
			tr.ScaledWidth((uint32_t)std::max(1.0, w * k));
			tr.ScaledHeight((uint32_t)std::max(1.0, h * k));
			tr.InterpolationMode(BitmapInterpolationMode::Fant);
			auto bmp = dec.GetSoftwareBitmapAsync(BitmapPixelFormat::Bgra8, BitmapAlphaMode::Ignore, tr,
							      ExifOrientationMode::IgnoreExifOrientation,
							      ColorManagementMode::DoNotColorManage)
					   .get();
			InMemoryRandomAccessStream out;
			auto enc = BitmapEncoder::CreateAsync(BitmapEncoder::JpegEncoderId(), out).get();
			enc.SetSoftwareBitmap(bmp);
			enc.FlushAsync().get();
			out.Seek(0);
			uint32_t size = (uint32_t)out.Size();
			DataReader r(out.GetInputStreamAt(0));
			r.LoadAsync(size).get();
			std::vector<uint8_t> bytes(size);
			r.ReadBytes(bytes);
			if (bytes.size() > 64 && bytes.size() < 200 * 1024)
				art = b64(bytes);
		} catch (...) {
		}
	}

	void run()
	{
		winrt::init_apartment(winrt::apartment_type::multi_threaded);
		auto next = std::chrono::steady_clock::now();
		while (!stop) {
			std::deque<std::function<void()>> todo;
			{
				std::unique_lock<std::mutex> l(m);
				cv.wait_until(l, next, [this] { return stop || !jobs.empty(); });
				todo.swap(jobs);
			}
			if (stop)
				break;
			for (auto &j : todo)
				j();
			int64_t nowMs = std::chrono::duration_cast<std::chrono::milliseconds>(
						std::chrono::steady_clock::now().time_since_epoch())
						.count();
			bool watched = nowMs - lastAsk.load() < 15000; // nessuno guarda la regia: si legge solo per i comandi
			bool due = std::chrono::steady_clock::now() >= next;
			if (!todo.empty() || (watched && due))
				refresh();
			if (!todo.empty() || due)
				next = std::chrono::steady_clock::now() + std::chrono::milliseconds(800);
		}
		mgr = nullptr;
		winrt::uninit_apartment();
	}

	bool exec(std::function<bool(std::string &)> job, std::string &error)
	{
		ensure();
		auto done = std::make_shared<std::pair<std::mutex, std::condition_variable>>();
		auto res = std::make_shared<std::pair<int, std::string>>(0, "");
		{
			std::lock_guard<std::mutex> l(m);
			jobs.push_back([job, done, res] {
				std::string e;
				bool ok = false;
				try {
					ok = job(e);
				} catch (...) {
					e = "comando non riuscito";
				}
				std::lock_guard<std::mutex> g(done->first);
				res->first = ok ? 1 : 2;
				res->second = e;
				done->second.notify_all();
			});
		}
		cv.notify_all();
		std::unique_lock<std::mutex> g(done->first);
		if (!done->second.wait_for(g, std::chrono::seconds(4), [&] { return res->first != 0; })) {
			error = "il lettore non risponde";
			return false;
		}
		error = res->second;
		return res->first == 1;
	}
};

Worker &worker()
{
	static Worker w;
	return w;
}

} // namespace

Snapshot snapshot()
{
	Worker &w = worker();
	w.lastAsk = std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now().time_since_epoch())
			    .count();
	w.ensure();
	std::lock_guard<std::mutex> l(w.m);
	return w.snap;
}

std::string artBase64(uint64_t &key)
{
	Worker &w = worker();
	std::lock_guard<std::mutex> l(w.m);
	key = w.artKey;
	return w.art;
}

bool command(const std::string &action, double value, const std::string &player, std::string &error)
{
	Worker &w = worker();
	return w.exec(
		[&w, action, value, player](std::string &e) -> bool {
			if (action == "select") {
				w.selected = player;
				return true;
			}
			auto s = w.session();
			if (!s) {
				e = "nessun lettore aperto sul PC";
				return false;
			}
			if (action == "toggle")
				return s.TryTogglePlayPauseAsync().get();
			if (action == "next")
				return s.TrySkipNextAsync().get();
			if (action == "prev")
				return s.TrySkipPreviousAsync().get();
			if (action == "volume") {
				std::string name, exe;
				appNames(to_string(s.SourceAppUserModelId()), name, exe);
				bool any = false;
				float f = (float)std::clamp(value, 0.0, 100.0) / 100.0f;
				forEachVolume(exe, [&](ISimpleAudioVolume *v) { any = SUCCEEDED(v->SetMasterVolume(f, nullptr)) || any; });
				if (!any)
					e = "volume del lettore non trovato (deve suonare qualcosa)";
				return any;
			}
			e = "azione sconosciuta";
			return false;
		},
		error);
}

void shutdown()
{
	Worker &w = worker();
	{
		std::lock_guard<std::mutex> l(w.m);
		if (!w.started)
			return;
		w.stop = true;
	}
	w.cv.notify_all();
	if (w.th.joinable())
		w.th.join();
}

} // namespace music

#else

namespace music {
Snapshot snapshot()
{
	return {};
}
bool command(const std::string &, double, const std::string &, std::string &error)
{
	error = "solo su Windows";
	return false;
}
std::string artBase64(uint64_t &key)
{
	key = 0;
	return {};
}
void shutdown() {}
} // namespace music

#endif
