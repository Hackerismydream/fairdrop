import { useState } from 'react';
import { useNavigate } from 'react-router';
import { App, Button, Grid, Input, Modal, Pagination, Popconfirm, Segmented, Table, type TableColumnsType } from 'antd';
import { DashboardOutlined, EditOutlined, PlusOutlined, RocketOutlined, StopOutlined } from '@ant-design/icons';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { retryLaterSeconds } from '../../api/client';
import { cancelDrop, fetchAdminDrops, publishDrop, queryKeys } from '../../api/endpoints';
import type { Drop, DropStatus } from '../../api/types';
import { EmptyState, ErrorState } from '../../components/PageStates';
import { LinkButton } from '../../components/LinkButton';
import { DropStatusTag, PhaseBadge } from '../../components/PhaseBadge';
import { useServerNow } from '../../lib/serverClock';
import { formatShortTime, phaseAt } from '../../lib/time';
import { useSkin } from '../../theme/SkinContext';
import { useDocumentTitle } from '../../lib/useDocumentTitle';

const PAGE_SIZE = 10;
type Filter = DropStatus | 'ALL';

/** 发售管理：分页列表、按状态筛选；草稿可以编辑、发布，草稿和已发布的可以取消。 */
export function AdminDropsPage() {
  useDocumentTitle('发售管理');
  const screens = Grid.useBreakpoint();
  const wide = screens.lg ?? false;
  const navigate = useNavigate();
  const [filter, setFilter] = useState<Filter>('ALL');
  const [page, setPage] = useState(1);
  const status = filter === 'ALL' ? undefined : filter;
  const now = useServerNow(5000);

  const query = useQuery({
    queryKey: queryKeys.adminDrops(status, page, PAGE_SIZE),
    queryFn: ({ signal }) => fetchAdminDrops(status, page, PAGE_SIZE, signal),
    placeholderData: keepPreviousData,
  });

  const columns: TableColumnsType<Drop> = [
    { title: 'ID', dataIndex: 'id', width: 64 },
    {
      title: '标题',
      dataIndex: 'title',
      render: (_, d) => (
        <div>
          <div className="fd-strong">{d.title}</div>
          <div className="fd-small fd-muted">
            {d.skus.length} 个款式 · 外壳 {d.skin}
          </div>
        </div>
      ),
    },
    {
      title: '状态',
      width: 150,
      render: (_, d) => (
        <span className="fd-tags">
          <DropStatusTag status={d.status} />
          {d.status === 'PUBLISHED' ? <PhaseBadge phase={phaseAt(d, now)} /> : null}
        </span>
      ),
    },
    {
      title: '登记时间',
      width: 200,
      render: (_, d) => (
        <span className="fd-small fd-range">
          <span>{formatShortTime(d.opensAt)}</span>
          <span>至 {formatShortTime(d.closesAt)}</span>
        </span>
      ),
    },
    { title: '操作', width: 280, render: (_, d) => <DropActions drop={d} /> },
  ];

  const data = query.data;
  return (
    <div className="fd-page">
      <div className="fd-page-head">
        <div>
          <h1 className="fd-page-title">发售管理</h1>
          <p className="fd-muted fd-small">先存草稿，确认无误再发布。已发布的整场不能改，要改只能取消后重建。</p>
        </div>
        <Button type="primary" icon={<PlusOutlined />} onClick={() => void navigate('/admin/drops/new')}>
          新建草稿
        </Button>
      </div>
      <div className="fd-toolbar fd-scroll-x">
        <Segmented<Filter>
          value={filter}
          onChange={(v) => {
            setFilter(v);
            setPage(1);
          }}
          aria-label="按状态筛选"
          options={[
            { value: 'ALL', label: '全部' },
            { value: 'DRAFT', label: '草稿' },
            { value: 'PUBLISHED', label: '已发布' },
            { value: 'DRAWN', label: '已抽签' },
            { value: 'CANCELLED', label: '已取消' },
          ]}
        />
      </div>
      {query.isError ? (
        <ErrorState error={query.error} onRetry={() => void query.refetch()} />
      ) : wide ? (
        <Table<Drop>
          rowKey="id"
          columns={columns}
          dataSource={data?.items}
          loading={query.isFetching}
          pagination={{
            current: page,
            pageSize: PAGE_SIZE,
            total: data?.total ?? 0,
            onChange: setPage,
            showTotal: (t) => `共 ${t} 场`,
          }}
          locale={{ emptyText: <EmptyState title="这一类还没有发售" /> }}
          className="fd-card fd-table"
        />
      ) : (
        <>
          {query.isPending ? null : data && data.items.length === 0 ? (
            <EmptyState title="这一类还没有发售" />
          ) : (
            <ul className="fd-list" aria-label="发售列表">
              {data?.items.map((d) => (
                <li key={d.id} className="fd-card fd-admin-row">
                  <div className="fd-admin-row-head">
                    <span className="fd-strong">
                      #{d.id} {d.title}
                    </span>
                  </div>
                  <span className="fd-tags">
                    <DropStatusTag status={d.status} />
                    {d.status === 'PUBLISHED' ? <PhaseBadge phase={phaseAt(d, now)} /> : null}
                  </span>
                  <div className="fd-small fd-muted">
                    {formatShortTime(d.opensAt)} 至 {formatShortTime(d.closesAt)} · {d.skus.length} 个款式
                  </div>
                  <DropActions drop={d} />
                </li>
              ))}
            </ul>
          )}
          {data && data.total > PAGE_SIZE ? (
            <Pagination
              className="fd-pager"
              current={page}
              pageSize={PAGE_SIZE}
              total={data.total}
              onChange={setPage}
              simple
            />
          ) : null}
        </>
      )}
    </div>
  );
}

