// Disegna la chat sopra lo schermo.
const chat = document.getElementById('chat');
const MAX_MESSAGGI = 80;
let stile = { dimensioneTesto: 18, sfondo: 0, scomparsa: 0, piuCanali: false };

// ---------- Emote di 7TV e BTTV ----------
const emoteGlobali = new Map();          // nome -> url
const emoteCanale = new Map();           // canale -> Map(nome -> url)

async function prendiJson(url) {
  try { const r = await fetch(url); return r.ok ? r.json() : null; } catch { return null; }
}
function aggiungi7tv(mappa, lista) {
  for (const e of lista || []) {
    const id = e.id || e.data?.id;
    if (e.name && id) mappa.set(e.name, `https://cdn.7tv.app/emote/${id}/2x.webp`);
  }
}
function aggiungiBttv(mappa, lista) {
  for (const e of lista || []) if (e.code && e.id) mappa.set(e.code, `https://cdn.betterttv.net/emote/${e.id}/2x`);
}
(async () => {
  const s = await prendiJson('https://7tv.io/v3/emote-sets/global');
  aggiungi7tv(emoteGlobali, s?.emotes);
  aggiungiBttv(emoteGlobali, await prendiJson('https://api.betterttv.net/3/cached/emotes/global'));
})();
async function caricaEmoteCanale(canale, roomId) {
  const m = new Map();
  const b = await prendiJson(`https://api.betterttv.net/3/cached/users/twitch/${roomId}`);
  if (b) { aggiungiBttv(m, b.channelEmotes); aggiungiBttv(m, b.sharedEmotes); }
  const s = await prendiJson(`https://7tv.io/v3/users/twitch/${roomId}`);
  aggiungi7tv(m, s?.emote_set?.emotes);
  emoteCanale.set(canale, m);
}

// ---------- Badge (disegnati qui, nessun account Twitch necessario) ----------
const BADGE = {
  broadcaster: { titolo: 'Streamer', svg: '<svg viewBox="0 0 18 18"><rect width="18" height="18" rx="3" fill="#e91916"/><path d="M5 5h6v8H5z M11 7.5l3-2v7l-3-2z" fill="#fff"/></svg>' },
  lead_moderator: { titolo: 'Super moderatore', svg: '<svg viewBox="0 0 18 18"><rect width="18" height="18" rx="3" fill="#00ad03"/><path d="M9 2.5l5.5 2v4.2c0 3.3-2.3 5.6-5.5 6.8-3.2-1.2-5.5-3.5-5.5-6.8V4.5z" fill="#fff"/><path d="M9 5.2l1.1 2.3 2.5.3-1.8 1.8.4 2.5L9 10.9l-2.2 1.2.4-2.5-1.8-1.8 2.5-.3z" fill="#00ad03"/></svg>' },
  moderator: { titolo: 'Moderatore', svg: '<svg viewBox="0 0 18 18"><rect width="18" height="18" rx="3" fill="#00ad03"/><path d="M12.5 3.5l2 2-6.5 6.5 1 1-1.5 1.5-1-1-2 2-1.5-1.5 2-2-1-1L5.5 9.5l1 1z" fill="#fff"/></svg>' },
  vip: { titolo: 'VIP', svg: '<svg viewBox="0 0 18 18"><rect width="18" height="18" rx="3" fill="#e005b9"/><path d="M4 7l2-3h6l2 3-5 7z" fill="#fff"/></svg>' },
  subscriber: { titolo: 'Abbonato', svg: '<svg viewBox="0 0 18 18"><rect width="18" height="18" rx="3" fill="#9146ff"/><path d="M9 3l1.8 3.7 4 .6-2.9 2.8.7 4L9 12.2l-3.6 1.9.7-4-2.9-2.8 4-.6z" fill="#fff"/></svg>' },
};
BADGE.founder = BADGE.subscriber;
function htmlBadge(badge) {
  let h = '';
  for (const k of ['broadcaster', 'lead_moderator', 'moderator', 'vip', 'subscriber', 'founder']) {
    if (badge[k] && !(k === 'founder' && badge.subscriber)) {
      const url = 'data:image/svg+xml;utf8,' + encodeURIComponent(BADGE[k].svg.replace('<svg', '<svg xmlns="http://www.w3.org/2000/svg"'));
      h += `<img class="badge" src="${url}" title="${BADGE[k].titolo}">`;
    }
  }
  return h;
}

// ---------- Colori dei nomi ----------
const COLORI_TWITCH = ['#FF0000', '#0000FF', '#00FF00', '#B22222', '#FF7F50', '#9ACD32', '#FF4500', '#2E8B57', '#DAA520', '#D2691E', '#5F9EA0', '#1E90FF', '#FF69B4', '#8A2BE2', '#00FF7F'];
function coloreNome(utente, colore) {
  let c = colore;
  if (!c) { let h = 0; for (const ch of utente) h = (h * 31 + ch.charCodeAt(0)) >>> 0; c = COLORI_TWITCH[h % COLORI_TWITCH.length]; }
  return schiarisci(c);
}
// Colori troppo scuri non si leggerebbero sopra i giochi: li schiarisco un po'
function schiarisci(hex) {
  const n = parseInt(hex.slice(1), 16); let r = n >> 16, g = (n >> 8) & 255, b = n & 255;
  const lum = 0.299 * r + 0.587 * g + 0.114 * b;
  if (lum < 90) { const k = (90 - lum) / 255 + 0.25; r += (255 - r) * k; g += (255 - g) * k; b += (255 - b) * k; }
  return `rgb(${r | 0},${g | 0},${b | 0})`;
}

