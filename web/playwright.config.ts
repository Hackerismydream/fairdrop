import { defineConfig } from '@playwright/test';

/**
 * 浏览器走查：在真浏览器里走一遍用户端和管理端，顺手截图到 web/screenshots/（不进 git）。
 * 要先起 compose 和后端（dev profile），见 docs/frontend.md 的「怎么跑」和「走查和截图」。不在 npm test 里跑。
 */
const pickup = Boolean(process.env.PICKUP_TERMINAL_ID);
const port = pickup ? 15271 : 5173;
const localWeb = `http://127.0.0.1:${port}`;

const suiteReceipt = process.env.FAIRDROP_BROWSER_RECEIPT;

export default defineConfig({
  forbidOnly: Boolean(suiteReceipt),
  testDir: './e2e',
  timeout: 8 * 60_000,
  expect: { timeout: 15_000 },
  fullyParallel: false,
  workers: 1,
  retries: 0,
  reporter: suiteReceipt ? [['list'], ['./e2e/suite-reporter.ts', { file: suiteReceipt }]] : [['list']],
  use: {
    baseURL: process.env.FAIRDROP_WEB ?? localWeb,
    locale: 'zh-CN',
    timezoneId: 'Asia/Shanghai',
    viewport: { width: 1280, height: 800 },
    trace: 'retain-on-failure',
  },
  webServer: process.env.FAIRDROP_WEB
    ? undefined
    : {
        command: `npm run dev -- --port ${port} --strictPort`,
        url: localWeb,
        reuseExistingServer: !pickup && !suiteReceipt,
        timeout: 60_000,
      },
});
