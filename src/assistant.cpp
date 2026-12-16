#include "assistant.hpp"
#include <QDialog>
#include "twitch.hpp"
#include "micdevice.hpp"

#include <obs-frontend-api.h>
#include <obs-module.h>
#include <plugin-support.h>
#include <graphics/graphics.h>
#include <graphics/vec4.h>
#include <media-io/audio-io.h>
#include <util/platform.h>

#include <QApplication>
#include <QDateTime>
#include <QFile>
#include <QFileInfo>
#include <QFrame>
#include <QGuiApplication>
#include <QScreen>
#include <QHBoxLayout>
#include <QJsonDocument>
#include <QJsonObject>
#include <QLabel>
#include <QMainWindow>
#include <QMap>
#include <QPointer>
#include <QPushButton>
#include <QRegularExpression>
#include <QSet>
#include <QTimer>
#include <QToolButton>
#include <QVBoxLayout>

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstring>
#include <condition_variable>
#include <functional>
#include <map>
#include <memory>
#include <mutex>
#include <thread>
#include <vector>

#ifdef _WIN32
#include <windows.h>
#endif

namespace {

QString L(const char *key)
{
	return QString::fromUtf8(obs_module_text(key));
}

QString nameOf(obs_source_t *s)
{
	const char *n = obs_source_get_name(s);
	return QString::fromUtf8(n ? n : "");
}

QString settingsPath()
{
	char *path = obs_module_config_path("assistant.json");
	QString out = QString::fromUtf8(path ? path : "");
	bfree(path);
	return out;
}

double nowSec()
{
	return (double)os_gettime_ns() / 1e9;
}

enum class Kind { Mic, Game, Media, Other };

QString sourceId(obs_source_t *s)
{
	const char *id = obs_source_get_unversioned_id(s);
	return QString::fromUtf8(id ? id : "");
}

QString settingString(obs_source_t *s, const char *key)
{
	obs_data_t *settings = obs_source_get_settings(s);
	QString v = QString::fromUtf8(obs_data_get_string(settings, key));
	obs_data_release(settings);
	return v;
}

bool settingBool(obs_source_t *s, const char *key)
{
	obs_data_t *settings = obs_source_get_settings(s);
	bool v = obs_data_get_bool(settings, key);
	obs_data_release(settings);
	return v;
}

Kind kindOf(obs_source_t *s)
{
	QString k = sourceId(s);
	if (k == "wasapi_input_capture" || k == "coreaudio_input_capture" || k == "pulse_input_capture")
		return Kind::Mic;
	if (k == "wasapi_output_capture" || k == "wasapi_process_output_capture" || k == "coreaudio_output_capture" ||
	    k == "pulse_output_capture")
		return Kind::Game;
	// La cattura gioco ha l'audio solo se è attivata «Cattura audio»
	if (k == "game_capture")
		return settingBool(s, "capture_audio") ? Kind::Game : Kind::Other;
	if (k == "ffmpeg_source" || k == "vlc_source")
		return Kind::Media;
	return Kind::Other;
}

// Programma catturato da una fonte «Cattura audio dell'applicazione» (es. "javaw.exe").
QString appCaptureExe(obs_source_t *s)
{
	if (sourceId(s) != "wasapi_process_output_capture")
		return QString();
	QString w = settingString(s, "window"); // "titolo:classe:programma.exe"
	int colon = w.lastIndexOf(':');
	QString exe = colon >= 0 ? w.mid(colon + 1) : w;
	exe.replace("#3A", ":");
	return exe.trimmed().toLower();
}

// Programmi che non sono giochi (chat vocali, musica, browser): non si confrontano col gioco in onda.
bool notAGame(const QString &exe)
{
	static const QStringList list = {"discord",     "spotify",    "chrome",      "firefox",        "msedge",
					 "opera",       "brave",      "teamspeak",   "ts3client",      "telegram",
					 "whatsapp",    "obs64",      "vlc",         "foobar2000",     "itunes",
					 "deezer",      "tidal",      "steam",       "steamwebhelper", "skype",
					 "zoom",        "slack",      "musicbee",    "applemusic",     "amazonmusic",
					 "voicemeeter", "streamlabs", "streamer.bot"};
	for (const QString &n : list)
		if (exe.startsWith(n))
			return true;
	return false;
}

bool isCamera(obs_source_t *s)
{
	const char *id = obs_source_get_unversioned_id(s);
	QString k = QString::fromUtf8(id ? id : "");
	return k == "dshow_input" || k == "av_capture_input" || k == "v4l2_input" || k == "prime_broadcaster_phone";
}

// Livello audio di una fonte, letto dal thread dell'audio di OBS (arriva anche quando è mutata).
struct Meter {
	obs_weak_source_t *weak = nullptr;
	std::mutex m;
	float peak = 0.0f; // massimo (lineare) dall'ultima lettura
	bool gotData = false;
	double lastData = 0;
	// stato calcolato una volta al secondo
	double loudAt = 0;    // ultima volta sopra la soglia "si sente"
	double mutedTalk = 0; // secondi di voce mentre è mutato
	double mutedLoud = 0; // secondi di suono (video/musica) mentre è mutato
	double zeroSince = 0; // da quando Windows vede il segnale del microfono a zero
};

void audioCallback(void *param, obs_source_t *, const struct audio_data *data, bool)
{
	auto *m = static_cast<Meter *>(param);
	size_t ch = audio_output_get_channels(obs_get_audio());
	float peak = 0.0f;
	for (size_t c = 0; c < ch && c < MAX_AV_PLANES; c++) {
		const float *p = (const float *)data->data[c];
		if (!p)
			continue;
		for (uint32_t i = 0; i < data->frames; i++) {
			float v = std::fabs(p[i]);
			if (v > peak)
				peak = v;
		}
	}
	std::lock_guard<std::mutex> lock(m->m);
	if (peak > m->peak)
		m->peak = peak;
	m->gotData = true;
	m->lastData = nowSec();
}

float toDb(float mul)
{
	return mul > 0.0000001f ? 20.0f * std::log10(mul) : -200.0f;
}

// Fonte video da controllare (immagine ferma): copia piccola dell'immagine e confronto.
struct Frozen {
	obs_weak_source_t *weak = nullptr;
	QString name;
	gs_texrender_t *tex = nullptr;
	gs_stagesurf_t *stage = nullptr;
	bool pending = false;
	QByteArray last;
	int same = 0;
	bool seen = false;
};

const int SAMPLE_W = 64;
const int SAMPLE_H = 36;
const char *JUST_CHATTING_ID = "509658";

struct Card {
	QFrame *frame = nullptr;
	QString text;
	bool alert = false;
};

} // namespace

