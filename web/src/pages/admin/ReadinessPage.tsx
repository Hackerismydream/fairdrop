import { useState } from 'react';
import { useNavigate, useParams } from 'react-router';
import { Alert, Button, Select, Skeleton, Switch, Tag, Tooltip } from 'antd';
import {
  CheckCircleFilled,
  CloseCircleFilled,
  ExclamationCircleFilled,
  QuestionCircleOutlined,
  ReloadOutlined,
} from '@ant-design/icons';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { fetchAdminDrops, fetchReadiness, queryKeys } from '../../api/endpoints';
import type { DrawReadiness, QueueDepth, StreamBacklog } from '../../api/types';
import { EmptyState, ErrorState } from '../../components/PageStates';
import { DropStatusTag } from '../../components/PhaseBadge';
import { formatBusinessTime, formatCountdown, parseBusinessTime } from '../../lib/time';
import { useDocumentTitle } from '../../lib/useDocumentTitle';

const REFRESH_MS = 3000;

/** 开抽前检查：能不能开抽、为什么；名单、队列、Stream 的数。每 3 秒自动刷新。 */
export function ReadinessPage() {
  useDocumentTitle('开抽前检查');
  const { dropId } = useParams();
  const id = dropId ? Number(dropId) : undefined;
  const navigate = useNavigate();
  const [auto, setAuto] = useState(true);

  // 选发售用：已发布和已抽签的（最近 100 场）
  const drops = useQuery({
    queryKey: queryKeys.adminDrops('PUBLISHED', 1, 100),
    queryFn: ({ signal }) => fetchAdminDrops('PUBLISHED', 1, 100, signal),
  });
  const readiness = useQuery({
    queryKey: queryKeys.readiness(id ?? 0),
    queryFn: ({ signal }) => fetchReadiness(id ?? 0, signal),
    enabled: id !== undefined,
    refetchInterval: auto ? REFRESH_MS : false,
    refetchIntervalInBackground: false,
    placeholderData: keepPreviousData,
  });
  const selected = drops.data?.items.find((d) => d.id === id);

  return (
    <div className="fd-page">
      <div className="fd-page-head">
        <div>
          <h1 className="fd-page-title">开抽前检查</h1>
          <p className="fd-muted fd-small">
            全部满足才能开抽：截止了、过了静置期、队列和 Stream 都排空。队列和 Stream 是所有发售共用的，任何一场没排空，这场也判成未就绪。
          </p>
        </div>
      </div>
      <div className="fd-toolbar fd-readiness-toolbar">
        <Select
          className="fd-drop-select"
          placeholder="选一场已发布的发售"
          aria-label="选择发售"
          value={id}
          loading={drops.isPending}
          onChange={(v: number) => void navigate(`/admin/drops/${v}/readiness`)}
          options={(drops.data?.items ?? []).map((d) => ({ value: d.id, label: `#${d.id} ${d.title}` }))}
          showSearch={{ optionFilterProp: 'label' }}
          notFoundContent={drops.isSuccess ? '没有已发布的发售' : null}
        />
        {id !== undefined ? (
          <span className="fd-refresh">
            <Switch checked={auto} onChange={setAuto} aria-label="每 3 秒自动刷新" size="small" />
            <span className="fd-small">自动刷新</span>
            <Button
              size="small"
              icon={<ReloadOutlined spin={readiness.isFetching} />}
              onClick={() => void readiness.refetch()}
              aria-label="立即刷新"
            />
            {readiness.dataUpdatedAt ? (
              <span className="fd-small fd-muted">
                {new Date(readiness.dataUpdatedAt).toLocaleTimeString('zh-CN', { hour12: false })} 更新
              </span>
            ) : null}
          </span>
        ) : null}
      </div>

      {drops.isError ? (
        <ErrorState title="发售列表没加载出来" error={drops.error} onRetry={() => void drops.refetch()} />
      ) : null}
      {id === undefined ? (
        !drops.isError && (
          <EmptyState title="先选一场发售" description="从上面的下拉框选，或者在发售管理里点「开抽检查」。" />
        )
      ) : readiness.isPending ? (
        <Skeleton active paragraph={{ rows: 8 }} />
      ) : readiness.isError && !readiness.data ? (
        <ErrorState error={readiness.error} onRetry={() => void readiness.refetch()} />
      ) : readiness.data ? (
        <>
          {readiness.isError ? (
            <Alert className="fd-gap" type="warning" showIcon title="最近一次刷新失败，下面是上一次的结果" />
          ) : null}
          <ReadinessPanel data={readiness.data} title={selected?.title} status={selected?.status} />
        </>
      ) : null}
    </div>
  );
}

