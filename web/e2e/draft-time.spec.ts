import { expect, test, type Page } from '@playwright/test';

const day = '2027-03-14';
const draft = {
  id: 7, title: '北京时间草稿', status: 'DRAFT', phase: 'UNAVAILABLE', skin: 'trendy-toy',
  opensAt: day + 'T02:10:00', closesAt: day + 'T02:30:00', drawAt: day + 'T02:30:00',
  paymentWindowMinutes: 30, skus: [],
};

test.use({ timezoneId: 'America/New_York', serviceWorkers: 'block' });

test.beforeEach(async ({ context }) => {
  await context.addInitScript(() => sessionStorage.setItem('fairdrop.token', 'synthetic'));
  await context.route(url => url.pathname.startsWith('/api/'), route => {
    const path = new URL(route.request().url()).pathname;
    const replies: Record<string, unknown> = {
      '/api/users/me': { id: 1, role: 'ADMIN', nickname: '测试运营', phone: '138****0000', realNameVerified: false },
      '/api/skin': { skin: 'trendy-toy' },
      '/api/drops': { drops: [], serverTime: day + 'T02:26:00' },
      '/api/admin/drops/7': draft,
      '/api/admin/drops': route.request().method() === 'POST' ? draft : { items: [], total: 0 },
    };
    return route.fulfill({ json: replies[path] ?? {}, status: path in replies ? 200 : 404 });
  });
});

async function save(page: Page, method: 'POST' | 'PUT') {
  const path = method === 'POST' ? '/api/admin/drops' : '/api/admin/drops/7';
  const request = page.waitForRequest(req => req.method() === method && new URL(req.url()).pathname === path);
  await page.getByRole('button', { name: '保存草稿' }).click();
  const sent = await request;
  const body: unknown = sent.postDataJSON();
  await test.info().attach('save-request', {
    body: JSON.stringify({ method, url: sent.url(), body }), contentType: 'application/json',
  });
  return body;
}

test('只改标题保存，开放、截止和抽签都保留北京时间', async ({ page }) => {
  await page.goto('/admin/drops/7/edit');
  for (const field of ['opensAt', 'closesAt', 'drawAt'] as const) {
    await expect(page.locator('#' + field)).toHaveValue(draft[field].slice(0, 16).replace('T', ' '));
  }
  await page.getByLabel('标题').fill('只改标题');
  expect(await save(page, 'PUT')).toMatchObject({
    title: '只改标题', opensAt: draft.opensAt, closesAt: draft.closesAt, drawAt: draft.drawAt,
  });
});

test('新草稿从服务端北京时间取整，在本机跳时内仍可保存默认窗口', async ({ page }) => {
  await page.goto('/admin/drops/new');
  await expect(page.getByLabel('开放登记', { exact: true })).toHaveValue(day + ' 02:30');
  await page.getByLabel('标题').fill('新草稿');
  await page.getByLabel('款式 1 名称').fill('示例');
  expect(await save(page, 'POST')).toMatchObject({
    opensAt: day + 'T02:30:00', closesAt: '2027-03-21T02:30:00', drawAt: '2027-03-21T03:30:00',
  });
});

test('输入和面板选择按北京时间校验，截止可等于抽签', async ({ page }) => {
  await page.goto('/admin/drops/7/edit');
  const open = page.getByLabel('开放登记', { exact: true });
  const close = page.getByLabel('登记截止', { exact: true });
  const draw = page.getByLabel('抽签时间', { exact: true });
  await open.click();
  await open.fill(day + ' 02:35');
  await open.press('Enter');
  await page.getByRole('button', { name: '保存草稿' }).click();
  await expect(page.getByText('开放登记时间要早于登记截止时间')).toBeVisible();
  await close.click();
  await close.fill(day + ' 02:45');
  await close.press('Enter');
  await page.getByRole('button', { name: '保存草稿' }).click();
  await expect(page.getByText('抽签时间不能早于登记截止时间')).toBeVisible();
  const minute = page.getByRole('option', { name: '45分钟', exact: true });
  await expect(minute).toBeHidden();
  await draw.click();
  await minute.click();
  await page.getByLabel('标题').click();
  await expect(draw).toHaveValue(day + ' 02:45');
  expect(await save(page, 'PUT')).toMatchObject({
    opensAt: day + 'T02:35:00', closesAt: day + 'T02:45:00', drawAt: day + 'T02:45:00',
  });
});
