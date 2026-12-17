package com.kappagprime.primebroadcaster

import android.annotation.SuppressLint
import android.app.Presentation
import android.content.Context
import android.graphics.Color
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.graphics.drawable.ColorDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

// Un overlay preso dalle scene di OBS: una scena intera, oppure una sola fonte (browser, immagine,
// video/GIF, testo, colore) nella stessa posizione che ha nella scena del PC.
// spec: {"w":1920,"h":1080,"items":[...]} — vedi OverlayCatalog.
class PcSource(
    val name: String,
    val kind: String,
    val spec: JSONObject?,
    val collection: String = "",
    // vecchio formato (solo pagina web)
    val url: String = "",
    private val w: Int = 1920,
    private val h: Int = 1080,
    // scena del telefono a cui appartiene (posizioni e ritagli separati per ogni scena)
    val scope: String = "",
) {
    val width get() = spec?.optInt("w", 1920) ?: w
    val height get() = spec?.optInt("h", 1080) ?: h
    val id get() = when {
        collection == "telefono" -> "$collection/$kind/$name/$url"
        spec != null || kind == "screen" -> "$collection/$kind/$name"
        else -> url
    }
    val key get() = "web:" + (if (scope.isEmpty()) id else "$scope|$id").hashCode().toUInt().toString(16)

    fun scoped(s: String) = PcSource(name, kind, spec, collection, url, w, h, s)

    val label: String
        get() = when (kind) {
            "scene" -> "Scena"
            "browser" -> "Browser"
            "image" -> L.t("Immagine")
            "video" -> "Video"
            "text" -> L.t("Testo")
            "color" -> "Colore"
            "screen" -> L.t("Schermo")
            else -> L.t("Overlay")
        } + " · " + name

    fun toJson(): JSONObject = JSONObject().put("name", name).put("kind", kind).put("collection", collection)
        .put("url", url).put("w", w).put("h", h).put("scope", scope).apply { if (spec != null) put("spec", spec) }

    companion object {
        fun fromJson(o: JSONObject) = PcSource(
            o.optString("name"), o.optString("kind", "browser"), o.optJSONObject("spec"), o.optString("collection"),
            o.optString("url"), o.optInt("w", 1920), o.optInt("h", 1080), o.optString("scope")
        )

        fun listFromJson(s: String?): List<PcSource> = try {
            val a = JSONArray(s ?: "[]")
            (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(::fromJson) }
                .filter { it.spec != null || it.url.isNotEmpty() || it.kind == "screen" }
        } catch (_: Exception) {
            emptyList()
        }

        fun listToJson(l: List<PcSource>) = JSONArray().apply { l.forEach { put(it.toJson()) } }.toString()
    }
}

// Legge le raccolte di scene caricate nel cloud dal plugin e prepara la lista degli overlay.
object OverlayCatalog {
    private const val PREFIX = "primebroadcaster://"

    // skipped: fonti che il telefono non può mostrare (cattura del gioco, finestra, schermo, file rimasti sul PC)
    class ObsScene(val name: String, val collection: String, val items: List<PcSource>, val skipped: List<String> = emptyList())
    class Catalog(val sources: List<PcSource>, val scenes: List<ObsScene>)

