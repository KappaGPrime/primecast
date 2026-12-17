#include "i18n.hpp"

#include <obs-module.h>

#include <QFile>
#include <QHash>
#include <QJsonDocument>
#include <QJsonObject>

#include <mutex>

namespace {
std::once_flag once;
bool italian = true;
QHash<QByteArray, QString> dict;

void load()
{
	const char *loc = obs_get_locale();
	italian = !loc || QByteArray(loc).startsWith("it");
	if (italian)
		return;
	char *path = obs_module_file("i18n/en.json");
	if (!path)
		return;
	QFile f(QString::fromUtf8(path));
	bfree(path);
	if (!f.open(QIODevice::ReadOnly))
		return;
	QJsonObject o = QJsonDocument::fromJson(f.readAll()).object();
	for (auto it = o.begin(); it != o.end(); ++it)
		dict.insert(it.key().toUtf8(), it.value().toString());
}
} // namespace

bool pbItalian()
{
	std::call_once(once, load);
	return italian;
}

QString TR(const char *it)
{
	std::call_once(once, load);
	if (italian || !it)
		return QString::fromUtf8(it);
	auto f = dict.constFind(QByteArray(it));
	return f != dict.constEnd() ? f.value() : QString::fromUtf8(it);
}
