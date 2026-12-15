import { useEffect, useRef } from 'react';
import { Link } from 'react-router';
import { Avatar, Button, Spin, Tag } from 'antd';
import { RightOutlined, SafetyCertificateOutlined, UserOutlined } from '@ant-design/icons';
import { useInfiniteQuery, useQueries, useQuery, useQueryClient } from '@tanstack/react-query';
import { fetchDrops, fetchMyRegistration, fetchMyRegistrations, queryKeys } from '../../api/endpoints';
import type { Drop, MyRegistration, MyRegistrationItem } from '../../api/types';
import { useSession } from '../../auth/useSession';
import { ResultLabel } from '../../draw/interfaces/MyResult';
import { EmptyState, ErrorState, LoadingCards } from '../../components/PageStates';
import { DropStatusTag, PhaseBadge } from '../../components/PhaseBadge';
import { describeMine, tagColorOf } from '../../lib/registration';
import { useServerNow } from '../../lib/serverClock';
import { formatBusinessTime, phaseAt } from '../../lib/time';
import { useSkin } from '../../theme/SkinContext';
import { LinkButton } from '../../components/LinkButton';
import { useDocumentTitle } from '../../lib/useDocumentTitle';

/** 列表每页条数，和后端的默认值一样。 */
export const MINE_PAGE_SIZE = 20;

/**
 * 我的：账号信息 + 我的登记。
 *
 * 主体是 GET /api/users/me/registrations：库里的行，落库时间新的在前，「加载更多」往后翻。
 * 去重位在、库里还没有行的（处理中、核对中）不在这个列表里，所以另外对当前「登记中」的发售各查一次
 * GET /registrations/me，把处理中、核对中的放在列表上方。已截止的发售不再查：截止后不再受理，
 * 处理中的要么已经落库（在列表里），要么开抽前检查会拦住。
 */
export function MinePage() {
  const { skin } = useSkin();
  useDocumentTitle(skin.copy.mineTitle);
  const { me, meError, isAdmin } = useSession();
  const queryClient = useQueryClient();
  const now = useServerNow(5000);

  const userId = meError ? undefined : me?.id;
  const list = useInfiniteQuery({
    queryKey: [...queryKeys.myRegistrationList, userId],
    enabled: userId !== undefined,
    queryFn: ({ pageParam, signal }) => fetchMyRegistrations(pageParam, MINE_PAGE_SIZE, signal),
    initialPageParam: 1,
    getNextPageParam: (last) => (last.hasMore ? last.page + 1 : undefined),
  });
  const items = list.data?.pages.flatMap((p) => p.items) ?? [];

  const drops = useQuery({ queryKey: queryKeys.drops, queryFn: ({ signal }) => fetchDrops(signal) });
  const openDrops = (drops.data?.drops ?? []).filter((d) => userId !== undefined && phaseAt(d, now) === 'OPEN');
  const mines = useQueries({
    queries: openDrops.map((d) => ({
      queryKey: [...queryKeys.myRegistration(d.id), userId],
      queryFn: ({ signal }: { signal: AbortSignal }) => fetchMyRegistration(d.id, signal),
      // 处理中的自动刷新，直到出结果
      refetchInterval: (q: { state: { data?: MyRegistration } }) =>
        q.state.data?.status === 'PROCESSING' ? 3000 : false,
    })),
  });
  const inFlight = openDrops
    .map((drop, i) => ({ drop, mine: mines[i]?.data }))
    .filter((x): x is { drop: Drop; mine: MyRegistration } => x.mine !== undefined && isInFlight(x.mine));

  const processingCount = userId !== undefined && drops.isSuccess && mines.every((query) => query.isSuccess)
    ? inFlight.filter((x) => x.mine.status === 'PROCESSING').length
    : '—';

  // 处理中的写进了名单：列表重新查一次，它就出现在列表里
  const processingIds = useRef(new Set<number>());
  const statusKey = openDrops.map((d, i) => `${d.id}:${mines[i]?.data?.status ?? ''}`).join(',');
  useEffect(() => {
    const statuses = statusKey ? statusKey.split(',').map((x) => x.split(':')) : [];
    if (statuses.some(([id, status]) => status === 'REGISTERED' && processingIds.current.has(Number(id)))) {
      void queryClient.invalidateQueries({ queryKey: queryKeys.myRegistrationList });
    }
    processingIds.current = new Set(statuses.filter(([, status]) => status === 'PROCESSING').map(([id]) => Number(id)));
  }, [statusKey, queryClient]);

  return (
    <div className="fd-page">
      <section className="fd-card fd-profile" aria-label="账号">
        <Avatar size={56} icon={<UserOutlined />} className="fd-avatar" />
        <div className="fd-profile-body">
          <h1 className="fd-profile-name">{me?.nickname ?? '…'}</h1>
          <p className="fd-muted">{me?.phone}</p>
          <div className="fd-profile-tags">
            {/* 用户信息还没取到（加载中，或者 503 之类的错误，页头有重试）时不知道实没实名，两个都不显示 */}
            {me === undefined || meError ? null : me.realNameVerified ? (
              <Tag color="success" variant="filled" icon={<SafetyCertificateOutlined />}>
                已实名
              </Tag>
            ) : (
              <LinkButton to="/me/real-name?redirect=/me" size="small" type="primary" icon={<SafetyCertificateOutlined />}>
                去实名
              </LinkButton>
            )}
            <LinkButton to="/pickup" size="small">门店核销</LinkButton>
            <LinkButton to="/me/orders" size="small">{skin.copy.payment.orders}</LinkButton>
            {isAdmin ? (
              <LinkButton to="/admin" size="small">
                管理后台
              </LinkButton>
            ) : null}
          </div>
        </div>
        <dl className="fd-profile-stats">
          <div>
            <dt>已登记</dt>
            {/* 接口不给总数：已经加载的条数，后面还有就加「+」 */}
            <dd>{list.isSuccess ? `${items.length}${list.hasNextPage ? '+' : ''}` : '…'}</dd>
          </div>
          <div>
            <dt>处理中</dt>
            {/* 只数处理中的；核对模式下「名单里暂时没有」的不一定提交过，不算 */}
            <dd>{processingCount}</dd>
          </div>
        </dl>
      </section>

      {inFlight.length > 0 ? (
        <>
          <h2 className="fd-page-title">
            还没写进名单
            <span className="fd-muted fd-small">登记中的发售，按发售逐场查询</span>
          </h2>
          <ul className="fd-list fd-gap" aria-label="处理中、核对中的登记">
            {inFlight.map(({ drop, mine }) => (
              <li key={drop.id}>
                <InFlightRow drop={drop} mine={mine} />
              </li>
            ))}
          </ul>
        </>
      ) : null}

      <h2 className="fd-page-title">
        {skin.copy.mineTitle}
        <span className="fd-muted fd-small">以数据库为准，新的在前</span>
      </h2>
      {list.isPending ? (
        <LoadingCards count={2} />
      ) : list.isError ? (
        <ErrorState error={list.error} onRetry={() => void list.refetch()} />
      ) : items.length === 0 ? (
        <EmptyState title={skin.copy.mineEmpty} />
      ) : (
        <>
          <ul className="fd-list" aria-label="已写进名单的登记">
            {items.map((item) => (
              <li key={item.dropId}>
                <ListRow item={item} />
              </li>
            ))}
          </ul>
          {list.hasNextPage ? (
            <div className="fd-load-more">
              <Button loading={list.isFetchingNextPage} onClick={() => void list.fetchNextPage()}>
                加载更多
              </Button>
            </div>
          ) : null}
        </>
      )}
    </div>
  );
}

