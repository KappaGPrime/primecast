#include "cloud.hpp"
#include "auth.hpp"
#include "config.hpp"
#include "http.hpp"

#include <obs-module.h>
#include <util/platform.h>

#include <QCryptographicHash>
#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QMap>
#include <QRegularExpression>
#include <QSysInfo>
#include <QUrl>

namespace {

const std::string BASE = PRIMECAST_SUPABASE_URL;

HttpHeaders authHeaders(const QString &token)
{
	return {{"apikey", PRIMECAST_SUPABASE_KEY}, {"Authorization", "Bearer " + token.toStdString()}};
}

std::string enc(const QString &s)
{
	return QUrl::toPercentEncoding(s).toStdString();
}

QString serverError(const HttpResponse &res)
{
	if (!res.error.empty())
		return QString::fromStdString(res.error);
	QJsonObject o = QJsonDocument::fromJson(QByteArray::fromStdString(res.body)).object();
	for (const char *key : {"message", "error_description", "msg", "error"}) {
		QString v = o.value(key).toString();
		if (!v.isEmpty())
			return QString("%1 (HTTP %2)").arg(v).arg(res.status);
	}
	return QString("HTTP %1").arg(res.status);
}

bool tokenAndUser(QString &token, QString &uid, QString &error)
{
	token = Auth::instance().accessToken(error);
	uid = Auth::instance().userId();
	return !token.isEmpty() && !uid.isEmpty();
}

QString filesDir()
{
	char *path = obs_module_config_path("files");
	QString out = QString::fromUtf8(path ? path : "");
	bfree(path);
	QDir().mkpath(out);
	return out;
}

bool looksLikeLocalFile(const QString &s)
{
	if (s.size() < 4 || s.size() > 2048 || s.contains('\n'))
		return false;
	bool drive = s[0].isLetter() && s[1] == ':' && (s[2] == '/' || s[2] == '\\');
	bool unc = s.startsWith("\\\\") || s.startsWith("//");
	bool posix = s.startsWith('/');
	if (!drive && !unc && !posix)
		return false;
	return QFileInfo(s).isFile();
}

// Percorre tutto il JSON e applica fn a ogni stringa.
QJsonValue mapStrings(const QJsonValue &v, const std::function<QString(const QString &)> &fn)
{
	if (v.isString())
		return QJsonValue(fn(v.toString()));
	if (v.isArray()) {
		QJsonArray out;
		for (const QJsonValue &item : v.toArray())
			out.append(mapStrings(item, fn));
		return out;
	}
	if (v.isObject()) {
		QJsonObject in = v.toObject();
		QJsonObject out;
		for (auto it = in.begin(); it != in.end(); ++it)
			out.insert(it.key(), mapStrings(it.value(), fn));
		return out;
	}
	return v;
}

QDateTime parseTime(QString s)
{
	// Postgres manda i microsecondi: Qt ne accetta al massimo tre cifre.
	s.replace(QRegularExpression("(\\.\\d{3})\\d+"), "\\1");
	QDateTime dt = QDateTime::fromString(s, Qt::ISODateWithMs);
	if (!dt.isValid())
		dt = QDateTime::fromString(s, Qt::ISODate);
	return dt.toLocalTime();
}

} // namespace

