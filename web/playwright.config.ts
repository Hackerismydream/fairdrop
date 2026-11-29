import { defineConfig } from '@playwright/test';

/**
 * 浏览器走查：在真浏览器里走一遍用户端和管理端，顺手截图到 docs/screenshots/。
 * 要先起 compose 和后端（dev profile），见 docs/frontend.md 的「怎么跑」和「走查和截图」。不在 npm test 里跑。
 */
export default defineConfig({
  testDir: './e2e',
  timeout: 8 * 60_000,
  expect: { timeout: 15_000 },
  fullyParallel: false,
  workers: 1,
  retries: 0,
  reporter: [['list']],
  use: {
    baseURL: process.env.FAIRDROP_WEB ?? 'http://127.0.0.1:5173',
    locale: 'zh-CN',
    timezoneId: 'Asia/Shanghai',
    viewport: { width: 1280, height: 800 },
    trace: 'retain-on-failure',
  },
  webServer: process.env.FAIRDROP_WEB
    ? undefined
    : {
        command: 'npm run dev',
        url: 'http://127.0.0.1:5173',
        reuseExistingServer: true,
        timeout: 60_000,
      },
});
