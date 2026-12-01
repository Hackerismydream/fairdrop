import { api, ApiError, handleUnauthorized, parseRetryAfter, retryLaterSeconds } from './client';
import { getToken } from './session';
import { csText } from '../skins/copy/cs';

export interface SessionView {
  sessionNo: string;
  status: 'ACTIVE' | 'HANDOFF' | 'CLOSED';
  turns: number;
  maxTurns: number;
  turnState: 'RUNNING' | 'IDLE';
  closeReason?: keyof typeof csText.reasonsClosed;
  createdAt: string;
  lastActiveAt: string;
  phone?: string;
  handoffReason?: string;
}
export interface Action {
  actionNo: string;
  kind: 'FORFEIT';
  status: keyof typeof csText.cardState;
  turnNo: number;
  orderNo: string;
  dropTitle: string | null;
  skuName: string | null;
  amountCents: number | null;
  expiresAt: string;
  orderExpireAt: string | null;
  closeReason?: string;
  errorCode?: string;
}
export interface Tool {
  toolCallId: string;
  label: string;
  status: string;
}
export interface Message {
  turnNo: number;
  role: 'USER' | 'ASSISTANT' | 'SYSTEM';
  content: string;
  result?: string;
  errorCode?: string;
  tools?: Tool[];
}
export interface Detail extends SessionView {
  serverTime: string;
  messages: Message[];
  actions: Action[];
  modelCalls?: Record<string, number | null>;
}
export const base = '/api/cs/sessions';
export const getDetail = (no: string, admin = false, signal?: AbortSignal) =>
  api.get<Detail>((admin ? '/api/admin/cs/sessions' : base) + '/' + no, signal);

export type StreamEvent =
  | { event: 'turn'; data: { turnNo: number } }
  | { event: 'tool'; data: Tool }
  | { event: 'delta'; data: { text: string } }
  | { event: 'confirm'; data: Action }
  | { event: 'done'; data: { result: string; message?: string } };
export async function readEvents(stream: ReadableStream<Uint8Array>, accept: (e: StreamEvent) => void) {
  const reader = stream.getReader(),
    decode = new TextDecoder();
  let pending = '',
    name = '',
    data: string[] = [];
  const line = (value: string) => {
    value = value.replace(/\r$/, '');
    if (!value) {
      if (name && data.length)
        accept({ event: name, data: JSON.parse(data.join('\n')) as unknown } as StreamEvent);
      data = [];
      name = '';
      return;
    }
    if (value.startsWith('event:')) name = value.slice(6).trim();
    if (value.startsWith('data:')) data.push(value.slice(5).replace(/^ /, ''));
  };
  try {
    for (;;) {
      const { done, value } = await reader.read();
      pending += decode.decode(value, { stream: !done });
      let end = pending.indexOf('\n');
      while (end >= 0) {
        line(pending.slice(0, end));
        pending = pending.slice(end + 1);
        end = pending.indexOf('\n');
      }
      if (done) {
        if (pending) line(pending);
        line('');
        return;
      }
    }
  } finally {
    reader.releaseLock();
  }
}
export async function sendMessage(
  no: string,
  text: string,
  id: string,
  onEvent: (e: StreamEvent) => void,
  onRetry: () => void,
  signal: AbortSignal,
) {
  const token = getToken();
  const ensureOwner = () => {
    signal.throwIfAborted();
    if (getToken() !== token) throw new DOMException('Aborted', 'AbortError');
  };
  const body = JSON.stringify({ text, clientMessageId: id });
  for (let attempt = 0; ; attempt++) {
    ensureOwner();
    const res = await fetch(base + '/' + no + '/messages', {
      method: 'POST',
      signal,
      body,
      headers: {
        Authorization: 'Bearer ' + (token ?? ''),
        'Content-Type': 'application/json',
        Accept: 'text/event-stream, application/problem+json',
      },
    });
    ensureOwner();
    if (res.ok && res.headers.get('Content-Type')?.includes('text/event-stream') && res.body) {
      let ended = false;
      await readEvents(res.body, (e) => {
        ensureOwner();
        if (e.event === 'done') ended = true;
        onEvent(e);
      });
      return ended;
    }
    const error = (await res.json().catch(() => ({}))) as {
      code?: string;
      detail?: string;
      message?: string;
    };
    ensureOwner();
    if (res.status === 401) handleUnauthorized(token);
    const failure = new ApiError({
      status: res.status,
      code: error.code,
      message: error.detail ?? error.message ?? csText.failure,
      retryAfterSeconds: parseRetryAfter(res.headers.get('Retry-After')),
    });
    const seconds = retryLaterSeconds(failure);
    if (seconds === undefined || attempt >= 3) throw failure;
    onRetry();
    await new Promise<void>((resolve, reject) => {
      signal.throwIfAborted();
      const stop = () => {
        clearTimeout(timer);
        reject(new DOMException('Aborted', 'AbortError'));
      };
      const timer = setTimeout(
        () => {
          signal.removeEventListener('abort', stop);
          resolve();
        },
        Math.max(0, seconds) * 1000,
      );
      signal.addEventListener('abort', stop, { once: true });
    });
  }
}
