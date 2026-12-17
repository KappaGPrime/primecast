// YouTube: chat ed eventi in tempo reale, letti UNA volta per canale e girati a tutti (app, OBS, regia).
//
//   app / plugin  --wss-->  /v1/youtube/events?channel=<id canale UC...>  -> stanza YtRoom del canale
//                  {t:'auth', token, chat?}   token Google del canale (youtube.force-ssl), rinnovato da loro
//   stanza: trova la diretta in corso (liveBroadcasts.list, 1 punto), poi legge la chat con
//           liveChatMessages.streamList (5 punti a collegamento, ~10 s ciascuno) finché c'è qualcuno collegato.
//   messaggi in uscita: POST /v1/youtube/chat  Authorization: Bearer <token>  { text, channel }
//
// I «punti» sono il tetto giornaliero di Google per tutta l'app (10.000): per questo la chat si legge
// una volta sola anche se è aperta su telefono, OBS e regia insieme.

const YT = 'https://www.googleapis.com/youtube/v3';
const HISTORY = 60;

const json = (o, status = 200) =>
	new Response(JSON.stringify(o), {
		status,
		headers: { 'Content-Type': 'application/json', 'Access-Control-Allow-Origin': '*' },
	});

export async function youtubeRoute(request, env, url, parts) {
	if (parts[2] === 'events') {
		if (request.headers.get('upgrade') !== 'websocket') return json({ error: 'serve WebSocket' }, 426);
		const ch = url.searchParams.get('channel') || '';
		if (!/^UC[\w-]{10,40}$/.test(ch)) return json({ error: 'canale non valido' }, 400);
		const room = env.YT.get(env.YT.idFromName(ch));
		return room.fetch(request);
	}
	if (parts[2] === 'chat' && request.method === 'OPTIONS')
		return new Response(null, {
			headers: {
				'Access-Control-Allow-Origin': '*',
				'Access-Control-Allow-Headers': 'authorization, content-type',
				'Access-Control-Allow-Methods': 'POST',
			},
		});
	if (parts[2] === 'chat' && request.method === 'POST') {
		const auth = request.headers.get('authorization') || '';
		const b = await request.json().catch(() => null);
		if (!auth.startsWith('Bearer ') || !b || typeof b.text !== 'string' || !b.text.trim())
			return json({ error: 'richiesta non valida' }, 400);
		let chatId = typeof b.chat === 'string' ? b.chat : '';
		if (!chatId && /^UC[\w-]{10,40}$/.test(b.channel || '')) {
			const room = env.YT.get(env.YT.idFromName(b.channel));
			const st = await (await room.fetch(new Request('https://room/state'))).json();
			chatId = st.chat || '';
		}
		if (!chatId) chatId = await findLiveChat(auth.slice(7)).then((x) => x.chat).catch(() => '');
		if (!chatId) return json({ error: 'non sei in diretta su YouTube' }, 409);
		const r = await fetch(`${YT}/liveChat/messages?part=snippet`, {
			method: 'POST',
			headers: { authorization: auth, 'content-type': 'application/json' },
			body: JSON.stringify({
				snippet: { liveChatId: chatId, type: 'textMessageEvent', textMessageDetails: { messageText: b.text.slice(0, 200) } },
			}),
		});
		if (!r.ok) return json({ error: await googleError(r) }, r.status);
		return json({ ok: true });
	}
	return json({ error: 'non trovato' }, 404);
}

async function googleError(r) {
	const j = await r.json().catch(() => ({}));
	const e = (j.error && j.error.errors && j.error.errors[0]) || {};
	if (e.reason === 'quotaExceeded') return 'limite giornaliero di YouTube finito: riprova domani';
	return (j.error && j.error.message) || 'errore ' + r.status;
}

// Diretta in corso del canale del token (1 punto)
async function findLiveChat(token) {
	const r = await fetch(`${YT}/liveBroadcasts?part=snippet&broadcastStatus=active&broadcastType=all&mine=true&maxResults=5`, {
		headers: { authorization: 'Bearer ' + token },
	});
	if (r.status === 401) return { auth: false };
	if (!r.ok) return { error: await googleError(r) };
	const j = await r.json();
	const b = (j.items || []).find((x) => x.snippet && x.snippet.liveChatId);
	return b ? { chat: b.snippet.liveChatId, video: b.id } : {};
}

