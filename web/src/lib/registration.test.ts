import { describe, expect, it } from 'vitest';
import { ApiError } from '../api/client';
import { busyOutcome, describeMine, outcomeFromError, outcomeFromResponse, pollDelay, tagColorOf } from './registration';

const err = (status: number, code: string | undefined, message: string) => new ApiError({ status, code, message });

describe('登记结果：200 / 202', () => {
  it('200 REGISTERED', () => {
    const o = outcomeFromResponse({
      status: 200,
      data: { status: 'REGISTERED', message: '登记成功', dropId: 1, skuId: 1, acceptedAt: '2026-11-28T23:55:35.401' },
    });
    expect(o).toMatchObject({ kind: 'REGISTERED', tone: 'success', poll: false, skuId: 1 });
  });

  it('200 ALREADY_REGISTERED', () => {
    const o = outcomeFromResponse({
      status: 200,
      data: { status: 'ALREADY_REGISTERED', message: '你已经登记过这场发售', dropId: 1, skuId: 1 },
    });
    expect(o).toMatchObject({ kind: 'ALREADY_REGISTERED', tone: 'success', poll: false });
  });

  it('202 PROCESSING：要自动轮询，说清楚不是失败', () => {
    const o = outcomeFromResponse({
      status: 202,
      data: { status: 'PROCESSING', message: '处理中，请稍后查看', dropId: 1, skuId: 1, acceptedAt: '2026-11-28T23:55:35.401' },
    });
    expect(o).toMatchObject({ kind: 'PROCESSING', tone: 'info', poll: true });
    expect(o.description).toContain('不是失败');
  });

  it('核对模式的 202 不带款式：单独的说法，也要轮询', () => {
    const o = outcomeFromResponse({
      status: 202,
      data: { status: 'PROCESSING', message: '处理中，最终款式以「我的登记」为准，请稍后查看', dropId: 1 },
    });
    expect(o).toMatchObject({ kind: 'PROCESSING_VERIFYING', poll: true, skuId: undefined, code: 'PROCESSING' });
    expect(o.description).toContain('核对');
  });
});

describe('登记结果：错误', () => {
  it('409 REGISTRATION_SKU_LOCKED：款式直接用响应里的 skuId、skuName，不用再查「我的登记」', () => {
    const o = outcomeFromError(
      new ApiError({
        status: 409,
        code: 'REGISTRATION_SKU_LOCKED',
        message: '你在这场发售已经选了「晴空·常规款」，登记后不能更换；登记状态请查看「我的登记」',
        skuId: 1,
        skuName: '晴空·常规款',
      }),
    );
    expect(o).toMatchObject({ kind: 'SKU_LOCKED', skuId: 1, skuName: '晴空·常规款', lookupMine: false, poll: false });
    expect(o.description).toContain('第一次');
  });

  it('传了外壳的叫法就用它，不传还是「款式」', () => {
    const locked = err(409, 'REGISTRATION_SKU_LOCKED', 'x');
    expect(outcomeFromError(locked).title).toBe('登记后不能更换款式');
    const errors = [locked, err(400, 'SKU_NOT_IN_DROP', 'x'), err(0, 'NETWORK_ERROR', 'x')];
    for (const e of errors) {
      const o = outcomeFromError(e, { skuNoun: '鞋码' });
      expect(`${o.title}${o.description}`).toContain('鞋码');
      expect(`${o.title}${o.description}`).not.toContain('款式');
    }
    expect(describeMine({ dropId: 1, status: 'PROCESSING', skuId: 1, message: 'x' }, '鞋码').description).toContain('原来的鞋码');
  });

  it('核对模式下库里还没有行的 409 不点名款式：去查「我的登记」', () => {
    const o = outcomeFromError(err(409, 'REGISTRATION_SKU_LOCKED', '你在这场发售已经提交过登记，登记后不能更换款式；最终款式以「我的登记」为准'));
    expect(o).toMatchObject({ kind: 'SKU_LOCKED', lookupMine: true });
    expect(o.skuId).toBeUndefined();
    expect(o.skuName).toBeUndefined();
  });

  it('403 REAL_NAME_REQUIRED：引导去实名', () => {
    const o = outcomeFromError(err(403, 'REAL_NAME_REQUIRED', '潮玩发售需要先完成实名认证'));
    expect(o).toMatchObject({ kind: 'REAL_NAME_REQUIRED', action: 'REAL_NAME' });
  });

  it('别的外壳的 403 资格错误', () => {
    expect(outcomeFromError(err(403, 'STUDENT_ONLY', '只限在校生')).kind).toBe('NOT_ELIGIBLE');
  });

  it('不在登记窗口：还没开始、已截止', () => {
    expect(outcomeFromError(err(409, 'REGISTRATION_NOT_OPEN', '登记还没开始')).kind).toBe('NOT_OPEN');
    const closed = outcomeFromError(err(409, 'REGISTRATION_CLOSED', '登记已截止'));
    expect(closed.kind).toBe('CLOSED');
    expect(closed.description).toContain('不能补交');
  });

  it('404、400', () => {
    expect(outcomeFromError(err(404, 'DROP_NOT_FOUND', '发售不存在')).kind).toBe('DROP_NOT_FOUND');
    expect(outcomeFromError(err(400, 'SKU_NOT_IN_DROP', '款式不属于这场发售')).kind).toBe('SKU_INVALID');
    // 请求体不是合法 JSON、skuId 类型不对或者是小数
    expect(outcomeFromError(err(400, 'INVALID_REQUEST_BODY', '请求体格式不对')).kind).toBe('SKU_INVALID');
  });

  it('500、连不上：不说成功也不说失败', () => {
    const o = outcomeFromError(err(503, undefined, '服务暂时不可用'));
    expect(o.kind).toBe('UNKNOWN');
    expect(o.description).toContain('不能说明登记成功还是失败');
    expect(outcomeFromError(err(0, 'NETWORK_ERROR', '连不上')).kind).toBe('UNKNOWN');
    expect(outcomeFromError(new Error('x')).kind).toBe('UNKNOWN');
  });

  it('503 带 Retry-After：BUSY，不看 code（SERVICE_BUSY、ASYNC_TIMEOUT 一样）；不带 Retry-After 的 503 还是 UNKNOWN', () => {
    const busy = (code: string, retryAfterSeconds: number) =>
      new ApiError({ status: 503, code, message: '服务繁忙，请稍后重试', retryAfterSeconds });
    expect(outcomeFromError(busy('SERVICE_BUSY', 1))).toMatchObject({
      kind: 'BUSY',
      tone: 'warning',
      title: '服务繁忙，稍后再试',
      httpStatus: 503,
      code: 'SERVICE_BUSY',
      serverMessage: '服务繁忙，请稍后重试',
      retryAfterSeconds: 1,
      poll: false,
    });
    expect(outcomeFromError(busy('ASYNC_TIMEOUT', 1)).kind).toBe('BUSY');
    // 上限 10 秒
    expect(outcomeFromError(busy('SERVICE_BUSY', 30)).retryAfterSeconds).toBe(10);
    expect(busyOutcome(busy('SERVICE_BUSY', 1), { retrying: true }).title).toBe('人太多，正在重试');
    expect(outcomeFromError(err(503, 'SMS_NOT_CONFIGURED', '短信通道没配')).kind).toBe('UNKNOWN');
  });

  it('503 之后自动重试拿到 409 已截止：换一句话；平时的已截止照旧', () => {
    const closed = err(409, 'REGISTRATION_CLOSED', '登记已截止');
    const after = outcomeFromError(closed, { afterBusyRetry: true });
    expect(after).toMatchObject({ kind: 'CLOSED', title: '刚才那次没有确认成功，登记已截止', afterBusyRetry: true });
    expect(after.description).not.toContain('不能补交');
    expect(outcomeFromError(closed).description).toContain('不能补交');
  });

  it('503 之后自动重试拿到 202：标出来，面板据此提早给重交提示', () => {
    const r = { status: 202, data: { status: 'PROCESSING' as const, message: '处理中', dropId: 1, skuId: 1 } };
    expect(outcomeFromResponse(r, { afterBusyRetry: true })).toMatchObject({ kind: 'PROCESSING', afterBusyRetry: true });
    expect(outcomeFromResponse(r).afterBusyRetry).toBe(false);
  });
});

