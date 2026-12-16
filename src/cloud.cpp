#include "cloud.hpp"
#include "auth.hpp"
#include "config.hpp"
#include "http.hpp"
#include "media_tools.hpp"

#include <obs-module.h>
#include <util/platform.h>

#include <QCryptographicHash>
#include <QDateTime>
#include <QSet>
#include <QDir>
#include <QDirIterator>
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

QString settingsFile()
{
	char *path = obs_module_config_path("settings.json");
	QString out = QString::fromUtf8(path ? path : "");
	bfree(path);
	return out;
}

// Un percorso assoluto con estensione che non esiste più: candidato a "file mancante".
bool looksLikeMissingFile(const QString &s)
{
	if (s.size() < 6 || s.size() > 2048 || s.contains('\n') || s.contains("://"))
		return false;
	bool drive = s[0].isLetter() && s[1] == ':' && (s[2] == '/' || s[2] == '\\');
	bool unc = s.startsWith("\\\\") || s.startsWith("//");
	if (!drive && !unc)
		return false;
	QFileInfo fi(s);
	return !fi.suffix().isEmpty() && !fi.exists();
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

// ------------------------------------------------------------- spazio per i file grandi (R2)

const std::string FILES = PRIMECAST_FILES_URL;
constexpr qint64 SIMPLE_MAX = 90LL * 1024 * 1024;
constexpr qint64 PART_SIZE = 48LL * 1024 * 1024;

enum class R2Result { Ok, Full, Failed };

qint64 r2Size(const QString &token, const QString &key)
{
	HttpResponse r = http_request("HEAD", FILES + "/v1/files/" + key.toStdString(),
				      {{"Authorization", "Bearer " + token.toStdString()}});
	if (!r.ok())
		return -1;
	return 0; // esiste (la misura la controlliamo col nome: è l'impronta del contenuto)
}

R2Result r2Upload(const QString &token, const QString &path, const QString &key,
		  const std::function<void(int)> &percent, QString &error)
{
	if (r2Size(token, key) >= 0)
		return R2Result::Ok; // già caricato (stesso contenuto)

	QFile f(path);
	if (!f.open(QIODevice::ReadOnly)) {
		error = QString(obs_module_text("Warn.CantRead")).arg(QFileInfo(path).fileName());
		return R2Result::Failed;
	}
	const qint64 size = f.size();
	const HttpHeaders auth = {{"Authorization", "Bearer " + token.toStdString()}};
	const std::string url = FILES + "/v1/files/" + key.toStdString();

	auto failed = [&](const HttpResponse &r) {
		if (r.error.empty() && r.status == 507)
			return R2Result::Full;
		error = serverError(r);
		return R2Result::Failed;
	};

	if (size <= SIMPLE_MAX) {
		HttpHeaders h = auth;
		h.push_back({"Content-Type", "application/octet-stream"});
		QByteArray data = f.readAll();
		HttpResponse r = http_request("PUT", url, h, data.toStdString());
		if (!r.ok())
			return failed(r);
		percent(100);
		return R2Result::Ok;
	}

	// A parti: il custode accetta richieste fino a ~95 MB.
	const std::string up = FILES + "/v1/uploads/" + key.toStdString();
	HttpHeaders h = auth;
	h.push_back({"X-File-Size", std::to_string(size)});
	HttpResponse start = http_request("POST", up, h);
	if (!start.ok())
		return failed(start);
	QString uploadId =
		QJsonDocument::fromJson(QByteArray::fromStdString(start.body)).object().value("uploadId").toString();
	if (uploadId.isEmpty()) {
		error = obs_module_text("Error.BadServerReply");
		return R2Result::Failed;
	}
	const std::string base = up + "/" + QUrl::toPercentEncoding(uploadId).toStdString();

	QJsonArray parts;
	int n = 0;
	while (!f.atEnd()) {
		n++;
		QByteArray chunk = f.read(PART_SIZE);
		HttpResponse r;
		for (int attempt = 0; attempt < 3; attempt++) {
			HttpHeaders ph = auth;
			ph.push_back({"Content-Type", "application/octet-stream"});
			r = http_request("PUT", base + "/" + std::to_string(n), ph, chunk.toStdString());
			if (r.ok())
				break;
		}
		if (!r.ok()) {
			http_request("DELETE", base, auth);
			return failed(r);
		}
		QJsonObject o = QJsonDocument::fromJson(QByteArray::fromStdString(r.body)).object();
		QJsonObject part;
		part["partNumber"] = n;
		part["etag"] = o.value("etag").toString();
		parts.append(part);
		percent((int)(f.pos() * 100 / qMax<qint64>(1, size)));
	}
	QJsonObject body;
	body["parts"] = parts;
	HttpHeaders ch = auth;
	ch.push_back({"Content-Type", "application/json"});
	HttpResponse done = http_request("POST", base + "/complete", ch,
					 QJsonDocument(body).toJson(QJsonDocument::Compact).toStdString());
	if (!done.ok()) {
		http_request("DELETE", base, auth);
		return failed(done);
	}
	return R2Result::Ok;
}

// Impronta SHA-256 di un file letto a pezzi (anche se è grande).
QString fileHash(const QString &path)
{
	QFile f(path);
	if (!f.open(QIODevice::ReadOnly))
		return QString();
	QCryptographicHash h(QCryptographicHash::Sha256);
	if (!h.addData(&f))
		return QString();
	return QString::fromLatin1(h.result().toHex());
}

// Scarica (se non c'è già) un file del cloud nella cartella locale del plugin; restituisce il percorso.
// I file grandi stanno nello spazio R2 (meta.store == "r2"), gli altri su Supabase.
QString fetchCloudFile(const QString &token, const QString &uid, const QString &key, const QJsonObject &meta,
		       QString &error, const std::function<void(int)> &percent = nullptr)
{
	QString fileName = QFileInfo(meta.value("name").toString()).fileName();
	qint64 size = (qint64)meta.value("size").toDouble();
	if (fileName.isEmpty())
		fileName = key;
	QString dir = filesDir() + "/" + QFileInfo(key).completeBaseName();
	QString local = dir + "/" + fileName;
	if (QFileInfo(local).isFile() && (size <= 0 || QFileInfo(local).size() == size))
		return QDir::fromNativeSeparators(local);
	QDir().mkpath(dir);

	if (meta.value("store").toString() == "r2") {
		HttpResponse r = http_download(FILES + "/v1/files/" + key.toStdString(),
					       {{"Authorization", "Bearer " + token.toStdString()}},
					       QDir::toNativeSeparators(local).toStdWString(),
					       [&](long long done, long long total) {
						       if (percent && total > 0)
							       percent((int)(done * 100 / total));
					       });
		if (!r.error.empty() || !r.ok()) {
			error = serverError(r);
			QFile::remove(local);
			return QString();
		}
		return QDir::fromNativeSeparators(local);
	}

	HttpResponse f = http_request("GET",
				      BASE + "/storage/v1/object/authenticated/" PRIMECAST_BUCKET "/" +
					      uid.toStdString() + "/" + key.toStdString(),
				      authHeaders(token));
	if (!f.ok()) {
		error = serverError(f);
		return QString();
	}
	QFile out(local);
	if (!out.open(QIODevice::WriteOnly | QIODevice::Truncate)) {
		error = QString(obs_module_text("Warn.CantWrite")).arg(local);
		return QString();
	}
	out.write(f.body.data(), (qint64)f.body.size());
	return QDir::fromNativeSeparators(local);
}

} // namespace

