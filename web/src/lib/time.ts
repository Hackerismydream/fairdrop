import type { Drop, DropPhase } from '../api/types';

/** 业务时区固定是 Asia/Shanghai（UTC+8，没有夏令时），和后端的 fairdrop.zone 一致。 */
const BUSINESS_OFFSET_MS = 8 * 60 * 60 * 1000;

const LOCAL_DATE_TIME = /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})(?::(\d{2})(?:\.(\d{1,9}))?)?$/;

/**
 * 后端的时间是业务时区的本地时间，不带时区（"2026-11-29T08:34:05.47495"）。
 * 按 UTC+8 换成毫秒时间戳，不依赖浏览器所在的时区。
 */
export function parseBusinessTime(value: string): number {
  const m = LOCAL_DATE_TIME.exec(value);
  if (!m) {
    return Number.NaN;
  }
  const [, y, mo, d, h, mi, s, frac] = m;
  const ms = frac ? Number(frac.slice(0, 3).padEnd(3, '0')) : 0;
  const utc = Date.UTC(Number(y), Number(mo) - 1, Number(d), Number(h), Number(mi), Number(s ?? 0), ms);
  return utc - BUSINESS_OFFSET_MS;
}

/** 毫秒时间戳 → 业务时区的本地时间字符串（"2026-11-29T08:34:05"），发给后端用。 */
export function toBusinessTimeString(epochMs: number): string {
  const d = new Date(epochMs + BUSINESS_OFFSET_MS);
  const p = (n: number) => String(n).padStart(2, '0');
  return `${d.getUTCFullYear()}-${p(d.getUTCMonth() + 1)}-${p(d.getUTCDate())}T${p(d.getUTCHours())}:${p(
    d.getUTCMinutes(),
  )}:${p(d.getUTCSeconds())}`;
}

/** 展示用："2026-11-29 08:34"。直接拆字符串，不做时区换算。 */
export function formatBusinessTime(value: string | undefined, withSeconds = false): string {
  if (!value) {
    return '—';
  }
  const m = LOCAL_DATE_TIME.exec(value);
  if (!m) {
    return value;
  }
  const [, y, mo, d, h, mi, s] = m;
  return `${y}-${mo}-${d} ${h}:${mi}${withSeconds ? `:${s ?? '00'}` : ''}`;
}

/** 展示用的短格式："11-29 08:34"。 */
export function formatShortTime(value: string): string {
  const m = LOCAL_DATE_TIME.exec(value);
  if (!m) {
    return value;
  }
  const [, , mo, d, h, mi] = m;
  return `${mo}-${d} ${h}:${mi}`;
}

/**
 * 按「服务端现在」现算登记阶段，规则和后端 Drop.phaseAt 一样：截止时间不含，now == closesAt 已经截止。
 * 后端返回的 phase 是它查询那一刻的；倒计时走到 0 时，前端用这个函数立刻切换显示，再去后端刷新。
 */
export function phaseAt(drop: Pick<Drop, 'status' | 'opensAt' | 'closesAt'>, nowMs: number): DropPhase {
  switch (drop.status) {
    case 'DRAFT':
    case 'CANCELLED':
      return 'UNAVAILABLE';
    case 'DRAWN':
      return 'CLOSED';
    case 'PUBLISHED': {
      if (nowMs < parseBusinessTime(drop.opensAt)) {
        return 'UPCOMING';
      }
      return nowMs < parseBusinessTime(drop.closesAt) ? 'OPEN' : 'CLOSED';
    }
  }
}

/** 倒计时文案："2 天 03:04:05"、"03:04:05"、"04:05"。 */
export function formatCountdown(ms: number): string {
  const total = Math.max(0, Math.floor(ms / 1000));
  const days = Math.floor(total / 86400);
  const hours = Math.floor((total % 86400) / 3600);
  const minutes = Math.floor((total % 3600) / 60);
  const seconds = total % 60;
  const p = (n: number) => String(n).padStart(2, '0');
  const clock = hours > 0 || days > 0 ? `${p(hours)}:${p(minutes)}:${p(seconds)}` : `${p(minutes)}:${p(seconds)}`;
  return days > 0 ? `${days} 天 ${clock}` : clock;
}

/** 下一个时间点：未开始时是开放时间，登记中是截止时间，其余没有。 */
export function nextDeadline(drop: Pick<Drop, 'status' | 'opensAt' | 'closesAt'>, nowMs: number) {
  const phase = phaseAt(drop, nowMs);
  if (phase === 'UPCOMING') {
    return { phase, label: '距开放登记', at: parseBusinessTime(drop.opensAt) };
  }
  if (phase === 'OPEN') {
    return { phase, label: '距登记截止', at: parseBusinessTime(drop.closesAt) };
  }
  return { phase, label: undefined, at: undefined };
}
