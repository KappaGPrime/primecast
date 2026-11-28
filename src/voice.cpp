#include "voice.hpp"
#include "assistant.hpp"
#include "media_tools.hpp"
#include "twitch.hpp"

#include <obs-frontend-api.h>
#include <obs-module.h>
#include <plugin-support.h>
#include <media-io/audio-io.h>

#include <QDateTime>
#include <QDir>
#include <QDockWidget>
#include <QInputDialog>
#include <QLineEdit>
#include <QMainWindow>
#include <QFile>
#include <QFileInfo>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QList>
#include <QMetaObject>
#include <QPair>
#include <QRegularExpression>
#include <QStringList>
#include <QTimer>

#include <algorithm>
#include <condition_variable>
#include <cstring>
#include <functional>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#ifdef _WIN32
#include <windows.h>
#endif

// Riconoscimento vocale offline con Vosk (modello italiano leggero, ~50 MB, scaricato la prima volta).
// Ascolta il microfono di OBS (non quello predefinito di Windows), anche quando in OBS è mutato.

namespace {

const char *VOSK_URL = "https://github.com/alphacep/vosk-api/releases/download/v0.3.45/vosk-win64-0.3.45.zip";
const char *MODEL_URL = "https://alphacephei.com/vosk/models/vosk-model-small-it-0.22.zip";

QString L(const char *key)
{
	return QString::fromUtf8(obs_module_text(key));
}

QString settingsPath()
{
	char *path = obs_module_config_path("voice.json");
	QString out = QString::fromUtf8(path ? path : "");
	bfree(path);
	return out;
}

// --- Vosk caricato a mano (niente librerie in più nel plugin) ------------------------------------

struct VoskApi {
	void *(*model_new)(const char *) = nullptr;
	void (*model_free)(void *) = nullptr;
	void *(*recognizer_new)(void *, float) = nullptr;
	void *(*recognizer_new_grm)(void *, float, const char *) = nullptr;
	int (*accept_s)(void *, const short *, int) = nullptr;
	const char *(*result)(void *) = nullptr;
	void (*recognizer_free)(void *) = nullptr;
	void (*set_log_level)(int) = nullptr;
	void (*set_words)(void *, int) = nullptr;
	bool ok() const { return model_new && model_free && recognizer_new && accept_s && result && recognizer_free; }
};

VoskApi vosk;

#ifdef _WIN32
bool loadVosk(const QString &dir)
{
	static HMODULE lib = nullptr;
	if (!lib) {
		std::wstring path = QDir::toNativeSeparators(dir + "/libvosk.dll").toStdWString();
		lib = LoadLibraryExW(path.c_str(), nullptr, LOAD_WITH_ALTERED_SEARCH_PATH);
		if (!lib)
			return false;
		vosk.model_new = (decltype(vosk.model_new))GetProcAddress(lib, "vosk_model_new");
		vosk.model_free = (decltype(vosk.model_free))GetProcAddress(lib, "vosk_model_free");
		vosk.recognizer_new = (decltype(vosk.recognizer_new))GetProcAddress(lib, "vosk_recognizer_new");
		vosk.recognizer_new_grm =
			(decltype(vosk.recognizer_new_grm))GetProcAddress(lib, "vosk_recognizer_new_grm");
		vosk.accept_s = (decltype(vosk.accept_s))GetProcAddress(lib, "vosk_recognizer_accept_waveform_s");
		vosk.result = (decltype(vosk.result))GetProcAddress(lib, "vosk_recognizer_result");
		vosk.recognizer_free = (decltype(vosk.recognizer_free))GetProcAddress(lib, "vosk_recognizer_free");
		vosk.set_log_level = (decltype(vosk.set_log_level))GetProcAddress(lib, "vosk_set_log_level");
		vosk.set_words = (decltype(vosk.set_words))GetProcAddress(lib, "vosk_recognizer_set_words");
		if (vosk.set_log_level)
			vosk.set_log_level(-1);
	}
	return vosk.ok();
}
#else
bool loadVosk(const QString &)
{
	return false;
}
#endif

// --- comprensione della frase ------------------------------------------------------------------

QString speakable(const QString &name)
{
	QString s = name.toLower();
	s.replace(QRegularExpression("[^\\p{L}\\p{N}]+"), " ");
	return s.simplified();
}

// Chiave "fonetica" all'italiana, per confrontare nomi inglesi con come li scrive il modello italiano.
QString phonetic(const QString &name)
{
	QString s = speakable(name);
	s.remove(' ');
	const QList<QPair<QString, QString>> rules = {{"ph", "f"}, {"th", "t"}, {"sh", "sc"}, {"ch", "c"}, {"ck", "c"},
						      {"k", "c"},  {"q", "c"},  {"w", "u"},   {"y", "i"},  {"x", "s"},
						      {"j", "g"},  {"h", ""},   {"ee", "i"},  {"oo", "u"}, {"ea", "i"}};
	for (const auto &r : rules)
		s.replace(r.first, r.second);
	QString out;
	for (QChar c : s)
		if (out.isEmpty() || out.back() != c)
			out += c;
	return out;
}

int distance(const QString &a, const QString &b)
{
	std::vector<int> prev(b.size() + 1), cur(b.size() + 1);
	for (int j = 0; j <= (int)b.size(); j++)
		prev[j] = j;
	for (int i = 1; i <= (int)a.size(); i++) {
		cur[0] = i;
		for (int j = 1; j <= (int)b.size(); j++)
			cur[j] = std::min({prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (a[i - 1] == b[j - 1] ? 0 : 1)});
		std::swap(prev, cur);
	}
	return prev[b.size()];
}

const QStringList NUMBERS = {"uno",      "due",    "tre",         "quattro",  "cinque",     "sei",     "sette",
			     "otto",     "nove",   "dieci",       "undici",   "dodici",     "tredici", "quattordici",
			     "quindici", "sedici", "diciassette", "diciotto", "diciannove", "venti"};

int numberOf(const QString &w)
{
	if (w == "una" || w == "primo" || w == "prima")
		return 1;
	int i = (int)NUMBERS.indexOf(w);
	if (i >= 0)
		return i + 1;
	bool ok = false;
	int n = w.toInt(&ok);
	return ok ? n : 0;
}

QStringList sceneNames()
{
	QStringList out;
	struct obs_frontend_source_list list = {};
	obs_frontend_get_scenes(&list);
	for (size_t i = 0; i < list.sources.num; i++)
		out << QString::fromUtf8(obs_source_get_name(list.sources.array[i]));
	obs_frontend_source_list_free(&list);
	return out;
}

// --- motore ------------------------------------------------------------------------------------

struct Engine {
	std::thread thread;
	std::mutex mutex;
	std::condition_variable cv;
	std::vector<short> buffer;
	bool stop = false;
	std::string grammar; // parole ammesse (JSON): il riconoscimento sceglie solo tra queste
	bool grammarChanged = false;
	obs_weak_source_t *mic = nullptr; // fonte da cui si ascolta
	uint32_t rate = 48000;
	// Ricampionamento a 16 kHz (quello del modello): media dei campioni di ogni intervallo
	double step = 3.0;
	double pos = 0.0;
	double next = 3.0;
	float acc = 0.0f;
	int count = 0;
};

Engine *engine = nullptr;

void micCallback(void *param, obs_source_t *, const struct audio_data *data, bool)
{
	auto *e = static_cast<Engine *>(param);
	const float *p = (const float *)data->data[0];
	if (!p)
		return;
	std::lock_guard<std::mutex> lock(e->mutex);
	if (e->buffer.size() > 16000 * 10) // il motore è rimasto indietro: si butta il vecchio
		e->buffer.clear();
	for (uint32_t i = 0; i < data->frames; i++) {
		e->acc += p[i];
		e->count++;
		e->pos += 1.0;
		if (e->pos < e->next)
			continue;
		e->next += e->step;
		float v = e->acc / (float)e->count * 32767.0f;
		e->acc = 0.0f;
		e->count = 0;
		v = v > 32767.0f ? 32767.0f : (v < -32768.0f ? -32768.0f : v);
		e->buffer.push_back((short)v);
	}
	if (e->pos > 1e9) { // niente numeri enormi dopo ore di ascolto
		e->pos -= 1e9;
		e->next -= 1e9;
	}
	e->cv.notify_one();
}

// Il microfono da ascoltare: quello in onda se c'è, altrimenti un qualunque microfono di OBS
// (così i comandi funzionano anche nelle scene senza microfono, es. il timer).
bool firstMic(void *param, obs_source_t *src)
{
	const char *id = obs_source_get_unversioned_id(src);
	if (!id || strcmp(id, "wasapi_input_capture") != 0)
		return true;
	auto **found = static_cast<obs_source_t **>(param);
	if (obs_source_active(src)) {
		*found = src;
		return false;
	}
	if (!*found)
		*found = src;
	return true;
}

bool setMicMuted(void *param, obs_source_t *src)
{
	const char *id = obs_source_get_unversioned_id(src);
	if (id && strcmp(id, "wasapi_input_capture") == 0 && obs_source_active(src))
		obs_source_set_muted(src, *static_cast<bool *>(param));
	return true;
}

// Tutte le parole dei comandi (varianti comprese)
// Una sola parola d'inizio, lunga e chiara: le lettere ("o", "bi", "esse") facevano scattare comandi
// a caso mentre si parlava.
const QStringList WAKE_WORDS = {"regia"};
const QStringList MIC_WORDS = {"microfono",  "muto",     "muta",    "smuta",     "spegni",  "disattiva",
			       "disabilita", "togli",    "chiudi",  "silenzia",  "blocca",  "accendi",
			       "attiva",     "riattiva", "abilita", "riabilita", "rimetti", "riaccendi",
			       "apri",       "sblocca",  "il",      "lo",        "al",      "metti"};
const QStringList SCENE_WORDS = {"scena",  "scene", "metti",  "mettimi", "cambia", "cambiami", "seleziona",
				 "passa",  "vai",   "mostra", "apri",    "porta",  "portami",  "la",
				 "a",      "alla",  "al",     "sulla",   "sul",    "su",       "nella",
				 "numero", "in",    "di",     "una",     "primo",  "prima"};

} // namespace

