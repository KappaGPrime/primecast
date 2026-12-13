#pragma once
class QWidget;
// Finestra «Registi»: chi può comandare il tuo OBS dalla Regia dell'app, con i suoi permessi.
// È lo stesso elenco che si vede (e si cambia) dall'app del telefono.
namespace registi {
void open(QWidget *parent);
}
