"""把前端走查的 6 张截图拼成一张动图，讲一次登记的过程。README 的「一次登记」用它。

截图来自 docs/screenshots/（由 web/e2e/walkthrough.spec.ts 截的，见 docs/frontend.md「走查和截图」），
这个脚本不起应用、不重截，只把已有的图按顺序排起来，每帧上面加一行说明：

    登录 → 实名 → 登记 → 处理中 → 已登记 → 开抽前检查

每张截图只裁掉底部超出画布的部分（页脚），宽度一样，不拉伸。截图重截以后重新运行一次：

    uv run --with pillow python scripts/make_demo_gif.py

说明文字要用中文字体。默认依次找 macOS 的冬青黑体和常见的 Noto Sans CJK，
都没有时用 --font 指定一个 .ttf/.ttc 文件。
"""

from __future__ import annotations

import argparse
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parent.parent
SHOTS = ROOT / "docs" / "screenshots"
OUT = ROOT / "assets" / "demo" / "register-flow.gif"

# (截图, 说明)。说明照页面上的说法写，不加页面上没有的结论
FRAMES = [
    ("04-login-dev-code-1280.png", "登录：手机号加验证码，dev 环境的验证码直接显示在页面上"),
    ("06-real-name-1280.png", "实名：证件号只检查格式和校验位，服务端只存它的 HMAC"),
    ("15-register-success-1280.png", "登记：消息确认送达以后回 200「登记成功」"),
    ("07-register-processing-1280.png", "处理中：收到了但还没确认写进名单时回 202，页面自动去查「我的登记」"),
    ("08-register-processing-done-1280.png", "已登记：名单以数据库为准，写进去以后「处理中」变成「已登记」"),
    ("17-admin-readiness-after-1280.png", "开抽前检查：截止了、过了静置期、队列和 Stream 都排空，才能开抽"),
]

FONT_CANDIDATES = [
    "/System/Library/Fonts/Hiragino Sans GB.ttc",
    "/System/Library/Fonts/STHeiti Medium.ttc",
    "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
    "/usr/share/fonts/noto-cjk/NotoSansCJK-Regular.ttc",
]

SRC_W, SRC_H = 1280, 880  # 截图统一放进 1280×880，超出的只有页脚
OUT_W = 960  # 缩到 960 宽，README 里看得清字，文件也不大
BAR_H = 52
BG = (0xF5, 0xF3, 0xFA)  # 和前端页面的底色接近
BAR_BG = (0xFF, 0xF7, 0xF5)
INK = (0x2A, 0x29, 0x25)
ROSE = (0xBE, 0x12, 0x3C)


def _font(path: str | None, size: int) -> ImageFont.FreeTypeFont:
    for p in [path] if path else FONT_CANDIDATES:
        if p and Path(p).exists():
            return ImageFont.truetype(p, size)
    raise SystemExit("找不到中文字体，用 --font 指定一个 .ttf 或 .ttc 文件")


def build(font_path: str | None) -> Path:
    scale = OUT_W / SRC_W
    out_h = round(SRC_H * scale)
    font = _font(font_path, 22)
    small = _font(font_path, 18)
    frames = []
    for i, (name, caption) in enumerate(FRAMES, 1):
        shot = Image.open(SHOTS / name).convert("RGB")
        assert shot.width == SRC_W, f"{name} 宽 {shot.width}，应该是 {SRC_W}"
        canvas = Image.new("RGB", (SRC_W, SRC_H), BG)
        canvas.paste(shot.crop((0, 0, SRC_W, min(shot.height, SRC_H))), (0, 0))
        body = canvas.resize((OUT_W, out_h), Image.LANCZOS)

        frame = Image.new("RGB", (OUT_W, BAR_H + out_h), BAR_BG)
        frame.paste(body, (0, BAR_H))
        d = ImageDraw.Draw(frame)
        step = f"{i}/{len(FRAMES)}"
        d.text((20, BAR_H // 2), step, font=small, fill=ROSE, anchor="lm")
        d.text((20 + d.textlength(step, font=small) + 14, BAR_H // 2), caption, font=font, fill=INK, anchor="lm")
        d.line([(0, BAR_H - 1), (OUT_W, BAR_H - 1)], fill=(0xE4, 0xDE, 0xE8), width=1)
        frames.append(frame)

    # 每帧各用一个 256 色的色板：几张截图的配色差得多（绿色的成功、紫色的处理中），
    # 共用一个色板时绿色的标签会变成灰色
    q = [f.quantize(colors=256, method=Image.Quantize.MEDIANCUT, dither=Image.Dither.FLOYDSTEINBERG) for f in frames]

    OUT.parent.mkdir(parents=True, exist_ok=True)
    durations = [2600] * (len(q) - 1) + [4000]
    q[0].save(OUT, save_all=True, append_images=q[1:], duration=durations, loop=0, optimize=True, disposal=1)
    return OUT


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--font", help="中文字体文件（.ttf/.ttc）")
    args = ap.parse_args()
    out = build(args.font)
    print(f"{out.relative_to(ROOT)}  {out.stat().st_size / 1024:.0f} KB")


if __name__ == "__main__":
    main()
