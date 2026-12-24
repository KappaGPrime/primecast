import { i18nScript } from './i18n.js';
import { ensureKickSubscriptions } from './kick.js';
// Accesso con Kick e YouTube (Twitch passa direttamente da Supabase).
//
// Supabase non ha Kick e per YouTube servono i permessi del canale, quindi l'accesso passa da qui:
//   1. l'app (o il plugin) apre  GET /v1/login/<kick|youtube>/start?challenge=<S256>&redirect=<ritorno>
//   2. qui si va da Kick/Google, che tornano su  /v1/login/<piattaforma>/callback
//   3. si crea (o ritrova) l'utente Prime Broadcaster su Supabase e si rimanda all'app con un codice
//   4. l'app chiama  POST /v1/login/finish { code, verifier }  e riceve la sessione Supabase
//      (stesso formato dell'accesso con Twitch) più i token della piattaforma.
// Il codice vale una volta sola, per 10 minuti, e solo con il verifier giusto (come il PKCE).
//
// Impostazioni del Worker (segreti): SUPABASE_SECRET_KEY, KICK_CLIENT_ID, KICK_CLIENT_SECRET,
// STREAMLABS_CLIENT_ID, STREAMLABS_CLIENT_SECRET (donazioni nel feed del plugin),
// YOUTUBE_CLIENT_ID, YOUTUBE_CLIENT_SECRET (client Google «Applicazione web», diverso da quello dei VOD).

export const PLATFORMS = {
	kick: {
		name: 'Kick',
		authorize: 'https://id.kick.com/oauth/authorize',
		token: 'https://id.kick.com/oauth/token',
		scope: 'user:read channel:read channel:write chat:write streamkey:read events:subscribe',
		id: (env) => env.KICK_CLIENT_ID,
		secret: (env) => env.KICK_CLIENT_SECRET,
		extra: {},
	},
	youtube: {
		name: 'YouTube',
		authorize: 'https://accounts.google.com/o/oauth2/v2/auth',
		token: 'https://oauth2.googleapis.com/token',
		scope: 'https://www.googleapis.com/auth/youtube.force-ssl', // solo YouTube: niente email né profilo Google (non servono)
		// client Google di tipo «Applicazione web» (quello «Desktop» del plugin non accetta questo ritorno)
		id: (env) => env.YOUTUBE_CLIENT_ID,
		secret: (env) => env.YOUTUBE_CLIENT_SECRET,
		// refresh token sempre, e scelta dell'account (anche il canale di un brand)
		extra: { access_type: 'offline', prompt: 'consent select_account' },
	},
	// Donazioni di Streamlabs: non è un accesso, si collega e basta (mai un utente nuovo)
	streamlabs: {
		name: 'Streamlabs',
		authorize: 'https://streamlabs.com/api/v2.0/authorize',
		token: 'https://streamlabs.com/api/v2.0/token',
		scope: 'socket.token donations.read',
		id: (env) => env.STREAMLABS_CLIENT_ID,
		secret: (env) => env.STREAMLABS_CLIENT_SECRET,
		extra: {},
		linkOnly: true,
	},
};

const LOGIN_TTL = 10 * 60 * 1000;

