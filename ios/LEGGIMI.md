# Prime Broadcaster per iPhone

Le schermate sono il codice Android (`android/app/src/main/java`), compilato per iPhone sopra un «Android piccolo» scritto da noi.

- `base/` parti di Android rifatte (viste, testi, finestre, rete); tutto quello che tocca il telefono passa da `base/Ponte.kt` e `base/Motore.kt`.
- `comune/` avvio e fotocamera/codificatori; `nativo/java` parti di Java; `nativo/ios` il vero iPhone (Skia su Metal, tastiera, pagine web, rete, fotocamera, video, audio, SRT).
- `strumenti/ritocchi.py` piccole modifiche al codice Android solo per iPhone; `risorse.py` risorse e frasi; `costruisci.sh` crea l'app (serve macOS); `giro.sh` la prova sul simulatore.
- `preview/` le stesse schermate sul computer, senza iPhone. `riferimento/` foto dell'app Android vera da usare come modello.

Su GitHub: ogni modifica sul ramo `ios` costruisce l'app e la prova; le foto vanno nel ramo `ios-foto`. Nel messaggio del commit: `[tutto]` = giro completo, `[tel]` = file per iPhone vero (non firmato).
Le librerie pronte (Skia, SRT) stanno nel ramo `ios-dip`, le foto Android in `ios-rif`.

Manca: schermo e giochi (ReplayKit), suoni delle altre app, prove su iPhone vero (fotocamera, microfono, accessi, live in secondo piano), firma e icona sullo Store, tasti in «Diretta» su iPhone SE.
