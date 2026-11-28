#pragma once

#include <QDialog>
#include <QObject>
#include <QPointer>
#include <QString>

#include <functional>

// Finestra di accesso a Twitch dentro OBS, con cookie tutti suoi: entrare o cambiare account qui
// non tocca mai l'account aperto nel browser di Windows.
namespace twitchweb {

// Apre l'indirizzo. Se closeOnPrefix non è vuoto, la finestra si chiude da sola quando la pagina
// arriva lì. onClosed(true) se ci è arrivata, false se l'utente l'ha chiusa prima.
// Se il browser di OBS non c'è, usa quello di Windows e restituisce nullptr.
QDialog *open(const QString &url, const QString &title, const QString &closeOnPrefix,
	      std::function<void(bool reached)> onClosed = {});

// Chiude la finestra (se è aperta).
void close();

// Browser incorporato in un pannello (es. la chat). nullptr se il browser di OBS non c'è.
QWidget *createBrowser(QWidget *parent, const QString &url);
void setUrl(QWidget *browser, const QString &url);

// Alla chiusura di OBS: libera il browser interno e i suoi cookie.
void shutdown();

} // namespace twitchweb

// Riceve gli indirizzi della pagina (collegamento per nome: il segnale vive nel plugin del browser).
class TwitchUrlWatcher : public QObject {
	Q_OBJECT
public:
	std::function<void(const QString &)> onUrl;
public slots:
	void urlChanged(const QString &url)
	{
		if (onUrl)
			onUrl(url);
	}
};
