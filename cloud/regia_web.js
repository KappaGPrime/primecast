import { i18nScript } from './i18n.js';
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
	const html = PAGE.replace('__SUPABASE_URL__', env.SUPABASE_URL).replace('__SUPABASE_KEY__', env.SUPABASE_KEY)
		.replace(/<\/body>(?![\s\S]*<\/body>)/, () => i18nScript() + '</body>'); // nella lingua del browser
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
.a-audio{grid-area:audio;align-self:stretch;display:flex;flex-direction:column}.a-audio .card:first-child{flex:1}
.tbar{width:100%;display:flex;align-items:center;gap:10px;text-align:left;margin-bottom:10px;padding:8px 14px;border-radius:14px;border:1px solid rgba(255,255,255,.10);background:rgba(255,255,255,.04)}.tbar .tt{flex:1;min-width:0;display:flex;flex-direction:column}.tbar b{font-size:13px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}.tbar .tt span{font-size:11px;color:#9C9CAC}
.psq{flex:0 0 52px!important;width:52px;min-width:52px;padding:0;display:grid;place-items:center;border:1.5px solid #FF9F1A!important;background:rgba(255,159,26,.14)!important;color:#FF9F1A}.psq.on{background:#FF9F1A!important;color:#14110A}
.psq.pop{animation:pbpop .42s cubic-bezier(.34,1.8,.64,1)}@keyframes pbpop{from{transform:scale(.3);opacity:0}to{transform:scale(1);opacity:1}}
button{transition:transform .26s cubic-bezier(.34,1.8,.64,1),background-color .2s,border-color .2s}button:active:not(:disabled){transform:scale(.95);transition-duration:.08s}
.music{border:1px solid rgba(255,255,255,.09)}.music select{width:auto;max-width:140px;padding:4px 8px;font-size:13px}
.mrow{display:flex;align-items:center;gap:12px}.mcover{width:44px;height:44px;border-radius:10px;flex:none;overflow:hidden;background:linear-gradient(135deg,#FF7A59,#8A3FFC 60%,#1E1B2E);box-shadow:0 4px 14px rgba(0,0,0,.4)}.mcover img{width:100%;height:100%;object-fit:cover;display:block}
.mtxt{flex:1;min-width:0;display:flex;flex-direction:column}.mtxt b{font-size:14px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}.mtxt span{font-size:12px;color:#9C9CAC;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.mbtn{width:36px;height:36px;min-height:0;padding:0;border-radius:50%;border:0;background:transparent;color:#F4F4F7;display:grid;place-items:center;flex:none}.mbtn:disabled{opacity:.35}.mbtn.mplay{width:42px;height:42px;background:#FFC83D;color:#14110A}
.mprog{margin-top:12px;height:5px;border-radius:3px;background:rgba(255,255,255,.1);overflow:hidden}.mprog i{display:block;height:5px;background:#F4F4F7;width:0}
.mtime{display:flex;justify-content:space-between;margin-top:5px;font-size:11px;color:#9C9CAC}
.mvol{display:flex;align-items:center;gap:10px;margin-top:12px}.mvol input{flex:1;accent-color:#FFC83D}.mvol span{font-size:13px;color:#9C9CAC;width:36px;text-align:right}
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
.posov{position:absolute;inset:0;z-index:2;touch-action:none}
.pbox{position:absolute;border:1px dashed rgba(255,255,255,.5);box-sizing:border-box;cursor:pointer}
.pbox span{position:absolute;left:0;top:0;font-size:11px;background:rgba(0,0,0,.7);padding:1px 5px;border-radius:0 0 6px 0;white-space:nowrap;display:none}
.pbox:hover span,.pbox.sel span{display:block}
.pbox.sel{border:2px solid var(--yellow);background:rgba(255,200,61,.10);cursor:move}
.pbox.lk{border-color:rgba(255,128,152,.7);cursor:not-allowed}
.card h3.ondah{display:grid;grid-template-columns:1fr auto 1fr;align-items:center}
.ondah .ondar{display:flex;gap:8px;justify-content:flex-end}
.card h3 .chbtn{border-color:rgba(255,200,61,.5);color:var(--yellow);font-weight:700;padding:4px 16px}
.xrow button{font-size:13px}
.studio2{display:grid;grid-template-columns:1fr auto 1fr;gap:10px;align-items:center}
.trcol{display:flex;align-items:center}
.trcol button{min-height:60px;padding:8px 14px;font-weight:700}
.scenes button.next{border:2px solid var(--green);background:rgba(60,220,140,.12)}
.postools{display:flex;flex-wrap:wrap;gap:6px;align-items:center;margin-top:10px}
.postools button{min-height:34px;padding:4px 10px;font-size:13px}
.postools .sp{flex:1}
button.mini{min-height:30px;padding:2px 8px;font-size:13px;border-radius:10px}
.inp{width:100%;font:inherit;background:var(--card2);color:var(--text);border:1px solid var(--line);border-radius:12px;padding:10px}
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
let layouts = {}, previewUrl = null, previewAt = 0, previewOn = true, backoff = 1000, gen = 0, pending = new Map(), chatReq = new Set(), reqId = 0;
const can = (p) => !!perms[p];
const pvText = () => (can('preview') ? 'Anteprima in arrivo…' : "Il proprietario non ti ha dato l'anteprima.");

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
	const tag = b.length < 8 ? '' : String.fromCharCode(b[0], b[1], b[2], b[3]);
	if (tag === 'PBTP') {
		const u2 = URL.createObjectURL(new Blob([b.subarray(4)], { type: 'image/jpeg' }));
		const old = studioImg.src; studioImg.src = u2; studioImg.style.display = 'block';
		if (old && old.startsWith('blob:')) URL.revokeObjectURL(old);
		return;
	}
	if (tag !== 'PBTH') return;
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
		case 'state': st = m; obsOnline = true; stAt = Date.now(); break;
		case 'music_art': musicArt = { key: m.key, img: m.img }; break;
		case 'obs': obsOnline = !!m.online; if (!m.online) st = null; break;
		case 'layouts': layouts = m.data || {}; break;
		case 'props': showProps(m); return;
		case 'result': {
			const done = pending.get(m.id); if (done) { pending.delete(m.id); done(m); }
			if (quietReq.delete(m.id)) { if (m.ok && m.title !== undefined) { chTitle = { title: m.title || '', game: m.game || '' }; render(); } return; }
			if (chatReq.delete(m.id)) return; // risposte alla chat: le mostra la chat stessa
			if (!m.ok) toast('Comando non riuscito: ' + (m.error || ''));
			else if (m.precheck) showPrecheck(m.precheck);
			else if (m.chatSent) toast('Messaggio inviato in chat');
			else if (m.assistant !== undefined) { asLog.push('<b>Assistente</b>: ' + esc(m.assistant)); if (openAssistant.draw) openAssistant.draw(); }
			else if (m.assistantDone) { const b = $('#asgo'); if (b) b.disabled = false; }
			else if (m.title !== undefined) fillChannel(m);
			else if (m.channelSaved) toast('Titolo e categoria aggiornati');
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
	return id;
}
// Titolo e categoria per la barra sopra l'anteprima: chiesti al PC in silenzio (niente errori a schermo)
let chTitle = null, chAskAt = 0, quietReq = new Set();
function askTitle() {
	if (!can('stream') || !ws || ws.readyState !== 1 || Date.now() - chAskAt < 120000) return;
	chAskAt = Date.now();
	const id = send({ cmd: 'channel_get' });
	if (id) quietReq.add(id);
}
// ---------------------------------------------------------------- interfono
// Tieni premuto per parlare: la voce va solo al dispositivo scelto e solo se lì è in cuffia.
let icDevices = [], icMe = '', icTarget = store('pb_ic_target') || 'all', icListen = !!store('pb_ic_listen');
let icCtx = null, icStream = null, icNode = null, icSrc = null, icTalking = false, icWant = false, icSeq = 0, icBuf = [], icNext = 0, icFrom = '', icFromAt = 0;
function icReady() { if (ws && ws.readyState === 1) ws.send(JSON.stringify({ t: 'ic_ready', canHear: icListen, why: icListen ? '' : 'ascolto spento' })); }
function icAudio() { if (!icCtx) icCtx = new (window.AudioContext || window.webkitAudioContext)(); if (icCtx.state === 'suspended') icCtx.resume(); return icCtx; }
function b64(i16) { const u8 = new Uint8Array(i16.buffer); let s = ''; for (let i = 0; i < u8.length; i += 0x8000) s += String.fromCharCode.apply(null, u8.subarray(i, i + 0x8000)); return btoa(s); }
// Il tasto cambia subito aspetto mentre lo tieni premuto (la pagina non si ridisegna mentre parli)
let pttMode = 'idle';
function pttLook(mode) {
	pttMode = mode;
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
		if ((previewOn || fsMode) && obsOnline && can('preview')) ws.send(JSON.stringify({ t: 'preview', w: pvW }));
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
// ---------------------------------------------------------------- posizioni: spostare le fonti sull'anteprima (come nell'app)
let posMode = false, posSel = null, posDrag = null, posGhost = null, posPend = { dx: 0, dy: 0 }, posFlushAt = 0, posFlushT = 0, posWheelAt = 0;
function isStudio() { return !!(st && st.studioMode && st.previewScene); }
function editScene() { return isStudio() ? st.previewScene : st.current; }
function editItems() { return (st && (isStudio() ? st.previewItems : st.items)) || []; }
function posItems() { return editItems().filter((i) => i.visible && i.box); }
function posItem() { return posItems().find((i) => i.id === posSel) || null; }
function posCmd(cmd, extra) {
	const it = posItem();
	if (!it) { toast("Scegli prima una fonte: cliccala sull'anteprima."); return; }
	send(Object.assign({ cmd: cmd, scene: editScene(), id: it.id, name: it.name }, extra || {}));
}
function posFlush(force) {
	const now = Date.now();
	if (!force && now - posFlushAt < 70) { clearTimeout(posFlushT); posFlushT = setTimeout(() => posFlush(true), 75); return; }
	const dx = Math.round(posPend.dx), dy = Math.round(posPend.dy);
	if (!dx && !dy) return;
	posFlushAt = now; posPend.dx -= dx; posPend.dy -= dy;
	posCmd('move', { dx: dx, dy: dy });
}
// dove sta la tela di OBS dentro il riquadro dell'anteprima
function posGeom() {
	const slot = $('#pvslot');
	if (!slot || !st) return null;
	const r = slot.getBoundingClientRect(), cv = st.canvas || [1920, 1080];
	const k = Math.min(r.width / cv[0], r.height / cv[1]);
	return { k: k, ox: (r.width - cv[0] * k) / 2, oy: (r.height - cv[1] * k) / 2 };
}
function posDraw() {
	const slot = $('#pvslot');
	let ov = $('#posov');
	if (!posMode || !st || !slot || (fsMode && isStudio())) { if (ov) ov.remove(); return; }
	if (!ov || ov.parentNode !== slot) { if (ov) ov.remove(); ov = document.createElement('div'); ov.id = 'posov'; ov.className = 'posov'; slot.appendChild(ov); posBind(ov); }
	const g = posGeom();
	if (!g) return;
	const items = posItems();
	if (posSel != null && !items.some((i) => i.id === posSel)) posSel = null;
	if (posGhost && (Date.now() > posGhost.until)) posGhost = null;
	let h = '';
	for (const it of items.slice().reverse()) { // la prima dell'elenco è quella più in alto: si disegna per ultima
		const b = it.box;
		let x = b[0], y = b[1];
		if (posDrag && posDrag.id === it.id) { x = posDrag.bx + posDrag.mx; y = posDrag.by + posDrag.my; }
		else if (posGhost && posGhost.id === it.id) {
			if (Math.abs(b[0] - posGhost.x) < 3 && Math.abs(b[1] - posGhost.y) < 3) posGhost = null;
			else { x = posGhost.x; y = posGhost.y; }
		}
		h += '<div class="pbox' + (it.id === posSel ? ' sel' : '') + (it.locked ? ' lk' : '') + '" data-pid="' + it.id + '" style="left:' + (g.ox + x * g.k).toFixed(1) + 'px;top:' + (g.oy + y * g.k).toFixed(1) + 'px;width:' + (b[2] * g.k).toFixed(1) + 'px;height:' + (b[3] * g.k).toFixed(1) + 'px"><span>' + esc(it.name) + (it.locked ? ' 🔒' : '') + '</span></div>';
	}
	if (ov.innerHTML !== h) ov.innerHTML = h;
	const nm = $('#posname');
	if (nm) { const it = posItem(); nm.textContent = it ? it.name + (it.locked ? ' 🔒' : '') : "nessuna: clicca una fonte sull'anteprima"; }
}
function posBind(ov) {
	ov.addEventListener('pointerdown', (e) => {
		const el = e.target.closest('[data-pid]');
		e.preventDefault();
		if (!el) { posSel = null; posDraw(); return; }
		posSel = Number(el.dataset.pid);
		const it = posItem();
		if (it && it.locked) toast('Ha il lucchetto: premi «🔒 Lucchetto» per sbloccarla.');
		else if (it) { posDrag = { id: it.id, x: e.clientX, y: e.clientY, bx: it.box[0], by: it.box[1], mx: 0, my: 0 }; try { ov.setPointerCapture(e.pointerId); } catch (x) {} }
		posDraw();
	});
	ov.addEventListener('pointermove', (e) => {
		if (!posDrag) return;
		const g = posGeom();
		if (!g) return;
		const dx = (e.clientX - posDrag.x) / g.k, dy = (e.clientY - posDrag.y) / g.k;
		posPend.dx += dx - posDrag.mx; posPend.dy += dy - posDrag.my;
		posDrag.mx = dx; posDrag.my = dy;
		posDraw(); posFlush(false);
	});
	const end = () => {
		if (!posDrag) return;
		posFlush(true);
		posGhost = { id: posDrag.id, x: posDrag.bx + posDrag.mx, y: posDrag.by + posDrag.my, until: Date.now() + 2500 };
		posDrag = null;
		posDraw();
	};
	ov.addEventListener('pointerup', end);
	ov.addEventListener('pointercancel', end);
	ov.addEventListener('wheel', (e) => {
		if (posSel == null) return;
		e.preventDefault();
		if (Date.now() - posWheelAt < 90) return;
		posWheelAt = Date.now();
		posCmd('scale', { factor: e.deltaY < 0 ? 1.05 : 1 / 1.05 });
	}, { passive: false });
}
document.addEventListener('keydown', (e) => {
	if (!posMode || posSel == null) return;
	const tag = (document.activeElement && document.activeElement.tagName) || '';
	if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') return;
	const s = e.shiftKey ? 10 : 1;
	const d = { ArrowLeft: [-s, 0], ArrowRight: [s, 0], ArrowUp: [0, -s], ArrowDown: [0, s] }[e.key];
	if (!d) return;
	e.preventDefault();
	posPend.dx += d[0]; posPend.dy += d[1]; posFlush(false);
});
function posButton() {
	if (!can('sources') || (fsMode && isStudio())) return '';
	return '<button id="posb" class="' + (posMode ? 'on-orange' : '') + '" style="min-height:30px;padding:4px 10px;font-size:12px;text-transform:none;letter-spacing:0">✥ ' + (posMode ? 'Fine posizioni' : 'Posiziona') + '</button>';
}
function posTools() {
	return '<div class="postools"><span class="small">Fonte: <b id="posname"></b></span><span class="sp"></span>' +
		'<button data-pos="lock">🔒 Lucchetto</button><button data-pos="smaller">− Più piccola</button><button data-pos="bigger">+ Più grande</button>' +
		'<button data-pos="center">Al centro</button><button data-pos="cx">Centro ↔</button><button data-pos="cy">Centro ↕</button><button data-pos="props">⚙ Proprietà</button></div>' +
		'<div class="dim small" style="margin-top:6px">Clicca una fonte sull\\'anteprima e trascinala. Rotellina del mouse: più grande o più piccola. Frecce della tastiera: 1 pixel (con Maiusc 10).</div>';
}
function posAction(a) {
	const it = posItem();
	if (a === 'props') { if (it) openProps(it.name); else toast("Scegli prima una fonte: cliccala sull'anteprima."); return; }
	if (a === 'lock') { if (it) send({ cmd: 'lock', scene: editScene(), id: it.id, name: it.name, locked: !it.locked }); else toast("Scegli prima una fonte: cliccala sull'anteprima."); return; }
	if (a === 'bigger') posCmd('scale', { factor: 1.05 });
	else if (a === 'smaller') posCmd('scale', { factor: 1 / 1.05 });
	else if (a === 'center') posCmd('center');
	else if (a === 'cx') posCmd('center', { axis: 'x' });
	else if (a === 'cy') posCmd('center', { axis: 'y' });
}

// ---------------------------------------------------------------- proprietà delle fonti (come nell'app)
let propsSource = '';
function openProps(name) {
	propsSource = name;
	dialog('<h3 style="margin-top:0">' + esc(name) + '</h3><div id="propsbox" class="dim">Carico le proprietà…</div>');
	send({ cmd: 'props', source: name });
}
function showProps(m) {
	const box = $('#propsbox');
	if (!box || m.source !== propsSource) return;
	if (box.contains(document.activeElement)) return; // stai scrivendo: non si ridisegna
	const list = m.list || [];
	if (!list.length) { box.innerHTML = 'Questa fonte non ha proprietà da cambiare da qui.'; return; }
	let h = '';
	list.forEach((p, i) => {
		const dis = p.enabled === false ? ' disabled' : '';
		if (p.type === 'info') h += '<p class="dim small">' + esc(p.label) + '</p>';
		else if (p.type === 'bool') h += '<div class="it"><div class="n" style="white-space:normal">' + esc(p.label) + '</div><label class="sw"><input type="checkbox" data-pi="' + i + '"' + (p.value ? ' checked' : '') + dis + '><span></span></label></div>';
		else if (p.type === 'list') {
			h += '<div class="small" style="margin-top:10px">' + esc(p.label) + '</div><select data-pi="' + i + '"' + dis + '>';
			(p.items || []).forEach((it, j) => (h += '<option value="' + j + '"' + (String(it.value) === String(p.value) ? ' selected' : '') + '>' + esc(it.label) + '</option>'));
			h += '</select>';
		} else if (p.type === 'int' || p.type === 'float' || p.type === 'text')
			h += '<div class="small" style="margin-top:10px">' + esc(p.label) + '</div><input class="inp" data-pi="' + i + '" value="' + esc(p.value) + '"' + (p.type !== 'text' ? ' inputmode="decimal"' : '') + dis + '>';
	});
	h += '<p class="dim small" style="margin-top:12px">Le modifiche vanno subito su OBS (invio o clic fuori dal campo). Colori, file e caratteri si cambiano dal PC.</p>';
	box.className = 'list';
	box.innerHTML = h;
	const set = (p, v) => send({ cmd: 'setprop', source: propsSource, name: p.name, type: p.type, format: p.format, value: v });
	box.querySelectorAll('[data-pi]').forEach((el) => {
		const p = list[Number(el.dataset.pi)];
		if (p.type === 'bool') el.onchange = () => set(p, el.checked);
		else if (p.type === 'list') el.onchange = () => set(p, p.items[Number(el.value)].value);
		else el.onchange = () => {
			if (p.type === 'text') return set(p, el.value);
			const n = Number(String(el.value).split(',').join('.'));
			if (!isNaN(n)) set(p, p.type === 'int' ? Math.round(n) : n);
		};
	});
}

// ---------------------------------------------------------------- titolo e categoria, funzioni speciali, assistente, timer, registi
function openChannel() {
	dialog('<h3 style="margin-top:0">Titolo e categoria</h3><div class="small">Titolo della live</div><input id="chtitle" class="inp"><div class="small" style="margin-top:8px">Categoria (es. Minecraft)</div><input id="chgame" class="inp">' +
		'<button id="chsave" class="main" style="width:100%;margin-top:10px">Salva titolo e categoria</button>', (d) => {
		$('#chsave', d).onclick = () => {
			const t = $('#chtitle', d).value.trim(), g = $('#chgame', d).value.trim();
			send({ cmd: 'channel_set', title: t, game: g }, (r) => { if (r.ok) { chTitle = { title: t, game: g }; render(); } });
			d.close();
		};
	});
	send({ cmd: 'channel_get' });
}
function fillChannel(m) {
	const t = $('#chtitle'), g = $('#chgame');
	if (t && !t.value) t.value = m.title || '';
	if (g && !g.value) g.value = m.game || '';
}
let asLog = [];
function openAssistant() {
	const draw = () => { const l = $('#aslog'); if (l) { l.innerHTML = (asLog.length ? asLog : ['<span class="dim">Scrivi cosa non va in OBS: l\\'assistente controlla il PC e ti risponde.</span>']).join('<br><br>'); l.scrollTop = l.scrollHeight; } };
	dialog('<h3 style="margin-top:0">Assistente</h3><div id="aslog" style="max-height:340px;overflow:auto;white-space:pre-wrap"></div><textarea id="asin" class="inp" rows="2" placeholder="es. la webcam è nera" style="margin-top:10px"></textarea><button id="asgo" class="main" style="width:100%;margin-top:8px">Invia</button>', (d) => {
		draw();
		$('#asgo', d).onclick = () => {
			const t = $('#asin', d).value.trim();
			if (!t) return;
			asLog.push('<b>Tu</b>: ' + esc(t)); $('#asin', d).value = ''; $('#asgo', d).disabled = true; draw();
			send({ cmd: 'assistant_ask', text: t });
		};
	});
	openAssistant.draw = draw;
}
function parseDur(raw) {
	let s = String(raw || '').toLowerCase().split(' ').join('').split(',').join('.');
	if (!s) return null;
	let sign = 1;
	if (s[0] === '+' || s[0] === '-') { if (s[0] === '-') sign = -1; s = s.slice(1); }
	let total = 0, num = '', any = false;
	for (const c of s) {
		if ((c >= '0' && c <= '9') || c === '.') { num += c; continue; }
		const k = { h: 3600, m: 60, s: 1 }[c];
		if (!k || !num) return null;
		total += Number(num) * k; num = ''; any = true;
	}
	if (num) { total += Number(num) * 60; any = true; }
	return any && isFinite(total) ? sign * total : null;
}
function openTimer() {
	const t = st && st.timer;
	let h = '<h3 style="margin-top:0">Timer maratona</h3><div id="tleft2" style="font-size:34px;font-weight:800;color:var(--yellow);text-align:center"></div>';
	h += '<button id="tp2" style="width:100%;margin-top:8px">' + (t && t.paused ? 'Riprendi' : 'Pausa') + '</button><div class="row" style="margin-top:8px"><button data-tq="-600">−10m</button><button data-tq="-60">−1m</button><button data-tq="60">+1m</button><button data-tq="600">+10m</button></div>';
	h += '<div class="small" style="margin-top:12px">Aggiungi o togli</div><div class="row"><input id="tcust" class="inp" placeholder="es. +45s, -1h30m, +2,5m" style="flex:3"><button id="tapply">Applica</button></div>';
	h += '<div class="small" style="margin-top:12px">Avvia da capo</div><div class="row"><input id="tstart" class="inp" placeholder="Durata iniziale, es. 24h" style="flex:3"><button id="tgo">Avvia</button></div>';
	dialog(h, (d) => {
		$('#tp2', d).onclick = () => send({ cmd: 'timer', action: st.timer && st.timer.paused ? 'resume' : 'pause' });
		d.querySelectorAll('[data-tq]').forEach((b) => (b.onclick = () => send({ cmd: 'timer', action: 'add', seconds: Number(b.dataset.tq) })));
		$('#tapply', d).onclick = () => { const v = parseDur($('#tcust', d).value); if (v == null) toast('Scrivi per esempio +45s, -10m o +1h30m'); else { send({ cmd: 'timer', action: 'add', seconds: v }); $('#tcust', d).value = ''; } };
		$('#tgo', d).onclick = () => { const v = parseDur($('#tstart', d).value); if (v == null || v <= 0) return toast('Scrivi la durata, es. 24h'); if (confirm('Ripartire il timer da ' + fmtTime(v) + '?')) send({ cmd: 'timer', action: 'start', seconds: v }); };
	});
}
const TEAM_PERMS = [['scenes', 'Cambiare scena'], ['audio', 'Audio (togliere e rimettere)'], ['sources', 'Mostrare, nascondere e modificare le fonti'], ['stream', 'Avviare e fermare la diretta'], ['pause', 'Pausa e muto'], ['intercom', 'Interfono'], ['record', 'Avviare e fermare la registrazione'], ['chat', 'Vedere la chat'], ['chatmod', 'Sospendere e bannare in chat'], ['preview', 'Anteprima']];
async function teamReq(method, path, body) {
	const t = await token();
	if (!t) return null;
	const h = { apikey: SBKEY, authorization: 'Bearer ' + t, 'content-type': 'application/json' };
	if (method === 'POST') h.Prefer = 'resolution=merge-duplicates,return=minimal';
	const r = await fetch(SB + '/rest/v1/' + path, { method: method, headers: h, body: body ? JSON.stringify(body) : undefined });
	if (r.ok && method !== 'GET') fetch(HOST + '/v1/regia/perms?owner=' + encodeURIComponent(session.uid), { method: 'POST', headers: { authorization: 'Bearer ' + t }, body: '{}' }).catch(() => {});
	return r;
}
async function openTeam() {
	const r = await teamReq('GET', 'regia_access?select=member_login,perms&owner_id=eq.' + encodeURIComponent(session.uid) + '&order=member_login');
	if (!r || !r.ok) return toast('Elenco dei registi non disponibile.');
	const rows = await r.json();
	let h = '<h3 style="margin-top:0">Registi del tuo canale</h3>';
	if (!rows.length) h += '<p class="dim">Nessuno per ora. Aggiungi un moderatore con il suo nome Twitch e scegli cosa può fare.</p>';
	rows.forEach((o, i) => { const n = TEAM_PERMS.filter((p) => (o.perms || {})[p[0]]).length; h += '<button data-tm="' + i + '" style="width:100%;margin-bottom:6px;text-align:left">' + esc(o.member_login) + ' <span class="dim small">· ' + n + ' permessi</span></button>'; });
	h += '<button id="tmadd" class="main" style="width:100%;margin-top:6px">Aggiungi regista</button>';
	dialog(h, (d) => {
		d.querySelectorAll('[data-tm]').forEach((b) => (b.onclick = () => editMember(rows[Number(b.dataset.tm)].member_login, rows[Number(b.dataset.tm)].perms || {})));
		$('#tmadd', d).onclick = () => editMember(null, {});
	});
}
function editMember(login, cur) {
	let h = '<h3 style="margin-top:0">' + (login ? 'Permessi di ' + esc(login) : 'Nuovo regista') + '</h3><input id="tmname" class="inp" placeholder="Nome Twitch (es. polterguys)"' + (login ? ' value="' + esc(login) + '" disabled' : '') + '>';
	for (const p of TEAM_PERMS) {
		const on = !login ? ['scenes', 'chat', 'audio'].includes(p[0]) : (!(p[0] in cur) && (p[0] === 'pause' || p[0] === 'intercom')) ? !!cur.stream : !!cur[p[0]];
		h += '<label style="display:flex;gap:8px;align-items:center;margin-top:8px"><input type="checkbox" data-tp="' + p[0] + '"' + (on ? ' checked' : '') + '> ' + esc(p[1]) + '</label>';
	}
	h += '<div class="row" style="margin-top:12px"><button id="tmsave" class="main">Salva</button>' + (login ? '<button id="tmdel" class="on-red">Rimuovi</button>' : '') + '</div>';
	dialog(h, (d) => {
		$('#tmsave', d).onclick = async () => {
			const l = $('#tmname', d).value.trim().replace('@', '').toLowerCase();
			if (!/^[a-z0-9_.-]{2,40}$/.test(l)) return toast('Nome non valido.');
			if (channels[0] && l === String(channels[0].login || '').toLowerCase()) return toast('Il tuo canale lo comandi già tu.');
			const p = {};
			d.querySelectorAll('[data-tp]').forEach((c) => (p[c.dataset.tp] = c.checked));
			const r = await teamReq('POST', 'regia_access?on_conflict=owner_id,member_login', [{ owner_id: session.uid, member_login: l, owner_name: meName(), owner_login: channels[0] ? channels[0].login : '', perms: p }]);
			toast(r && r.ok ? 'Fatto: ' + l + ' ora può fare regia (gli basta entrare col suo Twitch).' : 'Salvataggio non riuscito.');
			if (r && r.ok) openTeam();
		};
		const del = $('#tmdel', d);
		if (del) del.onclick = async () => {
			if (!confirm('Togliere a ' + login + ' la regia del tuo canale?')) return;
			const r = await teamReq('DELETE', 'regia_access?owner_id=eq.' + encodeURIComponent(session.uid) + '&member_login=eq.' + encodeURIComponent(login));
			toast(r && r.ok ? login + ' rimosso.' : 'Rimozione non riuscita.');
			if (r && r.ok) openTeam();
		};
	});
}

function sceneButtons() {
	const L = layout();
	let h = '';
	for (const sc of scenesOrdered()) {
		const col = (L.colors || {})[sc.id];
		h += '<button data-scene="' + esc(sc.name) + '" class="' + (sc.name === st.current ? 'air' : '') + (isStudio() && sc.name === st.previewScene ? ' next' : '') + '"' + (col ? ' style="color:' + esc(col) + '"' : '') + '>' + esc(sc.name) + '</button>';
	}
	return h;
}
function sourceToggles() {
	const hid = layout().hiddenItems || [];
	let h = '';
	for (const it of editItems()) {
		if (hid.includes(it.name)) continue;
		h += '<div class="it"><div class="n">' + esc(it.name) + '</div><button class="mini' + (it.locked ? ' on-red' : '') + '" title="' + (it.locked ? 'Bloccata: clicca per sbloccare' : 'Clicca per bloccare') + '" data-lockid="' + it.id + '" data-lname="' + esc(it.name) + '" data-locked="' + (it.locked ? 1 : 0) + '">' + (it.locked ? '🔒' : '🔓') + '</button><button class="mini" title="Proprietà" data-props="' + esc(it.name) + '">⚙</button><label class="sw"><input type="checkbox" data-item="' + it.id + '" data-iname="' + esc(it.name) + '"' + (it.visible ? ' checked' : '') + '><span></span></label></div>';
	}
	return h;
}
function controlsRow(oneRow) {
	const live = st.streaming, rec = st.recording;
	let h = '<div class="row" style="margin-top:10px">';
	if (can('record')) h += '<button id="rec" class="' + (rec ? 'on-red' : '') + '">' + (rec ? '■ Ferma registrazione' : '● Registra') + '</button>';
	if (can('stream')) h += '<button id="go" class="' + (live ? 'live' : 'main') + '">' + (live ? 'Termina diretta' : 'Avvia diretta') + '</button>';
	// Pausa: quadratino a destra, solo in diretta (entra con un «pop» quando parte)
	if (can('pause') && live) h += '<button id="pause" class="psq' + (st.emergency ? ' on' : '') + (pausePop ? ' pop' : '') + '" title="' + (st.emergency ? 'Riprendi' : 'Pausa') + '">' + (st.emergency ? '<svg width="20" height="20" viewBox="0 0 24 24" fill="currentColor"><path d="M8 5v14l11-7z"/></svg>' : '<svg width="20" height="20" viewBox="0 0 24 24" fill="currentColor"><path d="M7 5h3.5v14H7zM13.5 5H17v14h-3.5z"/></svg>') + '</button>';
	h += '</div>';
	// funzioni speciali insieme ai comandi della diretta
	let x = '';
	if (can('stream')) {
		x += '<button data-xa="' + (st.studioMode ? 'studio_off' : 'studio_on') + '" class="' + (st.studioMode ? 'on-orange' : '') + '">' + (st.studioMode ? '◧ Studio acceso' : '◧ Modalità studio') + '</button>';
		x += '<button data-xa="' + (st.vcam ? 'vcam_off' : 'vcam_on') + '" class="' + (st.vcam ? 'on-orange' : '') + '">' + (st.vcam ? '🎥 Cam virtuale accesa' : '🎥 Fotocamera virtuale') + '</button>';
	}
	if (can('sources')) x += '<button id="xcam" class="' + (st.backupCam ? 'on-orange' : '') + '" title="Il telefono prende il posto della webcam in tutte le scene">' + (st.backupCam ? '📱 Webcam di riserva attiva' : '📱 Webcam di riserva') + '</button>';
	if (can('stream')) x += '<button data-xa="screenshot" title="Salva sul PC una foto di quello che sta andando in onda (nella cartella delle registrazioni)">📷 Foto della diretta</button>';
	if (x && !oneRow) h += '<div class="row xrow" style="margin-top:8px">' + x + '</div>';
	return h;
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
	pausePop = !!live && !wasLive; wasLive = !!live;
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
	if (can('stream')) askTitle();
	const tbar = can('stream') ? '<button id="mch" class="tbar"><span class="tt"><b>' + esc(chTitle ? (chTitle.title || 'Senza titolo') : 'Titolo della live…') + '</b><span>' + esc(chTitle ? (chTitle.game || 'Nessuna categoria') : '') + '</span></span><svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="#FFC83D" stroke-width="2"><path d="M4 20h4L19 9l-4-4L4 16z"/></svg></button>' : '';
	let cOnda = '<div class="card">' + tbar + '<h3 class="ondah"><span>In onda</span>' + '<span></span>' + '<span class="ondar"><button id="pvq" title="Qualità dell\\'anteprima">⚙</button><button id="pvt">' + (previewOn ? 'Nascondi anteprima' : 'Mostra anteprima') + '</button><button id="fs">Schermo intero</button></span></h3>';
	if (previewOn && isStudio())
		cOnda += '<div class="studio2"><div><div class="small dim" style="margin-bottom:4px">Prossima · <b style="color:var(--green)">' + esc(st.previewScene) + '</b></div><div class="preview" id="pvslot"><span>' + pvText() + '</span></div></div>' +
			'<div class="trcol"><button id="trans" class="main">Transizione ➜</button></div>' +
			'<div><div class="small dim" style="margin-bottom:4px">In onda · <b style="color:var(--red)">' + esc(st.current) + '</b></div><div class="preview" id="pgslot"><span>' + pvText() + '</span></div></div></div>';
	else if (previewOn) cOnda += '<div class="preview" id="pvslot"><span>' + pvText() + '</span></div>';
	if (posMode && previewOn) cOnda += posTools();
	cOnda += controlsRow();
	cOnda += '</div>';
	let cInter = '';
	if (can('intercom') || (channel && channel.own)) {
		const others = icDevices.filter((d) => d.id !== icMe);
		const hearing = others.filter((d) => d.canHear);
		cInter = '<div class="card" style="margin-top:12px"><h3>Interfono<span class="sp"></span>' + (icFrom && Date.now() - icFromAt < 1500 ? '<span class="badge ok">' + esc(icFrom) + ' parla</span>' : '') + '</h3>' +
			'<select id="ictgt"><option value="all">' + (wide ? 'Tutti' : 'Tutti quelli che ascoltano') + ' (' + hearing.length + ')</option>' + others.map((d) => '<option value="' + esc(d.id) + '"' + (d.id === icTarget ? ' selected' : '') + (d.canHear ? '' : ' disabled') + '>' + esc(d.label) + (d.canHear ? '' : ' · ' + esc(d.why || 'non ascolta')) + '</option>').join('') + '</select>' +
			icOutputSelect() +
			'<button id="ptt" class="' + (pttMode === 'talk' ? 'live' : pttMode === 'wait' ? 'on-orange' : 'main') + '" style="width:100%;margin-top:8px;min-height:64px;font-size:17px;user-select:none;-webkit-user-select:none;touch-action:none">' + (icTalking ? '● Stai parlando… lascia per finire' : 'Tieni premuto per parlare') + '</button><div class="meter" style="visibility:hidden"><i id="pttlv"></i></div>' +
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
	let cMusic = '';
	const mu = st.music;
	if (mu && musicWant) {
		// play/pausa appena premuto: vale la scelta fatta finché OBS non la conferma (niente scatto indietro)
		if (mu.playing === musicWant.playing || Date.now() > musicWant.until) musicWant = null;
		else mu.playing = musicWant.playing;
	}
	if (can('audio') && mu && mu.any) {
		// Musica che suona sul PC (Spotify, YouTube nel browser…): come il mini lettore dell'app
		const tint = musicColor(mu.app);
		const pic = musicArt && musicArt.key === mu.art ? '<img src="data:image/jpeg;base64,' + musicArt.img + '" alt="">' : '';
		const title = mu.title || mu.app;
		const sub = (mu.artist ? esc(mu.artist) + ' · ' : '') + '<span style="color:' + tint + '">' + esc(mu.app) + '</span>';
		const players = mu.players || [];
		cMusic = '<div class="card music" style="margin-top:12px;background:linear-gradient(90deg,' + tint + '24,rgba(255,255,255,.04) 70%)"><h3>Musica<span class="sp"></span>' +
			(players.length > 1 ? '<select id="msrc">' + players.map((p) => '<option value="' + esc(p.id) + '"' + (p.id === mu.cur ? ' selected' : '') + '>' + esc(p.app) + '</option>').join('') + '</select>' : '') + '</h3>' +
			'<div class="mrow"><div class="mcover">' + pic + '</div><div class="mtxt"><b>' + esc(title) + '</b><span>' + sub + '</span></div>' +
			'<button class="mbtn" data-mus="prev"' + (mu.canPrev === false ? ' disabled' : '') + ' title="Brano precedente"><svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M6 5h2v14H6zM9.5 12 19 5v14z"/></svg></button>' +
			'<button class="mbtn mplay" data-mus="toggle" title="' + (mu.playing ? 'Pausa' : 'Riproduci') + '">' + (mu.playing ? '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M7 5h3.5v14H7zM13.5 5H17v14h-3.5z"/></svg>' : '<svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M8 5v14l11-7z"/></svg>') + '</button>' +
			'<button class="mbtn" data-mus="next"' + (mu.canNext === false ? ' disabled' : '') + ' title="Brano successivo"><svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor"><path d="M16 5h2v14h-2zM5 5l9.5 7L5 19z"/></svg></button></div>' +
			(mu.dur > 0 ? '<div class="mprog"><i id="mbar"></i></div><div class="mtime"><span id="mpos"></span><span>' + fmtClock(mu.dur) + '</span></div>' : '') +
			'<div class="mvol"><svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="#9C9CAC" stroke-width="1.8"><path d="M4 10v4h4l5 4V6L8 10z"/></svg>' +
			(mu.vol >= 0 ? '<input type="range" min="0" max="100" step="1" value="' + mu.vol + '" data-mvol="1"><span>' + mu.vol + '%</span>' : '<input type="range" disabled><span>–</span>') + '</div>' +
			'<div class="small" style="color:#6E6E80;margin-top:6px">Volume della sola musica sul PC: microfono e gioco non cambiano.</div></div>';
	}
	let cFonti = '';
	if (can('sources') && editItems().length)
		cFonti = '<div class="card" style="margin-top:12px"><h3>Fonti · ' + esc(editScene()) + (isStudio() ? ' <span class="badge ok">prossima</span>' : '') + '<span class="sp"></span>' + posButton() + '</h3><div class="list">' + sourceToggles() + '</div></div>';
	let cTimer = '';
	if (can('stream') && st.timer && st.timer.active) {
		cTimer = '<div class="card" style="margin-top:12px"><h3>Timer maratona<span class="sp"></span><button id="tmore">Altro…</button></h3><div id="tleft" class="tleft" style="font-size:32px;font-weight:800;color:var(--yellow)"></div>' +
			'<div class="row tbtn" style="margin-top:8px"><button data-tadd="60">+1 min</button><button data-tadd="300">+5 min</button><button data-tadd="-60">−1 min</button><button id="tpause">' + (st.timer.paused ? 'Riprendi' : 'Pausa') + '</button></div></div>';
	}
	let cFeed = '';
	if ((st.feed || []).length) {
		cFeed = '<div class="card feed" style="margin-top:12px"><h3>Attività</h3>';
		// il plugin manda i più recenti per primi, con nomi corti: n chi, w cosa, m messaggio, at quando
		for (const e of st.feed.slice(0, 20)) {
			const at = Number(e.at) || 0, d = at ? new Date(at < 1e12 ? at * 1000 : at) : null;
			const when = d ? '<span class="dim small">' + d.toLocaleTimeString('it-IT', { hour: '2-digit', minute: '2-digit' }) + '</span> ' : '';
			const msg = e.m || e.msg || '';
			cFeed += '<div class="ev">' + when + '<b>' + esc(String(e.n || e.name || '')) + '</b> ' + esc(String(e.w || e.what || '')) + (msg ? ' <span class="dim">· ' + esc(String(msg)) + '</span>' : '') + '</div>';
		}
		cFeed += '</div>';
	}
	let cPc = '';
	if (st.pc) cPc = '<div class="card" style="margin-top:12px"><h3>PC<span class="sp"></span>' + (can('stream') ? '<button id="pre">Controlla se sono pronto</button>' : '') + '</h3><div class="small dim" id="pctext"></div></div>';
	chatCard(can('chat') && channel && channel.login ? channel.login : '');

	if (fsMode) {
		// schermo intero: anteprima grande, tasti rapidi intorno che spariscono quando non muovi il mouse
		h = '<div id="fsv" class="fsv' + (fsIdle ? ' idle' : '') + '"><div class="preview" id="pvslot"><span>' + pvText() + '</span></div>' +
			'<div class="ov fstop"><b>' + esc(channel ? channel.name : '') + '</b>' + (live ? '<span class="badge live">LIVE</span>' : '') + (rec ? '<span class="badge rec">REC</span>' : '') + (st.emergency ? '<span class="badge warn">PAUSA</span>' : '') +
			'<span class="sp"></span><button id="pvq" title="Qualità dell\\'anteprima">⚙</button><button id="fsx">✕ Esci dallo schermo intero</button></div>';
		if (can('sources') && (st.items || []).length) h += '<div class="ov fsside"><div class="dim small" style="margin-bottom:6px;display:flex;align-items:center;gap:8px">Fonti · ' + esc(st.current) + '<span style="flex:1"></span>' + posButton() + '</div><div class="list">' + sourceToggles() + '</div></div>';
		h += '<div class="ov fsbottom">' + (can('scenes') ? '<div class="fsscenes">' + sceneButtons() + '</div>' : '') + (posMode ? posTools() : '') + controlsRow(true) + '</div></div>';
	} else if (wide) {
		// sotto le scene: interfono e timer affiancati, sotto il PC; le attività nella colonna accanto alla chat
		h += '<div class="wgrid"><div class="a-audio">' + cAudio + cMusic + '</div><div class="a-onda">' + cOnda + '</div>' +
			'<div class="a-left">' + cScene + (cInter || cTimer ? '<div class="pair">' + cInter + cTimer + '</div>' : '') + cPc + '</div>' +
			'<div class="a-fonti">' + cFonti + '</div></div>';
		sideBox(cFeed || '<div class="card feed"><h3>Attività</h3><p class="dim small">Ancora niente: qui compaiono sub, follow, donazioni e raid.</p></div>');
	} else {
		h += cOnda + cInter + cScene + cAudio + cMusic + cFonti + cTimer + cFeed + cPc;
		sideBox('');
	}
	// non ricostruire mentre si trascina un volume
	if (document.activeElement && document.activeElement.dataset && (document.activeElement.dataset.vol || document.activeElement.dataset.mvol || document.activeElement.tagName === 'SELECT')) return;
	if (posDrag) return; // stai trascinando una fonte
	if ((icTalking || pttMode !== 'idle') && $('#ptt')) return; // mentre parli la pagina non si ridisegna (il dito resta sul tasto)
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
let stAt = 0, musicArt = null, musicWant = null, pausePop = false, wasLive = false;
function musicColor(app) {
	const a = String(app || '').toLowerCase();
	if (a === 'spotify') return '#1ED760';
	if (['chrome', 'edge', 'firefox', 'opera', 'brave', 'vivaldi'].includes(a)) return '#FF4E45';
	return '#FFC83D';
}
function fmtClock(sec) {
	const t = Math.max(0, Math.floor(sec || 0));
	const mm = Math.floor(t / 60) % 60, ss = String(t % 60).padStart(2, '0');
	return t >= 3600 ? Math.floor(t / 3600) + ':' + String(mm).padStart(2, '0') + ':' + ss : mm + ':' + ss;
}
// anteprima: un'unica immagine che resta sempre la stessa (si sposta nel suo posto, non si ricrea)
const pvImg = document.createElement('img');
pvImg.id = 'pv'; pvImg.alt = ''; pvImg.style.display = 'none';
const studioImg = document.createElement('img');
studioImg.alt = ''; studioImg.style.display = 'none';
function live2() {
	const slot = $('#pvslot'), pg = $('#pgslot');
	if (pg) {
		// modalità studio: a sinistra la prossima (si modifica), a destra quella in onda
		if (pvImg.parentNode !== pg) pg.prepend(pvImg);
		if (slot && studioImg.parentNode !== slot) slot.prepend(studioImg);
	} else if (slot && pvImg.parentNode !== slot) slot.prepend(pvImg);
	posDraw();
	if (!st) return;
	for (const a of st.audio || []) {
		const el = document.querySelector('[data-lv="' + CSS.escape(a.name) + '"]');
		const pct = (a.level <= -60 ? 0 : Math.round((a.level + 60) / 60 * 100)) + '%';
		if (el) el.style.width = pct;
		const ev = document.querySelector('[data-lvv="' + CSS.escape(a.name) + '"]');
		if (ev) ev.style.height = pct;
	}
	const mp = $('#mpos'), mb = $('#mbar');
	if (mp && st.music && st.music.dur > 0) {
		const p = Math.min(st.music.dur, (st.music.pos || 0) + (st.music.playing ? (Date.now() - stAt) / 1000 : 0));
		mp.textContent = fmtClock(p);
		if (mb) mb.style.width = (p / st.music.dur * 100).toFixed(2) + '%';
	}
	const tl = $('#tleft');
	if (tl && st.timer) tl.textContent = fmtTime(st.timer.remaining);
	const pt = $('#pctext');
	if (pt && st.pc) {
		const h = pcHtml(st);
		if (pt.innerHTML !== h) pt.innerHTML = h;
	}
}
// Stato del PC come le Statistiche di OBS: PC, video, diretta e registrazione
function pcHtml(st) {
	const pc = st.pc;
	const pct = (a, b) => (b > 0 ? ' (' + ((a * 100) / b).toFixed(1) + '%)' : '');
	const mb = (v) => (v >= 1024 ? (v / 1024).toFixed(2) + ' GB' : v.toFixed(1) + ' MB');
	const rows = [];
	const row = (k, v) => rows.push('<div class="dim">' + k + '</div><div>' + v + '</div>');
	const sep = () => rows.push('<div style="grid-column:1/-1;height:6px"></div>');
	if (pc.cpu >= 0) row('Processore', Math.round(pc.cpu) + '%');
	if (pc.ram_percent != null) row('Memoria del PC', pc.ram_percent + '% (OBS ' + pc.obs_ram_mb + ' MB)');
	row('Scheda video', pc.gpu_temp != null || pc.gpu_use != null
		? (pc.gpu_temp != null ? pc.gpu_temp + ' °C' : 'temperatura non letta') + (pc.gpu_use != null ? ', ' + 'uso' + ' ' + pc.gpu_use + '%' : '')
		: 'non leggibile su questo PC');
	if (pc.disk_free_gb != null) row('Spazio libero per le registrazioni', pc.disk_free_gb.toFixed(1) + ' GB');
	if (pc.disk_full_min != null) row('Disco pieno tra circa', pc.disk_full_min >= 120 ? Math.floor(pc.disk_full_min / 60) + ' ' + 'ore' : pc.disk_full_min + ' ' + 'minuti');
	sep();
	row('Fotogrammi al secondo', Math.round(pc.fps || 0));
	if (pc.render_ms != null) row('Tempo medio per creare un fotogramma', pc.render_ms.toFixed(1) + ' ms');
	row('Persi dalla scheda video', (pc.render_lagged || 0) + pct(pc.render_lagged || 0, pc.render_total || 0));
	row('Persi dalla codifica', (pc.encoder_skipped || 0) + pct(pc.encoder_skipped || 0, pc.encoder_total || 0));
	sep();
	row('Diretta', pc.stream_reconnecting ? '<b style="color:#FF6B6B">' + 'si sta ricollegando' + '</b>' : st.streaming ? 'attiva' : 'non attiva');
	if (st.streaming) {
		if (pc.stream_kbps != null) row('&nbsp;&nbsp;' + 'Velocità di invio', pc.stream_kbps + ' kb/s');
		if (pc.stream_mb != null) row('&nbsp;&nbsp;' + 'Dati mandati', mb(pc.stream_mb));
		if (pc.stream_dropped != null) row('&nbsp;&nbsp;' + 'Persi dalla connessione', pc.stream_dropped + pct(pc.stream_dropped, pc.stream_total || 0));
	}
	row('Registrazione', pc.recording ? 'attiva' : 'non attiva');
	if (pc.recording) {
		if (pc.rec_kbps != null) row('&nbsp;&nbsp;' + 'Velocità di scrittura', pc.rec_kbps + ' kb/s');
		if (pc.rec_mb != null) row('&nbsp;&nbsp;' + 'Dati registrati', mb(pc.rec_mb));
	}
	return '<div style="display:grid;grid-template-columns:auto 1fr;gap:3px 14px">' + rows.join('') + '</div>';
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
	// La chat scrive e modera passando da OBS (il permesso di Twitch resta sul PC, mai nel browser)
	box.innerHTML = '<div class="card" style="margin-top:12px"><h3>Chat</h3><iframe class="chat" id="chatframe" src="/v1/chat?regia=1&channel=' + encodeURIComponent(login) + '"></iframe></div>';
}

// Richieste della pagina della chat (stesso sito): messaggi e tasti da moderatore vanno a OBS
window.addEventListener('message', (e) => {
	const f = $('#chatframe');
	const d = e.data;
	if (!f || e.source !== f.contentWindow || e.origin !== location.origin || !d || d.pb !== 'chat') return;
	const reply = (r) => f.contentWindow.postMessage({ pb: 'chat_r', id: d.id, ok: !!r.ok, error: r.error || '', text: r.chatMod || '' }, location.origin);
	if (d.cmd === 'hello') { reply({ ok: true }); return; }
	if (!ws || ws.readyState !== 1) { reply({ ok: false, error: 'regia non collegata' }); return; }
	const id = 'w' + ++reqId;
	pending.set(id, reply);
	chatReq.add(id);
	const c = d.cmd === 'chat_send' ? { cmd: 'chat_send', text: String(d.text || '').slice(0, 500) }
		: { cmd: 'chat_mod', action: d.action, login: String(d.login || ''), seconds: d.seconds | 0 };
	ws.send(JSON.stringify({ t: 'cmd', id, ...c }));
});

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
	on('posb', () => {
		posMode = !posMode; if (posMode) previewOn = true; lastHtml = ''; render();
		const sl = $('#pvslot');
		if (posMode && sl && !fsMode) { const r = sl.getBoundingClientRect(); if (r.top < 0 || r.bottom > innerHeight) sl.scrollIntoView({ behavior: 'smooth', block: 'center' }); }
	});
	on('tmore', openTimer);
	on('mch', openChannel);
	document.querySelectorAll('[data-xa]').forEach((b) => (b.onclick = () => { send({ cmd: 'obs_action', action: b.dataset.xa }); if (b.dataset.xa === 'screenshot') toast('Foto della diretta salvata sul PC, nella cartella delle registrazioni.'); }));
	on('xcam', () => {
		const on = !st.backupCam;
		if (on && !confirm('Il telefono prende il posto della webcam in tutte le scene (stessa posizione e misura). Poi dall\\'app manda la fotocamera al PC. Attivare?')) return;
		send({ cmd: 'backup_cam', on: on });
	});
	document.querySelectorAll('[data-pos]').forEach((b) => (b.onclick = () => posAction(b.dataset.pos)));
	document.querySelectorAll('[data-props]').forEach((b) => (b.onclick = () => openProps(b.dataset.props)));
	document.querySelectorAll('[data-lockid]').forEach((b) => (b.onclick = () => send({ cmd: 'lock', scene: editScene(), id: Number(b.dataset.lockid), name: b.dataset.lname, locked: b.dataset.locked !== '1' })));
	on('go', () => { const live = st.streaming; if (confirm(live ? 'Fermare la diretta?' : 'Avviare la diretta?')) send({ cmd: 'stream', on: !live }); });
	on('rec', () => send({ cmd: 'record', on: !st.recording }));
	on('pause', () => send({ cmd: 'emergency', on: !st.emergency }));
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
	document.querySelectorAll('[data-scene]').forEach((b) => (b.onclick = () => send(isStudio() && !fsMode ? { cmd: 'scene', name: b.dataset.scene, preview: true } : { cmd: 'scene', name: b.dataset.scene })));
	on('trans', () => send({ cmd: 'transition' }));
	document.querySelectorAll('[data-tadd]').forEach((b) => (b.onclick = () => send({ cmd: 'timer', action: 'add', seconds: Number(b.dataset.tadd) })));
	document.querySelectorAll('[data-mute]').forEach((c) => (c.onchange = () => send({ cmd: 'mute', source: c.dataset.mute, muted: !c.checked })));
	document.querySelectorAll('[data-item]').forEach((c) => (c.onchange = () => send({ cmd: 'item', scene: editScene(), id: Number(c.dataset.item), name: c.dataset.iname, visible: c.checked })));
	document.querySelectorAll('[data-mus]').forEach((b) => (b.onclick = () => {
		if (b.dataset.mus === 'toggle' && st.music) { musicWant = { playing: !st.music.playing, until: Date.now() + 3000 }; render(); }
		send({ cmd: 'music_' + b.dataset.mus });
	}));
	const msrc = $('#msrc');
	if (msrc) msrc.onchange = () => { send({ cmd: 'music_select', player: msrc.value }); msrc.blur(); };
	document.querySelectorAll('[data-mvol]').forEach((r) => {
		let t = 0;
		const lab = r.nextElementSibling;
		r.oninput = () => { if (lab) lab.textContent = r.value + '%'; if (Date.now() - t > 150) { t = Date.now(); send({ cmd: 'music_volume', value: Number(r.value) }); } };
		r.onchange = () => { send({ cmd: 'music_volume', value: Number(r.value) }); r.blur(); };
	});
	document.querySelectorAll('[data-vol]').forEach((r) => {
		let t = 0;
		r.oninput = () => { if (Date.now() - t > 120) { t = Date.now(); send({ cmd: 'volume', source: r.dataset.vol, db: Number(r.value) }); } };
		r.onchange = () => { send({ cmd: 'volume', source: r.dataset.vol, db: Number(r.value) }); r.blur(); };
	});
}

// ---------------------------------------------------------------- finestre
// Le finestre escono dal punto toccato con un movimento a molla e rientrano lì quando si chiudono (come nell'app)
let popX = -1, popY = -1, popAt = 0;
document.addEventListener('pointerdown', (e) => { popX = e.clientX; popY = e.clientY; popAt = Date.now(); }, true);
function popSpring(t) {
	const z = 0.62, w = 8, wd = w * Math.sqrt(1 - z * z);
	return 1 - Math.exp(-z * w * t) * (Math.cos(wd * t) + (z * w / wd) * Math.sin(wd * t));
}
(function popDialogs() {
	const d = document.getElementById('dlg');
	if (!d || d.popReady) return;
	d.popReady = true;
	const show = d.showModal.bind(d), close = d.close.bind(d);
	let off = [0, 0], leaving = null;
	d.showModal = function () {
		if (leaving) { leaving.cancel(); leaving = null; close(); }
		show();
		const r = d.getBoundingClientRect();
		const near = Date.now() - popAt < 1500 && popX >= 0;
		off = near ? [popX - (r.left + r.width / 2), popY - (r.top + r.height / 2)] : [0, 0];
		const fr = [];
		for (let i = 0; i <= 48; i++) {
			const q = popSpring(1.2 * i / 48), s = 0.025 + 0.975 * q;
			fr.push({ transform: 'translate(' + (off[0] * (1 - q)).toFixed(1) + 'px,' + (off[1] * (1 - q)).toFixed(1) + 'px) scale(' + s.toFixed(4) + ')' });
		}
		try { d.animate(fr, { duration: 1200, easing: 'linear' }); } catch (e) {}
		try { d.animate([{ opacity: 0 }, { opacity: 1 }], { duration: 350, pseudoElement: '::backdrop' }); } catch (e) {}
	};
	d.close = function (v) {
		if (!d.open || leaving) return;
		const fr = [];
		for (let i = 0; i <= 16; i++) {
			const q = Math.pow(i / 16, 3), s = 1 - 0.975 * q;
			fr.push({ transform: 'translate(' + (off[0] * q).toFixed(1) + 'px,' + (off[1] * q).toFixed(1) + 'px) scale(' + s.toFixed(4) + ')' });
		}
		try { d.animate([{ opacity: 1 }, { opacity: 0 }], { duration: 400, pseudoElement: '::backdrop', fill: 'forwards' }); } catch (e) {}
		try {
			leaving = d.animate(fr, { duration: 400, easing: 'linear', fill: 'forwards' });
			leaving.onfinish = () => { leaving = null; close(v); d.getAnimations({ subtree: true }).forEach((a) => a.cancel()); };
		} catch (e) { leaving = null; close(v); }
	};
	d.addEventListener('cancel', (e) => { e.preventDefault(); d.close(); });
})();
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
		'<button id="swap" style="width:100%;margin-bottom:14px">Cambia account</button>' +
		(st && obsOnline ? '<h3>Comandi</h3>' + (can('stream') ? '<button id="mas" style="width:100%;margin-bottom:6px">Assistente</button>' : '') +
			'' : '') +
		(channel && channel.own ? '<button id="mteam" style="width:100%;margin-bottom:14px">Registi del mio canale</button>' : '') + '<h3>Regie</h3>';
	for (const c of channels) h += '<button data-ch="' + esc(c.owner) + '" style="width:100%;margin-bottom:6px;text-align:left' + (channel && c.owner === channel.owner ? ';border-color:var(--yellow)' : '') + '">' + esc(c.name) + ' <span class="dim small">· ' + (c.own ? 'il tuo canale' : 'sei regista') + '</span></button>';
	h += '<p class="dim small">Per essere regista di un canale, il proprietario deve aggiungerti nella sua lista dei registi.</p><button id="out" style="width:100%">Esci dall\\'account</button>';
	dialog(h, (d) => {
		d.querySelectorAll('[data-ch]').forEach((b) => (b.onclick = () => { channel = channels.find((c) => c.owner === b.dataset.ch); store('pb_channel', channel.owner); st = null; layouts = {}; d.close(); backoff = 1000; connect(); }));
		$('#out', d).onclick = logout;
		$('#swap', d).onclick = logout;
		const mb = (id, f) => { const e = $('#' + id, d); if (e) e.onclick = f; };
		mb('mas', openAssistant); mb('mteam', openTeam); // si torna alla scelta: Twitch mostra l'account e «Non sei tu?»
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
	// arrivati qui dal pannello admin solo per entrare: si torna là
	const next = store('pb_next');
	if (next) { store('pb_next', null); if (session && next === '/admin') { location.href = next; return; } }
	render();
	if (!session) return;
	await loadChannels();
	if (channel) { store('pb_channel', channel.owner); connect(); }
	setInterval(() => { if (connected && st && document.visibilityState === 'visible' && !(document.activeElement && document.activeElement.dataset && document.activeElement.dataset.vol)) render(); }, 1000);
})();
</script>
</body>
</html>`;
