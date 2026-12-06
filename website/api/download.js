import {createStore} from '../backend/store.mjs';
import {clientIp,json} from '../backend/http.mjs';

const REPO = 'nixolas1/kvekk-audiobook-library-releases';
const RELEASE_DOWNLOAD_PREFIX = `https://github.com/${REPO}/releases/download/`;
const MANIFEST_URL = `https://github.com/${REPO}/releases/latest/download/update.json`;
export const DOWNLOAD_URL = `https://github.com/${REPO}/releases/latest`;
const CACHE_TTL_MS = 5 * 60 * 1000;

let cached = {url: null, expiresAt: 0};

export function isAllowedApkUrl(url) {
  return typeof url === 'string' && url.startsWith(RELEASE_DOWNLOAD_PREFIX) && url.endsWith('.apk') && !/[\s?#]/.test(url);
}

export async function resolveLatestApkUrl(fetcher = fetch, now = () => Date.now()) {
  if (cached.url && now() < cached.expiresAt) return cached.url;
  try {
    const response = await fetcher(MANIFEST_URL, {headers: {'User-Agent': 'kvekk-website'}});
    if (response.ok) {
      const manifest = await response.json();
      if (isAllowedApkUrl(manifest?.apkUrl)) {
        cached = {url: manifest.apkUrl, expiresAt: now() + CACHE_TTL_MS};
        return cached.url;
      }
    }
  } catch { /* Fall back to last known APK or the latest releases page; never fail the download. */ }
  return cached.url || DOWNLOAD_URL;
}

export function createDownloadHandler(storeFactory = createStore, resolveUrl = resolveLatestApkUrl) {
  return async function handler(req, res) {
    if (!['GET', 'HEAD'].includes(req.method)) {res.setHeader('Allow', 'GET, HEAD'); return json(res, 405, {ok: false, error: 'method_not_allowed'});}
    const purpose = `${req.headers.purpose || ''} ${req.headers['sec-purpose'] || ''}`;
    if (req.method === 'GET' && !/prefetch|prerender/i.test(purpose)) {
      try {await storeFactory().countDownload(clientIp(req));} catch { /* Counting must never prevent the download. No personal-data logs. */ }
    }
    const target = await resolveUrl();
    res.setHeader('Cache-Control', 'no-store');
    res.setHeader('Location', isAllowedApkUrl(target) ? target : DOWNLOAD_URL);
    res.setHeader('Referrer-Policy', 'no-referrer');
    res.statusCode = 302; res.end();
  };
}
export default createDownloadHandler();
