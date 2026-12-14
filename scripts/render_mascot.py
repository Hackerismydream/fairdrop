"""画 FairDrop 吉祥物的 16×16 像素小图（图标、头像用）。只用标准库。

吉祥物是一台扭蛋机：顶钮、圆顶直边的玻璃罩，罩子下半堆着玫红球、中间夹一颗蓝，
一道分隔条下面是和罩子一样宽的机身，脸在机身上，左下角出货口露出一颗金色胶囊。
2026-12-14 从签换成扭蛋机，和站点 FairDrop 书封上的扭蛋机是同一个角色。为什么这么画见 assets/mascot/README.md。

格子只在这个文件里有一份。运行后写出：
- assets/mascot/sprite.png、sprite-blink.png：每格放大 16 倍，背景透明；
- assets/mascot/pixel-snippet.ts：同样的格子和色板字母，照站点 web/lib/pixel.ts 的格式写。
  改形象时改这里，重新运行，再把 snippet 贴到站点。

README 头图和大尺寸形象是照这张格子手写的 SVG，没有用生图工具，见 assets/mascot/README.md。

    python3 scripts/render_mascot.py
"""

from __future__ import annotations

import struct
import zlib
from pathlib import Path

# 一个字母一种颜色，`.` 是透明。字母和颜色都和站点 pixel.ts 里的同名字母一样：
# K、W、B、O 是站点原来就有的；F、f、i 是 12-14 为扭蛋机加的。站点的 q 已经给 tada 用了，这里不用。
PAL = {
    "K": (0x2A, 0x29, 0x25),  # 描边、分隔条、眼睛和嘴
    "W": (0xFF, 0xFF, 0xFF),  # 玻璃罩左上的高光
    "i": (0xDC, 0xEB, 0xF1),  # 玻璃罩
    "F": (0xE2, 0x51, 0x6F),  # 机身和顶钮的玫红
    "f": (0x9F, 0x12, 0x39),  # 罩子里的玫红球
    "B": (0x2B, 0x7D, 0xE9),  # 中间那颗蓝球
    "O": (0xF5, 0xBE, 0x3C),  # 出货口的金色胶囊
}

PAL_COMMENT = {
    "K": "描边",
    "W": "白",
    "i": "FairDrop：玻璃罩子",
    "F": "FairDrop 扭蛋机：机身和顶盖的玫红",
    "f": "FairDrop：罩子里的玫红球",
    "B": "Hello 后端蓝（扭蛋机里那颗蓝球）",
    "O": "黄同学的黄（出货口的金色胶囊）",
}

# 站点 pixel.ts 原来就有的字母，贴的时候不用加
SITE_HAS = ("K", "W", "B", "O")

# 扭蛋机：第 0 行顶钮，2–7 行玻璃罩（左上一道高光，玫红球堆在下半、中间夹一颗蓝），
# 第 8 行分隔条，9–14 行机身（10、11 行是眼睛，13 行是嘴），左下角 13–15 行是出货口和金色胶囊
FAIRDROP = [
    "......KKKK......",
    ".....KFFFFK.....",
    "...KKKKKKKKKK...",
    "..KWiiiiiiiiiK..",
    ".KWiiffiiffiiiK.",
    ".KiiiffiiffiiiK.",
    ".KiffiiBBiiffiK.",
    ".KiffiiBBiiffiK.",
    ".KKKKKKKKKKKKKK.",
    ".KFFFFFFFFFFFFK.",
    ".KFFFKFFFFKFFFK.",
    ".KFFFKFFFFKFFFK.",
    ".KFFFFFFFFFFFFK.",
    "KKKFFFFKKFFFFFK.",
    "KOOKFFFFFFFFFFK.",
    "KKKKKKKKKKKKKKK.",
]

# 眨眼：第 10、11 行的两只眼睛闭成第 11 行的两道横线（每只往里多一格），其余不变。站点不用这一帧
FAIRDROP_BLINK = [
    "......KKKK......",
    ".....KFFFFK.....",
    "...KKKKKKKKKK...",
    "..KWiiiiiiiiiK..",
    ".KWiiffiiffiiiK.",
    ".KiiiffiiffiiiK.",
    ".KiffiiBBiiffiK.",
    ".KiffiiBBiiffiK.",
    ".KKKKKKKKKKKKKK.",
    ".KFFFFFFFFFFFFK.",
    ".KFFFFFFFFFFFFK.",
    ".KFFFKKFFKKFFFK.",
    ".KFFFFFFFFFFFFK.",
    "KKKFFFFKKFFFFFK.",
    "KOOKFFFFFFFFFFK.",
    "KKKKKKKKKKKKKKK.",
]

