#pragma once

// Multistream: quando parte la diretta di OBS, la stessa diretta (stessi codificatori, niente peso in più
// sul PC) va anche sulle piattaforme collegate con la spunta «Manda la diretta anche qui».
#include <QString>
#include <QWidget>

namespace multistream {
void onStreamingStarted();
void onStreamingStopping();
QString statusText(); // es. «In diretta anche su: Kick ✓, YouTube ✗ (motivo)»
// Riquadro «Account collegati» delle Impostazioni (collega, scollega, multistream)
QWidget *section(QWidget *parent);
} // namespace multistream