// Da un messaggio di YouTube ai messaggi della stanza (stesso formato della chat di Kick)
function convert(it) {
	const s = it.snippet || {};
	const a = it.authorDetails || {};
	const name = a.displayName || '';
	switch (s.type) {
		case 'textMessageEvent': {
			const badges = [];
			if (a.isChatOwner) badges.push('broadcaster');
			if (a.isChatModerator) badges.push('moderator');
			if (a.isChatSponsor) badges.push('member');
			if (a.isVerified) badges.push('verified');
			return { t: 'chat', id: it.id, uid: a.channelId || '', name, text: s.displayMessage || '', badges, avatar: a.profileImageUrl || '' };
		}
		case 'superChatEvent': {
			const d = s.superChatDetails || {};
			return { t: 'event', id: it.id, kind: 'superchat', name, title: 'Super Chat ' + (d.amountDisplayString || ''), message: d.userComment || '', amount: Number(d.amountMicros || 0) / 1e6, currency: d.currency || '' };
		}
		case 'superStickerEvent': {
			const d = s.superStickerDetails || {};
			return { t: 'event', id: it.id, kind: 'superchat', name, title: 'Super Sticker ' + (d.amountDisplayString || ''), message: (d.superStickerMetadata && d.superStickerMetadata.altText) || '', amount: Number(d.amountMicros || 0) / 1e6, currency: d.currency || '' };
		}
		case 'newSponsorEvent': {
			const d = s.newSponsorDetails || {};
			return { t: 'event', id: it.id, kind: 'member', name, title: d.isUpgrade ? 'Ha cambiato livello' : 'Nuovo membro' + (d.memberLevelName ? ' · ' + d.memberLevelName : ''), message: '' };
		}
		case 'memberMilestoneChatEvent': {
			const d = s.memberMilestoneChatDetails || {};
			return { t: 'event', id: it.id, kind: 'member', name, title: 'Membro da ' + (d.memberMonth || '?') + ' mesi', message: d.userComment || '' };
		}
		case 'membershipGiftingEvent': {
			const d = s.membershipGiftingDetails || {};
			const n = d.giftMembershipsCount || 1;
			return { t: 'event', id: it.id, kind: 'gift', name, title: n === 1 ? 'Ha regalato un abbonamento' : `Ha regalato ${n} abbonamenti`, message: '', count: n };
		}
		case 'messageDeletedEvent':
			return { t: 'delete', id: (s.messageDeletedDetails || {}).deletedMessageId || '' };
		case 'chatEndedEvent':
			return { t: 'ended' };
		default:
			return null;
	}
}

// Stanza di un canale YouTube: una sola lettura della chat per tutti quelli collegati.
export class YtRoom {
	constructor(ctx, env) {
		this.ctx = ctx;
		this.env = env;
		this.history = [];
		this.state = null; // { token, chat, page, live, waitUntil }
	}

	async load() {
		if (!this.state) this.state = (await this.ctx.storage.get('s')) || { token: '', chat: '', page: '', live: false };
		return this.state;
	}

	async save() {
		await this.ctx.storage.put('s', this.state);
	}

	send(msg) {
		const text = JSON.stringify(msg);
		for (const ws of this.ctx.getWebSockets()) {
			try {
				ws.send(text);
			} catch (e) {}
		}
	}

	push(msg) {
		if (msg.t === 'chat' || msg.t === 'event') {
			this.history.push(msg);
			if (this.history.length > HISTORY) this.history.splice(0, this.history.length - HISTORY);
		}
		this.send(msg);
	}

	async fetch(request) {
		const url = new URL(request.url);
		const st = await this.load();
		if (url.pathname === '/state') return json({ chat: st.chat, live: st.live });
		const pair = new WebSocketPair();
		const [client, server] = Object.values(pair);
		this.ctx.acceptWebSocket(server);
		server.send(JSON.stringify({ t: 'hello', history: this.history, live: st.live }));
		if (!st.token) server.send(JSON.stringify({ t: 'need_token' }));
		return new Response(null, { status: 101, webSocket: client });
	}

	async webSocketMessage(ws, message) {
		if (message === 'ping') {
			ws.send('pong');
			return;
		}
		let m;
		try {
			m = JSON.parse(message);
		} catch (e) {
			return;
		}
		if (m.t !== 'auth' || typeof m.token !== 'string' || m.token.length < 20) return;
		const st = await this.load();
		st.token = m.token;
		if (typeof m.chat === 'string' && m.chat && m.chat !== st.chat) {
			st.chat = m.chat;
			st.page = '';
		}
		await this.save();
		if (!(await this.ctx.storage.getAlarm())) await this.ctx.storage.setAlarm(Date.now() + 100);
	}

