# Discord: risultati della prova di fattibilità (16/12/2026)

Prove fatte da Kappa con ProvaDiscord (tools/discord-prova), chiamata vera con 6 persone e una condivisione dello schermo.

## Cosa funziona
- **Riquadri trovati dai pixel**: 7/7 e 6/6 in quasi tutti i fotogrammi, anche con l'avatar (webcam spenta).
- **Accessibilità di Discord (Windows UI Automation)**: la strada giusta. Senza mouse, per ogni riquadro Discord espone:
  - `«Riquadro chiamata, <username>»` con il **rettangolo esatto del riquadro** (es. 720×405) e lo **username Discord**
    (unico e stabile, non il nome visualizzato: es. «Lord Avenger» = `giov_52`, «Plaggio» = `iltergilunotto`).
  - Condivisione dello schermo: `«Riquadro chiamata, streaming, <username>»` (stesso rettangolo del riquadro).
  - Cerchio dell'avatar/webcam: elemento 80×81 col nome visualizzato.
  - Altro dentro il riquadro: «IN ONDA», «Opzioni», «Togli il silenziamento al microfono».
- Lettura completa dell'albero: circa 800 ms (826 elementi). Errori di persona: 0.

## Cosa non funziona
- I nomi scritti sotto i riquadri compaiono solo col mouse sopra: l'OCR non basta.
- La condivisione si vede solo dopo «Guarda in diretta» (passo manuale su Discord).

## Decisioni per la funzione vera nel plugin
- Identificazione per **username** dal nome dell'elemento «Riquadro chiamata, …» (risolve nomi uguali e cambi di nickname).
- Rettangolo del riquadro dall'accessibilità; i pixel solo come controllo.
- Rilettura dell'accessibilità quando la griglia cambia + ogni pochi secondi; inseguimento per i momenti intermedi.
- Una sola cattura della finestra (Windows Graphics Capture di OBS), una fonte per persona che ritaglia sulla scheda video.
- Webcam spenta: avatar di Discord, immagine scelta o niente. Nel dubbio segnaposto, mai la persona sbagliata.
