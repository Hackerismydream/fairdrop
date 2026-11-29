"""Usage: python3 -B audit.py CHAPTER --out report.json"""

import argparse
import difflib
import hashlib
import re
from collections import defaultdict

from claims import inspect, rules
from common import ROOT, Path, paragraphs, save
from evidence import NOTES, NUM, REPORT, compare_report, dataset, nums, table_check

BOLD = re.compile(r"\*\*([^*]+)\*\*")
CHINESE = re.compile(r"[零〇一二两三四五六七八九十百千万亿]+|[①-⑳]")
PATH = re.compile(r"`([\w./-]+\.[a-zA-Z]+)`")


def terms(text):
    return [
        s
        for s in BOLD.findall(text)
        if len(s) <= 36 and not re.search(r"[：。？！，；]", s)
    ]


def defines(text, t):
    pat = re.escape(t)
    return t in terms(text) or bool(
        re.search(
            r"(?:叫(?:作|做)?|称为|是指)\s*[`「“]?"
            + pat
            + "|"
            + pat
            + r"[`」”]?\s*(?:是指|指的是|叫作|叫做)",
            text,
        )
    )


# Previous chapters often teach in a worked example without bolding the name.
# Verify the anchor still exists; absence after edits falls back to the heuristic.
PRIOR = {
    "登记": ("03-requirements.md", "只记一笔「我要参加」"),
    "发售": ("01-how-to-learn.md", "这就是**限量发售**"),
    "中签": ("03-requirements.md", "中签的人再原价付款"),
    "款式": ("07-drop-admin.md", "款式（代码里叫 sku）"),
    "先到先得": ("03-requirements.md", "谁先下单谁买到"),
    "受理时间": ("04-schema.md", "服务端收下这次登记、判断它没过截止的那一刻"),
    "原版点评": ("01-how-to-learn.md", "这个项目参考了黑马点评"),
    "静置期": ("03-requirements.md", "截止到开抽前检查之间写着静置期"),
    "队列": ("05-architecture.md", "后台的消费者从队列里一批批取出来写库"),
    "RabbitMQ": ("05-architecture.md", "RabbitMQ 是一个消息队列服务"),
    "切主": ("01-how-to-learn.md", "换从节点顶上（切主）"),
    "主节点": ("02-setup.md", "| Redis 主节点 |"),
}


def terminology(ps):
    style = (
        (ROOT / "course/notes/style.md")
        .read_text()
        .split("## 10.")[1]
        .split("\n## ")[0]
    )
    vocab = {
        t
        for x in style.splitlines()
        if x.startswith("| ") and "用这个词" not in x
        for t in x.split("|")[1].strip().split("、")
    }
    vocab.update(t for p in ps for t in terms(p["text"]))
    earlier = [
        (f.name, p)
        for f in sorted((ROOT / "course/chapters").glob("0[1-9]-*.md"))
        for p in paragraphs(f.read_text())
    ]
    rows = []
    for t in sorted(vocab):
        first = next(
            (
                p["id"]
                for p in ps
                if re.search(
                    (r"(?<![a-zA-Z])" + re.escape(t) + r"(?![a-zA-Z])")
                    if t.isascii()
                    else re.escape(t),
                    p["text"],
                )
            ),
            None,
        )
        explained = next((p["id"] for p in ps if defines(p["text"], t)), None)
        known = next(
            (f + ":" + str(p["line"]) for f, p in earlier if defines(p["text"], t)),
            None,
        )
        if t in PRIOR:
            file, anchor = PRIOR[t]
            known = next(
                (
                    f + ":" + str(p["line"])
                    for f, p in earlier
                    if f == file and anchor in p["text"]
                ),
                known,
            )
        rows.append(
            dict(
                term=t,
                first=first,
                explained=explained,
                known=known,
                early=bool(first and first != explained and not known),
            )
        )
    return rows


