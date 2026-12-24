import { paymentCopy } from './copy/payment';
import type { Skin } from './types';

/**
 * 潮玩外壳：暖白纸色底、墨色字、玫红做主色；装饰图形是吉祥物（一台带笑脸的扭蛋机，见 assets/mascot/）。
 * 文案、主题、图形都在这一个文件里；加外壳照这个文件再写一份。
 */
const trendyToy: Skin = {
  id: 'trendy-toy',
  label: '潮玩',
  brand: {
    name: 'FairDrop 潮玩',
    tagline: '先登记，截止后统一抽签，不比谁交得早。',
    adminName: 'FairDrop 管理后台',
  },
  copy: {
    payment: paymentCopy,
    dropNoun: '发售',
    skuNoun: '款式',
    quotaNoun: '名额',
    listTitle: '潮玩限量发售',
    listIntro: '登记免费。每人每场只能登记一次，提交后不能更换款式。',
    emptyTitle: '暂时没有发售',
    emptyDescription: '管理员发布新的发售后，会出现在这里。',
    detailRulesTitle: '登记须知',
    detailRules: [
      '潮玩发售按实名登记，先在「我的」里完成实名。',
      '每人每场只能登记一次，款式以第一次提交的为准，之后不能更换。',
      '开放和截止都按服务端时间计算，截止时刻一到就停止受理。',
      '在「我的登记」查看登记状态。名单冻结后可查看匿名编号，公布后可按编号核对结果。',
    ],
    registerCta: '提交登记',
    registerHint: '提交后不能更换款式，请先确认。',
    realNameTitle: '实名认证',
    realNameIntro: '潮玩发售按实名登记。一个证件只能绑定一个账号，一个账号只能实名一次。',
    mineTitle: '我的登记',
    mineEmpty: '还没有写进名单的登记。',
  },
  theme: {
    light: {
      colorPrimary: '#be123c',
      colorInfo: '#be123c',
      colorLink: '#be123c',
      colorSuccess: '#15803d',
      colorWarning: '#c2410c',
      colorError: '#dc2626',
      colorBgLayout: '#faf6f2',
      colorBgContainer: '#ffffff',
      colorBorderSecondary: '#efe6e1',
      colorTextBase: '#2a2925',
      borderRadius: 10,
      borderRadiusLG: 16,
      borderRadiusSM: 6,
      fontSize: 15,
      controlHeight: 40,
      wireframe: false,
    },
    dark: {
      colorPrimary: '#fb7185',
      colorInfo: '#fb7185',
      colorLink: '#fda4af',
      colorSuccess: '#4ade80',
      colorWarning: '#fb923c',
      colorError: '#f87171',
      colorBgLayout: '#161314',
      colorBgContainer: '#1f1a1b',
      colorBgElevated: '#2a2324',
      colorBorderSecondary: '#352c2e',
      colorTextBase: '#f4ecea',
      borderRadius: 10,
      borderRadiusLG: 16,
      borderRadiusSM: 6,
      fontSize: 15,
      controlHeight: 40,
      wireframe: false,
    },
  },
  art: {
    light: {
      heroGradient: 'radial-gradient(120% 160% at 100% 0%, #6b1630 0%, #2a2925 58%)',
      heroText: '#fff7f5',
      coverGradients: [
        'linear-gradient(160deg, #fde8ec 0%, #fbd5dc 100%)',
        'linear-gradient(160deg, #fdf1df 0%, #f9e2c4 100%)',
        'linear-gradient(160deg, #e7f2ea 0%, #d3e8da 100%)',
        'linear-gradient(160deg, #e8eef8 0%, #d6e0f1 100%)',
      ],
      markSurface: '#dcebf1',
      markPrimary: '#e2516f',
      markAccent: '#9f1239',
      markInk: '#2a2925',
      badgeBg: '#fde8ec',
    },
    dark: {
      heroGradient: 'radial-gradient(120% 160% at 100% 0%, #5a1428 0%, #221d1e 60%)',
      heroText: '#fff1f2',
      coverGradients: [
        'linear-gradient(160deg, #3a2027 0%, #2c1a1f 100%)',
        'linear-gradient(160deg, #3a2e20 0%, #2c231a 100%)',
        'linear-gradient(160deg, #1f3227 0%, #1a271f 100%)',
        'linear-gradient(160deg, #222b3a 0%, #1b222e 100%)',
      ],
      markSurface: '#dcebf1',
      markPrimary: '#e2516f',
      markAccent: '#9f1239',
      markInk: '#1a1415',
      badgeBg: '#3a2027',
    },
    mark: {
      // 和 assets/mascot/mascot.svg 同一套路径，去掉渐变和投影。玻璃罩取 surface、机身取 primary、玫红球取 accent，
      // 蓝球、金色胶囊和高光不跟主题走，直接写颜色
      viewBox: '0 -14 246 246',
      shapes: [
        // 顶钮
        { kind: 'rect', x: 110, y: 9, width: 40, height: 24, rx: 7, fill: 'primary', stroke: 'ink', strokeWidth: 6 },
        // 玻璃罩：圆顶直边，和机身一样宽
        { kind: 'path', d: 'M52,104 V62 A38,38 0 0 1 90,24 H170 A38,38 0 0 1 208,62 V104 Z', fill: 'surface' },
        // 罩子里的球：下排五颗、中间是蓝的，上排四颗
        { kind: 'circle', cx: 85, cy: 63, r: 13.5, fill: 'accent' },
        { kind: 'circle', cx: 115, cy: 63, r: 13.5, fill: 'accent' },
        { kind: 'circle', cx: 145, cy: 63, r: 13.5, fill: 'accent' },
        { kind: 'circle', cx: 175, cy: 63, r: 13.5, fill: 'accent' },
        { kind: 'circle', cx: 70, cy: 86, r: 13.5, fill: 'accent' },
        { kind: 'circle', cx: 100, cy: 86, r: 13.5, fill: 'accent' },
        { kind: 'circle', cx: 130, cy: 86, r: 13.5, fill: '#2b7de9' },
        { kind: 'circle', cx: 160, cy: 86, r: 13.5, fill: 'accent' },
        { kind: 'circle', cx: 190, cy: 86, r: 13.5, fill: 'accent' },
        { kind: 'circle', cx: 80, cy: 58, r: 3, fill: '#ffffff' },
        { kind: 'circle', cx: 110, cy: 58, r: 3, fill: '#ffffff' },
        { kind: 'circle', cx: 140, cy: 58, r: 3, fill: '#ffffff' },
        { kind: 'circle', cx: 170, cy: 58, r: 3, fill: '#ffffff' },
        { kind: 'circle', cx: 65, cy: 81, r: 3, fill: '#ffffff' },
        { kind: 'circle', cx: 95, cy: 81, r: 3, fill: '#ffffff' },
        { kind: 'circle', cx: 125, cy: 81, r: 3, fill: '#ffffff' },
        { kind: 'circle', cx: 155, cy: 81, r: 3, fill: '#ffffff' },
        { kind: 'circle', cx: 185, cy: 81, r: 3, fill: '#ffffff' },
        { kind: 'path', d: 'M63,52 V60 M63,46 A26,26 0 0 1 84,35', fill: 'none', stroke: '#ffffff', strokeWidth: 6 },
        // 机身、分隔条、外轮廓
        { kind: 'path', d: 'M52,110 H208 V166 A14,14 0 0 1 194,180 H66 A14,14 0 0 1 52,166 Z', fill: 'primary' },
        { kind: 'rect', x: 52, y: 100, width: 156, height: 12, fill: 'ink' },
        {
          kind: 'path',
          d: 'M52,166 V62 A38,38 0 0 1 90,24 H170 A38,38 0 0 1 208,62 V166 A14,14 0 0 1 194,180 H66 A14,14 0 0 1 52,166 Z',
          fill: 'none',
          stroke: 'ink',
          strokeWidth: 6,
        },
        // 脸
        { kind: 'ellipse', cx: 102, cy: 138, rx: 7, ry: 10, fill: 'ink' },
        { kind: 'ellipse', cx: 158, cy: 138, rx: 7, ry: 10, fill: 'ink' },
        { kind: 'circle', cx: 104.5, cy: 134, r: 2.8, fill: '#ffffff' },
        { kind: 'circle', cx: 160.5, cy: 134, r: 2.8, fill: '#ffffff' },
        { kind: 'path', d: 'M121,158 Q130,166 139,158', fill: 'none', stroke: 'ink', strokeWidth: 4.5 },
        // 左下角出货口露出一颗金色胶囊
        { kind: 'rect', x: 38, y: 150, width: 40, height: 32, rx: 8, fill: 'ink' },
        { kind: 'circle', cx: 56, cy: 168, r: 10.5, fill: '#f5be3c' },
        { kind: 'path', d: 'M45.5,168 H66.5', fill: 'none', stroke: '#c98f12', strokeWidth: 2 },
        { kind: 'circle', cx: 52, cy: 163, r: 2.6, fill: '#ffffff' },
      ],
    },
  },
};

export default trendyToy;
