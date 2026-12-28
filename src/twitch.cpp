#include "i18n.hpp"
#include "safe_file.hpp"
#include "twitch.hpp"
#include "config.hpp"
#include "http.hpp"
#include "twitch_web.hpp"
#include "auth.hpp"

#include <obs-module.h>
#include <plugin-support.h>
#include <util/platform.h>

#include <QDateTime>
#include <QDesktopServices>
#include <QFile>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QMetaObject>
#include <QUrl>

#include <algorithm>
#include <chrono>
#include <thread>

#ifdef _WIN32
#include <windows.h>
#include <wincrypt.h>
#endif

namespace {

// Permessi chiesti a Twitch: leggere e cambiare titolo, categoria e tag del canale.
const char *SCOPES = "channel:manage:broadcast moderator:read:followers channel:read:subscriptions bits:read channel:read:stream_key user:write:chat";
const char *EDIT_SCOPE = "channel:manage:broadcast";

QString configFile()
{
	char *dir = obs_module_config_path("");
	if (dir) {
		os_mkdirs(dir);
		bfree(dir);
	}
	char *path = obs_module_config_path("twitch.dat");
	QString out = QString::fromUtf8(path ? path : "");
	bfree(path);
	return out;
}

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

std::string form(std::initializer_list<std::pair<const char *, QString>> fields)
{
	QByteArray out;
	for (auto &f : fields) {
		if (!out.isEmpty())
			out += '&';
		out += f.first;
		out += '=';
		out += QUrl::toPercentEncoding(f.second);
	}
	return out.toStdString();
}

QJsonObject parse(const std::string &body)
{
	return QJsonDocument::fromJson(QByteArray::fromStdString(body)).object();
}

qint64 now()
{
	return QDateTime::currentSecsSinceEpoch();
}

} // namespace

Twitch &Twitch::instance()
{
	static Twitch t;
	return t;
}

Twitch::Twitch()
{
	load();
}

void Twitch::load()
{
	QFile f(configFile());
	if (!f.open(QIODevice::ReadOnly))
		return;
	fromJson(QJsonDocument::fromJson(unprotect(f.readAll())).object());
}

void Twitch::fromJson(const QJsonObject &o)
{
	access = o.value("access").toString();
	refreshToken = o.value("refresh").toString();
	userId = o.value("uid").toString();
	userLogin = o.value("login").toString();
	expiresAt = (qint64)o.value("exp").toDouble();
	mode = o.value("mode").toString("device");
	loginClientId = o.value("lcid").toString();
	grantedScopes = o.value("scopes").toVariant().toStringList();
}

QJsonObject Twitch::toJson() const
{
	QJsonObject o;
	o["access"] = access;
	o["refresh"] = refreshToken;
	o["uid"] = userId;
	o["login"] = userLogin;
	o["exp"] = (double)expiresAt;
	o["mode"] = mode;
	o["lcid"] = loginClientId;
	o["scopes"] = QJsonArray::fromStringList(grantedScopes);
	return o;
}

void Twitch::save()
{
	pbSaveFile(configFile(), protect(QJsonDocument(toJson()).toJson(QJsonDocument::Compact)));
}

QJsonObject Twitch::session()
{
	std::lock_guard<std::mutex> lock(mutex);
	return refreshToken.isEmpty() || userId.isEmpty() ? QJsonObject() : toJson();
}

void Twitch::setSession(const QJsonObject &o)
{
	std::lock_guard<std::mutex> lock(mutex);
	fromJson(o);
	if (refreshToken.isEmpty())
		QFile::remove(configFile());
	else
		save();
}

bool Twitch::linked()
{
	std::lock_guard<std::mutex> lock(mutex);
	return !refreshToken.isEmpty() && !userId.isEmpty();
}

QString Twitch::login()
{
	std::lock_guard<std::mutex> lock(mutex);
	return userLogin;
}

// Il codice dell'app Twitch è pubblico e sta sul custode: si può cambiare senza aggiornare il plugin.
QString Twitch::clientId()
{
	{
		std::lock_guard<std::mutex> lock(mutex);
		if (mode == "login" && !loginClientId.isEmpty())
			return loginClientId;
		if (!cid.isEmpty())
			return cid;
	}
	HttpResponse r = http_request("GET", std::string(PRIMECAST_FILES_URL) + "/v1/config", {});
	if (!r.ok())
		return QString();
	QString id = parse(r.body).value("twitch_client_id").toString();
	std::lock_guard<std::mutex> lock(mutex);
	cid = id;
	return cid;
}