    fun fetch(): Catalog {
        val token = Auth.accessToken() ?: throw java.io.IOException("accesso scaduto")
        val res = Http.request(
            "GET",
            "${Config.SUPABASE_URL}/rest/v1/collections?select=name,collection:data->collection,files:data->files,canvas:data->canvas&order=updated_at.desc",
            Http.supabaseHeaders(token)
        )
        if (!res.ok) throw java.io.IOException("errore ${res.status}")
        val rows = JSONArray(res.body)
        val out = mutableListOf<PcSource>()
        val scenes = mutableListOf<ObsScene>()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val coll = row.optJSONObject("collection") ?: continue
            val files = row.optJSONObject("files") ?: JSONObject()
            val canvas = row.optJSONObject("canvas")
            val cw = canvas?.optInt("w", 1920) ?: 1920
            val ch = canvas?.optInt("h", 1080) ?: 1080
            out += fromCollection(row.optString("name"), coll, files, cw, ch, scenes)
        }
        return Catalog(out, scenes)
    }

    private fun fromCollection(
        collName: String, coll: JSONObject, files: JSONObject, cw: Int, ch: Int, sceneOut: MutableList<ObsScene>
    ): List<PcSource> {
        val sources = coll.optJSONArray("sources") ?: return emptyList()
        val all = (0 until sources.length()).mapNotNull { sources.optJSONObject(it) }
        val b = Builder(all, files, cw, ch)
        val result = mutableListOf<PcSource>()
        val scenes = all.filter { it.optString("id") == "scene" }
        // Scene di OBS: ogni elemento diventa una fonte a sé (da copiare in una scena del telefono)
        for (sc in scenes) {
            val list = mutableListOf<PcSource>()
            val skipped = mutableListOf<String>()
            val items = sc.optJSONObject("settings")?.optJSONArray("items") ?: continue
            for (i in 0 until items.length()) {
                val it = items.optJSONObject(i) ?: continue
                val src = b.lookup(it)
                if (src == null) {
                    skipped += it.optString("name")
                    continue
                }
                val c = b.content(src, 0)
                if (c == null) {
                    skipped += src.optString("name")
                    continue
                }
                // anche quelle nascoste in OBS: sul telefono partono accese ma si possono spegnere
                list += PcSource(src.optString("name"), c.optString("t"), b.spec(JSONArray().put(b.place(it, c).put("visible", true))), collName)
            }
            sceneOut += ObsScene(sc.optString("name"), collName, list, skipped)
        }
        // Le singole fonti, nella posizione in cui stanno nella prima scena che le usa
        for (src in all) {
            val id = src.optString("id")
            if (id == "scene" || id == "group") continue
            val c = b.content(src, 0) ?: continue
            val kind = c.optString("t")
            if (kind == "group") continue
            var placed: JSONObject? = null
            loop@ for (sc in scenes) {
                val items = sc.optJSONObject("settings")?.optJSONArray("items") ?: continue
                for (i in 0 until items.length()) {
                    val it = items.optJSONObject(i) ?: continue
                    if (b.lookup(it) === src) {
                        placed = b.place(it, c).put("visible", true)
                        break@loop
                    }
                }
            }
            result += PcSource(src.optString("name"), kind, b.spec(JSONArray().put(placed ?: c)), collName)
        }
        return result
    }

    private class Builder(all: List<JSONObject>, private val files: JSONObject, private val cw: Int, private val ch: Int) {
        private val byUuid = all.filter { it.optString("uuid").isNotEmpty() }.associateBy { it.optString("uuid") }
        private val byName = all.associateBy { it.optString("name") }

        fun lookup(item: JSONObject): JSONObject? {
            val u = item.optString("source_uuid")
            return (if (u.isNotEmpty()) byUuid[u] else null) ?: byName[item.optString("name")]
        }

        fun spec(items: JSONArray): JSONObject = JSONObject().put("w", cw).put("h", ch).put("items", items)

        private fun fileRef(path: String?): JSONObject? {
            if (path == null || !path.startsWith(PREFIX)) return null
            val key = path.removePrefix(PREFIX)
            val meta = files.optJSONObject(key) ?: return null
            return JSONObject().put("key", key).put("name", meta.optString("name")).put("size", meta.optLong("size"))
                .put("store", meta.optString("store")).put("id", meta.optString("id"))
        }

        private fun color(c: Long, abgr: Boolean, opacity: Int = 100): String {
            val r = c and 0xFF
            val g = (c shr 8) and 0xFF
            val bl = (c shr 16) and 0xFF
            val a = if (abgr) ((c shr 24) and 0xFF) / 255.0 else 1.0
            return "rgba($r,$g,$bl,${"%.3f".format(java.util.Locale.US, a * opacity / 100.0)})"
        }

        // Contenuto della fonte (senza posizione). null = tipo non supportato o file rimasto sul PC.
        fun content(src: JSONObject, depth: Int): JSONObject? {
            val st = src.optJSONObject("settings") ?: JSONObject()
            val id = src.optString("id")
            if (id == "browser_source") {
                val o = JSONObject().put("t", "browser").put("w", st.optInt("width", 800)).put("h", st.optInt("height", 600))
                if (st.optBoolean("is_local_file", false)) {
                    o.put("file", fileRef(st.optString("local_file")) ?: return null)
                } else {
                    val u = st.optString("url")
                    if (!u.startsWith("http")) return null
                    o.put("url", u)
                }
                return o
            }
            if (id == "image_source") return JSONObject().put("t", "image").put("file", fileRef(st.optString("file")) ?: return null)
            if (id == "ffmpeg_source") {
                val o = JSONObject().put("t", "video").put("loop", st.optBoolean("looping", false))
                if (st.optBoolean("is_local_file", true)) o.put("file", fileRef(st.optString("local_file")) ?: return null)
                else o.put("url", st.optString("input").ifEmpty { return null })
                return o
            }
            if (id == "vlc_source") {
                val first = st.optJSONArray("playlist")?.optJSONObject(0)?.optString("value")
                return JSONObject().put("t", "video").put("file", fileRef(first) ?: return null).put("loop", st.optBoolean("loop", true))
            }
            if (id.startsWith("text_gdiplus") || id.startsWith("text_ft2")) {
                val font = st.optJSONObject("font") ?: JSONObject()
                val flags = font.optInt("flags", 0)
                val gdi = id.startsWith("text_gdiplus")
                val col = if (gdi) color(st.optLong("color", 0xFFFFFF), false, st.optInt("opacity", 100))
                else color(st.optLong("color1", 0xFFFFFFFFL), true)
                return JSONObject().put("t", "text").put("text", st.optString("text"))
                    .put("face", font.optString("face", "Arial")).put("size", font.optInt("size", 64))
                    .put("bold", flags and 1 != 0).put("italic", flags and 2 != 0).put("color", col)
                    .put("outline", st.optBoolean("outline", false)).put("ow", st.optInt("outline_size", 2))
                    .put("oc", if (gdi) color(st.optLong("outline_color", 0), false) else "#000")
                    .put("shadow", st.optBoolean("drop_shadow", false))
            }
            if (id.startsWith("color_source")) {
                return JSONObject().put("t", "color").put("color", color(st.optLong("color", 0xFFFFFFFFL), true))
                    .put("w", st.optInt("width", cw)).put("h", st.optInt("height", ch))
            }
            if (id == "scene" || id == "group") {
                if (depth > 6) return null
                return JSONObject().put("t", "group").put("w", cw).put("h", ch).put("items", itemsOf(src, depth + 1))
            }
            return null
        }

        // Posizione dell'elemento nella scena, come la salva OBS.
        fun place(item: JSONObject, c: JSONObject): JSONObject {
            val pos = item.optJSONObject("pos")
            val scale = item.optJSONObject("scale")
            val bounds = item.optJSONObject("bounds")
            return c.put("x", pos?.optDouble("x", 0.0) ?: 0.0).put("y", pos?.optDouble("y", 0.0) ?: 0.0)
                .put("sx", scale?.optDouble("x", 1.0) ?: 1.0).put("sy", scale?.optDouble("y", 1.0) ?: 1.0)
                .put("rot", item.optDouble("rot", 0.0)).put("al", item.optInt("align", 5))
                .put("bt", item.optInt("bounds_type", 0)).put("ba", item.optInt("bounds_align", 0))
                .put("bw", bounds?.optDouble("x", 0.0) ?: 0.0).put("bh", bounds?.optDouble("y", 0.0) ?: 0.0)
                .put("crop", JSONObject().put("l", item.optInt("crop_left")).put("t", item.optInt("crop_top"))
                    .put("r", item.optInt("crop_right")).put("b", item.optInt("crop_bottom")))
                .put("visible", item.optBoolean("visible", true))
        }

        fun itemsOf(scene: JSONObject, depth: Int): JSONArray {
            val out = JSONArray()
            val items = scene.optJSONObject("settings")?.optJSONArray("items") ?: return out
            for (i in 0 until items.length()) {
                val it = items.optJSONObject(i) ?: continue
                val src = lookup(it) ?: continue
                val c = content(src, depth) ?: continue
                out.put(place(it, c))
            }
            return out
        }
    }

    // Scarica i file usati dall'overlay e scrive la pagina che lo ricompone. Bloccante.
    fun preparePage(context: Context, src: PcSource): File {
        val spec = JSONObject(src.spec.toString())
        val dir = File(context.filesDir, "overlay").apply { mkdirs() }
        fun resolve(arr: JSONArray?) {
            if (arr == null) return
            for (i in 0 until arr.length()) {
                val it = arr.optJSONObject(i) ?: continue
                it.optJSONObject("file")?.let { f ->
                    val local = ensureFile(dir, f)
                    if (local != null) it.put("src", "file://" + local.absolutePath)
                }
                resolve(it.optJSONArray("items"))
            }
        }
        resolve(spec.optJSONArray("items"))
        val page = File(dir, src.key.replace(':', '_') + ".html")
        page.writeText(PAGE.replace("__SPEC__", spec.toString().replace("</", "<\\/")))
        return page
    }

    private fun ensureFile(dir: File, f: JSONObject): File? {
        val key = f.optString("key")
        val name = File(f.optString("name").ifEmpty { key }).name
        val dest = File(File(dir, key.substringBeforeLast('.')), name)
        val size = f.optLong("size")
        if (dest.isFile && (size <= 0 || dest.length() == size)) return dest
        val token = Auth.accessToken() ?: return null
        return try {
            val store = f.optString("store")
            if (store == "gdrive" || store == "dropbox") {
                // file sul Drive dell'utente: il nostro server dà solo il permesso d'accesso
                val t = Http.request("GET", "${Config.FILES_URL}/v1/drive/token", mapOf("Authorization" to "Bearer $token"), null)
                if (!t.ok) return null
                val access = JSONObject(t.body).optString("access_token")
                val id = f.optString("id")
                if (access.isEmpty() || id.isEmpty()) return null
                if (store == "gdrive") {
                    Http.download("https://www.googleapis.com/drive/v3/files/$id?alt=media",
                        mapOf("Authorization" to "Bearer $access"), dest)
                } else {
                    val l = Http.request("POST", "https://api.dropboxapi.com/2/files/get_temporary_link",
                        mapOf("Authorization" to "Bearer $access", "Content-Type" to "application/json"),
                        JSONObject().put("path", id).toString())
                    val link = if (l.ok) JSONObject(l.body).optString("link") else ""
                    if (link.isEmpty()) return null
                    Http.download(link, emptyMap(), dest)
                }
                return dest
            }
            if (store == "r2") {
                Http.download("${Config.FILES_URL}/v1/files/$key", mapOf("Authorization" to "Bearer $token"), dest)
            } else {
                Http.download(
                    "${Config.SUPABASE_URL}/storage/v1/object/authenticated/files/${Auth.userId}/$key",
                    Http.supabaseHeaders(token), dest
                )
            }
            dest
        } catch (e: Exception) {
            Log.w("PB-Overlay", "file $name: ${e.message}")
            null
        }
    }

    // Pagina che ricompone gli elementi come in OBS (posizione, scala, rotazione, limiti, ritaglio).
    private const val PAGE = """<!doctype html><html><head><meta charset="utf-8">
<style>html,body{margin:0;width:100%;height:100%;overflow:hidden;background:transparent}
.it{position:absolute;visibility:hidden}.c{position:absolute;overflow:hidden}.c>*{position:absolute;left:0;top:0;display:block;transform-origin:0 0;margin:0}
iframe{border:0;background:transparent}</style></head><body><div id="root"></div><script>
const SPEC=__SPEC__;
const root=document.getElementById('root');
root.style.cssText='position:absolute;left:0;top:0;width:'+SPEC.w+'px;height:'+SPEC.h+'px;transform-origin:0 0';
function fit(){root.style.transform='scale('+(innerWidth/SPEC.w)+','+(innerHeight/SPEC.h)+')'}
addEventListener('resize',fit);fit();
function layout(wrap,clip,el,it,nw,nh){
 const c=it.crop||{l:0,t:0,r:0,b:0};
 const cw=Math.max(1,nw-c.l-c.r),ch=Math.max(1,nh-c.t-c.b);
 let sx=Math.abs(it.sx==null?1:it.sx),sy=Math.abs(it.sy==null?1:it.sy);
 let bw=cw*sx,bh=ch*sy,ox=0,oy=0;
 if(it.bt){const BW=it.bw,BH=it.bh;let fx,fy;
  if(it.bt===1){fx=BW/cw;fy=BH/ch}else{let f;if(it.bt===2)f=Math.min(BW/cw,BH/ch);else if(it.bt===3)f=Math.max(BW/cw,BH/ch);else if(it.bt===4)f=BW/cw;else if(it.bt===5)f=BH/ch;else f=Math.min(1,Math.min(BW/cw,BH/ch));fx=fy=f}
  sx=fx;sy=fy;const iw=cw*fx,ih=ch*fy,ba=it.ba||0;
  ox=(ba&1)?0:(ba&2)?BW-iw:(BW-iw)/2;oy=(ba&4)?0:(ba&8)?BH-ih:(BH-ih)/2;bw=BW;bh=BH}
 const al=it.al==null?5:it.al;
 const ax=(al&1)?0:(al&2)?bw:bw/2,ay=(al&4)?0:(al&8)?bh:bh/2;
 wrap.style.left=((it.x||0)-ax)+'px';wrap.style.top=((it.y||0)-ay)+'px';wrap.style.width=bw+'px';wrap.style.height=bh+'px';
 wrap.style.transformOrigin=ax+'px '+ay+'px';wrap.style.transform='rotate('+(it.rot||0)+'deg)';
 clip.style.left=ox+'px';clip.style.top=oy+'px';clip.style.width=(cw*sx)+'px';clip.style.height=(ch*sy)+'px';
 el.style.width=nw+'px';el.style.height=nh+'px';
 el.style.transform='translate('+(-c.l*sx)+'px,'+(-c.t*sy)+'px) scale('+sx+','+sy+')';
 wrap.style.visibility='visible';report()}
let rt=0;function report(){clearTimeout(rt);rt=setTimeout(()=>{let x0=1e9,y0=1e9,x1=-1e9,y1=-1e9;const k=SPEC.w/innerWidth;
 for(const el of document.querySelectorAll('#root>.it')){if(el.style.visibility!=='visible')continue;const r=el.getBoundingClientRect();
  x0=Math.min(x0,r.left*k);y0=Math.min(y0,r.top*k);x1=Math.max(x1,r.right*k);y1=Math.max(y1,r.bottom*k)}
 if(x1>x0&&window.PB)PB.bounds(Math.max(0,x0)/SPEC.w,Math.max(0,y0)/SPEC.h,Math.min(SPEC.w,x1)/SPEC.w,Math.min(SPEC.h,y1)/SPEC.h)},400)}
function add(parent,it){
 if(it.visible===false)return;
 const wrap=document.createElement('div');wrap.className='it';const clip=document.createElement('div');clip.className='c';
 wrap.appendChild(clip);parent.appendChild(wrap);let el;const done=(w,h)=>layout(wrap,clip,el,it,w,h);
 switch(it.t){
  case 'image':el=new Image();el.onload=()=>done(el.naturalWidth,el.naturalHeight);clip.appendChild(el);el.src=it.src||'';break;
  case 'video':el=document.createElement('video');el.autoplay=true;el.loop=!!it.loop;el.playsInline=true;
   el.onloadedmetadata=()=>done(el.videoWidth,el.videoHeight);clip.appendChild(el);el.src=it.src||it.url||'';el.play().catch(()=>{});break;
  case 'browser':el=document.createElement('iframe');el.allow='autoplay';el.setAttribute('allowtransparency','true');
   clip.appendChild(el);el.src=it.src||it.url;setTimeout(()=>done(it.w||800,it.h||600),0);break;
  case 'color':el=document.createElement('div');el.style.background=it.color;clip.appendChild(el);setTimeout(()=>done(it.w,it.h),0);break;
  case 'text':el=document.createElement('div');el.textContent=it.text;
   if(it.timer){const fmt=s=>{const n=s<0;let t=Math.floor(Math.abs(s));const d=Math.floor(t/86400),h=Math.floor(t%86400/3600),m=Math.floor(t%3600/60),x=t%60,p=v=>String(v).padStart(2,'0');return (n?'−':'')+(d?d+'g ':'')+p(h)+':'+p(m)+':'+p(x)};
    const up=()=>{try{const T=JSON.parse(PB.timer());if(!T.active){el.textContent=it.text||'--:--:--';return}let r=T.remaining;if(!T.paused)r-=(Date.now()-T.at)/1000;el.textContent=fmt(r);el.style.color=r<0?'#FF4D5E':it.color}catch(e){}};up();setInterval(up,250)}
   if(it.dyn){const p=v=>String(v).padStart(2,'0');const hms=s=>{s=Math.max(0,Math.floor(s));return p(Math.floor(s/3600))+':'+p(Math.floor(s%3600/60))+':'+p(s%60)};
    const up=()=>{let I={};try{I=JSON.parse(PB.info())}catch(e){}let t='';
     switch(it.dyn){case 'live':t=I.live?hms((Date.now()-I.live)/1000):'00:00:00';break;
      case 'clock':{const d=new Date();t=p(d.getHours())+':'+p(d.getMinutes())}break;
      case 'countdown':{const r=(it.end-Date.now())/1000;t=r>0?hms(r):'00:00:00';el.style.color=r>0?it.color:'#FF4D5E'}break;
      case 'lastfs':t=(it.lf||'')+': '+(I.follow||'—')+'\n'+(it.ls||'')+': '+(I.sub||'—');break;
      case 'speed':t=(I.speed>=0?Math.round(I.speed):'--')+' km/h';break}
     if(el.textContent!==t){el.textContent=t;requestAnimationFrame(()=>done(el.offsetWidth,el.offsetHeight))}};
    setTimeout(()=>{up();setInterval(up,500)},0)}
   el.style.cssText='white-space:pre;line-height:1.2;font-family:"'+(it.face||'Arial')+'",sans-serif;font-size:'+it.size+'px;color:'+it.color+';font-weight:'+(it.bold?700:400)+';font-style:'+(it.italic?'italic':'normal')+(it.outline?';-webkit-text-stroke:'+(it.ow*2)+'px '+it.oc+';paint-order:stroke fill':'')+(it.shadow?';text-shadow:3px 3px 2px #000':'');
   if(it.w){let cs=-1;const look=()=>{let I={};try{I=JSON.parse(PB.info())}catch(e){}const n=I.cs||0;if(n===cs)return;cs=n;
     const S=['background:rgba(10,10,15,.65);padding:.18em .5em;border-radius:.35em;text-shadow:none',
      'background:#9146FF;padding:.18em .6em;border-radius:.7em .7em .7em .15em;text-shadow:none',
      'text-shadow:0 0 .2em #00E5FF,0 0 .45em #00E5FF,0 0 .8em #00E5FF',
      'text-shadow:0 .05em .1em #000,0 0 .25em rgba(0,0,0,.85)'];
     el.style.cssText+=';'+S[Math.min(3,Math.max(0,n))];if(n!==0&&n!==1){el.style.background='none';el.style.padding='0'}
     requestAnimationFrame(()=>done(el.offsetWidth,el.offsetHeight))};look();setInterval(look,1000)}
   clip.appendChild(el);requestAnimationFrame(()=>done(el.offsetWidth,el.offsetHeight));break;
  case 'goal':{el=document.createElement('div');const W=it.w||900,H=it.h||130;
   el.style.cssText='width:'+W+'px;height:'+H+'px;font-family:sans-serif;color:#fff';
   el.innerHTML='<div style="display:flex;justify-content:space-between;font-weight:700;font-size:'+(H*0.3)+'px;line-height:1;text-shadow:0 2px 4px #000"><span class="gt"></span><span class="gn"></span></div><div style="margin-top:'+(H*0.12)+'px;height:'+(H*0.4)+'px;border-radius:'+(H*0.2)+'px;background:rgba(10,10,15,.65);border:'+Math.max(2,H*0.03)+'px solid rgba(255,255,255,.25);overflow:hidden;box-sizing:border-box"><div class="gb" style="height:100%;width:0;background:linear-gradient(90deg,#FFC83D,#FFE08A);transition:width .6s"></div></div>';
   clip.appendChild(el);const up=()=>{let I={};try{I=JSON.parse(PB.info())}catch(e){}const n=(it.start||0)+Math.max(0,(I.subs||0)-(it.base||0));
    el.querySelector('.gt').textContent=it.title||'';el.querySelector('.gn').textContent=n+' / '+it.target;
    el.querySelector('.gb').style.width=Math.min(100,n*100/Math.max(1,it.target))+'%'};up();setInterval(up,1000);setTimeout(()=>done(W,H),0);break}
  case 'group':el=document.createElement('div');clip.appendChild(el);for(const ch of it.items||[])add(el,ch);setTimeout(()=>done(it.w,it.h),0);break;
 }}
for(const it of SPEC.items||[])add(root,it);
</script></body></html>"""
}

