// Chat Sopra - chat di Twitch trasparente, sempre sopra a tutto, che lascia passare i clic.
const { app, BrowserWindow, Tray, Menu, ipcMain, screen, globalShortcut, nativeImage } = require('electron');
const path = require('path');
const fs = require('fs');
const tmi = require('tmi.js');
const finestre = require('./finestre');

if (!app.requestSingleInstanceLock()) { app.quit(); }

const FILE_IMPOSTAZIONI = () => path.join(app.getPath('userData'), 'impostazioni.json');
const PREDEFINITE = {
  canali: [],
  bounds: null,
  bloccata: true,
  visibile: true,
  dimensioneTesto: 18,
  sfondo: 0,              // 0 = solo scritte, fino a 90 = riquadro scuro
  scomparsa: 0,           // secondi; 0 = i messaggi restano
  nascondiDaCondivisione: true,
  avvioConWindows: false,
  soloSuDiscord: true,     // la chat compare solo quando Discord è la finestra in primo piano, dentro Discord
  offset: { destra: 24, alto: 70 },
};
let imp = { ...PREDEFINITE };

function caricaImpostazioni() {
  try { imp = { ...PREDEFINITE, ...JSON.parse(fs.readFileSync(FILE_IMPOSTAZIONI(), 'utf8')) }; }
  catch { imp = { ...PREDEFINITE }; }
}
function salvaImpostazioni() {
  try { fs.writeFileSync(FILE_IMPOSTAZIONI(), JSON.stringify(imp, null, 2)); } catch (e) { console.error(e); }
}

let finestraChat = null;
let finestraImpostazioni = null;
let tray = null;
let twitch = null;
const stanze = {}; // canale -> room-id

// ---------- Finestra della chat ----------
function creaFinestraChat() {
  const area = screen.getPrimaryDisplay().workArea;
  const b = imp.bounds || { width: 400, height: Math.min(650, area.height - 60), x: area.x + area.width - 420, y: area.y + 40 };
  finestraChat = new BrowserWindow({
    ...b,
    transparent: true,
    frame: false,
    resizable: false,
    hasShadow: false,
    skipTaskbar: true,
    alwaysOnTop: true,
    focusable: false,
    show: false,
    backgroundColor: '#00000000',
    webPreferences: { preload: path.join(__dirname, 'preload.js'), contextIsolation: true, nodeIntegration: false, backgroundThrottling: false },
  });
  finestraChat.setAlwaysOnTop(true, 'screen-saver');
  finestraChat.setVisibleOnAllWorkspaces(true, { visibleOnFullScreen: true });
  finestraChat.setContentProtection(!!imp.nascondiDaCondivisione);
  finestraChat.loadFile(path.join(__dirname, 'overlay.html'));
  finestraChat.once('ready-to-show', () => {
    applicaBlocco();
    if (imp.visibile && !modoDiscord()) finestraChat.showInactive();
    inviaStile();
  });
  finestraChat.on('moved', salvaPosizione);
  finestraChat.on('resized', salvaPosizione);
  // Fuori da Discord la tengo sopra a tutto (alcuni giochi a schermo intero la coprono)
  setInterval(() => {
    if (finestraChat && !finestraChat.isDestroyed() && finestraChat.isVisible() && !modoDiscord()) finestraChat.setAlwaysOnTop(true, 'screen-saver');
  }, 3000);
}

// Salva dove l'hai messa. Dentro Discord ricorda l'angolo più vicino (es. "in basso a destra, a 20 pixel"),
// così resta nello stesso punto anche se ingrandisci, rimpicciolisci o sposti Discord.
let spostataDaMe = false;
function salvaPosizione() {
  if (!finestraChat || finestraChat.isDestroyed()) return;
  if (spostataDaMe) { spostataDaMe = false; return; }
  const b = finestraChat.getBounds();
  if (modoDiscord()) {
    if (imp.bloccata || !ultimaDiscord) return;
    const r = ultimaDiscord;
    const sx = b.x - r.x, dx = (r.x + r.width) - (b.x + b.width);
    const su = b.y - r.y, giu = (r.y + r.height) - (b.y + b.height);
    imp.ancora = {
      x: sx <= dx ? 'sinistra' : 'destra', dx: Math.max(0, Math.min(sx, dx)),
      y: su <= giu ? 'alto' : 'basso', dy: Math.max(0, Math.min(su, giu)),
    };
    imp.bounds = { ...(imp.bounds || b), width: b.width, height: b.height };
  } else {
    imp.bounds = b;
  }
  salvaImpostazioni();
}

