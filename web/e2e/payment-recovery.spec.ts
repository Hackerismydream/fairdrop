import { expect, test } from '@playwright/test';

test.use({ actionTimeout: 10_000 });
test.setTimeout(45_000);

for (const terminal of ['PAID', 'CLOSED'] as const) {
  test('渠道 202 之后刷新、返回、换账号及手动查询到 ' + terminal, async ({ page }) => {
    const orderUrl = '/orders/OD1';
    const cashUrl = '/mock-cashier/PY1';
    const writes: string[] = [];
    let expired = false;
    let status = 'PENDING_PAYMENT';
    await page.addInitScript(() => {
      if (!sessionStorage.getItem('fairdrop.token')) sessionStorage.setItem('fairdrop.token', 'fixture-A');
    });
    await page.route(url => url.pathname.startsWith('/api/'), async route => {
      const req = route.request();
      const path = new URL(req.url()).pathname;
      const account = req.headers().authorization === 'Bearer fixture-A' ? 1 : 2;
      if (req.method() === 'POST') writes.push(account + ' ' + path);
      if (path === '/api/skin') return route.fulfill({ json: { skin: 'trendy-toy' } });
      if (path === '/api/users/me') return route.fulfill({ json: { id: account, nickname: '用户' + account, role: 'USER', realNameVerified: true } });
      if (path === '/api/orders/OD1' && account === 1) return route.fulfill({ json: {
        orderNo: 'OD1', dropId: 1, dropTitle: '夏日发售', skuId: 2, skuName: '星光款', source: 'DRAW', amountCents: 1999,
        status, serverTime: new Date().toISOString(), expireAt: new Date(Date.now() + (expired ? -10000 : 3600000)).toISOString(),
      } });
      if (path === '/api/orders/OD1/payments' && account === 1) return route.fulfill({ status: 201, json: { paymentNo: 'PY1', cashierPath: cashUrl } });
      if (path === '/api/mock-channel/payments/PY1/succeed' && account === 1) return route.fulfill({ status: 202, json: { channelTxnId: 'TX1' } });
      return route.fulfill({ status: 404, json: { detail: '没有这张订单' } });
    });
    await page.goto(orderUrl);
    await page.getByRole('button', { name: '去付款' }).click();
    // 只打开收银台，没有向渠道提交，返回后仍可付款。
    await page.getByRole('link', { name: '返回订单' }).click();
    await page.getByRole('button', { name: '去付款' }).click();
    await page.getByRole('button', { name: '模拟支付成功' }).click();
    const checking = page.getByText('渠道已受理，正在核对订单状态');
    await expect(checking).toBeVisible();
    expired = true;
    await page.reload();
    await expect(checking).toBeVisible();
    await expect(page.getByRole('button', { name: '模拟支付成功' })).toHaveCount(0);
    await page.getByRole('link', { name: '返回订单' }).click();
    await expect(checking).toBeVisible();
    await expect(page.getByRole('button', { name: '去付款' })).toHaveCount(0);
    await expect(page.getByRole('button', { name: '放弃这个名额' })).toHaveCount(0);
    await page.getByRole('link', { name: '模拟收银台' }).click();
    await expect(checking).toBeVisible();
    await page.evaluate(() => sessionStorage.setItem('fairdrop.token', 'fixture-B'));
    await page.goto(orderUrl);
    await expect(page.getByText('找不到这张订单')).toBeVisible();
    await expect(checking).toHaveCount(0);
    await page.evaluate(() => sessionStorage.setItem('fairdrop.token', 'fixture-A'));
    await page.goto(cashUrl);
    await expect(checking).toBeVisible();
    status = terminal;
    await page.getByRole('button', { name: '查询订单状态' }).click();
    const label = terminal === 'PAID' ? '已付款' : '已关单';
    await expect(page.getByText(label, { exact: true })).toBeVisible();
    await page.reload();
    await expect(page.getByText(label, { exact: true })).toBeVisible();
    await expect(checking).toHaveCount(0);
    await page.getByRole('link', { name: '返回订单' }).click();
    await expect(page.getByText(label, { exact: true })).toBeVisible();
    expect(writes).toEqual(['1 /api/orders/OD1/payments', '1 /api/orders/OD1/payments', '1 /api/mock-channel/payments/PY1/succeed']);
  });
}
