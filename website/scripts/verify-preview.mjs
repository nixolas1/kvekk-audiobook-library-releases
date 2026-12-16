import {chromium,devices} from 'playwright-core';
import {mkdir,writeFile} from 'node:fs/promises';
import {existsSync} from 'node:fs';
import {join,resolve} from 'node:path';
import assert from 'node:assert/strict';
const [url='http://127.0.0.1:4321',folder='/tmp/kvekk-website-preview']=process.argv.slice(2);
const output=resolve(folder);await mkdir(output,{recursive:true});
const executablePath=[process.env.CHROME_PATH,'/Applications/Google Chrome.app/Contents/MacOS/Google Chrome','/usr/bin/google-chrome','/usr/bin/chromium'].find(path=>path&&existsSync(path));
if(!executablePath)throw new Error('Set CHROME_PATH to an installed Chrome or Chromium executable.');
const browser=await chromium.launch({executablePath});const results=[];
const hasIOSRelease=existsSync(new URL('../public/ios/source.json',import.meta.url));
async function checkDownloadOrder(page, iphone) {
 const actions=page.locator('.download-actions a');
 const labels=['Download APK'];
 if(hasIOSRelease) {
  labels.push('Get on iOS');
  if(iphone)labels.reverse();
  assert.equal(await page.getByRole('link',{name:'Get on iOS',exact:true}).getAttribute('href'),'/ios/');
 }
 assert.deepEqual(await actions.allInnerTexts(),labels);
 assert.equal(await actions.first().evaluate(a=>a.classList.contains('secondary')),false);
 assert.equal(await page.locator('#ios-interest-open,#ios-interest-form').count(),0);
 assert.equal(await page.locator('#interest-remove').isVisible(),false);
 await actions.first().focus();
 if(hasIOSRelease) {
  assert(await actions.last().evaluate(a=>a.classList.contains('secondary')));
  await page.keyboard.press('Tab');
  assert(await actions.last().evaluate(a=>a===document.activeElement));
 }
 await page.keyboard.press('Tab');
 assert(await page.locator('.obtainium-link').evaluate(a=>a===document.activeElement));
}
try{
 for(const [device,viewport,userAgent] of [['desktop',{width:1440,height:1100}],['mobile',{width:390,height:844},devices['Pixel 7'].userAgent],['iphone',{width:390,height:844},devices['iPhone 15'].userAgent]])for(const theme of ['light','dark']){
  const context=await browser.newContext({viewport,userAgent,colorScheme:theme});const page=await context.newPage();const errors=[];page.on('pageerror',error=>errors.push(error.message));
  await page.goto(url,{waitUntil:'networkidle'});await page.evaluate(()=>document.fonts.ready);await page.locator('.hero-wordmark').waitFor();
  assert.equal(await page.locator('html').getAttribute('data-theme'),theme);
  assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),'Page overflows horizontally');
  await page.screenshot({path:join(output,`${device}-${theme}.png`)});
  await page.screenshot({path:join(output,`${device}-${theme}-full.png`),fullPage:true});
  assert.equal(await page.getByRole('link',{name:'Download APK',exact:true}).getAttribute('href'),'/api/download');
  assert((await page.getByRole('link',{name:'Add to Obtainium',exact:true}).getAttribute('href')).startsWith('obtainium://add/'));
  await checkDownloadOrder(page,device==='iphone');
  const expectedPlatform=device==='iphone'?'ios':'android',otherPlatform=expectedPlatform==='ios'?'android':'ios';
  const visible=page.locator('.screenshot-rail:not([hidden])');
  assert.equal(await visible.getAttribute('data-platform'),expectedPlatform,`Default screenshots on ${device}`);
  assert.equal(await page.locator('.screenshot-rail[hidden]').count(),1);
  const track=visible.locator('.screens');await visible.getByRole('button',{name:'Next screenshots',exact:true}).click();await page.waitForFunction(id=>document.getElementById(id).scrollLeft>20,await track.getAttribute('id'));
  const dialog=page.getByRole('dialog',{name:'App screenshot',exact:true});const enlargedLoaded=()=>page.waitForFunction(()=>{const img=document.querySelector('#enlarged-screenshot');return img instanceof HTMLImageElement&&img.complete&&img.naturalWidth>0});
  await track.locator('.screen-button').first().click();assert(await dialog.isVisible());await enlargedLoaded();await page.getByRole('button',{name:'Close',exact:true}).first().click();
  const platformButton=name=>visible.getByRole('button',{name,exact:true});
  await platformButton(otherPlatform==='ios'?'iPhone screenshots':'Android screenshots').click();
  assert.equal(await page.locator('.screenshot-rail:not([hidden])').getAttribute('data-platform'),otherPlatform);
  assert(await page.locator('.screenshot-rail:not([hidden]) .platform-toggle [aria-pressed=true]').evaluate(b=>b===document.activeElement),'Focus follows the platform toggle');
  await page.locator('.screenshot-rail:not([hidden]) .screen-button').first().click();assert(await dialog.isVisible());await enlargedLoaded();assert((await page.locator('#enlarged-screenshot').getAttribute('src')).startsWith(`/screenshots/${otherPlatform==='ios'?'ios-':''}`));await page.getByRole('button',{name:'Close',exact:true}).first().click();
  await platformButton(expectedPlatform==='ios'?'iPhone screenshots':'Android screenshots').click();
  assert.equal(await page.locator('.screenshot-rail:not([hidden])').getAttribute('data-platform'),expectedPlatform);
  await page.locator('#theme-toggle').click();assert.equal(await page.locator('html').getAttribute('data-theme'),theme==='dark'?'light':'dark');
  const logo=page.getByRole('button',{name:'Make the K logo frog shoot Kvekk',exact:true});await logo.click();await page.waitForFunction(()=>Number(document.querySelector('#pond').dataset.shots)>0);
  assert.deepEqual(errors,[]);results.push({device,theme,checks:'overflow, links, download order, screenshot platform toggle, carousel, image dialog, theme and pond passed'});await context.close();
 }
 await writeFile(join(output,'checks.json'),JSON.stringify({url,results},null,2)+'\n');console.log(JSON.stringify(results,null,2));
}finally{await browser.close();}