// ------------------------------------------------------------------------------------------------

void Voice::updateGrammar()
{
	if (!engine)
		return;
	QStringList scenes = sceneNames();
	QString key = scenes.join('\n');
	if (key == sceneKey)
		return;
	sceneKey = key;
	QStringList words = WAKE_WORDS + MIC_WORDS + SCENE_WORDS + NUMBERS;
	for (const QString &sc : scenes)
		words += speakable(sc).split(' ', Qt::SkipEmptyParts);
	words.removeDuplicates();
	QJsonArray arr;
	for (const QString &w : words)
		arr.append(w);
	arr.append("[unk]"); // tutto il resto (il parlato normale) finisce qui e viene ignorato
	std::string g = QJsonDocument(arr).toJson(QJsonDocument::Compact).toStdString();
	std::lock_guard<std::mutex> lock(engine->mutex);
	engine->grammar = g;
	engine->grammarChanged = true;
}

Voice &Voice::instance()
{
	static Voice v;
	return v;
}

void Voice::start()
{
	if (started)
		return;
	started = true;
	QFile f(settingsPath());
	if (f.open(QIODevice::ReadOnly))
		on = QJsonDocument::fromJson(f.readAll()).object().value("enabled").toBool(false);
	timer = new QTimer(this);
	// Se cambia il microfono in onda ci si sposta su quello nuovo; se cambiano le scene, le parole
	connect(timer, &QTimer::timeout, this, [this]() { attachMic(); });
	timer->start(3000);
	if (on)
		QTimer::singleShot(3000, this, [this]() { startEngine(); });
}

