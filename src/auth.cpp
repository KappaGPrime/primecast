#include "auth.hpp"
#include "accounts.hpp"
#include "safe_file.hpp"
#include "twitch_web.hpp"
#include "twitch.hpp"
#include "config.hpp"
#include "http.hpp"

#include <obs-module.h>
#include <util/platform.h>
#include <plugin-support.h>

#include <QByteArray>
#include <QCryptographicHash>
#include <QDateTime>
#include <QDesktopServices>
#include <QFile>
#include <QJsonDocument>
#include <QJsonObject>
#include <QPointer>
#include <QRandomGenerator>
#include <QTcpServer>
#include <QTcpSocket>
#include <QTimer>
#include <QUrl>
#include <QUrlQuery>

#include <thread>

#ifdef _WIN32
#include <windows.h>
#include <wincrypt.h>
#include <dpapi.h>
#endif

namespace {

QString configFile(const char *name)
{
	char *dir = obs_module_config_path("");
	if (dir) {
		os_mkdirs(dir);
		bfree(dir);
	}
	char *path = obs_module_config_path(name);
	QString out = QString::fromUtf8(path ? path : "");
	bfree(path);
	return out;
}

// Il token di accesso viene salvato cifrato con l'account Windows (DPAPI):
// copiato su un altro PC o letto da un altro utente non serve a niente.
QByteArray protect(const QByteArray &plain)
{
#ifdef _WIN32
	DATA_BLOB in{(DWORD)plain.size(), (BYTE *)plain.data()};
	DATA_BLOB out{};
	if (!CryptProtectData(&in, L"Prime Broadcaster", nullptr, nullptr, nullptr, CRYPTPROTECT_UI_FORBIDDEN, &out))
		return QByteArray();
	QByteArray result((const char *)out.pbData, (int)out.cbData);
	LocalFree(out.pbData);
	return result;
#else
	return plain;
#endif
}

QByteArray unprotect(const QByteArray &data)
{
#ifdef _WIN32
	DATA_BLOB in{(DWORD)data.size(), (BYTE *)data.data()};
	DATA_BLOB out{};
	if (!CryptUnprotectData(&in, nullptr, nullptr, nullptr, nullptr, CRYPTPROTECT_UI_FORBIDDEN, &out))
		return QByteArray();
	QByteArray result((const char *)out.pbData, (int)out.cbData);
	LocalFree(out.pbData);
	return result;
#else
	return data;
#endif
}

QString randomVerifier()
{
	static const char chars[] = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~";
	QString out;
	for (int i = 0; i < 64; i++)
		out += QChar(chars[QRandomGenerator::system()->bounded(66)]);
	return out;
}

QString pickName(const QJsonObject &user)
{
	QJsonObject meta = user.value("user_metadata").toObject();
	for (const char *key : {"nickname", "preferred_username", "name", "full_name", "user_name", "slug"}) {
		QString v = meta.value(key).toString();
		if (!v.isEmpty())
			return v;
	}
	return user.value("email").toString();
}

QString serverMessage(const std::string &body)
{
	QJsonObject o = QJsonDocument::fromJson(QByteArray::fromStdString(body)).object();
	for (const char *key : {"error_description", "msg", "message", "error"}) {
		QString v = o.value(key).toString();
		if (!v.isEmpty())
			return v;
	}
	return QString::fromStdString(body).left(200);
}

const char *PAGE_OK = "<!doctype html><html lang=\"it\"><meta charset=\"utf-8\"><title>Prime Broadcaster</title>"
		      "<body style=\"font-family:sans-serif;background:#18181b;color:#efeff1;text-align:center;"
		      "padding-top:15vh\"><h1>Accesso completato</h1><p>Puoi chiudere questa pagina e tornare su "
		      "OBS.</p></body></html>";
const char *PAGE_ERR = "<!doctype html><html lang=\"it\"><meta charset=\"utf-8\"><title>Prime Broadcaster</title>"
		       "<body style=\"font-family:sans-serif;background:#18181b;color:#efeff1;text-align:center;"
		       "padding-top:15vh\"><h1>Accesso non riuscito</h1><p>Torna su OBS e riprova.</p></body></html>";

} // namespace

