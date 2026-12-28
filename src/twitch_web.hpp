#pragma once

#include <QDialog>
#include <QObject>
#include <QPointer>
#include <QString>
#include <QStringList>

#include <functional>

// Finestra di accesso a Twitch dentro OBS, con cookie tutti suoi: entrare o cambiare account qui
// non tocca mai l'account aperto nel browser di Windows.
namespace twitchweb {

// Apre l'indirizzo. Se closeOnPrefix non è vuoto, la finestra si chiude da sola quando la pagina
// arriva lì. onClosed(true) se ci è arrivata, false se l'utente l'ha chiusa prima.
// Se il browser di OBS non c'è, usa quello di Windows e restituisce nullptr.
QDialog *open(const QString &url, const QString &title, const QString &closeOnPrefix,
	      std::function<void(bool reached)> onClosed = {});

// Apre l'indirizzo ed esegue ogni 2 secondi uno script nella pagina; quando la pagina cambia il
// titolo, onTitle lo riceve (true = fatto, la finestra si chiude). onClosed(true) se fatto.
QDialog *openWithScript(const QString &url, const QString &title, const QString &script,
			std::function<bool(const QString &)> onTitle, std::function<void(bool done)> onClosed);

// Chiude la finestra (se è aperta).
void close();

// Cancella i cookie dei siti indicati (es. per uscire da StreamElements/Twitch e cambiare account).
void clearCookies(const QStringList &urls);

// Il browser interno di OBS è partito? (Non aspetta e non crea niente.)
bool browserReady();

// Browser incorporato in un pannello (es. la chat). nullptr se il browser di OBS non c'è.
QWidget *createBrowser(QWidget *parent, const QString &url);
void setUrl(QWidget *browser, const QString &url);
void runScript(QWidget *browser, const QString &js);
void reloadTwitchDocks();

// Alla chiusura di OBS: libera il browser interno e i suoi cookie.
void shutdown();

} // namespace twitchweb

// Riceve gli indirizzi della pagina (collegamento per nome: il segnale vive nel plugin del browser).
class TwitchUrlWatcher : public QObject {
	Q_OBJECT
public:
	std::function<void(const QString &)> onUrl;
	std::function<void(const QString &)> onTitle;
public slots:
	void urlChanged(const QString &url)
	{
		if (onUrl)
			onUrl(url);
	}
	void titleChanged(const QString &title)
	{
		if (onTitle)
			onTitle(title);
	}
};
