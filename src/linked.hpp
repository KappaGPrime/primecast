#pragma once

// Account collegati: le altre piattaforme oltre a quella con cui si è entrati (per la chat unificata e il
// multistream). Twitch passa dal collegamento a Twitch che c'è già; Kick e YouTube dal nostro server
// (accesso con «link=1»: solo i token della piattaforma, l'account Prime Broadcaster non cambia).

#include <QJsonObject>
#include <QString>
#include <QWidget>

#include <functional>
#include <mutex>

namespace linked {

// "twitch" | "kick" | "youtube"
bool has(const QString &platform);
QString name(const QString &platform);      // nome del canale
QString channelId(const QString &platform); // Twitch: id utente; Kick: broadcaster_user_id; YouTube: UC...
QString login(const QString &platform);     // Twitch: login (per la chat)
// Token della piattaforma, rinnovato se serve. Bloccante (thread di lavoro).
QString token(const QString &platform);

// Dal thread dell'interfaccia: apre il browser per collegare (Kick/YouTube) o il collegamento di Twitch.
void link(const QString &platform, std::function<void(bool ok, QString error)> done);
void unlink(const QString &platform);
void cancelLink(); // l'utente ha rinunciato: non si aspetta più la risposta del browser
// Streamlabs (donazioni nel feed): torna { socket, name, access, refresh, exp }. another = finestra di OBS, per
// entrare con un account diverso da quello aperto nel browser. Errore vuoto = finestra chiusa dall'utente
void linkStreamlabs(bool another, std::function<void(bool ok, QString error, QJsonObject link)> done);

// Multistream: mandare la diretta anche su questa piattaforma
bool multistream(const QString &platform);
void setMultistream(const QString &platform, bool on);

// Più account sullo stesso PC (accounts.cpp): ogni account ha i suoi collegamenti
QJsonObject session();
void setSession(const QJsonObject &o);
std::mutex &renewing();

} // namespace linked
