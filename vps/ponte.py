#!/usr/bin/env python3
# Ponte di Prime Broadcaster sulla VPS: telefono e OBS si ritrovano qui quando non sono sulla stessa rete
# (modalità «Casa» dal 5G, da un'altra casa...). Fa esattamente quello che fa il ponte su Cloudflare
# (/v1/pipe): passa i pezzi da uno all'altro senza leggerli, perché sono già cifrati tra telefono e PC.
#
#   ws://VPS:9010/v1/pipe?role=phone|pc&dev=<telefono>&t=<biglietto>
#
# Il biglietto lo dà il cloud (GET /v1/irl/pipe) a chi è entrato col suo account: vale pochi minuti e solo
# per quel telefono di quell'account. Si controlla qui con la stessa chiave segreta del portinaio.
import asyncio
import base64
import hashlib
import hmac
import os
import time
from urllib.parse import parse_qs, urlparse

import websockets

SECRET = os.environ.get("IRL_SECRET", "").encode()
PORT = int(os.environ.get("PIPE_PORT", "9010"))
MAX_PAIRS = int(os.environ.get("PIPE_MAX", "200"))

rooms = {}  # "uid:dev" -> {"phone": ws, "pc": ws}
stats = {"bytes": 0, "pairs": 0}


def b64d(s):
    return base64.urlsafe_b64decode(s + "=" * (-len(s) % 4))


def check(ticket, dev):
    # biglietto = base64url("uid|dev|scadenza") + "." + base64url(hmac-sha256)
    try:
        body, sig = ticket.split(".", 1)
        raw = b64d(body)
        want = hmac.new(SECRET, raw, hashlib.sha256).digest()
        if not SECRET or not hmac.compare_digest(want, b64d(sig)):
            return None
        uid, tdev, exp = raw.decode().split("|")
        if tdev != dev or int(exp) < time.time():
            return None
        return uid
    except Exception:
        return None


async def close(ws, code, reason):
    try:
        await ws.close(code, reason)
    except Exception:
        pass


async def handler(ws, path=None):
    # websockets nuovo: ws.request.path; vecchio (Ubuntu 24.04 ha la 10.x): ws.path
    if not path:
        req = getattr(ws, "request", None)
        path = getattr(req, "path", None) or getattr(ws, "path", "") or ""
    u = urlparse(path)
    q = parse_qs(u.query)
    role = "pc" if q.get("role", [""])[0] == "pc" else "phone"
    dev = q.get("dev", [""])[0][:80]
    uid = check(q.get("t", [""])[0], dev) if u.path == "/v1/pipe" and dev else None
    if not uid:
        return await close(ws, 4003, "accesso non valido")
    key = uid + ":" + dev
    if key not in rooms and len(rooms) >= MAX_PAIRS:
        return await close(ws, 1013, "ponte pieno")
    room = rooms.setdefault(key, {})
    # un solo telefono e un solo PC alla volta: il nuovo prende il posto del vecchio. Prima ci si mette al suo
    # posto e poi lo si chiude: al contrario, il vecchio uscendo cancellava la stanza e il telefono appena
    # ricollegato restava in una stanza che il PC non trovava più
    old = room.get(role)
    room[role] = ws
    if old is not None:
        await close(old, 1000, "sostituito")
    if role == "phone" and room.get("pc") is not None:
        await close(room["pc"], 1000, "telefono ricollegato")
    if room.get(role) is not ws:
        return  # intanto ne è arrivato uno ancora più nuovo
    if role == "pc":
        ph = room.get("phone")
        if ph is None:
            room.pop("pc", None)
            return await close(ws, 1011, "il telefono non è collegato al ponte")
        stats["pairs"] += 1
        try:
            await ph.send("start")  # il telefono comincia il saluto cifrato, come sulla rete di casa
        except Exception:
            pass
    other = "phone" if role == "pc" else "pc"
    try:
        async for msg in ws:
            if isinstance(msg, str):
                continue  # messaggi di servizio
            o = room.get(other)
            if o is not None:
                stats["bytes"] += len(msg)
                try:
                    await o.send(msg)
                except Exception:
                    pass
    except Exception:
        pass
    finally:
        if room.get(role) is ws:
            room.pop(role, None)
            if role == "pc":
                ph = room.get("phone")
                if ph is not None:
                    try:
                        await ph.send("end")
                    except Exception:
                        pass
            else:
                pc = room.get("pc")
                if pc is not None:
                    await close(pc, 1000, "telefono scollegato")
        if not room:
            rooms.pop(key, None)


async def report():
    # per il portinaio (stato nel pannello admin): quanti telefoni e PC ci sono adesso
    import json
    while True:
        await asyncio.sleep(10)
        try:
            phones = sum(1 for r in rooms.values() if r.get("phone") is not None)
            pcs = sum(1 for r in rooms.values() if r.get("pc") is not None)
            with open("/run/pb-ponte.json", "w") as f:
                json.dump({"phones": phones, "pcs": pcs, "bytes": stats["bytes"], "pairs": stats["pairs"], "at": int(time.time())}, f)
        except Exception:
            pass


async def main():
    asyncio.ensure_future(report())
    async with websockets.serve(handler, "0.0.0.0", PORT, max_size=8 * 1024 * 1024, max_queue=64,
                                ping_interval=20, ping_timeout=30, compression=None):
        print("ponte in ascolto sulla porta", PORT, flush=True)
        await asyncio.Future()


if __name__ == "__main__":
    asyncio.run(main())
