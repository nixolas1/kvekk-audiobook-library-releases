import {createStore} from '../backend/store.mjs';
import {sameOrigin,clientIp,json,readBody,normalizeEmail} from '../backend/http.mjs';

export function createInterestHandler(storeFactory=createStore) {
  return async function handler(req,res) {
    if(!['POST','DELETE'].includes(req.method)) {res.setHeader('Allow','POST, DELETE');return json(res,405,{ok:false,error:'method_not_allowed'});}
    if(!sameOrigin(req))return json(res,403,{ok:false,error:'origin_not_allowed'});
    let body;
    try {body=await readBody(req);}catch(error){return json(res,error.status || 400,{ok:false,error:'invalid_request'});}
    // Honeypot success deliberately records nothing; ordinary validated submissions never fake storage success.
    if(req.method==='POST' && typeof body.website==='string' && body.website.trim())return json(res,200,{ok:true});
    const anonymous=req.method==='POST' && body.anonymous===true;
    if(anonymous && (body.email!==undefined || body.consent===true || typeof body.nonce!=='string' || !/^[a-f0-9]{64}$/.test(body.nonce)))return json(res,400,{ok:false,error:'invalid_request'});
    const email=req.method==='POST' && !anonymous ? normalizeEmail(body.email) : null;
    if(req.method==='POST' && !anonymous && (!email || body.consent!==true || (body.website!==undefined && typeof body.website!=='string')))return json(res,400,{ok:false,error:'email_and_consent_required'});
    if(body.nonce!==undefined && (typeof body.nonce!=='string' || !/^[a-f0-9]{64}$/.test(body.nonce)))return json(res,400,{ok:false,error:'invalid_request'});
    if(req.method==='DELETE' && (typeof body.receipt!=='string' || !/^[a-f0-9]{64}\.[a-f0-9]{64}$/.test(body.receipt)))return json(res,400,{ok:false,error:'invalid_request'});
    try {
      const store=storeFactory();
      if(!await store.rateLimit(clientIp(req),req.method==='POST'?(anonymous?'anonymous':'signup'):'withdraw'))return json(res,429,{ok:false,error:'try_later'});
      if(req.method==='DELETE') {const removed=await store.withdraw(body.receipt);return json(res,200,{ok:true,removed});}
      if(anonymous) {await store.registerAnonymous(body.nonce);return json(res,200,{ok:true,kind:'anonymous'});}
      const receipt=await store.subscribe(email,body.receipt,new Date(),body.nonce);
      return json(res,200,{ok:true,receipt,kind:'email'});
    }catch {return json(res,503,{ok:false,error:'temporarily_unavailable'});}
  };
}
export default createInterestHandler();
