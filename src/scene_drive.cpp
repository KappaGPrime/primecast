#include "scene_drive.hpp"
#include "http.hpp"
#include "plugin-support.h"
#include "config.hpp"

#include <QDateTime>
#include <QFile>
#include <QFileInfo>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QMap>
#include <QMutex>
#include <QThread>
#include <QUrl>

#include <algorithm>
#include <cstdio>

namespace scenedrive {
namespace {

const std::string FILES = PRIMECAST_FILES_URL;
const char *ROOT = "Prime Broadcaster";
const char *DROPBOX_SCENES = "/Prime Broadcaster/Scene";
const qint64 CHUNK = 8LL * 1024 * 1024; // multiplo di 256 KB (Google) e sotto i 150 MB (Dropbox)

QMutex cacheMutex;
QMap<QString, QString> folderCache; // "Scene" -> id della cartella su Google Drive

QJsonObject parse(const HttpResponse &r)
{
	return QJsonDocument::fromJson(QByteArray::fromStdString(r.body)).object();
}

QString why(const HttpResponse &r)
{
	if (!r.error.empty())
		return QString::fromStdString(r.error);
	QJsonObject o = parse(r);
	QString m = o.value("error").toObject().value("message").toString();
	if (m.isEmpty())
		m = o.value("error_summary").toString();
	return QString::number(r.status) + (m.isEmpty() ? QString() : " " + m);
}

// Dropbox vuole l'intestazione JSON solo in ASCII: le lettere accentate diventano \uXXXX
std::string asciiJson(const QJsonObject &o)
{
	QString s = QString::fromUtf8(QJsonDocument(o).toJson(QJsonDocument::Compact));
	std::string out;
	for (QChar c : s) {
		if (c.unicode() < 128)
			out += (char)c.unicode();
		else {
			char buf[8];
			snprintf(buf, sizeof(buf), "\\u%04x", c.unicode());
			out += buf;
		}
	}
	return out;
}

std::string jsonBody(const QJsonObject &o)
{
	return QJsonDocument(o).toJson(QJsonDocument::Compact).toStdString();
}

QString q(const QString &s)
{
	return QString(s).replace("\\", "\\\\").replace("'", "\\'");
}

QString findGoogle(const std::string &auth, const QString &query, QString *sizeOut = nullptr)
{
	HttpResponse r = http_request("GET",
				      "https://www.googleapis.com/drive/v3/files?fields=files(id,size)&q=" +
					      QUrl::toPercentEncoding(query).toStdString(),
				      {{"Authorization", auth}});
	QJsonArray files = parse(r).value("files").toArray();
	if (!r.ok() || files.isEmpty())
		return {};
	if (sizeOut)
		*sizeOut = files.first().toObject().value("size").toString();
	return files.first().toObject().value("id").toString();
}

QString dropboxName(const QString &key, const QString &name)
{
	QFileInfo fi(name);
	QString base = fi.completeBaseName().isEmpty() ? key : fi.completeBaseName();
	QString suffix = fi.suffix();
	return base + " (" + key.left(8) + ")" + (suffix.isEmpty() ? QString() : "." + suffix);
}

} // namespace

Access fresh(const QString &pbToken);

QString googleFolder(const std::string &auth, const QString &sub)
{
	{
		QMutexLocker lock(&cacheMutex);
		if (folderCache.contains(sub))
			return folderCache.value(sub);
	}
	auto ensure = [&](const QString &name, const QString &parent) {
		QString id = findGoogle(auth, QString("name='%1' and mimeType='application/vnd.google-apps.folder' and "
						      "'%2' in parents and trashed=false")
						      .arg(q(name), parent));
		if (!id.isEmpty())
			return id;
		QJsonObject meta{{"name", name}, {"mimeType", "application/vnd.google-apps.folder"}};
		if (parent != "root")
			meta["parents"] = QJsonArray{parent};
		HttpResponse c = http_request("POST", "https://www.googleapis.com/drive/v3/files?fields=id",
					      {{"Authorization", auth}, {"Content-Type", "application/json"}}, jsonBody(meta));
		return parse(c).value("id").toString();
	};
	QString root = ensure(QString::fromUtf8(ROOT), "root");
	if (root.isEmpty())
		return {};
	QString id = sub.isEmpty() ? root : ensure(sub, root);
	if (!id.isEmpty()) {
		QMutexLocker lock(&cacheMutex);
		folderCache.insert(sub, id);
	}
	return id;
}

Access access(const QString &pbToken)
{
	// il token d'accesso dura un'ora: per 45 minuti si riusa (niente richieste a vuoto)
	static QMutex m;
	static QString lastPb;
	static Access last;
	static qint64 lastAt = 0;
	{
		QMutexLocker lock(&m);
		if (lastPb == pbToken && last.ok() && QDateTime::currentSecsSinceEpoch() - lastAt < 45 * 60)
			return last;
	}
	Access a = fresh(pbToken);
	if (a.ok()) {
		QMutexLocker lock(&m);
		lastPb = pbToken;
		last = a;
		lastAt = QDateTime::currentSecsSinceEpoch();
	}
	return a;
}

Access fresh(const QString &pbToken)
{
	Access a;
	HttpResponse r = http_request("GET", FILES + "/v1/drive/token", {{"Authorization", "Bearer " + pbToken.toStdString()}});
	QJsonObject o = parse(r);
	if (!r.ok() || o.value("access_token").toString().isEmpty()) {
		a.error = r.status == 404 ? QString::fromUtf8("nessun Drive collegato")
					  : QString::fromUtf8("accesso al Drive non riuscito (%1)").arg(why(r));
		return a;
	}
	a.service = o.value("service").toString();
	a.auth = "Bearer " + o.value("access_token").toString().toStdString();
	return a;
}

void pushLink(const QString &pbToken, const QString &service, const QString &refreshToken)
{
	if (refreshToken.isEmpty())
		return;
	QJsonObject v{{"service", service}, {"refresh", refreshToken}};
	http_request("PUT", FILES + "/v1/secret/drive",
		     {{"Authorization", "Bearer " + pbToken.toStdString()}, {"Content-Type", "application/json"}},
		     jsonBody(QJsonObject{{"value", QString::fromUtf8(QJsonDocument(v).toJson(QJsonDocument::Compact))}}));
	QMutexLocker lock(&cacheMutex);
	folderCache.clear();
}

void dropLink(const QString &pbToken, const QString &service)
{
	HttpResponse g = http_request("GET", FILES + "/v1/secret/drive", {{"Authorization", "Bearer " + pbToken.toStdString()}});
	QJsonObject v = QJsonDocument::fromJson(parse(g).value("value").toString().toUtf8()).object();
	if (v.value("service").toString() != service)
		return; // collegato un altro servizio: non si tocca
	http_request("DELETE", FILES + "/v1/secret/drive", {{"Authorization", "Bearer " + pbToken.toStdString()}});
	QMutexLocker lock(&cacheMutex);
	folderCache.clear();
}

QString upload(const Access &a, const QString &path, const QString &key, const QString &name,
	       const std::function<void(int)> &percent, QString &error, bool &quotaFull)
{
	quotaFull = false;
	QFile f(path);
	if (!f.open(QIODevice::ReadOnly)) {
		error = QString::fromUtf8("non riesco ad aprire il file");
		return {};
	}
	const qint64 total = f.size();

	if (a.service == "gdrive") {
		// stesso contenuto già caricato: si riusa
		QString existing = findGoogle(a.auth, QString("appProperties has { key='pbkey' and value='%1' } and trashed=false").arg(q(key)));
		if (!existing.isEmpty()) {
			percent(100);
			return existing;
		}
		QString folder = googleFolder(a.auth, "Scene");
		if (folder.isEmpty()) {
			error = QString::fromUtf8("non riesco a creare la cartella sul Drive");
			return {};
		}
		QJsonObject meta{{"name", name}, {"parents", QJsonArray{folder}}, {"appProperties", QJsonObject{{"pbkey", key}}}};
		HttpResponse s = http_request("POST", "https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable&fields=id",
					      {{"Authorization", a.auth},
					       {"Content-Type", "application/json; charset=UTF-8"},
					       {"X-Upload-Content-Length", std::to_string(total)}},
					      jsonBody(meta));
		if (!s.ok() || s.location.empty()) {
			quotaFull = s.body.find("storageQuotaExceeded") != std::string::npos;
			error = why(s);
			return {};
		}
		std::string session = s.location;
		QString id;
		if (total == 0) {
			HttpResponse r = http_request("PUT", session, {{"Content-Range", "bytes */0"}}, std::string());
			id = parse(r).value("id").toString();
		}
		for (qint64 off = 0; off < total;) {
			QByteArray chunk = f.read(CHUNK);
			qint64 end = off + chunk.size() - 1;
			HttpResponse r;
			for (int tries = 0; tries < 4; ++tries) {
				r = http_request("PUT", session,
						 {{"Content-Range", "bytes " + std::to_string(off) + "-" + std::to_string(end) + "/" +
									    std::to_string(total)}},
						 chunk.toStdString());
				if (r.error.empty() && (r.status == 308 || r.ok()))
					break;
				QThread::sleep(2 * (tries + 1));
			}
			if (!(r.status == 308 || r.ok())) {
				quotaFull = r.body.find("storageQuotaExceeded") != std::string::npos;
				error = why(r);
				return {};
			}
			off = end + 1;
			percent((int)(off * 100 / std::max<qint64>(1, total)));
			if (r.ok())
				id = parse(r).value("id").toString();
		}
		if (id.isEmpty())
			error = QString::fromUtf8("il Drive non ha confermato il file");
		return id;
	}

	if (a.service == "dropbox") {
		QString dest = QString::fromUtf8(DROPBOX_SCENES) + "/" + dropboxName(key, name);
		HttpResponse m = http_request("POST", "https://api.dropboxapi.com/2/files/get_metadata",
					      {{"Authorization", a.auth}, {"Content-Type", "application/json"}},
					      jsonBody(QJsonObject{{"path", dest}}));
		if (m.ok() && parse(m).value(".tag").toString() == "file") {
			percent(100);
			return parse(m).value("id").toString();
		}
		HttpResponse st = http_request("POST", "https://content.dropboxapi.com/2/files/upload_session/start",
					       {{"Authorization", a.auth},
						{"Content-Type", "application/octet-stream"},
						{"Dropbox-API-Arg", "{\"close\":false}"}},
					       std::string());
		QString session = parse(st).value("session_id").toString();
		if (!st.ok() || session.isEmpty()) {
			error = why(st);
			return {};
		}
		qint64 off = 0;
		while (off < total) {
			QByteArray chunk = f.read(CHUNK);
			QJsonObject arg{{"cursor", QJsonObject{{"session_id", session}, {"offset", (double)off}}}, {"close", false}};
			HttpResponse r;
			for (int tries = 0; tries < 4; ++tries) {
				r = http_request("POST", "https://content.dropboxapi.com/2/files/upload_session/append_v2",
						 {{"Authorization", a.auth},
						  {"Content-Type", "application/octet-stream"},
						  {"Dropbox-API-Arg", asciiJson(arg)}},
						 chunk.toStdString());
				if (r.ok())
					break;
				QThread::sleep(2 * (tries + 1));
			}
			if (!r.ok()) {
				quotaFull = r.body.find("insufficient_space") != std::string::npos;
				error = why(r);
				return {};
			}
			off += chunk.size();
			percent((int)(off * 100 / std::max<qint64>(1, total)));
		}
		QJsonObject fin{{"cursor", QJsonObject{{"session_id", session}, {"offset", (double)off}}},
				{"commit", QJsonObject{{"path", dest}, {"mode", "overwrite"}, {"autorename", false}}}};
		HttpResponse r = http_request("POST", "https://content.dropboxapi.com/2/files/upload_session/finish",
					      {{"Authorization", a.auth},
					       {"Content-Type", "application/octet-stream"},
					       {"Dropbox-API-Arg", asciiJson(fin)}},
					      std::string());
		if (!r.ok()) {
			quotaFull = r.body.find("insufficient_space") != std::string::npos;
			error = why(r);
			return {};
		}
		return parse(r).value("id").toString();
	}
	error = QString::fromUtf8("nessun Drive collegato");
	return {};
}

bool download(const Access &a, const QString &id, const QString &dest, const std::function<void(int)> &percent,
	      QString &error)
{
	std::string url;
	HttpHeaders headers;
	if (a.service == "gdrive") {
		url = "https://www.googleapis.com/drive/v3/files/" + id.toStdString() + "?alt=media";
		headers = {{"Authorization", a.auth}};
	} else if (a.service == "dropbox") {
		// link temporaneo di Dropbox: si scarica con una richiesta normale
		HttpResponse t = http_request("POST", "https://api.dropboxapi.com/2/files/get_temporary_link",
					      {{"Authorization", a.auth}, {"Content-Type", "application/json"}},
					      jsonBody(QJsonObject{{"path", id}}));
		url = parse(t).value("link").toString().toStdString();
		if (!t.ok() || url.empty()) {
			error = why(t);
			return false;
		}
	} else {
		error = QString::fromUtf8("nessun Drive collegato");
		return false;
	}
	HttpResponse r = http_download(url, headers, dest.toStdWString(), [&](long long done, long long total) {
		if (percent && total > 0)
			percent((int)(done * 100 / total));
	});
	if (!r.error.empty() || !r.ok()) {
		error = why(r);
		QFile::remove(dest);
		return false;
	}
	return true;
}

std::vector<Item> list(const Access &a, bool &ok)
{
	std::vector<Item> out;
	ok = false;
	if (a.service == "gdrive") {
		QString folder = googleFolder(a.auth, "Scene");
		if (folder.isEmpty())
			return out;
		QString pageToken;
		do {
			std::string url = "https://www.googleapis.com/drive/v3/files?pageSize=1000&fields=nextPageToken,files(id,createdTime,size)&q=" +
					  QUrl::toPercentEncoding(QString("'%1' in parents and trashed=false").arg(folder)).toStdString();
			if (!pageToken.isEmpty())
				url += "&pageToken=" + QUrl::toPercentEncoding(pageToken).toStdString();
			HttpResponse r = http_request("GET", url, {{"Authorization", a.auth}});
			if (!r.ok())
				return out;
			QJsonObject o = parse(r);
			for (const QJsonValue &v : o.value("files").toArray()) {
				QJsonObject f = v.toObject();
				out.push_back({f.value("id").toString(),
					       QDateTime::fromString(f.value("createdTime").toString(), Qt::ISODateWithMs).toMSecsSinceEpoch(),
					       f.value("size").toString().toLongLong()});
			}
			pageToken = o.value("nextPageToken").toString();
		} while (!pageToken.isEmpty());
		ok = true;
		return out;
	}
	if (a.service == "dropbox") {
		HttpResponse r = http_request("POST", "https://api.dropboxapi.com/2/files/list_folder",
					      {{"Authorization", a.auth}, {"Content-Type", "application/json"}},
					      jsonBody(QJsonObject{{"path", QString::fromUtf8(DROPBOX_SCENES)}, {"limit", 2000}}));
		if (r.status == 409) { // cartella che non c'è ancora: niente da pulire
			ok = true;
			return out;
		}
		while (r.ok()) {
			QJsonObject o = parse(r);
			for (const QJsonValue &v : o.value("entries").toArray()) {
				QJsonObject f = v.toObject();
				if (f.value(".tag").toString() != "file")
					continue;
				out.push_back({f.value("id").toString(),
					       QDateTime::fromString(f.value("server_modified").toString(), Qt::ISODate).toMSecsSinceEpoch(),
					       (qint64)f.value("size").toDouble()});
			}
			if (!o.value("has_more").toBool()) {
				ok = true;
				return out;
			}
			r = http_request("POST", "https://api.dropboxapi.com/2/files/list_folder/continue",
					 {{"Authorization", a.auth}, {"Content-Type", "application/json"}},
					 jsonBody(QJsonObject{{"cursor", o.value("cursor").toString()}}));
		}
	}
	return out;
}

bool remove(const Access &a, const QString &id)
{
	if (a.service == "gdrive") {
		// nel cestino del Drive, non cancellato per sempre: per 30 giorni si può recuperare
		HttpResponse r = http_request("PATCH", "https://www.googleapis.com/drive/v3/files/" + id.toStdString(),
					      {{"Authorization", a.auth}, {"Content-Type", "application/json"}},
					      jsonBody(QJsonObject{{"trashed", true}}));
		return r.ok();
	}
	if (a.service == "dropbox") {
		// anche Dropbox tiene i file eliminati recuperabili per un po'
		HttpResponse r = http_request("POST", "https://api.dropboxapi.com/2/files/delete_v2",
					      {{"Authorization", a.auth}, {"Content-Type", "application/json"}},
					      jsonBody(QJsonObject{{"path", id}}));
		return r.ok();
	}
	return false;
}

} // namespace scenedrive
