// Informativa sulla privacy di Prime Broadcaster (pagina pubblica /v1/privacy, richiesta dal Play Store)
// e pagina pubblica per chiedere la cancellazione dell'account (/v1/elimina-account).
// Va tenuta allineata a quello che app, plugin, cloud e VPS fanno davvero.
const SUPPORT_EMAIL = 'primebroadcaster.app@gmail.com';
const OWNER = 'Andrea D’Alcamo';
const UPDATED = '27 dicembre 2026';

const contact = `<a href="mailto:${SUPPORT_EMAIL}">${SUPPORT_EMAIL}</a>`;
const STYLE = `<style>
body{margin:0;background:#0b0b0f;color:#e9e9ef;font:16px/1.6 system-ui,-apple-system,Segoe UI,Roboto,sans-serif}
main{max-width:760px;margin:0 auto;padding:32px 20px 60px}
h1{font-size:28px;margin:0 0 4px;color:#ffc83d}h2{font-size:19px;margin:30px 0 8px;color:#fff}
p,li{color:#c9c9d6}small{color:#8a8d9a}a{color:#ffc83d}ul{padding-left:20px}
.box{background:#15151c;border:1px solid #26262f;border-radius:14px;padding:14px 18px;margin-top:16px}
</style>`;

// Pagina iniziale (/): la chiede Google per l'accesso con YouTube e Drive (cos'è l'app e perché servono i dati)
export const HOME_HTML = `<!doctype html>
<html lang="it"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Prime Broadcaster</title>
<meta name="description" content="App per Android e plugin per OBS Studio per chi fa dirette su Twitch, Kick e YouTube.">
${STYLE}
</head><body><main>
<h1>Prime Broadcaster</h1>
<small>App per Android e plugin per OBS Studio · in fase di test</small>

<p>Prime Broadcaster aiuta chi fa dirette su Twitch, Kick e YouTube: si va in diretta dal telefono, si comanda OBS a distanza e si tengono insieme chat, attività del canale e donazioni.</p>

<h2>Cosa fa</h2>
<ul>
<li><b>Diretta dal telefono</b> con fotocamera o schermo, chat e avvisi.</li>
<li><b>Regia:</b> cambi scene, fonti e audio di OBS dal telefono o dal browser, anche con le persone che scegli tu.</li>
<li><b>Telefono e PC insieme:</b> usi la fotocamera del telefono in OBS e passi la diretta dall’uno all’altro.</li>
<li><b>Chat e attività</b> del canale in un pannello dentro OBS.</li>
<li><b>Copia delle scene e registrazioni</b> sul tuo spazio cloud, se lo colleghi.</li>
</ul>

<h2>Perché chiediamo l’accesso a Google</h2>
<p>Solo se scegli tu di entrare con YouTube o di collegare Google Drive o YouTube:</p>
<ul>
<li><b>YouTube:</b> per creare e gestire la tua diretta, leggere e scrivere nella sua chat e, se lo chiedi, caricare le tue registrazioni sul tuo canale.</li>
<li><b>Google Drive:</b> per salvare scene e registrazioni nel tuo Drive. Vediamo solo i file creati da Prime Broadcaster, non gli altri.</li>
</ul>
<p>Non vendiamo i dati e non li usiamo per la pubblicità. Puoi togliere l’accesso quando vuoi dal tuo <a href="https://myaccount.google.com/permissions">account Google</a>.</p>

<div class="box"><a href="/v1/privacy">Informativa sulla privacy</a> · <a href="/v1/termini">Termini di servizio</a> · <a href="/v1/elimina-account">Eliminare l’account</a><br>Assistenza: ${contact}</div>

<h2 lang="en">In English</h2>
<p lang="en">Prime Broadcaster is an Android app and an OBS Studio plugin for people who stream on Twitch, Kick and YouTube. It lets you go live from your phone, control OBS remotely, and see chat and channel activity in one place.</p>
<p lang="en">Google access is optional. With your permission we use YouTube to create and manage your live broadcast, read and write its chat, and upload your recordings when you ask. We use Google Drive only to store the scenes and recordings created by Prime Broadcaster; we cannot see your other files. We do not sell data or use it for advertising.</p>
</main></body></html>`;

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
<li><b>File e servizi collegati.</b> I file che carichi (per esempio immagini e video delle scene) restano nel tuo spazio finché non li cancelli. Se colleghi Google Drive, YouTube, Dropbox, StreamElements o Streamlabs dal plugin, conserviamo sul server il codice che serve a rinnovare l’accesso, associato al tuo account, finché non scolleghi il servizio o cancelli l’account. Il server e la chiave di TikTok, se li usi nel plugin, restano sul tuo PC solo per la durata della live: non li riceviamo e non vengono salvati. L’elenco delle ultime donazioni di Streamlabs passa dal nostro server per arrivare al plugin e non viene conservato.</li>
<li><b>Segnalazioni dei problemi.</b> Se l’app o il plugin si chiudono per errore, o se un passaggio della diretta non riesce, ci arriva una segnalazione con il dettaglio tecnico, l’ora dei passaggi, la versione, il modello del telefono e la versione di Android; per il plugin anche il registro di OBS, che può contenere percorsi dei file del tuo PC. Servono solo a correggere i problemi.</li>
<li><b>Dati d’uso tecnici.</b> Registriamo i giorni in cui un account usa l’app o il plugin, la durata e la quantità di dati dei collegamenti alla regia e al ponte, e se sei in diretta in quel momento. Sul server delle dirette restano registri tecnici dei collegamenti (orari e indirizzi IP), senza le chiavi. Servono a far funzionare il servizio, a capire quanto è usato e a prevenire abusi.</li>
<li><b>Alert dalla cassa (facoltativo).</b> I testi degli avvisi (nome, cifra, messaggio di chi dona) vengono letti a voce dal telefono con le voci installate sul telefono. Il codice di Streamlabs, se lo colleghi dal telefono, resta solo sul telefono. I video di YouTube mandati con le donazioni si vedono tramite il lettore ufficiale di YouTube, che segue le regole di Google.</li>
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
<p>Con nessuno a scopo commerciale. Ci aiutano a far funzionare il servizio questi fornitori, che trattano i dati per nostro conto: Supabase (account e dati di collegamento), Cloudflare (server, ponte e spazio file), Servereasy S.r.l., con il marchio GameHosting (server delle dirette IRL e dei passaggi). Le piattaforme che scegli tu (Twitch, Kick, YouTube/Google) e i servizi che colleghi (Google Drive, Dropbox, StreamElements, Streamlabs, Anthropic) ricevono i dati necessari secondo le loro informative. Alcuni fornitori possono trattare i dati anche fuori dall’Unione Europea, con le garanzie previste dal GDPR (clausole contrattuali standard).</p>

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
<p>L’app è pensata per chi ha almeno 18 anni e non è rivolta ai minori. Se scopriamo che un account è di un minore senza il consenso di chi ne ha la responsabilità, lo cancelliamo. Le piattaforme di streaming hanno i loro limiti di età, che valgono anche qui.</p>

