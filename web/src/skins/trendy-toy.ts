import { paymentCopy } from './copy/payment';
import type { Skin } from './types';

/**
 * 潮玩外壳：配色是糖果紫 + 樱桃粉，圆角偏大，装饰图形是一只简笔小熊。
 * 文案、主题、图形都在这一个文件里；以后的演唱会、校园外壳照这个文件再写一份。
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
      colorPrimary: '#6d4aff',
      colorInfo: '#6d4aff',
      colorLink: '#5b39f0',
      colorSuccess: '#11a36a',
      colorWarning: '#e8890c',
      colorError: '#e5484d',
      colorBgLayout: '#f6f4fb',
      colorTextBase: '#1d1830',
      borderRadius: 12,
      borderRadiusLG: 18,
      borderRadiusSM: 8,
      fontSize: 15,
      controlHeight: 40,
      wireframe: false,
    },
    dark: {
      colorPrimary: '#8f78ff',
      colorInfo: '#8f78ff',
      colorLink: '#a593ff',
      colorSuccess: '#2bc48a',
      colorWarning: '#f0a03c',
      colorError: '#f26b70',
      colorBgLayout: '#110e1a',
      colorBgContainer: '#1a1626',
      colorBgElevated: '#221d31',
      colorBorderSecondary: '#2d2742',
      colorTextBase: '#ece9f6',
      borderRadius: 12,
      borderRadiusLG: 18,
      borderRadiusSM: 8,
      fontSize: 15,
      controlHeight: 40,
      wireframe: false,
    },
  },
  art: {
    light: {
      heroGradient: 'linear-gradient(135deg, #6d4aff 0%, #a74dff 48%, #ff5c8a 100%)',
      heroText: '#ffffff',
      coverGradients: [
        'linear-gradient(140deg, #ffd9e8 0%, #e6dcff 100%)',
        'linear-gradient(140deg, #d6f2ff 0%, #e4dcff 100%)',
        'linear-gradient(140deg, #fff0c4 0%, #ffd9e6 100%)',
        'linear-gradient(140deg, #d8f8e7 0%, #d9e5ff 100%)',
      ],
      markSurface: '#ffffff',
      markPrimary: '#6d4aff',
      markAccent: '#ff5c8a',
    },
    dark: {
      heroGradient: 'linear-gradient(135deg, #3a2a8f 0%, #5c2a8c 50%, #8a2d5a 100%)',
      heroText: '#f6f3ff',
      coverGradients: [
        'linear-gradient(140deg, #4a2340 0%, #2e2558 100%)',
        'linear-gradient(140deg, #1e3a4f 0%, #2e2558 100%)',
        'linear-gradient(140deg, #4a3a1f 0%, #4a2340 100%)',
        'linear-gradient(140deg, #1f4436 0%, #23345a 100%)',
      ],
      markSurface: '#f3efff',
      markPrimary: '#5b3fe0',
      markAccent: '#ff6f98',
    },
    mark: {
      viewBox: '0 0 64 64',
      shapes: [
        { kind: 'circle', cx: 20, cy: 19, r: 8, fill: 'surface' },
        { kind: 'circle', cx: 44, cy: 19, r: 8, fill: 'surface' },
        { kind: 'circle', cx: 20, cy: 19, r: 3.5, fill: 'accent' },
        { kind: 'circle', cx: 44, cy: 19, r: 3.5, fill: 'accent' },
        { kind: 'circle', cx: 32, cy: 36, r: 19, fill: 'surface' },
        { kind: 'circle', cx: 25, cy: 33, r: 2.8, fill: 'primary' },
        { kind: 'circle', cx: 39, cy: 33, r: 2.8, fill: 'primary' },
        { kind: 'ellipse', cx: 32, cy: 42, rx: 5, ry: 3.4, fill: 'accent' },
      ],
    },
  },
};

export default trendyToy;