// ------------------------------------------------------------------------------------------------

struct AssistantPrivate {
	bool enabled = true;
	bool gamePopup = true;
	QPointer<QLabel> popup;
	int popupSeq = 0;
	QTimer *timer = nullptr;
	QPointer<QWidget> overlay; // figlio della finestra di OBS: sparisce con lei
	QVBoxLayout *cards = nullptr;
	QMap<QString, Card> shown;
	QMap<QString, double> snoozed; // chiave -> fino a quando non riproporla

	std::map<obs_source_t *, Meter *> meters;

	// immagine ferma (thread separato, per non rallentare l'interfaccia)
	std::mutex frozenMutex;
	std::vector<std::unique_ptr<Frozen>> frozen;
	QSet<QString> frozenNow; // nomi delle fonti con immagine ferma
	std::thread frozenThread;
	std::condition_variable cv;
	std::mutex cvMutex;
	bool stop = false;

	// gioco e categoria
	QString gameTitle;
	QString gameExe;
	double hookedSince = 0;
	double unhookedSince = 0;
	bool gameThisLive = false;
	QSet<QString> declined;
	QMap<QString, Twitch::Category> cache;
	std::atomic<bool> categoryBusy{false};
	double nextCategoryCheck = 0;
	QString proposalBaseline; // categoria su Twitch quando è comparsa la proposta
	bool proposalOpen = false;

	double checkUntil = 0;
	double noMicTalk = 0; // secondi di voce senza nessun microfono nella scena in onda
};

static AssistantPrivate *d = nullptr;

Assistant &Assistant::instance()
{
	static Assistant a;
	return a;
}

bool Assistant::enabled() const
{
	return d && d->enabled;
}

static void saveSettings()
{
	QJsonObject o;
	o["enabled"] = d->enabled;
	o["gamePopup"] = d->gamePopup;
	QFile f(settingsPath());
	if (f.open(QIODevice::WriteOnly | QIODevice::Truncate))
		f.write(QJsonDocument(o).toJson());
}

bool Assistant::gamePopup() const
{
	return d && d->gamePopup;
}

void Assistant::setGamePopup(bool on)
{
	if (!d)
		return;
	d->gamePopup = on;
	saveSettings();
}

void Assistant::setEnabled(bool on)
{
	if (!d)
		return;
	d->enabled = on;
	saveSettings();
	if (!on) {
		for (const QString &k : d->shown.keys())
			if (d->shown[k].alert)
				d->shown[k].frame->deleteLater(), d->shown.remove(k);
		emit alertsChanged();
	}
}

// --- riquadro sopra l'anteprima ----------------------------------------------------------------

static void placeOverlay()
{
	QWidget *ov = d->overlay;
	auto *main = static_cast<QMainWindow *>(obs_frontend_get_main_window());
	if (!ov || !main)
		return;
	if (d->shown.isEmpty() || main->isMinimized() || !main->isVisible()) {
		ov->hide();
		return;
	}
	QWidget *preview = main->findChild<QWidget *>("preview");
	QPoint topRight;
	if (preview && preview->isVisible())
		topRight = preview->mapToGlobal(QPoint(preview->width(), 0));
	else
		topRight = main->mapToGlobal(QPoint(main->width(), 60));
	ov->adjustSize();
	ov->move(topRight.x() - ov->width() - 12, topRight.y() + 12);
	if (!ov->isVisible())
		ov->show();
	ov->raise();
}

static void removeCard(const QString &key)
{
	if (!d->shown.contains(key))
		return;
	bool alert = d->shown[key].alert;
	d->shown[key].frame->deleteLater();
	d->shown.remove(key);
	if (key == "category")
		d->proposalOpen = false;
	placeOverlay();
	if (alert)
		emit Assistant::instance().alertsChanged();
}

// Avviso grande sopra il gioco (o qualunque finestra in primo piano), quando OBS non si vede.
// Non prende i clic e non finisce nella diretta (escluso dalle catture di Windows).
#ifdef _WIN32
// Nome del programma (es. "javaw.exe") della finestra indicata.
static QString windowExe(HWND hwnd)
{
	DWORD pid = 0;
	GetWindowThreadProcessId(hwnd, &pid);
	HANDLE proc = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, FALSE, pid);
	if (!proc)
		return QString();
	wchar_t path[MAX_PATH * 2];
	DWORD size = MAX_PATH * 2;
	QString exe;
	if (QueryFullProcessImageNameW(proc, 0, path, &size))
		exe = QFileInfo(QString::fromWCharArray(path, (int)size)).fileName().toLower();
	CloseHandle(proc);
	return exe;
}
#endif

