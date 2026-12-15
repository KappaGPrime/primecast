#include "claude_dock.hpp"
#include "switches.hpp"
#include "assistant.hpp"
#include "regia.hpp"
#include <util/platform.h>
#include <util/config-file.h>
#include <QDir>
#include <QFileInfo>
#include <QDialog>
#include <QDockWidget>
#include <QMap>
#include <QTimer>
#include <QRegularExpression>
#include <QPointer>

#include "http.hpp"
#include "twitch.hpp"

#include <obs-frontend-api.h>
#include <obs-module.h>
#include <plugin-support.h>
#include <util/platform.h>

#include <QApplication>
#include <QDialog>
#include <QDialogButtonBox>
#include <QFile>
#include <QHBoxLayout>
#include <QJsonDocument>
#include <QJsonObject>
#include <QLabel>
#include <QLineEdit>
#include <QMessageBox>
#include <QPushButton>
#include <QScrollBar>
#include <QTextBrowser>
#include <QVBoxLayout>

#include <cmath>
#include <cstring>
#include <functional>
#include <thread>

#ifdef _WIN32
#include <windows.h>
#include <wincrypt.h>
#endif

QString voice_transcribe(const std::vector<short> &pcm);

namespace {

const char *MODEL_FAST = "claude-haiku-5-5";  // risponde quasi sempre lui (costa pochissimo)
const char *MODEL_EXPERT = "claude-sonnet-5-5"; // per i problemi difficili

const char *WARNING =
	"L'assistente usa una chiave API di Claude (Anthropic): è a consumo, ma costa pochissimo (di solito una "
	"frazione di centesimo a domanda). Se hai Claude Max, i crediti API mensili inclusi nel piano coprono "
	"tutto: collega un'organizzazione della Console al piano da claude.ai → Impostazioni → Fatturazione → "
	"Crediti API, e crea lì la chiave.";

QString keyPath()
{
	char *p = obs_module_config_path("claude.dat");
	QString s = QString::fromUtf8(p);
	bfree(p);
	return s;
}

// La chiave si salva cifrata con l'account di Windows (come l'accesso a Twitch)
QByteArray protect(const QByteArray &plain, bool encrypt)
{
#ifdef _WIN32
	DATA_BLOB in{(DWORD)plain.size(), (BYTE *)plain.data()}, out{};
	BOOL ok = encrypt ? CryptProtectData(&in, L"Prime Broadcaster", nullptr, nullptr, nullptr,
					     CRYPTPROTECT_UI_FORBIDDEN, &out)
			  : CryptUnprotectData(&in, nullptr, nullptr, nullptr, nullptr, CRYPTPROTECT_UI_FORBIDDEN, &out);
	if (!ok)
		return QByteArray();
	QByteArray r((const char *)out.pbData, (int)out.cbData);
	LocalFree(out.pbData);
	return r;
#else
	(void)encrypt;
	return plain;
#endif
}

QString loadKey()
{
	QFile f(keyPath());
	if (!f.open(QIODevice::ReadOnly))
		return QString();
	return QString::fromUtf8(protect(f.readAll(), false)).trimmed();
}

void saveKey(const QString &k)
{
	char *dir = obs_module_config_path("");
	os_mkdirs(dir);
	bfree(dir);
	if (k.isEmpty()) {
		QFile::remove(keyPath());
		return;
	}
	QFile f(keyPath());
	if (f.open(QIODevice::WriteOnly))
		f.write(protect(k.toUtf8(), true));
}

QJsonObject tool(const char *name, const char *desc, const QJsonObject &props, const QStringList &required)
{
	QJsonObject schema{{"type", "object"}, {"properties", props}};
	if (!required.isEmpty())
		schema["required"] = QJsonArray::fromStringList(required);
	return QJsonObject{{"name", name}, {"description", QString::fromUtf8(desc)}, {"input_schema", schema}};
}

QJsonObject str(const char *d)
{
	return QJsonObject{{"type", "string"}, {"description", QString::fromUtf8(d)}};
}

QJsonArray tools()
{
	QJsonObject boolean{{"type", "boolean"}};
	return QJsonArray{
		tool("obs_state", "Stato di OBS: scene, scena in onda, fonti della scena con visibilità, fonti audio con volume e muto, diretta e registrazione.", {}, {}),
		tool("switch_scene", "Mette in onda una scena.", {{"scene", str("nome esatto della scena")}}, {"scene"}),
		tool("set_source_visible", "Mostra o nasconde una fonte in una scena (se la scena manca: quella in onda).",
		     {{"source", str("nome della fonte")}, {"visible", boolean}, {"scene", str("scena (facoltativa)")}},
		     {"source", "visible"}),
		tool("set_lock", "Blocca o sblocca (lucchetto di OBS) una fonte in una scena, così si può spostare o no.",
		     {{"source", str("nome della fonte")}, {"locked", boolean}, {"scene", str("scena (facoltativa)")}},
		     {"source", "locked"}),
		tool("set_mute", "Muta o riattiva l'audio di una fonte.", {{"source", str("nome della fonte audio")}, {"muted", boolean}},
		     {"source", "muted"}),
		tool("set_volume", "Imposta il volume di una fonte audio in dB (0 = pieno, -20 = più basso).",
		     {{"source", str("nome della fonte audio")}, {"db", QJsonObject{{"type", "number"}}}}, {"source", "db"}),
		tool("stream", "Avvia o termina la diretta di OBS. Chiede sempre conferma allo streamer.", {{"on", boolean}}, {"on"}),
		tool("record", "Avvia o ferma la registrazione di OBS. Chiede sempre conferma allo streamer.", {{"on", boolean}}, {"on"}),
		tool("set_title", "Cambia il titolo della diretta su Twitch.", {{"title", str("nuovo titolo")}}, {"title"}),
		tool("set_category", "Cambia la categoria (gioco) su Twitch cercandola per nome.", {{"name", str("nome del gioco o categoria")}}, {"name"}),
		tool("send_chat", "Scrive un messaggio nella chat di Twitch del canale.", {{"message", str("testo del messaggio")}}, {"message"}),
		tool("obs_diagnosis", "Controllo completo per trovare problemi: impostazioni video, uscita (encoder, bitrate), statistiche (fotogrammi persi per rete, saltati per l'encoder, in ritardo nel rendering, uso CPU), fonti di tutte le scene con tipo, dimensioni (0x0 = nera o vuota) e attività, avvisi già trovati dal plugin.", {}, {}),
		tool("obs_log", "Ultime righe del file di log di OBS di questa sessione (errori di fonti, encoder, rete, plugin).", {}, {}),
		tool("source_settings", "Impostazioni complete di una fonte (dispositivo, finestra catturata, URL, metodo di cattura...).", {{"source", str("nome della fonte")}}, {"source"}),
		tool("create_scene", "Crea una scena nuova (vuota).", {{"name", str("nome della scena")}}, {"name"}),
		tool("add_source",
		     "Aggiunge una fonte a una scena. kind: browser (url), image (file), media (local_file), text (text), color (color), "
		     "window_capture, game_capture, monitor_capture, webcam, mic, desktop_audio, oppure existing per riusare una fonte che c'è già "
		     "(con name uguale). settings: impostazioni OBS facoltative (es. {\"url\":\"https://...\",\"width\":800,\"height\":600}).",
		     {{"scene", str("scena (vuota = quella in onda)")}, {"name", str("nome della fonte")}, {"kind", str("tipo, vedi sopra")},
		      {"settings", QJsonObject{{"type", "object"}, {"description", "impostazioni OBS della fonte"}}}},
		     {"name", "kind"}),
		tool("set_source_settings", "Cambia impostazioni di una fonte (si uniscono a quelle che ha).",
		     {{"source", str("nome della fonte")}, {"settings", QJsonObject{{"type", "object"}}}}, {"source", "settings"}),
		tool("set_transform", "Sposta e ridimensiona una fonte nella scena (pixel della tela di OBS).",
		     {{"scene", str("scena (vuota = quella in onda)")}, {"source", str("nome della fonte")},
		      {"x", QJsonObject{{"type", "number"}}}, {"y", QJsonObject{{"type", "number"}}},
		      {"width", QJsonObject{{"type", "number"}}}, {"height", QJsonObject{{"type", "number"}}}},
		     {"source"}),
		tool("remove_source", "Toglie una fonte da una scena (la fonte resta nelle altre scene).",
		     {{"scene", str("scena (vuota = quella in onda)")}, {"source", str("nome della fonte")}}, {"source"}),
		tool("delete_scene", "Elimina una scena (chiede conferma allo streamer).", {{"scene", str("nome della scena")}}, {"scene"}),
		tool("delete_source", "Elimina una fonte da tutte le scene (chiede conferma).", {{"source", str("nome della fonte")}}, {"source"}),
		tool("rename", "Rinomina una scena o una fonte.", {{"old", str("nome attuale")}, {"new", str("nome nuovo")}}, {"old", "new"}),
		tool("duplicate_scene", "Copia una scena con tutte le sue fonti.", {{"scene", str("scena da copiare")}, {"name", str("nome della copia")}},
		     {"scene", "name"}),
		tool("add_filter",
		     "Aggiunge un filtro a una fonte. kind: noise_suppress, noise_gate, gain, compressor, limiter, expander, color_correction, "
		     "chroma_key, color_key, crop, sharpen, scroll, scale, mask, delay (ritardo audio/video).",
		     {{"source", str("nome della fonte")}, {"kind", str("tipo di filtro")}, {"name", str("nome del filtro")},
		      {"settings", QJsonObject{{"type", "object"}}}},
		     {"source", "kind", "name"}),
		tool("set_filter", "Cambia le impostazioni o accende/spegne un filtro.",
		     {{"source", str("fonte")}, {"name", str("nome del filtro")}, {"enabled", boolean},
		      {"settings", QJsonObject{{"type", "object"}}}},
		     {"source", "name"}),
		tool("remove_filter", "Toglie un filtro da una fonte.", {{"source", str("fonte")}, {"name", str("nome del filtro")}},
		     {"source", "name"}),
		tool("list_filters", "Filtri di una fonte con impostazioni.", {{"source", str("fonte")}}, {"source"}),
		tool("get_obs_settings",
		     "Legge impostazioni di OBS dal profilo: section e key (es. SimpleOutput/VBitrate, SimpleOutput/StreamEncoder, "
		     "AdvOut/Encoder, Video/BaseCX, Video/BaseCY, Video/OutputCX, Video/OutputCY, Video/FPSCommon, Audio/SampleRate, "
		     "Output/Mode, SimpleOutput/RecFormat2, SimpleOutput/FilePath).",
		     {{"keys", QJsonObject{{"type", "array"}, {"items", QJsonObject{{"type", "string"}}}, {"description", "elenco section/key"}}}},
		     {"keys"}),
		tool("set_obs_setting",
		     "Cambia un'impostazione di OBS nel profilo (chiede conferma). Le impostazioni video valgono dopo il riavvio di OBS; "
		     "quelle di uscita alla prossima diretta/registrazione. Non si cambiano mentre si è in diretta.",
		     {{"section", str("es. SimpleOutput")}, {"key", str("es. VBitrate")}, {"value", str("valore nuovo")}},
		     {"section", "key", "value"}),
		tool("set_transition", "Sceglie la transizione tra scene e la sua durata in ms.",
		     {{"name", str("nome della transizione (es. Dissolvenza, Taglio)")}, {"duration", QJsonObject{{"type", "number"}}}}, {}),
		tool("studio_mode", "Accende o spegne la modalità studio.", {{"on", boolean}}, {"on"}),
		tool("virtual_cam", "Accende o spegne la fotocamera virtuale.", {{"on", boolean}}, {"on"}),
		tool("replay_buffer", "Buffer del replay: start, stop o save (salva gli ultimi secondi).", {{"action", str("start, stop o save")}},
		     {"action"}),
		tool("screenshot", "Salva uno screenshot dell'uscita di OBS.", {}, {}),
		tool("switch_profile", "Passa a un altro profilo di OBS (chiede conferma).", {{"name", str("nome del profilo")}}, {"name"}),
		tool("switch_collection", "Passa a un'altra raccolta di scene (chiede conferma).", {{"name", str("nome della raccolta")}},
		     {"name"}),
		tool("use_expert", "Passa al modello più bravo (Sonnet) per il resto della conversazione, quando il problema è complicato o non sei riuscito a risolverlo.", {}, {}),
	};
}

bool sceneItemsCb(obs_scene_t *, obs_sceneitem_t *item, void *param)
{
	auto *arr = static_cast<QJsonArray *>(param);
	arr->append(QJsonObject{{"name", QString::fromUtf8(obs_source_get_name(obs_sceneitem_get_source(item)))},
				{"visible", obs_sceneitem_visible(item)}});
	return true;
}

bool audioCb(void *param, obs_source_t *src)
{
	if (!(obs_source_get_output_flags(src) & OBS_SOURCE_AUDIO) || obs_source_is_scene(src))
		return true;
	float mul = obs_source_get_volume(src);
	auto *arr = static_cast<QJsonArray *>(param);
	arr->append(QJsonObject{{"name", QString::fromUtf8(obs_source_get_name(src))},
				{"muted", obs_source_muted(src)},
				{"db", mul > 0 ? 20.0 * log10(mul) : -100.0}});
	return true;
}

bool diagSourceCb(void *param, obs_source_t *src)
{
	if (obs_source_is_scene(src) || obs_source_is_group(src))
		return true;
	auto *arr = static_cast<QJsonArray *>(param);
	arr->append(QJsonObject{{"name", QString::fromUtf8(obs_source_get_name(src))},
				{"type", QString::fromUtf8(obs_source_get_id(src))},
				{"width", (int)obs_source_get_width(src)},
				{"height", (int)obs_source_get_height(src)},
				{"active", obs_source_active(src)},
				{"showing", obs_source_showing(src)},
				{"enabled", obs_source_enabled(src)},
				{"muted", obs_source_muted(src)}});
	return true;
}

QJsonObject diagnosis()
{
	QJsonObject d;
	obs_video_info ovi;
	if (obs_get_video_info(&ovi))
		d["video"] = QJsonObject{{"base", QString("%1x%2").arg(ovi.base_width).arg(ovi.base_height)},
					 {"output", QString("%1x%2").arg(ovi.output_width).arg(ovi.output_height)},
					 {"fps", ovi.fps_den ? (double)ovi.fps_num / ovi.fps_den : 0.0}};
	config_t *prof = obs_frontend_get_profile_config();
	if (prof) {
		const char *mode = config_get_string(prof, "Output", "Mode");
		bool adv = mode && strcmp(mode, "Advanced") == 0;
		d["output"] = QJsonObject{
			{"mode", QString::fromUtf8(mode ? mode : "")},
			{"encoder", QString::fromUtf8(config_get_string(prof, adv ? "AdvOut" : "SimpleOutput", adv ? "Encoder" : "StreamEncoder"))},
			{"bitrate_simple", (int)config_get_uint(prof, "SimpleOutput", "VBitrate")},
			{"rec_format", QString::fromUtf8(config_get_string(prof, adv ? "AdvOut" : "SimpleOutput", adv ? "RecFormat2" : "RecFormat2"))}};
	}
	QJsonObject stats;
	stats["render_lagged"] = (int)obs_get_lagged_frames();
	stats["render_total"] = (int)obs_get_total_frames();
	video_t *v = obs_get_video();
	stats["encoder_skipped"] = (int)video_output_get_skipped_frames(v);
	stats["encoder_total"] = (int)video_output_get_total_frames(v);
	stats["active_fps"] = obs_get_active_fps();
	if (obs_output_t *out = obs_frontend_get_streaming_output()) {
		stats["stream_dropped"] = obs_output_get_frames_dropped(out);
		stats["stream_total"] = obs_output_get_total_frames(out);
		stats["stream_reconnecting"] = obs_output_reconnecting(out);
		stats["stream_kbps_total_bytes"] = (double)obs_output_get_total_bytes(out);
		obs_output_release(out);
	}
	d["stats"] = stats;
	QJsonArray sources;
	obs_enum_sources(diagSourceCb, &sources);
	d["sources"] = sources;
	d["plugin_alerts"] = QJsonArray::fromStringList(Assistant::instance().alerts());
	d["streaming"] = obs_frontend_streaming_active();
	d["recording"] = obs_frontend_recording_active();
	return d;
}

QString logTail()
{
	char *dir = os_get_config_path_ptr("obs-studio/logs");
	QDir d(QString::fromUtf8(dir ? dir : ""));
	bfree(dir);
	QFileInfoList files = d.entryInfoList({"*.txt"}, QDir::Files, QDir::Time);
	if (files.isEmpty())
		return "Log non trovato.";
	QFile f(files.first().absoluteFilePath());
	if (!f.open(QIODevice::ReadOnly))
		return "Log non leggibile.";
	QStringList lines = QString::fromUtf8(f.readAll()).split('\n');
	// le righe di avvio con l'elenco dei monitor servono poco: si tengono le ultime 250
	return lines.mid(std::max(0, (int)lines.size() - 250)).join('\n');
}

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

void micCb(void *param, obs_source_t *, const struct audio_data *data, bool)
{
	if (!data->data[0])
		return;
	audio_output_info const *info = audio_output_get_info(obs_get_audio());
	static_cast<ClaudeDock *>(param)->pushAudio((const float *)data->data[0], data->frames,
						     info ? info->samples_per_sec : 48000);
}

} // namespace

