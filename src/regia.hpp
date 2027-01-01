#pragma once

#include <QList>
#include <QPair>

#include <QByteArray>
#include <QJsonObject>
#include <QJsonValue>
#include <QObject>
#include <QString>
#include <QStringList>

typedef struct obs_source obs_source_t;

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

	// Passaggio della diretta a un altro PC dello stesso account (stesso canale, città diverse)
	QStringList otherPcs() const;   // PC collegati diversi da questo
	QString pcName() const;         // nome di questo PC
	void passToPc(const QString &pc); // dal server: senza stacchi; se no maschera, stacca e parte sull'altro
	// Telefoni con l'app aperta (pronti a prendere la diretta): coppie id → nome
	QList<QPair<QString, QString>> readyPhones() const;
	void passToPhone(const QString &id); // il telefono parte e poi chiude OBS da solo
	void sendRaw(const QJsonObject &o);
	void announceIntercom(bool force);

signals:
	void statusChanged();
	void pcsChanged();
	void passResult(bool ok, const QString &error);
	void phonesChanged();
	void phoneResult(bool ok, const QString &error);

private:
	Regia() = default;
	bool passing = false; // aspetto che l'altro PC sia in onda
	int passTurn = 0;
	void passToPcMask(const QString &pc);
	QStringList pcList;
	QList<QPair<QString, QString>> phoneList;
	void runCommand(const QString &json);
	void sendProps(obs_source_t *src, const QJsonValue &id);
	void applyProp(obs_source_t *src, const QJsonObject &m);

	friend struct RegiaPrivate;
};
