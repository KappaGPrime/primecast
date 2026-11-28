// Pagina della chat per il pannello «Chat Prime Broadcaster» di OBS (e riusabile altrove):
// chat di Twitch in sola lettura con emote Twitch, 7TV, BetterTTV, FrankerFaceZ (anche animate) e badge.
export const CHAT_HTML = `<!doctype html>
<html lang="it"><head><meta charset="utf-8"><title>Chat Prime Broadcaster</title>
<meta name="viewport" content="width=device-width,initial-scale=1">
<style>
html,body{margin:0;height:100%;background:#1f2129;color:#e6e7ee;font:14px/1.45 Inter,"Segoe UI",system-ui,sans-serif}
#log{height:100%;overflow-y:auto;padding:6px 10px;box-sizing:border-box}
.m{padding:3px 4px;border-radius:6px;word-wrap:break-word}
.m:hover{background:#262832}
.n{font-weight:700}
.b{height:18px;width:18px;vertical-align:-4px;margin-right:3px}
.e{height:28px;vertical-align:middle;margin:-4px 1px}
.st{display:inline-grid;vertical-align:middle;margin:-4px 1px}
.st>img{grid-area:1/1;justify-self:center;align-self:center;margin:0}
.ev{background:#2a2540;border:1px solid #6d5bd0;margin:4px 0;padding:6px 8px}
.sys{color:#a9abb8;font-style:italic}
.mention{background:#4a2a2a}
#more{position:fixed;left:50%;bottom:10px;transform:translateX(-50%);display:none;background:#6d5bd0;color:#fff;border:0;border-radius:16px;padding:6px 14px;font-weight:700;cursor:pointer}
</style></head><body><div id="log"></div><button id="more">Nuovi messaggi ↓</button>
<script>
const P=new URLSearchParams(location.search);const CH=(P.get('channel')||'').toLowerCase();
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
 add(b+'<span class="n" style="color:'+esc(color)+'">'+esc(t['display-name']||user)+'</span>'+(action?' ':': ')+'<span'+(action?' style="color:'+esc(color)+'"':'')+'>'+body+'</span>',me?'mention':'');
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
   if(t.bits)add('💎 <b>'+esc(t['display-name']||user)+'</b> '+esc(t.bits)+' bit','ev');line(t,user,text,action)}
  else if(cmd==='USERNOTICE'){add('⭐ '+esc(t['system-msg']||'')+(trailing?' — '+render(trailing,t):''),'ev')}
  else if(cmd==='CLEARCHAT'){if(trailing){for(const el of [...log.children])if(el.dataset.u===trailing)el.remove()}}
  else if(cmd==='RECONNECT')ws.close();
 }};
 ws.onclose=()=>setTimeout(connect,3000);
}
if(CH){add('Chat di #'+esc(CH),'sys');connect()}else add('Nessun canale','sys');
</script></body></html>`;
