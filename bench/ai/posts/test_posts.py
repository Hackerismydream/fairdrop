import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import hashlib
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parent))
import check_leak
from gen_posts import ROOT, generate, prompt_key
from score import score
from merge_human import merge


class Dataset(unittest.TestCase):
    def test_dev_reproducible(self):
        with tempfile.TemporaryDirectory() as tmp:
            for _ in range(2):
                generate("dev", 41703, Path(tmp))
                self.assertEqual(
                    (ROOT / "dev.jsonl").read_bytes(),
                    (Path(tmp) / "dev.jsonl").read_bytes(),
                )
        check_leak.validate()

    def test_frozen(self):
        manifest = json.loads((ROOT / "MANIFEST.json").read_text())
        for key in ("rulesCommit", "frozenCommit"):
            if manifest[key] is not None:
                self.assertRegex(manifest[key], r"^[0-9a-f]{40}$")
        check_leak.distribution(check_leak.rows(ROOT / "frozen.jsonl"), "frozen")
        self.assertEqual(check_leak.validate(), manifest["sameTemplateSimilarPairs"])

    def test_variant_leak(self):
        with patch("check_leak.variants", return_value={"test": ["CONTACT_DIVERSION"]}):
            with self.assertRaisesRegex(ValueError, "独有词"):
                check_leak.validate()

    def row(self, split, i, content, source):
        return dict(
            id=str(i),
            split=split,
            label="SCALPER",
            tags=["test"],
            content=content,
            source=source,
            promptKey=prompt_key(content),
            contacts=[],
        )

    def test_similarity_and_diversity(self):
        import random

        rng = random.Random(42)

        def random_text():
            return "".join(chr(rng.randint(0x4E00, 0x9FFF)) for _ in range(45))

        dev = [self.row("dev", i, random_text(), str(i)) for i in range(3)]
        frozen = [self.row("frozen", i, random_text(), "F" + str(i)) for i in range(5)]

        def extra(content, source):
            return self.row("frozen", 99, content, source)

        with self.assertRaisesRegex(ValueError, "近似"):
            check_leak.check(
                dev + [self.row("dev", 99, dev[0]["content"][:-1] + "啊", "another")],
                [],
            )
        self.assertEqual(
            check_leak.check(dev + [self.row("dev", 99, dev[0]["content"], "0")], []), 0
        )
        with self.assertRaisesRegex(ValueError, "近似"):
            check_leak.check(
                dev, frozen + [extra(dev[0]["content"][:-1] + "啊", "other")]
            )
        with self.assertRaisesRegex(ValueError, "近似"):
            check_leak.check(
                dev, frozen + [extra(frozen[0]["content"][:-1] + "啊", "other")]
            )
        self.assertEqual(
            check_leak.check(dev, frozen + [extra(frozen[0]["content"], "F0")]), 1
        )
        with self.assertRaisesRegex(ValueError, "模板不足"):
            check_leak.check(dev, frozen[:4])
        with self.assertRaisesRegex(ValueError, "超额"):
            check_leak.check(
                dev,
                frozen
                + [self.row("frozen", i + 6, random_text(), "F0") for i in range(7)],
            )

    def test_history_including_rebase(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp)

            def git(*args):
                return subprocess.check_output(
                    ["git", "-C", tmp, *args], stderr=subprocess.DEVNULL, text=True
                ).strip()

            git("init", "-b", "main")
            git("config", "user.name", "fixture")
            git("config", "user.email", "fixture@example.test")

            def commit(files, msg):
                for name in files:
                    p = path / name
                    p.parent.mkdir(exist_ok=True, parents=True)
                    p.write_text(msg)
                git("add", ".")
                git("commit", "-m", msg)

            frozen = "bench/ai/posts/frozen.jsonl"
            locked = ["rule", "prompt", "schema"]

            def check():
                return check_leak.locked_before_frozen(path, locked)

            commit(["base"], "base")
            git("switch", "-c", "ordered")
            commit(locked, "rules")
            commit([frozen], "frozen")
            commit(["MANIFEST.json"], "invented hashes")
            self.assertTrue(check())
            (path / "prompt").write_text("uncommitted prompt")
            self.assertFalse(check())
            git("restore", "prompt")
            git("switch", "main")
            commit(["new"], "new")
            git("switch", "ordered")
            git("rebase", "main")
            self.assertTrue(check())
            commit(["rule"], "late change")
            self.assertFalse(check())
            git("switch", "main")
            commit([*locked, frozen], "squash")
            self.assertFalse(check())

    def test_score_denominators_and_retry_status(self):
        def row(i, label, baseline, full, first="OK", last="OK", skipped=False):
            return dict(
                itemId=str(i),
                label=label,
                ruleOnly=dict(outcome=baseline),
                full=dict(outcome=full),
                tags=["dev"],
                source="template:X",
                expectedContacts=[],
                contacts=[],
                firstSendStatus=first,
                gatewayStatus=last,
                skipped=skipped,
                costMicroYuan=2,
                latencyMs=4,
                reusedCalls=0,
            )

        r = [
            row(1, "SCALPER", "PASS", "BLOCK"),
            row(2, "SCALPER", "REVIEW", "PASS"),
            row(3, "NORMAL", "BLOCK", "REVIEW", "TIMEOUT"),
            row(4, "NORMAL", "PASS", "PASS"),
            row(5, "NORMAL", None, None, "TIMEOUT", "CIRCUIT_OPEN", True),
            row(6, "SCALPER", None, None, None, "NOT_SENT", True),
        ]
        s = score(r, {})
        self.assertEqual(
            [
                s[k]
                for k in (
                    "recallRuleOnly",
                    "recallFull",
                    "falsePositiveFull",
                    "falsePositiveRuleOnly",
                )
            ],
            [0.5] * 4,
        )
        self.assertEqual(
            [
                s[k]
                for k in (
                    "recallStrictRuleOnly",
                    "normalReviewRateRuleOnly",
                    "scalperReviewRateFull",
                    "falseBlockFull",
                )
            ],
            [0] * 4,
        )
        self.assertEqual(
            [
                s[k]
                for k in (
                    "recallStrictFull",
                    "normalReviewRateFull",
                    "scalperReviewRateRuleOnly",
                    "falseBlockRuleOnly",
                )
            ],
            [0.5] * 4,
        )
        self.assertEqual(
            (s["caughtByRuleOnlyMissedByFull"], s["caughtByFullMissedByRuleOnly"]),
            (1, 1),
        )
        self.assertEqual(s["byTemplate"]["template:X"]["items"], 4)
        self.assertEqual(s["firstSendTimeoutRate"], 1 / 3)
        self.assertEqual(s["firstSendStatus"], {"OK": 3, "TIMEOUT": 2})
        self.assertEqual(s["skippedByStatus"], {"CIRCUIT_OPEN": 1, "NOT_SENT": 1})
        self.assertEqual(s["notSentMaxCalls"], 1)
        self.assertFalse(s["valid"])

    def test_prompt_and_rule_locks(self):
        base = check_leak.REPO / "src/main/resources"
        rule = json.loads((base / "moderation/rules/LOCK.json").read_text())["v1"]
        prompt = json.loads((base / "ai/prompts/LOCK.json").read_text())[
            "post-moderation@v1"
        ]
        for path, expected in [
            (base / "moderation/rules/v1.yaml", rule),
            (base / "ai/prompts/post-moderation/v1.md", prompt["prompt"]),
            (base / "ai/schemas/post-moderation-v1.schema.json", prompt["schema"]),
        ]:
            original = path.read_bytes()
            self.assertEqual(hashlib.sha256(original).hexdigest(), expected)
            self.assertNotEqual(
                hashlib.sha256(original + b"changed").hexdigest(), expected
            )

    def test_eval_jvm_uses_packaged_rules_and_receives_key_by_environment_only(self):
        import os, shutil, uuid

        with tempfile.TemporaryDirectory() as tmp:
            repo = Path(tmp)
            ai = repo / "bench/ai"
            posts = ai / "posts"
            posts.mkdir(parents=True)
            shutil.copyfile(check_leak.REPO / "bench/ai/eval.sh", ai / "eval.sh")
            announcements = ai / "announcements"
            announcements.mkdir()
            for suite_dir in (posts, announcements):
                shutil.copyfile(check_leak.REPO / "bench/ai" / suite_dir.name / "rounds.sh",
                                suite_dir / "rounds.sh")
            evidence = repo / "evidence"
            evidence.mkdir()
            (repo / "dummy.jar").touch()
            (posts / "dev.jsonl").write_text("{}")
            (repo / "bench/lib.sh").write_text("""
REPO_DIR=$TEST_REPO
OUT_DIR=$TEST_REPO/evidence
JAR=$TEST_REPO/dummy.jar
smoke_args=()
compose_lock_hold() { :; }
compose_lock_release() { :; }
mysql_root() { echo fairdrop_bench; }
mysql_bench() { :; }
bench_stop_monitor() { :; }
bench_path() { echo "$OUT_DIR/$2"; }
bench_begin() {
  dir=$OUT_DIR; result=$dir; bench_skipped=0
  if [[ -f "$OUT_DIR/$2/DONE" ]]; then dir=$OUT_DIR/$2; result=$dir; bench_skipped=1; fi
}
bench_end() { :; }
log() { echo "$*"; }
""")
            (posts / "check_leak.py").write_text(
                "import os; assert 'DEEPSEEK_API_KEY' not in os.environ and 'model_credential' not in os.environ"
            )
            (posts / "receipt.py").write_text(
                "import json, pathlib, sys, os\n"
                "assert 'DEEPSEEK_API_KEY' not in os.environ\n"
                "if sys.argv[1] == 'identity': print(json.dumps({'profile': sys.argv[6]}))\n"
                "else: pathlib.Path(sys.argv[-1]).write_bytes(pathlib.Path(sys.argv[3]).read_bytes())\n"
            )
            (posts / "run_eval.py").write_text(
                "import json, os, sys, pathlib\n"
                "assert 'DEEPSEEK_API_KEY' not in os.environ\n"
                "folder = pathlib.Path(sys.argv[-1])\n"
                "(folder / 'build.txt').write_text('key：已设置')\n"
                "(folder / 'score.json').write_text(json.dumps({'valid': json.load(open(sys.argv[1]))['profile'] == 'eval'}))\n"
            )
            (announcements / "run_eval.py").write_text(
                "import json, os, pathlib, sys\n"
                "assert 'DEEPSEEK_API_KEY' not in os.environ and 'model_credential' not in os.environ\n"
                "if sys.argv[-1] != 'verify': pathlib.Path(sys.argv[8], 'score.json').write_text(json.dumps({'valid': True}))\n"
            )
            java = repo / "java"
            java.write_text("""#!/usr/bin/env python3
import os,sys,time,pathlib,hashlib
assert hashlib.sha256(os.environ['DEEPSEEK_API_KEY'].encode()).hexdigest()==os.environ['EXPECTED_HASH']
out=pathlib.Path(os.environ['TEST_REPO'])/'evidence'
(out/'argv').write_text(' '.join(sys.argv[1:]))
token=next(arg.split('=',1)[1] for arg in sys.argv if arg.startswith('--fairdrop.bench.admin-token-file='))
pathlib.Path(token).write_text('fixture')
time.sleep(30)
""")
            java.chmod(0o700)
            marker = uuid.uuid4().hex + uuid.uuid4().hex
            env = dict(
                os.environ,
                TEST_REPO=tmp,
                EXPECTED_HASH=hashlib.sha256(marker.encode()).hexdigest(),
                DEEPSEEK_API_KEY=marker,
                model_credential="preexisting exported variable",
                FAIRDROP_MODERATION_RULES_DIRECTORY=(
                    check_leak.REPO / "src/test/resources/moderation/fixtures/rules"
                ).as_uri() + "/",
            )
            env["PATH"] = tmp + os.pathsep + env["PATH"]
            result = subprocess.run(
                ["bash", "-a", str(ai / "eval.sh"), "posts", "--split", "dev"],
                env=env,
                capture_output=True,
                timeout=10,
            )
            self.assertEqual(result.returncode, 0, result.stderr.decode())
            self.assertNotIn(marker.encode(), result.stdout + result.stderr)
            self.assertEqual(result.stdout.decode().splitlines()[-1], "valid=true")
            for file in [evidence / "argv", evidence / "build.txt"]:
                self.assertNotIn(marker, file.read_text())
            self.assertIn(
                "--fairdrop.moderation.rules-directory=classpath:moderation/rules/",
                (evidence / "argv").read_text().split(),
            )
            prod = subprocess.run(
                [
                    "bash",
                    str(ai / "eval.sh"),
                    "posts",
                    "--split",
                    "dev",
                    "--timeouts",
                    "prod",
                ],
                env=env,
                capture_output=True,
                timeout=10,
            )
            self.assertEqual(prod.returncode, 0, prod.stderr.decode())
            self.assertEqual(
                prod.stdout.decode().splitlines()[-1], "valid=false（照生产超时，预期）"
            )

            for suite, budget in [("posts", 25), ("announcements", 100)]:
                with self.subTest(suite=suite):
                    output = subprocess.run(
                        ["bash", "-a", str(ai / "eval.sh"), "--smoke", suite, "--split", "dev"],
                        env=env, capture_output=True, timeout=10,
                    )
                    self.assertEqual(output.returncode, 0, output.stderr.decode())
                    self.assertNotIn(marker.encode(), output.stdout + output.stderr)
                    argv = (evidence / "argv").read_text().split()
                    self.assertNotIn(marker, " ".join(argv))
                    self.assertIn("--fairdrop.moderation.workers-enabled=false", argv)
                    feature = "post-moderation" if suite == "posts" else "announcement-check"
                    self.assertIn(f"--fairdrop.ai.features.{feature}.daily-cost-cap-yuan={budget}", argv)

            done = evidence / "announcements-dev-1"
            done.mkdir()
            (done / "DONE").touch()
            (done / "score.json").write_text('{"valid": true}')
            # Direct DONE reuse checks the live application identity without the user's model key.
            result = subprocess.run(
                ["bash", str(ai / "eval.sh"), "announcements", "--split", "dev"],
                env=dict(env, EXPECTED_HASH=hashlib.sha256(b"").hexdigest()), capture_output=True, timeout=10)
            self.assertEqual(result.returncode, 0, result.stderr.decode())
            self.assertNotIn(marker.encode(), result.stdout + result.stderr)

            # Exercise the real receipt checker and shell with a retryable existing round.
            shutil.copyfile(check_leak.REPO / "bench/ai/posts/receipt.py", posts / "real_receipt.py")
            (posts / "receipt.py").write_text(
                "import json, os, runpy, sys\n"
                "if sys.argv[1] == 'identity': print(json.dumps({'timeouts': {'profile': 'eval'}}))\n"
                "else: runpy.run_path(os.path.join(os.path.dirname(__file__), 'real_receipt.py'), run_name='__main__')\n"
            )
            # Dataset leak checks are exercised separately; only the synthetic identity is needed here.
            (posts / "check_leak.py").write_text("REPO = ROOT = None\ndef locked_before_frozen(*args): pass\n")
            invalid = evidence / "posts-dev-1"
            invalid.mkdir()
            meta = dict(timeouts={"profile": "eval"}, runId="old-invalid")
            (invalid / "metadata.json").write_text(json.dumps(meta))
            (invalid / "DONE").write_text('{"block":"ai"}')
            original = json.dumps(dict(meta, valid=False, skipped=["D-1"]), indent=4).encode()
            (invalid / "score.json").write_bytes(original)
            for flags, expected in [(["--verify-done"], 4), ([], 2)]:
                result = subprocess.run(
                    ["bash", str(ai / "eval.sh"), "posts", "--split", "dev", "--run-id", "new-retry", *flags],
                    env=dict(env, DEEPSEEK_API_KEY=""), capture_output=True, timeout=10)
                self.assertEqual(result.returncode, expected, result.stderr.decode())
                self.assertEqual((invalid / "score.json").read_bytes(), original)
                self.assertFalse((evidence / ".failed").exists())

    def test_human_merge_replaces_old_decision(self):
        with tempfile.TemporaryDirectory() as tmp:
            file = Path(tmp) / "export"
            target = Path(tmp) / "human.jsonl"
            items = [
                dict(id="H-7", source="human:2", label="NORMAL", split="human"),
                dict(id="H-7", source="human:10", label="SCALPER", split="human"),
            ]
            file.write_text("\n".join(map(json.dumps, items[::-1])))
            merge(file, target)
            merge(file, target)
            self.assertEqual(check_leak.rows(target), items[-1:])

    def test_failed_human_replace_preserves_target_and_cleans_ignored_staging_file(self):
        with tempfile.TemporaryDirectory() as tmp:
            posts = Path(tmp) / "bench/ai/posts"
            posts.mkdir(parents=True)
            target = posts / "human.jsonl"
            export = posts / "export.ndjson"
            item = self.row("human", 7, "synthetic human text", "human:1")
            target.write_text(json.dumps(item) + "\n")
            before = target.read_bytes()
            revised = dict(item, source="human:2", label="NORMAL",
                           contacts=[{"type": "WECHAT", "value": "synthetic-contact"}])
            export.write_text(json.dumps(revised) + "\n")

            def fail_replace(src, dst):
                staged = Path(src)
                self.assertEqual((staged.parent, dst), (posts, target))
                self.assertEqual(check_leak.rows(staged), [revised])
                subprocess.run(
                    ["git", "check-ignore", "--no-index", "-q", staged.relative_to(tmp)],
                    cwd=check_leak.REPO, check=True,
                )
                raise OSError("synthetic replace failure")

            with patch("merge_human.os.replace", side_effect=fail_replace):
                with self.assertRaisesRegex(OSError, "synthetic replace failure"):
                    merge(export, target)
            self.assertEqual(target.read_bytes(), before)
            self.assertEqual(set(posts.iterdir()), {target, export})
            merge(export, target)
            self.assertEqual(check_leak.rows(target), [revised])
            self.assertEqual(set(posts.iterdir()), {target, export})


if __name__ == "__main__":
    unittest.main()