void Voice::shutdown()
{
	stopEngine();
	if (timer)
		timer->stop();
}

void Voice::setEnabled(bool enable)
{
	on = enable;
	QJsonObject o;
	o["enabled"] = on;
	QFile f(settingsPath());
	if (f.open(QIODevice::WriteOnly | QIODevice::Truncate))
		f.write(QJsonDocument(o).toJson());
	if (on) {
		startEngine();
	} else {
		stopEngine();
		setStatus(L("Voice.Off"));
	}
}

void Voice::setStatus(const QString &text)
{
	statusText = text;
	emit statusChanged();
}

void Voice::attachMic()
{
	if (!engine)
		return;
	obs_source_t *src = nullptr;
	obs_enum_sources(firstMic, &src);
	if (engine->mic && src && obs_weak_source_references_source(engine->mic, src))
		return;
	if (engine->mic) {
		if (obs_source_t *old = obs_weak_source_get_source(engine->mic)) {
			obs_source_remove_audio_capture_callback(old, micCallback, engine);
			obs_source_release(old);
		}
		obs_weak_source_release(engine->mic);
		engine->mic = nullptr;
	}
	if (!src) {
		micName.clear();
		if (ready)
			setStatus(L("Voice.NoMic"));
		return;
	}
	engine->mic = obs_source_get_weak_source(src);
	obs_source_add_audio_capture_callback(src, micCallback, engine);
	micName = QString::fromUtf8(obs_source_get_name(src));
	if (ready)
		setStatus(L("Voice.Listening").arg(micName));
}

