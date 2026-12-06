// Private local maintenance only. NEVER stage or expose as a public API route.
import {writeFile} from 'node:fs/promises';
import {resolve,isAbsolute} from 'node:path';
import {fileURLToPath} from 'node:url';
import {createStore,PREFIX} from './store.mjs';
const store=createStore();
const [action,destination]=process.argv.slice(2);
if(action==='counts') {
  const raw=await store.command(['HGETALL',`${PREFIX}download:counts`]);
  const counts=Array.isArray(raw) ? Object.fromEntries(Array.from({length:raw.length/2},(_,i)=>[raw[2*i],Number(raw[2*i+1])])) : raw;
  const anonymous=Number(await store.command(['HGET',`${PREFIX}ios:interest-counts`,'anonymousTotal'])||0);
  let cursor='0'; const subscribers=new Set();
  do {const batch=await store.command(['SCAN',cursor,'MATCH',`${PREFIX}ios:subscriber:*`,'COUNT','100']);cursor=String(batch[0]);for(const key of batch[1])subscribers.add(key);} while(cursor!=='0');
  console.log(JSON.stringify({download_link_uses:counts,anonymous_interest_registrations:anonymous,current_unverified_email_opt_in_records:subscribers.size},null,2));
} else if(action==='export') {
  const repository=fileURLToPath(new URL('../../',import.meta.url));
  const path=destination && resolve(destination);
  if(!destination || !isAbsolute(destination) || path===repository.slice(0,-1) || path.startsWith(repository))throw new Error('Choose an absolute private output path outside the repository');
  const records=[];let cursor='0';
  do {
    const scan=await store.command(['SCAN',cursor,'MATCH',`${PREFIX}ios:subscriber:*`,'COUNT','100']);
    cursor=String(scan[0]);
    for(const key of scan[1]) {
      const saved=await store.command(['GET',key]);
      if(saved) {const {receiptHash,...record}=JSON.parse(saved);records.push(record);}
    }
  }while(cursor!=='0');
  await writeFile(path,JSON.stringify(records,null,2)+'\n',{mode:0o600,flag:'wx'});
  console.log(`Exported ${records.length} private opt-in records. No email was sent.`);
} else throw new Error('Usage: owner.mjs counts | export /absolute/private/file.json');
