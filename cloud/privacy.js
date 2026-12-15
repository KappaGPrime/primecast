// Informativa sulla privacy di Prime Broadcaster (pagina pubblica /v1/privacy, richiesta dal Play Store).
// Quando c'è la mail di assistenza definitiva, cambiare SUPPORT_EMAIL qui sotto.
const SUPPORT_EMAIL = 'primebroadcaster.app@gmail.com';
const UPDATED = '16 dicembre 2026';

const contact = SUPPORT_EMAIL
	? `<a href="mailto:${SUPPORT_EMAIL}">${SUPPORT_EMAIL}</a>`
	: 'l’indirizzo di assistenza indicato nella scheda dell’app su Google Play';

export const PRIVACY_HTML = `<!doctype html>
<html lang="it"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Prime Broadcaster · Informativa sulla privacy</title>
<style>
body{margin:0;background:#0b0b0f;color:#e9e9ef;font:16px/1.6 system-ui,-apple-system,Segoe UI,Roboto,sans-serif}
main{max-width:760px;margin:0 auto;padding:32px 20px 60px}
h1{font-size:28px;margin:0 0 4px;color:#ffc83d}h2{font-size:19px;margin:30px 0 8px;color:#fff}
p,li{color:#c9c9d6}small{color:#8a8d9a}a{color:#ffc83d}ul{padding-left:20px}
.box{background:#15151c;border:1px solid #26262f;border-radius:14px;padding:14px 18px;margin-top:16px}
</style></head><body><main>
<h1>Informativa sulla privacy</h1>
<small>Prime Broadcaster (app per Android e plugin per OBS) · aggiornata il ${UPDATED}</small>

<div class="box"><p><b>In breve:</b> raccogliamo solo quello che serve a far funzionare l’app. Niente pubblicità, niente profilazione, nessun dato venduto o ceduto. Video e audio che mandi dal telefono al PC non vengono registrati da noi.</p></div>

<h2>Chi è il titolare</h2>
<p>Il titolare del trattamento è lo sviluppatore di Prime Broadcaster. Per qualsiasi richiesta sulla privacy scrivi a ${contact}.</p>

<h2>Quali dati usiamo e perché</h2>
<ul>
<li><b>Account:</b> per entrare usi il tuo account Twitch. Riceviamo da Twitch l’ID dell’account, il nome utente, l’immagine del profilo e l’indirizzo email collegato. Servono per riconoscerti e collegare tra loro telefono e PC dello stesso account.</li>
<li><b>Collegamento telefono‑PC:</b> mentre il telefono invia al PC, salviamo un identificativo casuale del telefono, il suo nome, gli indirizzi sulla rete locale, la porta e una chiave temporanea. Servono solo perché il plugin trovi il telefono; la chiave cambia a ogni invio.</li>
<li><b>Video e audio:</b> vanno direttamente dal telefono al tuo PC sulla rete di casa oppure, se non siete sulla stessa rete, attraverso il nostro ponte via internet. In entrambi i casi sono cifrati dall’inizio alla fine: il ponte li passa senza poterli leggere e non li conserva. Le dirette fatte dal telefono vanno direttamente a Twitch.</li>
<li><b>Regia dal telefono:</b> nomi di scene e fonti, stato di OBS, chat e attività del canale passano dal nostro server al telefono in tempo reale. Non li conserviamo: resta in memoria solo l’ultimo stato finché OBS è collegato.</li>
<li><b>File nello spazio di Prime Broadcaster:</b> i file che carichi tu (per esempio immagini delle scene) restano salvati nel tuo spazio finché non li cancelli.</li>
<li><b>Collegamenti facoltativi:</b> se li attivi, Google (Drive e YouTube, per i VOD) e StreamElements. Il nostro server scambia solo i codici di accesso; i permessi di Google restano sul tuo PC, il collegamento a StreamElements resta associato al tuo account finché non lo togli.</li>
<li><b>Segnalazioni dei problemi:</b> se l’app o il plugin si chiudono per errore, ci arriva una segnalazione con il dettaglio tecnico dell’errore, la versione, il modello del telefono e la versione di Android (per il plugin, il registro di OBS). Servono solo a correggere i problemi e si cancellano dopo 90 giorni.</li>
<li><b>Assistente per OBS (facoltativo):</b> usa la tua chiave di Anthropic, salvata solo sul tuo PC. Le domande e le informazioni sulle impostazioni di OBS vanno direttamente da te ad Anthropic.</li>
</ul>

<h2>Permessi del telefono</h2>
<ul>
<li><b>Fotocamera e microfono:</b> solo quando scegli di inviarli al PC o di andare in diretta.</li>
<li><b>Registrazione dello schermo:</b> solo quando scegli di condividere lo schermo; Android lo chiede ogni volta.</li>
<li><b>Rete locale e Wi‑Fi:</b> per farsi trovare dal PC.</li>
<li><b>Notifiche e servizio in primo piano:</b> per continuare a inviare a schermo spento e mostrarti che l’invio è attivo.</li>
</ul>

<h2>Con chi condividiamo i dati</h2>
<p>Con nessuno a scopo commerciale. Usiamo questi fornitori per far funzionare il servizio: <b>Supabase</b> (account e dati di collegamento), <b>Cloudflare</b> (server, ponte via internet, spazio file), <b>Twitch</b> (accesso e dirette) e, solo se li attivi, <b>Google</b>, <b>StreamElements</b> e <b>Anthropic</b>. Alcuni di questi fornitori possono trattare i dati anche fuori dall’Unione Europea, con le garanzie previste dal GDPR.</p>

<h2>Per quanto tempo</h2>
<p>Dati dell’account e file: finché usi l’app o finché non chiedi di cancellarli. Dati di collegamento del telefono: vengono sovrascritti a ogni invio. Segnalazioni dei problemi: 90 giorni.</p>

<h2>I tuoi diritti</h2>
<p>Puoi chiedere in qualsiasi momento di vedere, correggere o cancellare i tuoi dati, compresa la cancellazione completa dell’account: scrivi a ${contact} e lo facciamo entro 30 giorni. Puoi anche rivolgerti al Garante per la protezione dei dati personali.</p>

<h2>Minori</h2>
<p>Per usare l’app serve un account Twitch; non è pensata per chi ha meno di 14 anni.</p>

<h2>Sicurezza</h2>
<p>Tutte le comunicazioni sono cifrate (HTTPS/WSS e, tra telefono e PC, cifratura AES‑GCM con chiave che cambia a ogni invio). L’accesso ai dati di ogni account è riservato a quell’account.</p>

<h2>Modifiche</h2>
<p>Se questa informativa cambia, la data in alto viene aggiornata e, per le modifiche importanti, lo segnaliamo nell’app.</p>
</main></body></html>`;
