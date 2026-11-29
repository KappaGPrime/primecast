#pragma once

class QWidget;

// Impostazioni consigliate: analizza PC e connessione e prepara OBS per la diretta su Twitch
// (uscita avanzata, encoder, bitrate, risoluzione, scalatore, frequenza, profilo...).
namespace setupwizard {

// Alla prima apertura di OBS col plugin: chiede se usare le impostazioni consigliate.
void askOnFirstRun(QWidget *parent);

// Dal menu Strumenti o dal pannello: analisi e proposta subito.
void run(QWidget *parent);

} // namespace setupwizard