// Avviso grande sopra il gioco, solo mentre stai giocando (il gioco catturato è la finestra in primo
// piano) e solo sul suo schermo: con le altre app non compare mai.
// Non prende i clic e non finisce nella diretta (escluso dalle catture di Windows).
static void showPopup(const QString &text)
{
	if (!d->gamePopup || d->gameExe.isEmpty())
		return;
	QScreen *screen = nullptr;
#ifdef _WIN32
	HWND fg = GetForegroundWindow();
	if (!fg || windowExe(fg) != d->gameExe.toLower())
		return;
	MONITORINFOEXW mi = {};
	mi.cbSize = sizeof(mi);
	if (GetMonitorInfoW(MonitorFromWindow(fg, MONITOR_DEFAULTTONEAREST), &mi)) {
		QString device = QString::fromWCharArray(mi.szDevice);
		for (QScreen *sc : QGuiApplication::screens())
			if (sc->name() == device)
				screen = sc;
		if (!screen) {
			QPoint c((mi.rcMonitor.left + mi.rcMonitor.right) / 2,
				 (mi.rcMonitor.top + mi.rcMonitor.bottom) / 2);
			for (QScreen *sc : QGuiApplication::screens()) {
				QRect g = sc->geometry();
				if (QRect(g.topLeft(), g.size() * sc->devicePixelRatio()).contains(c))
					screen = sc;
			}
		}
	}
#else
	return;
#endif
	if (!screen)
		screen = QGuiApplication::primaryScreen();
	if (!d->popup) {
		d->popup = new QLabel(nullptr, Qt::Tool | Qt::FramelessWindowHint | Qt::WindowStaysOnTopHint |
						       Qt::WindowTransparentForInput | Qt::WindowDoesNotAcceptFocus);
		d->popup->setAttribute(Qt::WA_ShowWithoutActivating);
		d->popup->setStyleSheet(
			"QLabel { background: #d32f2f; color: white; font-size: 20px; font-weight: bold;"
			" padding: 14px 22px; border: 3px solid white; }");
		d->popup->setWordWrap(true);
		d->popup->setMaximumWidth(760);
		d->popup->setTextFormat(Qt::PlainText);
	}
	d->popup->setText(text);
	d->popup->adjustSize();
	QRect g = screen->geometry();
	d->popup->move(g.x() + (g.width() - d->popup->width()) / 2, g.y() + 40);
	d->popup->show();
	d->popup->raise();
#ifdef _WIN32
	SetWindowDisplayAffinity((HWND)d->popup->winId(), 0x00000011 /* WDA_EXCLUDEFROMCAPTURE */);
#endif
	int seq = ++d->popupSeq;
	QTimer::singleShot(7000, d->popup, [seq]() {
		if (d && d->popup && seq == d->popupSeq)
			d->popup->hide();
	});
}

struct CardButton {
	QString text;
	std::function<void()> action;
};

// Mostra o aggiorna un riquadro. alert = rosso; altrimenti viola (informazioni, proposte).
static void showCard(const QString &key, const QString &text, bool alert, const std::vector<CardButton> &buttons = {},
		     double snoozeOnClose = 900)
{
	if (d->shown.contains(key)) {
		Card &c = d->shown[key];
		if (c.text != text) {
			c.text = text;
			if (auto *label = c.frame->findChild<QLabel *>("text"))
				label->setText(text);
			placeOverlay();
			if (alert)
				emit Assistant::instance().alertsChanged();
		}
		return;
	}
	auto *frame = new QFrame(d->overlay);
	frame->setObjectName("card");
	frame->setStyleSheet(QString("#card { background: %1; border-radius: 8px; }"
				     "QLabel { color: white; font-weight: bold; font-size: 13px; }"
				     "QPushButton { background: rgba(255,255,255,0.18); color: white; border: none;"
				     " border-radius: 5px; padding: 5px 10px; font-weight: bold; }"
				     "QPushButton:hover { background: rgba(255,255,255,0.32); }"
				     "QToolButton { color: white; border: none; font-weight: bold; }")
				     .arg(alert ? "#d32f2f" : "#6a3fc8"));
	auto *v = new QVBoxLayout(frame);
	v->setContentsMargins(12, 8, 8, 10);
	auto *top = new QHBoxLayout();
	auto *label = new QLabel(text, frame);
	label->setObjectName("text");
	label->setWordWrap(true);
	label->setTextFormat(Qt::PlainText);
	top->addWidget(label, 1);
	auto *close = new QToolButton(frame);
	close->setText(QString::fromUtf8("✕"));
	close->setCursor(Qt::PointingHandCursor);
	if (snoozeOnClose > 0)
		close->setToolTip(QString::fromUtf8(obs_module_text("Assist.CloseTip")));
	top->addWidget(close, 0, Qt::AlignTop);
	v->addLayout(top);
	QObject::connect(close, &QToolButton::clicked, frame, [key, snoozeOnClose]() {
		d->snoozed[key] = nowSec() + snoozeOnClose;
		removeCard(key);
	});
	if (!buttons.empty()) {
		auto *row = new QHBoxLayout();
		row->addStretch(1);
		for (const auto &b : buttons) {
			auto *btn = new QPushButton(b.text, frame);
			btn->setCursor(Qt::PointingHandCursor);
			auto action = b.action;
			QObject::connect(btn, &QPushButton::clicked, frame, [action]() { action(); });
			row->addWidget(btn);
		}
		v->addLayout(row);
	}
	d->cards->addWidget(frame);
	d->shown[key] = Card{frame, text, alert};
	placeOverlay();
	if (alert) {
		showPopup(text);
		emit Assistant::instance().alertsChanged();
	}
}

static bool snoozed(const QString &key)
{
	return d->snoozed.value(key, 0) > nowSec();
}

// Avviso rosso che compare/sparisce da solo seguendo la condizione.
static void alertIf(const QString &key, bool condition, const QString &text)
{
	if (condition && d->enabled && !snoozed(key)) {
		showCard(key, text, true);
	} else if (!condition) {
		// La X vale 15 minuti anche se intanto il problema sparisce e si ripresenta
		removeCard(key);
	}
}

void Assistant::toast(const QString &text)
{
	if (!d)
		return;
	QString key = "toast";
	removeCard(key);
	showCard(key, text, false, {}, 0);
	QTimer::singleShot(2500, d->overlay, [key]() { removeCard(key); });
}

void Assistant::showPrompt(const QString &key, const QString &text, const QStringList &buttons,
			   std::function<void(int)> onButton)
{
	if (!d)
		return;
	std::vector<CardButton> list;
	for (int i = 0; i < (int)buttons.size(); i++)
		list.push_back({buttons[i], [onButton, i]() {
					if (onButton)
						onButton(i);
				}});
	showCard(key, text, false, list, 0);
}

void Assistant::hidePrompt(const QString &key)
{
	if (d)
		removeCard(key);
}

QStringList Assistant::alerts() const
{
	QStringList out;
	if (!d)
		return out;
	for (auto it = d->shown.begin(); it != d->shown.end(); ++it)
		if (it->alert)
			out << it->text;
	return out;
}

// --- fonti della scena in onda ---------------------------------------------------------------------