Auth &Auth::instance()
{
	static Auth *auth = new Auth();
	return *auth;
}

Auth::Auth()
{
	load();
}

void Auth::load()
{
	QFile f(configFile("session.dat"));
	if (!f.open(QIODevice::ReadOnly))
		return;
	fromJson(QJsonDocument::fromJson(unprotect(f.readAll())).object());
}

void Auth::fromJson(const QJsonObject &o)
{
	std::lock_guard<std::mutex> lock(mutex);
	access = o.value("access").toString();
	refresh = o.value("refresh").toString();
	expiresAt = (qint64)o.value("expires_at").toDouble();
	uid = o.value("uid").toString();
	name = o.value("name").toString();
	pid = o.value("pid").toString();
	pic = o.value("pic").toString();
	plat = o.value("platform").toString("twitch");
	pAccess = o.value("p_access").toString();
	pRefresh = o.value("p_refresh").toString();
	pExpiresAt = (qint64)o.value("p_expires_at").toDouble();
	pChannel = o.value("p_channel").toString();
}

QJsonObject Auth::session()
{
	QJsonObject o;
	std::lock_guard<std::mutex> lock(mutex);
	if (refresh.isEmpty() || uid.isEmpty())
		return o;
	o["access"] = access;
	o["refresh"] = refresh;
	o["expires_at"] = (double)expiresAt;
	o["uid"] = uid;
	o["name"] = name;
	o["pid"] = pid;
	o["pic"] = pic;
	o["platform"] = plat.isEmpty() ? QString("twitch") : plat;
	o["p_access"] = pAccess;
	o["p_refresh"] = pRefresh;
	o["p_expires_at"] = (double)pExpiresAt;
	o["p_channel"] = pChannel;
	return o;
}

void Auth::setSession(const QJsonObject &o)
{
	fromJson(o);
	save();
}

QString Auth::picture()
{
	std::lock_guard<std::mutex> lock(mutex);
	return pic;
}

QString Auth::platformUserId()
{
	std::lock_guard<std::mutex> lock(mutex);
	return pid;
}

void Auth::save()
{
	pbSaveFile(configFile("session.dat"), protect(QJsonDocument(session()).toJson(QJsonDocument::Compact)));
}

void Auth::clear()
{
	{
		std::lock_guard<std::mutex> lock(mutex);
		access.clear();
		refresh.clear();
		expiresAt = 0;
		uid.clear();
		name.clear();
		pid.clear();
		pic.clear();
		plat.clear();
		pAccess.clear();
		pRefresh.clear();
		pExpiresAt = 0;
		pChannel.clear();
	}
	QFile::remove(configFile("session.dat"));
}

bool Auth::loggedIn()
{
	std::lock_guard<std::mutex> lock(mutex);
	return !refresh.isEmpty() && !uid.isEmpty();
}

QString Auth::displayName()
{
	std::lock_guard<std::mutex> lock(mutex);
	return name;
}

QString Auth::userId()
{
	std::lock_guard<std::mutex> lock(mutex);
	return uid;
}

QString Auth::platform()
{
	std::lock_guard<std::mutex> lock(mutex);
	return plat.isEmpty() ? QString("twitch") : plat;
}

QString Auth::platformLabel(const QString &p)
{
	if (p == "kick")
		return "Kick";
	if (p == "youtube")
		return "YouTube";
	return "Twitch";
}

QString Auth::platformChannelId()
{
	std::lock_guard<std::mutex> lock(mutex);
	return pChannel;
}