export function ReadinessPanel({
  data,
  title,
  status,
}: {
  data: DrawReadiness;
  title?: string;
  status?: Parameters<typeof DropStatusTag>[0]['status'];
}) {
  const redisNow = parseBusinessTime(data.redisTime);
  const closesAt = parseBusinessTime(data.closesAt);
  const settleEnd = closesAt + data.settleAfterCloseMillis;
  const settleSeconds = Math.round(data.settleAfterCloseMillis / 1000);
  const diff = data.redisBitcount - data.dbRegistrations;

  return (
    <div className="fd-readiness">
      <section
        className={`fd-verdict ${data.ready ? 'is-ready' : 'is-blocked'}`}
        aria-live="polite"
        aria-label="能不能开抽"
      >
        <div className="fd-verdict-icon" aria-hidden="true">
          {data.ready ? <CheckCircleFilled /> : <ExclamationCircleFilled />}
        </div>
        <div className="fd-verdict-body">
          <h2>{data.ready ? '可以开抽' : '还不能开抽'}</h2>
          <p className="fd-small">
            #{data.dropId} {title ?? ''} {status ? <DropStatusTag status={status} /> : null}
            <Tag variant="outlined">{data.ackMode}</Tag>
          </p>
          {data.reasons.length > 0 ? (
            <ul className="fd-reasons">
              {data.reasons.map((r) => (
                <li key={r}>{r}</li>
              ))}
            </ul>
          ) : (
            <p>截止了、过了静置期，主队列、死信队列和 Stream 都已排空。</p>
          )}
        </div>
      </section>

      <div className="fd-metrics">
        <MetricCard
          title="截止和静置期"
          hint={
            data.ackMode === 'SYNC_DB'
              ? '按应用的时钟判断，和登记接口用的是同一个钟；倒计时按 Redis 时间算，可能差一秒'
              : '按 Redis 的时钟判断，和登记接口用的是同一个钟'
          }
        >
          <Check ok={data.deadlinePassed} label="已过截止时间">
            {data.deadlinePassed ? null : <span className="fd-small">还差 {formatCountdown(closesAt - redisNow)}</span>}
          </Check>
          <Check ok={data.settled} label={`截止后静置 ${settleSeconds} 秒`}>
            {data.deadlinePassed && !data.settled ? (
              <span className="fd-small">还差 {formatCountdown(settleEnd - redisNow)}</span>
            ) : null}
          </Check>
          <dl className="fd-kv">
            <div>
              <dt>Redis 时间</dt>
              <dd>{formatBusinessTime(data.redisTime, true)}</dd>
            </div>
            <div>
              <dt>登记截止</dt>
              <dd>{formatBusinessTime(data.closesAt, true)}</dd>
            </div>
          </dl>
        </MetricCard>

        <MetricCard title="登记名单" hint="开抽以数据库为准">
          <div className="fd-bignum">
            <span className="fd-bignum-value">{data.dbRegistrations}</span>
            <span className="fd-bignum-label">库里登记数</span>
          </div>
          <div className="fd-bitcount">
            <div>
              <span className="fd-strong">{data.redisBitcount}</span> <span className="fd-small">Redis BITCOUNT</span>{' '}
              <Tag color="default" variant="outlined">
                只用于监控，不参与判断
              </Tag>
            </div>
            <p className="fd-small fd-muted">
              比库里{diff > 0 ? `多 ${diff}` : diff < 0 ? `少 ${-diff}` : '一样多'}。{data.bitcountNote}
            </p>
          </div>
        </MetricCard>

        <QueueCard title="主队列" queue={data.mainQueue} showConsumers />
        <QueueCard title="死信队列" queue={data.deadLetterQueue} />
        <StreamCard stream={data.stream} active={data.ackMode === 'REDIS_STREAM'} />
      </div>
    </div>
  );
}