namespace cloud {

QString humanSize(qint64 bytes)
{
	if (bytes >= 1024LL * 1024 * 1024)
		return QString::number(bytes / (1024.0 * 1024.0 * 1024.0), 'f', 2) + " GB";
	if (bytes >= 1024 * 1024)
		return QString::number(bytes / (1024.0 * 1024.0), 'f', 1) + " MB";
	return QString::number(qMax<qint64>(1, bytes / 1024)) + " KB";
}

QByteArray replacePaths(const QByteArray &collectionJson, const QMap<QString, QString> &paths)
{
	if (paths.isEmpty())
		return collectionJson;
	QJsonObject o = QJsonDocument::fromJson(collectionJson).object();
	o = mapStrings(o, [&](const QString &s) { return paths.value(s, s); }).toObject();
	return QJsonDocument(o).toJson(QJsonDocument::Indented);
}

bool list(std::vector<CloudCollection> &out, QString &error)
{
	QString token, uid;
	if (!tokenAndUser(token, uid, error))
		return false;

	HttpResponse res = http_request(
		"GET", BASE + "/rest/v1/collections?select=name,device,size,updated_at&order=updated_at.desc",
		authHeaders(token));
	if (!res.ok()) {
		error = serverError(res);
		return false;
	}

	out.clear();
	for (const QJsonValue &v : QJsonDocument::fromJson(QByteArray::fromStdString(res.body)).array()) {
		QJsonObject o = v.toObject();
		CloudCollection c;
		c.name = o.value("name").toString();
		c.device = o.value("device").toString();
		c.size = (qint64)o.value("size").toDouble();
		c.updated = parseTime(o.value("updated_at").toString());
		out.push_back(c);
	}
	return true;
}

bool upload(const QString &name, const QByteArray &collectionJson, const Progress &progress, QStringList &warnings,
	    QString &error)
{
	QString token, uid;
	if (!tokenAndUser(token, uid, error))
		return false;

	QJsonParseError perr{};
	QJsonDocument doc = QJsonDocument::fromJson(collectionJson, &perr);
	if (!doc.isObject()) {
		error = QString(obs_module_text("Error.BadCollection")) + " " + perr.errorString();
		return false;
	}

	// 1) trova tutti i file locali usati dalla raccolta
	QStringList paths;
	mapStrings(doc.object(), [&](const QString &s) {
		if (!paths.contains(s) && looksLikeLocalFile(s))
			paths.append(s);
		return s;
	});

	// 2) carica ogni file (una volta sola: il nome nel cloud è l'impronta SHA-256 del contenuto)
	QMap<QString, QString> pathToUri;
	QJsonObject files;
	QJsonArray localFiles;
	qint64 total = collectionJson.size();
	int index = 0;
	for (const QString &path : paths) {
		index++;
		QFileInfo fi(path);
		progress(QString(obs_module_text("Progress.UploadFile")).arg(index).arg(paths.size()).arg(fi.fileName()));

		if (fi.size() > PRIMECAST_MAX_FILE_BYTES) {
			// troppo grande per il cloud: resta su questo PC, sull'altro lo ritroviamo per nome e dimensione
			QJsonObject local;
			local["path"] = path;
			local["name"] = fi.fileName();
			local["size"] = (double)fi.size();
			localFiles.append(local);
			warnings << QString(obs_module_text("Warn.KeptLocal")).arg(fi.fileName(), humanSize(fi.size()));
			continue;
		}
		QFile f(path);
		if (!f.open(QIODevice::ReadOnly)) {
			warnings << QString(obs_module_text("Warn.CantRead")).arg(fi.fileName());
			continue;
		}
		QByteArray data = f.readAll();
		QString hash = QString::fromLatin1(QCryptographicHash::hash(data, QCryptographicHash::Sha256).toHex());
		QString suffix = fi.suffix().toLower();
		QString key = suffix.isEmpty() ? hash : hash + "." + suffix;
		std::string objectPath = std::string(PRIMECAST_BUCKET) + "/" + uid.toStdString() + "/" + key.toStdString();

		HttpResponse info =
			http_request("GET", BASE + "/storage/v1/object/info/authenticated/" + objectPath, authHeaders(token));
		if (!info.ok()) {
			HttpHeaders h = authHeaders(token);
			h.push_back({"Content-Type", "application/octet-stream"});
			h.push_back({"x-upsert", "false"});
			HttpResponse up = http_request("POST", BASE + "/storage/v1/object/" + objectPath, h, data.toStdString());
			bool duplicate = up.error.empty() &&
					 (up.status == 409 || up.body.find("Duplicate") != std::string::npos ||
					  up.body.find("already exists") != std::string::npos);
			if (!up.ok() && !duplicate) {
				error = QString(obs_module_text("Error.UploadFile")).arg(fi.fileName(), serverError(up));
				return false;
			}
		}

		pathToUri.insert(path, QString(PRIMECAST_URI_PREFIX) + key);
		QJsonObject meta;
		meta["name"] = fi.fileName();
		meta["size"] = (double)fi.size();
		files.insert(key, meta);
		total += fi.size();
	}

	// 3) sostituisce i percorsi locali con i riferimenti al cloud e salva la raccolta
	progress(obs_module_text("Progress.SaveCollection"));
	QJsonObject collection =
		mapStrings(doc.object(), [&](const QString &s) { return pathToUri.value(s, s); }).toObject();
	collection["name"] = name;

	QJsonObject payload;
	payload["format"] = 1;
	payload["collection"] = collection;
	payload["files"] = files;
	payload["local"] = localFiles;

	QJsonObject row;
	row["user_id"] = uid;
	row["name"] = name;
	row["device"] = QSysInfo::machineHostName();
	row["size"] = (double)total;
	row["data"] = payload;
	row["updated_at"] = QDateTime::currentDateTimeUtc().toString(Qt::ISODateWithMs);

	HttpHeaders h = authHeaders(token);
	h.push_back({"Content-Type", "application/json"});
	h.push_back({"Prefer", "resolution=merge-duplicates,return=minimal"});
	HttpResponse res = http_request("POST", BASE + "/rest/v1/collections?on_conflict=user_id,name", h,
					QJsonDocument(row).toJson(QJsonDocument::Compact).toStdString());
	if (!res.ok()) {
		error = serverError(res);
		return false;
	}
	return true;
}

bool download(const QString &name, QByteArray &collectionJson, const Progress &progress, QStringList &warnings,
	      std::vector<LocalFile> &missing, QString &error)
{
	missing.clear();
	QString token, uid;
	if (!tokenAndUser(token, uid, error))
		return false;

	progress(obs_module_text("Progress.DownloadCollection"));
	HttpResponse res = http_request("GET",
					BASE + "/rest/v1/collections?select=data&limit=1&name=eq." + enc(name),
					authHeaders(token));
	if (!res.ok()) {
		error = serverError(res);
		return false;
	}
	QJsonArray rows = QJsonDocument::fromJson(QByteArray::fromStdString(res.body)).array();
	if (rows.isEmpty()) {
		error = obs_module_text("Error.NotFound");
		return false;
	}
	QJsonObject payload = rows.first().toObject().value("data").toObject();
	QJsonObject files = payload.value("files").toObject();
	QJsonObject collection = payload.value("collection").toObject();

	QString base = filesDir();
	QMap<QString, QString> keyToPath;
	int index = 0;
	for (auto it = files.begin(); it != files.end(); ++it) {
		index++;
		QString key = it.key();
		QJsonObject meta = it.value().toObject();
		QString fileName = QFileInfo(meta.value("name").toString()).fileName();
		if (fileName.isEmpty())
			fileName = key;
		qint64 size = (qint64)meta.value("size").toDouble();

		QString dir = base + "/" + QFileInfo(key).completeBaseName();
		QString local = dir + "/" + fileName;
		progress(QString(obs_module_text("Progress.DownloadFile")).arg(index).arg(files.size()).arg(fileName));

		if (!(QFileInfo(local).isFile() && QFileInfo(local).size() == size)) {
			HttpResponse f = http_request("GET",
						      BASE + "/storage/v1/object/authenticated/" PRIMECAST_BUCKET "/" +
							      uid.toStdString() + "/" + key.toStdString(),
						      authHeaders(token));
			if (!f.ok()) {
				warnings << QString(obs_module_text("Warn.DownloadFailed")).arg(fileName, serverError(f));
				continue;
			}
			QDir().mkpath(dir);
			QFile out(local);
			if (!out.open(QIODevice::WriteOnly | QIODevice::Truncate)) {
				warnings << QString(obs_module_text("Warn.CantWrite")).arg(local);
				continue;
			}
			out.write(f.body.data(), (qint64)f.body.size());
		}
		keyToPath.insert(key, QDir::fromNativeSeparators(local));
	}

	const QString prefix = PRIMECAST_URI_PREFIX;
	collection = mapStrings(collection, [&](const QString &s) {
			     if (!s.startsWith(prefix))
				     return s;
			     return keyToPath.value(s.mid(prefix.size()), s);
		     }).toObject();
	collection["name"] = name;

	for (const QJsonValue &v : payload.value("local").toArray()) {
		QJsonObject o = v.toObject();
		LocalFile lf;
		lf.path = o.value("path").toString();
		lf.name = o.value("name").toString();
		lf.size = (qint64)o.value("size").toDouble();
		QFileInfo here(lf.path);
		if (!(here.isFile() && here.size() == lf.size))
			missing.push_back(lf);
	}

	collectionJson = QJsonDocument(collection).toJson(QJsonDocument::Indented);
	return true;
}

bool remove(const QString &name, QString &error)
{
	QString token, uid;
	if (!tokenAndUser(token, uid, error))
		return false;

	HttpResponse res =
		http_request("DELETE", BASE + "/rest/v1/collections?name=eq." + enc(name), authHeaders(token));
	if (!res.ok()) {
		error = serverError(res);
		return false;
	}
	return true;
}

} // namespace cloud
