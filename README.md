# Prime Broadcaster

**Le tue scene di OBS, ovunque.** Fai l'accesso con Twitch e ritrovi le tue raccolte di scene su ogni PC — e presto anche sul telefono.

> Progetto indipendente: **non** è affiliato, approvato o sponsorizzato da OBS Project.
> OBS e OBS Studio sono marchi di OBS Project.

## Cosa fa (versione 0.1)

- Pannello **Prime Broadcaster** dentro OBS Studio (Windows, OBS 31 o più recente).
- **Accedi con Twitch**: nessuna password nuova.
- **Carica nel cloud** la raccolta di scene attuale, compresi i file che usa (immagini, video, suoni… fino a 50 MB l'uno).
- **Usa su questo PC**: scarica una raccolta dal cloud con tutti i suoi file e la attiva. Se esisteva già, la vecchia versione resta come copia di sicurezza (`.prime-broadcaster-backup`).

## Installazione (Windows)

1. Scarica [PrimeBroadcaster-Windows.zip](https://github.com/KappaGPrime/prime-broadcaster/releases/download/ultima/PrimeBroadcaster-Windows.zip).
2. Chiudi OBS.
3. Estrai lo zip dentro `C:\ProgramData\obs-studio\plugins\` (deve risultare `C:\ProgramData\obs-studio\plugins\prime-broadcaster\bin\64bit\prime-broadcaster.dll`).
4. Apri OBS → menu **Pannelli** (Docks) → **Prime Broadcaster**.

## In arrivo

- App Android: il telefono come sorgente in OBS (schermo e fotocamera).
- App Android: live dal telefono con le stesse scene, alert compresi.
- iPhone.

## Sviluppo

- `src/` — plugin OBS (C++/Qt, basato su obs-plugintemplate).
- `supabase/schema.sql` — database e regole di sicurezza.
- Ogni push su `main` compila il plugin per Windows e aggiorna la release **ultima**.

Licenza: GPL-2.0 (come OBS Studio).
