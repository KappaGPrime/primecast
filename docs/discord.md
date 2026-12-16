# Discord nel plugin (ramo `discord`)

Amici in chiamata su Discord, ognuno sempre nel suo riquadro fisso in OBS. Tutto in locale sul PC di Kappa:
niente riconoscimento facciale, niente client modificati o token, gli amici non installano niente.

## File
- `src/discord_tracker.*`: lettore in sottofondo dell'accessibilità di Windows (UI Automation nativa).
  Trova la finestra di Discord (Discord, PTB, Canary), legge «Riquadro chiamata, <username>» e
  «Riquadro chiamata, streaming, <username>» con il rettangolo; nome visualizzato dal cerchio dell'avatar.
  Lettura ogni 3 s, subito se la finestra cambia misura o se la fonte segnala un cambio della griglia.
  Prima `FindAllBuildCache` (veloce); se non trova riquadri prova ogni tanto la lettura completa della prova.
- `src/discord_source.cpp`: fonte `prime_broadcaster_discord` + centro condiviso.
  - Una sola «Cattura finestra» privata (Windows 10+, area client, senza cursore), mostrata alle fonti come figlia.
  - Ogni fotogramma la cattura si copia in un giro di 4 fotogrammi; un'immagine ridotta (max 960 px) si legge
    dalla CPU 2 fotogrammi dopo per il controllo.
  - Controllo: anello di pixel appena fuori da ogni riquadro (2 lati cambiati = la griglia si è mossa, tutti in
    dubbio) e miniatura 8×8 dell'interno (salto improvviso = quella persona in dubbio). Il verde di chi parla non conta.
    Al primo fotogramma di ogni lettura si verifica che attorno al riquadro ci sia lo sfondo della chiamata.
  - Ritardo di sicurezza (acceso di serie): si mostra il fotogramma di 3 fotogrammi fa, già controllato.
  - Dubbio: ultima immagine giusta per 2 s, poi il segnaposto «non in chiamata». Una lettura iniziata prima
    dell'ultimo cambio non vale: se ne aspetta un'altra.
  - Webcam spenta: bordo interno del riquadro a tinta unita per 6 controlli di fila.
  - Avatar di chi esce: istantanea del riquadro con la webcam spenta (al massimo una al minuto per persona),
    salvata in `discord-avatar/<username>.png` nella cartella delle impostazioni del plugin.
- `src/discord_panel.cpp`: finestra in Strumenti › Prime Broadcaster › «Discord (amici in chiamata)»:
  stato, chi è in chiamata (Aggiungi alla scena), posti (persona, webcam/condivisione, stato, Proprietà),
  «Disponi in griglia», configurazioni salvate, ritardo di sicurezza. Impostazioni in `discord.json`.

## Da verificare nelle prove vere
- Discord in italiano (prefisso «Riquadro chiamata»); in inglese si prova «Call tile».
- Distanza dell'anello (4 px fuori dal riquadro) e soglie (lato cambiato se più di metà dei punti cambia di 40).
- Mouse sopra la chiamata di Discord: non deve fermare le fonti (un solo lato cambiato non conta).
- Riconoscimento della webcam spenta (stato nel pannello).
