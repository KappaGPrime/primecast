#pragma once

#include <QByteArray>
#include <QJsonObject>
#include <QString>

#include <functional>

class QWidget;

// Interfono nel PC dello streamer: la voce del regista (PCM 16 kHz mono) esce dall'uscita audio scelta.
// Si attiva solo se quell'uscita NON è catturata da OBS (audio del desktop): altrimenti la voce finirebbe in diretta.
namespace intercom {
QWidget *page();                     // pagina «Interfono» delle Impostazioni: scelta dell'uscita e stato
bool canHear(QString &why);         // true se si può ascoltare in privato; altrimenti il motivo
void play(const QByteArray &pcm16); // pezzo di voce da suonare
void stop();
// Per la regia (telefono e browser): uscite del PC, quella scelta e se ognuna andrebbe in diretta
QJsonObject stateJson();
void onChanged(std::function<void()> fn); // l'uscita è cambiata (dal plugin o dalla regia): la stanza lo sa subito
bool choose(const QString &id, QString &error); // sceglie l'uscita dalla regia (rifiuta quelle che vanno in diretta)
}
