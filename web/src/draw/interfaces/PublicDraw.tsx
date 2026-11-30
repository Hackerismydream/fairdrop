import { useQuery, type UseQueryResult } from '@tanstack/react-query';
import { Skeleton } from 'antd';
import { Link, useParams } from 'react-router';
import { ApiError } from '../../api/client';
import { fetchDrops, queryKeys } from '../../api/endpoints';
import { useSession } from '../../auth/useSession';
import { EmptyState, ErrorState } from '../../components/PageStates';
import { useDocumentTitle } from '../../lib/useDocumentTitle';
import type { Draw } from '../domain/draw';
import { drawDocument, log } from '../queries';
import { DrawSummary, DrawTimeline } from './DrawSummary';
import { PersonalDraw } from './MyResult';

export function DrawError({ error, retry }: { error: Error; retry: () => void }) {
  return error instanceof ApiError && error.code === 'DROP_NOT_FOUND'
    ? <EmptyState title="发售不存在或已取消" />
    : <ErrorState error={error} onRetry={retry} />;
}

function PublicationLog({ draw }: { draw: Draw }) {
  const id = draw.config.dropId;
  const query = useQuery({ queryKey: ['draw-log', id, draw.status], queryFn: ({ signal }) => log(id, signal) });
  return <section className="fd-card fd-section fd-draw">
    <h2 className="fd-section-title">本场公示日志</h2>
    {query.isPending ? <Skeleton active /> : query.isError ? <ErrorState error={query.error} onRetry={() => void query.refetch()} /> :
      query.data.length ? <ol>{query.data.map(line => <li key={line.seq}>
        <strong>#{line.seq} · {line.roundNo === -1 ? '取消记录' : line.roundNo === 0 ? '公告锚定' : '名单承诺'}</strong>
        <div>{line.createdAt}</div><div>记录哈希 <code>{line.drawJsonSha256}</code></div>
        <div>前一行哈希 <code>{line.prevHash}</code></div><div>本行哈希 <code>{line.entryHash}</code></div>
      </li>)}</ol> : <p className="fd-muted">本场还没有公示日志。</p>}
    <p className="fd-small"><a href="/api/draws/log?after=0">完整日志</a>从 after=0 开始翻页存档，下一页传上一页最后一行的 seq。</p>
  </section>;
}

export function DrawSection({ query, full = false }: { query: UseQueryResult<Draw>; full?: boolean }) {
  const { me, meError } = useSession();
  if (query.isPending) return <Skeleton active />;
  if (query.isError) return <DrawError error={query.error} retry={() => void query.refetch()} />;
  const draw = query.data;
  const ann = draw.announcement;
  return <>
    {!full && me && !meError && draw.status !== 'CANCELLED' && <PersonalDraw id={draw.config.dropId} userId={me.id} status={draw.status} />}
    <DrawSummary draw={draw} detailLink={!full} />
    {full && <>
      <DrawTimeline draw={draw} />
      {ann && <section className="fd-card fd-section fd-draw">
        <h2>{ann.title}</h2><p className="fd-announcement">{ann.body}</p>
        <p>校验 #{ann.anchor.checkId} · {ann.anchor.verdict}</p><p>配置哈希 <code>{ann.anchor.configHash}</code></p>
        {ann.override && <><p>人工放行 · {ann.override.reason}</p><p>放行项 · {ann.override.fields.join('、')}</p>
          <p>申请 {ann.override.requestedAt} · 批准 {ann.override.approvedAt}</p></>}
      </section>}
      <PublicationLog draw={draw} />
    </>}
  </>;
}

export function PublicDrawPage() {
  const id = Number(useParams().dropId);
  useDocumentTitle('抽签公示');
  const draw = useQuery(drawDocument(id));
  useQuery({ queryKey: queryKeys.drops, queryFn: ({ signal }) => fetchDrops(signal) });
  return <div className="fd-page fd-draw-page">
    <Link to="/">全部发售</Link><h1 className="fd-page-title">发售 #{id} 公示</h1>
    <DrawSection query={draw} full />
  </div>;
}
