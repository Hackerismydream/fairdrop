export type DrawStatus = 'PENDING' | 'FROZEN' | 'COMMITTED' | 'SEEDED' | 'DRAWN' | 'PUBLISHED' | 'CANCELLED';

export const statusLabels = {
  PENDING: '等待冻结', FROZEN: '名单已冻结', COMMITTED: '名单已承诺', SEEDED: '已取得随机数',
  DRAWN: '排名已生成', PUBLISHED: '结果已公布', CANCELLED: '已取消',
};

export const reasonLabels = {
  MULTI_ACCOUNT: '多账号',
  RATE_ABUSE: '异常频繁请求',
  MANUAL: '人工审核',
  SCALPER_LEAD: '关联到黄牛帖、经人工复核',
};

export type DrawResult =
  | { outcome: 'WON' | 'LOST'; bucketRank: number }
  | { outcome: 'WAITLIST'; bucketRank: number; waitlistPosition: number }
  | { outcome: 'EXCLUDED'; reasonCode: keyof typeof reasonLabels };

export interface MyDraw {
  drawStatus: Exclude<DrawStatus, 'CANCELLED'>;
  entry: 'NOT_FROZEN' | 'NOT_ENTERED' | 'ENTERED' | 'EXCLUDED';
  entryRef?: string;
  skuId?: number;
  skuName?: string;
  quota?: number;
  drawResult?: DrawResult;
}

export interface DrawConfig {
  schemaVersion: 1 | 2;
  dropId: number;
  skus: { id: number; name: string; quota: number; priceCents?: number }[];
  beacon: { round: number; chain: { genesis: number; period: number; source: 'drand' | 'fixed' } };
}

export interface Commitment {
  frozenAt: string;
  committedAt: string;
  entryCount: number;
  excludedCount: number;
  listHash: string;
  exclusionHash: string;
  originalRound: number;
  beaconRound: number;
  lateCommit: boolean;
}

export interface Announcement {
  title: string;
  body: string;
  anchor: { checkId: number; verdict: string; configHash: string };
  override?: { reason: string; fields: string[]; requestedAt: string; approvedAt: string };
}

export interface Draw {
  status: DrawStatus;
  config: DrawConfig;
  configHash: string;
  freezeAt: string;
  commitment?: Commitment;
  waitingForRandomness: boolean;
  randomness?: string;
  signature?: string;
  seededAt?: string;
  drawnAt?: string;
  publishedAt?: string;
  winnersByBucket?: Record<string, number>;
  cancellation?: { cancelledAt: string; reason: string };
  announcement?: Announcement;
}

export interface LogLine {
  roundNo: number;
  seq: number;
  createdAt: string;
  prevHash: string;
  entryHash: string;
  drawJsonSha256: string;
}

export interface ExclusionForm {
  userId: number;
  reasonCode: Exclude<keyof typeof reasonLabels, 'SCALPER_LEAD'>;
  note?: string;
}

export interface Exclusion {
  userId: number;
  reasonCode: keyof typeof reasonLabels;
  note?: string;
  decidedBy: number;
}

export function beaconTime(draw: Draw) {
  const { chain, round } = draw.config.beacon;
  return (chain.genesis + ((draw.commitment?.beaconRound ?? round) - 1) * chain.period) * 1000;
}

export function pollingInterval(status?: DrawStatus) {
  if (status === 'PUBLISHED' || status === 'CANCELLED') return false;
  return status === 'PENDING' || !status ? 30_000 : 3000;
}

export function verificationCommand(draw: Draw, origin: string) {
  if (draw.status !== 'PUBLISHED' && draw.status !== 'CANCELLED' && !draw.announcement) return;
  const checkDrand = draw.config.beacon.chain.source === 'drand' && draw.randomness && draw.signature;
  return `python3 tools/draw-verify/verify_draw.py --base-url ${origin} --drop ${draw.config.dropId} --log${checkDrand ? ' --check-drand' : ''}`;
}
