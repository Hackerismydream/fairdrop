import { readFileSync } from 'node:fs';
import path from 'node:path';
import { expect, test } from '@playwright/test';

const accounts = process.env.FAIRDROP_FCFS_ACCOUNTS;
test.skip(!accounts, '由 bench/fcfs-web-smoke.sh 启动隔离的本地应用');
test.use({ trace: 'off' });
test('管理员开放剩余名额，粉丝买到、在支付详情付款，售罄后停止购买', async ({ browser, request }) => {
  const users = readFileSync(path.join(accounts!, 'users.csv'), 'utf8')
    .trim()
    .split('\n')
    .slice(1)
    .map((r) => r.split(',')[1]);
  const admin = readFileSync(path.join(accounts!, 'admin.token'), 'utf8').trim();
  async function api<T = unknown>(path: string, token: string, method = 'GET', data?: unknown) {
    const response = await request.fetch(path, { method, headers: { Authorization: 'Bearer ' + token }, data });
    expect(response.ok(), path + ' ' + response.status()).toBeTruthy();
    return (await response.json()) as T;
  }
  const drop = await api<{ dropId: number; skuIds: number[] }>(
    '/api/admin/bench/drops?quota=2&priceCents=59900&title=' + encodeURIComponent('星夜收藏 · 补货场次'),
    admin,
    'POST',
  );
  const id = drop.dropId;
  await api(`/api/drops/${id}/registrations`, users[0], 'POST', { skuId: drop.skuIds[0] });
  await api(`/api/admin/bench/drops/${id}/close?delayMs=1000`, admin, 'POST');
  await expect
    .poll(
      async () =>
        (await api<{ backfillFinished: boolean }>(`/api/admin/drops/${id}/fcfs`, admin)).backfillFinished,
      {
        timeout: 270000,
        intervals: [1000, 3000],
      },
    )
    .toBe(true);
  async function visit(token: string, url: string) {
    const page = await browser.newPage({ baseURL: process.env.FAIRDROP_WEB, timezoneId: 'Asia/Shanghai' });
    await page.addInitScript((t) => sessionStorage.setItem('fairdrop.token', t), token);
    await page.goto(url);
    return page;
  }
  const manage = await visit(admin, `/admin/drops/${id}/fcfs`);
  const clock = (await api<{ nowMs: number }>('/api/admin/bench/clock', admin)).nowMs;
  const opening = Math.ceil((clock + 10000) / 60000) * 60000;
  const local = (ms: number) => new Date(ms + 8 * 3600000).toISOString().slice(0, 16);
  await manage.getByLabel('开售时间').fill(local(opening));
  await manage.getByLabel('停售时间').fill(local(opening + 180000));
  await manage.getByRole('button', { name: '创建场次' }).click();
  await expect(manage.getByText(/场次 #/)).toBeVisible();
  await manage.locator('summary').filter({ hasText: '有效订单' }).click();
  await expect(manage.getByRole('cell', { name: '待预热' })).toHaveCount(0, { timeout: 20000 });
  await manage.screenshot({
    path: path.resolve(import.meta.dirname, '../../docs/screenshots/fcfs-admin.png'),
    fullPage: true,
  });
  await manage.close();
  const buyer = await visit(users[1], `/drops/${id}`);
  const buy = buyer.getByRole('button', { name: '立即购买' });
  await expect(buy).toBeEnabled({ timeout: 90000 });
  await buy.click();
  const orderLink = buyer.getByRole('link', { name: '查看订单并去付款' });
  await expect(orderLink).toBeVisible();
  await buyer.screenshot({ path: path.resolve(import.meta.dirname, '../../docs/screenshots/fcfs-purchase.png') });
  await orderLink.click();
  await buyer.getByRole('button', { name: '去付款' }).click();
  await expect(buyer).toHaveURL(/\/mock-cashier\//);
  await buyer.getByRole('button', { name: '模拟支付成功' }).click();
  await expect
    .poll(
      async () =>
        (await api<{ page: { items: { status: string }[] } }>(`/api/orders/me?dropId=${id}`, users[1])).page
          .items[0]?.status,
    )
    .toBe('PAID');
  await expect(buyer.getByText('已付款', { exact: true })).toBeVisible();
  await buyer.getByRole('link', { name: '返回订单' }).click();
  await expect(buyer).toHaveURL(/\/orders\/[^/]+$/);
  await expect(buyer.getByText('已付款', { exact: true })).toBeVisible();
  const later = await visit(users[2], `/drops/${id}`);
  await expect(later.getByRole('button', { name: '已售罄' })).toBeDisabled();
  await later.close();
  await buyer.close();
});