FRAMES = {"fairdrop": FAIRDROP, "fairdrop-blink": FAIRDROP_BLINK}


def _png(rows: list[str], scale: int) -> bytes:
    width = len(rows[0])
    raw = bytearray()
    for row in rows:
        line = bytearray()
        for ch in row:
            px = (0, 0, 0, 0) if ch == "." else (*PAL[ch], 255)
            line += bytes(px) * scale
        for _ in range(scale):
            raw += b"\x00" + line

    def chunk(kind: bytes, data: bytes) -> bytes:
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data) & 0xFFFFFFFF)

    w, h = width * scale, len(rows) * scale
    return (
        b"\x89PNG\r\n\x1a\n"
        + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0))
        + chunk(b"IDAT", zlib.compress(bytes(raw), 9))
        + chunk(b"IEND", b"")
    )


def _snippet() -> str:
    def hexcolor(rgb: tuple[int, int, int]) -> str:
        return "#%02x%02x%02x" % rgb

    def grid(rows: list[str]) -> str:
        quoted = [f"'{r}'" for r in rows]
        lines = [", ".join(quoted[i : i + 4]) + "," for i in range(0, len(quoted), 4)]
        return "\n".join("    " + line for line in lines)

    new_letters = [k for k in PAL if k not in SITE_HAS]
    pal_lines = "\n".join(f"  {k}: '{hexcolor(PAL[k])}', // {PAL_COMMENT[k]}" for k in new_letters)
    pal_hint = "\n".join(f"//      {k}: '{hexcolor(PAL[k])}', // {PAL_COMMENT[k]}" for k in new_letters)
    has_hint = "、".join(f"{k} {hexcolor(PAL[k])}" for k in SITE_HAS)

    return f"""// FairDrop 吉祥物（扭蛋机）：贴进站点 web/lib/pixel.ts 用的格子和色板字母。
// 由 FairDrop 仓库的 scripts/render_mascot.py 生成，不要手改；改形象时改那个脚本，重新运行，再贴一次。
//
// 站点的 feat/book-covers 分支（PR #45）已经照书封加了同一张 fairdrop 格子和 {"、".join(new_letters)} 三个字母，
// 那边合进 main 以后不用再贴；以后改形象，照下面的步骤同步。
//
// 1）PAL 里要有这几个字母（站点的 q 已经给 tada 用了，这里不用）：
{pal_hint}
//    {has_hint} 用站点已有的，不用改。
//
// 2）GRIDS 里的 fairdrop 换成下面这张。fairdrop-blink 是眨眼帧，站点现在不用，要做动画时再贴。
//
// 3）站点 web/content.config.ts 里 fairdrop 这本书是 motif: 'fairdrop'，⌘K 搜索里的书图标这些小图都读这张格子。
//    书封上那台大的扭蛋机是另画的（站点 lib/cover-px.ts），和这张是同一个角色。
//
// 画的是一台扭蛋机：顶钮、圆顶直边的玻璃罩，玫红球堆在罩子下半、中间夹一颗蓝，
// 一道分隔条下面是一样宽的机身，眼睛、空一行、嘴，左下角出货口露出一颗金色胶囊。

export const FAIRDROP_PAL: Record<string, string> = {{
{pal_lines}
}};

export const FAIRDROP_GRIDS: Record<string, string[]> = {{
  // FairDrop 的扭蛋机：顶钮、玻璃罩里一堆玫红球夹一颗蓝，机身上是脸，左下角出货口露出金色胶囊
  fairdrop: [
{grid(FAIRDROP)}
  ],
  // 眨眼：两只眼睛闭成两道横线
  'fairdrop-blink': [
{grid(FAIRDROP_BLINK)}
  ],
}};
"""


def main() -> None:
    root = Path(__file__).resolve().parent.parent
    out = root / "assets" / "mascot"
    out.mkdir(parents=True, exist_ok=True)
    for name, frame in FRAMES.items():
        assert len(frame) == 16 and all(len(r) == 16 for r in frame), name
        assert set("".join(frame)) <= set(PAL) | {"."}, name
    (out / "sprite.png").write_bytes(_png(FAIRDROP, 16))
    (out / "sprite-blink.png").write_bytes(_png(FAIRDROP_BLINK, 16))
    (out / "pixel-snippet.ts").write_text(_snippet(), encoding="utf-8")
    for p in ("sprite.png", "sprite-blink.png", "pixel-snippet.ts"):
        print((out / p).relative_to(root))


if __name__ == "__main__":
    main()
