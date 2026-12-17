// Chat unificata (pannello «Chat unificata» di OBS): Twitch, Kick e YouTube insieme, solo per lo streamer.
//   /v1/chat?platform=all&tw=<login Twitch>&kick=<id canale Kick>&yt=<id canale YouTube UC...>
// Lettura: Twitch dalla chat pubblica (anonima), Kick e YouTube dalle nostre stanze (vedi kick.js, youtube.js).
// Il plugin passa i permessi con window.pbAuth({twitch:{token,clientId,userId}, kick:{token}, youtube:{token}}):
// servono per scrivere e, per YouTube, per far leggere la chat alla stanza.
export const UNIFIED_CHAT_HTML = `<!doctype html>
<html lang="it"><head><meta charset="utf-8"><title>Chat unificata</title>
<meta name="viewport" content="width=device-width,initial-scale=1">
<style>
html,body{margin:0;height:100%;background:#1e2028;color:#e6e7ee;font:12.5px/1.45 Inter,"Segoe UI",system-ui,sans-serif}
#head{position:absolute;top:0;left:0;right:0;height:40px;border-bottom:1px solid #262833;display:flex;align-items:center;gap:6px;padding:0 10px;box-sizing:border-box}
.chip{border:1px solid #3a3d4a;background:#16171d;color:#c9cbd6;border-radius:14px;padding:3px 10px;font:inherit;font-size:11.5px;cursor:pointer;display:flex;align-items:center;gap:5px}
.chip.on{background:#ffc83d;border-color:#ffc83d;color:#14110a;font-weight:600}
.dot{width:7px;height:7px;border-radius:50%;background:#6b6e7a}.dot.ok{background:#4cd964}
#log{position:absolute;top:40px;left:0;right:0;bottom:47px;overflow-y:auto;padding:6px 0;box-sizing:border-box}
#bar{position:absolute;left:0;right:0;bottom:0;height:47px;display:flex;gap:6px;align-items:center;padding:8px 10px;box-sizing:border-box;border-top:1px solid #262833}
#bar select{height:30px;border-radius:6px;border:1px solid #3a3d4a;background:#16171d;color:#e6e7ee;font:inherit;font-size:12px}
#bar input{flex:1;min-width:0;height:30px;border-radius:6px;border:1px solid #3a3d4a;background:#16171d;color:#e6e7ee;padding:0 10px;font:inherit;font-size:12px}
#bSend{height:30px;border-radius:6px;background:#ffc83d;border:0;color:#14110a;font-weight:600;padding:0 12px;font-size:12px;cursor:pointer}
.m{padding:3px 10px 3px 8px;word-wrap:break-word;border-left:3px solid transparent}.m:hover{background:#252731}
.m.tw{border-left-color:#9146ff}.m.kk{border-left-color:#53fc18}.m.yt{border-left-color:#ff0033}
.p{display:inline-block;font-size:9.5px;font-weight:800;border-radius:3px;padding:0 4px;margin-right:5px;vertical-align:1px;color:#fff}
.p.tw{background:#9146ff}.p.kk{background:#53fc18;color:#0b0b0b}.p.yt{background:#ff0033}
.n{font-weight:700}
.bd{display:inline-block;font-size:9.5px;font-weight:700;border-radius:3px;padding:0 4px;margin-right:4px;vertical-align:1px;color:#0b0b0b}
.e{height:24px;vertical-align:middle;margin:-4px 1px}
.ev{background:#2a2410;color:#ffe9b0;margin:4px 10px;padding:6px 9px;border-radius:6px}
.sys{color:#a9abb8;font-style:italic}
.hide{display:none}
#more{position:fixed;left:50%;bottom:52px;transform:translateX(-50%);display:none;background:#ffc83d;color:#14110a;border:0;border-radius:16px;padding:6px 14px;font-weight:700;cursor:pointer}
</style></head><body>
<div id="head"></div>
<div id="log"></div><button id="more">Nuovi messaggi ↓</button>
<div id="bar"><select id="to"></select><input id="text" maxlength="500" placeholder="Scrivi in chat…"><button id="bSend">Invia</button></div>
<script>
const P=new URLSearchParams(location.search);
const SRC={tw:(P.get('tw')||'').toLowerCase(),kk:P.get('kick')||'',yt:P.get('yt')||''};
const NAMES={tw:'Twitch',kk:'Kick',yt:'YouTube'};
const on=Object.keys(SRC).filter(k=>SRC[k]);
const log=document.getElementById('log'),more=document.getElementById('more'),head=document.getElementById('head'),input=document.getElementById('text'),to=document.getElementById('to');
const esc=s=>String(s||'').replace(/[&<>"]/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c]));
let filter='all';const dots={};
function chips(){head.innerHTML='';const all=document.createElement('button');all.className='chip'+(filter==='all'?' on':'');all.textContent='Tutte';all.onclick=()=>{filter='all';apply()};head.appendChild(all);
 on.forEach(k=>{const b=document.createElement('button');b.className='chip'+(filter===k?' on':'');const d=document.createElement('span');d.className='dot'+(dots[k]?' ok':'');b.appendChild(d);b.appendChild(document.createTextNode(NAMES[k]));b.onclick=()=>{filter=k;apply()};head.appendChild(b)})}
function apply(){chips();for(const el of log.children){el.classList.toggle('hide',filter!=='all'&&el.dataset.p!==filter)}log.scrollTop=log.scrollHeight}
function setDot(k,v){dots[k]=v;chips()}
to.innerHTML=(on.length>1?'<option value="all">A tutte</option>':'')+on.map(k=>'<option value="'+k+'">'+NAMES[k]+'</option>').join('');
let pinned=true;log.addEventListener('scroll',()=>{pinned=log.scrollTop+log.clientHeight>=log.scrollHeight-30;if(pinned)more.style.display='none'});
more.onclick=()=>{log.scrollTop=log.scrollHeight};
function add(p,html,cls,id){const d=document.createElement('div');d.className='m '+p+' '+(cls||'');d.dataset.p=p;if(id)d.dataset.id=p+id;d.innerHTML=html;
 if(filter!=='all'&&filter!==p)d.classList.add('hide');log.appendChild(d);while(log.children.length>500)log.firstChild.remove();if(pinned)log.scrollTop=log.scrollHeight;else more.style.display='block'}
const tag=p=>'<span class="p '+p+'">'+({tw:'TW',kk:'K',yt:'YT'})[p]+'</span>';
const BADGE={broadcaster:['Streamer','#ff5c5c'],moderator:['Mod','#4cd964'],vip:['VIP','#ff9ee6'],subscriber:['Sub','#8ab4ff'],member:['Membro','#2ba640'],verified:['✓','#7fd7ff'],og:['OG','#ffc83d'],founder:['Founder','#ffc83d']};
const badges=list=>(list||[]).map(t=>BADGE[t]?'<span class="bd" style="background:'+BADGE[t][1]+'">'+BADGE[t][0]+'</span>':'').join('');
if(!on.length)add('tw','Collega le piattaforme da Prime Broadcaster → Impostazioni → Account collegati.','sys');

// --- Twitch: chat pubblica in sola lettura ---
function twitch(){let ws,back=1000;const go=()=>{ws=new WebSocket('wss://irc-ws.chat.twitch.tv:443');
 ws.onopen=()=>{ws.send('CAP REQ :twitch.tv/tags twitch.tv/commands');ws.send('PASS SCHMOOPIIE');ws.send('NICK justinfan'+(10000+Math.floor(Math.random()*80000)));ws.send('JOIN #'+SRC.tw);back=1000;setDot('tw',true)};
 ws.onmessage=ev=>String(ev.data).split('\\r\\n').forEach(line=>{if(!line)return;if(line.startsWith('PING')){ws.send('PONG :tmi.twitch.tv');return}
  let tags={},rest=line;if(line[0]==='@'){const i=line.indexOf(' ');line.slice(1,i).split(';').forEach(kv=>{const j=kv.indexOf('=');tags[kv.slice(0,j)]=kv.slice(j+1).replace(/\\\\s/g,' ')});rest=line.slice(i+1)}
  let m=rest.match(/^:(\\S+?)!\\S+ (PRIVMSG|USERNOTICE) #\\S+(?: :(.*))?$/),nick='',cmd,text;
  if(m){nick=m[1];cmd=m[2];text=m[3]||''}else{m=rest.match(/^:\\S+ (USERNOTICE|CLEARMSG) #\\S+(?: :(.*))?$/);if(!m)return;cmd=m[1];text=m[2]||''}
  if(cmd==='CLEARMSG'){const e=log.querySelector('[data-id="tw'+CSS.escape(tags['target-msg-id']||'')+'"]');if(e)e.remove();return}
  const name=tags['display-name']||nick||'';
  if(cmd==='USERNOTICE'){add('tw',tag('tw')+'<b>'+esc(name)+'</b> · '+esc(tags['system-msg']||'')+(text?' — '+esc(text):''),'ev');return}
  const bl=(tags.badges||'').split(',').map(b=>b.split('/')[0]).filter(Boolean);
  add('tw',tag('tw')+badges(bl)+'<span class="n" style="color:'+esc(tags.color||'#bf94ff')+'">'+esc(name)+'</span>: '+twText(text,tags.emotes),'',tags.id)});
 ws.onclose=()=>{setDot('tw',false);setTimeout(go,back);back=Math.min(back*2,30000)}};go()}
function twText(text,em){const cp=Array.from(text);if(!em)return esc(text);const r=[];em.split('/').forEach(e=>{const [id,pos]=e.split(':');(pos||'').split(',').forEach(p=>{const [a,b]=p.split('-').map(Number);r.push([a,b,id])})});
 r.sort((x,y)=>x[0]-y[0]);let out='',i=0;for(const [a,b,id] of r){out+=esc(cp.slice(i,a).join(''));const n=cp.slice(a,b+1).join('');out+='<img class="e" alt="'+esc(n)+'" title="'+esc(n)+'" src="https://static-cdn.jtvnw.net/emoticons/v2/'+encodeURIComponent(id)+'/default/dark/1.0">';i=b+1}
 return out+esc(cp.slice(i).join(''))}

// --- Kick e YouTube: le nostre stanze ---
const rooms={};
function room(p,path){let ws,back=1000,ping;const go=()=>{ws=new WebSocket(location.origin.replace('http','ws')+path);rooms[p]=ws;
 ws.onopen=()=>{back=1000;setDot(p,true);ping=setInterval(()=>{try{ws.send('ping')}catch(e){}},30000);auth()};
 ws.onmessage=ev=>{if(ev.data==='pong')return;let m;try{m=JSON.parse(ev.data)}catch(e){return}
  if(m.t==='hello'){(m.history||[]).forEach(x=>show(p,x));return}if(m.t==='need_token'){auth();return}
  if(m.t==='delete'){const e=log.querySelector('[data-id="'+p+CSS.escape(m.id)+'"]');if(e)e.remove();return}show(p,m)};
 ws.onclose=()=>{setDot(p,false);clearInterval(ping);setTimeout(go,back);back=Math.min(back*2,30000)}};go()}
const seen=new Set();
function show(p,m){if(m.id){if(seen.has(p+m.id))return;seen.add(p+m.id)}
 if(m.t==='chat'){const body=(m.parts||[{text:m.text}]).map(x=>x.emote?'<img class="e" alt="'+esc(x.name)+'" src="https://files.kick.com/emotes/'+encodeURIComponent(x.emote)+'/fullsize">':esc(x.text)).join('');
  add(p,tag(p)+badges(m.badges)+'<span class="n" style="color:'+esc(m.color||(p==='yt'?'#ff7a85':'#53fc18'))+'">'+esc(m.name)+'</span>: '+body,'',m.id)}
 else if(m.t==='event'&&!m.old)add(p,tag(p)+'<b>'+esc(m.name)+'</b> · '+esc(m.title)+(m.message?' — '+esc(m.message):''),'ev');
 else if(m.t==='error')add(p,tag(p)+'⚠ '+esc(m.message),'sys')}
function auth(){if(A&&A.youtube&&A.youtube.token&&rooms.yt&&rooms.yt.readyState===1)rooms.yt.send(JSON.stringify({t:'auth',token:A.youtube.token}))}

// --- permessi dal plugin e invio ---
let A=null;
window.pbAuth=d=>{const old=A&&A.youtube&&A.youtube.token;A=d;if(!old||!(A.youtube)||A.youtube.token!==old)auth()};
if(SRC.tw)twitch();if(SRC.kk)room('kk','/v1/kick/events?channel='+encodeURIComponent(SRC.kk));if(SRC.yt)room('yt','/v1/youtube/events?channel='+encodeURIComponent(SRC.yt));
if(window.pbAuthData)window.pbAuth(window.pbAuthData);
async function sendTo(p,t){
 if(p==='tw'){const a=A&&A.twitch;if(!a||!a.token)throw new Error('Twitch non collegato');
  const r=await fetch('https://api.twitch.tv/helix/chat/messages',{method:'POST',headers:{'Authorization':'Bearer '+a.token,'Client-Id':a.clientId,'Content-Type':'application/json'},body:JSON.stringify({broadcaster_id:a.userId,sender_id:a.userId,message:t})});
  if(!r.ok)throw new Error('Twitch '+r.status)}
 else if(p==='kk'){const a=A&&A.kick;if(!a||!a.token)throw new Error('Kick non collegato');
  const r=await fetch('/v1/kick/chat',{method:'POST',headers:{'Authorization':'Bearer '+a.token,'Content-Type':'application/json'},body:JSON.stringify({content:t,broadcaster_user_id:SRC.kk})});
  if(!r.ok)throw new Error('Kick '+r.status)}
 else if(p==='yt'){const a=A&&A.youtube;if(!a||!a.token)throw new Error('YouTube non collegato');
  const r=await fetch('/v1/youtube/chat',{method:'POST',headers:{'Authorization':'Bearer '+a.token,'Content-Type':'application/json'},body:JSON.stringify({text:t,channel:SRC.yt})});
  if(!r.ok){const j=await r.json().catch(()=>({}));throw new Error('YouTube: '+(j.error||r.status))}}}
async function send(){const t=input.value.trim();if(!t)return;input.value='';const list=to.value==='all'?on:[to.value];
 for(const p of list){try{await sendTo(p,t)}catch(e){add(p,tag(p)+'⚠ Messaggio non inviato: '+esc(e.message),'sys')}}}
input.addEventListener('keydown',e=>{if(e.key==='Enter')send()});document.getElementById('bSend').onclick=send;
chips();
</script></body></html>`;
