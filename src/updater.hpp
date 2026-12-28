#pragma once

// Aggiornamenti del plugin: all'avvio di OBS controlla se nella release del suo canale c'è una versione più
// nuova; se sì chiede se aggiornare, la scarica, fa chiedere subito il permesso a Windows e la installa
// appena OBS si chiude; poi riapre OBS.
namespace updater {
void checkLater(); // dal thread dell'interfaccia, dopo l'avvio di OBS
} // namespace updater
