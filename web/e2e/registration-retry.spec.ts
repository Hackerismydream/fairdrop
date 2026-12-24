import { setTimeout as delay } from 'node:timers/promises';
import { expect, test, type Page } from '@playwright/test';

test.use({ channel: 'chromium', launchOptions: { ignoreDefaultArgs: ['--disable-back-forward-cache'] } });

/** 两场同时开放的发售，首次登记回带头 503。记录所有实际发出的写请求。 */
async function openDrop(page: Page) {
  const posts: string[] = [];
  const serverTime = '2026-11-30T12:00:00';
  const drops = [1, 2].map((id) => ({
    id, title: `发售 ${id}`, skin: 'trendy-toy', status: 'PUBLISHED', phase: 'OPEN',
    opensAt: '2026-11-29T08:00:00', closesAt: '2026-12-06T08:00:00', drawAt: '2026-12-06T09:00:00',
    paymentWindowMinutes: 30, skus: [{ id, name: `款式 ${id}`, totalQuota: 10, priceCents: 0 }],
  }));
  await page.addInitScript(() => {
    sessionStorage.setItem('fairdrop.token', 'test-session');
    if (location.pathname === '/drops/1') {
      history.replaceState({ idx: 0 }, '', '/drops/2');
      history.pushState({ idx: 1 }, '', '/drops/1');
    }
  });
  await page.route((url) => url.pathname.startsWith('/api/'), async (route) => {
    const request = route.request();
    const path = new URL(request.url()).pathname;
    if (request.method() === 'POST' && path === '/api/drops/1/registrations') {
      posts.push(path);
      if (posts.length > 1) {
        return route.fulfill({ json: { status: 'REGISTERED', dropId: 1, skuId: 1, message: '已接收' } });
      }
      return route.fulfill({
        status: 503, headers: { 'Retry-After': '2' },
        json: { code: 'SERVICE_BUSY', detail: '服务繁忙，请稍后重试' },
      });
    }
    if (request.method() !== 'GET') throw new Error(`未预期的请求 ${request.method()} ${path}`);
    const detail = drops.find(drop => path === `/api/drops/${drop.id}`);
    if (detail) return route.fulfill({ json: { serverTime, drop: detail } });
    if (path === '/api/cs/status') return route.fulfill({ json: { enabled: false } });
    if (path === '/api/skin') return route.fulfill({ json: { skin: 'trendy-toy' } });
    if (path === '/api/users/me') {
      return route.fulfill({ json: { id: 7, nickname: 'u', role: 'USER', realNameVerified: true } });
    }
    if (path === '/api/drops') return route.fulfill({ json: { serverTime, drops } });
    const drop = drops.find(drop => path.startsWith(`/api/drops/${drop.id}/`));
    if (!drop) throw new Error(`未预期的请求 ${path}`);
    const base = `/api/drops/${drop.id}`;
    if (path === base + '/draw/me') return route.fulfill({ json: { entry: 'NOT_FROZEN', drawStatus: 'PENDING' } });
    if (path === base + '/draw') {
      return route.fulfill({ json: {
        status: 'PENDING', freezeAt: '2026-12-06T08:55:00.000+08:00', waitingForRandomness: false,
        configSnapshot: JSON.stringify({ dropId: drop.id, skus: [], beacon: { round: 1, chain: { source: 'fixed', genesis: 1796518800, period: 3 } } }),
        configHash: 'fixture',
      } });
    }
    if (path === base + '/eligibility') return route.fulfill({ json: { eligible: true } });
    if (path === base + '/registrations/me') return route.fulfill({ json: { status: 'NOT_REGISTERED' } });
    throw new Error(`未预期的请求 ${path}`);
  });
  await page.goto('/drops/1');
  await page.getByRole('button', { name: '提交登记' }).click();
  await expect(page.getByRole('button', { name: /正在重试（/ })).toBeDisabled();
  return posts;
}

test('倒计时中从 A 后退到 B，超时后前进回 A，两个页面都不会自动登记', async ({ page }) => {
  await page.clock.install();
  const posts = await openDrop(page);
  await page.goBack();
  await expect(page.getByRole('heading', { name: '发售 2' })).toBeVisible();
  await expect.soft(page.getByText(/人太多/)).toHaveCount(0, { timeout: 1000 });
  await page.clock.runFor(3000);
  await page.goForward();
  await expect(page.getByRole('heading', { name: '发售 1' })).toBeVisible();
  await page.clock.runFor(3000);
  await expect(page.getByRole('button', { name: '提交登记' })).toBeEnabled();
  expect(posts).toEqual(['/api/drops/1/registrations']);
});

test('离线时倒计时到点，从主导航离开后再联网，登记 POST 仍只有一个', async ({ page, context }) => {
  await page.clock.install();
  const posts = await openDrop(page);
  await context.setOffline(true);
  await page.clock.runFor(3000);
  await expect(page.getByRole('button', { name: /正在重试$/ })).toBeVisible();
  await page.getByRole('navigation', { name: '主导航' }).getByRole('link', { name: '全部发售' }).click();
  await expect(page).toHaveURL('/');
  await context.setOffline(false);
  await page.clock.runFor(3000);
  expect(posts).toEqual(['/api/drops/1/registrations']);
});

test('整页离开并从后退缓存恢复，只有再次手动登记才发出第二个 POST', async ({ page }) => {
  const posts = await openDrop(page);
  await page.evaluate(() => window.addEventListener('pageshow', (event) => {
    document.documentElement.dataset.persisted = String(event.persisted);
  }));
  await page.goto('/favicon.svg');
  await delay(2500); // 在另一个文档等过 Retry-After 的 2 秒
  expect(posts).toEqual(['/api/drops/1/registrations']);
  await page.evaluate(() => history.back());
  await expect(page.locator('html')).toHaveAttribute('data-persisted', 'true');
  const submit = page.getByRole('button', { name: /提交登记$/ });
  await expect(submit).toBeEnabled();
  await expect(page.getByRole('radio')).toBeEnabled();
  await expect(page.getByText(/人太多/)).toHaveCount(0);
  expect(posts).toEqual(['/api/drops/1/registrations']);
  await submit.click();
  await expect(page.getByText('登记成功', { exact: true })).toBeVisible();
  expect(posts).toEqual(['/api/drops/1/registrations', '/api/drops/1/registrations']);
});
