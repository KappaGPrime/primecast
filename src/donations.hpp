#pragma once

// Donazioni nel feed: StreamElements o Streamlabs. Si collegano dalla domanda subito dopo l'accesso, dal
// pannello Stato e da Impostazioni → Account e piattaforme (sempre le stesse schede).
#include <QString>

class QWidget;

namespace donations {

enum class State { None, Linked, Expired };
State state();
QString summary();   // «StreamElements», «2 servizi»... per il pannello Stato
bool notWanted();    // questo account ha detto «Non ricevo donazioni»

QWidget *cards();                   // le due schede, per le Impostazioni
void ask(QWidget *parent);          // finestra «Vuoi vedere anche le donazioni?»
void askAfterLogin(QWidget *parent); // la apre solo se nell'account non c'è già un servizio collegato
void reconnect(QWidget *parent);    // «Rientra»: ricollega quello scaduto

} // namespace donations