struct SceneScan {
	std::vector<obs_source_t *> cameras; // con riferimento
	bool gameHooked = false;
	QString gameTitle;
	QString gameExe;
};

static bool scanItem(obs_scene_t *, obs_sceneitem_t *item, void *param)
{
	auto *scan = static_cast<SceneScan *>(param);
	if (!obs_sceneitem_visible(item))
		return true;
	obs_source_t *src = obs_sceneitem_get_source(item);
	if (obs_scene_t *inner = obs_group_or_scene_from_source(src)) {
		obs_scene_enum_items(inner, scanItem, param);
		return true;
	}
	if (isCamera(src)) {
		scan->cameras.push_back(obs_source_get_ref(src));
		return true;
	}
	const char *id = obs_source_get_unversioned_id(src);
	if (id && strcmp(id, "game_capture") == 0 && !scan->gameHooked) {
		calldata_t cd = {};
		proc_handler_t *ph = obs_source_get_proc_handler(src);
		if (ph && proc_handler_call(ph, "get_hooked", &cd) && calldata_bool(&cd, "hooked")) {
			scan->gameHooked = true;
			scan->gameTitle = QString::fromUtf8(calldata_string(&cd, "title"));
			scan->gameExe = QString::fromUtf8(calldata_string(&cd, "executable"));
		}
		calldata_free(&cd);
	}
	return true;
}

static SceneScan scanProgram()
{
	SceneScan scan;
	obs_source_t *scene = obs_frontend_get_current_scene();
	if (scene) {
		if (obs_scene_t *s = obs_scene_from_source(scene))
			obs_scene_enum_items(s, scanItem, &scan);
		obs_source_release(scene);
	}
	return scan;
}

// --- immagine ferma (thread a parte) ---------------------------------------------------------------

static void frozenLoop()
{
	while (true) {
		{
			std::unique_lock<std::mutex> lock(d->cvMutex);
			d->cv.wait_for(lock, std::chrono::seconds(2), [] { return d->stop; });
			if (d->stop)
				break;
		}
		QSet<QString> frozenNames;
		std::lock_guard<std::mutex> lock(d->frozenMutex);
		obs_enter_graphics();
		for (auto &f : d->frozen) {
			obs_source_t *src = obs_weak_source_get_source(f->weak);
			if (!src)
				continue;
			uint32_t w = obs_source_get_width(src);
			uint32_t h = obs_source_get_height(src);
			if (!f->tex)
				f->tex = gs_texrender_create(GS_BGRA, GS_ZS_NONE);
			if (!f->stage)
				f->stage = gs_stagesurface_create(SAMPLE_W, SAMPLE_H, GS_BGRA);
			// 1) si legge la copia fatta il giro prima (così la scheda video non aspetta mai)
			if (f->pending) {
				uint8_t *data = nullptr;
				uint32_t linesize = 0;
				if (gs_stagesurface_map(f->stage, &data, &linesize)) {
					QByteArray now;
					now.reserve(SAMPLE_W * SAMPLE_H * 4);
					for (int y = 0; y < SAMPLE_H; y++)
						now.append((const char *)data + y * linesize, SAMPLE_W * 4);
					gs_stagesurface_unmap(f->stage);
					bool black = true;
					for (int i = 0; i < now.size() && black; i += 4)
						if ((uint8_t)now[i] > 6 || (uint8_t)now[i + 1] > 6 ||
						    (uint8_t)now[i + 2] > 6)
							black = false;
					// Un'immagine nera ferma non è "bloccata" (fotocamera coperta o spenta apposta)
					if (!black && now == f->last)
						f->same++;
					else
						f->same = 0;
					f->last = now;
					f->seen = true;
				}
				f->pending = false;
			}
			// 2) nuova copia piccola dell'immagine
			if (w > 0 && h > 0 && obs_source_showing(src)) {
				gs_texrender_reset(f->tex);
				if (gs_texrender_begin(f->tex, SAMPLE_W, SAMPLE_H)) {
					vec4 clear;
					vec4_zero(&clear);
					gs_clear(GS_CLEAR_COLOR, &clear, 0.0f, 0);
					gs_ortho(0.0f, (float)w, 0.0f, (float)h, -100.0f, 100.0f);
					obs_source_video_render(src);
					gs_texrender_end(f->tex);
					gs_stage_texture(f->stage, gs_texrender_get_texture(f->tex));
					f->pending = true;
				}
			} else {
				f->same = 0;
			}
			if (f->same >= 4) // 8 secondi identica
				frozenNames.insert(f->name);
			obs_source_release(src);
		}
		obs_leave_graphics();
		QMetaObject::invokeMethod(&Assistant::instance(), [frozenNames]() {
			if (d)
				d->frozenNow = frozenNames;
		});
	}
}

static void updateFrozenList(const std::vector<obs_source_t *> &cams)
{
	std::lock_guard<std::mutex> lock(d->frozenMutex);
	// si tolgono quelle non più in onda
	for (auto it = d->frozen.begin(); it != d->frozen.end();) {
		bool keep = false;
		for (obs_source_t *c : cams)
			if (obs_weak_source_references_source((*it)->weak, c))
				keep = true;
		if (!keep) {
			obs_enter_graphics();
			gs_texrender_destroy((*it)->tex);
			gs_stagesurface_destroy((*it)->stage);
			obs_leave_graphics();
			obs_weak_source_release((*it)->weak);
			it = d->frozen.erase(it);
		} else {
			++it;
		}
	}
	for (obs_source_t *c : cams) {
		bool have = false;
		for (auto &f : d->frozen)
			if (obs_weak_source_references_source(f->weak, c))
				have = true;
		if (!have) {
			auto f = std::make_unique<Frozen>();
			f->weak = obs_source_get_weak_source(c);
			f->name = nameOf(c);
			d->frozen.push_back(std::move(f));
		}
	}
}

// --- categoria di Twitch -------------------------------------------------------------------------

