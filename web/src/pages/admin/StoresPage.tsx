import { useState } from 'react';
import {
  Alert,
  App,
  Button,
  Form,
  Grid,
  Input,
  InputNumber,
  Modal,
  Pagination,
  Popconfirm,
  Table,
  Tag,
  TimePicker,
  type TableColumnsType,
} from 'antd';
import { EditOutlined, PlusOutlined, SearchOutlined, StopOutlined, UndoOutlined } from '@ant-design/icons';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import dayjs, { type Dayjs } from 'dayjs';
import { ApiError } from '../../api/client';
import {
  createStore,
  disableStore,
  enableStore,
  fetchAdminStores,
  queryKeys,
  updateStore,
} from '../../api/endpoints';
import type { Store, StoreForm } from '../../api/types';
import { EmptyState, ErrorState } from '../../components/PageStates';
import { applyServerErrors } from './formErrors';
import { useDocumentTitle } from '../../lib/useDocumentTitle';

const PAGE_SIZE = 10;

interface FormValues {
  name: string;
  address: string;
  x: number;
  y: number;
  openTime: Dayjs;
  closeTime: Dayjs;
}

/** 门店管理：新建、修改、按名字模糊查、停用和启用。门店只停用不删除（后续的提货、核销记录会引用门店）。 */
export function StoresPage() {
  useDocumentTitle('门店管理');
  const screens = Grid.useBreakpoint();
  const wide = screens.md ?? false;
  const queryClient = useQueryClient();
  const { message } = App.useApp();
  const [keyword, setKeyword] = useState('');
  const [search, setSearch] = useState('');
  const [page, setPage] = useState(1);
  const [editing, setEditing] = useState<Store | 'new' | null>(null);

  const query = useQuery({
    queryKey: queryKeys.adminStores(search, page, PAGE_SIZE),
    queryFn: ({ signal }) => fetchAdminStores(search, page, PAGE_SIZE, signal),
    placeholderData: keepPreviousData,
  });

  const toggle = useMutation({
    mutationFn: (s: Store) => (s.enabled ? disableStore(s.id) : enableStore(s.id)),
    onSuccess: (s) => {
      void message.success(s.enabled ? `已启用「${s.name}」` : `已停用「${s.name}」，用户端门店列表里不再显示`);
      void queryClient.invalidateQueries({ queryKey: queryKeys.adminStoresAll });
    },
    onError: (e) => void message.error(e.message),
  });

  const columns: TableColumnsType<Store> = [
    { title: 'ID', dataIndex: 'id', width: 64 },
    {
      title: '门店',
      dataIndex: 'name',
      render: (_, s) => (
        <div>
          <div className="fd-strong">{s.name}</div>
          <div className="fd-small fd-muted">{s.address}</div>
        </div>
      ),
    },
    { title: '营业时间', render: (_, s) => `${hm(s.openTime)}–${hm(s.closeTime)}`, width: 120 },
    { title: '经纬度', render: (_, s) => `${s.x.toFixed(4)}, ${s.y.toFixed(4)}`, width: 170 },
    {
      title: '状态',
      dataIndex: 'enabled',
      width: 90,
      render: (enabled: boolean) => (
        <Tag color={enabled ? 'success' : 'default'} variant="filled">
          {enabled ? '营业中' : '已停用'}
        </Tag>
      ),
    },
    { title: '操作', width: 180, render: (_, s) => <RowActions store={s} /> },
  ];

  function RowActions({ store }: { store: Store }) {
    return (
      <span className="fd-row-actions">
        <Button size="small" icon={<EditOutlined />} onClick={() => setEditing(store)}>
          编辑
        </Button>
        <Popconfirm
          title={store.enabled ? `停用「${store.name}」？` : `重新启用「${store.name}」？`}
          description={store.enabled ? '停用后用户端门店列表里不再显示，随时可以重新启用。' : undefined}
          okText={store.enabled ? '停用' : '启用'}
          cancelText="取消"
          onConfirm={() => toggle.mutate(store)}
        >
          <Button
            size="small"
            danger={store.enabled}
            icon={store.enabled ? <StopOutlined /> : <UndoOutlined />}
            loading={toggle.isPending && toggle.variables.id === store.id}
          >
            {store.enabled ? '停用' : '启用'}
          </Button>
        </Popconfirm>
      </span>
    );
  }

  const data = query.data;
  return (
    <div className="fd-page">
      <div className="fd-page-head">
        <div>
          <h1 className="fd-page-title">门店管理</h1>
          <p className="fd-muted fd-small">门店只停用、不删除：以后的提货预约和核销记录会引用门店，删了就查不到门店名和地址。</p>
        </div>
        <Button type="primary" icon={<PlusOutlined />} onClick={() => setEditing('new')}>
          新建门店
        </Button>
      </div>
      <form
        className="fd-toolbar"
        role="search"
        onSubmit={(e) => {
          e.preventDefault();
          setPage(1);
          setSearch(keyword);
        }}
      >
        <Input
          aria-label="按门店名搜索"
          placeholder="按门店名搜索，比如「静安」"
          value={keyword}
          onChange={(e) => setKeyword(e.target.value)}
          allowClear
          onClear={() => {
            setPage(1);
            setSearch('');
          }}
          maxLength={64}
          className="fd-search"
        />
        <Button htmlType="submit" icon={<SearchOutlined />}>
          搜索
        </Button>
      </form>

      {query.isError ? (
        <ErrorState error={query.error} onRetry={() => void query.refetch()} />
      ) : wide ? (
        <Table<Store>
          rowKey="id"
          columns={columns}
          dataSource={data?.items}
          loading={query.isFetching}
          pagination={{
            current: page,
            pageSize: PAGE_SIZE,
            total: data?.total ?? 0,
            onChange: setPage,
            showTotal: (t) => `共 ${t} 家`,
          }}
          locale={{ emptyText: <EmptyState title={search ? `没有名字里带「${search}」的门店` : '还没有门店'} /> }}
          className="fd-card fd-table"
        />
      ) : (
        <>
          {query.isPending ? null : data && data.items.length === 0 ? (
            <EmptyState title={search ? `没有名字里带「${search}」的门店` : '还没有门店'} />
          ) : (
            <ul className="fd-list" aria-label="门店列表">
              {data?.items.map((s) => (
                <li key={s.id} className="fd-card fd-admin-row">
                  <div className="fd-admin-row-head">
                    <span className="fd-strong">{s.name}</span>
                    <Tag color={s.enabled ? 'success' : 'default'} variant="filled">
                      {s.enabled ? '营业中' : '已停用'}
                    </Tag>
                  </div>
                  <div className="fd-small fd-muted">{s.address}</div>
                  <div className="fd-small">
                    营业 {hm(s.openTime)}–{hm(s.closeTime)} · #{s.id}
                  </div>
                  <RowActions store={s} />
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

      <StoreModal
        store={editing}
        onClose={() => setEditing(null)}
        onSaved={(s, created) => {
          setEditing(null);
          void message.success(created ? `已新建「${s.name}」` : `已保存「${s.name}」`);
          void queryClient.invalidateQueries({ queryKey: queryKeys.adminStoresAll });
        }}
      />
    </div>
  );
}

function hm(t: string): string {
  return t.slice(0, 5);
}

function StoreModal({
  store,
  onClose,
  onSaved,
}: {
  store: Store | 'new' | null;
  onClose: () => void;
  onSaved: (s: Store, created: boolean) => void;
}) {
  const [form] = Form.useForm<FormValues>();
  const creating = store === 'new';
  const mutation = useMutation({
    mutationFn: (v: FormValues) => {
      const body: StoreForm = {
        name: v.name.trim(),
        address: v.address.trim(),
        x: v.x,
        y: v.y,
        openTime: v.openTime.format('HH:mm'),
        closeTime: v.closeTime.format('HH:mm'),
      };
      return store === 'new' || store === null ? createStore(body) : updateStore(store.id, body);
    },
    onSuccess: (s) => onSaved(s, creating),
    onError: (e) => {
      applyServerErrors(form, e, { openTimeBeforeCloseTime: 'closeTime' });
      if (e instanceof ApiError && e.code === 'STORE_NAME_TAKEN') {
        form.setFields([{ name: 'name', errors: [e.message] }]);
      }
    },
  });

  const initial: Partial<FormValues> | undefined =
    store && store !== 'new'
      ? {
          name: store.name,
          address: store.address,
          x: store.x,
          y: store.y,
          openTime: dayjs(store.openTime, 'HH:mm:ss'),
          closeTime: dayjs(store.closeTime, 'HH:mm:ss'),
        }
      : { openTime: dayjs('10:00', 'HH:mm'), closeTime: dayjs('22:00', 'HH:mm') };

  const generalError =
    mutation.error && !(mutation.error instanceof ApiError && (mutation.error.fieldErrors.length > 0 || mutation.error.code === 'STORE_NAME_TAKEN'))
      ? mutation.error.message
      : undefined;

  return (
    <Modal
      open={store !== null}
      title={creating ? '新建门店' : '编辑门店'}
      okText={creating ? '新建' : '保存'}
      cancelText="取消"
      onCancel={onClose}
      onOk={() => form.submit()}
      confirmLoading={mutation.isPending}
      destroyOnHidden
      // 关上以后再清：要是在打开动画结束时清，手快的人已经填的字会被清掉。
      // 表单本身 destroyOnHidden + preserve={false}，下次打开会按 initialValues 重建。
      afterOpenChange={(open) => {
        if (!open) mutation.reset();
      }}
    >
      {generalError ? <Alert type="error" showIcon title={generalError} className="fd-gap" /> : null}
      <Form<FormValues>
        form={form}
        layout="vertical"
        requiredMark={false}
        initialValues={initial}
        onFinish={(v) => mutation.mutate(v)}
        preserve={false}
      >
        <Form.Item
          label="门店名称"
          name="name"
          rules={[
            { required: true, whitespace: true, message: '门店名称不能为空' },
            { max: 64, message: '门店名称最多 64 个字' },
          ]}
          extra="门店名不能重复，已停用的门店也占着名字。"
        >
          <Input maxLength={64} placeholder="比如 FairDrop 五角场店（示例）" />
        </Form.Item>
        <Form.Item
          label="地址"
          name="address"
          rules={[
            { required: true, whitespace: true, message: '地址不能为空' },
            { max: 255, message: '地址最多 255 个字' },
          ]}
        >
          <Input maxLength={255} placeholder="比如 上海市杨浦区（示例地址）" />
        </Form.Item>
        <div className="fd-form-row">
          <Form.Item label="经度" name="x" rules={[{ required: true, message: '经度不能为空' }]}>
            <InputNumber min={-180} max={180} step={0.0001} precision={6} placeholder="121.5140" style={{ width: '100%' }} />
          </Form.Item>
          <Form.Item label="纬度" name="y" rules={[{ required: true, message: '纬度不能为空' }]}>
            <InputNumber
              min={-85.05112878}
              max={85.05112878}
              step={0.0001}
              precision={6}
              placeholder="31.2990"
              style={{ width: '100%' }}
            />
          </Form.Item>
        </div>
        <div className="fd-form-row">
          <Form.Item label="开始营业" name="openTime" rules={[{ required: true, message: '营业开始时间不能为空' }]}>
            <TimePicker format="HH:mm" minuteStep={5} style={{ width: '100%' }} needConfirm={false} />
          </Form.Item>
          <Form.Item
            label="结束营业"
            name="closeTime"
            dependencies={['openTime']}
            rules={[
              { required: true, message: '营业结束时间不能为空' },
              ({ getFieldValue }) => ({
                validator(_, value: Dayjs | undefined) {
                  const open = getFieldValue('openTime') as Dayjs | undefined;
                  if (!value || !open || open.isBefore(value)) return Promise.resolve();
                  return Promise.reject(new Error('营业开始时间要早于结束时间（不支持跨零点营业）'));
                },
              }),
            ]}
          >
            <TimePicker format="HH:mm" minuteStep={5} style={{ width: '100%' }} needConfirm={false} />
          </Form.Item>
        </div>
      </Form>
    </Modal>
  );
}