QString Auth::platformAccessToken()
{
	// Un rinnovo alla volta: Kick cambia il codice di rinnovo a ogni uso, due insieme lo bruciavano
	std::lock_guard<std::mutex> one(platformMutex);
	QString p, currentRefresh;
	{
		std::lock_guard<std::mutex> lock(mutex);
		if (!pAccess.isEmpty() && pExpiresAt - 120 > QDateTime::currentSecsSinceEpoch())
			return pAccess;
		p = plat;
		currentRefresh = pRefresh;
	}
	if (currentRefresh.isEmpty() || (p != "kick" && p != "youtube"))
		return QString();
	// Rinnovo dal nostro server (il segreto di Kick/Google resta lì)
	QString err;
	QString session = accessToken(err);
	if (session.isEmpty())
		return QString();
	QJsonObject req;
	req["refresh_token"] = currentRefresh;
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
	{
		std::lock_guard<std::mutex> lock(mutex);
		pAccess = a;
		pExpiresAt = QDateTime::currentSecsSinceEpoch() + o.value("expires_in").toInt(3600);
		QString r = o.value("refresh_token").toString();
		if (!r.isEmpty())
			pRefresh = r;
	}
	save();
	return a;
}

bool Auth::applyTokenResponse(const std::string &body, QString &error)
{
	QJsonObject o = QJsonDocument::fromJson(QByteArray::fromStdString(body)).object();
	QString newAccess = o.value("access_token").toString();
	QString newRefresh = o.value("refresh_token").toString();
	if (newAccess.isEmpty() || newRefresh.isEmpty()) {
		error = obs_module_text("Error.BadServerReply");
		return false;
	}
	qint64 exp = (qint64)o.value("expires_at").toDouble();
	if (exp <= 0)
		exp = QDateTime::currentSecsSinceEpoch() + o.value("expires_in").toInt(3600);

	QJsonObject user = o.value("user").toObject();
	{
		std::lock_guard<std::mutex> lock(mutex);
		access = newAccess;
		refresh = newRefresh;
		expiresAt = exp;
		if (!user.isEmpty()) {
			uid = user.value("id").toString();
			name = pickName(user);
			const QJsonObject meta = user.value("user_metadata").toObject();
			pic = meta.value("avatar_url").toString();
			if (pic.isEmpty())
				pic = meta.value("picture").toString();
			pid = meta.value("provider_id").toString();
			if (pid.isEmpty())
				pid = meta.value("sub").toString();
		}
	}
	save();
	// Accesso con Kick/YouTube (dal nostro server): piattaforma e token della piattaforma
	QString newPlatform = o.value("platform").toString();
	if (!newPlatform.isEmpty()) {
		QJsonObject t = o.value("platform_tokens").toObject();
		{
			std::lock_guard<std::mutex> lock(mutex);
			plat = newPlatform;
			pAccess = t.value("access_token").toString();
			pRefresh = t.value("refresh_token").toString();
			pExpiresAt = (qint64)t.value("expires_at").toDouble();
			QJsonValue cid = o.value("platform_profile").toObject().value("channelId");
			pChannel = cid.isString() ? cid.toString() : QString::number((qint64)cid.toDouble());
		}
		save();
		return true;
	}
	// Con l'accesso arriva anche il permesso di Twitch per categoria e titolo (un solo passaggio)
	QString providerAccess = o.value("provider_token").toString();
	QString providerRefresh = o.value("provider_refresh_token").toString();
	if (!providerAccess.isEmpty() && !providerRefresh.isEmpty())
		Twitch::instance().useLoginTokens(providerAccess, providerRefresh);
	return true;
}

