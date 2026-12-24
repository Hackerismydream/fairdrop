import { useEffect, useRef } from 'react';
import type { Drop, DropPhase } from '../api/types';
import { useServerNow } from '../lib/serverClock';
import { formatCountdown, nextDeadline } from '../lib/time';

interface Props {
  drop: Pick<Drop, 'status' | 'opensAt' | 'closesAt'>;
  /** 按服务端时间跨过开放或截止时刻时调用，用来刷新后端数据 */
  onPhaseChange?: (phase: DropPhase) => void;
  size?: 'small' | 'large';
}

/** 倒计时，以服务端时间为准（见 lib/serverClock）。 */
export function Countdown({ drop, onPhaseChange, size = 'small' }: Props) {
  const now = useServerNow();
  const next = nextDeadline(drop, now);
  const last = useRef(next.phase);
  useEffect(() => {
    if (last.current !== next.phase) {
      last.current = next.phase;
      onPhaseChange?.(next.phase);
    }
  }, [next.phase, onPhaseChange]);

  if (next.at === undefined) {
    return (
      <span className={`fd-countdown fd-countdown-${size} is-ended`}>
        {next.phase === 'CLOSED' ? '登记已截止' : '暂不开放'}
      </span>
    );
  }
  return (
    <span className={`fd-countdown fd-countdown-${size}`}>
      <span className="fd-countdown-label">{next.label}</span>
      <span className="fd-countdown-value" role="timer" aria-live="off">
        {formatCountdown(next.at - now)}
      </span>
    </span>
  );
}
