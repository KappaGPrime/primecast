// Pagina della chat di Kick per il pannello «Chat Kick» di OBS e per l'app (?ro=1: sola lettura).
// I messaggi arrivano dalla nostra stanza (webhook ufficiali di Kick), con emote e avvisi.
//   /v1/chat?platform=kick&channel=<broadcaster_user_id>&name=<nome canale>[&ro=1]
export const KICK_CHAT_HTML = `<!doctype html>
<html lang="it"><head><meta charset="utf-8"><title>Chat Kick</title>
<meta name="viewport" content="width=device-width,initial-scale=1">
<style>
html,body{margin:0;height:100%;background:#1e2028;color:#e6e7ee;font:12.5px/1.45 Inter,"Segoe UI",system-ui,sans-serif}
#head{position:absolute;top:0;left:0;right:0;height:43px;border-bottom:1px solid #262833;display:flex;align-items:center;justify-content:center;gap:8px;font-weight:600;font-size:12px}
#dot{width:8px;height:8px;border-radius:50%;background:#6b6e7a}#dot.on{background:#53fc18}
#log{position:absolute;top:43px;left:0;right:0;bottom:47px;overflow-y:auto;padding:8px 0;box-sizing:border-box}
#bar{position:absolute;left:0;right:0;bottom:0;height:47px;display:flex;gap:6px;align-items:center;padding:8px 10px;box-sizing:border-box;border-top:1px solid #262833}
#bar input{flex:1;min-width:0;height:30px;border-radius:6px;border:1px solid #3a3d4a;background:#16171d;color:#e6e7ee;padding:0 10px;font:inherit;font-size:12px}
#bSend{height:30px;border-radius:6px;background:#ffc83d;border:0;color:#14110a;font-weight:600;padding:0 12px;font-size:12px;cursor:pointer}
.m{padding:4px 12px;word-wrap:break-word}.m:hover{background:#252731}
.n{font-weight:700}
.bd{display:inline-block;font-size:10px;font-weight:700;border-radius:4px;padding:0 4px;margin-right:4px;vertical-align:1px;color:#0b0b0b}
.e{height:28px;vertical-align:middle;margin:-4px 1px}
.ev{background:#1f3313;color:#d9ffc4;margin:6px 12px;padding:7px 10px;border-radius:6px;font-size:12px}.ev:hover{background:#1f3313}
.ev b{color:#53fc18}
.sys{color:#a9abb8;font-style:italic}
.rp{color:#8d90a0;font-size:11px;display:block}
#more{position:fixed;left:50%;bottom:52px;transform:translateX(-50%);display:none;background:#53fc18;color:#0b0b0b;border:0;border-radius:16px;padding:6px 14px;font-weight:700;cursor:pointer}
</style></head><body>
<div id="head"><span id="dot"></span><span id="chName">Chat Kick</span></div>
<div id="log"></div><button id="more">Nuovi messaggi ↓</button>
<div id="bar"><input id="text" maxlength="500" placeholder="Accedi con Kick dal pannello Prime Broadcaster per scrivere" disabled><button id="bSend">Invia</button></div>
<script>
const P=new URLSearchParams(location.search);const CH=P.get('channel')||'';const NAME=P.get('name')||'';const RO=P.get('ro')==='1';
const log=document.getElementById('log'),more=document.getElementById('more'),dot=document.getElementById('dot'),input=document.getElementById('text');
document.getElementById('chName').textContent=NAME?'Chat Kick · '+NAME:'Chat Kick';
if(RO){document.getElementById('bar').style.display='none';log.style.bottom='0'}
let pinned=true;log.addEventListener('scroll',()=>{pinned=log.scrollTop+log.clientHeight>=log.scrollHeight-30;if(pinned)more.style.display='none'});
more.onclick=()=>{log.scrollTop=log.scrollHeight};
const esc=s=>String(s||'').replace(/[&<>"]/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c]));
const BADGE={broadcaster:['Streamer','#ff5c5c'],moderator:['Mod','#53fc18'],vip:['VIP','#ff9ee6'],og:['OG','#ffc83d'],founder:['Founder','#ffc83d'],subscriber:['Sub','#8ab4ff'],sub_gifter:['Gifter','#c8a2ff'],verified:['✓','#7fd7ff'],staff:['Staff','#ffffff']};
const seen=new Set();
function add(html,cls){const d=document.createElement('div');d.className='m '+(cls||'');d.innerHTML=html;log.appendChild(d);while(log.children.length>400)log.firstChild.remove();if(pinned)log.scrollTop=log.scrollHeight;else more.style.display='block'}
function show(m){
 if(m.id){if(seen.has(m.id))return;seen.add(m.id)}
 if(m.t==='chat'){
  const b=(m.badges||[]).map(t=>BADGE[t]?'<span class="bd" style="background:'+BADGE[t][1]+'">'+BADGE[t][0]+'</span>':'').join('');
  const body=(m.parts||[{text:m.text}]).map(p=>p.emote?'<img class="e" alt="'+esc(p.name)+'" title="'+esc(p.name)+'" src="https://files.kick.com/emotes/'+encodeURIComponent(p.emote)+'/fullsize">':esc(p.text)).join('');
  const rp=m.reply?'<span class="rp">↪ risponde a '+esc(m.reply)+'</span>':'';
  add(rp+b+'<span class="n" style="color:'+esc(m.color||'#53fc18')+'">'+esc(m.name)+'</span>: '+body);
 }else if(m.t==='event'){
  add('<b>'+esc(m.name)+'</b> · '+esc(m.title)+(m.message?' — '+esc(m.message):''),'ev');
 }else if(m.t==='live'){
  add(m.live?'● Sei in diretta su Kick':'Diretta su Kick terminata','sys');
 }else if(m.t==='error'){
  add('⚠ '+esc(m.message),'sys');
 }
}
let ws,backoff=1000,pingT;
function connect(){
 if(!/^\\d+$/.test(CH)){add('Canale Kick non trovato: rientra con Kick dal pannello Prime Broadcaster.','sys');return}
 ws=new WebSocket(location.origin.replace('http','ws')+'/v1/kick/events?channel='+CH);
 ws.onopen=()=>{dot.classList.add('on');backoff=1000;clearInterval(pingT);pingT=setInterval(()=>{try{ws.send('ping')}catch(e){}},30000)};
 ws.onmessage=ev=>{if(ev.data==='pong')return;let m;try{m=JSON.parse(ev.data)}catch(e){return}
  if(m.t==='hello'){(m.history||[]).forEach(show);if(!(m.history||[]).length)add('Collegato alla chat di Kick.','sys');return}show(m)};
 ws.onclose=()=>{dot.classList.remove('on');clearInterval(pingT);setTimeout(connect,backoff);backoff=Math.min(backoff*2,30000)};
}
connect();
// Il plugin passa il token di Kick per scrivere in chat
let A=null;
window.pbAuth=d=>{A=d;if(A&&A.token){input.disabled=false;input.placeholder='Scrivi in chat…'}};
if(window.pbAuthData)window.pbAuth(window.pbAuthData);
async function send(){const t=input.value.trim();if(!t||!A)return;input.value='';
 try{const r=await fetch('/v1/kick/chat',{method:'POST',headers:{'Authorization':'Bearer '+A.token,'Content-Type':'application/json'},body:JSON.stringify({content:t,broadcaster_user_id:A.broadcasterId||CH})});
  if(!r.ok){const j=await r.json().catch(()=>({}));add('⚠ Messaggio non inviato: '+esc(j.message||j.error||r.status),'sys');input.value=t}}
 catch(e){add('⚠ Messaggio non inviato: '+esc(e.message),'sys');input.value=t}}
input.addEventListener('keydown',e=>{if(e.key==='Enter')send()});document.getElementById('bSend').onclick=send;
</script></body></html>`;

