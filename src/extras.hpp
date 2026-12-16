#pragma once
#include <QJsonObject>

// Funzioni «speciali» comandate dal telefono: pausa d'emergenza, webcam di riserva, stato del PC
#include <QString>

namespace extras {
void emergency(bool on);        // scena «Torno subito» + tutto l'audio spento (e ritorno com'era)
QString mainMic();              // il microfono principale (quello del tasto MUTO); vuoto se non c'è
void muteMainMic(bool muted);
bool emergencyOn();
void backupCam(bool on);        // il telefono prende il posto della webcam in tutte le scene
bool backupCamOn();
bool webcamDown();              // una webcam in scena non manda immagine
QJsonObject pcStatus();         // CPU, memoria, scheda video (NVIDIA), fotogrammi
}
