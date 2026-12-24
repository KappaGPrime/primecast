#pragma once

#include <QObject>
#include <QString>

#include <functional>
#include <mutex>

class QTcpServer;
class QTimer;

// Sessione dell'utente: login con Twitch tramite Supabase (OAuth con PKCE),
// salvataggio cifrato del token sul PC e rinnovo automatico.
class Auth : public QObject {
	Q_OBJECT

public:
	static Auth &instance();

	bool loggedIn();
	QString displayName();
	QString userId();
	// Piattaforma dell'account: "twitch", "kick" o "youtube"
	QString platform();
	static QString platformLabel(const QString &p);
	// Token di Kick/YouTube ricevuti all'accesso; dal thread di lavoro (lo rinnova se scade)
	QString platformAccessToken();
	// ID del canale sulla piattaforma (Kick: broadcaster_user_id)
	QString platformChannelId();

	// Dal thread di lavoro: restituisce un token valido (lo rinnova se scaduto). Vuoto se non collegato.
	QString accessToken(QString &error);

	// Dal thread dell'interfaccia: apre il browser per l'accesso con Twitch, Kick o YouTube.
	void startLogin(const QString &platform, std::function<void(bool ok, QString error)> done);
	void cancelLogin();
	void logout();

signals:
	void changed();

private:
	Auth();
	void load();
	void save();
	void clear();
	bool applyTokenResponse(const std::string &body, QString &error);
	void finishLogin(bool ok, const QString &error);

	std::mutex mutex;
	// Un solo rinnovo alla volta: Supabase cambia il codice a ogni rinnovo e, se lo stesso codice
	// viene usato due volte da thread diversi, chiude la sessione (e si veniva buttati fuori).
	std::mutex refreshMutex;
	QString access;
	QString refresh;
	qint64 expiresAt = 0;
	QString uid;
	QString name;
	QString plat;
	QString pAccess;
	QString pRefresh;
	qint64 pExpiresAt = 0;
	QString pChannel;
	QString loginPlatform;
	bool switching = false; // si entra con un altro account senza essere usciti

	QTcpServer *server = nullptr;
	QTimer *timeout = nullptr;
	QString verifier;
	std::function<void(bool, QString)> loginDone;
};
