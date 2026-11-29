#include "voice.hpp"
#include "assistant.hpp"
#include "media_tools.hpp"
#include "http.hpp"
#include "twitch.hpp"

#include <obs-frontend-api.h>
#include <obs-module.h>
#include <plugin-support.h>
#include <media-io/audio-io.h>

#include <QDateTime>
#include <QProcess>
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
#include <atomic>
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
	const char *(*partial)(void *) = nullptr;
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
		vosk.partial = (decltype(vosk.partial))GetProcAddress(lib, "vosk_recognizer_partial_result");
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
	// Ultimi secondi di audio a 16 kHz, per ripassare a Whisper la frase dopo «regia»
	std::vector<short> history;
	long long fed = 0; // campioni dati al riconoscimento attuale
	std::atomic<bool> dictation{false};
	std::atomic<bool> quickDone{false}; // comando già eseguito dal parziale: la frase finale si salta
	QString prompt;                     // nomi di scene, fonti e pannelli: Whisper li scrive giusti
	QStringList scenes;                 // copia per il thread del riconoscimento
};

Engine *engine = nullptr;
std::atomic<int> whisperState{0}; // 0 assente, 1 in download, 2 pronto
std::atomic<bool> whisperServerUp{false};

const char *WHISPER_URL = "https://github.com/KappaGPrime/primecast/releases/download/ultima/whisper-win64.zip";
const char *WHISPER_MODEL_URL = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small-q5_1.bin";

void writeWav(const QString &path, const short *data, size_t n)
{
	QFile f(path);
	if (!f.open(QIODevice::WriteOnly | QIODevice::Truncate))
		return;
	auto u32 = [&](uint32_t v) {
		f.write((const char *)&v, 4);
	};
	auto u16 = [&](uint16_t v) {
		f.write((const char *)&v, 2);
	};
	uint32_t bytes = (uint32_t)(n * 2);
	f.write("RIFF", 4);
	u32(36 + bytes);
	f.write("WAVEfmt ", 8);
	u32(16);
	u16(1);
	u16(1);
	u32(16000);
	u32(32000);
	u16(2);
	u16(16);
	f.write("data", 4);
	u32(bytes);
	f.write((const char *)data, bytes);
}

// Trascrive un pezzetto di audio con Whisper (modello small, italiano con le parole inglesi).
QString whisper(const QString &dir, const short *data, size_t n, const QString &prompt)
{
	QString wav = dir + "/frase.wav";
	writeWav(wav, data, n);
	// Prima il servizio sempre acceso (modello già caricato: risponde in pochi decimi di secondo)
	if (whisperServerUp) {
		QFile f(wav);
		if (f.open(QIODevice::ReadOnly)) {
			std::string boundary = "----pbwhisper7d1f";
			auto field = [&](const char *name, const QString &value) {
				return "--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name +
				       "\"\r\n\r\n" + value.toStdString() + "\r\n";
			};
			std::string body = field("language", "it") + field("response_format", "text") +
					   field("temperature", "0") +
					   (prompt.isEmpty() ? "" : field("prompt", prompt)) +
					   (n < 16000 * 9 ? field("audio_ctx", "768") : "");
			body += "--" + boundary +
				"\r\nContent-Disposition: form-data; name=\"file\"; filename=\"frase.wav\"\r\nContent-Type: audio/wav\r\n\r\n";
			QByteArray audio = f.readAll();
			body.append(audio.constData(), (size_t)audio.size());
			body += "\r\n--" + boundary + "--\r\n";
			HttpResponse r = http_request("POST", "http://127.0.0.1:47831/inference",
						      {{"Content-Type", "multipart/form-data; boundary=" + boundary}},
						      body);
			if (r.ok()) {
				QString out = QString::fromStdString(r.body).simplified();
				out.remove(QRegularExpression("\\[[^\\]]*\\]"));
				return out.trimmed();
			}
		}
	}
	QProcess p;
#ifdef _WIN32
	p.setCreateProcessArgumentsModifier([](QProcess::CreateProcessArguments *a) { a->flags |= CREATE_NO_WINDOW; });
#endif
	QStringList args = {"-m", dir + "/model.bin", "-f", wav, "-l", "it", "-nt", "-np", "-t", "6"};
	QString bin = media::toolsDirPath() + "/whisper-bin3"; // programmi (CPU e scheda video)
	// Frasi brevi: si lavora su meno audio (molto più veloce)
	if (n < 16000 * 9)
		args << "-ac" << "768";
	if (!prompt.isEmpty())
		args << "--prompt" << prompt;
	// Prima con la scheda video (Vulkan, molto più veloce); se non va, col processore
	static std::atomic<bool> gpuBad{false};
	QString gpu = bin + "/whisper-cli-vulkan.exe";
	bool useGpu = !gpuBad && QFileInfo(gpu).isFile();
	p.start(useGpu ? gpu : bin + "/whisper-cli.exe", args);
	bool ok = p.waitForStarted(5000) && p.waitForFinished(20000) && p.exitCode() == 0;
	if (!ok && useGpu) {
		p.kill();
		p.waitForFinished(2000);
		gpuBad = true;
		obs_log(LOG_WARNING, "comandi vocali: Whisper con la scheda video non va, uso il processore");
		p.start(bin + "/whisper-cli.exe", args);
		ok = p.waitForStarted(5000) && p.waitForFinished(20000);
	}
	if (!ok) {
		p.kill();
		return QString();
	}
	QString out = QString::fromUtf8(p.readAllStandardOutput()).simplified();
	out.remove(QRegularExpression("\\[[^\\]]*\\]")); // [musica], [BLANK_AUDIO]
	return out.trimmed();
}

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