describe('我的登记', () => {
  it('平时的四种状态', () => {
    expect(describeMine({ dropId: 1, status: 'REGISTERED', skuId: 1, message: '已登记', verifying: false })).toMatchObject({
      label: '已登记',
      verifying: false,
    });
    expect(describeMine({ dropId: 1, status: 'PROCESSING', skuId: 1, message: 'x', verifying: false }).label).toBe('处理中');
    expect(describeMine({ dropId: 1, status: 'NOT_REGISTERED', message: '还没有登记', verifying: false }).label).toBe('未登记');
  });

  it('核对模式下的 PROCESSING、NOT_REGISTERED 换说法', () => {
    const p = describeMine({ dropId: 1, status: 'PROCESSING', message: 'x', verifying: true });
    expect(p).toMatchObject({ label: '处理中 · 核对中', verifying: true });
    const n = describeMine({ dropId: 1, status: 'NOT_REGISTERED', message: 'x', verifying: true });
    expect(n.verifying).toBe(true);
    expect(n.description).toContain('稍后再查');
  });

  it('旧版后端没有 verifying：PROCESSING 不带款式就当核对模式', () => {
    expect(describeMine({ dropId: 1, status: 'PROCESSING', message: 'x' }).verifying).toBe(true);
    expect(describeMine({ dropId: 1, status: 'PROCESSING', skuId: 2, message: 'x' }).verifying).toBe(false);
  });

  it('标签颜色只用 Tag 认得的状态色：处理中是 processing，不是 info', () => {
    const processing = describeMine({ dropId: 1, status: 'PROCESSING', skuId: 1, message: 'x', verifying: false });
    expect(tagColorOf(processing.tone)).toBe('processing');
    const verifying = describeMine({ dropId: 1, status: 'PROCESSING', message: 'x', verifying: true });
    expect(tagColorOf(verifying.tone)).toBe('processing');
    expect(tagColorOf(describeMine({ dropId: 1, status: 'REGISTERED', skuId: 1, message: 'x' }).tone)).toBe('success');
    expect(tagColorOf(describeMine({ dropId: 1, status: 'NOT_REGISTERED', message: 'x' }).tone)).toBe('default');
  });
});

describe('轮询间隔', () => {
  it('先快后慢', () => {
    expect(pollDelay(0)).toBe(1000);
    expect(pollDelay(15_000)).toBe(2000);
    expect(pollDelay(60_000)).toBe(5000);
  });
});
