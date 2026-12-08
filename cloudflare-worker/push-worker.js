/**
 * MyTuring Push Worker (Cloudflare Workers, gratis).
 *
 * Mengirim notifikasi push (FCM) ke rider lain saat ada chat, undangan interkom, atau peringatan rombongan,
 * sehingga aplikasi tidak perlu menjaga koneksi di latar belakang.
 *
 * Alur: aplikasi menulis ke Firebase seperti biasa, lalu memanggil  POST /push  dengan ID token Firebase.
 * Worker memverifikasi token, memastikan pengirim memang pemilik riderId ("from"), mencari token FCM penerima di
 * Realtime Database (node `fcm/<riderId>`, tidak bisa dibaca klien), lalu mengirim pesan data via FCM HTTP v1.
 *
 * Pengaturan (Cloudflare Dashboard > Worker > Settings > Variables and Secrets):
 *   FIREBASE_SERVICE_ACCOUNT  (Secret)  isi lengkap file JSON service account Firebase
 *   DB_URL                    (Text)    contoh: https://myturing-a040e-default-rtdb.asia-southeast1.firebasedatabase.app
 *   (opsional) ALLOWED_PROJECT (Text)   project id Firebase; default diambil dari service account
 */

const ID_RE = /^[A-Za-z0-9_-]{3,64}$/;
const ROOM_RE = /^[A-Za-z0-9]{6,20}$/;
const JWKS_URL = 'https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com';
const MAX_TEXT = 120;
const MAX_ROOM_RECIPIENTS = 30;

// Batas per isolate (pelindung dasar dari spam; bukan jaminan mutlak)
const RATE = new Map();
function allow(key, limit, windowMs) {
  const now = Date.now();
  const e = RATE.get(key);
  if (!e || now > e.reset) { RATE.set(key, { n: 1, reset: now + windowMs }); return true; }
  e.n += 1;
  if (RATE.size > 5000) { for (const [k, v] of RATE) if (now > v.reset) RATE.delete(k); }
  return e.n <= limit;
}

const json = (obj, status = 200) =>
  new Response(JSON.stringify(obj), { status, headers: { 'content-type': 'application/json' } });

// ---------------------------------------------------------------- util base64url / pem
export function b64urlToBytes(s) {
  s = s.replace(/-/g, '+').replace(/_/g, '/');
  while (s.length % 4) s += '=';
  const bin = atob(s);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}
export function bytesToB64url(bytes) {
  let bin = '';
  for (const b of bytes) bin += String.fromCharCode(b);
  return btoa(bin).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}
const strToB64url = (s) => bytesToB64url(new TextEncoder().encode(s));
export function pemToDer(pem) {
  const b64 = pem.replace(/-----[^-]+-----/g, '').replace(/\s+/g, '');
  const bin = atob(b64);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out.buffer;
}

// ---------------------------------------------------------------- verifikasi ID token Firebase
let jwksCache = { keys: null, exp: 0 };
async function getJwks(fetchFn = fetch) {
  if (jwksCache.keys && Date.now() < jwksCache.exp) return jwksCache.keys;
  const r = await fetchFn(JWKS_URL);
  if (!r.ok) throw new Error('jwks');
  const body = await r.json();
  jwksCache = { keys: body.keys, exp: Date.now() + 60 * 60 * 1000 };
  return body.keys;
}

