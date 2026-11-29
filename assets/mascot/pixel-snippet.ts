// FairDrop 吉祥物：贴进站点 web/lib/pixel.ts 用的格子和色板字母。
// 由 FairDrop 仓库的 scripts/render_mascot.py 生成，不要手改；改形象时改那个脚本，重新运行，再贴一次。
//
// 1）PAL 里加两个新字母（站点现在的 pixel.ts 里没有 F 和 q）：
//      F: '#be123c', // FairDrop 玫红：票面（和书卡的 --c 同色）
//      q: '#fb7185', // FairDrop 浅玫红：腮红
//    K、W 用站点已有的（K #2a2925、W #ffffff），不用改。
//
// 2）GRIDS 里加下面两张（fairdrop 是正常的样子，fairdrop-blink 是眨眼帧）。
//
// 3）建议在两处用它：FairDrop 书卡的封面（中间约 64px）和阅读页侧栏的书头像。
//    站点 web/content.config.ts 里 fairdrop 这本书现在是 motif: 'chip'（通用的芯片图标），
//    改成 motif: 'fairdrop' 就两处都换了：封面走 web/components/ui.tsx 的 Cover，侧栏走 web/components/Reader.tsx。
//    吉祥物底下是书卡的浅粉底 #fde8ec，票面用的玫红和书卡的 --c（#be123c）是同一个颜色。
//
// 画的是一张横放的签：左边是脸，第 11 列的虚线是撕票线，右边是存根，两侧的半圆缺口是撕口。

export const FAIRDROP_PAL: Record<string, string> = {
  F: '#be123c', // FairDrop 玫红：票面（和书卡的 --c 同色）
  q: '#fb7185', // FairDrop 浅玫红：腮红
};

export const FAIRDROP_GRIDS: Record<string, string[]> = {
  // FairDrop 的吉祥物：一张横放的签，左边是脸，右边虚线隔出存根，两侧是撕口
  fairdrop: [
    '................', '................', 'KKKKKKKKKKKKKKKK', 'KFFFFFFFFFFKFFFK',
    'KFFFFFFFFFFWFFFK', 'KFFWFFFFWFFKFFFK', '.KFWFFFFWFFWFFK.', '..KqFFFFqFFKFK..',
    '..KFFKKFFFFWFK..', '.KFFFFFFFFFKFFK.', 'KFFFFFFFFFFWFFFK', 'KFFFFFFFFFFKFFFK',
    'KKKKKKKKKKKKKKKK', '................', '................', '................',
  ],
  // 眨眼：眼睛闭成两道横线
  'fairdrop-blink': [
    '................', '................', 'KKKKKKKKKKKKKKKK', 'KFFFFFFFFFFKFFFK',
    'KFFFFFFFFFFWFFFK', 'KFFFFFFFFFFKFFFK', '.KFWWFFWWFFWFFK.', '..KqFFFFqFFKFK..',
    '..KFFKKFFFFWFK..', '.KFFFFFFFFFKFFK.', 'KFFFFFFFFFFWFFFK', 'KFFFFFFFFFFKFFFK',
    'KKKKKKKKKKKKKKKK', '................', '................', '................',
  ],
};
