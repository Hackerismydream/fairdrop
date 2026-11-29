import { useEffect, useId, useRef, useState } from 'react';
import { useLocation, useNavigate } from 'react-router';
import { Alert, Button, Radio, Spin, Tag } from 'antd';
import { CheckCircleFilled, SafetyCertificateOutlined } from '@ant-design/icons';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { fetchEligibility, fetchMyRegistration, queryKeys, register } from '../../api/endpoints';
import type { Drop, DropPhase, MyRegistration } from '../../api/types';
import { useSession } from '../../auth/useSession';
import { loginPath } from '../../lib/redirect';
import {
  describeMine,
  outcomeFromError,
  outcomeFromResponse,
  pollDelay,
  tagColorOf,
  type RegisterOutcome,
} from '../../lib/registration';
import { formatBusinessTime } from '../../lib/time';
import { useSkin } from '../../theme/SkinContext';
import { LinkButton } from '../../components/LinkButton';

/** 处理中超过这么久，提示用户可以按原款式重新提交。 */
const SLOW_HINT_AFTER_MS = 20_000;

/**
 * 登记面板：选款式、提交、展示结果、展示「我的登记」。
 *
 * 按钮只在请求进行中禁用，防的是同一次点击发两遍；重复登记、换款式由后端判断（去重位 + 首次受理记录），
 * 前端不拦，所以登记成功后按钮还能再点，再点拿到的是后端的回答（已登记、处理中或 409）。
 */
export function RegisterPanel({ drop, phase }: { drop: Drop; phase: DropPhase }) {
  const { skin } = useSkin();
  const session = useSession();
  const navigate = useNavigate();
  const location = useLocation();
  const queryClient = useQueryClient();
  const groupLabel = useId();

  const [skuId, setSkuId] = useState<number | undefined>(drop.skus[0]?.id);
  const [outcome, setOutcome] = useState<RegisterOutcome | null>(null);
  const [pollingSince, setPollingSince] = useState<number | null>(null);
  const [slow, setSlow] = useState(false);
  const resultRef = useRef<HTMLDivElement>(null);

  const eligibility = useQuery({
    queryKey: queryKeys.eligibility(drop.id),
    queryFn: ({ signal }) => fetchEligibility(drop.id, signal),
    enabled: session.loggedIn,
  });

  const mine = useQuery({
    queryKey: queryKeys.myRegistration(drop.id),
    queryFn: ({ signal }) => fetchMyRegistration(drop.id, signal),
    enabled: session.loggedIn,
    refetchInterval: (q) => {
      // 200 之后消费端还要一小会儿才写库，这期间「我的登记」是处理中：隔两秒再查，写进名单就停
      if (pollingSince === null) return q.state.data?.status === 'PROCESSING' ? 2000 : false;
      // 只看开始轮询之后查到的：之前缓存里的结果不算
      const fresh = q.state.dataUpdatedAt >= pollingSince;
      if (fresh && q.state.data && q.state.data.status !== 'PROCESSING') return false;
      return pollDelay(Date.now() - pollingSince);
    },
  });

  // 开始轮询之后查到了不是「处理中」的结果，就算出结果了（refetchInterval 同时停下）
  const settled =
    pollingSince !== null &&
    mine.data !== undefined &&
    mine.dataUpdatedAt >= pollingSince &&
    mine.data.status !== 'PROCESSING';
  const polling = pollingSince !== null && !settled;

  // 处理中太久给个提示，但不停
  useEffect(() => {
    if (pollingSince === null) return;
    const t = window.setTimeout(() => setSlow(true), SLOW_HINT_AFTER_MS);
    return () => window.clearTimeout(t);
  }, [pollingSince]);

  const mutation = useMutation({
    mutationFn: (sku: number) => register(drop.id, sku),
    onSuccess: (result) => show(outcomeFromResponse(result)),
    onError: (error) => show(outcomeFromError(error)),
  });

  function show(next: RegisterOutcome) {
    setOutcome(next);
    setSlow(false);
    setPollingSince(next.poll ? Date.now() : null);
    void queryClient.invalidateQueries({ queryKey: queryKeys.myRegistration(drop.id) });
    void queryClient.invalidateQueries({ queryKey: queryKeys.myRegistrationList });
    if (next.kind === 'REAL_NAME_REQUIRED') {
      void queryClient.invalidateQueries({ queryKey: queryKeys.eligibility(drop.id) });
    }
    // 手机上结果卡片可能在屏幕外，滚过去；读屏由 aria-live 播报
    window.requestAnimationFrame(() => resultRef.current?.scrollIntoView?.({ block: 'nearest', behavior: 'smooth' }));
  }

  const skuName = (id: number | undefined) => drop.skus.find((s) => s.id === id)?.name;
  const mineSku = mine.data?.skuId;
  const open = phase === 'OPEN';

  return (
    <div className="fd-card fd-register">
      <h2 className="fd-section-title" id={groupLabel}>
        选择{skin.copy.skuNoun}
      </h2>
      <Radio.Group
        className="fd-sku-group"
        value={skuId}
        onChange={(e) => setSkuId(e.target.value as number)}
        aria-labelledby={groupLabel}
      >
        {drop.skus.map((s) => (
          <Radio key={s.id} value={s.id} className="fd-sku">
            <span className="fd-sku-name">{s.name}</span>
            <span className="fd-sku-meta">
              {skin.copy.quotaNoun} {s.totalQuota}
              {mineSku === s.id ? (
                <Tag color="success" variant="filled" className="fd-sku-mine">
                  你登记的{skin.copy.skuNoun}
                </Tag>
              ) : null}
            </span>
          </Radio>
        ))}
      </Radio.Group>

      {session.loggedIn && eligibility.data && !eligibility.data.eligible ? (
        <Alert
          className="fd-gap"
          type="warning"
          showIcon
          title={eligibility.data.message ?? '暂时不满足登记条件'}
          description={
            eligibility.data.reasonCode === 'REAL_NAME_REQUIRED' ? (
              <LinkButton
                to={`/me/real-name?redirect=${encodeURIComponent(location.pathname)}`}
                size="small"
                icon={<SafetyCertificateOutlined />}
              >
                去实名
              </LinkButton>
            ) : undefined
          }
        />
      ) : null}

      <div className="fd-register-actions">
        {session.loggedIn ? (
          <Button
            type="primary"
            size="large"
            block
            loading={mutation.isPending}
            disabled={!open || skuId === undefined}
            onClick={() => {
              if (skuId !== undefined && !mutation.isPending) mutation.mutate(skuId);
            }}
          >
            {open ? skin.copy.registerCta : phase === 'UPCOMING' ? '还没开始' : '登记已截止'}
          </Button>
        ) : (
          <Button
            type="primary"
            size="large"
            block
            onClick={() => void navigate(loginPath(location.pathname))}
            disabled={phase === 'CLOSED'}
          >
            {phase === 'CLOSED' ? '登记已截止' : '登录后登记'}
          </Button>
        )}
        <p className="fd-muted fd-small">{open ? skin.copy.registerHint : '开放和截止都按服务端时间计算。'}</p>
      </div>

      <div ref={resultRef} aria-live="polite" className="fd-register-result">
        {outcome ? (
          <OutcomeCard
            outcome={outcome}
            mine={mine.data}
            polling={polling}
            slow={slow && polling}
            skuName={skuName}
            onRealName={() =>
              void navigate(`/me/real-name?redirect=${encodeURIComponent(location.pathname)}`)
            }
            onLogin={() => void navigate(loginPath(location.pathname))}
          />
        ) : null}
      </div>

      {session.loggedIn ? (
        <MineCard mine={mine.data} loading={mine.isPending} error={mine.error} polling={polling} skuName={skuName} />
      ) : null}
    </div>
  );
}

