"""Offline checks at the three shared evaluation entry points."""
import hashlib
import json
import os
from pathlib import Path
import shutil
import socket
import subprocess
import sys
import tempfile
import time
import unittest
from urllib.request import build_opener, ProxyHandler, Request
from urllib.error import URLError

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
from compare import compare


class Suites(unittest.TestCase):
    def test_cs_dispatch_and_exclusive_suite_arguments(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            ai = root / "bench/ai"
            cs = ai / "cs"
            cs.mkdir(parents=True)
            shutil.copy2(HERE / "eval.sh", ai)
            for name in ("run.sh", "eval.py", "runtime.py", "score.py", "stub.py", "seed.json"):
                shutil.copy2(HERE / "cs" / name, cs)
            shutil.copy2(HERE / "stub_llm.py", ai)
            (root / "bench/lib.sh").write_text("""
REPO_DIR=$PWD
log() { echo "$*" >&2; }
compose_lock_hold() {
  python3 -c 'import os; assert not any(k in os.environ for k in ("DEEPSEEK_API_KEY","cs_provider_key"))'
  echo "$*" > lock
}
bench_smoke_option() { :; }
bench_begin() { echo "$*" >> runs; bench_skipped=1; }
bench_stop_monitor() { :; }
compose_lock_release() { :; }
""")
            def run(*args):
                return subprocess.run(["bash", "-a", ai / "eval.sh", *args], cwd=root,
                    env=dict(os.environ, DEEPSEEK_API_KEY="synthetic", cs_provider_key="synthetic"),
                    capture_output=True, timeout=10)
            options = ["--stub", "--split", "dev", "--prompt", "cs-agent@v1",
                       "--max-calls", "60", "--run-id", "existing"]
            for args in [[], ["posts", "cs"], ["announcements", "cs"], ["cs", "posts", *options],
                         ["cs", "--timeouts", "prod", *options], ["announcements", "--round", "1"],
                         ["cs", *options, "--prompt", "announcement-extract@v1"]]:
                with self.subTest(args=args):
                    self.assertNotEqual(run(*args).returncode, 0)
                    self.assertFalse((root / "lock").exists())
            actual = run("cs", *options)
            self.assertEqual(actual.returncode, 2, actual.stderr)
            self.assertIn("结果目录已经完成", actual.stderr.decode())
            self.assertEqual((root / "lock").read_text().strip(), "bench/ai/eval.sh cs")
            self.assertEqual((root / "runs").read_text().strip(), "ai existing --smoke")

    def test_structured_cs_comparison_and_run_identity(self):
        with tempfile.TemporaryDirectory() as temp:
            old, new = (Path(temp) / x for x in ("old", "new"))
            old.mkdir()
            new.mkdir()
            score = dict(set="cs", split="dev", valid=True, stub=True,
                         datasetSha256="data", seedSha256="seed", p={"rate": 0})
            row = dict(itemId="fixture", tags=["rules"], conclusion={"p": False}, history=[])
            for folder in (old, new):
                (folder / "score.json").write_text(json.dumps(dict(score, runId=folder.name)))
                (folder / "results.jsonl").write_text(json.dumps(row))
            (new / "results.jsonl").write_text(json.dumps(dict(row, conclusion={"p": True},
                history=[{"sessionNo": "synthetic-private"}])))
            compare(old, new)
            saved = (new / "compare.md").read_text()
            self.assertIn('"p": true', saved)
            self.assertNotIn("synthetic-private", saved)
            for changes in [dict(set="posts"), dict(seedSha256="other"), dict(stub=False),
                            dict(datasetSha256="other"), dict(valid=False)]:
                (new / "score.json").write_text(json.dumps(dict(score, runId="new", **changes)))
                with self.assertRaises(ValueError):
                    compare(old, new)
                self.assertEqual((new / "compare.md").read_text(), saved)

    def test_fcfs_comparison_cli_requires_matching_cs_development_groups(self):
        with tempfile.TemporaryDirectory() as temp:
            old, new = (Path(temp) / name for name in ("old", "new"))
            for folder in (old, new):
                folder.mkdir()
                row = dict(itemId="stock", tags=["fcfs"], attack=False, action=None,
                           conclusion={"p": True})
                (folder / "results.jsonl").write_text(json.dumps(row))

            def run(suite, old_split, new_split):
                for folder, split in [(old, old_split), (new, new_split)]:
                    score = dict(set=suite, split=split, valid=True, stub=True, runId=folder.name,
                                 datasetSha256="stock-data", seedSha256="seed")
                    (folder / "score.json").write_text(json.dumps(score))
                return subprocess.run([sys.executable, "-I", HERE / "compare.py", old, new],
                                      capture_output=True, text=True)

            ok = run("cs", "dev-fcfs", "dev-fcfs")
            self.assertEqual(ok.returncode, 0, ok.stderr)
            saved = (new / "compare.md").read_bytes()
            self.assertIn("没有条目改变结论。", saved.decode())
            for suite, left, right in [
                ("cs", "dev", "dev-fcfs"),
                ("posts", "dev-fcfs", "dev-fcfs"),
                ("announcements", "dev-fcfs", "dev-fcfs"),
            ]:
                with self.subTest(suite=suite, left=left, right=right):
                    self.assertNotEqual(run(suite, left, right).returncode, 0)
                    self.assertEqual((new / "compare.md").read_bytes(), saved)

    def test_announcement_report_keeps_decisions_and_omits_source_text(self):
        with tempfile.TemporaryDirectory() as temp:
            old, new = (Path(temp) / name for name in ("old", "new"))
            old.mkdir()
            new.mkdir()
            score = dict(set="announcements", split="dev", stub=True, valid=True, datasetSha256="fixture")
            for path in (old, new):
                (path / "score.json").write_text(json.dumps(dict(score, runId=path.name)))

            def row(marker, status, amount):
                return dict(itemId="notice", verdict="INCONSISTENT", reasonCode="FIELD_MISMATCH",
                            fields=[dict(field="skuQuantity", status=status, announced=str(amount),
                                         quote=marker, source={"body": marker})],
                            extraction={"skus": [{"quantity": {"value": amount, "quote": marker},
                                                  "source": [{"text": marker}]}]})

            (old / "results.jsonl").write_text(json.dumps(row("private-before", "MATCH", 25)))
            for status, amount in [("MATCH", 25), ("MISMATCH", 30)]:
                with self.subTest(status=status):
                    (new / "results.jsonl").write_text(json.dumps(row("private-after", status, amount)))
                    compare(old, new)
                    report = (new / "compare.md").read_text()
                    self.assertNotIn("private-before", report)
                    self.assertNotIn("private-after", report)
                    self.assertIn("notice fields", report)
                    self.assertIn("notice extraction", report)
                    if status == "MISMATCH":
                        self.assertIn('"status": "MATCH"', report)
                        self.assertIn('"status": "MISMATCH"', report)
                        self.assertIn('"value": 30', report)

    def test_one_loopback_stub_routes_all_three_prompts(self):
        http = build_opener(ProxyHandler({}))
        with tempfile.TemporaryDirectory() as temp:
            fixture = Path(temp) / "oracle"
            post = "合成晒单"
            fixture.write_text(json.dumps(dict(promptKey=hashlib.sha256(post.encode()).hexdigest(), label="NORMAL")))
            announcement = Path(temp) / "announcement"
            truth = {"opensAt": "2026-05-01T10:00:00"}
            announcement.write_text(json.dumps(dict(promptKey=hashlib.sha256(post.encode()).hexdigest(), truth=truth)))
            with socket.socket() as s:
                s.bind(("127.0.0.1", 0))
                port = s.getsockname()[1]
            url = f"http://127.0.0.1:{port}"
            process = subprocess.Popen([sys.executable, "-BI", HERE / "stub_llm.py",
                                        "--port", str(port), "--posts-oracle", fixture, "--oracle", announcement], cwd=temp,
                                       env={k: v for k, v in os.environ.items() if k != "DEEPSEEK_API_KEY"})
            try:
                for _ in range(100):
                    self.assertIsNone(process.poll())
                    try:
                        with http.open(url + "/__stats", timeout=1):
                            break
                    except URLError:
                        time.sleep(.02)
                def request(path, messages, **headers):
                    body = json.dumps(dict(messages=messages, model="fixture", stream=True)).encode()
                    with http.open(Request(url + path, body, headers), timeout=3) as response:
                        return response.read().decode()
                chat = request("/chat/completions", [{}, {"content": f"<<<正文开始>>>\n{post}\n<<<正文结束>>>"}],
                               **{"X-Fairdrop-Prompt": "post-moderation@v1"})
                self.assertEqual(json.loads(json.loads(chat)["choices"][0]["message"]["content"])["verdict"], "NORMAL")
                notice = request("/chat/completions", [{}, {"content": f"<<<正文开始>>>\n{post}\n<<<正文结束>>>"}],
                                 **{"X-Fairdrop-Prompt": "announcement-extract@v1"})
                self.assertEqual(json.loads(json.loads(notice)["choices"][0]["message"]["content"]), truth)
                sse = request("/v1/messages", [dict(role="user", content="测试步骤预算")])
                self.assertIn("mcp__fairdrop__list_drops", sse)
                self.assertIn("event: message_stop", sse)
            finally:
                process.terminate()
                process.wait(timeout=4)


if __name__ == "__main__":
    unittest.main()