static QString cleanTitle(QString t, const QString &exe)
{
	t.remove(QChar('*'));
	t.remove(QString::fromUtf8("™"));
	t.remove(QString::fromUtf8("®"));
	int dash = t.indexOf(" - ");
	if (dash > 0)
		t = t.left(dash);
	t.remove(QRegularExpression("\\s+v?\\d+(\\.\\d+)+.*$"));
	t = t.trimmed();
	if (t.isEmpty()) {
		t = exe;
		t.remove(QRegularExpression("\\.exe$", QRegularExpression::CaseInsensitiveOption));
		t.replace(QRegularExpression("[-_]+"), " ");
	}
	return t.trimmed();
}

static void proposeCategory(const Twitch::Category &cat, const QString &current, const QString &key)
{
	if (d->proposalOpen)
		return;
	d->proposalOpen = true;
	d->proposalBaseline = current;
	QString text = key == "jc"
			       ? L("Assist.ProposeJC").arg(cat.name)
			       : L("Assist.ProposeGame")
					 .arg(d->gameTitle.isEmpty() ? cat.name : cleanTitle(d->gameTitle, d->gameExe),
					      cat.name);
	Twitch::Category target = cat;
	showCard("category", text, false,
		 {{L("Assist.ChangeCategory"),
		   [target]() {
			   removeCard("category");
			   std::thread([target]() {
				   bool ok = Twitch::instance().setCategory(target.id);
				   QMetaObject::invokeMethod(&Assistant::instance(), [ok, target]() {
					   Assistant::instance().toast(ok ? L("Assist.CategoryChanged").arg(target.name)
									  : L("Assist.CategoryFailed"));
				   });
			   }).detach();
		   }},
		  {L("Assist.No"),
		   [key]() {
			   d->declined.insert(key);
			   removeCard("category");
		   }}},
		 0);
}

static void categoryCheck()
{
	if (!Twitch::instance().linked() || d->categoryBusy || !obs_frontend_streaming_active())
		return;
	double t = nowSec();
	if (t < d->nextCategoryCheck)
		return;
	d->nextCategoryCheck = t + (d->proposalOpen ? 15 : 30);

	bool hooked = !d->gameExe.isEmpty() && t - d->hookedSince >= 30;
	bool chatting = d->gameExe.isEmpty() && d->gameThisLive && t - d->unhookedSince >= 120;
	QString exe = d->gameExe;
	QString query = cleanTitle(d->gameTitle, d->gameExe);
	bool haveCache = d->cache.contains(exe);
	Twitch::Category cached = d->cache.value(exe);
	bool wantGame = hooked && !d->declined.contains(exe);
	bool wantJC = chatting && !d->declined.contains("jc");
	bool open = d->proposalOpen;
	QString baseline = d->proposalBaseline;
	if (!wantGame && !wantJC && !open)
		return;

	d->categoryBusy = true;
	std::thread([=]() {
		Twitch::Channel ch = Twitch::instance().channel();
		Twitch::Category cat = cached;
		if (ch.ok && wantGame && !haveCache)
			cat = Twitch::instance().search(query);
		QMetaObject::invokeMethod(&Assistant::instance(), [=]() {
			if (!d)
				return;
			d->categoryBusy = false;
			if (!ch.ok)
				return;
			if (wantGame && !haveCache && !cat.id.isEmpty())
				d->cache[exe] = cat;
			// Se intanto la categoria è cambiata (anche da un comando in chat) la proposta sparisce
			if (open) {
				if (ch.gameId != baseline)
					removeCard("category");
				return;
			}
			if (wantGame && !cat.id.isEmpty() && cat.id != ch.gameId)
				proposeCategory(cat, ch.gameId, exe);
			else if (wantJC && ch.gameId != JUST_CHATTING_ID && !ch.gameId.isEmpty())
				proposeCategory({JUST_CHATTING_ID, "Just Chatting"}, ch.gameId, "jc");
		});
	}).detach();
}

// --- controllo delle fonti ---------------------------------------------------------------------------

// Finestra del controllo: una riga per cosa, con un pallino colorato.
// rosso = problema da sistemare, giallo = da guardare ma la live funziona, verde = a posto, i = informazione
namespace {
enum class CheckLevel { Bad, Warn, Ok, Info };
struct CheckLine {
	CheckLevel level;
	QString text;
};

class CheckDialog : public QDialog {
public:
	explicit CheckDialog(QWidget *parent) : QDialog(parent)
	{
		setAttribute(Qt::WA_DeleteOnClose);
		setWindowTitle(L("Check.Title"));
		setMinimumWidth(460);
		setStyleSheet("QDialog{background:#15161c} QLabel{color:#e6e7ee}"
			      "QPushButton#pbClose{background:#FFC83D;color:#14110A;font-weight:600;border:0;"
			      "border-radius:8px;padding:8px 22px} QPushButton#pbClose:hover{background:#ffd666}");
		auto *lay = new QVBoxLayout(this);
		lay->setContentsMargins(18, 16, 18, 16);
		lay->setSpacing(10);
		auto *head = new QLabel(L("Check.Title"), this);
		head->setStyleSheet("font-size:17px;font-weight:700;color:#FFC83D");
		lay->addWidget(head);
		summary = new QLabel(this);
		summary->setWordWrap(true);
		summary->setStyleSheet("color:#9a9db0");
		lay->addWidget(summary);
		list = new QVBoxLayout();
		list->setSpacing(6);
		lay->addLayout(list);
		auto *legend = new QLabel(QString::fromUtf8(
			"<span style='color:#ff5a5f'>●</span> da sistemare &nbsp; <span style='color:#FFC83D'>●</span> da "
			"guardare, la live funziona &nbsp; <span style='color:#3ddc84'>●</span> a posto"), this);
		legend->setStyleSheet("color:#7c7f92;font-size:11px");
		lay->addWidget(legend);
		auto *row = new QHBoxLayout();
		row->addStretch();
		auto *close = new QPushButton(QString::fromUtf8("Chiudi"), this);
		close->setObjectName("pbClose");
		close->setCursor(Qt::PointingHandCursor);
		connect(close, &QPushButton::clicked, this, &QDialog::close);
		row->addWidget(close);
		lay->addLayout(row);
	}

