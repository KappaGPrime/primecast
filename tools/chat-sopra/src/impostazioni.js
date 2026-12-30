const $ = id => document.getElementById(id);
let imp = null;

function disegnaLista() {
  const ul = $('lista');
  ul.innerHTML = '';
  if (!imp.canali.length) { ul.innerHTML = '<li class="vuota">Nessun canale: aggiungine uno qui sopra.</li>'; return; }
  for (const c of imp.canali) {
    const li = document.createElement('li');
    const nome = document.createElement('span'); nome.textContent = c;
    const b = document.createElement('button'); b.textContent = 'Togli';
    b.onclick = () => salva({ canali: imp.canali.filter(x => x !== c) });
    li.append(nome, b); ul.append(li);
  }
}

function mostraValori() {
  $('dim').value = imp.dimensioneTesto; $('valDim').textContent = imp.dimensioneTesto;
  $('sfondo').value = imp.sfondo; $('valSfondo').textContent = imp.sfondo == 0 ? 'nessuno (solo scritte)' : imp.sfondo + '%';
  $('scomparsa').value = String(imp.scomparsa);
  $('nascondi').checked = !!imp.nascondiDaCondivisione;
  $('avvio').checked = !!imp.avvioConWindows;
  $('soloDiscord').checked = !!imp.soloSuDiscord;
  disegnaLista();
}

async function salva(modifiche) {
  imp = await window.chatSopra.salvaImpostazioni(modifiche);
  mostraValori();
}

function aggiungi() {
  const v = $('nuovoCanale').value.trim();
  if (!v) return;
  $('nuovoCanale').value = '';
  salva({ canali: [...imp.canali, v] });
}
$('aggiungi').onclick = aggiungi;
$('nuovoCanale').addEventListener('keydown', e => { if (e.key === 'Enter') aggiungi(); });
$('dim').oninput = e => { $('valDim').textContent = e.target.value; salva({ dimensioneTesto: +e.target.value }); };
$('sfondo').oninput = e => salva({ sfondo: +e.target.value });
$('scomparsa').onchange = e => salva({ scomparsa: +e.target.value });
$('nascondi').onchange = e => salva({ nascondiDaCondivisione: e.target.checked });
$('soloDiscord').onchange = e => salva({ soloSuDiscord: e.target.checked });
$('avvio').onchange = e => salva({ avvioConWindows: e.target.checked });

(async () => {
  imp = await window.chatSopra.leggiImpostazioni();
  $('versione').textContent = 'Versione ' + imp.versione;
  mostraValori();
})();
