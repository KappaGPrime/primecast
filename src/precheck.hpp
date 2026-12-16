#pragma once

#include <QJsonArray>

class QWidget;

// «Controlla se sono pronto per andare in live»: controlli locali e gratuiti, a semafori.
// Ogni voce: { id, label, status: "green"|"yellow"|"red"|"grey", detail }.
// Grigio = non verificato (mai verde per supposizione). Nessuna impostazione viene cambiata.
namespace precheck {
QJsonArray run();                // va chiamata dal thread dell'interfaccia
void showWindow(QWidget *parent); // finestra con i risultati e «Chiedi a Claude come risolvere»
QString asText(const QJsonArray &items); // per l'assistente
}
