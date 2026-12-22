#pragma once

#include <QByteArray>
#include <QDateTime>
#include <QMap>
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

// File troppo grande per il cloud: resta sul PC e va ritrovato sull'altro.
struct LocalFile {
	QString path;
	QString name;
	qint64 size = 0;
};

using Progress = std::function<void(const QString &)>;

// Tutte queste funzioni sono bloccanti: vanno chiamate da un thread di lavoro.
namespace cloud {

bool list(std::vector<CloudCollection> &out, QString &error);

// Carica una raccolta di scene: i file locali usati (immagini, video, suoni...) vengono
// caricati a parte e nel JSON il loro percorso viene sostituito con un riferimento al cloud.
bool upload(const QString &name, const QByteArray &collectionJson, const Progress &progress, QStringList &warnings,
	    QString &error, bool compressVideos);

// File della raccolta troppo grandi per il cloud normale (vanno nello spazio per i file grandi).
std::vector<LocalFile> largeFiles(const QByteArray &collectionJson);

// Scarica una raccolta e i suoi file in locale; restituisce il JSON pronto per OBS.
// In missing finiscono i file grandi rimasti sull'altro PC e non trovati allo stesso percorso.
bool download(const QString &name, QByteArray &collectionJson, const Progress &progress, QStringList &warnings,
	      std::vector<LocalFile> &missing, QString &error);

// Sostituisce nel JSON i percorsi indicati (vecchio -> nuovo).
QByteArray replacePaths(const QByteArray &collectionJson, const QMap<QString, QString> &paths);

QString humanSize(qint64 bytes);

// Cartella dove stanno i file grandi (ricordata dall'ultima volta che l'utente ne ha indicato uno).
QString largeFilesFolder();
void setLargeFilesFolder(const QString &folder);
QString findByNameAndSize(const QString &folder, const QString &name, qint64 size);

// C'è almeno un file che non si trova? Legge il disco: mai dal thread dell'interfaccia.
bool anyMissing(const std::vector<QByteArray> &settings);

// Riparazione dei file mancanti: per ogni impostazione (JSON di una fonte) sostituisce i percorsi
// che non esistono più con la copia nel cloud (scaricata se serve) o con il file grande ritrovato.
// changed[i] diventa true se settings[i] è stato modificato.
bool repairSettings(std::vector<QByteArray> &settings, std::vector<bool> &changed, int &fixed, QStringList &unresolved,
		    QString &error);

bool remove(const QString &name, QString &error);

} // namespace cloud