<h2>Sicurezza</h2>
<p>Tutte le comunicazioni sono cifrate (HTTPS/WSS; SRT con chiave per le dirette IRL; AES‑GCM tra telefono e PC). I dati di ogni account sono accessibili solo a quell’account; le chiavi di streaming non compaiono nei registri.</p>

<h2>Violazioni dei dati</h2>
<p>Se dovesse succedere un incidente che mette a rischio i tuoi dati, lo segnaliamo al Garante entro 72 ore come prevede il GDPR e, se il rischio è alto, avvisiamo anche te.</p>

<h2>Termini di servizio</h2>
<p>L’uso dell’app e del plugin segue anche i <a href="/v1/termini">Termini di servizio</a>.</p>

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
<li>I file caricati, le chiavi di streaming e della diretta IRL, i collegamenti a Google Drive, YouTube, Dropbox, StreamElements e Streamlabs.</li>
<li>La regia (disposizione e persone a cui avevi dato accesso), i telefoni collegati.</li>
<li>Le segnalazioni dei problemi e i dati d’uso collegati all’account.</li>
</ul>
<h2>Cosa resta</h2>
<p>Niente di collegato a te. Solo i registri tecnici del server delle dirette (senza chiavi) si cancellano da soli entro 14 giorni. I dati che hai sulle piattaforme (Twitch, Kick, YouTube) e sui servizi collegati restano lì: per quelli valgono le loro impostazioni.</p>
</main></body></html>`;


// Termini di servizio (pagina pubblica /v1/termini): regole d'uso, responsabilità, servizi di terzi.
export const TERMS_HTML = `<!doctype html>
<html lang="it"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Prime Broadcaster · Termini di servizio</title>
${STYLE}
</head><body><main>
<h1>Termini di servizio</h1>
<small>Prime Broadcaster (app per Android e plugin per OBS Studio) · aggiornati il ${UPDATED}</small>

<div class="box"><b>In breve:</b> l’app è gratuita e la usi così com’è. Quello che trasmetti è sotto la tua responsabilità e deve rispettare le leggi e le regole delle piattaforme. Non usare il servizio per fare danni. Puoi smettere di usarlo e cancellare l’account quando vuoi.</div>