function MetricCard({ title, hint, children }: { title: string; hint?: string; children: React.ReactNode }) {
  return (
    <section className="fd-card fd-metric" aria-label={title}>
      <h3 className="fd-metric-title">
        {title}
        {hint ? (
          <Tooltip title={hint}>
            <QuestionCircleOutlined className="fd-muted" aria-label={hint} tabIndex={0} />
          </Tooltip>
        ) : null}
      </h3>
      {children}
    </section>
  );
}

function Check({ ok, label, children }: { ok: boolean; label: string; children?: React.ReactNode }) {
  return (
    <div className={`fd-check ${ok ? 'is-ok' : 'is-bad'}`}>
      {ok ? <CheckCircleFilled aria-hidden="true" /> : <CloseCircleFilled aria-hidden="true" />}
      <span>
        {label}
        <span className="fd-sr-only">：{ok ? '满足' : '不满足'}</span>
      </span>
      {children}
    </div>
  );
}

/** 0 是绿的，大于 0 是橙的，查不到（-1）是红的。 */
function Count({ label, value, failed }: { label: string; value: number; failed: boolean }) {
  const state = failed || value < 0 ? 'is-unknown' : value === 0 ? 'is-zero' : 'is-pending';
  return (
    <div className={`fd-count ${state}`}>
      <span className="fd-count-value">{failed || value < 0 ? '—' : value}</span>
      <span className="fd-count-label">{label}</span>
    </div>
  );
}

function QueueCard({ title, queue, showConsumers = false }: { title: string; queue: QueueDepth; showConsumers?: boolean }) {
  const failed = queue.error !== undefined;
  return (
    <MetricCard title={title} hint={`RabbitMQ 队列 ${queue.name}；ready 取管理 API 和被动声明里大的那个`}>
      <p className="fd-small fd-muted fd-mono">{queue.name}</p>
      <div className="fd-counts">
        <Count label="ready" value={queue.ready} failed={failed} />
        <Count label="unacked" value={queue.unacked} failed={failed} />
        {showConsumers ? (
          <div className="fd-count is-info">
            <span className="fd-count-value">{failed || queue.consumers < 0 ? '—' : queue.consumers}</span>
            <span className="fd-count-label">消费者</span>
          </div>
        ) : null}
      </div>
      {failed ? <Alert type="error" showIcon title={`查询失败：${queue.error}`} /> : null}
    </MetricCard>
  );
}

function StreamCard({ stream, active }: { stream: StreamBacklog; active: boolean }) {
  const failed = stream.error !== undefined;
  return (
    <MetricCard title="Stream（REDIS_STREAM 对照组）" hint="两条通道都看：中途切换过确认模式的话，另一条通道里可能还有没落库的登记">
      <p className="fd-small fd-muted">
        <span className="fd-mono">{stream.key}</span> · 消费组 <span className="fd-mono">{stream.group}</span>
        {active ? null : ' · 当前不是这个模式，照样要排空'}
      </p>
      <div className="fd-counts">
        <Count label="pending" value={stream.pending} failed={failed} />
        <Count label="未投递" value={stream.undelivered} failed={failed} />
        <Count label="死信" value={stream.deadLetterLength} failed={failed} />
      </div>
      {failed ? <Alert type="error" showIcon title={`查询失败：${stream.error}`} /> : null}
    </MetricCard>
  );
}
