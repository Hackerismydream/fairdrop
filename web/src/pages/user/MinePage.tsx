import { Link } from 'react-router';
import { Avatar, Spin, Tag } from 'antd';
import { RightOutlined, SafetyCertificateOutlined, UserOutlined } from '@ant-design/icons';
import { useQueries, useQuery } from '@tanstack/react-query';
import { fetchDrops, fetchMyRegistration, queryKeys } from '../../api/endpoints';
import type { Drop, MyRegistration } from '../../api/types';
import { useSession } from '../../auth/useSession';
import { EmptyState, ErrorState, LoadingCards } from '../../components/PageStates';
import { PhaseBadge } from '../../components/PhaseBadge';
import { describeMine } from '../../lib/registration';
import { useServerNow } from '../../lib/serverClock';
import { formatBusinessTime, phaseAt } from '../../lib/time';
import { useSkin } from '../../theme/SkinContext';
import { LinkButton } from '../../components/LinkButton';
import { useDocumentTitle } from '../../lib/useDocumentTitle';

/**
 * 我的：账号信息 + 每场发售里我的登记状态。后端没有「我的全部登记」接口，
 * 这里对每场可见的发售各查一次 GET /registrations/me（以数据库为准）。
 */
export function MinePage() {
  const { skin } = useSkin();
  useDocumentTitle(skin.copy.mineTitle);
  const { me } = useSession();
  const drops = useQuery({ queryKey: queryKeys.drops, queryFn: ({ signal }) => fetchDrops(signal) });
  const list = drops.data?.drops ?? [];
  const mines = useQueries({
    queries: list.map((d) => ({
      queryKey: queryKeys.myRegistration(d.id),
      queryFn: ({ signal }: { signal: AbortSignal }) => fetchMyRegistration(d.id, signal),
      // 处理中的自动刷新，直到出结果
      refetchInterval: (q: { state: { data?: MyRegistration } }) =>
        q.state.data?.status === 'PROCESSING' ? 3000 : false,
    })),
  });
  const now = useServerNow(5000);

  const registered = mines.filter((m) => m.data?.status === 'REGISTERED').length;
  const processing = mines.filter((m) => m.data?.status === 'PROCESSING').length;

  return (
    <div className="fd-page">
      <section className="fd-card fd-profile" aria-label="账号">
        <Avatar size={56} icon={<UserOutlined />} className="fd-avatar" />
        <div className="fd-profile-body">
          <h1 className="fd-profile-name">{me?.nickname ?? '…'}</h1>
          <p className="fd-muted">{me?.phone}</p>
          <div className="fd-profile-tags">
            {me?.realNameVerified ? (
              <Tag color="success" variant="filled" icon={<SafetyCertificateOutlined />}>
                已实名
              </Tag>
            ) : (
              <LinkButton to="/me/real-name?redirect=/me" size="small" type="primary" icon={<SafetyCertificateOutlined />}>
                去实名
              </LinkButton>
            )}
            {me?.role === 'ADMIN' ? (
              <LinkButton to="/admin" size="small">
                管理后台
              </LinkButton>
            ) : null}
          </div>
        </div>
        <dl className="fd-profile-stats">
          <div>
            <dt>已登记</dt>
            <dd>{registered}</dd>
          </div>
          <div>
            <dt>处理中</dt>
            <dd>{processing}</dd>
          </div>
        </dl>
      </section>

      <h2 className="fd-page-title">
        {skin.copy.mineTitle}
        <span className="fd-muted fd-small">以数据库为准</span>
      </h2>
      {drops.isPending ? (
        <LoadingCards count={2} />
      ) : drops.isError ? (
        <ErrorState error={drops.error} onRetry={() => void drops.refetch()} />
      ) : list.length === 0 ? (
        <EmptyState title={skin.copy.mineEmpty} />
      ) : (
        <ul className="fd-list" aria-label="每场发售的登记状态">
          {list.map((d, i) => {
            const m = mines[i];
            return (
              <li key={d.id}>
                <MineRow drop={d} phase={phaseAt(d, now)} mine={m?.data} loading={m?.isPending ?? true} error={m?.error} />
              </li>
            );
          })}
        </ul>
      )}
    </div>
  );
}

function MineRow({
  drop,
  phase,
  mine,
  loading,
  error,
}: {
  drop: Drop;
  phase: ReturnType<typeof phaseAt>;
  mine: MyRegistration | undefined;
  loading: boolean;
  error: unknown;
}) {
  const view = mine ? describeMine(mine) : undefined;
  const sku = drop.skus.find((s) => s.id === mine?.skuId)?.name;
  return (
    <Link to={`/drops/${drop.id}`} className="fd-card fd-mine-row">
      <div className="fd-mine-row-main">
        <div className="fd-mine-row-head">
          <PhaseBadge phase={phase} />
          <span className="fd-mine-row-title">{drop.title}</span>
        </div>
        {loading ? (
          <Spin size="small" />
        ) : error ? (
          <span className="fd-small">没查到：{error instanceof Error ? error.message : '稍后再试'}</span>
        ) : view && mine ? (
          <div className="fd-mine-row-status">
            <Tag color={view.tone === 'default' ? 'default' : view.tone} variant="filled">
              {view.label}
            </Tag>
            {view.verifying ? (
              <Tag color="warning" variant="outlined">
                系统核对中
              </Tag>
            ) : null}
            {sku ? <span className="fd-small">款式 {sku}</span> : null}
            {mine.acceptedAt ? <span className="fd-small fd-muted">受理 {formatBusinessTime(mine.acceptedAt)}</span> : null}
            {mine.status !== 'REGISTERED' && mine.status !== 'NOT_REGISTERED' ? (
              <p className="fd-small fd-mine-row-desc">{view.description}</p>
            ) : null}
            {view.verifying && mine.status === 'NOT_REGISTERED' ? (
              <p className="fd-small fd-mine-row-desc">{view.description}</p>
            ) : null}
          </div>
        ) : null}
      </div>
      <RightOutlined className="fd-muted" aria-hidden="true" />
    </Link>
  );
}
