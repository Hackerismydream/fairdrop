import type { SkinArt, SkinMark as Mark, SkinMarkPaint, SkinMarkShape } from '../skins/types';

/** 外壳的装饰图形（潮玩是吉祥物：一台带笑脸的扭蛋机）。纯装饰，对读屏隐藏。 */
export function SkinMark({ mark, art, size = 64, className }: { mark: Mark; art: SkinArt; size?: number; className?: string }) {
  const color = (paint: SkinMarkPaint | undefined) =>
    paint === undefined || paint === 'none'
      ? 'none'
      : paint === 'surface'
        ? art.markSurface
        : paint === 'primary'
          ? art.markPrimary
          : paint === 'accent'
            ? art.markAccent
            : paint === 'ink'
              ? art.markInk
              : paint;
  const paint = (s: SkinMarkShape) => ({
    fill: color(s.fill),
    stroke: color(s.stroke),
    strokeWidth: s.strokeWidth,
    strokeDasharray: s.dash,
    strokeLinecap: 'round' as const,
    strokeLinejoin: 'round' as const,
  });
  return (
    <svg className={className} viewBox={mark.viewBox} width={size} height={size} aria-hidden="true" focusable="false">
      <g transform={mark.transform}>
        {mark.shapes.map((s, i) => {
          switch (s.kind) {
            case 'circle':
              return <circle key={i} cx={s.cx} cy={s.cy} r={s.r} {...paint(s)} />;
            case 'ellipse':
              return <ellipse key={i} cx={s.cx} cy={s.cy} rx={s.rx} ry={s.ry} {...paint(s)} />;
            case 'rect':
              return <rect key={i} x={s.x} y={s.y} width={s.width} height={s.height} rx={s.rx} {...paint(s)} />;
            case 'path':
              return <path key={i} d={s.d} {...paint(s)} />;
          }
        })}
      </g>
    </svg>
  );
}
