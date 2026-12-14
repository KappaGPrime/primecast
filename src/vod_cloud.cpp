#include "vod_cloud.hpp"

#include "auth.hpp"
#include "config.hpp"
#include "http.hpp"

#include <obs-module.h>

#include <QCryptographicHash>
#include <QDesktopServices>
#include <QFile>
#include <QFileInfo>
#include <QJsonDocument>
#include <QJsonObject>
#include <QJsonArray>
#include <QMutex>
#include <QPointer>
#include <QRandomGenerator>
#include <QTcpServer>
#include <QTcpSocket>
#include <QTimer>
#include <QThread>
#include <QUrl>
#include <QUrlQuery>
#include <QCoreApplication>
#include <QDateTime>
#include <QStringList>
#include <thread>
#include <memory>

#ifdef _WIN32
#include <windows.h>
#include <wincrypt.h>
#endif

namespace vodcloud {
namespace {
// motivo leggibile dalla risposta di errore del servizio
QString why(const HttpResponse &r)
{
	QJsonObject j = QJsonDocument::fromJson(QByteArray::fromStdString(r.body)).object();
	QJsonValue e = j.value("error");
	QString m = e.isObject() ? e.toObject().value("message").toString() : j.value("error_summary").toString();
	if (m.isEmpty() && !r.error.empty())
		m = QString::fromStdString(r.error);
	if (m.isEmpty())
		m = QString::fromStdString(r.body.substr(0, 200));
	if (m.contains("insufficient authentication scopes"))
		return QString::fromUtf8("manca il permesso per caricare: premi il servizio, Scollega, poi ricollegalo e nella pagina di Google spunta la casella del permesso");
	return QString::number(r.status) + " – " + m;
}

const char *GOOGLE_ID = "652704520014-ol5ggmei64ovdtbrhn4obs4kgjfu9t4b.apps.googleusercontent.com";
const char *DROPBOX_KEY = "e9g5yi03yyhduj3";
const int PORT = 38457;
const char *REDIRECT = "http://localhost:38457/callback";
const qint64 CHUNK = 4LL * 1024 * 1024; // 4 MB: pezzi piccoli, così anche con connessioni lente non scade il tempo (multiplo di 256 KB, come vuole Google)

QString file()
{
	char *p = obs_module_config_path("vod_accounts.dat");
	QString s = QString::fromUtf8(p ? p : "");
	bfree(p);
	return s;
}

QByteArray crypt(const QByteArray &d, bool enc)
{
#ifdef _WIN32
	DATA_BLOB in{(DWORD)d.size(), (BYTE *)d.data()}, out{};
	BOOL ok = enc ? CryptProtectData(&in, L"Prime Broadcaster", nullptr, nullptr, nullptr, CRYPTPROTECT_UI_FORBIDDEN, &out)
		      : CryptUnprotectData(&in, nullptr, nullptr, nullptr, nullptr, CRYPTPROTECT_UI_FORBIDDEN, &out);
	if (!ok)
		return QByteArray();
	QByteArray r((const char *)out.pbData, (int)out.cbData);
	LocalFree(out.pbData);
	return r;
#else
	(void)enc;
	return d;
#endif
}

QMutex mutex;
QJsonObject loadAll()
{
	QFile f(file());
	if (!f.open(QIODevice::ReadOnly))
		return {};
	return QJsonDocument::fromJson(crypt(f.readAll(), false)).object();
}
void saveAll(const QJsonObject &o)
{
	QFile f(file());
	if (f.open(QIODevice::WriteOnly | QIODevice::Truncate))
		f.write(crypt(QJsonDocument(o).toJson(QJsonDocument::Compact), true));
}

bool isGoogle(const QString &s)
{
	return s == "gdrive" || s == "youtube";
}

// Token d'accesso fresco (rinnova col refresh token quando serve)
QString accessToken(const QString &service, QString &err)
{
	QMutexLocker lock(&mutex);
	QJsonObject all = loadAll();
	QJsonObject a = all.value(service).toObject();
	if (a.isEmpty()) {
		err = QString::fromUtf8("account non collegato");
		return {};
	}
	if (a.value("expires").toDouble() - 120 > QDateTime::currentSecsSinceEpoch())
		return a.value("access").toString();
	HttpResponse r;
	if (isGoogle(service)) {
		// il segreto di Google sta sul nostro server, non nel plugin
		QString pb = Auth::instance().accessToken(err);
		if (pb.isEmpty())
			return {};
		QJsonObject req{{"refresh_token", a.value("refresh").toString()}};
		r = http_request("POST", std::string(PRIMECAST_FILES_URL) + "/v1/oauth/google/token",
				 {{"Authorization", "Bearer " + pb.toStdString()}, {"Content-Type", "application/json"}},
				 QJsonDocument(req).toJson(QJsonDocument::Compact).toStdString());
	} else {
		std::string body = "grant_type=refresh_token&client_id=" + std::string(DROPBOX_KEY) +
				   "&refresh_token=" + QUrl::toPercentEncoding(a.value("refresh").toString()).toStdString();
		r = http_request("POST", "https://api.dropboxapi.com/oauth2/token",
				 {{"Content-Type", "application/x-www-form-urlencoded"}}, body);
	}
	QJsonObject j = QJsonDocument::fromJson(QByteArray::fromStdString(r.body)).object();
	if (!r.ok() || j.value("access_token").toString().isEmpty()) {
		err = QString::fromUtf8("rinnovo dell'accesso non riuscito (%1)").arg(r.status);
		return {};
	}
	a["access"] = j.value("access_token").toString();
	a["expires"] = (double)(QDateTime::currentSecsSinceEpoch() + j.value("expires_in").toInt(3600));
	all[service] = a;
	saveAll(all);
	return a.value("access").toString();
}

QPointer<QTcpServer> server;

QByteArray page(bool ok)
{
	QByteArray body = QString::fromUtf8(ok ? "<h2 style='font-family:sans-serif'>Fatto! Puoi chiudere questa pagina e tornare su OBS.</h2>"
					      : "<h2 style='font-family:sans-serif'>Collegamento non riuscito. Riprova da OBS.</h2>")
				  .toUtf8();
	return "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nConnection: close\r\nContent-Length: " +
	       QByteArray::number(body.size()) + "\r\n\r\n" + body;
}

// Dropbox vuole l'intestazione solo in ASCII: le lettere accentate diventano \uXXXX
std::string asciiJson(const QJsonObject &o)
{
	QString in = QString::fromUtf8(QJsonDocument(o).toJson(QJsonDocument::Compact));
	std::string out;
	for (QChar c : in) {
		if (c.unicode() < 128)
			out += (char)c.unicode();
		else {
			char b[8];
			snprintf(b, sizeof b, "\\u%04x", c.unicode());
			out += b;
		}
	}
	return out;
}

// Caricamenti a metà, per riprenderli da dove si erano fermati: percorso -> {service, url|session, offset, size}
QString resumeFile()
{
	char *p = obs_module_config_path("vod_resume.dat");
	QString s = QString::fromUtf8(p ? p : "");
	bfree(p);
	return s;
}
QJsonObject resumeGet(const QString &path)
{
	QMutexLocker lock(&mutex);
	QFile f(resumeFile());
	if (!f.open(QIODevice::ReadOnly))
		return {};
	return QJsonDocument::fromJson(crypt(f.readAll(), false)).object().value(path).toObject();
}
void resumeSet(const QString &path, const QJsonObject &v)
{
	QMutexLocker lock(&mutex);
	QJsonObject all;
	{
		QFile f(resumeFile());
		if (f.open(QIODevice::ReadOnly))
			all = QJsonDocument::fromJson(crypt(f.readAll(), false)).object();
	}
	if (v.isEmpty())
		all.remove(path);
	else
		all[path] = v;
	QFile f(resumeFile());
	if (f.open(QIODevice::WriteOnly | QIODevice::Truncate))
		f.write(crypt(QJsonDocument(all).toJson(QJsonDocument::Compact), true));
}

const char *FOLDER = "Prime Broadcaster VOD";

// Cartella «Prime Broadcaster VOD» su Drive (la trova o la crea), id salvato nell'account
QString driveFolder(const std::string &auth)
{
	{
		QMutexLocker lock(&mutex);
		QString id = loadAll().value("gdrive").toObject().value("folder").toString();
		if (!id.isEmpty())
			return id;
	}
	QString q = QString("name='%1' and mimeType='application/vnd.google-apps.folder' and trashed=false").arg(FOLDER);
	HttpResponse r = http_request("GET", "https://www.googleapis.com/drive/v3/files?fields=files(id)&q=" +
						     QUrl::toPercentEncoding(q).toStdString(),
				      {{"Authorization", auth}});
	QString id;
	QJsonArray files = QJsonDocument::fromJson(QByteArray::fromStdString(r.body)).object().value("files").toArray();
	if (!files.isEmpty())
		id = files.first().toObject().value("id").toString();
	if (id.isEmpty()) {
		QJsonObject meta{{"name", FOLDER}, {"mimeType", "application/vnd.google-apps.folder"}};
		HttpResponse c = http_request("POST", "https://www.googleapis.com/drive/v3/files?fields=id",
					      {{"Authorization", auth}, {"Content-Type", "application/json"}},
					      QJsonDocument(meta).toJson(QJsonDocument::Compact).toStdString());
		id = QJsonDocument::fromJson(QByteArray::fromStdString(c.body)).object().value("id").toString();
	}
	if (!id.isEmpty()) {
		QMutexLocker lock(&mutex);
		QJsonObject all = loadAll();
		QJsonObject a = all.value("gdrive").toObject();
		a["folder"] = id;
		all["gdrive"] = a;
		saveAll(all);
	}
	return id;
}

} // namespace

bool linked(const QString &service)
{
	QMutexLocker lock(&mutex);
	return loadAll().contains(service);
}

QString accountName(const QString &service)
{
	QMutexLocker lock(&mutex);
	return loadAll().value(service).toObject().value("name").toString();
}

void unlink(const QString &service)
{
	QMutexLocker lock(&mutex);
	QJsonObject all = loadAll();
	all.remove(service);
	saveAll(all);
}

void link(const QString &service, std::function<void(bool, QString)> done)
{
	if (server)
		server->deleteLater();
	server = new QTcpServer(qApp);
	if (!server->listen(QHostAddress::LocalHost, PORT)) {
		done(false, QString::fromUtf8("la porta %1 è occupata").arg(PORT));
		return;
	}
	// PKCE: il codice segreto lo inventa il plugin ogni volta
	QByteArray verifier;
	for (int i = 0; i < 64; ++i)
		verifier.append("ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"[QRandomGenerator::global()->bounded(66)]);
	QByteArray challenge = QCryptographicHash::hash(verifier, QCryptographicHash::Sha256)
				       .toBase64(QByteArray::Base64UrlEncoding | QByteArray::OmitTrailingEquals);
	QUrl url;
	QUrlQuery q;
	if (isGoogle(service)) {
		url = QUrl("https://accounts.google.com/o/oauth2/v2/auth");
		q.addQueryItem("client_id", GOOGLE_ID);
		q.addQueryItem("scope", service == "youtube" ? "https://www.googleapis.com/auth/youtube.upload openid email"
							     : "https://www.googleapis.com/auth/drive.file openid email");
		q.addQueryItem("access_type", "offline");
		q.addQueryItem("prompt", "consent");
	} else {
		url = QUrl("https://www.dropbox.com/oauth2/authorize");
		q.addQueryItem("client_id", DROPBOX_KEY);
		q.addQueryItem("token_access_type", "offline");
	}
	q.addQueryItem("response_type", "code");
	q.addQueryItem("redirect_uri", REDIRECT);
	q.addQueryItem("code_challenge", challenge);
	q.addQueryItem("code_challenge_method", "S256");
	url.setQuery(q);

	QTcpServer *srv = server;
	auto finished = std::make_shared<bool>(false);
	QObject::connect(srv, &QTcpServer::newConnection, srv, [srv, service, verifier, done, finished]() {
		while (QTcpSocket *s = srv->nextPendingConnection()) {
			QObject::connect(s, &QTcpSocket::readyRead, s, [s, srv, service, verifier, done, finished]() {
				QByteArray buf = s->readAll();
				QByteArray line = buf.left(buf.indexOf("\r\n"));
				QList<QByteArray> parts = line.split(' ');
				QUrl u(QString::fromUtf8(parts.size() > 1 ? parts[1] : QByteArray("/")));
				if (u.path() != "/callback") {
					s->write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
					s->disconnectFromHost();
					return;
				}
				QString code = QUrlQuery(u).queryItemValue("code");
				s->write(page(!code.isEmpty()));
				s->disconnectFromHost();
				if (*finished)
					return;
				*finished = true;
				QTimer::singleShot(15000, srv, [srv]() { srv->deleteLater(); });
				if (code.isEmpty()) {
					done(false, QString::fromUtf8("collegamento annullato"));
					return;
				}
				// scambio del codice in un thread (rete)
				std::thread([service, code, verifier, done]() {
					HttpResponse r;
					QString err;
					if (isGoogle(service)) {
						QString pb = Auth::instance().accessToken(err);
						QJsonObject req{{"code", code}, {"verifier", QString::fromLatin1(verifier)},
								{"redirect_uri", REDIRECT}};
						if (!pb.isEmpty())
							r = http_request("POST",
									 std::string(PRIMECAST_FILES_URL) + "/v1/oauth/google/token",
									 {{"Authorization", "Bearer " + pb.toStdString()},
									  {"Content-Type", "application/json"}},
									 QJsonDocument(req).toJson(QJsonDocument::Compact).toStdString());
					} else {
						std::string body =
							"grant_type=authorization_code&client_id=" + std::string(DROPBOX_KEY) +
							"&code=" + QUrl::toPercentEncoding(code).toStdString() +
							"&code_verifier=" + verifier.toStdString() + "&redirect_uri=" +
							QUrl::toPercentEncoding(REDIRECT).toStdString();
						r = http_request("POST", "https://api.dropboxapi.com/oauth2/token",
								 {{"Content-Type", "application/x-www-form-urlencoded"}}, body);
					}
					QJsonObject j = QJsonDocument::fromJson(QByteArray::fromStdString(r.body)).object();
					bool ok = r.ok() && !j.value("refresh_token").toString().isEmpty();
					// Google lascia togliere la spunta ai permessi: senza quella non si può caricare
					bool noScope = false;
					if (ok && isGoogle(service)) {
						QString need = service == "youtube" ? "youtube.upload" : "drive.file";
						noScope = !j.value("scope").toString().contains(need);
						ok = !noScope;
					}
					if (ok) {
						QJsonObject a;
						a["access"] = j.value("access_token").toString();
						a["refresh"] = j.value("refresh_token").toString();
						a["expires"] = (double)(QDateTime::currentSecsSinceEpoch() + j.value("expires_in").toInt(3600));
						// nome dell'account da mostrare
						QString name;
						if (isGoogle(service)) {
							QStringList parts = j.value("id_token").toString().split('.');
							if (parts.size() > 1)
								name = QJsonDocument::fromJson(QByteArray::fromBase64(parts[1].toLatin1(), QByteArray::Base64UrlEncoding))
									       .object().value("email").toString();
						} else {
							HttpResponse me = http_request(
								"POST", "https://api.dropboxapi.com/2/users/get_current_account",
								{{"Authorization", "Bearer " + a["access"].toString().toStdString()}});
							name = QJsonDocument::fromJson(QByteArray::fromStdString(me.body))
								       .object().value("email").toString();
						}
						a["name"] = name;
						QMutexLocker lock(&mutex);
						QJsonObject all = loadAll();
						all[service] = a;
						saveAll(all);
					}
					QString msg = ok ? QString() : noScope ? QString::fromUtf8("nella pagina di Google non è stata spuntata la casella del permesso per caricare i file. Ricollega e spunta la casella.") : QString::fromUtf8("scambio del codice non riuscito (%1) %2")
										    .arg(r.status)
										    .arg(err.isEmpty() ? QString::fromStdString(r.body.substr(0, 120)) : err);
					QMetaObject::invokeMethod(qApp, [done, ok, msg]() { done(ok, msg); });
				}).detach();
			});
		}
	});
	// se non arriva niente entro 5 minuti si chiude
	QTimer::singleShot(5 * 60 * 1000, srv, [srv, finished, done]() {
		if (*finished)
			return;
		*finished = true;
		srv->deleteLater();
		done(false, QString::fromUtf8("tempo scaduto"));
	});
	QDesktopServices::openUrl(url);
}

QString upload(const QString &service, const QString &path, const std::function<void(qint64, qint64)> &progress,
	       QString *fileId)
{
	auto idOf = [](const HttpResponse &r) {
		return QJsonDocument::fromJson(QByteArray::fromStdString(r.body)).object().value("id").toString();
	};
	QFile f(path);
	if (!f.open(QIODevice::ReadOnly))
		return QString::fromUtf8("non riesco ad aprire il file");
	const qint64 total = f.size();
	const QString name = QFileInfo(path).fileName();
	QString err;
	QString token = accessToken(service, err);
	if (token.isEmpty())
		return err;
	auto auth = [&]() { return "Bearer " + accessToken(service, err).toStdString(); };

	if (isGoogle(service)) {
		// caricamento «a riprese»: prima si apre la sessione, poi si mandano i pezzi
		QJsonObject meta;
		std::string startUrl;
		if (service == "youtube") {
			meta = QJsonObject{{"snippet", QJsonObject{{"title", QFileInfo(path).completeBaseName()},
								   {"description", QString::fromUtf8("VOD caricato da Prime Broadcaster")}}},
					   {"status", QJsonObject{{"privacyStatus", "private"}}}};
			startUrl = "https://www.googleapis.com/upload/youtube/v3/videos?uploadType=resumable&part=snippet,status";
		} else {
			meta = QJsonObject{{"name", name}};
			startUrl = "https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable";
		}
		std::string session;
		qint64 start = 0;
		QJsonObject saved = resumeGet(path);
		if (saved.value("service").toString() == service && (qint64)saved.value("size").toDouble() == total) {
			// chiedo a Google fin dove è arrivato
			session = saved.value("url").toString().toStdString();
			HttpResponse q = http_request("PUT", session, {{"Content-Range", "bytes */" + std::to_string(total)}}, std::string());
			if (q.ok()) {
				if (fileId)
					*fileId = idOf(q);
				resumeSet(path, {});
				progress(total, total);
				return {};
			}
			if (q.status == 308) {
				auto dash = q.range.rfind('-');
				start = dash == std::string::npos ? 0 : std::stoll(q.range.substr(dash + 1)) + 1;
			} else
				session.clear(); // sessione scaduta: si ricomincia
		}
		if (session.empty()) {
			if (service == "gdrive") {
				QString folder = driveFolder(auth());
				if (!folder.isEmpty())
					meta["parents"] = QJsonArray{folder};
			}
			HttpResponse s = http_request("POST", startUrl,
						      {{"Authorization", auth()},
						       {"Content-Type", "application/json; charset=UTF-8"},
						       {"X-Upload-Content-Length", std::to_string(total)}},
						      QJsonDocument(meta).toJson(QJsonDocument::Compact).toStdString());
			if (!s.ok() || s.location.empty())
				return QString::fromUtf8("avvio del caricamento non riuscito (%1)").arg(why(s));
			session = s.location;
			resumeSet(path, QJsonObject{{"service", service}, {"url", QString::fromStdString(session)}, {"size", (double)total}});
		}
		f.seek(start);
		progress(start, total);
		for (qint64 off = start; off < total;) {
			QByteArray chunk = f.read(CHUNK);
			qint64 end = off + chunk.size() - 1;
			HttpResponse r;
			for (int tries = 0; tries < 5; ++tries) {
				r = http_request("PUT", session,
						 {{"Content-Range", "bytes " + std::to_string(off) + "-" + std::to_string(end) + "/" +
									    std::to_string(total)}},
						 chunk.toStdString());
				if (r.error.empty() && (r.status == 308 || r.ok()))
					break;
				QThread::sleep(3 * (tries + 1));
			}
			if (!(r.status == 308 || r.ok()))
				return QString::fromUtf8("caricamento interrotto (%1)").arg(why(r));
			off = end + 1;
			progress(off, total);
			if (r.ok() && fileId)
				*fileId = idOf(r);
		}
		resumeSet(path, {});
		return {};
	}

	// Dropbox: sessione di caricamento a pezzi, file nella cartella «Prime Broadcaster VOD» dell'app
	QString session;
	qint64 off = 0;
	QJsonObject saved = resumeGet(path);
	if (saved.value("service").toString() == service && (qint64)saved.value("size").toDouble() == total) {
		session = saved.value("session").toString();
		off = (qint64)saved.value("offset").toDouble();
	}
	if (session.isEmpty()) {
		HttpResponse st = http_request("POST", "https://content.dropboxapi.com/2/files/upload_session/start",
					       {{"Authorization", auth()},
						{"Content-Type", "application/octet-stream"},
						{"Dropbox-API-Arg", "{\"close\":false}"}},
					       std::string());
		session = QJsonDocument::fromJson(QByteArray::fromStdString(st.body)).object().value("session_id").toString();
		if (!st.ok() || session.isEmpty())
			return QString::fromUtf8("avvio del caricamento non riuscito (%1)").arg(why(st));
		off = 0;
	}
	auto remember = [&]() {
		resumeSet(path, QJsonObject{{"service", service}, {"session", session}, {"offset", (double)off}, {"size", (double)total}});
	};
	remember();
	f.seek(off);
	progress(off, total);
	while (off < total) {
		QByteArray chunk = f.read(CHUNK);
		QJsonObject arg{{"cursor", QJsonObject{{"session_id", session}, {"offset", (double)off}}}, {"close", false}};
		HttpResponse r;
		for (int tries = 0; tries < 5; ++tries) {
			r = http_request("POST", "https://content.dropboxapi.com/2/files/upload_session/append_v2",
					 {{"Authorization", auth()},
					  {"Content-Type", "application/octet-stream"},
					  {"Dropbox-API-Arg", asciiJson(arg)}},
					 chunk.toStdString());
			if (r.ok())
				break;
			QThread::sleep(3 * (tries + 1));
		}
		if (!r.ok()) {
			// Dropbox dice da dove ripartire se l'offset non torna
			QJsonObject e = QJsonDocument::fromJson(QByteArray::fromStdString(r.body)).object().value("error").toObject();
			QJsonValue correct = e.value("correct_offset");
			if (correct.isDouble()) {
				off = (qint64)correct.toDouble();
				f.seek(off);
				remember();
				continue;
			}
			if (r.status == 404 || r.body.find("not_found") != std::string::npos)
				resumeSet(path, {}); // sessione scaduta: la prossima volta si ricomincia
			return QString::fromUtf8("caricamento interrotto (%1)").arg(why(r));
		}
		off += chunk.size();
		remember();
		progress(off, total);
	}
	QJsonObject fin{{"cursor", QJsonObject{{"session_id", session}, {"offset", (double)off}}},
			{"commit", QJsonObject{{"path", QString("/") + FOLDER + "/" + name}, {"mode", "add"}, {"autorename", true}}}};
	HttpResponse r = http_request("POST", "https://content.dropboxapi.com/2/files/upload_session/finish",
				      {{"Authorization", auth()},
				       {"Content-Type", "application/octet-stream"},
				       {"Dropbox-API-Arg", asciiJson(fin)}},
				      std::string());
	if (r.ok()) {
		resumeSet(path, {});
		if (fileId)
			*fileId = idOf(r);
	}
	return r.ok() ? QString() : QString::fromUtf8("chiusura del caricamento non riuscita (%1)").arg(why(r));
}

} // namespace vodcloud

