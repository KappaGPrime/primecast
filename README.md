# Prime Broadcaster

**Le tue scene di OBS, ovunque.** Fai l'accesso con Twitch e ritrovi le tue raccolte di scene su ogni PC — e presto anche sul telefono.

> Progetto indipendente: **non** è affiliato, approvato o sponsorizzato da OBS Project.
> OBS e OBS Studio sono marchi di OBS Project.

## Cosa fa (versione 0.1)

- Pannello **Prime Broadcaster** dentro OBS Studio (Windows, OBS 31 o più recente).
- **Accedi con Twitch**: nessuna password nuova.
- **Carica nel cloud** la raccolta di scene attuale, compresi i file che usa (immagini, video, suoni…). I video più grandi di 50 MB vengono compressi in H.265 (con la scheda video) e messi nello spazio per i file grandi: sull'altro PC si scaricano da soli.
- **Usa su questo PC**: scarica una raccolta dal cloud con tutti i suoi file e la attiva. Se esisteva già, la vecchia versione resta come copia di sicurezza (`.prime-broadcaster-backup`).

## Installazione (Windows)

1. Scarica [PrimeBroadcaster-Setup.exe](https://github.com/KappaGPrime/primecast/releases/download/ultima/PrimeBroadcaster-Setup.exe) e aprilo: il plugin va da solo nella cartella giusta di OBS (la crea se non c'è). Se OBS è aperto ti chiede di chiuderlo.
2. Apri OBS → menu **Strumenti** → **Prime Broadcaster**.

Windows potrebbe avvisare che il file non è firmato: **Ulteriori informazioni → Esegui comunque**. Per toglierlo: *Impostazioni → App → App installate → Prime Broadcaster*.
Chi preferisce può ancora usare lo [zip](https://github.com/KappaGPrime/primecast/releases/download/ultima/PrimeBroadcaster-Windows.zip) da estrarre in `C:\ProgramData\obs-studio\plugins\`.

## Il telefono in OBS

1. Sul telefono Android installa [PrimeBroadcaster-Android.apk](https://github.com/KappaGPrime/primecast/releases/download/ultima/PrimeBroadcaster-Android.apk) e accedi con lo stesso account Twitch.
2. Scegli **Schermo e audio del gioco** oppure **Fotocamera e microfono** e premi **Invia al PC**.
3. In OBS aggiungi la fonte **Telefono (Prime Broadcaster)**: trova il telefono da sola tramite l'account, senza scrivere indirizzi.

Telefono e PC devono essere sulla stessa rete (stesso Wi-Fi o stesso router). Il video viaggia cifrato direttamente dal telefono al PC, senza passare da internet e senza buffer (ritardo minimo, come scrcpy).

## Diretta dal telefono

Nella pagina **Diretta** dell'app vai live su Twitch direttamente dal telefono (fotocamera e microfono), anche con il PC spento:

- alert (follow, sub, sub regalate, bit, raid) e chat disegnati sopra l'immagine, da spostare e ridimensionare col dito (**Posizioni**);
- titolo e categoria dal telefono, chat da scrivere in diretta, spettatori e tempo in alto;
- orizzontale o verticale, 1080p / 720p / 480p, con la qualità che scende da sola se la rete peggiora e si ricollega da sola se cade.

## In arrivo

- Passaggio telefono ↔ PC durante la diretta, con una schermata di attesa.
- Comandi vocali con Claude.
- iPhone.

## Sviluppo

- `src/` — plugin OBS (C++/Qt, basato su obs-plugintemplate).
- `android/` — app Android (Kotlin): cattura, codifica H.264, invio diretto cifrato (AES-GCM) al plugin.
- `installer/` — installazione automatica per Windows (NSIS).
- `cloud/` — custode dei file grandi (Cloudflare Worker + R2), pubblicato in automatico da Cloudflare.
- `supabase/schema.sql` — database e regole di sicurezza.
- Ogni push su `main` compila il plugin per Windows (e l'APK se cambia `android/`) e aggiorna la release **ultima**.

Licenza: GPL-2.0 (come OBS Studio).
