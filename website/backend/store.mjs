import {createHmac, createHash, randomBytes, timingSafeEqual} from 'node:crypto';

export const PREFIX = 'kvekk:v1:';
export const RETENTION_SECONDS = 365 * 24 * 60 * 60;
const RATE_SCRIPT = `local n=redis.call('INCR',KEYS[1]); if n==1 then redis.call('EXPIRE',KEYS[1],ARGV[1]) end; return n`;
const ANONYMOUS_SCRIPT = `if redis.call('SET',KEYS[1],ARGV[1],'NX','EX',ARGV[2]) then redis.call('HINCRBY',KEYS[2],'anonymousTotal',1); return 1 end; return 0`;
const CLICK_SCRIPT = `if redis.call('SET',KEYS[1],'1','NX','EX',60) then redis.call('HINCRBY',KEYS[2],'total',1); redis.call('HINCRBY',KEYS[2],ARGV[1],1); return 1 end; return 0`;

export function createStore(env = process.env, fetcher = fetch) {
  const url = env.UPSTASH_REDIS_REST_URL || env.KV_REST_API_URL;
  const token = env.UPSTASH_REDIS_REST_TOKEN || env.KV_REST_API_TOKEN;
  const secret = env.KVEKK_SIGNUP_SECRET;
  if (!url || !token) throw new Error('Storage unavailable');
  const endpoint = new URL(url);
  if (endpoint.protocol !== 'https:' || endpoint.username || endpoint.password || !endpoint.hostname.endsWith('.upstash.io')) throw new Error('Storage unavailable');
  const digest = (value) => {
    if (!secret || secret.length < 32) throw new Error('Storage unavailable');
    return createHmac('sha256', secret).update(value).digest('hex');
  };
  async function command(args) {
    const response = await fetcher(endpoint.origin, {method:'POST', headers:{Authorization:`Bearer ${token}`, 'Content-Type':'application/json'}, body:JSON.stringify(args), signal:AbortSignal.timeout(2500)});
    if (!response.ok) throw new Error('Storage unavailable');
    const data = await response.json();
    if (data.error || !Object.hasOwn(data, 'result')) throw new Error('Storage unavailable');
    return data.result;
  }
  return {
    async rateLimit(ip, action, now = new Date()) {
      if (!ip) return false; // A real Vercel request has a trusted edge client-IP header.
      const hour = now.toISOString().slice(0,13);
      const count = await command(['EVAL',RATE_SCRIPT,'1',`${PREFIX}limit:${action}:${digest(`${hour}:${ip}`)}`,'3600']);
      return Number(count) <= (['signup','anonymous'].includes(action) ? 5 : 15);
    },
    async registerAnonymous(nonce, now = new Date()) {
      if (typeof nonce !== 'string' || !/^[a-f0-9]{64}$/.test(nonce)) throw new Error('Invalid browser nonce');
      const id = createHash('sha256').update(`anonymous:${nonce}`).digest('hex');
      const record = {registeredAt:now.toISOString(), source:'kvekk-website', expiresAt:new Date(now.getTime()+RETENTION_SECONDS*1000).toISOString()};
      const result = await command(['EVAL',ANONYMOUS_SCRIPT,'2',`${PREFIX}ios:anonymous:${id}`,`${PREFIX}ios:interest-counts`,JSON.stringify(record),String(RETENTION_SECONDS)]);
      if (result !== 0 && result !== 1) throw new Error('Storage unavailable');
    },
    async subscribe(email, existingReceipt, now = new Date(), nonce) {
      const id = digest(`email:${email}`);
      const random = typeof nonce === 'string' && /^[a-f0-9]{64}$/.test(nonce) ? nonce : randomBytes(32).toString('hex');
      const receipt = typeof existingReceipt === 'string' && /^[a-f0-9]{64}\.[a-f0-9]{64}$/.test(existingReceipt) && existingReceipt.startsWith(`${id}.`) ? existingReceipt : `${id}.${random}`;
      const record = {email, consent:true, consentedAt:now.toISOString(), consentVersion:'ios-launch-v1', source:'kvekk-website', expiresAt:new Date(now.getTime()+RETENTION_SECONDS*1000).toISOString(), receiptHash:digest(`receipt:${receipt}`)};
      // NX preserves the original consent timestamp and avoids leaking whether an address already exists.
      const saved = await command(['SET',`${PREFIX}ios:subscriber:${id}`,JSON.stringify(record),'NX','EX',String(RETENTION_SECONDS)]);
      if (saved !== 'OK' && saved !== null) throw new Error('Storage unavailable');
      // A duplicate receives an indistinguishable fresh receipt that cannot remove the original signup.
      return receipt;
    },
    async withdraw(receipt) {
      if (!/^[a-f0-9]{64}\.[a-f0-9]{64}$/.test(receipt)) return false;
      const key = `${PREFIX}ios:subscriber:${receipt.split('.')[0]}`;
      const saved = await command(['GET',key]);
      if (!saved) return false;
      const record = JSON.parse(saved);
      const expected = digest(`receipt:${receipt}`);
      if (typeof record.receiptHash === 'string' && record.receiptHash.length === expected.length && timingSafeEqual(Buffer.from(record.receiptHash),Buffer.from(expected))) {
        // Compare-and-delete protects against changing the entry between GET and DEL.
        return Number(await command(['EVAL',"if redis.call('GET',KEYS[1])==ARGV[1] then return redis.call('DEL',KEYS[1]) end; return 0",'1',key,saved])) === 1;
      }
      return false;
    },
    async countDownload(ip, now = new Date()) {
      if (!ip) return;
      const day = now.toISOString().slice(0,10);
      await command(['EVAL',CLICK_SCRIPT,'2',`${PREFIX}download:recent:${digest(`${day}:${ip}`)}`,`${PREFIX}download:counts`,day]);
    },
    command,
  };
}
