import { describe, expect, it } from 'vitest';
import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { ReadinessPage, ReadinessPanel } from './ReadinessPage';
import { renderPage } from '../../test/render';
import { mockFetch, problem } from '../../test/fetchMock';
import type { DrawReadiness } from '../../api/types';

const base: DrawReadiness = {
  dropId: 1,
  ackMode: 'BROKER_CONFIRM',
  redisTime: '2026-11-29T10:00:00.000',
  closesAt: '2026-11-29T10:01:00',
  deadlinePassed: false,
  settleAfterCloseMillis: 15000,
  settled: false,
  mainQueue: { name: 'fairdrop.registration', ready: 3, unacked: 0, consumers: 1 },
  deadLetterQueue: { name: 'fairdrop.registration.dlq', ready: 0, unacked: 0, consumers: 0 },
  stream: { key: 'reg:stream', group: 'fairdrop-registration', length: 0, pending: 0, undelivered: 0, deadLetterLength: 0 },
  dbRegistrations: 12,
  redisBitcount: 13,
  bitcountNote: 'BITCOUNT 只做监控对比，不是事实来源',
  ready: false,
  reasons: ['还没到截止时间（按 Redis 时钟，还差 1 分 0 秒）', '主队列 fairdrop.registration 还有 3 条未投递（ready）'],
};

describe('开抽前检查面板', () => {
  it('不能开抽：写出原因、库里登记数、BITCOUNT 注明只用于监控、队列积压', async () => {
    mockFetch({ 'GET /api/skin': { body: { skin: 'trendy-toy' } } });
    renderPage(<ReadinessPanel data={base} />);
    expect(await screen.findByText('还不能开抽')).toBeInTheDocument();
    expect(screen.getByText(/还差 1 分 0 秒/)).toBeInTheDocument();
    expect(screen.getByText('12')).toBeInTheDocument();
    expect(screen.getByText('只用于监控，不参与判断')).toBeInTheDocument();
    expect(screen.getByText(/比库里多 1/)).toBeInTheDocument();
    expect(screen.getByText('3')).toBeInTheDocument();
    expect(screen.getByText('Stream（REDIS_STREAM 对照组）')).toBeInTheDocument();
  });

  it('可以开抽', async () => {
    mockFetch({ 'GET /api/skin': { body: { skin: 'trendy-toy' } } });
    renderPage(
      <ReadinessPanel
        data={{
          ...base,
          redisTime: '2026-11-29T10:02:00.000',
          deadlinePassed: true,
          settled: true,
          mainQueue: { ...base.mainQueue, ready: 0 },
          ready: true,
          reasons: [],
        }}
      />,
    );
    expect(await screen.findByText('可以开抽')).toBeInTheDocument();
  });

  it('SYNC_DB：截止和静置期注明按应用的时钟判断', async () => {
    mockFetch({ 'GET /api/skin': { body: { skin: 'trendy-toy' } } });
    renderPage(<ReadinessPanel data={{ ...base, ackMode: 'SYNC_DB', reasons: ['还没到截止时间（按应用时钟，还差 1 分 0 秒）'] }} />);
    expect(await screen.findByText('SYNC_DB')).toBeInTheDocument();
    expect(screen.getByLabelText(/按应用的时钟判断/)).toBeInTheDocument();
    expect(screen.getByText(/当前不是这个模式，照样要排空/)).toBeInTheDocument();
  });

  it('发售选择器读失败显示重试，恢复后可以继续选发售', async () => {
    mockFetch({
      'GET /api/skin': { body: { skin: 'trendy-toy' } },
      'GET /api/admin/drops': [problem(500, 'INTERNAL_ERROR', '读取发售失败'), { body: { items: [{ id: 12, title: '晴空' }] } }],
    });
    const user = userEvent.setup();
    renderPage(<ReadinessPage />);
    await screen.findByText('读取发售失败');
    expect(screen.queryByText('先选一场发售')).not.toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /重试/ }));
    await user.click(screen.getByRole('combobox', { name: '选择发售' }));
    expect(await screen.findByText('#12 晴空')).toBeInTheDocument();
  });

  it('查不到的队列显示查询失败，不显示成 0', async () => {
    mockFetch({ 'GET /api/skin': { body: { skin: 'trendy-toy' } } });
    renderPage(
      <ReadinessPanel
        data={{
          ...base,
          deadLetterQueue: { name: 'fairdrop.registration.dlq', ready: -1, unacked: -1, consumers: -1, error: '管理 API 不可用: ResourceAccessException' },
        }}
      />,
    );
    expect(await screen.findByText(/查询失败：管理 API 不可用/)).toBeInTheDocument();
  });
});
