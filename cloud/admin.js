// Pannello admin di Prime Broadcaster: una pagina privata (/admin) solo per gli account scritti nella
// variabile ADMIN_UIDS del Worker (codici account separati da virgole). Si entra con lo stesso accesso
// della regia nel browser. Mostra utenti, chi è in diretta, consumi di Cloudflare, ponte e regia,
// segnalazioni dei crash, interruttori e account (bloccati e con tutto regalato).
//
// Dati raccolti apposta (pochi e piccoli, si cancellano da soli):
//   _seen/<giorno>/<app|plugin|browser>/<uid>   chi è entrato quel giorno (nome nei metadati), 60 giorni
//   _live/<uid>.<obs|phone>                      chi è in diretta adesso (si toglie a fine diretta)
//   _config/accounts.json                        { blocked: [...], gifted: [...] }

const DAY = 86400000;
const today = () => new Date().toISOString().slice(0, 10);

// ---------------------------------------------------------------- chi entra e chi è bloccato

const seenMemo = new Set();
export function clientOf(request) {
	const ua = (request.headers.get('user-agent') || '').toLowerCase();
	if (ua.includes('dalvik') || ua.includes('okhttp')) return 'app';
	if (ua.includes('mozilla')) return 'browser';
	return 'plugin';
}

// Una riga al giorno per utente e per programma (al massimo una scrittura al giorno a testa)
export async function markSeen(env, request, user) {
	const client = clientOf(request);
	const key = `_seen/${today()}/${client}/${user.uid}`;
	if (seenMemo.has(key)) return;
	if (seenMemo.size > 5000) seenMemo.clear();
	seenMemo.add(key);
	try {
		await env.FILES.put(key, '', { customMetadata: { n: (user.name || '').slice(0, 80), p: user.provider || '' } });
	} catch (e) {}
}

let accountsCache = null;
export async function readAccounts(env) {
	if (accountsCache && accountsCache.until > Date.now()) return accountsCache.value;
	let value = { blocked: [], gifted: [] };
	try {
		const o = await env.FILES.get('_config/accounts.json');
		if (o) {
			const j = JSON.parse(await o.text());
			value = { blocked: Array.isArray(j.blocked) ? j.blocked : [], gifted: Array.isArray(j.gifted) ? j.gifted : [] };
		}
	} catch (e) {}
	accountsCache = { value, until: Date.now() + 60_000 };
	return value;
}

export async function isBlocked(env, uid) {
	const a = await readAccounts(env);
	return a.blocked.some((b) => b.uid === uid);
}

export function isAdmin(env, uid) {
	return !!uid && String(env.ADMIN_UIDS || '').split(',').map((s) => s.trim()).filter(Boolean).includes(uid);
}

// Chi è in diretta adesso (dal plugin tramite la regia, o dal telefono)
export async function setLive(env, uid, kind, on, extra = {}) {
	if (!uid) return;
	const key = `_live/${uid}.${kind}`;
	try {
		if (on) await env.FILES.put(key, '', { customMetadata: { at: String(Date.now()), ...extra } });
		else await env.FILES.delete(key);
	} catch (e) {}
}

// Pulizia notturna: chi è entrato, tenuto 60 giorni; dirette rimaste accese (app chiusa male) dopo 24 ore
export async function cleanAdminData(env) {
	const limit = new Date(Date.now() - 60 * DAY).toISOString().slice(0, 10);
	let cursor;
	do {
		const page = await env.FILES.list({ prefix: '_seen/', cursor, limit: 1000 });
		const old = page.objects.filter((o) => o.key.split('/')[1] < limit).map((o) => o.key);
		if (old.length) await env.FILES.delete(old);
		cursor = page.truncated ? page.cursor : undefined;
	} while (cursor);
	const live = await env.FILES.list({ prefix: '_live/', include: ['customMetadata'] });
	const stale = live.objects.filter((o) => Date.now() - Number((o.customMetadata || {}).at || 0) > DAY).map((o) => o.key);
	if (stale.length) await env.FILES.delete(stale);
}

// ---------------------------------------------------------------- numeri per il pannello

async function listAll(env, prefix, max = 20000) {
	const out = [];
	let cursor;
	do {
		const page = await env.FILES.list({ prefix, cursor, limit: 1000, include: ['customMetadata'] });
		out.push(...page.objects);
		cursor = page.truncated ? page.cursor : undefined;
	} while (cursor && out.length < max);
	return out;
}

async function seenStats(env, days) {
	const byDay = [];
	const users = new Map(); // uid -> { name, provider, last, clients:Set, days }
	for (let i = days - 1; i >= 0; i--) {
		const day = new Date(Date.now() - i * DAY).toISOString().slice(0, 10);
		const objs = await listAll(env, `_seen/${day}/`);
		const row = { day, users: new Set(), app: 0, plugin: 0, browser: 0 };
		for (const o of objs) {
			const [, , client, uid] = o.key.split('/');
			const m = o.customMetadata || {};
			row.users.add(uid);
			if (client in row) row[client]++;
			const u = users.get(uid) || { uid, name: '', provider: '', last: '', clients: new Set(), days: 0 };
			if (m.n) u.name = m.n;
			if (m.p) u.provider = m.p;
			if (u.last !== day) u.days++;
			u.last = day;
			u.clients.add(client);
			users.set(uid, u);
		}
		byDay.push({ day, users: row.users.size, app: row.app, plugin: row.plugin, browser: row.browser });
	}
	const list = [...users.values()]
		.map((u) => ({ ...u, clients: [...u.clients] }))
		.sort((a, b) => (a.last < b.last ? 1 : a.last > b.last ? -1 : a.name.localeCompare(b.name)));
	return { byDay, users: list };
}

async function liveNow(env, names) {
	const objs = await listAll(env, '_live/', 2000);
	return objs.map((o) => {
		const [uid, kind] = o.key.slice(6).split('.');
		const m = o.customMetadata || {};
		return { uid, kind, name: names.get(uid) || '', since: Number(m.at || 0), pc: m.pc || '' };
	});
}

// Statistiche d'uso (una per collegamento alla regia o al ponte). I numeri stanno anche nell'etichetta del file,
// così si leggono con l'elenco (1000 alla volta) invece di aprirli uno per uno: Cloudflare limita le letture
// di una richiesta. Le vecchie senza etichetta si aprono, al massimo maxReads.
export function statMeta(uid, seconds, bytes, msgs) {
	return { u: String(uid || ''), s: String(seconds || 0), b: String(Math.round(bytes || 0)), m: String(msgs || 0) };
}

async function readStat(env, key) {
	try {
		const o = await env.FILES.get(key);
		return o ? JSON.parse(await o.text()) : null;
	} catch (e) {
		return null;
	}
}

export async function listStats(env, kind, from, maxReads = 300) {
	const out = [];
	const old = [];
	let cursor;
	do {
		const page = await env.FILES.list({ prefix: `_stats/${kind}/`, include: ['customMetadata'], cursor, limit: 1000 });
		for (const o of page.objects) {
			const day = o.key.split('/')[2];
			if (from && day < from) continue;
			const m = o.customMetadata || {};
			if (m.u !== undefined) out.push({ key: o.key, day, uid: m.u, seconds: Number(m.s) || 0, bytes: Number(m.b) || 0, msgs: Number(m.m) || 0 });
			else old.push({ key: o.key, day });
		}
		cursor = page.truncated ? page.cursor : undefined;
	} while (cursor);
	const read = old.slice(-maxReads);
	for (let i = 0; i < read.length; i += 25) {
		const part = read.slice(i, i + 25);
		(await Promise.all(part.map((x) => readStat(env, x.key)))).forEach((r, n) => {
			if (r) out.push({ ...part[n], uid: r.uid || '', seconds: r.seconds || 0, bytes: r.bytes || 0, msgs: r.msgs || 0 });
		});
	}
	return out;
}

// Ogni notte: un po' di statistiche vecchie riscritte con l'etichetta
export async function labelOldStats(env, max = 150) {
	let left = max;
	for (const kind of ['relay', 'regia']) {
		let cursor;
		do {
			const page = await env.FILES.list({ prefix: `_stats/${kind}/`, include: ['customMetadata'], cursor, limit: 1000 });
			for (const o of page.objects) {
				if (left <= 0) return;
				if ((o.customMetadata || {}).u !== undefined) continue;
				const r = await readStat(env, o.key);
				if (!r) continue;
				left--;
				await env.FILES.put(o.key, JSON.stringify(r), { customMetadata: statMeta(r.uid, r.seconds, r.bytes, r.msgs) });
			}
			cursor = page.truncated ? page.cursor : undefined;
		} while (cursor);
	}
}

