import {spawnSync} from 'node:child_process';
import {fileURLToPath} from 'node:url';
import {existsSync} from 'node:fs';
import {dirname} from 'node:path';
import ffmpeg from 'ffmpeg-static';
import {chromium} from 'playwright-core';
const [task,...args]=process.argv.slice(2);
if(task==='check'){
 const version=spawnSync(ffmpeg,['-version'],{encoding:'utf8'});
 if(version.error)throw version.error;
 if(version.status!==0)throw new Error(version.stderr);
 if(typeof chromium.launch!=='function')throw new Error('Playwright Chromium runtime unavailable.');
 console.log('Playwright core resolves from website dependencies');
 console.log(version.stdout.split('\n')[0]);
 process.exit(0);
}
if(!['snapshot','story'].includes(task))throw new Error('Use check, snapshot or story, followed by the upstream helper arguments.');
const cwd=fileURLToPath(new URL('../',import.meta.url));
const script=fileURLToPath(new URL(`../../.agents/skills/unslop/scripts/${task}.mjs`,import.meta.url));
if(!existsSync(script))throw new Error('Install the repository Unslop skill first. See ../.agents/skills/README.md.');
const result=spawnSync(process.execPath,[script,...args],{cwd,stdio:'inherit',env:{...process.env,PATH:`${dirname(ffmpeg)}:${process.env.PATH??''}`} });
if(result.error)throw result.error;
process.exit(result.status??1);
