// Run AFTER the static Astro build. Only these reviewed backend files enter dist.
import {cp,mkdir,writeFile,access,readdir,rm} from 'node:fs/promises';
import {fileURLToPath} from 'node:url';
const website=new URL('../',import.meta.url);
const dist=new URL('dist/',website);
await access(new URL('index.html',dist));
// Vercel link can generate a local env file; it must never enter an upload/archive.
for(const name of await readdir(dist))if(name.startsWith('.env'))await rm(new URL(name,dist),{recursive:true,force:true});
await mkdir(new URL('api/',dist),{recursive:true});
await mkdir(new URL('backend/',dist),{recursive:true});
for(const file of ['ios-interest.js','download.js'])await cp(new URL(`api/${file}`,website),new URL(`api/${file}`,dist));
for(const file of ['store.mjs','http.mjs'])await cp(new URL(`backend/${file}`,website),new URL(`backend/${file}`,dist));
const newline = String.fromCharCode(10);
await writeFile(new URL('package.json',dist),JSON.stringify({name:'kvekk-deployment',private:true,type:'module'})+newline);
const config = {
  functions: {'api/*.js': {maxDuration:10}},
  routes: [
    {src:'/backend(?:/.*)?',status:404},
    {src:'/package[.]json',status:404},
    {src:'/(?:index|about|privacy|play-privacy|ios|features|faq)[.]md',headers:{'Content-Type':'text/markdown; charset=utf-8','X-Robots-Tag':'noindex, follow'},continue:true},
    {src:'/llms(?:-full)?[.]txt',headers:{'Content-Type':'text/plain; charset=utf-8'},continue:true},
    {handle:'filesystem'},
  ],
};
await writeFile(new URL('vercel.json',dist),JSON.stringify(config,null,2)+newline);
console.log(`Staged two dependency-free API routes and Markdown headers in ${fileURLToPath(dist)} (no credentials).`);
