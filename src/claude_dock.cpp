#include "claude_dock.hpp"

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

const char *MODEL = "claude-sonnet-5-5";

const char *WARNING =
	"Claude userà una chiave API di Anthropic: è a consumo, si paga a parte sul sito di Anthropic. "
	"Con l'abbonamento gratuito non funziona: senza chiave restano i comandi base (comandi vocali e regia).";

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
		tool("set_mute", "Muta o riattiva l'audio di una fonte.", {{"source", str("nome della fonte audio")}, {"muted", boolean}},
		     {"source", "muted"}),
		tool("set_volume", "Imposta il volume di una fonte audio in dB (0 = pieno, -20 = più basso).",
		     {{"source", str("nome della fonte audio")}, {"db", QJsonObject{{"type", "number"}}}}, {"source", "db"}),
		tool("stream", "Avvia o termina la diretta di OBS. Chiede sempre conferma allo streamer.", {{"on", boolean}}, {"on"}),
		tool("record", "Avvia o ferma la registrazione di OBS. Chiede sempre conferma allo streamer.", {{"on", boolean}}, {"on"}),
		tool("set_title", "Cambia il titolo della diretta su Twitch.", {{"title", str("nuovo titolo")}}, {"title"}),
		tool("set_category", "Cambia la categoria (gioco) su Twitch cercandola per nome.", {{"name", str("nome del gioco o categoria")}}, {"name"}),
		tool("send_chat", "Scrive un messaggio nella chat di Twitch del canale.", {{"message", str("testo del messaggio")}}, {"message"}),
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
	input->setPlaceholderText(QString::fromUtf8("Chiedi a Claude… (es. «metti la scena Gameplay e muta Discord»)"));
	sendBtn = new QPushButton(QString::fromUtf8("Invia"), this);
	micBtn = new QPushButton(QString::fromUtf8("🎤"), this);
	micBtn->setToolTip(QString::fromUtf8("Premi, parla, ripremi: il messaggio parte da solo"));
	micBtn->setCheckable(true);
	micBtn->setStyleSheet("QPushButton:checked { background: #E5243B; color: white; }");
	auto *gear = new QPushButton(QString::fromUtf8("⚙"), this);
	gear->setToolTip(QString::fromUtf8("Chiave API di Anthropic"));
	for (QPushButton *b : {micBtn, gear})
		b->setFixedWidth(34);
	row->addWidget(input, 1);
	row->addWidget(sendBtn);
	row->addWidget(micBtn);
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
	banner->setText(QString::fromUtf8(has ? "Claude è pronto. Le azioni normali (scene, fonti, audio, chat) le fa subito; "
						"per avviare o fermare diretta e registrazione chiede conferma."
					      : "Per usare Claude premi ⚙ e incolla la tua chiave API di Anthropic.\n") +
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
	log->append(QString("<p style=\"margin:4px 0\"><b style=\"color:%1\">%2</b> %3</p>")
			    .arg(color, who.toHtmlEscaped(), text.toHtmlEscaped().replace("\n", "<br>")));
	log->verticalScrollBar()->setValue(log->verticalScrollBar()->maximum());
}

void ClaudeDock::send(const QString &raw)
{
	QString text = raw.trimmed();
	if (text.isEmpty() || busy)
		return;
	if (key().isEmpty()) {
		updateBanner();
		addLine("Claude:", QString::fromUtf8("manca la chiave API (tasto ⚙)."), "#ffd58a");
		return;
	}
	input->clear();
	addLine("Tu:", text, "#A3A6B4");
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
		QMetaObject::invokeMethod(this, [this, t, c]() { addLine("Claude:", t, c); }, Qt::QueuedConnection);
	};

	const QString system = QString::fromUtf8(
		"Sei Claude dentro OBS, nel plugin Prime Broadcaster. Aiuti uno streamer italiano a gestire la diretta. "
		"Rispondi sempre in italiano, in modo breve. Per agire usa gli strumenti; se non sai i nomi esatti di "
		"scene o fonti chiama prima obs_state. Le azioni normali falle subito senza chiedere. Avviare o "
		"terminare diretta e registrazione lo conferma lo streamer con una finestra: tu chiama lo strumento.");

	for (int round = 0; round < 8; round++) {
		QJsonObject req{{"model", MODEL}, {"max_tokens", 1024}, {"system", system}, {"tools", tools()},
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
				msg = QString::fromUtf8("la chiave API non è valida (tasto ⚙).");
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
				say(b.value("text").toString().trimmed(), "#cbb2ff");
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
					} else if (name == "switch_scene") {
						obs_source_t *s = byName(in.value("scene").toString());
						if (s && obs_source_is_scene(s)) {
							obs_frontend_set_current_scene(s);
							out = "Scena in onda.";
						} else {
							out = "Scena non trovata.", isError = true;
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
						auto ans = QMessageBox::question(this, QString::fromUtf8("Claude chiede conferma"),
										 QString::fromUtf8("Claude vuole fare questo: ") + what,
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
