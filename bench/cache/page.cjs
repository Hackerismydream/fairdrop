// 冷启动实例的公开页面。浏览器不携带账号或凭据。
const { createRequire } = require('node:module');
const { resolve } = require('node:path');
const { chromium, expect } = createRequire(resolve('web/package.json'))('@playwright/test');

async function main() {
  const [id, stage, image] = process.argv.slice(2);
  const browser = await chromium.launch();
  try {
    const page = await browser.newPage({ locale: 'zh-CN', viewport: { width: 1280, height: 800 } });
    await page.goto('http://127.0.0.1:15272/drops/' + id);
    if (stage === 'offline') {
      await expect(page.getByRole('heading', { name: 'cache cold smoke', exact: true })).toBeVisible();
    } else {
      // 这场在冻结前取消，按公开公示接口约定显示不可用。
      await expect(page.getByText('发售不存在或已取消', { exact: true })).toBeVisible();
      await expect(page.getByRole('heading', { name: 'cache cold smoke' })).toHaveCount(0);
    }
    await page.screenshot({ path: image });
    console.log('browser smoke', stage, 'passed');
  } finally {
    await browser.close();
  }
}

main().catch(error => { console.error(error); process.exitCode = 1; });
