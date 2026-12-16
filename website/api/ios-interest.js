import {createStore} from '../backend/store.mjs';
import {sameOrigin,clientIp,json,readBody} from '../backend/http.mjs';

export function createInterestHandler(storeFactory=createStore) {
  return async function handler(req,res) {
    // Old forms may still submit. Reject them before reading personal data or opening storage.
    if(req.method!=='DELETE') {res.setHeader('Allow','DELETE');return json(res,405,{ok:false,error:'method_not_allowed'});}
    if(!sameOrigin(req))return json(res,403,{ok:false,error:'origin_not_allowed'});
    let body;
    try {body=await readBody(req);}catch(error){return json(res,error.status || 400,{ok:false,error:'invalid_request'});}
    if(body.nonce!==undefined && (typeof body.nonce!=='string' || !/^[a-f0-9]{64}$/.test(body.nonce)))return json(res,400,{ok:false,error:'invalid_request'});
    if(typeof body.receipt!=='string' || !/^[a-f0-9]{64}\.[a-f0-9]{64}$/.test(body.receipt))return json(res,400,{ok:false,error:'invalid_request'});
    try {
      const store=storeFactory();
      if(!await store.rateLimit(clientIp(req),'withdraw'))return json(res,429,{ok:false,error:'try_later'});
      await store.withdraw(body.receipt);
      return json(res,200,{ok:true});
    }catch {return json(res,503,{ok:false,error:'temporarily_unavailable'});}
  };
}
export default createInterestHandler();