/** 每一行的操作。哪些按钮出现取决于状态；后端照样会判（不是草稿就 409）。 */
function DropActions({ drop }: { drop: Drop }) {
  const paymentCopy = useSkin().skin.copy.payment;
  const queryClient = useQueryClient();
  const [cancelOpen, setCancelOpen] = useState(false);
  const [reason, setReason] = useState('');
  const { message, modal } = App.useApp();
  const refresh = () => {
    void queryClient.invalidateQueries({ queryKey: queryKeys.adminDropsAll });
    void queryClient.invalidateQueries({ queryKey: queryKeys.drops });
  };
  const publish = useMutation({
    mutationFn: () => publishDrop(drop.id),
    onSuccess: (d) => {
      void message.success(`已发布「${d.title}」`);
      refresh();
    },
    onError: (e) => {
      modal.error({ title: retryLaterSeconds(e) === undefined ? '发布没成功' : '发布结果待确认', content: e.message });
      refresh();
    },
  });
  const cancel = useMutation({
    mutationFn: () => cancelDrop(drop.id, reason.trim()),
    onSuccess: (d) => {
      setCancelOpen(false);
      void queryClient.invalidateQueries({ queryKey: queryKeys.myRegistrationList });
      void message.success(`已取消「${d.title}」`);
      void queryClient.invalidateQueries({ queryKey: ['draw', drop.id] });
      void queryClient.invalidateQueries({ queryKey: ['admin', 'draw', drop.id] });
      refresh();
    },
    onError: (e) => {
      modal.error({ title: retryLaterSeconds(e) === undefined ? '取消没成功' : '取消结果待确认', content: e.message });
      refresh();
    },
  });

  return (
    <span className="fd-row-actions">
      {drop.status === 'DRAFT' ? (
        <>
          <LinkButton to={`/admin/drops/${drop.id}/edit`} size="small" icon={<EditOutlined />}>
            编辑
          </LinkButton>
          <Popconfirm
            title="发布这场发售？"
            description="发布后用户就能看到，整场不能再改。"
            okText="发布"
            cancelText="再想想"
            onConfirm={() => publish.mutate()}
          >
            <Button size="small" type="primary" icon={<RocketOutlined />} loading={publish.isPending}>
              发布
            </Button>
          </Popconfirm>
        </>
      ) : null}
      {drop.status === 'DRAWN' && <LinkButton to={`/admin/drops/${drop.id}/fcfs`} size="small">先到先得</LinkButton>}
      {drop.status === 'PUBLISHED' || drop.status === 'DRAWN' ? (
        <>
          <LinkButton to={`/admin/drops/${drop.id}/orders`} size="small">{paymentCopy.adminOrders}</LinkButton>
          <LinkButton to={`/admin/drops/${drop.id}/backfill`} size="small">{paymentCopy.backfill}</LinkButton>
          <LinkButton to={`/admin/drops/${drop.id}/readiness`} size="small" icon={<DashboardOutlined />}>
            开抽检查
          </LinkButton>
        </>
      ) : null}
      {drop.status !== 'DRAFT' && <LinkButton size="small" to={`/admin/drops/${drop.id}/draw`}>开抽控制台</LinkButton>}
      {drop.status === 'DRAFT' || drop.status === 'PUBLISHED' ? (
        <>
          <Button size="small" danger icon={<StopOutlined />} onClick={() => { setReason(''); setCancelOpen(true); }}>取消</Button>
          <Modal title="取消这场发售？" open={cancelOpen} onCancel={() => setCancelOpen(false)}
            okText="确认取消" cancelText="不取消" onOk={() => cancel.mutate()} confirmLoading={cancel.isPending}
            okButtonProps={{ danger: true, disabled: drop.status === 'PUBLISHED' && !reason.trim() }}>
            <p>取消不能撤回。原因会永久公开，不要填个人信息。</p>
            <label htmlFor={`cancel-reason-${drop.id}`}>取消原因{drop.status === 'PUBLISHED' ? '（必填）' : '（选填）'}</label>
            <Input.TextArea id={`cancel-reason-${drop.id}`} maxLength={200} showCount value={reason}
              onChange={e => setReason(e.target.value)} />
          </Modal>
        </>
      ) : null}
    </span>
  );
}