void Voice::startEngine()
{
	if (engine)
		return;
	engine = new Engine();
	struct obs_audio_info ai;
	if (obs_get_audio_info(&ai))
		engine->rate = ai.samples_per_sec;
	engine->step = engine->rate / 16000.0;
	engine->next = engine->step;
	ready = false;
	setStatus(L("Voice.Starting"));
	attachMic();
	sceneKey.clear();
	updateGrammar();

	Engine *e = engine;
	e->thread = std::thread([this, e]() {
		auto status = [this](const QString &t) {
			QMetaObject::invokeMethod(this, [this, t]() { setStatus(t); });
		};
		QString base = media::toolsDirPath();
		QString libDir = base + "/vosk";
		QString modelDir = base + "/vosk-model-it";
		QString err;
		if (!QFileInfo(libDir + "/libvosk.dll").isFile() &&
		    !media::downloadAndExtract(
			    VOSK_URL, libDir, [&](int pct) { status(L("Voice.Downloading").arg(pct)); }, err)) {
			status(L("Voice.DownloadFailed").arg(err));
			return;
		}
		if (!QFileInfo(modelDir + "/conf").isDir() &&
		    !media::downloadAndExtract(
			    MODEL_URL, modelDir, [&](int pct) { status(L("Voice.DownloadingModel").arg(pct)); }, err)) {
			status(L("Voice.DownloadFailed").arg(err));
			return;
		}
		if (!loadVosk(libDir)) {
			status(L("Voice.Error").arg("libvosk"));
			return;
		}
		status(L("Voice.Loading"));
		void *model = vosk.model_new(QDir::toNativeSeparators(modelDir).toUtf8().constData());
		if (!model) {
			status(L("Voice.Error").arg("modello"));
			return;
		}
		// Con l'elenco delle parole (comandi, numeri, nomi delle scene) capisce molto meglio
		auto makeRecognizer = [&]() -> void * {
			std::string g;
			{
				std::lock_guard<std::mutex> lock(e->mutex);
				g = e->grammar;
				e->grammarChanged = false;
			}
			void *r = vosk.recognizer_new(model, 16000.0f); // vocabolario completo (titoli, categorie)
			if (r && vosk.set_words)
				vosk.set_words(r, 1); // sicurezza di ogni parola, per scartare i dubbi
			return r;
		};
		void *rec = makeRecognizer();
		QMetaObject::invokeMethod(this, [this]() {
			ready = true;
			setStatus(micName.isEmpty() ? L("Voice.NoMic") : L("Voice.Listening").arg(micName));
		});
		std::vector<short> chunk;
		while (true) {
			{
				std::unique_lock<std::mutex> lock(e->mutex);
				e->cv.wait_for(lock, std::chrono::milliseconds(200),
					       [e] { return e->stop || !e->buffer.empty(); });
				if (e->stop)
					break;
				chunk.swap(e->buffer);
			}
			bool rebuild;
			{
				std::lock_guard<std::mutex> lock(e->mutex);
				rebuild = e->grammarChanged;
			}
			if (rebuild) {
				vosk.recognizer_free(rec);
				rec = makeRecognizer();
			}
			if (chunk.empty())
				continue;
			if (vosk.accept_s(rec, chunk.data(), (int)chunk.size())) {
				QJsonObject r = QJsonDocument::fromJson(QByteArray(vosk.result(rec))).object();
				QString text = r.value("text").toString().trimmed();
				// Un comando vale solo se la frase inizia con «regia», detta in modo chiaro.
				// (Il resto della frase si capisce per intero: serve per titoli e categorie.)
				QJsonArray list = r.value("result").toArray();
				bool trusted = false;
				if (!list.isEmpty()) {
					QJsonObject w = list.at(0).toObject();
					QString first = w.value("word").toString();
					trusted = (first == "regia" || first == "reggia") &&
						  w.value("conf").toDouble() >= 0.85;
				}
				if (!text.isEmpty())
					QMetaObject::invokeMethod(this,
								  [this, text, trusted]() { handle(text, trusted); });
			}
			chunk.clear();
		}
		vosk.recognizer_free(rec);
		vosk.model_free(model);
	});
}

