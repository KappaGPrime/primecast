#pragma once
class QScrollArea;
// Freccia che lampeggia in basso a destra quando sotto c'è altro da vedere; sparisce quando si scorre in fondo
namespace scrollhint {
void attach(QScrollArea *area);
}
