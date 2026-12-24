import { useEffect, useState, useSyncExternalStore } from 'react';
import { parseBusinessTime } from './time';

/**
 * 服务端时钟：倒计时以服务端时间为准，不信本机时钟（本机可能快几分钟，也可能不在东八区）。
 *
 * 每次拿到带 serverTime 的响应（GET /api/drops），记下「服务端时间 − 本机时间」的差值。
 * 服务端时间是在请求和响应之间的某一刻取的，按往返时间的一半估计，误差不超过半个往返。
 *
 * 注意：登记窗口最终按 Redis 的时钟判（见后端 register.lua），serverTime 来自应用的 Clock，
 * 两者在同一台机器上基本一致，截止前最后一两秒以登记接口的回答为准。
 */

let offsetMs = 0;
let calibrated = false;
const listeners = new Set<() => void>();

export function recordServerTime(serverTime: string, sentAtMs: number, receivedAtMs: number): void {
  const server = /(?:Z|[+-]\d{2}:\d{2})$/.test(serverTime) ? Date.parse(serverTime) : parseBusinessTime(serverTime);
  if (Number.isNaN(server)) {
    return;
  }
  const localMid = sentAtMs + (receivedAtMs - sentAtMs) / 2;
  offsetMs = server - localMid;
  calibrated = true;
  listeners.forEach((l) => l());
}

export function serverNow(): number {
  return Date.now() + offsetMs;
}

export function clockOffsetMs(): number {
  return offsetMs;
}

export function isCalibrated(): boolean {
  return calibrated;
}

/** 测试用：回到未校准状态。 */
export function resetServerClock(): void {
  offsetMs = 0;
  calibrated = false;
  listeners.forEach((l) => l());
}

function subscribe(listener: () => void) {
  listeners.add(listener);
  return () => listeners.delete(listener);
}

/** 当前的服务端时间（毫秒），每 intervalMs 刷新一次组件。 */
export function useServerNow(intervalMs = 1000): number {
  const offset = useSyncExternalStore(subscribe, clockOffsetMs, clockOffsetMs);
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    const id = window.setInterval(() => setNow(Date.now()), intervalMs);
    return () => window.clearInterval(id);
  }, [intervalMs]);
  return now + offset;
}
