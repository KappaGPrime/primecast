#pragma once

// TikTok insieme alle altre piattaforme. TikTok non dà un accesso alle app: chi è abilitato copia server e chiave
// dalla sua pagina a ogni live. Si manda la stessa codifica di OBS (nessun lavoro in più per il PC).
#include <QString>

class QWidget;

namespace tiktok {

enum class State { Off, Connecting, Live, Reconnecting, Failed };
State state();
QString error(); // perché non è partito o si è chiuso

void onStreamingStarted();  // OBS è in diretta: «Vuoi andare anche su TikTok?»
void onStreamingStopping(); // si chiude insieme alla diretta

bool start(const QString &server, const QString &key, QString &err);
void stop();
void ask(); // la finestra con i due codici

QWidget *row(); // la riga in Impostazioni → Account e piattaforme

} // namespace tiktok