QString Auth::accessToken(QString &error)
{
	{
		std::lock_guard<std::mutex> lock(mutex);
		if (!refresh.isEmpty() && !access.isEmpty() && expiresAt - 120 > QDateTime::currentSecsSinceEpoch())
			return access;
	}
	// Chi arriva mentre un altro thread sta rinnovando aspetta e usa il codice nuovo
	std::lock_guard<std::mutex> refreshing(refreshMutex);
	QString currentRefresh;
	{
		std::lock_guard<std::mutex> lock(mutex);
		if (refresh.isEmpty()) {
			error = obs_module_text("Error.NotLoggedIn");
			return QString();
		}
		if (!access.isEmpty() && expiresAt - 120 > QDateTime::currentSecsSinceEpoch())
			return access;
		currentRefresh = refresh;
	}

	QJsonObject req;
	req["refresh_token"] = currentRefresh;
	HttpResponse res = http_request("POST",
					std::string(PRIMECAST_SUPABASE_URL) + "/auth/v1/token?grant_type=refresh_token",
					{{"apikey", PRIMECAST_SUPABASE_KEY}, {"Content-Type", "application/json"}},
					QJsonDocument(req).toJson(QJsonDocument::Compact).toStdString());
	if (!res.error.empty()) {
		error = QString::fromStdString(res.error);
		return QString();
	}
	// Si esce dall'account SOLO se Supabase dice chiaramente che la sessione non vale più.
	// Troppe richieste (429), server in pausa o altri errori: si riprova più tardi, senza buttare l'accesso.
	bool sessionGone = (res.status == 400 || res.status == 401 || res.status == 403) &&
			   (res.body.find("refresh_token") != std::string::npos ||
			    res.body.find("invalid_grant") != std::string::npos ||
			    res.body.find("session_not_found") != std::string::npos ||
			    res.body.find("Invalid Refresh Token") != std::string::npos);
	if (res.status >= 400 && res.status < 500 && !sessionGone) {
		obs_log(LOG_WARNING, "accesso: rinnovo non riuscito per ora (%d) %s", res.status,
			res.body.substr(0, 200).c_str());
		error = serverMessage(res.body);
		return QString();
	}
	if (sessionGone) {
		{
			// Codice già cambiato nel frattempo (rinnovo riuscito altrove): non è una sessione scaduta
			std::lock_guard<std::mutex> lock(mutex);
			if (refresh != currentRefresh && !access.isEmpty())
				return access;
		}
		obs_log(LOG_WARNING, "accesso: rinnovo rifiutato (%d) %s", res.status, res.body.substr(0, 200).c_str());
		// sessione scaduta o revocata: bisogna rifare l'accesso
		const QString who = userId();
		clear();
		QMetaObject::invokeMethod(
			this,
			[this, who]() {
				emit expired(who);
				emit changed();
			},
			Qt::QueuedConnection);
		error = obs_module_text("Error.SessionExpired");
		return QString();
	}
	if (!res.ok()) {
		error = serverMessage(res.body);
		return QString();
	}
	if (!applyTokenResponse(res.body, error))
		return QString();

	std::lock_guard<std::mutex> lock(mutex);
	return access;
}

void Auth::logout()
{
	QString token;
	{
		std::lock_guard<std::mutex> lock(mutex);
		token = access;
	}
	clear();
	// il collegamento a Twitch (titolo, categoria, feed) è dell'account che esce: via anche quello
	Twitch::instance().unlink();
	emit changed();

	if (!token.isEmpty()) {
		std::thread([token]() {
			http_request("POST", std::string(PRIMECAST_SUPABASE_URL) + "/auth/v1/logout?scope=local",
				     {{"apikey", PRIMECAST_SUPABASE_KEY},
				      {"Authorization", "Bearer " + token.toStdString()}});
		}).detach();
	}
}

