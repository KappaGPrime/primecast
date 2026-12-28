#pragma once

#include <QDialog>
#include <QObject>
#include <QPointer>
#include <QJsonObject>
#include <QString>
#include <QStringList>

#include <mutex>

// Collegamento diretto a Twitch (oltre all'accesso con Supabase): serve per leggere e cambiare
// categoria e titolo. Si usa il "codice dispositivo" di Twitch: niente segreti nel plugin, il
// rinnovo del token funziona da solo.
class Twitch : public QObject {
	Q_OBJECT

public:
	static Twitch &instance();

	bool linked();
	QString login();

	// Permesso arrivato insieme all'accesso al plugin (un solo passaggio): si rinnova tramite il server.
	void useLoginTokens(const QString &access, const QString &refresh);

	// Dal thread dell'interfaccia: apre twitch.tv/activate e aspetta la conferma (riserva).
	void startLink();
	void unlink();
	bool linking() const { return busy; }

	struct Channel {
		bool ok = false;
		QString gameId;
		QString gameName;
		QString title;
	};
	struct Category {
		QString id;
		QString name;
	};

	// Da un thread di lavoro (bloccanti).
	Channel channel();
	Category search(const QString &query);
	bool setCategory(const QString &gameId);
	bool setTitle(const QString &title);

	// Feed attività: servono i permessi in più (follow, sub, bit). Da un thread di lavoro.
	bool hasFeedScopes();
	QString feedScopesInfo();
	QString broadcasterId();
	QString wsToken();
	QString publicClientId();
	bool helix(const char *method, const QString &pathAndQuery, const QJsonObject &body, QJsonObject *out);

	// Più account sullo stesso PC (accounts.cpp)
	QJsonObject session();
	void setSession(const QJsonObject &o); // non avvisa nessuno: changed() lo manda chi scambia
	std::mutex &renewing() { return refreshMutex; }

signals:
	void changed();
	void message(const QString &text);

private:
	Twitch();
	QString token();
	QString clientId();
	void load();
	void fromJson(const QJsonObject &o); // con mutex già preso
	QJsonObject toJson() const;
	void save();
	bool refresh();

	std::mutex mutex;
	std::mutex refreshMutex; // un solo rinnovo alla volta
	QString cid;
	QString access;
	QString refreshToken;
	QString userId;
	QString userLogin;
	qint64 expiresAt = 0;
	QString mode; // "login" (insieme all'accesso) o "device" (codice di Twitch)
	QString loginClientId;
	QStringList grantedScopes; // app Twitch dell'accesso (quella di Supabase)
	bool busy = false;
	QPointer<QDialog> linkWindow;
};
