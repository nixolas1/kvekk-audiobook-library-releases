import {createStore} from '../backend/store.mjs';
import {clientIp,json} from '../backend/http.mjs';
export const DOWNLOAD_URL='https://github.com/nixolas1/kvekk-audiobook-library-releases/releases/download/v2026.12.06/Kvekk-v2026.12.06.apk';
export function createDownloadHandler(storeFactory=createStore) {
  return async function handler(req,res) {
    if(!['GET','HEAD'].includes(req.method)){res.setHeader('Allow','GET, HEAD');return json(res,405,{ok:false,error:'method_not_allowed'});}
    const purpose=`${req.headers.purpose || ''} ${req.headers['sec-purpose'] || ''}`;
    if(req.method==='GET' && !/prefetch|prerender/i.test(purpose)) {
      try {await storeFactory().countDownload(clientIp(req));} catch { /* Counting must never prevent the download. No personal-data logs. */ }
    }
    res.setHeader('Cache-Control','no-store');
    res.setHeader('Location',DOWNLOAD_URL);
    res.setHeader('Referrer-Policy','no-referrer');
    res.statusCode=302;res.end();
  };
}
export default createDownloadHandler();
