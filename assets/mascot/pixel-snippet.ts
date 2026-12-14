// FairDrop 吉祥物（扭蛋机）：贴进站点 web/lib/pixel.ts 用的格子和色板字母。
// 由 FairDrop 仓库的 scripts/render_mascot.py 生成，不要手改；改形象时改那个脚本，重新运行，再贴一次。
//
// 站点的 feat/book-covers 分支（PR #45）已经照书封加了同一张 fairdrop 格子和 i、F、f 三个字母，
// 那边合进 main 以后不用再贴；以后改形象，照下面的步骤同步。
//
// 1）PAL 里要有这几个字母（站点的 q 已经给 tada 用了，这里不用）：
//      i: '#dcebf1', // FairDrop：玻璃罩子
//      F: '#e2516f', // FairDrop 扭蛋机：机身和顶盖的玫红
//      f: '#9f1239', // FairDrop：罩子里的玫红球
//    K #2a2925、W #ffffff、B #2b7de9、O #f5be3c 用站点已有的，不用改。
//
// 2）GRIDS 里的 fairdrop 换成下面这张。fairdrop-blink 是眨眼帧，站点现在不用，要做动画时再贴。
//
// 3）站点 web/content.config.ts 里 fairdrop 这本书是 motif: 'fairdrop'，⌘K 搜索里的书图标这些小图都读这张格子。
//    书封上那台大的扭蛋机是另画的（站点 lib/cover-px.ts），和这张是同一个角色。
//
// 画的是一台扭蛋机：顶钮、圆顶直边的玻璃罩，玫红球堆在罩子下半、中间夹一颗蓝，
// 一道分隔条下面是一样宽的机身，眼睛、空一行、嘴，左下角出货口露出一颗金色胶囊。

export const FAIRDROP_PAL: Record<string, string> = {
  i: '#dcebf1', // FairDrop：玻璃罩子
  F: '#e2516f', // FairDrop 扭蛋机：机身和顶盖的玫红
  f: '#9f1239', // FairDrop：罩子里的玫红球
};

export const FAIRDROP_GRIDS: Record<string, string[]> = {
  // FairDrop 的扭蛋机：顶钮、玻璃罩里一堆玫红球夹一颗蓝，机身上是脸，左下角出货口露出金色胶囊
  fairdrop: [
    '......KKKK......', '.....KFFFFK.....', '...KKKKKKKKKK...', '..KWiiiiiiiiiK..',
    '.KWiiffiiffiiiK.', '.KiiiffiiffiiiK.', '.KiffiiBBiiffiK.', '.KiffiiBBiiffiK.',
    '.KKKKKKKKKKKKKK.', '.KFFFFFFFFFFFFK.', '.KFFFKFFFFKFFFK.', '.KFFFKFFFFKFFFK.',
    '.KFFFFFFFFFFFFK.', 'KKKFFFFKKFFFFFK.', 'KOOKFFFFFFFFFFK.', 'KKKKKKKKKKKKKKK.',
  ],
  // 眨眼：两只眼睛闭成两道横线
  'fairdrop-blink': [
    '......KKKK......', '.....KFFFFK.....', '...KKKKKKKKKK...', '..KWiiiiiiiiiK..',
    '.KWiiffiiffiiiK.', '.KiiiffiiffiiiK.', '.KiffiiBBiiffiK.', '.KiffiiBBiiffiK.',
    '.KKKKKKKKKKKKKK.', '.KFFFFFFFFFFFFK.', '.KFFFFFFFFFFFFK.', '.KFFFKKFFKKFFFK.',
    '.KFFFFFFFFFFFFK.', 'KKKFFFFKKFFFFFK.', 'KOOKFFFFFFFFFFK.', 'KKKKKKKKKKKKKKK.',
  ],
};
