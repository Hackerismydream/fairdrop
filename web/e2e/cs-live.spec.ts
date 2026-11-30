import { expect, test } from '@playwright/test';

test.use({ channel: 'chromium', trace: 'off', viewport: { width: 390, height: 844 } });

test('粉丝通过 SSE 收到确认单，取消后转人工，管理员结案', async ({ page, browser, baseURL }) => {
  test.skip(!process.env.FAIRDROP_CS_BROWSER_OWNER, '由 cs-e2e 提供隔离的本人订单');
  const owner = process.env.FAIRDROP_CS_BROWSER_OWNER!;
  await page.addInitScript((value) => sessionStorage.setItem('fairdrop.token', value), owner);
  await page.goto('/cs');
  await page.getByRole('button', { name: '开新对话' }).click();
  const input = page.getByRole('textbox', { name: '输入你的问题' });
  await input.fill('我想放弃这个订单');
  const response = page.waitForResponse(
    (r) => r.url().endsWith('/messages') && r.request().method() === 'POST',
  );
  await page.getByRole('button', { name: /发\s*送/ }).click();
  expect((await response).headers()['content-type']).toContain('text/event-stream');
  await expect(page.getByText('放弃中签确认单', { exact: true })).toBeVisible();
  await expect(page.getByText(/金额 79\.00 元/)).toBeVisible();
  await expect(page.getByRole('button', { name: '确认放弃' })).toBeEnabled();
  await page.getByRole('button', { name: /不\s*了/ }).click();
  await expect(page.getByText('已取消', { exact: true })).toBeVisible();
  const session = new URL(page.url()).pathname.split('/').at(-1)!;
  await page.getByRole('button', { name: '转人工' }).click();
  await page
    .getByRole('dialog')
    .getByRole('button', { name: /提\s*交/ })
    .click();
  await expect(input).toBeDisabled();
  await expect(page.getByText(/工作人员会在站外联系你/).first()).toBeVisible();

  const admin = await browser.newContext({ baseURL });
  try {
    const adminToken = process.env.FAIRDROP_CS_BROWSER_ADMIN;
    if (!adminToken) throw new Error('浏览器验证缺少管理员会话');
    await admin.addInitScript((value) => sessionStorage.setItem('fairdrop.token', value), adminToken);
    const operator = await admin.newPage();
    const queue = () =>
      operator.waitForResponse((r) => r.url().includes('/api/admin/cs/sessions?status=HANDOFF'));
    const firstQueue = queue();
    await operator.goto('/admin/cs');
    const before = (await (await firstQueue).json()) as { total: number };
    await operator.getByRole('link', { name: session }).click();
    await expect(operator.getByText('模型调用', { exact: true })).toBeVisible();
    await operator.getByRole('button', { name: '已处理' }).click();
    await expect(operator.getByText('工作人员已处理', { exact: true })).toBeVisible();
    const nextQueue = queue();
    await operator.getByRole('link', { name: '返回对话列表' }).click();
    const after = (await (await nextQueue).json()) as { total: number };
    expect(after.total).toBe(before.total - 1);
    await expect(operator.getByRole('link', { name: session })).toHaveCount(0);
    await operator.getByRole('combobox').click();
    await operator.getByText('全部会话', { exact: true }).click();
    await expect(
      operator.locator('p').filter({ has: operator.getByRole('link', { name: session }) }),
    ).toContainText('CLOSED');
    await operator.goto('/admin/cs/agents');
    await expect(operator.getByRole('cell', { name: 'UP', exact: true }).first()).toBeVisible();
    await page.reload();
    await expect(page.getByText('工作人员已处理', { exact: true })).toBeVisible();
  } finally {
    await admin.close();
  }
});
