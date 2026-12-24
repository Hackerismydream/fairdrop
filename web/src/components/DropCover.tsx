import type { ReactNode } from 'react';
import { useSkin } from '../theme/SkinContext';
import { SkinMark } from './SkinMark';

/** 发售封面：外壳带了商品图就放商品图，没有就用装饰图形；渐变按 id 轮换。商品图是示意，对读屏隐藏。 */
export function DropCover({ dropId, title = '', height = 148, children }: { dropId: number; title?: string; height?: number; children?: ReactNode }) {
  const { skin, art } = useSkin();
  const photos = skin.art.photos ?? [];
  const photo = photos.find((p) => p.match && title.includes(p.match)) ?? photos[dropId % photos.length];
  // 商品图是白底，正片叠底要浅色的底，深色模式也用浅色那组渐变
  const { coverGradients, heroGradient } = photo ? skin.art.light : art;
  const gradient = coverGradients[dropId % coverGradients.length] ?? heroGradient;
  return (
    <div className={photo ? 'fd-cover has-photo' : 'fd-cover'} style={{ background: gradient, height }}>
      {photo ? (
        <img className="fd-cover-photo" src={photo.src} alt="" />
      ) : (
        <SkinMark className="fd-cover-mark" mark={skin.art.mark} art={art} size={Math.round(height * 0.72)} />
      )}
      <span className="fd-cover-no" aria-hidden="true">
        No.{String(dropId).padStart(3, '0')}
      </span>
      <div className="fd-cover-overlay">{children}</div>
    </div>
  );
}
