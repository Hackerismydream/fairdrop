import { useEffect, useState } from 'react';
import { useNavigate, useSearchParams } from 'react-router';
import { Alert, App, Button, Form, Input, Space, Tag } from 'antd';
import { LockOutlined, MobileOutlined } from '@ant-design/icons';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { ApiError, fieldMessage, retryLaterSeconds } from '../../api/client';
import { login, queryKeys, sendCode } from '../../api/endpoints';
import { clearPrivateQueries } from '../../auth/useSession';
import { setToken } from '../../api/session';
import type { SendCodeResponse } from '../../api/types';
import { BrandMark } from '../../components/BrandMark';
import { useDocumentTitle } from '../../lib/useDocumentTitle';
import { safeRedirect } from '../../lib/redirect';

const PHONE = /^1[3-9]\d{9}$/;

// The full local Compose demo also serves a compiled bundle.
const demoLogin = import.meta.env.DEV || import.meta.env.VITE_FAIRDROP_DEMO_LOGIN === 'true';

interface Values {
  phone: string;
  code: string;
}

/** 倒计时：每秒减一，到 0 停。 */
function useCooldown() {
  const [left, setLeft] = useState(0);
  useEffect(() => {
    if (left <= 0) return;
    const t = window.setTimeout(() => setLeft((s) => s - 1), 1000);
    return () => window.clearTimeout(t);
  }, [left]);
  return [left, setLeft] as const;
}

/** 手机号 + 验证码登录。dev 环境的验证码直接显示在页面上，并标明只在开发环境有。 */
export function LoginPage() {
  useDocumentTitle('登录');
  const [form] = Form.useForm<Values>();
  const navigate = useNavigate();
  const [params] = useSearchParams();
  const redirect = safeRedirect(params.get('redirect'));
  const queryClient = useQueryClient();
  const { message } = App.useApp();
  const [cooldown, setCooldown] = useCooldown();
  const [dev, setDev] = useState<SendCodeResponse | null>(null);
  const expired = params.get('expired') === '1';

  const codeMutation = useMutation({
    mutationFn: (phone: string) => sendCode(phone),
    onSuccess: (res) => {
      setCooldown(res.cooldownSeconds);
      setDev(demoLogin && res.devCode ? res : null);
      form.setFields([{ name: 'phone', errors: [] }]);
      void message.success(demoLogin && res.devCode ? '验证码已生成' : '验证码已发送');
    },
    onError: (error) => {
      if (error instanceof ApiError && error.status === 429) {
        setCooldown(error.retryAfterSeconds ?? 60);
      }
      form.setFields([{ name: 'phone', errors: [fieldMessage(error, 'phone') ?? error.message] }]);
    },
  });

  const loginMutation = useMutation({
    mutationFn: (v: Values) => login(v.phone, v.code),
    onSuccess: (res) => {
      clearPrivateQueries(queryClient);
      setToken(res.token);
      queryClient.setQueryData(queryKeys.currentMe(), res.user);
      void navigate(redirect === '/login' ? '/' : redirect, { replace: true });
    },
    onError: (error) => {
      const field = error instanceof ApiError && error.code?.startsWith('CODE_') ? 'code' : undefined;
      if (retryLaterSeconds(error) !== undefined) {
        // 503：提示写在登录按钮上面（loginBusy），这里不再弹
        return;
      }
      if (field || fieldMessage(error, 'code')) {
        form.setFields([{ name: 'code', errors: [fieldMessage(error, 'code') ?? error.message] }]);
      } else if (fieldMessage(error, 'phone')) {
        form.setFields([{ name: 'phone', errors: [fieldMessage(error, 'phone') ?? ''] }]);
      } else {
        void message.error(error.message);
      }
    },
  });

  // 登录回 503 不自动重试：发 token 时超时，验证码多半已经核对过、删掉了，自动重试多半拿到「验证码已失效」，
  // 让人以为自己输错了。提示用户自己再点，按钮保持可点
  const loginBusy = loginMutation.isError && retryLaterSeconds(loginMutation.error) !== undefined;

  const requestCode = async () => {
    try {
      const { phone } = await form.validateFields(['phone']);
      codeMutation.mutate(phone);
    } catch {
      // 校验没过，错误已经显示在输入框下面
    }
  };

  return (
    <div className="fd-page fd-auth">
      <div className="fd-card fd-auth-card">
        <div className="fd-auth-head">
          <BrandMark />
          <h1>登录</h1>
          <p className="fd-muted">没注册过的手机号，登录时自动注册。</p>
        </div>
        {expired ? <Alert type="warning" showIcon title="登录已失效，请重新登录" className="fd-gap" /> : null}
        <Form<Values>
          form={form}
          layout="vertical"
          requiredMark={false}
          onFinish={(v) => loginMutation.mutate(v)}
          disabled={loginMutation.isPending}
        >
          <Form.Item
            label="手机号"
            name="phone"
            rules={[
              { required: true, message: '请输入手机号' },
              { pattern: PHONE, message: '手机号格式不正确' },
            ]}
          >
            <Input
              prefix={<MobileOutlined aria-hidden="true" />}
              inputMode="numeric"
              autoComplete="tel"
              maxLength={11}
              placeholder="11 位手机号"
            />
          </Form.Item>
          <Form.Item label="验证码" required>
            <Space.Compact block>
              <Form.Item
                name="code"
                noStyle
                rules={[
                  { required: true, message: '请输入验证码' },
                  { pattern: /^\d{6}$/, message: '验证码是 6 位数字' },
                ]}
              >
                <Input
                  prefix={<LockOutlined aria-hidden="true" />}
                  inputMode="numeric"
                  autoComplete="one-time-code"
                  maxLength={6}
                  placeholder="6 位数字"
                  aria-label="验证码"
                />
              </Form.Item>
              <Button
                onClick={() => void requestCode()}
                loading={codeMutation.isPending}
                disabled={cooldown > 0}
                className="fd-code-btn"
              >
                {cooldown > 0 ? `${cooldown} 秒后可重发` : dev || codeMutation.isSuccess ? '重新获取' : '获取验证码'}
              </Button>
            </Space.Compact>
          </Form.Item>
          {demoLogin && dev?.devCode ? (
            <Alert
              className="fd-dev-code"
              type="info"
              showIcon={false}
              title={
                <span className="fd-dev-code-title">
                  <Tag color="orange" variant="solid">
                    仅开发环境
                  </Tag>
                  验证码 <strong className="fd-code">{dev.devCode}</strong>
                </span>
              }
              description={
                <div>
                  <p className="fd-small">{dev.devNotice ?? '只有 dev 环境会把验证码放在响应里，其他环境走短信。'}</p>
                  <Button size="small" onClick={() => form.setFieldValue('code', dev.devCode)}>
                    填入验证码
                  </Button>
                </div>
              }
            />
          ) : null}
          {loginBusy ? (
            <Alert
              className="fd-gap"
              type="warning"
              showIcon
              title="服务繁忙，请稍后再点登录；提示验证码失效的话，再重新获取验证码"
            />
          ) : null}
          <Button type="primary" htmlType="submit" size="large" block loading={loginMutation.isPending}>
            登录
          </Button>
        </Form>
        <p className="fd-muted fd-small fd-auth-foot">
          {demoLogin && '演示账号：管理员是 dev 种子数据里的 13800000000；普通用户可以用任意 170 开头的号码。'}验证码 5 分钟内有效，同一号码 60 秒内只能获取一次。
        </p>
      </div>
    </div>
  );
}
