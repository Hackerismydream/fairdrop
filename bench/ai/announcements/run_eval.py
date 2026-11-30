"""Invoke the bench endpoint once per item and gateway call key."""

from datetime import date
import hashlib
import json
from pathlib import Path
import sys
from urllib.request import Request, build_opener, ProxyHandler

ROOT = Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT))
from score import score
from eval_common import evaluate, rows, write_json


def run(split, run_id, concurrency, cap, prompt, port, token_path, folder, stub):
    folder = Path(folder)
    token = Path(token_path).read_text().strip()
    base = f"http://127.0.0.1:{int(port)}"
    http = build_opener(ProxyHandler({}))

    def api(path, payload=None):
        req = Request(
            base + path,
            None if payload is None else json.dumps(payload).encode(),
            headers={
                "Authorization": "Bearer " + token,
                "Content-Type": "application/json",
            },
        )
        with http.open(req, timeout=190) as res:
            return json.load(res)

    prompt_id, version = prompt.split("@")
    features = api("/api/admin/ai/features")
    feature = next(
        f for f in features["features"] if f["feature"] == "ANNOUNCEMENT_CHECK"
    )
    active = next(p for p in features["prompts"] if p["promptId"] == prompt_id)
    if active["version"] != version:
        raise ValueError("运行中的提示词版本与评测参数不一致")
    dataset = ROOT / (split + ".jsonl")
    digest = hashlib.sha256(dataset.read_bytes()).hexdigest()
    if (
        digest
        != json.loads((ROOT / "MANIFEST.json").read_text())["files"][dataset.name][
            "sha256"
        ]
    ):
        raise ValueError("评测文件哈希不符")
    meta = dict(
        set="announcements",
        split=split,
        concurrency=int(concurrency),
        runId=run_id,
        promptId=prompt_id,
        promptVersion=version,
        promptSha256=active["sha256"],
        model=feature["model"],
        priceChecked="2026-11-30",
        datasetSha256=digest,
        stub=stub == "1",
    )
    write_json(folder / "metadata.json", meta)
    with (folder / "build.txt").open("a") as f:
        print(json.dumps(meta, ensure_ascii=False), file=f)
    if split == "frozen" and stub != "1":
        with (ROOT / "RUNS.md").open("a") as f:
            print(f"| {date.today()} | {prompt} | {run_id} | 冻结集评测 |", file=f)

    def send(item, attempt):
        return api(
            "/api/admin/bench/ai/announcement-eval",
            dict(
                runId=run_id,
                itemId=item["id"],
                attempt=attempt,
                today=item["today"],
                config=item["config"],
                **item["announcement"],
            ),
        )

    items = rows(dataset)
    results = evaluate(items, send, version, int(concurrency), int(cap), 4)
    (folder / "results.jsonl").write_text(
        "".join(json.dumps(r, ensure_ascii=False) + "\n" for r in results)
    )
    report = score(meta, items, results)
    write_json(folder / "score.json", report)
    print(
        f"items={len(items)} skipped={len(report['skipped'])} reusedCalls={report['reusedCalls']} valid={report['valid']}"
    )
    return 0 if report["valid"] else 1


if __name__ == "__main__":
    sys.exit(run(*sys.argv[1:]))
