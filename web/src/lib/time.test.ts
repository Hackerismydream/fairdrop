import { describe, expect, it } from 'vitest';
import { formatBusinessTime, formatCountdown, nextDeadline, parseBusinessTime, phaseAt, toBusinessTimeString } from './time';

const drop = (status: 'DRAFT' | 'PUBLISHED' | 'DRAWN' | 'CANCELLED' = 'PUBLISHED') => ({
  status,
  opensAt: '2026-12-20T20:00:00',
  closesAt: '2026-12-27T20:00:00',
});

describe('业务时间', () => {
  it('按东八区解析，不看浏览器时区', () => {
    // docs/getting-started.md 里的例子：2026-12-20 20:00（+08:00）= 1797768000000
    expect(parseBusinessTime('2026-12-20T20:00:00')).toBe(1797768000000);
    expect(parseBusinessTime('2026-12-20T20:00')).toBe(1797768000000);
    expect(parseBusinessTime('2026-11-29T08:34:05.47495')).toBe(Date.UTC(2026, 10, 29, 0, 34, 5, 474));
    expect(parseBusinessTime('不是时间')).toBeNaN();
  });

  it('来回转换不变', () => {
    expect(toBusinessTimeString(parseBusinessTime('2026-01-01T00:00:00'))).toBe('2026-01-01T00:00:00');
  });

  it('展示时直接拆字符串', () => {
    expect(formatBusinessTime('2026-11-29T08:34:05.47495')).toBe('2026-11-29 08:34');
    expect(formatBusinessTime('2026-11-29T08:34:05.47495', true)).toBe('2026-11-29 08:34:05');
    expect(formatBusinessTime(undefined)).toBe('—');
  });
});

describe('登记阶段，和后端 Drop.phaseAt 一样', () => {
  const opens = parseBusinessTime('2026-12-20T20:00:00');
  const closes = parseBusinessTime('2026-12-27T20:00:00');

  it('开放前、开放中、截止后', () => {
    expect(phaseAt(drop(), opens - 1)).toBe('UPCOMING');
    expect(phaseAt(drop(), opens)).toBe('OPEN');
    expect(phaseAt(drop(), closes - 1)).toBe('OPEN');
  });

  it('截止时刻不含：now == closesAt 已经截止', () => {
    expect(phaseAt(drop(), closes)).toBe('CLOSED');
  });

  it('草稿、取消不可用，已抽签算截止', () => {
    expect(phaseAt(drop('DRAFT'), opens)).toBe('UNAVAILABLE');
    expect(phaseAt(drop('CANCELLED'), opens)).toBe('UNAVAILABLE');
    expect(phaseAt(drop('DRAWN'), opens)).toBe('CLOSED');
  });

  it('下一个时间点', () => {
    expect(nextDeadline(drop(), opens - 1000)).toMatchObject({ label: '距开放登记', at: opens });
    expect(nextDeadline(drop(), opens)).toMatchObject({ label: '距登记截止', at: closes });
    expect(nextDeadline(drop(), closes).at).toBeUndefined();
  });
});

describe('倒计时文案', () => {
  it('不同长度', () => {
    expect(formatCountdown(65_000)).toBe('01:05');
    expect(formatCountdown(3_600_000 + 65_000)).toBe('01:01:05');
    expect(formatCountdown(2 * 86_400_000 + 3_600_000)).toBe('2 天 01:00:00');
    expect(formatCountdown(-5)).toBe('00:00');
  });
});
