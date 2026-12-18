#!/usr/bin/env python3
# Portinaio della VPS IRL di Prime Broadcaster.
# MediaMTX gli chiede il permesso per ogni collegamento SRT (telefono che manda, OBS che riceve):
#  - fa entrare solo chi ha una chiave vera (la chiede al nostro cloud, e se la ricorda per un po');
#  - se la VPS è piena rifiuta le live NUOVE, ma non quelle già in corso (né chi si sta ricollegando:
#    chi ha mandato negli ultimi minuti ha il posto tenuto).
import json
import os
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
    now = time.time()
    with lock:
        k = keys.get(key)
        if k and k[1] > now:
            return k[0]
    ok = False
    try:
        # nome del programma esplicito: Cloudflare può rifiutare quello predefinito di Python
        req = urllib.request.Request(CLOUD + "/v1/irl/check", data=json.dumps({"key": key}).encode(),
                                     headers={"Content-Type": "application/json", "x-irl": SECRET,
                                              "User-Agent": "PrimeBroadcaster-Portinaio/1.1"}, method="POST")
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
            if name.startswith("irl/"):
                out.add(name[4:])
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


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def answer(self, code):
        self.send_response(code)
        self.send_header("Content-Length", "0")
        self.end_headers()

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
        if action not in ("publish", "read") or not path.startswith("irl/"):
            return self.answer(401)
        key = path[4:]
        if not key_ok(key):
            return self.answer(401)
        if action == "read":
            return self.answer(200)
        # nuova live: c'è posto?
        lives = live_now()
        if lives is None:
            return self.answer(200)  # nel dubbio si fa entrare
        now = time.time()
        with lock:
            if key in lives or key in recent:
                recent[key] = now
                return self.answer(200)  # già in corso o si sta ricollegando: mai rifiutare
            taken = len(lives | set(recent))
            if taken >= MAX_LIVES:
                print("piena: rifiutata una live nuova", flush=True)
                return self.answer(401)
            recent[key] = now
        return self.answer(200)


if __name__ == "__main__":
    threading.Thread(target=watcher, daemon=True).start()
    ThreadingHTTPServer(("127.0.0.1", 9998), Handler).serve_forever()