void Twitch::startLink()
{
	if (busy)
		return;
	busy = true;
	emit changed();
	std::thread([this]() {
		auto fail = [this](const QString &text) {
			QMetaObject::invokeMethod(this, [this, text]() {
				busy = false;
				emit message(text);
				emit changed();
			});
		};
		QString id = clientId();
		if (id.isEmpty())
			return fail(QString::fromUtf8(obs_module_text("Twitch.NotConfigured")));

		HttpHeaders h{{"Content-Type", "application/x-www-form-urlencoded"}};
		HttpResponse r = http_request("POST", "https://id.twitch.tv/oauth2/device", h,
					      form({{"client_id", id}, {"scopes", SCOPES}}));
		if (!r.ok())
			return fail(QString::fromUtf8(obs_module_text("Twitch.LinkFailed")));
		QJsonObject d = parse(r.body);
		QString device = d.value("device_code").toString();
		QString uri = d.value("verification_uri").toString();
		int interval = std::max(2, d.value("interval").toInt(5));
		int expires = d.value("expires_in").toInt(1800);
		// Stessa finestra (e stesso account) dell'accesso al plugin, non il browser di Windows
		QMetaObject::invokeMethod(this, [this, uri]() {
			linkWindow = twitchweb::open(uri, QString::fromUtf8(obs_module_text("Twitch.WindowTitle")),
						     QString());
		});

		for (int waited = 0; waited < expires; waited += interval) {
			std::this_thread::sleep_for(std::chrono::seconds(interval));
			HttpResponse t =
				http_request("POST", "https://id.twitch.tv/oauth2/token", h,
					     form({{"client_id", id},
						   {"scopes", SCOPES},
						   {"device_code", device},
						   {"grant_type", "urn:ietf:params:oauth:grant-type:device_code"}}));
			QJsonObject o = parse(t.body);
			if (!t.ok()) {
				QString m = o.value("message").toString();
				if (m.contains("pending"))
					continue;
				if (m.contains("slow"))
					continue;
				return fail(QString::fromUtf8(obs_module_text("Twitch.LinkFailed")));
			}
			QString acc = o.value("access_token").toString();
			HttpResponse v = http_request("GET", "https://id.twitch.tv/oauth2/validate",
						      {{"Authorization", "OAuth " + acc.toStdString()}});
			QJsonObject vo = parse(v.body);
			if (!v.ok())
				return fail(QString::fromUtf8(obs_module_text("Twitch.LinkFailed")));
			{
				std::lock_guard<std::mutex> lock(mutex);
				access = acc;
				refreshToken = o.value("refresh_token").toString();
				expiresAt = now() + o.value("expires_in").toInt(3600);
				userId = vo.value("user_id").toString();
				userLogin = vo.value("login").toString();
				mode = "device";
				grantedScopes = vo.value("scopes").toVariant().toStringList();
				save();
			}
			obs_log(LOG_INFO, "twitch: collegato come %s",
				vo.value("login").toString().toUtf8().constData());
			QMetaObject::invokeMethod(this, [this]() {
				busy = false;
				twitchweb::close();
				emit changed();
			});
			return;
		}
		fail(QString::fromUtf8(obs_module_text("Twitch.LinkExpired")));
	}).detach();
}

void Twitch::useLoginTokens(const QString &acc, const QString &ref)
{
	if (acc.isEmpty() || ref.isEmpty())
		return;
	std::thread([this, acc, ref]() {
		HttpResponse v = http_request("GET", "https://id.twitch.tv/oauth2/validate",
					      {{"Authorization", "OAuth " + acc.toStdString()}});
		QJsonObject vo = parse(v.body);
		if (!v.ok())
			return;
		// Serve il permesso per categoria e titolo; senza, resta la riserva col codice
		bool canEdit = vo.value("scopes").toArray().contains(QJsonValue(QString(EDIT_SCOPE)));
		if (!canEdit) {
			obs_log(LOG_INFO, "twitch: l'accesso non include il permesso per la categoria");
			// collegato a un altro canale (account cambiato): si scollega, se no titolo e categoria
			// restano quelli del canale di prima
			bool other;
			{
				std::lock_guard<std::mutex> lock(mutex);
				other = !userId.isEmpty() && userId != vo.value("user_id").toString();
			}
			if (other)
				QMetaObject::invokeMethod(this, [this]() { unlink(); });
			return;
		}
		{
			std::lock_guard<std::mutex> lock(mutex);
			access = acc;
			refreshToken = ref;
			expiresAt = now() + vo.value("expires_in").toInt(3600);
			userId = vo.value("user_id").toString();
			userLogin = vo.value("login").toString();
			loginClientId = vo.value("client_id").toString();
			grantedScopes = vo.value("scopes").toVariant().toStringList();
			mode = "login";
			save();
		}
		obs_log(LOG_INFO, "twitch: categoria e titolo attivi insieme all'accesso (%s)",
			vo.value("login").toString().toUtf8().constData());
		QMetaObject::invokeMethod(this, [this]() { emit changed(); });
	}).detach();
}

