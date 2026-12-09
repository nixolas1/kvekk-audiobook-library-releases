import {chromium} from 'playwright-core';
import {mkdir,writeFile} from 'node:fs/promises';
import {existsSync} from 'node:fs';
import {join,resolve} from 'node:path';
import assert from 'node:assert/strict';

const [url='http://127.0.0.1:4321/play-privacy/',folder='/tmp/kvekk-play-privacy-render']=process.argv.slice(2);
const output=resolve(folder);await mkdir(output,{recursive:true});
const executablePath=[process.env.CHROME_PATH,'/Applications/Google Chrome.app/Contents/MacOS/Google Chrome','/usr/bin/google-chrome','/usr/bin/chromium'].find(path=>path&&existsSync(path));
assert(executablePath,'Set CHROME_PATH to an installed Chrome or Chromium executable.');
const browser=await chromium.launch({executablePath});const results=[];
try {
  for(const [device,viewport] of [['desktop',{width:1440,height:1100}],['mobile',{width:390,height:844}]])for(const theme of ['light','dark']) {
    const context=await browser.newContext({viewport,colorScheme:theme});
    const page=await context.newPage();const errors=[];
    page.on('pageerror',error=>errors.push(error.message));
    const response=await page.goto(url,{waitUntil:'networkidle'});
    assert.equal(response.status(),200,'Policy must be publicly readable without a sign-in.');
    await page.evaluate(()=>document.fonts.ready);
    assert.equal(await page.locator('main h1').count(),1);
    assert.equal(await page.locator('link[rel=canonical]').getAttribute('href'),'https://kvekk.no/play-privacy/');
    assert.equal(await page.locator('#contact + p a').getAttribute('href'),'https://nixo.no/contact');
    assert.equal(await page.locator('script[src]').count(),0,'The standalone policy must not load analytics or marketing scripts.');
    const links=await page.locator('body a').evaluateAll(nodes=>nodes.map(node=>node.getAttribute('href')));
    assert(links.every(href=>href.startsWith('#')||href==='https://nixo.no/contact'||href==='https://policies.google.com/privacy'),'Unexpected promotional link on the policy page.');
    assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),'Policy overflows horizontally.');
    await page.screenshot({path:join(output,`${device}-${theme}.png`)});
    await page.screenshot({path:join(output,`${device}-${theme}-full.png`),fullPage:true});
    await page.locator('a[href="#contact"]').click();
    await page.locator('#contact').scrollIntoViewIfNeeded();
    assert(await page.locator('#contact').evaluate(node=>{const bounds=node.getBoundingClientRect();return bounds.top>=0&&bounds.bottom<=innerHeight;}));
    await page.screenshot({path:join(output,`${device}-${theme}-contact.png`)});
    assert.deepEqual(errors,[]);
    results.push({device,theme,publicStatus:response.status(),checks:'canonical, standalone navigation, no remote scripts, contact anchor, overflow and runtime passed'});
    await context.close();
  }
  await writeFile(join(output,'checks.json'),JSON.stringify({url,results},null,2)+'\n');
  console.log(JSON.stringify(results,null,2));
} finally {await browser.close();}