namespace vodcloud {
int existsImpl(const QString &, const QString &, const QString &, QString *);
int exists(const QString &service, const QString &fileId, const QString &name, QString *detail)
{
	int res = existsImpl(service, fileId, name, detail);
	return res;
}
int existsImpl(const QString &service, const QString &fileId, const QString &name, QString *detail)
{
	QString err;
	QString token = accessToken(service, err);
	if (token.isEmpty()) {
		if (detail)
			*detail = "accesso: " + err;
		return -1;
	}
	std::string auth = "Bearer " + token.toStdString();
	HttpResponse r;
	if (service == "gdrive") {
		if (fileId.isEmpty()) {
			// caricati prima che si salvasse l'id: si cerca per nome
			QString q = QString("name='%1' and trashed=false").arg(QString(name).replace("'", "\\'"));
			r = http_request("GET", "https://www.googleapis.com/drive/v3/files?fields=files(id)&q=" +
							QUrl::toPercentEncoding(q).toStdString(),
					 {{"Authorization", auth}});
			if (detail)
				*detail = QString::fromUtf8("ricerca per nome: ") + why(r) + " " + QString::fromStdString(r.body.substr(0, 150));
			if (!r.ok())
				return -1;
			return QJsonDocument::fromJson(QByteArray::fromStdString(r.body)).object().value("files").toArray().isEmpty() ? 0 : 1;
		}
		r = http_request("GET", "https://www.googleapis.com/drive/v3/files/" + fileId.toStdString() + "?fields=trashed",
				 {{"Authorization", auth}});
		if (detail)
			*detail = QString::fromUtf8("file: ") + why(r) + " " + QString::fromStdString(r.body.substr(0, 150));
		if (r.status == 404)
			return 0;
		if (!r.ok())
			return -1;
		return QJsonDocument::fromJson(QByteArray::fromStdString(r.body)).object().value("trashed").toBool() ? 0 : 1;
	}
	if (fileId.isEmpty())
		return -1;
	if (service == "youtube") {
		r = http_request("GET", "https://www.googleapis.com/youtube/v3/videos?part=id&id=" + fileId.toStdString(),
				 {{"Authorization", auth}});
		if (!r.ok())
			return -1;
		return QJsonDocument::fromJson(QByteArray::fromStdString(r.body)).object().value("items").toArray().isEmpty() ? 0 : 1;
	}
	r = http_request("POST", "https://api.dropboxapi.com/2/files/get_metadata",
			 {{"Authorization", auth}, {"Content-Type", "application/json"}},
			 QJsonDocument(QJsonObject{{"path", fileId}}).toJson(QJsonDocument::Compact).toStdString());
	if (r.status == 409)
		return 0;
	return r.ok() ? 1 : -1;
}
} // namespace vodcloud

namespace vodcloud {
QString webUrl(const QString &service)
{
	if (service == "youtube")
		return "https://studio.youtube.com/";
	if (service == "dropbox")
		return "https://www.dropbox.com/home";
	QMutexLocker lock(&mutex);
	QString folder = loadAll().value("gdrive").toObject().value("folder").toString();
	return folder.isEmpty() ? "https://drive.google.com/drive/my-drive" : "https://drive.google.com/drive/folders/" + folder;
}
} // namespace vodcloud
