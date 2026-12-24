import { DownloadOutlined } from '@ant-design/icons';
import { Alert, Descriptions, Space, Tag, Timeline } from 'antd';
import type { DescriptionsProps } from 'antd';
import { Link } from 'react-router';
import { SkuPrice } from '../../payment/interfaces/SkuPrice';
import { isCalibrated, useServerNow } from '../../lib/serverClock';
import { formatBusinessTime, formatCountdown, toBusinessTimeString } from '../../lib/time';
import { beaconTime, statusLabels, verificationCommand, type Draw } from '../domain/draw';

function time(value: number | string) {
  return formatBusinessTime(toBusinessTimeString(typeof value === 'number' ? value : Date.parse(value)), true);
}

export function DrawTimeline({ draw }: { draw: Draw }) {
  const events = [
    ['名单冻结', draw.commitment?.frozenAt], ['名单承诺', draw.commitment?.committedAt],
    ['取得随机数', draw.seededAt], ['生成排名', draw.drawnAt], ['公布结果', draw.publishedAt],
    ['取消发售', draw.cancellation?.cancelledAt],
  ] as const;
  const items = events.flatMap(([label, at]) => at ? [{ content: `${label} · ${time(at)}` }] : []);
  return <section className="fd-card fd-section">
    <h2 className="fd-section-title">状态时间线</h2>
    {items.length ? <Timeline items={items} /> : <p className="fd-muted">名单尚未冻结。</p>}
  </section>;
}

export function FreezeDeadline({ draw }: { draw: Draw }) {
  const now = useServerNow();
  return <div>
    <strong>{time(draw.freezeAt)}</strong>{isCalibrated() && <> · 距截止 {formatCountdown(Date.parse(draw.freezeAt) - now)}</>}
    <div className="fd-small fd-muted">按时冻结的截止时间，到时还没准备好会顺延轮次。</div>
  </div>;
}

export function WaitingForBeacon({ draw, admin = false }: { draw: Draw; admin?: boolean }) {
  const now = useServerNow();
  if (!draw.waitingForRandomness && draw.status !== 'FROZEN') return null;
  const at = beaconTime(draw);
  return <Alert type="info" showIcon title={`等第 ${draw.commitment?.beaconRound ?? draw.config.beacon.round} 轮随机数，预计 ${time(at)} 产生`}
    description={admin && isCalibrated() && now > at + 30_000
      ? draw.config.beacon.chain.source === 'drand'
        ? '还没取到，检查服务到 drand 的网络；dev 断网时会一直停在这里。'
        : '还没取到，请检查固定信标配置和抽签任务。'
      : undefined} />;
}

export function DrawSummary({ draw, detailLink = false }: { draw: Draw; detailLink?: boolean }) {
  const { commitment, config, status } = draw;
  const round = commitment?.beaconRound ?? config.beacon.round;
  const at = beaconTime(draw);
  const base = `/api/drops/${config.dropId}/draw`;
  const files = ['draw.json'];
  if (commitment) files.push('entries.csv', 'exclusions.csv');
  if (status === 'PUBLISHED') files.push('results.csv');
  const command = verificationCommand(draw, window.location.origin);
  const items: DescriptionsProps['items'] = [
    { key: 'beacon', label: '随机数来源', children: config.beacon.chain.source === 'fixed' ? '本地固定信标，只用于测试和演示' : 'drand' },
    { key: 'round', label: '随机数轮次', children: `第 ${round} 轮 · ${time(at)} 产生` },
    { key: 'config', label: '配置哈希', children: <code>{draw.configHash}</code> },
  ];
  if (!commitment && status === 'PENDING') items.push({ key: 'deadline', label: '冻结截止', children: <FreezeDeadline draw={draw} /> });
  if (commitment) items.push(
    { key: 'late', label: '承诺时效', children: commitment.lateCommit
      ? `原定第 ${commitment.originalRound} 轮，顺延到第 ${round} 轮` : '按时承诺' },
    { key: 'freeze', label: '名单冻结', children: time(commitment.frozenAt) },
    { key: 'commit', label: '名单承诺', children: time(commitment.committedAt) },
    { key: 'entries', label: `入围 ${commitment.entryCount} 人 · 名单哈希`, children: <code>{commitment.listHash}</code> },
    { key: 'excluded', label: `剔除 ${commitment.excludedCount} 人 · 名单哈希`, children: <code>{commitment.exclusionHash}</code> },
  );
  if (draw.randomness) items.push({ key: 'randomness', label: '随机数', children: <code>{draw.randomness}</code> });
  if (draw.winnersByBucket) items.push({ key: 'winners', label: '各款中签人数', children:
    <ul className="fd-winners">{config.skus.map(sku => <li key={sku.id}>{sku.name} · {draw.winnersByBucket?.[`sku:${sku.id}`]} 人{sku.priceCents != null && <> · <SkuPrice cents={sku.priceCents} /></>}</li>)}</ul> });
  return <section className="fd-card fd-section fd-draw" aria-label="抽签公示">
    <div className="fd-page-head">
      <h2 className="fd-section-title">抽签公示 <Tag>{statusLabels[status]}</Tag></h2>
      {detailLink && <Link to={`/drops/${config.dropId}/draw`}>查看完整公示</Link>}
    </div>
    {draw.cancellation && <Alert type="warning" showIcon title={`取消原因 · ${draw.cancellation.reason}`}
      description={`${time(draw.cancellation.cancelledAt)} 取消。取消记录上的时间比第 ${round} 轮随机数产生时间早 ${(at - Date.parse(draw.cancellation.cancelledAt)) / 1000} 秒。`} />}
    <WaitingForBeacon draw={draw} />
    <Descriptions size="small" column={1} items={items} />
    <Space wrap aria-label="公示文件">{files.map(file =>
      <a key={file} download={file} href={file === 'draw.json' ? base : base + '/' + file}>
        <DownloadOutlined aria-hidden /> {file}
      </a>)}</Space>
    {command && <div>
      <h3>{status === 'PUBLISHED' ? '复算抽签结果' : status === 'CANCELLED' ? '核对取消记录' : '核对公告'}</h3>
      <pre className="fd-draw-command">{command}</pre>
      <p className="fd-small fd-muted">运行 <code>{'git clone <仓库地址>'}</code> 获取仓库。脚本位于 <code>tools/draw-verify/</code>。</p>
    </div>}
  </section>;
}
