import { readFileSync } from 'node:fs';
import path from 'node:path';
import { expect, test, type APIRequestContext, type Browser, type Page } from '@playwright/test';
import type { MyOrders, OrderView } from '../src/payment/domain/order';

const accounts = process.env.FAIRDROP_PAYMENT_E2E_ACCOUNTS;
const screenshots = process.env.FAIRDROP_PAYMENT_SCREENSHOTS ?? path.resolve(import.meta.dirname, '../../docs/screenshots');
test.skip(!accounts, '使用 bench/payment-web-smoke.sh 准备三个本地实名账号和管理员');
test.use({ trace: 'off' });

async function json<T>(api: APIRequestContext, token: string, method: 'GET' | 'POST', url: string, data?: unknown) {
  const res = await api.fetch(url, { method, data, headers: { Authorization: 'Bearer ' + token } });
  expect(res.ok(), method + ' ' + url + ' HTTP ' + String(res.status())).toBeTruthy();
  return await res.json() as T;
}

function credentials() {
  const users = readFileSync(path.join(accounts!, 'users.csv'), 'utf8').trim().split('\n').slice(1, 4)
    .map(line => line.split(',')[1]);
  expect(users).toHaveLength(3);
  return { users, admin: readFileSync(path.join(accounts!, 'admin.token'), 'utf8').trim() };
}

async function visit(browser: Browser, token: string, route: string) {
  const page = await browser.newPage();
  await page.addInitScript(value => sessionStorage.setItem('fairdrop.token', value), token);
  await page.goto(route);
  return page;
}

async function shot(page: Page, name: string, width = 1280) {
  await page.setViewportSize({ width, height: width === 375 ? 812 : 800 });
  await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth - innerWidth)).toBeLessThanOrEqual(0);
  await page.screenshot({
    path: path.join(screenshots, 'payment-' + name + '.png'),
    animations: 'disabled',
  });
}