ClaudeDock::ClaudeDock(QWidget *parent) : QWidget(parent)
{
	setObjectName("pbClaudeDock");
	auto *lay = new QVBoxLayout(this);
	lay->setContentsMargins(6, 6, 6, 6);
	lay->setSpacing(6);

	banner = new QLabel(this);
	banner->setWordWrap(true);
	banner->setStyleSheet("QLabel { background: #3a2a12; color: #ffd58a; border-radius: 8px; padding: 8px; }");
	lay->addWidget(banner);

	log = new QTextBrowser(this);
	log->setOpenExternalLinks(true);
	log->setStyleSheet("QTextBrowser { background: #1E2028; color: #F2F2F5; border: 0; border-radius: 8px; padding: 6px; }");
	lay->addWidget(log, 1);

	auto *row = new QHBoxLayout();
	row->setSpacing(4);
	input = new QLineEdit(this);
	input->setPlaceholderText(QString::fromUtf8("Scrivi il problema… (es. «la webcam è nera», «la live scatta»)"));
	sendBtn = new QPushButton(QString::fromUtf8("Invia"), this);
	micBtn = new QPushButton(QString::fromUtf8("🎤"), this);
	micBtn->setToolTip(QString::fromUtf8("Premi, parla, ripremi: il messaggio parte da solo"));
	micBtn->setCheckable(true);
	micBtn->setStyleSheet("QPushButton:checked { background: #E5243B; color: white; }");
	// (il simbolo ⚙ non si vede con tutti i caratteri di Windows: scritta chiara)
	auto *gear = new QPushButton(QString::fromUtf8("Chiave"), this);
	gear->setToolTip(QString::fromUtf8("Chiave API di Claude"));
	micBtn->setFixedWidth(34);
	row->addWidget(input, 1);
	row->addWidget(sendBtn);
	micBtn->hide(); // i comandi vocali con Claude sono stati tolti: resta la chat
	expertBtn = new QPushButton(QString::fromUtf8("Non ha risolto? Più bravo"), this);
	expertBtn->setToolTip(QString::fromUtf8("Passa dal modello veloce (Haiku) a quello più bravo (Sonnet) per questa conversazione"));
	connect(expertBtn, &QPushButton::clicked, this, [this]() {
		expert = !expert;
		expertBtn->setText(expert ? QString::fromUtf8("Modello: più bravo") : QString::fromUtf8("Non ha risolto? Più bravo"));
	});
	lay->addWidget(expertBtn);
	row->addWidget(gear);
	lay->addLayout(row);

	connect(sendBtn, &QPushButton::clicked, this, [this]() { send(input->text()); });
	connect(input, &QLineEdit::returnPressed, this, [this]() { send(input->text()); });
	connect(micBtn, &QPushButton::clicked, this, [this]() { toggleMic(); });
	connect(gear, &QPushButton::clicked, this, [this]() { openSettings(); });
	updateBanner();
}

