import { QueryClient } from '@tanstack/react-query';
import { clearPrivateQueries } from '../auth/useSession';
import { afterEach, expect, it, vi } from 'vitest';
import { clearToken, getToken, sessionExpired, setToken } from './session';
import { setUnauthorizedHandler } from './client';
import { getDetail, readEvents, sendMessage, type StreamEvent } from './cs';

afterEach(() => {
  clearToken();
  setUnauthorizedHandler(null);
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

it('a 401 expires only the account that sent the message', async () => {
  const redirect = vi.fn();
  setUnauthorizedHandler(redirect);
  setToken('fan-a');
  vi.stubGlobal(
    'fetch',
    vi.fn().mockResolvedValue(Response.json({}, { status: 401 })),
  );
  const send = () =>
    sendMessage('CS', '查订单', 'session-guard', vi.fn(), vi.fn(), new AbortController().signal);
  const late = send();
  setToken('fan-b');
  await expect(late).rejects.toMatchObject({ name: 'AbortError' });
  expect(getToken()).toBe('fan-b');
  expect(redirect).not.toHaveBeenCalled();
  await expect(send()).rejects.toMatchObject({ status: 401 });
  expect(getToken()).toBeNull();
  expect(sessionExpired()).toBe(true);
  expect(redirect).toHaveBeenCalledTimes(1);
});

it('does not deliver a delayed SSE chunk after switching accounts', async () => {
  let writer!: ReadableStreamDefaultController<Uint8Array>;
  const encode = new TextEncoder();
  const stream = new ReadableStream<Uint8Array>({
    start(controller) {
      writer = controller;
    },
  });
  vi.stubGlobal(
    'fetch',
    vi.fn().mockResolvedValue(new Response(stream, { headers: { 'Content-Type': 'text/event-stream' } })),
  );
  setToken('fan-a');
  let began!: () => void;
  const started = new Promise<void>((resolve) => {
    began = resolve;
  });
  const accept = vi.fn(() => began());
  const pending = sendMessage('CS', '查询', 'switch-accounts', accept, vi.fn(), new AbortController().signal);
  writer.enqueue(encode.encode('event: turn\ndata: {"turnNo":1}\n\n'));
  await started;
  setToken('fan-b');
  writer.enqueue(encode.encode('event: delta\ndata: {"text":"本人回执"}\n\n'));
  writer.close();
  await expect(pending).rejects.toMatchObject({ name: 'AbortError' });
  expect(accept).toHaveBeenCalledTimes(1);
});

it('stops a queued 503 retry when the original account signs out', async () => {
  vi.useFakeTimers();
  setToken('fan-a');
  const request = vi.fn().mockResolvedValue(Response.json({}, { status: 503, headers: { 'Retry-After': '1' } }));
  vi.stubGlobal('fetch', request);
  const retry = vi.fn();
  const pending = sendMessage('CS', '查询', 'retry-account', vi.fn(), retry, new AbortController().signal);
  const rejected = expect(pending).rejects.toMatchObject({ name: 'AbortError' });
  await vi.advanceTimersByTimeAsync(0);
  expect(retry).toHaveBeenCalledTimes(1);
  clearToken();
  setToken('fan-b');
  await vi.advanceTimersByTimeAsync(1000);
  await rejected;
  expect(request).toHaveBeenCalledTimes(1);
});

it('evicts private helpdesk data and cancels a late conversation read on account change', async () => {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  let finish!: (value: Response) => void;
  const request = new Promise<Response>((resolve) => {
    finish = resolve;
  });
  const fetcher = vi.fn<typeof fetch>().mockReturnValue(request);
  vi.stubGlobal('fetch', fetcher);
  setToken('fan-a');
  const old = ['cs', 1, false, 'CS-old'];
  client.setQueryData(['cs', 1, 'list'], ['old session']);
  client.setQueryData(['admin', 'cs-list'], ['old handoff']);
  client.setQueryData(['cs-status'], { enabled: true });
  const pending = client
    .query({ queryKey: old, queryFn: ({ signal }) => getDetail('CS-old', false, signal) })
    .catch(() => undefined);
  clearPrivateQueries(client);
  setToken('fan-b');
  expect(fetcher.mock.calls[0]?.[1]?.signal?.aborted).toBe(true);
  finish(Response.json({ sessionNo: 'CS-old' }));
  await pending;
  expect(client.getQueryData(old)).toBeUndefined();
  expect(client.getQueryData(['cs', 1, 'list'])).toBeUndefined();
  expect(client.getQueryData(['admin', 'cs-list'])).toBeUndefined();
  expect(client.getQueryData(['cs-status'])).toEqual({ enabled: true });
  client.clear();
});
