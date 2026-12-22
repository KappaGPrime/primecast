// Informativa sulla privacy di Prime Broadcaster (pagina pubblica /v1/privacy, richiesta dal Play Store)
// e pagina pubblica per chiedere la cancellazione dell'account (/v1/elimina-account).
// Va tenuta allineata a quello che app, plugin, cloud e VPS fanno davvero.
const SUPPORT_EMAIL = 'primebroadcaster.app@gmail.com';
const OWNER = 'Andrea D’Alcamo';
const UPDATED = '22 dicembre 2026';

const contact = `<a href="mailto:${SUPPORT_EMAIL}">${SUPPORT_EMAIL}</a>`;
const STYLE = `<style>
body{margin:0;background:#0b0b0f;color:#e9e9ef;font:16px/1.6 system-ui,-apple-system,Segoe UI,Roboto,sans-serif}
main{max-width:760px;margin:0 auto;padding:32px 20px 60px}
h1{font-size:28px;margin:0 0 4px;color:#ffc83d}h2{font-size:19px;margin:30px 0 8px;color:#fff}
p,li{color:#c9c9d6}small{color:#8a8d9a}a{color:#ffc83d}ul{padding-left:20px}
.box{background:#15151c;border:1px solid #26262f;border-radius:14px;padding:14px 18px;margin-top:16px}
</style>`;