ClaudeDock::~ClaudeDock()
{
	if (micSrc) {
		obs_source_remove_audio_capture_callback(micSrc, micCb, this);
		obs_source_release(micSrc);
	}
}

QString ClaudeDock::key() const
{
	return loadKey();
}

void ClaudeDock::updateBanner()
{
	bool has = !key().isEmpty();
	banner->setText(QString::fromUtf8(has ? "Scrivimi cosa non va in OBS."
					      : "Per usare l'assistente premi «Chiave» e incolla la tua chiave API di Claude.\n") +
			(has ? QString() : QString::fromUtf8(WARNING)));
	banner->setStyleSheet(has ? "QLabel { background: #1f3a2a; color: #9ff0bf; border-radius: 8px; padding: 6px; }"
				  : "QLabel { background: #3a2a12; color: #ffd58a; border-radius: 8px; padding: 8px; }");
}

void ClaudeDock::openSettings()
{
	QDialog dlg(this);
	dlg.setWindowTitle(QString::fromUtf8("Claude: chiave API di Anthropic"));
	auto *lay = new QVBoxLayout(&dlg);
	auto *warn = new QLabel(QString::fromUtf8(WARNING) +
				QString::fromUtf8("\n\nLa chiave la crei su <a href=\"https://console.anthropic.com/settings/keys\">"
						  "console.anthropic.com → API Keys</a> (serve del credito caricato). "
						  "Resta salvata solo su questo PC, cifrata."));
	warn->setWordWrap(true);
	warn->setTextFormat(Qt::RichText);
	warn->setOpenExternalLinks(true);
	lay->addWidget(warn);
	auto *edit = new QLineEdit(&dlg);
	edit->setEchoMode(QLineEdit::Password);
	edit->setPlaceholderText("sk-ant-...");
	edit->setText(key());
	lay->addWidget(edit);
	auto *box = new QDialogButtonBox(QDialogButtonBox::Save | QDialogButtonBox::Cancel, &dlg);
	box->button(QDialogButtonBox::Save)->setText(QString::fromUtf8("Salva"));
	box->button(QDialogButtonBox::Cancel)->setText(QString::fromUtf8("Annulla"));
	lay->addWidget(box);
	connect(box, &QDialogButtonBox::accepted, &dlg, &QDialog::accept);
	connect(box, &QDialogButtonBox::rejected, &dlg, &QDialog::reject);
	dlg.resize(520, 0);
	if (dlg.exec() == QDialog::Accepted) {
		saveKey(edit->text().trimmed());
		updateBanner();
	}
}