static bool isQuick(const QString &heard, const QStringList &scenes);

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
	stopWhisperServer();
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
		stopWhisperServer();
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
	updatePrompt();
	ensureWhisper();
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
				e->fed = 0;
				e->history.clear();
			}
			if (chunk.empty())
				continue;
			e->history.insert(e->history.end(), chunk.begin(), chunk.end());
			e->fed += (long long)chunk.size();
			if (e->history.size() > 16000 * 30)
				e->history.erase(e->history.begin(), e->history.end() - 16000 * 20);
			if (!vosk.accept_s(rec, chunk.data(), (int)chunk.size())) {
				// Frase ancora in corso: i comandi semplici partono appena sono chiari, senza aspettare
				if (vosk.partial && !e->quickDone) {
					QString part = QJsonDocument::fromJson(QByteArray(vosk.partial(rec)))
							       .object()
							       .value("partial")
							       .toString()
							       .trimmed();
					if (part.startsWith("regia ") || part.startsWith("reggia "))
						QMetaObject::invokeMethod(this,
									  [this, part]() { handlePartial(part); });
				}
			} else {
				QJsonObject r = QJsonDocument::fromJson(QByteArray(vosk.result(rec))).object();
				QString text = r.value("text").toString().trimmed();
				if (e->quickDone.exchange(false)) {
					chunk.clear();
					continue; // già eseguito mentre parlavi
				}
				// Un comando vale solo se la frase inizia con «regia», detta in modo chiaro.
				// (Il resto della frase si capisce per intero: serve per titoli e categorie.)
				QJsonArray list = r.value("result").toArray();
				bool trusted = false;
				bool useWhisper = whisperState == 2;
				if (!list.isEmpty()) {
					QJsonObject w = list.at(0).toObject();
					QString first = w.value("word").toString();
					// Con Whisper basta un «regia» probabile: la frase la riascolta lui
					trusted = (first == "regia" || first == "reggia") &&
						  w.value("conf").toDouble() >= (useWhisper ? 0.5 : 0.85);
				}
				// Comandi semplici capiti bene già da Vosk (scene, microfono, diretta, ...): subito, senza Whisper
				bool quick = false;
				if (trusted && !e->dictation) {
					QStringList scenes;
					{
						std::lock_guard<std::mutex> lock(e->mutex);
						scenes = e->scenes;
					}
					quick = isQuick(text, scenes);
				}
				if (quick) {
					QMetaObject::invokeMethod(this, [this, text]() { tryQuick(text, true); });
					chunk.clear();
					continue;
				}
				// La frase la riscrive Whisper, che capisce molto meglio (anche i nomi inglesi)
				if (useWhisper && (trusted || e->dictation) && !list.isEmpty()) {
					double from = list.at(0).toObject().value("start").toDouble() - 0.25;
					double to = list.at(list.size() - 1).toObject().value("end").toDouble() + 0.4;
					long long base = e->fed - (long long)e->history.size();
					long long a = std::max(0LL, (long long)(from * 16000) - base);
					long long b =
						std::min((long long)e->history.size(), (long long)(to * 16000) - base);
					if (b - a > 1600) {
						QString prompt;
						{
							std::lock_guard<std::mutex> lock(e->mutex);
							prompt = e->prompt;
						}
						QString better = whisper(media::toolsDirPath() + "/whisper",
									 e->history.data() + a, (size_t)(b - a),
									 prompt);
						if (!better.isEmpty()) {
							obs_log(LOG_INFO, "comandi vocali: Vosk «%s» → Whisper «%s»",
								text.toUtf8().constData(), better.toUtf8().constData());
							text = better;
							QString first = text.section(' ', 0, 0).toLower();
							first.remove(QRegularExpression("[^\\p{L}]"));
							trusted = first == "regia" || first == "reggia";
						}
					}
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
	int i = at + 1;
	while (i < (int)words.size() && filler.contains(words[i]))
		i++;
	return words.mid(i).join(' ');
}

// Come after(), ma restituisce le parole originali (maiuscole, numeri, «20:30») per i titoli.
QString afterOriginal(const QStringList &words, const QStringList &orig, const QStringList &keys)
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
	int i = at + 1;
	while (i < (int)words.size() && filler.contains(words[i]))
		i++;
	QString t = orig.mid(i).join(' ').trimmed();
	while (t.endsWith('.') || t.endsWith(','))
		t.chop(1);
	if (!t.isEmpty())
		t[0] = t[0].toUpper();
	return t;
}