void Voice::stopEngine()
{
	if (!engine)
		return;
	if (engine->mic) {
		if (obs_source_t *src = obs_weak_source_get_source(engine->mic)) {
			obs_source_remove_audio_capture_callback(src, micCallback, engine);
			obs_source_release(src);
		}
		obs_weak_source_release(engine->mic);
		engine->mic = nullptr;
	}
	{
		std::lock_guard<std::mutex> lock(engine->mutex);
		engine->stop = true;
	}
	engine->cv.notify_all();
	if (engine->thread.joinable())
		engine->thread.join();
	delete engine;
	engine = nullptr;
	ready = false;
}

// ================================================================================================
// Comandi: «Regia, …»
// ================================================================================================

namespace {

QString norm(const QString &s)
{
	return speakable(s);
}

// Primo verbo che compare nella frase: decide se accendere (true) o spegnere (false).
int verbSense(const QStringList &words)
{
	static const QStringList on = {"avvia",     "inizia",   "comincia",  "parti",     "partire",   "attiva",
				       "abilita",   "riattiva", "riabilita", "accendi",   "riaccendi", "apri",
				       "mostra",    "rimetti",  "sblocca",   "smuta",     "vai",       "fai",
				       "metti",     "fammi",    "attivami",  "abilitami", "aprimi",    "mostrami",
				       "accendimi", "avviami"};
	static const QStringList off = {"termina",   "ferma",      "chiudi",  "stoppa",   "interrompi",  "spegni",
					"disattiva", "disabilita", "finisci", "concludi", "nascondi",    "togli",
					"muta",      "silenzia",   "blocca",  "chiudimi", "disattivami", "disabilitami",
					"spegnimi",  "nascondimi", "toglimi", "fermami",  "terminami"};
	for (const QString &w : words) {
		if (on.contains(w))
			return 1;
		if (off.contains(w))
			return 0;
	}
	return -1;
}

// Testo dopo una parola chiave, senza le parole di collegamento iniziali.
QString after(const QStringList &words, const QStringList &keys)
{
	static const QStringList filler = {"in",      "a", "la",  "il",    "lo",    "di",   "su", "con", "che", "sia",
					   "diventa", "e", "per", "nuova", "nuovo", "come", "le", "i",   "gli"};
	int at = -1;
	for (int i = 0; i < (int)words.size(); i++)
		if (keys.contains(words[i])) {
			at = i;
			break;
		}
	if (at < 0)
		return QString();
	QStringList rest = words.mid(at + 1);
	while (!rest.isEmpty() && filler.contains(rest.first()))
		rest.removeFirst();
	return rest.join(' ');
}

// Il nome più simile tra quelli dati (-1 se nessuno è abbastanza vicino).
int bestMatch(const QString &said, const QStringList &names, double minimum = 0.6)
{
	QString key = phonetic(said);
	if (key.isEmpty())
		return -1;
	int best = -1;
	double bestSim = 0;
	for (int i = 0; i < (int)names.size(); i++) {
		QString k = phonetic(names[i]);
		if (k.isEmpty())
			continue;
		double sim = 1.0 - (double)distance(key, k) / (double)std::max(key.size(), k.size());
		// Anche "contiene": «chat» trova «Chat di Twitch»
		if (k.contains(key) && key.size() >= 3)
			sim = std::max(sim, 0.8);
		if (sim > bestSim) {
			bestSim = sim;
			best = i;
		}
	}
	return bestSim >= minimum ? best : -1;
}

QString micon()
{
	return QString::fromUtf8("\U0001f399️ ");
}

struct AudioPick {
	QStringList names;
	std::vector<obs_source_t *> sources;
};

bool collectAudio(void *param, obs_source_t *src)
{
	if (!(obs_source_get_output_flags(src) & OBS_SOURCE_AUDIO))
		return true;
	auto *p = static_cast<AudioPick *>(param);
	p->names << QString::fromUtf8(obs_source_get_name(src));
	p->sources.push_back(obs_source_get_ref(src));
	return true;
}

struct ItemPick {
	QStringList names;
	std::vector<obs_sceneitem_t *> items;
};

bool collectItem(obs_scene_t *, obs_sceneitem_t *item, void *param)
{
	auto *p = static_cast<ItemPick *>(param);
	p->names << QString::fromUtf8(obs_source_get_name(obs_sceneitem_get_source(item)));
	obs_sceneitem_addref(item);
	p->items.push_back(item);
	if (obs_scene_t *group = obs_group_from_source(obs_sceneitem_get_source(item)))
		obs_scene_enum_items(group, collectItem, param);
	return true;
}

} // namespace

