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
	SUPABASE_URL: 'https://bvevbmhbezygpfvoldqp.supabase.co',
	SUPABASE_KEY: 'sb_publishable_xiLPU6FCcOZJRvAVbFcYSg_kuIFgY0X',
	TOTAL_LIMIT: 9500000000, // 9,5 GB: sotto i 10 GB gratuiti di R2
};

const NAME_RE = /^[A-Za-z0-9._-]{1,200}$/;
const SIMPLE_MAX = 95 * 1024 * 1024; // oltre si carica a parti (limite delle richieste Workers)

const tokenCache = new Map(); // token -> { uid, until }

function json(body, status = 200) {
	return new Response(JSON.stringify(body), { status, headers: { 'content-type': 'application/json' } });
}

function error(status, message) {
	return json({ error: message }, status);
}

async function userId(request, env) {
	const auth = request.headers.get('authorization') || '';
	const token = auth.startsWith('Bearer ') ? auth.slice(7) : '';
	if (!token) return null;
	const cached = tokenCache.get(token);
	if (cached && cached.until > Date.now()) return cached.uid;
	const res = await fetch(`${env.SUPABASE_URL}/auth/v1/user`, {
		headers: { apikey: env.SUPABASE_KEY, authorization: `Bearer ${token}` },
	});
	if (!res.ok) return null;
	const user = await res.json();
	if (!user || !user.id) return null;
	if (tokenCache.size > 500) tokenCache.clear();
	tokenCache.set(token, { uid: user.id, until: Date.now() + 5 * 60 * 1000 });
	return user.id;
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

async function checkSpace(env, size) {
	const limit = Number(env.TOTAL_LIMIT || 0);
	if (!limit) return null;
	const used = await totalUsed(env);
	if (used + size > limit) return error(507, 'spazio pieno');
	return null;
}

export default {
	async fetch(request, rawEnv) {
		const env = { ...DEFAULTS, ...rawEnv };
		const url = new URL(request.url);
		const parts = url.pathname.split('/').filter(Boolean); // v1, files|uploads|usage, ...
		if (parts[0] !== 'v1') return error(404, 'non trovato');

		const uid = await userId(request, env);
		if (!uid) return error(401, 'accesso non valido');

		const kind = parts[1];
		const name = parts[2] || '';
		if ((kind === 'files' || kind === 'uploads') && !NAME_RE.test(name)) return error(400, 'nome non valido');
		const key = `${uid}/${name}`;

		// Spazio usato
		if (kind === 'usage' && request.method === 'GET') {
			return json({
				user: await userUsed(env, uid),
				total: await totalUsed(env),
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
				const full = await checkSpace(env, size);
				if (full) return full;
				await env.FILES.put(key, request.body);
				return json({ ok: true, size });
			}
			if (request.method === 'DELETE') {
				await env.FILES.delete(key);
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
				const full = await checkSpace(env, size);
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
				await mp.complete(body.parts || []);
				return json({ ok: true });
			}
			if (request.method === 'DELETE') {
				await mp.abort();
				return json({ ok: true });
			}
		}

		return error(405, 'operazione non permessa');
	},
};
