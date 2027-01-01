import { CHAT_HTML } from './chat.js';
import { HOME_HTML, PRIVACY_HTML, DELETE_HTML, TERMS_HTML } from './privacy.js';
import { YT_PLAYER_HTML } from './yt_player.js';
import { loginRoute, kickRefresh, cleanLogins, streamlabsDonations } from './login.js';
import { kickRoute, KickRoom } from './kick.js';
import { KICK_CHAT_HTML, YT_CHAT_HTML } from './kick_chat.js';
import { youtubeRoute, YtRoom } from './youtube.js';
import { UNIFIED_CHAT_HTML } from './unified_chat.js';
import { i18nScript } from './i18n.js';
// Pagine nella lingua del browser (traduttore in fondo alla pagina; vedi i18n.js)
const withI18n = (html, skip = '') => html.replace(/<\/body>(?![\s\S]*<\/body>)/, () => i18nScript(skip) + '</body>');
import { regiaWeb } from './regia_web.js';
import { adminRoute, adminPage, markSeen, isBlocked, setLive, cleanAdminData, statMeta, listStats, statsByDay, labelOldStats } from './admin.js';
// App Dropbox di Prime Broadcaster (chiave pubblica: con PKCE non serve il segreto)
const DROPBOX_KEY = 'e9g5yi03yyhduj3';
export { KickRoom, YtRoom };
// Prime Broadcaster - custode dei file grandi su Cloudflare R2 (pubblicato da Workers Builds).
//
// Il plugin non ha nessuna chiave di R2: manda il token dell'accesso con Twitch (Supabase),
// il custode lo verifica e lascia leggere e scrivere a ciascuno solo i propri file
// (percorso <id utente>/<nome>). In più rifiuta i caricamenti quando lo spazio totale
// arriverebbe oltre TOTAL_LIMIT, così non si esce mai dalla soglia gratuita di R2.
//
// Collegamento richiesto: FILES (bucket R2). Le altre impostazioni hanno un valore predefinito
// (indirizzo e chiave pubblica di Supabase, gli stessi del plugin) e si possono cambiare con
// variabili del Worker con lo stesso nome.

const DEFAULTS = {
	GOOGLE_CLIENT_ID: '652704520014-ol5ggmei64ovdtbrhn4obs4kgjfu9t4b.apps.googleusercontent.com',
	SUPABASE_URL: 'https://bvevbmhbezygpfvoldqp.supabase.co',
	SUPABASE_KEY: 'sb_publishable_xiLPU6FCcOZJRvAVbFcYSg_kuIFgY0X',
	TOTAL_LIMIT: 9500000000, // 9,5 GB: sotto i 10 GB gratuiti di R2
	// App Twitch "pubblica" per categoria e titolo (il codice non è un segreto)
	TWITCH_CLIENT_ID: '54t0r19ckxk87mzmtcceoxr1c10x8a',
};

const NAME_RE = /^[A-Za-z0-9._-]{1,200}$/;
const SIMPLE_MAX = 95 * 1024 * 1024; // oltre si carica a parti (limite delle richieste Workers)

const tokenCache = new Map(); // token -> { uid, until }

// Interruttori (vedi /v1/config): tutto acceso finché non lo spegniamo noi
const SWITCH_DEFAULTS = {
	features: { relay: true, preview: true, assistant: true, regia: true, vps_pipe: true, vps_live: true },
	min: { android: 0, plugin: '0.0.0' },
	// spazio per i file grandi di ogni utente (byte); si cambia con gli Interruttori senza aggiornare niente
	limits: { user: 3 * 1024 * 1024 * 1024 },
	message: '',
};
let switchCache = null;
async function readSwitches(env) {
	if (switchCache && switchCache.until > Date.now()) return switchCache.value;
	let value = SWITCH_DEFAULTS;
	try {
		const o = await env.FILES.get('_config/switches.json');
		if (o) {
			const j = JSON.parse(await o.text());
			value = {
				features: { ...SWITCH_DEFAULTS.features, ...(j.features || {}) },
				min: { ...SWITCH_DEFAULTS.min, ...(j.min || {}) },
				limits: { ...SWITCH_DEFAULTS.limits, ...(j.limits || {}) },
				message: j.message || '',
			};
		}
	} catch (e) {}
	switchCache = { value, until: Date.now() + 30_000 };
	return value;
}

async function writeSwitches(env, b) {
	const cur = await readSwitches(env);
	const next = {
		features: { ...cur.features, ...(b.features || {}) },
		min: { ...cur.min, ...(b.min || {}) },
		limits: { ...cur.limits, ...(b.limits || {}) },
		message: typeof b.message === 'string' ? b.message.slice(0, 500) : cur.message,
		updated: new Date().toISOString(),
	};
	await env.FILES.put('_config/switches.json', JSON.stringify(next));
	switchCache = null;
	return next;
}

function json(body, status = 200) {
	return new Response(JSON.stringify(body), { status, headers: { 'content-type': 'application/json' } });
}

function error(status, message) {
	return json({ error: message }, status);
}

// Il browser non può mettere intestazioni a un WebSocket: la regia dal browser manda il token come
// «sottoprotocollo» (pb, <token>), che il server ripete indietro solo come «pb».
function wsToken(request) {
	const p = (request.headers.get('sec-websocket-protocol') || '').split(',').map((x) => x.trim());
	return p[0] === 'pb' && p[1] ? p[1] : '';
}

// Nome dell'account sulla sua piattaforma, preso solo da dati che l'utente NON può cambiarsi da solo:
// Twitch = identità confermata da Twitch; Kick/YouTube = dati scritti dal nostro server all'accesso.
// (user_metadata invece ognuno se lo può riscrivere: con quello chiunque poteva spacciarsi per un regista)
function verifiedAccount(user) {
	const am = user.app_metadata || {};
	const tw = (user.identities || []).find((i) => i.provider === 'twitch');
	if (tw && (!am.platform || am.platform === 'twitch'))
		return { platform: 'twitch', login: String((tw.identity_data || {}).name || '').toLowerCase() };
	return { platform: String(am.platform || am.provider || ''), login: String(am.platform_login || '').toLowerCase() };
}

// Piattaforma del proprietario di una regia (un «mario» di Kick non è il «mario» di Twitch)
const platformCache = new Map();
async function platformOf(env, uid) {
	const c = platformCache.get(uid);
	if (c && c.until > Date.now()) return c.platform;
	if (!env.SUPABASE_SECRET_KEY) return '';
	try {
		const r = await fetch(`${env.SUPABASE_URL}/auth/v1/admin/users/${uid}`, {
			headers: { apikey: env.SUPABASE_SECRET_KEY, authorization: `Bearer ${env.SUPABASE_SECRET_KEY}` },
		});
		if (!r.ok) return '';
		const platform = verifiedAccount(await r.json()).platform;
		if (platformCache.size > 1000) platformCache.clear();
		platformCache.set(uid, { platform, until: Date.now() + 3600_000 });
		return platform;
	} catch (e) {
		return '';
	}
}

// Chi fa la richiesta: { uid, name, provider, platform, login } (null se l'accesso non vale o l'account è bloccato)
async function userInfo(request, env) {
	const auth = request.headers.get('authorization') || '';
	const token = auth.startsWith('Bearer ') ? auth.slice(7) : wsToken(request);
	if (!token) return null;
	let info;
	const cached = tokenCache.get(token);
	if (cached && cached.until > Date.now()) info = cached;
	else {
		const res = await fetch(`${env.SUPABASE_URL}/auth/v1/user`, {
			headers: { apikey: env.SUPABASE_KEY, authorization: `Bearer ${token}` },
		});
		if (!res.ok) return null;
		const user = await res.json();
		if (!user || !user.id) return null;
		const m = user.user_metadata || {};
		info = {
			uid: user.id,
			name: m.full_name || m.name || m.preferred_username || m.nickname || m.user_name || '',
			provider: (user.app_metadata || {}).provider || m.platform || '',
			...verifiedAccount(user),
			until: Date.now() + 5 * 60 * 1000,
		};
		if (tokenCache.size > 500) tokenCache.clear();
		tokenCache.set(token, info);
	}
	if (await isBlocked(env, info.uid)) return null;
	await markSeen(env, request, info); // per il pannello admin: una volta al giorno a testa
	return info;
}

// Riassunto di un crash di OBS: il tipo di errore e il modulo dove è successo
function crashSummary(t) {
	if (typeof t !== 'string' || !t) return '';
	const ex = (t.match(/Unhandled exception: [^\r\n]*/) || [''])[0];
	const mod = (t.match(/Fault address: [^\r\n]*\(([^)\r\n]*)\)/) || [, ''])[1];
	return [ex, mod && mod.split(/[\\/]/).pop()].filter(Boolean).join(' · ') || t.split(/\r?\n/).find((l) => l.trim()) || '';
}
const reportMemo = new Map();
function tooManyReports(id) {
	const now = Date.now();
	const r = reportMemo.get(id);
	if (!r || now - r.since > 3600_000) {
		if (reportMemo.size > 2000) reportMemo.clear();
		reportMemo.set(id, { since: now, n: 1 });
		return false;
	}
	r.n++;
	return r.n > 20;
}

async function userId(request, env) {
	const info = await userInfo(request, env);
	return info ? info.uid : null;
}

async function totalUsed(env) {
	let total = 0;
	let cursor;
	do {
		const page = await env.FILES.list({ cursor, limit: 1000 });
		for (const o of page.objects) total += o.size;
		cursor = page.truncated ? page.cursor : undefined;
	} while (cursor);
	return total;
}

