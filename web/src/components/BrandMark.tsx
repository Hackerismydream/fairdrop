import { useSkin } from '../theme/SkinContext';
import { SkinMark } from './SkinMark';

/** 页头的品牌标：浅底 + 外壳图形 + 品牌名。 */
export function BrandMark({ admin = false }: { admin?: boolean }) {
  const { skin, art } = useSkin();
  return (
    <span className="fd-brand">
      <span className="fd-brand-badge" style={{ background: art.badgeBg }}>
        <SkinMark mark={skin.art.mark} art={art} size={34} />
      </span>
      <span className="fd-brand-name">{admin ? skin.brand.adminName : skin.brand.name}</span>
    </span>
  );
}
