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
  const context=await browser.newContext({viewport,colorScheme:theme,hasTouch:device==='mobile',isMobile:device==='mobile'});const page=await context.newPage();const errors=[];page.on('pageerror',error=>errors.push(error.message));
  await page.goto(url,{waitUntil:'networkidle'});await page.evaluate(()=>document.fonts.ready);await page.locator('.hero-wordmark').waitFor();
  assert.equal(await page.locator('html').getAttribute('data-theme'),theme);
  assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),'Page overflows horizontally');
  await page.screenshot({path:join(output,`${device}-${theme}.png`)});
  await page.screenshot({path:join(output,`${device}-${theme}-full.png`),fullPage:true});
  assert.equal(await page.getByRole('link',{name:'Download APK',exact:true}).getAttribute('href'),'/api/download');
  assert.equal(await page.getByRole('link',{name:'Become a Play Store Internal Tester',exact:true}).getAttribute('href'),'https://play.google.com/apps/internaltest/4701744284242181391');
  assert.equal(await page.getByText('Use the Google account invited to the test.',{exact:true}).count(),1);
  const features=page.locator('.feature-details .feature-trigger');const tooltip=page.getByRole('tooltip');
  const activateFeatures=()=>device==='mobile'?features.tap():features.click();
  await features.focus();assert(await tooltip.isVisible(),'Feature explanation opens on keyboard focus');
  assert.match(await tooltip.textContent(),/Companion EPUB reader, Audible backup and in-app APK updates/);
  await page.keyboard.press('Escape');assert(!(await tooltip.isVisible()),'Escape dismisses feature explanation');
  await features.blur();await features.hover();assert(await tooltip.isVisible(),'Feature explanation opens on hover');
  await page.mouse.move(0,0);await activateFeatures();assert(await tooltip.isVisible(),'Feature explanation opens on tap/click');
  await page.screenshot({path:join(output,`${device}-${theme}-features.png`)});
  await activateFeatures();assert(!(await tooltip.isVisible()),'Second tap/click dismisses feature explanation');await features.blur();await page.mouse.move(0,0);
  const setup=page.getByRole('link',{name:'Android Auto requires setup',exact:true});assert.equal(await setup.getAttribute('href'),'#faq-android-auto');
  await setup.click();assert(await page.locator('#faq-android-auto').evaluate(node=>node.open),'Setup link opens the listener guide');
  assert(await page.getByText('Unknown sources',{exact:true}).count()>0);
  await page.goto(url,{waitUntil:'networkidle'});
  assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),'Download choices overflow horizontally');
  const mirror=await (await page.request.get(new URL('/index.md',url).href)).text();assert(mirror.includes('https://play.google.com/apps/internaltest/4701744284242181391'));assert(mirror.includes('Companion EPUB reader'));assert(!mirror.includes('Obtainium'));
  const track=page.locator('#app-screenshots');await page.getByRole('button',{name:'Next screenshots',exact:true}).first().click();await page.waitForFunction(()=>document.querySelector('#app-screenshots').scrollLeft>20);
  await track.locator('.screen-button').first().click();assert(await page.getByRole('dialog',{name:'App screenshot',exact:true}).isVisible());await page.getByRole('button',{name:'Close',exact:true}).first().click();
  await page.locator('#theme-toggle').click();assert.equal(await page.locator('html').getAttribute('data-theme'),theme==='dark'?'light':'dark');
  const logo=page.getByRole('button',{name:'Make the K logo frog shoot Kvekk',exact:true});await logo.click();await page.waitForFunction(()=>Number(document.querySelector('#pond').dataset.shots)>0);
  assert.deepEqual(errors,[]);results.push({device,theme,checks:'overflow, install links, feature hover/focus/click/Escape, Android Auto guide, carousel, image dialog, theme and pond passed'});await context.close();
 }
 await writeFile(join(output,'checks.json'),JSON.stringify({url,results},null,2)+'\n');console.log(JSON.stringify(results,null,2));
}finally{await browser.close();}
