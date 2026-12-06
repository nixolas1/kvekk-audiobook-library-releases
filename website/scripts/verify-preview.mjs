import {chromium} from 'playwright-core';
import {mkdir,writeFile} from 'node:fs/promises';
import {existsSync} from 'node:fs';
import {join,resolve} from 'node:path';
import assert from 'node:assert/strict';
const [url='http://127.0.0.1:4321',folder='/tmp/kvekk-website-preview']=process.argv.slice(2);
const output=resolve(folder);await mkdir(output,{recursive:true});
const executablePath=[process.env.CHROME_PATH,'/Applications/Google Chrome.app/Contents/MacOS/Google Chrome','/usr/bin/google-chrome','/usr/bin/chromium'].find(path=>path&&existsSync(path));
if(!executablePath)throw new Error('Set CHROME_PATH to an installed Chrome or Chromium executable.');
const browser=await chromium.launch({executablePath});const results=[];
try{
 for(const [device,viewport] of [['desktop',{width:1440,height:1100}],['mobile',{width:390,height:844}]])for(const theme of ['light','dark']){
  const context=await browser.newContext({viewport,colorScheme:theme});const page=await context.newPage();const errors=[];page.on('pageerror',error=>errors.push(error.message));
  await page.goto(url,{waitUntil:'networkidle'});await page.evaluate(()=>document.fonts.ready);await page.locator('.hero-wordmark').waitFor();
  assert.equal(await page.locator('html').getAttribute('data-theme'),theme);
  assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),'Page overflows horizontally');
  await page.screenshot({path:join(output,`${device}-${theme}.png`)});
  await page.screenshot({path:join(output,`${device}-${theme}-full.png`),fullPage:true});
  assert.equal(await page.getByRole('link',{name:'Download APK',exact:true}).getAttribute('href'),'/api/download');
  assert((await page.getByRole('link',{name:'Add to Obtainium',exact:true}).getAttribute('href')).startsWith('obtainium://add/'));
  const track=page.locator('#app-screenshots');await page.getByRole('button',{name:'Next screenshots',exact:true}).first().click();await page.waitForFunction(()=>document.querySelector('#app-screenshots').scrollLeft>20);
  await track.locator('.screen-button').first().click();assert(await page.getByRole('dialog',{name:'App screenshot',exact:true}).isVisible());await page.getByRole('button',{name:'Close',exact:true}).first().click();
  await page.locator('#theme-toggle').click();assert.equal(await page.locator('html').getAttribute('data-theme'),theme==='dark'?'light':'dark');
  const logo=page.getByRole('button',{name:'Make the K logo frog shoot Kvekk',exact:true});await logo.click();await page.waitForFunction(()=>Number(document.querySelector('#pond').dataset.shots)>0);
  assert.deepEqual(errors,[]);results.push({device,theme,checks:'overflow, links, carousel, image dialog, theme and pond passed'});await context.close();
 }
 await writeFile(join(output,'checks.json'),JSON.stringify({url,results},null,2)+'\n');console.log(JSON.stringify(results,null,2));
}finally{await browser.close();}