function esc(s) { return s.replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c])); }

function testoConEmote(testo, emote, canale) {
  const caratteri = Array.from(testo);
  const pezzi = []; // {tipo:'t'|'e', v}
  const posizioni = [];
  if (emote) for (const [id, intervalli] of Object.entries(emote)) {
    for (const r of intervalli) { const [a, z] = r.split('-').map(Number); posizioni.push({ a, z, id }); }
  }
  posizioni.sort((x, y) => x.a - y.a);
  let i = 0;
  for (const p of posizioni) {
    if (p.a > i) pezzi.push({ tipo: 't', v: caratteri.slice(i, p.a).join('') });
    pezzi.push({ tipo: 'e', v: `https://static-cdn.jtvnw.net/emoticons/v2/${p.id}/default/dark/2.0`, nome: caratteri.slice(p.a, p.z + 1).join('') });
    i = p.z + 1;
  }
  if (i < caratteri.length) pezzi.push({ tipo: 't', v: caratteri.slice(i).join('') });

  const mappaCanale = emoteCanale.get(canale);
  return pezzi.map(p => {
    if (p.tipo === 'e') return `<img class="emote" src="${p.v}" alt="${esc(p.nome)}">`;
    return p.v.split(/(\s+)/).map(parola => {
      const url = mappaCanale?.get(parola) || emoteGlobali.get(parola);
      return url ? `<img class="emote" src="${url}" alt="${esc(parola)}">` : esc(parola);
    }).join('');
  }).join('');
}

function aggiungiRiga(el) {
  const vuoto = chat.querySelector('.vuoto'); if (vuoto) vuoto.remove();
  chat.appendChild(el);
  while (chat.children.length > MAX_MESSAGGI) chat.firstChild.remove();
  // toglie quelli usciti dalla finestra in alto
  while (chat.firstChild && chat.scrollHeight > chat.clientHeight + 200) chat.firstChild.remove();
  if (stile.scomparsa > 0) {
    setTimeout(() => { el.classList.add('via'); setTimeout(() => el.remove(), 650); }, stile.scomparsa * 1000);
  }
}

window.chatSopra.su('messaggio', m => {
  const el = document.createElement('div');
  el.className = 'msg' + (m.azione ? ' azione' : '') + (m.primoMessaggio ? ' primo' : '');
  el.dataset.id = m.id || '';
  el.dataset.utente = m.utente;
  const colore = coloreNome(m.utente, m.colore);
  const tagCanale = stile.piuCanali ? `<span class="canale">${esc(m.canale)}</span>` : '';
  const sep = m.azione ? ' ' : ': ';
  el.innerHTML = `${tagCanale}${htmlBadge(m.badge)}<span class="nome" style="color:${colore}">${esc(m.nome)}</span>${sep}` +
    `<span class="testo"${m.azione ? ` style="color:${colore}"` : ''}>${testoConEmote(m.testo, m.emote, m.canale)}</span>`;
  aggiungiRiga(el);
});

window.chatSopra.su('evento', e => {
  const el = document.createElement('div');
  el.className = 'msg evento';
  el.innerHTML = (stile.piuCanali ? `<span class="canale">${esc(e.canale)}</span>` : '') + esc(e.testo);
  aggiungiRiga(el);
});

window.chatSopra.su('stanza', s => caricaEmoteCanale(s.canale, s.id));
window.chatSopra.su('cancella', d => { if (d.id) chat.querySelector(`[data-id="${CSS.escape(d.id)}"]`)?.remove(); });
window.chatSopra.su('cancellaUtente', d => chat.querySelectorAll(`[data-utente="${CSS.escape(d.utente)}"]`).forEach(n => n.remove()));
window.chatSopra.su('svuota', () => { chat.innerHTML = ''; mostraVuoto(); });

window.chatSopra.su('stile', s => {
  stile = s;
  document.documentElement.style.setProperty('--dim', s.dimensioneTesto + 'px');
  document.documentElement.style.setProperty('--sfondo', (s.sfondo / 100).toString());
});

window.chatSopra.su('blocco', bloccata => {
  document.body.classList.toggle('sbloccata', !bloccata);
  if (bloccata) chat.querySelector('.vuoto')?.remove(); else mostraVuoto();
});

// La scritta d'attesa si vede solo quando la chat è sbloccata (per capire dove sta)
function mostraVuoto() {
  if (!document.body.classList.contains('sbloccata')) return;
  if (!chat.children.length) {
    const d = document.createElement('div');
    d.className = 'vuoto msg';
    d.textContent = 'Qui compariranno i messaggi della chat. Mettila dove vuoi e premi Ctrl+Alt+B.';
    chat.appendChild(d);
  }
}
mostraVuoto();

// ---------- Ridimensionamento con le maniglie in basso ----------
for (const [idEl, lato] of [['manigliaSx', 'sinistra'], ['manigliaDx', 'destra']]) {
  const m = document.getElementById(idEl);
  m.addEventListener('pointerdown', ev => {
    m.setPointerCapture(ev.pointerId);
    let ux = ev.screenX, uy = ev.screenY;
    const muovi = e => {
      const dx = e.screenX - ux, dy = e.screenY - uy;
      if (dx || dy) { window.chatSopra.ridimensiona({ dx, dy, lato }); ux = e.screenX; uy = e.screenY; }
    };
    const fine = () => { m.removeEventListener('pointermove', muovi); m.removeEventListener('pointerup', fine); };
    m.addEventListener('pointermove', muovi);
    m.addEventListener('pointerup', fine);
  });
}
