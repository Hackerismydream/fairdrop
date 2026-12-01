import { paymentCopy } from './copy/payment';
import type { Skin } from './types';

/**
 * 潮玩外壳：暖白纸色底、墨色字、吉祥物的玫红做主色；装饰图形是吉祥物（一张带笑脸的签，见 assets/mascot/）。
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
      markSurface: '#fff5f6',
      markPrimary: '#e11d48',
      markAccent: '#fda4af',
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
      markSurface: '#fff5f6',
      markPrimary: '#e11d48',
      markAccent: '#fda4af',
      markInk: '#1a1415',
      badgeBg: '#3a2027',
    },
    mark: {
      // 和 assets/mascot/mascot.svg 同一套路径，去掉渐变和投影，整张票微微左倾
      viewBox: '18 -12 224 224',
      transform: 'rotate(-4 130 100)',
      shapes: [
        {
          kind: 'path',
          d: 'M48,34 H212 A20,20 0 0 1 232,54 V84 A16,16 0 0 0 232,116 V146 A20,20 0 0 1 212,166 H48 A20,20 0 0 1 28,146 V116 A16,16 0 0 0 28,84 V54 A20,20 0 0 1 48,34 Z',
          fill: 'primary',
          stroke: 'ink',
          strokeWidth: 6,
        },
        { kind: 'path', d: 'M180,46 V154', fill: 'none', stroke: 'surface', strokeWidth: 5, dash: '0.1 12' },
        {
          kind: 'path',
          d: 'M199,90 l3,6.2 6.8,1 -4.9,4.8 1.2,6.8 -6.1,-3.2 -6.1,3.2 1.2,-6.8 -4.9,-4.8 6.8,-1 Z',
          fill: 'surface',
        },
        { kind: 'ellipse', cx: 80, cy: 96, rx: 9, ry: 12, fill: 'ink' },
        { kind: 'ellipse', cx: 132, cy: 96, rx: 9, ry: 12, fill: 'ink' },
        { kind: 'circle', cx: 83, cy: 91, r: 3.4, fill: 'surface' },
        { kind: 'circle', cx: 135, cy: 91, r: 3.4, fill: 'surface' },
        { kind: 'ellipse', cx: 64, cy: 117, rx: 11, ry: 6.5, fill: 'accent' },
        { kind: 'ellipse', cx: 148, cy: 117, rx: 11, ry: 6.5, fill: 'accent' },
        { kind: 'path', d: 'M96,114 Q106,126 116,114', fill: 'none', stroke: 'ink', strokeWidth: 4.5 },
      ],
    },
  },
};

export default trendyToy;
