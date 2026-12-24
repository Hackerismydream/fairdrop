import { FcfsPanel } from './FcfsPanel';
import { useCallback } from 'react';
import { Link, useParams } from 'react-router';
import { Breadcrumb, Skeleton } from 'antd';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { fetchDrop, queryKeys } from '../../api/endpoints';
import { Countdown } from '../../components/Countdown';
import { DropCover } from '../../components/DropCover';
import { ErrorState } from '../../components/PageStates';
import { PhaseBadge } from '../../components/PhaseBadge';
import { ServerTimeChip } from '../../components/ServerTimeChip';
import { drawDocument } from '../../draw/queries';
import { ApiError } from '../../api/client';
import { DrawSection } from '../../draw/interfaces/PublicDraw';
import { useSession } from '../../auth/useSession';
import { RegisterPanel } from './RegisterPanel';
import { useServerNow } from '../../lib/serverClock';
import { formatBusinessTime, phaseAt } from '../../lib/time';
import { useSkin } from '../../theme/SkinContext';
import { useDocumentTitle } from '../../lib/useDocumentTitle';

/** 发售详情：时间线、款式、登记。详情接口返回当前发售及款式。 */
export function DropDetailPage() {
  const { loggedIn } = useSession();
  const { dropId } = useParams();
  const id = Number(dropId);
  const { skin } = useSkin();
  const queryClient = useQueryClient();
  const query = useQuery({ queryKey: [...queryKeys.drops, id], queryFn: ({ signal }) => fetchDrop(id, signal) });
  const draw = useQuery(drawDocument(id));
  const now = useServerNow();
  const drop = query.data;
  useDocumentTitle(drop?.title ?? `${skin.copy.dropNoun}详情`);

  const refresh = useCallback(() => {
    void queryClient.invalidateQueries({ queryKey: queryKeys.drops });
  }, [queryClient]);

  if (query.isPending) {
    return (
      <div className="fd-page">
        <Skeleton.Node active style={{ width: '100%', height: 200 }} />
        <Skeleton active paragraph={{ rows: 6 }} style={{ marginTop: 24 }} />
      </div>
    );
  }
  if (query.isError && !(query.error instanceof ApiError && query.error.code === 'DROP_NOT_FOUND')) {
    return (
      <div className="fd-page">
        <ErrorState error={query.error} onRetry={refresh} />
      </div>
    );
  }
  if (!drop || draw.data?.status === 'CANCELLED' || (draw.error instanceof ApiError && draw.error.code === 'DROP_NOT_FOUND')) {
    return (
      <div className="fd-page">
        <Link to="/">全部发售</Link>
        <DrawSection query={draw} />
      </div>
    );
  }

  const phase = phaseAt(drop, now);
  const quota = drop.skus.reduce((sum, s) => sum + s.totalQuota, 0);

  return (
    <div className="fd-page">
      <Breadcrumb
        className="fd-breadcrumb"
        items={[{ title: <Link to="/">全部发售</Link> }, { title: `No.${String(drop.id).padStart(3, '0')}` }]}
      />
      <div className="fd-detail">
        <div className="fd-detail-main">
          <div className="fd-card fd-detail-head">
            <DropCover dropId={drop.id} title={drop.title} height={200}>
              <PhaseBadge phase={phase} solid />
            </DropCover>
            <div className="fd-detail-head-body">
              <h1 className="fd-detail-title">{drop.title}</h1>
              <div className="fd-detail-countdown">
                <Countdown drop={drop} onPhaseChange={refresh} size="large" />
                <ServerTimeChip />
              </div>
              <ol className="fd-timeline" aria-label="时间安排（北京时间）">
                <li className={phase === 'UPCOMING' ? 'is-next' : 'is-done'}>
                  <span className="fd-timeline-label">开放登记</span>
                  <time>{formatBusinessTime(drop.opensAt)}</time>
                </li>
                <li className={phase === 'OPEN' ? 'is-next' : phase === 'CLOSED' ? 'is-done' : ''}>
                  <span className="fd-timeline-label">登记截止</span>
                  <time>{formatBusinessTime(drop.closesAt)}</time>
                </li>
                <li>
                  <span className="fd-timeline-label">抽签时间</span>
                  <time>{formatBusinessTime(drop.drawAt)}</time>
                </li>
              </ol>
              <p className="fd-muted">
                共 {drop.skus.length} 个{skin.copy.skuNoun}，{skin.copy.quotaNoun}合计 {quota}。时间均为北京时间。
              </p>
            </div>
          </div>
          {drop.status === 'DRAWN' && <FcfsPanel key={drop.id} id={drop.id} />}
          <section className="fd-card fd-section" aria-labelledby="rules-title">
            <h2 id="rules-title" className="fd-section-title">
              {skin.copy.detailRulesTitle}
            </h2>
            <ul className="fd-rules">
              {skin.copy.detailRules.map((r) => (
                <li key={r}>{r}</li>
              ))}
            </ul>
          </section>
        </div>
        <aside className="fd-detail-side" aria-label="登记">
          <RegisterPanel key={`${drop.id}:${loggedIn}`} drop={drop} phase={phase} />
        </aside>
        <div className="fd-detail-main"><DrawSection query={draw} /></div>
      </div>
    </div>
  );
}