/** 去重位在、库里还没有行：处理中，或者核对模式下名单里暂时没有。已登记的在下面的列表里。 */
function isInFlight(mine: MyRegistration): boolean {
  if (mine.status === 'PROCESSING') return true;
  return mine.status === 'NOT_REGISTERED' && describeMine(mine).verifying;
}

function ListRow({ item }: { item: MyRegistrationItem }) {
  const { skuNoun } = useSkin().skin.copy;
  const cancelled = item.dropStatus === 'CANCELLED';
  const destination = cancelled ? (item.entryRef ? `/drops/${item.dropId}/draw` : undefined) : `/drops/${item.dropId}`;
  const body = (
    <>
      <div className="fd-mine-row-main">
        <div className="fd-mine-row-head">
          {item.dropStatus === 'PUBLISHED' ? <PhaseBadge phase={item.phase} /> : <DropStatusTag status={item.dropStatus} />}
          <span className="fd-mine-row-title">{item.dropTitle}</span>
        </div>
        <div className="fd-mine-row-status">
          <Tag color="success" variant="filled">
            已登记
          </Tag>
          <span className="fd-small">{skuNoun} {item.skuName ?? `#${item.skuId}`}</span>
          <span className="fd-small fd-muted">受理 {formatBusinessTime(item.acceptedAt)}</span>
          {item.entryRef && <span className="fd-small">编号 <code>{item.entryRef}</code></span>}
          <p className="fd-small fd-mine-row-desc">{cancelled
            ? (item.entryRef ? '查看取消原因' : '这场发售已取消，不会抽签。')
            : item.drawResult ? <ResultLabel result={item.drawResult} />
            : item.dropStatus === 'DRAWN' ? '未进入抽签名单' : item.entryRef ? '已冻结，等待公布' : '等待抽签'}</p>
        </div>
      </div>
      {!destination ? null : <RightOutlined className="fd-muted" aria-hidden="true" />}
    </>
  );
  return !destination ? (
    <div className="fd-card fd-mine-row">{body}</div>
  ) : (
    <Link to={destination} className="fd-card fd-mine-row">
      {body}
    </Link>
  );
}

function InFlightRow({ drop, mine }: { drop: Drop; mine: MyRegistration }) {
  const { skuNoun } = useSkin().skin.copy;
  const view = describeMine(mine, skuNoun);
  const sku = drop.skus.find((s) => s.id === mine.skuId)?.name;
  return (
    <Link to={`/drops/${drop.id}`} className="fd-card fd-mine-row">
      <div className="fd-mine-row-main">
        <div className="fd-mine-row-head">
          <PhaseBadge phase="OPEN" />
          <span className="fd-mine-row-title">{drop.title}</span>
        </div>
        <div className="fd-mine-row-status">
          <Tag color={tagColorOf(view.tone)} variant="filled">
            {view.label}
          </Tag>
          {view.verifying ? (
            <Tag color="warning" variant="outlined">
              系统核对中
            </Tag>
          ) : null}
          {mine.status === 'PROCESSING' && !view.verifying ? <Spin size="small" /> : null}
          {sku ? <span className="fd-small">{skuNoun} {sku}</span> : null}
          {mine.acceptedAt ? <span className="fd-small fd-muted">受理 {formatBusinessTime(mine.acceptedAt)}</span> : null}
          <p className="fd-small fd-mine-row-desc">{view.description}</p>
        </div>
      </div>
      <RightOutlined className="fd-muted" aria-hidden="true" />
    </Link>
  );
}
