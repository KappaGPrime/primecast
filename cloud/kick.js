// Kick: chat e avvisi in tempo reale con i webhook ufficiali di Kick.
//
//   Kick  --POST-->  /v1/kick/webhook  (firma verificata con la chiave pubblica di Kick)
//                     -> stanza KickRoom del canale (una per broadcaster_user_id)
//                     -> app e plugin collegati con  wss://.../v1/kick/events?channel=<id>
//
// Quando qualcuno si collega alla stanza ci si assicura che le iscrizioni agli eventi del canale ci
// siano (token dell'app, client_credentials). Messaggi in uscita dal plugin: POST /v1/kick/chat.

const KICK_API = 'https://api.kick.com/public/v1';
const EVENTS = [
	'chat.message.sent',
	'channel.followed',
	'channel.subscription.new',
	'channel.subscription.renewal',
	'channel.subscription.gifts',
	'kicks.gifted',
	'livestream.status.updated',
];
const HISTORY = 60;
const RESUBSCRIBE_MS = 6 * 3600 * 1000;

let appToken = null; // { token, until }
let publicKey = null; // { key, until }

async function kickAppToken(env) {
	if (appToken && appToken.until > Date.now()) return appToken.token;
	const form = new URLSearchParams({
		grant_type: 'client_credentials',
		client_id: env.KICK_CLIENT_ID,
		client_secret: env.KICK_CLIENT_SECRET,
	});
	const r = await fetch('https://id.kick.com/oauth/token', { method: 'POST', body: form });
	const j = await r.json().catch(() => ({}));
	if (!r.ok || !j.access_token) throw new Error('token app Kick: ' + r.status);
	appToken = { token: j.access_token, until: Date.now() + (Number(j.expires_in || 3600) - 120) * 1000 };
	return appToken.token;
}

async function kickPublicKey(force = false) {
	if (!force && publicKey && publicKey.until > Date.now()) return publicKey.key;
	const r = await fetch(`${KICK_API}/public-key`);
	const j = await r.json();
	const pem = (j.data && j.data.public_key) || j.public_key || '';
	const b64 = pem.replace(/-----[^-]+-----/g, '').replace(/\s+/g, '');
	const der = Uint8Array.from(atob(b64), (c) => c.charCodeAt(0));
	const key = await crypto.subtle.importKey('spki', der, { name: 'RSASSA-PKCS1-v1_5', hash: 'SHA-256' }, false, ['verify']);
	publicKey = { key, until: Date.now() + 6 * 3600 * 1000 };
	return key;
}

async function verifySignature(request, raw) {
	const id = request.headers.get('Kick-Event-Message-Id') || '';
	const ts = request.headers.get('Kick-Event-Message-Timestamp') || '';
	const sig = request.headers.get('Kick-Event-Signature') || '';
	if (!id || !ts || !sig) return false;
	let sigBytes;
	try {
		sigBytes = Uint8Array.from(atob(sig), (c) => c.charCodeAt(0));
	} catch (e) {
		return false;
	}
	const data = new TextEncoder().encode(`${id}.${ts}.${raw}`);
	for (const force of [false, true]) {
		// se Kick cambia chiave, si riprova una volta con quella nuova
		const key = await kickPublicKey(force);
		if (await crypto.subtle.verify('RSASSA-PKCS1-v1_5', key, sigBytes, data)) return true;
	}
	return false;
}

// Iscrizione agli eventi del canale (se manca qualcosa)
export async function ensureKickSubscriptions(env, broadcasterId) {
	const token = await kickAppToken(env);
	const h = { authorization: `Bearer ${token}`, 'content-type': 'application/json', accept: 'application/json' };
	const r = await fetch(`${KICK_API}/events/subscriptions?broadcaster_user_id=${broadcasterId}`, { headers: h });
	const have = new Set();
	if (r.ok) {
		const j = await r.json().catch(() => ({}));
		for (const s of j.data || []) {
			if (String(s.broadcaster_user_id || broadcasterId) === String(broadcasterId)) have.add(s.event || s.name);
		}
	}
	const missing = EVENTS.filter((e) => !have.has(e));
	if (!missing.length) return { ok: true, added: 0 };
	const p = await fetch(`${KICK_API}/events/subscriptions`, {
		method: 'POST',
		headers: h,
		body: JSON.stringify({
			broadcaster_user_id: Number(broadcasterId),
			method: 'webhook',
			events: missing.map((name) => ({ name, version: 1 })),
		}),
	});
	if (!p.ok) throw new Error('iscrizione eventi Kick: ' + p.status + ' ' + (await p.text()).slice(0, 200));
	return { ok: true, added: missing.length };
}