// La stessa pagina per la chat di YouTube (stanza YtRoom: il plugin le passa il token di YouTube,
// che la pagina gira alla stanza per leggere la chat).
//   /v1/chat?platform=youtube&channel=<id canale UC...>&name=<nome>[&ro=1]
function ytPage() {
	const swaps = [
		['<title>Chat Kick</title>', '<title>Chat YouTube</title>'],
		[/#53fc18/g, '#ff4e45'],
		['#1f3313', '#3a1715'],
		['#d9ffc4', '#ffd9d6'],
		['>Chat Kick<', '>Chat YouTube<'],
		["'Chat Kick · '+NAME:'Chat Kick'", "'Chat YouTube · '+NAME:'Chat YouTube'"],
		['Accedi con Kick dal pannello Prime Broadcaster per scrivere', 'Accedi con YouTube dal pannello Prime Broadcaster per leggere e scrivere'],
		["staff:['Staff','#ffffff']}", "staff:['Staff','#ffffff'],member:['Membro','#2ba640']}"],
		["'● Sei in diretta su Kick':'Diretta su Kick terminata'", "'● Sei in diretta su YouTube':'Nessuna diretta su YouTube in corso'"],
		["if(!/^\\d+$/.test(CH)){add('Canale Kick non trovato: rientra con Kick dal pannello Prime Broadcaster.','sys');return}",
			"if(!/^UC/.test(CH)){add('Canale YouTube non trovato: rientra con YouTube dal pannello Prime Broadcaster.','sys');return}"],
		["'/v1/kick/events?channel='+CH);", "'/v1/youtube/events?channel='+CH);"],
		["ws.onopen=()=>{dot.classList.add('on');", "ws.onopen=()=>{dot.classList.add('on');auth();"],
		["if(m.t==='hello'){(m.history||[]).forEach(show);if(!(m.history||[]).length)add('Collegato alla chat di Kick.','sys');return}show(m)};",
			"if(m.t==='need_token'){auth();return}if(m.t==='delete'){const e=document.querySelector('[data-id=\"'+CSS.escape(m.id)+'\"]');if(e)e.remove();return}" +
			"if(m.t==='hello'){(m.history||[]).forEach(show);if(!(m.history||[]).length)add(m.live?'Collegato alla chat di YouTube.':'Collegato. La chat compare quando sei in diretta su YouTube.','sys');return}show(m)};"],
		['window.pbAuth=d=>{A=d;', 'function auth(){if(A&&A.token&&ws&&ws.readyState===1)ws.send(JSON.stringify({t:\'auth\',token:A.token}))}\nwindow.pbAuth=d=>{const old=A&&A.token;A=d;if(A&&A.token!==old)auth();'],
		["fetch('/v1/kick/chat',{method:'POST',headers:{'Authorization':'Bearer '+A.token,'Content-Type':'application/json'},body:JSON.stringify({content:t,broadcaster_user_id:A.broadcasterId||CH})})",
			"fetch('/v1/youtube/chat',{method:'POST',headers:{'Authorization':'Bearer '+A.token,'Content-Type':'application/json'},body:JSON.stringify({text:t,channel:CH})})"],
		["function add(html,cls){const d=document.createElement('div');d.className='m '+(cls||'');",
			"function add(html,cls,id){const d=document.createElement('div');d.className='m '+(cls||'');if(id)d.dataset.id=id;"],
		["add(rp+b+'<span class=\"n\" style=\"color:'+esc(m.color||'#ff4e45')+'\">'+esc(m.name)+'</span>: '+body);",
			"add(rp+b+'<span class=\"n\" style=\"color:'+esc(m.color||'#ff4e45')+'\">'+esc(m.name)+'</span>: '+body,'',m.id);"],
	];
	let s = KICK_CHAT_HTML;
	for (const [a, b] of swaps) {
		const before = s;
		s = s.replace(a, b);
		if (s === before) throw new Error('pagina chat YouTube: pezzo non trovato: ' + String(a).slice(0, 60));
	}
	return s;
}
export const YT_CHAT_HTML = ytPage();
