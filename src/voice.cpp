#include "voice.hpp"
#include "assistant.hpp"
#include "media_tools.hpp"

#include <obs-frontend-api.h>
#include <obs-module.h>
#include <plugin-support.h>
#include <media-io/audio-io.h>

#include <QDateTime>
#include <QDir>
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
	connect(timer, &QTimer::timeout, this, [this]() {
		attachMic();
		updateGrammar();
	});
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
			void *r = (vosk.recognizer_new_grm && !g.empty())
					  ? vosk.recognizer_new_grm(model, 16000.0f, g.c_str())
					  : vosk.recognizer_new(model, 16000.0f);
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
				// Regole severe: si esegue solo una frase fatta tutta di parole dei comandi, che inizia con
				// «regia», detta in modo chiaro. Tutto il resto viene solo mostrato, mai eseguito.
				QJsonArray list = r.value("result").toArray();
				bool trusted = list.size() >= 2 && list.size() <= 7 && !text.contains("[unk]");
				for (int i = 0; trusted && i < list.size(); i++) {
					QJsonObject w = list.at(i).toObject();
					double conf = w.value("conf").toDouble();
					QString word = w.value("word").toString();
					if (i == 0 && (word != "regia" || conf < 0.95))
						trusted = false;
					if (conf < 0.8)
						trusted = false;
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

// "regia scena gioco", "o bi esse cambia scena numero due", "regia spegni il microfono", ...
void Voice::handle(const QString &heard, bool trusted)
{
	if (!on)
		return;
	// Si mostra nel pannello l'ultima frase capita: aiuta a vedere come il modello sente i comandi
	QString shown = QString(heard).remove("[unk]").simplified();
	if (!shown.isEmpty() && ready)
		setStatus(L("Voice.Listening").arg(micName) + "\n" + L("Voice.LastHeard").arg(shown) +
			  (trusted ? QString() : " " + L("Voice.Ignored")));
	if (!trusted)
		return;
	// Al massimo un comando ogni 3 secondi
	qint64 nowMs = QDateTime::currentMSecsSinceEpoch();
	if (nowMs - lastCommandMs < 3000)
		return;
	QStringList words = heard.toLower().split(' ', Qt::SkipEmptyParts);
	if (words.isEmpty() || words.first() != "regia")
		return;
	words.removeFirst();
	if (words.isEmpty())
		return;
	auto has = [&](std::initializer_list<const char *> list) {
		for (const char *w : list)
			if (words.contains(QString::fromUtf8(w)))
				return true;
		return false;
	};

	// Microfono: muta / spegni / disattiva / chiudi / silenzia / togli il microfono / metti muto
	//            accendi / attiva / riattiva / riaccendi / rimetti / apri il microfono / togli il muto / smuta
	if (has({"microfono", "muto", "smuta"})) {
		bool unmute = has({"accendi", "attiva", "riattiva", "abilita", "riabilita", "rimetti", "riaccendi",
				   "apri", "sblocca", "smuta"}) ||
			      (has({"togli"}) && has({"muto"}));
		bool mute =
			!unmute &&
			(has({"muta", "spegni", "disattiva", "disabilita", "chiudi", "silenzia", "blocca", "togli"}) ||
			 (has({"metti"}) && has({"muto"})));
		if (!unmute && !mute)
			return;
		lastCommandMs = nowMs;
		obs_enum_sources(setMicMuted, &mute);
		Assistant::instance().toast(QString::fromUtf8("\U0001f399️ ") +
					    L(mute ? "Voice.DidMicOff" : "Voice.DidMicOn"));
		return;
	}

	// Scena: serve sempre la parola «scena» (es. «regia, metti la scena due», «regia, scena gioco»)
	if (!has({"scena", "scene"}))
		return;
	// Scena: metti / cambia / seleziona / passa / vai / mostra / apri / porta (la) scena X, scena numero N
	static const QStringList filler = SCENE_WORDS;
	QStringList rest;
	for (const QString &w : words)
		if (!filler.contains(w) || numberOf(w) > 0)
			rest << w;
	QStringList scenes = sceneNames();
	int index = -1;
	if (rest.size() == 1 && numberOf(rest[0]) > 0)
		index = numberOf(rest[0]) - 1;
	if (index < 0 && !rest.isEmpty()) {
		QString said = phonetic(rest.join(' '));
		double best = 0;
		for (int i = 0; i < (int)scenes.size(); i++) {
			QString key = phonetic(scenes[i]);
			if (key.isEmpty() || said.isEmpty())
				continue;
			double sim = 1.0 - (double)distance(said, key) / (double)std::max(said.size(), key.size());
			if (sim > best) {
				best = sim;
				index = i;
			}
		}
		if (best < 0.6)
			index = -1;
	}
	if (index < 0 || index >= (int)scenes.size()) {
		if (has({"scena", "metti", "cambia", "seleziona", "passa", "vai", "mostra"}))
			Assistant::instance().toast(L("Voice.NotUnderstood").arg(heard));
		return;
	}
	obs_source_t *scene = obs_get_source_by_name(scenes[index].toUtf8().constData());
	if (scene) {
		lastCommandMs = nowMs;
		obs_frontend_set_current_scene(scene);
		obs_source_release(scene);
		Assistant::instance().toast(QString::fromUtf8("\U0001f399️ ") + L("Voice.DidScene").arg(scenes[index]));
	}
}