export const PRIVACY_HTML = `<!doctype html>
<html lang="it"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Prime Broadcaster · Informativa sulla privacy</title>
${STYLE}
</head><body><main>
<h1>Informativa sulla privacy</h1>
<small>Prime Broadcaster (app per Android e plugin per OBS Studio) · aggiornata il ${UPDATED}</small>

<div class="box"><b>In breve:</b> raccogliamo solo quello che serve a far funzionare l’app. Niente pubblicità, niente profilazione, nessun dato venduto o ceduto. Video e audio delle tue dirette passano dai nostri server solo per arrivare a destinazione: non li registriamo e non li conserviamo. Puoi cancellare il tuo account e tutti i tuoi dati in qualsiasi momento, dall’app.</div>

<h2>Chi è il titolare</h2>
<p>Il titolare del trattamento è ${OWNER}, sviluppatore di Prime Broadcaster. Per qualsiasi richiesta sulla privacy scrivi a ${contact}.</p>

<h2>Quali dati usiamo e perché</h2>
<ul>
<li><b>Account.</b> Entri con Twitch, Kick o YouTube. Riceviamo l’ID dell’account, il nome utente, il nome visualizzato e l’immagine del profilo; con Twitch anche l’indirizzo email collegato. Con Kick e YouTube non riceviamo la tua email. Servono per riconoscerti e collegare tra loro telefono, PC e regia dello stesso account. I codici di accesso alle piattaforme restano sul tuo telefono e sul tuo PC; i codici temporanei usati durante l’accesso si cancellano appena usati, o comunque entro un giorno.</li>
<li><b>Dirette.</b> Quando vai in diretta dal telefono, video e audio vanno alla piattaforma (Twitch, Kick o YouTube) direttamente oppure, se usi la modalità IRL o il passaggio della diretta tra telefono e PC, attraverso il nostro server, che li riceve cifrati e li inoltra alla piattaforma senza registrarli. Per questo il server conserva l’indirizzo di trasmissione della piattaforma con la tua chiave di streaming e una chiave segreta della diretta IRL, associati al tuo account finché non lo cancelli.</li>
<li><b>Telefono e PC.</b> Mentre il telefono invia al PC salviamo un identificativo casuale del telefono, il suo nome, gli indirizzi sulla rete locale, la porta e una chiave temporanea, perché il plugin trovi il telefono; questi dati vengono sovrascritti a ogni invio. In modalità «Diretto», se telefono e PC non sono sulla stessa rete, video e audio passano dal nostro ponte cifrati dall’inizio alla fine (AES‑GCM, chiave nuova a ogni invio): il ponte non può leggerli. In modalità «IRL» passano dal nostro server cifrati e da lì vanno a OBS; non vengono registrati.</li>
<li><b>Regia.</b> Nomi di scene e fonti, stato di OBS, anteprima, chat, attività del canale, titolo del brano in riproduzione e l’audio dell’interfono passano dal nostro server in tempo reale e non vengono conservati. Conserviamo la disposizione della regia che scegli e l’elenco delle persone a cui dai accesso alla tua regia (il loro nome utente e i permessi).</li>
<li><b>File e servizi collegati.</b> I file che carichi (per esempio immagini e video delle scene) restano nel tuo spazio finché non li cancelli. Se colleghi Google Drive, YouTube, Dropbox o StreamElements, conserviamo sul server il codice che serve a rinnovare l’accesso, associato al tuo account, finché non scolleghi il servizio o cancelli l’account.</li>
<li><b>Segnalazioni dei problemi.</b> Se l’app o il plugin si chiudono per errore, o se un passaggio della diretta non riesce, ci arriva una segnalazione con il dettaglio tecnico, l’ora dei passaggi, la versione, il modello del telefono e la versione di Android; per il plugin anche il registro di OBS, che può contenere percorsi dei file del tuo PC. Servono solo a correggere i problemi.</li>
<li><b>Dati d’uso tecnici.</b> Registriamo i giorni in cui un account usa l’app o il plugin, la durata e la quantità di dati dei collegamenti alla regia e al ponte, e se sei in diretta in quel momento. Sul server delle dirette restano registri tecnici dei collegamenti (orari e indirizzi IP), senza le chiavi. Servono a far funzionare il servizio, a capire quanto è usato e a prevenire abusi.</li>
<li><b>Posizione (facoltativo).</b> Solo se metti in una scena il widget della velocità, l’app usa il GPS del telefono per calcolarla. La posizione resta sul telefono e non arriva mai a noi: nella diretta compare solo il numero dei km/h.</li>
<li><b>Assistente per OBS (facoltativo).</b> Usa la tua chiave di Anthropic, salvata solo sul tuo PC: domande e informazioni sulle impostazioni di OBS vanno direttamente da te ad Anthropic.</li>
</ul>
<p>Basi giuridiche: l’esecuzione del servizio che chiedi (art. 6.1.b GDPR) per account, dirette, regia, file e collegamenti; il nostro legittimo interesse (art. 6.1.f) per segnalazioni dei problemi, dati d’uso tecnici e sicurezza.</p>

<h2>YouTube e Google</h2>
<p>Se entri con YouTube o colleghi Google Drive o YouTube, l’app usa i servizi API di YouTube e di Google. Usandoli accetti i <a href="https://www.youtube.com/t/terms">Termini di servizio di YouTube</a>; i dati sono trattati anche secondo le <a href="https://policies.google.com/privacy">Norme sulla privacy di Google</a>. Puoi togliere l’accesso in qualsiasi momento dalle <a href="https://myaccount.google.com/permissions">impostazioni di sicurezza del tuo account Google</a>. L’uso e il trasferimento delle informazioni ricevute dalle API di Google rispettano le <a href="https://developers.google.com/terms/api-services-user-data-policy">Norme relative ai dati utente dei servizi API di Google</a>, compresi i requisiti di uso limitato.</p>

<h2>Permessi del telefono</h2>
<ul>
<li><b>Fotocamera e microfono:</b> solo quando scegli di andare in diretta o di inviarli al PC.</li>
<li><b>Registrazione dello schermo:</b> solo quando scegli di condividere lo schermo o i suoni degli avvisi; Android lo chiede ogni volta.</li>
<li><b>Rete locale e Wi‑Fi:</b> per farsi trovare dal PC e usare Wi‑Fi e dati insieme.</li>
<li><b>Notifiche e servizio in primo piano:</b> per continuare la diretta o l’invio a schermo spento e mostrarti che sono attivi.</li>
</ul>

<h2>Con chi condividiamo i dati</h2>
<p>Con nessuno a scopo commerciale. Ci aiutano a far funzionare il servizio questi fornitori, che trattano i dati per nostro conto: Supabase (account e dati di collegamento), Cloudflare (server, ponte e spazio file), GameHosting (server delle dirette IRL e dei passaggi). Le piattaforme che scegli tu (Twitch, Kick, YouTube/Google) e i servizi che colleghi (Google Drive, Dropbox, StreamElements, Anthropic) ricevono i dati necessari secondo le loro informative. Alcuni fornitori possono trattare i dati anche fuori dall’Unione Europea, con le garanzie previste dal GDPR (clausole contrattuali standard).</p>

<h2>Per quanto tempo</h2>
<ul>
<li>Account, file, chiavi e collegamenti: finché usi l’app o finché non cancelli l’account.</li>
<li>Dati di collegamento del telefono: sovrascritti a ogni invio.</li>
<li>Segnalazioni dei problemi e durata dei collegamenti: 90 giorni.</li>
<li>Giorni di utilizzo: 60 giorni. Registri tecnici del server delle dirette: 14 giorni.</li>
<li>Video, audio, chat e anteprime: non vengono conservati.</li>
</ul>

<h2>Cancellare l’account</h2>
<p>Nell’app tocca il nome del tuo account in alto nella Home e scegli «Elimina account»: cancelliamo subito l’account e tutti i dati collegati (file, chiavi, collegamenti, regia, segnalazioni e dati d’uso). Puoi farlo anche senza l’app: vedi <a href="/v1/elimina-account">come eliminare l’account</a>.</p>

<h2>I tuoi diritti</h2>
<p>Puoi chiedere in qualsiasi momento di accedere ai tuoi dati, correggerli, cancellarli, limitarne l’uso, riceverli in un formato leggibile o opporti al trattamento: scrivi a ${contact} e rispondiamo entro 30 giorni. Puoi anche proporre reclamo al <a href="https://www.garanteprivacy.it">Garante per la protezione dei dati personali</a>.</p>

<h2>Minori</h2>
<p>L’app non è pensata per chi ha meno di 14 anni. Le piattaforme di streaming hanno i loro limiti di età, che valgono anche qui.</p>

<h2>Sicurezza</h2>
<p>Tutte le comunicazioni sono cifrate (HTTPS/WSS; SRT con chiave per le dirette IRL; AES‑GCM tra telefono e PC). I dati di ogni account sono accessibili solo a quell’account; le chiavi di streaming non compaiono nei registri.</p>

<h2>Modifiche</h2>
<p>Se questa informativa cambia, la data in alto viene aggiornata e, per le modifiche importanti, lo segnaliamo nell’app.</p>
</main></body></html>`;

