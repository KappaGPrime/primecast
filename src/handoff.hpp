#pragma once

#include <QString>
#include <functional>

class QWidget;

// Passaggio della diretta tra telefono e PC: una scena «maschera» (immagine o video scelti)
// copre il cambio, così chi guarda non vede il buco mentre uno dei due si stacca e l'altro parte.
namespace handoff {

// Finestra per scegliere l'immagine o il video della maschera e quanto resta a schermo.
QWidget *page(); // pagina «Passaggio» della finestra Impostazioni

// Dal telefono al PC: OBS parte sulla maschera e dopo qualche secondo torna alla scena di prima.
// server: parte passando dalla VPS, se l'opzione è accesa su questo PC (così il passaggio dopo è senza stacchi).
bool toPc(QString *error, bool server = false);

// Dal PC al telefono: OBS mette la maschera, aspetta un attimo e chiude la diretta.
bool toPhone(QString *error);

// Dal telefono al PC quando la diretta passa dalla VPS: OBS manda alla VPS (in SRT) invece che dritto a
// Twitch, e la VPS cambia sorgente senza staccarsi da Twitch (niente buco, niente maschera).
// Le impostazioni di diretta di OBS si cambiano solo per questa diretta e tornano come prima quando finisce.
bool toPcVps(const QString &srtUrl, QString *error, const char *why = nullptr);

// Il tasto «Interrompi diretta» di OBS apre la nostra scelta: chiudere la diretta o passarla al telefono
// (o a un altro PC). Da chiamare quando OBS ha finito di caricare.
void guardStopButton();
bool viaServerOn();

// Passaggio tra due PC dello stesso account senza staccare la live: serve che questa diretta passi dalla VPS.
// Per un attimo trasmettono tutti e due (ognuno nel suo posto sulla VPS), poi questo si stacca.
bool liveViaVps();
QString otherSlot(); // il posto sulla VPS per il PC che prende la diretta («pc» o «pcb»)
// Sul PC che la riceve: finestra con 10 secondi per prepararsi o dire di no, poi va in onda.
void takeFromPc(const QString &from, const QString &slot, std::function<void(bool, const QString &)> done);
void startViaServer(); // «Avvia diretta» passando dalla VPS (opzione «Passa dal server»)
void stopDialog(QWidget *parent);

// Da chiamare all'avvio e quando una diretta di OBS finisce: rimette il servizio di diretta di prima.
void restoreService();

} // namespace handoff