export async function statsByDay(env, kind, days) {
	const from = new Date(Date.now() - days * DAY).toISOString().slice(0, 10);
	const byDay = {};
	for (const r of await listStats(env, kind, from)) {
		const d = (byDay[r.day] = byDay[r.day] || { collegamenti: 0, ore: 0, gb: 0, messaggi: 0, utenti: new Set() });
		d.collegamenti++;
		d.ore += r.seconds / 3600;
		d.gb += r.bytes / 1e9;
		d.messaggi += r.msgs;
		d.utenti.add(r.uid);
	}
	return Object.entries(byDay)
		.sort()
		.map(([giorno, d]) => ({
			giorno,
			collegamenti: d.collegamenti,
			utenti: d.utenti.size,
			ore: +d.ore.toFixed(2),
			gb: +d.gb.toFixed(2),
			messaggi: d.messaggi,
			richieste_stimate: d.collegamenti + Math.ceil(d.messaggi / 20),
		}));
}

// giorno in ora italiana (AAAA-MM-GG)
// (calcolo a mano dell'ora legale: Intl su migliaia di file supera il tempo di calcolo del piano gratuito)
function lastSundayUtc(y, m) {
	const d = new Date(Date.UTC(y, m + 1, 0, 1));
	d.setUTCDate(d.getUTCDate() - d.getUTCDay());
	return d.getTime();
}
const dstCache = {};
function romeDay(ms) {
	const y = new Date(ms).getUTCFullYear();
	const r = dstCache[y] || (dstCache[y] = [lastSundayUtc(y, 2), lastSundayUtc(y, 9)]);
	const off = ms >= r[0] && ms < r[1] ? 2 : 1;
	return new Date(ms + off * 3600000).toISOString().slice(0, 10);
}

async function reportsList(env) {
	const objs = await listAll(env, '_reports/', 5000);
	objs.sort((a, b) => (a.key < b.key ? 1 : -1));
	const out = [];
	for (const o of objs.slice(0, 40)) {
		let m = o.customMetadata || {};
		// segnalazioni vecchie senza riassunto: si legge il file (solo per le ultime 40)
		if (!m.k) {
			try {
				const b = JSON.parse(await (await env.FILES.get(o.key)).text());
				const crash = typeof b.crash === 'string' ? ((b.crash.match(/Unhandled exception: [^\r\n]*/) || [''])[0]) : '';
				m = { k: b.kind || '', v: String(b.app || b.version || ''), w: b.login || b.device || b.pc || '', e: String(b.error || b.message || b.text || crash || Object.keys(b).slice(0, 6).join(', ')).slice(0, 200) };
			} catch (e) {}
		}
		out.push({ key: o.key, at: Number(o.key.split('/')[1].split('_')[0]), uid: o.key.split('/')[1].split('_')[1] || '', kind: m.k || '', version: m.v || '', who: m.w || '', error: m.e || '' });
	}
	const weekAgo = Date.now() - 7 * DAY;
	const byDay = {};
	for (const o of objs) {
		const d = romeDay(Number(o.key.split('/')[1].split('_')[0]));
		const e = (byDay[d] = byDay[d] || { day: d, count: 0, bytes: 0 });
		e.count++;
		e.bytes += o.size || 0;
	}
	return { total: objs.length, week: objs.filter((o) => Number(o.key.split('/')[1].split('_')[0]) > weekAgo).length, latest: out,
		byDay: Object.values(byDay).sort((a, b) => (a.day < b.day ? 1 : -1)) };
}

// Cosa occupa lo spazio su R2: per utente, per cartella e i file più grandi
async function storageBreakdown(env, names) {
	const byOwner = new Map();
	const big = [];
	let total = 0, count = 0, cursor;
	do {
		const page = await env.FILES.list({ cursor, limit: 1000 });
		for (const o of page.objects) {
			total += o.size;
			count++;
			const parts = o.key.split('/');
			const first = parts[0];
			const isUser = /^[0-9a-f-]{36}$/.test(first);
			const owner = isUser ? first : first || '(radice)';
			const folder = isUser ? parts.slice(1, -1).join('/') || '(principale)' : parts.slice(1, -1).join('/') || '';
			const e = byOwner.get(owner) || { owner, user: isUser, name: isUser ? names.get(first) || '' : '', bytes: 0, files: 0, folders: new Map() };
			e.bytes += o.size;
			e.files++;
			const fd = e.folders.get(folder) || { folder, bytes: 0, files: 0 };
			fd.bytes += o.size;
			fd.files++;
			e.folders.set(folder, fd);
			byOwner.set(owner, e);
			if (o.size > 50 * 1048576) big.push({ key: o.key, bytes: o.size, at: o.uploaded ? new Date(o.uploaded).getTime() : 0 });
		}
		cursor = page.truncated ? page.cursor : undefined;
	} while (cursor);
	big.sort((a, b) => b.bytes - a.bytes);
	const owners = [...byOwner.values()]
		.sort((a, b) => b.bytes - a.bytes)
		.map((e) => ({ ...e, folders: [...e.folders.values()].sort((a, b) => b.bytes - a.bytes).slice(0, 12) }));
	return { total, count, owners, big: big.slice(0, 40) };
}

// Numeri veri di Cloudflare (servono CF_API_TOKEN con «Account Analytics: Read» e CF_ACCOUNT_ID)
const R2_FREE_OPS = new Set(['DeleteObject', 'DeleteObjects', 'DeleteBucket', 'AbortMultipartUpload']);
const R2_CLASS_B = new Set(['HeadBucket', 'HeadObject', 'GetObject', 'UsageSummary', 'GetBucketEncryption', 'GetBucketLocation', 'GetBucketCors', 'GetBucketLifecycleConfiguration']);
async function cfQuery(env, query, variables) {
	const r = await fetch('https://api.cloudflare.com/client/v4/graphql', {
		method: 'POST',
		headers: { authorization: `Bearer ${env.CF_API_TOKEN}`, 'content-type': 'application/json' },
		body: JSON.stringify({ query, variables }),
	});
	const j = await r.json().catch(() => null);
	if (!j) throw new Error(`risposta non valida (${r.status})`);
	if (j.errors && j.errors.length) throw new Error(j.errors.map((e) => e.message).join('; '));
	return j.data.viewer.accounts[0] || {};
}

