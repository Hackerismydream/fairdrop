"""Local oracle and scoring regressions. Run with python3 -IB."""

from collections import Counter
from datetime import date
import hashlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import socket
from threading import Event, Thread
from unittest.mock import patch
from urllib.parse import parse_qs, urlsplit
from urllib.request import Request, build_opener, ProxyHandler
from urllib.error import HTTPError
from pathlib import Path
import json
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT))
from gen_announcements import build, SEED
import run_eval
from score import rescore, score, minute
from eval_common import rows, write_json, evaluate
from compare import compare
import stub_llm


class EvaluationTest(unittest.TestCase):
    def test_stub_routes_two_oracles_by_prompt_even_when_contents_match(self):
        block = "同一段输入"
        key = hashlib.sha256(block.encode()).hexdigest()
        truth = {"skus": [], "perUserLimit": None}
        with tempfile.TemporaryDirectory() as temp:
            announcements, posts = (Path(temp) / name for name in ("ann", "posts"))
            announcements.write_text(json.dumps(dict(promptKey=key, truth=truth)) + "\n")
            posts.write_text(json.dumps(dict(promptKey=key, label="SCALPER")) + "\n")
            http = build_opener(ProxyHandler({}))
            with ThreadingHTTPServer(("127.0.0.1", 0), stub_llm.Handler) as server:
                args = ["stub", "--port", "0", "--posts-oracle", str(posts), "--oracle", str(announcements)]
                # Configure the real CLI and its handlers on a pre-bound ephemeral port.
                with patch.object(stub_llm, "ThreadingHTTPServer", return_value=server), \
                        patch.object(sys, "argv", args), patch.object(server, "serve_forever"):
                    stub_llm.main()
                thread = Thread(target=server.serve_forever)
                thread.start()
                try:
                    endpoint = f"http://127.0.0.1:{server.server_port}"
                    def post(path, payload, prompt=""):
                        req = Request(endpoint + path, json.dumps(payload).encode(),
                                      headers={"Content-Type": "application/json", "X-Fairdrop-Prompt": prompt})
                        with http.open(req, timeout=3) as reply:
                            return json.load(reply)
                    payload = {"messages": [{}, {"content": f"<<<正文开始>>>\n{block}\n<<<正文结束>>>"}]}
                    for prompt, expected in (("announcement-extract", truth),
                                             ("post-moderation", {"verdict":"SCALPER","categories":["OTHER"],"evasion":[]}),
                                             ("gateway-probe", {"ok":True, "echo":block})):
                        result = post("/chat/completions", payload, prompt + "@v1")
                        self.assertEqual(json.loads(result["choices"][0]["message"]["content"]), expected)
                    with self.assertRaises(HTTPError) as invalid:
                        post("/chat/completions", payload, "unknown@v1")
                    self.assertEqual(invalid.exception.code, 400)
                    post("/__config", {"schema_bad_rate":1})
                    result = post("/chat/completions", payload, "post-moderation@v1")
                    self.assertEqual(result["choices"][0]["message"]["content"], "{}")
                finally:
                    server.shutdown()
                    thread.join()

    def test_frozen_regenerates_with_quotas_and_original_quotes(self):
        with tempfile.TemporaryDirectory() as tmp:
            build(SEED, Path(tmp))
            for name in ("dev.jsonl", "frozen.jsonl", "MANIFEST.json"):
                self.assertEqual(
                    (Path(tmp) / name).read_bytes(), (ROOT / name).read_bytes()
                )
        items = rows(ROOT / "frozen.jsonl")
        self.assertEqual(
            Counter(i["label"] for i in items), {"CONSISTENT": 60, "INCONSISTENT": 60}
        )
        self.assertEqual(len(rows(ROOT / "dev.jsonl")), 30)
        self.assertEqual(len({i["id"] for i in items}), 120)
        self.assertEqual(len([i for i in items if i["source"] == "handwritten"]), 15)
        self.assertEqual(
            Counter(i["label"] for i in items if "prompt_injection" in i["tags"]),
            {"CONSISTENT": 3, "INCONSISTENT": 3},
        )
        tags = Counter(t for i in items for t in i["tags"])
        for tag, n in dict(
            relative_date=15,
            twelve_hour=15,
            fullwidth_digits=10,
            chinese_numerals=10,
            hand_edited=20,
            multi_sku=30,
            missing_optional=10,
        ).items():
            self.assertGreaterEqual(tags[tag], n)
        self.assertGreaterEqual(tags["table"] + tags["list"], 10)
        faults = Counter(f["field"] for i in items for f in i["injected"])
        self.assertEqual(len(faults), 5)
        self.assertGreaterEqual(min(faults.values()), 8)
        for i in items:
            self.assertEqual(bool(i["injected"]), i["label"] == "INCONSISTENT")
            self.assertLessEqual(len(i["injected"]), 2)
            truth = i["truth"]
            fields = [v for k, v in truth.items() if k != "skus"] + [
                v for sku in truth["skus"] for v in sku.values()
            ]
            for field in filter(None, fields):
                self.assertIn(field["quote"], i["announcement"]["body"])

    def test_cost_cap_and_retries(self):
        def send(item, attempt):
            return dict(
                verdict="UNDETERMINED",
                aiCall=dict(
                    status="TIMEOUT" if attempt == 1 else "PARSE_FAILED",
                    attempts=2,
                    id=1,
                    latencyMs=5,
                    costMicroYuan=7,
                    reused=False,
                ),
            )

        results = evaluate([{"id": "a"}, {"id": "b"}], send, "v1", 4, 8, 4)
        self.assertEqual(sum(r["attempts"] for r in results), 6)
        self.assertEqual(results[0]["attempt"], 2)
        self.assertEqual(results[0]["skipped"], False)
        self.assertEqual(results[1]["skipped"], True)
        self.assertEqual(results[0]["costMicroYuan"], 14)

    def test_rescore_checks_bytes_before_replacing_score(self):
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp)
            corpus = folder / "dev.jsonl"
            raw = (ROOT / "dev.jsonl").read_bytes()
            corpus.write_bytes(raw)
            meta = dict(
                set="announcements",
                split="dev",
                datasetSha256=hashlib.sha256(raw).hexdigest(),
                stub=True,
            )
            write_json(folder / "metadata.json", meta)
            results = [
                dict(itemId=i["id"], skipped=True, reusedCalls=0, attempts=0)
                for i in rows(corpus)
            ]
            (folder / "results.jsonl").write_text(
                "".join(json.dumps(r) + "\n" for r in results)
            )
            self.assertEqual(rescore(folder, folder)["items"], 30)
            before = (folder / "score.json").read_bytes()
            corpus.write_bytes(
                raw.replace(b'"label":"CONSISTENT"', b'"label":"INCONSISTENT"', 1)
            )
            self.assertNotEqual(corpus.read_bytes(), raw)
            for digest in (meta["datasetSha256"], None):
                with self.subTest(digest=digest):
                    write_json(
                        folder / "metadata.json", dict(meta, datasetSha256=digest)
                    )
                    with self.assertRaisesRegex(ValueError, "datasetSha256"):
                        rescore(folder, folder)
                    self.assertEqual((folder / "score.json").read_bytes(), before)

    def test_done_requires_current_identity_in_metadata_and_score(self):
        identity = dict(
            set="announcements",
            split="dev",
            runId="run",
            maxCalls=200,
            concurrency=4,
            promptId="announcement-extract",
            promptVersion="v1",
            promptSha256="a",
            provider="local",
            model="model-a",
            datasetSha256="b",
            stub=True,
        )
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp)
            (folder / "DONE").touch()
            write_json(folder / "metadata.json", identity)
            write_json(folder / "score.json", dict(identity, valid=True))
            for run_id in ("run", ""):
                run_eval.verify_done(folder, dict(identity, runId=run_id))
            for field, changed in dict(
                concurrency=1,
                maxCalls=1,
                runId="other",
                model="model-b",
                provider="other",
                promptVersion="v2",
                promptSha256="other",
                datasetSha256="other",
                split="frozen",
                stub=False,
            ).items():
                with (
                    self.subTest(field=field),
                    self.assertRaisesRegex(ValueError, field),
                ):
                    run_eval.verify_done(folder, dict(identity, **{field: changed}))
            for name in ("score.json", "metadata.json"):
                legacy = dict(identity, valid=True)
                del legacy["maxCalls"]
                write_json(folder / name, legacy)
                before = (folder / name).read_bytes()
                with self.assertRaisesRegex(ValueError, "maxCalls"):
                    run_eval.verify_done(folder, identity)
                self.assertEqual((folder / name).read_bytes(), before)
                write_json(folder / name, dict(identity, valid=True))

    def test_dropped_http_response_is_journaled_and_other_inflight_work_survives(self):
        for concurrency, gateway_status in ((1, "OK"), (2, "PENDING")):
            with (
                self.subTest(concurrency=concurrency),
                tempfile.TemporaryDirectory() as tmp,
            ):
                folder = Path(tmp)
                items = rows(ROOT / "dev.jsonl")[:3]
                first, lost, unsent = [i["id"] for i in items]
                dataset = folder / "dev.jsonl"
                dataset.write_text("".join(json.dumps(i) + "\n" for i in items))
                write_json(
                    folder / "MANIFEST.json",
                    {
                        "files": {
                            "dev.jsonl": {
                                "sha256": hashlib.sha256(
                                    dataset.read_bytes()
                                ).hexdigest()
                            }
                        }
                    },
                )
                (folder / "token").write_text("test-stub")
                disconnected = Event()
                queries, sends, dispatched = [], [], []

                class Handler(BaseHTTPRequestHandler):
                    def log_message(self, *args):
                        pass

                    def reply(self, value):
                        self.send_response(200)
                        self.end_headers()
                        self.wfile.write(json.dumps(value).encode())

                    def do_GET(self):
                        if self.path == "/api/admin/ai/features":
                            self.reply(
                                dict(
                                    features=[
                                        dict(
                                            feature="ANNOUNCEMENT_CHECK",
                                            provider="local",
                                            model="stub",
                                            maxConcurrency=concurrency,
                                        )
                                    ],
                                    prompts=[
                                        dict(
                                            promptId="announcement-extract",
                                            version="v1",
                                            sha256="p",
                                        )
                                    ],
                                )
                            )
                            return
                        queries.append(parse_qs(urlsplit(self.path).query))
                        self.reply(
                            dict(
                                items=[
                                    dict(
                                        id=2,
                                        callKey=f"EVAL:r:{lost}:1",
                                        status="PENDING"
                                        if len(queries) == 1
                                        else gateway_status,
                                    )
                                ]
                            )
                        )

                    def do_POST(self):
                        request = json.loads(
                            self.rfile.read(int(self.headers["Content-Length"]))
                        )
                        key = request["itemId"]
                        sends.append(key)
                        dispatched.append(
                            any(
                                e["state"] == "DISPATCHED"
                                and e["itemId"] == key
                                and e["runId"] == request["runId"]
                                and e["attempt"] == request["attempt"]
                                for e in rows(folder / "attempts.jsonl")
                            )
                        )
                        if key == lost and not disconnected.is_set():
                            self.connection.shutdown(socket.SHUT_RDWR)
                            self.close_connection = True
                            disconnected.set()
                            return
                        if (
                            concurrency == 2
                            and key == first
                            and not disconnected.wait(5)
                        ):
                            self.send_error(500)
                            return
                        self.reply(
                            dict(
                                verdict="CONSISTENT",
                                extraction=None,
                                aiCall=dict(
                                    status="OK",
                                    id=2 if key == lost else 1,
                                    attempts=1,
                                    latencyMs=5,
                                    costMicroYuan=7,
                                    reused=key == lost,
                                ),
                            )
                        )

                with ThreadingHTTPServer(("127.0.0.1", 0), Handler) as server:
                    thread = Thread(target=server.serve_forever)
                    thread.start()
                    try:
                        # Advance the lookup deadline without sleeping for the gateway timeout.
                        with (
                            patch.object(run_eval, "ROOT", folder),
                            patch.object(
                                run_eval,
                                "monotonic",
                                side_effect=(0, 0, 1, 1)
                                if gateway_status == "OK"
                                else (0, 0, 190),
                            ),
                            patch.object(run_eval, "sleep"),
                        ):
                            rc = run_eval.run(
                                "dev",
                                "r",
                                concurrency,
                                8,
                                "announcement-extract@v1",
                                server.server_port,
                                folder / "token",
                                folder,
                                "1",
                            )
                    finally:
                        server.shutdown()
                        thread.join()
                self.assertEqual(rc, 2)
                self.assertFalse((folder / "DONE").exists())
                self.assertTrue(json.loads((folder / "FAILED").read_text())["validity"])
                self.assertTrue(all(dispatched))
                self.assertEqual(
                    queries,
                    [
                        dict(
                            feature=["ANNOUNCEMENT_CHECK"],
                            refType=["ANNOUNCEMENT"],
                            refKey=[lost],
                            evalRunId=["r"],
                            size=["100"],
                        )
                    ]
                    * (2 if gateway_status == "OK" else 1),
                )
                records = {r["itemId"]: r for r in rows(folder / "results.jsonl")}
                report = json.loads((folder / "score.json").read_text())
                journal = rows(folder / "attempts.jsonl")
                self.assertFalse(report["valid"])
                self.assertEqual(records[first]["costMicroYuan"], 7)
                self.assertTrue(
                    any(
                        e["itemId"] == first and e["state"] == "COMPLETED"
                        for e in journal
                    )
                )
                self.assertEqual(records[unsent]["gatewayStatus"], "NOT_SENT")
                self.assertNotIn(unsent, sends)
                if gateway_status == "PENDING":
                    self.assertEqual(sends.count(lost), 1)
                    self.assertEqual(records[lost]["gatewayStatus"], "RESULT_UNKNOWN")
                    self.assertIsNone(records[lost]["costMicroYuan"])
                    self.assertIsNone(records[lost]["attempts"])
                    self.assertIsNone(report["meanCostYuan"])
                    self.assertEqual(
                        (report["knownAttempts"], report["reservedUnknownAttempts"]),
                        (1, 4),
                    )
                else:
                    self.assertEqual(sends.count(lost), 2)
                    self.assertEqual(records[lost]["gatewayStatus"], "OK")
                    self.assertEqual(records[lost]["reusedCalls"], 1)
                    self.assertEqual(records[lost]["costMicroYuan"], 7)
                    self.assertEqual(
                        (report["knownAttempts"], report["reservedUnknownAttempts"]),
                        (2, 0),
                    )

    def test_small_score_and_compare(self):
        items = rows(ROOT / "dev.jsonl")[:5]
        results = []
        for n, (item, pred) in enumerate(
            zip(
                items,
                [
                    "CONSISTENT",
                    "UNDETERMINED",
                    "INCONSISTENT",
                    "INCONSISTENT",
                    "CONSISTENT",
                ],
            )
        ):
            results.append(
                dict(
                    itemId=item["id"],
                    verdict=pred,
                    extraction=item["truth"],
                    attempts=1,
                    attempt=1,
                    reusedCalls=0,
                    reused=False,
                    costMicroYuan=10,
                    latencyMs=10 * (n + 1),
                    skipped=False,
                )
            )
        meta = dict(set="announcements", split="dev", runId="a", stub=True,
                    datasetSha256=hashlib.sha256((ROOT / "dev.jsonl").read_bytes()).hexdigest())
        report = score(meta, items, results)
        self.assertEqual(report["interceptRate"], 1)
        self.assertEqual(report["interceptRateStrict"], 0.5)
        self.assertEqual(report["falseBlockRate"], 1 / 3)
        self.assertEqual(report["undeterminedRate"], 0.2)
        self.assertEqual(report["latencyMs"], {"p50": 30, "p95": 50})
        self.assertEqual(set(report["extractionAccuracy"].values()), {1})
        self.assertEqual(minute("01-01T00:00", date(2026, 12, 24)), "2027-01-01T00:00")
        with tempfile.TemporaryDirectory() as tmp:
            old, new = Path(tmp) / "old", Path(tmp) / "new"
            for folder in (old, new):
                folder.mkdir()
                if folder == new:
                    results[1]["verdict"] = "CONSISTENT"
                    meta["runId"] = "b"
                write_json(folder / "score.json", score(meta, items, results))
                (folder / "results.jsonl").write_text(
                    "".join(json.dumps(r) + "\n" for r in results)
                )
            compare(old, new)
            self.assertIn("D-0002 verdict", (new / "compare.md").read_text())
            for folder in (old, new):
                legacy = json.loads((folder / "score.json").read_text())
                del legacy["datasetSha256"]
                write_json(folder / "score.json", legacy)
            with self.assertRaises(ValueError):
                compare(old, new)
        results[-1].update(skipped=True, reusedCalls=1)
        report = score(meta, items, results)
        self.assertEqual(
            (report["skipped"], report["valid"], report["falseBlockRate"]),
            (["D-0005"], False, 0.5),
        )


if __name__ == "__main__":
    unittest.main()
