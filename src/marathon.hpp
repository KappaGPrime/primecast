#pragma once
#include <QJsonArray>
#include <QJsonObject>
#include <QObject>
#include <QString>

struct FeedEvent;
class QWidget;

// Timer della maratona (subathon): sale o scende con sub, bit, donazioni e altri eventi.
// Si vede in OBS come fonte browser (http://localhost:38458/timer), con la barra obiettivo in /goal.
class Marathon : public QObject {
	Q_OBJECT
public:
	static Marathon &instance();
	void start();    // server locale, chat per i comandi dei mod, ripresa dopo la chiusura di OBS
	void shutdown();

	// comandi (dal pannello, dalla Regia del telefono e dai mod in chat)
	void begin(double seconds);           // fa partire il timer da questa durata
	void addSeconds(double s, const QString &why);
	void pause(bool on);
	void reset();
	void addSource(const QString &what); // "timer", "goal" o "effetti" nella scena attuale
	void onEvent(const FeedEvent &e);     // eventi in arrivo dal feed

	QJsonObject config() const { return cfg; }
	void setConfig(const QJsonObject &c);
	QJsonObject state();                  // per la pagina del timer e per il telefono
	double remaining();                   // secondi (anche negativi)
	bool running() const { return active; }
	bool paused() const { return isPaused; }

	void openWindow(QWidget *parent);

signals:
	void changed();

private:
	Marathon() = default;
	void load();
	void save();
	void persistState();
	void applyCap();
	QJsonObject cfg;
	bool active = false, isPaused = false;
	qint64 endAt = 0;       // ms: quando arriva a zero (se in corso)
	qint64 pauseRemain = 0; // ms rimasti (se in pausa)
	qint64 capEnd = 0;      // ms: oltre questo momento non si sale più (0 = nessun tetto)
	qint64 pausedAt = 0;
	double goalSubs = 0, goalBits = 0, goalEuro = 0, goalExtra = 0;
	QJsonArray deltas;      // ultimi +/− per le animazioni
	int deltaId = 0;
	QJsonObject lastSaved; // per «Annulla le modifiche»
	QJsonArray goalBox; // posizione della forma dentro la pagina della barra
	QJsonObject goalGeo; // punti della forma per gli effetti (dove arriva il riempimento, dove stanno i tifosi)
	QJsonObject withShape(QJsonObject r);
	bool batching = false;
	// quanto hanno messo le prove (si può togliere col tasto della scheda Prova)
	bool inTest = false;
	double testSubs = 0, testBits = 0, testEuro = 0, testSecs = 0;
	void clearTests(bool alsoTime);
	double batchSum = 0;
};
