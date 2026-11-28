#pragma once

#include <QObject>
#include <QString>

// Regia dal telefono: il plugin tiene un collegamento con la "stanza" del proprietario sul custode
// (Cloudflare), manda lo stato di OBS (scene, audio, fonti, live/registrazione) ed esegue i comandi
// che arrivano dai telefoni dei registi autorizzati.
class Regia : public QObject {
	Q_OBJECT

public:
	static Regia &instance();

	// Avvio dopo il caricamento di OBS; si ferma da sola se manca l'accesso.
	void start();
	void shutdown(); // ferma il collegamento (alla chiusura di OBS)
	void unload();   // in più toglie gli avvisi di OBS (scaricamento del plugin)

	bool enabled() const;
	void setEnabled(bool on);
	bool connected() const;
	// Manda lo stato di OBS ai telefoni (solo se cambia, o subito con force)
	void publish(bool force);

signals:
	void statusChanged();

private:
	Regia() = default;
	void runCommand(const QString &json);

	friend struct RegiaPrivate;
};
