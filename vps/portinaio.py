#!/usr/bin/env python3
# Portinaio della VPS IRL di Prime Broadcaster.
# pb-relay gli chiede il permesso per ogni collegamento SRT (telefono che manda, OBS che riceve):
#  - fa entrare solo chi ha una chiave vera (la chiede al nostro cloud, e se la ricorda per un po');
#  - se la VPS è piena rifiuta le live NUOVE, ma non quelle già in corso (né chi si sta ricollegando:
#    chi ha mandato negli ultimi minuti ha il posto tenuto).
import json
import os
import re
import subprocess
import threading
import time
import urllib.error
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

CLOUD = os.environ.get("PB_CLOUD", "https://prime-broadcaster-files.killitaly.workers.dev")
SECRET = os.environ.get("IRL_SECRET", "")
MAX_LIVES = int(os.environ.get("MAX_LIVES", "25"))
HOLD_S = 180  # posto tenuto a chi si è staccato da poco

lock = threading.Lock()
keys = {}  # chiave -> (valida, fino a quando ricordarla)
recent = {}  # chiave -> ultima volta vista mandare


def key_ok(key):
    # forma sbagliata: non è una chiave nostra, inutile chiederlo al cloud
    if not re.fullmatch(r"[a-z0-9]{16,40}", key or ""):
        return False
    now = time.time()
    with lock:
        if len(keys) > 5000:  # chiavi inventate a raffica: la memoria non deve crescere
            for old in [x for x, v in keys.items() if v[1] < now or not v[0]]:
                del keys[old]
        k = keys.get(key)
        if k and k[1] > now:
            return k[0]
    ok = False
    try:
        # nome del programma esplicito: Cloudflare può rifiutare quello predefinito di Python
        req = urllib.request.Request(CLOUD + "/v1/irl/check", data=json.dumps({"key": key}).encode(),
                                     headers={"Content-Type": "application/json", "x-irl": SECRET,
                                              "User-Agent": "PrimeBroadcaster-Portinaio/1.2"}, method="POST")
        with urllib.request.urlopen(req, timeout=5) as r:
            ok = bool(json.load(r).get("ok"))
    except urllib.error.HTTPError as e:
        body = ""
        try:
            body = e.read(300).decode("utf-8", "replace")
        except Exception:
            pass
        # «vietato» = IRL_SECRET su Cloudflare diverso da quello della VPS
        print("controllo chiave non riuscito:", e.code, body, flush=True)
        with lock:
            k = keys.get(key)
        return bool(k and k[0])
    except Exception as e:
        print("controllo chiave non riuscito:", e, flush=True)
        with lock:
            k = keys.get(key)
        return bool(k and k[0])  # cloud irraggiungibile: vale l'ultima risposta
    with lock:
        keys[key] = (ok, now + (600 if ok else 60))
    return ok


def out_target(key):
    # dove mandare la diretta (Twitch, YouTube, Kick...): lo dice il cloud, l'ha salvato l'app o il plugin
    try:
        req = urllib.request.Request(CLOUD + "/v1/irl/check", data=json.dumps({"key": key, "out": True}).encode(),
                                     headers={"Content-Type": "application/json", "x-irl": SECRET,
                                              "User-Agent": "PrimeBroadcaster-Portinaio/1.3"}, method="POST")
        with urllib.request.urlopen(req, timeout=5) as r:
            return json.load(r).get("out") or ""
    except Exception as e:
        print("destinazione della diretta non letta:", e, flush=True)
        return ""


def live_now():
    try:
        with urllib.request.urlopen("http://127.0.0.1:9997/v3/paths/list?itemsPerPage=1000", timeout=3) as r:
            items = json.load(r).get("items", [])
    except Exception:
        return None
    out = set()
    for it in items:
        if it.get("ready") or it.get("available"):
            name = it.get("name", "")
            for pre in ("irl/", "tel/", "pc/", "pcb/"):
                if name.startswith(pre):
                    out.add(name[len(pre):])
    return out


def watcher():
    while True:
        lives = live_now()
        if lives is not None:
            now = time.time()
            with lock:
                for k in lives:
                    recent[k] = now
                for k in [k for k, t in recent.items() if now - t > HOLD_S]:
                    del recent[k]
        time.sleep(5)


# ------------------------------------------------------------------ stato della VPS per il pannello admin
# Ogni 30 secondi manda al cloud: processore, memoria, traffico, live e collegamenti SRT (pacchetti persi,
# ritardo...) e le ultime righe dei registri del relay e di srtla. Le chiavi delle live non escono mai intere.

def api(path):
    try:
        with urllib.request.urlopen("http://127.0.0.1:9997" + path, timeout=3) as r:
            return json.load(r).get("items", [])
    except Exception:
        return None


def hide(text):
    text = re.sub(r"(irl|tel|pcb|pc|out)/([a-z0-9]{4})[a-z0-9]+", r"\1/\2…", str(text))
    # chiavi di Twitch/YouTube negli indirizzi rtmp
    return re.sub(r"(rtmps?://[^\s/]+/[^\s/]+/)[^\s\"']+", r"\1…", text)


def net_bytes():
    rx = tx = 0
    try:
        for line in open("/proc/net/dev"):
            if ":" not in line:
                continue
            name, data = line.split(":", 1)
            if name.strip() == "lo":
                continue
            f = data.split()
            rx += int(f[0])
            tx += int(f[8])
    except Exception:
        pass
    return rx, tx


def cpu_times():
    try:
        f = [int(x) for x in open("/proc/stat").readline().split()[1:]]
        return sum(f), f[3] + f[4]
    except Exception:
        return 0, 0


