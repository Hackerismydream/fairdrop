"""Pilot or frozen bank, three independent trials per cell, IDs only to graders."""

import argparse
import hashlib
import random
from concurrent.futures import ThreadPoolExecutor

from common import CHAPTER, Path, json, paragraphs, save
from model import PARAMS, PRIVATE, SYSTEM, call

ROLE = "你是只会 Java 语法、读过本课前九章的校招生。"
CONTROL = (
    ROLE
    + '手头没有本章正文。按已有知识逐题作答，不知道就写不知道。返回 {"answers":{"题号":[{"step":"一句可核验的理由或答案","refs":[]}]}}。'
)
READ = ROLE + (
    "仅凭给定正文逐题回答，每个简短理由或结论给依据段号；找不到依据时 refs 留空。"
    '返回 {"answers":{"题号":[{"step":"理由或答案","refs":["P1"]}]},"stuck":[{"pid":"P1","why":"词没讲、少了一步或歧义的具体原因"}],"notes":["自己的简短阅读笔记，涵盖全章机制"]}。'
)
RECALL = (
    ROLE
    + '已经合上正文，眼前只有你自己的阅读笔记。用自己的话给同学讲本章核心机制。返回 {"retelling":"..."}。'
)
GRADE = (
    "依据每题 rubric 逐点判定语义正确性。每项只能给 0 或 1，缺失或数字错误给 0。"
    "对每道题的每个 step 分别核验所引原段是否支持整步，没引、引错、缺前提给 false。只用所附原段。"
    '返回 {"items":{"题号":{"points":[0,1],"supported":[false,true]}}}。points 与 rubric 等长，supported 与 steps 等长。'
)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument(
        "--sealed",
        action="store_true",
        help="Write full results inside private temp directory only",
    )
    ap.add_argument("--bank", type=Path, required=True)
    ap.add_argument(
        "--control-from",
        type=Path,
        help="Reuse the frozen bank and baseline control calls for a paired comparison",
    )
    ap.add_argument("--chapter", type=Path, default=CHAPTER)
    ap.add_argument("--out", type=Path, required=True)
    a = ap.parse_args()
    bank = json.loads(a.bank.read_text())
    questions = {q["id"]: q["question"] for q in bank}
    if not bank or len(questions) != len(bank) or any(not q["rubric"] for q in bank):
        raise ValueError("invalid question bank")
    source = a.chapter.read_text()
    book = {
        p["id"]: p["text"] + "".join("\n" + "\n".join(b["lines"]) for b in p["blocks"])
        for p in paragraphs(source)
    }

    # A table row is only interpretable with its column labels. Include those
    # labels as context when grading a row citation, without crediting other rows.
    header = None
    row_headers = {}
    for p in paragraphs(source):
        if p["kind"] != "row":
            header = None
        elif header is None:
            header = p["id"]
        else:
            row_headers[p["id"]] = header

    def trial(i, opened):
        tag = f"{i}-{int(opened)}"
        res, _ = call(
            "read-" + tag,
            READ if opened else CONTROL,
            dict(questions=questions, chapter=book)
            if opened
            else dict(questions=questions),
        )
        answers = res["answers"]
        if answers.keys() != questions.keys() or any(
            not steps for steps in answers.values()
        ):
            raise ValueError("incomplete answers")
        citations = {
            ref for steps in answers.values() for s in steps for ref in s["refs"]
        }
        stuck = res["stuck"] if opened else []
        if any(x["pid"] not in book or not x["why"] for x in stuck):
            raise ValueError("invalid stuck paragraph")
        retelling = (
            call("recall-" + tag, RECALL, res["notes"])[0]["retelling"]
            if opened
            else None
        )
        label = random.Random(i).choice("ABCDEF")  # Unrelated to edition.
        grades, _ = call(
            "grade-" + tag,
            GRADE,
            dict(
                label=label,
                questions=bank,
                steps=answers,
                excerpts={
                    p: ((book[row_headers[p]] + "\n") if p in row_headers else "")
                    + book[p]
                    for p in citations
                    if p in book and opened
                },
            ),
        )
        marks = grades["items"]
        if marks.keys() != questions.keys():
            raise ValueError("incomplete grades")
        for q in bank:
            k = q["id"]
            pts = marks[k]["points"]
            supported = marks[k]["supported"]
            if (
                len(pts) != len(q["rubric"])
                or not set(pts) <= {0, 1}
                or len(supported) != len(answers[k])
                or any(type(x) is not bool for x in supported)
            ):
                raise ValueError("invalid grades")
            marks[k]["gaps"] = [
                j + 1
                for j, s in enumerate(answers[k])
                if not supported[j]
                or not s["refs"]
                or any(p not in book for p in s["refs"])
            ]
        return dict(
            trial=i,
            label=label,
            answers=answers,
            marks=marks,
            stuck=stuck,
            retelling=retelling,
        )

    with ThreadPoolExecutor(max_workers=3) as pool:
        if a.control_from:
            prior = json.loads(a.control_from.read_text())
            if (
                prior["bank"] != bank
                or prior["params"] != PARAMS
                or prior["prompts"]["control"] != CONTROL
                or prior["prompts"]["grade"] != GRADE
            ):
                raise ValueError("control bank, model, or grading protocol changed")
            controls = prior["control"]
            if len(controls) != 3:
                raise ValueError("expected three baseline controls")
        else:
            controls = list(pool.map(lambda i: trial(i, False), range(1, 4)))
        opened = list(pool.map(lambda i: trial(i, True), range(1, 4)))
    excluded = [
        k for k in questions if any(all(t["marks"][k]["points"]) for t in controls)
    ]
    rows = []
    for t in opened:
        kept = [t["marks"][k] for k in questions if k not in excluded]
        score = sum(sum(m["points"]) for m in kept if not m["gaps"])
        total = sum(len(m["points"]) for m in kept)
        rows.append(score / total if total else None)
    destination = PRIVATE / "sealed-result.json" if a.sealed else a.out
    save(
        destination,
        dict(
            params=PARAMS,
            prompts=dict(
                system=SYSTEM, control=CONTROL, read=READ, recall=RECALL, grade=GRADE
            ),
            chapter_sha256=hashlib.sha256(source.encode()).hexdigest(),
            bank=bank,
            control=controls,
            open_book=opened,
            excluded=excluded,
            grounded_fraction=rows,
            range=[min(rows), max(rows)] if rows[0] is not None else None,
        ),
    )
    if a.sealed:
        save(
            a.out,
            dict(
                bank_sha256=hashlib.sha256(a.bank.read_bytes()).hexdigest(),
                model=PARAMS,
                grounded_fraction=rows,
            ),
        )
    print(destination, rows, "private", PRIVATE)


if __name__ == "__main__":
    main()
