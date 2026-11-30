import { useState } from 'react';
import { Link, useParams } from 'react-router';
import { Alert, Button, Form, Input, InputNumber, Popconfirm, Select, Skeleton } from 'antd';
import { useMutation, useQuery, useQueryClient, type UseMutationResult } from '@tanstack/react-query';
import { ApiError } from '../../api/client';
import { fetchDrops, fetchReadiness, queryKeys } from '../../api/endpoints';
import { ErrorState } from '../../components/PageStates';
import { useDocumentTitle } from '../../lib/useDocumentTitle';
import { reasonLabels, statusLabels, type Draw, type ExclusionForm } from '../domain/draw';
import { add, drawDocument, exclusions, freeze, remove } from '../queries';
import { DrawError } from './PublicDraw';
import { DrawTimeline, FreezeDeadline, WaitingForBeacon } from './DrawSummary';

function ActionError({ error }: { error: Error | null }) {
  if (!error) return null;
  return <Alert type="error" showIcon title={error instanceof ApiError && error.code === 'DRAW_REF_COLLISION' ? `${error.message}，请重试。` : error.message} description={
    error instanceof ApiError && error.reasons.length ? <ul>{error.reasons.map(r => <li key={r}>{r}</li>)}</ul> : undefined
  } />;
}

function PendingChecks({ draw, start, busy }: { draw: Draw; start: UseMutationResult<Draw, Error, void>; busy: boolean }) {
  const id = draw.config.dropId;
  const ready = useQuery({
    queryKey: queryKeys.readiness(id), queryFn: ({ signal }) => fetchReadiness(id, signal),
    refetchInterval: 3000,
  });
  return <>
    <h2 className="fd-section-title">开抽前检查</h2>
    {ready.isPending ? <Skeleton active /> : ready.isError ? <ErrorState error={ready.error} onRetry={() => void ready.refetch()} /> :
      <Alert showIcon type={ready.data.ready ? 'success' : 'warning'} title={ready.data.ready ? '可以开抽' : '还不能开抽'}
        description={ready.data.reasons.length > 0 && <ul>{ready.data.reasons.map(reason => <li key={reason}>{reason}</li>)}</ul>} />}
    <Link to={`/admin/drops/${id}/readiness`}>查看检查明细</Link>
    <FreezeDeadline draw={draw} />
    <div><Popconfirm title="冻结名单后不能再修改剔除记录，确认冻结？" onConfirm={() => start.mutate()}
      okText="确认冻结" cancelText="返回">
      <Button type="primary" loading={start.isPending} disabled={busy || ready.isError || !ready.data?.ready}>立即冻结</Button>
    </Popconfirm></div>
    <ActionError error={start.error} />
  </>;
}

function Console({ draw }: { draw: Draw }) {
  const id = draw.config.dropId;
  const editable = draw.status === 'PENDING';
  const client = useQueryClient();
  const [form] = Form.useForm<ExclusionForm>();
  const [adding, setAdding] = useState(false);
  const key = ['admin', 'draw-exclusions', id, draw.status];
  const list = useQuery({ queryKey: key, queryFn: ({ signal }) => exclusions(id, signal) });
  const refresh = async () => {
    const documentKey = drawDocument(id, true).queryKey;
    await Promise.all([
      client.invalidateQueries({ queryKey: documentKey }),
      client.invalidateQueries({ queryKey: key }),
    ]);
    if (client.getQueryData<Draw>(documentKey)?.status === 'PENDING') {
      await client.invalidateQueries({ queryKey: queryKeys.readiness(id) });
    }
  };
  const start = useMutation({
    mutationFn: () => freeze(id),
    onSuccess: doc => {
      client.setQueryData(drawDocument(id, true).queryKey, doc);
      void client.invalidateQueries({ queryKey: drawDocument(id).queryKey });
    },
    onSettled: refresh,
  });
  const change = useMutation({
    mutationFn: async (action: ExclusionForm | number) => {
      if (typeof action === 'number') await remove(id, action);
      else await add(id, action);
    },
    onSuccess: () => { setAdding(false); form.resetFields(); },
    onSettled: refresh,
  });
  const busy = start.isPending || change.isPending;
  return <>
    <section className="fd-card fd-section fd-draw">
      {editable ? <PendingChecks draw={draw} start={start} busy={busy} /> : <>
        <h2 className="fd-section-title">{statusLabels[draw.status]}</h2>
        <WaitingForBeacon draw={draw} admin />
        <Link to={`/drops/${id}/draw`}>{draw.status === 'CANCELLED' ? '查看取消记录' : '查看抽签公示'}</Link>
      </>}
    </section>
    <section className="fd-card fd-section fd-draw">
      <h2 className="fd-section-title">剔除名单</h2>
      {list.isPending ? <Skeleton active /> : list.isError ? <ErrorState error={list.error} onRetry={() => void list.refetch()} /> :
        list.data.length ? <ul>{list.data.map(row => <li key={row.userId}>
          <strong>用户 #{row.userId}</strong> · {reasonLabels[row.reasonCode]} · 管理员 #{row.decidedBy}
          {row.note && <p>{row.note}</p>}
          {editable && row.reasonCode !== 'SCALPER_LEAD' && <Popconfirm title={`从剔除名单移除用户 #${row.userId}？`}
            okText="确认移除" cancelText="返回" onConfirm={() => change.mutate(row.userId)}>
            <Button size="small" disabled={busy}>移除</Button></Popconfirm>}
        </li>)}</ul> : <p className="fd-muted">还没有剔除记录。</p>}
      {editable && (adding ? <Form form={form} layout="vertical" onFinish={values => change.mutate(values)} initialValues={{ reasonCode: 'MANUAL' }}>
        <Form.Item name="userId" label="用户 ID" rules={[{ required: true, type: 'integer', min: 1, max: Number.MAX_SAFE_INTEGER, message: '请输入有效的正整数' }]}>
          <InputNumber min={1} /></Form.Item>
        <Form.Item name="reasonCode" label="剔除原因" rules={[{ required: true }]}>
          <Select options={(['MANUAL', 'MULTI_ACCOUNT', 'RATE_ABUSE'] as const).map(value => ({ value, label: reasonLabels[value] }))} />
        </Form.Item>
        <Form.Item name="note" label="备注" extra="不要填个人信息"><Input.TextArea maxLength={255} showCount /></Form.Item>
        <Button htmlType="submit" type="primary" loading={change.isPending} disabled={busy}>保存剔除记录</Button>{' '}
        <Button onClick={() => setAdding(false)} disabled={busy}>返回</Button>
      </Form> : <div><Button disabled={busy} onClick={() => setAdding(true)}>添加剔除</Button></div>)}
      <ActionError error={change.error} />
    </section>
    <DrawTimeline draw={draw} />
  </>;
}

export function AdminDrawPage() {
  const id = Number(useParams().dropId);
  useDocumentTitle('开抽控制台');
  useQuery({ queryKey: queryKeys.drops, queryFn: ({ signal }) => fetchDrops(signal) });
  const query = useQuery(drawDocument(id, true));
  return <div className="fd-page fd-draw-page">
    <Link to="/admin/drops">发售管理</Link>
    <h1 className="fd-page-title">开抽控制台 · #{id}</h1>
    {query.isPending ? <Skeleton active /> : query.isError ? <DrawError error={query.error} retry={() => void query.refetch()} /> :
      <Console key={id} draw={query.data} />}
  </div>;
}