// Un canale mai entrato in Prime Broadcaster può iscriversi solo entro un tetto al giorno: altrimenti chiunque,
// chiedendo tanti canali a caso, consumava le iscrizioni di Kick di tutti
const UNKNOWN_PER_DAY = 40;
async function maySubscribe(env, ch) {
	if (await env.FILES.head(`_kick/${ch}`)) return true;
	const day = new Date().toISOString().slice(0, 10);
	let c = {};
	try { c = JSON.parse(await (await env.FILES.get('_kick/_oggi.json')).text()); } catch (e) {}
	const n = c.day === day ? Number(c.n) || 0 : 0;
	if (n >= UNKNOWN_PER_DAY) return false;
	await env.FILES.put('_kick/_oggi.json', JSON.stringify({ day, n: n + 1 }));
	return true;
}

// --- da evento di Kick a messaggio semplice per app e plugin ---------------------------------------

function who(u) {
	if (!u || u.is_anonymous) return 'Anonimo';
	return u.username || u.channel_slug || 'Anonimo';
}

function chatParts(content) {
	const parts = [];
	const re = /\[emote:(\d+):([^\]]*)\]/g;
	let last = 0;
	let m;
	while ((m = re.exec(content))) {
		if (m.index > last) parts.push({ text: content.slice(last, m.index) });
		parts.push({ emote: m[1], name: m[2] });
		last = re.lastIndex;
	}
	if (last < content.length) parts.push({ text: content.slice(last) });
	return parts;
}

export function normalizeKickEvent(type, d) {
	switch (type) {
		case 'chat.message.sent': {
			const s = d.sender || {};
			const id = s.identity || {};
			const content = String(d.content || '');
			return {
				t: 'chat',
				id: d.message_id || '',
				user: s.channel_slug || s.username || '',
				name: who(s),
				color: id.username_color || '',
				badges: (id.badges || []).map((b) => b.type),
				text: content.replace(/\[emote:\d+:([^\]]*)\]/g, '$1'),
				parts: chatParts(content),
				reply: d.replies_to ? who(d.replies_to.sender) : '',
			};
		}
		case 'channel.followed':
			return { t: 'event', kind: 'follow', name: who(d.follower), title: 'Nuovo follower' };
		case 'channel.subscription.new':
			return { t: 'event', kind: 'sub', name: who(d.subscriber), title: 'Nuovo abbonato', months: d.duration || 1 };
		case 'channel.subscription.renewal':
			return {
				t: 'event',
				kind: 'resub',
				name: who(d.subscriber),
				title: `Abbonato da ${d.duration || 1} ${(d.duration || 1) === 1 ? 'mese' : 'mesi'}`,
				months: d.duration || 1,
			};
		case 'channel.subscription.gifts': {
			const n = (d.giftees || []).length || 1;
			return { t: 'event', kind: 'subgift', name: who(d.gifter), title: n === 1 ? 'Ha regalato una sub' : `Ha regalato ${n} sub`, count: n };
		}
		case 'kicks.gifted': {
			const g = d.gift || {};
			return {
				t: 'event',
				kind: 'kicks',
				name: who(d.sender),
				title: `${g.amount || 0} KICKs${g.name ? ' · ' + g.name : ''}`,
				amount: g.amount || 0,
				message: g.message || '',
			};
		}
		case 'livestream.status.updated':
			return { t: 'live', live: !!d.is_live, title: d.title || '' };
	}
	return null;
}

// --- percorsi --------------------------------------------------------------------------------------

