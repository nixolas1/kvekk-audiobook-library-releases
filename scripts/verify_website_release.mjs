import {existsSync} from 'node:fs';
import {createRequire} from 'node:module';
const require = createRequire(new URL('../website/package.json', import.meta.url));
const {chromium} = require('playwright-core');
const executablePath = [process.env.CHROME_PATH, '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome', '/Applications/Chromium.app/Contents/MacOS/Chromium', '/usr/bin/google-chrome', '/usr/bin/chromium', '/usr/bin/chromium-browser'].find(p => p && existsSync(p));
if (!executablePath) throw new Error('Installed Chrome missing. Set CHROME_PATH; no browser is downloaded.');
const launchArgs = process.platform === 'linux' ? ['--disable-dev-shm-usage', '--disable-gpu', '--no-sandbox'] : [];
const browser = await chromium.launch({executablePath, args: launchArgs, timeout: 60000});
try {
  const [url, version, screenshot] = process.argv.slice(2);
  if (!url) {
    console.log(JSON.stringify({browser: browser.version(), executablePath, ready: true}));
  } else {
    const page = await browser.newPage({viewport: {width:1440, height:1100}, deviceScaleFactor:1, colorScheme:'light'});
    // Never let page scripts or accidental navigation increment the download counter.
    await page.route('**/api/download**', route => route.abort());
    const response = await page.goto(url, {waitUntil:'networkidle', timeout:30000});
    if (response.status() !== 200 || new URL(page.url()).origin !== new URL(url).origin) throw new Error('Unexpected homepage navigation.');
    await page.evaluate(() => document.fonts.ready);
    await page.locator('.hero-wordmark').waitFor({timeout:10000});
    const release = page.getByText(version, {exact:false}).first();
    await release.waitFor({state:'visible', timeout:10000});
    const box = await release.boundingBox();
    if (!box || box.y < 0 || box.y + box.height > 1100) throw new Error('Release version is outside the contextual desktop screenshot.');
    const versions = await page.locator('script[type="application/ld+json"]').evaluateAll(nodes => nodes.flatMap(node => {
      const walk = value => value && typeof value === 'object' ? [...(value.softwareVersion ? [value.softwareVersion] : []), ...Object.values(value).flatMap(walk)] : [];
      return walk(JSON.parse(node.textContent));
    }));
    if (!versions.includes(version)) throw new Error('JSON-LD release version differs.');
    await page.screenshot({path:screenshot, fullPage:false});
    console.log(JSON.stringify({browser:browser.version(), viewport:{width:1440,height:1100}, visibleVersion:version, jsonLdVersion:version, url:page.url()}));
  }
} finally { await browser.close(); }
