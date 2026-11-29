"""画 FairDrop 吉祥物的 16×16 像素小图（图标、头像用）。只用标准库。

吉祥物是一张会眨眼的签（横放的入场券）：左边是脸，右边一道虚线隔出存根，
两侧的半圆缺口是撕票的位置。为什么这么画见 assets/mascot/README.md。

格子只在这个文件里有一份。运行后写出：
- assets/mascot/sprite.png、sprite-blink.png：每格放大 16 倍，背景透明；
- assets/mascot/pixel-snippet.ts：同样的格子和色板字母，照站点 web/lib/pixel.ts 的格式写，
  站点那边贴进去就能用。改形象时改这里，重新运行，再把 snippet 贴到站点。

README 头图和大尺寸形象是照 sprite.png 用 image_gen 画的，见 assets/mascot/README.md。

    python3 scripts/render_mascot.py
"""

from __future__ import annotations

import struct
import zlib
from pathlib import Path

# 一个字母一种颜色，`.` 是透明。K、W 和站点 pixel.ts 里的同名字母是同一个颜色；
# F、q 是新加的，站点 pixel.ts 里还没有这两个字母。
PAL = {
    "K": (0x2A, 0x29, 0x25),  # 描边，和站点的 K 一样
    "W": (0xFF, 0xFF, 0xFF),  # 眼睛、撕票的虚线
    "F": (0xBE, 0x12, 0x3C),  # FairDrop 玫红：票面（站上 FairDrop 书卡的 --c）
    "q": (0xFB, 0x71, 0x85),  # 浅玫红：腮红
}

PAL_COMMENT = {
    "F": "FairDrop 玫红：票面（和书卡的 --c 同色）",
    "q": "FairDrop 浅玫红：腮红",
}

# 一张横放的签：左边是脸，第 11 列的虚线是撕票线，右边三格是存根，左右两侧的半圆缺口是撕口
FAIRDROP = [
    "................",
    "................",
    "KKKKKKKKKKKKKKKK",
    "KFFFFFFFFFFKFFFK",
    "KFFFFFFFFFFWFFFK",
    "KFFWFFFFWFFKFFFK",
    ".KFWFFFFWFFWFFK.",
    "..KqFFFFqFFKFK..",
    "..KFFKKFFFFWFK..",
    ".KFFFFFFFFFKFFK.",
    "KFFFFFFFFFFWFFFK",
    "KFFFFFFFFFFKFFFK",
    "KKKKKKKKKKKKKKKK",
    "................",
    "................",
    "................",
]

# 眨眼：眼睛闭成两道横线，其余不变（和 FAIRDROP 交替就是在眨眼）
FAIRDROP_BLINK = [
    "................",
    "................",
    "KKKKKKKKKKKKKKKK",
    "KFFFFFFFFFFKFFFK",
    "KFFFFFFFFFFWFFFK",
    "KFFFFFFFFFFKFFFK",
    ".KFWWFFWWFFWFFK.",
    "..KqFFFFqFFKFK..",
    "..KFFKKFFFFWFK..",
    ".KFFFFFFFFFKFFK.",
    "KFFFFFFFFFFWFFFK",
    "KFFFFFFFFFFKFFFK",
    "KKKKKKKKKKKKKKKK",
    "................",
    "................",
    "................",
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

    return f"""// FairDrop 吉祥物：贴进站点 web/lib/pixel.ts 用的格子和色板字母。
// 由 FairDrop 仓库的 scripts/render_mascot.py 生成，不要手改；改形象时改那个脚本，重新运行，再贴一次。
//
// 1）PAL 里加两个新字母（站点现在的 pixel.ts 里没有 F 和 q）：
//      F: '{hexcolor(PAL["F"])}', // {PAL_COMMENT["F"]}
//      q: '{hexcolor(PAL["q"])}', // {PAL_COMMENT["q"]}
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

export const FAIRDROP_PAL: Record<string, string> = {{
  F: '{hexcolor(PAL["F"])}', // {PAL_COMMENT["F"]}
  q: '{hexcolor(PAL["q"])}', // {PAL_COMMENT["q"]}
}};

export const FAIRDROP_GRIDS: Record<string, string[]> = {{
  // FairDrop 的吉祥物：一张横放的签，左边是脸，右边虚线隔出存根，两侧是撕口
  fairdrop: [
{grid(FAIRDROP)}
  ],
  // 眨眼：眼睛闭成两道横线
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
