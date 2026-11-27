#pragma once

#include <QByteArray>
#include <QObject>
#include <QString>

#include <functional>

// Gestione delle raccolte di scene di OBS (solo dal thread dell'interfaccia).
namespace collections {

QString current();

// Salva la raccolta attuale e ne restituisce il JSON (in modo asincrono, dopo il salvataggio di OBS).
void readCurrent(QObject *context, std::function<void(QString name, QByteArray json, QString error)> done);

// Crea o aggiorna la raccolta "name" con il JSON scaricato e la attiva.
// Se esisteva già, il vecchio file viene conservato come copia di sicurezza.
bool apply(const QString &name, const QByteArray &json, QString &error);

} // namespace collections