	void setLines(const QList<CheckLine> &lines)
	{
		while (QLayoutItem *it = list->takeAt(0)) {
			delete it->widget();
			delete it;
		}
		int bad = 0, warn = 0;
		for (const CheckLine &l : lines) {
			QString color, mark;
			switch (l.level) {
			case CheckLevel::Bad:
				color = "#ff5a5f";
				mark = QString::fromUtf8("✖");
				bad++;
				break;
			case CheckLevel::Warn:
				color = "#FFC83D";
				mark = "!";
				warn++;
				break;
			case CheckLevel::Ok:
				color = "#3ddc84";
				mark = QString::fromUtf8("✔");
				break;
			default:
				color = "#7aa7ff";
				mark = "i";
				break;
			}
			auto *w = new QWidget(this);
			w->setStyleSheet(QString("QWidget{background:#1e2028;border-radius:8px}"));
			auto *h = new QHBoxLayout(w);
			h->setContentsMargins(10, 7, 10, 7);
			h->setSpacing(10);
			auto *dot = new QLabel(mark, w);
			dot->setFixedSize(22, 22);
			dot->setAlignment(Qt::AlignCenter);
			dot->setStyleSheet(QString("background:%1;color:#14110A;border-radius:11px;font-weight:800;font-size:12px")
						   .arg(color));
			auto *txt = new QLabel(l.text, w);
			txt->setWordWrap(true);
			txt->setStyleSheet(QString("background:transparent;color:%1;font-size:13px")
						   .arg(l.level == CheckLevel::Info ? QString("#c9cbd6") : color));
			h->addWidget(dot, 0, Qt::AlignTop);
			h->addWidget(txt, 1);
			list->addWidget(w);
		}
		if (bad)
			summary->setText(QString::fromUtf8("%1 cose da sistemare prima di andare in live.").arg(bad));
		else if (warn)
			summary->setText(QString::fromUtf8("Puoi andare in live: c'è solo qualcosa da guardare."));
		else
			summary->setText(QString::fromUtf8("Tutto a posto: puoi andare in live."));
		adjustSize();
	}

private:
	QLabel *summary = nullptr;
	QVBoxLayout *list = nullptr;
};

QPointer<CheckDialog> g_checkDialog;
} // namespace

void Assistant::showCheck()
{
	if (!d)
		return;
	QList<CheckLine> lines;
	double t = nowSec();

	int mics = 0, games = 0;
	for (auto &[src, m] : d->meters) {
		obs_source_t *s = obs_weak_source_get_source(m->weak);
		if (!s)
			continue;
		Kind k = kindOf(s);
		if ((k == Kind::Mic || k == Kind::Game) && obs_source_active(s)) {
			QString n = nameOf(s);
			bool muted = obs_source_muted(s) || obs_source_get_volume(s) < 0.001f;
			bool heard = t - m->loudAt < 15;
			if (k == Kind::Mic) {
				mics++;
				MicDeviceState dev = micDeviceState(settingString(s, "device_id").toStdString());
				if (muted)
					lines << CheckLine{CheckLevel::Bad, L("Check.MicMuted").arg(n)};
				else if (dev.known && (dev.muted || dev.volumeZero))
					lines << CheckLine{CheckLevel::Bad, L("Check.MicWinMuted").arg(n)};
				else if (m->zeroSince > 0 && t - m->zeroSince > 5)
					lines << CheckLine{CheckLevel::Bad, L("Check.MicSilent").arg(n)};
				else
					lines << CheckLine{CheckLevel::Ok, L("Check.MicOk").arg(n)};
			} else {
				games++;
				if (muted)
					lines << CheckLine{CheckLevel::Bad, L("Check.AudioMuted").arg(n)};
				else
					lines << (heard ? CheckLine{CheckLevel::Ok, L("Check.AudioOk").arg(n)}
							: CheckLine{CheckLevel::Warn, L("Check.AudioQuiet").arg(n)});
			}
		}
		obs_source_release(s);
	}
	if (mics == 0)
		lines << CheckLine{CheckLevel::Bad, L("Check.NoMic")};
	if (games == 0)
		lines << CheckLine{CheckLevel::Warn, L("Check.NoDesktop")};

	SceneScan scan = scanProgram();
	for (obs_source_t *c : scan.cameras) {
		QString n = nameOf(c);
		lines << (d->frozenNow.contains(n) ? CheckLine{CheckLevel::Bad, L("Check.CamFrozen").arg(n)}
						   : CheckLine{CheckLevel::Ok, L("Check.CamOk").arg(n)});
		obs_source_release(c);
	}
	if (scan.gameHooked)
		lines << CheckLine{CheckLevel::Ok, L("Check.Game").arg(cleanTitle(scan.gameTitle, scan.gameExe))};

	obs_source_t *scene = obs_frontend_get_current_scene();
	if (scene) {
		lines << CheckLine{CheckLevel::Info, L("Check.Scene").arg(nameOf(scene))};
		obs_source_release(scene);
	}
	if (!Twitch::instance().linked())
		lines << CheckLine{CheckLevel::Info, L("Check.TwitchHint")};

	// finestra (una sola: se è già aperta si aggiorna)
	if (!g_checkDialog)
		g_checkDialog = new CheckDialog(static_cast<QWidget *>(obs_frontend_get_main_window()));
	g_checkDialog->setLines(lines);
	g_checkDialog->show();
	g_checkDialog->raise();
	g_checkDialog->activateWindow();

	// Titolo e categoria da Twitch (arrivano un attimo dopo)
	if (Twitch::instance().linked()) {
		std::thread([lines]() {
			Twitch::Channel ch = Twitch::instance().channel();
			QMetaObject::invokeMethod(&Assistant::instance(), [lines, ch]() {
				if (!g_checkDialog || !ch.ok)
					return;
				QList<CheckLine> l = lines;
				l << CheckLine{CheckLevel::Info, L("Check.Category").arg(ch.gameName)};
				l << CheckLine{ch.title.trimmed().isEmpty() ? CheckLevel::Warn : CheckLevel::Info,
					       ch.title.trimmed().isEmpty() ? QString::fromUtf8("Titolo della live vuoto")
									    : L("Check.StreamTitle").arg(ch.title)};
				g_checkDialog->setLines(l);
			});
		}).detach();
	}
}

