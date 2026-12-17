#pragma once

#include <QString>
#include <functional>
#include <string>
#include <vector>

// File delle scene sul Drive dell'utente (Google Drive o Dropbox), nella cartella
// «Prime Broadcaster/Scene». Niente passa dal nostro spazio: dimensioni e abbonamenti sono quelli
// dell'account di chi usa il plugin. Il collegamento è dell'account Prime Broadcaster (vale su ogni PC
// e sul telefono): il token d'accesso lo rinnova il nostro server, che tiene il segreto di Google.
// Tutte le funzioni sono da chiamare da un thread di lavoro.
namespace scenedrive {

struct Access {
	QString service; // "gdrive" | "dropbox" (vuoto = nessun Drive collegato)
	std::string auth; // "Bearer ..."
	QString error;
	bool ok() const { return !service.isEmpty() && !auth.empty(); }
};

// Accesso al Drive collegato all'account (pbToken = token di Prime Broadcaster)
Access access(const QString &pbToken);
// Salva/toglie il collegamento nell'account (dopo «Collega» / «Scollega» nel plugin)
void pushLink(const QString &pbToken, const QString &service, const QString &refreshToken);
void dropLink(const QString &pbToken, const QString &service);

// Carica un file (se c'è già lo stesso contenuto non lo ricarica). Ritorna l'id del file, vuoto se errore.
// quotaFull = true se lo spazio del Drive è finito.
QString upload(const Access &a, const QString &path, const QString &key, const QString &name,
	       const std::function<void(int)> &percent, QString &error, bool &quotaFull);
bool download(const Access &a, const QString &id, const QString &dest, const std::function<void(int)> &percent,
	      QString &error);

struct Item {
	QString id;
	qint64 createdMs = 0;
	qint64 size = 0;
};
// File nella cartella Scene (solo quelli creati da Prime Broadcaster)
std::vector<Item> list(const Access &a, bool &ok);
bool remove(const Access &a, const QString &id);

// Cartella principale e sottocartelle su Google Drive («Prime Broadcaster» → «VOD» / «Scene»)
QString googleFolder(const std::string &auth, const QString &sub);
}