// Overlay disegnato sopra la fotocamera: la pagina gira in un display virtuale privato dell'app,
// che finisce in una texture di OpenGL. Animazioni, GIF e video funzionano come in OBS, anche con
// l'app in secondo piano.
class WebLayer(private val context: Context, val source: PcSource) {

    companion object {
        // {"active":..,"paused":..,"remaining":secondi,"at":ms}: aggiornato dalla Regia
        @Volatile var timerJson = "{}"
        private const val TAG = "PB-Web"
    }

    @Volatile var rect = RectF()
    // Ritaglio in frazioni della pagina (sinistra, sopra, destra, sotto)
    @Volatile var crop = RectF()
    val aspect get() = source.width * (1f - crop.left - crop.right) / (source.height * (1f - crop.top - crop.bottom)).coerceAtLeast(1f)
    @Volatile var loadError: String? = null
    // Dove sta davvero il contenuto nella pagina (frazioni): serve per stringere il riquadro attorno
    var onBounds: ((RectF) -> Unit)? = null
    // Nascosto dal pulsante «Overlay» (la pagina si ferma; riaccendendolo riparte dall'inizio)
    @Volatile var visible = true
        private set

    private val main = Handler(Looper.getMainLooper())
    private var tex = 0
    private var st: SurfaceTexture? = null
    private var surface: Surface? = null
    @Volatile private var frameReady = false
    val matrix = FloatArray(16)
    var hasFrame = false
        private set

