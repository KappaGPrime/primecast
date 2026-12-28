#include "i18n.hpp"
#include "safe_file.hpp"
#include "linked.hpp"

#include "auth.hpp"
#include "config.hpp"
#include "http.hpp"
#include "twitch.hpp"
#include "twitch_web.hpp"

#include <obs-module.h>

#include <QCryptographicHash>
#include <QDateTime>
#include <QCoreApplication>
#include <QDesktopServices>
#include <QDir>
#include <QFile>
#include <QJsonDocument>
#include <QPointer>
#include <QRandomGenerator>
#include <QTcpServer>
#include <QTcpSocket>
#include <QTimer>
#include <QUrl>
#include <QUrlQuery>

#include <mutex>
#include <thread>

namespace linked {

namespace {

const quint16 PORT = 47824;

std::mutex mtx;
QJsonObject store; // { kick: {access, refresh, exp, channel, name, login}, youtube: {...}, multi: {twitch: bool, ...} }
bool loaded = false;
std::mutex renewMutex; // un rinnovo alla volta: Kick cambia il codice a ogni uso

QString file()
{
	char *p = obs_module_config_path("linked.json");
	QString f = QString::fromUtf8(p ? p : "linked.json");
	bfree(p);
	return f;
}

void loadLocked()
{
	if (loaded)
		return;
	loaded = true;
	QFile f(file());
	if (f.open(QIODevice::ReadOnly))
		store = QJsonDocument::fromJson(f.readAll()).object();
}

void saveLocked()
{
	char *dir = obs_module_config_path("");
	if (dir) {
		QDir().mkpath(QString::fromUtf8(dir));
		bfree(dir);
	}
	pbSaveFile(file(), QJsonDocument(store).toJson(QJsonDocument::Compact));
}

bool isMain(const QString &p)
{
	return Auth::instance().loggedIn() && Auth::instance().platform() == p;
}

QPointer<QTcpServer> server;

const char *PAGE = "<!doctype html><html lang=\"it\"><meta charset=\"utf-8\"><title>Prime Broadcaster</title>"
		   "<body style=\"background:#14151a;color:#eee;font:16px system-ui;display:grid;place-items:center;"
		   "height:100vh;margin:0\"><div>Fatto: puoi chiudere questa scheda e tornare su OBS.</div></body></html>";

// Streamlabs: in OBS resta da dire se l'account trovato è quello giusto
const char *PAGE_CONFIRM = "<!doctype html><html lang=\"it\"><meta charset=\"utf-8\"><title>Prime Broadcaster</title>"
			   "<body style=\"background:#14151a;color:#eee;font:16px system-ui;display:grid;place-items:center;"
			   "height:100vh;margin:0\"><div>Torna su OBS e conferma l'account. Questa scheda la puoi chiudere.</div></body></html>";

const char *PAGE_ERR = "<!doctype html><html lang=\"it\"><meta charset=\"utf-8\"><title>Prime Broadcaster</title>"
		       "<body style=\"background:#14151a;color:#eee;font:16px system-ui;display:grid;place-items:center;"
		       "height:100vh;margin:0\"><div>Collegamento non riuscito: chiudi questa scheda e torna su OBS.</div></body></html>";

} // namespace

std::mutex &renewing()
{
	return renewMutex;
}

QJsonObject session()
{
	std::lock_guard<std::mutex> lk(mtx);
	loadLocked();
	return store;
}

void setSession(const QJsonObject &o)
{
	std::lock_guard<std::mutex> lk(mtx);
	loaded = true;
	store = o;
	saveLocked();
}

bool has(const QString &p)
{
	if (p == "twitch")
		return Twitch::instance().linked();
	if (isMain(p))
		return true;
	std::lock_guard<std::mutex> lk(mtx);
	loadLocked();
	return !store.value(p).toObject().value("refresh").toString().isEmpty();
}

QString name(const QString &p)
{
	if (p == "twitch")
		return Twitch::instance().login();
	if (isMain(p))
		return Auth::instance().displayName();
	std::lock_guard<std::mutex> lk(mtx);
	loadLocked();
	return store.value(p).toObject().value("name").toString();
}

QString channelId(const QString &p)
{
	if (p == "twitch")
		return Twitch::instance().broadcasterId();
	if (isMain(p))
		return Auth::instance().platformChannelId();
	std::lock_guard<std::mutex> lk(mtx);
	loadLocked();
	return store.value(p).toObject().value("channel").toString();
}

QString login(const QString &p)
{
	if (p == "twitch")
		return Twitch::instance().login();
	std::lock_guard<std::mutex> lk(mtx);
	loadLocked();
	return store.value(p).toObject().value("login").toString();
}

QString token(const QString &p)
{
	if (p == "twitch")
		return Twitch::instance().wsToken();
	if (isMain(p))
		return Auth::instance().platformAccessToken();
	std::lock_guard<std::mutex> one(renewMutex);
	QString refresh;
	{
		std::lock_guard<std::mutex> lk(mtx);
		loadLocked();
		QJsonObject a = store.value(p).toObject();
		if (a.value("exp").toDouble() - 120 > QDateTime::currentSecsSinceEpoch())
			return a.value("access").toString();
		refresh = a.value("refresh").toString();
	}
	if (refresh.isEmpty())
		return QString();
	QString err;
	QString session = Auth::instance().accessToken(err);
	if (session.isEmpty())
		return QString();
	QJsonObject req;
	req["refresh_token"] = refresh;
	std::string path = p == "kick" ? "/v1/oauth/kick/token" : "/v1/oauth/google/token";
	HttpResponse res = http_request("POST", std::string(PRIMECAST_FILES_URL) + path,
					{{"Content-Type", "application/json"},
					 {"Authorization", "Bearer " + session.toStdString()}},
					QJsonDocument(req).toJson(QJsonDocument::Compact).toStdString());
	if (!res.ok())
		return QString();
	QJsonObject o = QJsonDocument::fromJson(QByteArray::fromStdString(res.body)).object();
	QString a = o.value("access_token").toString();
	if (a.isEmpty())
		return QString();
	std::lock_guard<std::mutex> lk(mtx);
	QJsonObject acc = store.value(p).toObject();
	acc["access"] = a;
	acc["exp"] = (double)(QDateTime::currentSecsSinceEpoch() + o.value("expires_in").toInt(3600));
	if (!o.value("refresh_token").toString().isEmpty())
		acc["refresh"] = o.value("refresh_token").toString();
	store[p] = acc;
	saveLocked();
	return a;
}

// Accesso a una piattaforma nel browser del PC, passando dal nostro server: torna la risposta con i suoi token
// inObs: in una finestra di OBS con cookie suoi (per scegliere un altro account) invece che nel browser del PC
static void webLogin(const QString &p, std::function<void(bool, QString, QJsonObject)> done, bool inObs = false)
{
	if (server) {
		server->close();
		server->deleteLater();
	}
	auto *srv = new QTcpServer();
	server = srv;
	if (!srv->listen(QHostAddress::LocalHost, PORT)) {
		srv->deleteLater();
		if (done)
			done(false, TR("porta del PC occupata: chiudi e riapri OBS"), QJsonObject());
		return;
	}
	QString verifier;
	for (int i = 0; i < 64; i++)
		verifier += QChar("ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"[QRandomGenerator::global()->bounded(64)]);
	QByteArray challenge = QCryptographicHash::hash(verifier.toUtf8(), QCryptographicHash::Sha256)
				       .toBase64(QByteArray::Base64UrlEncoding | QByteArray::OmitTrailingEquals);
	auto finished = std::make_shared<bool>(false);
	QPointer<QTcpServer> alive(srv);
	auto finish = [alive, done, finished](bool ok, const QString &err, const QJsonObject &reply) {
		if (*finished || !alive) // già finito, o l'utente ha rinunciato (cancelLink)
			return;
		*finished = true;
		alive->close();
		alive->deleteLater();
		if (done)
			done(ok, err, reply);
	};
	QTimer::singleShot(5 * 60 * 1000, srv, [finish]() { finish(false, TR("tempo scaduto: riprova"), QJsonObject()); });
	QObject::connect(srv, &QTcpServer::newConnection, srv, [srv, p, verifier, finish]() {
		while (srv->hasPendingConnections()) {
			QTcpSocket *sock = srv->nextPendingConnection();
			QObject::connect(sock, &QTcpSocket::readyRead, sock, [sock, p, verifier, finish]() {
				QByteArray buf = sock->property("buf").toByteArray() + sock->readAll();
				sock->setProperty("buf", buf);
				if (!buf.contains("\r\n\r\n"))
					return;
				QList<QByteArray> parts = buf.left(buf.indexOf("\r\n")).split(' ');
				QUrl url(QString::fromUtf8(parts.size() > 1 ? parts[1] : QByteArray("/")));
				bool good = url.path() != "/callback" || QUrlQuery(url).hasQueryItem("pbcode");
				QByteArray page(!good ? PAGE_ERR : p == "streamlabs" ? PAGE_CONFIRM : PAGE);
				sock->write("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nConnection: close\r\n"
					    "Content-Length: " +
					    QByteArray::number(page.size()) + "\r\n\r\n" + page);
				sock->disconnectFromHost();
				if (url.path() != "/callback")
					return;
				QUrlQuery q(url);
				QString code = q.queryItemValue("pbcode");
				if (code.isEmpty()) {
					finish(false, q.queryItemValue("error_description", QUrl::FullyDecoded).replace('+', ' '), QJsonObject());
					return;
				}
				std::thread([code, verifier, finish]() {
					QJsonObject req;
					req["code"] = code;
					req["verifier"] = verifier;
					HttpResponse res = http_request("POST", std::string(PRIMECAST_FILES_URL) + "/v1/login/finish",
									{{"Content-Type", "application/json"}},
									QJsonDocument(req).toJson(QJsonDocument::Compact).toStdString());
					QJsonObject o = QJsonDocument::fromJson(QByteArray::fromStdString(res.body)).object();
					bool ok = res.ok() && o.contains("platform_tokens");
					QString err = ok ? QString() : TR("collegamento non riuscito");
					QMetaObject::invokeMethod(qApp, [finish, ok, err, o]() { finish(ok, err, o); });
				}).detach();
			});
		}
	});
	QUrl start(QString(PRIMECAST_FILES_URL) + "/v1/login/" + p + "/start");
	QUrlQuery sq;
	sq.addQueryItem("challenge", QString::fromLatin1(challenge));
	sq.addQueryItem("redirect", QString("http://127.0.0.1:%1/callback").arg(PORT));
	sq.addQueryItem("link", "1");
	start.setQuery(sq);
	if (!inObs) {
		QDesktopServices::openUrl(start);
		return;
	}
	QDialog *web = twitchweb::open(start.toString(QUrl::FullyEncoded), "Streamlabs",
				       QString("http://127.0.0.1:%1/callback").arg(PORT), [finish](bool reached) {
					       if (!reached) // finestra chiusa prima di entrare
						       finish(false, QString(), QJsonObject());
				       });
	if (web) {
		web->setWindowModality(Qt::ApplicationModal);
		web->show();
	}
}

void cancelLink()
{
	if (server) {
		server->close();
		server->deleteLater();
		server = nullptr;
	}
}

void link(const QString &p, std::function<void(bool, QString)> done)
{
	if (p == "twitch") {
		// collegamento di Twitch che c'è già (codice dispositivo), coi permessi della chat e della chiave
		Twitch::instance().startLink();
		if (done)
			done(true, QString());
		return;
	}
	webLogin(p, [p, done](bool ok, const QString &error, const QJsonObject &o) {
		QJsonObject t = o.value("platform_tokens").toObject();
		QJsonObject pr = o.value("platform_profile").toObject();
		ok = ok && !t.value("refresh_token").toString().isEmpty();
		if (ok) {
			QJsonObject acc;
			acc["access"] = t.value("access_token").toString();
			acc["refresh"] = t.value("refresh_token").toString();
			acc["exp"] = t.value("expires_at").toDouble();
			QJsonValue cid = pr.value("channelId");
			acc["channel"] = cid.isString() ? cid.toString() : QString::number((qint64)cid.toDouble());
			acc["name"] = pr.value("display").toString();
			acc["login"] = pr.value("login").toString();
			std::lock_guard<std::mutex> lk(mtx);
			loadLocked();
			store[p] = acc;
			saveLocked();
		}
		if (done)
			done(ok, ok || !error.isEmpty() ? error : TR("collegamento non riuscito"));
	});
}

// Streamlabs (donazioni): non si salva qui, il codice va nel feed e nell'account
void linkStreamlabs(bool another, std::function<void(bool, QString, QJsonObject)> done)
{
	webLogin("streamlabs", [done](bool ok, const QString &error, const QJsonObject &o) {
		QJsonObject t = o.value("platform_tokens").toObject();
		QJsonObject pr = o.value("platform_profile").toObject();
		QJsonObject l;
		l["socket"] = pr.value("socket").toString();
		l["name"] = pr.value("display").toString();
		l["access"] = t.value("access_token").toString();
		l["refresh"] = t.value("refresh_token").toString();
		l["exp"] = t.value("expires_at").toDouble();
		ok = ok && !l.value("socket").toString().isEmpty();
		done(ok, error, l);
	}, another);
}

void unlink(const QString &p)
{
	if (p == "twitch") {
		Twitch::instance().unlink();
		return;
	}
	std::lock_guard<std::mutex> lk(mtx);
	loadLocked();
	store.remove(p);
	saveLocked();
}

bool multistream(const QString &p)
{
	std::lock_guard<std::mutex> lk(mtx);
	loadLocked();
	return store.value("multi").toObject().value(p).toBool(false);
}

void setMultistream(const QString &p, bool on)
{
	std::lock_guard<std::mutex> lk(mtx);
	loadLocked();
	QJsonObject m = store.value("multi").toObject();
	m[p] = on;
	store["multi"] = m;
	saveLocked();
}

} // namespace linked
