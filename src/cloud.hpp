#pragma once

#include <QByteArray>
#include <QDateTime>
#include <QString>
#include <QStringList>

#include <functional>
#include <vector>

struct CloudCollection {
	QString name;
	QString device;
	QDateTime updated;
	qint64 size = 0;
};

using Progress = std::function<void(const QString &)>;

// Tutte queste funzioni sono bloccanti: vanno chiamate da un thread di lavoro.
namespace cloud {

bool list(std::vector<CloudCollection> &out, QString &error);

// Carica una raccolta di scene: i file locali usati (immagini, video, suoni...) vengono
// caricati a parte e nel JSON il loro percorso viene sostituito con un riferimento al cloud.
bool upload(const QString &name, const QByteArray &collectionJson, const Progress &progress, QStringList &warnings,
	    QString &error);

// Scarica una raccolta e i suoi file in locale; restituisce il JSON pronto per OBS.
bool download(const QString &name, QByteArray &collectionJson, const Progress &progress, QStringList &warnings,
	      QString &error);

bool remove(const QString &name, QString &error);

} // namespace cloud