// Cancella tutti i dati di un account: file, chiavi e collegamenti salvati, segnalazioni, statistiche,
// stanza della regia, file su Supabase e infine l'account stesso (le tabelle si cancellano a cascata).
async function deleteAccount(env, uid) {
	const done = { files: 0, secrets: 0, reports: 0, stats: 0, supabase_files: 0, account: false };
	const delPrefix = async (prefix, filter) => {
		let n = 0;
		let cursor;
		do {
			const page = await env.FILES.list({ prefix, cursor, limit: 1000 });
			const keys = page.objects.map((o) => o.key).filter((k) => !filter || filter(k));
			if (keys.length) await env.FILES.delete(keys);
			n += keys.length;
			cursor = page.truncated ? page.cursor : undefined;
		} while (cursor);
		return n;
	};
	// chiave della diretta IRL: prima il collegamento chiave -> account
	const irl = await env.FILES.get(`_secret/${uid}/irl`);
	if (irl) {
		const key = (await irl.text()).trim();
		if (/^[a-z0-9]{16,40}$/.test(key)) await env.FILES.delete(`_irl/${key}`);
	}
	done.files = await delPrefix(`${uid}/`);
	done.secrets = await delPrefix(`_secret/${uid}/`);
	await env.FILES.delete(`_usage/${uid}.json`).catch(() => {});
	await delPrefix(`_live/${uid}.`);
	done.reports = await delPrefix('_reports/', (k) => k.includes(`_${uid}_`));
	// stanza della regia (disposizioni salvate, PC attivo)
	try {
		await env.REGIA.get(env.REGIA.idFromName(uid)).fetch('https://regia/wipe', { headers: { 'x-pb-wipe': '1' } });
	} catch (e) {}
	// Prima l'account e i suoi file, poi le statistiche: Cloudflare limita le operazioni di una richiesta, e
	// con tante statistiche la cancellazione si poteva fermare prima di arrivare all'account
	if (env.SUPABASE_SECRET_KEY) {
		const H = { apikey: env.SUPABASE_SECRET_KEY, authorization: `Bearer ${env.SUPABASE_SECRET_KEY}`, 'content-type': 'application/json' };
		// file vecchi nello spazio di Supabase (cartella dell'account)
		try {
			for (let round = 0; round < 50; round++) {
				const r = await fetch(`${env.SUPABASE_URL}/storage/v1/object/list/files`, { method: 'POST', headers: H,
					body: JSON.stringify({ prefix: uid, limit: 1000 }) });
				const items = r.ok ? await r.json() : [];
				const names = items.map((i) => `${uid}/${i.name}`);
				if (!names.length) break;
				await fetch(`${env.SUPABASE_URL}/storage/v1/object/files`, { method: 'DELETE', headers: H, body: JSON.stringify({ prefixes: names }) });
				done.supabase_files += names.length;
			}
		} catch (e) {}
		const r = await fetch(`${env.SUPABASE_URL}/auth/v1/admin/users/${uid}`, { method: 'DELETE', headers: H });
		// 404 = già cancellato (es. seconda prova dopo una risposta persa)
		done.account = r.ok || r.status === 404;
	}
	try {
		done.stats += await delPrefix('_seen/', (k) => k.endsWith(`/${uid}`));
		for (const kind of ['relay', 'regia']) {
			const mine = (await listStats(env, kind, '', 300)).filter((x) => x.uid === uid).map((x) => x.key);
			for (let i = 0; i < mine.length; i += 1000) await env.FILES.delete(mine.slice(i, i + 1000));
			done.stats += mine.length;
		}
		let cursor;
		do {
			const page = await env.FILES.list({ prefix: '_kick/', include: ['customMetadata'], cursor, limit: 1000 });
			const mine = page.objects.filter((o) => (o.customMetadata || {}).u === uid).map((o) => o.key);
			if (mine.length) await env.FILES.delete(mine);
			cursor = page.truncated ? page.cursor : undefined;
		} while (cursor);
	} catch (e) {}
	return { ok: done.account, deleted: done };
}

async function userUsed(env, uid) {
	let total = 0;
	let cursor;
	do {
		const page = await env.FILES.list({ prefix: `${uid}/`, cursor, limit: 1000 });
		for (const o of page.objects) total += o.size;
		cursor = page.truncated ? page.cursor : undefined;
	} while (cursor);
	return total;
}

// Contatori dello spazio: invece di contare tutti i file a ogni caricamento (lento e a pagamento
// quando i file sono tanti) si tiene un numero per utente e uno per tutti, aggiornati a ogni
// caricamento e cancellazione; una volta al giorno il controllo notturno li ricalcola da capo.
async function readUsage(env, k) {
	const o = await env.FILES.get(`_usage/${k}.json`);
	if (!o) return null;
	try {
		return Number(JSON.parse(await o.text()).bytes) || 0;
	} catch (e) {
		return null;
	}
}

async function writeUsage(env, k, bytes) {
	await env.FILES.put(`_usage/${k}.json`, JSON.stringify({ bytes: Math.max(0, Math.round(bytes)), at: Date.now() }));
}

async function userUsage(env, uid) {
	let b = await readUsage(env, uid);
	if (b === null) {
		b = await userUsed(env, uid); // prima volta: si conta una volta sola
		await writeUsage(env, uid, b);
	}
	return b;
}

async function totalUsage(env) {
	let b = await readUsage(env, '_total');
	if (b === null) {
		b = await totalUsed(env);
		await writeUsage(env, '_total', b);
	}
	return b;
}

async function addUsage(env, uid, delta) {
	if (!delta) return;
	await writeUsage(env, uid, (await userUsage(env, uid)) + delta);
	await writeUsage(env, '_total', (await totalUsage(env)) + delta);
}

// Ricalcolo notturno: un solo giro su tutti i file corregge ogni contatore
async function recountUsage(env) {
	const byUser = new Map();
	let total = 0;
	let cursor;
	do {
		const page = await env.FILES.list({ cursor, limit: 1000 });
		for (const o of page.objects) {
			total += o.size;
			const first = o.key.split('/')[0];
			if (/^[0-9a-f-]{36}$/.test(first)) byUser.set(first, (byUser.get(first) || 0) + o.size);
		}
		cursor = page.truncated ? page.cursor : undefined;
	} while (cursor);
	await writeUsage(env, '_total', total);
	for (const [uid, bytes] of byUser) if ((await readUsage(env, uid)) !== bytes) await writeUsage(env, uid, bytes);
}

async function userLimit(env) {
	const sw = await readSwitches(env);
	return Number((sw.limits || {}).user || 0);
}

// Quanto spazio è usato e a che livello di avviso (80% e 95%), per il plugin e l'app
async function usageInfo(env, uid) {
	const used = await userUsage(env, uid);
	const limit = await userLimit(env);
	const pct = limit ? Math.round((used * 100) / limit) : 0;
	return { user: used, userLimit: limit, pct, level: !limit ? 'ok' : pct >= 100 ? 'full' : pct >= 95 ? '95' : pct >= 80 ? '80' : 'ok' };
}

async function checkSpace(env, size, uid) {
	// prima il limite di ognuno: così pochi utenti non possono riempire lo spazio di tutti
	const perUser = await userLimit(env);
	if (perUser && uid) {
		const mine = await userUsage(env, uid);
		if (mine + size > perUser)
			return error(507, `hai finito il tuo spazio nel cloud (${(perUser / 1073741824).toFixed(1)} GB): cancella qualche file vecchio`);
	}
	const limit = Number(env.TOTAL_LIMIT || 0);
	if (!limit) return null;
	const used = await totalUsage(env);
	if (used + size > limit) return error(507, 'spazio pieno');
	return null;
}

