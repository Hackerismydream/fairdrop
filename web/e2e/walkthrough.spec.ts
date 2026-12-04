import { spawn, execFileSync } from 'node:child_process';
import { mkdirSync } from 'node:fs';
import path from 'node:path';
import { expect, test, type Browser, type BrowserContext, type Page } from '@playwright/test';

/**
 * 浏览器走查：用户端从登录到登记的每一种结果，管理端建门店、建发售并发布、截止前后各看一次开抽前检查。
 * 每一步截 1280 和 375 两种宽度，几步再截深色。截图存到 docs/screenshots/。
 *
 * 前提：compose 和后端（dev profile）都起好了，Vite 在 5173（没起的话 Playwright 会自己起）。
 * 会往开发库里写数据：一个 170 开头的演示用户、一家示例门店、两场几分钟后截止的示例发售。
 *
 * 两处为了截图做了安排，接口本身没有改：
 * - 「处理中」一闪就过去了（消费端收到消息就凑批写库，见配置项 consumer.receive-timeout、batch-max-wait），截不到。脚本在那一步用
 *   MySQL 的 LOCK TABLES fd_registration READ 让消费端写库慢几秒，登记接口照常回 202，锁一放开就落库。
 *   FAIRDROP_E2E_SLOW_CONSUMER=0 关掉。
 * - 核对模式：脚本最后 docker restart Redis 主节点（run_id 会变，后端就进核对模式），截核对中的「我的登记」。
 *   FAIRDROP_E2E_VERIFY=0 关掉。
 */

const SHOTS = process.env.FAIRDROP_WALKTHROUGH_SCREENSHOTS ?? path.resolve(import.meta.dirname, '../../docs/screenshots');
const API = process.env.FAIRDROP_API ?? 'http://127.0.0.1:8080';
const SLOW_CONSUMER = process.env.FAIRDROP_E2E_SLOW_CONSUMER !== '0';
const VERIFY_MODE = process.env.FAIRDROP_E2E_VERIFY !== '0';
const MYSQL = ['exec', 'fairdrop-mysql-1', 'mysql', '-ufairdrop', '-pfairdrop', 'fairdrop', '-N', '-e'];

mkdirSync(SHOTS, { recursive: true });

/** 演示用的 170 号段手机号。 */
function demoPhone(): string {
  return '170' + String(Math.floor(Math.random() * 1e8)).padStart(8, '0');
}

/** 格式和校验位都对、但地区码 999999 明显是假的证件号。后端演示版只查格式和校验位。 */
function demoIdNumber(): string {
  // 走查反复使用同一个开发库，固定生日只有 1000 个可用测试证件号。
  const birth = new Date(Date.UTC(1970, 0, 1 + Math.floor(Math.random() * 10_000)));
  const first17 = '999999' + birth.toISOString().slice(0, 10).replaceAll('-', '') + String(Math.floor(Math.random() * 1000)).padStart(3, '0');
  const w = [7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2];
  const c = '10X98765432';
  const sum = [...first17].reduce((s, ch, i) => s + Number(ch) * (w[i] ?? 0), 0);
  return first17 + c[sum % 11];
}

/** 业务时区的钟面时间，"2026-11-29 10:00"。 */
function wallClock(epochMs: number): string {
  const d = new Date(epochMs + 8 * 3600_000);
  const p = (n: number) => String(n).padStart(2, '0');
  return `${d.getUTCFullYear()}-${p(d.getUTCMonth() + 1)}-${p(d.getUTCDate())} ${p(d.getUTCHours())}:${p(d.getUTCMinutes())}`;
}

function parseBusiness(s: string): number {
  return Date.parse(s.slice(0, 19) + '+08:00');
}

