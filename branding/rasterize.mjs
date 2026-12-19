// Renders SVG files to PNG at exact sizes, transparent where the SVG is: node rasterize.mjs jobs.json
import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
const require = createRequire(import.meta.url);
const { chromium } = require('playwright');

const jobs = JSON.parse(readFileSync(process.argv[2], 'utf8'));
const browser = await chromium.launch();
const page = await browser.newPage({ deviceScaleFactor: 1 });
for (const job of jobs) {
  const svg = readFileSync(job.svg, 'utf8');
  await page.setViewportSize({ width: job.size, height: job.size });
  await page.setContent(
    `<html><body style="margin:0;background:transparent">` +
    `<img style="display:block;width:${job.size}px;height:${job.size}px" src="data:image/svg+xml;base64,${Buffer.from(svg).toString('base64')}">` +
    `</body></html>`);
  await page.screenshot({ path: job.png, omitBackground: true, clip: { x: 0, y: 0, width: job.size, height: job.size } });
}
await browser.close();
