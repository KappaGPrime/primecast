#include "discord_tracker.hpp"

#include <obs-module.h>
#include <plugin-support.h>
#include <util/platform.h>

#include <algorithm>
#include <chrono>
#include <condition_variable>
#include <mutex>
#include <thread>
#include <cwctype>

#ifdef _WIN32
#include <windows.h>
#include <ole2.h>
#include <UIAutomation.h>
#include <wrl/client.h>
#endif

namespace discord {
namespace tracker {

int64_t nowMs()
{
	return (int64_t)(os_gettime_ns() / 1000000ULL);
}

static std::string lowerAscii(std::string s)
{
	for (char &c : s)
		if (c >= 'A' && c <= 'Z')
			c = (char)(c - 'A' + 'a');
	return s;
}

std::string normalizeUser(const std::string &text)
{
	std::string s = text;
	// "Nome visualizzato (username)" scelto dall'elenco
	size_t close = s.rfind(')');
	size_t open = s.rfind('(');
	if (close != std::string::npos && open != std::string::npos && open < close && close + 1 >= s.size())
		s = s.substr(open + 1, close - open - 1);
	auto isSpace = [](char c) {
		return c == ' ' || c == '\t' || c == '\r' || c == '\n';
	};
	while (!s.empty() && isSpace(s.front()))
		s.erase(s.begin());
	while (!s.empty() && isSpace(s.back()))
		s.pop_back();
	if (!s.empty() && s.front() == '@')
		s.erase(s.begin());
	return lowerAscii(s);
}

namespace {

std::mutex mtx;
std::condition_variable cv;
std::thread worker;
bool running = false;
bool stopFlag = false;
bool readNow = false;
int users = 0;
std::shared_ptr<const Snapshot> current = std::make_shared<Snapshot>();

#ifdef _WIN32
using Microsoft::WRL::ComPtr;

std::string toUtf8(const std::wstring &w)
{
	if (w.empty())
		return std::string();
	int n = WideCharToMultiByte(CP_UTF8, 0, w.data(), (int)w.size(), nullptr, 0, nullptr, nullptr);
	std::string out((size_t)std::max(n, 0), '\0');
	if (n > 0)
		WideCharToMultiByte(CP_UTF8, 0, w.data(), (int)w.size(), out.data(), n, nullptr, nullptr);
	return out;
}

std::wstring lowerW(std::wstring s)
{
	for (wchar_t &c : s)
		c = (wchar_t)towlower(c);
	return s;
}

std::wstring exeOf(HWND h)
{
	DWORD pid = 0;
	GetWindowThreadProcessId(h, &pid);
	HANDLE p = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, FALSE, pid);
	if (!p)
		return std::wstring();
	wchar_t buf[MAX_PATH];
	DWORD n = MAX_PATH;
	std::wstring out;
	if (QueryFullProcessImageNameW(p, 0, buf, &n))
		out.assign(buf, n);
	CloseHandle(p);
	size_t pos = out.find_last_of(L"\\/");
	if (pos != std::wstring::npos)
		out = out.substr(pos + 1);
	return out;
}

bool isDiscordExe(const std::wstring &exe)
{
	std::wstring e = lowerW(exe);
	return e == L"discord.exe" || e == L"discordptb.exe" || e == L"discordcanary.exe" ||
	       e == L"discorddevelopment.exe";
}

struct Candidate {
	HWND h;
	long long area;
};

BOOL CALLBACK enumDiscord(HWND h, LPARAM lp)
{
	auto *list = reinterpret_cast<std::vector<Candidate> *>(lp);
	if (!IsWindowVisible(h))
		return TRUE;
	RECT r;
	if (!GetWindowRect(h, &r))
		return TRUE;
	long long w = r.right - r.left, hh = r.bottom - r.top;
	bool iconic = IsIconic(h) != FALSE;
	if (!iconic && (w < 300 || hh < 200))
		return TRUE;
	if (!isDiscordExe(exeOf(h)))
		return TRUE;
	list->push_back({h, iconic ? 0 : w * hh});
	return TRUE;
}

std::vector<HWND> discordWindows()
{
	std::vector<Candidate> list;
	EnumWindows(enumDiscord, reinterpret_cast<LPARAM>(&list));
	std::stable_sort(list.begin(), list.end(),
			 [](const Candidate &a, const Candidate &b) { return a.area > b.area; });
	std::vector<HWND> out;
	for (const Candidate &c : list)
		out.push_back(c.h);
	return out;
}

// Come la «Cattura finestra» di OBS scrive la finestra: "titolo:classe:exe" con # e : codificati
std::string encodePart(std::string s)
{
	std::string out;
	for (char c : s) {
		if (c == '#')
			out += "#22";
		else if (c == ':')
			out += "#3A";
		else
			out += c;
	}
	return out;
}

std::string windowSetting(HWND h)
{
	wchar_t title[512] = {0};
	wchar_t cls[256] = {0};
	GetWindowTextW(h, title, 511);
	GetClassNameW(h, cls, 255);
	return encodePart(toUtf8(title)) + ":" + encodePart(toUtf8(cls)) + ":" + encodePart(toUtf8(exeOf(h)));
}

struct RawEl {
	std::wstring name;
	RECT r;
};

bool validRect(const RECT &r)
{
	return r.right > r.left && r.bottom > r.top && r.left > -20000 && r.top > -20000;
}

ComPtr<IUIAutomationCacheRequest> makeCache(IUIAutomation *uia, bool full)
{
	ComPtr<IUIAutomationCacheRequest> cr;
	if (FAILED(uia->CreateCacheRequest(&cr)) || !cr)
		return nullptr;
	cr->AddProperty(UIA_NamePropertyId);
	cr->AddProperty(UIA_BoundingRectanglePropertyId);
	if (!full)
		cr->put_AutomationElementMode(AutomationElementMode_None);
	return cr;
}

void addCached(IUIAutomationElement *el, std::vector<RawEl> &out)
{
	BSTR name = nullptr;
	if (FAILED(el->get_CachedName(&name)) || !name)
		return;
	std::wstring n(name, SysStringLen(name));
	SysFreeString(name);
	if (n.empty())
		return;
	RECT r = {0, 0, 0, 0};
	if (FAILED(el->get_CachedBoundingRectangle(&r)) || !validRect(r))
		return;
	out.push_back({n, r});
}

// Lettura veloce: una sola richiesta per tutti gli elementi con un nome
bool readFindAll(IUIAutomation *uia, HWND hwnd, std::vector<RawEl> &out)
{
	ComPtr<IUIAutomationElement> root;
	if (FAILED(uia->ElementFromHandle(hwnd, &root)) || !root)
		return false;
	ComPtr<IUIAutomationCacheRequest> cr = makeCache(uia, false);
	if (!cr)
		return false;
	VARIANT v;
	VariantInit(&v);
	v.vt = VT_BSTR;
	v.bstrVal = SysAllocString(L"");
	ComPtr<IUIAutomationCondition> empty, notEmpty;
	HRESULT hr = uia->CreatePropertyCondition(UIA_NamePropertyId, v, &empty);
	VariantClear(&v);
	if (FAILED(hr) || !empty || FAILED(uia->CreateNotCondition(empty.Get(), &notEmpty)) || !notEmpty)
		return false;
	ComPtr<IUIAutomationElementArray> arr;
	if (FAILED(root->FindAllBuildCache(TreeScope_Descendants, notEmpty.Get(), cr.Get(), &arr)) || !arr)
		return false;
	int n = 0;
	arr->get_Length(&n);
	for (int i = 0; i < n; i++) {
		ComPtr<IUIAutomationElement> el;
		if (SUCCEEDED(arr->GetElement(i, &el)) && el)
			addCached(el.Get(), out);
	}
	return true;
}

// Lettura come nella prova (albero completo, un elemento alla volta): più lenta, sempre affidabile
bool readWalker(IUIAutomation *uia, HWND hwnd, std::vector<RawEl> &out)
{
	ComPtr<IUIAutomationCacheRequest> cr = makeCache(uia, true);
	ComPtr<IUIAutomationTreeWalker> walker;
	if (!cr || FAILED(uia->get_RawViewWalker(&walker)) || !walker)
		return false;
	ComPtr<IUIAutomationElement> root;
	if (FAILED(uia->ElementFromHandleBuildCache(hwnd, cr.Get(), &root)) || !root)
		return false;
	std::vector<std::pair<ComPtr<IUIAutomationElement>, int>> stack;
	stack.push_back({root, 0});
	int count = 0;
	int64_t t0 = nowMs();
	while (!stack.empty() && count < 8000 && nowMs() - t0 < 4000) {
		auto item = stack.back();
		stack.pop_back();
		count++;
		addCached(item.first.Get(), out);
		if (item.second > 45)
			continue;
		ComPtr<IUIAutomationElement> child;
		walker->GetFirstChildElementBuildCache(item.first.Get(), cr.Get(), &child);
		while (child) {
			stack.push_back({child, item.second + 1});
			ComPtr<IUIAutomationElement> next;
			walker->GetNextSiblingElementBuildCache(child.Get(), cr.Get(), &next);
			child = next;
		}
	}
	return true;
}

std::vector<std::wstring> splitComma(const std::wstring &s)
{
	std::vector<std::wstring> parts;
	size_t start = 0;
	while (true) {
		size_t p = s.find(L", ", start);
		if (p == std::wstring::npos) {
			parts.push_back(s.substr(start));
			break;
		}
		parts.push_back(s.substr(start, p - start));
		start = p + 2;
	}
	return parts;
}

// «Riquadro chiamata, <username>» / «Riquadro chiamata, streaming, <username>»
bool parseTile(const std::wstring &name, std::string &user, bool &stream)
{
	static const wchar_t *prefixes[] = {L"riquadro chiamata", L"call tile"};
	std::vector<std::wstring> parts = splitComma(name);
	if (parts.size() < 2)
		return false;
	std::wstring first = lowerW(parts.front());
	bool known = false;
	for (const wchar_t *p : prefixes)
		if (first == p)
			known = true;
	if (!known)
		return false;
	stream = false;
	for (size_t i = 1; i + 1 < parts.size(); i++)
		if (lowerW(parts[i]) == L"streaming")
			stream = true;
	std::wstring u = parts.back();
	if (u.empty() || u.size() > 40)
		return false;
	user = normalizeUser(toUtf8(u));
	return !user.empty();
}

bool isUiWord(const std::wstring &n)
{
	static const wchar_t *words[] = {L"in onda", L"live", L"opzioni", L"options", L"altro", L"more"};
	std::wstring l = lowerW(n);
	for (const wchar_t *w : words)
		if (l == w)
			return true;
	// tasti sopra il riquadro (es. «Ingrandisci»), mai il nome di una persona
	static const wchar_t *parts[] = {L"ingrandisci", L"riduci", L"schermo intero", L"espandi", L"comprimi",
					 L"a fuoco", L"apri in una finestra", L"chiudi", L"volume", L"guarda",
					 L"maximize", L"minimize", L"full screen", L"fullscreen", L"expand",
					 L"collapse", L"focus", L"pop out", L"close", L"watch"};
	for (const wchar_t *w : parts)
		if (l.find(w) != std::wstring::npos)
			return true;
	return l.find(L"microfono") != std::wstring::npos || l.find(L"silenzia") != std::wstring::npos ||
	       l.find(L"microphone") != std::wstring::npos || l.find(L"mute") != std::wstring::npos;
}

// Dal testo grezzo dell'accessibilità ai riquadri, in coordinate della finestra
std::vector<Tile> tilesFrom(const std::vector<RawEl> &raw, POINT origin)
{
	std::vector<Tile> tiles;
	for (const RawEl &e : raw) {
		Tile t;
		if (!parseTile(e.name, t.username, t.stream))
			continue;
		t.x = (int)(e.r.left - origin.x);
		t.y = (int)(e.r.top - origin.y);
		t.w = (int)(e.r.right - e.r.left);
		t.h = (int)(e.r.bottom - e.r.top);
		if (t.w < 80 || t.h < 45)
			continue;
		// nome visualizzato: il cerchio dell'avatar/webcam dentro il riquadro ha il nome della persona
		long long bestArea = 0;
		for (const RawEl &c : raw) {
			long cw = c.r.right - c.r.left, ch = c.r.bottom - c.r.top;
			if (cw < 24 || ch < 24 || cw > 400 || ch > 400)
				continue;
			if (c.r.left < e.r.left || c.r.top < e.r.top || c.r.right > e.r.right ||
			    c.r.bottom > e.r.bottom)
				continue;
			long mx = std::max(cw, ch), mn = std::min(cw, ch);
			if (mn * 4 < mx * 3) // quasi quadrato
				continue;
			if (c.name.find(L", ") != std::wstring::npos || c.name.size() > 64 || isUiWord(c.name))
				continue;
			if ((long long)cw * ch > bestArea) {
				bestArea = (long long)cw * ch;
				t.display = toUtf8(c.name);
			}
		}
		// la stessa persona due volte (es. vista a fuoco + striscia): si tiene il riquadro più grande
		bool merged = false;
		for (Tile &o : tiles)
			if (o.key() == t.key()) {
				if ((long long)t.w * t.h > (long long)o.w * o.h)
					o = t;
				merged = true;
			}
		if (!merged)
			tiles.push_back(t);
	}
	return tiles;
}

struct ReadResult {
	bool ok = false;
	std::vector<Tile> tiles;
	size_t elements = 0;
};

ReadResult readWindow(IUIAutomation *uia, HWND hwnd, bool walker)
{
	ReadResult res;
	POINT origin = {0, 0};
	ClientToScreen(hwnd, &origin);
	std::vector<RawEl> raw;
	res.ok = walker ? readWalker(uia, hwnd, raw) : readFindAll(uia, hwnd, raw);
	res.elements = raw.size();
	res.tiles = tilesFrom(raw, origin);
	return res;
}

void publish(std::shared_ptr<Snapshot> s)
{
	std::lock_guard<std::mutex> lk(mtx);
	current = std::move(s);
}

const char *statusName(Status s)
{
	switch (s) {
	case Status::NoDiscord:
		return "Discord non trovato";
	case Status::Minimized:
		return "Discord ridotto a icona";
	case Status::NoCall:
		return "nessuna chiamata";
	case Status::InCall:
		return "in chiamata";
	default:
		return "avvio";
	}
}

void loop()
{
	HRESULT co = CoInitializeEx(nullptr, COINIT_MULTITHREADED);
	ComPtr<IUIAutomation> uia;
	if (FAILED(CoCreateInstance(__uuidof(CUIAutomation), nullptr, CLSCTX_INPROC_SERVER, IID_PPV_ARGS(&uia))))
		blog(LOG_WARNING, "[prime-broadcaster] discord: accessibilità di Windows non disponibile");

	HWND hwnd = nullptr;
	int64_t lastFind = 0, lastRead = 0, lastOthers = 0;
	int lastW = 0, lastH = 0;
	int emptyReads = 0;
	bool useWalker = false;
	uint64_t gen = 0;
	Status lastStatus = Status::Starting;
	size_t lastCount = (size_t)-1;

	while (true) {
		bool want = false;
		{
			std::unique_lock<std::mutex> lk(mtx);
			cv.wait_for(lk, std::chrono::milliseconds(250), [] { return stopFlag || readNow; });
			if (stopFlag)
				break;
			if (users <= 0) {
				readNow = false;
				continue;
			}
			want = readNow;
			readNow = false;
		}
		int64_t now = nowMs();
		if (!hwnd || !IsWindow(hwnd) || !IsWindowVisible(hwnd) || now - lastFind > 3000) {
			std::vector<HWND> wins = discordWindows();
			HWND pick = nullptr;
			for (HWND h : wins)
				if (h == hwnd)
					pick = h;
			if (!pick && !wins.empty())
				pick = wins.front();
			if (pick != hwnd)
				want = true;
			hwnd = pick;
			lastFind = now;
		}
		int cw = 0, ch = 0;
		if (hwnd) {
			RECT cr;
			if (GetClientRect(hwnd, &cr)) {
				cw = (int)(cr.right - cr.left);
				ch = (int)(cr.bottom - cr.top);
			}
			if (cw != lastW || ch != lastH)
				want = true; // finestra ridimensionata: la griglia si ridispone
		}
		if (now - lastRead >= 3000)
			want = true;
		if (!want)
			continue;

		auto snap = std::make_shared<Snapshot>();
		snap->gen = ++gen;
		snap->readStartMs = nowMs();
		snap->clientW = cw;
		snap->clientH = ch;
		lastW = cw;
		lastH = ch;
		if (!hwnd) {
			snap->status = Status::NoDiscord;
		} else if (IsIconic(hwnd)) {
			snap->status = Status::Minimized;
			snap->hwnd = (uintptr_t)hwnd;
			snap->windowSetting = windowSetting(hwnd);
		} else if (uia) {
			snap->hwnd = (uintptr_t)hwnd;
			snap->windowSetting = windowSetting(hwnd);
			ReadResult r = readWindow(uia.Get(), hwnd, useWalker);
			// la lettura veloce non vede i riquadri? ogni tanto si prova quella completa della prova
			if (!useWalker && r.tiles.empty() && (emptyReads % 10) == 0) {
				ReadResult w = readWindow(uia.Get(), hwnd, true);
				if (!w.tiles.empty()) {
					useWalker = true;
					blog(LOG_INFO,
					     "[prime-broadcaster] discord: lettura completa dell'albero (%d elementi)",
					     (int)w.elements);
					r = std::move(w);
				}
			}
			emptyReads = r.tiles.empty() ? emptyReads + 1 : 0;
			// chiamata in un'altra finestra di Discord (es. chiamata staccata in una finestra a parte)?
			if (r.tiles.empty() && now - lastOthers > 10000) {
				lastOthers = now;
				for (HWND other : discordWindows()) {
					if (other == hwnd || IsIconic(other))
						continue;
					ReadResult o = readWindow(uia.Get(), other, useWalker);
					if (!o.tiles.empty()) {
						hwnd = other;
						RECT cr;
						GetClientRect(hwnd, &cr);
						snap->clientW = lastW = (int)(cr.right - cr.left);
						snap->clientH = lastH = (int)(cr.bottom - cr.top);
						snap->hwnd = (uintptr_t)hwnd;
						snap->windowSetting = windowSetting(hwnd);
						r = std::move(o);
						break;
					}
				}
			}
			snap->tiles = std::move(r.tiles);
			snap->status = snap->tiles.empty() ? Status::NoCall : Status::InCall;
		} else {
			snap->status = Status::NoCall;
		}
		snap->readMs = (int)(nowMs() - snap->readStartMs);
		lastRead = nowMs();
		if (snap->status != lastStatus || snap->tiles.size() != lastCount) {
			blog(LOG_INFO, "[prime-broadcaster] discord: %s, %d riquadri (lettura %d ms)",
			     statusName(snap->status), (int)snap->tiles.size(), snap->readMs);
			lastStatus = snap->status;
			lastCount = snap->tiles.size();
		}
		publish(snap);
	}
	uia.Reset();
	if (SUCCEEDED(co))
		CoUninitialize();
}
#else
void loop()
{
	std::unique_lock<std::mutex> lk(mtx);
	cv.wait(lk, [] { return stopFlag; });
}
#endif

} // namespace

void retain()
{
	std::lock_guard<std::mutex> lk(mtx);
	users++;
	readNow = true;
	if (!running) {
		running = true;
		stopFlag = false;
		worker = std::thread(loop);
	}
	cv.notify_all();
}

void release()
{
	std::lock_guard<std::mutex> lk(mtx);
	if (users > 0)
		users--;
}

void stop()
{
	{
		std::lock_guard<std::mutex> lk(mtx);
		stopFlag = true;
	}
	cv.notify_all();
	if (worker.joinable())
		worker.join();
	std::lock_guard<std::mutex> lk(mtx);
	running = false;
}

std::shared_ptr<const Snapshot> latest()
{
	std::lock_guard<std::mutex> lk(mtx);
	return current;
}

void requestRead()
{
	{
		std::lock_guard<std::mutex> lk(mtx);
		readNow = true;
	}
	cv.notify_all();
}

} // namespace tracker
} // namespace discord
