#include "collections.hpp"

#include <obs-frontend-api.h>
#include <obs-module.h>

#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QJsonDocument>
#include <QJsonObject>
#include <QSaveFile>
#include <QStringList>

namespace {

QStringList all()
{
	QStringList out;
	char **names = obs_frontend_get_scene_collections();
	for (char **n = names; n && *n; n++)
		out << QString::fromUtf8(*n);
	bfree(names);
	return out;
}

QString scenesDir()
{
	char *profile = obs_frontend_get_current_profile_path();
	QString path = QString::fromUtf8(profile ? profile : "");
	bfree(profile);

	// .../obs-studio/basic/profiles/<profilo>  ->  .../obs-studio/basic/scenes
	QDir dir(QDir::cleanPath(path));
	if (!dir.cdUp() || !dir.cdUp())
		return QString();
	return dir.filePath("scenes");
}

QString collectionName(const QString &file)
{
	QFile f(file);
	if (!f.open(QIODevice::ReadOnly))
		return QString();
	return QJsonDocument::fromJson(f.readAll()).object().value("name").toString();
}

QString findFile(const QString &name)
{
	QDir dir(scenesDir());
	if (!dir.exists())
		return QString();

	QString byStem;
	for (const QFileInfo &fi : dir.entryInfoList({"*.json"}, QDir::Files)) {
		QString n = collectionName(fi.absoluteFilePath());
		if (n == name)
			return fi.absoluteFilePath();
		if (n.isEmpty() && fi.completeBaseName() == name)
			byStem = fi.absoluteFilePath();
	}
	return byStem;
}

} // namespace

namespace collections {

QString current()
{
	char *name = obs_frontend_get_current_scene_collection();
	QString out = QString::fromUtf8(name ? name : "");
	bfree(name);
	return out;
}

void readCurrent(QObject *context, std::function<void(QString, QByteArray, QString)> done)
{
	// OBS salva in modo differito sullo stesso thread: la nostra lettura, messa in coda dopo,
	// avviene quando il file è già stato scritto.
	obs_frontend_save();
	QMetaObject::invokeMethod(
		context,
		[done]() {
			QString name = current();
			QString file = findFile(name);
			if (file.isEmpty()) {
				done(name, QByteArray(), obs_module_text("Error.CollectionFileMissing"));
				return;
			}
			QFile f(file);
			if (!f.open(QIODevice::ReadOnly)) {
				done(name, QByteArray(), f.errorString());
				return;
			}
			done(name, f.readAll(), QString());
		},
		Qt::QueuedConnection);
}

bool apply(const QString &name, const QByteArray &json, QString &error)
{
	const QString start = current();
	const QStringList existing = all();

	// Il file della raccolta va scritto mentre la raccolta NON è attiva,
	// altrimenti OBS lo sovrascriverebbe salvando quella aperta.
	if (!existing.contains(name)) {
		if (!obs_frontend_add_scene_collection(name.toUtf8().constData())) {
			error = obs_module_text("Error.CreateCollection");
			return false;
		}
		obs_frontend_set_current_scene_collection(start.toUtf8().constData());
	} else if (name == start) {
		QString other;
		for (const QString &n : existing) {
			if (n != name) {
				other = n;
				break;
			}
		}
		if (other.isEmpty()) {
			other = obs_module_text("TempCollection");
			if (!obs_frontend_add_scene_collection(other.toUtf8().constData())) {
				error = obs_module_text("Error.CreateCollection");
				return false;
			}
		} else {
			obs_frontend_set_current_scene_collection(other.toUtf8().constData());
		}
	}

	if (current() == name) {
		error = obs_module_text("Error.SwitchCollection");
		return false;
	}

	QString file = findFile(name);
	if (file.isEmpty()) {
		error = obs_module_text("Error.CollectionFileMissing");
		return false;
	}

	QString backup = file + ".prime-broadcaster-backup";
	QFile::remove(backup);
	QFile::copy(file, backup);

	QSaveFile out(file);
	if (!out.open(QIODevice::WriteOnly) || out.write(json) != json.size() || !out.commit()) {
		error = out.errorString();
		return false;
	}

	obs_frontend_set_current_scene_collection(name.toUtf8().constData());
	if (current() != name) {
		error = obs_module_text("Error.SwitchCollection");
		return false;
	}
	return true;
}

} // namespace collections