function OutcomeCard({
  outcome,
  mine,
  polling,
  slow,
  skuName,
  onRealName,
  onLogin,
}: {
  outcome: RegisterOutcome;
  mine: MyRegistration | undefined;
  polling: boolean;
  slow: boolean;
  skuName: (id: number | undefined) => string | undefined;
  onRealName: () => void;
  onLogin: () => void;
}) {
  const processing = outcome.kind === 'PROCESSING' || outcome.kind === 'PROCESSING_VERIFYING';
  // 处理中之后查到了名单里的登记：这次 202 已经有了结果
  const resolved = processing && !polling && mine?.status === 'REGISTERED';
  const notFound = processing && !polling && mine?.status === 'NOT_REGISTERED';

  if (resolved) {
    return (
      <Alert
        type="success"
        showIcon
        icon={<CheckCircleFilled />}
        title="处理完成：已登记"
        description={
          <div className="fd-outcome">
            <p>刚才的「处理中」已经写进名单。</p>
            <Facts sku={skuName(mine.skuId)} acceptedAt={mine.acceptedAt} />
            <ApiLine
              label="提交时接口回答"
              status={outcome.httpStatus}
              code={outcome.code}
              message={outcome.serverMessage}
            />
          </div>
        }
      />
    );
  }

  const facts =
    outcome.kind === 'SKU_LOCKED' ? (
      <LockedSku outcome={outcome} mine={mine} skuName={skuName} />
    ) : outcome.skuId !== undefined ? (
      <Facts sku={skuName(outcome.skuId)} acceptedAt={outcome.acceptedAt} />
    ) : null;

  return (
    <Alert
      type={outcome.tone}
      showIcon
      title={outcome.title}
      description={
        <div className="fd-outcome">
          <p>{outcome.description}</p>
          {facts}
          {processing && polling ? (
            <div className="fd-polling">
              <Spin size="small" /> 正在查询「我的登记」…
            </div>
          ) : null}
          {processing && slow ? (
            <p className="fd-small">
              已经等了一会儿还是处理中。可以先离开，稍后在「我的登记」查看；截止前一直没变成已登记的话，按原来的款式再提交一次。
            </p>
          ) : null}
          {notFound && mine ? <p>{describeMine(mine).description}</p> : null}
          {outcome.action === 'REAL_NAME' ? (
            <Button type="primary" size="small" icon={<SafetyCertificateOutlined />} onClick={onRealName}>
              去实名
            </Button>
          ) : null}
          {outcome.action === 'LOGIN' ? (
            <Button type="primary" size="small" onClick={onLogin}>
              重新登录
            </Button>
          ) : null}
          <ApiLine status={outcome.httpStatus} code={outcome.code} message={outcome.serverMessage} />
        </div>
      }
    />
  );
}