// --- controllo continuo (una volta al secondo) -----------------------------------------------------

static bool collectAudioSource(void *, obs_source_t *src)
{
	if (!(obs_source_get_output_flags(src) & OBS_SOURCE_AUDIO))
		return true;
	if (kindOf(src) == Kind::Other)
		return true;
	auto it = d->meters.find(src);
	if (it != d->meters.end() && obs_weak_source_references_source(it->second->weak, src))
		return true;
	auto *m = new Meter();
	m->weak = obs_source_get_weak_source(src);
	m->loudAt = nowSec();
	d->meters[src] = m; // il vecchio (fonte eliminata) resta in memoria: è piccolissimo
	obs_source_add_audio_capture_callback(src, audioCallback, m);
	return true;
}

void Assistant::tick()
{
	if (!d)
		return;
	double t = nowSec();

	obs_enum_sources(collectAudioSource, nullptr);
	SceneScan scan = scanProgram();
	QString gameExe = scan.gameExe.toLower();
	QString game = cleanTitle(scan.gameTitle, scan.gameExe);

	QStringList mutedTalking, winMuted, silentMics, mutedMedia, mutedGame, wrongCapture;
	bool anyGameLoud = false;
	bool anyGameSource = false;
	bool anyMicActive = false;
	QSet<QString> micDevices;
	for (auto &[ptr, m] : d->meters) {
		obs_source_t *s = obs_weak_source_get_source(m->weak);
		if (!s)
			continue;
		float peak;
		bool got;
		double last;
		{
			std::lock_guard<std::mutex> lock(m->m);
			peak = m->peak;
			m->peak = 0.0f;
			got = m->gotData;
			last = m->lastData;
		}
		float db = toDb(peak);
		bool active = obs_source_active(s);
		bool muted = obs_source_muted(s) || obs_source_get_volume(s) < 0.001f;
		Kind k = kindOf(s);
		QString n = nameOf(s);
		if (db > -55.0f && !muted)
			m->loudAt = t;

		if (k == Kind::Mic) {
			micDevices.insert(settingString(s, "device_id"));
			anyMicActive = anyMicActive || active;
		}
		if (k == Kind::Mic && active) {
			// 1) Parli ma in OBS è mutato (il segnale arriva lo stesso, prima del muto)
			if (muted && db > -40.0f)
				m->mutedTalk = std::min(6.0, m->mutedTalk + 1.0);
			else
				m->mutedTalk = std::max(0.0, m->mutedTalk - 0.5);
			if (!muted)
				m->mutedTalk = 0;
			if (muted && (m->mutedTalk >= 2.0 || (d->shown.contains("mic-muted") && m->mutedTalk > 0)))
				mutedTalking << n;

			// 2) Mutato da Windows o dalla cuffia: lo dice Windows stesso, prima dei filtri di OBS
			//    (il noise gate non c'entra più)
			MicDeviceState dev = micDeviceState(settingString(s, "device_id").toStdString());
			if (dev.known && (dev.muted || dev.volumeZero)) {
				winMuted << n;
				m->zeroSince = 0;
			} else {
				// 3) Il microfono non funziona: OBS non riceve più niente da lui (staccato, spento,
				//    preso da un altro programma). Il silenzio NON è un guasto: microfoni virtuali
				//    (NVIDIA Broadcast, Krisp, Voicemeeter) e quelli col gate mandano zeri esatti
				//    quando non parli, e prima facevano scattare l'avviso.
				bool noData = !got || t - last > 3.0;
				if (!muted && noData) {
					if (m->zeroSince == 0)
						m->zeroSince = t;
				} else {
					m->zeroSince = 0;
				}
				if (m->zeroSince > 0 && t - m->zeroSince >= 20)
					silentMics << n;
			}
		}

		// 4) Video o musica in onda che suona ma è mutato
		if (k == Kind::Media && active) {
			bool playing = obs_source_media_get_state(s) == OBS_MEDIA_STATE_PLAYING;
			if (playing && muted && db > -50.0f)
				m->mutedLoud += 1.0;
			else if (!muted || !playing)
				m->mutedLoud = 0;
			if (m->mutedLoud >= 2.0)
				mutedMedia << n;
		}

		// 5) Audio del gioco
		if (k == Kind::Game && active) {
			QString exe = appCaptureExe(s);
			bool wrong = !exe.isEmpty() && !gameExe.isEmpty() && exe != gameExe && !notAGame(exe);
			if (wrong) {
				wrongCapture << QString("«%1» (%2)").arg(n, exe);
			} else if (exe.isEmpty() || !notAGame(exe)) {
				anyGameSource = true;
				if (muted)
					mutedGame << n;
				else if (t - m->loudAt < 10)
					anyGameLoud = true;
			}
		}
		obs_source_release(s);
	}

	alertIf("mic-muted", !mutedTalking.isEmpty(), L("Assist.MicMutedTalking").arg(mutedTalking.join(", ")));
	alertIf("mic-win-muted", !winMuted.isEmpty(), L("Assist.MicWinMuted").arg(winMuted.join(", ")));
	alertIf("mic-silent", !silentMics.isEmpty(), L("Assist.MicSilent").arg(silentMics.join(", ")));
	alertIf("media-muted", !mutedMedia.isEmpty(), L("Assist.MediaMuted").arg(mutedMedia.join(", ")));

	// 6) Parli ma nella scena in onda non c'è nessun microfono (lo dice Windows, che ti sente lo stesso)
	if (!anyMicActive) {
		if (micDevices.isEmpty())
			micDevices.insert("default");
		bool talking = false;
		for (const QString &id : micDevices) {
			MicDeviceState dev = micDeviceState(id.toStdString());
			if (dev.known && !dev.muted && dev.peak > 0.08f)
				talking = true;
		}
		d->noMicTalk = talking ? std::min(6.0, d->noMicTalk + 1.0) : std::max(0.0, d->noMicTalk - 0.34);
	} else {
		d->noMicTalk = 0;
	}
	QString sceneName;
	if (obs_source_t *cur = obs_frontend_get_current_scene()) {
		sceneName = nameOf(cur);
		obs_source_release(cur);
	}
	// Una volta comparso resta finché non smetti di parlare per un po' (niente lampeggi tra una parola e l'altra)
	bool noMicShown = d->shown.contains("no-mic");
	alertIf("no-mic", !anyMicActive && (d->noMicTalk >= 2.0 || (noMicShown && d->noMicTalk > 0)),
		L("Assist.NoMicInScene").arg(sceneName));

	// Gioco in onda (dopo 20 secondi senza il suo audio)
	if (scan.gameHooked) {
		if (d->gameExe != scan.gameExe) {
			d->gameExe = scan.gameExe;
			d->gameTitle = scan.gameTitle;
			d->hookedSince = t;
		}
		if (obs_frontend_streaming_active())
			d->gameThisLive = true;
		d->unhookedSince = 0;
	} else if (!d->gameExe.isEmpty() || d->unhookedSince == 0) {
		d->gameExe.clear();
		d->gameTitle.clear();
		d->unhookedSince = t;
	}
	// Avviso solo quando l'audio del gioco è davvero spento: fonte mutata, che cattura il programma sbagliato
	// o che non c'è proprio. Se la fonte c'è ed è accesa, un gioco in silenzio per un momento non è un problema.
	bool settled = scan.gameHooked && t - d->hookedSince >= 10;
	(void)anyGameLoud;
	QString gameText;
	bool gameProblem = false;
	if (!wrongCapture.isEmpty()) {
		gameText = L("Assist.GameWrongCapture").arg(game, wrongCapture.join(", "));
		gameProblem = true;
	} else if (!mutedGame.isEmpty()) {
		gameText = L("Assist.GameAudioMuted").arg(game, mutedGame.join(", "));
		gameProblem = true;
	}
	// (niente più avviso «nessuna fonte del gioco»: chi prende il gioco con l'audio del desktop lo sentiva
	// anche quando il gioco era solo in silenzio. Si avvisa solo se la fonte è mutata o cattura il programma sbagliato.)
	(void)anyGameSource;
	alertIf("game-audio", settled && gameProblem, gameText);

	// Fonti con l'immagine ferma
	updateFrozenList(scan.cameras);
	QStringList frozenNames;
	for (obs_source_t *c : scan.cameras) {
		if (d->frozenNow.contains(nameOf(c)))
			frozenNames << nameOf(c);
		obs_source_release(c);
	}
	alertIf("frozen", !frozenNames.isEmpty(), L("Assist.Frozen").arg(frozenNames.join(", ")));

	// Live saltata: OBS si sta ricollegando, oppure la diretta si è chiusa da sola (avviso per 2 minuti)
	{
		bool reconnecting = false;
		if (obs_output_t *out = obs_frontend_get_streaming_output()) {
			reconnecting = obs_output_reconnecting(out);
			obs_output_release(out);
		}
		qint64 since = streamDroppedAt ? QDateTime::currentSecsSinceEpoch() - streamDroppedAt : -1;
		bool dropped = since >= 0 && since < 120 && !obs_frontend_streaming_active();
		alertIf("stream-dropped", reconnecting || dropped,
			reconnecting ? L("Assist.StreamReconnecting") : L("Assist.StreamDropped"));
	}

	if (d->enabled)
		categoryCheck();
	if (d->checkUntil > 0 && t > d->checkUntil) {
		d->checkUntil = 0;
		removeCard("check");
	}
	placeOverlay();
}

