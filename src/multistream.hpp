#pragma once

// Multistream: quando parte la diretta di OBS, la stessa diretta (stessi codificatori, niente peso in più
// sul PC) va anche sulle piattaforme collegate con la spunta «Manda la diretta anche qui».
#include <QString>
#include <QWidget>

class QCheckBox;

namespace multistream {
void onStreamingStarted();
void onStreamingStopping();
bool streamKey(const QString &platform, QString &server, QString &key, QString &err); // bloccante; non per YouTube
QString statusText(); // es. «In diretta anche su: Kick ✓, YouTube ✗ (motivo)»
// «Altre piattaforme» nelle Impostazioni (collega, scollega, multistream)
QWidget *section();
QCheckBox *alsoHere(const QString &platform, QWidget *parent); // spunta «Manda la diretta anche qui»
QString mainLabel();       // nome della piattaforma a cui OBS manda la diretta (vuoto se non si capisce)
bool obsStreamsToTikTok(); // OBS è già impostato direttamente su TikTok
bool obsStreamsElsewhere(const QString &platform);             // OBS manda la diretta a un'altra piattaforma
} // namespace multistream