/**
 * 换款式被拒时显示他登记的款式。409 里带着款式（skuName，没有名字时只有 skuId）就直接用；
 * 核对模式下库里还没有行时 409 不点名，才去看「我的登记」。
 */
function LockedSku({
  outcome,
  mine,
  skuName,
}: {
  outcome: RegisterOutcome;
  mine: MyRegistration | undefined;
  skuName: (id: number | undefined) => string | undefined;
}) {
  if (outcome.skuId !== undefined) {
    return (
      <p>
        你登记的款式：<strong>{outcome.skuName ?? skuName(outcome.skuId) ?? `#${outcome.skuId}`}</strong>
      </p>
    );
  }
  if (!mine) {
    return (
      <div className="fd-polling">
        <Spin size="small" /> 正在查你登记的款式…
      </div>
    );
  }
  if (mine.skuId === undefined) {
    return <p>系统正在核对名单，最终款式以「我的登记」为准。</p>;
  }
  return (
    <p>
      你登记的款式：<strong>{skuName(mine.skuId) ?? `#${mine.skuId}`}</strong>
      {mine.status === 'REGISTERED' ? '（已在名单里）' : '（第一次提交的）'}
    </p>
  );
}

function Facts({ sku, acceptedAt }: { sku: string | undefined; acceptedAt: string | undefined }) {
  return (
    <dl className="fd-facts">
      {sku ? (
        <div>
          <dt>款式</dt>
          <dd>{sku}</dd>
        </div>
      ) : null}
      {acceptedAt ? (
        <div>
          <dt>受理时间</dt>
          <dd>{formatBusinessTime(acceptedAt, true)}</dd>
        </div>
      ) : null}
    </dl>
  );
}

/** 接口的原始回答，演示时方便对照 docs/api.md 的接口说明。 */
function ApiLine({
  label = '接口回答',
  status,
  code,
  message,
}: {
  label?: string;
  status: number;
  /** 后端给的 code；没有（比如 Spring 自己回的 404、网络错误）就只显示状态码 */
  code: string | undefined;
  message: string | undefined;
}) {
  return (
    <p className="fd-api-line">
      <span className="fd-api-line-label">{label}</span>
      <code>
        HTTP {status || '—'}
        {code ? ` · ${code}` : null}
      </code>
      {message ? <span> {message}</span> : null}
    </p>
  );
}

function MineCard({
  mine,
  loading,
  error,
  polling,
  skuName,
}: {
  mine: MyRegistration | undefined;
  loading: boolean;
  error: unknown;
  polling: boolean;
  skuName: (id: number | undefined) => string | undefined;
}) {
  const view = mine ? describeMine(mine) : undefined;
  return (
    <section className="fd-mine" aria-labelledby="mine-title">
      <h3 id="mine-title" className="fd-mine-title">
        我的登记
        <span className="fd-muted fd-small">以数据库为准</span>
      </h3>
      {loading ? (
        <Spin size="small" />
      ) : error ? (
        <p className="fd-small">没查到：{error instanceof Error ? error.message : '请稍后再试'}</p>
      ) : mine && view ? (
        <div className="fd-mine-body">
          <div className="fd-mine-status">
            <Tag color={tagColorOf(view.tone)} variant="filled">
              {view.label}
            </Tag>
            {view.verifying ? (
              <Tag color="warning" variant="outlined">
                系统核对中
              </Tag>
            ) : null}
            {polling ? <Spin size="small" aria-label="自动查询中" /> : null}
          </div>
          <p className="fd-small">{view.description}</p>
          <Facts sku={skuName(mine.skuId)} acceptedAt={mine.acceptedAt} />
        </div>
      ) : null}
    </section>
  );
}