async function cloudflare(env) {
	if (!env.CF_API_TOKEN || !env.CF_ACCOUNT_ID) return { missing: true };
	const acc = env.CF_ACCOUNT_ID;
	const since = new Date(Date.now() - 7 * DAY);
	since.setUTCHours(0, 0, 0, 0);
	const now = new Date().toISOString();
	const monthStart = new Date();
	monthStart.setUTCDate(1);
	monthStart.setUTCHours(0, 0, 0, 0);
	const out = {};
	const run = async (name, fn) => {
		try { out[name] = await fn(); } catch (e) { out[name] = { error: String(e.message || e) }; }
	};
	await run('workers', async () => {
		const a = await cfQuery(env, `query($acc:String!,$s:Time!,$u:Time!){viewer{accounts(filter:{accountTag:$acc}){
			workersInvocationsAdaptive(limit:500,filter:{datetime_geq:$s,datetime_leq:$u}){sum{requests errors subrequests}dimensions{date}}}}}`,
		{ acc, s: since.toISOString(), u: now });
		const by = {};
		for (const r of a.workersInvocationsAdaptive || []) {
			const d = (by[r.dimensions.date] = by[r.dimensions.date] || { requests: 0, errors: 0 });
			d.requests += r.sum.requests;
			d.errors += r.sum.errors;
		}
		return Object.entries(by).sort().map(([day, v]) => ({ day, ...v }));
	});
	await run('durable', async () => {
		const a = await cfQuery(env, `query($acc:String!,$s:Time!,$u:Time!){viewer{accounts(filter:{accountTag:$acc}){
			durableObjectsInvocationsAdaptiveGroups(limit:500,filter:{datetime_geq:$s,datetime_leq:$u}){sum{requests}dimensions{date}}}}}`,
		{ acc, s: since.toISOString(), u: now });
		const by = {};
		for (const r of a.durableObjectsInvocationsAdaptiveGroups || []) by[r.dimensions.date] = (by[r.dimensions.date] || 0) + r.sum.requests;
		return Object.entries(by).sort().map(([day, requests]) => ({ day, requests }));
	});
	await run('r2ops', async () => {
		const a = await cfQuery(env, `query($acc:String!,$s:Time!,$u:Time!){viewer{accounts(filter:{accountTag:$acc}){
			r2OperationsAdaptiveGroups(limit:1000,filter:{datetime_geq:$s,datetime_leq:$u}){sum{requests}dimensions{actionType}}}}}`,
		{ acc, s: monthStart.toISOString(), u: now });
		let classA = 0, classB = 0;
		for (const r of a.r2OperationsAdaptiveGroups || []) {
			const t = r.dimensions.actionType;
			if (R2_FREE_OPS.has(t)) continue;
			if (R2_CLASS_B.has(t)) classB += r.sum.requests;
			else classA += r.sum.requests;
		}
		return { classA, classB, from: monthStart.toISOString().slice(0, 10) };
	});
	await run('r2storage', async () => {
		const a = await cfQuery(env, `query($acc:String!,$s:Time!,$u:Time!){viewer{accounts(filter:{accountTag:$acc}){
			r2StorageAdaptiveGroups(limit:10,filter:{datetime_geq:$s,datetime_leq:$u}){max{payloadSize metadataSize objectCount}dimensions{bucketName}}}}}`,
		{ acc, s: new Date(Date.now() - DAY).toISOString(), u: now });
		let bytes = 0, objects = 0;
		for (const r of a.r2StorageAdaptiveGroups || []) {
			bytes += (r.max.payloadSize || 0) + (r.max.metadataSize || 0);
			objects += r.max.objectCount || 0;
		}
		return { bytes, objects };
	});
	return out;
}

// ---------------------------------------------------------------- richieste del pannello

// parts = ['v1','admin', ...]; user = { uid, name } già controllato dal Worker
export async function adminRoute(request, env, url, parts, user, h) {
	const { json, error, readSwitches, writeSwitches, readUsage } = h;
	if (parts[2] === 'me') return json({ admin: isAdmin(env, user.uid), uid: user.uid, name: user.name || '' });
	if (!isAdmin(env, user.uid)) return error(403, 'non sei admin');

	if (parts[2] === 'overview' && request.method === 'GET') {
		const days = Math.min(Math.max(Number(url.searchParams.get('days') || 14), 1), 60);
		const seen = await seenStats(env, days);
		const names = new Map(seen.users.map((u) => [u.uid, u.name]));
		const [live, relay, regia, reports, switches, accounts, cf] = await Promise.all([
			liveNow(env, names),
			statsByDay(env, 'relay', days),
			statsByDay(env, 'regia', days),
			reportsList(env),
			readSwitches(env),
			readAccounts(env),
			cloudflare(env),
		]);
		const storage = await readUsage(env, '_total');
		let vpsStatus = null;
		try { const o = await env.FILES.get('_config/vps-status.json'); if (o) vpsStatus = JSON.parse(await o.text()); } catch (e) {}
		let obsCheck = null;
		try { const o = await env.FILES.get('_config/obs-check.json'); if (o) obsCheck = JSON.parse(await o.text()); } catch (e) {}
		return json({
			days, seen, live, relay, regia, reports, switches, accounts, cloudflare: cf,
			storage: { bytes: storage || 0 },
			vps: { configured: !!(env.IRL_HOST && env.IRL_PASS), host: env.IRL_HOST || '', status: vpsStatus },
			obsCheck,
			now: Date.now(),
		});
	}
	if (parts[2] === 'storage' && request.method === 'GET') {
		const seen = await seenStats(env, 60);
		return json(await storageBreakdown(env, new Map(seen.users.map((u) => [u.uid, u.name]))));
	}
	if (parts[2] === 'report' && request.method === 'GET') {
		const key = url.searchParams.get('key') || '';
		if (!key.startsWith('_reports/')) return error(400, 'non valido');
		const o = await env.FILES.get(key);
		if (!o) return error(404, 'non trovata');
		return new Response(await o.text(), { headers: { 'content-type': 'application/json; charset=utf-8', 'cache-control': 'no-store' } });
	}
	// Cancella le segnalazioni di un giorno (ora italiana)
	if (parts[2] === 'reports' && parts[3] === 'delete' && request.method === 'POST') {
		const b = await request.json().catch(() => ({}));
		const day = String(b.day || '');
		if (!/^\d{4}-\d{2}-\d{2}$/.test(day)) return error(400, 'giorno non valido');
		const objs = await listAll(env, '_reports/', 20000);
		const all = objs.filter((o) => romeDay(Number(o.key.split('/')[1].split('_')[0])) === day);
		const del = all.slice(0, 1000); // 1000 per volta: il pannello ripete da solo finché non sono finite
		if (del.length) await env.FILES.delete(del.map((o) => o.key));
		const freed = del.reduce((a, o) => a + (o.size || 0), 0);
		if (freed) await h.addTotal(env, -freed);
		return json({ deleted: del.length, freed, left: all.length - del.length });
	}
	// Cancella un file di un utente (solo nelle cartelle degli utenti)
	if (parts[2] === 'files' && parts[3] === 'delete' && request.method === 'POST') {
		const b = await request.json().catch(() => ({}));
		const key = String(b.key || '');
		const owner = key.split('/')[0];
		if (!/^[0-9a-f-]{36}$/.test(owner) || key.includes('..')) return error(400, 'si possono cancellare solo i file degli utenti');
		const o = await env.FILES.head(key);
		if (!o) return error(404, 'file non trovato');
		await env.FILES.delete(key);
		await h.addUsage(env, owner, -o.size);
		return json({ deleted: 1, freed: o.size });
	}
	if (parts[2] === 'switches' && request.method === 'POST') {
		const b = await request.json().catch(() => null);
		if (!b) return error(400, 'non valido');
		return json(await writeSwitches(env, b));
	}
	if (parts[2] === 'accounts' && request.method === 'POST') {
		const b = await request.json().catch(() => null);
		if (!b) return error(400, 'non valido');
		const clean = (l) => (Array.isArray(l) ? l : []).slice(0, 500).map((x) => ({
			uid: String(x.uid || '').slice(0, 64), name: String(x.name || '').slice(0, 80), login: String(x.login || '').toLowerCase().slice(0, 60), note: String(x.note || '').slice(0, 200),
		})).filter((x) => x.uid || x.login);
		const next = { blocked: clean(b.blocked).filter((x) => x.uid && x.uid !== user.uid), gifted: clean(b.gifted), updated: new Date().toISOString() };
		await env.FILES.put('_config/accounts.json', JSON.stringify(next));
		accountsCache = null;
		return json(next);
	}
	return error(404, 'non trovato');
}

// ---------------------------------------------------------------- pagina

export function adminPage(env) {
	return new Response(ADMIN_HTML.replace('__SUPABASE_URL__', env.SUPABASE_URL).replace('__SUPABASE_KEY__', env.SUPABASE_KEY), {
		headers: { 'content-type': 'text/html; charset=utf-8', 'cache-control': 'no-cache', 'referrer-policy': 'no-referrer', 'x-robots-tag': 'noindex' },
	});
}

