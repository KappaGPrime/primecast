#include "i18n.hpp"
#include "multistream.hpp"

#include "auth.hpp"
#include "http.hpp"
#include "linked.hpp"
#include "settings_window.hpp"
#include "tiktok.hpp"
#include "twitch.hpp"

#include <obs-frontend-api.h>
#include <obs-module.h>
#include <plugin-support.h>

#include <QCheckBox>
#include <QCoreApplication>
#include <QDateTime>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QLabel>
#include <QMessageBox>
#include <QPointer>
#include <QPushButton>
#include <QStringList>
#include <QTimer>
#include <QVBoxLayout>

#include <map>
#include <mutex>
#include <thread>
#include <vector>

namespace multistream {

namespace {

const char *PLATFORMS[] = {"twitch", "kick", "youtube"};

QString label(const QString &p)
{
	return p == "kick" ? "Kick" : p == "youtube" ? "YouTube" : "Twitch";
}

struct Extra {
	QString platform;
	obs_output_t *output = nullptr;
	obs_service_t *service = nullptr;
	QString broadcast; // YouTube: trasmissione da chiudere a fine diretta
};

std::mutex mtx;
std::vector<Extra> extras;
std::map<QString, QString> states; // piattaforma -> «✓» o «✗ motivo»
int generation = 0;

// Su quale piattaforma manda già OBS (impostazioni Stream di OBS)
QString mainTarget()
{
	obs_service_t *svc = obs_frontend_get_streaming_service();
	if (!svc)
		return QString();
	obs_data_t *st = obs_service_get_settings(svc);
	QString all = (QString::fromUtf8(obs_data_get_string(st, "service")) + " " +
		       QString::fromUtf8(obs_data_get_string(st, "server")) + " " +
		       QString::fromUtf8(obs_service_get_connect_info(svc, OBS_SERVICE_CONNECT_INFO_SERVER_URL)
						 ? obs_service_get_connect_info(svc, OBS_SERVICE_CONNECT_INFO_SERVER_URL)
						 : ""))
			      .toLower();
	obs_data_release(st);
	if (all.contains("twitch"))
		return "twitch";
	if (all.contains("youtube"))
		return "youtube";
	if (all.contains("kick"))
		return "kick";
	return QString();
}

QJsonObject getJson(const std::string &method, const std::string &url, const QString &token, const QJsonObject &body,
		    QString &err, const HttpHeaders &extra = {})
{
	HttpHeaders h = {{"Authorization", "Bearer " + token.toStdString()}, {"Accept", "application/json"}};
	for (const auto &e : extra)
		h.push_back(e);
	std::string b;
	if (!body.isEmpty()) {
		h.push_back({"Content-Type", "application/json"});
		b = QJsonDocument(body).toJson(QJsonDocument::Compact).toStdString();
	} else if (method == "POST") {
		h.push_back({"Content-Length", "0"});
	}
	HttpResponse r = http_request(method, url, h, b);
	QJsonObject o = QJsonDocument::fromJson(QByteArray::fromStdString(r.body)).object();
	if (!r.ok()) {
		QJsonObject e = o.value("error").toObject();
		QString reason = e.value("errors").toArray().at(0).toObject().value("reason").toString();
		if (reason == "liveStreamingNotEnabled")
			err = TR("dirette non attive sul canale (attivale su youtube.com/features)");
		else if (reason == "quotaExceeded")
			err = TR("limite giornaliero di YouTube finito");
		else
			err = !r.error.empty() ? QString::fromStdString(r.error)
					       : e.value("message").toString().isEmpty() ? QString("errore %1").arg(r.status)
											  : e.value("message").toString();
		return QJsonObject();
	}
	if (o.isEmpty())
		o["ok"] = true;
	return o;
}

// Server e chiave per la piattaforma (bloccante)
bool ingest(const QString &p, QString &server, QString &key, QString &broadcast, QString &err)
{
	QString token = linked::token(p);
	if (token.isEmpty()) {
		err = QString::fromUtf8("accesso scaduto: ricollega l'account");
		return false;
	}
	if (p == "twitch") {
		QJsonObject out;
		if (!Twitch::instance().helix("GET", "streams/key?broadcaster_id=" + linked::channelId("twitch"),
					      QJsonObject(), &out)) {
			err = TR("Twitch non dà la chiave: premi «Ricollega» su Twitch");
			return false;
		}
		key = out.value("data").toArray().at(0).toObject().value("stream_key").toString();
		server = "rtmp://live.twitch.tv/app";
		return !key.isEmpty();
	}
	if (p == "kick") {
		QJsonObject o = getJson("GET", "https://api.kick.com/public/v1/channels", token, QJsonObject(), err);
		QJsonObject s = o.value("data").toArray().at(0).toObject().value("stream").toObject();
		server = s.value("url").toString().trimmed();
		key = s.value("key").toString().trimmed();
		if (server.isEmpty() || key.isEmpty()) {
			if (err.isEmpty())
				err = TR("Kick non ha dato la chiave");
			return false;
		}
		if (!server.contains("://"))
			server = "rtmps://" + server;
		while (server.endsWith('/'))
			server.chop(1);
		if (!server.endsWith("/app"))
			server += "/app";
		return true;
	}
	// YouTube: chiave fissa «Prime Broadcaster» e una trasmissione nuova collegata
	const std::string API = "https://www.googleapis.com/youtube/v3";
	QJsonObject list = getJson("GET", API + "/liveStreams?part=id,snippet,cdn&mine=true&maxResults=50", token,
				   QJsonObject(), err);
	if (!err.isEmpty())
		return false;
	QJsonObject stream;
	for (const QJsonValue &v : list.value("items").toArray())
		if (v.toObject().value("snippet").toObject().value("title").toString() == "Prime Broadcaster")
			stream = v.toObject();
	if (stream.isEmpty()) {
		QJsonObject b{{"snippet", QJsonObject{{"title", "Prime Broadcaster"}}},
			      {"cdn", QJsonObject{{"ingestionType", "rtmp"}, {"resolution", "variable"}, {"frameRate", "variable"}}},
			      {"contentDetails", QJsonObject{{"isReusable", true}}}};
		stream = getJson("POST", API + "/liveStreams?part=id,snippet,cdn,contentDetails", token, b, err);
		if (stream.isEmpty())
			return false;
	}
	QJsonObject ing = stream.value("cdn").toObject().value("ingestionInfo").toObject();
	key = ing.value("streamName").toString();
	server = ing.value("rtmpsIngestionAddress").toString();
	if (server.isEmpty())
		server = ing.value("ingestionAddress").toString();
	QString title = TR("Diretta di ") + Auth::instance().displayName();
	{
		// stesso titolo della diretta su Twitch, se c'è
		Twitch::Channel ch = Twitch::instance().linked() ? Twitch::instance().channel() : Twitch::Channel();
		if (ch.ok && !ch.title.isEmpty())
			title = ch.title;
	}
	QString when = QDateTime::currentDateTimeUtc().addSecs(5).toString("yyyy-MM-ddTHH:mm:ssZ");
	QJsonObject bb{{"snippet", QJsonObject{{"title", title.left(100)}, {"scheduledStartTime", when}}},
		       {"status", QJsonObject{{"privacyStatus", "public"}, {"selfDeclaredMadeForKids", false}}},
		       {"contentDetails", QJsonObject{{"enableAutoStart", true},
						       {"enableAutoStop", true},
						       {"latencyPreference", "low"},
						       {"monitorStream", QJsonObject{{"enableMonitorStream", false}}}}}};
	QJsonObject b = getJson("POST", API + "/liveBroadcasts?part=id,snippet,status,contentDetails", token, bb, err);
	broadcast = b.value("id").toString();
	if (broadcast.isEmpty())
		return false;
	getJson("POST",
		API + "/liveBroadcasts/bind?part=id&id=" + broadcast.toStdString() +
			"&streamId=" + stream.value("id").toString().toStdString(),
		token, QJsonObject(), err);
	return err.isEmpty() && !key.isEmpty() && !server.isEmpty();
}

void startOne(const QString &p, int gen)
{
	std::thread([p, gen]() {
		QString server, key, broadcast, err;
		bool ok = ingest(p, server, key, broadcast, err);
		QMetaObject::invokeMethod(qApp, [p, gen, ok, server, key, broadcast, err]() {
			std::lock_guard<std::mutex> lk(mtx);
			if (gen != generation)
				return; // la diretta è già finita
			if (!ok) {
				states[p] = QString::fromUtf8("✗ ") + err;
				obs_log(LOG_WARNING, "multistream %s: %s", p.toUtf8().constData(), err.toUtf8().constData());
				return;
			}
			obs_output_t *main = obs_frontend_get_streaming_output();
			obs_encoder_t *venc = main ? obs_output_get_video_encoder(main) : nullptr;
			obs_encoder_t *aenc = main ? obs_output_get_audio_encoder(main, 0) : nullptr;
			if (!venc || !aenc) {
				if (main)
					obs_output_release(main);
				states[p] = TR("✗ codifica di OBS non condivisibile (togli «Enhanced Broadcasting»)");
				return;
			}
			obs_data_t *ss = obs_data_create();
			obs_data_set_string(ss, "server", server.toUtf8().constData());
			obs_data_set_string(ss, "key", key.toUtf8().constData());
			Extra e;
			e.platform = p;
			e.broadcast = broadcast;
			e.service = obs_service_create_private("rtmp_custom", ("pb-multi-" + p).toUtf8().constData(), ss);
			obs_data_release(ss);
			e.output = obs_output_create("rtmp_output", ("Prime Broadcaster · " + label(p)).toUtf8().constData(),
						     nullptr, nullptr);
			obs_output_set_service(e.output, e.service);
			obs_output_set_video_encoder(e.output, venc);
			obs_output_set_audio_encoder(e.output, aenc, 0);
			obs_output_set_reconnect_settings(e.output, 20, 5);
			obs_output_release(main);
			if (obs_output_start(e.output)) {
				states[p] = QString::fromUtf8("✓");
				obs_log(LOG_INFO, "multistream: in diretta anche su %s", p.toUtf8().constData());
			} else {
				const char *le = obs_output_get_last_error(e.output);
				states[p] = TR("✗ non parte") + (le ? QString(" (") + le + ")" : QString());
			}
			extras.push_back(e);
		});
	}).detach();
}

} // namespace

bool streamKey(const QString &p, QString &server, QString &key, QString &err)
{
	QString none;
	return p != "youtube" && ingest(p, server, key, none, err);
}

void onStreamingStarted()
{
	QString mainP = mainTarget();
	std::lock_guard<std::mutex> lk(mtx);
	generation++;
	states.clear();
	for (const char *pc : PLATFORMS) {
		QString p = pc;
		if (p == mainP || !linked::multistream(p) || !linked::has(p))
			continue;
		states[p] = TR("in partenza…");
		startOne(p, generation);
	}
}

void onStreamingStopping()
{
	std::vector<Extra> list;
	{
		std::lock_guard<std::mutex> lk(mtx);
		generation++;
		list.swap(extras);
		states.clear();
	}
	for (Extra &e : list) {
		obs_output_stop(e.output);
		obs_output_release(e.output);
		obs_service_release(e.service);
		if (!e.broadcast.isEmpty()) {
			QString id = e.broadcast;
			std::thread([id]() {
				QString token = linked::token("youtube");
				if (token.isEmpty())
					return;
				QString err;
				getJson("POST",
					"https://www.googleapis.com/youtube/v3/liveBroadcasts/transition?broadcastStatus=complete&part=id&id=" +
						id.toStdString(),
					token, QJsonObject(), err);
			}).detach();
		}
	}
}

QString statusText()
{
	std::lock_guard<std::mutex> lk(mtx);
	if (states.empty())
		return QString();
	QStringList parts;
	for (const auto &s : states)
		parts << label(s.first) + " " + s.second;
	return QString::fromUtf8("Multistream: ") + parts.join(" · ");
}

QString mainLabel()
{
	QString m = mainTarget();
	return m.isEmpty() ? QString() : label(m);
}

bool obsStreamsToTikTok()
{
	obs_service_t *svc = obs_frontend_get_streaming_service();
	const char *u = svc ? obs_service_get_connect_info(svc, OBS_SERVICE_CONNECT_INFO_SERVER_URL) : nullptr;
	return u && QString::fromUtf8(u).contains("tiktok", Qt::CaseInsensitive);
}

QCheckBox *alsoHere(const QString &p, QWidget *parent)
{
	auto *c = new QCheckBox(TR("Manda la diretta anche qui"), parent);
	c->setChecked(linked::multistream(p));
	c->setToolTip(TR("Quando avvii la diretta in OBS parte anche lì, con la stessa codifica: al PC non pesa di più, serve solo più "
			 "connessione in uscita."));
	QObject::connect(c, &QCheckBox::toggled, c, [p](bool on) { linked::setMultistream(p, on); });
	return c;
}

bool obsStreamsElsewhere(const QString &p)
{
	QString m = mainTarget();
	return m != p && (!m.isEmpty() || linked::multistream(p));
}

QWidget *section()
{
	auto *box = new QWidget();
	box->setObjectName("page");
	auto *v = new QVBoxLayout(box);
	v->setContentsMargins(0, 0, 0, 0);
	v->setSpacing(8);
	v->addWidget(settingswin::section(TR("Altre piattaforme")));
	struct Row {
		QString p;
		settingswin::Card card;
		QCheckBox *multi;
	};
	auto rows = std::make_shared<std::vector<Row>>();
	for (const char *pc : PLATFORMS) {
		QString p = pc;
		settingswin::Card card = settingswin::card(label(p), QString(), true, true);
		QCheckBox *multi = alsoHere(p, card.frame);
		card.column->addWidget(multi);
		QPointer<QWidget> self(box);
		QObject::connect(card.button, &QPushButton::clicked, box, [p, self]() {
			if (linked::has(p)) {
				if (QMessageBox::question(self, label(p), TR("Scollegare %1?").arg(label(p))) == QMessageBox::Yes)
					linked::unlink(p);
				return;
			}
			linked::link(p, [self, p](bool ok, const QString &err) {
				if (!ok && self)
					QMessageBox::warning(self, label(p), QString("%1: %2").arg(label(p), err));
			});
		});
		v->addWidget(card.frame);
		rows->push_back({p, card, multi});
	}
	v->addWidget(tiktok::row());
	auto *status = settingswin::text(QString());
	v->addWidget(status);
	v->addWidget(settingswin::text(TR("La diretta parte sempre dall’account messo in OBS, in Impostazioni › Dirette.")));
	auto refresh = [rows, status]() {
		QString mainP = mainTarget();
		for (Row &r : *rows) {
			bool has = linked::has(r.p);
			// quella con cui si è entrati sta già in alto, in «Il tuo canale»
			r.card.frame->setVisible(!(Auth::instance().loggedIn() && Auth::instance().platform() == r.p));
			r.card.hint->setText(has ? TR("Collegato come %1").arg(linked::name(r.p))
						 : TR("Non collegato · chat unificata e diretta anche lì"));
			settingswin::setDot(r.card.dot, has ? "#3CDC8C" : "#5C5F6B");
			r.card.button->setText(has ? TR("Scollega") : TR("Collega"));
			r.multi->setVisible(has && r.p != mainP);
		}
		status->setText(statusText());
		status->setVisible(!status->text().isEmpty());
	};
	refresh();
	auto *timer = new QTimer(box);
	QObject::connect(timer, &QTimer::timeout, box, refresh);
	timer->start(2000);
	return box;
}

} // namespace multistream
