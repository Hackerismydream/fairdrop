import { useEffect, useState } from 'react';
import { useNavigate, useParams } from 'react-router';
import { Alert, App, Button, DatePicker, Form, Input, InputNumber, Skeleton, Space } from 'antd';
import { DeleteOutlined, PlusOutlined, RocketOutlined, SaveOutlined } from '@ant-design/icons';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import dayjs, { type Dayjs } from 'dayjs';
import utc from 'dayjs/plugin/utc';
import dayjsConfig from '@rc-component/picker/generate/dayjs';
import { ApiError, retryLaterSeconds } from '../../api/client';
import { createDraft, fetchAdminDrop, fetchDrops, publishDrop, queryKeys, updateDraft } from '../../api/endpoints';
import type { Drop, DropForm } from '../../api/types';
import { ErrorState } from '../../components/PageStates';
import { DropStatusTag } from '../../components/PhaseBadge';
import { LinkButton } from '../../components/LinkButton';
import { serverNow } from '../../lib/serverClock';
import { toBusinessTimeString } from '../../lib/time';
import { useSkin } from '../../theme/SkinContext';
import { useDocumentTitle } from '../../lib/useDocumentTitle';
import { applyServerErrors } from './formErrors';

interface FormValues {
  title: string;
  opensAt: Dayjs;
  closesAt: Dayjs;
  drawAt: Dayjs;
  paymentWindowMinutes: number;
  skus: { name: string; totalQuota: number; priceYuan: number }[];
}

const FORMAT = 'YYYY-MM-DD HH:mm';
const WIRE = 'YYYY-MM-DDTHH:mm:ss';

// UTC 模式只承载北京钟面上的年月日时分，避免浏览器在夏令时跳变处改写输入。
dayjs.extend(utc);

function fromWire(value: string): Dayjs {
  return dayjs.utc(value.slice(0, 19));
}

function toWire(value: Dayjs): string {
  return value.startOf('minute').format(WIRE);
}

function businessNow() {
  return fromWire(toBusinessTimeString(serverNow()));
}

const BusinessDatePicker = DatePicker.generatePicker({
  ...dayjsConfig,
  getNow: businessNow,
  getFixedDate: (date) => dayjs.utc(date),
  locale: {
    ...dayjsConfig.locale,
    parse: (_, text, formats) => {
      for (const format of formats) {
        const value = dayjs.utc(text, format, true);
        if (value.isValid()) return value;
      }
      return null;
    },
  },
});

/** 新草稿的默认时间：服务端现在往后取整到 5 分钟，登记 7 天，截止后 1 小时抽签。 */
function defaults(): Partial<FormValues> {
  const now = businessNow();
  const opens = now.minute(Math.ceil((now.minute() + 1) / 5) * 5).second(0);
  return {
    opensAt: opens,
    closesAt: opens.add(7, 'day'),
    drawAt: opens.add(7, 'day').add(1, 'hour'),
    paymentWindowMinutes: 30,
    skus: [{ name: '', totalQuota: 100, priceYuan: 0 }],
  };
}

function toValues(d: Drop) {
  return {
    title: d.title,
    opensAt: fromWire(d.opensAt),
    closesAt: fromWire(d.closesAt),
    drawAt: fromWire(d.drawAt),
    paymentWindowMinutes: d.paymentWindowMinutes,
    skus: d.skus.map((s) => ({ name: s.name, totalQuota: s.totalQuota, priceYuan: s.priceCents == null ? undefined : s.priceCents / 100 })),
  };
}

function toForm(v: FormValues): DropForm {
  return {
    title: v.title.trim(),
    opensAt: toWire(v.opensAt),
    closesAt: toWire(v.closesAt),
    drawAt: toWire(v.drawAt),
    paymentWindowMinutes: v.paymentWindowMinutes,
    skus: (v.skus ?? []).map((s) => ({
      name: s.name.trim(), totalQuota: s.totalQuota, priceCents: Math.round(s.priceYuan * 100),
    })),
  };
}

