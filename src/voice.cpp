#include "voice.hpp"
#include "assistant.hpp"
#include "voice_winrt.hpp"

#include <obs-frontend-api.h>
#include <obs-module.h>
#include <plugin-support.h>

#include <QFile>
#include <cstring>
#include <QJsonDocument>
#include <QJsonObject>
#include <QMetaObject>
#include <QRegularExpression>
#include <QStringList>
#include <QTimer>

namespace {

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

// Nome di scena "pronunciabile": niente emoji né simboli.
QString speakable(const QString &name)
{
	QString s = name.toLower();
	s.replace(QRegularExpression("[^\\p{L}\\p{N}]+"), " ");
	return s.simplified();
}

const char *NUMBERS[] = {"uno",      "due",    "tre",         "quattro",  "cinque",     "sei",     "sette",
			 "otto",     "nove",   "dieci",       "undici",   "dodici",     "tredici", "quattordici",
			 "quindici", "sedici", "diciassette", "diciotto", "diciannove", "venti"};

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

bool setMicMuted(void *param, obs_source_t *src)
{
	const char *id = obs_source_get_unversioned_id(src);
	if (id && strcmp(id, "wasapi_input_capture") == 0 && obs_source_active(src))
		obs_source_set_muted(src, *static_cast<bool *>(param));
	return true;
}

} // namespace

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
	// Se cambiano le scene si aggiornano le frasi da riconoscere
	connect(timer, &QTimer::timeout, this, [this]() {
		if (on && sceneNames().join('\n') != sceneKey)
			rebuild();
	});
	timer->start(3000);
	if (on)
		QTimer::singleShot(3000, this, [this]() { rebuild(); });
}

void Voice::shutdown()
{
	voice_engine::stop();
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
		rebuild();
	} else {
		voice_engine::stop();
		sceneKey.clear();
		statusText = L("Voice.Off");
		emit statusChanged();
	}
}

void Voice::rebuild()
{
	QStringList scenes = sceneNames();
	sceneKey = scenes.join('\n');

	// Parola d'inizio obbligatoria: così le frasi dette in live per caso non fanno niente.
	const QStringList wake = {"obs", "o bi esse", "regia"};
	std::vector<voice_engine::Phrase> phrases;
	auto add = [&](const QString &text, const QString &tag) {
		for (const QString &w : wake)
			phrases.push_back({(w + " " + text).toStdWString(), tag.toStdWString()});
	};
	for (int i = 0; i < scenes.size(); i++) {
		QString tag = "scene:" + QString::number(i);
		QString n = speakable(scenes[i]);
		if (!n.isEmpty()) {
			add("scena " + n, tag);
			add("metti " + n, tag);
			add("passa a " + n, tag);
			add("metti la scena " + n, tag);
		}
		if (i < 20) {
			add(QString("scena numero ") + NUMBERS[i], tag);
			add(QString("scena ") + NUMBERS[i], tag);
		}
	}
	add("muta il microfono", "mic:off");
	add("togli il microfono", "mic:off");
	add("riattiva il microfono", "mic:on");
	add("rimetti il microfono", "mic:on");
	add("togli il muto", "mic:on");

	statusText = L("Voice.Starting");
	emit statusChanged();
	voice_engine::start(
		phrases, L"it-IT",
		[this](const std::wstring &tag, const std::wstring &) {
			QString t = QString::fromStdWString(tag);
			QMetaObject::invokeMethod(this, [this, t]() { handle(t); });
		},
		[this](voice_engine::Status st, const std::wstring &msg) {
			QString m = QString::fromStdWString(msg);
			QMetaObject::invokeMethod(this, [this, st, m]() {
				if (st == voice_engine::Status::Listening)
					statusText = L("Voice.Listening");
				else if (st == voice_engine::Status::NoLanguage)
					statusText = L("Voice.NoItalian");
				else {
					statusText = L("Voice.Error").arg(m);
					obs_log(LOG_WARNING, "comandi vocali: %s", m.toUtf8().constData());
				}
				emit statusChanged();
			});
		});
}

void Voice::handle(const QString &tag)
{
	if (!on)
		return;
	if (tag.startsWith("scene:")) {
		int index = tag.mid(6).toInt();
		struct obs_frontend_source_list list = {};
		obs_frontend_get_scenes(&list);
		if (index >= 0 && (size_t)index < list.sources.num) {
			obs_source_t *scene = list.sources.array[index];
			obs_frontend_set_current_scene(scene);
			Assistant::instance().toast(
				QString::fromUtf8("\U0001f399️ ") +
				L("Voice.DidScene").arg(QString::fromUtf8(obs_source_get_name(scene))));
		}
		obs_frontend_source_list_free(&list);
	} else if (tag == "mic:off" || tag == "mic:on") {
		bool muted = tag == "mic:off";
		obs_enum_sources(setMicMuted, &muted);
		Assistant::instance().toast(QString::fromUtf8("\U0001f399️ ") +
					    L(muted ? "Voice.DidMicOff" : "Voice.DidMicOn"));
	}
}
