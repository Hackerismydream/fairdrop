"""Shared P IDs: source order, one heading/list item/table row/title/image or
blank-line-delimited prose block per P. A fenced block belongs to the preceding
P (or a synthetic P at file start). Drop widget directives and table rulers.
Keep visible link labels/alt text. Physical line numbers are one-based.
"""

import json
import re
from pathlib import Path

BASE = Path(__file__).resolve().parents[1]
ROOT = BASE.parents[3]
CHAPTER = ROOT / "course/chapters/12-registration.md"


def visible(s):
    return re.sub(r"!?\[([^\]]*)\]\([^)]+\)", r"\1", s)


def paragraphs(source):
    out = []
    continuing = False
    fence = None
    for line, s in enumerate(source.splitlines(), 1):
        if fence:
            if re.fullmatch(
                r"\s*" + re.escape(fence[0]) + "{" + str(len(fence)) + r",}\s*", s
            ):
                fence = None
            else:
                out[-1]["blocks"][-1]["lines"].append(s)
            continue
        marker = re.match(r"^\s*(`{3,}|~{3,})", s)
        if marker:
            if not out:
                out.append(dict(id="P1", line=line, kind="code", text="", blocks=[]))
            out[-1]["blocks"].append(dict(line=line + 1, lines=[]))
            fence = marker[1]
            continuing = False
            continue
        s = s.strip()
        if (
            not s
            or s.startswith(("</", ":::", "<title>"))
            or re.fullmatch(r"[ |:\-]+", s)
        ):
            continuing = False
            continue
        kind = "prose"
        if s.startswith("<callout"):
            kind = "title"
            s = re.search(r'title="([^"]*)"', s)[1]
        elif s.startswith("#"):
            kind = "heading"
        elif s.startswith("|"):
            kind = "row"
        elif s.startswith("!["):
            kind = "image"
        elif re.match(r"^([-*+] |\d+\. )", s):
            kind = "item"
        if kind == "prose" and continuing:
            out[-1]["text"] += "\n" + visible(s)
        else:
            out.append(
                dict(
                    id="P" + str(len(out) + 1),
                    line=line,
                    kind=kind,
                    text=visible(s),
                    blocks=[],
                )
            )
        continuing = kind == "prose"
    if fence:
        raise ValueError("unclosed code fence")
    return out


def save(path, obj):
    path.write_text(json.dumps(obj, ensure_ascii=False, indent=2) + "\n")