def excerpts(p):
    files = PATH.findall(p["text"])
    paths = [s for s in files if "/" in s or (ROOT / s).is_file()]
    for block in p["blocks"]:
        if not paths:
            yield dict(pid=p["id"], status="no path")
            continue
        path = paths[-1]
        file = (ROOT / path).resolve()
        if ROOT not in file.parents or not file.is_file():
            yield dict(pid=p["id"], path=path, status="missing file")
            continue
        src = file.read_text().splitlines()
        chunks = [[]]
        for j, s in enumerate(block["lines"], block["line"]):
            if re.fullmatch(r"\s*(?://|--)\s*\.\.\.\s*", s):
                chunks.append([])
            else:
                chunks[-1].append((j, s))
        after = 0
        errors = []
        for chunk in filter(bool, chunks):
            lines = [s for _, s in chunk]
            offsets = [
                i for i in range(after, len(src)) if src[i : i + len(lines)] == lines
            ]
            if offsets:
                after = offsets[0] + len(lines)
                continue
            # Anchor the nearest excerpt on the longest exact run, then align.
            match = difflib.SequenceMatcher(
                None, lines, src[after:], autojunk=False
            ).find_longest_match()
            start = max(after, after + match.b - match.a)
            actual = src[start : start + len(lines)]
            for tag, i, j, k, l in difflib.SequenceMatcher(
                None, lines, actual, autojunk=False
            ).get_opcodes():
                if tag != "equal":
                    errors.append(
                        dict(
                            chapter_line=chunk[0][0] + i,
                            file_line=start + k + 1,
                            chapter=lines[i:j],
                            source=actual[k:l],
                        )
                    )
            after = start + len(actual)
        yield dict(
            pid=p["id"],
            path=path,
            status="different" if errors else "exact",
            diff=errors,
        )


def index(lines):
    idx = defaultdict(list)
    for i, s in lines:
        for n in set(nums(s)):
            idx[n].append(i)
    return idx


def chinese_value(s):
    if "①" <= s[0] <= "⑳":
        return ord(s[0]) - ord("①") + 1
    digits = dict(zip("零一二三四五六七八九", range(10)), 〇=0, 两=2)
    units = dict(十=10, 百=100, 千=1000, 万=10000, 亿=100000000)
    total = group = value = 0
    for ch in s:
        if ch in digits:
            value = value * 10 + digits[ch]
        elif units[ch] < 10000:
            group += (value or 1) * units[ch]
            value = 0
        else:
            total += (group + value or 1) * units[ch]
            group = value = 0
    return total + group + value