// Pronuncia imparata: come dici tu un nome (chiave fonetica) → il nome vero.
QMap<QString, QString> aliases;
bool aliasesLoaded = false;
std::recursive_mutex aliasMutex; // letti anche dal thread del riconoscimento

QString aliasPath()
{
	char *path = obs_module_config_path("voice_aliases.json");
	QString out = QString::fromUtf8(path ? path : "");
	bfree(path);
	return out;
}

void loadAliases()
{
	std::lock_guard<std::recursive_mutex> lock(aliasMutex);
	if (aliasesLoaded)
		return;
	aliasesLoaded = true;
	QFile f(aliasPath());
	if (f.open(QIODevice::ReadOnly)) {
		QJsonObject o = QJsonDocument::fromJson(f.readAll()).object();
		for (auto it = o.begin(); it != o.end(); ++it)
			aliases[it.key()] = it.value().toString();
	}
}

void learnAlias(const QString &said, const QString &name)
{
	std::lock_guard<std::recursive_mutex> lock(aliasMutex);
	loadAliases();
	QString key = phonetic(said);
	if (key.isEmpty())
		return;
	aliases[key] = name;
	QJsonObject o;
	for (auto it = aliases.begin(); it != aliases.end(); ++it)
		o[it.key()] = it.value();
	QFile f(aliasPath());
	if (f.open(QIODevice::WriteOnly | QIODevice::Truncate))
		f.write(QJsonDocument(o).toJson());
}