function b64url(bytes) {
	let s = '';
	for (const b of new Uint8Array(bytes)) s += String.fromCharCode(b);
	return btoa(s).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

function fromB64url(s) {
	const bin = atob(s.replace(/-/g, '+').replace(/_/g, '/') + '==='.slice((s.length + 3) % 4));
	return Uint8Array.from(bin, (c) => c.charCodeAt(0));
}

function randomString(n = 48) {
	return b64url(crypto.getRandomValues(new Uint8Array(n)));
}

async function sha256b64(text) {
	return b64url(await crypto.subtle.digest('SHA-256', new TextEncoder().encode(text)));
}

// Lo stato del viaggio verso Kick/Google è cifrato con una chiave ricavata dal segreto di Supabase:
// così non serve salvarlo da nessuna parte e nessuno può falsificarlo.
async function stateKey(env) {
	const raw = await crypto.subtle.digest('SHA-256', new TextEncoder().encode('pb-login:' + env.SUPABASE_SECRET_KEY));
	return crypto.subtle.importKey('raw', raw, 'AES-GCM', false, ['encrypt', 'decrypt']);
}

async function seal(env, obj) {
	const iv = crypto.getRandomValues(new Uint8Array(12));
	const data = await crypto.subtle.encrypt({ name: 'AES-GCM', iv }, await stateKey(env), new TextEncoder().encode(JSON.stringify(obj)));
	const out = new Uint8Array(12 + data.byteLength);
	out.set(iv);
	out.set(new Uint8Array(data), 12);
	return b64url(out);
}

async function unseal(env, text) {
	try {
		const all = fromB64url(text);
		const data = await crypto.subtle.decrypt({ name: 'AES-GCM', iv: all.slice(0, 12) }, await stateKey(env), all.slice(12));
		return JSON.parse(new TextDecoder().decode(data));
	} catch (e) {
		return null;
	}
}

// Ritorni consentiti: l'app Android e il plugin sul PC (pagina locale)
function allowedRedirect(r) {
	return (
		/^com\.kappagprime\.primebroadcaster:\/\/login\b/.test(r) ||
		/^http:\/\/(127\.0\.0\.1|localhost):\d{2,5}\//.test(r) ||
		// regia dal browser, sul nostro stesso indirizzo
		/^https:\/\/prime-broadcaster-files\.killitaly\.workers\.dev\/regia(\?|$)/.test(r)
	);
}

function withParams(base, params) {
	const u = new URL(base);
	for (const [k, v] of Object.entries(params)) u.searchParams.set(k, v);
	return u.toString();
}

function page(title, text) {
	const html = `<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>${title}</title><body style="background:#0A0A0F;color:#F2F2F5;font-family:system-ui,sans-serif;display:grid;place-items:center;min-height:90vh;text-align:center;padding:24px">
<div><h2 style="color:#FFC83D">${title}</h2><p style="color:#A6A6B5;max-width:420px">${text}</p></div>`;
	return new Response(html + i18nScript(), { status: 400, headers: { 'Content-Type': 'text/html; charset=utf-8' } });
}

function callbackUrl(url, platform) {
	return `${url.origin}/v1/login/${platform}/callback`;
}

// --- Supabase (amministrazione, con la chiave segreta) ---------------------------------------------

function adminHeaders(env) {
	return {
		apikey: env.SUPABASE_SECRET_KEY,
		authorization: `Bearer ${env.SUPABASE_SECRET_KEY}`,
		'content-type': 'application/json',
	};
}

// Ogni account di piattaforma diventa un utente Prime Broadcaster suo. La mail è interna (non si usa
// mai per scrivere): così un account Kick non si fonde per sbaglio con un account Twitch con la stessa mail.
function internalEmail(platform, id) {
	return `${platform}-${String(id).toLowerCase().replace(/[^a-z0-9_-]/g, '')}@login.prime-broadcaster.invalid`;
}

async function supabaseSession(env, platform, profile) {
	const email = internalEmail(platform, profile.id);
	const meta = {
		platform,
		platform_id: String(profile.id),
		name: profile.login,
		preferred_username: profile.login,
		nickname: profile.display,
		full_name: profile.display,
		avatar_url: profile.avatar || '',
		channel_id: profile.channelId || '',
	};
	// questi li scrive solo il server (l'utente non può cambiarli): servono per riconoscere i registi
	const appMeta = { platform, platform_login: String(profile.login || '').toLowerCase(), platform_id: String(profile.id) };
	// 1) crea l'utente (se c'è già, va bene così)
	const created = await fetch(`${env.SUPABASE_URL}/auth/v1/admin/users`, {
		method: 'POST',
		headers: adminHeaders(env),
		body: JSON.stringify({ email, email_confirm: true, user_metadata: meta, app_metadata: appMeta }),
	});
	if (!created.ok && created.status !== 422) throw new Error('creazione utente: ' + (await created.text()).slice(0, 200));
	// 2) collegamento monouso per entrare
	const link = await fetch(`${env.SUPABASE_URL}/auth/v1/admin/generate_link`, {
		method: 'POST',
		headers: adminHeaders(env),
		body: JSON.stringify({ type: 'magiclink', email }),
	});
	if (!link.ok) throw new Error('collegamento: ' + (await link.text()).slice(0, 200));
	const lj = await link.json();
	const hashed = lj.hashed_token || (lj.properties && lj.properties.hashed_token);
	const uid = lj.id || (lj.user && lj.user.id);
	if (!hashed) throw new Error('collegamento senza codice');
	// 3) nome e immagine aggiornati (se sono cambiati su Kick/YouTube)
	if (uid && created.status === 422) {
		await fetch(`${env.SUPABASE_URL}/auth/v1/admin/users/${uid}`, {
			method: 'PUT',
			headers: adminHeaders(env),
			body: JSON.stringify({ user_metadata: meta, app_metadata: appMeta }),
		}).catch(() => {});
	}
	// 4) sessione vera (access + refresh token), come dopo l'accesso con Twitch
	const ver = await fetch(`${env.SUPABASE_URL}/auth/v1/verify`, {
		method: 'POST',
		headers: { apikey: env.SUPABASE_KEY, 'content-type': 'application/json' },
		body: JSON.stringify({ type: 'magiclink', token_hash: hashed }),
	});
	if (!ver.ok) throw new Error('sessione: ' + (await ver.text()).slice(0, 200));
	return ver.json();
}

// --- profilo sulla piattaforma ----------------------------------------------------------------------

async function kickProfile(token) {
	const h = { authorization: `Bearer ${token}`, accept: 'application/json' };
	const u = await fetch('https://api.kick.com/public/v1/users', { headers: h });
	if (!u.ok) throw new Error('profilo Kick: ' + u.status);
	const user = ((await u.json()).data || [])[0];
	if (!user) throw new Error('profilo Kick vuoto');
	let slug = '';
	try {
		const c = await fetch('https://api.kick.com/public/v1/channels', { headers: h });
		if (c.ok) slug = (((await c.json()).data || [])[0] || {}).slug || '';
	} catch (e) {}
	return {
		id: user.user_id,
		login: (slug || user.name || '').toLowerCase(),
		display: user.name || slug,
		avatar: user.profile_picture || '',
		channelId: String(user.user_id),
	};
}

async function youtubeProfile(token) {
	const r = await fetch('https://www.googleapis.com/youtube/v3/channels?part=snippet&mine=true', {
		headers: { authorization: `Bearer ${token}` },
	});
	if (!r.ok) throw new Error('canale YouTube: ' + r.status + ' ' + (await r.text()).slice(0, 200));
	const ch = ((await r.json()).items || [])[0];
	if (!ch) throw new Error('NO_CHANNEL');
	const sn = ch.snippet || {};
	const handle = (sn.customUrl || '').replace(/^@/, '');
	return {
		id: ch.id,
		login: handle.toLowerCase() || ch.id,
		display: sn.title || handle || 'YouTube',
		avatar: (sn.thumbnails && (sn.thumbnails.medium || sn.thumbnails.default) || {}).url || '',
		channelId: ch.id,
	};
}

// Nome dell'account e codice per ricevere le donazioni in tempo reale
async function streamlabsProfile(token) {
	const h = { authorization: `Bearer ${token}`, accept: 'application/json', 'x-requested-with': 'XMLHttpRequest' };
	const s = await fetch('https://streamlabs.com/api/v2.0/socket/token', { headers: h });
	const sj = await s.json().catch(() => ({}));
	// finché Streamlabs non approva l'app per tutti, risponde 401/403 a chi non è tra gli utenti autorizzati (massimo 10)
	if (s.status === 401 || s.status === 403) {
		console.log('streamlabs socket/token', s.status, JSON.stringify(sj).slice(0, 300));
		throw new Error('SL_NOT_ALLOWED');
	}
	if (!s.ok || !sj.socket_token) throw new Error('codice delle donazioni: ' + s.status);
	let u = {};
	try {
		const r = await fetch('https://streamlabs.com/api/v2.0/user', { headers: h });
		if (r.ok) u = await r.json();
	} catch (e) {}
	const own = u.streamlabs || {};
	const tw = u.twitch || u.youtube || {};
	const display = String(own.display_name || tw.display_name || tw.title || tw.name || '');
	return { id: String(own.id || ''), login: display.toLowerCase(), display, avatar: '', channelId: '', socket: sj.socket_token };
}

// --- passi dell'accesso -----------------------------------------------------------------------------

export async function loginRoute(request, env, url, parts, deps) {
	const { json, error } = deps;
	// POST /v1/login/finish  { code, verifier }
	if (parts[2] === 'finish' && request.method === 'POST') {
		const b = await request.json().catch(() => null);
		if (!b || !/^[A-Za-z0-9_-]{20,80}$/.test(String(b.code || ''))) return error(400, 'codice non valido');
		const key = `_login/${b.code}.json`;
		const o = await env.FILES.get(key);
		if (!o) return error(404, 'accesso scaduto: riprova');
		const saved = JSON.parse(await o.text());
		await env.FILES.delete(key);
		if (Date.now() - saved.t > LOGIN_TTL) return error(410, 'accesso scaduto: riprova');
		if ((await sha256b64(String(b.verifier || ''))) !== saved.challenge) return error(403, 'accesso non valido');
		if (!saved.session) return json({ link: true, platform: saved.platform, platform_tokens: saved.tokens, platform_profile: saved.profile });
		return json({ ...saved.session, platform: saved.platform, platform_tokens: saved.tokens, platform_profile: saved.profile });
	}

	const platform = parts[2];
	const p = PLATFORMS[platform];
	if (!p) return error(404, 'piattaforma sconosciuta');

	// GET /v1/login/<p>/ready  ->  { ready }: il server ha le chiavi di questa piattaforma?
	if (parts[3] === 'ready') return json({ ready: !!(p.id(env) && p.secret(env) && env.SUPABASE_SECRET_KEY) });

	// GET /v1/login/<p>/start?challenge=...&redirect=...
	if (parts[3] === 'start') {
		if (!p.id(env) || !p.secret(env) || !env.SUPABASE_SECRET_KEY)
			return page('Accesso non ancora attivo', `L'accesso con ${p.name} non è ancora configurato sul server di Prime Broadcaster.`);
		const challenge = url.searchParams.get('challenge') || '';
		const redirect = url.searchParams.get('redirect') || '';
		if (!/^[A-Za-z0-9_-]{43}$/.test(challenge) || !allowedRedirect(redirect)) return page('Richiesta non valida', 'Riapri l\'accesso dall\'app.');
		const verifier = randomString(48);
		// link=1: solo collegare la piattaforma a un account che c'è già (multistream, chat unificata):
		// niente utente Prime Broadcaster nuovo, tornano solo i token della piattaforma
		const link = !!p.linkOnly || url.searchParams.get('link') === '1';
		const state = await seal(env, { platform, challenge, redirect, verifier, link, t: Date.now() });
		const auth = new URL(p.authorize);
		const params = {
			response_type: 'code',
			client_id: p.id(env),
			redirect_uri: callbackUrl(url, platform),
			scope: p.scope,
			state,
			code_challenge: await sha256b64(verifier),
			code_challenge_method: 'S256',
			...p.extra,
		};
		for (const [k, v] of Object.entries(params)) auth.searchParams.set(k, v);
		return Response.redirect(auth.toString(), 302);
	}

	// GET /v1/login/<p>/callback?code=...&state=...
	if (parts[3] === 'callback') {
		const st = await unseal(env, url.searchParams.get('state') || '');
		if (!st || st.platform !== platform || Date.now() - st.t > LOGIN_TTL || !allowedRedirect(st.redirect))
			return page('Accesso scaduto', 'Torna nell\'app e riprova.');
		const back = (params) => Response.redirect(withParams(st.redirect, params), 302);
		const code = url.searchParams.get('code');
		if (!code) return back({ error_description: 'Accesso annullato.' });
		try {
			const form = new URLSearchParams({
				grant_type: 'authorization_code',
				client_id: p.id(env),
				client_secret: p.secret(env),
				redirect_uri: callbackUrl(url, platform),
				code,
				code_verifier: st.verifier,
			});
			const tr = await fetch(p.token, { method: 'POST', body: form, headers: { accept: 'application/json' } });
			const tj = await tr.json().catch(() => ({}));
			if (!tr.ok || !tj.access_token) throw new Error(`token ${p.name}: ${tr.status} ${JSON.stringify(tj).slice(0, 200)}`);
			const profile = platform === 'kick' ? await kickProfile(tj.access_token)
				: platform === 'streamlabs' ? await streamlabsProfile(tj.access_token) : await youtubeProfile(tj.access_token);
			const session = st.link ? null : await supabaseSession(env, platform, profile);
			// Kick: iscrizione subito a chat ed eventi del canale (se non va, si riprova quando si apre la chat)
			if (platform === 'kick') {
				// canale conosciuto: solo per questi la chat iscrive da sola gli eventi di Kick
				const uid = (session && session.user && session.user.id) || '';
				await env.FILES.put(`_kick/${profile.channelId}`, '1', { customMetadata: { u: uid } }).catch(() => {});
				await ensureKickSubscriptions(env, profile.channelId).catch(() => {});
			}
			const pbcode = randomString(32);
			await env.FILES.put(
				`_login/${pbcode}.json`,
				JSON.stringify({
					t: Date.now(),
					challenge: st.challenge,
					platform,
					session,
					profile,
					tokens: {
						access_token: tj.access_token,
						refresh_token: tj.refresh_token || '',
						expires_at: Math.floor(Date.now() / 1000) + Number(tj.expires_in || 3600),
						scope: tj.scope || p.scope,
					},
				}),
			);
			return back({ pbcode, platform });
		} catch (e) {
			const msg = String(e.message || e);
			if (msg === 'NO_CHANNEL')
				return back({ error_description: 'Questo account Google non ha un canale YouTube: crealo su youtube.com e riprova.' });
			if (msg === 'SL_NOT_ALLOWED')
				return back({ error_description: 'Streamlabs non permette ancora il collegamento a questo account. Per ora premi di nuovo «Collega» e scegli «Non funziona: incollo il codice».' });
			return back({ error_description: `Accesso con ${p.name} non riuscito (${msg.slice(0, 160)})` });
		}
	}
	return error(404, 'non trovato');
}

// Rinnovo dei token di Kick (il segreto resta qui). Con accesso Prime Broadcaster.
//   POST /v1/oauth/kick/token  { refresh_token }
export async function kickRefresh(request, env, deps) {
	const { error } = deps;
	if (!env.KICK_CLIENT_ID || !env.KICK_CLIENT_SECRET) return error(501, 'Kick non configurato sul server');
	const b = await request.json().catch(() => null);
	if (!b || typeof b.refresh_token !== 'string') return error(400, 'richiesta non valida');
	const form = new URLSearchParams({
		grant_type: 'refresh_token',
		client_id: env.KICK_CLIENT_ID,
		client_secret: env.KICK_CLIENT_SECRET,
		refresh_token: b.refresh_token,
	});
	const r = await fetch(PLATFORMS.kick.token, { method: 'POST', body: form });
	return new Response(await r.text(), { status: r.status, headers: { 'Content-Type': 'application/json' } });
}

// Ultime donazioni di Streamlabs (quelle arrivate con OBS chiuso). Il rinnovo del permesso si fa qui: il segreto
// resta sul server e il codice nuovo si salva nell'account.
//   GET /v1/streamlabs/donations  ->  { data: [...] }
export async function streamlabsDonations(env, uid, deps) {
	const { json, error } = deps;
	const key = `_secret/${uid}/sl`;
	const o = await env.FILES.get(key);
	let link = null;
	try { link = o ? JSON.parse(await o.text()) : null; } catch (e) {}
	if (!link || !link.access) return json({ data: [] }); // collegato incollando il codice: niente storico
	const now = Math.floor(Date.now() / 1000);
	if (Number(link.exp || 0) < now + 60 && link.refresh && env.STREAMLABS_CLIENT_ID) {
		const r = await fetch(PLATFORMS.streamlabs.token, {
			method: 'POST',
			headers: { accept: 'application/json' },
			body: new URLSearchParams({
				grant_type: 'refresh_token',
				client_id: env.STREAMLABS_CLIENT_ID,
				client_secret: env.STREAMLABS_CLIENT_SECRET,
				redirect_uri: 'https://prime-broadcaster-files.killitaly.workers.dev/v1/login/streamlabs/callback',
				refresh_token: link.refresh,
			}),
		});
		const j = await r.json().catch(() => ({}));
		if (r.ok && j.access_token) {
			link = { ...link, access: j.access_token, refresh: j.refresh_token || link.refresh, exp: now + Number(j.expires_in || 3600) };
			await env.FILES.put(key, JSON.stringify(link));
		}
	}
	const r = await fetch('https://streamlabs.com/api/v2.0/donations?limit=100', {
		headers: { authorization: `Bearer ${link.access}`, accept: 'application/json', 'x-requested-with': 'XMLHttpRequest' },
	});
	const j = await r.json().catch(() => ({}));
	if (!r.ok) return error(502, 'Streamlabs: ' + r.status);
	// solo quello che si vede nel feed: niente email di chi dona
	const data = (Array.isArray(j.data) ? j.data : []).map((d) => ({
		id: d.donation_id, name: d.name, amount: d.amount, currency: d.currency, message: d.message, at: d.created_at,
	}));
	return json({ data });
}

// Pulizia dei codici d'accesso non usati (dal cron giornaliero)
export async function cleanLogins(env) {
	let cursor;
	do {
		const pg = await env.FILES.list({ prefix: '_login/', cursor, limit: 1000 });
		const old = pg.objects.filter((o) => Date.now() - new Date(o.uploaded).getTime() > LOGIN_TTL).map((o) => o.key);
		if (old.length) await env.FILES.delete(old);
		cursor = pg.truncated ? pg.cursor : undefined;
	} while (cursor);
}
