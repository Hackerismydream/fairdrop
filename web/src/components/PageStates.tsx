import { Button, Card, Empty, Result, Skeleton } from 'antd';
import { ReloadOutlined } from '@ant-design/icons';
import { errorMessage } from '../api/client';

/** 加载中：卡片骨架。 */
export function LoadingCards({ count = 3 }: { count?: number }) {
  return (
    <div className="fd-grid" aria-busy="true" aria-label="加载中">
      {Array.from({ length: count }, (_, i) => (
        <Card key={i} className="fd-card">
          <Skeleton.Node active style={{ width: '100%', height: 120 }} />
          <Skeleton active paragraph={{ rows: 2 }} style={{ marginTop: 16 }} />
        </Card>
      ))}
    </div>
  );
}

/** 出错：说清楚是什么错（服务端的原话），给一个重试。retrying：重试的请求还没回来。 */
export function ErrorState({
  error,
  onRetry,
  retrying = false,
  title = '没加载出来',
}: {
  error: unknown;
  onRetry?: () => void;
  retrying?: boolean;
  title?: string;
}) {
  return (
    <Result
      status="warning"
      title={title}
      subTitle={errorMessage(error)}
      extra={
        onRetry ? (
          <Button icon={<ReloadOutlined />} onClick={onRetry} loading={retrying}>
            重试
          </Button>
        ) : undefined
      }
    />
  );
}

export function EmptyState({ title, description, extra }: { title: string; description?: string; extra?: React.ReactNode }) {
  return (
    <div className="fd-empty">
      <Empty
        image={Empty.PRESENTED_IMAGE_SIMPLE}
        description={
          <span>
            <strong className="fd-empty-title">{title}</strong>
            {description ? <span className="fd-empty-desc">{description}</span> : null}
          </span>
        }
      >
        {extra}
      </Empty>
    </div>
  );
}
