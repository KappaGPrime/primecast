#pragma once

#include <obs-frontend-api.h>

#include <QJsonObject>
#include <QString>

class QWidget;

// Replay istantanei col buffer replay di OBS (nessun secondo encoder):
// - all'avvio della diretta il buffer si accende da solo (la prima volta chiede di impostarlo a 60 s);
// - «Manda in onda» rimette gli ultimi 15, 30 o 60 secondi del file salvato, a velocità normale o al 50%,
//   nella scena «Replay (Prime Broadcaster)», e alla fine torna alla scena di prima.
namespace replay {
void onEvent(enum obs_frontend_event event);
QJsonObject state();                       // per la regia: stato del buffer e ultimi replay salvati
bool save(QString &error);                 // salva gli ultimi secondi
bool play(int seconds, bool slow, QString &error); // manda in onda l'ultimo replay salvato
bool setup(QWidget *parent);               // chiede e imposta il buffer a 60 s (true se già pronto)
}
