#pragma once

#include <QJsonArray>
#include <QJsonObject>
#include <QMap>
#include <QObject>
#include <QPixmap>
#include <QString>
#include <QStringList>

#include <functional>
#include <vector>

// Feed attività: follow, sub, regali, bit, raid (Twitch) e donazioni (StreamElements o Streamlabs, se collegati).
// Tiene gli ultimi 7 giorni, i contatori della sessione e gli spettatori; lo mostrano il pannello in
// OBS e la regia sul telefono.
struct FeedEvent {
	QString id;
	QString type; // follow, sub, gift, bits, raid, tip
	QString userId;
	QString login;
	QString name;
	QString what; // "1.000 bit", "sub Tier 1 · 14 mesi", ...
	QString msg;
	QString avatarUrl;
	QString seId;     // attività StreamElements (per rimandare l'avviso)
	QString seRaw;    // l'attività com'è arrivata da StreamElements (serve per ripeterla)
	int giftsMerged = 0; // regali singoli raggruppati in questa riga (non salvato)
	double value = 0; // bit, mesi, quantità regalata, spettatori del raid, euro
	qint64 time = 0;  // secondi
	bool big = false;
	QString tier;     // 1000/2000/3000/prime (sub e regali, per il timer maratona; non salvato)
	QString currency; // valuta delle donazioni (non salvata)
};

struct FeedSettings {
	QStringList hidden; // tipi spenti
	int minBits = 1;
	int minRaid = 1;
	double minTip = 0;
	double highlight = 5; // euro o equivalente
	bool hideBots = true;
	bool groupGifts = true;
	bool sound = false;
	bool showHeader = true;
	bool showCounters = true;
	bool onPhone = true;
	QString seToken; // JWT di StreamElements (salvato cifrato)
	QString seName;  // nome dell'account StreamElements collegato
	QString slToken; // Streamlabs: «Socket API token» (salvato cifrato)
	QString slName;  // nome dell'account Streamlabs collegato (può mancare)
	bool seAsked = false; // la domanda sulle donazioni è già stata fatta su questo PC
	QString noTips;       // account che ha detto «Non ricevo donazioni»
	double zoom = 1.0; // ingrandimento del pannello
};

class Feed : public QObject {
	Q_OBJECT

public:
	bool seSynced = false; // true quando il controllo dell'account StreamElements è finito
	static Feed &instance();
	void start();
	void reloadHistory();
	int loading = 0; // >0 mentre si ricarica lo storico // tasto Aggiorna: riprende lo storico da StreamElements e Twitch
	void shutdown();

	const std::vector<FeedEvent> &events() const { return list; }
	std::vector<FeedEvent> visible() const; // dopo filtri e soglie, più nuovi prima
	bool isBig(const FeedEvent &e) const;

	FeedSettings settings() const { return cfg; }
	void setSettings(const FeedSettings &s, bool share = true);
	// Prende/salva nell'account i collegamenti a StreamElements e Streamlabs. done(true) quando si sa cosa c'è
	void syncDonations(std::function<void(bool ok)> done = {});
	void linkStreamlabs(const QJsonObject &link); // { socket, name, access, refresh, exp }; vuoto = scollega
	// Cambiato account: via gli eventi e il collegamento StreamElements di quello vecchio, si carica il nuovo
	void checkOwner();
	void toggleType(const QString &type);

	// In alto: live, spettatori, contatori della sessione
	bool live = false;
	qint64 liveSince = 0;
	int viewers = 0;
	int peak = 0;
	int sessionFollows = 0;
	int sessionSubs = 0;
	int sessionBits = 0;

	QPixmap avatar(const FeedEvent &e); // tonda; vuota finché non è scaricata
	// La foto di un canale (elenco degli account). key: numero del canale Twitch, o altro se c'è l'indirizzo
	QPixmap channelAvatar(const QString &key, const QString &url);
	QString status() const { return statusText; }
	bool seConnected() const { return seOnline; }
	void replay(const FeedEvent &e);
	void seControl(const char *event, bool on);

	QJsonArray recentJson(int n) const; // per la regia

	// Usati dai thread di collegamento (sempre dal thread dell'interfaccia)
	void add(FeedEvent e);
	void addPast(const std::vector<FeedEvent> &past); // storico: tutti insieme
	void setStatus(const QString &s);
	bool seOnline = false;
	// Accesso rifiutato (scaduto o tolto): il pannello Stato mostra «Rientra»
	bool seExpired = false;
	bool slExpired = false;
	QString owner; // account (Prime Broadcaster) a cui appartengono eventi e StreamElements salvati

signals:
	void changed();
	void incoming(FeedEvent e); // ogni evento in arrivo, prima di raggrupparlo (timer maratona)
	void statsChanged();
	void loadingChanged(bool on);

private:
	Feed() = default;
	void load();
	void save();
	void touched();
	bool inPast = false, pastTouched = false;
	qint64 startedAt = 0;
	class QTimer *saveTimer = nullptr;
	void fetchAvatar(const QString &userId, const QString &url);

	std::vector<FeedEvent> list;
	FeedSettings cfg;
	QMap<QString, QPixmap> avatars;
	QStringList avatarPending;
	bool avatarsWaiting = false;
	QString statusText;
};
