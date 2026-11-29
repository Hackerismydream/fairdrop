import type { SkinArt, SkinMark as Mark, SkinMarkFill } from '../skins/types';

/** 外壳的装饰图形（潮玩是一只简笔小熊）。纯装饰，对读屏隐藏。 */
export function SkinMark({ mark, art, size = 64, className }: { mark: Mark; art: SkinArt; size?: number; className?: string }) {
  const color = (fill: SkinMarkFill) =>
    fill === 'surface' ? art.markSurface : fill === 'primary' ? art.markPrimary : art.markAccent;
  return (
    <svg className={className} viewBox={mark.viewBox} width={size} height={size} aria-hidden="true" focusable="false">
      {mark.shapes.map((s, i) => {
        switch (s.kind) {
          case 'circle':
            return <circle key={i} cx={s.cx} cy={s.cy} r={s.r} fill={color(s.fill)} />;
          case 'ellipse':
            return <ellipse key={i} cx={s.cx} cy={s.cy} rx={s.rx} ry={s.ry} fill={color(s.fill)} />;
          case 'rect':
            return <rect key={i} x={s.x} y={s.y} width={s.width} height={s.height} rx={s.rx} fill={color(s.fill)} />;
        }
      })}
    </svg>
  );
}
