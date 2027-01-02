# Prime Broadcaster per iPhone

Le schermate sono il codice Android (`android/app/src/main/java`), compilato per iPhone sopra un «Android piccolo» scritto da noi.

- `base/` parti di Android rifatte (viste, testi, finestre, rete); tutto quello che tocca il telefono passa da `base/Ponte.kt` e `base/Motore.kt`.
- `comune/` avvio e fotocamera/codificatori; `nativo/java` parti di Java; `nativo/ios` il vero iPhone (Skia su Metal, tastiera, pagine web, rete, fotocamera, video, audio, SRT).
- `strumenti/ritocchi.py` piccole modifiche al codice Android solo per iPhone; `risorse.py` risorse e frasi; `costruisci.sh` crea l'app (serve macOS); `giro.sh` la prova sul simulatore.
- `preview/` le stesse schermate sul computer, senza iPhone. `riferimento/` foto dell'app Android vera da usare come modello.

Su GitHub: ogni modifica sul ramo `ios` costruisce l'app e la prova; le foto vanno nel ramo `ios-foto`. Nel messaggio del commit: `[tutto]` = giro completo, `[tel]` = file per iPhone vero (non firmato).
Le librerie pronte (Skia, SRT) stanno nel ramo `ios-dip`, le foto Android in `ios-rif`.

- `schermo/` la parte che iOS accende con «Avvia trasmissione» (ReplayKit): prende schermo e suoni, compone la scena quando l'app è dietro (lì l'app non può usare la scheda grafica), codifica e passa tutto all'app (`nativo/ios/SchermoIos.kt`) su una porta interna, con parola d'ordine nella cartella in comune (`diritti.plist`). `prova.m` fa la parte di iOS sul simulatore.
- `avviso/` l'avviso fisso «sei in diretta» (attività in tempo reale), in Swift.

Con l'app dietro e senza trasmissione dello schermo: se iOS lascia accesa la fotocamera (finestrella aperta) la scena la compone il processore (`SfondoIos.kt`), se no ultima immagine ferma (due immagini chiave alternate) e voce.

Da provare su un iPhone vero: «Avvia trasmissione», memoria di `PbSchermo` (limite 50 MB), fotocamera, microfono, accessi, Bluetooth. Per firmare servono tre identificativi (app, `.schermo`, `.avviso`) e il gruppo `group.com.kappagprime.primebroadcaster`.
La faccia mentre si gioca: `avviso/Finestrella.swift`, un riquadro come quello delle videochiamate (iOS 18 o più nuovo); chi guarda la vede perché è sullo schermo, e per questo il riquadro della fotocamera della scena non si manda a `PbSchermo` (si vedrebbe due volte). Funziona solo con `voip` in `UIBackgroundModes` (`Info.plist`): Apple lo vuole nelle app che fanno chiamate, quindi per l'App Store pubblico potrebbe chiedere di toglierlo; tolta quella riga sparisce solo la finestrella.

L'audio si accende e si spegne solo nella fila «pb.suono» e senza serrature (`Fonico.kt`): prima poteva bloccare l'app.

`strumenti/dita/` è un dito vero (XCTest) che preme l'avviso fuori dall'app. Nel messaggio del commit `[dietro]` salta le schermate.

Su iPhone non c'è: la scelta di una sola app nella cattura (iOS manda tutto lo schermo).
