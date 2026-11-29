import { afterEach, describe, expect, it, vi } from 'vitest';
import { clockOffsetMs, isCalibrated, recordServerTime, resetServerClock, serverNow } from './serverClock';
import { parseBusinessTime } from './time';

afterEach(() => resetServerClock());

describe('服务端时钟', () => {
  it('按往返中点估计偏差，本机慢了也按服务端走', () => {
    const server = parseBusinessTime('2026-11-29T10:00:00');
    // 本机比服务端慢 5 分钟，请求往返 200ms
    const sent = server - 5 * 60_000 - 100;
    recordServerTime('2026-11-29T10:00:00', sent, sent + 200);
    expect(isCalibrated()).toBe(true);
    expect(clockOffsetMs()).toBe(5 * 60_000);
    vi.spyOn(Date, 'now').mockReturnValue(sent + 200);
    expect(serverNow()).toBe(server + 100);
  });

  it('时间格式不对就不改', () => {
    recordServerTime('坏的', 0, 0);
    expect(isCalibrated()).toBe(false);
  });
});