static void frontendEvent(enum obs_frontend_event event, void *)
{
	if (!d)
		return;
	if (event == OBS_FRONTEND_EVENT_STREAMING_STARTED) {
		d->gameThisLive = !d->gameExe.isEmpty();
		d->declined.clear();
		d->nextCategoryCheck = nowSec() + 20;
		if (d->enabled)
			QTimer::singleShot(4000, &Assistant::instance(), []() { Assistant::instance().showCheck(); });
	} else if (event == OBS_FRONTEND_EVENT_STREAMING_STOPPED) {
		removeCard("category");
		d->gameThisLive = false;
	}
}

void Assistant::start()
{
	if (d)
		return;
	d = new AssistantPrivate();
	QFile f(settingsPath());
	if (f.open(QIODevice::ReadOnly)) {
		QJsonObject o = QJsonDocument::fromJson(f.readAll()).object();
		d->enabled = o.value("enabled").toBool(true);
		d->gamePopup = o.value("gamePopup").toBool(true);
	}

	auto *main = static_cast<QWidget *>(obs_frontend_get_main_window());
	d->overlay = new QWidget(main, Qt::Tool | Qt::FramelessWindowHint | Qt::WindowDoesNotAcceptFocus);
	d->overlay->setAttribute(Qt::WA_ShowWithoutActivating);
	d->overlay->setAttribute(Qt::WA_TranslucentBackground);
	d->overlay->setFixedWidth(380);
	d->cards = new QVBoxLayout(d->overlay);
	d->cards->setContentsMargins(0, 0, 0, 0);
	d->cards->setSpacing(6);

	d->timer = new QTimer(this);
	connect(d->timer, &QTimer::timeout, this, [this]() { tick(); });
	d->timer->start(1000);
	obs_frontend_add_event_callback(frontendEvent, nullptr);
	d->frozenThread = std::thread(frozenLoop);
}

void Assistant::shutdown()
{
	if (!d)
		return;
	{
		std::lock_guard<std::mutex> lock(d->cvMutex);
		d->stop = true;
	}
	d->cv.notify_all();
	if (d->frozenThread.joinable())
		d->frozenThread.join();
	updateFrozenList({});
	for (auto &[ptr, m] : d->meters) {
		if (obs_source_t *s = obs_weak_source_get_source(m->weak)) {
			obs_source_remove_audio_capture_callback(s, audioCallback, m);
			obs_source_release(s);
		}
		obs_weak_source_release(m->weak);
		// m resta: potrebbe arrivare ancora un ultimo pezzo di audio
	}
	delete d->timer;
	delete d->popup.data();
	delete d->overlay.data();
	micDeviceRelease();
	delete d;
	d = nullptr;
}

void Assistant::unload()
{
	shutdown();
	obs_frontend_remove_event_callback(frontendEvent, nullptr);
}
