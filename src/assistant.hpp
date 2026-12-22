#pragma once

#include <QJsonArray>
#include <QObject>
#include <QString>
#include <QStringList>

#include <functional>

// Assistente dello streamer: tiene d'occhio OBS e avvisa (in rosso, in un angolo dell'anteprima)
// solo quando qualcosa non va davvero: microfono mutato mentre parli, microfono che non manda
// niente, gioco senza audio, webcam o telefono con l'immagine ferma. Fa anche il controllo a inizio
// live e propone la categoria di Twitch giusta per il gioco aperto.
class Assistant : public QObject {
	Q_OBJECT

public:
	static Assistant &instance();
	static inline bool userStoppedStream = false;
	static inline qint64 streamDroppedAt = 0; // quando la live si è chiusa da sola

	void start();
	void shutdown(); // alla chiusura di OBS
	void unload();   // scaricamento del plugin

	bool enabled() const;
	void setEnabled(bool on);

	// Avvisi anche sopra il gioco (finestra in primo piano), oltre che sull'anteprima di OBS.
	bool gamePopup() const;
	void setGamePopup(bool on);

	// Apre «Sono pronto per la diretta?» (precheck.cpp).
	void showCheck();
	// I controlli sulle fonti in onda, per quella finestra e per la regia.
	QJsonArray sourceChecks();

	// Messaggio breve (es. conferma di un comando vocale).
	void toast(const QString &text);

	// Riquadro con tasti (es. conto alla rovescia di un comando vocale). Se c'è già, cambia solo il testo.
	void showPrompt(const QString &key, const QString &text, const QStringList &buttons,
			std::function<void(int)> onButton);
	void hidePrompt(const QString &key);

	// Avvisi attivi, per la regia sul telefono.
	QStringList alerts() const;

signals:
	void alertsChanged();

private:
	Assistant() = default;
	void tick();
	friend struct AssistantPrivate;
};
