import { act, renderHook } from '@testing-library/react';
import { QueryClientProvider, useQuery } from '@tanstack/react-query';
import { expect, it, vi } from 'vitest';
import { createQueryClient } from '../../queryClient';
import { mockFetch, problem } from '../../test/fetchMock';
import { pollingInterval } from '../domain/draw';
import { drawDocument, log } from '../queries';

it.each([['', 0], ['{"seq":4}\n', 1], ['{"seq":4}\n{"seq":5}\n', 2]])(
  '读取空、单行和多行 NDJSON，保持日志顺序', async (body, count) => {
    const fetcher = vi.fn<typeof fetch>().mockResolvedValue(new Response(String(body)));
    vi.stubGlobal('fetch', fetcher);
    const rows = await log(7, new AbortController().signal);
    expect(rows.map(line => line.seq)).toEqual([4, 5].slice(0, Number(count)));
    const [url, init] = fetcher.mock.calls[0]!;
    expect(url).toBe('/api/draws/log?dropId=7');
    expect(new Headers(init?.headers).get('Accept')).toContain('application/x-ndjson');
  });

it('承诺后的取消及公告从响应中的原文读取，忽略外加的展示字段', async () => {
  const client = createQueryClient();
  mockFetch({ 'GET /api/drops/7/draw': { body: {
    status: 'CANCELLED', configSnapshot: JSON.stringify({ dropId: 7 }), waitingForRandomness: false,
    cancellation: { record: JSON.stringify({ reason: '门店停业', cancelledAt: '2026-01-01T10:00:00.000+08:00' }), reason: '另一个原因' },
    announcement: { title: '发售', body: '按款抽签', verdict: 'CONSISTENT',
      anchor: JSON.stringify({ verdict: 'INCONSISTENT', configHash: 'h', checkId: 1 }),
      overrideRecord: JSON.stringify({ fields: ['quota'], reason: '复核名额', approvedAt: 't2', requestedAt: 't1' }) },
  } } });
  const data = await client.query(drawDocument(7));
  expect(data.cancellation?.reason).toBe('门店停业');
  expect(data.announcement?.anchor.verdict).toBe('INCONSISTENT');
  expect(data.announcement?.override?.reason).toBe('复核名额');
});

it('状态轮询在 404 和终态停止，等待期间依状态选择间隔', async () => {
  const client = createQueryClient();
  const options = drawDocument(3);
  vi.useFakeTimers();
  const { calls } = mockFetch({ 'GET /api/drops/3/draw': problem(404, 'DROP_NOT_FOUND', '发售不存在') });
  const { result } = renderHook(() => useQuery(options), {
    wrapper: ({ children }) => <QueryClientProvider client={client}>{children}</QueryClientProvider>,
  });
  try {
    await act(async () => { await vi.advanceTimersByTimeAsync(10); });
    expect(result.current.isError).toBe(true);
    await act(async () => { await vi.advanceTimersByTimeAsync(60_000); });
    expect(calls).toHaveLength(1);
  } finally {
    vi.useRealTimers();
  }
  expect(pollingInterval('PUBLISHED')).toBe(false);
  expect(pollingInterval('CANCELLED')).toBe(false);
  expect(pollingInterval('PENDING')).toBe(30_000);
  expect(pollingInterval('COMMITTED')).toBe(3000);
});
