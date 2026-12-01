import { useEffect, useRef, useState } from 'react';
import { Link, useNavigate, useParams } from 'react-router';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { Alert, Button, Card, Input, Modal, Select, Space, Tag } from 'antd';
import { CustomerServiceOutlined } from '@ant-design/icons';
import { ErrorState } from '../../components/PageStates';
import { getToken } from '../../api/session';
import { api, ApiError } from '../../api/client';
import { useSession } from '../../auth/useSession';
import {
  base,
  getDetail,
  sendMessage,
  type Action,
  type Detail,
  type Message,
  type SessionView,
  type Tool,
} from '../../api/cs';
import { csText as t } from '../../skins/copy/cs';
import './cs.css';

export function CsEntry() {
  const q = useQuery({
    queryKey: ['cs-status'],
    queryFn: () => api.get<{ enabled: boolean }>('/api/cs/status'),
    staleTime: 60000,
    retry: false,
  });
  return q.data?.enabled ? (
    <Link className="fd-cs-entry" to="/cs">
      <CustomerServiceOutlined /> {t.entry}
    </Link>
  ) : null;
}
function useCreate() {
  const navigate = useNavigate();
  return useMutation({
    mutationFn: () => api.post<SessionView>(base),
    onMutate: () => getToken(),
    onSuccess: (s, _variables, token) => {
      if (getToken() !== token) return;
      void navigate('/cs/' + s.sessionNo);
    },
  });
}
function displayError(e: unknown) {
  return e instanceof Error ? e.message : t.failure;
}
const label = (s: SessionView) =>
  s.status === 'ACTIVE' ? t.active : s.status === 'HANDOFF' ? t.handoff : t.closed;