void Twitch::unlink()
{
	{
		std::lock_guard<std::mutex> lock(mutex);
		access.clear();
		refreshToken.clear();
		userId.clear();
		userLogin.clear();
		expiresAt = 0;
	}
	QFile::remove(configFile());
	emit changed();
}

bool Twitch::refresh()
{
	std::lock_guard<std::mutex> refreshing(refreshMutex);
	{
		// rinnovato da un altro thread mentre si aspettava
		std::lock_guard<std::mutex> lock(mutex);
		if (!access.isEmpty() && expiresAt - 120 > now())
			return true;
	}
	QString id = clientId();
	QString rt;
	bool viaServer;
	{
		std::lock_guard<std::mutex> lock(mutex);
		rt = refreshToken;
		viaServer = mode == "login";
	}
	if (id.isEmpty() || rt.isEmpty())
		return false;
	HttpResponse r;
	if (viaServer) {
		// L'app dell'accesso ha un segreto: lo conosce solo il server, che rinnova per noi
		QString err;
		QString supa = Auth::instance().accessToken(err);
		if (supa.isEmpty())
			return false;
		QJsonObject body;
		body["client_id"] = id;
		body["refresh_token"] = rt;
		r = http_request("POST", std::string(PRIMECAST_FILES_URL) + "/v1/twitch/refresh",
				 {{"Authorization", "Bearer " + supa.toStdString()},
				  {"Content-Type", "application/json"}},
				 QJsonDocument(body).toJson(QJsonDocument::Compact).toStdString());
	} else {
		r = http_request("POST", "https://id.twitch.tv/oauth2/token",
				 {{"Content-Type", "application/x-www-form-urlencoded"}},
				 form({{"client_id", id}, {"grant_type", "refresh_token"}, {"refresh_token", rt}}));
	}
	QJsonObject o = parse(r.body);
	if (!r.ok()) {
		if (r.error.empty() && r.status >= 400 && r.status < 500) {
			obs_log(LOG_WARNING, "twitch: rinnovo rifiutato, va ricollegato");
			QMetaObject::invokeMethod(this, [this, rt]() {
				{ // intanto si è passati a un altro account: il suo collegamento non c'entra
					std::lock_guard<std::mutex> lock(mutex);
					if (refreshToken != rt)
						return;
				}
				unlink();
			});
		}
		return false;
	}
	std::lock_guard<std::mutex> lock(mutex);
	access = o.value("access_token").toString();
	if (!o.value("refresh_token").toString().isEmpty())
		refreshToken = o.value("refresh_token").toString();
	expiresAt = now() + o.value("expires_in").toInt(3600);
	save();
	return true;
}

QString Twitch::token()
{
	{
		std::lock_guard<std::mutex> lock(mutex);
		if (refreshToken.isEmpty())
			return QString();
		if (!access.isEmpty() && expiresAt - 120 > now())
			return access;
	}
	if (!refresh())
		return QString();
	std::lock_guard<std::mutex> lock(mutex);
	return access;
}

static HttpHeaders helixHeaders(const QString &id, const QString &tok)
{
	return {{"Client-Id", id.toStdString()},
		{"Authorization", "Bearer " + tok.toStdString()},
		{"Content-Type", "application/json"}};
}

Twitch::Channel Twitch::channel()
{
	Channel c;
	QString tok = token();
	QString id = clientId();
	QString uid;
	{
		std::lock_guard<std::mutex> lock(mutex);
		uid = userId;
	}
	if (tok.isEmpty() || id.isEmpty())
		return c;
	HttpResponse r = http_request("GET", "https://api.twitch.tv/helix/channels?broadcaster_id=" + uid.toStdString(),
				      helixHeaders(id, tok));
	if (!r.ok())
		return c;
	QJsonArray data = parse(r.body).value("data").toArray();
	if (data.isEmpty())
		return c;
	QJsonObject o = data.at(0).toObject();
	c.ok = true;
	c.gameId = o.value("game_id").toString();
	c.gameName = o.value("game_name").toString();
	c.title = o.value("title").toString();
	return c;
}

