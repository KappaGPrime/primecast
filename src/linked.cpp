#include "linked.hpp"

#include "auth.hpp"
#include "config.hpp"
#include "http.hpp"
#include "twitch.hpp"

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
	QFile f(file());
	if (f.open(QIODevice::WriteOnly | QIODevice::Truncate))
		f.write(QJsonDocument(store).toJson(QJsonDocument::Compact));
}

bool isMain(const QString &p)
{
	return Auth::instance().loggedIn() && Auth::instance().platform() == p;
}

QPointer<QTcpServer> server;

const char *PAGE = "<!doctype html><html lang=\"it\"><meta charset=\"utf-8\"><title>Prime Broadcaster</title>"
		   "<body style=\"background:#14151a;color:#eee;font:16px system-ui;display:grid;place-items:center;"
		   "height:100vh;margin:0\"><div>Fatto: puoi chiudere questa scheda e tornare su OBS.</div></body></html>";

} // namespace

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

void link(const QString &p, std::function<void(bool, QString)> done)
{
	if (p == "twitch") {
		// collegamento di Twitch che c'è già (codice dispositivo), coi permessi della chat e della chiave
		Twitch::instance().startLink();
		if (done)
			done(true, QString());
		return;
	}
	if (server) {
		server->close();
		server->deleteLater();
	}
	auto *srv = new QTcpServer();
	server = srv;
	if (!srv->listen(QHostAddress::LocalHost, PORT)) {
		srv->deleteLater();
		if (done)
			done(false, QString::fromUtf8("porta del PC occupata: chiudi e riapri OBS"));
		return;
	}
	QString verifier;
	for (int i = 0; i < 64; i++)
		verifier += QChar("ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"[QRandomGenerator::global()->bounded(64)]);
	QByteArray challenge = QCryptographicHash::hash(verifier.toUtf8(), QCryptographicHash::Sha256)
				       .toBase64(QByteArray::Base64UrlEncoding | QByteArray::OmitTrailingEquals);
	auto finished = std::make_shared<bool>(false);
	auto finish = [srv, done, finished](bool ok, const QString &err) {
		if (*finished)
			return;
		*finished = true;
		srv->close();
		srv->deleteLater();
		if (done)
			done(ok, err);
	};
	QTimer::singleShot(5 * 60 * 1000, srv, [finish]() { finish(false, QString::fromUtf8("tempo scaduto: riprova")); });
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
				QByteArray page(PAGE);
				sock->write("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nConnection: close\r\n"
					    "Content-Length: " +
					    QByteArray::number(page.size()) + "\r\n\r\n" + page);
				sock->disconnectFromHost();
				if (url.path() != "/callback")
					return;
				QUrlQuery q(url);
				QString code = q.queryItemValue("pbcode");
				if (code.isEmpty()) {
					finish(false, q.queryItemValue("error_description", QUrl::FullyDecoded));
					return;
				}
				std::thread([p, code, verifier, finish]() {
					QJsonObject req;
					req["code"] = code;
					req["verifier"] = verifier;
					HttpResponse res = http_request("POST", std::string(PRIMECAST_FILES_URL) + "/v1/login/finish",
									{{"Content-Type", "application/json"}},
									QJsonDocument(req).toJson(QJsonDocument::Compact).toStdString());
					QJsonObject o = QJsonDocument::fromJson(QByteArray::fromStdString(res.body)).object();
					QJsonObject t = o.value("platform_tokens").toObject();
					QJsonObject pr = o.value("platform_profile").toObject();
					bool ok = res.ok() && !t.value("refresh_token").toString().isEmpty();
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
					QString err = ok ? QString() : QString::fromUtf8("collegamento non riuscito");
					QMetaObject::invokeMethod(qApp, [finish, ok, err]() { finish(ok, err); });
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
	QDesktopServices::openUrl(start);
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
