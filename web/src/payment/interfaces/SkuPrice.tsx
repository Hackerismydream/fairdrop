import { useSkin } from '../../theme/SkinContext';
import { yuan } from '../domain/order';

export function SkuPrice({ cents }: { cents: number }) {
  const { skin } = useSkin();
  return cents === 0 ? skin.copy.payment.free : yuan(cents);
}
