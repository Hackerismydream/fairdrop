import { Tag } from 'antd';
import type { DropPhase, DropStatus } from '../api/types';

const PHASE: Record<DropPhase, { label: string; color: string; live?: boolean }> = {
  UPCOMING: { label: '未开始', color: 'processing' },
  OPEN: { label: '登记中', color: 'success', live: true },
  CLOSED: { label: '已截止', color: 'default' },
  UNAVAILABLE: { label: '未发布', color: 'default' },
};

/** 登记阶段：未开始 / 登记中 / 已截止。登记中带一个呼吸的小圆点。 */
export function PhaseBadge({ phase, solid = false }: { phase: DropPhase; solid?: boolean }) {
  const p = PHASE[phase];
  return (
    <Tag color={p.color} variant={solid ? 'solid' : 'filled'} className="fd-phase">
      {p.live ? <span className="fd-live-dot" aria-hidden="true" /> : null}
      {p.label}
    </Tag>
  );
}

const STATUS: Record<DropStatus, { label: string; color: string }> = {
  DRAFT: { label: '草稿', color: 'default' },
  PUBLISHED: { label: '已发布', color: 'blue' },
  DRAWN: { label: '已抽签', color: 'purple' },
  CANCELLED: { label: '已取消', color: 'red' },
};

/** 发售的生命周期状态（管理端用）。 */
export function DropStatusTag({ status }: { status: DropStatus }) {
  const s = STATUS[status];
  return (
    <Tag color={s.color} variant="filled">
      {s.label}
    </Tag>
  );
}
