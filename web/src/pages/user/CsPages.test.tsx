import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter, Route, Routes } from 'react-router';
import { afterEach, expect, it, vi } from 'vitest';
import { CsAdmin } from '../admin/CsAdmin';
import { createQueryClient } from '../../queryClient';
import { CsDetail, ActionCard } from './CsPages';
import { csText } from '../../skins/copy/cs';
import { api } from '../../api/client';
import * as cs from '../../api/cs';
import type { Action, Detail } from '../../api/cs';

vi.mock('../../auth/useSession', () => ({ useSession: () => ({ me: { id: 42 } }) }));
afterEach(() => {
  vi.restoreAllMocks();
});
const now = '2026-12-01T10:00:00+08:00';
const session: Detail = {
  sessionNo: 'CS',
  status: 'ACTIVE',
  turnState: 'IDLE',
  createdAt: now,
  lastActiveAt: now,
  serverTime: now,
  turns: 0,
  maxTurns: 20,
  actions: [],
  messages: [],
};
const card: Action = {
  actionNo: 'CA',
  orderNo: 'FD',
  kind: 'FORFEIT',
  status: 'PENDING',
  turnNo: 1,
  dropTitle: '潮汐邮局',
  skuName: '苍蓝鲸',
  expiresAt: '2026-12-01T10:10:00+08:00',
  orderExpireAt: now,
  amountCents: 6800,
};
function mount(node: React.ReactNode) {
  return render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <MemoryRouter initialEntries={['/cs/CS']}>
        <Routes>
          <Route path="/cs/:sessionNo" element={node} />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}
it.each(Object.entries(csText.reasonsClosed))(
  'explains %s closure and locks the input',
  async (reason, expected) => {
    vi.spyOn(cs, 'getDetail').mockResolvedValue({
      ...session,
      status: 'CLOSED',
      closeReason: reason as Detail['closeReason'],
    });
    mount(<CsDetail />);
    expect(await screen.findByText(expected)).toBeInTheDocument();
    expect(screen.getByPlaceholderText(csText.prompt)).toBeDisabled();
  },
);
it('shows the handoff banner and renders the transcript as ordinary text', async () => {
  vi.spyOn(cs, 'getDetail').mockResolvedValue({
    ...session,
    status: 'HANDOFF',
    messages: [{ role: 'ASSISTANT', turnNo: 1, content: '<strong>订单</strong>' }],
  });
  mount(<CsDetail />);
  expect(await screen.findByText(csText.courtesy)).toBeInTheDocument();
  expect(screen.getByText('<strong>订单</strong>')).toBeInTheDocument();
  expect(screen.getByRole('button', { name: csText.newSession })).toBeEnabled();
});
it('only confirms when the fan presses confirm and shows the returned terminal state', async () => {
  const post = vi.spyOn(api, 'post').mockResolvedValue({ ...card, status: 'DONE', closeReason: 'TIMEOUT' });
  mount(<ActionCard action={card} serverTime={now} admin={false} update={() => {}} />);
  expect(screen.getByText(/68\.00/)).toBeInTheDocument();
  expect(post).not.toHaveBeenCalled();
  fireEvent.click(screen.getByRole('button', { name: csText.confirm }));
  expect(await screen.findByText(csText.overdue)).toBeInTheDocument();
  expect(post).toHaveBeenCalledWith('/api/cs/actions/CA/confirm');
  expect(screen.queryByRole('button', { name: csText.confirm })).toBeNull();
});
it.each(['EXPIRED', 'FAILED', 'CANCELLED', 'CONFIRMING'] as const)('makes %s cards read-only', (status) => {
  mount(<ActionCard action={{ ...card, status }} serverTime={now} admin={false} update={() => {}} />);
  expect(screen.getByText(csText.cardState[status])).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: csText.confirm })).toBeNull();
});
it('polls through RUNNING after disconnect and replaces the partial answer from history', async () => {
  const fetch = vi
    .spyOn(cs, 'getDetail')
    .mockResolvedValueOnce(session)
    .mockResolvedValueOnce({ ...session, turnState: 'RUNNING' })
    .mockResolvedValue({
      ...session,
      turns: 1,
      messages: [{ role: 'ASSISTANT', turnNo: 1, content: '付款已入账' }],
    });
  vi.spyOn(cs, 'sendMessage').mockResolvedValue(false);
  mount(<CsDetail />);
  const input = await screen.findByPlaceholderText(csText.prompt);
  fireEvent.change(input, { target: { value: '查订单' } });
  fireEvent.click(screen.getByRole('button', { name: /发\s*送/ }));
  await waitFor(() => expect(fetch).toHaveBeenCalledTimes(2));
  expect(input).toBeDisabled();
  expect(await screen.findByText('付款已入账', {}, { timeout: 4000 })).toBeInTheDocument();
  expect(input).toBeEnabled();
});

it('refreshes the handoff count and invalidates every list page as soon as the operator resolves a case', async () => {
  const client = createQueryClient();
  let closed = false;
  const detail = (): Detail => ({
    ...session,
    status: closed ? 'CLOSED' : 'HANDOFF',
    closeReason: closed ? 'HANDOFF_RESOLVED' : undefined,
  });
  const allPage = ['admin', 'cs-list', 'ALL', 2];
  client.setQueryData(allPage, { items: [detail()], total: 21 });
  vi.spyOn(api, 'get').mockImplementation(() =>
    Promise.resolve({ items: closed ? [] : [detail()], total: closed ? 0 : 1 }),
  );
  vi.spyOn(cs, 'getDetail').mockImplementation(() => Promise.resolve(detail()));
  vi.spyOn(api, 'post').mockImplementation(() => {
    closed = true;
    return Promise.resolve(detail());
  });
  render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={['/admin/cs']}>
        <Routes>
          <Route path="/admin/cs" element={<CsAdmin />} />
          <Route path="/admin/cs/:sessionNo" element={<CsDetail admin />} />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  );
  fireEvent.click(await screen.findByRole('link', { name: session.sessionNo }));
  fireEvent.click(await screen.findByRole('button', { name: csText.resolve }));
  expect(await screen.findByText(csText.reasonsClosed.HANDOFF_RESOLVED)).toBeInTheDocument();
  expect(client.getQueryState(allPage)?.isInvalidated).toBe(true);
  fireEvent.click(screen.getByRole('link', { name: csText.back }));
  await waitFor(() =>
    expect(client.getQueryData(['admin', 'cs-list', 'HANDOFF', 1])).toEqual({ items: [], total: 0 }),
  );
  expect(screen.queryByRole('link', { name: session.sessionNo })).toBeNull();
});