    private var display: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var web: WebView? = null
    private var pageUrl: String? = null

    val textureId get() = tex

    fun setVisible(v: Boolean) {
        if (visible == v) return
        visible = v
        main.post {
            val w = web ?: return@post
            if (v) pageUrl?.let { w.loadUrl(it) } else w.loadUrl("about:blank")
        }
    }

    // Thread di OpenGL: prepara la texture la prima volta, poi prende l'ultima immagine della pagina.
    fun glUpdate() {
        if (tex == 0) {
            val t = IntArray(1)
            GLES20.glGenTextures(1, t, 0)
            tex = t[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            val s = SurfaceTexture(tex)
            s.setDefaultBufferSize(source.width, source.height)
            s.setOnFrameAvailableListener { frameReady = true }
            st = s
            val sf = Surface(s)
            surface = sf
            prepare(sf)
            return
        }
        if (frameReady) {
            frameReady = false
            try {
                st?.updateTexImage()
                st?.getTransformMatrix(matrix)
                hasFrame = true
            } catch (e: Exception) {
                Log.w(TAG, "immagine della pagina: ${e.message}")
            }
        }
    }

    // Thread di OpenGL.
    fun glRelease() {
        if (tex != 0) GLES20.glDeleteTextures(1, intArrayOf(tex), 0)
        tex = 0
        hasFrame = false
        val s = st
        val sf = surface
        st = null
        surface = null
        main.post {
            if (source.kind == "screen" && sf != null) Live.detachScreen(sf)
            detach()
            sf?.release()
            s?.release()
        }
    }

    private fun prepare(sf: Surface) {
        if (source.kind == "screen") {
            // Cattura dello schermo del telefono: la dà Live (un solo display per il permesso di Android)
            main.post { if (surface === sf) Live.attachScreen(sf) }
            return
        }
        if (source.spec == null) {
            main.post { attach(sf, source.url) }
            return
        }
        Thread {
            val url = try {
                "file://" + OverlayCatalog.preparePage(context, source).absolutePath
            } catch (e: Exception) {
                loadError = e.message
                null
            }
            if (url != null) main.post { if (surface === sf) attach(sf, url) }
        }.start()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun attach(sf: Surface, url: String) {
        detach()
        try {
            val dm = context.getSystemService(DisplayManager::class.java)
            // 160 dpi: un pixel della pagina = un pixel dell'immagine (come nel Browser di OBS)
            val vd = dm.createVirtualDisplay("pb-overlay", source.width, source.height, 160, sf, 0)
            display = vd
            val p = Presentation(context, vd.display)
            p.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val w = WebView(p.context)
            w.setBackgroundColor(Color.TRANSPARENT)
            w.settings.javaScriptEnabled = true
            w.settings.domStorageEnabled = true
            w.settings.mediaPlaybackRequiresUserGesture = false // suoni e video degli alert
            w.settings.allowFileAccess = true // immagini e video delle scene scaricati sul telefono
            @Suppress("DEPRECATION")
            w.settings.allowFileAccessFromFileURLs = true
            val frames = frameUrls()
            w.addJavascriptInterface(object {
                // stato del timer maratona (arriva dal PC con la Regia)
                @android.webkit.JavascriptInterface
                fun timer(): String = timerJson

                // dati dei widget (tempo di live, ultimo follower/abbonato, abbonati, velocità)
                @android.webkit.JavascriptInterface
                fun info(): String = WidgetInfo.json()

                @android.webkit.JavascriptInterface
                fun bounds(l: Float, t: Float, r: Float, b: Float) {
                    main.post { onBounds?.invoke(RectF(l, t, r, b)) }
                }
            }, "PB")
            w.webViewClient = object : WebViewClient() {
                // Alcune pagine (es. i widget di Twitch) rifiutano di stare dentro un'altra pagina:
                // le scarichiamo noi senza quel divieto, come fa il Browser di OBS.
                override fun shouldInterceptRequest(
                    view: WebView?, request: android.webkit.WebResourceRequest?
                ): android.webkit.WebResourceResponse? {
                    val u = request?.url?.toString() ?: return null
                    if (request.isForMainFrame || request.method != "GET" || u !in frames) return null
                    return fetchFrame(u, request.requestHeaders)
                }

                override fun onReceivedError(
                    view: WebView?, request: android.webkit.WebResourceRequest?, error: android.webkit.WebResourceError?
                ) {
                    if (request?.isForMainFrame == true) loadError = error?.description?.toString()
                }
            }
            w.webChromeClient = WebChromeClient()
            p.setContentView(w, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            p.show()
            pageUrl = url
            w.loadUrl(if (visible) url else "about:blank")
            web = w
            presentation = p
        } catch (e: Exception) {
            Log.w(TAG, "overlay ${source.name}: ${e.message}")
            loadError = e.message
        }
    }

    private fun frameUrls(): Set<String> {
        val out = HashSet<String>()
        fun walk(a: JSONArray?) {
            if (a == null) return
            for (i in 0 until a.length()) {
                val it = a.optJSONObject(i) ?: continue
                if (it.optString("t") == "browser" && it.optString("url").isNotEmpty()) out += it.optString("url")
                walk(it.optJSONArray("items"))
            }
        }
        walk(source.spec?.optJSONArray("items"))
        return out
    }

    private fun fetchFrame(url: String, headers: Map<String, String>?): android.webkit.WebResourceResponse? = try {
        val b = okhttp3.Request.Builder().url(url)
        headers?.forEach { (k, v) -> if (!k.equals("Referer", true)) b.header(k, v) }
        val res = frameClient.newCall(b.build()).execute()
        val type = res.header("Content-Type") ?: "text/html"
        val mime = type.substringBefore(';').trim()
        val charset = Regex("charset=([^;]+)").find(type)?.groupValues?.get(1)?.trim() ?: "utf-8"
        val keep = HashMap<String, String>()
        for ((k, v) in res.headers) {
            val lk = k.lowercase()
            if (lk == "x-frame-options" || lk == "content-security-policy" || lk == "content-type" || lk == "content-length" ||
                lk == "content-encoding" || lk == "transfer-encoding") continue
            keep[k] = v
        }
        android.webkit.WebResourceResponse(
            mime, charset, res.code, res.message.ifEmpty { "OK" }, keep, res.body?.byteStream()
        )
    } catch (e: Exception) {
        Log.w(TAG, "pagina $url: ${e.message}")
        null
    }

    private val frameClient = okhttp3.OkHttpClient()

    private fun detach() {
        try {
            web?.destroy()
        } catch (_: Exception) {
        }
        web = null
        try {
            presentation?.dismiss()
        } catch (_: Exception) {
        }
        presentation = null
        display?.release()
        display = null
    }

    val hasMedia get() = source.kind == "video" || source.spec?.toString()?.contains("\"t\":\"video\"") == true

    // Pausa / play dei video della fonte (per provarli senza aspettare)
    fun togglePlay() {
        main.post {
            web?.evaluateJavascript(
                "(function(){var v=[].slice.call(document.querySelectorAll('video'));var p=v.some(function(x){return !x.paused});" +
                    "v.forEach(function(x){if(p)x.pause();else{if(x.ended)x.currentTime=0;x.play()}})})()", null
            )
        }
    }

    fun restart() {
        main.post {
            web?.evaluateJavascript("document.querySelectorAll('video').forEach(function(x){x.currentTime=0;x.play()})", null)
        }
    }

    fun reload() {
        main.post { if (visible) pageUrl?.let { web?.loadUrl(it) } }
    }
}

// Scene del telefono: ognuna ha le sue fonti (prese da OBS) con posizioni e ritagli suoi.
// camera: "front", "back" oppure "none" (scena senza fotocamera, per esempio solo il gioco)
class PhoneScene(val id: String, var name: String, var sources: List<PcSource>, var camera: String = "none")

object PhoneScenes {
    // «Scena base»: c'è sempre, è la prima e ha la fotocamera accesa (con la chat), così chi apre
    // la Diretta vede subito l'anteprima e può partire senza preparare niente. Non si elimina.
    const val BASE_ID = "base"
    const val BASE_NAME = "Scena base"

    fun isBase(sc: PhoneScene?) = sc?.id == BASE_ID

    private fun withBase(prefs: android.content.SharedPreferences, list: MutableList<PhoneScene>): MutableList<PhoneScene> {
        val i = list.indexOfFirst { it.id == BASE_ID }
        var changed = false
        if (i < 0) {
            list.add(0, PhoneScene(BASE_ID, BASE_NAME, emptyList(), "back"))
            changed = true
        } else {
            val b = list[i]
            if (i != 0) { list.removeAt(i); list.add(0, b); changed = true }
            if (b.camera == "none") { b.camera = "back"; changed = true }
            if (b.name != BASE_NAME) { b.name = BASE_NAME; changed = true }
        }
        if (changed) save(prefs, list)
        return list
    }

    fun load(prefs: android.content.SharedPreferences): MutableList<PhoneScene> {
        val raw = prefs.getString("phone_scenes", null)
        if (raw == null) {
            // dalla versione di prima: le fonti scelte diventano la prima scena dopo quella base
            val old = PcSource.listFromJson(prefs.getString("web_sources", null))
            val list = mutableListOf<PhoneScene>()
            if (old.isNotEmpty()) list += PhoneScene("s1", "Scena 1", old)
            prefs.edit().putBoolean("cam_neutral_v1", true).putString("scene_current", BASE_ID).apply()
            return withBase(prefs, list)
        }
        // Una volta sola: le scene partono neutre, la fotocamera si aggiunge da «Fonti»
        if (!prefs.getBoolean("cam_neutral_v1", false)) {
            prefs.edit().putBoolean("cam_neutral_v1", true).apply()
            val fixed = try {
                JSONArray(raw).also { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.put("camera", "none") }.toString()
            } catch (_: Exception) {
                raw
            }
            prefs.edit().putString("phone_scenes", fixed).apply()
            return load(prefs)
        }
        val list = try {
            val a = JSONArray(raw)
            (0 until a.length()).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                PhoneScene(o.optString("id"), o.optString("name"), PcSource.listFromJson(o.optJSONArray("sources")?.toString()),
                    o.optString("camera", "none"))
            }.toMutableList()
        } catch (_: Exception) {
            mutableListOf()
        }
        return withBase(prefs, list)
    }

    fun save(prefs: android.content.SharedPreferences, list: List<PhoneScene>) {
        val a = JSONArray()
        for (s in list) a.put(JSONObject().put("id", s.id).put("name", s.name).put("camera", s.camera)
            .put("sources", JSONArray(PcSource.listToJson(s.sources))))
        prefs.edit().putString("phone_scenes", a.toString()).apply()
    }

    fun current(prefs: android.content.SharedPreferences): PhoneScene? {
        val list = load(prefs)
        val id = prefs.getString("scene_current", null)
        return list.firstOrNull { it.id == id } ?: list.firstOrNull()
    }

    fun currentSources(prefs: android.content.SharedPreferences): List<PcSource> =
        current(prefs)?.let { sc -> sc.sources.map { it.scoped(sc.id) } }.orEmpty()

    fun newId() = "s" + System.currentTimeMillis().toString(36)
}