/** 当前页面截两张：1280 宽和 375 宽。顺便检查 375 宽没有横向滚动。 */
async function shot(page: Page, name: string, opts: { dark?: boolean } = {}) {
  for (const width of [1280, 375]) {
    await page.setViewportSize({ width, height: width === 375 ? 812 : 800 });
    // 从页顶截：页面滚动过的话，吸顶的页头会盖在整页截图的中间
    await page.evaluate(() => window.scrollTo(0, 0));
    await page.waitForTimeout(350);
    const overflow = await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
    expect(overflow, `${name} 在 ${width}px 宽时有横向滚动`).toBeLessThanOrEqual(0);
    await page.screenshot({
      path: path.join(SHOTS, `${name}-${width}${opts.dark ? '-dark' : ''}.png`),
      fullPage: true,
      animations: 'disabled',
      // 整页截图里 fixed 的底部导航会停在第一屏的底边、压住正文；截图时让它排到页面最后。
      // 顶部的轻提示（「实名完成」之类）几秒就消失，截图里藏掉，免得挡住页头。
      style: '.fd-tabbar { position: static !important; } .ant-message { visibility: hidden !important; }',
    });
  }
  await page.setViewportSize({ width: 1280, height: 800 });
}

async function darkShot(page: Page, name: string) {
  await page.emulateMedia({ colorScheme: 'dark' });
  await page.waitForTimeout(300);
  await shot(page, name, { dark: true });
  await page.emulateMedia({ colorScheme: 'light' });
}

/** 记下页面的所有 console 输出，最后检查里面没有验证码和 token。 */
function watchConsole(page: Page, sink: string[]) {
  page.on('console', (msg) => sink.push(msg.text()));
  page.on('pageerror', (err) => sink.push(`pageerror: ${err.message}`));
}

/** 用键盘走完登录：Tab 到「获取验证码」，回车；验证码填好后回车提交。返回 dev 验证码。 */
async function loginWithKeyboard(page: Page, phone: string): Promise<string> {
  await page.getByLabel('手机号').fill(phone);
  await page.keyboard.press('Tab'); // 验证码输入框
  await page.keyboard.press('Tab'); // 获取验证码
  await expect(page.getByRole('button', { name: '获取验证码' })).toBeFocused();
  await page.keyboard.press('Enter');
  const codeEl = page.locator('.fd-code');
  await expect(codeEl).toBeVisible();
  const code = (await codeEl.textContent())?.trim() ?? '';
  expect(code).toMatch(/^\d{6}$/);
  await page.getByLabel('验证码').fill(code);
  await page.keyboard.press('Enter');
  return code;
}

/** 管理员登录。管理员手机号 60 秒内只能发一次码，碰上冷却就按 Retry-After 等。 */
async function loginAdmin(page: Page): Promise<string> {
  await page.goto('/login?redirect=%2Fadmin%2Fstores');
  await page.getByLabel('手机号').fill('13800000000');
  let code = '';
  for (let i = 0; i < 3 && !code; i++) {
    const button = page.getByRole('button', { name: /获取验证码|重新获取/ });
    await expect(button).toBeEnabled({ timeout: 90_000 });
    const [res] = await Promise.all([
      page.waitForResponse((r) => r.url().endsWith('/api/auth/code') && r.request().method() === 'POST'),
      button.click(),
    ]);
    if (res.status() === 200) {
      const { devCode } = (await res.json()) as { devCode?: string };
      expect(devCode).toMatch(/^\d{6}$/);
      // 页面上显示的就是这次发的码
      await expect(page.locator('.fd-code')).toHaveText(devCode ?? '');
      code = devCode ?? '';
    } else {
      expect(res.status()).toBe(429);
      await expect(page.getByText(/验证码发送太频繁/)).toBeVisible();
    }
  }
  expect(code).not.toBe('');
  await page.getByLabel('验证码').fill(code);
  await page.locator('#main').getByRole('button', { name: /^登\s?录$/ }).click();
  await page.waitForURL('**/admin/stores', { timeout: 15_000 });
  return code;
}

/**
 * 让消费端写库慢 seconds 秒：另一个会话拿着 fd_registration 的读锁，INSERT 要等，SELECT 不受影响。
 * 等到锁真的拿到了（SLEEP 已经在跑）才返回；released 在锁放开后完成。
 */
