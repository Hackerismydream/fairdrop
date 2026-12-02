import { expect, test } from '@playwright/test';

test.skip(!process.env.PICKUP_ADMIN, '由 bench/pickup/smoke.sh --browser 准备合成订单');
test.use({ trace: 'off' });

test('管理员授权、终端扫码与重复请求、撤权和审计', async ({ browser }, info) => {
  test.setTimeout(60_000);
  const admin = await browser.newPage();
  admin.setDefaultTimeout(15_000);
  const terminal = await browser.newPage();
  terminal.setDefaultTimeout(15_000);
  const submit = terminal.getByRole('button', { name: '核销', exact: true });
  await admin.addInitScript(token => sessionStorage.setItem('fairdrop.token', token), process.env.PICKUP_ADMIN);
  await terminal.addInitScript(token => sessionStorage.setItem('fairdrop.token', token), process.env.PICKUP_TERMINAL);
  const health = await admin.request.get('/api/skin');
  expect(health.status()).toBe(200);
  await admin.goto('/admin/pickup');
  await admin.getByLabel('终端账号 ID').fill(process.env.PICKUP_TERMINAL_ID!);
  await admin.getByLabel('授权门店').click();
  await admin.getByText(process.env.PICKUP_STORE!, { exact: true }).click();
  await admin.getByRole('button', { name: '绑定门店' }).click();
  await expect(admin.getByRole('status')).toContainText('授权已更新');
  await terminal.goto('/pickup');
  await terminal.getByLabel('提货码').fill(process.env.PICKUP_CODE!);
  await submit.click();
  await expect(terminal.getByRole('status')).toContainText(process.env.PICKUP_ORDER!);
  await expect(terminal.getByRole('status')).toContainText('首次核销，可以交货');
  await terminal.screenshot({ path: info.outputPath('first.png'), mask: [terminal.getByLabel('提货码')] });
  const receipt = (await terminal.getByRole('status').textContent())!.split(' · 订单 ')[1];
  await submit.click();
  await expect(terminal.getByRole('status')).toContainText('已核销，请勿再次交货');
  await expect(terminal.getByRole('status')).toContainText('订单 ' + receipt);
  await terminal.screenshot({ path: info.outputPath('repeat.png'), mask: [terminal.getByLabel('提货码')] });
  await admin.getByRole('button', { name: '刷新记录' }).click();
  await expect(admin.getByText('订单 ' + receipt, { exact: true })).toBeVisible();
  await Promise.all([admin.waitForResponse(r => r.request().method() === 'DELETE'),
    admin.getByRole('button', { name: '撤销授权' }).click()]);
  await submit.click();
  await expect(terminal.getByRole('alert')).toContainText('账号未绑定门店终端');
  await admin.screenshot({ path: info.outputPath('admin.png') });
  await terminal.getByLabel('提货码').fill('');
  await terminal.screenshot({ path: info.outputPath('terminal.png') });
  await admin.close();
  await terminal.close();
});
