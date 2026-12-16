// Regia dal browser (iPhone, iPad, Android, PC, Mac): un client in più della stessa stanza della regia.
// Stessi messaggi dell'app, stessi permessi controllati dal server. Si entra sempre col proprio account
// e bisogna essere nella lista dei registi del canale: il link da solo non basta.
//   GET /regia                 la pagina (installabile come app: «Aggiungi a Home»)
//   GET /regia/manifest.json   per installarla
//   GET /regia/icon-180.png, /regia/icon-512.png
import { ICON_180, ICON_512 } from './regia_icons.js';

export function regiaWeb(url, env) {
	const p = url.pathname;
	if (p === '/regia/manifest.json')
		return new Response(
			JSON.stringify({
				name: 'Regia · Prime Broadcaster',
				short_name: 'Regia',
				start_url: '/regia',
				scope: '/regia',
				display: 'standalone',
				background_color: '#0A0A0F',
				theme_color: '#0A0A0F',
				icons: [
					{ src: '/regia/icon-180.png', sizes: '180x180', type: 'image/png' },
					{ src: '/regia/icon-512.png', sizes: '512x512', type: 'image/png' },
				],
			}),
			{ headers: { 'content-type': 'application/manifest+json' } },
		);
	if (p === '/regia/icon-180.png' || p === '/regia/icon-512.png') {
		const b64 = p.includes('512') ? ICON_512 : ICON_180;
		const bin = Uint8Array.from(atob(b64), (c) => c.charCodeAt(0));
		return new Response(bin, { headers: { 'content-type': 'image/png', 'cache-control': 'public, max-age=604800' } });
	}
	const html = PAGE.replace('__SUPABASE_URL__', env.SUPABASE_URL).replace('__SUPABASE_KEY__', env.SUPABASE_KEY);
	return new Response(html, {
		headers: {
			'content-type': 'text/html; charset=utf-8',
			'cache-control': 'no-cache',
			'referrer-policy': 'no-referrer',
			'x-frame-options': 'DENY',
		},
	});
}

