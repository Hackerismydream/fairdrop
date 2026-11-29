"""把 course/figures/prompts/NN.yaml 拼成发给生图的完整 prompt，写到 prompts/sent/<id>.txt（横版）和 <id>-m.txt（竖版）。

用法（在仓库根目录）：
    uv run --with pyyaml python course/figures/src/build_prompts.py course/figures/prompts/06.yaml [id ...]

不给 id 就拼这个文件里的每一张。完整 prompt = 风格段 + content + 版式段。配色和风格段的来由见 course/notes/figures.md。
竖版的字和横版不一样时（比如横版写"越往右"），在 yaml 里另给 content_m，竖版用它。
"""
import pathlib
import sys

import yaml

ACCENT = "#2b7de9"
RED = "#E5534B"

STYLE = """Flat technical diagram in the style of Anthropic's "Building always-on agents" article illustrations.
Background: #FAF9F5 (near-white warm gray), flat, edge to edge.
Boxes: white rounded rectangles, thin light-gray border, generous padding. Each box has a bold
name on the first line and ONE short gray subtitle line under it. No icons inside boxes.
Lines: #141413 (near-black), 2.5px, round caps. Arrows carry a small circled number and a short verb phrase.
Exactly ONE accent color {accent_hex} (blue), used only for: {accent}.
Red {red_hex} only for: {red}.
Everything else is #141413 and gray #B0AEA5. Dashed gray = discarded or did-not-happen. No gradients,
shadows, 3D, textures, mascots, titles, captions, legends or watermarks. Lots of whitespace.
Render every quoted label exactly, character for character, with straight ASCII quotes; add no other text.
All Chinese text in a clean sans-serif (like PingFang SC); code identifiers in a monospace font."""

LANDSCAPE = """Canvas: 1600x900, landscape.
Layout:
{layout}"""

PORTRAIT = """Canvas: 900x1600, portrait, for phone screens.
Single column from top to bottom; never split the content into two columns.
Every character must be at least 32px tall on the 900px-wide canvas.
Layout:
{layout_m}"""


def listing(items):
    return "; ".join(items) if items else "nothing (do not use red anywhere)"


def build(fig):
    style = STYLE.format(accent_hex=ACCENT, accent=listing(fig["accent"]), red_hex=RED, red=listing(fig.get("red") or []))
    content = "Content:\n" + fig["content"].strip()
    content_m = "Content:\n" + (fig.get("content_m") or fig["content"]).strip()
    land = "\n\n".join([style, content, LANDSCAPE.format(layout=fig["layout"].strip())]) + "\n"
    port = "\n\n".join([style, content_m, PORTRAIT.format(layout_m=fig["layout_m"].strip())]) + "\n"
    return land, port


def main():
    src = pathlib.Path(sys.argv[1])
    want = set(sys.argv[2:])
    sent = src.parent / "sent"
    sent.mkdir(exist_ok=True)
    for fig in yaml.safe_load(src.read_text(encoding="utf-8")):
        if want and fig["id"] not in want:
            continue
        land, port = build(fig)
        (sent / f"{fig['id']}.txt").write_text(land, encoding="utf-8")
        (sent / f"{fig['id']}-m.txt").write_text(port, encoding="utf-8")
        print("wrote", fig["id"])


if __name__ == "__main__":
    main()
