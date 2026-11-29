"""吉祥物大图的后处理：最近邻缩放到目标尺寸，再把每个像素换成固定色板里最近的颜色。

image_gen 出的原图边缘有抗锯齿、底色有轻微噪点，二维码一类的小格子会糊成灰色。
这一步只做缩放和换色，不改构图、不叠字、不裁切。过程见 assets/mascot/README.md。

需要 Pillow（仓库的后端和前端都不依赖它，用 uv 临时装）：

    uv run --with pillow python scripts/mascot_palette.py 原图.png assets/mascot/hero.png 1440x960
    uv run --with pillow python scripts/mascot_palette.py --check assets/mascot/*.png
"""

from __future__ import annotations

import sys
from pathlib import Path

from PIL import Image

# 背景、描边和吉祥物用的玫红、浅玫红与 scripts/render_mascot.py 一致；另外三色给头图里的物件用
PALETTE = {
    "背景": (0xFF, 0xF7, 0xF5),
    "描边": (0x2A, 0x29, 0x25),
    "玫红": (0xBE, 0x12, 0x3C),
    "深玫红": (0x88, 0x13, 0x37),
    "浅玫红": (0xFB, 0x71, 0x85),
    "浅粉": (0xFD, 0xE8, 0xEC),
    "白": (0xFF, 0xFF, 0xFF),
}
COLORS = list(PALETTE.values())


def _lab(rgb: tuple[int, int, int]) -> tuple[float, float, float]:
    """sRGB（D65）转 CIELAB。"""

    def lin(v: int) -> float:
        v = v / 255
        return v / 12.92 if v <= 0.04045 else ((v + 0.055) / 1.055) ** 2.4

    r, g, b = (lin(v) for v in rgb)
    x = (0.4124 * r + 0.3576 * g + 0.1805 * b) / 0.95047
    y = 0.2126 * r + 0.7152 * g + 0.0722 * b
    z = (0.0193 * r + 0.1192 * g + 0.9505 * b) / 1.08883

    def f(t: float) -> float:
        return t ** (1 / 3) if t > 0.008856 else 7.787 * t + 16 / 116

    fx, fy, fz = f(x), f(y), f(z)
    return 116 * fy - 16, 500 * (fx - fy), 200 * (fy - fz)


PALETTE_LAB = [(c, _lab(c)) for c in COLORS]


def _nearest(rgb: tuple[int, int, int]) -> tuple[int, int, int]:
    # 在 CIELAB 里找最近的颜色。描边和底色之间的灰色过渡会落到描边或底色上，
    # 不会被分到浅玫红（按 RGB 距离分，灰色离浅玫红最近，线条边上会出一圈粉边）。
    lab = _lab(rgb)
    return min(PALETTE_LAB, key=lambda p: sum((a - b) ** 2 for a, b in zip(p[1], lab)))[0]


def convert(src: Path, dst: Path, size: tuple[int, int]) -> None:
    im = Image.open(src).convert("RGB").resize(size, Image.NEAREST)
    cache: dict[tuple[int, int, int], tuple[int, int, int]] = {}
    px = im.load()
    for y in range(im.height):
        for x in range(im.width):
            c = px[x, y]
            if c not in cache:
                cache[c] = _nearest(c)
            px[x, y] = cache[c]
    # 色板图（P 模式）文件小，GitHub 上照样显示
    pal_img = Image.new("P", (1, 1))
    pal_img.putpalette([v for c in COLORS for v in c] + [0] * (768 - 3 * len(COLORS)))
    im.quantize(palette=pal_img, dither=Image.Dither.NONE).save(dst, optimize=True)


def check(paths: list[Path]) -> int:
    bad = 0
    allowed = set(COLORS)
    for p in paths:
        im = Image.open(p).convert("RGBA")
        # 透明的格子（16×16 小图的空白处）不算颜色
        used = {c[:3] for _, c in im.getcolors(maxcolors=1 << 16) or [] if c[3] > 0}
        extra = used - allowed
        names = sorted(k for k, v in PALETTE.items() if v in used)
        status = "ok" if not extra else f"有 {len(extra)} 种色板外的颜色"
        print(f"{p}  {im.width}x{im.height}  {len(used)} 色（{'、'.join(names)}）  {status}")
        bad += bool(extra)
    return 1 if bad else 0


def main(argv: list[str]) -> int:
    if argv[:1] == ["--check"]:
        return check([Path(a) for a in argv[1:]])
    if len(argv) != 3:
        print(__doc__)
        return 2
    w, h = (int(v) for v in argv[2].lower().split("x"))
    convert(Path(argv[0]), Path(argv[1]), (w, h))
    return check([Path(argv[1])])


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
