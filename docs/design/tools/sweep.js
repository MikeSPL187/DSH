// Обход эталонного каталога Дизайн-системы DSH 2.0 (docs/design/DSH2.html):
// снимки экранов в Светлой и Тёмной темах (без AMOLED 68-*) + аудит контраста и геометрии.
const { chromium } = require('playwright');
const audit = require('./audit.js');
const fs = require('fs');
const path = require('path');
const { pathToFileURL } = require('url');

const DEFAULT_SCREENS = [
  '01-1', '01-2', '01-3', '01-4',
  '04-1', '04-4', '19-1', '24-1', '26-1',
  '28-1', '28-2', '35-1', '50-1', '58-3',
  '62-1', '69-2', '70-1', '70-2', '76-4',
];

(async () => {
  const out = path.resolve(process.argv[2] || path.resolve(__dirname, '..'));
  const widths = (process.argv[3] || '360,400').split(',').map(Number).filter(Boolean);
  const H = +process.argv[4] || 915;
  const themes = (process.argv[5] || 'light,dark').split(',').filter((t) => t === 'light' || t === 'dark');
  const screenArg = process.argv[6] || '';

  fs.mkdirSync(path.join(out, 'sweep'), { recursive: true });
  const catalogUrl = pathToFileURL(path.join(out, 'DSH2.html')).href;
  const browser = await chromium.launch();
  const report = [];

  for (const W of widths) {
    for (const theme of themes) {
      const page = await browser.newPage({ viewport: { width: W, height: H } });
      const errs = [];
      page.on('pageerror', (e) => errs.push(e.message));
      await page.goto(catalogUrl);
      await page.waitForSelector('#catalog button[data-id]');
      await page.evaluate(() => document.fonts.ready);

      const available = await page.evaluate(() =>
        Array.from(document.querySelectorAll('#catalog button[data-id]')).map((b) => ({
          id: b.dataset.id,
          code: (b.querySelector('span')?.textContent || '').trim(),
        })),
      );
      const wanted = screenArg === 'all'
        ? available.map((x) => x.code).filter((c) => !c.startsWith('68-'))
        : (screenArg ? screenArg.split(',').map((s) => s.trim()).filter(Boolean) : DEFAULT_SCREENS);

      let n = 0;
      for (const code of wanted) {
        const entry = available.find((x) => x.code === code);
        if (!entry) continue;
        await page.evaluate((idx) => {
          document.querySelector(`#catalog button[data-id="${idx}"]`)?.click();
        }, entry.id);
        await page.waitForTimeout(200);
        await page.evaluate((isDark) => {
          document.querySelectorAll('#view .phone, #view .tablet').forEach((el) => {
            el.classList.toggle('dark', isDark);
          });
        }, theme === 'dark');
        await page.waitForTimeout(150);

        const target = (await page.$('#view .phone')) || (await page.$('#view .tablet')) || (await page.$('#view'));
        const file = `sweep/${W}-${theme}-${String(++n).padStart(2, '0')}-${code}.png`;
        if (target) {
          await target.screenshot({ path: path.join(out, file) });
        } else {
          await page.screenshot({ path: path.join(out, file) });
        }
        const r = await audit(page, '#view');
        const issues = [
          ...(r.meta || []).map((x) => 'мета ' + x),
          ...r.contrast.map((x) => 'контраст ' + x),
          ...r.touch.map((x) => 'зона ' + x),
          ...r.clipped.map((x) => 'обрезано ' + x),
          ...r.overflow.map((x) => 'за краем ' + x),
          ...r.align,
        ];
        if (issues.length) report.push(`${file}\n   ${issues.join('\n   ')}`);
      }

      if (errs.length) report.push(`${W}-${theme} ОШИБКИ JS: ${errs.join(' | ')}`);
      await page.close();
    }
  }

  await browser.close();
  console.log(report.join('\n') || 'чисто');
  if (report.length) process.exitCode = 1;
})();