def run(source):
    ps = paragraphs(source)
    tables, raw = dataset()
    notes = (ROOT / NOTES).read_text().splitlines()
    note_end = next(n for n, s in enumerate(notes, 1) if s.startswith("## 章里"))
    note_idx = index(
        (i, s.split("|")[1])
        for i, s in enumerate(notes[: note_end - 1], 1)
        if s.startswith("| ")
    )
    report_idx = index(enumerate((ROOT / REPORT).read_text().splitlines(), 1))
    other = {}
    for name in (
        "docs/requirements.md",
        "README.md",
        "docs/design.md",
        "src/main/resources/application.yml",
        "src/main/resources/lua/register.lua",
        "src/main/java/com/fairdrop/registration/RegistrationController.java",
    ):
        other[name] = index(enumerate((ROOT / name).read_text().splitlines(), 1))
    residue = (ROOT / "course/notes/residue-check.sh").read_text()
    F = re.compile(re.search(r"section 'F .*?\ngrep -HnE '([^']+)'", residue)[1])
    patterns = rules(tables)
    sections = {m[1] for p in ps if (m := re.match(r"^#+ (\d+\.\d+) ", p["text"]))}
    lua = "src/main/resources/lua/register.lua"
    controller = "src/main/java/com/fairdrop/registration/RegistrationController.java"
    stats = []
    numbers = []
    words = []
    code = []
    checks = []
    header = None
    for p in ps:
        pid, t = p["id"], p["text"]
        if p["kind"] == "row":
            if not header:
                header = t
            check = table_check(header, t, tables) if t != header else None
        else:
            header = None
            check = None
        if check:
            checks.append(dict(pid=pid, **check))
        code.extend(excerpts(p))
        clean = t.lstrip("# ").replace("*", "").replace("`", "")
        segments = [
            x
            for x in re.split(r"[。！？!?]+|(?<=\w)\.(?=\s+[A-Z])", clean)
            if re.search(r"\w", x)
        ]
        chars = sum(len(re.findall(r"\w", x)) for x in segments)
        bold = list(dict.fromkeys(terms(t)))
        refs = len(re.findall(r"（\s*`[^`]+`\s*的[^）]+）", t))
        stats.append(
            dict(
                pid=pid,
                line=p["line"],
                kind=p["kind"],
                sentences=len(segments),
                mean_chars=round(chars / max(1, len(segments)), 1),
                bold=bold,
                bold_count=len(bold),
                source_parentheses=refs,
                F=F.findall(t),
            )
        )
        for m in CHINESE.finditer(t):
            token = m[0]
            ctx = t[max(0, m.start() - 12) : m.end() + 12]
            # Include lexical hits (e.g. 一律) without claiming they are measurements.
            counted = bool(
                re.match(
                    r"\s*(?:个|次|人|秒|毫秒|轮|条|行|台|位|组|步|件|种|天|分钟|小时|核)",
                    t[m.end() :],
                )
            )
            n = str(chinese_value(token))
            words.append(
                dict(
                    pid=pid,
                    token=token,
                    context=ctx,
                    evidence_key=n,
                    status="quantity to review"
                    if counted
                    else "lexical or enumeration",
                )
            )
        bound = dict(inspect(t, patterns))
        for m in NUM.finditer(t):
            n = m[0].replace(",", "")
            ctx = t[max(0, m.start() - 18) : m.end() + 18]
            candidates = raw.get(n, [])
            item = dict(pid=pid, number=m[0], context=ctx)
            if check:
                item["status"] = "row exact" if check["ok"] else "row mismatch"
                item["row"] = pid
            elif m.start() in bound:
                b = bound[m.start()]
                item.update(b)
                item["status"] = "claim exact" if b["ok"] else "claim mismatch"
            elif n in sections and re.search(
                r"(?:^#+ |见 |（|、|^|，| )" + re.escape(n) + r"(?: 节|[）、 ]|「)", ctx
            ):
                item["status"] = "section reference"
            elif m.start() > 0 and t[m.start() - 1] == "P" and n in ("50", "95", "99"):
                item["status"] = "percentile label"
            elif m.start() > 0 and t[m.start() - 1] == "M" and n == "1":
                item["status"] = "hardware identifier"
            elif (
                m.start() == 0
                and t[m.end() :].startswith(". ")
                or t[max(0, m.start() - 2) : m.start()] == "问题"
            ):
                item["status"] = "enumeration"
            elif n in ("-1", "-2", "-3", "-4") and n in other[lua]:
                item.update(status="implementation constant", source=lua)
            elif (
                n in ("200", "202", "403", "409")
                and n in other[controller]
                and not re.search(r"(?:并发|线程|ms|毫秒)\s*$", t[: m.start()])
                and not re.match(r"\s*(?:个(?:工作)?线程|ms|毫秒)", t[m.end() :])
            ):
                item.update(status="possible HTTP status", source=controller)
            elif t.startswith("- [ ]"):
                item["status"] = "quiz distractor"
            elif (
                n in note_idx
                or n in report_idx
                or candidates
                or any(n in idx for idx in other.values())
            ):
                item["status"] = "candidate only"
            else:
                item["status"] = "no indexed source"
            item["evidence_key"] = n
            numbers.append(item)
    keys = {x["evidence_key"] for x in numbers + words}
    evidence = {
        k: dict(
            notes=note_idx[k],
            report=report_idx[k],
            raw=list(dict.fromkeys(raw[k])),
            other={s: idx[k] for s, idx in other.items() if idx[k]},
        )
        for k in sorted(keys)
    }
    ranking = sorted(
        (p for p in stats if p["kind"] == "prose"), key=lambda p: -p["mean_chars"]
    )[:5]
    problems = {
        "mismatches": [n for n in numbers if n["status"].endswith("mismatch")],
        "no_indexed_source": [n for n in numbers if n["status"] == "no indexed source"],
        "needs_context_review": [
            [n["pid"], n["number"]] for n in numbers if n["status"] == "candidate only"
        ],
        "excerpt_differences": [
            x for x in code if x["status"] not in ("exact", "no path")
        ],
    }
    return dict(
        problems=problems,
        report_checks=compare_report(tables),
        sha256=hashlib.sha256(source.encode()).hexdigest(),
        paragraphs=stats,
        terms=terminology(ps),
        excerpts=code,
        table_checks=checks,
        numbers=numbers,
        chinese_candidates=words,
        evidence=evidence,
        top5=ranking,
    )


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("chapter", type=Path)
    ap.add_argument("--out", type=Path, required=True)
    a = ap.parse_args()
    save(a.out, run(a.chapter.read_text()))
