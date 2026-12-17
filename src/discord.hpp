#pragma once

// Discord nel plugin: i tuoi amici in chiamata, ognuno nel suo riquadro fisso in OBS.
// - una sola «Cattura finestra» di Discord (privata, nascosta), condivisa da tutte le fonti;
// - una fonte «Discord (Prime Broadcaster)» per posto, che ritaglia il riquadro della persona sulla scheda video;
// - chi è dove si legge dall'accessibilità di Windows (discord_tracker), per username;
// - nel dubbio (griglia che cambia) la fonte resta sull'ultima immagine giusta o mostra il segnaposto.

#include <obs.h>

#include <QJsonObject>
#include <QString>

#include <string>
#include <vector>

class QWidget;

namespace discord {

extern const char *const SOURCE_ID; // "prime_broadcaster_discord"

void registerSource();           // da obs_module_load
void openPanel(QWidget *parent); // Strumenti › Prime Broadcaster › Discord
void shutdown();                 // OBS si chiude

// Stato di una fonte per il pannello
enum class SourceState { NoUser, Live, CamOff, Absent, Waiting, NoDiscord, Hidden };
SourceState sourceState(obs_source_t *src);
QString stateText(SourceState st);

// Opzioni (file discord.json nella cartella delle impostazioni del plugin)
QJsonObject loadConfig();
void saveConfig(const QJsonObject &cfg);
bool safetyDelay();
void setSafetyDelay(bool on);
void readNow();

// Griglia automatica (discord_grid.cpp)
void gridStart();
void gridStop();
void gridKick(); // ricalcola subito la disposizione
bool createAutoGrid(const std::vector<std::string> &users, QString &sceneName); // "" = posto vuoto
bool isAutoGridSource(obs_source_t *src); // condivisione automatica
// Posti automatici (chi non rientra entro N minuti lascia il posto a chi è in chiamata senza posto)
bool autoAssignOn();
int autoAssignMinutes();
void setAutoAssign(bool on, int minutes);
int freeInSeconds(obs_source_t *src); // -1 = non si libera
// Condivisioni nella griglia automatica: 0 non mostrare, 1 piccola, 2 grande (per persona; default per le nuove)
int shareMode(const std::string &user);
void setShareMode(const std::string &user, int mode);
int shareDefault();
void setShareDefault(int mode);
struct Snapshot;
struct ShownShare {
	std::string user;
	bool big = false;
};
std::vector<ShownShare> shownShares(const Snapshot &s); // prima le grandi, poi le piccole
// Annulla (fino a 10 passi) per quello che si fa dal pannello
void undoPush(const QString &what); // da chiamare PRIMA della modifica
bool undoPop();
QString undoLabel(); // vuoto = niente da annullare
void undoClear();
} // namespace discord