void Auth::startLogin(const QString &platformName, std::function<void(bool, QString)> done)
{
	cancelLogin();
	loginDone = std::move(done);
	loginPlatform = platformName;
	switching = loggedIn();

	server = new QTcpServer(this);
	if (!server->listen(QHostAddress::LocalHost, PRIMECAST_OAUTH_PORT)) {
		delete server;
		server = nullptr;
		finishLogin(false, obs_module_text("Error.PortBusy"));
		return;
	}

	connect(server, &QTcpServer::newConnection, this, [this]() {
		while (server && server->hasPendingConnections()) {
			QTcpSocket *socket = server->nextPendingConnection();
			// la connessione non deve morire insieme al server, altrimenti la pagina
			// di conferma non arriva al browser (che poi mostra "connessione negata")
			socket->setParent(this);
			connect(socket, &QTcpSocket::disconnected, socket, &QObject::deleteLater);
			connect(socket, &QTcpSocket::readyRead, this, [this, socket]() {
				QByteArray buf = socket->property("buf").toByteArray() + socket->readAll();
				socket->setProperty("buf", buf);
				if (!buf.contains("\r\n\r\n"))
					return;

				QByteArray line = buf.left(buf.indexOf("\r\n"));
				QList<QByteArray> parts = line.split(' ');
				QUrl url(QString::fromUtf8(parts.size() > 1 ? parts[1] : QByteArray("/")));

				if (url.path() != "/callback") {
					socket->write(
						"HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
					socket->disconnectFromHost();
					return;
				}

				QUrlQuery query(url);
				// Kick / YouTube: il nostro server rimanda qui con un codice monouso
				QString pbcode = query.queryItemValue("pbcode");
				QString code = pbcode.isEmpty() ? query.queryItemValue("code") : pbcode;
				QString err = query.queryItemValue("error_description", QUrl::FullyDecoded);

				QByteArray page = code.isEmpty() ? PAGE_ERR : PAGE_OK;
				socket->write(
					"HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nConnection: close\r\n"
					"Content-Length: " +
					QByteArray::number(page.size()) + "\r\n\r\n" + page);
				socket->disconnectFromHost();

				if (server) {
					server->close();
					server->deleteLater();
					server = nullptr;
				}

				if (code.isEmpty()) {
					finishLogin(false, err.isEmpty()
								   ? QString(obs_module_text("Error.LoginCancelled"))
								   : err);
					return;
				}

				QString v = verifier;
				QPointer<Auth> self(this);
				bool viaServer = !pbcode.isEmpty();
				std::thread([self, code, v, viaServer]() {
					QJsonObject req;
					HttpResponse res;
					if (viaServer) {
						req["code"] = code;
						req["verifier"] = v;
						res = http_request(
							"POST", std::string(PRIMECAST_FILES_URL) + "/v1/login/finish",
							{{"Content-Type", "application/json"}},
							QJsonDocument(req).toJson(QJsonDocument::Compact).toStdString());
					} else {
						req["auth_code"] = code;
						req["code_verifier"] = v;
						res = http_request(
							"POST",
							std::string(PRIMECAST_SUPABASE_URL) +
								"/auth/v1/token?grant_type=pkce",
							{{"apikey", PRIMECAST_SUPABASE_KEY},
							 {"Content-Type", "application/json"}},
							QJsonDocument(req).toJson(QJsonDocument::Compact).toStdString());
					}
					if (!self)
						return;
					QMetaObject::invokeMethod(
						self.data(),
						[self, res]() {
							if (!self)
								return;
							QString error;
							if (!res.error.empty())
								self->finishLogin(false,
										  QString::fromStdString(res.error));
							else if (!res.ok())
								self->finishLogin(false, serverMessage(res.body));
							else if (accounts::keepCurrent(); // quello di prima resta pronto per tornarci
								 !self->applyTokenResponse(res.body, error))
								self->finishLogin(false, error);
							else {
								// cambio di account senza uscire prima: via quello che era della piattaforma di prima
								if (self->loginPlatform == "twitch") {
									{
										std::lock_guard<std::mutex> lock(self->mutex);
										self->plat = "twitch";
										self->pAccess.clear();
										self->pRefresh.clear();
										self->pExpiresAt = 0;
										self->pChannel.clear();
									}
									self->save();
								} else if (self->switching) {
									Twitch::instance().unlink();
								}
								self->finishLogin(true, QString());
							}
						},
						Qt::QueuedConnection);
				}).detach();
			});
		}
	});

	timeout = new QTimer(this);
	timeout->setSingleShot(true);
	connect(timeout, &QTimer::timeout, this,
		[this]() { finishLogin(false, obs_module_text("Error.LoginTimeout")); });
	timeout->start(5 * 60 * 1000);

	verifier = randomVerifier();
	QByteArray challenge = QCryptographicHash::hash(verifier.toUtf8(), QCryptographicHash::Sha256)
				       .toBase64(QByteArray::Base64UrlEncoding | QByteArray::OmitTrailingEquals);

	// Kick e YouTube: l'accesso passa dal nostro server, nel browser del PC (Google non permette
	// l'accesso dentro le finestre dei programmi)
	if (loginPlatform == "kick" || loginPlatform == "youtube") {
		QUrl start(QString(PRIMECAST_FILES_URL) + "/v1/login/" + loginPlatform + "/start");
		QUrlQuery sq;
		sq.addQueryItem("challenge", QString::fromLatin1(challenge));
		sq.addQueryItem("redirect", PRIMECAST_OAUTH_REDIRECT);
		start.setQuery(sq);
		QDesktopServices::openUrl(start);
		return;
	}

	QUrl url(QString(PRIMECAST_SUPABASE_URL) + "/auth/v1/authorize");
	QUrlQuery q;
	q.addQueryItem("provider", "twitch");
	q.addQueryItem("redirect_to", PRIMECAST_OAUTH_REDIRECT);
	q.addQueryItem("code_challenge", QString::fromLatin1(challenge));
	q.addQueryItem("code_challenge_method", "s256");
	// Insieme all'accesso, il permesso di cambiare categoria e titolo (niente secondo passaggio)
	q.addQueryItem("scopes", "user:read:email channel:manage:broadcast moderator:read:followers "
				 "channel:read:subscriptions bits:read user:write:chat user:read:emotes "
				 "moderator:read:chatters moderator:manage:chat_settings moderator:manage:shield_mode "
				 // comandi della chat (/mod, /vip, /ban, /timeout, /raid, /shoutout, ...)
				 "channel:manage:moderators channel:manage:vips moderator:manage:banned_users moderator:manage:chat_messages moderator:manage:announcements channel:manage:raids moderator:manage:shoutouts channel:edit:commercial user:manage:chat_color user:manage:whispers channel:read:goals "
				 // /user, /mods, /vips, /warn, /block
				 "moderation:read channel:read:vips moderator:manage:warnings user:manage:blocked_users "
				 // multistream: la chiave della diretta di Twitch
				 "channel:read:stream_key");
	// Twitch mostra sempre la pagina di conferma con «Non sei tu?»: così si può cambiare account.
	q.addQueryItem("force_verify", "true");
	url.setQuery(q);

	// L'accesso si fa in una finestra di OBS con cookie suoi: il browser di Windows non viene toccato
	// (cambiare account qui non ti fa uscire da Twitch nel browser).
	twitchweb::open(url.toString(QUrl::FullyEncoded), QString::fromUtf8(obs_module_text("Login.WindowTitle")),
			PRIMECAST_OAUTH_REDIRECT, [this](bool reached) {
				if (!reached && loginDone)
					finishLogin(false, obs_module_text("Error.LoginCancelled"));
			});
}

void Auth::cancelLogin()
{
	if (server) {
		server->close();
		server->deleteLater();
		server = nullptr;
	}
	if (timeout) {
		timeout->stop();
		timeout->deleteLater();
		timeout = nullptr;
	}
	loginDone = nullptr;
}

void Auth::finishLogin(bool ok, const QString &error)
{
	auto done = std::move(loginDone);
	cancelLogin();
	if (ok)
		emit changed();
	if (done)
		done(ok, error);
}