// ---------- Modalità "solo sopra Discord" ----------
function modoDiscord() { return !!imp.soloSuDiscord && finestre.disponibile(); }
let ultimaDiscord = null;     // rettangolo di Discord (in pixel di Electron)
let hwndDiscord = 0;          // la finestra di Discord a cui è attaccata la chat
function hwndChat() {
  const b = finestraChat.getNativeWindowHandle();
  return b.length >= 8 ? Number(b.readBigUInt64LE(0)) : b.readUInt32LE(0);
}
function staccaDaDiscord() {
  if (hwndDiscord && finestraChat && !finestraChat.isDestroyed()) { try { finestre.attacca(hwndChat(), 0); } catch {} }
  hwndDiscord = 0;
}
function seguiDiscord() {
  if (!finestraChat || finestraChat.isDestroyed() || !modoDiscord()) return;
  if (!imp.visibile) { if (finestraChat.isVisible()) finestraChat.hide(); return; }
  try {
    // Quando usi Discord, la chat si attacca a quella finestra
    const f = finestre.finestraInPrimoPiano();
    if (f && f.pid !== process.pid && finestre.eDiscord(f.exe) && f.rect && f.rect.width > 300 && f.rect.height > 200 && f.hwnd !== hwndDiscord) {
      finestraChat.setAlwaysOnTop(false);
      finestre.attacca(hwndChat(), f.hwnd);
      hwndDiscord = f.hwnd;
    }
    const st = hwndDiscord ? finestre.stato(hwndDiscord) : null;
    if (!st || !st.visibile || st.ridotta || !st.rect) {
      if (!st) hwndDiscord = 0;
      if (finestraChat.isVisible() && imp.bloccata) finestraChat.hide();
      return;
    }
    if (f && f.pid === process.pid) return; // la stai spostando tu: non la tocco
    const r = screen.screenToDipRect(null, st.rect);
    ultimaDiscord = r;
    const a = imp.ancora || { x: 'destra', dx: 24, y: 'alto', dy: 70 };
    const salvati = imp.bounds || { width: 400, height: 600 };
    const w = Math.max(200, Math.min(salvati.width, r.width - 10));
    const h = Math.max(120, Math.min(salvati.height, r.height - 10));
    let x = a.x === 'sinistra' ? r.x + a.dx : r.x + r.width - w - a.dx;
    let y = a.y === 'alto' ? r.y + a.dy : r.y + r.height - h - a.dy;
    x = Math.round(Math.max(r.x, Math.min(x, r.x + r.width - w)));
    y = Math.round(Math.max(r.y, Math.min(y, r.y + r.height - h)));
    const b = finestraChat.getBounds();
    if (b.x !== x || b.y !== y || b.width !== w || b.height !== h) { spostataDaMe = true; finestraChat.setBounds({ x, y, width: w, height: h }); }
    if (!finestraChat.isVisible()) finestraChat.showInactive();
  } catch (e) { /* se Windows non risponde, riprovo al giro dopo */ }
}

function applicaBlocco() {
  if (!finestraChat) return;
  if (imp.bloccata) {
    finestraChat.setIgnoreMouseEvents(true, { forward: true });
    finestraChat.setFocusable(false);
  } else {
    finestraChat.setIgnoreMouseEvents(false);
    finestraChat.setFocusable(true);
    if (imp.visibile && !finestraChat.isVisible()) finestraChat.showInactive(); // per poterla spostare
  }
  finestraChat.webContents.send('blocco', imp.bloccata);
  aggiornaMenu();
}

function inviaStile() {
  if (finestraChat && !finestraChat.isDestroyed()) {
    finestraChat.webContents.send('stile', {
      dimensioneTesto: imp.dimensioneTesto, sfondo: imp.sfondo, scomparsa: imp.scomparsa,
      piuCanali: imp.canali.length > 1,
    });
  }
}

