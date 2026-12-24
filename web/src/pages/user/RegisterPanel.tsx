import { useEffect, useId, useLayoutEffect, useRef, useState } from 'react';
import { useLocation, useNavigate } from 'react-router';
import { Alert, Button, Radio, Spin, Tag } from 'antd';
import { CheckCircleFilled, SafetyCertificateOutlined } from '@ant-design/icons';
import { onlineManager, useQuery, useQueryClient } from '@tanstack/react-query';
import { ApiError, retryLaterSeconds } from '../../api/client';
import { fetchEligibility, fetchMyRegistration, queryKeys, register } from '../../api/endpoints';
import type { Drop, DropPhase, MyRegistration } from '../../api/types';
import { useSession } from '../../auth/useSession';
import { loginPath } from '../../lib/redirect';
import {
  busyOutcome,
  describeMine,
  outcomeFromError,
  outcomeFromResponse,
  pollDelay,
  tagColorOf,
  type RegisterOutcome,
} from '../../lib/registration';
import { formatBusinessTime } from '../../lib/time';
import { SkuPrice } from '../../payment/interfaces/SkuPrice';
import { useSkin } from '../../theme/SkinContext';
import { LinkButton } from '../../components/LinkButton';

/** 处理中超过这么久，提示用户可以按原款式重新提交。 */
const SLOW_HINT_AFTER_MS = 20_000;

/**
 * 503 之后自动重试拿到 202：过了重发冷却还是处理中，就马上提示按原来的款式再交一次，不等 20 秒。
 * 冷却等于后端的 confirm-timeout（默认 3 秒），从脚本执行的时刻算；这时多半没有消息在路上，等下去不会变。
 * 前端读不到后端的配置，按默认值写死。
 */
const RESUBMIT_HINT_AFTER_BUSY_RETRY_MS = 3_000;

function awaitingConfirmation(mine: MyRegistration | undefined): boolean {
  // 核对期间去重位可能已经丢失，旧消息仍可能写进名单。
  return !mine || mine.status === 'PROCESSING' || (mine.status === 'NOT_REGISTERED' && mine.verifying === true);
}

/** 倒计时到期且在线时唤醒本次提交。面板离开也唤醒，让调用方结束这次点击。 */
function waitForRetry(seconds: number, signal: AbortSignal, onTick: (secondsLeft: number) => void) {
  const deadline = Date.now() + seconds * 1000;
  return new Promise<void>((resolve) => {
    let timer: number | undefined;
    let unsubscribe: (() => void) | undefined;
    function finish() {
      window.clearTimeout(timer);
      unsubscribe?.();
      signal.removeEventListener('abort', finish);
      resolve();
    }
    function tick() {
      const remaining = Math.max(0, deadline - Date.now());
      onTick(Math.ceil(remaining / 1000));
      if (remaining > 0) {
        timer = window.setTimeout(tick, remaining % 1000 || 1000);
      } else if (onlineManager.isOnline()) {
        finish();
      } else {
        unsubscribe = onlineManager.subscribe((online) => {
          if (online) finish();
        });
      }
    }
    signal.addEventListener('abort', finish, { once: true });
    tick();
  });
}