/** 新建草稿 / 修改草稿。可以只存草稿，也可以存完直接发布。 */
export function DropEditPage() {
  const paymentCopy = useSkin().skin.copy.payment;
  const { dropId } = useParams();
  const id = dropId ? Number(dropId) : undefined;
  const creating = id === undefined;
  useDocumentTitle(creating ? '新建发售草稿' : '编辑发售草稿');
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const { message, modal } = App.useApp();
  const [form] = Form.useForm<FormValues>();
  const [generalError, setGeneralError] = useState<string[]>([]);

  // 校准服务端时钟，默认时间按服务端「现在」算
  const clock = useQuery({ queryKey: queryKeys.drops, queryFn: ({ signal }) => fetchDrops(signal), enabled: creating });
  const existing = useQuery({
    queryKey: queryKeys.adminDrop(id ?? 0),
    queryFn: ({ signal }) => fetchAdminDrop(id ?? 0, signal),
    enabled: !creating,
  });

  useEffect(() => {
    if (creating && !clock.isPending) {
      form.setFieldsValue(defaults());
    }
  }, [creating, clock.isPending, form]);
  useEffect(() => {
    if (existing.data) {
      form.setFieldsValue(toValues(existing.data));
    }
  }, [existing.data, form]);

  const save = useMutation({
    mutationFn: async ({ values, publish }: { values: FormValues; publish: boolean }) => {
      const body = toForm(values);
      const saved = creating ? await createDraft(body) : await updateDraft(id, body);
      if (!publish) {
        return { saved, published: undefined, publishError: undefined };
      }
      try {
        return { saved, published: await publishDrop(saved.id), publishError: undefined };
      } catch (e) {
        return { saved, published: undefined, publishError: e };
      }
    },
    onSuccess: ({ saved, published, publishError }) => {
      void queryClient.invalidateQueries({ queryKey: queryKeys.adminDropsAll });
      void queryClient.invalidateQueries({ queryKey: queryKeys.adminDrop(saved.id) });
      void queryClient.invalidateQueries({ queryKey: queryKeys.drops });
      if (publishError) {
        modal.warning({
          title: retryLaterSeconds(publishError) === undefined ? '草稿已保存，但没能发布' : '草稿已保存，发布结果待确认',
          content: publishError instanceof Error ? publishError.message : '发布失败',
        });
        if (creating) void navigate(`/admin/drops/${saved.id}/edit`, { replace: true });
        return;
      }
      void message.success(published ? `已发布「${saved.title}」` : `草稿已保存「${saved.title}」`);
      void navigate('/admin/drops');
    },
    onError: (e, { values }) => {
      const unmatched = applyServerErrors(form, e, {
        ...Object.fromEntries((values.skus ?? []).map((_, i) => [
          `skus[${i}].priceCents`, `skus[${i}].priceYuan`,
        ])),
        opensAtBeforeClosesAt: 'closesAt',
        drawAtNotBeforeClosesAt: 'drawAt',
      });
      if (e instanceof ApiError && e.fieldErrors.length > 0) {
        setGeneralError(unmatched);
      } else {
        setGeneralError([e.message]);
      }
    },
  });

  if (!creating && existing.isPending) {
    return (
      <div className="fd-page">
        <Skeleton active paragraph={{ rows: 10 }} />
      </div>
    );
  }
  if (!creating && existing.isError) {
    return (
      <div className="fd-page">
        <ErrorState error={existing.error} onRetry={() => void existing.refetch()} />
      </div>
    );
  }
  const locked = existing.data !== undefined && existing.data.status !== 'DRAFT';

  const submit = (publish: boolean) => {
    setGeneralError([]);
    form
      .validateFields()
      .then((values) => {
        if (publish && (values.skus ?? []).length === 0) {
          setGeneralError(['至少要有一个款式才能发布']);
          return;
        }
        save.mutate({ values, publish });
      })
      .catch(() => {
        // 校验没过，错误已经显示在输入框下面
      });
  };

  return (
    <div className="fd-page fd-narrow">
      <div className="fd-page-head">
        <div>
          <h1 className="fd-page-title">
            {creating ? '新建发售草稿' : `编辑草稿 #${id}`}{' '}
            {existing.data ? <DropStatusTag status={existing.data.status} /> : null}
          </h1>
          <p className="fd-muted fd-small">时间都是北京时间（业务时区），不随你电脑的时区变化。外壳固定为后端当前的外壳。</p>
        </div>
        <LinkButton to="/admin/drops">返回列表</LinkButton>
      </div>
      {locked ? (
        <Alert
          className="fd-gap"
          type="warning"
          showIcon
          title="这场发售已经不是草稿，不能修改"
          description="已发布的发售按预热进 Redis 的登记窗口判时间，改库里的时间 Redis 不会跟着变。要改只能取消后重建。"
        />
      ) : null}
      {generalError.length > 0 ? (
        <Alert className="fd-gap" type="error" showIcon title="没保存成功" description={generalError.join('；')} />
      ) : null}
      <Form<FormValues> form={form} layout="vertical" requiredMark={false} disabled={locked || save.isPending}>
        <div className="fd-card fd-section">
          <h2 className="fd-section-title">基本信息</h2>
          <Form.Item
            label="标题"
            name="title"
            rules={[
              { required: true, whitespace: true, message: '标题不能为空' },
              { max: 128, message: '标题最多 128 个字' },
            ]}
          >
            <Input maxLength={128} showCount placeholder="比如 【示例】云朵熊「星夜」系列 首发登记" />
          </Form.Item>
          <div className="fd-form-row fd-form-row-3">
            <Form.Item label="开放登记" name="opensAt" rules={[{ required: true, message: '开放登记时间不能为空' }]}>
              <BusinessDatePicker showTime={{ format: 'HH:mm' }} format={FORMAT} style={{ width: '100%' }} needConfirm={false} />
            </Form.Item>
            <Form.Item
              label="登记截止"
              name="closesAt"
              dependencies={['opensAt']}
              rules={[
                { required: true, message: '登记截止时间不能为空' },
                ({ getFieldValue }) => ({
                  validator(_, v: Dayjs | undefined) {
                    const opens = getFieldValue('opensAt') as Dayjs | undefined;
                    if (!v || !opens || opens.isBefore(v, 'minute')) return Promise.resolve();
                    return Promise.reject(new Error('开放登记时间要早于登记截止时间'));
                  },
                }),
              ]}
              extra="截止时刻不含：到这一刻就不再受理。"
            >
              <BusinessDatePicker showTime={{ format: 'HH:mm' }} format={FORMAT} style={{ width: '100%' }} needConfirm={false} />
            </Form.Item>
            <Form.Item
              label="抽签时间"
              extra="建议抽签时间至少为登记截止时间加上截止后静置期、承诺提前量和自动冻结余量，以便按发布时的轮次开抽。"
              name="drawAt"
              dependencies={['closesAt']}
              rules={[
                { required: true, message: '抽签时间不能为空' },
                ({ getFieldValue }) => ({
                  validator(_, v: Dayjs | undefined) {
                    const closes = getFieldValue('closesAt') as Dayjs | undefined;
                    if (!v || !closes || !v.isBefore(closes, 'minute')) return Promise.resolve();
                    return Promise.reject(new Error('抽签时间不能早于登记截止时间'));
                  },
                }),
              ]}
            >
              <BusinessDatePicker showTime={{ format: 'HH:mm' }} format={FORMAT} style={{ width: '100%' }} needConfirm={false} />
            </Form.Item>
          </div>
          <Form.Item
            label="付款窗口（分钟）"
            name="paymentWindowMinutes"
            rules={[{ required: true, message: '付款窗口不能为空' }]}
            extra="1 到 1440 分钟。"
          >
            <InputNumber min={1} max={1440} precision={0} style={{ width: 160 }} />
          </Form.Item>
        </div>

        <div className="fd-card fd-section">
          <h2 className="fd-section-title">款式和名额</h2>
          <p className="fd-muted fd-small">草稿可以先不填款式，发布时至少要一个。同一场里款式名不能重复，最多 20 个。</p>
          <Form.List name="skus">
            {(fields, { add, remove }) => (
              <>
                {fields.map((field, index) => (
                  <div key={field.key} className="fd-sku-row">
                    <Form.Item
                      label={`款式 ${index + 1} 名称`}
                      name={[field.name, 'name']}
                      rules={[
                        { required: true, whitespace: true, message: '款式名不能为空' },
                        { max: 64, message: '款式名最多 64 个字' },
                      ]}
                      className="fd-sku-row-name"
                    >
                      <Input maxLength={64} placeholder="比如 星夜·常规款" />
                    </Form.Item>
                    <Form.Item
                      label="名额"
                      name={[field.name, 'totalQuota']}
                      rules={[{ required: true, message: '名额不能为空' }]}
                      className="fd-sku-row-quota"
                    >
                      <InputNumber min={1} precision={0} style={{ width: '100%' }} />
                    </Form.Item>
                    <Form.Item label={paymentCopy.price} name={[field.name, 'priceYuan']}
                      rules={[{ required: true, message: paymentCopy.priceRequired }, { type: 'number', min: 0, max: 100000 }]}>
                      <InputNumber min={0} max={100000} precision={2} step={0.01} style={{ width: '100%' }} />
                    </Form.Item>
                    <Button
                      className="fd-sku-row-remove"
                      icon={<DeleteOutlined />}
                      aria-label={`删除款式 ${index + 1}`}
                      onClick={() => remove(field.name)}
                    />
                  </div>
                ))}
                <Button
                  type="dashed"
                  block
                  icon={<PlusOutlined />}
                  onClick={() => add({ name: '', totalQuota: 100, priceYuan: 0 })}
                  disabled={locked || fields.length >= 20}
                >
                  加一个款式
                </Button>
              </>
            )}
          </Form.List>
        </div>

        {!locked ? (
          <Space className="fd-form-actions" wrap>
            <Button icon={<SaveOutlined />} size="large" onClick={() => submit(false)} loading={save.isPending && !save.variables.publish}>
              保存草稿
            </Button>
            <Button
              type="primary"
              size="large"
              icon={<RocketOutlined />}
              onClick={() => submit(true)}
              loading={save.isPending && save.variables.publish}
            >
              保存并发布
            </Button>
          </Space>
        ) : null}
      </Form>
    </div>
  );
}
