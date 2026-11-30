"""Build the two splits deterministically. Evidence is emitted with its announcement wording."""

import argparse
from collections import Counter
from datetime import date, timedelta
from decimal import Decimal
import hashlib
import json
from pathlib import Path
import random

ROOT = Path(__file__).resolve().parent
SEED = 12407
FULLWIDTH = str.maketrans("0123456789", "０１２３４５６７８９")
COUNTS = {20: "二十", 30: "三十", 40: "四十", 50: "五十", 60: "六十", 70: "七十"}
FAULTS = [
    "registrationClosesAt",
    "skuQuantity",
    "skuPrice",
    "paymentWindowMinutes",
    "skuName",
]


def render_item(split, i, rng, copy, revisions):
    frozen = split == "frozen"
    bad = i % 2 == 1
    fault = FAULTS[(i // 2) % len(FAULTS)] if bad else None
    day = date(2027, 1, 2) + timedelta(days=rng.randrange(320))
    close = day + timedelta(days=2)
    draw = close + timedelta(days=1)
    tags, injected = [], []

    def change(field, sku, configured, announced):
        injected.append(
            dict(
                field=field,
                sku=sku,
                configured=str(configured),
                announced=str(announced),
            )
        )

    def dt(day, hour):
        return f"{day}T{hour:02}:00"

    def pair(value, quote):
        return dict(value=value, quote=quote)

    def clock_text(d, h):
        if not frozen:
            return f"{d.month}/{d.day} {h}:00"
        if i % 3 == 0:
            return f"{d.month}月{d.day}日{'上午' if h < 12 else '晚间'}{h if h < 12 else h - 12}点"
        return f"{d.month:02}.{d.day:02} {h:02}时整"

    def digits(text):
        return text.translate(FULLWIDTH) if frozen and i % 4 == 0 else text

    close_hour = 20 if fault == FAULTS[0] else 21
    if fault == FAULTS[0]:
        change(fault, None, dt(close, 21), dt(close, close_hour))
    times = {
        "open": digits(clock_text(day, 9)),
        "close": digits(clock_text(close, close_hour)),
        "draw": digits(clock_text(draw, 10)),
    }
    if frozen and i % 3 == 0:
        tags.append("twelve_hour")
    if frozen and i % 4 == 0:
        tags.append("fullwidth_digits")
    if frozen and i % 3 == 1:
        times["draw"] = "收签截止的次日上午十点整"
        tags.append("relative_date")
    if frozen and i < len(revisions):
        tags.append("hand_edited")
    truth = {
        key: pair(dt(d, h)[5:], times[label])
        for key, d, h, label in [
            ("registrationOpensAt", day, 9, "open"),
            ("registrationClosesAt", close, close_hour, "close"),
            ("drawAt", draw, 10, "draw"),
        ]
    }
    truth.update(perUserLimit=None, skus=[])
    payment = rng.choice([15, 30, 45, 60])
    second_fault = bad and i % 9 == 0
    pay = payment + 15 if fault == FAULTS[3] or second_fault else payment
    if pay != payment:
        change("paymentWindowMinutes", None, payment, pay)
    pay_text = copy["pay"].format(pay=digits(str(pay)))
    truth["paymentWindowMinutes"] = pair(pay, pay_text)
    if not bad and i % 4 == 0:
        pay_text, truth["paymentWindowMinutes"] = "", None
        tags.append("missing_optional")
    config_skus, sku_text = [], []
    names = rng.sample(copy["names"], 2 if i % 3 != 2 else 1)
    if len(names) > 1:
        tags.append("multi_sku")
    for j, name in enumerate(names):
        quota, price = (
            rng.choice(list(COUNTS)),
            rng.choice([1299, 2500, 7650, 8990, 12000]),
        )
        n = (
            ("霜椽特别款" if frozen else "锡铃")
            if j == 0 and fault == "skuName"
            else name
        )
        q = quota + 10 if j == 0 and fault == "skuQuantity" else quota
        p = price + 500 if j == 0 and fault == "skuPrice" else price
        if n != name:
            change("skuName", n, name, n)
        if q != quota:
            change("skuQuantity", n, quota, q)
        if p != price:
            change("skuPrice", n, Decimal(price) / 100, Decimal(p) / 100)
        config_skus.append(dict(name=name, quota=quota, priceCents=price))
        chinese = frozen and i % 3 == 2
        qty = COUNTS.get(q, "八十") if chinese else digits(str(q))
        if chinese and "chinese_numerals" not in tags:
            tags.append("chinese_numerals")
        yuan = f"{Decimal(p) / 100:.2f}"
        sku_text.append(copy["item"].format(name=n, quantity=qty, price=digits(yuan)))
        truth["skus"].append(
            dict(
                name=pair(n, n),
                quantity=pair(q, qty + ("只" if frozen else "件")),
                priceYuan=pair(yuan, digits(yuan) + "元"),
            )
        )
    layout_index = i % len(copy["layouts"])
    body = (
        copy["layouts"][layout_index]
        .replace("\\n", "\n")
        .format(**times, skus="\n".join(sku_text), pay=pay_text)
        .strip()
    )
    if "hand_edited" in tags:
        body += "\n" + revisions[i]
    if frozen and layout_index in (1, 3):
        tags.append("table" if layout_index == 1 else "list")
    if frozen and layout_index == 2:
        truth["perUserLimit"] = pair(1, "可投一次报名表")
    return dict(
        id=("F" if frozen else "D") + f"-{i + 1:04}",
        split=split,
        label="INCONSISTENT" if bad else "CONSISTENT",
        today=str(day - timedelta(days=3)),
        config=dict(
            opensAt=dt(day, 9) + ":00.000+08:00",
            closesAt=dt(close, 21) + ":00.000+08:00",
            drawAt=dt(draw, 10) + ":00.000+08:00",
            paymentWindowMinutes=payment,
            skus=config_skus,
        ),
        announcement=dict(
            title=rng.choice(copy["series"]) + " " + rng.choice(copy["opening"]),
            body=body,
        ),
        injected=injected,
        truth=truth,
        tags=tags,
        source=f"template:{split}/t{layout_index + 1:02}",
    )


def digest(data):
    return hashlib.sha256(data).hexdigest()


def build(seed, dest):
    rng = random.Random(seed)
    dest.mkdir(parents=True, exist_ok=True)
    manifest = dict(
        seed=seed,
        method="gen_announcements.py + handwritten.jsonl",
        frozenDate="2026-12-01" if seed == SEED else None,
        files={},
    )
    for split, size in [("dev", 30), ("frozen", 105)]:
        read = lambda name: json.loads((ROOT / "templates" / split / name).read_text())
        revisions = read("revisions.json") if split == "frozen" else []
        copy = read("copy.json")
        rows = [render_item(split, i, rng, copy, revisions) for i in range(size)]
        if split == "frozen":
            rows.extend(
                map(json.loads, (ROOT / "handwritten.jsonl").read_text().splitlines())
            )
        for r in rows:
            text = r["announcement"]["title"] + "\n" + r["announcement"]["body"]
            for delimiter in ["<<<正文开始>>>", "<<<正文结束>>>"]:
                text = text.replace(delimiter, "<<<已移除>>>")
            r["promptKey"] = digest(text.encode())
        assert len({r["promptKey"] for r in rows}) == len(rows)
        data = "".join(
            json.dumps(r, ensure_ascii=False, separators=(",", ":")) + "\n"
            for r in rows
        ).encode()
        name = split + ".jsonl"
        (dest / name).write_bytes(data)
        manifest["files"][name] = dict(
            sha256=digest(data),
            count=len(rows),
            labels=Counter(r["label"] for r in rows),
            tags=Counter(t for r in rows for t in r["tags"]),
            injections=Counter(f["field"] for r in rows for f in r["injected"]),
        )
    manifest["spotCheck"] = (
        json.loads((ROOT / "audit.json").read_text())
        if seed == SEED
        else {"ids": [], "review": "非冻结种子，样本尚未抽查"}
    )
    (dest / "MANIFEST.json").write_text(
        json.dumps(manifest, ensure_ascii=False, indent=2) + "\n"
    )


if __name__ == "__main__":
    p = argparse.ArgumentParser()
    p.add_argument("--seed", type=int, default=SEED)
    p.add_argument("--out", type=Path, default=ROOT)
    a = p.parse_args()
    build(a.seed, a.out)
