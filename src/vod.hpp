#pragma once
class QWidget;
// Registrazioni (VOD) nel cloud: sezione nella finestra Cloud, domanda all'avvio della registrazione,
// cancellazione dal PC 3 giorni dopo il caricamento. I servizi (Google Drive, OneDrive, Dropbox, YouTube)
// si collegano in un secondo momento: per ora i tasti ci sono ma non collegano ancora.
namespace vod {
QWidget *section(QWidget *parent);
void onRecordingStarted();
void onRecordingStopped();
void cleanup(); // all'avvio: toglie dal PC i VOD caricati da più di 3 giorni
}
