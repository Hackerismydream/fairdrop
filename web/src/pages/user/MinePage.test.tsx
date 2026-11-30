import { describe, expect, it } from 'vitest';
import { screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MinePage } from './MinePage';
import { renderPage } from '../../test/render';
import { mockFetch } from '../../test/fetchMock';
import { setToken } from '../../api/session';
import type { Drop, MyRegistrationItem } from '../../api/types';

const base = {
  'GET /api/skin': { body: { skin: 'trendy-toy' } },
  'GET /api/users/me': { body: { id: 2, nickname: '用户_abc', role: 'USER', phone: '170****0001', realNameVerified: true } },
};

function drop(id: number, title: string, open: boolean): Drop {
  return {
    id,
    title,
    skin: 'trendy-toy',
    status: 'PUBLISHED',
    phase: open ? 'OPEN' : 'CLOSED',
    opensAt: '2020-01-01T08:00:00',
    closesAt: open ? '2099-01-01T08:00:00' : '2020-01-02T08:00:00',
    drawAt: open ? '2099-01-01T09:00:00' : '2020-01-02T09:00:00',
    paymentWindowMinutes: 30,
    skus: [{ id: id * 10, name: `${title}·常规款`, totalQuota: 100 }],
  };
}

function item(dropId: number, dropTitle: string, extra: Partial<MyRegistrationItem> = {}): MyRegistrationItem {
  return {
    dropId,
    dropTitle,
    dropStatus: 'PUBLISHED',
    phase: 'OPEN',
    skuId: dropId * 10,
    skuName: `${dropTitle}·常规款`,
    acceptedAt: '2026-11-29T09:00:00.123',
    ...extra,
  };
}

function renderMine() {
  setToken('t');
  return renderPage(<MinePage />);
}

describe('我的登记', () => {
  it('主体是库里的列表：加载更多往后翻，已取消的标出来、不链到详情页；已登记的数不用总数', async () => {
    const { calls } = mockFetch({
      ...base,
      'GET /api/drops': { body: { serverTime: '2026-11-29T09:00:00', drops: [] } },
      'GET /api/users/me/registrations': (_init, url) => {
        const page = new URL(url, 'http://x').searchParams.get('page');
        return page === '1'
          ? {
              body: {
                items: [
                  item(3, '星夜'),
                  item(2, '取消的那场', { dropStatus: 'CANCELLED', phase: 'UNAVAILABLE', skuName: undefined }),
                ],
                page: 1,
                size: 20,
                hasMore: true,
              },
            }
          : { body: { items: [item(1, '晴空', { dropStatus: 'DRAWN', phase: 'CLOSED' })], page: 2, size: 20, hasMore: false } };
      },
    });
    const user = userEvent.setup();
    renderMine();

    const list = await screen.findByRole('list', { name: '已写进名单的登记' });
    expect(within(list).getByText('星夜')).toBeInTheDocument();
    expect(within(list).getByText('款式 星夜·常规款')).toBeInTheDocument();
    // 款式名没有时退回显示 id
    expect(within(list).getByText('款式 #20')).toBeInTheDocument();
    expect(within(list).getByText('已取消')).toBeInTheDocument();
    expect(within(list).getByText('取消的那场').closest('a')).toBeNull();
    expect(within(list).getByText('星夜').closest('a')).toHaveAttribute('href', '/drops/3');
    expect(screen.getByText('2+')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: '加载更多' }));
    expect(await within(list).findByText('晴空')).toBeInTheDocument();
    expect(within(list).getByText('已抽签')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '加载更多' })).not.toBeInTheDocument();
    expect(screen.getByText('3')).toBeInTheDocument();

    const urls = calls.filter((c) => c.url.startsWith('/api/users/me/registrations')).map((c) => c.url);
    expect(urls).toEqual(['/api/users/me/registrations?page=1&size=20', '/api/users/me/registrations?page=2&size=20']);
  });

  it('承诺后取消仍显示编号和公示入口，取消前的结果不覆盖已取消状态', async () => {
    mockFetch({
      ...base,
      'GET /api/drops': { body: { serverTime: '2026-11-29T09:00:00', drops: [] } },
      'GET /api/users/me/registrations': { body: { items: [item(7, '秋日', {
        dropStatus: 'CANCELLED', entryRef: '1234567890abcdef', drawResult: { outcome: 'EXCLUDED', reasonCode: 'MANUAL' },
      })], page: 1, size: 20, hasMore: false } },
    });
    renderMine();
    const link = await screen.findByRole('link', { name: /查看取消原因/ });
    expect(link).toHaveAttribute('href', '/drops/7/draw');
    expect(link).toHaveTextContent('1234567890abcdef');
    expect(link).not.toHaveTextContent('未进入抽签名单');
  });

  it('只对登记中的发售查 /me：处理中、核对中的放在列表上方，没登记的不显示', async () => {
    const { calls } = mockFetch({
      ...base,
      'GET /api/drops': {
        body: {
          serverTime: '2026-11-29T09:00:00',
          drops: [drop(1, '处理中的那场', true), drop(2, '没登记的那场', true), drop(3, '核对中的那场', true), drop(4, '截止了', false)],
        },
      },
      'GET /api/drops/1/registrations/me': {
        body: { dropId: 1, status: 'PROCESSING', skuId: 10, acceptedAt: '2026-11-29T09:00:00.123', message: 'x', verifying: false },
      },
      'GET /api/drops/2/registrations/me': { body: { dropId: 2, status: 'NOT_REGISTERED', message: 'x', verifying: false } },
      'GET /api/drops/3/registrations/me': { body: { dropId: 3, status: 'NOT_REGISTERED', message: 'x', verifying: true } },
      'GET /api/users/me/registrations': { body: { items: [], page: 1, size: 20, hasMore: false } },
    });
    renderMine();

    const inFlight = await screen.findByRole('list', { name: '处理中、核对中的登记' });
    expect(within(inFlight).getByText('处理中的那场')).toBeInTheDocument();
    expect(within(inFlight).getByText('处理中')).toBeInTheDocument();
    expect(within(inFlight).getByText('款式 处理中的那场·常规款')).toBeInTheDocument();
    expect(within(inFlight).getByText('核对中的那场')).toBeInTheDocument();
    expect(within(inFlight).getByText('名单里暂时没有')).toBeInTheDocument();
    expect(within(inFlight).getByText('系统核对中')).toBeInTheDocument();
    expect(within(inFlight).queryByText('没登记的那场')).not.toBeInTheDocument();
    // 列表是空的
    expect(screen.getByText('还没有写进名单的登记。')).toBeInTheDocument();
    await waitFor(() => expect(calls.some((c) => c.url === '/api/drops/3/registrations/me')).toBe(true));
    expect(calls.some((c) => c.url === '/api/drops/4/registrations/me')).toBe(false);
  });
});
