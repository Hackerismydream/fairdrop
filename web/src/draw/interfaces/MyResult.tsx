import { useQuery } from '@tanstack/react-query';
import { ErrorState } from '../../components/PageStates';
import { reasonLabels, type DrawConfig, type DrawResult, type DrawStatus, type MyDraw } from '../domain/draw';
import { DrawOrder } from '../../payment/interfaces/DrawOrder';
import { SkuPrice } from '../../payment/interfaces/SkuPrice';
import { useSkin } from '../../theme/SkinContext';
import { mine } from '../queries';

export function ResultLabel({ result }: { result: DrawResult }) {
  switch (result.outcome) {
    case 'WON': return <>中签</>;
    case 'WAITLIST': return <>候补第 {result.waitlistPosition} 位</>;
    case 'EXCLUDED': return <>未进入抽签名单 · {reasonLabels[result.reasonCode]}</>;
    case 'LOST': return <>候补没有轮到 <small>名额已转先到先得</small></>;
  }
}

export function MyResult({ data, config, recheckWaitlist, skuNoun = '款式' }: {
  data: MyDraw; config: DrawConfig; recheckWaitlist?: () => void; skuNoun?: string;
}) {
  if (data.entry === 'NOT_FROZEN') return null;
  const price = config.skus.find(sku => sku.id === data.skuId)?.priceCents;
  return <section className="fd-card fd-section" aria-label="我的结果">
    <h2 className="fd-section-title">我的结果</h2>
    <strong>{data.drawResult ? <ResultLabel result={data.drawResult} /> :
      data.entry === 'NOT_ENTERED' ? '你没有参加这场抽签' : '已进入抽签名单，等待公布'}</strong>
    {data.skuName && <p>{data.skuName} · 名额 {data.quota}{price != null && <> · <SkuPrice cents={price} /></>}
      {data.drawResult && 'bucketRank' in data.drawResult && <> · {skuNoun}内第 {data.drawResult.bucketRank} 名</>}</p>}
    {data.entryRef && <p>你的编号 <code>{data.entryRef}</code>。{data.entry === 'EXCLUDED'
      ? '在 exclusions.csv 里找你的编号，可以自己核对。' : '公布后在 results.csv 里找你的编号，可以自己核对。'}</p>}
    {data.drawStatus === 'PUBLISHED' && data.drawResult &&
      <DrawOrder dropId={config.dropId} schemaVersion={config.schemaVersion} outcome={data.drawResult.outcome} recheckWaitlist={recheckWaitlist} />}
  </section>;
}

export function PersonalDraw({ config, userId, status }: { config: DrawConfig; userId: number; status: DrawStatus }) {
  const { skin } = useSkin();
  const id = config.dropId;
  const query = useQuery({
    queryKey: ['my-registration', 'draw', id, userId, status],
    queryFn: ({ signal }) => mine(id, signal),
  });
  if (query.isError) return <ErrorState error={query.error} onRetry={() => void query.refetch()} />;
  return query.data && <MyResult data={query.data} skuNoun={skin.copy.skuNoun} config={config} recheckWaitlist={query.refetch} />;
}
