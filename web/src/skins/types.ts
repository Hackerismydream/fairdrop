import type { ThemeConfig } from 'antd';

/**
 * 一个外壳在前端要提供的全部东西：品牌、文案、主题、装饰图形。
 * 加外壳只要在 src/skins/ 下加一个文件，默认导出一个 Skin，id 和后端的 fairdrop.skin 一样；
 * index.ts 会自动收进来，不用改别处。
 */
export interface Skin {
  /** 和后端 fairdrop.skin 一致，比如 trendy-toy */
  id: string;
  /** 外壳的中文名，比如「潮玩」 */
  label: string;
  brand: {
    name: string;
    /** 首页大标题下的一句话 */
    tagline: string;
    adminName: string;
  };
  copy: SkinCopy;
  theme: {
    /** Ant Design 的 seed / map token。浅色和深色各一份，深色会叠加 darkAlgorithm */
    light: NonNullable<ThemeConfig['token']>;
    dark: NonNullable<ThemeConfig['token']>;
  };
  art: {
    light: SkinArt;
    dark: SkinArt;
    /** 发售封面的商品图；没有就用 mark。先按标题里的 match 找，找不到按发售 id 轮流取 */
    photos?: SkinPhoto[];
    /** 发售封面上的装饰图形，用基本形状描述，颜色取 surface / primary / accent / ink，或者直接写 #rrggbb */
    mark: SkinMark;
  };
}

export interface SkinCopy {
  payment: typeof import('./copy/payment').paymentCopy;
  dropNoun: string;
  skuNoun: string;
  quotaNoun: string;
  listTitle: string;
  listIntro: string;
  emptyTitle: string;
  emptyDescription: string;
  detailRulesTitle: string;
  detailRules: string[];
  registerCta: string;
  registerHint: string;
  realNameTitle: string;
  realNameIntro: string;
  mineTitle: string;
  mineEmpty: string;
}

export interface SkinArt {
  heroGradient: string;
  heroText: string;
  /** 发售封面按 id 轮流取 */
  coverGradients: string[];
  /** 装饰图形四种颜色 */
  markSurface: string;
  markPrimary: string;
  markAccent: string;
  markInk: string;
  /** 页头品牌标的底色 */
  badgeBg: string;
}

/** 白底商品图，放在 web/public 下，正片叠底盖在封面渐变上 */
export interface SkinPhoto {
  src: string;
  match?: string;
}

/** 描边：颜色、线宽，可选虚线（stroke-dasharray）。线端一律圆头 */
export interface SkinMarkStroke {
  stroke?: SkinMarkFill;
  strokeWidth?: number;
  dash?: string;
}

export type SkinMarkShape =
  | ({ kind: 'circle'; cx: number; cy: number; r: number; fill: SkinMarkPaint } & SkinMarkStroke)
  | ({ kind: 'ellipse'; cx: number; cy: number; rx: number; ry: number; fill: SkinMarkPaint } & SkinMarkStroke)
  | ({ kind: 'rect'; x: number; y: number; width: number; height: number; rx?: number; fill: SkinMarkPaint } & SkinMarkStroke)
  | ({ kind: 'path'; d: string; fill: SkinMarkPaint } & SkinMarkStroke);

/** 取外壳 art 里的四种颜色；不跟主题走的点缀（比如扭蛋机里那颗蓝球）可以直接写 #rrggbb */
export type SkinMarkFill = 'surface' | 'primary' | 'accent' | 'ink' | `#${string}`;
export type SkinMarkPaint = SkinMarkFill | 'none';

export interface SkinMark {
  viewBox: string;
  /** 整组图形的 transform，比如微微倾斜 */
  transform?: string;
  shapes: SkinMarkShape[];
}