function alternaBlocco() { imp.bloccata = !imp.bloccata; salvaImpostazioni(); applicaBlocco(); }
function alternaVisibile() {
  imp.visibile = !imp.visibile; salvaImpostazioni();
  if (!imp.visibile) finestraChat.hide();
  else if (!modoDiscord()) finestraChat.showInactive();
  aggiornaMenu();
}

// ---------- Finestra delle impostazioni ----------
function apriImpostazioni() {
  if (finestraImpostazioni && !finestraImpostazioni.isDestroyed()) { finestraImpostazioni.show(); finestraImpostazioni.focus(); return; }
  finestraImpostazioni = new BrowserWindow({
    width: 470, height: 760, resizable: false, title: 'Chat Sopra - Impostazioni',
    autoHideMenuBar: true, backgroundColor: '#18181b',
    icon: iconaApp(),
    webPreferences: { preload: path.join(__dirname, 'preload.js'), contextIsolation: true, nodeIntegration: false },
  });
  finestraImpostazioni.setMenu(null);
  finestraImpostazioni.loadFile(path.join(__dirname, 'impostazioni.html'));
}

// ---------- Icona vicino all'orologio ----------
function iconaApp() {
  return nativeImage.createFromPath(path.join(__dirname, 'icona.png'));
}

function aggiornaMenu() {
  if (!tray) return;
  const menu = Menu.buildFromTemplate([
    { label: imp.bloccata ? 'Sblocca la chat (per spostarla)' : 'Blocca la chat (i clic passano sotto)', click: alternaBlocco },
    { label: imp.visibile ? 'Nascondi la chat' : 'Mostra la chat', click: alternaVisibile },
    { label: 'Sposta la chat…', click: () => { if (imp.bloccata) alternaBlocco(); } },
    { label: 'Solo sopra Discord', type: 'checkbox', checked: !!imp.soloSuDiscord, click: () => cambiaModoDiscord(!imp.soloSuDiscord) },
    { type: 'separator' },
    { label: 'Impostazioni e canali…', click: apriImpostazioni },
    { type: 'separator' },
    { label: 'Chiudi Chat Sopra', click: () => { app.isQuitting = true; app.quit(); } },
  ]);
  tray.setContextMenu(menu);
  tray.setToolTip(`Chat Sopra${imp.canali.length ? ' - ' + imp.canali.join(', ') : ''}\n${imp.bloccata ? 'Bloccata' : 'Sbloccata'}`);
}

function cambiaModoDiscord(attivo) {
  imp.soloSuDiscord = attivo; salvaImpostazioni();
  if (!attivo) { staccaDaDiscord(); if (finestraChat) finestraChat.setAlwaysOnTop(true, 'screen-saver'); }
  if (!attivo && imp.visibile && finestraChat) {
    if (imp.bounds) finestraChat.setBounds(imp.bounds);
    finestraChat.showInactive();
  }
  aggiornaMenu();
}