void ClaudeDock::addLine(const QString &who, const QString &text, const QString &color)
{
	// grassetto (**testo**) e codice (`testo`) come li scrive l'assistente, senza asterischi in vista
	QString h = text.toHtmlEscaped();
	h.replace(QRegularExpression("\\*\\*(.+?)\\*\\*"), "<b>\\1</b>");
	h.replace(QRegularExpression("`([^`]+)`"), "<span style=\"background:#2a2c36\">\\1</span>");
	h.replace("\n", "<br>");
	log->append(QString("<p style=\"margin:4px 0\"><b style=\"color:%1\">%2</b> %3</p>").arg(color, who.toHtmlEscaped(), h));
	log->verticalScrollBar()->setValue(log->verticalScrollBar()->maximum());
}

void ClaudeDock::send(const QString &raw)
{
	QString text = raw.trimmed();
	if (text.isEmpty() || busy)
		return;
	if (!switches::assistant) {
		addLine("Assistente:", QString::fromUtf8("momentaneamente disattivato per manutenzione: riprova più tardi."), "#ffd58a");
		return;
	}
	if (key().isEmpty()) {
		updateBanner();
		addLine("Assistente:", QString::fromUtf8("manca la chiave API (tasto «Chiave»)."), "#ffd58a");
		return;
	}
	input->clear();
	addLine("Tu:", text, "#FFC83D");
	history.append(QJsonObject{{"role", "user"}, {"content", text}});
	while (history.size() > 30) // si tiene solo la parte recente della conversazione
		history.removeFirst();
	while (!history.isEmpty() && history.first().toObject().value("role").toString() != "user")
		history.removeFirst();
	busy = true;
	sendBtn->setEnabled(false);
	std::thread([this]() { run(); }).detach();
}

