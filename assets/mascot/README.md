# FairDrop 吉祥物

吉祥物是一台扭蛋机：头顶一个顶钮，下面是圆顶直边的玻璃罩，罩子下半堆着玫红球、中间夹一颗蓝；一道分隔条下面是和罩子一样宽的机身，脸画在机身上，左下角的出货口露出一颗金色胶囊。

## 为什么是扭蛋机

2026-12-14 作者在「签」和「扭蛋机」之间拍板用扭蛋机。理由是要和主站 FairDrop 书封上的扭蛋机是同一个角色：主站 12-14 把书封换成了像素画，FairDrop 那本画的是一台有脸的扭蛋机，作者认可了这张。仓库自己的小图、favicon、README 头图和前端封面图形跟着换成同一个角色。主站 ⌘K 搜索里的书图标是一张 16×16 的扭蛋机，和 [`scripts/render_mascot.py`](../../scripts/render_mascot.py) 里的格子逐格一样。

扭蛋机和 FairDrop 做的事也对得上：罩子里的一堆球是登记进来的名额，截止后统一抽签，出货口滚出来的那颗金色胶囊就是中签。

### 为什么罩子和机身一样宽

上一版扭蛋机是一个圆罩子压在窄机身上，罩子是白的，上面点着几颗彩色的球。缩小以后，宽罩子接窄机身像一朵蘑菇，白罩子加彩点又像纸杯蛋糕，看不出是扭蛋机。定稿改了三处：

- 罩子画成圆顶直边，和机身一样宽，整台机器的外形是一个带顶钮的圆角方块，不再上大下小；
- 玻璃用浅蓝灰 `#dcebf1`，不用白色；
- 球不再散着点，而是堆在罩子下半，玫红球中间夹一颗蓝。

12-01 选签的时候否掉过扭蛋，原因是扭蛋是圆的，缩小以后和 bud、蛋堡的轮廓差不多。圆顶直边的画法也解决了这个问题：外形是方的，和 bud 的圆豆子、蛋堡的一层层汉堡分得开；和 pico 的小终端比，扭蛋机头上是顶钮而不是天线，罩子里还有球。主站 `prototype/home-draw/mascots/gumball/final.png` 里把定稿和上一版放在 16、24、32、64 px 和 ⌘K 图标里，和 pico、bud、蛋堡等吉祥物并排比过。

### 12-01 的签

12-01 到 12-14 用的是一张会眨眼的签：一张横放的入场券，左边是脸，右边一道撕票线隔出存根，两侧是半圆撕口。那一版的小图、`pixel-snippet.ts` 和三张 SVG 已经换掉，要看去 git 历史。换之前和换之后的对比见 [compare/16px.png](compare/16px.png)（16×16 小图，含眨眼帧）和 [compare/large.png](compare/large.png)（`mascot.png`、`mark.svg` 和 favicon）。

## 16×16 小图

| 文件 | 尺寸 | 内容 |
| --- | --- | --- |
| [sprite.png](sprite.png) | 256 × 256 px（每格放大 16 倍，背景透明） | 正常的样子 |
| [sprite-blink.png](sprite-blink.png) | 256 × 256 px | 眨眼：两只眼睛闭成两道横线，其余不变。主站不用这一帧 |
| [pixel-snippet.ts](pixel-snippet.ts) | | 同样的两张格子和色板字母，照主站 `web/lib/pixel.ts` 的格式写 |

格子只在 [`scripts/render_mascot.py`](../../scripts/render_mascot.py) 里有一份，两张 PNG 和 `pixel-snippet.ts` 都由它生成。改形象时改这个脚本，再运行一次：

```bash
python3 scripts/render_mascot.py
```

用到七种颜色，字母和颜色都和主站 `pixel.ts` 里的同名字母一样。`K`、`W`、`B`、`O` 是主站原来就有的，`F`、`f`、`i` 是 12-14 为扭蛋机加的。主站的 `q` 已经给 tada 用了，这里不用：

| 字母 | 颜色 | 用在哪 |
| --- | --- | --- |
| `K` | `#2a2925` | 描边、分隔条、眼睛和嘴 |
| `W` | `#ffffff` | 玻璃罩左上的高光 |
| `i` | `#dcebf1` | 玻璃罩 |
| `F` | `#e2516f` | 机身和顶钮 |
| `f` | `#9f1239` | 罩子里的玫红球 |
| `B` | `#2b7de9` | 中间那颗蓝球 |
| `O` | `#f5be3c` | 出货口的金色胶囊 |

## 矢量图

README、前端和对外材料用这几张 SVG，都是手写的路径，没有用生图工具。形象和 16×16 小图是同一个设定：顶钮、圆顶直边的玻璃罩（左上一道高光），下排五颗球中间那颗是蓝的，上排四颗卡在下排的缝里；分隔条下面是一样宽的机身，脸在机身上，左下角出货口露出金色胶囊。机身是 `#ec6a86` 到 `#d63f5f` 的渐变（中间色接近小图的 `#e2516f`），玻璃 `#eef6f9` 到 `#dcebf1`，球 `#9f1239`、蓝球 `#2b7de9`、胶囊 `#f5be3c`，描边 `#2a2925`。

| 文件 | 画布 | 用在哪 |
| --- | --- | --- |
| [mascot.svg](mascot.svg) | 260 × 200 | 吉祥物本体，带地面投影 |
| [mascot.png](mascot.png) | 1040 × 800 px，背景透明 | `mascot.svg` 的位图版，给不收 SVG 的地方 |
| [mark.svg](mark.svg) | 128 × 128 | 方形图标：浅粉圆角底加吉祥物。`web/public/favicon.svg` 是它的一份拷贝 |
| [hero.svg](hero.svg) | 1280 × 400 | 仓库 README 的头图：吉祥物、`FairDrop` 字样、一句介绍和四个环节 |

几张图共用 `mascot.svg` 里的渐变和路径。改形象时先改 `mascot.svg`，再把 `<defs>` 和图形部分同步到 `mark.svg`、`hero.svg`，把 `mark.svg` 拷一份到 `web/public/favicon.svg`。前端封面、首页横幅和页头的图形写在 `web/src/skins/trendy-toy.ts` 的 `art.mark` 里，也是同一套路径，去掉了渐变和投影；它的 `viewBox` 下方多留了一截，因为首页横幅会把图形往下压出边，留白不够就会裁掉嘴和出货口。

`mascot.png` 用无头 Chrome 截图导出，背景设成透明：先写一个只放 `<img src="mascot.svg">`（1040 × 800，`margin: 0`、背景透明）的 HTML，再运行

```bash
chrome --headless=new --hide-scrollbars --force-device-scale-factor=1 \
  --default-background-color=00000000 --window-size=1040,800 \
  --screenshot=assets/mascot/mascot.png file:///<HTML 的绝对路径>
```

`chrome` 换成本机 Chrome 的可执行文件（macOS 上在 `/Applications/Google Chrome.app/Contents/MacOS/` 下）。不加 `--default-background-color=00000000` 导出来是白底。头图里的字用系统字体（苹方、Noto Sans SC、微软雅黑依次兜底），在 GitHub 上看是哪一种取决于读者的系统。

2026-12-01 以前的三张大图（`front.png`、`hero.png`、`working.png`，用 `image_gen` 画、再换色）已经删掉，要看去 git 历史。
