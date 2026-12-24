import { useCallback, useMemo, useState } from 'react';
import { Link } from 'react-router';
import { Button, Segmented } from 'antd';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { fetchDrops, queryKeys } from '../../api/endpoints';
import type { Drop, DropPhase } from '../../api/types';
import { Countdown } from '../../components/Countdown';
import { DropCover } from '../../components/DropCover';
import { SkinMark } from '../../components/SkinMark';
import { EmptyState, ErrorState, LoadingCards } from '../../components/PageStates';
import { PhaseBadge } from '../../components/PhaseBadge';
import { ServerTimeChip } from '../../components/ServerTimeChip';
import { useServerNow } from '../../lib/serverClock';
import { formatShortTime, phaseAt } from '../../lib/time';
import { useSkin } from '../../theme/SkinContext';
import { useDocumentTitle } from '../../lib/useDocumentTitle';

type Filter = 'ALL' | 'OPEN' | 'UPCOMING' | 'CLOSED';

/** 发售列表：未开始、登记中、已截止，倒计时以服务端时间为准。 */
export function DropListPage() {
  const { skin, art } = useSkin();
  useDocumentTitle(skin.copy.listTitle);
  const queryClient = useQueryClient();
  const query = useQuery({ queryKey: queryKeys.drops, queryFn: ({ signal }) => fetchDrops(signal) });
  const now = useServerNow(1000);
  const [filter, setFilter] = useState<Filter>('ALL');

  const refresh = useCallback(() => {
    void queryClient.invalidateQueries({ queryKey: queryKeys.drops });
  }, [queryClient]);

  const withPhase = useMemo(
    () => (query.data?.drops ?? []).map((d) => ({ drop: d, phase: phaseAt(d, now) })),
    [query.data, now],
  );
  const counts = useMemo(() => {
    const c: Record<DropPhase, number> = { OPEN: 0, UPCOMING: 0, CLOSED: 0, UNAVAILABLE: 0 };
    withPhase.forEach((x) => (c[x.phase] += 1));
    return c;
  }, [withPhase]);
  // 登记中的排前面，其次未开始，最后已截止；同一组里保持后端的顺序（开放时间新的在前）
  const order: Record<DropPhase, number> = { OPEN: 0, UPCOMING: 1, CLOSED: 2, UNAVAILABLE: 3 };
  const shown = withPhase
    .filter((x) => filter === 'ALL' || x.phase === filter)
    .sort((a, b) => order[a.phase] - order[b.phase]);

  return (
    <div className="fd-page">
      <section className="fd-hero" aria-labelledby="hero-title">
        <div className="fd-hero-text">
          <h1 id="hero-title">{skin.copy.listTitle}</h1>
          <p>{skin.brand.tagline}</p>
          <p className="fd-hero-sub">{skin.copy.listIntro}</p>
        </div>
        <ServerTimeChip />
        <SkinMark className="fd-hero-mark" mark={skin.art.mark} art={art} size={120} />
      </section>

      <div className="fd-toolbar">
        <Segmented<Filter>
          value={filter}
          onChange={setFilter}
          aria-label="按阶段筛选"
          options={[
            { value: 'ALL', label: `全部 ${withPhase.length}` },
            { value: 'OPEN', label: `登记中 ${counts.OPEN}` },
            { value: 'UPCOMING', label: `未开始 ${counts.UPCOMING}` },
            { value: 'CLOSED', label: `已截止 ${counts.CLOSED}` },
          ]}
        />
      </div>

      {query.isPending ? (
        <LoadingCards />
      ) : query.isError ? (
        <ErrorState error={query.error} onRetry={refresh} title="发售列表没加载出来" />
      ) : shown.length === 0 ? (
        <EmptyState
          title={filter === 'ALL' ? skin.copy.emptyTitle : '这一类暂时没有'}
          description={filter === 'ALL' ? skin.copy.emptyDescription : '换个筛选看看。'}
          extra={
            filter === 'ALL' ? undefined : (
              <Button onClick={() => setFilter('ALL')}>看全部</Button>
            )
          }
        />
      ) : (
        <ul className="fd-grid" aria-label="发售列表">
          {shown.map(({ drop, phase }) => (
            <li key={drop.id}>
              <DropCard drop={drop} phase={phase} onPhaseChange={refresh} />
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}

function DropCard({ drop, phase, onPhaseChange }: { drop: Drop; phase: DropPhase; onPhaseChange: () => void }) {
  const { skin } = useSkin();
  const quota = drop.skus.reduce((sum, s) => sum + s.totalQuota, 0);
  return (
    <Link to={`/drops/${drop.id}`} className={`fd-card fd-drop-card is-${phase.toLowerCase()}`}>
      <DropCover dropId={drop.id} title={drop.title}>
        <PhaseBadge phase={phase} solid />
      </DropCover>
      <div className="fd-drop-card-body">
        <h2 className="fd-drop-title">{drop.title}</h2>
        <Countdown drop={drop} onPhaseChange={onPhaseChange} />
        <dl className="fd-meta">
          <div>
            <dt>开放</dt>
            <dd>{formatShortTime(drop.opensAt)}</dd>
          </div>
          <div>
            <dt>截止</dt>
            <dd>{formatShortTime(drop.closesAt)}</dd>
          </div>
          <div>
            <dt>{skin.copy.quotaNoun}</dt>
            <dd>
              {drop.skus.length} 个{skin.copy.skuNoun} · 共 {quota}
            </dd>
          </div>
        </dl>
      </div>
    </Link>
  );
}