void ClaudeDock::run()
{
	QString apiKey = key();
	auto ui = [this](std::function<void()> f) { QMetaObject::invokeMethod(this, f, Qt::BlockingQueuedConnection); };
	auto say = [this](const QString &t, const QString &c) {
		QMetaObject::invokeMethod(this, [this, t, c]() {
			addLine("Assistente:", t, c);
			Regia::instance().sendRaw(QJsonObject{{"t", "result"}, {"id", 0}, {"ok", true}, {"assistant", t}});
		}, Qt::QueuedConnection);
	};

	const QString system = QString::fromUtf8(
		"Sei l'assistente di Prime Broadcaster dentro OBS Studio: aiuti uno streamer italiano a risolvere i problemi "
		"di OBS (fonti nere, audio che non si sente o gracchia, fuori sincrono, fotogrammi persi, live che scatta, "
		"cattura gioco nera, browser vuoti, encoder sovraccarico...) e a gestire la diretta. "
		"Rispondi sempre in italiano, chiaro e breve, con passi numerati quando servono e dicendo dove cliccare in OBS "
		"(i menu di OBS sono in italiano). Prima di rispondere a un problema GUARDA davvero: usa obs_diagnosis, "
		"e se serve source_settings e obs_log. Se puoi sistemare tu (mostrare/nascondere fonti, audio, scene) fallo. "
		"Puoi fare quasi tutto in OBS: eliminare/rinominare/copiare scene e fonti, filtri, impostazioni del profilo, "
		"transizioni, modalità studio, fotocamera virtuale, buffer replay, screenshot, profili e raccolte. Le azioni "
		"pericolose chiedono conferma con una finestra: tu chiama lo strumento. Non dire mai che non puoi fare una cosa "
		"se c'è uno strumento adatto. Puoi anche creare scene e aggiungere, sistemare o togliere fonti (create_scene, add_source, set_transform, "
		"set_source_settings, remove_source): per le fonti chiedi solo ciò che serve davvero (es. quale finestra o link). "
		"Non inventare impostazioni che non hai visto. Se il problema è complicato o la tua prima soluzione non ha "
		"funzionato, chiama use_expert. Avviare o terminare diretta e registrazione lo conferma lo streamer con una "
		"finestra: tu chiama lo strumento.");

	for (int round = 0; round < 8; round++) {
		QJsonObject req{{"model", expert ? MODEL_EXPERT : MODEL_FAST}, {"max_tokens", 1500}, {"system", system}, {"tools", tools()},
				{"messages", history}};
		HttpResponse r = http_request("POST", "https://api.anthropic.com/v1/messages",
					      {{"x-api-key", apiKey.toStdString()},
					       {"anthropic-version", "2023-06-01"},
					       {"content-type", "application/json"}},
					      QJsonDocument(req).toJson(QJsonDocument::Compact).toStdString());
		QJsonObject res = QJsonDocument::fromJson(QByteArray::fromStdString(r.body)).object();
		if (!r.ok()) {
			QString msg = res.value("error").toObject().value("message").toString();
			if (r.status == 401)
				msg = QString::fromUtf8("la chiave API non è valida (tasto «Chiave»).");
			else if (msg.contains("credit", Qt::CaseInsensitive))
				msg = QString::fromUtf8("sul tuo account Anthropic non c'è credito: va caricato su console.anthropic.com.");
			else if (msg.isEmpty())
				msg = QString::fromUtf8("non riesco a raggiungere Anthropic (%1).").arg(r.status ? QString::number(r.status) : QString::fromStdString(r.error));
			obs_log(LOG_WARNING, "claude: errore %d %s", r.status, r.body.substr(0, 300).c_str());
			say(msg, "#ff7a85");
			history.removeLast(); // il messaggio non è andato: si può riscrivere
			break;
		}
		QJsonArray content = res.value("content").toArray();
		history.append(QJsonObject{{"role", "assistant"}, {"content", content}});
		QJsonArray results;
		for (const QJsonValue &v : content) {
			QJsonObject b = v.toObject();
			if (b.value("type") == "text" && !b.value("text").toString().trimmed().isEmpty())
				say(b.value("text").toString().trimmed(), "#D97757");
			if (b.value("type") != "tool_use")
				continue;
			QString name = b.value("name").toString();
			QJsonObject in = b.value("input").toObject();
			QString out;
			bool isError = false;

			if (name == "set_title" || name == "set_category" || name == "send_chat") {
				Twitch &tw = Twitch::instance();
				if (!tw.linked()) {
					out = "Twitch non è collegato al plugin.";
					isError = true;
				} else if (name == "set_title") {
					isError = !tw.setTitle(in.value("title").toString());
					out = isError ? "Twitch ha rifiutato il titolo." : "Titolo cambiato.";
				} else if (name == "set_category") {
					Twitch::Category c = tw.search(in.value("name").toString());
					isError = c.id.isEmpty() || !tw.setCategory(c.id);
					out = isError ? "Categoria non trovata o rifiutata." : "Categoria impostata: " + c.name;
				} else {
					QString me = tw.broadcasterId();
					QJsonObject body{{"broadcaster_id", me}, {"sender_id", me}, {"message", in.value("message").toString()}};
					isError = me.isEmpty() || !tw.helix("POST", "chat/messages", body, nullptr);
					out = isError ? "Messaggio non inviato." : "Messaggio inviato in chat.";
				}
			} else {
				ui([&]() {
					auto byName = [](const QString &n) { return obs_get_source_by_name(n.toUtf8().constData()); };
					auto ask = [this](const QString &q) {
						return QMessageBox::question(this, QString::fromUtf8("L'assistente chiede conferma"), q,
									     QMessageBox::Yes | QMessageBox::No, QMessageBox::No) == QMessageBox::Yes;
					};
					if (name == "obs_state") {
						QJsonObject st;
						QJsonArray scenes;
						obs_frontend_source_list list = {};
						obs_frontend_get_scenes(&list);
						for (size_t i = 0; i < list.sources.num; i++)
							scenes.append(QString::fromUtf8(obs_source_get_name(list.sources.array[i])));
						obs_frontend_source_list_free(&list);
						st["scenes"] = scenes;
						if (obs_source_t *cur = obs_frontend_get_current_scene()) {
							st["current_scene"] = QString::fromUtf8(obs_source_get_name(cur));
							QJsonArray items;
							obs_scene_enum_items(obs_scene_from_source(cur), sceneItemsCb, &items);
							st["current_scene_sources"] = items;
							obs_source_release(cur);
						}
						QJsonArray audio;
						obs_enum_sources(audioCb, &audio);
						st["audio"] = audio;
						st["streaming"] = obs_frontend_streaming_active();
						st["recording"] = obs_frontend_recording_active();
						out = QString::fromUtf8(QJsonDocument(st).toJson(QJsonDocument::Compact));
					} else if (name == "obs_diagnosis") {
						out = QString::fromUtf8(QJsonDocument(diagnosis()).toJson(QJsonDocument::Compact));
					} else if (name == "obs_log") {
						out = logTail();
					} else if (name == "source_settings") {
						obs_source_t *s = byName(in.value("source").toString());
						if (!s) {
							out = "Fonte non trovata.", isError = true;
						} else {
							obs_data_t *sd = obs_source_get_settings(s);
							out = QString::fromUtf8(obs_source_get_id(s)) + " " + QString::fromUtf8(obs_data_get_json(sd));
							obs_data_release(sd);
						}
						obs_source_release(s);
					} else if (name == "create_scene") {
						QString n = in.value("name").toString();
						obs_source_t *ex = byName(n);
						if (ex) {
							out = "Esiste già una fonte o scena con questo nome.", isError = true;
							obs_source_release(ex);
						} else {
							obs_scene_t *sc = obs_scene_create(n.toUtf8().constData());
							out = sc ? "Scena creata." : "Non riuscito.";
							obs_scene_release(sc);
						}
					} else if (name == "add_source" || name == "set_source_settings" || name == "set_transform" ||
						   name == "remove_source") {
						QString scName = in.value("scene").toString();
						obs_source_t *scSrc = scName.isEmpty() ? obs_frontend_get_current_scene() : byName(scName);
						obs_scene_t *scene = scSrc ? obs_scene_from_source(scSrc) : nullptr;
						QString srcName = in.value(name == "add_source" ? "name" : "source").toString();
						obs_data_t *settings = obs_data_create_from_json(
							QJsonDocument(in.value("settings").toObject()).toJson(QJsonDocument::Compact).constData());
						if (name == "set_source_settings") {
							obs_source_t *src = byName(srcName);
							if (src) {
								obs_source_update(src, settings);
								out = "Impostazioni cambiate.";
							} else
								out = "Fonte non trovata.", isError = true;
							obs_source_release(src);
						} else if (!scene) {
							out = "Scena non trovata.", isError = true;
						} else if (name == "add_source") {
							static const QMap<QString, QString> ids{
								{"browser", "browser_source"},     {"image", "image_source"},
								{"media", "ffmpeg_source"},        {"text", "text_gdiplus_v3"},
								{"color", "color_source_v3"},      {"window_capture", "window_capture"},
								{"game_capture", "game_capture"},  {"monitor_capture", "monitor_capture"},
								{"webcam", "dshow_input"},         {"mic", "wasapi_input_capture"},
								{"desktop_audio", "wasapi_output_capture"}};
							QString kind = in.value("kind").toString();
							obs_source_t *src = nullptr;
							if (kind == "existing")
								src = byName(srcName);
							else if (ids.contains(kind)) {
								obs_source_t *ex = byName(srcName);
								if (ex) {
									obs_source_release(ex);
									out = "Esiste già una fonte con questo nome: usa kind existing o un altro nome.";
									isError = true;
								} else
									src = obs_source_create(ids.value(kind).toUtf8().constData(),
												srcName.toUtf8().constData(), settings, nullptr);
							} else if (out.isEmpty())
								out = "Tipo di fonte sconosciuto.", isError = true;
							if (src) {
								obs_scene_add(scene, src);
								out = "Fonte aggiunta.";
								obs_source_release(src);
							} else if (out.isEmpty())
								out = "Fonte non trovata.", isError = true;
						} else {
							obs_sceneitem_t *it = obs_scene_find_source(scene, srcName.toUtf8().constData());
							if (!it) {
								out = "Fonte non trovata nella scena.", isError = true;
							} else if (name == "remove_source") {
								obs_sceneitem_remove(it);
								out = "Fonte tolta dalla scena.";
							} else {
								vec2 pos;
								obs_sceneitem_get_pos(it, &pos);
								if (in.contains("x"))
									pos.x = (float)in.value("x").toDouble();
								if (in.contains("y"))
									pos.y = (float)in.value("y").toDouble();
								obs_sceneitem_set_pos(it, &pos);
								if (in.contains("width") || in.contains("height")) {
									obs_source_t *src = obs_sceneitem_get_source(it);
									vec2 b;
									b.x = (float)in.value("width").toDouble(obs_source_get_width(src));
									b.y = (float)in.value("height").toDouble(obs_source_get_height(src));
									obs_sceneitem_set_bounds_type(it, OBS_BOUNDS_SCALE_INNER);
									obs_sceneitem_set_bounds(it, &b);
								}
								out = "Fonte sistemata.";
							}
						}
						obs_data_release(settings);
						obs_source_release(scSrc);
					} else if (name == "delete_scene" || name == "delete_source") {
						QString n = in.value(name == "delete_scene" ? "scene" : "source").toString();
						obs_source_t *src = byName(n);
						if (!src) {
							out = "Non trovata.", isError = true;
						} else if (ask(QString::fromUtf8("Eliminare «%1»? Non si può annullare.").arg(n))) {
							obs_source_remove(src);
							out = "Eliminata.";
						} else
							out = "Lo streamer ha detto di no.";
						obs_source_release(src);
					} else if (name == "rename") {
						obs_source_t *src = byName(in.value("old").toString());
						if (src) {
							obs_source_set_name(src, in.value("new").toString().toUtf8().constData());
							out = "Rinominata.";
						} else
							out = "Non trovata.", isError = true;
						obs_source_release(src);
					} else if (name == "duplicate_scene") {
						obs_source_t *src = byName(in.value("scene").toString());
						obs_scene_t *sc = src ? obs_scene_from_source(src) : nullptr;
						if (sc) {
							obs_scene_t *copy = obs_scene_duplicate(sc, in.value("name").toString().toUtf8().constData(), OBS_SCENE_DUP_REFS);
							obs_scene_release(copy);
							out = "Scena copiata.";
						} else
							out = "Scena non trovata.", isError = true;
						obs_source_release(src);
					} else if (name == "add_filter" || name == "set_filter" || name == "remove_filter" || name == "list_filters") {
						obs_source_t *src = byName(in.value("source").toString());
						if (!src) {
							out = "Fonte non trovata.", isError = true;
						} else if (name == "list_filters") {
							QJsonArray arr;
							obs_source_enum_filters(
								src,
								[](obs_source_t *, obs_source_t *f, void *p) {
									obs_data_t *d = obs_source_get_settings(f);
									static_cast<QJsonArray *>(p)->append(QJsonObject{
										{"name", QString::fromUtf8(obs_source_get_name(f))},
										{"id", QString::fromUtf8(obs_source_get_id(f))},
										{"enabled", obs_source_enabled(f)},
										{"settings", QJsonDocument::fromJson(obs_data_get_json(d)).object()}});
									obs_data_release(d);
								},
								&arr);
							out = QString::fromUtf8(QJsonDocument(arr).toJson(QJsonDocument::Compact));
						} else {
							QString fname = in.value("name").toString();
							obs_source_t *f = obs_source_get_filter_by_name(src, fname.toUtf8().constData());
							obs_data_t *settings = obs_data_create_from_json(
								QJsonDocument(in.value("settings").toObject()).toJson(QJsonDocument::Compact).constData());
							if (name == "add_filter") {
								static const QMap<QString, QString> ids{
									{"noise_suppress", "noise_suppress_filter_v2"}, {"noise_gate", "noise_gate_filter"},
									{"gain", "gain_filter"},       {"compressor", "compressor_filter"},
									{"limiter", "limiter_filter"}, {"expander", "expander_filter"},
									{"color_correction", "color_filter_v2"}, {"chroma_key", "chroma_key_filter_v2"},
									{"color_key", "color_key_filter_v2"}, {"crop", "crop_filter"},
									{"sharpen", "sharpness_filter_v2"}, {"scroll", "scroll_filter"},
									{"scale", "scale_filter"},     {"mask", "mask_filter_v2"},
									{"delay", "async_delay_filter"}};
								QString kind = in.value("kind").toString();
								if (f) {
									out = "C'è già un filtro con questo nome.", isError = true;
								} else if (!ids.contains(kind)) {
									out = "Tipo di filtro sconosciuto.", isError = true;
								} else {
									obs_source_t *nf = obs_source_create_private(ids.value(kind).toUtf8().constData(),
														     fname.toUtf8().constData(), settings);
									obs_source_filter_add(src, nf);
									obs_source_release(nf);
									out = "Filtro aggiunto.";
								}
							} else if (!f) {
								out = "Filtro non trovato.", isError = true;
							} else if (name == "remove_filter") {
								obs_source_filter_remove(src, f);
								out = "Filtro tolto.";
							} else {
								if (in.contains("settings"))
									obs_source_update(f, settings);
								if (in.contains("enabled"))
									obs_source_set_enabled(f, in.value("enabled").toBool());
								out = "Filtro cambiato.";
							}
							obs_data_release(settings);
							obs_source_release(f);
						}
						obs_source_release(src);
					} else if (name == "get_obs_settings" || name == "set_obs_setting") {
						config_t *prof = obs_frontend_get_profile_config();
						if (!prof) {
							out = "Profilo non disponibile.", isError = true;
						} else if (name == "get_obs_settings") {
							QJsonObject o;
							for (const QJsonValue &k : in.value("keys").toArray()) {
								QStringList sk = k.toString().split('/');
								if (sk.size() == 2)
									o[k.toString()] = QString::fromUtf8(config_get_string(prof, sk[0].toUtf8().constData(),
																sk[1].toUtf8().constData()));
							}
							out = QString::fromUtf8(QJsonDocument(o).toJson(QJsonDocument::Compact));
						} else if (obs_frontend_streaming_active() || obs_frontend_recording_active()) {
							out = "Non si cambiano le impostazioni durante diretta o registrazione.", isError = true;
						} else {
							QString sec = in.value("section").toString(), key = in.value("key").toString(),
								val = in.value("value").toString();
							QString old = QString::fromUtf8(config_get_string(prof, sec.toUtf8().constData(), key.toUtf8().constData()));
							if (ask(QString::fromUtf8("Cambiare l'impostazione %1/%2 da «%3» a «%4»?").arg(sec, key, old, val))) {
								config_set_string(prof, sec.toUtf8().constData(), key.toUtf8().constData(), val.toUtf8().constData());
								config_save_safe(prof, "tmp", nullptr);
								out = "Fatto (prima era " + old + ").";
							} else
								out = "Lo streamer ha detto di no.";
						}
					} else if (name == "set_transition") {
						if (in.contains("name")) {
							obs_frontend_source_list list = {};
							obs_frontend_get_transitions(&list);
							bool found = false;
							for (size_t i = 0; i < list.sources.num; i++)
								if (QString::fromUtf8(obs_source_get_name(list.sources.array[i])) == in.value("name").toString()) {
									obs_frontend_set_current_transition(list.sources.array[i]);
									found = true;
								}
							obs_frontend_source_list_free(&list);
							if (!found)
								out = "Transizione non trovata. ", isError = true;
						}
						if (in.contains("duration"))
							obs_frontend_set_transition_duration((int)in.value("duration").toDouble());
						if (out.isEmpty())
							out = "Fatto.";
					} else if (name == "studio_mode") {
						obs_frontend_set_preview_program_mode(in.value("on").toBool());
						out = "Fatto.";
					} else if (name == "virtual_cam") {
						in.value("on").toBool() ? obs_frontend_start_virtualcam() : obs_frontend_stop_virtualcam();
						out = "Fatto.";
					} else if (name == "replay_buffer") {
						QString a = in.value("action").toString();
						if (a == "start")
							obs_frontend_replay_buffer_start();
						else if (a == "stop")
							obs_frontend_replay_buffer_stop();
						else
							obs_frontend_replay_buffer_save();
						out = "Fatto.";
					} else if (name == "screenshot") {
						obs_frontend_take_screenshot();
						out = "Screenshot salvato nella cartella delle registrazioni.";
					} else if (name == "switch_profile" || name == "switch_collection") {
						QString n = in.value("name").toString();
						if (ask(QString::fromUtf8(name == "switch_profile" ? "Passare al profilo «%1»?" : "Passare alla raccolta di scene «%1»?").arg(n))) {
							std::string nn = n.toStdString();
							QTimer::singleShot(0, [name, nn]() {
								name == "switch_profile" ? obs_frontend_set_current_profile(nn.c_str())
											 : obs_frontend_set_current_scene_collection(nn.c_str());
							});
							out = "Fatto.";
						} else
							out = "Lo streamer ha detto di no.";
					} else if (name == "use_expert") {
						expert = true;
						out = "Da ora risponde il modello più bravo.";
					} else if (name == "switch_scene") {
						obs_source_t *s = byName(in.value("scene").toString());
						if (s && obs_source_is_scene(s)) {
							obs_frontend_set_current_scene(s);
							out = "Scena in onda.";
						} else {
							out = "Scena non trovata.", isError = true;
						}
						obs_source_release(s);
					} else if (name == "set_lock") {
						QString sc = in.value("scene").toString();
						obs_source_t *s = sc.isEmpty() ? obs_frontend_get_current_scene() : byName(sc);
						obs_sceneitem_t *it = s ? obs_scene_find_source_recursive(obs_scene_from_source(s),
								in.value("source").toString().toUtf8().constData()) : nullptr;
						if (it) {
							obs_sceneitem_set_locked(it, in.value("locked").toBool());
							out = "Fatto.";
						} else {
							out = "Fonte non trovata nella scena.", isError = true;
						}
						obs_source_release(s);
					} else if (name == "set_source_visible") {
						QString sc = in.value("scene").toString();
						obs_source_t *s = sc.isEmpty() ? obs_frontend_get_current_scene() : byName(sc);
						obs_sceneitem_t *it = s ? obs_scene_find_source(obs_scene_from_source(s),
								in.value("source").toString().toUtf8().constData()) : nullptr;
						if (it) {
							obs_sceneitem_set_visible(it, in.value("visible").toBool());
							out = "Fatto.";
						} else {
							out = "Fonte non trovata nella scena.", isError = true;
						}
						obs_source_release(s);
					} else if (name == "set_mute" || name == "set_volume") {
						obs_source_t *s = byName(in.value("source").toString());
						if (!s) {
							out = "Fonte non trovata.", isError = true;
						} else if (name == "set_mute") {
							obs_source_set_muted(s, in.value("muted").toBool());
							out = "Fatto.";
						} else {
							obs_source_set_volume(s, (float)pow(10.0, in.value("db").toDouble() / 20.0));
							out = "Volume impostato.";
						}
						obs_source_release(s);
					} else if (name == "stream" || name == "record") {
						bool on = in.value("on").toBool();
						bool isStream = name == "stream";
						QString what = isStream ? (on ? "Avviare la diretta?" : "Terminare la diretta?")
									: (on ? "Avviare la registrazione?" : "Fermare la registrazione?");
						auto ans = QMessageBox::question(this, QString::fromUtf8("L'assistente chiede conferma"),
										 QString::fromUtf8("L'assistente vuole fare questo: ") + what,
										 QMessageBox::Yes | QMessageBox::No, QMessageBox::No);
						if (ans != QMessageBox::Yes) {
							out = "Lo streamer ha detto di no.";
						} else if (isStream) {
							on ? obs_frontend_streaming_start() : obs_frontend_streaming_stop();
							out = "Fatto.";
						} else {
							on ? obs_frontend_recording_start() : obs_frontend_recording_stop();
							out = "Fatto.";
						}
					} else {
						out = "Strumento sconosciuto.", isError = true;
					}
				});
			}
			obs_log(LOG_INFO, "claude: %s %s", name.toUtf8().constData(), isError ? "non riuscito" : "fatto");
			results.append(QJsonObject{{"type", "tool_result"}, {"tool_use_id", b.value("id")},
						   {"content", out}, {"is_error", isError}});
		}
		if (results.isEmpty())
			break;
		history.append(QJsonObject{{"role", "user"}, {"content", results}});
	}
	QMetaObject::invokeMethod(this, [this]() {
		busy = false;
		sendBtn->setEnabled(true);
		if (expertBtn)
			expertBtn->setText(expert ? QString::fromUtf8("Modello: più bravo") : QString::fromUtf8("Non ha risolto? Più bravo"));
		Regia::instance().sendRaw(QJsonObject{{"t", "result"}, {"id", 0}, {"ok", true}, {"assistantDone", true}});
	}, Qt::QueuedConnection);
}