	webSocketClose(ws, code) {
		try {
			ws.close(code, 'fine');
		} catch (e) {}
	}

	async alarm() {
		const st = await this.load();
		if (this.ctx.getWebSockets().length === 0) return; // nessuno collegato: ci si ferma (niente punti)
		if (!st.token) return; // si riparte quando qualcuno manda il token
		let next = 300;
		try {
			if (!st.chat) {
				const f = await findLiveChat(st.token);
				if (f.auth === false) {
					st.token = '';
					this.send({ t: 'need_token' });
					await this.save();
					return;
				}
				if (f.error) this.send({ t: 'error', message: f.error });
				if (!f.chat) {
					if (st.live) {
						st.live = false;
						this.push({ t: 'live', live: false });
					}
					await this.save();
					await this.ctx.storage.setAlarm(Date.now() + (f.error ? 120000 : 20000));
					return;
				}
				st.chat = f.chat;
				st.page = '';
			}
			if (!st.live) {
				st.live = true;
				this.push({ t: 'live', live: true });
			}
			next = await this.readChat(st);
		} catch (e) {
			this.send({ t: 'error', message: String(e.message || e).slice(0, 200) });
			next = 5000;
		}
		await this.save();
		if (st.token) await this.ctx.storage.setAlarm(Date.now() + next);
	}

	// Un collegamento a streamList (finisce da solo dopo ~10 s): i messaggi arrivano man mano
	async readChat(st) {
		const q = new URLSearchParams({ liveChatId: st.chat, part: 'id,snippet,authorDetails', maxResults: '200' });
		if (st.page) q.set('pageToken', st.page);
		const r = await fetch(`${YT}/liveChat/messages/stream?${q}`, { headers: { authorization: 'Bearer ' + st.token } });
		if (r.status === 401) {
			st.token = '';
			this.send({ t: 'need_token' });
			return 1000;
		}
		if (r.status === 404 || r.status === 403) {
			const msg = await googleError(r);
			if (r.status === 404 || /ended|not found|disabled/i.test(msg)) {
				st.chat = '';
				st.page = '';
				return 2000;
			}
			this.send({ t: 'error', message: msg });
			return /limite giornaliero/.test(msg) ? 15 * 60000 : 60000;
		}
		if (!r.ok) {
			this.send({ t: 'error', message: await googleError(r) });
			return 10000;
		}
		// risposta a pezzi: un oggetto JSON alla volta dentro un elenco
		const first = !st.page;
		const reader = r.body.getReader();
		const dec = new TextDecoder();
		let buf = '';
		let depth = 0;
		let inStr = false;
		let escp = false;
		let start = -1;
		for (;;) {
			const { done, value } = await reader.read();
			if (done) break;
			const chunk = dec.decode(value, { stream: true });
			const base = buf.length;
			buf += chunk;
			for (let i = base; i < buf.length; i++) {
				const c = buf[i];
				if (inStr) {
					if (escp) escp = false;
					else if (c === '\\') escp = true;
					else if (c === '"') inStr = false;
					continue;
				}
				if (c === '"') inStr = true;
				else if (c === '{') {
					if (depth === 0) start = i;
					depth++;
				} else if (c === '}') {
					depth--;
					if (depth === 0 && start >= 0) {
						let obj = null;
						try {
							obj = JSON.parse(buf.slice(start, i + 1));
						} catch (e) {}
						if (obj) this.handle(obj, st, first);
						start = -1;
					}
				}
			}
			if (depth === 0) {
				buf = '';
				start = -1;
			}
		}
		return st.chat ? 200 : 2000;
	}

	handle(obj, st, first) {
		if (obj.nextPageToken) st.page = obj.nextPageToken;
		for (const it of obj.items || []) {
			const m = convert(it);
			if (!m) continue;
			if (m.t === 'ended') {
				st.chat = '';
				st.page = '';
				continue;
			}
			// al primo collegamento arrivano anche i messaggi vecchi: gli avvisi di allora non si ripetono
			if (first && m.t === 'event') m.old = true;
			this.push(m);
		}
		if (obj.offlineAt) {
			st.chat = '';
			st.page = '';
		}
	}
}
