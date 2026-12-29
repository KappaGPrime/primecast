#pragma once

#include <QByteArray>
#include <QJsonObject>

class QWidget;

// Subgoal: la barra degli abbonati da mettere in live al posto di quella di Twitch. È una fonte browser
// (http://localhost:38458/subgoal) servita dallo stesso server del Timer maratona, ma conta per conto suo.
namespace subgoal {
void start(); // dopo che il server del timer è partito
void shutdown();
void open(QWidget *parent); // Strumenti → Prime Broadcaster → Subgoal

// Pagine e dati per il server: false se il percorso non è nostro
bool serve(const QByteArray &path, const QByteArray &query, QByteArray &type, QByteArray &body);
// Dalla chat di Twitch: questo abbonamento è fatto con Prime (gli eventi di Twitch non lo dicono)
void primeHint(const QString &login);
} // namespace subgoal