export async function verifyIdToken(token, projectId, jwksProvider = getJwks) {
  const parts = token.split('.');
  if (parts.length !== 3) throw new Error('format');
  const header = JSON.parse(new TextDecoder().decode(b64urlToBytes(parts[0])));
  const payload = JSON.parse(new TextDecoder().decode(b64urlToBytes(parts[1])));
  if (header.alg !== 'RS256') throw new Error('alg');
  const keys = await jwksProvider();
  const jwk = keys.find((k) => k.kid === header.kid);
  if (!jwk) throw new Error('kid');
  const key = await crypto.subtle.importKey('jwk', jwk, { name: 'RSASSA-PKCS1-v1_5', hash: 'SHA-256' }, false, ['verify']);
  const ok = await crypto.subtle.verify(
    'RSASSA-PKCS1-v1_5', key, b64urlToBytes(parts[2]), new TextEncoder().encode(parts[0] + '.' + parts[1])
  );
  if (!ok) throw new Error('signature');
  const now = Math.floor(Date.now() / 1000);
  if (payload.aud !== projectId) throw new Error('aud');
  if (payload.iss !== 'https://securetoken.google.com/' + projectId) throw new Error('iss');
  if (!payload.sub || typeof payload.sub !== 'string') throw new Error('sub');
  if (!payload.exp || payload.exp < now - 30) throw new Error('exp');
  if (payload.iat && payload.iat > now + 300) throw new Error('iat');
  return payload.sub; // uid
}

// ---------------------------------------------------------------- akses Google (service account)
let tokenCache = { token: null, exp: 0 };
export async function googleAccessToken(sa, fetchFn = fetch) {
  if (tokenCache.token && Date.now() < tokenCache.exp - 60_000) return tokenCache.token;
  const now = Math.floor(Date.now() / 1000);
  const head = strToB64url(JSON.stringify({ alg: 'RS256', typ: 'JWT' }));
  const claim = strToB64url(JSON.stringify({
    iss: sa.client_email,
    scope: [
      'https://www.googleapis.com/auth/firebase.messaging',
      'https://www.googleapis.com/auth/firebase.database',
      'https://www.googleapis.com/auth/userinfo.email',
    ].join(' '),
    aud: 'https://oauth2.googleapis.com/token',
    iat: now,
    exp: now + 3600,
  }));
  const key = await crypto.subtle.importKey(
    'pkcs8', pemToDer(sa.private_key), { name: 'RSASSA-PKCS1-v1_5', hash: 'SHA-256' }, false, ['sign']
  );
  const sig = await crypto.subtle.sign('RSASSA-PKCS1-v1_5', key, new TextEncoder().encode(head + '.' + claim));
  const assertion = head + '.' + claim + '.' + bytesToB64url(new Uint8Array(sig));
  const r = await fetchFn('https://oauth2.googleapis.com/token', {
    method: 'POST',
    headers: { 'content-type': 'application/x-www-form-urlencoded' },
    body: 'grant_type=' + encodeURIComponent('urn:ietf:params:oauth:grant-type:jwt-bearer') + '&assertion=' + assertion,
  });
  if (!r.ok) throw new Error('oauth ' + r.status);
  const j = await r.json();
  tokenCache = { token: j.access_token, exp: Date.now() + (j.expires_in || 3600) * 1000 };
  return tokenCache.token;
}

async function dbGet(env, at, path) {
  const r = await fetch(`${env.DB_URL.replace(/\/+$/, '')}/${path}.json?access_token=${at}`);
  if (!r.ok) throw new Error('db ' + r.status);
  return r.json();
}
async function dbDelete(env, at, path) {
  await fetch(`${env.DB_URL.replace(/\/+$/, '')}/${path}.json?access_token=${at}`, { method: 'DELETE' });
}

// ---------------------------------------------------------------- FCM
async function sendFcm(sa, at, fcmToken, data, ttlSec) {
  const r = await fetch(`https://fcm.googleapis.com/v1/projects/${sa.project_id}/messages:send`, {
    method: 'POST',
    headers: { authorization: 'Bearer ' + at, 'content-type': 'application/json' },
    body: JSON.stringify({
      message: { token: fcmToken, data, android: { priority: 'HIGH', ttl: ttlSec + 's' } },
    }),
  });
  if (r.ok) return 'ok';
  const t = await r.text();
  if (r.status === 404 || /UNREGISTERED|NOT_FOUND|INVALID_ARGUMENT/.test(t)) return 'dead';
  return 'error';
}

function clean(s, n) {
  return String(s ?? '').replace(/[\u0000-\u001f\u007f]/g, ' ').trim().slice(0, n);
}