export default {
	// Ogni giorno una piccola lettura su Supabase: il piano gratuito mette il progetto in pausa
	// dopo 7 giorni senza richieste, e allora nessuno riesce più a entrare nell'app.
	async scheduled(event, rawEnv, ctx) {
		const env = { ...DEFAULTS, ...rawEnv };
		ctx.waitUntil(fetch(`${env.SUPABASE_URL}/rest/v1/regia_access?select=owner_id&limit=1`, {
			headers: { apikey: env.SUPABASE_KEY },
		}).catch(() => {}));
		// codici d'accesso (Kick/YouTube) mai usati
		ctx.waitUntil(cleanLogins(env).catch(() => {}));
		// contatori dello spazio ricalcolati da capo (correggono eventuali scarti del giorno)
		ctx.waitUntil(recountUsage(env).catch(() => {}));
		// dati del pannello admin: chi è entrato (60 giorni) e dirette rimaste accese per errore
		ctx.waitUntil(cleanAdminData(env).catch(() => {}));
		// statistiche d'uso (collegamenti alla regia e al ponte) più vecchie di 90 giorni: si cancellano
		ctx.waitUntil((async () => {
			const limit = new Date(Date.now() - 90 * 24 * 3600 * 1000).toISOString().slice(0, 10);
			for (const kind of ['relay', 'regia']) {
				let cursor;
				do {
					const page = await env.FILES.list({ prefix: `_stats/${kind}/`, cursor, limit: 1000 });
					const old = page.objects.filter((o) => o.key.split('/')[2] < limit).map((o) => o.key);
					if (old.length) await env.FILES.delete(old);
					cursor = page.truncated ? page.cursor : undefined;
				} while (cursor);
			}
		})().catch(() => {}));
		// statistiche vecchie senza etichetta: se ne sistemano un po' ogni notte (poi si leggono dall'elenco)
		ctx.waitUntil(labelOldStats(env).catch(() => {}));
		// segnalazioni dei problemi più vecchie di 90 giorni: si cancellano (come scritto nella privacy)
		ctx.waitUntil((async () => {
			const limit = Date.now() - 90 * 24 * 3600 * 1000;
			let cursor;
			do {
				const page = await env.FILES.list({ prefix: '_reports/', cursor, limit: 1000 });
				const old = page.objects.filter((o) => Number(o.key.split('/')[1].split('_')[0]) < limit).map((o) => o.key);
				if (old.length) await env.FILES.delete(old);
				cursor = page.truncated ? page.cursor : undefined;
			} while (cursor);
		})().catch(() => {}));
	},
	async fetch(request, rawEnv) {
		const env = { ...DEFAULTS, ...rawEnv };
		const url = new URL(request.url);
		const parts = url.pathname.split('/').filter(Boolean); // v1, files|uploads|usage|regia, ...
		// Pagina iniziale pubblica: cos'è l'app (la chiede Google per l'accesso con YouTube e Drive)
		if (!parts.length && (request.method === 'GET' || request.method === 'HEAD'))
			return new Response(HOME_HTML, { headers: { 'Content-Type': 'text/html; charset=utf-8' } });
		// Regia dal browser (pagina, icone e manifest per installarla)
		if (parts[0] === 'regia' && request.method === 'GET') return regiaWeb(url, env);
		// Lampo e bip sul telefono, da tenere davanti alla webcam (sincronia audio-video di OBS)
		if (parts[0] === 'sync' && request.method === 'GET') return new Response(withI18n(SYNC_HTML), { headers: { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store' } });
		// Pannello admin (pagina privata: i dati li danno solo le richieste /v1/admin con un account admin)
		if (parts[0] === 'admin' && request.method === 'GET') return adminPage(env);
		if (parts[0] !== 'v1') return error(404, 'non trovato');
		if (parts[1] === 'regia' && parts[2] === 'cmd') return regiaCmd(request, env, url);
		if (parts[1] === 'regia' && parts[2] === 'status') return regiaStatus(request, env, url);
		if (parts[1] === 'regia' && parts[2] === 'perms' && request.method === 'POST') return regiaPerms(request, env, url);
		// Accesso con Kick e YouTube (vedi login.js)
		if (parts[1] === 'login') return loginRoute(request, env, url, parts, { json, error });
		// Kick: webhook degli eventi, chat ed eventi in tempo reale, invio messaggi (vedi kick.js)
		if (parts[1] === 'kick') return kickRoute(request, env, url, parts, { json, error });
		// YouTube: chat ed eventi letti una volta per canale (vedi youtube.js)
		if (parts[1] === 'youtube') return youtubeRoute(request, env, url, parts);
		if (parts[1] === 'regia') return regiaConnect(request, env, url);
		if (parts[1] === 'pipe') return pipeConnect(request, env, url);
		// Impostazioni pubbliche per il plugin e l'app (cambiano senza aggiornarli)
		// Pagina della chat con tutte le emote (pannello «Chat Prime Broadcaster»)
		if (parts[1] === 'chat')
			return new Response(withI18n(url.searchParams.get('platform') === 'kick' ? KICK_CHAT_HTML
				: url.searchParams.get('platform') === 'youtube' ? YT_CHAT_HTML
				: url.searchParams.get('platform') === 'all' ? UNIFIED_CHAT_HTML : CHAT_HTML, '.m:not(.sys):not(.ev)'), {
				headers: { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store' },
			});
		// Impostazioni lette da app e plugin all'avvio, con gli «interruttori» (funzioni spegnibili da noi
		// in caso di problemi, versione minima, avviso per tutti). Cambiano solo con la chiave admin.
		if (parts[1] === 'config') {
			const sw = await readSwitches(env);
			return json({ twitch_client_id: env.TWITCH_CLIENT_ID || '', ...sw }, 200);
		}
		//   POST /v1/admin/switches   intestazione x-admin: <REPORTS_KEY>   corpo: { features, min, message }
		// (dal pannello admin si cambiano col proprio accesso: vedi /v1/admin più sotto)
		if (parts[1] === 'admin' && parts[2] === 'switches' && request.method === 'POST' && request.headers.get('x-admin')) {
			if (!env.REPORTS_KEY || request.headers.get('x-admin') !== env.REPORTS_KEY) return error(403, 'vietato');
			const b = await request.json().catch(() => null);
			if (!b) return error(400, 'non valido');
			return json(await writeSwitches(env, b));
		}
		// Consumo del ponte del telefono, giorno per giorno (per noi: chiave admin)
		//   GET /v1/admin/relay?days=30   intestazione x-admin: <REPORTS_KEY>
		// Risultato del controllo settimanale delle versioni nuove di OBS (workflow «Controllo OBS nuovo»)
		if (parts[1] === 'admin' && parts[2] === 'obscheck' && request.method === 'POST' && request.headers.get('x-admin')) {
			if (!env.REPORTS_KEY || request.headers.get('x-admin') !== env.REPORTS_KEY) return error(403, 'vietato');
			const b = await request.json().catch(() => null);
			if (!b) return error(400, 'non valido');
			const rec = { tag: String(b.tag || '').slice(0, 40), prerelease: !!b.prerelease, ok: !!b.ok, start: String(b.start || '').slice(0, 40),
				problems: (Array.isArray(b.problems) ? b.problems : []).slice(0, 30).map((x) => String(x).slice(0, 200)), run: String(b.run || '').slice(0, 300), at: Date.now() };
			await env.FILES.put('_config/obs-check.json', JSON.stringify(rec));
			return json({ ok: true });
		}
		if (parts[1] === 'admin' && parts[2] === 'relay' && request.method === 'GET' && request.headers.get('x-admin')) {
			if (!env.REPORTS_KEY || request.headers.get('x-admin') !== env.REPORTS_KEY) return error(403, 'vietato');
			const days = Math.min(Number(url.searchParams.get('days') || 30), 90);
			const kind = url.searchParams.get('kind') === 'regia' ? 'regia' : 'relay';
			const out = await statsByDay(env, kind, days);
			return json(out);
		}
		// Controllo che il servizio sia acceso (per il monitor esterno): prova anche lo spazio file
		if (parts[1] === 'health') {
			try {
				await env.FILES.head('_config/switches.json');
				return new Response('ok', { headers: { 'content-type': 'text/plain', 'cache-control': 'no-store' } });
			} catch (e) {
				return new Response('spazio file non raggiungibile', { status: 503 });
			}
		}
		// Informativa sulla privacy (pagina pubblica, serve al Play Store)
		// Come eliminare l'account (pagina pubblica: la chiede il Play Store nella sicurezza dei dati)
		if (parts[1] === 'elimina-account')
			return new Response(withI18n(DELETE_HTML), { headers: { 'Content-Type': 'text/html; charset=utf-8' } });
		// Termini di servizio (pagina pubblica, collegata dall'app, dal plugin e dall'informativa)
		if (parts[1] === 'termini')
			return new Response(withI18n(TERMS_HTML), { headers: { 'Content-Type': 'text/html; charset=utf-8' } });
		// Lettore di YouTube per i video mandati con le donazioni («Alert dalla cassa» dell'app).
		// Il video si vede sempre (regole di YouTube): l'app lo mostra in un riquadro di almeno 200×200.
		//   GET /v1/yt?v=<id>&t=<secondi>
		if (parts[1] === 'yt' && request.method === 'GET') {
			const v = url.searchParams.get('v') || '';
			const t = Math.max(0, parseInt(url.searchParams.get('t') || '0', 10) || 0);
			if (!/^[A-Za-z0-9_-]{11}$/.test(v)) return error(400, 'video non valido');
			return new Response(YT_PLAYER_HTML.replace('__V__', v).replace('__T__', String(t)), {
				headers: { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store' } });
		}
		if (parts[1] === 'privacy')
			return new Response(withI18n(PRIVACY_HTML), { headers: { 'Content-Type': 'text/html; charset=utf-8' } });
		// Segnalazioni dei crash: anche senza accesso (l'app può chiudersi prima del login)
		if (parts[1] === 'report' && request.method === 'POST') {
			const uid = (await userId(request, env)) || 'anonimo';
			const raw = await request.text();
			if (raw.length > (uid === 'anonimo' ? 200_000 : 4_000_000)) return error(413, 'segnalazione troppo grande');
			let b;
			try { b = JSON.parse(raw); } catch { return error(400, 'non valida'); }
			// al massimo 20 segnalazioni all'ora per account (o indirizzo, senza accesso): niente valanghe
			if (tooManyReports(uid !== 'anonimo' ? uid : request.headers.get('cf-connecting-ip') || 'x')) return error(429, 'troppe segnalazioni');
			const key = `_reports/${Date.now()}_${uid}_${Math.random().toString(36).slice(2, 8)}.json`;
			// riassunto nei metadati: il pannello admin elenca le segnalazioni senza aprirle tutte
			const meta = { k: String(b.kind || '').slice(0, 40), v: String(b.app || b.version || '').slice(0, 30),
				w: String(b.login || b.device || b.pc || '').slice(0, 60), e: String(b.error || b.message || b.text || crashSummary(b.crash)).slice(0, 200) };
			// anche le segnalazioni contano nello spazio: vicino al limite si tengono senza i log lunghi
			let text = JSON.stringify({ ...b, uid, at: new Date().toISOString() });
			const limit = Number(env.TOTAL_LIMIT || 0);
			if (limit && (await totalUsage(env)) + text.length > limit * 0.97) {
				const slim = {};
				for (const [k, v] of Object.entries(b)) slim[k] = typeof v === 'string' && v.length > 4000 ? v.slice(0, 4000) + '\n[…tagliato: spazio del cloud quasi pieno]' : v;
				text = JSON.stringify({ ...slim, uid, at: new Date().toISOString() });
			}
			await env.FILES.put(key, text, { customMetadata: meta });
			await writeUsage(env, '_total', (await totalUsage(env)) + text.length);
			return json({ ok: true });
		}

		// Elenco delle segnalazioni (crash e problemi) per noi: solo con la chiave segreta REPORTS_KEY
		//   GET /v1/reports?since=<ms>   intestazione x-admin: <chiave>
		if (parts[1] === 'reports' && request.method === 'GET') {
			if (!env.REPORTS_KEY || request.headers.get('x-admin') !== env.REPORTS_KEY) return error(403, 'vietato');
			const since = Number(url.searchParams.get('since') || 0);
			const out = [];
			let cursor;
			do {
				const page = await env.FILES.list({ prefix: '_reports/', cursor });
				for (const o of page.objects) {
					const t = Number(o.key.split('/')[1].split('_')[0]);
					if (t < since) continue;
					const body = await env.FILES.get(o.key);
					if (body) out.push({ key: o.key, ...(JSON.parse(await body.text())) });
				}
				cursor = page.truncated ? page.cursor : undefined;
			} while (cursor && out.length < 200);
			return json(out);
		}

		// Il «portinaio» della VPS IRL chiede se una chiave esiste (con la sua chiave segreta IRL_SECRET)
		//   POST /v1/irl/check  { key }  intestazione x-irl: <IRL_SECRET>  ->  { ok }
		if (parts[1] === 'irl' && parts[2] === 'check' && request.method === 'POST') {
			if (!env.IRL_SECRET || request.headers.get('x-irl') !== env.IRL_SECRET) return error(403, 'vietato');
			const b = await request.json().catch(() => null);
			const key = b && typeof b.key === 'string' ? b.key : '';
			if (!/^[a-z0-9]{16,40}$/.test(key)) return json({ ok: false });
			const o = await env.FILES.get(`_irl/${key}`);
			if (!o) return json({ ok: false });
			// dove mandare la diretta quando passa dalla VPS (telefono o OBS -> Twitch/YouTube/Kick)
			if (b.out) {
				const owner = (await o.text()).trim();
				const t = await env.FILES.get(`_secret/${owner}/irlout`);
				return json({ ok: true, out: t ? (await t.text()).trim() : '' });
			}
			return json({ ok: true });
		}

		// Stato della VPS IRL (lo manda il portinaio ogni 30 s): per il pannello admin
		//   POST /v1/irl/status  { at, cpu, mem, rx_kbps, tx_kbps, paths, srt, log_* }  intestazione x-irl
		if (parts[1] === 'irl' && parts[2] === 'status' && request.method === 'POST') {
			if (!env.IRL_SECRET || request.headers.get('x-irl') !== env.IRL_SECRET) return error(403, 'vietato');
			const text = await request.text();
			if (text.length > 200000) return error(413, 'troppo grande');
			let st;
			try { st = JSON.parse(text); } catch (e) { return error(400, 'richiesta non valida'); }
			// storico leggero per i grafici (ultime 2 ore circa, un punto ogni 30 s)
			let hist = [];
			const old = await env.FILES.get('_config/vps-status.json');
			if (old) { try { hist = (await old.json()).history || []; } catch (e) {} }
			hist.push({ at: Date.now(), cpu: st.cpu, mem: st.mem ? st.mem.used_mb : null, rx: st.rx_kbps, tx: st.tx_kbps,
				lives: (st.paths || []).filter((p) => p.ready).length, readers: (st.paths || []).reduce((a, p) => a + (p.readers || 0), 0) });
			if (hist.length > 240) hist = hist.slice(-240);
			st.received = Date.now();
			st.history = hist;
			await env.FILES.put('_config/vps-status.json', JSON.stringify(st), { httpMetadata: { contentType: 'application/json' } });
			return json({ ok: true });
		}

		const me = await userInfo(request, env);
		if (!me) return error(401, 'accesso non valido');
		const uid = me.uid;

		// Cancellazione dell'account, chiesta dall'utente (app o plugin): tutto quello che è suo, subito.
		//   DELETE /v1/account  ->  { ok, deleted: {...} }
		if (parts[1] === 'account' && !parts[2] && request.method === 'DELETE')
			return json(await deleteAccount(env, uid));

		// Pannello admin: solo gli account in ADMIN_UIDS (variabile del Worker)
		if (parts[1] === 'admin')
			return adminRoute(request, env, url, parts, me, { json, error, readSwitches, writeSwitches, readUsage, addUsage,
				addTotal: async (e, d) => writeUsage(e, '_total', (await totalUsage(e)) + d) });

		// Diretta dal telefono iniziata o finita (per il pannello admin: chi è in diretta adesso)
		if (parts[1] === 'live' && request.method === 'POST') {
			const b = await request.json().catch(() => ({}));
			await setLive(env, uid, 'phone', !!b.on);
			return json({ ok: true });
		}

		// Ponte di «Casa» sulla VPS: biglietto valido 10 minuti per quel telefono di quell'account
		//   GET /v1/irl/pipe?dev=<telefono>  ->  { ready, url, ticket }
		if (parts[1] === 'irl' && parts[2] === 'pipe' && request.method === 'GET') {
			const dev = (url.searchParams.get('dev') || '').slice(0, 80);
			if (!dev || dev.includes('|')) return error(400, 'telefono mancante');
			const sw = await readSwitches(env);
			const ready = !!(env.IRL_HOST && env.IRL_SECRET) && !(sw.features && sw.features.vps_pipe === false);
			if (!ready) return json({ ready: false });
			const raw = `${uid}|${dev}|${Math.floor(Date.now() / 1000) + 600}`;
			const b64u = (buf) => btoa(String.fromCharCode(...new Uint8Array(buf))).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
			const k = await crypto.subtle.importKey('raw', new TextEncoder().encode(env.IRL_SECRET), { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
			const sig = await crypto.subtle.sign('HMAC', k, new TextEncoder().encode(raw));
			const ticket = b64u(new TextEncoder().encode(raw)) + '.' + b64u(sig);
			return json({ ready: true, url: `ws://${env.IRL_HOST}:9010/v1/pipe`, ticket });
		}

		// Dove la VPS manda la diretta (passaggio telefono <-> PC senza buchi): indirizzo rtmp(s) con la chiave
		//   POST /v1/irl/out  { url }   (lo salva l'app o il plugin prima di andare in diretta dalla VPS)
		if (parts[1] === 'irl' && parts[2] === 'out' && request.method === 'POST') {
			const b = await request.json().catch(() => null);
			const u = b && typeof b.url === 'string' ? b.url.trim() : '';
			if (!/^rtmps?:\/\/[^\s]{6,500}$/.test(u)) return error(400, 'indirizzo non valido');
			await env.FILES.put(`_secret/${uid}/irlout`, u);
			return json({ ok: true });
		}

		// Live IRL tramite la nostra VPS: chiave segreta dell'account (la stessa per telefono e plugin)
		//   GET /v1/irl  ->  { ready, host, srtla_port, srt_port, key, pass, latency }
		if (parts[1] === 'irl' && !parts[2] && request.method === 'GET') {
			const sk = `_secret/${uid}/irl`;
			let key = '';
			const o = await env.FILES.get(sk);
			if (o) key = (await o.text()).trim();
			if (!/^[a-z0-9]{16,40}$/.test(key)) {
				const bytes = crypto.getRandomValues(new Uint8Array(24));
				key = Array.from(bytes, (x) => 'abcdefghijklmnopqrstuvwxyz0123456789'[x % 36]).join('');
				await env.FILES.put(sk, key);
				await env.FILES.put(`_irl/${key}`, uid);
			}
			const ready = !!(env.IRL_HOST && env.IRL_PASS);
			// la VPS sa passare la diretta tra due PC? (lo dice lei nello stato; prima va aggiornata)
			let pc2 = false;
			if (ready && url.searchParams.get('pc2')) {
				const st = await env.FILES.get('_config/vps-status.json');
				if (st) { try { pc2 = (await st.json()).pc2 === true; } catch (e) {} }
			}
			return json({ ready, pc2, host: env.IRL_HOST || '', srtla_port: 9000, srt_port: 9001, key,
				// ritardo di sicurezza SRT: telefono→VPS su rete mobile (serve margine per rimandare i
				// pacchetti persi) e VPS→OBS sul PC (rete fissa, basta poco). Prima 1,5 s per tratto:
				// in tutto 3 s solo di attesa, più il resto.
				pass: ready ? env.IRL_PASS : '', latency: 800, read_latency: 300 });
		}

		// Rinnovo dei token di Kick (il segreto di Kick resta qui sul server)
		if (parts[1] === 'oauth' && parts[2] === 'kick' && parts[3] === 'token' && request.method === 'POST')
			return kickRefresh(request, env, { error });
		// Collegamento a Google (Drive e YouTube per i VOD): il segreto di Google resta qui sul server
		//   POST /v1/oauth/google/token  { code, verifier, redirect_uri }  oppure  { refresh_token }
		if (parts[1] === 'oauth' && parts[2] === 'google' && parts[3] === 'token' && request.method === 'POST') {
			if (!env.GOOGLE_CLIENT_SECRET) return error(501, 'segreto di Google non configurato sul server');
			const b = await request.json().catch(() => null);
			if (!b) return error(400, 'richiesta non valida');
			const form = new URLSearchParams({ client_id: env.GOOGLE_CLIENT_ID, client_secret: env.GOOGLE_CLIENT_SECRET });
			if (typeof b.refresh_token === 'string') {
				form.set('grant_type', 'refresh_token');
				form.set('refresh_token', b.refresh_token);
			} else {
				form.set('grant_type', 'authorization_code');
				form.set('code', String(b.code || ''));
				form.set('code_verifier', String(b.verifier || ''));
				form.set('redirect_uri', String(b.redirect_uri || ''));
			}
			let r = await fetch('https://oauth2.googleapis.com/token', { method: 'POST', body: form });
			// Token dell'accesso con YouTube: è del client «Applicazione web», non di quello dei VOD
			if (!r.ok && typeof b.refresh_token === 'string' && env.YOUTUBE_CLIENT_ID && env.YOUTUBE_CLIENT_SECRET) {
				form.set('client_id', env.YOUTUBE_CLIENT_ID);
				form.set('client_secret', env.YOUTUBE_CLIENT_SECRET);
				r = await fetch('https://oauth2.googleapis.com/token', { method: 'POST', body: form });
			}
			return new Response(await r.text(), { status: r.status, headers: { 'Content-Type': 'application/json' } });
		}
		// Segnalazione dal plugin: crash di OBS (inviati da soli) o problema scritto dallo streamer
		//   POST /v1/report  { kind, text, log, crash, version, pc, login }
		// Impostazioni private dell'account, uguali su tutti i PC (collegamenti a StreamElements e Streamlabs).
		//   GET/PUT/DELETE /v1/secret/<se|sl|drive>   corpo: { value }
		// Drive collegato all'account (Google Drive o Dropbox) per le scene e i VOD: il token d'accesso lo
		// rinnova il server (il segreto di Google sta qui), così vale su ogni PC e sul telefono.
		//   GET /v1/drive/token  ->  { service, access_token, expires_in }
		if (parts[1] === 'drive' && parts[2] === 'token' && request.method === 'GET') {
			const o = await env.FILES.get(`_secret/${uid}/drive`);
			if (!o) return error(404, 'nessun Drive collegato');
			let link;
			try { link = JSON.parse(await o.text()); } catch { return error(404, 'nessun Drive collegato'); }
			if (!link || !link.refresh) return error(404, 'nessun Drive collegato');
			let r;
			if (link.service === 'gdrive') {
				if (!env.GOOGLE_CLIENT_SECRET) return error(501, 'segreto di Google non configurato sul server');
				r = await fetch('https://oauth2.googleapis.com/token', { method: 'POST', body: new URLSearchParams({
					client_id: env.GOOGLE_CLIENT_ID, client_secret: env.GOOGLE_CLIENT_SECRET,
					grant_type: 'refresh_token', refresh_token: link.refresh }) });
			} else if (link.service === 'dropbox') {
				r = await fetch('https://api.dropboxapi.com/oauth2/token', { method: 'POST', body: new URLSearchParams({
					client_id: DROPBOX_KEY, grant_type: 'refresh_token', refresh_token: link.refresh }) });
			} else return error(404, 'nessun Drive collegato');
			const j = await r.json().catch(() => ({}));
			if (!r.ok || !j.access_token) return error(502, 'il Drive non ha rinnovato l\'accesso: ricollegalo dal plugin');
			return json({ service: link.service, access_token: j.access_token, expires_in: j.expires_in || 3600 });
		}
		if (parts[1] === 'streamlabs' && parts[2] === 'donations' && request.method === 'GET') return streamlabsDonations(env, uid, { json, error });
		if (parts[1] === 'secret' && ['se', 'sl', 'drive'].includes(parts[2])) {
			const key = `_secret/${uid}/${parts[2]}`;
			if (request.method === 'GET') {
				const o = await env.FILES.get(key);
				return json({ value: o ? await o.text() : '' });
			}
			if (request.method === 'PUT') {
				const body = await request.json().catch(() => null);
				if (!body || typeof body.value !== 'string' || body.value.length > 4000) return error(400, 'valore non valido');
				await env.FILES.put(key, body.value);
				return json({ ok: true });
			}
			if (request.method === 'DELETE') {
				await env.FILES.delete(key);
				return json({ ok: true });
			}
		}

		// Misura della velocità di invio (impostazioni consigliate del plugin): legge e butta via
		if (parts[1] === 'speedtest' && request.method === 'POST') {
			let size = 0;
			const reader = request.body ? request.body.getReader() : null;
			if (reader) for (;;) {
				const { done, value } = await reader.read();
				if (done) break;
				size += value.byteLength;
			}
			return json({ size });
		}

		// Rinnovo del permesso Twitch (categoria e titolo) ottenuto insieme all'accesso: l'app Twitch
		// dell'accesso ha un segreto, che sta solo qui (segreto TWITCH_CLIENT_SECRET del Worker).
		if (parts[1] === 'twitch' && parts[2] === 'refresh' && request.method === 'POST') {
			if (!env.TWITCH_CLIENT_SECRET) return error(501, 'segreto Twitch non configurato sul server');
			let body;
			try {
				body = await request.json();
			} catch {
				return error(400, 'richiesta non valida');
			}
			if (!body || typeof body.refresh_token !== 'string' || typeof body.client_id !== 'string')
				return error(400, 'richiesta non valida');
			const form = new URLSearchParams({
				grant_type: 'refresh_token',
				refresh_token: body.refresh_token,
				client_id: body.client_id,
				client_secret: env.TWITCH_CLIENT_SECRET,
			});
			const r = await fetch('https://id.twitch.tv/oauth2/token', {
				method: 'POST',
				headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
				body: form,
			});
			const text = await r.text();
			return new Response(text, { status: r.status, headers: { 'Content-Type': 'application/json' } });
		}

		const kind = parts[1];
		const name = parts[2] || '';
		if ((kind === 'files' || kind === 'uploads') && !NAME_RE.test(name)) return error(400, 'nome non valido');
		const key = `${uid}/${name}`;

		// Elenco dei propri file: serve al plugin per cancellare davvero i file dei salvataggi eliminati
		if (kind === 'list' && request.method === 'GET') {
			const out = [];
			let cursor;
			do {
				const page = await env.FILES.list({ prefix: `${uid}/`, cursor, limit: 1000 });
				for (const o of page.objects) out.push({ name: o.key.slice(uid.length + 1), size: o.size, uploaded: o.uploaded.getTime() });
				cursor = page.truncated ? page.cursor : undefined;
			} while (cursor);
			return json(out);
		}

		// Spazio usato
		if (kind === 'usage' && request.method === 'GET') {
			return json({
				...(await usageInfo(env, uid)),
				total: await totalUsage(env),
				limit: Number(env.TOTAL_LIMIT || 0),
			});
		}

		if (kind === 'files') {
			if (request.method === 'HEAD') {
				const o = await env.FILES.head(key);
				if (!o) return new Response(null, { status: 404 });
				return new Response(null, { headers: { 'content-length': String(o.size), etag: o.httpEtag } });
			}
			if (request.method === 'GET') {
				const range = request.headers.get('range');
				const o = await env.FILES.get(key, range ? { range: request.headers } : undefined);
				if (!o) return error(404, 'file non trovato');
				const headers = new Headers();
				o.writeHttpMetadata(headers);
				headers.set('etag', o.httpEtag);
				if (o.range && range) {
					const start = o.range.offset ?? 0;
					const len = o.range.length ?? o.size - start;
					headers.set('content-range', `bytes ${start}-${start + len - 1}/${o.size}`);
					return new Response(o.body, { status: 206, headers });
				}
				headers.set('content-length', String(o.size));
				return new Response(o.body, { headers });
			}
			if (request.method === 'PUT') {
				const size = Number(request.headers.get('content-length') || 0);
				if (!size) return error(411, 'manca la misura del file');
				if (size > SIMPLE_MAX) return error(413, 'file troppo grande: caricalo a parti');
				const full = await checkSpace(env, size, uid);
				if (full) return full;
				const old = await env.FILES.head(key);
				await env.FILES.put(key, request.body);
				await addUsage(env, uid, size - (old ? old.size : 0));
				return json({ ok: true, size, ...(await usageInfo(env, uid)) });
			}
			if (request.method === 'DELETE') {
				const old = await env.FILES.head(key);
				await env.FILES.delete(key);
				if (old) await addUsage(env, uid, -old.size);
				return json({ ok: true });
			}
		}

		// Caricamento a parti per i file grandi:
		//   POST   /v1/uploads/<nome>            (X-File-Size)      -> { uploadId }
		//   PUT    /v1/uploads/<nome>/<id>/<n>                       -> { etag }
		//   POST   /v1/uploads/<nome>/<id>/complete  { parts: [...] } -> { ok }
		//   DELETE /v1/uploads/<nome>/<id>
		if (kind === 'uploads') {
			const uploadId = parts[3];
			if (request.method === 'POST' && !uploadId) {
				const size = Number(request.headers.get('x-file-size') || 0);
				if (!size) return error(411, 'manca la misura del file');
				const full = await checkSpace(env, size, uid);
				if (full) return full;
				const mp = await env.FILES.createMultipartUpload(key);
				return json({ uploadId: mp.uploadId });
			}
			if (!uploadId) return error(400, 'caricamento non indicato');
			const mp = env.FILES.resumeMultipartUpload(key, uploadId);
			if (request.method === 'PUT' && parts[4]) {
				const n = Number(parts[4]);
				if (!Number.isInteger(n) || n < 1 || n > 10000) return error(400, 'parte non valida');
				const part = await mp.uploadPart(n, request.body);
				return json({ partNumber: part.partNumber, etag: part.etag });
			}
			if (request.method === 'POST' && parts[4] === 'complete') {
				const body = await request.json();
				const old = await env.FILES.head(key);
				await mp.complete(body.parts || []);
				const now = await env.FILES.head(key);
				const delta = (now ? now.size : 0) - (old ? old.size : 0);
				// controllo anche alla fine: più caricamenti insieme (o una misura dichiarata sbagliata)
				// non devono poter superare i limiti
				const over = delta > 0 ? await checkSpace(env, delta, uid) : null;
				if (over) {
					await env.FILES.delete(key);
					if (old) await addUsage(env, uid, -old.size);
					return over;
				}
				await addUsage(env, uid, delta);
				return json({ ok: true, ...(await usageInfo(env, uid)) });
			}
			if (request.method === 'DELETE') {
				await mp.abort();
				return json({ ok: true });
			}
		}

		return error(405, 'operazione non permessa');
	},
};

// ------------------------------------------------------------------------------------------------
// Regia dal telefono: OBS (plugin) e telefoni si collegano in WebSocket a una "stanza" per ogni
// proprietario (Durable Object). OBS manda lo stato, i telefoni mandano comandi; la stanza
// controlla i permessi di ogni regista prima di passare un comando a OBS.

const ALL_PERMS = { scenes: true, audio: true, sources: true, stream: true, pause: true, intercom: true, record: true, chat: true, chatmod: true, preview: true };

// Permessi nuovi (pausa e muto, interfono): chi aveva già «Diretta» li riceve finché il proprietario non li cambia
function fullPerms(p) {
	const o = { ...(p || {}) };
	if (o.pause === undefined) o.pause = !!o.stream;
	if (o.intercom === undefined) o.intercom = !!o.stream;
	return o;
}

// Quale permesso serve per ogni comando
const CMD_PERM = {
	scene: 'scenes',
	transition: 'scenes',
	mute: 'audio',
	volume: 'audio',
	item: 'sources',
	props: 'sources',
	setprop: 'sources',
	stream: 'stream',
	handoff_to_pc: 'stream',
	handoff_to_phone: 'stream',
	record: 'record',
	channel_get: 'stream',
	channel_set: 'stream',
	chat_send: 'chat',
	chat_mod: 'chatmod',
	timer: 'stream',
	assistant_ask: 'stream',
	emergency: 'pause',
	mic_main: 'pause',
	ic_output: 'intercom',
	move: 'sources',
	lock: 'sources',
	scale: 'sources',
	center: 'sources',
	backup_cam: 'sources',
	obs_action: 'stream',
	precheck: 'stream',
	music_toggle: 'audio',
	music_next: 'audio',
	music_prev: 'audio',
	music_volume: 'audio',
	music_select: 'audio',
};

// Comando a OBS con una semplice richiesta (per il passaggio telefono ↔ PC): risponde quando OBS ha eseguito.
async function regiaCmd(request, env, url) {
	if (request.method !== 'POST') return error(405, 'serve POST');
	const owner = url.searchParams.get('owner') || '';
	if (!/^[0-9a-f-]{36}$/.test(owner)) return error(400, 'proprietario non valido');
	const uid = await userId(request, env);
	if (!uid) return error(401, 'accesso non valido');
	if (uid !== owner) return error(403, 'solo il proprietario');
	const body = await request.text();
	const id = env.REGIA.idFromName(owner);
	return env.REGIA.get(id).fetch(new Request(request.url, { method: 'POST', headers: { 'x-pb-http': '1', 'x-pb-user': uid }, body }));
}

// Stato veloce per la Home dell'app: PC collegati, OBS acceso, diretta e registrazione
//   GET /v1/regia/status?owner=<id>   (solo il proprietario)
// Il proprietario ha cambiato o tolto i permessi di un regista: la stanza li rilegge subito
//   POST /v1/regia/perms?owner=<id>   (dal plugin o dall'app, solo il proprietario)
async function regiaPerms(request, env, url) {
	const owner = url.searchParams.get('owner') || '';
	if (!/^[0-9a-f-]{36}$/.test(owner)) return error(400, 'proprietario non valido');
	const uid = await userId(request, env);
	if (!uid) return error(401, 'accesso non valido');
	if (uid !== owner) return error(403, 'solo il proprietario');
	const id = env.REGIA.idFromName(owner);
	return env.REGIA.get(id).fetch(new Request(request.url, { method: 'POST', headers: { 'x-pb-refresh': '1' } }));
}

async function regiaStatus(request, env, url) {
	const owner = url.searchParams.get('owner') || '';
	if (!/^[0-9a-f-]{36}$/.test(owner)) return error(400, 'proprietario non valido');
	const uid = await userId(request, env);
	if (!uid) return error(401, 'accesso non valido');
	if (uid !== owner) return error(403, 'solo il proprietario');
	const id = env.REGIA.idFromName(owner);
	return env.REGIA.get(id).fetch(new Request(request.url, { method: 'GET', headers: { 'x-pb-status': '1' } }));
}

async function regiaConnect(request, env, url) {
	if (request.headers.get('upgrade') !== 'websocket') return error(426, 'serve WebSocket');
	const owner = url.searchParams.get('owner') || '';
	const r0 = url.searchParams.get('role');
	// ic = dispositivo che ascolta solo l'interfono (es. telefono in Diretta): non conta come chi guarda la regia
	const role = r0 === 'obs' ? 'obs' : r0 === 'ic' ? 'ic' : 'phone';
	if (!/^[0-9a-f-]{36}$/.test(owner)) return error(400, 'proprietario non valido');

	const auth = request.headers.get('authorization') || (wsToken(request) ? `Bearer ${wsToken(request)}` : '');
	const me = await userInfo(request, env);
	if (!me) return error(401, 'accesso non valido');
	const uid = me.uid;

	let perms = null;
	let member = '';
	if (uid === owner) {
		perms = ALL_PERMS;
	} else if (role === 'phone' || role === 'ic') {
		// Il regista legge la sua riga (le regole del database gliela mostrano solo se è il suo nome)
		const res = await fetch(
			`${env.SUPABASE_URL}/rest/v1/regia_access?select=perms,member_login&owner_id=eq.${owner}&limit=1`,
			{ headers: { apikey: env.SUPABASE_KEY, authorization: auth } },
		);
		const rows = res.ok ? await res.json() : [];
		if (!rows.length) return error(403, 'non sei regista di questo canale');
		member = String(rows[0].member_login || '').toLowerCase();
		// il nome deve essere quello vero dell'account, e della stessa piattaforma del proprietario
		if (!me.login) return error(403, "esci dall'account e rientra una volta: serve per confermare il tuo nome");
		if (me.login !== member) return error(403, 'non sei regista di questo canale');
		const ownerPlatform = await platformOf(env, owner);
		if (ownerPlatform && ownerPlatform !== me.platform) return error(403, `per questa regia entra con ${ownerPlatform}`);
		perms = fullPerms(rows[0].perms);
	}
	if (!perms) return error(403, 'solo il proprietario collega OBS');

	const id = env.REGIA.idFromName(owner);
	const headers = new Headers(request.headers);
	// intestazioni interne: mai quelle mandate da fuori (nessuno può fingersi un comando interno)
	for (const k of [...headers.keys()]) if (k.startsWith('x-pb-')) headers.delete(k);
	headers.set('x-pb-role', role);
	headers.set('x-pb-pc', (new URL(request.url).searchParams.get('pc') || 'PC').slice(0, 60));
	headers.set('x-pb-perms', JSON.stringify(perms));
	headers.set('x-pb-user', uid);
	headers.set('x-pb-member', member);
	headers.set('x-pb-owner', uid === owner ? '1' : '');
	headers.set('x-pb-room', owner);
	headers.set('x-pb-dev', (url.searchParams.get('dev') || '').slice(0, 60));
	headers.set('x-pb-kind', (url.searchParams.get('kind') || role).slice(0, 20));
	return env.REGIA.get(id).fetch(new Request(request.url, { headers }));
}

// Ponte via internet fra il telefono («Invia al PC») e OBS, quando non sono sulla stessa rete
// (es. telefono col 5G). Passa solo byte già cifrati dal telefono: il ponte non può leggerli.
//   GET /v1/pipe?role=phone|pc&dev=<id del telefono>   (WebSocket, stesso account)
async function pipeConnect(request, env, url) {
	if (request.headers.get('upgrade') !== 'websocket') return error(426, 'serve WebSocket');
	const uid = await userId(request, env);
	if (!uid) return error(401, 'accesso non valido');
	const dev = (url.searchParams.get('dev') || '').slice(0, 80);
	if (!dev) return error(400, 'telefono mancante');
	const role = url.searchParams.get('role') === 'pc' ? 'pc' : 'phone';
	const id = env.PIPE.idFromName(`${uid}:${dev}`);
	const headers = new Headers(request.headers);
	// intestazioni interne: mai quelle mandate da fuori (nessuno può fingersi un comando interno)
	for (const k of [...headers.keys()]) if (k.startsWith('x-pb-')) headers.delete(k);
	headers.set('x-pb-role', role);
	headers.set('x-pb-user', uid);
	return env.PIPE.get(id).fetch(new Request(request.url, { headers }));
}

export class PhonePipe {
	constructor(ctx, env) {
		this.ctx = ctx;
		this.env = env;
		this.session = null; // { uid, start, bytes, msgs } mentre il video passa dal ponte
	}

	// Consumo del ponte: una riga per collegamento (ore, dati, messaggi), letta con /v1/admin/relay
	async saveSession() {
		const s = this.session;
		this.session = null;
		if (!s || !this.env || !this.env.FILES) return;
		const seconds = Math.round((Date.now() - s.start) / 1000);
		if (seconds < 5 && !s.bytes) return;
		const day = new Date(s.start).toISOString().slice(0, 10);
		const key = `_stats/relay/${day}/${s.start}_${Math.random().toString(36).slice(2, 8)}.json`;
		try {
			await this.env.FILES.put(key, JSON.stringify({ uid: s.uid, start: s.start, seconds, bytes: s.bytes, msgs: s.msgs }),
				{ customMetadata: statMeta(s.uid, seconds, s.bytes, s.msgs) });
		} catch (e) {}
	}

	async fetch(request) {
		const role = request.headers.get('x-pb-role') === 'pc' ? 'pc' : 'phone';
		const pair = new WebSocketPair();
		const [client, server] = Object.values(pair);
		// un solo telefono e un solo PC alla volta: il nuovo prende il posto del vecchio
		for (const old of this.ctx.getWebSockets(role)) {
			try { old.close(1000, 'sostituito'); } catch {}
		}
		if (role === 'phone') {
			// il PC che aspettava il vecchio collegamento si ricollega da capo
			for (const pc of this.ctx.getWebSockets('pc')) {
				try { pc.close(1000, 'telefono ricollegato'); } catch {}
			}
		}
		this.ctx.acceptWebSocket(server, [role]);
		if (role === 'pc') {
			// comincia un collegamento del ponte (si conta finché il PC resta collegato)
			await this.saveSession();
			this.session = { uid: request.headers.get('x-pb-user') || '', start: Date.now(), bytes: 0, msgs: 0 };
			// il telefono comincia il saluto cifrato, come quando OBS lo chiama sulla rete di casa
			for (const ph of this.ctx.getWebSockets('phone')) {
				try { ph.send('start'); } catch {}
			}
			if (!this.ctx.getWebSockets('phone').length) {
				try { server.close(1011, 'il telefono non è collegato al ponte'); } catch {}
			}
		}
		return new Response(null, { status: 101, webSocket: client });
	}

	webSocketMessage(ws, message) {
		if (typeof message === 'string') return; // messaggi di servizio
		const role = this.ctx.getTags(ws)[0];
		const other = role === 'pc' ? 'phone' : 'pc';
		if (this.session) {
			this.session.msgs++;
			this.session.bytes += message.byteLength || 0;
		}
		for (const o of this.ctx.getWebSockets(other)) {
			try { o.send(message); } catch {}
		}
	}

	async webSocketClose(ws) {
		const role = this.ctx.getTags(ws)[0];
		await this.saveSession();
		if (role === 'pc') {
			for (const ph of this.ctx.getWebSockets('phone')) {
				try { ph.send('end'); } catch {}
			}
		} else {
			for (const pc of this.ctx.getWebSockets('pc')) {
				try { pc.close(1000, 'telefono scollegato'); } catch {}
			}
		}
	}

	webSocketError(ws) {
		this.webSocketClose(ws);
	}
}

export class RegiaRoom {
	constructor(ctx, env) {
		this.ctx = ctx;
		this.env = env;
		this.state = null; // ultimo stato di OBS (in memoria; se manca lo si richiede a OBS)
		this.active = undefined; // PC attivo, tenuto anche in memoria (meno letture = meno CPU)
		// I «ping» dei client ricevono risposta senza svegliare la stanza (che così dorme e non si paga)
		try {
			ctx.setWebSocketAutoResponse(new WebSocketRequestResponsePair('{"t":"ping"}', '{"t":"pong"}'));
		} catch (e) {}
	}

	// Per il pannello admin: segna chi è in diretta da OBS (scrive solo quando cambia)
	trackLive(on, info) {
		if (on === this.liveOn) return;
		this.liveOn = on;
		this.ctx.waitUntil((async () => {
			const was = !!(await this.ctx.storage.get('live'));
			if (was === on) return;
			await this.ctx.storage.put('live', on);
			await setLive(this.env, info.room, 'obs', on, { pc: String(info.pc || '').slice(0, 60) });
		})().catch(() => {}));
	}

	// Consumo della regia: una riga per collegamento (ore e messaggi), letta con /v1/admin/relay?kind=regia
	async saveStat(info) {
		if (!info.start) return;
		const seconds = Math.round((Date.now() - info.start) / 1000);
		if (seconds < 5) return;
		const day = new Date(info.start).toISOString().slice(0, 10);
		const key = `_stats/regia/${day}/${info.start}_${Math.random().toString(36).slice(2, 8)}.json`;
		try {
			await this.env.FILES.put(key, JSON.stringify({ uid: info.room || '', who: info.role, start: info.start, seconds, bytes: 0, msgs: info.msgs || 0 }),
				{ customMetadata: statMeta(info.room || '', seconds, 0, info.msgs || 0) });
		} catch (e) {}
	}

	// --- Interfono: voce del regista (PCM 16 kHz mono, a pezzi di 100 ms) al dispositivo scelto ---------
	// Parla chi ha il permesso «Interfono» (o il proprietario); ascolta solo chi ha detto di poterlo fare
	// in privato (cuffie collegate, uscita non catturata da OBS): lo decide il dispositivo stesso.
	devices() {
		return this.ctx.getWebSockets().map((w) => {
			const a = w.deserializeAttachment() || {};
			return { id: a.id, label: a.label, kind: a.kind, canHear: !!a.canHear, why: a.why || '' };
		}).filter((d) => d.id);
	}

	sendDevices() {
		const list = this.devices();
		for (const w of this.ctx.getWebSockets()) {
			const me = (w.deserializeAttachment() || {}).id;
			try { w.send(JSON.stringify({ t: 'ic_devices', list, me })); } catch (e) {}
		}
	}

	intercom(ws, info, msg) {
		if (msg.t === 'ic_devices') {
			ws.send(JSON.stringify({ t: 'ic_devices', list: this.devices(), me: info.id }));
			return;
		}
		if (msg.t === 'ic_ready') {
			info.canHear = !!msg.canHear;
			info.why = String(msg.why || '').slice(0, 120);
			ws.serializeAttachment(info);
			this.sendDevices();
			return;
		}
		// msg.t === 'ic'
		const allowed = info.role === 'obs' || info.owner || (info.perms || {}).intercom;
		if (!allowed) {
			ws.send(JSON.stringify({ t: 'result', ok: false, error: 'permesso mancante: interfono', id: msg.id }));
			return;
		}
		const pcm = typeof msg.pcm === 'string' ? msg.pcm : '';
		if (pcm.length > 16000) return; // al massimo un pezzo da 100 ms
		const out = JSON.stringify({ t: 'ic', from: info.label, fromId: info.id, seq: msg.seq | 0, pcm, end: !!msg.end });
		for (const w of this.ctx.getWebSockets()) {
			if (w === ws) continue;
			const a = w.deserializeAttachment() || {};
			if (!a.canHear) continue;
			if (msg.to !== 'all' && a.id !== msg.to) continue;
			try { w.send(out); } catch (e) {}
		}
	}

	// Il proprietario ha cambiato i permessi: si rileggono subito per chi è collegato (revoca immediata)
	async refreshPerms() {
		const phones = [...this.ctx.getWebSockets('phone'), ...this.ctx.getWebSockets('ic')].filter((w) => !(w.deserializeAttachment() || {}).owner);
		if (!phones.length) return;
		const room = (phones[0].deserializeAttachment() || {}).room;
		if (!room || !this.env.SUPABASE_SECRET_KEY) return;
		let rows = [];
		try {
			const res = await fetch(`${this.env.SUPABASE_URL}/rest/v1/regia_access?select=member_login,perms&owner_id=eq.${room}`, {
				headers: { apikey: this.env.SUPABASE_SECRET_KEY, authorization: `Bearer ${this.env.SUPABASE_SECRET_KEY}` },
			});
			if (!res.ok) return;
			rows = await res.json();
		} catch (e) {
			return;
		}
		const byLogin = new Map(rows.map((r) => [String(r.member_login || '').toLowerCase(), fullPerms(r.perms)]));
		for (const ws of phones) {
			const a = ws.deserializeAttachment() || {};
			const p = byLogin.get(a.member || '');
			if (!p) {
				try { ws.close(4003, 'permessi revocati'); } catch (e) {}
				continue;
			}
			a.perms = p;
			ws.serializeAttachment(a);
			try { ws.send(JSON.stringify({ t: 'hello', perms: p, obs: this.ctx.getWebSockets('obs').length > 0 })); } catch (e) {}
		}
	}

	async getActive() {
		if (this.active === undefined) this.active = (await this.ctx.storage.get('active')) || null;
		return this.active;
	}

	async setActive(pc) {
		this.active = pc;
		await this.ctx.storage.put('active', pc);
	}

	// quanti telefoni guardano: OBS manda lo stato solo se c'è qualcuno
	sendViewers(closing) {
		const n = this.ctx.getWebSockets('phone').filter((w) => w !== closing).length;
		const text = JSON.stringify({ t: 'viewers', n });
		for (const ws of this.ctx.getWebSockets('obs')) {
			try { ws.send(text); } catch (e) {}
		}
	}

	async fetch(request) {
		if (request.headers.get('x-pb-wipe') === '1') {
			for (const ws of this.ctx.getWebSockets()) {
				try { ws.close(4003, 'account eliminato'); } catch (e) {}
			}
			await this.ctx.storage.deleteAll();
			this.state = null;
			return json({ ok: true });
		}
		if (request.headers.get('x-pb-http') === '1') return this.httpCmd(request);
		if (request.headers.get('x-pb-refresh') === '1') {
			await this.refreshPerms();
			return json({ ok: true });
		}
		if (request.headers.get('x-pb-status') === '1') {
			const obs = this.ctx.getWebSockets('obs');
			let st = {};
			try { st = this.state ? JSON.parse(this.state) : {}; } catch (e) {}
			const pcs = obs.map((ws) => (ws.deserializeAttachment() || {}).pc || 'PC');
			return json({
				obs: obs.length > 0,
				pcs,
				active: (await this.getActive()) || '',
				streaming: obs.length > 0 && !!st.streaming,
				recording: obs.length > 0 && !!st.recording,
			});
		}
		const role = request.headers.get('x-pb-role');
		const perms = JSON.parse(request.headers.get('x-pb-perms') || '{}');
		const user = request.headers.get('x-pb-user') || '';
		const pair = new WebSocketPair();
		const [client, server] = Object.values(pair);
		const pc = request.headers.get('x-pb-pc') || 'PC';
		this.ctx.acceptWebSocket(server, [role]);
		server.serializeAttachment({
			role, perms, user, pc,
			member: request.headers.get('x-pb-member') || '',
			owner: request.headers.get('x-pb-owner') === '1',
			room: request.headers.get('x-pb-room') || '',
			start: Date.now(),
			msgs: 0,
			id: crypto.randomUUID().slice(0, 8),
			label: request.headers.get('x-pb-dev') || (role === 'obs' ? pc : 'Regista'),
			kind: request.headers.get('x-pb-kind') || role,
			canHear: false,
			why: '',
		});

		if (role === 'obs') {
			// Più PC sullo stesso account (es. iFoderi da città diverse). Se lo stesso PC si ricollega,
			// il collegamento nuovo sostituisce il vecchio. I telefoni parlano col PC «attivo».
			for (const ws of this.ctx.getWebSockets('obs')) {
				if (ws === server) continue;
				const a = ws.deserializeAttachment() || {};
				if (a.pc === pc) ws.close(4000, 'sostituito');
			}
			if (!(await this.getActive())) await this.setActive(pc);
			this.broadcast({ t: 'obs', online: true });
			await this.sendPcs();
			this.sendViewers();
		} else if (role === 'ic') {
			server.send(JSON.stringify({ t: 'hello', perms, obs: this.ctx.getWebSockets('obs').length > 0 }));
		} else {
			const online = this.ctx.getWebSockets('obs').length > 0;
			server.send(JSON.stringify({ t: 'hello', perms, obs: online }));
			const layouts = await this.ctx.storage.get('layouts');
			if (layouts) server.send(JSON.stringify({ t: 'layouts', data: layouts }));
			// Lo stato in memoria subito (se c'è), poi comunque uno fresco da OBS
			if (this.state) server.send(this.state);
			if (this.musicArt) server.send(this.musicArt);
			this.sendViewers();
			this.toObs({ t: 'need_state' });
		}
		this.sendDevices();
		const proto = (request.headers.get('sec-websocket-protocol') || '').split(',')[0].trim();
		return new Response(null, { status: 101, webSocket: client, headers: proto === 'pb' ? { 'sec-websocket-protocol': 'pb' } : {} });
	}

	async httpCmd(request) {
		let msg;
		try {
			msg = JSON.parse(await request.text());
		} catch (e) {
			return json({ ok: false, error: 'richiesta non valida' }, 400);
		}
		if (this.ctx.getWebSockets('obs').length === 0) return json({ ok: false, error: 'OBS non è collegato' });
		const id = 'http-' + crypto.randomUUID();
		this.pending = this.pending || new Map();
		const result = new Promise((resolve) => {
			this.pending.set(id, resolve);
			setTimeout(() => {
				if (this.pending.delete(id)) resolve({ ok: false, error: 'OBS non ha risposto' });
			}, 20000);
		});
		this.toObs({ t: 'cmd', cmd: String(msg.cmd || ''), id, by: request.headers.get('x-pb-user') || '' });
		return json(await result);
	}

	broadcast(obj) {
		const text = typeof obj === 'string' ? obj : JSON.stringify(obj);
		for (const ws of this.ctx.getWebSockets('phone')) {
			try {
				ws.send(text);
			} catch (e) {}
		}
	}

	// Comandi dai telefoni: solo al PC attivo (quello in diretta), oppure all'unico collegato
	async isTarget(ws) {
		const all = this.ctx.getWebSockets('obs');
		if (all.length <= 1) return true;
		const active = await this.getActive();
		const pc = (ws.deserializeAttachment() || {}).pc;
		if (all.some((w) => (w.deserializeAttachment() || {}).pc === active)) return pc === active;
		return ws === all[all.length - 1];
	}

	async toObs(obj) {
		const text = JSON.stringify(obj);
		const all = this.ctx.getWebSockets('obs');
		const active = await this.getActive();
		let targets = all.filter((w) => (w.deserializeAttachment() || {}).pc === active);
		if (!targets.length) targets = all.slice(-1);
		for (const ws of targets) {
			try {
				ws.send(text);
			} catch (e) {}
		}
	}

	// Elenco dei PC collegati, mandato a tutti gli OBS (per la finestra «Passaggio»)
	async sendPcs() {
		const all = this.ctx.getWebSockets('obs');
		const list = [...new Set(all.map((w) => (w.deserializeAttachment() || {}).pc))];
		const active = await this.getActive();
		const text = JSON.stringify({ t: 'pcs', list, active });
		for (const ws of all) {
			try {
				ws.send(text);
			} catch (e) {}
		}
	}

	async webSocketMessage(ws, message) {
		const info = ws.deserializeAttachment() || {};
		info.msgs = (info.msgs || 0) + 1;
		ws.serializeAttachment(info);
		// anteprima di OBS (immagini binarie): passa ai telefoni senza essere letta
		if (typeof message !== 'string') {
			if (info.role === 'obs' && message.byteLength < 512 * 1024 && (await this.isTarget(ws))) {
				for (const p of this.ctx.getWebSockets('phone')) {
					// l'anteprima va solo a chi ha il permesso «Anteprima» (e al proprietario)
					const a = p.deserializeAttachment() || {};
					if (!a.owner && !(a.perms || {}).preview) continue;
					try { p.send(message); } catch (e) {}
				}
			}
			return;
		}
		if (message.length > 512 * 1024) return;
		// stato di OBS (grande e frequente): riconosciuto dall'inizio, senza leggerlo tutto
		if (info.role === 'obs' && message.startsWith('{"t":"state"')) {
			if (!(await this.isTarget(ws))) return;
			this.state = message;
			this.trackLive(message.includes('"streaming":true'), info);
			this.broadcast(message);
			return;
		}
		let msg;
		try {
			msg = JSON.parse(message);
		} catch (e) {
			return;
		}
		if (msg.t === 'ic_ready' || msg.t === 'ic' || msg.t === 'ic_devices') return this.intercom(ws, info, msg);
		if (info.role === 'obs') {
			// Passaggio della diretta al telefono: il PC chiede a un telefono con l'app aperta di partire
			// (il telefono va in onda e poi chiude OBS da solo, come con «Prendi dal PC»)
			if (msg.t === 'take_live' && typeof msg.to === 'string') {
				const phone = this.ctx.getWebSockets('ic').find((w) => {
					const a = w.deserializeAttachment() || {};
					return a.kind === 'pronto' && a.id === msg.to;
				});
				if (!phone) {
					ws.send(JSON.stringify({ t: 'take_live_result', ok: false, error: "il telefono non ha l'app aperta" }));
					return;
				}
				phone.send(JSON.stringify({ t: 'take_live', from: info.pc }));
				ws.send(JSON.stringify({ t: 'take_live_result', ok: true }));
				return;
			}
			// Passaggio della diretta a un altro PC dello stesso account
			if (msg.t === 'handoff_pc' && typeof msg.to === 'string') {
				const target = this.ctx.getWebSockets('obs').find((w) => (w.deserializeAttachment() || {}).pc === msg.to);
				if (!target) {
					ws.send(JSON.stringify({ t: 'handoff_pc_result', ok: false, error: 'PC non collegato' }));
					return;
				}
				// Passando dal nostro server: l'altro PC va in onda mentre questo trasmette ancora, e avvisa quando
				// è pronto (handoff_pc_done). Solo allora questo PC si stacca: la live non si interrompe.
				if (msg.via === 'vps') {
					const slot = msg.slot === 'pcb' ? 'pcb' : 'pc';
					target.send(JSON.stringify({ t: 'cmd', cmd: 'pc_take_vps', id: 'pc-' + crypto.randomUUID(), by: info.pc, slot }));
					return;
				}
				await this.setActive(msg.to);
				target.send(JSON.stringify({ t: 'cmd', cmd: 'handoff_to_pc', id: 'pc-' + crypto.randomUUID(), by: info.pc }));
				ws.send(JSON.stringify({ t: 'handoff_pc_result', ok: true }));
				await this.sendPcs();
				return;
			}
			if (msg.t === 'handoff_pc_done' && typeof msg.to === 'string') {
				if (msg.ok) {
					await this.setActive(info.pc);
					await this.sendPcs();
				}
				const text = JSON.stringify({ t: 'handoff_pc_result', ok: !!msg.ok, done: true, error: msg.error || null, pc: info.pc });
				for (const w of this.ctx.getWebSockets('obs'))
					if ((w.deserializeAttachment() || {}).pc === msg.to) try { w.send(text); } catch (e) {}
				return;
			}
			if (msg.t === 'perms_changed') {
				await this.refreshPerms();
				return;
			}
			if (msg.t === 'active') {
				await this.setActive(info.pc); // chi va in diretta diventa il PC attivo
				await this.sendPcs();
				return;
			}
			if (msg.t === 'pcs') {
				await this.sendPcs();
				return;
			}
			// con più PC collegati, ai telefoni arriva solo quello che manda il PC che riceve i comandi
			// (prima gli stati si mescolavano: interruttori di un PC e comandi mandati all'altro)
			if (msg.t === 'state' || msg.t === 'thumb' || msg.t === 'props' || msg.t === 'event') {
				if (!(await this.isTarget(ws))) return;
			}
			if (msg.t === 'state') this.state = message;
			if (msg.t === 'music_art') {
				if (!(await this.isTarget(ws))) return;
				this.musicArt = message; // copertina del brano: anche ai telefoni che arrivano dopo
				this.broadcast(message);
				return;
			}
			if (msg.t === 'result' && this.pending && this.pending.has(msg.id)) {
				const done = this.pending.get(msg.id);
				this.pending.delete(msg.id);
				done({ ok: !!msg.ok, error: msg.error || null });
			}
			if (msg.t === 'state' || msg.t === 'event' || msg.t === 'result' || msg.t === 'props' || msg.t === 'thumb') this.broadcast(message);
			return;
		}
		// Telefono «pronto» (app aperta): comandi del passaggio della diretta sul collegamento già aperto,
		// senza una richiesta nuova (mentre il telefono trasmette, una richiesta nuova può non passare in tempo)
		if (info.role === 'ic' && info.kind === 'pronto' && msg.t === 'cmd') {
			const allowed = ['handoff_to_phone', 'handoff_to_pc', 'handoff_to_pc_vps'];
			const reply = (r) => ws.send(JSON.stringify({ t: 'result', id: msg.id, ok: !!r.ok, error: r.error || null }));
			if (!info.owner || !allowed.includes(msg.cmd)) return reply({ ok: false, error: 'comando non permesso' });
			if (this.ctx.getWebSockets('obs').length === 0) return reply({ ok: false, error: 'OBS non è collegato' });
			const id = 'ws-' + crypto.randomUUID();
			this.pending = this.pending || new Map();
			const result = new Promise((resolve) => {
				this.pending.set(id, resolve);
				setTimeout(() => {
					if (this.pending.delete(id)) resolve({ ok: false, error: 'OBS non ha risposto' });
				}, 20000);
			});
			await this.toObs({ t: 'cmd', cmd: msg.cmd, id, by: info.user });
			reply(await result);
			return;
		}
		// telefono
		// Disposizione della regia (ordine, scene e fonti nascoste, colori, grandezza), una per raccolta
		// di scene di OBS e uguale per tutti i registi: la cambia il proprietario o chi può cambiare scena.
		if (msg.t === 'layout_set') {
			if (!info.owner && !(info.perms || {}).scenes) return;
			const coll = String(msg.collection || '').slice(0, 120);
			const text = JSON.stringify(msg.layout || {});
			if (!coll || text.length > 20000) return;
			const all = (await this.ctx.storage.get('layouts')) || {};
			all[coll] = msg.layout;
			await this.ctx.storage.put('layouts', all);
			this.broadcast({ t: 'layouts', data: all });
			return;
		}
		if (msg.t === 'perms_changed' && info.owner) {
			await this.refreshPerms();
			return;
		}
		if (msg.t === 'ping') {
			ws.send(JSON.stringify({ t: 'pong' }));
			return;
		}
		// anteprima di OBS: il telefono la chiede finché la guarda
		if (msg.t === 'preview') {
			if (!info.owner && !(info.perms || {}).preview) return;
			const w = Math.max(0, Math.min(1920, Number(msg.w) || 0));
			this.toObs(w ? { t: 'preview', w } : { t: 'preview' });
			return;
		}
		if (msg.t === 'need_state') {
			if (this.state) ws.send(this.state);
			this.toObs({ t: 'need_state' });
			return;
		}
		if (msg.t === 'cmd') {
			const need = CMD_PERM[msg.cmd];
			if (!need || !info.perms[need]) {
				ws.send(JSON.stringify({ t: 'result', ok: false, error: 'permesso mancante', id: msg.id }));
				return;
			}
			if (this.ctx.getWebSockets('obs').length === 0) {
				ws.send(JSON.stringify({ t: 'result', ok: false, error: 'OBS non è collegato', id: msg.id }));
				return;
			}
			this.toObs({ ...msg, by: info.user });
		}
	}

	async webSocketClose(ws) {
		const info = ws.deserializeAttachment() || {};
		if (info.start) {
			const done = { ...info };
			info.start = 0; // una sola riga anche se arriva sia l'errore sia la chiusura
			try { ws.serializeAttachment(info); } catch (e) {}
			this.ctx.waitUntil(this.saveStat(done));
		}
		if (info.role === 'phone') this.sendViewers(ws);
		if (info.id) {
			const text = JSON.stringify({ t: 'ic_devices', list: this.devices().filter((d) => d.id !== info.id) });
			for (const w of this.ctx.getWebSockets()) {
				if (w === ws) continue;
				try { w.send(text); } catch (e) {}
			}
		}
		if (info.role === 'obs' && this.ctx.getWebSockets('obs').filter((w) => w !== ws).length === 0) {
			this.trackLive(false, info);
			this.state = null;
			this.broadcast({ t: 'obs', online: false });
		}
		if (info.role === 'obs') await this.sendPcs();
	}

	async webSocketError(ws) {
		await this.webSocketClose(ws);
	}
}

// Pagina del lampo e bip (sincronia di webcam e microfono in OBS): il bip si programma con WebAudio e il
// lampo segue l'audio che esce davvero dall'altoparlante (getOutputTimestamp), così sono nello stesso istante.
const SYNC_HTML = `<!DOCTYPE html><html lang="it"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
<title>Lampo e bip · Prime Broadcaster</title>
<style>
html,body{margin:0;height:100%;background:#000;color:#e6e7ee;font-family:system-ui,sans-serif;overflow:hidden}
#f{position:fixed;inset:0;background:#000}
#ui{position:fixed;inset:0;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:18px;padding:24px;text-align:center}
h1{font-size:20px;margin:0;color:#FFC83D}
p{margin:0;color:#b4b6c4;font-size:15px;line-height:1.45;max-width:420px}
button{background:#FFC83D;color:#14110A;border:0;border-radius:12px;padding:16px 40px;font-size:18px;font-weight:700}
#n{font-size:13px;color:#6f7285}
</style></head><body>
<div id="f"></div>
<div id="ui"><h1>Lampo e bip</h1>
<p>1. Alza il volume del telefono al massimo.<br>2. Su OBS premi «Inizia» nella finestra di sincronia.<br>3. Tieni il telefono davanti alla webcam, con lo schermo verso di lei, vicino al microfono.<br>4. Premi qui sotto e resta fermo circa 15 secondi.</p>
<button id="go">Inizia</button><div id="n"></div></div>
<script>
const FIRST=1.5,PERIOD=1.3,BURST=0.15,N=9;
let ctx=null,t0=0,lock=null;
const f=document.getElementById('f'),ui=document.getElementById('ui'),n=document.getElementById('n');
document.getElementById('go').onclick=async()=>{
  try{lock=await navigator.wakeLock?.request('screen')}catch(e){}
  ctx=ctx||new (window.AudioContext||window.webkitAudioContext)({latencyHint:'interactive'});
  await ctx.resume();
  t0=ctx.currentTime+FIRST;
  for(let i=0;i<N;i++){
    const t=t0+i*PERIOD,o=ctx.createOscillator(),g=ctx.createGain();
    o.frequency.value=1000;g.gain.setValueAtTime(0,t);g.gain.linearRampToValueAtTime(0.9,t+0.002);
    g.gain.setValueAtTime(0.9,t+BURST-0.002);g.gain.linearRampToValueAtTime(0,t+BURST);
    o.connect(g).connect(ctx.destination);o.start(t);o.stop(t+BURST+0.01);
  }
  ui.style.display='none';
  requestAnimationFrame(loop);
};
function heard(){ // tempo dell'audio che esce adesso dall'altoparlante
  const ts=ctx.getOutputTimestamp?ctx.getOutputTimestamp():null;
  if(ts&&ts.performanceTime) return ts.contextTime+(performance.now()-ts.performanceTime)/1000;
  return ctx.currentTime-(ctx.outputLatency||ctx.baseLatency||0);
}
function loop(){
  const a=heard()+0.016; // il disegno compare al giro dopo dello schermo
  const k=Math.floor((a-t0)/PERIOD), on=k>=0&&k<N&&(a-t0-k*PERIOD)<BURST;
  f.style.background=on?'#fff':'#000';
  if(a<t0+N*PERIOD+0.5) requestAnimationFrame(loop);
  else{f.style.background='#000';ui.style.display='flex';n.textContent='Fatto: guarda il risultato su OBS. Puoi ripetere se serve.';try{lock?.release()}catch(e){}}
}
</script></body></html>`;