const PAGE = `<!doctype html>
<html lang="it">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
<meta name="theme-color" content="#0A0A0F">
<meta name="apple-mobile-web-app-capable" content="yes">
<meta name="mobile-web-app-capable" content="yes">
<meta name="apple-mobile-web-app-status-bar-style" content="black-translucent">
<meta name="apple-mobile-web-app-title" content="Regia">
<link rel="manifest" href="/regia/manifest.json">
<link rel="apple-touch-icon" href="/regia/icon-180.png">
<title>Regia · Prime Broadcaster</title>
<style>
:root{--bg:#0A0A0F;--card:#16171D;--card2:#1E2028;--line:#2A2D38;--text:#F2F2F5;--dim:#9A9DAB;--yellow:#FFC83D;--onyellow:#14110A;--red:#FF3B5C;--green:#3CDC8C;--orange:#FF9F1A}
*{box-sizing:border-box;-webkit-tap-highlight-color:transparent}
html,body{margin:0;background:var(--bg);color:var(--text);font:15px/1.35 system-ui,-apple-system,"Segoe UI",Roboto,sans-serif}
body{padding:env(safe-area-inset-top) env(safe-area-inset-right) env(safe-area-inset-bottom) env(safe-area-inset-left)}
button{font:inherit;color:inherit;border:1px solid var(--line);background:rgba(255,255,255,.04);border-radius:14px;padding:10px 12px;cursor:pointer;min-height:44px}
button:disabled{opacity:.4;cursor:default}
button.main{background:var(--yellow);color:var(--onyellow);border:0;font-weight:700}
button.live{background:var(--red);color:#fff;border:0;font-weight:700}
button.on-orange{border-color:rgba(255,159,26,.6);background:rgba(255,159,26,.12);color:var(--orange)}
button.on-red{border-color:rgba(255,59,92,.6);background:rgba(255,59,92,.12);color:#FF8098}
.wrap{max-width:1180px;margin:0 auto;padding:12px}
header{display:flex;align-items:center;gap:10px;padding:8px 0 12px}
header .logo{width:34px;height:34px;border-radius:9px}
header .title{flex:1;min-width:0}
header .title b{display:block;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
header .title span{color:var(--dim);font-size:13px}
.badge{font-size:12px;font-weight:700;border-radius:999px;padding:3px 9px;background:var(--card2);color:var(--dim)}
.badge.live{background:var(--red);color:#fff}.badge.rec{background:#5a1f2a;color:#FF8098}.badge.ok{background:#12301f;color:var(--green)}.badge.warn{background:#3a2a12;color:var(--yellow)}
.grid{display:grid;gap:12px;grid-template-columns:1fr}
@media(min-width:900px){.grid{grid-template-columns:1.25fr 1fr}}
.card{background:var(--card);border:1px solid var(--line);border-radius:18px;padding:12px}
.card h3{margin:0 0 10px;font-size:13px;text-transform:uppercase;letter-spacing:.06em;color:var(--dim);display:flex;align-items:center;gap:8px}
.card h3 .sp{flex:1}
.card h3 button{min-height:30px;padding:4px 10px;font-size:12px;text-transform:none;letter-spacing:0}
.row{display:flex;gap:8px;flex-wrap:wrap}.row>*{flex:1}
.preview{position:relative;background:#000;border-radius:12px;overflow:hidden;aspect-ratio:16/9;display:grid;place-items:center;color:var(--dim)}
.preview img{position:absolute;inset:0;width:100%;height:100%;object-fit:contain;display:block;background:#000}
.scenes{display:grid;gap:8px;grid-template-columns:repeat(3,1fr)}
.scenes.s{grid-template-columns:repeat(4,1fr)}.scenes.l{grid-template-columns:repeat(2,1fr)}
.scenes button{min-height:52px;font-size:14px;word-break:normal;overflow-wrap:break-word;hyphens:auto}.scenes.s button{min-height:42px;font-size:13px}.scenes.l button{min-height:72px;font-size:16px}
.scenes button.air{border:2px solid var(--red);background:rgba(255,59,92,.12)}
.list .it{display:flex;align-items:center;gap:10px;padding:8px 2px;border-bottom:1px solid var(--line)}
.list .it:last-child{border-bottom:0}
.list .it .n{flex:1;min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.meter{height:6px;border-radius:3px;background:#262833;overflow:hidden;margin-top:5px}
.meter i{display:block;height:100%;width:0;background:linear-gradient(90deg,var(--green) 70%,var(--yellow) 85%,var(--red))}
input[type=range]{width:100%;accent-color:var(--yellow)}
.sw{position:relative;width:48px;height:28px;flex:0 0 48px}
.sw input{opacity:0;width:0;height:0}
.sw span{position:absolute;inset:0;border-radius:999px;background:#3a3d4a;transition:.15s}
.sw span:before{content:"";position:absolute;width:22px;height:22px;left:3px;top:3px;border-radius:50%;background:#fff;transition:.15s}
.sw input:checked+span{background:var(--yellow)}.sw input:checked+span:before{transform:translateX(20px);background:var(--onyellow)}
.alerts{background:#3a1520;border:1px solid #6a2230;color:#FFB3C0;border-radius:14px;padding:10px 12px;margin-bottom:12px;white-space:pre-line}
.feed .ev{padding:6px 0;border-bottom:1px solid var(--line);font-size:14px}.feed .ev b{color:var(--yellow)}
iframe.chat{width:100%;height:420px;border:0;border-radius:12px;background:#000}
.login{min-height:85vh;display:grid;place-items:center;text-align:center}
.login .box{max-width:380px;width:100%}
.login img{width:84px;height:84px;border-radius:22px}
.login button{width:100%;margin-top:10px;font-weight:700}
.tw{background:#9146FF;border:0;color:#fff}.kk{background:#53FC18;border:0;color:#0b0b0b}.yt{background:#FF0033;border:0;color:#fff}
.dim{color:var(--dim)}.small{font-size:13px}
.toast{position:fixed;left:50%;bottom:calc(18px + env(safe-area-inset-bottom));transform:translateX(-50%);background:#272A34;border:1px solid var(--line);padding:10px 16px;border-radius:12px;max-width:90vw;z-index:9;display:none}
dialog{background:var(--card);color:var(--text);border:1px solid var(--line);border-radius:18px;max-width:520px;width:92vw;padding:16px}
dialog::backdrop{background:rgba(0,0,0,.6)}
.dot{display:inline-block;width:10px;height:10px;border-radius:50%;margin-right:8px}
.chk{display:flex;gap:10px;align-items:flex-start;padding:8px 0;border-bottom:1px solid var(--line)}
#shell{display:block}
body.wide #shell{display:grid;grid-template-columns:minmax(0,1fr) 380px;gap:12px;max-width:2400px;margin:0 auto;padding:12px;align-items:start}
body.wide #shell{grid-template-rows:auto 1fr}
body.wide #app{grid-column:1;grid-row:1 / span 2}
body.wide #chatbox{grid-column:2;grid-row:1}
body.wide #side{grid-column:2;grid-row:2;max-width:none;margin:0;padding:0}
body.wide #side .feed{max-height:32vh;overflow:auto}
body.wide iframe.chat{height:calc(62vh - 120px)}
@media(min-width:1750px){
body.wide #shell{grid-template-columns:minmax(0,1fr) 380px 320px}
body.wide #side{grid-column:3;grid-row:1;position:sticky;top:12px}
body.wide #side .feed{max-height:calc(100vh - 24px);min-height:calc(100vh - 24px)}
body.wide iframe.chat{height:calc(100vh - 150px)}
}
#side .card{margin-top:0!important}
.pair{display:grid;gap:12px;grid-template-columns:repeat(auto-fit,minmax(240px,1fr));align-items:start;margin-top:12px}
.wgrid .pair .card,.a-left>.card+.card{margin-top:12px}
.a-left .pair .card{margin-top:0!important}
.a-left #ptt{min-height:48px!important;font-size:15px!important}
.a-left .tleft{font-size:26px!important}
.a-left .tbtn{display:grid;grid-template-columns:1fr 1fr;gap:6px}
body.wide #app,body.wide #chatbox{max-width:none;margin:0;padding:0}
body.wide #chatbox{position:sticky;top:12px;align-self:start}
body.wide #chatbox .card{margin-top:0!important}
.wgrid{display:grid;gap:12px;grid-template-columns:auto minmax(0,1fr) minmax(0,1fr);grid-template-areas:"audio onda onda" "audio left fonti";align-items:start}
.a-left{grid-area:left}
.wgrid .card{margin-top:0!important}
.a-audio{grid-area:audio;align-self:stretch}.a-audio .card{height:100%}
.a-onda{grid-area:onda}.a-scene{grid-area:scene}.a-fonti{grid-area:fonti}
.a-extra{grid-area:extra;display:grid;gap:12px;grid-template-columns:repeat(auto-fit,minmax(300px,1fr));align-items:start}
.mixer{display:flex;flex-wrap:wrap;gap:6px;max-width:330px}
.ch{width:78px;display:flex;flex-direction:column;align-items:center;gap:6px;padding:8px 2px;border-radius:12px;background:var(--card2)}
.ch .nm{font-size:12px;text-align:center;width:100%;padding:0 4px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.ch .db{font-size:11px;color:var(--dim)}
.ch .fad{display:flex;gap:8px;height:210px}
.ch input[type=range]{writing-mode:vertical-lr;direction:rtl;width:24px;height:210px;margin:0}
.vmeter{width:7px;height:210px;border-radius:4px;background:#262833;position:relative;overflow:hidden}
.vmeter i{position:absolute;left:0;right:0;bottom:0;height:0;background:linear-gradient(0deg,var(--green) 70%,var(--yellow) 85%,var(--red))}
.acct{display:flex;align-items:center;gap:10px;background:var(--card2);border-radius:14px;padding:10px;margin-bottom:12px}
.acct img{width:40px;height:40px;border-radius:50%;background:#000}
.qopt{width:100%;margin-bottom:6px;text-align:left}.qopt.sel{border-color:var(--yellow)}
.fsv{position:fixed;inset:0;background:#000;z-index:5}
.fsv .preview{position:absolute;inset:0;border-radius:0;aspect-ratio:auto}
.fsv .ov{position:absolute;background:rgba(10,10,15,.72);backdrop-filter:blur(8px);-webkit-backdrop-filter:blur(8px);border:1px solid rgba(255,255,255,.08);border-radius:16px;padding:10px;transition:opacity .25s}
.fsv.idle .ov{opacity:0;pointer-events:none}
.fsv.idle{cursor:none}
.fstop{top:12px;left:12px;right:12px;display:flex;align-items:center;gap:10px}
.fstop button{min-height:36px;padding:6px 12px}
.fstop .sp{flex:1}
.ch .sw{flex:0 0 28px;height:28px}
.fsside{top:76px;right:12px;width:300px;max-height:calc(100vh - 300px);overflow:auto}
.fsbottom{left:12px;right:12px;bottom:12px}
.fsscenes{display:flex;gap:8px;overflow-x:auto;padding-bottom:2px}
.fsscenes button{flex:0 0 auto;min-width:120px}
.fsscenes button.air{border:2px solid var(--red);background:rgba(255,59,92,.2)}
select{font:inherit;background:var(--card2);color:var(--text);border:1px solid var(--line);border-radius:12px;padding:10px;min-height:44px;width:100%}
</style>
</head>
<body>
<div id="shell"><div id="app" class="wrap"></div>
<div id="chatbox" class="wrap" style="padding-top:0"></div>
<div id="side" class="wrap" style="padding-top:0"></div></div>
<div id="toast" class="toast"></div>
<dialog id="dlg"></dialog>
<script>
'use strict';
const SB = '__SUPABASE_URL__', SBKEY = '__SUPABASE_KEY__';
const HOST = location.origin;
const $ = (s, r = document) => r.querySelector(s);
const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]);
function store(k, v) { try { if (v === undefined) return JSON.parse(localStorage.getItem(k) || 'null'); if (v === null) localStorage.removeItem(k); else localStorage.setItem(k, JSON.stringify(v)); } catch (e) { return null; } }
function toast(t) { const el = $('#toast'); el.textContent = t; el.style.display = 'block'; clearTimeout(toast.t); toast.t = setTimeout(() => (el.style.display = 'none'), 3200); }

// ---------------------------------------------------------------- accesso
let session = store('pb_session'); // { access, refresh, exp, uid, platform }
function saveSession(s) { session = s; store('pb_session', s); }
function meMeta() { return (session && session.user && (session.user.user_metadata || session.user)) || {}; }
function meName() { const m = meMeta(); return m.full_name || m.name || m.preferred_username || m.nickname || m.username || m.login || ''; }
function mePic() { const m = meMeta(); return m.avatar_url || m.picture || m.profile_picture || ''; }
function platName() { return ({ twitch: 'Twitch', kick: 'Kick', youtube: 'YouTube' })[session && session.platform] || (session && session.platform) || ''; }
// PC largo: regia disposta come in OBS (audio a sinistra, in onda al centro, chat a destra)
const wideMq = matchMedia('(min-width:1100px)');
let wide = wideMq.matches;
document.body.classList.toggle('wide', wide);
wideMq.addEventListener('change', (e) => { wide = e.matches; document.body.classList.toggle('wide', wide); lastHtml = ''; render(); });
let pvW = store('pb_pvw') || 640;
let fsMode = false, fsIdle = false, fsTimer = 0;
function fsWake() {
	if (!fsMode) return;
	clearTimeout(fsTimer);
	if (fsIdle) { fsIdle = false; const v = $('#fsv'); if (v) v.classList.remove('idle'); lastHtml = ''; }
	fsTimer = setTimeout(() => { fsIdle = true; const v = $('#fsv'); if (v) v.classList.add('idle'); lastHtml = ''; }, 3000);
}
['mousemove', 'pointerdown', 'touchstart', 'keydown'].forEach((ev) => document.addEventListener(ev, fsWake, { passive: true }));
function fsEnter() {
	fsMode = true; lastHtml = ''; fsWake(); render();
	const d = document.documentElement;
	if (d.requestFullscreen) d.requestFullscreen({ navigationUI: 'hide' }).catch(() => {});
}
function fsExit() {
	fsMode = false; lastHtml = ''; clearTimeout(fsTimer);
	if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
	render();
}
document.addEventListener('fullscreenchange', () => { if (!document.fullscreenElement && fsMode) fsExit(); });
function openQuality() {
	const opts = [[448, 'Bassa (448 px) · consuma poco'], [640, 'Media (640 px)'], [960, 'Alta (960 px)'], [1280, 'HD 720p'], [1920, 'Full HD 1080p · per leggere le scritte']];
	let h = '<h3 style="margin-top:0">Qualità dell\\'anteprima</h3>';
	for (const [w, t] of opts) h += '<button class="qopt' + (w === pvW ? ' sel' : '') + '" data-pw="' + w + '">' + t + '</button>';
	h += '<p class="dim small">Più è alta, più internet usa il PC dello streamer (a 1080p circa 4 immagini al secondo). Se più persone guardano, il PC manda la più alta richiesta.</p>';
	dialog(h, (d) => d.querySelectorAll('[data-pw]').forEach((b) => (b.onclick = () => {
		pvW = Number(b.dataset.pw); store('pb_pvw', pvW); d.close();
		if (ws && ws.readyState === 1) ws.send(JSON.stringify({ t: 'preview', w: pvW }));
		toast('Anteprima: ' + b.textContent.split(' ·')[0]);
	})));
}
async function sbUser(token) {
	const r = await fetch(SB + '/auth/v1/user', { headers: { apikey: SBKEY, authorization: 'Bearer ' + token } });
	return r.ok ? r.json() : null;
}
async function refresh() {
	if (!session || !session.refresh) return false;
	const r = await fetch(SB + '/auth/v1/token?grant_type=refresh_token', { method: 'POST', headers: { apikey: SBKEY, 'content-type': 'application/json' }, body: JSON.stringify({ refresh_token: session.refresh }) });
	if (!r.ok) return false;
	const j = await r.json();
	saveSession({ ...session, access: j.access_token, refresh: j.refresh_token, exp: Date.now() + (j.expires_in || 3600) * 1000 });
	return true;
}
async function token() {
	if (!session) return null;
	if (Date.now() > (session.exp || 0) - 120000 && !(await refresh())) { saveSession(null); return null; }
	return session.access;
}
function b64url(bytes) { return btoa(String.fromCharCode(...bytes)).replace(/\\+/g, '-').replace(/\\//g, '_').replace(/=+$/, ''); }
async function startLogin(p) {
	if (p === 'twitch') {
		location.href = SB + '/auth/v1/authorize?provider=twitch&force_verify=true&redirect_to=' + encodeURIComponent(HOST + '/regia');
		return;
	}
	const v = b64url(crypto.getRandomValues(new Uint8Array(48)));
	const c = b64url(new Uint8Array(await crypto.subtle.digest('SHA-256', new TextEncoder().encode(v))));
	try { sessionStorage.setItem('pb_verifier', v); } catch (e) {}
	location.href = HOST + '/v1/login/' + p + '/start?challenge=' + c + '&redirect=' + encodeURIComponent(HOST + '/regia');
}
async function finishLoginFromUrl() {
	// Twitch (Supabase): i codici arrivano dopo il #
	if (location.hash.includes('access_token=')) {
		const h = new URLSearchParams(location.hash.slice(1));
		const u = await sbUser(h.get('access_token'));
		if (u) saveSession({ access: h.get('access_token'), refresh: h.get('refresh_token'), exp: Date.now() + Number(h.get('expires_in') || 3600) * 1000, uid: u.id, platform: 'twitch', user: u });
		history.replaceState(null, '', '/regia' + location.search);
		return;
	}
	// Kick / YouTube (nostro server): ?pbcode=... da scambiare col codice segreto rimasto nel browser
	const q = new URLSearchParams(location.search);
	if (q.get('pbcode')) {
		let v = null;
		try { v = sessionStorage.getItem('pb_verifier'); } catch (e) {}
		const r = await fetch(HOST + '/v1/login/finish', { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ code: q.get('pbcode'), verifier: v }) });
		const j = r.ok ? await r.json() : null;
		if (j && j.access_token) saveSession({ access: j.access_token, refresh: j.refresh_token, exp: Date.now() + (j.expires_in || 3600) * 1000, uid: j.user && j.user.id, platform: j.platform, user: j.user });
		else toast('Accesso non riuscito: riprova.');
		q.delete('pbcode');
		history.replaceState(null, '', '/regia' + (q.toString() ? '?' + q : ''));
	}
	if (q.get('error')) toast('Accesso annullato.');
}
function logout() { saveSession(null); if (ws) ws.close(); location.href = '/regia'; }

// ---------------------------------------------------------------- stato
let channels = [], channel = null, ws = null, perms = {}, st = null, obsOnline = false, connected = false;
let layouts = {}, previewUrl = null, previewAt = 0, previewOn = true, backoff = 1000, gen = 0, pending = new Map(), reqId = 0;
const can = (p) => !!perms[p];

async function loadChannels() {
	const t = await token();
	if (!t) return;
	const mine = { owner: session.uid, name: meName() || 'Il mio canale', login: (session.user && session.user.user_metadata && (session.user.user_metadata.preferred_username || session.user.user_metadata.name)) || '', own: true };
	channels = [mine];
	try {
		const r = await fetch(SB + '/rest/v1/regia_access?select=owner_id,owner_login,owner_name&owner_id=neq.' + session.uid, { headers: { apikey: SBKEY, authorization: 'Bearer ' + t } });
		if (r.ok) for (const o of await r.json()) channels.push({ owner: o.owner_id, name: o.owner_name || o.owner_login, login: o.owner_login, own: false });
	} catch (e) {}
	const want = new URLSearchParams(location.search).get('owner') || store('pb_channel');
	channel = channels.find((c) => c.owner === want) || channels[0];
}

async function connect() {
	const g = ++gen;
	if (ws) { try { ws.close(); } catch (e) {} ws = null; }
	connected = false; render();
	const t = await token();
	if (!t) return render();
	if (g !== gen) return;
	const me = (session.user && session.user.user_metadata && (session.user.user_metadata.full_name || session.user.user_metadata.name || session.user.user_metadata.preferred_username)) || 'Regista';
	const u = HOST.replace(/^http/, 'ws') + '/v1/regia/connect?role=phone&kind=browser&dev=' + encodeURIComponent(me + ' (browser)') + '&owner=' + encodeURIComponent(channel.owner);
	const s = new WebSocket(u, ['pb', t]);
	s.binaryType = 'arraybuffer';
	ws = s;
	s.onmessage = (e) => {
		if (g !== gen) return;
		if (typeof e.data !== 'string') return onBinary(e.data);
		let m; try { m = JSON.parse(e.data); } catch (x) { return; }
		onMessage(m);
	};
	s.onclose = (e) => {
		if (g !== gen) return;
		connected = false; ws = null;
		if (e.code === 4003) { toast('Il proprietario ti ha tolto la regia di questo canale.'); render(); return; }
		render();
		setTimeout(() => { if (g === gen && document.visibilityState === 'visible') connect(); }, backoff);
		backoff = Math.min(backoff * 2, 15000);
	};
}
function onBinary(buf) {
	const b = new Uint8Array(buf);
	if (b.length < 8 || String.fromCharCode(b[0], b[1], b[2], b[3]) !== 'PBTH') return;
	const url = URL.createObjectURL(new Blob([b.subarray(4)], { type: 'image/jpeg' }));
	pvImg.src = url; pvImg.style.display = 'block';
	if (previewUrl) URL.revokeObjectURL(previewUrl);
	previewUrl = url; previewAt = Date.now();
}
function onMessage(m) {
	switch (m.t) {
		case 'hello': connected = true; backoff = 1000; perms = m.perms || {}; obsOnline = !!m.obs; setTimeout(() => { if (!st && ws) ws.send('{"t":"need_state"}'); }, 2500); icReady(); break;
		case 'ic_devices': icDevices = m.list || []; if (m.me) icMe = m.me; break;
		case 'ic': icPlay(m); return;
		case 'state': st = m; obsOnline = true; break;
		case 'obs': obsOnline = !!m.online; if (!m.online) st = null; break;
		case 'layouts': layouts = m.data || {}; break;
		case 'result': {
			const done = pending.get(m.id); if (done) { pending.delete(m.id); done(m); }
			if (!m.ok) toast('Comando non riuscito: ' + (m.error || ''));
			else if (m.precheck) showPrecheck(m.precheck);
			else if (m.chatSent) toast('Messaggio inviato in chat');
			return;
		}
		default: return;
	}
	render();
}
function send(cmd, done) {
	if (!ws || ws.readyState !== 1) return toast('Non collegato.');
	const id = 'w' + ++reqId;
	if (done) pending.set(id, done);
	ws.send(JSON.stringify({ t: 'cmd', id, ...cmd }));
}
// ---------------------------------------------------------------- interfono
// Tieni premuto per parlare: la voce va solo al dispositivo scelto e solo se lì è in cuffia.
let icDevices = [], icMe = '', icTarget = store('pb_ic_target') || 'all', icListen = !!store('pb_ic_listen');
let icCtx = null, icStream = null, icNode = null, icSrc = null, icTalking = false, icWant = false, icSeq = 0, icBuf = [], icNext = 0, icFrom = '', icFromAt = 0;
function icReady() { if (ws && ws.readyState === 1) ws.send(JSON.stringify({ t: 'ic_ready', canHear: icListen, why: icListen ? '' : 'ascolto spento' })); }
function icAudio() { if (!icCtx) icCtx = new (window.AudioContext || window.webkitAudioContext)(); if (icCtx.state === 'suspended') icCtx.resume(); return icCtx; }
function b64(i16) { const u8 = new Uint8Array(i16.buffer); let s = ''; for (let i = 0; i < u8.length; i += 0x8000) s += String.fromCharCode.apply(null, u8.subarray(i, i + 0x8000)); return btoa(s); }
// Il tasto cambia subito aspetto mentre lo tieni premuto (la pagina non si ridisegna mentre parli)
function pttLook(mode) {
	const b = $('#ptt');
	if (!b) return;
	b.className = mode === 'talk' ? 'live' : mode === 'wait' ? 'on-orange' : 'main';
	b.textContent = mode === 'talk' ? '● Stai parlando… lascia per finire' : mode === 'wait' ? 'Accendo il microfono…' : 'Tieni premuto per parlare';
	const lv = $('#pttlv');
	if (lv) { lv.parentNode.style.visibility = mode === 'talk' ? 'visible' : 'hidden'; if (mode !== 'talk') lv.style.width = '0'; }
}
async function icStart() {
	if (icTalking) return;
	pttLook('wait');
	const others = icDevices.filter((d) => d.id !== icMe && d.canHear);
	if (!others.length || (icTarget !== 'all' && !others.some((d) => d.id === icTarget)))
		toast('Adesso nessuno può ascoltarti: sul PC scegli l\\'uscita qui sotto, oppure chi ascolta col telefono attiva l\\'ascolto con le cuffie.');
	const ctx = icAudio();
	try {
		if (!icStream) icStream = await navigator.mediaDevices.getUserMedia({ audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: true } });
	} catch (e) { pttLook('idle'); toast('Il microfono non si accende: dai il permesso al browser (icona del lucchetto accanto all\\'indirizzo) o controlla che non lo usi un altro programma.'); return; }
	if (!icWant) { pttLook('idle'); return; } // hai già lasciato il tasto
	icTalking = true; icBuf = []; pttLook('talk');
	icSrc = ctx.createMediaStreamSource(icStream);
	icNode = ctx.createScriptProcessor(4096, 1, 1);
	const ratio = ctx.sampleRate / 16000;
	icNode.onaudioprocess = (e) => {
		if (!icTalking) return;
		const inp = e.inputBuffer.getChannelData(0);
		let peak = 0;
		for (let i = 0; i < inp.length; i += 8) peak = Math.max(peak, Math.abs(inp[i]));
		const lv = $('#pttlv');
		if (lv) lv.style.width = Math.min(100, Math.round(peak * 140)) + '%'; // livello del microfono: se si muove, ti sente
		for (let i = 0; i < inp.length / ratio; i++) icBuf.push(inp[Math.floor(i * ratio)]);
		while (icBuf.length >= 1600) {
			const chunk = icBuf.splice(0, 1600);
			const i16 = new Int16Array(1600);
			for (let k = 0; k < 1600; k++) i16[k] = Math.max(-32768, Math.min(32767, chunk[k] * 32767));
			if (ws && ws.readyState === 1) ws.send(JSON.stringify({ t: 'ic', to: icTarget, seq: ++icSeq, pcm: b64(i16) }));
		}
	};
	icSrc.connect(icNode); icNode.connect(ctx.destination);
}
function icStop() {
	icWant = false;
	if (!icTalking) { pttLook('idle'); return; }
	icTalking = false;
	try { icSrc.disconnect(); icNode.disconnect(); } catch (e) {}
	pttLook('idle');
	if (ws && ws.readyState === 1) ws.send(JSON.stringify({ t: 'ic', to: icTarget, seq: ++icSeq, pcm: '', end: true }));
	render();
}
function icPlay(m) {
	icFrom = m.from; icFromAt = Date.now();
	if (!m.pcm) { render(); return; }
	const ctx = icAudio();
	const bin = atob(m.pcm), i16 = new Int16Array(bin.length / 2);
	for (let i = 0; i < i16.length; i++) i16[i] = bin.charCodeAt(i * 2) | (bin.charCodeAt(i * 2 + 1) << 8);
	const buf = ctx.createBuffer(1, i16.length, 16000), ch = buf.getChannelData(0);
	for (let i = 0; i < i16.length; i++) ch[i] = i16[i] / 32768;
	const src = ctx.createBufferSource(); src.buffer = buf; src.connect(ctx.destination);
	const at = Math.max(ctx.currentTime + 0.05, icNext); src.start(at); icNext = at + buf.duration;
	if (Date.now() - (icPlay.r || 0) > 1000) { icPlay.r = Date.now(); render(); }
}

// anteprima: si chiede ogni 4 s finché la pagina è aperta e visibile; ping per tenere vivo il collegamento
setInterval(() => {
	if (ws && ws.readyState === 1 && document.visibilityState === 'visible') {
		if ((previewOn || fsMode) && obsOnline && can('preview') !== false) ws.send(JSON.stringify({ t: 'preview', w: pvW }));
		ws.send('{"t":"ping"}');
	}
	if (previewAt && Date.now() - previewAt > 8000) { pvImg.style.display = 'none'; previewAt = 0; }
}, 4000);
// Safari chiude il collegamento quando blocchi lo schermo: al ritorno ci si ricollega subito
document.addEventListener('visibilitychange', () => { if (document.visibilityState === 'visible' && channel && (!ws || ws.readyState > 1)) { backoff = 1000; connect(); } });

// ---------------------------------------------------------------- disegno
function layout() { return (st && layouts[st.collection]) || {}; }
function scenesOrdered() {
	const L = layout(), names = st.scenes || [], ids = st.sceneIds || [];
	const all = names.map((n, i) => ({ id: ids[i] || n, name: n, i }));
	const pos = new Map((L.order || []).map((id, i) => [id, i]));
	return all.sort((a, b) => (pos.has(a.id) ? pos.get(a.id) : 1e4 + a.i) - (pos.has(b.id) ? pos.get(b.id) : 1e4 + b.i)).filter((s) => !(L.hidden || []).includes(s.id));
}
function fmtTime(s) { s = Math.max(0, Math.round(s)); const h = Math.floor(s / 3600), m = Math.floor((s % 3600) / 60), x = s % 60; return (h ? h + ':' + String(m).padStart(2, '0') : m) + ':' + String(x).padStart(2, '0'); }

// Uscita dell'interfono sul PC dello streamer, scelta da qui (cuffie, auricolari Bluetooth collegati al PC...)
function icOutputSelect() {
	const ic = st && st.intercom;
	if (!ic || !ic.outputs) return '';
	let h = '<div class="small dim" style="margin:8px 0 4px">Dove lo streamer sente la voce (uscita del PC):</div><select id="icout"><option value="">— nessuna (interfono spento) —</option>';
	for (const o of ic.outputs) h += '<option value="' + esc(o.id) + '"' + (o.id === ic.chosen ? ' selected' : '') + (o.live && o.id !== ic.chosen ? ' disabled' : '') + '>' + esc(o.name) + (o.live ? ' · va in diretta, non si può' : '') + '</option>';
	h += '</select>';
	if (!ic.canHear && ic.why) h += '<div class="small" style="color:var(--orange);margin-top:4px">Interfono spento sul PC: ' + esc(ic.why) + '</div>';
	return h;
}
function sceneButtons() {
	const L = layout();
	let h = '';
	for (const sc of scenesOrdered()) {
		const col = (L.colors || {})[sc.id];
		h += '<button data-scene="' + esc(sc.name) + '" class="' + (sc.name === st.current ? 'air' : '') + '"' + (col ? ' style="color:' + esc(col) + '"' : '') + '>' + esc(sc.name) + '</button>';
	}
	return h;
}
function sourceToggles() {
	const hid = layout().hiddenItems || [];
	let h = '';
	for (const it of st.items || []) {
		if (hid.includes(it.name)) continue;
		h += '<div class="it"><div class="n">' + esc(it.name) + '</div><label class="sw"><input type="checkbox" data-item="' + it.id + '" data-iname="' + esc(it.name) + '"' + (it.visible ? ' checked' : '') + '><span></span></label></div>';
	}
	return h;
}
function controlsRow(oneRow) {
	const live = st.streaming, rec = st.recording;
	let h = '<div class="row" style="margin-top:10px">';
	if (can('record')) h += '<button id="rec" class="' + (rec ? 'on-red' : '') + '">' + (rec ? '■ Ferma registrazione' : '● Registra') + '</button>';
	if (can('stream')) h += '<button id="go" class="' + (live ? 'live' : 'main') + '">' + (live ? 'Ferma diretta' : 'Avvia diretta') + '</button>';
	if (can('pause')) {
		const mic = st.micMain || {};
		if (!oneRow) h += '</div><div class="row" style="margin-top:8px">';
		h += '<button id="pause" class="' + (st.emergency ? 'on-orange' : '') + '">' + (st.emergency ? '▶ Riprendi' : '❚❚ Pausa') + '</button>' +
			'<button id="mute" class="' + (mic.muted ? 'on-red' : '') + '"' + (mic.name ? '' : ' disabled') + '>' + (mic.muted ? '🔇 Muto' : '🎤 Microfono') + '</button>';
	}
	return h + '</div>';
}
function render() {
	const app = $('#app');
	if (!session) {
		app.innerHTML = '<div class="login"><div class="box"><img src="/regia/icon-180.png" alt=""><h2>Regia · Prime Broadcaster</h2>' +
			'<p class="dim">Entra col tuo account: vedi il tuo canale e quelli dove sei regista. Prima di entrare ti mostro con quale account: se non è quello giusto, su Twitch premi «Non sei tu?».</p>' +
			'<button class="tw" data-l="twitch">Accedi con Twitch</button><button class="kk" data-l="kick">Accedi con Kick</button><button class="yt" data-l="youtube">Accedi con YouTube</button>' +
			'<p class="dim small" style="margin-top:18px">Su iPhone: Condividi › «Aggiungi alla schermata Home» per averla a tutto schermo come un\\'app.</p></div></div>';
		app.querySelectorAll('[data-l]').forEach((b) => (b.onclick = () => startLogin(b.dataset.l)));
		lastHtml = '';
		return;
	}
	const ready = connected && obsOnline && st;
	const live = st && st.streaming, rec = st && st.recording;
	let h = '<header><img class="logo" src="/regia/icon-180.png" alt=""><div class="title"><b>' + esc(channel ? channel.name : '') + '</b><span>' +
		(connected ? (obsOnline ? 'OBS collegato' : 'OBS non è aperto') : 'Collegamento…') + '</span></div>';
	if (live) h += '<span class="badge live">LIVE</span>';
	if (rec) h += '<span class="badge rec">REC</span>';
	if (st && st.emergency) h += '<span class="badge warn">PAUSA</span>';
	h += '<button id="menu" title="Menu">☰</button></header>';
	if (ready && st.alerts && st.alerts.length) h += '<div class="alerts">' + st.alerts.map(esc).join('\\n') + '</div>';
	if (!ready) {
		app.innerHTML = h + '<div class="card"><p class="dim">' + (connected ? 'Aspetto OBS: quando il PC apre OBS col plugin, qui compare la regia.' : 'Mi collego alla regia di ' + esc(channel ? channel.name : '') + '…') + '</p>' +
			'<p class="dim small">Sei entrato come <b>' + esc(meName() || '?') + '</b> con ' + esc(platName()) + '. OBS deve avere il plugin collegato allo stesso account' + (channels.length > 1 ? '; i canali dove sei regista li scegli dal menu ☰' : '') + '.</p></div>';
		bindHeader(); lastHtml = ''; chatCard(''); sideBox(''); return;
	}
	// --- i riquadri (si mettono insieme sotto, in colonna sul telefono o come in OBS sul PC)
	let cOnda = '<div class="card"><h3>In onda<span class="sp"></span><button id="pvq" title="Qualità dell\\'anteprima">⚙</button><button id="pvt">' + (previewOn ? 'Nascondi anteprima' : 'Mostra anteprima') + '</button><button id="fs">Schermo intero</button></h3>';
	if (previewOn) cOnda += '<div class="preview" id="pvslot"><span>Anteprima in arrivo…</span></div>';
	cOnda += controlsRow();
	cOnda += '</div>';
	let cInter = '';
	if (can('intercom') || (channel && channel.own)) {
		const others = icDevices.filter((d) => d.id !== icMe);
		const hearing = others.filter((d) => d.canHear);
		cInter = '<div class="card" style="margin-top:12px"><h3>Interfono<span class="sp"></span>' + (icFrom && Date.now() - icFromAt < 1500 ? '<span class="badge ok">' + esc(icFrom) + ' parla</span>' : '') + '</h3>' +
			'<select id="ictgt"><option value="all">' + (wide ? 'Tutti' : 'Tutti quelli che ascoltano') + ' (' + hearing.length + ')</option>' + others.map((d) => '<option value="' + esc(d.id) + '"' + (d.id === icTarget ? ' selected' : '') + (d.canHear ? '' : ' disabled') + '>' + esc(d.label) + (d.canHear ? '' : ' · ' + esc(d.why || 'non ascolta')) + '</option>').join('') + '</select>' +
			icOutputSelect() +
			'<button id="ptt" class="' + (icTalking ? 'live' : 'main') + '" style="width:100%;margin-top:8px;min-height:64px;font-size:17px;user-select:none;-webkit-user-select:none;touch-action:none">' + (icTalking ? '● Stai parlando… lascia per finire' : 'Tieni premuto per parlare') + '</button><div class="meter" style="visibility:hidden"><i id="pttlv"></i></div>' +
			'<label style="display:flex;gap:8px;align-items:center;margin-top:10px" class="small"><input type="checkbox" id="iclisten"' + (icListen ? ' checked' : '') + '> ' + (wide ? 'Ascolto qui (con le cuffie)' : 'Ascolta l\\'interfono qui: ho le cuffie (con l\\'altoparlante la voce finirebbe nei microfoni)') + '</label></div>';
	}
	let cScene = '';
	if (can('scenes')) {
		const L = layout();
		cScene = '<div class="card" style="margin-top:12px"><h3>Scene<span class="sp"></span><button id="arr">Sistema i tasti</button></h3><div class="scenes ' + (L.size || 'm') + '">' + sceneButtons() + '</div></div>';
	}
	let cAudio = '';
	if (can('audio') && (st.audio || []).length) {
		cAudio = '<div class="card" style="margin-top:12px"><h3>Audio</h3>';
		if (wide) {
			// mixer verticale, come in OBS
			cAudio += '<div class="mixer">';
			for (const a of st.audio) {
				const db = a.db <= -99 ? -60 : Math.max(-60, Math.min(0, a.db));
				cAudio += '<div class="ch"><div class="nm" title="' + esc(a.name) + '">' + esc(a.name) + '</div><div class="db">' + (a.muted ? 'muto' : (a.db <= -99 ? '-∞' : a.db.toFixed(1)) + ' dB') + '</div>' +
					'<div class="fad"><input type="range" min="-60" max="0" step="0.5" value="' + db + '" data-vol="' + esc(a.name) + '"><div class="vmeter"><i data-lvv="' + esc(a.name) + '"></i></div></div>' +
					'<label class="sw"><input type="checkbox" data-mute="' + esc(a.name) + '"' + (a.muted ? '' : ' checked') + '><span></span></label></div>';
			}
			cAudio += '</div>';
		} else {
			cAudio += '<div class="list">';
			for (const a of st.audio) {
				const db = a.db <= -99 ? -60 : Math.max(-60, Math.min(0, a.db));
				cAudio += '<div class="it"><div class="n"><div>' + esc(a.name) + ' <span class="dim small">' + (a.muted ? 'muto' : (a.db <= -99 ? '-∞' : a.db.toFixed(1)) + ' dB') + '</span></div>' +
					'<input type="range" min="-60" max="0" step="0.5" value="' + db + '" data-vol="' + esc(a.name) + '"><div class="meter"><i data-lv="' + esc(a.name) + '"></i></div></div>' +
					'<label class="sw"><input type="checkbox" data-mute="' + esc(a.name) + '"' + (a.muted ? '' : ' checked') + '><span></span></label></div>';
			}
			cAudio += '</div>';
		}
		cAudio += '</div>';
	}
	let cFonti = '';
	if (can('sources') && (st.items || []).length)
		cFonti = '<div class="card" style="margin-top:12px"><h3>Fonti · ' + esc(st.current) + '</h3><div class="list">' + sourceToggles() + '</div></div>';
	let cTimer = '';
	if (can('stream') && st.timer && st.timer.active) {
		cTimer = '<div class="card" style="margin-top:12px"><h3>Timer maratona</h3><div id="tleft" class="tleft" style="font-size:32px;font-weight:800;color:var(--yellow)"></div>' +
			'<div class="row tbtn" style="margin-top:8px"><button data-tadd="60">+1 min</button><button data-tadd="300">+5 min</button><button data-tadd="-60">−1 min</button><button id="tpause">' + (st.timer.paused ? 'Riprendi' : 'Pausa') + '</button></div></div>';
	}
	let cFeed = '';
	if ((st.feed || []).length) {
		cFeed = '<div class="card feed" style="margin-top:12px"><h3>Attività</h3>';
		for (const e of st.feed.slice().reverse().slice(0, 12)) cFeed += '<div class="ev"><b>' + esc(e.name) + '</b> ' + esc(e.what) + (e.msg ? ' <span class="dim">· ' + esc(e.msg) + '</span>' : '') + '</div>';
		cFeed += '</div>';
	}
	let cPc = '';
	if (st.pc) cPc = '<div class="card" style="margin-top:12px"><h3>PC<span class="sp"></span>' + (can('stream') ? '<button id="pre">Controlla se sono pronto</button>' : '') + '</h3><div class="small dim" id="pctext"></div></div>';
	chatCard(can('chat') && channel && channel.login ? channel.login : '');

	if (fsMode) {
		// schermo intero: anteprima grande, tasti rapidi intorno che spariscono quando non muovi il mouse
		h = '<div id="fsv" class="fsv' + (fsIdle ? ' idle' : '') + '"><div class="preview" id="pvslot"><span>Anteprima in arrivo…</span></div>' +
			'<div class="ov fstop"><b>' + esc(channel ? channel.name : '') + '</b>' + (live ? '<span class="badge live">LIVE</span>' : '') + (rec ? '<span class="badge rec">REC</span>' : '') + (st.emergency ? '<span class="badge warn">PAUSA</span>' : '') +
			'<span class="sp"></span><button id="pvq" title="Qualità dell\\'anteprima">⚙</button><button id="fsx">✕ Esci dallo schermo intero</button></div>';
		if (can('sources') && (st.items || []).length) h += '<div class="ov fsside"><div class="dim small" style="margin-bottom:6px">Fonti · ' + esc(st.current) + '</div><div class="list">' + sourceToggles() + '</div></div>';
		h += '<div class="ov fsbottom">' + (can('scenes') ? '<div class="fsscenes">' + sceneButtons() + '</div>' : '') + controlsRow(true) + '</div></div>';
	} else if (wide) {
		// sotto le scene: interfono e timer affiancati, sotto il PC; le attività nella colonna accanto alla chat
		h += '<div class="wgrid"><div class="a-audio">' + cAudio + '</div><div class="a-onda">' + cOnda + '</div>' +
			'<div class="a-left">' + cScene + (cInter || cTimer ? '<div class="pair">' + cInter + cTimer + '</div>' : '') + cPc + '</div>' +
			'<div class="a-fonti">' + cFonti + '</div></div>';
		sideBox(cFeed || '<div class="card feed"><h3>Attività</h3><p class="dim small">Ancora niente: qui compaiono sub, follow, donazioni e raid.</p></div>');
	} else {
		h += cOnda + cInter + cScene + cAudio + cFonti + cTimer + cFeed + cPc;
		sideBox('');
	}
	// non ricostruire mentre si trascina un volume
	if (document.activeElement && document.activeElement.dataset && (document.activeElement.dataset.vol || document.activeElement.tagName === 'SELECT')) return;
	if (icTalking && $('#ptt')) return; // mentre parli la pagina non si ridisegna (il dito resta sul tasto)
	// Si ridisegna solo se è cambiato qualcosa di vero (scene, fonti, tasti...): i numeri che si muovono
	// (livelli audio, timer, stato del PC) si aggiornano al loro posto. Così i clic non vanno persi.
	if (h !== lastHtml) {
		lastHtml = h;
		app.innerHTML = h;
		bindHeader();
		bind();
	}
	live2();
}
let lastHtml = '';
// anteprima: un'unica immagine che resta sempre la stessa (si sposta nel suo posto, non si ricrea)
const pvImg = document.createElement('img');
pvImg.id = 'pv'; pvImg.alt = ''; pvImg.style.display = 'none';
function live2() {
	const slot = $('#pvslot');
	if (slot && pvImg.parentNode !== slot) slot.prepend(pvImg);
	if (!st) return;
	for (const a of st.audio || []) {
		const el = document.querySelector('[data-lv="' + CSS.escape(a.name) + '"]');
		const pct = (a.level <= -60 ? 0 : Math.round((a.level + 60) / 60 * 100)) + '%';
		if (el) el.style.width = pct;
		const ev = document.querySelector('[data-lvv="' + CSS.escape(a.name) + '"]');
		if (ev) ev.style.height = pct;
	}
	const tl = $('#tleft');
	if (tl && st.timer) tl.textContent = fmtTime(st.timer.remaining);
	const pt = $('#pctext');
	if (pt && st.pc) {
		const pc = st.pc;
		pt.textContent = (pc.cpu >= 0 ? 'Processore ' + Math.round(pc.cpu) + '% · ' : '') + (pc.ram_percent != null ? 'Memoria ' + pc.ram_percent + '% · ' : '') +
			(pc.gpu_temp != null ? 'Scheda video ' + pc.gpu_temp + ' °C, ' + pc.gpu_use + '% · ' : '') + Math.round(pc.fps || 0) + ' FPS';
	}
}
// Attività accanto alla chat (sul PC largo): si ridisegna solo se cambia
let sideHtml = null;
function sideBox(html) {
	if (html === sideHtml) return;
	sideHtml = html;
	$('#side').innerHTML = html;
}
// Chat: una scheda fuori dalla parte che si ridisegna, così la pagina della chat non si ricarica mai
let chatLogin = null;
function chatCard(login) {
	const box = $('#chatbox');
	if (login === chatLogin) return;
	chatLogin = login;
	if (!login) { box.innerHTML = ''; return; }
	box.innerHTML = '<div class="card" style="margin-top:12px"><h3>Chat</h3><iframe class="chat" src="/v1/chat?ro=1&channel=' + encodeURIComponent(login) + '"></iframe>' +
		'<div class="row" style="margin-top:8px"><input id="chatin" placeholder="Scrivi in chat…" style="flex:3;font:inherit;background:var(--card2);color:var(--text);border:1px solid var(--line);border-radius:12px;padding:10px"><button id="chatgo" class="main">Invia</button></div></div>';
	const go = () => { const i = $('#chatin'); if (i.value.trim()) { send({ cmd: 'chat_send', text: i.value.trim() }); i.value = ''; } };
	$('#chatgo').onclick = go;
	$('#chatin').onkeydown = (e) => { if (e.key === 'Enter') go(); };
}

function bindHeader() {
	const m = $('#menu');
	if (m) m.onclick = openMenu;
}
function bind() {
	const on = (id, f) => { const e = $('#' + id); if (e) e.onclick = f; };
	on('pvt', () => { previewOn = !previewOn; render(); });
	on('fs', fsEnter);
	on('fsx', fsExit);
	on('pvq', openQuality);
	on('go', () => { const live = st.streaming; if (confirm(live ? 'Fermare la diretta?' : 'Avviare la diretta?')) send({ cmd: 'stream', on: !live }); });
	on('rec', () => send({ cmd: 'record', on: !st.recording }));
	on('pause', () => send({ cmd: 'emergency', on: !st.emergency }));
	on('mute', () => send({ cmd: 'mic_main', muted: !(st.micMain || {}).muted }));
	on('arr', openArrange);
	const ptt = $('#ptt');
	if (ptt) {
		ptt.onpointerdown = (e) => { e.preventDefault(); try { ptt.setPointerCapture(e.pointerId); } catch (x) {} icWant = true; icStart(); };
		ptt.onpointerup = ptt.onpointercancel = () => icStop();
		ptt.oncontextmenu = (e) => e.preventDefault();
	}
	const tg = $('#ictgt');
	if (tg) { tg.value = icDevices.some((d) => d.id === icTarget) ? icTarget : 'all'; tg.onchange = () => { icTarget = tg.value; store('pb_ic_target', icTarget); }; }
	const io = $('#icout');
	if (io) io.onchange = () => send({ cmd: 'ic_output', id: io.value });
	const il = $('#iclisten');
	if (il) il.onchange = () => { icListen = il.checked; store('pb_ic_listen', icListen); if (icListen) icAudio(); icReady(); };
	on('pre', () => { toast('Controllo in corso sul PC…'); send({ cmd: 'precheck' }); });
	on('tpause', () => send({ cmd: 'timer', action: st.timer.paused ? 'resume' : 'pause' }));
	document.querySelectorAll('[data-scene]').forEach((b) => (b.onclick = () => send({ cmd: 'scene', name: b.dataset.scene })));
	document.querySelectorAll('[data-tadd]').forEach((b) => (b.onclick = () => send({ cmd: 'timer', action: 'add', seconds: Number(b.dataset.tadd) })));
	document.querySelectorAll('[data-mute]').forEach((c) => (c.onchange = () => send({ cmd: 'mute', source: c.dataset.mute, muted: !c.checked })));
	document.querySelectorAll('[data-item]').forEach((c) => (c.onchange = () => send({ cmd: 'item', scene: st.current, id: Number(c.dataset.item), name: c.dataset.iname, visible: c.checked })));
	document.querySelectorAll('[data-vol]').forEach((r) => {
		let t = 0;
		r.oninput = () => { if (Date.now() - t > 120) { t = Date.now(); send({ cmd: 'volume', source: r.dataset.vol, db: Number(r.value) }); } };
		r.onchange = () => { send({ cmd: 'volume', source: r.dataset.vol, db: Number(r.value) }); r.blur(); };
	});
}

// ---------------------------------------------------------------- finestre
function dialog(html, bindFn) {
	const d = $('#dlg');
	d.innerHTML = html + '<div class="row" style="margin-top:14px"><button id="dclose">Chiudi</button></div>';
	$('#dclose', d).onclick = () => d.close();
	if (bindFn) bindFn(d);
	if (!d.open) d.showModal();
}
function openMenu() {
	let h = '<h3 style="margin-top:0">Account</h3><div class="acct">' + (mePic() ? '<img src="' + esc(mePic()) + '" alt="">' : '') +
		'<div style="flex:1;min-width:0">Sei entrato come <b>' + esc(meName() || '?') + '</b><div class="dim small">con ' + esc(platName()) + '</div></div></div>' +
		'<button id="swap" style="width:100%;margin-bottom:14px">Cambia account</button><h3>Regie</h3>';
	for (const c of channels) h += '<button data-ch="' + esc(c.owner) + '" style="width:100%;margin-bottom:6px;text-align:left' + (channel && c.owner === channel.owner ? ';border-color:var(--yellow)' : '') + '">' + esc(c.name) + ' <span class="dim small">· ' + (c.own ? 'il tuo canale' : 'sei regista') + '</span></button>';
	h += '<p class="dim small">Per essere regista di un canale, il proprietario deve aggiungerti nella sua lista dei registi.</p><button id="out" style="width:100%">Esci dall\\'account</button>';
	dialog(h, (d) => {
		d.querySelectorAll('[data-ch]').forEach((b) => (b.onclick = () => { channel = channels.find((c) => c.owner === b.dataset.ch); store('pb_channel', channel.owner); st = null; layouts = {}; d.close(); backoff = 1000; connect(); }));
		$('#out', d).onclick = logout;
		$('#swap', d).onclick = logout; // si torna alla scelta: Twitch mostra l'account e «Non sei tu?»
	});
}
function showPrecheck(items) {
	const red = items.filter((i) => i.status === 'red').length, yellow = items.filter((i) => i.status === 'yellow').length;
	const col = { green: '#3CDC8C', yellow: '#FFC83D', red: '#FF4D6A', grey: '#6B6F7E' };
	let h = '<h3 style="margin-top:0">' + (red ? red + ' problemi da sistemare prima di partire' : yellow ? 'Puoi partire, ma guarda gli avvisi' : 'Tutto pronto: puoi andare in live') + '</h3>';
	for (const i of items) h += '<div class="chk"><span class="dot" style="background:' + (col[i.status] || col.grey) + ';margin-top:5px"></span><div><b>' + esc(i.label) + '</b><div class="dim small">' + esc(i.detail) + '</div></div></div>';
	h += '<div class="row" style="margin-top:10px"><button id="again">Ricontrolla</button>' + (red + yellow ? '<button id="ask" class="main">Chiedi a Claude</button>' : '') + '</div>';
	dialog(h, (d) => {
		$('#again', d).onclick = () => send({ cmd: 'precheck' });
		const a = $('#ask', d);
		if (a) a.onclick = () => {
			const words = { green: 'OK', yellow: 'AVVISO', red: 'PROBLEMA', grey: 'NON VERIFICATO' };
			send({ cmd: 'assistant_ask', text: 'Ho fatto il controllo prima della live. Spiegami in modo semplice cosa non va e come lo sistemo, partendo dai problemi rossi:\\n\\n' + items.map((i) => '[' + words[i.status] + '] ' + i.label + ': ' + i.detail).join('\\n') });
			toast('Domanda mandata all\\'assistente sul PC.');
		};
	});
}
function openArrange() {
	const coll = st.collection || '';
	const L = JSON.parse(JSON.stringify(layout()));
	const names = st.scenes || [], ids = st.sceneIds || [];
	let rows = scenesOrderedAll(L, names, ids);
	const hidden = new Set(L.hidden || []), colors = L.colors || {}, hiddenItems = new Set(L.hiddenItems || []);
	let size = L.size || 'm';
	const COLORS = [['', 'Normale'], ['#FF4D6A', 'Rosso'], ['#FF9F1A', 'Arancione'], ['#FFC83D', 'Giallo'], ['#3CDC8C', 'Verde'], ['#4DA3FF', 'Azzurro'], ['#B07CFF', 'Viola']];
	function draw(d) {
		let h = '<h3 style="margin-top:0">Tasti della regia · ' + esc(coll) + '</h3><p class="dim small">Uguale per tutti i registi. Una disposizione per ogni raccolta di scene di OBS.</p>' +
			'<label class="dim small">Grandezza dei tasti</label><select id="asize"><option value="s">Piccoli</option><option value="m">Medi</option><option value="l">Grandi</option></select><div style="margin-top:10px">';
		rows.forEach((s, i) => {
			h += '<div class="chk" style="align-items:center"><button data-up="' + i + '"' + (i ? '' : ' disabled') + ' style="min-width:40px">▲</button><button data-dn="' + i + '"' + (i < rows.length - 1 ? '' : ' disabled') + ' style="min-width:40px">▼</button>' +
				'<label style="flex:1;display:flex;gap:8px;align-items:center"><input type="checkbox" data-show="' + esc(s.id) + '"' + (hidden.has(s.id) ? '' : ' checked') + '>' + esc(s.name) + '</label>' +
				'<select data-col="' + esc(s.id) + '" style="width:auto">' + COLORS.map(([c, n]) => '<option value="' + c + '"' + ((colors[s.id] || '') === c ? ' selected' : '') + '>' + n + '</option>').join('') + '</select></div>';
		});
		h += '</div>';
		if ((st.items || []).length) {
			h += '<p class="dim small" style="margin-top:12px">Fonti della scena in onda da mostrare nella regia</p>';
			for (const it of st.items) h += '<label class="chk"><input type="checkbox" data-hi="' + esc(it.name) + '"' + (hiddenItems.has(it.name) ? '' : ' checked') + '>' + esc(it.name) + '</label>';
		}
		h += '<div class="row" style="margin-top:12px"><button id="areset">Come in OBS</button><button id="asave" class="main">Salva</button></div>';
		d.innerHTML = h + '<div class="row" style="margin-top:8px"><button id="dclose">Annulla</button></div>';
		$('#dclose', d).onclick = () => d.close();
		$('#asize', d).value = size;
		$('#asize', d).onchange = (e) => (size = e.target.value);
		d.querySelectorAll('[data-up]').forEach((b) => (b.onclick = () => { const i = +b.dataset.up; rows.splice(i - 1, 0, rows.splice(i, 1)[0]); draw(d); }));
		d.querySelectorAll('[data-dn]').forEach((b) => (b.onclick = () => { const i = +b.dataset.dn; rows.splice(i + 1, 0, rows.splice(i, 1)[0]); draw(d); }));
		d.querySelectorAll('[data-show]').forEach((c) => (c.onchange = () => (c.checked ? hidden.delete(c.dataset.show) : hidden.add(c.dataset.show))));
		d.querySelectorAll('[data-col]').forEach((c) => (c.onchange = () => (c.value ? (colors[c.dataset.col] = c.value) : delete colors[c.dataset.col])));
		d.querySelectorAll('[data-hi]').forEach((c) => (c.onchange = () => (c.checked ? hiddenItems.delete(c.dataset.hi) : hiddenItems.add(c.dataset.hi))));
		const save = (out) => { layouts[coll] = out; ws && ws.send(JSON.stringify({ t: 'layout_set', collection: coll, layout: out })); d.close(); render(); };
		$('#asave', d).onclick = () => save({ order: rows.map((r) => r.id), hidden: [...hidden], colors, hiddenItems: [...hiddenItems], size });
		$('#areset', d).onclick = () => save({});
	}
	const d = $('#dlg');
	draw(d);
	if (!d.open) d.showModal();
}
function scenesOrderedAll(L, names, ids) {
	const all = names.map((n, i) => ({ id: ids[i] || n, name: n, i }));
	const pos = new Map((L.order || []).map((id, i) => [id, i]));
	return all.sort((a, b) => (pos.has(a.id) ? pos.get(a.id) : 1e4 + a.i) - (pos.has(b.id) ? pos.get(b.id) : 1e4 + b.i));
}

// ---------------------------------------------------------------- avvio
(async () => {
	await finishLoginFromUrl();
	if (session && !(await token())) saveSession(null);
	render();
	if (!session) return;
	await loadChannels();
	if (channel) { store('pb_channel', channel.owner); connect(); }
	setInterval(() => { if (connected && st && document.visibilityState === 'visible' && !(document.activeElement && document.activeElement.dataset && document.activeElement.dataset.vol)) render(); }, 1000);
})();
</script>
</body>
</html>`;