// ---------- Twitch ----------
async function collegaTwitch() {
  if (twitch) { try { await twitch.disconnect(); } catch {} twitch = null; }
  if (!imp.canali.length) return;
  twitch = new tmi.Client({ connection: { reconnect: true, secure: true }, channels: imp.canali.slice() });
  const manda = (tipo, dati) => { if (finestraChat && !finestraChat.isDestroyed()) finestraChat.webContents.send(tipo, dati); };

  twitch.on('message', (canale, tags, testo, self) => {
    if (self) return;
    manda('messaggio', {
      id: tags.id, canale: canale.replace(/^#/, ''), utente: tags.username,
      nome: tags['display-name'] || tags.username, colore: tags.color || null,
      badge: tags.badges || {}, emote: tags.emotes || null, azione: tags['message-type'] === 'action',
      testo, primoMessaggio: tags['first-msg'] === true,
    });
  });
  twitch.on('roomstate', (canale, stato) => {
    const c = canale.replace(/^#/, '');
    if (stato['room-id'] && stanze[c] !== stato['room-id']) { stanze[c] = stato['room-id']; manda('stanza', { canale: c, id: stato['room-id'] }); }
  });
  twitch.on('messagedeleted', (canale, utente, testo, tags) => manda('cancella', { id: tags['target-msg-id'] }));
  twitch.on('timeout', (canale, utente) => manda('cancellaUtente', { utente }));
  twitch.on('ban', (canale, utente) => manda('cancellaUtente', { utente }));
  twitch.on('clearchat', () => manda('svuota', {}));
  const evento = (testo) => (canale) => manda('evento', { canale: canale.replace(/^#/, ''), testo });
  twitch.on('subscription', (c, u) => evento(`⭐ ${u} si è abbonato!`)(c));
  twitch.on('resub', (c, u, mesi, msg, tags) => evento(`⭐ ${u} ha rinnovato l'abbonamento (${tags['msg-param-cumulative-months'] || mesi} mesi)!`)(c));
  twitch.on('subgift', (c, u, s, dest) => evento(`🎁 ${u} ha regalato un abbonamento a ${dest}!`)(c));
  twitch.on('submysterygift', (c, u, n) => evento(`🎁 ${u} ha regalato ${n} abbonamenti!`)(c));
  twitch.on('cheer', (c, tags) => evento(`💎 ${tags['display-name'] || tags.username} ha mandato ${tags.bits} bit!`)(c));
  twitch.on('raided', (c, u, n) => evento(`🚀 Raid di ${u} con ${n} spettatori!`)(c));
  twitch.connect().catch(e => console.error('Twitch', e));
}

// ---------- Comunicazione con le finestre ----------
ipcMain.handle('leggiImpostazioni', () => ({ ...imp, versione: app.getVersion() }));
ipcMain.handle('salvaImpostazioni', async (_e, nuove) => {
  const canaliPrima = imp.canali.join(',');
  const discordPrima = !!imp.soloSuDiscord;
  imp = { ...imp, ...nuove };
  imp.canali = [...new Set((imp.canali || []).map(c => String(c).toLowerCase().replace(/.*twitch\.tv\//, '').replace(/[^a-z0-9_]/g, '')).filter(Boolean))];
  salvaImpostazioni();
  if (finestraChat) finestraChat.setContentProtection(!!imp.nascondiDaCondivisione);
  app.setLoginItemSettings({ openAtLogin: !!imp.avvioConWindows });
  inviaStile();
  if (!!imp.soloSuDiscord !== discordPrima) cambiaModoDiscord(!!imp.soloSuDiscord);
  aggiornaMenu();
  if (imp.canali.join(',') !== canaliPrima) {
    if (finestraChat) finestraChat.webContents.send('svuota', {});
    await collegaTwitch();
  }
  return { ...imp };
});
ipcMain.on('alternaBlocco', alternaBlocco);
ipcMain.on('ridimensiona', (_e, { dx, dy, lato }) => {
  if (!finestraChat) return;
  const b = finestraChat.getBounds();
  const nuova = { ...b };
  if (lato === 'destra') { nuova.width = Math.max(220, b.width + dx); }
  else { nuova.width = Math.max(220, b.width - dx); nuova.x = b.x + (b.width - nuova.width); }
  nuova.height = Math.max(150, b.height + dy);
  finestraChat.setBounds(nuova);
});

// ---------- Avvio ----------
app.whenReady().then(() => {
  app.setAppUserModelId('it.kappagprime.chatsopra');
  caricaImpostazioni();
  creaFinestraChat();
  tray = new Tray(iconaApp().resize({ width: 16, height: 16 }));
  tray.on('double-click', alternaBlocco);
  aggiornaMenu();
  globalShortcut.register('Control+Alt+T', alternaVisibile);
  globalShortcut.register('Control+Alt+B', alternaBlocco);
  collegaTwitch();
  setInterval(seguiDiscord, 250);
  if (!imp.canali.length) apriImpostazioni();
});

app.on('second-instance', apriImpostazioni);
app.on('window-all-closed', (e) => { /* resta attiva vicino all'orologio */ });
app.on('will-quit', () => globalShortcut.unregisterAll());
