import trendyToy from './trendy-toy';
import type { Skin } from './types';

/**
 * 球鞋外壳：课程里那家球鞋店。每个鞋码是一个 SKU，按鞋码分开抽签。
 * 规则和潮玩一样，只换品牌名、文案和封面上的商品图；主题色、票根样式和品牌标沿用潮玩那份。
 * 商品图是 AI 生成的虚构鞋款，没有品牌，文件在 web/public/sneakers/。
 */
const sneaker: Skin = {
  ...trendyToy,
  id: 'sneaker',
  label: '球鞋',
  brand: {
    ...trendyToy.brand,
    name: 'FairDrop 球鞋',
  },
  copy: {
    ...trendyToy.copy,
    skuNoun: '鞋码',
    listTitle: '球鞋限量发售',
    listIntro: '登记免费。每人每场只能登记一次，提交后不能更换鞋码。',
    detailRules: [
      '球鞋发售按实名登记，先在「我的」里完成实名。',
      '每人每场只能登记一次，鞋码以第一次提交的为准，之后不能更换。',
      '开放和截止都按服务端时间计算，截止时刻一到就停止受理。',
      '在「我的登记」查看登记状态。名单冻结后可查看匿名编号，公布后可按编号核对结果。',
    ],
    registerHint: '提交后不能更换鞋码，请先确认。',
    realNameIntro: '球鞋发售按实名登记。一个证件只能绑定一个账号，一个账号只能实名一次。',
  },
  theme: {
    ...trendyToy.theme,
    // 浅色下自动算出来的成功底色发灰，直接给一组
    light: { ...trendyToy.theme.light, colorSuccessBg: '#eef8f1', colorSuccessBorder: '#a9d8b8' },
  },
  art: {
    ...trendyToy.art,
    photos: [
      { src: '/sneakers/court-green.webp' },
      { src: '/sneakers/court-cream.webp' },
      { src: '/sneakers/runner-grey.webp', match: '跑鞋' },
      { src: '/sneakers/hightop-black.webp' },
    ],
  },
};

export default sneaker;
