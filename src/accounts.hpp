#pragma once

#include <QString>
#include <QWidget>

#include <functional>

// Più account sullo stesso PC: si passa dall'uno all'altro senza rifare l'accesso, e OBS cambia insieme (ogni
// account ha il suo profilo di OBS: canale della live, chiave e pannelli). Dal thread dell'interfaccia.
namespace accounts {

void init(); // una volta, al caricamento del plugin

// «Cambia account»: l'elenco. login apre l'accesso con Twitch, Kick o YouTube (lo fa il pannello)
void open(QWidget *parent);
void setLogin(std::function<void()> login);
bool any(); // c'è almeno un account a cui passare

// Dopo un accesso nuovo: before = l'account di prima (vuoto se non c'era). done quando anche OBS è a posto
// o l'utente ha rimandato
void afterLogin(const QString &before, std::function<void()> done);
void keepCurrent(); // mette da parte la sessione in uso (prima che un accesso nuovo la sostituisca)
void logout();

// OBS e Prime Broadcaster su due account diversi
struct Problem {
	enum Kind { None, OtherChannel, NotConnected } kind = None;
	QString obs; // canale su cui andrebbe la live
	QString me;  // account di Prime Broadcaster
};
Problem problem();
void fix(std::function<void(bool ok)> done = nullptr); // porta OBS sull'account di Prime Broadcaster
void askBeforeLive(QWidget *parent, std::function<void()> go); // «Su quale canale vuoi andare in live?»

} // namespace accounts
