// A small relay, so agents in the cloud can reach OpenAir on a phone. No libraries: node relay/server.mjs
// The phone calls out and waits here for work; nothing connects in to the phone.
// PHONE_KEY: a long random text, also entered in OpenAir under Agents. PORT: default 8080.
// Put it behind HTTPS. Agents use https://your-relay/mcp with the key OpenAir made for them; the phone checks that key.
import http from 'node:http';
import { createHash, randomUUID, timingSafeEqual } from 'node:crypto';

const PHONE_KEY = process.env.PHONE_KEY || '', PORT = Number(process.env.PORT ?? 8080), MAX = 1024 * 1024;
if (PHONE_KEY.length < 24) { console.error('Set PHONE_KEY to a random text of 24 characters or more.'); process.exit(1); }
const hash = s => createHash('sha256').update(s).digest();
const waiting = [], jobs = [], open = new Map();
let lastSeen = 0;
const PASS = ['authorization', 'content-type', 'accept', 'mcp-protocol-version', 'mcp-method', 'mcp-name', 'mcp-session-id', 'origin'];

const send = (res, status, body, headers = {}) => { if (!res.headersSent && !res.destroyed) { res.writeHead(status, { 'content-type': 'application/json', 'cache-control': 'no-store', ...headers }); res.end(body); } };
async function read(req) {
  const parts = []; let n = 0;
  for await (const p of req) { n += p.length; if (n > MAX * 8) throw new Error('too long'); parts.push(p); }
  return Buffer.concat(parts).toString('utf8');
}
function hand() {
  while (jobs.length && waiting.length) {
    const res = waiting.shift(); if (res.destroyed) continue;
    clearTimeout(res.timer); send(res, 200, JSON.stringify(jobs.shift()));
  }
}

const server = http.createServer(async (req, res) => {
  try {
    const path = req.url.split('?')[0];
    if (path === '/health') return send(res, 200, JSON.stringify({ phone: Date.now() - lastSeen < 60000 }));
    if (req.method !== 'POST') return send(res, 405, '{}', { allow: 'POST' });
    if (path.startsWith('/phone/')) {
      const key = (req.headers.authorization || '').replace(/^Bearer /i, '');
      if (!timingSafeEqual(hash(key), hash(PHONE_KEY))) return send(res, 401, '{}');
      const body = await read(req); lastSeen = Date.now();
      if (path === '/phone/next') {
        res.timer = setTimeout(() => { const i = waiting.indexOf(res); if (i >= 0) waiting.splice(i, 1); if (!res.destroyed) { res.writeHead(204); res.end(); } }, 25000);
        waiting.push(res); return hand();
      }
      if (path === '/phone/answer') {
        const a = JSON.parse(body), job = open.get(a.id);
        if (job) { open.delete(a.id); clearTimeout(job.timer); send(job.res, Number(a.status) || 500, a.body || '', a.headers && typeof a.headers === 'object' ? a.headers : {}); }
        return send(res, 200, '{}');
      }
    }
    if (path === '/mcp') {
      const body = await read(req);
      if (body.length > MAX) return send(res, 413, '{}');
      if (Date.now() - lastSeen > 60000) return send(res, 503, JSON.stringify({ error: 'The phone is not connected.' }));
      if (open.size > 50) return send(res, 429, '{}');
      const id = randomUUID(), headers = { host: '127.0.0.1' };
      for (const h of PASS) if (typeof req.headers[h] === 'string') headers[h] = req.headers[h];
      open.set(id, { res, timer: setTimeout(() => { open.delete(id); send(res, 504, JSON.stringify({ error: 'The phone did not answer.' })); }, 180000) });
      jobs.push({ id, method: 'POST', headers, body, from: (req.headers['x-forwarded-for'] || req.socket.remoteAddress || '').split(',').pop().trim() });
      return hand();
    }
    send(res, 404, '{}');
  } catch { send(res, 400, '{}'); }
});
server.listen(PORT, () => console.log('OpenAir relay on port ' + server.address().port));