namespace cloud {

QString largeFilesFolder()
{
	QFile f(settingsFile());
	if (!f.open(QIODevice::ReadOnly))
		return QString();
	return QJsonDocument::fromJson(f.readAll()).object().value("large_files_folder").toString();
}

void setLargeFilesFolder(const QString &folder)
{
	QJsonObject o;
	QFile in(settingsFile());
	if (in.open(QIODevice::ReadOnly))
		o = QJsonDocument::fromJson(in.readAll()).object();
	in.close();
	o["large_files_folder"] = folder;
	QFile out(settingsFile());
	if (out.open(QIODevice::WriteOnly | QIODevice::Truncate))
		out.write(QJsonDocument(o).toJson());
}

QString findByNameAndSize(const QString &folder, const QString &name, qint64 size)
{
	if (folder.isEmpty() || name.isEmpty() || !QFileInfo(folder).isDir())
		return QString();
	QDirIterator it(folder, {name}, QDir::Files, QDirIterator::Subdirectories);
	while (it.hasNext()) {
		QString path = it.next();
		if (size <= 0 || QFileInfo(path).size() == size)
			return QDir::fromNativeSeparators(path);
	}
	return QString();
}

bool repairSettings(std::vector<QByteArray> &settings, std::vector<bool> &changed, int &fixed, QStringList &unresolved,
		    QString &error)
{
	fixed = 0;
	changed.assign(settings.size(), false);

	// 1) quali percorsi mancano?
	QStringList missingPaths;
	for (const QByteArray &json : settings) {
		mapStrings(QJsonDocument::fromJson(json).object(), [&](const QString &s) {
			if (!missingPaths.contains(s) && looksLikeMissingFile(s))
				missingPaths.append(s);
			return s;
		});
	}
	if (missingPaths.isEmpty())
		return true;

	// 2) indice di tutti i file delle raccolte nel cloud: percorso originale -> copia nel cloud / file grande
	QString token, uid;
	QMap<QString, QJsonObject> cloudByPath;
	QMap<QString, QJsonObject> localByPath;
	if (tokenAndUser(token, uid, error)) {
		HttpResponse res =
			http_request("GET", BASE + "/rest/v1/collections?select=files:data->files,local:data->local",
				     authHeaders(token));
		if (!res.ok()) {
			error = serverError(res);
			return false;
		}
		for (const QJsonValue &row : QJsonDocument::fromJson(QByteArray::fromStdString(res.body)).array()) {
			QJsonObject files = row.toObject().value("files").toObject();
			for (auto it = files.begin(); it != files.end(); ++it) {
				QJsonObject meta = it.value().toObject();
				meta["key"] = it.key();
				QString path = meta.value("path").toString();
				if (!path.isEmpty())
					cloudByPath.insert(path, meta);
			}
			for (const QJsonValue &v : row.toObject().value("local").toArray()) {
				QJsonObject o = v.toObject();
				localByPath.insert(o.value("path").toString(), o);
			}
		}
	} else {
		error.clear(); // non collegato: si può comunque cercare nella cartella dei file grandi
	}

	// 3) per ogni percorso mancante trova il sostituto
	QString folder = largeFilesFolder();
	QMap<QString, QString> fixes;
	for (const QString &path : missingPaths) {
		QString found;
		QString name = QFileInfo(path).fileName();
		if (cloudByPath.contains(path)) {
			QJsonObject meta = cloudByPath.value(path);
			QString err;
			found = fetchCloudFile(token, uid, meta.value("key").toString(), meta, err);
		} else if (localByPath.contains(path)) {
			found = findByNameAndSize(folder, name,
						  (qint64)localByPath.value(path).value("size").toDouble());
		} else {
			found = findByNameAndSize(folder, name, 0);
		}
		if (found.isEmpty())
			unresolved << name;
		else
			fixes.insert(path, found);
	}

	// 4) applica le sostituzioni
	for (size_t i = 0; i < settings.size(); i++) {
		bool touched = false;
		QJsonObject o = mapStrings(QJsonDocument::fromJson(settings[i]).object(), [&](const QString &s) {
					if (!fixes.contains(s))
						return s;
					touched = true;
					return fixes.value(s);
				}).toObject();
		if (touched) {
			settings[i] = QJsonDocument(o).toJson(QJsonDocument::Compact);
			changed[i] = true;
		}
	}
	fixed = fixes.size();
	return true;
}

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

std::vector<LocalFile> largeFiles(const QByteArray &collectionJson)
{
	std::vector<LocalFile> out;
	QStringList seen;
	mapStrings(QJsonDocument::fromJson(collectionJson).object(), [&](const QString &s) {
		if (!seen.contains(s) && looksLikeLocalFile(s)) {
			seen.append(s);
			QFileInfo fi(s);
			if (fi.size() > PRIMECAST_MAX_FILE_BYTES)
				out.push_back({s, fi.fileName(), fi.size()});
		}
		return s;
	});
	return out;
}

// «Elimina dal cloud» cancella davvero: dopo aver tolto un salvataggio (o averlo sostituito con una
// versione nuova) si cancellano dal proprio spazio i file che nessun salvataggio rimasto usa più.
// Si lasciano stare quelli caricati da meno di 2 ore (potrebbe starli caricando un altro PC adesso).
static qint64 deleteUnusedFiles(const QString &token)
{
	HttpResponse c = http_request("GET", BASE + "/rest/v1/collections?select=data", authHeaders(token));
	if (!c.ok())
		return 0;
	QSet<QString> used;
	for (const QJsonValue &row : QJsonDocument::fromJson(QByteArray::fromStdString(c.body)).array())
		for (const QString &k : row.toObject().value("data").toObject().value("files").toObject().keys())
			used.insert(k);
	HttpResponse l = http_request("GET", FILES + "/v1/list", {{"Authorization", "Bearer " + token.toStdString()}});
	if (!l.ok())
		return 0;
	qint64 freed = 0;
	qint64 now = QDateTime::currentMSecsSinceEpoch();
	for (const QJsonValue &v : QJsonDocument::fromJson(QByteArray::fromStdString(l.body)).array()) {
		QJsonObject o = v.toObject();
		QString key = o.value("name").toString();
		if (key.isEmpty() || used.contains(key) || now - (qint64)o.value("uploaded").toDouble() < 2LL * 3600 * 1000)
			continue;
		HttpResponse d = http_request("DELETE", FILES + "/v1/files/" + key.toStdString(),
					      {{"Authorization", "Bearer " + token.toStdString()}});
		if (d.ok())
			freed += (qint64)o.value("size").toDouble();
	}
	return freed;
}

bool upload(const QString &name, const QByteArray &collectionJson, const Progress &progress, QStringList &warnings,
	    QString &error, bool compressVideos)
{
	QString token, uid;
	if (!tokenAndUser(token, uid, error))
		return false;
	// prima si tolgono i file rimasti da salvataggi eliminati o sostituiti: fanno spazio
	deleteUnusedFiles(token);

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
	QStringList fullFiles; // file rimasti sul PC perché lo spazio nel cloud è pieno
	qint64 total = collectionJson.size();
	int index = 0;
	for (const QString &path : paths) {
		index++;
		QFileInfo fi(path);
		progress(
			QString(obs_module_text("Progress.UploadFile")).arg(index).arg(paths.size()).arg(fi.fileName()));

		if (fi.size() > PRIMECAST_MAX_FILE_BYTES) {
			// Troppo grande per Supabase: va nello spazio per i file grandi (R2), compresso se è un video.
			auto keepLocal = [&](const QString &why) {
				QJsonObject local;
				local["path"] = path;
				local["name"] = fi.fileName();
				local["size"] = (double)fi.size();
				localFiles.append(local);
				if (!why.isEmpty())
					warnings << why;
			};

			QString source = path;
			QString storedName = fi.fileName();
			bool compressed = false;
			if (compressVideos && media::isVideoFile(path)) {
				QString ffErr;
				QString ffmpeg = media::ensureFfmpeg(
					[&](int pct) {
						progress(QString(obs_module_text("Progress.FfmpegDownload")).arg(pct));
					},
					ffErr);
				if (ffmpeg.isEmpty()) {
					warnings << QString(obs_module_text("Warn.NoFfmpeg")).arg(ffErr);
				} else {
					media::VideoInfo vi = media::probe(ffmpeg, path);
					if (vi.hasAlpha) {
						warnings << QString(obs_module_text("Warn.Alpha")).arg(fi.fileName());
					} else if (vi.ok) {
						// Copia compressa tenuta da parte: se il video non cambia non si ricomprime.
						QString tag = QString::fromLatin1(
							QCryptographicHash::hash(
								(path + "|" + QString::number(fi.size()) + "|" +
								 QString::number(fi.lastModified().toMSecsSinceEpoch()))
									.toUtf8(),
								QCryptographicHash::Sha1)
								.toHex()
								.left(16));
						QString out = media::compressedDir() + "/" + fi.completeBaseName() +
							      "-" + tag + ".mp4";
						QString encoder, cErr;
						bool ok = QFileInfo(out).isFile() ||
							  media::compress(
								  ffmpeg, path, out, vi,
								  [&](int pct) {
									  progress(QString(obs_module_text(
												   "Progress.Compress"))
											   .arg(fi.fileName())
											   .arg(pct));
								  },
								  encoder, cErr);
						if (!ok) {
							warnings << QString(obs_module_text("Warn.CompressFailed"))
									    .arg(fi.fileName(), cErr);
						} else if (QFileInfo(out).size() < fi.size()) {
							source = out;
							storedName = fi.completeBaseName() + ".mp4";
							compressed = true;
							warnings << QString(obs_module_text("Warn.Compressed"))
									    .arg(fi.fileName(), humanSize(fi.size()),
										 humanSize(QFileInfo(out).size()));
						}
					}
				}
			}

			progress(QString(obs_module_text("Progress.UploadBig")).arg(storedName).arg(0));
			QString hash = fileHash(source);
			if (hash.isEmpty()) {
				keepLocal(QString(obs_module_text("Warn.CantRead")).arg(fi.fileName()));
				continue;
			}
			QString suffix = QFileInfo(storedName).suffix().toLower();
			QString key = suffix.isEmpty() ? hash : hash + "." + suffix;
			QString upErr;
			R2Result r = r2Upload(
				token, source, key,
				[&](int pct) {
					progress(
						QString(obs_module_text("Progress.UploadBig")).arg(storedName).arg(pct));
				},
				upErr);
			if (r == R2Result::Full) {
				keepLocal(QString()); // nell'elenco unico in fondo
				fullFiles << fi.fileName();
				continue;
			}
			if (r == R2Result::Failed) {
				keepLocal(QString(obs_module_text("Warn.BigUploadFailed")).arg(fi.fileName(), upErr));
				continue;
			}

			pathToUri.insert(path, QString(PRIMECAST_URI_PREFIX) + key);
			QJsonObject meta;
			meta["name"] = storedName;
			meta["size"] = (double)QFileInfo(source).size();
			meta["path"] = QDir::fromNativeSeparators(path);
			meta["store"] = "r2";
			if (compressed)
				meta["original_size"] = (double)fi.size();
			files.insert(key, meta);
			total += QFileInfo(source).size();
			continue;
		}
		// File piccoli: anche loro nel nostro spazio (R2), come i grandi. Prima andavano su Supabase,
		// che nel piano gratuito ha solo 1 GB per tutti; i file vecchi lì restano leggibili.
		QString hash = fileHash(path);
		if (hash.isEmpty()) {
			warnings << QString(obs_module_text("Warn.CantRead")).arg(fi.fileName());
			continue;
		}
		QString suffix = fi.suffix().toLower();
		QString key = suffix.isEmpty() ? hash : hash + "." + suffix;
		QString upErr;
		R2Result r = r2Upload(token, path, key, [](int) {}, upErr);
		if (r == R2Result::Full) {
			// spazio finito: il file resta sul PC, la scena funziona lo stesso su questo computer
			QJsonObject local;
			local["path"] = path;
			local["name"] = fi.fileName();
			local["size"] = (double)fi.size();
			localFiles.append(local);
			fullFiles << fi.fileName();
			continue;
		}
		if (r == R2Result::Failed) {
			error = QString(obs_module_text("Error.UploadFile")).arg(fi.fileName(), upErr);
			return false;
		}

		pathToUri.insert(path, QString(PRIMECAST_URI_PREFIX) + key);
		QJsonObject meta;
		meta["name"] = fi.fileName();
		meta["size"] = (double)fi.size();
		meta["path"] = QDir::fromNativeSeparators(path);
		meta["store"] = "r2";
		files.insert(key, meta);
		total += fi.size();
	}

	// Avviso quando lo spazio personale nel cloud si sta riempiendo (80% e 95%); se è pieno, un solo
	// messaggio con l'elenco dei file rimasti sul PC (prima era una riga rossa per ogni file)
	{
		HttpResponse u = http_request("GET", FILES + "/v1/usage", {{"Authorization", "Bearer " + token.toStdString()}});
		QJsonObject o = u.ok() ? QJsonDocument::fromJson(QByteArray::fromStdString(u.body)).object() : QJsonObject();
		if (!fullFiles.isEmpty()) {
			QStringList shown = fullFiles.mid(0, 4);
			QString names = shown.join(", ");
			if (fullFiles.size() > shown.size())
				names += QString::fromUtf8(" e altri %1").arg(fullFiles.size() - shown.size());
			QString used = o.contains("userLimit")
					       ? QString::fromUtf8(" (usati %1 di %2)")
							 .arg(humanSize((qint64)o.value("user").toDouble()),
							      humanSize((qint64)o.value("userLimit").toDouble()))
					       : QString();
			warnings << QString::fromUtf8("Spazio nel cloud pieno%1: %2 file sono rimasti solo su questo PC (%3). "
						      "Qui le scene funzionano lo stesso. Per fare spazio: tasto «Cloud» → "
						      "elimina i salvataggi vecchi, poi ricarica.")
					    .arg(used)
					    .arg(fullFiles.size())
					    .arg(names);
		} else if (u.ok()) {
			QString level = o.value("level").toString();
			if (level == "80" || level == "95" || level == "full")
				warnings << QString(obs_module_text(level == "80" ? "Warn.Space80" : "Warn.Space95"))
						    .arg(o.value("pct").toInt())
						    .arg(humanSize((qint64)o.value("user").toDouble()),
							 humanSize((qint64)o.value("userLimit").toDouble()));
		}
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
	{
		// Grandezza della scena (per ricomporre gli overlay sul telefono nella stessa posizione)
		obs_video_info ovi = {};
		QJsonObject canvas;
		canvas["w"] = obs_get_video_info(&ovi) ? (int)ovi.base_width : 1920;
		canvas["h"] = obs_get_video_info(&ovi) ? (int)ovi.base_height : 1080;
		payload["canvas"] = canvas;
	}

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
	deleteUnusedFiles(token); // i file della versione sostituita non servono più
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
	HttpResponse res = http_request("GET", BASE + "/rest/v1/collections?select=data&limit=1&name=eq." + enc(name),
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

	QMap<QString, QString> keyToPath;
	int index = 0;
	for (auto it = files.begin(); it != files.end(); ++it) {
		index++;
		QJsonObject meta = it.value().toObject();
		QString fileName = meta.value("name").toString();
		progress(QString(obs_module_text("Progress.DownloadFile")).arg(index).arg(files.size()).arg(fileName));
		QString err;
		QString local = fetchCloudFile(token, uid, it.key(), meta, err, [&](int pct) {
			progress(QString(obs_module_text("Progress.DownloadFilePct"))
					 .arg(index)
					 .arg(files.size())
					 .arg(fileName)
					 .arg(pct));
		});
		if (local.isEmpty())
			warnings << QString(obs_module_text("Warn.DownloadFailed")).arg(fileName, err);
		else
			keyToPath.insert(it.key(), local);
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
	deleteUnusedFiles(token); // via anche i file: lo spazio si libera davvero
	return true;
}

} // namespace cloud
