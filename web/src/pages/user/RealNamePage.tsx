import { useNavigate, useSearchParams } from 'react-router';
import { Alert, App, Button, Form, Input, Result, Spin } from 'antd';
import { SafetyCertificateOutlined } from '@ant-design/icons';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { ApiError, fieldMessage } from '../../api/client';
import { bindRealName, queryKeys } from '../../api/endpoints';
import type { Me } from '../../api/types';
import { useSession } from '../../auth/useSession';
import { ErrorState } from '../../components/PageStates';
import { useSkin } from '../../theme/SkinContext';
import { useDocumentTitle } from '../../lib/useDocumentTitle';
import { safeRedirect } from '../../lib/redirect';

interface Values {
  realName: string;
  idNumber: string;
}

const ID_FORMAT = /^\d{17}[\dXx]$/;

/** 实名绑定。演示环境只检查证件号格式和校验位；证件号明文不落库，只存 HMAC。 */
export function RealNamePage() {
  const { skin } = useSkin();
  useDocumentTitle(skin.copy.realNameTitle);
  const session = useSession();
  const [form] = Form.useForm<Values>();
  const navigate = useNavigate();
  const [params] = useSearchParams();
  const redirect = params.get('redirect');
  const queryClient = useQueryClient();
  const { message } = App.useApp();

  const meKey = queryKeys.currentMe();
  const mutation = useMutation({
    mutationFn: (v: Values) => bindRealName(v.realName.trim(), v.idNumber.trim()),
    onSuccess: (me) => {
      if (queryClient.getQueryData<Me>(queryKeys.currentMe())?.id !== me.id) return;
      queryClient.setQueryData(meKey, me);
      void queryClient.invalidateQueries({ queryKey: ['eligibility'] });
      form.resetFields();
      void message.success('实名完成');
      if (redirect) {
        void navigate(safeRedirect(redirect), { replace: true });
      }
    },
    onError: (error) => {
      if (error instanceof ApiError && error.code === 'ID_NUMBER_INVALID') {
        form.setFields([{ name: 'idNumber', errors: [error.message] }]);
      } else if (error instanceof ApiError && error.code === 'ID_NUMBER_ALREADY_BOUND') {
        form.setFields([{ name: 'idNumber', errors: [error.message] }]);
      } else if (fieldMessage(error, 'idNumber') || fieldMessage(error, 'realName')) {
        form.setFields([
          { name: 'idNumber', errors: fieldMessage(error, 'idNumber') ? [fieldMessage(error, 'idNumber') ?? ''] : [] },
          { name: 'realName', errors: fieldMessage(error, 'realName') ? [fieldMessage(error, 'realName') ?? ''] : [] },
        ]);
      } else if (error instanceof ApiError && error.code === 'REAL_NAME_ALREADY_VERIFIED') {
        void queryClient.invalidateQueries({ queryKey: queryKeys.me });
        void message.info(error.message);
      } else {
        void message.error(error.message);
      }
    },
  });

  if (session.meLoading) {
    return (
      <div className="fd-center">
        <Spin />
      </div>
    );
  }

  if (session.meError) {
    // 取用户信息失败（比如 503）：不知道实没实名，不显示绑定表单
    return (
      <div className="fd-page fd-auth">
        <div className="fd-card fd-auth-card">
          <ErrorState title="服务繁忙，稍后再试" error={session.meError} onRetry={session.retryMe} />
        </div>
      </div>
    );
  }

  if (session.me?.realNameVerified) {
    return (
      <div className="fd-page fd-auth">
        <div className="fd-card fd-auth-card">
          <Result
            status="success"
            title="已完成实名"
            subTitle="一个账号只能实名一次，不能更换。"
            extra={[
              <Button type="primary" key="back" onClick={() => void navigate(safeRedirect(redirect ?? '/'))}>
                {redirect ? '回到刚才的页面' : '去看发售'}
              </Button>,
            ]}
          />
        </div>
      </div>
    );
  }

  return (
    <div className="fd-page fd-auth">
      <div className="fd-card fd-auth-card">
        <div className="fd-auth-head">
          <SafetyCertificateOutlined className="fd-auth-icon" aria-hidden="true" />
          <h1>{skin.copy.realNameTitle}</h1>
          <p className="fd-muted">{skin.copy.realNameIntro}</p>
        </div>
        <Alert
          className="fd-gap"
          type="info"
          showIcon
          title="证件信息用途"
          description="只检查证件号的格式和校验位，没有接实名核验服务。证件号不会明文保存，服务端只存它的 HMAC；姓名不保存。"
        />
        <Form<Values>
          form={form}
          layout="vertical"
          requiredMark={false}
          onFinish={(v) => mutation.mutate(v)}
          disabled={mutation.isPending}
          autoComplete="off"
        >
          <Form.Item
            label="姓名"
            name="realName"
            rules={[
              { required: true, whitespace: true, message: '请输入姓名' },
              { max: 32, message: '姓名太长' },
            ]}
          >
            <Input maxLength={32} placeholder="和证件上一致" autoComplete="off" />
          </Form.Item>
          <Form.Item
            label="居民身份证号"
            name="idNumber"
            extra="18 位，最后一位可以是 X。"
            rules={[
              { required: true, message: '请输入证件号' },
              { pattern: ID_FORMAT, message: '证件号是 18 位，最后一位可以是 X' },
            ]}
          >
            <Input.Password maxLength={18} placeholder="18 位证件号" autoComplete="off" visibilityToggle />
          </Form.Item>
          <Button type="primary" htmlType="submit" size="large" block loading={mutation.isPending}>
            提交实名
          </Button>
        </Form>
      </div>
    </div>
  );
}