// Azione importante (diretta, registrazione, categoria, titolo): riquadro con conto alla rovescia e
// tasto Annulla, così un comando capito male si ferma in tempo.
void Voice::confirmAction(const QString &text, int seconds, std::function<void()> action, bool editable)
{
	cancelPending();
	pendingAction = std::move(action);
	pendingText = text;
	pendingLeft = seconds;
	auto update = [this]() {
		Assistant::instance().showPrompt(
			"voice-action", pendingText + "\n" + L("Voice.Countdown").arg(pendingLeft),
			pendingEditable ? QStringList{L("Voice.Now"), L("Voice.Edit"), L("Voice.Cancel")}
					: QStringList{L("Voice.Now"), L("Voice.Cancel")},
			[this](int button) {
				if (button == 0)
					runPending();
				else if (pendingEditable && button == 1)
					editPending();
				else
					cancelPending();
			});
	};
	pendingEditable = editable;
	update();
	if (!pendingTimer) {
		pendingTimer = new QTimer(this);
		connect(pendingTimer, &QTimer::timeout, this, [this, update]() {
			if (--pendingLeft <= 0)
				runPending();
			else
				update();
		});
	}
	pendingTimer->start(1000);
}

void Voice::runPending()
{
	if (pendingTimer)
		pendingTimer->stop();
	Assistant::instance().hidePrompt("voice-action");
	auto action = std::move(pendingAction);
	pendingAction = nullptr;
	if (action)
		action();
}

void Voice::cancelPending()
{
	if (pendingTimer)
		pendingTimer->stop();
	pendingAction = nullptr;
	pendingEditMode = 0;
	Assistant::instance().hidePrompt("voice-action");
}

void Voice::editPending()
{
	if (pendingTimer)
		pendingTimer->stop();
	auto *main = static_cast<QWidget *>(obs_frontend_get_main_window());
	bool ok = false;
	QString text = QInputDialog::getText(main, L("Voice.EditTitle"), L("Voice.EditLabel"), QLineEdit::Normal,
					     pendingValue, &ok);
	if (!ok) {
		cancelPending();
		return;
	}
	pendingValue = text;
	int mode = pendingEditMode;
	cancelPending();
	if (mode == 1)
		applyTitle(text, true);
	else if (mode == 2)
		applyCategory(text, true);
}

void Voice::applyTitle(const QString &title, bool now)
{
	QString t = title.trimmed();
	if (t.isEmpty())
		return;
	auto save = [this, t]() {
		std::thread([this, t]() {
			bool ok = Twitch::instance().setTitle(t);
			QMetaObject::invokeMethod(this, [ok, t]() {
				Assistant::instance().toast(ok ? L("Voice.TitleDone").arg(t) : L("Voice.TwitchFailed"));
			});
		}).detach();
	};
	if (now) {
		save();
		return;
	}
	confirmAction(L("Voice.TitleAsk").arg(t), 5, save, true);
	pendingValue = t;
	pendingEditMode = 1;
}

void Voice::applyCategory(const QString &said, bool now)
{
	QString query = said.trimmed();
	if (query.isEmpty())
		return;
	Assistant::instance().toast(micon() + L("Voice.Searching").arg(query));
	std::thread([this, query, now]() {
		Twitch::Category cat = Twitch::instance().search(query);
		QMetaObject::invokeMethod(this, [this, cat, query, now]() {
			if (cat.id.isEmpty()) {
				Assistant::instance().toast(L("Voice.CategoryNotFound").arg(query));
				return;
			}
			auto save = [this, cat]() {
				std::thread([this, cat]() {
					bool ok = Twitch::instance().setCategory(cat.id);
					QMetaObject::invokeMethod(this, [ok, cat]() {
						Assistant::instance().toast(ok ? L("Voice.CategoryDone").arg(cat.name)
									       : L("Voice.TwitchFailed"));
					});
				}).detach();
			};
			if (now) {
				save();
				return;
			}
			confirmAction(L("Voice.CategoryAsk").arg(cat.name, query), 5, save, true);
			pendingValue = query;
			pendingEditMode = 2;
		});
	}).detach();
}