const ADMIN_HTML = String.raw`<!doctype html>
<html lang="it"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="robots" content="noindex"><title>Pannello admin · Prime Broadcaster</title>
<link rel="icon" href="/regia/icon-180.png">
<link rel="preconnect" href="https://fonts.googleapis.com"><link href="https://fonts.googleapis.com/css2?family=Inter:wght@400;500;600;700&family=Space+Grotesk:wght@600&display=swap" rel="stylesheet">
<style>
*{box-sizing:border-box}
body{margin:0;background:#0A0A0F;color:#F4F4F7;font:14px/1.45 Inter,system-ui,sans-serif}
main{max-width:1240px;margin:0 auto;padding:20px 18px 60px}
h1{font:600 26px 'Space Grotesk',Inter,sans-serif;margin:0}
h2{font:600 17px 'Space Grotesk',Inter,sans-serif;margin:0 0 12px;display:flex;align-items:center;gap:8px}
.top{display:flex;align-items:center;gap:14px;margin-bottom:18px;flex-wrap:wrap}
.top img{width:44px;height:44px;border-radius:12px}
.sp{flex:1}
.dim{color:#9C9CAC}.small{font-size:12px}
.grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(360px,1fr));gap:14px}
.card{background:rgba(255,255,255,.04);border:1px solid rgba(255,255,255,.08);border-radius:20px;padding:16px}
.wide{grid-column:1/-1}
.kpis{display:grid;grid-template-columns:repeat(auto-fit,minmax(150px,1fr));gap:10px;margin-bottom:14px}
.kpi{background:rgba(255,255,255,.04);border:1px solid rgba(255,255,255,.08);border-radius:16px;padding:12px 14px}
.kpi b{display:block;font:600 26px 'Space Grotesk',Inter,sans-serif}
.kpi span{color:#9C9CAC;font-size:12px}
button{background:rgba(255,255,255,.06);color:#F4F4F7;border:1px solid rgba(255,255,255,.12);border-radius:12px;padding:8px 14px;font:500 13px Inter,sans-serif;cursor:pointer}
button:hover{background:rgba(255,255,255,.1)}
button.y{background:#FFC83D;color:#14110A;border:0;font-weight:700}
button.r{color:#FF8A8A;border-color:rgba(255,107,107,.35)}
button.s{padding:4px 10px;font-size:12px;border-radius:10px}
table{width:100%;border-collapse:collapse;font-size:13px}
th{text-align:left;color:#9C9CAC;font-weight:500;padding:6px 8px;border-bottom:1px solid rgba(255,255,255,.08)}
td{padding:7px 8px;border-bottom:1px solid rgba(255,255,255,.05);vertical-align:top}
tr:last-child td{border-bottom:0}
.scroll{max-height:420px;overflow:auto}
.pill{display:inline-block;padding:1px 8px;border-radius:99px;font-size:11px;background:rgba(255,255,255,.08);margin-right:4px}
.pill.app{background:rgba(255,200,61,.16);color:#FFC83D}.pill.plugin{background:rgba(120,160,255,.16);color:#9DB8FF}.pill.browser{background:rgba(120,220,160,.16);color:#8FE3B0}
.red{color:#FF6B6B}.green{color:#5FD38D}.yellow{color:#FFC83D}
.meter{height:8px;border-radius:99px;background:rgba(255,255,255,.08);overflow:hidden;margin:6px 0 2px}
.meter i{display:block;height:100%;background:#5FD38D;border-radius:99px}
.meter i.w{background:#FFC83D}.meter i.d{background:#FF6B6B}
.mrow{margin-bottom:12px}
.mrow .l{display:flex;justify-content:space-between;font-size:13px}
.bars{display:flex;align-items:flex-end;gap:4px;height:120px;margin:8px 0 4px}
.bars div{flex:1;display:flex;flex-direction:column;justify-content:flex-end;align-items:center;gap:2px;height:100%}
.bars i{display:block;width:100%;background:#FFC83D;border-radius:6px 6px 2px 2px;min-height:2px}
.bars span{font-size:10px;color:#9C9CAC}
.bars em{font-style:normal;font-size:11px}
.sw{display:flex;align-items:center;justify-content:space-between;padding:8px 0;border-bottom:1px solid rgba(255,255,255,.05)}
.tg{width:44px;height:26px;border-radius:99px;background:rgba(255,255,255,.18);position:relative;cursor:pointer;flex:none}
.tg::after{content:'';position:absolute;top:3px;left:3px;width:20px;height:20px;border-radius:50%;background:#fff;transition:.15s}
.tg.on{background:#FFC83D}.tg.on::after{left:21px;background:#14110A}
input,textarea{background:rgba(255,255,255,.05);border:1px solid rgba(255,255,255,.12);color:#F4F4F7;border-radius:10px;padding:8px 10px;font:13px Inter,sans-serif;width:100%}
label{display:block;font-size:12px;color:#9C9CAC;margin:10px 0 4px}
.row2{display:grid;grid-template-columns:1fr 1fr;gap:10px}
.center{min-height:80vh;display:grid;place-items:center;text-align:center}
.center .box{max-width:460px}
code{background:rgba(255,255,255,.08);padding:2px 6px;border-radius:6px;font-size:12px;word-break:break-all}
dialog{background:#15151C;color:#F4F4F7;border:1px solid rgba(255,255,255,.12);border-radius:18px;max-width:900px;width:92vw;padding:18px}
dialog::backdrop{background:rgba(0,0,0,.6)}
pre{white-space:pre-wrap;word-break:break-word;font-size:12px;background:rgba(0,0,0,.35);padding:12px;border-radius:12px;max-height:60vh;overflow:auto}
#toast{position:fixed;left:50%;bottom:22px;transform:translateX(-50%);background:#FFC83D;color:#14110A;font-weight:600;padding:10px 18px;border-radius:14px;display:none}
</style></head><body>
<main id="app"><div class="center"><div class="box dim">Carico…</div></div></main>
<div id="toast"></div>
<dialog id="dlg"></dialog>
<script>
'use strict';
const SB = '__SUPABASE_URL__', SBKEY = '__SUPABASE_KEY__', HOST = location.origin;
const $ = (s, r) => (r || document).querySelector(s);
const esc = (s) => String(s == null ? '' : s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]);
function store(k, v) { try { if (v === undefined) return JSON.parse(localStorage.getItem(k) || 'null'); if (v === null) localStorage.removeItem(k); else localStorage.setItem(k, JSON.stringify(v)); } catch (e) { return null; } }
function toast(t) { const el = $('#toast'); el.textContent = t; el.style.display = 'block'; clearTimeout(toast.t); toast.t = setTimeout(() => (el.style.display = 'none'), 3000); }
let session = store('pb_session');
async function token() {
	if (!session) return null;
	if (Date.now() > (session.exp || 0) - 120000) {
		const r = session.refresh ? await fetch(SB + '/auth/v1/token?grant_type=refresh_token', { method: 'POST', headers: { apikey: SBKEY, 'content-type': 'application/json' }, body: JSON.stringify({ refresh_token: session.refresh }) }) : null;
		if (!r || !r.ok) { session = null; store('pb_session', null); return null; }
		const j = await r.json();
		session = Object.assign({}, session, { access: j.access_token, refresh: j.refresh_token, exp: Date.now() + (j.expires_in || 3600) * 1000 });
		store('pb_session', session);
	}
	return session.access;
}
async function api(method, path, body) {
	const t = await token();
	if (!t) throw new Error('login');
	const r = await fetch(HOST + '/v1/admin/' + path, { method, headers: { authorization: 'Bearer ' + t, 'content-type': 'application/json' }, body: body ? JSON.stringify(body) : undefined });
	if (r.status === 401) throw new Error('login');
	const j = await r.json().catch(() => null);
	if (!r.ok) throw new Error((j && j.error) || ('errore ' + r.status));
	return j;
}
function login() { store('pb_next', '/admin'); location.href = '/regia'; }
function logout() { store('pb_session', null); location.reload(); }

const fmtN = (n) => Number(n || 0).toLocaleString('it-IT');
const gb = (b) => (b / 1073741824).toFixed(2) + ' GB';
const ago = (ms) => { const m = Math.round((Date.now() - ms) / 60000); return m < 1 ? 'adesso' : m < 60 ? m + ' min' : m < 1440 ? Math.floor(m / 60) + ' h ' + (m % 60) + ' min' : Math.floor(m / 1440) + ' giorni'; };
const dshort = (d) => d.slice(8, 10) + '/' + d.slice(5, 7);
const PLAT = { twitch: 'Twitch', kick: 'Kick', youtube: 'YouTube', google: 'YouTube' };
const CLIENT = { app: 'App', plugin: 'Plugin', browser: 'Browser' };

let data = null, days = 14, me = null, storage = null;
function meter(label, used, max, unit) {
	const p = max ? Math.min(100, (used * 100) / max) : 0;
	const cls = p >= 95 ? 'd' : p >= 80 ? 'w' : '';
	return '<div class="mrow"><div class="l"><span>' + label + '</span><span>' + unit(used) + ' di ' + unit(max) + ' <span class="dim">(' + p.toFixed(p < 10 ? 1 : 0) + '%)</span></span></div><div class="meter"><i class="' + cls + '" style="width:' + p + '%"></i></div></div>';
}
function bars(rows, val, label) {
	const max = Math.max(1, ...rows.map(val));
	return '<div class="bars">' + rows.map((r) => '<div title="' + esc(label(r)) + '"><em>' + (val(r) || '') + '</em><i style="height:' + (val(r) * 100) / max + '%"></i><span>' + dshort(r.day || r.giorno) + '</span></div>').join('') + '</div>';
}
function spark(vals, color) {
	const v = vals.map((x) => (typeof x === 'number' ? x : 0));
	if (v.length < 2) return '';
	const max = Math.max(1, ...v), w = 300, hh = 40;
	const pts = v.map((x, i) => ((i * w) / (v.length - 1)).toFixed(1) + ',' + (hh - (x * hh) / max).toFixed(1)).join(' ');
	return '<svg viewBox="0 0 ' + w + ' ' + hh + '" preserveAspectRatio="none" style="width:100%;height:40px;display:block"><polyline fill="none" stroke="' + color + '" stroke-width="2" points="' + pts + '"/></svg>';
}
function vpsCard(v) {
	let h = '<div class="card"><h2>🛰️ VPS del ponte IRL</h2>';
	if (!v.configured) return h + '<div class="dim">La VPS non è ancora collegata al cloud.</div></div>';
	const s = v.status;
	h += '<div>Indirizzo: <code>' + esc(v.host) + '</code></div>';
	if (!s) return h + '<div class="small dim" style="margin-top:6px">Ancora nessun dato: la VPS manda i suoi numeri appena aggiornata (un comando sul terminale della VPS).</div></div>';
	const age = Math.round((Date.now() - (s.received || 0)) / 1000);
	const on = age < 120;
	h += '<div style="margin-top:4px">' + (on ? '<span class="green">● In linea</span>' : '<span class="red">● Non risponde da ' + Math.round(age / 60) + ' minuti</span>') + '</div>';
	const lives = (s.paths || []).filter((p) => p.ready);
	const readers = (s.paths || []).reduce((a, p) => a + (p.readers || 0), 0);
	h += '<div class="small" style="margin-top:8px;display:grid;grid-template-columns:auto 1fr;gap:3px 14px">' +
		'<span class="dim">Live che arrivano</span><span>' + lives.length + ' su ' + (s.max_lives || '?') + ' (OBS collegati: ' + readers + ')</span>' +
		'<span class="dim">Processore</span><span>' + (s.cpu != null ? s.cpu + '%' : '?') + ' (carico ' + (s.load || []).map((x) => Number(x).toFixed(2)).join(' / ') + ')</span>' +
		'<span class="dim">Memoria</span><span>' + (s.mem ? s.mem.used_mb + ' MB su ' + s.mem.total_mb + ' MB' : '?') + '</span>' +
		'<span class="dim">Ponte di «Diretto»</span><span>' + (s.ponte ? s.ponte.phones + ' telefoni in attesa, ' + s.ponte.pcs + ' OBS collegati (' + (s.ponte.bytes / 1073741824).toFixed(2) + ' GB passati)' : 'non attivo') + '</span>' +
		'<span class="dim">Traffico adesso</span><span>entra ' + fmtN(s.rx_kbps) + ' kb/s, esce ' + fmtN(s.tx_kbps) + ' kb/s</span>' +
		'<span class="dim">Traffico dall\u2019accensione</span><span>entrati ' + s.rx_total_gb + ' GB, usciti ' + s.tx_total_gb + ' GB</span></div>';
	const hist = s.history || [];
	if (hist.length > 1) {
		h += '<div class="small dim" style="margin-top:8px">Processore (ultime 2 ore)</div>' + spark(hist.map((x) => x.cpu), '#FFC83D');
		h += '<div class="small dim">Traffico in entrata (ultime 2 ore)</div>' + spark(hist.map((x) => x.rx), '#3CDC8C');
	}
	if (lives.length) {
		h += '<div class="small dim" style="margin-top:8px">Live in arrivo</div><table><tr><th>Live</th><th>Tracce</th><th>OBS</th><th>Ricevuti</th></tr>';
		h += lives.map((p) => '<tr><td><code>' + esc(p.name) + '</code></td><td>' + esc((p.tracks || []).join(', ')) + '</td><td>' + p.readers + '</td><td>' + (p.bytes_in / 1048576).toFixed(1) + ' MB</td></tr>').join('') + '</table>';
	}
	const srt = s.srt || [];
	if (srt.length) {
		h += '<div class="small dim" style="margin-top:8px">Collegamenti SRT (telefoni che mandano e OBS che ricevono)</div><div class="scroll"><table><tr><th>Live</th><th>Stato</th><th>Ritardo</th><th>Arrivati</th><th>Persi</th><th>Scartati</th><th>Rimandati</th><th>Mb/s</th></tr>';
		h += srt.map((c) => '<tr><td><code>' + esc(c.path) + '</code></td><td>' + esc(c.state) + '</td><td>' + (c.msRTT != null ? Number(c.msRTT).toFixed(0) + ' ms' : '') + '</td><td>' + fmtN(c.packetsReceived) + '</td><td>' + fmtN(c.packetsReceivedLoss) + '</td><td>' + fmtN(c.packetsReceivedDrop) + '</td><td>' + fmtN(c.packetsRetrans) + '</td><td>' + (c.mbpsReceiveRate != null ? Number(c.mbpsReceiveRate).toFixed(2) : '') + ' / ' + (c.mbpsSendRate != null ? Number(c.mbpsSendRate).toFixed(2) : '') + '</td></tr>').join('') + '</table></div>';
	}
	h += '<details style="margin-top:8px"><summary class="small">Registro del relay SRT (ultime righe)</summary><pre class="small" style="white-space:pre-wrap;max-height:300px;overflow:auto">' + esc(s.log_mediamtx || '') + '</pre></details>';
	h += '<details><summary class="small">Registro del ponte</summary><pre class="small" style="white-space:pre-wrap;max-height:200px;overflow:auto">' + esc(s.log_ponte || '') + '</pre></details>';
	h += '<details><summary class="small">Registro del bonding (srtla)</summary><pre class="small" style="white-space:pre-wrap;max-height:200px;overflow:auto">' + esc(s.log_srtla || '') + '</pre></details>';
	return h + '</div>';
}
function isBlocked(uid) { return data.accounts.blocked.some((b) => b.uid === uid); }
function isGifted(uid) { return data.accounts.gifted.some((b) => b.uid === uid); }

function render() {
	const d = data, sw = d.switches || {}, ac = d.accounts, today = d.seen.byDay[d.seen.byDay.length - 1] || { users: 0 };
	const week = new Set(d.seen.users.filter((u) => u.last >= d.seen.byDay[Math.max(0, d.seen.byDay.length - 7)].day).map((u) => u.uid)).size;
	const cf = d.cloudflare || {};
	let h = '<div class="top"><img src="/regia/icon-180.png" alt=""><div><h1>Pannello admin</h1><div class="dim small">Prime Broadcaster · entrato come ' + esc(me.name || me.uid) + '</div></div><span class="sp"></span>';
	h += '<button data-days="7"' + (days === 7 ? ' class="y"' : '') + '>7 giorni</button><button data-days="14"' + (days === 14 ? ' class="y"' : '') + '>14 giorni</button><button data-days="30"' + (days === 30 ? ' class="y"' : '') + '>30 giorni</button>';
	h += '<button id="reload">↻ Aggiorna</button><button id="out">Esci</button></div>';

	// numeri principali
	const liveCount = d.live.length;
	h += '<div class="kpis">';
	h += '<div class="kpi"><b class="' + (liveCount ? 'red' : '') + '">' + liveCount + '</b><span>In diretta adesso</span></div>';
	h += '<div class="kpi"><b>' + today.users + '</b><span>Utenti oggi</span></div>';
	h += '<div class="kpi"><b>' + week + '</b><span>Utenti negli ultimi 7 giorni</span></div>';
	h += '<div class="kpi"><b>' + d.seen.users.length + '</b><span>Utenti in ' + days + ' giorni</span></div>';
	h += '<div class="kpi"><b class="' + (d.reports.week ? 'yellow' : '') + '">' + d.reports.week + '</b><span>Segnalazioni in 7 giorni</span></div>';
	h += '<div class="kpi"><b>' + gb(d.storage.bytes) + '</b><span>Spazio usato nel nostro cloud</span></div>';
	h += '</div>';

	h += '<div class="grid">';
	// in diretta
	h += '<div class="card"><h2>🔴 In diretta adesso</h2>';
	if (!d.live.length) h += '<div class="dim">Nessuno in diretta.</div>';
	else h += '<table><tr><th>Chi</th><th>Da</th><th>Da quanto</th></tr>' + d.live.map((l) => '<tr><td>' + esc(l.name || l.uid.slice(0, 8)) + '</td><td>' + (l.kind === 'phone' ? 'Telefono' : 'PC' + (l.pc ? ' <span class="dim small">' + esc(l.pc) + '</span>' : '')) + '</td><td>' + (l.since ? ago(l.since) : '—') + '</td></tr>').join('') + '</table>';
	h += '</div>';

	// utenti al giorno
	h += '<div class="card"><h2>👥 Utenti al giorno</h2>' + bars(d.seen.byDay, (r) => r.users, (r) => r.day + ': ' + r.users + ' utenti (app ' + r.app + ', plugin ' + r.plugin + ', browser ' + r.browser + ')');
	const tot = d.seen.byDay.reduce((a, r) => ({ app: a.app + r.app, plugin: a.plugin + r.plugin, browser: a.browser + r.browser }), { app: 0, plugin: 0, browser: 0 });
	h += '<div class="small dim">Ingressi nel periodo: <span class="pill app">App ' + tot.app + '</span><span class="pill plugin">Plugin ' + tot.plugin + '</span><span class="pill browser">Browser ' + tot.browser + '</span></div>';
	h += '<div class="small dim" style="margin-top:6px">Contati da oggi in poi: chi entra viene segnato una volta al giorno.</div></div>';

	// Cloudflare
	h += '<div class="card"><h2>☁️ Cloudflare (piano gratuito)</h2>';
	if (cf.missing) h += '<div class="dim">Per vedere i numeri veri di Cloudflare servono la chiave <code>CF_API_TOKEN</code> e <code>CF_ACCOUNT_ID</code> (te le ho spiegate in chat).</div>';
	else {
		const w = Array.isArray(cf.workers) ? cf.workers : null, dob = Array.isArray(cf.durable) ? cf.durable : null;
		const lastOf = (a) => (a && a.length ? a[a.length - 1] : null);
		if (w) h += meter('Richieste al Worker oggi', (lastOf(w) || {}).requests || 0, 100000, fmtN);
		else h += '<div class="small red">Richieste al Worker: ' + esc((cf.workers || {}).error) + '</div>';
		if (dob) h += meter('Richieste alle stanze (regia, ponte, chat) oggi', (lastOf(dob) || {}).requests || 0, 100000, fmtN);
		else h += '<div class="small red">Stanze: ' + esc((cf.durable || {}).error) + '</div>';
		if (cf.r2storage && !cf.r2storage.error) h += meter('Spazio R2', cf.r2storage.bytes, 10 * 1073741824, gb);
		if (cf.r2ops && !cf.r2ops.error) {
			h += meter('Operazioni R2 di classe A (scritture) questo mese', cf.r2ops.classA, 1000000, fmtN);
			h += meter('Operazioni R2 di classe B (letture) questo mese', cf.r2ops.classB, 10000000, fmtN);
		} else if (cf.r2ops) h += '<div class="small red">R2: ' + esc(cf.r2ops.error) + '</div>';
		if (w && w.length) h += '<div class="small dim" style="margin-top:6px">Richieste al Worker negli ultimi giorni</div>' + bars(w, (r) => r.requests, (r) => r.day + ': ' + fmtN(r.requests) + ' richieste, ' + r.errors + ' errori');
	}
	h += '<div class="small dim" style="margin-top:6px">Limiti gratuiti: 100.000 richieste al giorno (Worker e stanze), 10 GB su R2, 1 milione di scritture e 10 milioni di letture al mese.</div></div>';

	// VPS: lo stato lo manda il portinaio della VPS ogni 30 secondi
	h += vpsCard(d.vps);

	// controllo delle versioni nuove di OBS
	const oc = d.obsCheck;
	h += '<div class="card"><h2>🔎 OBS nuovo e plugin</h2>';
	if (!oc) h += '<div class="dim">Il controllo automatico gira ogni lunedì: qui compare l\u2019ultima versione di OBS provata col plugin.</div>';
	else {
		h += '<div><b>OBS ' + esc(oc.tag) + '</b>' + (oc.prerelease ? ' <span class="pill">versione di prova</span>' : '') + ' · ' + new Date(oc.at).toLocaleDateString('it-IT') + '</div>';
		h += oc.ok ? '<div class="green" style="margin-top:6px">✔ Il plugin funziona con questa versione.</div>'
			: '<div class="red" style="margin-top:6px">✖ Il plugin ha problemi con questa versione:</div><ul class="small" style="margin:6px 0 0 18px;padding:0">' + oc.problems.map((p) => '<li>' + esc(p) + '</li>').join('') + '</ul>';
		if (oc.run) h += '<div class="small" style="margin-top:6px"><a href="' + esc(oc.run) + '" target="_blank" style="color:#9DB8FF">Dettagli del controllo</a></div>';
	}
	h += '</div>';

	// ponte e regia
	const usageTable = (rows, title, emoji) => {
		let t = '<div class="card"><h2>' + emoji + ' ' + title + '</h2>';
		if (!rows.length) return t + '<div class="dim">Nessun collegamento nel periodo.</div></div>';
		const s = rows.reduce((a, r) => ({ ore: a.ore + r.ore, gb: a.gb + r.gb, c: a.c + r.collegamenti, rq: a.rq + r.richieste_stimate }), { ore: 0, gb: 0, c: 0, rq: 0 });
		t += '<div class="small dim">Totale: ' + s.c + ' collegamenti, ' + s.ore.toFixed(1) + ' ore, ' + s.gb.toFixed(2) + ' GB, circa ' + fmtN(s.rq) + ' richieste</div>';
		t += '<div class="scroll" style="max-height:240px"><table><tr><th>Giorno</th><th>Utenti</th><th>Collegamenti</th><th>Ore</th><th>GB</th><th>Richieste</th></tr>';
		t += rows.slice().reverse().map((r) => '<tr><td>' + dshort(r.giorno) + '</td><td>' + r.utenti + '</td><td>' + r.collegamenti + '</td><td>' + r.ore + '</td><td>' + r.gb + '</td><td>' + fmtN(r.richieste_stimate) + '</td></tr>').join('');
		return t + '</table></div></div>';
	};
	h += usageTable(d.relay, 'Ponte del telefono', '📱');
	h += usageTable(d.regia, 'Regia', '🎛️');

	// utenti
	h += '<div class="card wide"><h2>🧑‍💻 Utenti degli ultimi ' + days + ' giorni<span class="sp"></span><input id="ufind" placeholder="Cerca un nome" style="width:220px"></h2><div class="scroll"><table id="utab"><tr><th>Nome</th><th>Piattaforma</th><th>Usa</th><th>Ultima volta</th><th>Giorni</th><th></th></tr>';
	h += d.seen.users.map((u) => '<tr data-name="' + esc((u.name || '').toLowerCase()) + '"><td>' + esc(u.name || '—') + (isBlocked(u.uid) ? ' <span class="pill red">bloccato</span>' : '') + (isGifted(u.uid) ? ' <span class="pill app">regalo</span>' : '') + '<div class="dim small">' + esc(u.uid) + '</div></td><td>' + esc(PLAT[u.provider] || u.provider || '—') + '</td><td>' + u.clients.map((c) => '<span class="pill ' + c + '">' + CLIENT[c] + '</span>').join('') + '</td><td>' + dshort(u.last) + '</td><td>' + u.days + '</td><td style="white-space:nowrap">' +
		(u.uid === me.uid ? '' : (isBlocked(u.uid) ? '<button class="s" data-unblock="' + esc(u.uid) + '">Sblocca</button> ' : '<button class="s r" data-block="' + esc(u.uid) + '">Blocca</button> ')) +
		(isGifted(u.uid) ? '<button class="s" data-ungift="' + esc(u.uid) + '">Togli regalo</button>' : '<button class="s" data-gift="' + esc(u.uid) + '">Regala tutto</button>') + '</td></tr>').join('');
	h += '</table></div></div>';

	// spazio
	h += '<div class="card wide"><h2>💾 Cosa occupa lo spazio nel cloud<span class="sp"></span><button id="stBtn">' + (storage ? '↻ Ricalcola' : 'Mostra') + '</button></h2>';
	if (!storage) h += '<div class="dim">Premi «Mostra» per vedere chi e cosa occupa lo spazio (legge tutti i file, ci mette qualche secondo).</div>';
	else {
		h += '<div class="small dim" style="margin-bottom:8px">Totale: ' + gb(storage.total) + ' in ' + fmtN(storage.count) + ' file.</div><div class="row2" style="align-items:start"><div><table><tr><th>Di chi / cartella</th><th>File</th><th>Spazio</th></tr>';
		h += storage.owners.map((o) => '<tr><td><b>' + esc(o.user ? (o.name || o.owner.slice(0, 8)) : ownerName(o.owner)) + '</b>' + (o.user ? '<div class="dim small">' + esc(o.owner) + '</div>' : '') + '</td><td>' + fmtN(o.files) + '</td><td><b>' + gb(o.bytes) + '</b></td></tr>' +
			o.folders.filter((f) => f.folder).map((f) => '<tr><td class="small" style="padding-left:22px">' + esc(f.folder) + '</td><td class="small">' + fmtN(f.files) + '</td><td class="small">' + gb(f.bytes) + '</td></tr>').join('')).join('');
		h += '</table></div><div><div style="font-weight:600;margin-bottom:6px">File più grandi</div>' + (storage.big.length ? '<div class="scroll" style="max-height:360px"><table><tr><th>File</th><th>Spazio</th><th>Caricato</th><th></th></tr>' + storage.big.map((b, i) => '<tr><td class="small" style="word-break:break-all">' + esc(b.key) + '</td><td class="small">' + gb(b.bytes) + '</td><td class="small">' + (b.at ? new Date(b.at).toLocaleDateString('it-IT') : '') + '</td><td>' + (/^[0-9a-f-]{36}\//.test(b.key) ? '<button class="s r" data-delfile="' + i + '">Cancella</button>' : '') + '</td></tr>').join('') + '</table></div>' : '<div class="dim">Nessun file sopra i 50 MB.</div>') + '</div></div>';
	}
	h += '</div>';

	// segnalazioni
	h += '<div class="card wide"><h2>🧯 Crash e segnalazioni <span class="dim small">(' + d.reports.total + ' negli ultimi 90 giorni)</span></h2>';
	if (d.reports.byDay && d.reports.byDay.length) h += '<div class="small dim" style="margin-bottom:8px">Per giorno: ' + d.reports.byDay.slice(0, 14).map((r) => '<span class="pill" style="margin:2px 4px 2px 0">' + dshort(r.day) + ' · ' + r.count + ' · ' + gb(r.bytes) + ' <a href="#" data-delday="' + r.day + '" style="color:#FF8A8A;text-decoration:none">✕</a></span>').join('') + '</div>';
	if (!d.reports.latest.length) h += '<div class="dim">Nessuna segnalazione. 🎉</div>';
	else h += '<div class="scroll"><table><tr><th>Quando</th><th>Cosa</th><th>Versione</th><th>Chi</th><th>Errore</th><th></th></tr>' + d.reports.latest.map((r, i) => '<tr><td style="white-space:nowrap">' + new Date(r.at).toLocaleString('it-IT', { day: '2-digit', month: '2-digit', hour: '2-digit', minute: '2-digit' }) + '</td><td>' + esc(kindName(r.kind)) + '</td><td>' + esc(r.version) + '</td><td>' + esc(r.who || (r.uid === 'anonimo' ? 'senza accesso' : r.uid.slice(0, 8))) + '</td><td class="small">' + esc(r.error) + '</td><td><button class="s" data-rep="' + i + '">Apri</button></td></tr>').join('') + '</table></div>';
	h += '</div>';

	// interruttori
	const f = sw.features || {}, mn = sw.min || {}, lim = sw.limits || {};
	const FEAT = [['relay', 'Ponte del telefono (Invia al PC fuori casa)'], ['vps_pipe', 'Ponte del telefono sulla VPS (se spento: solo Cloudflare)'], ['vps_live', 'Dirette del telefono che passano dalla VPS (passaggio al PC senza buchi; se spento: dritte a Twitch)'], ['preview', 'Anteprima nella regia'], ['assistant', 'Assistente (Claude)'], ['regia', 'Regia a distanza']];
	h += '<div class="card"><h2>🔌 Interruttori</h2><div class="small dim" style="margin-bottom:6px">Valgono subito per tutti (app e plugin li rileggono all\u2019avvio e ogni tanto).</div>';
	h += FEAT.map(([k, l]) => '<div class="sw"><span>' + l + '</span><span class="tg' + (f[k] !== false ? ' on' : '') + '" data-feat="' + k + '"></span></div>').join('');
	h += '<div class="row2"><div><label>Versione minima dell\u2019app (numero)</label><input id="minA" value="' + esc(mn.android || 0) + '"></div><div><label>Versione minima del plugin</label><input id="minP" value="' + esc(mn.plugin || '0.0.0') + '"></div></div>';
	h += '<label>Spazio nel cloud per ogni utente (GB)</label><input id="limU" value="' + ((lim.user || 0) / 1073741824).toFixed(1) + '">';
	h += '<label>Avviso per tutti (vuoto = nessun avviso)</label><textarea id="msg" rows="2">' + esc(sw.message || '') + '</textarea>';
	h += '<div style="margin-top:12px;text-align:right"><button class="y" id="saveSw">Salva interruttori</button></div></div>';

	// account
	const accList = (l, kind) => !l.length ? '<div class="dim small">Nessuno.</div>' : '<table>' + l.map((a, i) => '<tr><td>' + esc(a.name || a.login || '—') + (a.login ? ' <span class="dim small">@' + esc(a.login) + '</span>' : '') + (a.note ? '<div class="dim small">' + esc(a.note) + '</div>' : '') + '</td><td style="text-align:right"><button class="s" data-del="' + kind + ':' + i + '">Togli</button></td></tr>').join('') + '</table>';
	h += '<div class="card"><h2>🎁 Account</h2>';
	h += '<div style="font-weight:600;margin-bottom:4px">Con tutto regalato</div><div class="small dim" style="margin-bottom:6px">Quando ci saranno premium o funzioni da sbloccare, questi account le avranno gratis. Puoi aggiungere anche chi non è ancora entrato, col nome Twitch.</div>' + accList(ac.gifted, 'gifted');
	h += '<div style="display:flex;gap:8px;margin-top:8px"><input id="giftLogin" placeholder="Nome Twitch (es. il canale di Mario)"><button class="y" id="giftAdd">Aggiungi</button></div>';
	h += '<div style="font-weight:600;margin:16px 0 4px">Bloccati</div><div class="small dim" style="margin-bottom:6px">Non possono più usare le funzioni del cloud (regia, ponte, spazio). Si bloccano dalla lista degli utenti.</div>' + accList(ac.blocked, 'blocked');
	h += '</div>';

	h += '</div>';
	$('#app').innerHTML = h;
	bind();
}
function ownerName(k) {
	return ({ _reports: 'Segnalazioni dei crash', _seen: 'Ingressi (pannello admin)', _stats: 'Statistiche di ponte e regia', _config: 'Impostazioni', _usage: 'Contatori dello spazio', _live: 'Chi è in diretta' })[k] || k;
}
function kindName(k) {
	return ({ crash_android: 'Crash dell\u2019app', crash: 'Crash del plugin', crash_plugin: 'Crash del plugin', problem: 'Problema segnalato', report: 'Problema segnalato' })[k] || k || '—';
}
async function saveAccounts(next, ok) {
	try { data.accounts = await api('POST', 'accounts', next); render(); toast(ok); } catch (e) { toast('Non salvato: ' + e.message); }
}
function bind() {
	document.querySelectorAll('[data-days]').forEach((b) => (b.onclick = () => { days = Number(b.dataset.days); load(); }));
	$('#reload').onclick = load;
	document.querySelectorAll('[data-delday]').forEach((a) => (a.onclick = async (e) => {
		e.preventDefault();
		const r = data.reports.byDay.find((x) => x.day === a.dataset.delday);
		if (!confirm('Cancellare tutte le ' + r.count + ' segnalazioni del ' + dshort(r.day) + ' (' + gb(r.bytes) + ')? Non si possono recuperare.')) return;
		let n = 0, freed = 0;
		// riquadro di avanzamento subito visibile, con barra
		const box = document.createElement('div');
		box.style.cssText = 'position:fixed;inset:0;background:rgba(0,0,0,.55);display:grid;place-items:center;z-index:50';
		box.innerHTML = '<div class="card" style="width:min(420px,90vw);background:#15151C"><h2>🗑️ Cancello le segnalazioni del ' + dshort(r.day) + '</h2><div class="meter" style="height:12px"><i id="delBar" style="width:0%"></i></div><div class="small dim" id="delTxt" style="margin-top:8px">0 di ' + r.count + '…</div><div class="small dim" style="margin-top:6px">Non chiudere la pagina finché non finisce.</div></div>';
		document.body.appendChild(box);
		const step = () => { $('#delBar').style.width = Math.min(100, (n * 100) / r.count) + '%'; $('#delTxt').textContent = n + ' di ' + r.count + ' (' + gb(freed) + ' liberati)…'; };
		try {
			for (let i = 0; i < 50; i++) {
				step();
				const res = await api('POST', 'reports/delete', { day: r.day });
				n += res.deleted;
				freed += res.freed;
				if (!res.left || !res.deleted) break;
			}
			step();
			toast('Cancellate ' + n + ' segnalazioni, liberati ' + gb(freed) + '.');
		} catch (err) { toast('Mi sono fermato a ' + n + ': ' + err.message + '. Premi di nuovo la ✕ per continuare.'); }
		box.remove();
		storage = null;
		load();
	}));
	document.querySelectorAll('[data-delfile]').forEach((b) => (b.onclick = async () => {
		const f = storage.big[Number(b.dataset.delfile)];
		if (!confirm('Cancellare il file ' + f.key.split('/').pop() + ' (' + gb(f.bytes) + ')? Non si può recuperare.')) return;
		try { await api('POST', 'files/delete', { key: f.key }); toast('File cancellato.'); storage = await api('GET', 'storage'); render(); } catch (err) { toast('Non riesco: ' + err.message); }
	}));
	$('#stBtn').onclick = async () => {
		$('#stBtn').textContent = 'Leggo…';
		try { storage = await api('GET', 'storage'); render(); } catch (e) { toast('Non riesco: ' + e.message); $('#stBtn').textContent = 'Mostra'; }
	};
	$('#out').onclick = logout;
	$('#ufind').oninput = (e) => { const q = e.target.value.trim().toLowerCase(); document.querySelectorAll('#utab tr[data-name]').forEach((r) => (r.style.display = !q || r.dataset.name.includes(q) ? '' : 'none')); };
	const userOf = (uid) => data.seen.users.find((u) => u.uid === uid) || { uid, name: '' };
	document.querySelectorAll('[data-block]').forEach((b) => (b.onclick = () => {
		const u = userOf(b.dataset.block);
		if (!confirm('Bloccare ' + (u.name || u.uid) + '? Non potrà più usare regia, ponte e spazio nel cloud.')) return;
		saveAccounts({ ...data.accounts, blocked: data.accounts.blocked.concat([{ uid: u.uid, name: u.name }]) }, 'Bloccato.');
	}));
	document.querySelectorAll('[data-unblock]').forEach((b) => (b.onclick = () => saveAccounts({ ...data.accounts, blocked: data.accounts.blocked.filter((x) => x.uid !== b.dataset.unblock) }, 'Sbloccato.')));
	document.querySelectorAll('[data-gift]').forEach((b) => (b.onclick = () => { const u = userOf(b.dataset.gift); saveAccounts({ ...data.accounts, gifted: data.accounts.gifted.concat([{ uid: u.uid, name: u.name }]) }, 'Aggiunto agli account con tutto regalato.'); }));
	document.querySelectorAll('[data-ungift]').forEach((b) => (b.onclick = () => saveAccounts({ ...data.accounts, gifted: data.accounts.gifted.filter((x) => x.uid !== b.dataset.ungift) }, 'Regalo tolto.')));
	document.querySelectorAll('[data-del]').forEach((b) => (b.onclick = () => {
		const [kind, i] = b.dataset.del.split(':');
		const next = { ...data.accounts, [kind]: data.accounts[kind].filter((_, j) => j !== Number(i)) };
		saveAccounts(next, kind === 'blocked' ? 'Sbloccato.' : 'Regalo tolto.');
	}));
	$('#giftAdd').onclick = () => {
		const login = $('#giftLogin').value.trim().replace(/^@/, '').toLowerCase();
		if (!login) return;
		saveAccounts({ ...data.accounts, gifted: data.accounts.gifted.concat([{ login, name: login }]) }, 'Aggiunto agli account con tutto regalato.');
	};
	document.querySelectorAll('[data-feat]').forEach((t) => (t.onclick = () => t.classList.toggle('on')));
	$('#saveSw').onclick = async () => {
		const features = {};
		document.querySelectorAll('[data-feat]').forEach((t) => (features[t.dataset.feat] = t.classList.contains('on')));
		const limGb = parseFloat(($('#limU').value || '0').replace(',', '.'));
		const body = { features, min: { android: Number($('#minA').value) || 0, plugin: $('#minP').value.trim() || '0.0.0' }, limits: { user: Math.round((isNaN(limGb) ? 0 : limGb) * 1073741824) }, message: $('#msg').value.trim() };
		try { data.switches = await api('POST', 'switches', body); render(); toast('Interruttori salvati.'); } catch (e) { toast('Non salvato: ' + e.message); }
	};
	document.querySelectorAll('[data-rep]').forEach((b) => (b.onclick = async () => {
		const r = data.reports.latest[Number(b.dataset.rep)];
		const dlg = $('#dlg');
		dlg.innerHTML = '<h2>' + esc(kindName(r.kind)) + '<span class="sp"></span><button id="dlgX">Chiudi</button></h2><pre>Carico…</pre>';
		dlg.showModal();
		$('#dlgX').onclick = () => dlg.close();
		try {
			const t = await token();
			const res = await fetch(HOST + '/v1/admin/report?key=' + encodeURIComponent(r.key), { headers: { authorization: 'Bearer ' + t } });
			const j = await res.json();
			const lines = [];
			for (const k of Object.keys(j)) {
				const v = j[k];
				lines.push(k + ': ' + (typeof v === 'string' ? v : JSON.stringify(v, null, 2)));
			}
			$('pre', dlg).textContent = lines.join('\n\n');
		} catch (e) { $('pre', dlg).textContent = 'Non riesco ad aprirla: ' + e.message; }
	}));
}
async function load() {
	try {
		const t = await token();
		if (!t) return showLogin();
		if (!me) me = await api('GET', 'me');
		if (!me.admin) return showNotAdmin();
		const r = await api('GET', 'overview?days=' + days);
		data = r;
		render();
	} catch (e) {
		if (e.message === 'login') return showLogin();
		$('#app').innerHTML = '<div class="center"><div class="box"><h1>Qualcosa non va</h1><p class="dim">' + esc(e.message) + '</p><button class="y" onclick="location.reload()">Riprova</button></div></div>';
	}
}
function showLogin() {
	$('#app').innerHTML = '<div class="center"><div class="box"><img src="/regia/icon-180.png" style="width:84px;border-radius:22px"><h1 style="margin:14px 0 6px">Pannello admin</h1><p class="dim">Entra col tuo account (lo stesso della regia nel browser): poi torni qui da solo.</p><button class="y" id="go" style="width:100%">Entra</button></div></div>';
	$('#go').onclick = login;
}
function showNotAdmin() {
	$('#app').innerHTML = '<div class="center"><div class="box"><h1>Pannello admin</h1><p class="dim">Questo account non è tra gli admin.</p><p>Il codice di questo account è:</p><p><code>' + esc(me.uid) + '</code></p><p class="dim small">Per diventare admin va scritto nella variabile ADMIN_UIDS del Worker su Cloudflare.</p><button id="out">Entra con un altro account</button></div></div>';
	$('#out').onclick = () => { store('pb_session', null); login(); };
}
load();
</script></body></html>`;
