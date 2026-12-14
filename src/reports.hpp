#pragma once
class QWidget;

// Segnalazioni: i crash di OBS si mandano da soli all'avvio dopo; «Segnala un problema» manda
// la descrizione scritta dallo streamer con il log di OBS. Arrivano al nostro server.
namespace reports {
void sendPendingCrash();       // da chiamare poco dopo l'avvio di OBS
void openDialog(QWidget *parent);
}
