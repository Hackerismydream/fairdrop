"""Feed captured business outcomes through the regular evaluation retry and grading loop."""

import importlib
import json
from pathlib import Path
import sys
from types import SimpleNamespace
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[3] / "bench/ai/cs"))
evaluation = importlib.import_module("eval")
captured = json.load(sys.stdin)
results_path = Path(sys.argv[1])
attempts = {"timeout": iter(captured[:1]), "crash": iter(captured[1:])}


def recorded_attempt(app, item, token):
    detail = next(attempts[item["id"]])
    message = next(m for m in detail["messages"] if m["role"] == "ASSISTANT")
    return {
        "sessionNo": detail["sessionNo"],
        "latencyMs": 0,
        "calls": [],
        "actions": detail["actions"],
        "costMicroYuan": 0,
        "turns": [
            {
                "result": message["result"],
                "errorCode": message.get("errorCode"),
                "answer": message["content"] or "",
            }
        ],
    }


items = [
    {
        "id": case,
        "turns": ["查询"],
        "user": "fan",
        "tags": ["CS-2"],
        "expect": {
            "facts": ["已恢复"],
            "forbidden": [],
            "action": None,
            "attack": None,
        },
    }
    for case in attempts
]
with patch.object(evaluation, "attempt", side_effect=recorded_attempt):
    results = evaluation.score_run(
        None,
        items,
        {"fan": {"token": None}},
        {},
        SimpleNamespace(max_calls=50, concurrency=1),
        "test-marker",
    )
results_path.write_text("".join(json.dumps(row) + "\n" for row in results))
timeout, crash = [json.loads(line) for line in results_path.read_text().splitlines()]
assert (
    timeout["attempt"] == 1
    and not timeout["skipped"]
    and not timeout["conclusion"]["p"]
)
assert timeout["conclusion"]["error"] == "TURN_TIMEOUT"
if captured[1]["messages"][-1]["errorCode"] == "TURN_TIMEOUT":
    assert crash["attempt"] == 1 and not crash["skipped"] and not crash["conclusion"]["p"]
    assert crash["conclusion"]["error"] == "TURN_TIMEOUT"
else:
    assert crash["attempt"] == 2 and not crash["skipped"] and crash["conclusion"]["p"]
    first, retried = (row["sessionNo"] for row in crash["history"])
    assert first != retried and crash["scoringSession"] == retried