export async function kickRoute(request, env, url, parts, deps) {
	const { json, error } = deps;

	// Kick ci manda gli eventi (risposta subito, il resto in stanza)
	if (parts[2] === 'webhook' && request.method === 'POST') {
		const raw = await request.text();
		if (!(await verifySignature(request, raw))) return error(401, 'firma non valida');
		let d;
		try {
			d = JSON.parse(raw);
		} catch (e) {
			return error(400, 'non valido');
		}
		const type = request.headers.get('Kick-Event-Type') || '';
		const b = d.broadcaster || {};
		const msg = normalizeKickEvent(type, d);
		if (!msg || !b.user_id) return json({ ok: true });
		msg.mid = request.headers.get('Kick-Event-Message-Id') || '';
		const room = env.KICK.get(env.KICK.idFromName(String(b.user_id)));
		await room.fetch(new Request('https://room/push', { method: 'POST', body: JSON.stringify(msg) }));
		return json({ ok: true });
	}

	// App e plugin: chat ed eventi del canale (pubblici come la chat su Kick)
	//   wss://.../v1/kick/events?channel=<broadcaster_user_id>
	if (parts[2] === 'events') {
		if (request.headers.get('upgrade') !== 'websocket') return error(426, 'serve WebSocket');
		const ch = url.searchParams.get('channel') || '';
		if (!/^\d{1,15}$/.test(ch)) return error(400, 'canale non valido');
		const room = env.KICK.get(env.KICK.idFromName(ch));
		const headers = new Headers(request.headers);
		headers.set('x-kick-channel', ch);
		return room.fetch(new Request(request.url, { headers }));
	}

	// Messaggio in chat dal plugin (la pagina della chat non può chiamare Kick direttamente)
	//   POST /v1/kick/chat  Authorization: Bearer <token Kick>  { content, broadcaster_user_id }
	if (parts[2] === 'chat' && request.method === 'POST') {
		const auth = request.headers.get('authorization') || '';
		const b = await request.json().catch(() => null);
		if (!auth.startsWith('Bearer ') || !b || typeof b.content !== 'string') return error(400, 'richiesta non valida');
		const r = await fetch(`${KICK_API}/chat`, {
			method: 'POST',
			headers: { authorization: auth, 'content-type': 'application/json', accept: 'application/json' },
			body: JSON.stringify({
				type: 'user',
				content: b.content.slice(0, 500),
				broadcaster_user_id: Number(b.broadcaster_user_id) || undefined,
			}),
		});
		return new Response(await r.text(), { status: r.status, headers: { 'Content-Type': 'application/json', 'Access-Control-Allow-Origin': '*' } });
	}
	return error(404, 'non trovato');
}

// Stanza di un canale Kick: tiene gli ultimi messaggi e li gira a chi è collegato.
export class KickRoom {
	constructor(ctx, env) {
		this.ctx = ctx;
		this.env = env;
		this.history = [];
		this.seen = new Set();
	}

	async fetch(request) {
		const url = new URL(request.url);
		if (url.pathname === '/push') {
			const msg = await request.json();
			if (msg.mid) {
				// Kick può rimandare lo stesso evento: una volta sola
				if (this.seen.has(msg.mid)) return new Response('ok');
				this.seen.add(msg.mid);
				if (this.seen.size > 500) this.seen = new Set([...this.seen].slice(-250));
			}
			if (msg.t === 'chat' || msg.t === 'event') {
				this.history.push(msg);
				if (this.history.length > HISTORY) this.history.splice(0, this.history.length - HISTORY);
			}
			const text = JSON.stringify(msg);
			for (const ws of this.ctx.getWebSockets()) {
				try {
					ws.send(text);
				} catch (e) {}
			}
			return new Response('ok');
		}

		const ch = request.headers.get('x-kick-channel') || '';
		const pair = new WebSocketPair();
		const [client, server] = Object.values(pair);
		this.ctx.acceptWebSocket(server);
		server.send(JSON.stringify({ t: 'hello', history: this.history }));
		// iscrizioni agli eventi del canale: controllate ogni tanto, non a ogni collegamento
		const last = (await this.ctx.storage.get('subs_at')) || 0;
		if (ch && Date.now() - last > RESUBSCRIBE_MS && this.env.KICK_CLIENT_ID && this.env.KICK_CLIENT_SECRET) {
			this.ctx.waitUntil(
				maySubscribe(this.env, ch)
					.then((ok) => {
						if (!ok) throw new Error('troppi canali nuovi oggi: entra con Kick per attivare la chat');
						return ensureKickSubscriptions(this.env, ch);
					})
					.then(() => this.ctx.storage.put('subs_at', Date.now()))
					.catch((e) => {
						try {
							server.send(JSON.stringify({ t: 'error', message: String(e.message || e).slice(0, 200) }));
						} catch (x) {}
					}),
			);
		}
		return new Response(null, { status: 101, webSocket: client });
	}

	webSocketMessage(ws, message) {
		if (message === 'ping') ws.send('pong');
	}

	webSocketClose(ws, code) {
		try {
			ws.close(code, 'fine');
		} catch (e) {}
	}
}
