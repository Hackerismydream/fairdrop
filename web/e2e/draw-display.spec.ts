import { expect, test, type Locator } from '@playwright/test';

const stores = [
  { id: 1, name: '春日店', address: '示例一街', x: 121.5, y: 31.25, openTime: '09:30:00', closeTime: '19:45:00', enabled: true },
  { id: 2, name: '夏日店', address: '示例二街', x: 122.25, y: 30.75, openTime: '08:15:00', closeTime: '21:30:00', enabled: true },
] as const;

async function expectValues(dialog: Locator, store?: typeof stores[number]) {
  await expect(dialog.getByLabel('门店名称')).toHaveValue(store?.name ?? '');
  await expect(dialog.getByLabel('地址')).toHaveValue(store?.address ?? '');
  for (const [label, value] of [['经度', store?.x], ['纬度', store?.y]] as const) {
    const field = dialog.getByLabel(label);
    if (value === undefined) await expect(field).toHaveValue('');
    else await expect.poll(async () => Number(await field.inputValue())).toBe(value);
  }
  await expect(dialog.getByLabel('开始营业')).toHaveValue(store?.openTime.slice(0, 5) ?? '10:00');
  await expect(dialog.getByLabel('结束营业')).toHaveValue(store?.closeTime.slice(0, 5) ?? '22:00');
}

test('初次编辑、放弃修改再打开、新建、换店均显示当次的六个字段', async ({ page }) => {
  await page.addInitScript(() => sessionStorage.setItem('fairdrop.token', 'store-fixture'));
  await page.route(url => url.pathname.startsWith('/api/'), route => {
    const path = new URL(route.request().url()).pathname;
    if (path === '/api/skin') return route.fulfill({ json: { skin: 'trendy-toy' } });
    if (path === '/api/users/me') return route.fulfill({ json: { id: 7, nickname: '店长', role: 'ADMIN' } });
    if (path === '/api/admin/stores') return route.fulfill({ json: { items: stores, total: stores.length } });
    throw new Error(`未知请求 ${path}`);
  });
  await page.goto('/admin/stores');
  const edit = (name: string) => page.getByRole('row').filter({ hasText: name }).getByRole('button', { name: /编\s*辑/ }).click();
  const dialog = page.getByRole('dialog');
  const close = async () => {
    await dialog.getByRole('button', { name: /取\s*消/ }).click();
    await expect(page.getByLabel('门店名称')).toHaveCount(0);
  };
  await edit(stores[0].name);
  await expectValues(dialog, stores[0]);
  await dialog.getByLabel('门店名称').fill('放弃的草稿');
  await close();
  await edit(stores[0].name);
  await expectValues(dialog, stores[0]);
  await close();
  await page.getByRole('button', { name: '新建门店' }).click();
  await expectValues(dialog);
  await close();
  await edit(stores[1].name);
  await expectValues(dialog, stores[1]);
});

for (const width of [375, 1280]) {
  test(`${width}px 公示卡内可读全部 20 款的名称和人数`, async ({ page }) => {
    await page.setViewportSize({ width, height: 800 });
    const skus = Array.from({ length: 20 }, (_, i) => ({ id: i + 1, name: `款式 ${i + 1}`, quota: i + 1 }));
    await page.route(url => url.pathname.startsWith('/api/'), route => {
      const path = new URL(route.request().url()).pathname;
      if (path === '/api/cs/status' && route.request().method() === 'GET') return route.fulfill({ json: { enabled: false } });
      if (path === '/api/skin') return route.fulfill({ json: { skin: 'trendy-toy' } });
      if (path === '/api/drops') return route.fulfill({ json: { serverTime: '2026-12-01T08:00:00', drops: [] } });
      if (path === '/api/draws/log') return route.fulfill({ body: '' });
      if (path === '/api/drops/7/draw') return route.fulfill({ json: {
        status: 'PUBLISHED', configHash: 'fixture', configSnapshot: JSON.stringify({
          dropId: 7, skus, beacon: { round: 5, chain: { source: 'fixed', period: 3, genesis: 1 } },
        }),
        winnersByBucket: Object.fromEntries(skus.map(sku => [`sku:${sku.id}`, sku.quota])),
      } });
      throw new Error(`未知请求 ${path}`);
    });
    await page.goto('/drops/7/draw');
    const card = page.getByRole('region', { name: '抽签公示' });
    const winners = card.getByRole('listitem');
    await expect(winners).toHaveText(skus.map(sku => `${sku.name} · ${sku.quota} 人`));
    await winners.last().scrollIntoViewIfNeeded();
    await expect(winners.last()).toBeInViewport({ ratio: 1 });
    const clipped = await winners.evaluateAll(items => items.filter(item => {
      const card = item.closest('section')!.getBoundingClientRect();
      const text = document.createRange();
      text.selectNodeContents(item);
      return Array.from(text.getClientRects()).some(rect => rect.width <= 0 || rect.height <= 0 ||
        rect.left < card.left || rect.right > card.right || rect.top < card.top || rect.bottom > card.bottom);
    }).map(item => item.textContent));
    expect(clipped).toEqual([]);
  });
}
