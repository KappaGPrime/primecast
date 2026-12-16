#pragma once

#include <QByteArray>
#include <QString>

class QWidget;

// Interfono nel PC dello streamer: la voce del regista (PCM 16 kHz mono) esce dall'uscita audio scelta.
// Si attiva solo se quell'uscita NON è catturata da OBS (audio del desktop): altrimenti la voce finirebbe in diretta.
namespace intercom {
void settings(QWidget *parent);     // finestra: scelta dell'uscita e stato
bool canHear(QString &why);         // true se si può ascoltare in privato; altrimenti il motivo
void play(const QByteArray &pcm16); // pezzo di voce da suonare
void stop();
}