<h2>Chi offre il servizio</h2>
<p>Prime Broadcaster è sviluppato e offerto da ${OWNER}, persona fisica. Contatto: ${contact}. Usando l’app o il plugin accetti questi termini e l’<a href="/v1/privacy">Informativa sulla privacy</a>.</p>

<h2>Chi può usarlo</h2>
<p>Devi avere almeno 18 anni e un account valido di una piattaforma supportata (Twitch, Kick o YouTube), oppure usare la prova senza account.</p>

<h2>Il servizio</h2>
<p>Il servizio è gratuito. Permette di andare in diretta dal telefono, inviare video e audio a OBS, gestire la regia, la chat e gli avvisi, e funzioni collegate. Possiamo migliorare, cambiare o togliere funzioni, e sospendere temporaneamente il servizio per manutenzione o problemi tecnici. Se smettiamo di offrire il servizio, lo comunichiamo con un preavviso ragionevole.</p>

<h2>Cosa trasmetti</h2>
<p>Sei l’unico responsabile di quello che trasmetti, scrivi e carichi (video, audio, musica, immagini, testi). Devi avere i diritti per farlo e rispettare la legge e le regole delle piattaforme che usi, comprese quelle sul diritto d’autore. Le eventuali sanzioni delle piattaforme (avvertimenti, blocchi, ban) dipendono dai loro regolamenti e da quello che trasmetti.</p>

<h2>Cosa non si può fare</h2>
<ul>
<li>Usare il servizio per attività illegali, per trasmettere contenuti illeciti o per danneggiare altre persone.</li>
<li>Sovraccaricare, attaccare o provare a entrare senza permesso nei nostri server o negli account di altri.</li>
<li>Copiare, modificare, rivendere o distribuire l’app o il servizio, o ricavarne il codice, salvo quanto permesso dalla legge e dalle licenze open source dei singoli componenti.</li>
<li>Usare la regia, l’interfono o l’accesso dato da un altro streamer oltre i permessi che ti ha dato.</li>
</ul>
<p>Se questi termini non vengono rispettati possiamo sospendere o chiudere l’account, avvisandoti quando è possibile.</p>

<h2>Servizi di terzi</h2>
<p>L’app si collega a servizi di altri (Twitch, Kick, YouTube e Google, StreamElements, Streamlabs, Google Drive, Dropbox, Anthropic). Ognuno ha i suoi termini, che accetti quando li colleghi: per esempio usando le funzioni di YouTube accetti i <a href="https://www.youtube.com/t/terms">Termini di servizio di YouTube</a>. Non siamo responsabili di come funzionano questi servizi, dei loro cambiamenti o delle loro interruzioni.</p>

<h2>Responsabilità</h2>
<p>Il servizio è offerto gratis e «così com’è». Facciamo il possibile perché funzioni bene, ma le dirette dipendono anche dalla rete, dai dispositivi e dalle piattaforme: non possiamo garantire che non ci siano mai interruzioni, cali di qualità, errori o perdita di file. Tieni sempre una copia dei file importanti. Nei limiti consentiti dalla legge non rispondiamo di danni indiretti, come mancati guadagni o donazioni perse per un’interruzione. Questo non limita la nostra responsabilità nei casi in cui la legge non permette di limitarla (dolo, colpa grave, danni alla persona) né i diritti che la legge riconosce ai consumatori.</p>

<h2>Proprietà</h2>
<p>Il nome Prime Broadcaster, il logo, l’app e il codice dell’app e dei server appartengono a ${OWNER}. Il plugin per OBS è distribuito con licenza GNU GPL versione 2, come richiesto da OBS Studio. I componenti open source usati sono elencati nell’app, alla voce «Licenze open source». OBS Studio, Twitch, YouTube, Kick, StreamElements e Streamlabs sono marchi dei rispettivi proprietari: Prime Broadcaster non è affiliato a loro né approvato da loro.</p>

<h2>Cancellare l’account</h2>
<p>Puoi smettere di usare il servizio e cancellare l’account in qualsiasi momento: vedi <a href="/v1/elimina-account">come eliminare l’account</a>.</p>

<h2>Modifiche ai termini</h2>
<p>Se questi termini cambiano, la data in alto viene aggiornata e, per le modifiche importanti, lo segnaliamo nell’app prima che valgano.</p>

<h2>Legge applicabile</h2>
<p>Valgono la legge italiana e le norme a tutela dei consumatori. Per qualsiasi problema scrivici prima a ${contact}: cerchiamo sempre di risolverlo insieme. Se sei un consumatore, resta competente il giudice del luogo in cui risiedi.</p>
</main></body></html>`;