// I nomi in ordine di somiglianza (per far scegliere quello giusto quando non è sicuro).
QList<int> ranked(const QString &said, const QStringList &names)
{
	QString key = phonetic(said);
	QList<QPair<double, int>> sc;
	for (int i = 0; i < (int)names.size(); i++) {
		QString k = phonetic(names[i]);
		if (k.isEmpty())
			continue;
		double sim = key.isEmpty() ? 0
					   : 1.0 - (double)distance(key, k) / (double)std::max(key.size(), k.size());
		sc << qMakePair(sim, i);
	}
	std::sort(sc.begin(), sc.end(), [](const auto &a, const auto &b) { return a.first > b.first; });
	QList<int> out;
	for (const auto &p : sc)
		out << p.second;
	return out;
}

// Il nome più simile tra quelli dati (-1 se nessuno è abbastanza vicino).
int bestMatch(const QString &said, const QStringList &names, double minimum = 0.6)
{
	QString key = phonetic(said);
	if (key.isEmpty())
		return -1;
	{
		std::lock_guard<std::recursive_mutex> lock(aliasMutex);
		loadAliases();
		if (aliases.contains(key)) {
			int i = (int)names.indexOf(aliases.value(key));
			if (i >= 0)
				return i;
		}
	}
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
	if (engine)
		engine->dictation = true;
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
	QString clean = QString(heard).remove("[unk]").simplified();
	QString text = clean.toLower();
	if (!text.isEmpty() && ready)
		setStatus(L("Voice.Listening").arg(micName) + "\n" + L("Voice.LastHeard").arg(text) +
			  (trusted || dictationMode ? QString() : " " + L("Voice.Ignored")));
	if (text.isEmpty())
		return;

	// Titolo o categoria dettati dopo la richiesta
	if (engine && !dictationMode)
		engine->dictation = false;
	if (dictationMode && !trusted) {
		if (engine)
			engine->dictation = false;
		int mode = dictationMode;
		dictationMode = 0;
		Assistant::instance().hidePrompt("voice-action");
		if (QDateTime::currentMSecsSinceEpoch() > dictationUntil)
			return;
		QString said = clean;
		while (said.endsWith('.'))
			said.chop(1);
		if (mode == 1)
			applyTitle(said, false);
		else
			applyCategory(said, false);
		return;
	}
	if (!trusted)
		return;
	dictationMode = 0;

	qint64 nowMs = QDateTime::currentMSecsSinceEpoch();
	if (nowMs - lastCommandMs < 1500)
		return;
	// Parole per capire il comando (minuscole, senza punteggiatura) e quelle originali (per i titoli)
	QStringList orig = clean.split(' ', Qt::SkipEmptyParts);
	QStringList words;
	for (const QString &o : orig) {
		QString w = o.toLower();
		w.remove(QRegularExpression("^[^\\p{L}\\p{N}]+|[^\\p{L}\\p{N}]+$"));
		words << w;
	}
	if (words.isEmpty())
		return;
	words.removeFirst(); // «regia»
	orig.removeFirst();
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

	// Diretta (solo con un verbo chiaro e mai se si parla di titolo/categoria: «titolo in live …»)
	if (has({"trasmissione", "diretta", "live", "streaming", "stream"}) && sense >= 0 &&
	    !has({"titolo", "categoria", "gioco"})) {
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
	if (has({"registrazione", "registra", "registrare"}) && !has({"titolo", "categoria", "gioco"})) {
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
		QString what = afterOriginal(words, orig, {"titolo"});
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
		bool show = sense != 0;
		if (i < 0) {
			// Non sicuro: si chiede quale, e la prossima volta lo capisce da solo
			offerChoices(what, titles, [show](const QString &title) {
				auto *mw = static_cast<QMainWindow *>(obs_frontend_get_main_window());
				for (QDockWidget *dw : mw ? mw->findChildren<QDockWidget *>() : QList<QDockWidget *>())
					if (dw->windowTitle() == title) {
						dw->setVisible(show);
						if (show)
							dw->raise();
					}
			});
			return;
		}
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
		else {
			// Non sicuro: tutte le fonti (della scena e audio), si sceglie con un tocco
			QStringList all = sources.names;
			if (obs_source_t *cur = obs_frontend_get_current_scene()) {
				ItemPick items;
				if (obs_scene_t *sc = obs_scene_from_source(cur))
					obs_scene_enum_items(sc, collectItem, &items);
				for (obs_sceneitem_t *it : items.items)
					obs_sceneitem_release(it);
				all = items.names + all;
				obs_source_release(cur);
			}
			all.removeDuplicates();
			offerChoices(what, all, [enable, audio](const QString &name) {
				bool done = false;
				if (!audio)
					if (obs_source_t *cur = obs_frontend_get_current_scene()) {
						if (obs_scene_t *sc = obs_scene_from_source(cur))
							if (obs_sceneitem_t *it = obs_scene_find_source_recursive(
								    sc, name.toUtf8().constData())) {
								obs_sceneitem_set_visible(it, enable);
								done = true;
							}
						obs_source_release(cur);
					}
				if (!done)
					if (obs_source_t *src = obs_get_source_by_name(name.toUtf8().constData())) {
						obs_source_set_muted(src, !enable);
						obs_source_release(src);
					}
			});
		}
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
			offerChoices(w2.join(' '), scenes, [](const QString &name) {
				if (obs_source_t *sc = obs_get_source_by_name(name.toUtf8().constData())) {
					obs_frontend_set_current_scene(sc);
					obs_source_release(sc);
				}
			});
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

// Nomi da suggerire a Whisper: le scene, le fonti audio e video, i pannelli di OBS.
void Voice::updatePrompt()
{
	if (!engine)
		return;
	QStringList names = sceneNames();
	AudioPick audio;
	obs_enum_sources(collectAudio, &audio);
	names += audio.names;
	for (obs_source_t *src : audio.sources)
		obs_source_release(src);
	if (obs_source_t *cur = obs_frontend_get_current_scene()) {
		ItemPick items;
		if (obs_scene_t *sc = obs_scene_from_source(cur))
			obs_scene_enum_items(sc, collectItem, &items);
		names += items.names;
		for (obs_sceneitem_t *it : items.items)
			obs_sceneitem_release(it);
		obs_source_release(cur);
	}
	if (auto *main = static_cast<QMainWindow *>(obs_frontend_get_main_window()))
		for (QDockWidget *dw : main->findChildren<QDockWidget *>())
			names << dw->windowTitle();
	names << "Just Chatting" << "Minecraft";
	names.removeDuplicates();
	names.removeAll(QString());
	QString prompt =
		"Regia, metti la scena Gameplay. Regia, attiva la fonte Chat. Regia, cambia il titolo. Nomi: " +
		names.join(", ") + ".";
	prompt = prompt.left(700);
	std::lock_guard<std::mutex> lock(engine->mutex);
	engine->prompt = prompt;
	engine->scenes = sceneNames();
}

// Whisper (modello small) si scarica da solo la prima volta: ~190 MB. Intanto funziona Vosk.
void Voice::ensureWhisper()
{
	QString dir = media::toolsDirPath() + "/whisper";
	QString bin = media::toolsDirPath() + "/whisper-bin3";
	QDir().mkpath(dir);
	if (QFileInfo(bin + "/whisper-cli.exe").isFile() && QFileInfo(dir + "/model.bin").size() > 100000000 &&
	    (QFileInfo(bin + "/whisper-server.exe").isFile() || whisperState == 2)) {
		whisperState = 2;
		startWhisperServer();
		return;
	}
	if (whisperState != 0)
		return;
	whisperState = 1;
	std::thread([this, dir, bin]() {
		auto status = [this](const QString &t) {
			QMetaObject::invokeMethod(this, [this, t]() {
				if (on)
					setStatus(t);
			});
		};
		QString err;
		bool ok = QFileInfo(bin + "/whisper-cli.exe").isFile() ||
			  media::downloadAndExtract(
				  WHISPER_URL, bin, [&](int pct) { status(L("Voice.WhisperDownload").arg(pct)); }, err);
		if (ok && QFileInfo(dir + "/model.bin").size() < 100000000) {
			QString tmp = dir + "/model.part";
			HttpResponse r = http_download(
				WHISPER_MODEL_URL, {}, QDir::toNativeSeparators(tmp).toStdWString(),
				[&](long long done, long long total) {
					if (total > 0)
						status(L("Voice.WhisperModel").arg((int)(done * 100 / total)));
				});
			ok = r.ok() && QFile::rename(tmp, dir + "/model.bin");
			if (!ok) {
				QFile::remove(tmp);
				err = r.error.empty() ? QString("HTTP %1").arg(r.status)
						      : QString::fromStdString(r.error);
			}
		}
		whisperState = ok ? 2 : 0;
		QMetaObject::invokeMethod(this, [this, ok, err]() {
			if (ok)
				startWhisperServer();
			if (!on)
				return;
			setStatus(ok ? L("Voice.Listening").arg(micName) + "\n" + L("Voice.WhisperReady")
				     : L("Voice.WhisperFailed").arg(err));
		});
	}).detach();
}

// «Non ho capito "app": quale intendevi?» con i 3 nomi più vicini. Il tocco esegue il comando e
// insegna la tua pronuncia: la prossima volta capisce da solo.
void Voice::offerChoices(const QString &said, const QStringList &names, std::function<void(const QString &)> exec)
{
	if (names.isEmpty() || said.trimmed().isEmpty()) {
		Assistant::instance().toast(L("Voice.NotUnderstood").arg(said));
		return;
	}
	QList<int> order = ranked(said, names);
	QStringList choices;
	for (int i = 0; i < (int)order.size() && choices.size() < 3; i++)
		choices << names[order[i]];
	QStringList buttons = choices;
	buttons << L("Voice.Cancel");
	QString key = "voice-choice";
	Assistant::instance().showPrompt(
		key, micon() + L("Voice.WhichOne").arg(said), buttons, [said, choices, exec, key](int b) {
			Assistant::instance().hidePrompt(key);
			if (b < 0 || b >= (int)choices.size())
				return;
			learnAlias(said, choices[b]);
			exec(choices[b]);
			Assistant::instance().toast(micon() + L("Voice.Learned").arg(said, choices[b]));
		});
	QTimer::singleShot(15000, this, [key]() { Assistant::instance().hidePrompt(key); });
}

// Comandi «semplici» che Vosk capisce bene (scene, microfono, diretta, registrazione, studio):
// si eseguono subito, anche a frase non finita, senza aspettare Whisper.
static bool isQuick(const QString &heard, const QStringList &scenes)
{
	QStringList words;
	for (QString w : heard.toLower().split(' ', Qt::SkipEmptyParts)) {
		w.remove(QRegularExpression("^[^\\p{L}\\p{N}]+|[^\\p{L}\\p{N}]+$"));
		words << w;
	}
	if (words.size() < 2 || (words.first() != "regia" && words.first() != "reggia"))
		return false;
	QStringList rest = words.mid(1);
	auto has = [&](std::initializer_list<const char *> list) {
		for (const char *w : list)
			if (rest.contains(QString::fromUtf8(w)))
				return true;
		return false;
	};
	if (has({"fonte", "fonti", "titolo", "categoria", "gioco", "pannello", "pannelli"}))
		return false;
	if (has({"trasmissione", "diretta", "live", "streaming", "registrazione"}))
		return verbSense(rest) >= 0;
	if (has({"registra"}))
		return true;
	if (has({"studio", "microfono"}))
		return verbSense(rest) >= 0;
	if (has({"muto"}))
		return true;
	if (has({"annulla"}))
		return rest.size() <= 3;
	if (has({"scena", "scene"})) {
		QStringList w2 = after(rest, {"scena", "scene"}).split(' ', Qt::SkipEmptyParts);
		if (!w2.isEmpty() && w2.first() == "numero")
			w2.removeFirst();
		if (w2.size() == 1 && numberOf(w2[0]) > 0 && numberOf(w2[0]) <= (int)scenes.size())
			return true;
		return !w2.isEmpty() && bestMatch(w2.join(' '), scenes, 0.75) >= 0;
	}
	return false;
}

bool Voice::tryQuick(const QString &heard, bool execute)
{
	bool quick = isQuick(heard, sceneNames());
	if (quick && execute)
		handle(heard, true);
	return quick;
}

// Testo parziale della frase: se resta uguale per un attimo ed è un comando semplice e chiaro, parte.
void Voice::handlePartial(const QString &text)
{
	if (!on || !engine || engine->quickDone)
		return;
	if (text != lastPartial) {
		lastPartial = text;
		lastPartialMs = QDateTime::currentMSecsSinceEpoch();
	}
	if (!partialTimer) {
		partialTimer = new QTimer(this);
		partialTimer->setInterval(100);
		connect(partialTimer, &QTimer::timeout, this, [this]() {
			if (!engine || engine->quickDone || lastPartial.isEmpty()) {
				partialTimer->stop();
				return;
			}
			if (QDateTime::currentMSecsSinceEpoch() - lastPartialMs < 350)
				return;
			partialTimer->stop();
			QString t = lastPartial;
			lastPartial.clear();
			if (tryQuick(t, false)) {
				engine->quickDone = true;
				tryQuick(t, true);
			}
		});
	}
	if (!partialTimer->isActive())
		partialTimer->start();
}

// Whisper come servizio sempre acceso sul PC (solo in locale): il modello resta caricato nella
// scheda video, così ogni comando è quasi immediato. Si chiude con i comandi vocali e con OBS.
void Voice::startWhisperServer()
{
	if (server && server->state() != QProcess::NotRunning)
		return;
	QString bin = media::toolsDirPath() + "/whisper-bin3";
	QString model = media::toolsDirPath() + "/whisper/model.bin";
	QString exe = (!serverGpuBad && QFileInfo(bin + "/whisper-server-vulkan.exe").isFile())
			      ? bin + "/whisper-server-vulkan.exe"
			      : bin + "/whisper-server.exe";
	if (!QFileInfo(exe).isFile())
		return;
	if (!server) {
		server = new QProcess(this);
#ifdef _WIN32
		server->setCreateProcessArgumentsModifier(
			[](QProcess::CreateProcessArguments *a) { a->flags |= CREATE_NO_WINDOW; });
#endif
		server->setProcessChannelMode(QProcess::MergedChannels);
		connect(server, &QProcess::readyRead, server, [this]() { server->readAll(); });
		connect(server, &QProcess::finished, this, [this]() {
			whisperServerUp = false;
			// Si è chiuso subito con la scheda video: si riprova col processore
			if (serverStartedMs && QDateTime::currentMSecsSinceEpoch() - serverStartedMs < 15000 &&
			    !serverGpuBad && server->program().contains("vulkan")) {
				serverGpuBad = true;
				QTimer::singleShot(500, this, [this]() { startWhisperServer(); });
			}
		});
	}
	serverStartedMs = QDateTime::currentMSecsSinceEpoch();
	server->start(exe, {"-m", model, "-l", "it", "-t", "6", "--host", "127.0.0.1", "--port", "47831"});
	// Pronto dopo il caricamento del modello
	QTimer::singleShot(6000, this, [this]() {
		whisperServerUp = server && server->state() == QProcess::Running;
		obs_log(LOG_INFO, "comandi vocali: servizio Whisper %s", whisperServerUp ? "acceso" : "non partito");
	});
}

void Voice::stopWhisperServer()
{
	whisperServerUp = false;
	if (server && server->state() != QProcess::NotRunning) {
		server->kill();
		server->waitForFinished(2000);
	}
}

// Per il pannello di Claude: trascrive un messaggio registrato col tasto del microfono (16 kHz mono).
QString voice_transcribe(const std::vector<short> &pcm)
{
	if (pcm.size() < 16000 / 2)
		return QString();
	QString dir = media::toolsDirPath() + "/whisper";
	if (!QFileInfo(dir + "/model.bin").isFile())
		return QString();
	return whisper(dir, pcm.data(), pcm.size(), QString());
}
