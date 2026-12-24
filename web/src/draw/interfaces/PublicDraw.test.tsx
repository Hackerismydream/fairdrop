import { cleanup, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { expect, it } from 'vitest';
import { beaconTime, type Draw, type DrawResult, type DrawStatus } from '../domain/draw';
import { DrawSummary } from './DrawSummary';
import { MyResult } from './MyResult';

const config: Draw['config'] = {
  schemaVersion: 1, dropId: 7, skus: [{ id: 12, name: '星夜', quota: 1 }],
  beacon: { chain: { source: 'drand', genesis: 1700000000, period: 3 }, round: 10 },
};
const doc: Draw = {
  config, configHash: 'config-hash', status: 'PENDING', freezeAt: '2023-11-15T06:13:40.000+08:00', waitingForRandomness: false,
};
const commitment: NonNullable<Draw['commitment']> = {
  frozenAt: doc.freezeAt, committedAt: doc.freezeAt, listHash: 'list-hash', exclusionHash: 'exclusion-hash',
  entryCount: 2, excludedCount: 1, originalRound: 10, beaconRound: 12, lateCommit: true,
};
function show(draw: Draw) {
  return render(<MemoryRouter><DrawSummary draw={draw} /></MemoryRouter>);
}

it.each<DrawStatus>(['PENDING', 'COMMITTED', 'SEEDED', 'DRAWN'])('%s 没有公告时仅开放已就绪的文件', status => {
  show({ ...doc, status, commitment: status === 'PENDING' ? undefined : commitment,
    randomness: status === 'SEEDED' || status === 'DRAWN' ? 'random' : undefined, signature: 'sig' });
  expect(screen.getByRole('link', { name: 'draw.json' })).toHaveAttribute('download', 'draw.json');
  expect(!!screen.queryByRole('link', { name: 'entries.csv' })).toBe(status !== 'PENDING');
  expect(screen.queryByRole('link', { name: 'results.csv' })).toBeNull();
  expect(screen.queryByText('git clone <仓库地址>')).toBeNull();
  expect(screen.queryByText(/verify_draw\.py/)).toBeNull();
});

it('承诺后取消保留名单，按实际轮次计算时间差，支持取消核对', () => {
  const draw = { ...doc, commitment };
  const cancelledAt = new Date(beaconTime(draw) - 1250).toISOString();
  show({ ...draw, status: 'CANCELLED', cancellation: { cancelledAt, reason: '门店停业' } });
  expect(screen.getByText(/取消原因 · 门店停业/)).toBeVisible();
  expect(screen.getByText(/第 12 轮随机数产生时间早 1.25 秒/)).toBeVisible();
  expect(screen.getByText(/原定第 10 轮，顺延到第 12 轮/)).toBeVisible();
  expect(screen.getByRole('link', { name: 'exclusions.csv' })).toBeVisible();
  expect(screen.queryByRole('link', { name: 'results.csv' })).toBeNull();
  expect(screen.getByText('git clone <仓库地址>')).toBeVisible();
  expect(screen.getByText(/verify_draw\.py/)).not.toHaveTextContent('--check-drand');
});

it('公布结果、仅核对公告和联网核对的条件分别取自公示文件', () => {
  const published: Draw = { ...doc, status: 'PUBLISHED', commitment, randomness: 'random', signature: 'sig',
    winnersByBucket: { 'sku:12': 1 } };
  show(published);
  expect(screen.getByText('星夜 · 1 人')).toBeVisible();
  expect(screen.getByRole('link', { name: 'results.csv' })).toHaveAttribute('href', '/api/drops/7/draw/results.csv');
  expect(screen.getByText('git clone <仓库地址>')).toBeVisible();
  expect(screen.getByText(/verify_draw\.py/)).toHaveTextContent('--log --check-drand');
  cleanup();
  show({ ...published, config: { ...config, beacon: { ...config.beacon, chain: { ...config.beacon.chain, source: 'fixed' } } } });
  expect(screen.getByText('git clone <仓库地址>')).toBeVisible();
  expect(screen.getByText(/verify_draw\.py/)).not.toHaveTextContent('--check-drand');
  cleanup();
  show({ ...doc, announcement: { title: '公告', body: '内容', anchor: { verdict: 'CONSISTENT', configHash: 'h', checkId: 2 } } });
  expect(screen.getByText('核对公告')).toBeVisible();
  expect(screen.getByText('git clone <仓库地址>')).toBeVisible();
  expect(screen.getByText(/verify_draw\.py/)).not.toHaveTextContent('--check-drand');
});

it.each<[DrawResult, string]>([
  [{ outcome: 'WON', bucketRank: 1 }, '中签'],
  [{ outcome: 'WAITLIST', bucketRank: 4, waitlistPosition: 3 }, '候补第 3 位'],
  [{ outcome: 'LOST', bucketRank: 2 }, '名额已转先到先得'],
  [{ outcome: 'EXCLUDED', reasonCode: 'RATE_ABUSE' }, '未进入抽签名单 · 异常频繁请求'],
])('按本人结果展示名次或原因并标出匿名编号', (drawResult, label) => {
  render(<MyResult config={config} data={{ drawStatus: 'PUBLISHED', entry: drawResult.outcome === 'EXCLUDED' ? 'EXCLUDED' : 'ENTERED',
    skuName: '星夜', quota: 1, entryRef: '1234567890abcdef', drawResult }} />);
  expect(screen.getByText(label)).toBeVisible();
  expect(screen.getByText('1234567890abcdef')).toBeVisible();
});

it('冻结前隐藏结果卡；冻结后区分入围等待和未参加', () => {
  const { rerender } = render(<MyResult config={config} data={{ entry: 'NOT_FROZEN', drawStatus: 'PENDING' }} />);
  expect(screen.queryByRole('heading')).toBeNull();
  rerender(<MyResult config={config} data={{ entry: 'ENTERED', entryRef: '1234567890abcdef', drawStatus: 'COMMITTED' }} />);
  expect(screen.getByText('已进入抽签名单，等待公布')).toBeVisible();
  rerender(<MyResult config={config} data={{ entry: 'NOT_ENTERED', drawStatus: 'PUBLISHED' }} />);
  expect(screen.getByText('你没有参加这场抽签')).toBeVisible();
});
