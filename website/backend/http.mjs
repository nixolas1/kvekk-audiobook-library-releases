const ORIGINS = new Set(['https://kvekk.no','https://www.kvekk.no','https://kvekk-site.vercel.app']);
export function sameOrigin(req, env=process.env) {
  const origin = req.headers.origin;
  return typeof origin === 'string' && (ORIGINS.has(origin) || (env.VERCEL_URL && origin === `https://${env.VERCEL_URL}`));
}
export function clientIp(req) {
  // Vercel overwrites this edge header, unlike arbitrary incoming X-Forwarded-For chains.
  const ip = req.headers['x-vercel-forwarded-for'];
  return typeof ip === 'string' ? ip.split(',')[0].trim().slice(0,128) : '';
}
export function json(res,status,body) {
  res.setHeader('Cache-Control','no-store');
  res.setHeader('Content-Type','application/json; charset=utf-8');
  res.setHeader('X-Content-Type-Options','nosniff');
  res.statusCode=status;
  res.end(JSON.stringify(body));
}
export async function readBody(req) {
  if (!(req.headers['content-type'] || '').toLowerCase().startsWith('application/json')) throw Object.assign(new Error(), {status:415});
  if (Number(req.headers['content-length']) > 1024) throw Object.assign(new Error(), {status:413});
  let body=req.body;
  if (body === undefined) {
    const chunks=[]; let size=0;
    for await (const chunk of req) { size+=Buffer.byteLength(chunk); if(size>1024) throw Object.assign(new Error(),{status:413}); chunks.push(chunk); }
    body=Buffer.concat(chunks.map(c=>Buffer.from(c))).toString('utf8');
  }
  if (body === undefined || body === null) throw Object.assign(new Error(),{status:400});
  if (Buffer.byteLength(typeof body === 'string' ? body : JSON.stringify(body))>1024) throw Object.assign(new Error(),{status:413});
  if (typeof body === 'string') { try { body=JSON.parse(body); } catch { throw Object.assign(new Error(),{status:400}); } }
  if (!body || Array.isArray(body) || typeof body !== 'object') throw Object.assign(new Error(),{status:400});
  return body;
}
export function normalizeEmail(value) {
  if(typeof value !== 'string') return null;
  const email=value.trim().toLowerCase();
  if(email.length>254 || !/^[a-z0-9.!#$%&'*+/=?^_`{|}~-]+@[a-z0-9](?:[a-z0-9-]*[a-z0-9])?(?:\.[a-z0-9](?:[a-z0-9-]*[a-z0-9])?)+$/.test(email)) return null;
  const [local,domain]=email.split('@');
  if(local.length>64 || local.startsWith('.') || local.endsWith('.') || local.includes('..') || domain.split('.').some(x=>x.length>63))return null;
  return email;
}
