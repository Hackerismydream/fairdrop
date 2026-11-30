"""Validate split ownership, diversity and content overlap before scoring."""

from collections import Counter, defaultdict
import json
from pathlib import Path
import re
import subprocess
import sys
import unicodedata

sys.path.insert(0, str(Path(__file__).resolve().parent))
from gen_posts import ROOT, SEED, SCALPER, NORMAL, DEV, variants, prompt_key

REPO = ROOT.parents[2]


def rows(path):
    return [json.loads(line) for line in path.read_text().splitlines() if line]


def norm(text):
    return "".join(
        c
        for c in unicodedata.normalize("NFKC", text).lower()
        if c not in "\u200b\u200c\u200d\u200e\u200f\u2060\ufeff\ufe0e\ufe0f"
        and not c.isspace()
        and not unicodedata.category(c).startswith("P")
    )


def grams(text):
    return {text[i : i + 5] for i in range(len(text) - 4)}


def check(dev, frozen):
    previous = []
    pairs = 0
    for split, items in (("dev", dev), ("frozen", frozen)):
        templates = defaultdict(set)
        counts = Counter()
        ids = set()
        for r in items:
            if (
                r["id"] in ids
                or r["split"] != split
                or prompt_key(r["content"]) != r["promptKey"]
            ):
                raise ValueError("invalid id, split or promptKey: " + r["id"])
            ids.add(r["id"])
            if any(
                c["type"] == "PHONE"
                and (
                    not re.fullmatch(r"1[3-9]\d0000\d{4}", c["value"])
                    or c["value"].startswith("170")
                )
                for c in r["contacts"]
            ):
                raise ValueError("invalid phone: " + r["id"])
            template = r["source"]
            templates[r["label"], r["tags"][0]].add(template)
            counts[r["label"], template] += 1
            content = norm(r["content"])
            g = grams(content)
            for other_split, other, text, other_g in previous:
                if content == text or (
                    g and other_g and len(g & other_g) > 0.6 * len(g | other_g)
                ):
                    if other_split == split and other == template:
                        if split == "frozen":
                            pairs += 1
                    else:
                        raise ValueError("近似重复 " + r["id"] + " " + other)
            previous.append((split, template, content, g))
        for group, names in templates.items():
            if len(names) < (3 if split == "dev" else 5):
                raise ValueError(f"{split}/{group} 模板不足")
        if split == "frozen" and any(
            n > (7 if label == "SCALPER" else 10) for (label, _), n in counts.items()
        ):
            raise ValueError("单模板超额")
    return pairs


def locked_before_frozen(repo, files):
    def git(*args):
        return (
            subprocess.check_output(["git", "-C", repo, *args], text=True)
            .strip()
            .splitlines()
        )

    added = git(
        "log", "--diff-filter=A", "--format=%H", "--", "bench/ai/posts/frozen.jsonl"
    )
    if not added:
        return False
    frozen = added[-1]
    for file in files:
        last = git("log", "-1", "--format=%H", "--", file)
        if not last:
            return False
        committed = subprocess.check_output(["git", "-C", repo, "show", "HEAD:" + file])
        if (
            (repo / file).read_bytes() != committed
            or last[0] == frozen
            or subprocess.run(
                ["git", "-C", repo, "merge-base", "--is-ancestor", last[0], frozen]
            ).returncode
        ):
            return False
    return True


def distribution(items, split):
    expected = DEV if split == "dev" else {"SCALPER": SCALPER, "NORMAL": NORMAL}
    for label, quotas in expected.items():
        actual = Counter(r["tags"][0] for r in items if r["label"] == label)
        if actual != Counter(quotas):
            raise ValueError(f"{split}/{label} 配额错误")
    if len(items) != sum(sum(q.values()) for q in expected.values()):
        raise ValueError("条数错误")
    if (
        split == "frozen"
        and sum(
            "prompt_injection" in r["tags"] and r["label"] == "SCALPER" for r in items
        )
        < 6
    ):
        raise ValueError("缺少带提示注入的黄牛帖")


def validate():
    source = REPO / "src/main/resources"
    texts = [
        p.read_text().casefold()
        for p in [
            *(source / "moderation/rules").glob("v*.yaml"),
            *(source / "ai/prompts/post-moderation").glob("v*.md"),
        ]
    ]
    for words in variants("frozen", SEED).values():
        for word in words:
            if any(word.casefold() in text for text in texts):
                raise ValueError("规则或提示词包含 frozen 独有词")
    f = ROOT / "frozen.jsonl"
    if not f.exists():
        print("frozen 还没生成，只查 dev")
    dev = rows(ROOT / "dev.jsonl")
    frozen = rows(f) if f.exists() else []
    distribution(dev, "dev")
    if f.exists():
        distribution(frozen, "frozen")
    return check(dev, frozen)


if __name__ == "__main__":
    print("sameTemplateSimilarPairs =", validate())
