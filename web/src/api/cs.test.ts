import { afterEach, expect, it, vi } from 'vitest';
import { readEvents, sendMessage, type StreamEvent } from './cs';

afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

it('keeps UTF-8 text and frame boundaries across reads and dispatches an unterminated final frame', async () => {
  const raw = new TextEncoder().encode(
    ': heartbeat\r\nevent: delta\r\ndata: {"text":"查单"}\r\n\r\nevent: done\ndata: {"result":"OK"}',
  );
  const stream = new ReadableStream<Uint8Array>({
    start(controller) {
      for (const byte of raw) controller.enqueue(Uint8Array.of(byte));
      controller.close();
    },
  });
  const got: StreamEvent[] = [];
  await readEvents(stream, (e) => got.push(e));
  expect(got).toEqual([
    { event: 'delta', data: { text: '查单' } },
    { event: 'done', data: { result: 'OK' } },
  ]);
});

it('waits for Retry-After and resends exactly the same message up to three times', async () => {
  vi.useFakeTimers();
  const request = vi.fn(() =>
    Promise.resolve(
      Response.json(
        { code: 'SERVICE_BUSY', detail: '繁忙' },
        { status: 503, headers: { 'Retry-After': '2' } },
      ),
    ),
  );
  vi.stubGlobal('fetch', request);
  const retry = vi.fn();
  const result = sendMessage('CS', '查订单', 'fan-message', vi.fn(), retry, new AbortController().signal);
  const rejected = expect(result).rejects.toMatchObject({ code: 'SERVICE_BUSY' });
  await vi.advanceTimersByTimeAsync(1999);
  expect(request).toHaveBeenCalledTimes(1);
  await vi.advanceTimersByTimeAsync(4001);
  await rejected;
  expect(request).toHaveBeenCalledTimes(4);
  expect(retry).toHaveBeenCalledTimes(3);
  for (const call of request.mock.calls as unknown as [string, RequestInit][])
    expect(call[1].body).toBe(JSON.stringify({ text: '查订单', clientMessageId: 'fan-message' }));
});

it('distinguishes a disconnected stream and a terminal error before streaming', async () => {
  const request = vi
    .fn()
    .mockResolvedValueOnce(
      new Response('event: turn\ndata: {"turnNo":1}\n\n', {
        headers: { 'Content-Type': 'text/event-stream' },
      }),
    )
    .mockResolvedValueOnce(
      Response.json({ code: 'CS_SESSION_HANDOFF', detail: '已转人工' }, { status: 409 }),
    );
  vi.stubGlobal('fetch', request);
  const send = () => sendMessage('CS', '查单', 'unique-id', vi.fn(), vi.fn(), new AbortController().signal);
  expect(await send()).toBe(false);
  await expect(send()).rejects.toMatchObject({ code: 'CS_SESSION_HANDOFF', message: '已转人工' });
  expect(request).toHaveBeenCalledTimes(2);
});