export const DELETE_HTML = `<!doctype html>
<html lang="it"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Prime Broadcaster · Eliminare l’account</title>
${STYLE}
</head><body><main>
<h1>Eliminare l’account</h1>
<small>Prime Broadcaster · sviluppatore: ${OWNER}</small>

<h2>Dall’app (subito)</h2>
<ol>
<li>Apri Prime Broadcaster.</li>
<li>Nella Home tocca il nome del tuo account in alto.</li>
<li>Scegli «Elimina account» e conferma.</li>
</ol>
<p>L’account e tutti i dati vengono cancellati subito.</p>

<h2>Senza l’app</h2>
<p>Scrivi a ${contact} dall’indirizzo collegato al tuo account, oppure indicando il nome del tuo canale (Twitch, Kick o YouTube), con oggetto «Elimina account». Verifichiamo che l’account sia tuo e lo cancelliamo entro 30 giorni.</p>

<h2>Cosa viene cancellato</h2>
<ul>
<li>L’account e i dati del profilo.</li>
<li>I file caricati, le chiavi di streaming e della diretta IRL, i collegamenti a Google Drive, YouTube, Dropbox e StreamElements.</li>
<li>La regia (disposizione e persone a cui avevi dato accesso), i telefoni collegati.</li>
<li>Le segnalazioni dei problemi e i dati d’uso collegati all’account.</li>
</ul>
<h2>Cosa resta</h2>
<p>Niente di collegato a te. Solo i registri tecnici del server delle dirette (senza chiavi) si cancellano da soli entro 14 giorni. I dati che hai sulle piattaforme (Twitch, Kick, YouTube) e sui servizi collegati restano lì: per quelli valgono le loro impostazioni.</p>
</main></body></html>`;