def memory():
    m = {}
    try:
        for line in open("/proc/meminfo"):
            k, v = line.split(":", 1)
            m[k] = int(v.split()[0])
    except Exception:
        return None
    total = m.get("MemTotal", 0)
    free = m.get("MemAvailable", 0)
    return {"total_mb": total // 1024, "used_mb": (total - free) // 1024}


def journal(unit, n=40):
    try:
        out = subprocess.run(["journalctl", "-u", unit, "-n", str(n), "--no-pager", "-o", "short-iso"],
                             capture_output=True, text=True, timeout=5).stdout
        return hide(out)[-6000:]
    except Exception as e:
        return "registro non leggibile: %s" % e


def reporter():
    last_net = net_bytes()
    last_cpu = cpu_times()
    last_t = time.time()
    while True:
        time.sleep(30)
        try:
            now = time.time()
            rx, tx = net_bytes()
            tot, idle = cpu_times()
            dt = max(1.0, now - last_t)
            cpu = None
            if tot > last_cpu[0]:
                cpu = round(100.0 * (1 - (idle - last_cpu[1]) / (tot - last_cpu[0])), 1)
            st = {
                "at": int(now),
                "cpu": cpu,
                "load": os.getloadavg(),
                "mem": memory(),
                "rx_kbps": round((rx - last_net[0]) * 8 / 1000 / dt),
                "tx_kbps": round((tx - last_net[1]) * 8 / 1000 / dt),
                "rx_total_gb": round(rx / 1e9, 2),
                "tx_total_gb": round(tx / 1e9, 2),
                "max_lives": MAX_LIVES,
                "pc2": True,  # questa versione sa passare la diretta tra due PC (il plugin lo chiede al cloud)
            }
            last_net, last_cpu, last_t = (rx, tx), (tot, idle), now
            paths = api("/v3/paths/list?itemsPerPage=1000") or []
            st["paths"] = [{
                "name": hide(p.get("name")),
                "ready": bool(p.get("ready")),
                "tracks": p.get("tracks", []),
                "readers": len(p.get("readers", []) or []),
                "bytes_in": p.get("bytesReceived", 0),
                "bytes_out": p.get("bytesSent", 0),
            } for p in paths]
            conns = api("/v3/srtconns/list?itemsPerPage=1000") or []
            keys = ("state", "remoteAddr", "msRTT", "packetsReceived", "packetsReceivedLoss", "packetsReceivedDrop",
                    "packetsReceivedRetrans", "packetsSent", "packetsSentLoss", "packetsSentDrop", "packetsRetrans",
                    "mbpsReceiveRate", "mbpsSendRate", "bytesReceived", "bytesSent", "msReceiveBuf")
            st["srt"] = [dict({"path": hide(c.get("path")), "created": c.get("created")},
                              **{k: c.get(k) for k in keys if k in c}) for c in conns]
            try:
                st["ponte"] = json.load(open("/run/pb-ponte.json"))
            except Exception:
                st["ponte"] = None
            st["log_mediamtx"] = journal("pb-relay")  # (nome vecchio del campo: il pannello lo legge così)
            st["log_ponte"] = journal("pb-ponte", 20)
            st["log_srtla"] = journal("pb-srtla", 25)
            req = urllib.request.Request(CLOUD + "/v1/irl/status", data=json.dumps(st).encode(),
                                         headers={"Content-Type": "application/json", "x-irl": SECRET,
                                                  "User-Agent": "PrimeBroadcaster-Portinaio/1.2"}, method="POST")
            urllib.request.urlopen(req, timeout=8).read()
        except Exception as e:
            print("stato non mandato:", e, flush=True)


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def answer(self, code, body=None):
        data = json.dumps(body).encode() if body is not None else b""
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        if data:
            self.wfile.write(data)

    def do_POST(self):
        try:
            n = int(self.headers.get("Content-Length", "0"))
            req = json.loads(self.rfile.read(n) or b"{}")
        except Exception:
            return self.answer(400)
        action = req.get("action", "")
        path = req.get("path", "")
        if action in ("api", "metrics", "pprof") and req.get("ip") in ("127.0.0.1", "::1"):
            return self.answer(200)
        # irl/<chiave>: telefono -> OBS; tel/, pc/ e pcb/<chiave>: telefono, OBS o secondo PC -> Twitch dalla VPS
        pre = path.split("/", 1)[0] + "/" if "/" in path else ""
        if action not in ("publish", "read") or pre not in ("irl/", "tel/", "pc/", "pcb/"):
            return self.answer(401)
        if pre != "irl/" and action != "publish":
            return self.answer(401)
        key = path[len(pre):]
        if not key_ok(key):
            return self.answer(401)
        if action == "read":
            return self.answer(200)
        extra = None
        if pre != "irl/":
            target = out_target(key)
            if not target:
                print("manca dove mandare la diretta", flush=True)
                return self.answer(401)
            extra = {"out": target}
        # nuova live: c'è posto?
        lives = live_now()
        if lives is None:
            return self.answer(200)  # nel dubbio si fa entrare
        now = time.time()
        with lock:
            if key in lives or key in recent:
                recent[key] = now
                return self.answer(200, extra)  # già in corso o si sta ricollegando: mai rifiutare
            taken = len(lives | set(recent))
            if taken >= MAX_LIVES:
                print("piena: rifiutata una live nuova", flush=True)
                return self.answer(401)
            recent[key] = now
        return self.answer(200, extra)


if __name__ == "__main__":
    threading.Thread(target=watcher, daemon=True).start()
    threading.Thread(target=reporter, daemon=True).start()
    ThreadingHTTPServer(("127.0.0.1", 9998), Handler).serve_forever()
