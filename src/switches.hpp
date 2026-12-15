#pragma once
#include <QString>
#include <atomic>

// Interruttori dal server (/v1/config): funzioni che possiamo spegnere per tutti in caso di problemi,
// versione minima del plugin e un avviso. Finché non arrivano vale tutto acceso.
namespace switches {
extern std::atomic<bool> relay;
extern std::atomic<bool> assistant;
extern std::atomic<bool> regia;
void start(); // lettura all'avvio e ogni 15 minuti; avvisi in OBS se serve
}
