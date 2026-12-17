#pragma once

// Aggiornamenti del plugin: all'avvio di OBS controlla se nella release del suo canale c'è una versione più
// nuova; se sì chiede se aggiornare, scarica l'installazione e la fa partire appena OBS si chiude.
namespace updater {
void checkLater(); // dal thread dell'interfaccia, dopo l'avvio di OBS
} // namespace updater