// ---------------------------------------------------------------- handler
async function handle(request, env) {
  const url = new URL(request.url);
  if (url.pathname === '/' && request.method === 'GET') return json({ ok: true, service: 'myturing-push' });
  if (url.pathname !== '/push' || request.method !== 'POST') return json({ ok: false, error: 'not_found' }, 404);
  if (!env.FIREBASE_SERVICE_ACCOUNT || !env.DB_URL) return json({ ok: false, error: 'not_configured' }, 500);

  let sa;
  try { sa = JSON.parse(env.FIREBASE_SERVICE_ACCOUNT); } catch { return json({ ok: false, error: 'bad_service_account' }, 500); }
  const projectId = env.ALLOWED_PROJECT || sa.project_id;

  const auth = request.headers.get('authorization') || '';
  const idToken = auth.startsWith('Bearer ') ? auth.slice(7) : '';
  if (!idToken) return json({ ok: false, error: 'no_token' }, 401);
  let uid;
  try { uid = await verifyIdToken(idToken, projectId); } catch (e) { return json({ ok: false, error: 'bad_token' }, 401); }

  let body;
  try { body = await request.json(); } catch { return json({ ok: false, error: 'bad_json' }, 400); }
  const kind = body.kind;
  const from = String(body.from || '');
  if (!['chat', 'invite', 'alert'].includes(kind) || !ID_RE.test(from)) return json({ ok: false, error: 'bad_request' }, 400);

  if (!allow('u:' + uid, 60, 60_000)) return json({ ok: false, error: 'rate' }, 429);

  const at = await googleAccessToken(sa);

  // Pengirim harus pemilik riderId (profil mencatat uid pemiliknya)
  const owner = await dbGet(env, at, `profiles/${from}/u`);
  if (owner !== uid) return json({ ok: false, error: 'not_owner' }, 403);
  const name = clean(await dbGet(env, at, `profiles/${from}/n`), 30) || 'Rider';

  let targets = [];
  const data = { k: kind, f: from, n: name };
  let ttl = 3600;

  if (kind === 'chat' || kind === 'invite') {
    const to = String(body.to || '');
    if (!ID_RE.test(to) || to === from) return json({ ok: false, error: 'bad_to' }, 400);
    if (!allow(`p:${uid}:${to}:${kind}`, kind === 'chat' ? 30 : 6, 60_000)) return json({ ok: false, error: 'rate' }, 429);
    targets = [to];
    if (kind === 'chat') {
      const text = clean(body.text, MAX_TEXT);
      if (!text) return json({ ok: false, error: 'empty' }, 400);
      data.m = text;
      ttl = 7 * 24 * 3600;
    } else {
      const room = String(body.room || '');
      if (!ROOM_RE.test(room)) return json({ ok: false, error: 'bad_room' }, 400);
      data.room = room;
      ttl = 600; // undangan kedaluwarsa cepat
    }
  } else {
    const room = String(body.room || '');
    if (!ROOM_RE.test(room)) return json({ ok: false, error: 'bad_room' }, 400);
    if (!allow(`a:${uid}`, 10, 60_000)) return json({ ok: false, error: 'rate' }, 429);
    const text = clean(body.text, MAX_TEXT);
    if (!text) return json({ ok: false, error: 'empty' }, 400);
    data.m = text;
    ttl = 180;
    const members = (await dbGet(env, at, `rooms/${room}?shallow=true`)) || {};
    targets = Object.keys(members).filter((k) => k !== from && k !== 'webrtc' && ID_RE.test(k)).slice(0, MAX_ROOM_RECIPIENTS);
  }

  let sent = 0;
  await Promise.all(targets.map(async (to) => {
    const tok = await dbGet(env, at, `fcm/${to}/t`);
    if (!tok || typeof tok !== 'string') return;
    const res = await sendFcm(sa, at, tok, data, ttl);
    if (res === 'ok') sent++;
    else if (res === 'dead') await dbDelete(env, at, `fcm/${to}`);
  }));
  return json({ ok: true, sent });
}

export default {
  async fetch(request, env) {
    try {
      return await handle(request, env);
    } catch (e) {
      return json({ ok: false, error: 'server' }, 500);
    }
  },
};