test('真实中签付款、放弃后递补、空名额区间和管理端流水', async ({ browser, request }) => {
  const { users, admin } = credentials();
  async function draw(title: string, quota: number, tokens: string[], cents: number) {
    const params = new URLSearchParams({ title, quota: String(quota), priceCents: String(cents) });
    const d = await json<{dropId: number; skuIds: number[]}>(request, admin, 'POST', '/api/admin/bench/drops?' + params.toString());
    for (const token of tokens) {
      await json(request, token, 'POST', `/api/drops/${d.dropId}/registrations`, { skuId: d.skuIds[0] });
    }
    await json(request, admin, 'POST', `/api/admin/bench/drops/${d.dropId}/close?delayMs=1000`);
    return d.dropId;
  }
  const id = await draw('星夜收藏 · 中签与递补', 2, users, 1999);
  const sparseId = await draw('晨光收藏 · 释放明细', 4, users.slice(0, 1), 0);
  const details = await visit(browser, users[0], '/drops/' + String(id));
  await expect(details.getByRole('radio', { name: /¥19\.99/ })).toBeVisible();
  await details.goto('/drops/' + String(sparseId));
  await expect(details.getByRole('radio', { name: /免费/ })).toBeVisible();
  await details.close();
  const mine = async (token: string, drop = id): Promise<OrderView | undefined> =>
    (await json<MyOrders>(request, token, 'GET', `/api/orders/me?dropId=${drop}`)).page.items[0];
  const results = () => Promise.all(users.map(async token => ({ token, order: await mine(token) })));
  await expect.poll(async () => (await results()).filter(x => x.order).length, {
    timeout: 270_000, intervals: [1000, 3000],
  }).toBe(2);
  const rows = await results();
  const winners = rows.filter((r): r is {token: string; order: OrderView} => !!r.order);
  const candidate = rows.find(r => !r.order)!;
  for (const r of rows) {
    const drawMe = await json<{drawResult: {outcome: string}}>(request, r.token, 'GET', `/api/drops/${id}/draw/me`);
    expect(drawMe.drawResult.outcome).toBe(r.order ? 'WON' : 'WAITLIST');
  }

  const paying = winners[0];
  const buyer = await visit(browser, paying.token, '/me/orders');
  const card = buyer.getByRole('article').filter({ hasText: paying.order.orderNo });
  await expect(card).toContainText('待付款');
  await expect(card).toContainText('¥19.99');
  await shot(buyer, 'orders');
  await expect(card.getByRole('link', { name: '去付款' })).toHaveAttribute('href', '/orders/' + paying.order.orderNo);
  await buyer.goto('/drops/' + id);
  const winningCard = buyer.getByRole('region', { name: '我的结果' });
  await expect(winningCard).toContainText('中签');
  await expect(winningCard).toContainText('¥19.99');
  await expect(winningCard).toContainText('待付款');
  await winningCard.scrollIntoViewIfNeeded();
  await shot(buyer, 'draw-winner');
  await winningCard.getByRole('link', { name: '去付款' }).click();
  await expect(buyer).toHaveURL(new RegExp('/orders/' + paying.order.orderNo + '$'));
  await expect(buyer.getByText('¥19.99', { exact: true })).toBeVisible();
  await expect(buyer.getByRole('button', { name: '去付款' })).toBeEnabled();
  await shot(buyer, 'pending-mobile', 375);
  await buyer.getByRole('button', { name: '去付款' }).click();
  await expect(buyer).toHaveURL(/\/mock-cashier\//);
  await buyer.goto(buyer.url());
  await expect(buyer.getByRole('link', { name: '返回订单' })).toHaveAttribute('href', '/orders/' + paying.order.orderNo);
  await expect(buyer.getByText('模拟渠道，不会真的扣钱')).toBeVisible();
  await shot(buyer, 'cashier', 375);
  await buyer.getByRole('button', { name: '模拟支付成功' }).click();
  await expect(buyer.getByText('已付款', { exact: true })).toBeVisible();
  await buyer.getByRole('link', { name: '返回订单' }).click();
  await expect(buyer.getByText('付款时间', { exact: true })).toBeVisible();
  await expect(buyer.getByRole('button', { name: '去付款' })).toHaveCount(0);
  const paid = await mine(paying.token);
  expect(paid?.status).toBe('PAID');
  await buyer.getByRole('link', { name: '查看抽签结果' }).click();
  await expect(winningCard).toContainText('已付款');
  await expect(winningCard.getByRole('link', { name: '查看订单' })).toHaveAttribute('href', '/orders/' + paying.order.orderNo);
  await buyer.close();
  const waiter = await visit(browser, candidate.token, '/drops/' + id);
  const waitingCard = waiter.getByRole('region', { name: '我的结果' });
  await expect(waitingCard).toContainText('候补第 1 位');
  await expect(waitingCard.getByRole('link')).toHaveCount(0);

  const giving = winners[1];
  const owner = await visit(browser, giving.token, '/orders/' + giving.order.orderNo);
  await owner.getByRole('button', { name: '放弃这个名额' }).click();
  const dialog = owner.getByRole('dialog');
  await expect(dialog).toContainText('不能撤回');
  await dialog.getByRole('button', { name: '保留订单' }).click();
  expect((await mine(giving.token))?.status).toBe('PENDING_PAYMENT');
  await owner.getByRole('button', { name: '放弃这个名额' }).click();
  await dialog.getByRole('button', { name: '确认放弃' }).click();
  await expect(owner.getByText('已关单', { exact: true })).toBeVisible();
  const closed = await mine(giving.token);
  expect(closed).toMatchObject({ status: 'CLOSED', closeReason: 'FORFEIT' });
  await owner.close();
  await expect.poll(async () => (await mine(candidate.token))?.source, { timeout: 30_000 }).toBe('BACKFILL');
  const replacement = (await mine(candidate.token))!;
  await expect(waitingCard).toContainText('你从候补递补上来，第 1 轮', { timeout: 25_000 });
  await waitingCard.scrollIntoViewIfNeeded();
  await shot(waiter, 'draw-backfill');
  await waitingCard.getByRole('link', { name: '去付款' }).click();
  await expect(waiter).toHaveURL(new RegExp('/orders/' + replacement.orderNo + '$'));
  await expect(waiter.getByText('你从候补递补上来，第 1 轮')).toBeVisible();
  await expect(waiter.getByRole('button', { name: '去付款' })).toBeEnabled();
  await shot(waiter, 'backfill-order');
  const preview = process.env.FAIRDROP_PAYMENT_PREVIEW!;
  await waiter.goto(preview + '/orders/' + replacement.orderNo);
  await expect(waiter.getByText('当前环境未开放收银台')).toBeVisible();
  await expect(waiter.getByRole('button', { name: '去付款' })).toHaveCount(0);
  await waiter.goto(preview + '/mock-cashier/preview');
  await expect(waiter.getByText('页面不存在')).toBeVisible();
  await waiter.close();

  const adminPage = await visit(browser, admin, `/admin/drops/${id}/orders`);
  const ledger = adminPage.locator('section').filter({ hasText: paying.order.orderNo });
  await ledger.locator('summary').click();
  await expect(ledger).toContainText('已到账');
  await shot(adminPage, 'admin-orders');
  await adminPage.goto(`/admin/drops/${sparseId}/backfill`);
  const released = adminPage.getByRole('row').filter({ hasText: '2–4' });
  await expect(released).toContainText('已释放');
  const range = await released.getByRole('cell').first().innerText();
  await shot(adminPage, 'release-range');
  await adminPage.close();
  const free = (await mine(users[0], sparseId))!;
  const freePage = await visit(browser, users[0], '/drops/' + sparseId);
  const freeCard = freePage.getByRole('region', { name: '我的结果' });
  await expect(freeCard).toContainText('免费');
  await expect(freeCard).toContainText('已付款');
  await freeCard.scrollIntoViewIfNeeded();
  await shot(freePage, 'draw-free');
  await freeCard.getByRole('link', { name: '查看订单' }).click();
  await expect(freePage).toHaveURL(new RegExp('/orders/' + free.orderNo + '$'));
  await expect(freePage.getByText('免费', { exact: true })).toBeVisible();
  await expect(freePage.getByText('已付款', { exact: true })).toBeVisible();
  await expect(freePage.getByRole('button', { name: '去付款' })).toHaveCount(0);
  await freePage.close();
  console.log(JSON.stringify({
    dropId: id, paid: paid?.status, closed: closed?.closeReason, backfillRound: replacement.slotRound,
    drawResultReturn: 'PAID', waitlistBeforeForfeit: true, freeDropId: sparseId, freeAmount: free.amountCents, freeStatus: free.status, releasedSlots: range,
  }));
});

test('编辑草稿以元录入，保存并重新进入得到 230 和 1999 分', async ({ browser, request }) => {
  const { admin } = credentials();
  const time = (hours: number) => new Date(Date.now() + (8 + hours) * 3600000).toISOString().slice(0, 19);
  const { id } = await json<{id: number}>(request, admin, 'POST', '/api/admin/drops', {
    title: '星夜收藏 · 草稿价格', opensAt: time(24), closesAt: time(48), drawAt: time(49), paymentWindowMinutes: 30,
    skus: ['月光款', '星河款'].map(name => ({ name, totalQuota: 10, priceCents: 0 })),
  });
  const path = `/admin/drops/${id}/edit`;
  const page = await visit(browser, admin, path);
  const prices = page.getByRole('spinbutton', { name: '价格（元）' });
  await prices.nth(0).fill('2.30');
  await prices.nth(1).fill('19.99');
  await page.getByRole('button', { name: '保存草稿' }).click();
  await expect(page).toHaveURL(/\/admin\/drops$/);
  const saved = await json<{skus: {priceCents: number}[]}>(request, admin, 'GET', `/api/admin/drops/${id}`);
  expect(saved.skus.map(s => s.priceCents)).toEqual([230, 1999]);
  await page.goto(path);
  await expect(prices.nth(0)).toHaveValue('2.30');
  await expect(prices.nth(1)).toHaveValue('19.99');
  await prices.nth(1).evaluate(input => input.scrollIntoView({ block: 'center' }));
  await shot(page, 'edit-prices');
  await page.getByRole('textbox', { name: '标题' }).fill('星夜收藏 · 改名保留价格');
  await page.getByRole('button', { name: '保存草稿' }).click();
  await expect(page).toHaveURL(/\/admin\/drops$/);
  const renamed = await json<typeof saved>(request, admin, 'GET', `/api/admin/drops/${id}`);
  const cents = renamed.skus.map(s => s.priceCents);
  expect(cents).toEqual([230, 1999]);
  console.log(JSON.stringify({ draftId: id, savedPriceCents: cents }));
  await page.close();
});
