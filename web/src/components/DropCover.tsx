import type { ReactNode } from 'react';
import { useSkin } from '../theme/SkinContext';
import { SkinMark } from './SkinMark';

/** 发售封面：没有商品图，用外壳的渐变和装饰图形，按 id 轮换配色。 */
export function DropCover({ dropId, height = 148, children }: { dropId: number; height?: number; children?: ReactNode }) {
  const { skin, art } = useSkin();
  const gradient = art.coverGradients[dropId % art.coverGradients.length] ?? art.heroGradient;
  return (
    <div className="fd-cover" style={{ background: gradient, height }}>
      <SkinMark className="fd-cover-mark" mark={skin.art.mark} art={art} size={Math.round(height * 0.72)} />
      <span className="fd-cover-no" aria-hidden="true">
        No.{String(dropId).padStart(3, '0')}
      </span>
      <div className="fd-cover-overlay">{children}</div>
    </div>
  );
}
