#pragma once

#include <QByteArray>
#include <QString>

#include <vector>

// Profili di OBS: ognuno ha il suo account (Twitch, YouTube), la sua chiave e i suoi pannelli. Qui c'è solo il
// lavoro con OBS; chi decide quale profilo serve è accounts.cpp. Tutto dal thread dell'interfaccia.
namespace obsprofile {

struct Info {
	QString name;
	QString path;     // cartella del profilo
	QString authType; // con cosa è entrato OBS: "Twitch", "YouTube - RTMPS"… vuoto = nessun accesso
	QString channel;  // nome del canale Twitch collegato
	QString keyId;    // numero del canale Twitch scritto nella chiave: dice dove va davvero la live
	QString service;  // "twitch", "youtube", "custom"
	bool hasKey = false;
	QString owner; // account di Prime Broadcaster a cui appartiene (lo scriviamo noi)
	bool valid() const { return !name.isEmpty(); }
};

void init(); // una volta, al caricamento del plugin

std::vector<Info> all();
Info current();
void setOwner(const QString &uid); // del profilo in uso

bool busy();      // diretta, registrazione, replay o camera virtuale: il profilo non si tocca
bool switching(); // il cambio in corso è nostro (non l'ha fatto l'utente dal menu Profilo)

// Profilo nuovo con le stesse impostazioni di quello in uso, ma senza il suo accesso, la sua chiave e i suoi
// cookie. Diventa quello in uso.
bool create(const QString &name, const QString &owner, const QString &platform, QString &err);
bool activate(const QString &name, QString &err);
void remove(const QString &name); // solo se non è quello in uso

void setCustomServer(const QString &server, const QString &key); // Kick: OBS non ha un accesso suo

bool twitchPanels();        // i pannelli di Twitch di OBS ci sono
void keepLayout();          // ricorda dove stanno adesso i pannelli
void restoreLayoutLater();  // e ce li rimette appena quelli nuovi di Twitch compaiono
void openStreamSettings();  // Impostazioni di OBS, già sulla pagina Dirette
QString connectButtonText(); // come si chiamano lì i tasti per collegare e scollegare l'account
QString disconnectButtonText();

// Lettura e pulizia dei file (separate per poterle provare)
QString iniValue(const QByteArray &ini, const QString &section, const QString &key);
QByteArray iniSet(const QByteArray &ini, const QString &section, const QString &key, const QString &value);
QByteArray cleanIni(const QByteArray &ini, const QString &owner);
QByteArray cleanService(const QByteArray &json, const QString &platform);

} // namespace obsprofile