/**
 * 登记面板：选款式、提交、展示结果、展示「我的登记」。
 *
 * 按钮在请求和倒计时期间禁用，防的是同一次点击发两遍；重复登记、换款式由后端判断（去重位 + 首次受理记录），
 * 前端不拦，所以登记成功后按钮还能再点，再点拿到的是后端的回答（已登记、处理中或 409）。
 *
 * 503 带 Retry-After（服务繁忙）：按钮倒计时 Retry-After 秒（最多 10 秒），到点用第一次提交的款式自动再交一次。
 * 登记重试是安全的：脚本其实执行了的，重试时去重位已经在，回「已存在」那条路，不会多一条登记。
 * 每次点击只自动重试一次，再 503 就让用户自己点；从点击到最后一次请求返回都锁住款式和按钮，离开页面就取消。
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
  // 数字是倒计时剩余秒数，0 表示到点但还未联网。
  const [submission, setSubmission] = useState<'submitting' | 'retrying' | number | null>(null);
  const controller = useRef<AbortController | null>(null);
  useLayoutEffect(() => {
    // 整页离开时浏览器可能冻结面板，后退时复用同一实例。
    function onPageHide() {
      if (!controller.current) return;
      controller.current.abort();
      controller.current = null;
      setSubmission(null);
      setOutcome((previous) => previous?.kind === 'BUSY' ? null : previous);
    }
    window.addEventListener('pagehide', onPageHide);
    return () => {
      window.removeEventListener('pagehide', onPageHide);
      controller.current?.abort();
    };
  }, []);
  const resultRef = useRef<HTMLDivElement>(null);

  const userId = session.meError ? undefined : session.me?.id;
  const eligibility = useQuery({
    queryKey: queryKeys.eligibility(drop.id, userId),
    queryFn: ({ signal }) => fetchEligibility(drop.id, signal),
    enabled: userId !== undefined,
  });

  const mine = useQuery({
    queryKey: [...queryKeys.myRegistration(drop.id), userId],
    queryFn: ({ signal }) => fetchMyRegistration(drop.id, signal),
    enabled: userId !== undefined,
    refetchInterval: (q) => {
      // 200 之后消费端还要一小会儿才写库，这期间「我的登记」是处理中：隔两秒再查，写进名单就停
      if (pollingSince === null) return q.state.data?.status === 'PROCESSING' ? 2000 : false;
      return awaitingConfirmation(q.state.data) ? pollDelay(Date.now() - pollingSince) : false;
    },
  });

  const polling = pollingSince !== null && awaitingConfirmation(mine.data);

  // 处理中太久给个提示，但不停。503 之后自动重试拿到的处理中，过了冷却就提示
  const slowAfterMs = outcome?.afterBusyRetry ? RESUBMIT_HINT_AFTER_BUSY_RETRY_MS : SLOW_HINT_AFTER_MS;
  useEffect(() => {
    if (pollingSince === null) return;
    const t = window.setTimeout(() => setSlow(true), Math.max(0, pollingSince + slowAfterMs - Date.now()));
    return () => window.clearTimeout(t);
  }, [pollingSince, slowAfterMs]);

  async function submit(selectedSku: number) {
    if (controller.current) return;
    const attempt = new AbortController();
    controller.current = attempt;
    const submittedPath = window.location.pathname;
    const { signal } = attempt;
    let auto = false;
    setSubmission('submitting');
    try {
      let result;
      try {
        result = await register(drop.id, selectedSku, signal);
      } catch (error) {
        const seconds = retryLaterSeconds(error);
        if (signal.aborted || seconds === undefined || !(error instanceof ApiError)) throw error;
        setOutcome(busyOutcome(error, { retrying: true }));
        setPollingSince(null);
        setSlow(false);
        await waitForRetry(seconds, signal, setSubmission);
        // 浏览器地址可能已经切换，React 尚未卸载上一场的面板。
        if (signal.aborted || window.location.pathname !== submittedPath) return;
        auto = true;
        setSubmission('retrying');
        result = await register(drop.id, selectedSku, signal);
      }
      if (!signal.aborted) show(outcomeFromResponse(result, { afterBusyRetry: auto, skuNoun: skin.copy.skuNoun }));
    } catch (error) {
      if (!signal.aborted) show(outcomeFromError(error, { afterBusyRetry: auto, skuNoun: skin.copy.skuNoun }));
    } finally {
      if (controller.current === attempt) {
        controller.current = null;
        if (!signal.aborted) setSubmission(null);
      }
    }
  }

  function show(next: RegisterOutcome) {
    setOutcome(next);
    setSlow(false);
    setPollingSince(next.poll ? Date.now() : null);
    const registration = { queryKey: queryKeys.myRegistration(drop.id) };
    if (next.poll) {
      // 202 以前的缓存和在途 GET 都不能结束这轮轮询。reset 会取消旧请求并重新读取。
      void queryClient.resetQueries(registration);
    } else {
      void queryClient.invalidateQueries(registration);
    }
    void queryClient.invalidateQueries({ queryKey: queryKeys.myRegistrationList });
    if (next.kind === 'REAL_NAME_REQUIRED') {
      void queryClient.invalidateQueries({ queryKey: queryKeys.eligibility(drop.id, userId) });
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
        disabled={submission !== null}
        onChange={(e) => setSkuId(e.target.value as number)}
        aria-labelledby={groupLabel}
      >
        {drop.skus.map((s) => (
          <Radio key={s.id} value={s.id} className="fd-sku">
            <span className="fd-sku-name">{s.name}</span>
            <span className="fd-sku-meta">
              {skin.copy.quotaNoun} {s.totalQuota}{s.priceCents != null && <> · <SkuPrice cents={s.priceCents} /></>}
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
            loading={submission === 'submitting' || submission === 'retrying'}
            disabled={submission !== null || !open || skuId === undefined}
            onClick={() => {
              if (skuId !== undefined) void submit(skuId);
            }}
          >
            {typeof submission === 'number' && submission > 0
              ? `人太多，正在重试（${submission} 秒）`
              : submission === 0 || submission === 'retrying'
                ? '人太多，正在重试'
                : open
                  ? skin.copy.registerCta
                  : phase === 'UPCOMING'
                    ? '还没开始'
                    : '登记已截止'}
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
  const { skuNoun } = useSkin().skin.copy;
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
          {outcome.description ? <p>{outcome.description}</p> : null}
          {facts}
          {processing && polling ? (
            <div className="fd-polling">
              <Spin size="small" /> 正在查询「我的登记」…
            </div>
          ) : null}
          {processing && slow ? (
            <p className="fd-small">
              已经等了一会儿还是处理中。可以先离开，稍后在「我的登记」查看；截止前一直没变成已登记的话，按原来的{skuNoun}再提交一次。
            </p>
          ) : null}
          {notFound && mine ? <p>{describeMine(mine, skuNoun).description}</p> : null}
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
  const { skuNoun } = useSkin().skin.copy;
  if (outcome.skuId !== undefined) {
    return (
      <p>
        你登记的{skuNoun}：<strong>{outcome.skuName ?? skuName(outcome.skuId) ?? `#${outcome.skuId}`}</strong>
      </p>
    );
  }
  if (!mine) {
    return (
      <div className="fd-polling">
        <Spin size="small" /> 正在查你登记的{skuNoun}…
      </div>
    );
  }
  if (mine.skuId === undefined) {
    return <p>系统正在核对名单，最终{skuNoun}以「我的登记」为准。</p>;
  }
  return (
    <p>
      你登记的{skuNoun}：<strong>{skuName(mine.skuId) ?? `#${mine.skuId}`}</strong>
      {mine.status === 'REGISTERED' ? '（已在名单里）' : '（第一次提交的）'}
    </p>
  );
}

function Facts({ sku, acceptedAt }: { sku: string | undefined; acceptedAt: string | undefined }) {
  const { skuNoun } = useSkin().skin.copy;
  return (
    <dl className="fd-facts">
      {sku ? (
        <div>
          <dt>{skuNoun}</dt>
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
  const { skuNoun } = useSkin().skin.copy;
  const view = mine ? describeMine(mine, skuNoun) : undefined;
  return (
    <section className="fd-mine" aria-labelledby="mine-title">
      <h3 id="mine-title" className="fd-mine-title">
        我的登记
        <span className="fd-muted fd-small">以数据库为准</span>
      </h3>
      {error && !(polling && retryLaterSeconds(error) !== undefined) ? (
        <p className="fd-small">没查到：{error instanceof Error ? error.message : '请稍后再试'}</p>
      ) : polling && !mine ? (
        <div className="fd-polling"><Spin size="small" /> 正在查询登记状态…</div>
      ) : loading ? (
        <Spin size="small" />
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