export function CsList() {
  const { me, meError, retryMe } = useSession();
  const q = useQuery({
    queryKey: ['cs', me?.id, 'list'],
    enabled: !!me && !meError,
    queryFn: ({ signal }) => api.get<SessionView[]>(base, signal),
  });
  const create = useCreate();
  const close = useMutation({
    mutationFn: (no: string) => api.post(base + '/' + no + '/close'),
    onMutate: () => getToken(),
    onSuccess: (_result, _variables, token) => {
      if (getToken() === token) return q.refetch();
    },
  });
  if (meError) return <ErrorState error={meError} onRetry={retryMe} />;
  return (
    <section className="fd-page fd-cs">
      <h1>{t.list}</h1>
      <Button type="primary" loading={create.isPending} onClick={() => create.mutate()}>
        {t.newSession}
      </Button>
      {create.error && (
        <Alert
          type="error"
          title={
            create.error instanceof ApiError && create.error.status === 429
              ? t.limit
              : create.error instanceof ApiError && create.error.code === 'CS_TOO_MANY_SESSIONS'
                ? t.openLimit
                : displayError(create.error)
          }
        />
      )}
      {(q.error || close.error) && <Alert type="error" title={displayError(q.error || close.error)} />}
      {q.data?.length === 0 && <p>{t.empty}</p>}
      {q.data?.map((s) => (
        <Card key={s.sessionNo}>
          <Link to={'/cs/' + s.sessionNo}>{s.sessionNo}</Link> <Tag>{label(s)}</Tag>
          <p>
            {s.lastActiveAt} · {s.turns} {t.turns}
          </p>
          {s.status === 'ACTIVE' && (
            <Button loading={close.isPending} onClick={() => close.mutate(s.sessionNo)}>
              {t.close}
            </Button>
          )}
        </Card>
      ))}
    </section>
  );
}
function actionState(a: Action) {
  if (a.status === 'DONE' && a.closeReason === 'TIMEOUT') return t.overdue;
  if (a.errorCode === 'ORDER_ALREADY_PAID') return t.paid;
  return t.cardState[a.status];
}
export function ActionCard({
  action,
  serverTime,
  admin,
  update,
}: {
  action: Action;
  serverTime: string;
  admin: boolean;
  update: () => void;
}) {
  const [remaining, setRemaining] = useState(0);
  useEffect(() => {
    const end = Date.now() + Date.parse(action.expiresAt) - Date.parse(serverTime);
    const tick = () => setRemaining(Math.max(0, Math.ceil((end - Date.now()) / 1000)));
    tick();
    const timer = setInterval(tick, 1000);
    return () => clearInterval(timer);
  }, [action.expiresAt, serverTime]);
  const mutation = useMutation({
    mutationFn: (op: string) => api.post<Action>('/api/cs/actions/' + action.actionNo + '/' + op),
    onMutate: () => getToken(),
    onSettled: (_result, _error, _variables, token) => {
      if (getToken() === token) update();
    },
  });
  const a = action.status === 'PENDING' && mutation.data ? mutation.data : action;
  return (
    <Card size="small" title={t.card}>
      <strong>
        {a.dropTitle ?? t.unknown} · {a.skuName ?? t.unknown}
      </strong>
      <p>{a.orderNo}</p>
      <p>
        {t.price} {a.amountCents === null ? t.unknown : (a.amountCents / 100).toFixed(2) + ' ' + t.currency} ·{' '}
        {t.orderExpiry} {a.orderExpireAt ?? t.unknown}
      </p>
      <Tag>{actionState(a)}</Tag>
      {a.status === 'PENDING' && (
        <p>
          {t.expires} {remaining} {t.seconds}
        </p>
      )}
      {!admin && a.status === 'PENDING' && (
        <Space>
          <Button
            danger
            disabled={!remaining || mutation.isPending}
            onClick={() => mutation.mutate('confirm')}
          >
            {t.confirm}
          </Button>
          <Button disabled={mutation.isPending} onClick={() => mutation.mutate('cancel')}>
            {t.cancel}
          </Button>
        </Space>
      )}
      {mutation.error && <Alert type="error" title={displayError(mutation.error)} />}
    </Card>
  );
}
function banner(s: SessionView) {
  return s.status === 'HANDOFF'
    ? t.courtesy
    : s.status === 'CLOSED'
      ? t.reasonsClosed[s.closeReason ?? 'USER']
      : null;
}
function History({ messages, admin }: { messages: Message[]; admin: boolean }) {
  return messages.map((m, i) => (
    <article className={'fd-cs-message ' + m.role} key={i}>
      <strong>
        {m.role === 'USER' ? (admin ? t.historicalFan : t.fan) : m.role === 'SYSTEM' ? t.system : t.agent}
      </strong>
      {m.tools?.map((tool, i) => (
        <small key={i}>
          {tool.label} {tool.status === 'failed' ? '✗' : '✓'}
        </small>
      ))}
      <p>{m.content}</p>
      {m.result && m.result !== 'OK' && <small>{m.errorCode ?? t.failed}</small>}
    </article>
  ));
}
export function CsDetail({ admin = false }: { admin?: boolean }) {
  const { sessionNo = '' } = useParams();
  const { me, meError, retryMe } = useSession();
  if (meError) return <ErrorState error={meError} onRetry={retryMe} />;
  if (!me) return <p>{t.loading}</p>;
  return (
    <Conversation
      key={JSON.stringify([me.id, sessionNo, admin])}
      no={sessionNo}
      admin={admin}
      userId={me.id}
    />
  );
}
function Conversation({ no, admin, userId }: { no: string; admin: boolean; userId: number }) {
  const [text, setText] = useState(''),
    [answer, setAnswer] = useState(''),
    [sent, setSent] = useState('');
  const [busy, setBusy] = useState(false),
    [recover, setRecover] = useState(false),
    [hint, setHint] = useState('');
  const [tools, setTools] = useState<Record<string, Tool>>({}),
    [cards, setCards] = useState<Record<string, Action>>({});
  const [modal, setModal] = useState(false),
    [reason, setReason] = useState<string>(t.reasons[0]),
    [note, setNote] = useState('');
  const client = useQueryClient();
  const controller = useRef<AbortController | null>(null);
  const query = useQuery({
    queryKey: ['cs', userId, admin, no],
    queryFn: ({ signal }) => getDetail(no, admin, signal),
    refetchInterval: (q) =>
      q.state.data?.turnState === 'RUNNING' || (recover && q.state.status === 'error') ? 2000 : false,
  });
  const d = query.data;
  const create = useCreate();
  const action = useMutation({
    mutationFn: (op: string) =>
      api.post<Detail>(
        (admin ? '/api/admin/cs/sessions' : base) + '/' + no + '/' + op,
        op === 'handoff' ? { reason: (reason + ' ' + note).trim().slice(0, 200) } : undefined,
      ),
    onMutate: () => getToken(),
    onSuccess: (_result, _variables, token) => {
      if (getToken() !== token) return;
      setModal(false);
      if (admin) void client.invalidateQueries({ queryKey: ['admin', 'cs-list'] });
      return query.refetch();
    },
  });
  useEffect(() => () => controller.current?.abort(), []);
  async function send() {
    if (busy || !text.trim()) return;
    const token = getToken();
    const ac = new AbortController();
    controller.current = ac;
    setBusy(true);
    setRecover(false);
    setSent(text);
    setAnswer('');
    setTools({});
    setCards({});
    setHint('');
    const draft = text;
    setText('');
    try {
      const done = await sendMessage(
        no,
        draft,
        crypto.randomUUID().replaceAll('-', ''),
        (e) => {
          if (e.event === 'delta') {
            const chunk = e.data.text;
            setAnswer((old) => old + chunk);
          }
          if (e.event === 'tool') setTools((old) => ({ ...old, [e.data.toolCallId]: e.data }));
          if (e.event === 'confirm') setCards((old) => ({ ...old, [e.data.actionNo]: e.data }));
          if (e.event === 'done') setHint(e.data.message ?? '');
        },
        () => setHint(t.retry),
        ac.signal,
      );
      if (!done) setRecover(true);
    } catch (e) {
      if (ac.signal.aborted || getToken() !== token) return;
      if (e instanceof ApiError) {
        setHint(e.status === 503 ? t.unavailable : e.message);
        setText(draft);
      } else {
        setHint(t.waiting);
        setRecover(true);
      }
    } finally {
      if (!ac.signal.aborted && getToken() === token) {
        await query.refetch();
        setBusy(false);
      }
    }
  }
  if (!d) return <p>{query.error ? displayError(query.error) : t.loading}</p>;
  const waiting = busy || d.turnState === 'RUNNING' || (recover && query.isError);
  const state = banner(d);
  const allCards = { ...cards, ...Object.fromEntries(d.actions.map((a) => [a.actionNo, a])) };
  return (
    <section className="fd-page fd-cs">
      <Link to={admin ? '/admin/cs' : '/cs'}>{t.back}</Link>
      <h1>{t.title}</h1>
      <p>
        {no} · {d.turns}/{d.maxTurns} {t.turns}
      </p>
      {state && <Alert type="info" title={state} />}
      {admin && (
        <>
          <p>
            {t.phone} {d.phone} · {d.handoffReason}
          </p>
          <Card size="small" title={t.modelCalls}>
            {Object.entries(d.modelCalls ?? {}).map(([k, v]) => (
              <div key={k}>
                {t.billing[k] ?? k} {v ?? t.unknown}
              </div>
            ))}
          </Card>
        </>
      )}
      <History messages={d.messages} admin={admin} />
      {busy && (
        <div aria-live="polite">
          <p>{sent}</p>
          {Object.values(tools).map((e) => (
            <small key={e.toolCallId}>
              {e.label} {e.status === 'running' ? '…' : e.status === 'failed' ? '✗' : '✓'}
            </small>
          ))}
          <p>{answer}</p>
        </div>
      )}
      {Object.values(allCards).map((a) => (
        <ActionCard
          key={a.actionNo}
          action={a}
          serverTime={d.serverTime}
          admin={admin}
          update={() => void query.refetch()}
        />
      ))}
      {hint && <p role="status">{hint}</p>}
      {(action.error || create.error) && (
        <Alert type="error" title={displayError(action.error || create.error)} />
      )}
      {admin ? (
        d.status === 'HANDOFF' && (
          <Button type="primary" onClick={() => action.mutate('resolve')}>
            {t.resolve}
          </Button>
        )
      ) : (
        <>
          <Input.TextArea
            aria-label={t.prompt}
            placeholder={t.prompt}
            value={text}
            onChange={(e) => setText(e.target.value)}
            maxLength={500}
            showCount
            disabled={waiting || !!state}
            autoSize={{ minRows: 3 }}
          />
          <Space wrap>
            <Button type="primary" disabled={waiting || !!state || !text.trim()} onClick={() => void send()}>
              {waiting ? t.sending : t.send}
            </Button>
            {state ? (
              <Button onClick={() => create.mutate()}>{t.newSession}</Button>
            ) : (
              <>
                <Button onClick={() => setModal(true)}>{t.transfer}</Button>
                <Button onClick={() => action.mutate('close')}>{t.close}</Button>
              </>
            )}
          </Space>
          <Modal
            title={t.transfer}
            open={modal}
            onCancel={() => setModal(false)}
            okText={t.submit}
            cancelText={t.cancel}
            confirmLoading={action.isPending}
            onOk={() => action.mutate('handoff')}
          >
            <Select
              aria-label={t.reason}
              value={reason}
              options={t.reasons.map((value) => ({ value }))}
              onChange={setReason}
            />
            <Input.TextArea
              aria-label={t.reason}
              value={note}
              maxLength={199 - reason.length}
              onChange={(e) => setNote(e.target.value)}
              showCount
            />
          </Modal>
        </>
      )}
    </section>
  );
}
