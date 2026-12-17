#pragma once
#include <QString>
#include <functional>

// Collegamento ai servizi cloud per i VOD (Google Drive, YouTube, Dropbox) e caricamento dei file.
namespace vodcloud {
bool linked(const QString &service);
QString accountName(const QString &service);
// Apre il browser per collegare l'account; done(ok, errore) sul thread dell'interfaccia
void link(const QString &service, std::function<void(bool, QString)> done);
void unlink(const QString &service);
// Token per rinnovare l'accesso (per portare il collegamento nell'account)
QString refreshToken(const QString &service);
// Pagina web dove si vedono i VOD caricati
QString webUrl(const QString &service);
// Carica un file (da un thread di lavoro). progress(byte inviati, totale). Ritorna "" se tutto ok, altrimenti l'errore.
// title: nome da dare nel cloud (titolo della live + data); vuoto = nome del file
QString upload(const QString &service, const QString &path, const std::function<void(qint64, qint64)> &progress,
	       QString *fileId = nullptr, const QString &title = QString());
// Il file c'è ancora nel cloud? 1 sì, 0 no (cancellato), -1 non si sa (rete, account scollegato). Da un thread di lavoro.
int exists(const QString &service, const QString &fileId, const QString &name, QString *detail = nullptr);
}
