#pragma once

#include <QString>

class QWidget;

// Passaggio della diretta tra telefono e PC: una scena «maschera» (immagine o video scelti)
// copre il cambio, così chi guarda non vede il buco mentre uno dei due si stacca e l'altro parte.
namespace handoff {

// Finestra per scegliere l'immagine o il video della maschera e quanto resta a schermo.
void settings(QWidget *parent);

// Dal telefono al PC: OBS parte sulla maschera e dopo qualche secondo torna alla scena di prima.
bool toPc(QString *error);

// Dal PC al telefono: OBS mette la maschera, aspetta un attimo e chiude la diretta.
bool toPhone(QString *error);

} // namespace handoff
