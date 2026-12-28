#pragma once

// Due OBS aperti insieme con la stessa configurazione (di solito quello di prima è rimasto acceso di nascosto dopo
// un crash): il browser interno del secondo non parte e OBS resta ad aspettarlo per sempre, quindi non apre le
// Impostazioni e non si chiude. Qui ce se ne accorge e si offre di rimettere a posto.
namespace twoobs {
void checkLater(); // dal thread dell'interfaccia, dopo l'avvio di OBS
bool stuck();      // questo OBS è partito a metà per colpa di un altro
} // namespace twoobs