async function holdRegistrationReadLock(seconds: number): Promise<{ released: Promise<void> }> {
  const released = new Promise<void>((resolve) => {
    const child = spawn('docker', [...MYSQL, `LOCK TABLES fd_registration READ; SELECT SLEEP(${seconds});`], {
      stdio: 'ignore',
    });
    child.on('exit', () => resolve());
  });
  const deadline = Date.now() + 10_000;
  while (Date.now() < deadline) {
    const sleeping = execFileSync(
      'docker',
      [...MYSQL, "SELECT COUNT(*) FROM information_schema.PROCESSLIST WHERE INFO LIKE 'SELECT SLEEP(%'"],
      { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] },
    ).trim();
    if (Number(sleeping) > 0) return { released };
    await new Promise((r) => setTimeout(r, 100));
  }
  throw new Error('10 秒内没拿到 fd_registration 的读锁');
}

async function newContext(browser: Browser): Promise<BrowserContext> {
  return browser.newContext({ viewport: { width: 1280, height: 800 }, colorScheme: 'light' });
}

test('浏览器走查：用户端和管理端', async ({ browser, request }) => {
  const logs: string[] = [];
  const secrets: string[] = [];

  // 找一场登记中、至少两个款式的发售（dev 种子数据里的那场）。上一次走查建的演示发售可能还开着，
  // 它几分钟后就截止，所以挑截止最晚的那场。
  const list = (await (await request.get(`${API}/api/drops`)).json()) as {
    serverTime: string;
    drops: { id: number; title: string; phase: string; closesAt: string; skus: { id: number; name: string }[] }[];
  };
  const seed = list.drops
    .filter((d) => d.phase === 'OPEN' && d.skus.length >= 2)
    .sort((a, b) => parseBusiness(b.closesAt) - parseBusiness(a.closesAt))[0];
  expect(seed, '需要一场登记中、两个款式的发售（dev 种子数据）').toBeTruthy();
  if (!seed) return;
  const [skuA, skuB] = seed.skus;

  const userCtx = await newContext(browser);
  const user = await userCtx.newPage();
  watchConsole(user, logs);
  const phone = demoPhone();

  await test.step('发售列表', async () => {
    await user.goto('/');
    await expect(user.getByRole('heading', { name: '潮玩限量发售' })).toBeVisible();
    await expect(user.locator('.fd-drop-card').first()).toBeVisible();
    await expect(user.getByText(/服务端时间 \d\d:\d\d:\d\d/)).toBeVisible();
    await shot(user, '01-drops');
    await darkShot(user, '01-drops');
  });

  await test.step('发售详情（未登录）', async () => {
    await user.locator('.fd-drop-card', { hasText: seed.title }).click();
    await expect(user).toHaveURL(`/drops/${seed.id}`);
    await expect(user.getByRole('heading', { level: 1, name: seed.title })).toBeVisible();
    await expect(user.getByRole('timer')).toBeVisible();
    await shot(user, '02-drop-detail');
  });

  await test.step('登录：键盘操作，dev 验证码标明仅开发环境，60 秒冷却', async () => {
    await user.getByRole('button', { name: '登录后登记' }).click();
    await user.waitForURL('**/login?redirect=*');
    await shot(user, '03-login');
    await user.getByLabel('手机号').fill(phone);
    await user.getByRole('button', { name: '获取验证码' }).click();
    await expect(user.getByText('仅开发环境')).toBeVisible();
    await expect(user.getByRole('button', { name: /\d+ 秒后可重发/ })).toBeDisabled();
    await shot(user, '04-login-dev-code');
    // 用键盘再登一遍会撞冷却，所以这次直接填码，用回车提交
    const code = ((await user.locator('.fd-code').textContent()) ?? '').trim();
    secrets.push(code);
    await user.getByLabel('验证码').fill(code);
    await user.keyboard.press('Enter');
    await user.waitForURL(`**/drops/${seed.id}`);
  });

  await test.step('没实名就登记：403，引导去实名', async () => {
    await expect(user.getByText('潮玩发售需要先完成实名认证').first()).toBeVisible();
    await user.getByRole('radio', { name: new RegExp(skuA?.name ?? '') }).check();
    await user.getByRole('button', { name: '提交登记' }).click();
    await expect(user.getByText('需要先完成实名')).toBeVisible();
    await expect(user.getByText(/HTTP 403 · REAL_NAME_REQUIRED/)).toBeVisible();
    await shot(user, '05-register-real-name-required');
  });

  await test.step('实名', async () => {
    await user.locator('.fd-register-result').getByRole('button', { name: /去实名/ }).click();
    await user.waitForURL('**/me/real-name?redirect=*');
    await expect(user.getByRole('heading', { name: '实名认证' })).toBeVisible();
    await shot(user, '06-real-name');
    await user.getByLabel('姓名').fill('演示用户');
    await user.getByLabel('居民身份证号').fill(demoIdNumber());
    await user.getByRole('button', { name: '提交实名' }).click();
    await user.waitForURL(`**/drops/${seed.id}`);
    await expect(user.getByText('潮玩发售需要先完成实名认证')).toHaveCount(0);
  });

  await test.step('登记成功，立刻再点：202 处理中，自动变成已登记', async () => {
    const lock = SLOW_CONSUMER ? await holdRegistrationReadLock(8) : { released: Promise.resolve() };
    const submit = user.getByRole('button', { name: '提交登记' });
    await submit.click();
    await expect(user.locator('.ant-alert-title', { hasText: /^登记成功$/ })).toBeVisible();
    await submit.click();
    await expect(user.getByText('已受理，正在写入名单')).toBeVisible();
    await expect(user.getByText(/HTTP 202 · PROCESSING/)).toBeVisible();
    await shot(user, '07-register-processing');
    await expect(user.getByText('处理完成：已登记')).toBeVisible({ timeout: 30_000 });
    await lock.released;
    await shot(user, '08-register-processing-done');
    await darkShot(user, '08-register-processing-done');
  });

  await test.step('换款式：409，以第一次的款式为准', async () => {
    await user.getByRole('radio', { name: new RegExp(skuB?.name ?? '') }).check();
    await user.getByRole('button', { name: '提交登记' }).click();
    await expect(user.getByText('登记后不能更换款式')).toBeVisible();
    await expect(user.getByText(/HTTP 409 · REGISTRATION_SKU_LOCKED/)).toBeVisible();
    // 409 自己带着登记的款式名（skuName），不用再查「我的登记」
    await expect(user.locator('.fd-register-result strong', { hasText: skuA?.name ?? '' })).toBeVisible();
    await shot(user, '09-register-sku-locked');
  });

  await test.step('我的登记', async () => {
    await user.goto('/me');
    await expect(user.getByRole('heading', { name: '我的登记' })).toBeVisible();
    // 主体是 GET /api/users/me/registrations 的列表：库里的行，带款式名
    const row = user.getByRole('list', { name: '已写进名单的登记' }).locator('.fd-mine-row', { hasText: seed.title });
    await expect(row.getByText('已登记')).toBeVisible();
    await expect(row.getByText(`款式 ${skuA?.name ?? ''}`)).toBeVisible();
    await shot(user, '10-mine');
  });

  // ---------- 管理端 ----------
  const adminCtx = await newContext(browser);
  const admin = await adminCtx.newPage();
  watchConsole(admin, logs);
  const suffix = String(Date.now()).slice(-6);
  const storeName = `FairDrop 五角场店（示例 ${suffix}）`;

  await test.step('管理员登录、门店列表', async () => {
    secrets.push(await loginAdmin(admin));
    await expect(admin.getByRole('heading', { name: '门店管理' })).toBeVisible();
    await expect(admin.getByText('FairDrop 静安店（示例）').first()).toBeVisible();
    await shot(admin, '11-admin-stores');
  });

  await test.step('新建门店', async () => {
    await admin.getByRole('button', { name: '新建门店' }).click();
    const dialog = admin.getByRole('dialog');
    await dialog.getByLabel('门店名称').fill(storeName);
    await dialog.getByLabel('地址').fill('上海市杨浦区（示例地址）');
    await dialog.getByLabel('经度').fill('121.514');
    await dialog.getByLabel('纬度').fill('31.299');
    await shot(admin, '12-admin-store-form');
    await dialog.getByRole('button', { name: /^新\s?建$/ }).click();
    await expect(admin.getByText(`已新建「${storeName}」`)).toBeVisible();
    await expect(admin.getByLabel('门店名称')).toHaveCount(0);
    // 多次走查会留下历史门店，用本次名称的一部分查询，确保新店在第一页。
    await admin.getByLabel('按门店名搜索').fill(`示例 ${suffix}`);
    await admin.getByRole('button', { name: /搜\s?索/ }).click();
    const createdRow = admin.getByRole('row').filter({ hasText: storeName });
    await expect(createdRow).toBeVisible();
    // 再打开编辑：表单要带上这家店的数据；取消后再点新建，表单是空的
    await createdRow.getByRole('button', { name: /编\s?辑/ }).click();
    await expect(admin.getByRole('dialog').getByLabel('门店名称')).toHaveValue(storeName);
    await admin.getByRole('dialog').getByRole('button', { name: /^取\s?消$/ }).click();
    await expect(admin.getByLabel('门店名称')).toHaveCount(0);
    await admin.getByRole('button', { name: '新建门店' }).click();
    await expect(admin.getByRole('dialog').getByLabel('门店名称')).toHaveValue('');
    await admin.getByRole('dialog').getByRole('button', { name: /^取\s?消$/ }).click();
    await expect(admin.getByRole('dialog')).toBeHidden();
  });

  // 发售：已经开放、两分半后截止，截止前后各看一次开抽前检查
  const serverNow = parseBusiness(
    ((await (await request.get(`${API}/api/drops`)).json()) as { serverTime: string }).serverTime,
  );
  const opensAt = serverNow - 60_000;
  const closesAt = Math.ceil((serverNow + 150_000) / 60_000) * 60_000;
  const dropTitle = `【示例】云朵熊「星夜」演示 ${suffix}`;
  let dropId = 0;
  const cancelTitle = `【示例】星夜取消公示 ${suffix}`;
  let cancelId = 0;

  await test.step('建发售草稿并发布', async () => {
    await admin.getByRole('link', { name: '发售' }).click();
    await expect(admin.getByRole('heading', { name: '发售管理' })).toBeVisible();
    await admin.getByRole('button', { name: '新建草稿' }).click();
    await expect(admin.getByRole('heading', { name: '新建发售草稿' })).toBeVisible();
    await admin.getByLabel('标题').fill(dropTitle);
    for (const [label, at] of [
      ['开放登记', opensAt],
      ['登记截止', closesAt],
      ['抽签时间', closesAt + 60_000],
    ] as const) {
      const input = admin.getByLabel(label, { exact: true });
      await input.click();
      await input.fill(wallClock(at));
      await input.press('Enter');
    }
    await admin.getByLabel('款式 1 名称').fill('星夜·常规款');
    await admin.getByRole('button', { name: '加一个款式' }).click();
    await admin.getByLabel('款式 2 名称').fill('星夜·夜光隐藏款');
    await admin.getByLabel('名额').nth(1).fill('20');
    await admin.getByLabel('名额').nth(1).blur();
    await shot(admin, '13-admin-drop-form');
    await admin.getByRole('button', { name: '保存并发布' }).click();
    await expect(admin.getByText(`已发布「${dropTitle}」`)).toBeVisible();
    await admin.waitForURL('**/admin/drops');
    const row = admin.locator('tr', { hasText: dropTitle });
    await expect(row.getByText('已发布')).toBeVisible();
    // 从管理接口按标题找 id（用管理员页面自己的 token）
    const adminToken = await admin.evaluate(() => sessionStorage.getItem('fairdrop.token'));
    const res = await request.get(`${API}/api/admin/drops?status=PUBLISHED&page=1&size=100`, {
      headers: { Authorization: `Bearer ${adminToken ?? ''}` },
    });
    expect(res.status()).toBe(200);
    const page = (await res.json()) as { items: { id: number; title: string }[] };
    dropId = page.items.find((d) => d.title === dropTitle)?.id ?? 0;
    expect(dropId).toBeGreaterThan(0);
    const publication = await request.get(`${API}/api/drops/${dropId}/draw`);
    const doc = await publication.json() as { configSnapshot: string };
    const config = JSON.parse(doc.configSnapshot) as { beacon: { chain: { source: string } } };
    expect(config.beacon.chain.source, '走查需要 make run-e2e 启动的固定信标').toBe('fixed');
    // 同一登记窗口，晚一小时出数，留出足够的时间通过界面取消已承诺的名单。
    const headers = { Authorization: `Bearer ${adminToken ?? ''}` };
    const draft = await request.post(`${API}/api/admin/drops`, { headers, data: {
      title: cancelTitle, opensAt: wallClock(opensAt).replace(' ', 'T'), closesAt: wallClock(closesAt).replace(' ', 'T'),
      drawAt: wallClock(closesAt + 3600_000).replace(' ', 'T'), paymentWindowMinutes: 30, skus: [{ name: '星夜', totalQuota: 1 }],
    } });
    expect(draft.status()).toBe(201);
    cancelId = (await draft.json() as { id: number }).id;
    expect((await request.post(`${API}/api/admin/drops/${cancelId}/publish`, { headers })).status()).toBe(200);
    await shot(admin, '14-admin-drops');
    await row.getByRole('link', { name: '开抽控制台' }).click();
    await admin.getByRole('button', { name: '添加剔除' }).click();
    const adminMe = await request.get(`${API}/api/users/me`, { headers: { Authorization: `Bearer ${adminToken ?? ''}` } });
    const { id } = await adminMe.json() as { id: number };
    await admin.getByLabel('用户 ID').fill(String(id));
    await admin.getByRole('button', { name: '保存剔除记录' }).click();
    await expect(admin.getByText(`用户 #${id}`, { exact: true })).toBeVisible();
    await admin.getByRole('button', { name: /移\s?除/ }).click();
    await admin.getByRole('button', { name: '确认移除' }).click();
    await expect(admin.getByText('还没有剔除记录。')).toBeVisible();
  });

  await test.step('用户登记新发售：200 登记成功', async () => {
    await user.goto(`/drops/${dropId}`);
    await expect(user.getByRole('heading', { name: dropTitle })).toBeVisible();
    await user.getByRole('button', { name: '提交登记' }).click();
    await expect(user.locator('.ant-alert-title', { hasText: /^登记成功$/ })).toBeVisible();
    await expect(user.getByText(/HTTP 200 · REGISTERED/)).toBeVisible();
    // 200 是消息已可靠送达；写进名单还要一小会儿，「我的登记」会自己从处理中变成已登记
    await expect(user.locator('.fd-mine').getByText('已登记', { exact: true })).toBeVisible({ timeout: 15_000 });
    await shot(user, '15-register-success');
    await user.goto(`/drops/${cancelId}`);
    await user.getByRole('button', { name: '提交登记' }).click();
    await expect(user.locator('.fd-mine').getByText('已登记', { exact: true })).toBeVisible();
  });

  await test.step('开抽前检查：截止前', async () => {
    await admin.goto(`/admin/drops/${dropId}/readiness`);
    await expect(admin.getByRole('heading', { name: '还不能开抽' })).toBeVisible();
    await expect(admin.getByText(/还没到截止时间/)).toBeVisible();
    await expect(admin.getByText('只用于监控，不参与判断')).toBeVisible();
    await expect(admin.locator('.fd-bignum-value')).toHaveText('1', { timeout: 20_000 });
    await shot(admin, '16-admin-readiness-before');
    await darkShot(admin, '16-admin-readiness-before');
  });

  await test.step('开抽前检查：截止并过了静置期，自动刷新成可以开抽', async () => {
    const wait = closesAt + 15_000 - Date.now();
    await expect(admin.getByRole('heading', { name: '可以开抽' })).toBeVisible({ timeout: wait + 60_000 });
    await shot(admin, '17-admin-readiness-after');
    await darkShot(admin, '17-admin-readiness-after');
  });

  await test.step('截止后的用户端：列表和详情都显示已截止', async () => {
    await user.goto(`/drops/${dropId}`);
    await expect(user.getByRole('button', { name: '登记已截止' })).toBeDisabled();
  });

  await test.step('冻结、个人结果和抽签公示', async () => {
    await admin.goto(`/admin/drops/${dropId}/draw`);
    await admin.getByRole('button', { name: '立即冻结' }).click();
    await admin.getByRole('button', { name: '确认冻结' }).click();
    await expect(admin.getByText(/等第 .*轮随机数/)).toBeVisible();
    await shot(admin, '20-draw-console');
    await expect(user.getByRole('region', { name: '我的结果' }).getByText('中签', { exact: true }))
      .toBeVisible({ timeout: 100_000 });
    const ref = await user.getByRole('region', { name: '我的结果' }).locator('code').innerText();
    expect(ref).toMatch(/^[a-f0-9]{16}$/);
    await shot(user, '21-draw-result');
    await user.getByRole('link', { name: '查看完整公示' }).click();
    await expect(user.getByText(/#\d+ · 名单承诺/)).toBeVisible();
    const result = user.getByRole('link', { name: 'results.csv' });
    await expect(result).toHaveAttribute('href', `/api/drops/${dropId}/draw/results.csv`);
    const csv = await request.get(`${API}/api/drops/${dropId}/draw/results.csv`);
    expect(await csv.text()).toContain(ref);
    await expect(user.locator('.fd-draw-command')).toHaveText(
      `python3 tools/draw-verify/verify_draw.py --base-url ${new URL(user.url()).origin} --drop ${dropId} --log`);
    await shot(user, '22-draw-publication');
    await user.goto('/me');
    const item = user.locator('.fd-mine-row', { hasText: dropTitle });
    await expect(item.getByText('中签', { exact: true })).toBeVisible();
    await expect(item.locator('code')).toHaveText(ref);
  });

  await test.step('承诺后取消，已登记的用户可以核对取消记录和名单', async () => {
    await admin.goto(`/admin/drops/${cancelId}/draw`);
    await admin.getByRole('button', { name: '立即冻结' }).click();
    await admin.getByRole('button', { name: '确认冻结' }).click();
    await expect(admin.getByText(/等第 .*轮随机数/)).toBeVisible();
    await admin.getByRole('link', { name: '发售管理', exact: true }).click();
    await admin.locator('tr', { hasText: cancelTitle }).getByRole('button', { name: /取\s?消/ }).click();
    const dialog = admin.getByRole('dialog');
    await expect(dialog.getByRole('button', { name: '确认取消' })).toBeDisabled();
    await dialog.getByLabel(/取消原因/).fill('门店临时停业');
    await dialog.getByRole('button', { name: '确认取消' }).click();
    await expect(admin.locator('tr', { hasText: cancelTitle }).getByText('已取消')).toBeVisible();
    await user.goto('/me');
    await user.getByRole('link', { name: /查看取消原因/ }).filter({ hasText: cancelTitle }).click();
    await expect(user.getByText('取消原因 · 门店临时停业')).toBeVisible();
    await expect(user.getByText(/取消记录上的时间比第.*轮随机数产生时间早/)).toBeVisible();
    await expect(user.getByText(/#\d+ · 取消记录/)).toBeVisible();
    await expect(user.getByRole('link', { name: 'entries.csv' })).toBeVisible();
    await expect(user.getByRole('link', { name: 'results.csv' })).toHaveCount(0);
    await shot(user, '23-draw-cancelled');
  });

  if (VERIFY_MODE) {
    await test.step('核对模式：Redis 主节点重启后，「我的登记」怎么说', async () => {
      execFileSync('docker', ['restart', 'fairdrop-redis-master-1'], { stdio: 'ignore' });
      // 进程已启动时 Redis 仍可能在载入数据，应用的健康端点此时也可能返回 200。
      await expect(() => {
        const persistence = execFileSync('docker', ['exec', 'fairdrop-redis-master-1', 'redis-cli', '--raw', 'INFO', 'persistence'], {
          encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'],
        });
        expect(persistence).toMatch(/^loading:0\s*$/m);
      }).toPass({ timeout: 60_000 });
      await expect
        .poll(async () => (await request.get(`${API}/actuator/health`)).status(), { timeout: 60_000 })
        .toBe(200);
      // 换一个新用户：这个人还没登记，进核对模式后看到的是「名单里暂时没有 · 系统核对中」
      const ctx = await newContext(browser);
      const p = await ctx.newPage();
      watchConsole(p, logs);
      await p.goto(`/login?redirect=%2Fdrops%2F${seed.id}`);
      secrets.push(await loginWithKeyboard(p, demoPhone()));
      await p.waitForURL(`**/drops/${seed.id}`);
      await p.goto(`/me/real-name?redirect=%2Fdrops%2F${seed.id}`);
      await p.getByLabel('姓名').fill('演示用户');
      await p.getByLabel('居民身份证号').fill(demoIdNumber());
      await p.getByRole('button', { name: '提交实名' }).click();
      await p.waitForURL(`**/drops/${seed.id}`);
      // 第一个人提交登记时，登记脚本发现 Redis 换了进程，这场发售进核对模式：新登记确认了也只回 202
      const lock = SLOW_CONSUMER ? await holdRegistrationReadLock(12) : { released: Promise.resolve() };
      await p.getByRole('button', { name: '提交登记' }).click();
      await expect(p.getByText('已受理，系统正在核对')).toBeVisible();
      await expect(p.getByText('处理中 · 核对中')).toBeVisible();
      await shot(p, '18-register-verifying');
      // 原来那个用户看自己的登记：库里有行，照样是已登记；另一个还没登记的人看到的是核对中的说法
      await user.goto('/me');
      await expect(user.locator('.fd-mine-row', { hasText: seed.title }).getByText('已登记')).toBeVisible();
      const third = await newContext(browser);
      const q = await third.newPage();
      watchConsole(q, logs);
      await q.goto('/login?redirect=%2Fme');
      secrets.push(await loginWithKeyboard(q, demoPhone()));
      await q.waitForURL('**/me');
      // 库里没有他的行，列表是空的；登记中的发售逐场查 /me，核对中的放在列表上方
      const inFlight = q.getByRole('list', { name: '处理中、核对中的登记' }).locator('.fd-mine-row', { hasText: seed.title });
      await expect(inFlight.getByText('名单里暂时没有')).toBeVisible();
      await expect(inFlight.getByText('系统核对中')).toBeVisible();
      await shot(q, '19-mine-verifying');
      await lock.released;
      await expect(p.getByText('处理完成：已登记')).toBeVisible({ timeout: 60_000 });
      for (const c of [ctx, third]) {
        const token = await c.pages()[0]?.evaluate(() => sessionStorage.getItem('fairdrop.token'));
        if (token) secrets.push(token);
        await c.close();
      }
    });
  }

  await test.step('console 里没有验证码和 token', async () => {
    for (const p of [user, admin]) {
      const token = await p.evaluate(() => sessionStorage.getItem('fairdrop.token'));
      if (token) secrets.push(token);
    }
    expect(secrets.length).toBeGreaterThan(0);
    for (const line of logs) {
      for (const s of secrets) {
        expect(line, 'console 输出里出现了验证码或 token').not.toContain(s);
      }
    }
  });

  await userCtx.close();
  await adminCtx.close();
});
