import { useState } from 'react';
import { Link } from 'react-router';
import { useQuery } from '@tanstack/react-query';
import { Pagination, Select, Table } from 'antd';
import { api } from '../../api/client';
import type { SessionView } from '../../api/cs';
import { csText as t } from '../../skins/copy/cs';

export function CsAdmin() {
  const [status, setStatus] = useState('HANDOFF'),
    [page, setPage] = useState(1);
  const q = useQuery({
    queryKey: ['admin', 'cs-list', status, page],
    queryFn: ({ signal }) =>
      api.get<{ items: SessionView[]; total: number }>(
        '/api/admin/cs/sessions?status=' + status + '&page=' + page,
        signal,
      ),
  });
  return (
    <section className="fd-page">
      <h1>{t.admin}</h1>
      <Link to="/admin/cs/agents">{t.agents}</Link>
      <p>
        <Select
          value={status}
          onChange={(s) => {
            setStatus(s);
            setPage(1);
          }}
          options={[
            { value: 'HANDOFF', label: t.handoff },
            { value: 'ALL', label: t.all },
          ]}
        />
      </p>
      {q.error && <p>{q.error.message}</p>}
      {q.data?.items.map((s) => (
        <p key={s.sessionNo}>
          <Link to={'/admin/cs/' + s.sessionNo}>{s.sessionNo}</Link> · {s.phone} · {s.status} ·{' '}
          {s.handoffReason} · {s.lastActiveAt}
        </p>
      ))}
      <Pagination current={page} pageSize={20} total={q.data?.total ?? 0} onChange={setPage} />
    </section>
  );
}
interface Slot {
  slot: number;
  status: string;
  pid: number | null;
  sessions: number;
  running: number;
  restarts: number;
  exitCode: number | null;
  lastExitAt: string | null;
}
export function CsAgents() {
  const q = useQuery({
    queryKey: ['admin', 'cs-agents'],
    queryFn: ({ signal }) => api.get<Slot[]>('/api/admin/cs/agents', signal),
    refetchInterval: 5000,
  });
  return (
    <section className="fd-page">
      <Link to="/admin/cs">{t.admin}</Link>
      <h1>{t.agents}</h1>
      {q.error && <p>{q.error.message}</p>}
      <Table
        rowKey="slot"
        dataSource={q.data}
        pagination={false}
        scroll={{ x: true }}
        columns={(
          ['slot', 'status', 'pid', 'sessions', 'running', 'restarts', 'lastExitAt', 'exitCode'] as const
        ).map((key) => ({
          dataIndex: key,
          title:
            (
              {
                slot: t.slot,
                status: t.slotStatus,
                pid: t.pid,
                lastExitAt: t.lastExitAt,
                exitCode: t.exitCode,
                sessions: t.sessions,
                running: t.running,
                restarts: t.restarts,
              } as Record<string, string>
            )[key] ?? key,
        }))}
      />
    </section>
  );
}
