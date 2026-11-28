#pragma once

#include <QDialog>
#include <QObject>
#include <QPointer>
#include <QString>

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

	// Dal thread dell'interfaccia: apre twitch.tv/activate e aspetta la conferma.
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

signals:
	void changed();
	void message(const QString &text);

private:
	Twitch();
	QString token();
	QString clientId();
	void load();
	void save();
	bool refresh();

	std::mutex mutex;
	QString cid;
	QString access;
	QString refreshToken;
	QString userId;
	QString userLogin;
	qint64 expiresAt = 0;
	bool busy = false;
	QPointer<QDialog> linkWindow;
};