Twitch::Category Twitch::search(const QString &query)
{
	Category cat;
	QString tok = token();
	QString id = clientId();
	if (tok.isEmpty() || id.isEmpty() || query.trimmed().isEmpty())
		return cat;
	HttpResponse r = http_request("GET",
				      "https://api.twitch.tv/helix/search/categories?first=5&query=" +
					      QUrl::toPercentEncoding(query.trimmed()).toStdString(),
				      helixHeaders(id, tok));
	if (!r.ok())
		return cat;
	QJsonArray data = parse(r.body).value("data").toArray();
	if (data.isEmpty())
		return cat;
	// Prima il nome identico, altrimenti il primo risultato di Twitch
	QJsonObject best = data.at(0).toObject();
	for (const auto &v : data) {
		QJsonObject o = v.toObject();
		if (o.value("name").toString().compare(query.trimmed(), Qt::CaseInsensitive) == 0) {
			best = o;
			break;
		}
	}
	cat.id = best.value("id").toString();
	cat.name = best.value("name").toString();
	return cat;
}

bool Twitch::setCategory(const QString &gameId)
{
	QString tok = token();
	QString id = clientId();
	QString uid;
	{
		std::lock_guard<std::mutex> lock(mutex);
		uid = userId;
	}
	if (tok.isEmpty() || id.isEmpty())
		return false;
	QJsonObject body;
	body["game_id"] = gameId;
	HttpResponse r =
		http_request("PATCH", "https://api.twitch.tv/helix/channels?broadcaster_id=" + uid.toStdString(),
			     helixHeaders(id, tok), QJsonDocument(body).toJson(QJsonDocument::Compact).toStdString());
	if (r.ok())
		QMetaObject::invokeMethod(this, []() { twitchweb::reloadTwitchDocks(); });
	return r.ok();
}

bool Twitch::setTitle(const QString &title)
{
	QString tok = token();
	QString id = clientId();
	QString uid;
	{
		std::lock_guard<std::mutex> lock(mutex);
		uid = userId;
	}
	if (tok.isEmpty() || id.isEmpty())
		return false;
	QJsonObject body;
	body["title"] = title.left(140);
	HttpResponse r =
		http_request("PATCH", "https://api.twitch.tv/helix/channels?broadcaster_id=" + uid.toStdString(),
			     helixHeaders(id, tok), QJsonDocument(body).toJson(QJsonDocument::Compact).toStdString());
	if (r.ok())
		QMetaObject::invokeMethod(this, []() { twitchweb::reloadTwitchDocks(); });
	return r.ok();
}

bool Twitch::hasFeedScopes()
{
	std::lock_guard<std::mutex> lock(mutex);
	for (const char *sc : {"moderator:read:followers", "channel:read:subscriptions", "bits:read"})
		if (!grantedScopes.contains(QString::fromLatin1(sc)))
			return false;
	return !refreshToken.isEmpty();
}

// Per capire cosa manca: account collegato e permessi assenti
QString Twitch::feedScopesInfo()
{
	std::lock_guard<std::mutex> lock(mutex);
	QStringList missing;
	for (const char *sc : {"moderator:read:followers", "channel:read:subscriptions", "bits:read"})
		if (!grantedScopes.contains(QString::fromLatin1(sc)))
			missing << QString::fromLatin1(sc);
	QString who = userLogin.isEmpty() ? QString::fromUtf8("nessun account") : userLogin;
	QString s = TR("(Twitch: %1, modalità %2").arg(who, mode.isEmpty() ? QString("-") : mode);
	if (refreshToken.isEmpty())
		s += TR(", senza rinnovo");
	if (!missing.isEmpty())
		s += QString::fromUtf8(", mancano: ") + missing.join(", ");
	return s + ")";
}

QString Twitch::broadcasterId()
{
	std::lock_guard<std::mutex> lock(mutex);
	return userId;
}

QString Twitch::wsToken()
{
	return token();
}

bool Twitch::helix(const char *method, const QString &pathAndQuery, const QJsonObject &body, QJsonObject *out)
{
	QString tok = token();
	QString id = clientId();
	if (tok.isEmpty() || id.isEmpty())
		return false;
	HttpResponse r = http_request(
		method, "https://api.twitch.tv/helix/" + pathAndQuery.toStdString(), helixHeaders(id, tok),
		body.isEmpty() ? std::string() : QJsonDocument(body).toJson(QJsonDocument::Compact).toStdString());
	if (out)
		*out = parse(r.body);
	if (!r.ok())
		obs_log(LOG_WARNING, "twitch: %s %s -> %d", method, pathAndQuery.toUtf8().constData(), r.status);
	return r.ok();
}

QString Twitch::publicClientId()
{
	return clientId();
}