// Dopo «Regia, cambia il titolo» senza dire quale: la frase successiva (senza «regia») è il titolo.
void Voice::startDictation(int mode)
{
	cancelPending();
	dictationMode = mode;
	dictationUntil = QDateTime::currentMSecsSinceEpoch() + 15000;
	Assistant::instance().showPrompt("voice-action",
					 micon() + L(mode == 1 ? "Voice.SayTitle" : "Voice.SayCategory"),
					 {L("Voice.Cancel")}, [this](int) {
						 dictationMode = 0;
						 Assistant::instance().hidePrompt("voice-action");
					 });
}

void Voice::handle(const QString &heard, bool trusted)
{
	if (!on)
		return;
	QString text = QString(heard).remove("[unk]").simplified().toLower();
	if (!text.isEmpty() && ready)
		setStatus(L("Voice.Listening").arg(micName) + "\n" + L("Voice.LastHeard").arg(text) +
			  (trusted || dictationMode ? QString() : " " + L("Voice.Ignored")));
	if (text.isEmpty())
		return;

	// Titolo o categoria dettati dopo la richiesta
	if (dictationMode && !trusted) {
		int mode = dictationMode;
		dictationMode = 0;
		Assistant::instance().hidePrompt("voice-action");
		if (QDateTime::currentMSecsSinceEpoch() > dictationUntil)
			return;
		if (mode == 1)
			applyTitle(text, false);
		else
			applyCategory(text, false);
		return;
	}
	if (!trusted)
		return;
	dictationMode = 0;

	qint64 nowMs = QDateTime::currentMSecsSinceEpoch();
	if (nowMs - lastCommandMs < 1500)
		return;
	QStringList words = text.split(' ', Qt::SkipEmptyParts);
	words.removeFirst(); // «regia»
	if (words.isEmpty())
		return;
	auto has = [&](std::initializer_list<const char *> list) {
		for (const char *w : list)
			if (words.contains(QString::fromUtf8(w)))
				return true;
		return false;
	};
	int sense = verbSense(words);
	lastCommandMs = nowMs;

	// Annulla quello che sta per succedere
	if (has({"annulla", "lascia", "stop"}) && words.size() <= 3) {
		cancelPending();
		dictationMode = 0;
		Assistant::instance().toast(micon() + L("Voice.Cancelled"));
		return;
	}

	// Diretta
	if (has({"trasmissione", "diretta", "live", "streaming", "stream"})) {
		bool start = sense != 0;
		bool active = obs_frontend_streaming_active();
		if (start == active) {
			Assistant::instance().toast(micon() + L(active ? "Voice.AlreadyLive" : "Voice.AlreadyOff"));
			return;
		}
		confirmAction(micon() + L(start ? "Voice.StreamStart" : "Voice.StreamStop"), 3, [start]() {
			if (start)
				obs_frontend_streaming_start();
			else
				obs_frontend_streaming_stop();
		});
		return;
	}

	// Registrazione
	if (has({"registrazione", "registra", "registrare"})) {
		bool start = sense != 0;
		if (start == obs_frontend_recording_active())
			return;
		confirmAction(micon() + L(start ? "Voice.RecordStart" : "Voice.RecordStop"), 3, [start]() {
			if (start)
				obs_frontend_recording_start();
			else
				obs_frontend_recording_stop();
		});
		return;
	}

	// Modalità studio
	if (has({"studio"})) {
		bool enable = sense != 0;
		obs_frontend_set_preview_program_mode(enable);
		Assistant::instance().toast(micon() + L(enable ? "Voice.StudioOn" : "Voice.StudioOff"));
		return;
	}

	// Categoria e titolo di Twitch
	if (has({"categoria", "gioco"}) && !has({"scena", "fonte"})) {
		if (!Twitch::instance().linked()) {
			Assistant::instance().toast(L("Voice.NeedTwitch"));
			return;
		}
		QString what = after(words, {"categoria"});
		if (what.isEmpty())
			startDictation(2);
		else
			applyCategory(what, false);
		return;
	}
	if (has({"titolo"})) {
		if (!Twitch::instance().linked()) {
			Assistant::instance().toast(L("Voice.NeedTwitch"));
			return;
		}
		QString what = after(words, {"titolo"});
		if (what.isEmpty())
			startDictation(1);
		else
			applyTitle(what, false);
		return;
	}

	// Pannelli di OBS (chat, scene, statistiche, Prime Broadcaster, ...)
	if (has({"pannello", "pannelli", "finestra"})) {
		QString what = after(words, {"pannello", "pannelli", "finestra"});
		auto *main = static_cast<QMainWindow *>(obs_frontend_get_main_window());
		QList<QDockWidget *> docks = main ? main->findChildren<QDockWidget *>() : QList<QDockWidget *>();
		QStringList titles;
		for (QDockWidget *dw : docks)
			titles << dw->windowTitle();
		// "statistiche" → "Statistiche", "chat" → "Chat", "audio" → "Mixer audio", ...
		int i = bestMatch(what, titles);
		if (i < 0) {
			Assistant::instance().toast(L("Voice.PanelNotFound").arg(what));
			return;
		}
		bool show = sense != 0;
		docks[i]->setVisible(show);
		if (show) {
			docks[i]->raise();
			docks[i]->activateWindow();
		}
		Assistant::instance().toast(micon() +
					    L(show ? "Voice.PanelShown" : "Voice.PanelHidden").arg(titles[i]));
		return;
	}

	// Microfono
	if (has({"microfono", "muto", "smuta"})) {
		bool unmute = (has({"togli"}) && has({"muto"})) || has({"smuta"}) || sense == 1;
		if (has({"metti"}) && has({"muto"}))
			unmute = false;
		if (sense < 0 && !has({"muto", "smuta"}))
			return;
		bool mute = !unmute;
		obs_enum_sources(setMicMuted, &mute);
		Assistant::instance().toast(micon() + L(mute ? "Voice.DidMicOff" : "Voice.DidMicOn"));
		return;
	}

	// Fonti: «disattiva la fonte audio Discord», «nascondi la fonte cattura schermo»
	if (has({"fonte", "fonti", "sorgente"})) {
		if (sense < 0)
			return;
		bool audio = has({"audio"});
		QString what = after(words, audio ? QStringList{"audio"} : QStringList{"fonte", "fonti", "sorgente"});
		bool enable = sense == 1;
		// Prima le fonti della scena in onda (mostra/nascondi), poi quelle audio (muto)
		if (!audio) {
			ItemPick items;
			if (obs_source_t *cur = obs_frontend_get_current_scene()) {
				if (obs_scene_t *sc = obs_scene_from_source(cur))
					obs_scene_enum_items(sc, collectItem, &items);
				obs_source_release(cur);
			}
			int i = bestMatch(what, items.names);
			if (i >= 0)
				obs_sceneitem_set_visible(items.items[i], enable);
			for (obs_sceneitem_t *it : items.items)
				obs_sceneitem_release(it);
			if (i >= 0) {
				Assistant::instance().toast(
					micon() +
					L(enable ? "Voice.SourceShown" : "Voice.SourceHidden").arg(items.names[i]));
				return;
			}
		}
		AudioPick sources;
		obs_enum_sources(collectAudio, &sources);
		int i = bestMatch(what, sources.names);
		if (i >= 0)
			obs_source_set_muted(sources.sources[i], !enable);
		for (obs_source_t *src : sources.sources)
			obs_source_release(src);
		if (i >= 0)
			Assistant::instance().toast(
				micon() + L(enable ? "Voice.AudioOn" : "Voice.AudioOff").arg(sources.names[i]));
		else
			Assistant::instance().toast(L("Voice.SourceNotFound").arg(what));
		return;
	}

	// Scena: serve la parola «scena» (es. «regia, metti la scena due», «regia, scena gioco»)
	if (has({"scena", "scene"})) {
		QString what = after(words, {"scena", "scene"});
		QStringList w2 = what.split(' ', Qt::SkipEmptyParts);
		if (!w2.isEmpty() && w2.first() == "numero")
			w2.removeFirst();
		QStringList scenes = sceneNames();
		int index = -1;
		if (w2.size() == 1 && numberOf(w2[0]) > 0)
			index = numberOf(w2[0]) - 1;
		if (index < 0)
			index = bestMatch(w2.join(' '), scenes);
		if (index < 0 || index >= (int)scenes.size()) {
			Assistant::instance().toast(L("Voice.NotUnderstood").arg(text));
			return;
		}
		obs_source_t *scene = obs_get_source_by_name(scenes[index].toUtf8().constData());
		if (scene) {
			obs_frontend_set_current_scene(scene);
			obs_source_release(scene);
			Assistant::instance().toast(micon() + L("Voice.DidScene").arg(scenes[index]));
		}
		return;
	}
}