void ClaudeDock::pushAudio(const float *p, uint32_t frames, uint32_t rate)
{
	std::lock_guard<std::mutex> l(audioMx);
	if (!recording)
		return;
	step = rate / 16000.0;
	for (uint32_t i = 0; i < frames; i++) {
		acc += p[i];
		count++;
		pos += 1.0;
		if (pos < next)
			continue;
		next += step;
		float v = acc / (float)count * 32767.0f;
		acc = 0;
		count = 0;
		pcm.push_back((short)(v > 32767.f ? 32767.f : (v < -32768.f ? -32768.f : v)));
	}
	if (pcm.size() > 16000 * 60) // al massimo un minuto
		recording = false;
}

void ClaudeDock::toggleMic()
{
	if (micBtn->isChecked()) {
		if (!micSrc) {
			obs_source_t *found = nullptr;
			obs_enum_sources(firstMic, &found);
			if (!found) {
				micBtn->setChecked(false);
				addLine("Claude:", QString::fromUtf8("non trovo un microfono in OBS."), "#ff7a85");
				return;
			}
			micSrc = obs_source_get_ref(found);
			obs_source_add_audio_capture_callback(micSrc, micCb, this);
		}
		std::lock_guard<std::mutex> l(audioMx);
		pcm.clear();
		pos = next = 0;
		acc = 0;
		count = 0;
		recording = true;
		micBtn->setText(QString::fromUtf8("⏹"));
		return;
	}
	std::vector<short> audio;
	{
		std::lock_guard<std::mutex> l(audioMx);
		recording = false;
		audio.swap(pcm);
	}
	micBtn->setText(QString::fromUtf8("🎤"));
	micBtn->setEnabled(false);
	input->setPlaceholderText(QString::fromUtf8("Trascrivo…"));
	std::thread([this, audio]() {
		QString text = voice_transcribe(audio);
		QMetaObject::invokeMethod(this, [this, text]() {
			micBtn->setEnabled(true);
			input->setPlaceholderText(QString::fromUtf8("Chiedi a Claude…"));
			if (text.isEmpty())
				addLine("Claude:", QString::fromUtf8("non ho capito (serve Whisper dei comandi vocali, che si scarica da solo la prima volta)."), "#ffd58a");
			else
				send(text);
		}, Qt::QueuedConnection);
	}).detach();
}

static ClaudeDock *g_assistant = nullptr;

// L'assistente è un pannello (Pannelli → Assistente): «window» lo crea se serve e lo mostra
QWidget *ClaudeDock::window(QWidget *parent)
{
	if (!g_assistant) {
		g_assistant = new ClaudeDock(parent);
		obs_frontend_add_dock_by_id("prime-broadcaster-assistant", "Assistente \xC2\xB7 Prime Broadcaster", g_assistant);
	}
	QWidget *w = g_assistant;
	while (w->parentWidget() && !qobject_cast<QDockWidget *>(w))
		w = w->parentWidget();
	return w;
}

ClaudeDock *ClaudeDock::instance()
{
	return g_assistant;
}

void ClaudeDock::ask(const QString &text)
{
	send(text);
}
