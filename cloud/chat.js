// Pagina della chat per il pannello «Chat Prime Broadcaster» di OBS (e riusabile altrove):
// chat di Twitch in sola lettura con emote Twitch, 7TV, BetterTTV, FrankerFaceZ (anche animate) e badge.
export const CHAT_HTML = `<!doctype html>
<html lang="it"><head><meta charset="utf-8"><title>Chat Prime Broadcaster</title>
<meta name="viewport" content="width=device-width,initial-scale=1">
<style>
html,body{margin:0;height:100%;background:#1e2028;color:#e6e7ee;font:12.5px/1.45 Inter,"Segoe UI",system-ui,sans-serif}
#head{position:absolute;top:0;left:0;right:0;height:43px;border-bottom:1px solid #262833;box-sizing:border-box}
#title{height:42px;display:flex;align-items:center;justify-content:center;font-weight:600;font-size:12px;position:relative}
#log .mb{display:none;gap:3px;margin-right:6px;vertical-align:-3px}body.modb #log .mb{display:inline-flex}#log .mb button{height:18px;width:18px;padding:0;display:inline-flex;align-items:center;justify-content:center;border-radius:4px;border:1px solid #3a3d4a;background:#272a34;color:#b8bac6;cursor:pointer}#log .mb button:hover{background:#4f1c22;border-color:#ff5a6e;color:#fff}#log .n{cursor:pointer}#log .n:hover{text-decoration:underline}#card{position:absolute;left:8px;right:8px;top:46px;bottom:52px;overflow:auto;background:#262832;border:1px solid #3a3d4a;border-radius:10px;padding:12px;display:none;z-index:6;box-shadow:0 8px 24px #0008}#card h3{margin:0 0 6px;font-size:14px}#card .i{color:#a9abb8;font-size:12px;line-height:1.7}#card .bt{display:flex;flex-wrap:wrap;gap:6px;margin-top:10px}#card .bt button{flex:1;min-width:80px;height:28px;border-radius:6px;border:1px solid #3a3d4a;background:#272a34;color:#e6e7ee;cursor:pointer;font-size:12px}#card .bt button.r{border-color:#7a2633;color:#ff8098}#card .x{position:absolute;right:8px;top:6px;border:0;background:none;color:#a9abb8;font-size:16px;cursor:pointer}
/* interruttori: pallino che va a destra (giallo) quando è acceso */
.sw{position:relative;width:38px;height:22px;border-radius:11px;border:1px solid #3a3d4a;background:#16171d;cursor:pointer;padding:0;flex:none}
.sw::after{content:'';position:absolute;top:3px;left:3px;width:14px;height:14px;border-radius:50%;background:#6b6e7a;transition:left .15s,background .15s}
.sw.on{background:#3a3220;border-color:#ffc83d}.sw.on::after{left:19px;background:#ffc83d}
#bSet{position:absolute;left:12px;top:8px;height:26px;width:26px;border-radius:6px;border:1px solid #3a3d4a;background:#272a34;color:#e6e7ee;cursor:pointer}
#bUs{position:absolute;right:12px;top:8px;height:26px;width:26px;border-radius:6px;border:1px solid #3a3d4a;background:#272a34;color:#e6e7ee;cursor:pointer}
#log{position:absolute;top:43px;left:0;right:0;bottom:47px;overflow-y:auto;padding:8px 0;box-sizing:border-box}
#bar{position:absolute;left:0;right:0;bottom:0;height:47px;display:flex;gap:6px;align-items:center;padding:8px 10px;box-sizing:border-box;border-top:1px solid #262833;background:#1e2028}
#bar input{flex:1;min-width:0;height:30px;border-radius:6px;border:1px solid #3a3d4a;background:#16171d;color:#e6e7ee;padding:0 10px;font:inherit;font-size:12px}
#bSend{background:#ffc83d!important;border:0!important;color:#14110a!important;font-weight:600!important;padding:0 12px;font-size:12px!important}
#bar button,.pop button{height:30px;min-width:30px;border-radius:6px;border:1px solid #3a3d4a;background:#272a34;color:#e6e7ee;cursor:pointer;font:inherit}
#bar button:hover,.pop button:hover{background:#323543}
.pop{position:absolute;left:8px;right:8px;bottom:48px;top:auto;max-height:60%;overflow:auto;background:#262832;border:1px solid #3a3d4a;border-radius:10px;padding:8px;display:none;z-index:5}
.pop h4{margin:6px 2px;font-size:12px;color:#a9abb8;text-transform:uppercase}
.grid img{height:28px;margin:3px;cursor:pointer}
.row{display:flex;justify-content:space-between;align-items:center;padding:4px 2px}
#menu{position:fixed;display:none;background:#262832;border:1px solid #3a3d4a;border-radius:8px;padding:4px;z-index:9;min-width:170px}
#menu div{padding:6px 10px;border-radius:6px;cursor:pointer}#menu div:hover{background:#323543}
#msg{color:#ffc27a;font-size:12px;padding:0 10px}
.m{padding:4px 12px;word-wrap:break-word}
.m:hover{background:#252731}
.n{font-weight:700}
.b{height:18px;width:18px;vertical-align:-4px;margin-right:3px}
.e{height:28px;vertical-align:middle;margin:-4px 1px}
.st{display:inline-grid;vertical-align:middle;margin:-4px 1px}
.st>img{grid-area:1/1;justify-self:center;align-self:center;margin:0}
.ev{background:#3a2f14;color:#ffe2a1;margin:6px 12px;padding:7px 10px;border-radius:6px;font-size:12px}.ev:hover{background:#3a2f14}
.sys{color:#a9abb8;font-style:italic}
.mention{background:#4a2a2a}
#more{position:fixed;left:50%;bottom:52px;transform:translateX(-50%);display:none;background:#6d5bd0;color:#fff;border:0;border-radius:16px;padding:6px 14px;font-weight:700;cursor:pointer}
</style></head><body><div id="head"><div id="title"><span id="chName">Chat</span><button id="bSet" title="Impostazioni della chat">⚙</button><button id="bUs" title="Utenti in chat">≡</button></div></div><div id="log"></div><button id="more">Nuovi messaggi ↓</button>
<div class="pop" id="emotesPop"></div><div class="pop" id="usersPop"></div><div class="pop" id="setPop"></div>
<div id="bar"><input id="text" maxlength="500" placeholder="Accedi dal pannello Prime Broadcaster per scrivere" disabled>
<button id="bEm" title="Emote">☺</button><button id="bSend" title="Invia">Invia</button></div>
<div id="menu"><div data-a="in">Zoom +</div><div data-a="out">Zoom −</div><div data-a="reset">Ripristina zoom</div><div data-a="reload">Aggiorna</div><div data-a="copy">Copia</div></div>
<script>
const P=new URLSearchParams(location.search);const CH=(P.get('channel')||'').toLowerCase();const RO=P.get('ro')==='1';
const log=document.getElementById('log'),more=document.getElementById('more');
const emotes=new Map();let badges={};let pinned=true;
log.addEventListener('scroll',()=>{pinned=log.scrollTop+log.clientHeight>=log.scrollHeight-30;if(pinned)more.style.display='none'});
more.onclick=()=>{log.scrollTop=log.scrollHeight};
const esc=s=>s.replace(/[&<>"]/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c]));
async function j(u){try{const r=await fetch(u);return r.ok?await r.json():null}catch(e){return null}}
function addSet(list){for(const[k,v,zw]of list)if(k&&v)emotes.set(k,{u:v,zw:!!zw})}
async function loadEmotes(id){
 const [g7,c7,gb,cb,gf,cf,bg,bc]=await Promise.all([j('https://7tv.io/v3/emote-sets/global'),j('https://7tv.io/v3/users/twitch/'+id),
 j('https://api.betterttv.net/3/cached/emotes/global'),j('https://api.betterttv.net/3/cached/users/twitch/'+id),
 j('https://api.frankerfacez.com/v1/set/global'),j('https://api.frankerfacez.com/v1/room/id/'+id),
 j('https://api.ivr.fi/v2/twitch/badges/global'),j('https://api.ivr.fi/v2/twitch/badges/channel?id='+id)]);
 const ffz=d=>{const o=[];if(d&&d.sets)for(const s of Object.values(d.sets))for(const e of s.emoticons||[]){const u=e.animated?(e.animated['2']||e.animated['1']):(e.urls['2']||e.urls['1']);o.push([e.name,u,e.modifier===true])}return o};
 addSet(ffz(gf));addSet(ffz(cf));
 const BZW=['IceCold','SoSnowy','SantaHat','TopHat','CandyCane','ReinDeer','cvHazmat','cvMask'];
 const bt=a=>(a||[]).map(e=>[e.code,'https://cdn.betterttv.net/emote/'+e.id+'/2x',e.modifier===true||BZW.includes(e.code)]);
 addSet(bt(gb));if(cb){addSet(bt(cb.channelEmotes));addSet(bt(cb.sharedEmotes))}
 const sv=s=>((s&&s.emotes)||[]).map(e=>[e.name,'https:'+e.data.host.url+'/2x.webp',((e.flags||0)&1)||(((e.data&&e.data.flags)||0)&256)]);
 addSet(sv(g7));if(c7)addSet(sv(c7.emote_set));
 for(const set of [...(bg||[]),...(bc||[])])for(const v of set.versions||[])badges[set.set_id+'/'+v.id]=v.image_url_2x||v.image_url_1x;
}
function tags(raw){const t={};for(const kv of raw.split(';')){const i=kv.indexOf('=');t[kv.slice(0,i)]=kv.slice(i+1).replace(/\\\\s/g,' ').replace(/\\\\:/g,';').replace(/\\\\\\\\/g,'\\\\')}return t}
function render(text,t){
 // Le emote «sovrapposte» (zero-width di 7TV, BetterTTV, FFZ: pioggia, cappelli, ...) vanno sopra
 // l'emote precedente, come su Twitch con 7TV.
 const parts=[];
 const pushEmote=(u,name,zw)=>{if(zw){for(let i=parts.length-1;i>=0;i--){const p=parts[i];if(p.k==='e'){p.imgs.push([u,name]);parts.length=i+1;return}if(p.s.trim())break}}parts.push({k:'e',imgs:[[u,name]]})};
 const pushText=s=>{for(const w of s.split(/(\\s+)/)){if(!w)continue;const em=emotes.get(w);if(em)pushEmote(em.u,w,em.zw);else parts.push({k:'t',s:w})}};
 const chars=[...text];const tw=[];
 if(t.emotes)for(const part of t.emotes.split('/')){const[id,pos]=part.split(':');if(!pos)continue;for(const r of pos.split(',')){const[a,b]=r.split('-').map(Number);tw.push([a,b,id])}}
 tw.sort((x,y)=>x[0]-y[0]);let i=0;
 for(const[a,b,id]of tw){pushText(chars.slice(i,a).join(''));pushEmote('https://static-cdn.jtvnw.net/emoticons/v2/'+id+'/default/dark/2.0',chars.slice(a,b+1).join(''),false);i=b+1}
 pushText(chars.slice(i).join(''));
 return parts.map(p=>p.k==='t'?esc(p.s):'<span class="st">'+p.imgs.map(([u,n])=>'<img class="e" alt="'+esc(n)+'" title="'+esc(n)+'" src="'+esc(u)+'">').join('')+'</span>').join('');
}
function add(html,cls){const d=document.createElement('div');d.className='m '+(cls||'');d.innerHTML=html;log.appendChild(d);while(log.children.length>400)log.firstChild.remove();if(pinned)log.scrollTop=log.scrollHeight;else more.style.display='block'}
function line(t,user,text,action){
 const color=t.color||'#b57bff';let b='';for(const x of (t.badges||'').split(',').filter(Boolean)){const u=badges[x];if(u)b+='<img class="b" src="'+esc(u)+'" alt="">'}
 const body=render(text,t);const me=CH&&text.toLowerCase().includes('@'+CH);
 remember(user,text);
 add((user?'<span class="mb" data-u="'+esc(user)+'"><button data-m="to" title="Sospendi 10 minuti"><svg viewBox="0 0 16 16" width="11" height="11" fill="none" stroke="currentColor" stroke-width="1.6"><circle cx="8" cy="8" r="6"/><path d="M8 4.5V8l2.5 1.5"/></svg></button><button data-m="ban" title="Banna"><svg viewBox="0 0 16 16" width="11" height="11" fill="none" stroke="currentColor" stroke-width="1.6"><circle cx="8" cy="8" r="6"/><path d="M3.8 3.8l8.4 8.4"/></svg></button></span>':'')+b+'<span class="n" data-u="'+esc(user||'')+'" style="color:'+esc(color)+'">'+esc(t['display-name']||user)+'</span>'+(action?' ':': ')+'<span style="color:'+(action?esc(color):'#dadce5')+'">'+body+'</span>',me?'mention':'');
}
let roomLoaded=false;
function connect(){
 const ws=new WebSocket('wss://irc-ws.chat.twitch.tv:443');
 ws.onopen=()=>{ws.send('CAP REQ :twitch.tv/tags twitch.tv/commands');ws.send('PASS SCHMOOPIIE');ws.send('NICK justinfan'+(10000+Math.floor(Math.random()*80000)));ws.send('JOIN #'+CH)};
 ws.onmessage=ev=>{for(const raw of ev.data.split('\\r\\n')){if(!raw)continue;if(raw.startsWith('PING')){ws.send('PONG :tmi.twitch.tv');continue}
  let rest=raw,t={};if(rest[0]==='@'){const sp=rest.indexOf(' ');t=tags(rest.slice(1,sp));rest=rest.slice(sp+1)}
  let prefix='';if(rest[0]===':'){const sp=rest.indexOf(' ');prefix=rest.slice(1,sp);rest=rest.slice(sp+1)}
  const ti=rest.indexOf(' :');const trailing=ti>=0?rest.slice(ti+2):'';const cmd=(ti>=0?rest.slice(0,ti):rest).split(' ')[0];
  const user=prefix.split('!')[0];
  if(cmd==='ROOMSTATE'&&!roomLoaded&&t['room-id']){roomLoaded=true;loadEmotes(t['room-id'])}
  else if(cmd==='PRIVMSG'){let text=trailing,action=false;if(text.startsWith('\\u0001ACTION ')){text=text.slice(8,-1);action=true}
   if(t.bits)add('◆ <b>'+esc(t['display-name']||user)+'</b> '+esc(t.bits)+' bit','ev');line(t,user,text,action)}
  else if(cmd==='USERNOTICE'){add('★ '+esc(t['system-msg']||'')+(trailing?' — '+render(trailing,t):''),'ev')}
  else if(cmd==='CLEARCHAT'){if(trailing){for(const el of [...log.children])if(el.dataset.u===trailing)el.remove()}}
  else if(cmd==='RECONNECT')ws.close();
 }};
 ws.onclose=()=>setTimeout(connect,3000);
}

// --- zoom e menu del tasto destro ---
let zoom=+(localStorage.getItem('pbZoom')||1);function applyZoom(){document.body.style.zoom=zoom;localStorage.setItem('pbZoom',zoom)}applyZoom();
const menu=document.getElementById('menu');
document.addEventListener('contextmenu',e=>{e.preventDefault();menu.style.display='block';menu.style.left=Math.min(e.clientX/zoom,innerWidth/zoom-180)+'px';menu.style.top=Math.min(e.clientY/zoom,innerHeight/zoom-180)+'px'});
document.addEventListener('click',e=>{if(!menu.contains(e.target))menu.style.display='none'});
menu.onclick=e=>{const a=e.target.dataset.a;menu.style.display='none';if(a==='in')zoom=Math.min(3,+(zoom+0.1).toFixed(2));if(a==='out')zoom=Math.max(0.5,+(zoom-0.1).toFixed(2));if(a==='reset')zoom=1;if(a==='reload')location.reload();if(a==='copy')document.execCommand('copy');applyZoom()};
document.addEventListener('wheel',e=>{if(e.ctrlKey){e.preventDefault();zoom=Math.min(3,Math.max(0.5,+(zoom+(e.deltaY<0?0.1:-0.1)).toFixed(2)));applyZoom()}},{passive:false});
// --- scrivere e moderare (permessi dati dal plugin, mai nell'indirizzo) ---
let A=null;const input=document.getElementById('text');
async function helix(method,path,body){if(!A)return null;if(A.remote){add('Dalla regia nel browser si possono scrivere messaggi, sospendere e bannare. Il resto si fa dal pannello in OBS.','sys');return null}const r=await fetch('https://api.twitch.tv/helix/'+path,{method,headers:{'Authorization':'Bearer '+A.token,'Client-Id':A.clientId,'Content-Type':'application/json'},body:body?JSON.stringify(body):undefined});
 if(r.status===204)return {};let j=null;try{j=await r.json()}catch(e){}if(!r.ok){const msg=(j&&j.message)||('Errore '+r.status);
 if(/scope/i.test(msg)){if(!window.__pbScope){window.__pbScope=1;add('⚠ Mancano dei permessi di Twitch: nel pannello Prime Broadcaster premi il tasto di Twitch in basso («Scollega») e poi «Collega», oppure esci e rientra.','sys')}}
 else add('⚠ '+esc(msg),'sys');return null}return j}
window.pbAuth=d=>{const first=!A;A=d;input.disabled=false;input.placeholder='Scrivi in chat… (/help per i comandi)';if(first)loadMyEmotes()};
if(window.pbAuthData)window.pbAuth(window.pbAuthData);
// Comandi come nella chat di Twitch: si eseguono e basta, non finiscono in chat.
async function userId(login){login=(login||'').replace(/^@/,'').toLowerCase();if(!login)return null;const j=await helix('GET','users?login='+encodeURIComponent(login));const u=j&&j.data&&j.data[0];if(!u){add('⚠ Utente non trovato: '+esc(login),'sys');return null}return u}
const B=()=>'broadcaster_id='+A.broadcasterId,BM=()=>B()+'&moderator_id='+A.userId;
function dur(s){if(!s)return 600;const m=/^(\\d+)([smhdw]?)$/.exec(s);if(!m)return parseInt(s)||600;return (+m[1])*({'':1,s:1,m:60,h:3600,d:86400,w:604800}[m[2]])}
const ok=t=>add('✔ '+esc(t),'sys');
// Tasti da moderatore accanto ai nomi (si accendono dalle impostazioni ⚙)
let MODB=localStorage.getItem('pbModButtons')!=='0'; // accesi di basedocument.body.classList.toggle('modb',MODB);
// Cronologia di chi scrive (per la scheda utente): ultimi messaggi di ogni persona, tenuti anche alla riapertura
let HIST={};try{HIST=JSON.parse(localStorage.getItem('pbUserHist')||'{}')}catch(e){}
let histSave=null;
function remember(user,text){if(!user)return;const k=user.toLowerCase();const l=HIST[k]||(HIST[k]=[]);l.push([Date.now(),text]);if(l.length>50)l.shift();
 const keys=Object.keys(HIST);if(keys.length>400)delete HIST[keys[0]];
 clearTimeout(histSave);histSave=setTimeout(()=>{try{localStorage.setItem('pbUserHist',JSON.stringify(HIST))}catch(e){}},2000)}
// Apre una finestra di Twitch dentro OBS (passa dal plugin col titolo della pagina)
function openTwitch(u){document.title='pbopen:'+u;setTimeout(()=>{document.title='Chat Prime Broadcaster'},300)}
// Scheda utente (clic sul nome), come su Twitch
const card=document.createElement('div');card.id='card';document.body.appendChild(card);
document.addEventListener('click',e=>{if(card.style.display==='block'&&!card.contains(e.target)&&!(e.target.closest&&e.target.closest('.n')))card.style.display='none'});
async function showCard(login){if(A&&A.remote){remoteCard(login);return}if(!A){add('Accedi dal pannello Prime Broadcaster per vedere le informazioni.','sys');return}
 card.innerHTML='<button class="x">×</button><h3>'+esc(login)+'</h3><div class="i">Carico…</div>';card.style.display='block';card.querySelector('.x').onclick=()=>card.style.display='none';
 const u=await userId(login);if(!u){card.style.display='none';return}
 const d=x=>new Date(x).toLocaleDateString('it-IT',{day:'numeric',month:'long',year:'numeric'});
 const [f,b,sb,md,vp]=await Promise.all([helix('GET','channels/followers?'+B()+'&user_id='+u.id),helix('GET','moderation/banned?'+B()+'&user_id='+u.id),
  helix('GET','subscriptions?'+B()+'&user_id='+u.id),helix('GET','moderation/moderators?'+B()+'&user_id='+u.id),helix('GET','channels/vips?'+B()+'&user_id='+u.id)]);
 const fo=f&&f.data&&f.data[0],ba=b&&b.data&&b.data[0],su=sb&&sb.data&&sb.data[0],isMod=!!(md&&md.data&&md.data[0]),isVip=!!(vp&&vp.data&&vp.data[0]);
 const subTxt=su?('abbonato Tier '+(+su.tier/1000)+(su.is_gift?' (regalato da '+esc(su.gifter_name)+')':'')):'non abbonato';
 card.innerHTML='<button class="x">×</button><h3><img src="'+esc(u.profile_image_url)+'" style="width:28px;height:28px;border-radius:6px;vertical-align:middle;margin-right:8px">'+esc(u.display_name)+(isMod?' · <span style="color:#3cdc8c">moderatore</span>':'')+(isVip?' · <span style="color:#ff6ec7">VIP</span>':'')+'</h3>'
  +'<div class="i">Account creato il '+d(u.created_at)+'<br>'+(fo?'Segue dal '+d(fo.followed_at):'Non segue il canale')+'<br>'+subTxt
  +(ba?'<br><span style="color:#ff8098">'+(ba.expires_at?'In timeout fino alle '+new Date(ba.expires_at).toLocaleTimeString('it-IT'):'Bannato')+'</span>':'')+'</div>'
  +'<button class="tw" style="width:100%;margin-top:10px;height:30px;border-radius:6px;border:1px solid #ffc83d;background:#3a3220;color:#ffc83d;font-weight:600;cursor:pointer">Scheda di Twitch (tutta la cronologia)</button>'
  +'<h4 style="margin:12px 0 4px;font-size:12px;color:#a9abb8">Messaggi in chat</h4><div style="max-height:160px;overflow:auto;font-size:12px;line-height:1.5;background:#1e2028;border-radius:6px;padding:6px 8px">'
  +((HIST[login.toLowerCase()]||[]).slice().reverse().map(([t,m])=>'<div><span style="color:#8a8d9a">'+new Date(t).toLocaleString('it-IT',{day:'2-digit',month:'2-digit',hour:'2-digit',minute:'2-digit'})+'</span> '+esc(m)+'</div>').join('')||'<div style="color:#8a8d9a">Nessun messaggio visto da quando è aperta la chat.</div>')+'</div>'
  +'<div class="bt"><button data-c="to1">Sospendi 1 min</button><button data-c="to10">Sospendi 10 min</button><button class="r" data-c="ban">Banna</button>'
  +(ba?'<button data-c="unban">Togli ban/timeout</button>':'')+''+'<button data-c="'+(isMod?'unmod':'mod')+'">'+(isMod?'Togli mod':'Fai mod')+'</button><button data-c="'+(isVip?'unvip':'vip')+'">'+(isVip?'Togli VIP':'Fai VIP')+'</button></div>';
 card.querySelector('.x').onclick=()=>card.style.display='none';
 card.querySelector('.tw').onclick=()=>openTwitch('https://www.twitch.tv/popout/'+encodeURIComponent(CH)+'/viewercard/'+encodeURIComponent(login));
 card.querySelector('.bt').onclick=async e=>{const c=e.target.dataset&&e.target.dataset.c;if(!c)return;
  if(c==='twcard'){openTwitch('https://www.twitch.tv/popout/'+encodeURIComponent(CH)+'/viewercard/'+encodeURIComponent(login));return}
  if(c==='to1')await CMD.timeout([login,'1m']);else if(c==='to10')await CMD.timeout([login,'10m']);
  else if(c==='ban'){if(!confirm('Bannare '+login+'?'))return;await CMD.ban([login])}else await CMD[c]([login]);
  card.style.display='none'}}
document.getElementById('log').addEventListener('click',async e=>{const n=e.target.closest&&e.target.closest('.n');if(n&&n.dataset.u){showCard(n.dataset.u);return}
 const b=e.target.closest&&e.target.closest('.mb button');if(!b)return;const u=b.parentNode.dataset.u;
 if(b.dataset.m==='to')await CMD.timeout([u,'10m']);else if(confirm('Bannare '+u+'?'))await CMD.ban([u])});
const CMD={
 mod:async a=>{const u=await userId(a[0]);if(u&&await helix('POST','moderation/moderators?'+B()+'&user_id='+u.id))ok(u.display_name+' ora è moderatore')},
 unmod:async a=>{const u=await userId(a[0]);if(u&&await helix('DELETE','moderation/moderators?'+B()+'&user_id='+u.id))ok(u.display_name+' non è più moderatore')},
 vip:async a=>{const u=await userId(a[0]);if(u&&await helix('POST','channels/vips?'+B()+'&user_id='+u.id))ok(u.display_name+' ora è VIP')},
 unvip:async a=>{const u=await userId(a[0]);if(u&&await helix('DELETE','channels/vips?'+B()+'&user_id='+u.id))ok(u.display_name+' non è più VIP')},
 ban:async a=>{const u=await userId(a[0]);if(u&&await helix('POST','moderation/bans?'+BM(),{data:{user_id:u.id,reason:a.slice(1).join(' ')}}))ok(u.display_name+' bannato')},
 timeout:async a=>{const u=await userId(a[0]);const d=dur(a[1]);if(u&&await helix('POST','moderation/bans?'+BM(),{data:{user_id:u.id,duration:d,reason:a.slice(2).join(' ')}}))ok(u.display_name+' in timeout per '+d+' secondi')},
 unban:async a=>{const u=await userId(a[0]);if(u&&await helix('DELETE','moderation/bans?'+BM()+'&user_id='+u.id))ok(u.display_name+' sbannato')},
 clear:async()=>{if(await helix('DELETE','moderation/chat?'+BM()))ok('Chat pulita')},
 slow:async a=>{if(await helix('PATCH','chat/settings?'+BM(),{slow_mode:true,slow_mode_wait_time:parseInt(a[0])||30}))ok('Modalità lenta attiva')},
 slowoff:async()=>{if(await helix('PATCH','chat/settings?'+BM(),{slow_mode:false}))ok('Modalità lenta spenta')},
 followers:async a=>{if(await helix('PATCH','chat/settings?'+BM(),{follower_mode:true,follower_mode_duration:Math.round(dur(a[0]||'0')/60)}))ok('Solo follower')},
 followersoff:async()=>{if(await helix('PATCH','chat/settings?'+BM(),{follower_mode:false}))ok('Chat aperta a tutti')},
 subscribers:async()=>{if(await helix('PATCH','chat/settings?'+BM(),{subscriber_mode:true}))ok('Solo abbonati')},
 subscribersoff:async()=>{if(await helix('PATCH','chat/settings?'+BM(),{subscriber_mode:false}))ok('Chat aperta a tutti')},
 emoteonly:async()=>{if(await helix('PATCH','chat/settings?'+BM(),{emote_mode:true}))ok('Solo emote')},
 emoteonlyoff:async()=>{if(await helix('PATCH','chat/settings?'+BM(),{emote_mode:false}))ok('Solo emote spento')},
 uniquechat:async()=>{if(await helix('PATCH','chat/settings?'+BM(),{unique_chat_mode:true}))ok('Chat unica attiva')},
 uniquechatoff:async()=>{if(await helix('PATCH','chat/settings?'+BM(),{unique_chat_mode:false}))ok('Chat unica spenta')},
 announce:async a=>{if(await helix('POST','chat/announcements?'+BM(),{message:a.join(' ')}))ok('Annuncio mandato')},
 raid:async a=>{const u=await userId(a[0]);if(u&&await helix('POST','raids?from_broadcaster_id='+A.broadcasterId+'&to_broadcaster_id='+u.id))ok('Raid verso '+u.display_name+' in preparazione')},
 unraid:async()=>{if(await helix('DELETE','raids?'+B()))ok('Raid annullato')},
 shoutout:async a=>{const u=await userId(a[0]);if(u&&await helix('POST','chat/shoutouts?from_broadcaster_id='+A.broadcasterId+'&to_broadcaster_id='+u.id+'&moderator_id='+A.userId))ok('Shoutout a '+u.display_name)},
 marker:async a=>{if(await helix('POST','streams/markers',{user_id:A.broadcasterId,description:a.join(' ')}))ok('Segnalibro messo')},
 commercial:async a=>{if(await helix('POST','channels/commercial',{broadcaster_id:A.broadcasterId,length:parseInt(a[0])||30}))ok('Pubblicità partita')},
 color:async a=>{if(await helix('PUT','chat/color?user_id='+A.userId+'&color='+encodeURIComponent(a[0]||'')))ok('Colore cambiato')},
 w:async a=>{const u=await userId(a[0]);if(u&&await helix('POST','whispers?from_user_id='+A.userId+'&to_user_id='+u.id,{message:a.slice(1).join(' ')}))ok('Sussurro a '+u.display_name)},
 goal:async()=>{if(A.userId!==A.broadcasterId){add('⚠ /goal funziona solo se nel plugin è collegato l\\'account proprietario del canale (Twitch non lo mostra ai moderatori).','sys');return}const j=await helix('GET','goals?'+B());const g=j&&j.data||[];if(!g.length){add('Nessun obiettivo attivo. Gli obiettivi si creano dal pannello di Twitch: Dashboard → Obiettivi (Twitch non permette di crearli da altre app).','sys');return}
  for(const x of g)add('🎯 '+esc(x.description||x.type)+': '+x.current_amount+' / '+x.target_amount,'sys');
  add('Per cambiare obiettivo, titolo o numero: <a href="#" onclick="openTwitch(\\'https://dashboard.twitch.tv/u/'+esc(CH)+'/stream-manager\\');return false" style="color:#ffc83d">apri il gestore della diretta di Twitch</a> (Twitch non lascia modificare gli obiettivi da altre app).','sys')},
 help:async()=>add('Comandi: /user nome /mods /vips /warn nome motivo /block /unblock /shield /shieldoff /mod /unmod /vip /unvip /ban /unban /timeout nome 10m /untimeout /clear /slow 30 /slowoff /followers 10m /followersoff /subscribers /subscribersoff /emoteonly /emoteonlyoff /uniquechat /uniquechatoff /announce testo /raid nome /unraid /shoutout nome /marker /commercial 30 /color red /w nome testo /goal','sys'),
};
CMD.so=CMD.shoutout;CMD.untimeout=CMD.unban;CMD.whisper=CMD.w;CMD.comandi=CMD.help;
// nomi in italiano e quelli di uso comune
Object.assign(CMD,{annuncio:CMD.announce,annuncia:CMD.announce,sospendi:CMD.timeout,to:CMD.timeout,banna:CMD.ban,sbanna:CMD.unban,pulisci:CMD.clear,
 vipremove:CMD.unvip,modremove:CMD.unmod,
 delete:async a=>{if(await helix('DELETE','moderation/chat?'+BM()+'&message_id='+encodeURIComponent(a[0]||'')))ok('Messaggio cancellato')},
 shield:async()=>{if(await helix('PUT','moderation/shield_mode?'+BM(),{is_active:true}))ok('Modalità scudo attiva')},
 shieldoff:async()=>{if(await helix('PUT','moderation/shield_mode?'+BM(),{is_active:false}))ok('Modalità scudo spenta')},
 // Scheda utente come su Twitch: quando si è iscritto, da quando segue, se è bannato/in timeout
 user:async a=>{if(a[0])await showCard(a[0].replace(/^@/,''))},
 mods:async()=>{const j=await helix('GET','moderation/moderators?'+B()+'&first=100');const l=(j&&j.data||[]).map(x=>x.user_name);add('Moderatori ('+l.length+'): '+esc(l.join(', ')||'nessuno'),'sys')},
 vips:async()=>{const j=await helix('GET','channels/vips?'+B()+'&first=100');const l=(j&&j.data||[]).map(x=>x.user_name);add('VIP ('+l.length+'): '+esc(l.join(', ')||'nessuno'),'sys')},
 warn:async a=>{const u=await userId(a[0]);if(u&&await helix('POST','moderation/warnings?'+BM(),{data:{user_id:u.id,reason:a.slice(1).join(' ')||'Avvertimento'}}))ok('Avvertimento a '+u.display_name)},
 block:async a=>{const u=await userId(a[0]);if(u&&await helix('PUT','users/blocks?target_user_id='+u.id))ok(u.display_name+' bloccato')},
 unblock:async a=>{const u=await userId(a[0]);if(u&&await helix('DELETE','users/blocks?target_user_id='+u.id))ok(u.display_name+' sbloccato')}});
CMD.utente=CMD.user;CMD.avverti=CMD.warn;
// --- Regia nel browser: messaggi e tasti da moderatore passano da OBS (il permesso di Twitch resta sul PC) ---
const REGIA=P.get('regia')==='1'&&window.parent!==window;
const rqWait=new Map();let rqN=0;
function rq(o){return new Promise(res=>{const id=++rqN;rqWait.set(id,res);parent.postMessage(Object.assign({pb:'chat',id},o),location.origin);setTimeout(()=>{if(rqWait.delete(id))res({ok:false,error:'OBS non risponde'})},15000)})}
window.addEventListener('message',e=>{const d=e.data;if(e.origin!==location.origin||!d||d.pb!=='chat_r')return;const r=rqWait.get(d.id);if(r){rqWait.delete(d.id);r(d)}});
async function remoteMod(action,login,seconds){login=(login||'').replace(/^@/,'');if(!login){add('⚠ Scrivi il nome: es. /timeout nome 10m','sys');return}
 const r=await rq({cmd:'chat_mod',action,login,seconds});if(r.ok)ok(r.text||'Fatto');else add('⚠ '+esc(r.error||'comando non riuscito'),'sys')}
function remoteCard(login){card.innerHTML='<button class="x">×</button><h3>'+esc(login)+'</h3><div class="i">Messaggi visti in questa chat:</div>'
  +'<div style="max-height:160px;overflow:auto;font-size:12px;line-height:1.5;background:#1e2028;border-radius:6px;padding:6px 8px;margin-top:4px">'
  +((HIST[login.toLowerCase()]||[]).slice().reverse().map(([t,m])=>'<div><span style="color:#8a8d9a">'+new Date(t).toLocaleTimeString('it-IT',{hour:'2-digit',minute:'2-digit'})+'</span> '+esc(m)+'</div>').join('')||'<div style="color:#8a8d9a">Nessun messaggio.</div>')+'</div>'
  +'<div class="bt"><button data-c="60">Sospendi 1 min</button><button data-c="600">Sospendi 10 min</button><button class="r" data-c="ban">Banna</button><button data-c="unban">Togli ban/timeout</button></div>';
 card.style.display='block';card.querySelector('.x').onclick=()=>card.style.display='none';
 card.querySelector('.bt').onclick=async e=>{const c=e.target.dataset&&e.target.dataset.c;if(!c)return;
  if(c==='ban'){if(!confirm('Bannare '+login+'?'))return;await remoteMod('ban',login)}else if(c==='unban')await remoteMod('unban',login);else await remoteMod('timeout',login,+c);
  card.style.display='none'}}
if(REGIA){
 Object.assign(CMD,{timeout:a=>remoteMod('timeout',a[0],dur(a[1])),ban:a=>remoteMod('ban',a[0]),unban:a=>remoteMod('unban',a[0]),
  help:async()=>add('Dalla regia: /timeout nome 10m · /ban nome · /unban nome (anche /sospendi, /banna, /sbanna). Oppure i tasti accanto ai nomi.','sys')});
 Object.assign(CMD,{to:CMD.timeout,sospendi:CMD.timeout,banna:CMD.ban,sbanna:CMD.unban,untimeout:CMD.unban,comandi:CMD.help});
 A={remote:true};input.disabled=false;input.placeholder='Scrivi in chat… (/help per i comandi)';
}

// Cronologia: freccia su = messaggi vecchi, freccia giù = più recenti (come su Twitch)
const hist=JSON.parse(localStorage.getItem('pbHist')||'[]');let hi=-1,draft='';
input.addEventListener('keydown',e=>{if(e.key==='ArrowUp'&&hist.length){if(hi===-1)draft=input.value;hi=Math.min(hist.length-1,hi+1);input.value=hist[hist.length-1-hi];e.preventDefault()}
 else if(e.key==='ArrowDown'&&hi>=0){hi--;input.value=hi<0?draft:hist[hist.length-1-hi];e.preventDefault()}});
async function send(){if(!input.value.trim()||!A)return;const m=input.value;input.value='';
 hi=-1;if(hist[hist.length-1]!==m){hist.push(m);if(hist.length>100)hist.shift();localStorage.setItem('pbHist',JSON.stringify(hist))}
 if(m.startsWith('/')){const parts=m.slice(1).trim().split(/\\s+/);const c=CMD[(parts.shift()||'').toLowerCase()];
  if(c){try{await c(parts)}catch(e){add('⚠ '+esc(String(e)),'sys')}}else add('⚠ Comando «/'+esc(m.slice(1).split(/\\s+/)[0])+'» non esiste. Scrivi /help per la lista.','sys');return}
 if(A.remote){const r=await rq({cmd:'chat_send',text:m});if(!r.ok){add('⚠ Messaggio non inviato: '+esc(r.error||''),'sys');input.value=m}return}
 const j=await helix('POST','chat/messages',{broadcaster_id:A.broadcasterId,sender_id:A.userId,message:m});
 if(j&&j.data&&j.data[0]&&!j.data[0].is_sent)add('⚠ Messaggio non inviato: '+esc((j.data[0].drop_reason||{}).message||''),'sys')}
input.addEventListener('keydown',e=>{if(e.key==='Enter')send()});document.getElementById('bSend').onclick=send;
const pops=['emotesPop','usersPop','setPop'].map(id=>document.getElementById(id));
function toggle(p){const open=p.style.display==='block';pops.forEach(x=>x.style.display='none');p.style.display=open?'none':'block';return !open}
let myEmotes=[];
async function loadMyEmotes(){let cur='';myEmotes=[];for(let i=0;i<5;i++){const j=await helix('GET','chat/emotes/user?user_id='+A.userId+'&broadcaster_id='+A.broadcasterId+(cur?'&after='+cur:''));if(!j)break;
 for(const e of j.data||[])myEmotes.push([e.name,j.template.replace('{{id}}',e.id).replace('{{format}}',e.format.includes('animated')?'animated':'static').replace('{{theme_mode}}','dark').replace('{{scale}}','2.0')]);cur=j.pagination&&j.pagination.cursor;if(!cur)break}}
document.getElementById('bEm').onclick=()=>{const p=pops[0];if(!toggle(p))return;
 const sec=(t,list)=>list.length?'<h4>'+t+'</h4><div class="grid">'+list.map(([n,u])=>'<img src="'+esc(u)+'" title="'+esc(n)+'" data-n="'+esc(n)+'">').join('')+'</div>':'';
 const third=[...emotes.entries()].map(([n,v])=>[n,v.u]);p.innerHTML=sec('Twitch',myEmotes)+sec('7TV · BetterTTV · FrankerFaceZ',third)||'Nessuna emote';
 p.onclick=e=>{const n=e.target.dataset&&e.target.dataset.n;if(n){input.value+=(input.value&&!input.value.endsWith(' ')?' ':'')+n+' ';input.focus()}}};
document.getElementById('bUs').onclick=async()=>{const p=pops[1];if(!toggle(p))return;if(A&&A.remote){p.textContent='Gli utenti in chat si vedono dal pannello in OBS.';return}if(!A){p.textContent='Accedi dal pannello Prime Broadcaster.';return}
 p.textContent='Carico…';const names=[];let cur='';for(let i=0;i<10;i++){const j=await helix('GET','chat/chatters?broadcaster_id='+A.broadcasterId+'&moderator_id='+A.userId+'&first=1000'+(cur?'&after='+cur:''));if(!j)break;for(const u of j.data||[])names.push(u.user_name);cur=j.pagination&&j.pagination.cursor;if(!cur)break}
 names.sort((a,b)=>a.localeCompare(b));p.innerHTML='<h4>Utenti in chat ('+names.length+')</h4>'+names.map(n=>'<div>'+esc(n)+'</div>').join('')};
document.getElementById('bSet').onclick=async()=>{const p=pops[2];if(!toggle(p))return;if(A&&A.remote){p.innerHTML='<h4>Impostazioni della chat</h4><div class="row"><span>Tasti da moderatore (⏱ 10 min, ⛔ ban)</span><button data-k="modb">'+(MODB?'Attiva':'Spenta')+'</button></div>';
  p.onclick=e=>{if(!(e.target.dataset&&e.target.dataset.k==='modb'))return;MODB=!MODB;document.body.classList.toggle('modb',MODB);localStorage.setItem('pbModButtons',MODB?'1':'0');e.target.textContent=MODB?'Attiva':'Spenta'};return}if(!A){p.textContent='Accedi dal pannello Prime Broadcaster.';return}
 const [cs,sh]=await Promise.all([helix('GET','chat/settings?broadcaster_id='+A.broadcasterId+'&moderator_id='+A.userId),helix('GET','moderation/shield_mode?broadcaster_id='+A.broadcasterId+'&moderator_id='+A.userId)]);
 const c=(cs&&cs.data&&cs.data[0])||{};const shield=!!(sh&&sh.data&&sh.data[0]&&sh.data[0].is_active);
 const opts=[['emote_mode','Solo emote'],['follower_mode','Solo follower'],['subscriber_mode','Solo abbonati'],['slow_mode','Modalità lenta'],['unique_chat_mode','Chat unica']];
 p.innerHTML='<h4>Impostazioni della chat</h4>'+opts.map(([k,l])=>'<div class="row"><span>'+l+'</span><button data-k="'+k+'">'+(c[k]?'Attiva':'Spenta')+'</button></div>').join('')+'<div class="row"><span>🛡 Modalità scudo</span><button data-k="shield">'+(shield?'Attiva':'Spenta')+'</button></div>'+'<div class="row"><span>Tasti da moderatore (⏱ 10 min, ⛔ ban)</span><button data-k="modb">'+(MODB?'Attiva':'Spenta')+'</button></div>';
 p.onclick=async e=>{const k=e.target.dataset&&e.target.dataset.k;if(!k)return;const on=!e.target.classList.contains('on');
  if(k==='modb'){MODB=on;document.body.classList.toggle('modb',on);localStorage.setItem('pbModButtons',on?'1':'0');e.target.classList.toggle('on',on);return}
  const ok=k==='shield'?await helix('PUT','moderation/shield_mode?broadcaster_id='+A.broadcasterId+'&moderator_id='+A.userId,{is_active:on})
   :await helix('PATCH','chat/settings?broadcaster_id='+A.broadcasterId+'&moderator_id='+A.userId,{[k]:on});if(ok)e.target.classList.toggle('on',on)}};
if(RO){document.getElementById('bar').style.display='none';log.style.bottom='0'}
if(CH){document.getElementById('chName').textContent='Chat di '+CH;add('Chat di '+esc(CH)+' collegata: i messaggi nuovi compaiono qui.','sys');connect()}else add('Nessun canale','sys');
</script></body></html>`;
