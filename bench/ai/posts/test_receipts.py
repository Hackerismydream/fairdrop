import contextlib
import io
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

HERE = Path(__file__).resolve().parent
sys.path[:0] = [str(HERE), str(HERE.parent), str(HERE.parents[1])]
from compare import compare
import receipt
import run_eval
import summarize


def write(path, value):
    path.write_text(json.dumps(value))


class Receipts(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name) / "results/named"
        self.folder = self.root / "ai/posts-frozen-2"
        self.folder.mkdir(parents=True)
        self.meta = dict(set="posts", split="frozen", runId="run2", model="fixture",
                         stub=False, datasetSha256="a"*64, commit="b"*40, jarSha256="c"*64,
                         rulesSha256="1"*64, promptSha256="2"*64, schemaSha256="3"*64,
                         maxCalls=800, concurrency=4, lockedBeforeFrozen=True,
                         timeouts=dict(profile="eval", attemptTimeoutMs=10000, deadlineMs=20000))
        self.publish(self.folder, self.meta)

    def publish(self, folder, meta, **changes):
        folder.mkdir(exist_ok=True)
        write(folder / "metadata.json", meta)
        score = dict(meta, valid=True, reusedCalls=0, skipped=[], items=350, recallFull=.75)
        write(folder / "score.json", dict(score, **changes))
        write(folder / "DONE", dict(block="ai", clockExceeded=False))

    def test_done_requires_matching_inputs_and_honors_explicit_run_id(self):
        for field, value in dict(set="announcements", split="human", stub=True, timeouts={},
                datasetSha256="d", jarSha256="e", commit="f", model="new", promptSha256="g",
                schemaSha256="h", rulesSha256="i", maxCalls=1, concurrency=1, runId="next").items():
            with self.subTest(field=field), self.assertRaises(ValueError):
                receipt.prepare(self.folder, dict(self.meta, **{field: value}), True)
        receipt.prepare(self.folder, dict(self.meta, runId="auto"), False)
        receipt.prepare(self.folder, self.meta, True)
        # 缺失身份的旧回执无法作证。旧轮次仍可原样核查。
        write(self.folder / "metadata.json", dict(runId="run2"))
        with self.assertRaises(ValueError):
            receipt.prepare(self.folder, self.meta, True)
        self.assertTrue((self.folder / "DONE").exists())

    def test_retry_preserves_failed_original_and_successful_siblings(self):
        sibling = self.folder.with_name("posts-frozen-1")
        self.publish(sibling, dict(self.meta, runId="first"))
        self.publish(self.folder, self.meta, valid=False, skipped=["F-fixture"])
        original = (self.folder / "score.json").read_bytes()
        for previous_id in ("run2", "first"):
            with self.assertRaises(ValueError):
                receipt.prepare(self.folder, dict(self.meta, runId=previous_id), True)
        retry = dict(self.meta, runId="replacement")
        self.assertTrue(receipt.prepare(self.folder, retry, True, archive_invalid=False))
        with self.assertRaisesRegex(ValueError, "maxCalls"):
            receipt.prepare(self.folder, dict(retry, maxCalls=1), True)
        self.assertEqual((self.folder / "score.json").read_bytes(), original)
        self.assertFalse((self.folder.parent / ".failed").exists())
        receipt.prepare(self.folder, retry, True)
        self.assertEqual(next(self.folder.parent.glob(".failed/*/*/score.json")).read_bytes(), original)
        self.publish(self.folder, retry)
        receipt.prepare(self.folder, retry, True)
        receipt.prepare(sibling, dict(self.meta, runId="first"), True)
        with self.assertRaises(ValueError):
            receipt.prepare(self.folder.with_name("posts-frozen-3"), self.meta, True)

    def test_formal_index_publishes_only_complete_matching_real_trio(self):
        registry = {"posts": [dict(glob="ai/posts-frozen-*/score.json", formalPostsRounds=True,
                                   metrics={"recall": ["recallFull", "range"]})]}
        write(self.root.parent.parent / "resume-metrics.yaml", registry)
        names = [f"ai/posts-frozen-{n}" for n in range(1, 4)]
        def index(expected):
            with patch.object(summarize, "RESULTS", self.root.parent), contextlib.redirect_stderr(io.StringIO()):
                self.assertEqual(summarize.window_index(self.root), 0 if expected else 1)
            self.assertEqual("0.75–0.75" in (self.root/"INDEX.md").read_text(), expected)
        for i, name in enumerate(names, 1):
            folder = self.root / name
            self.publish(folder, dict(self.meta, runId=f"run{i}"))
            write(folder.parent / (".group-" + folder.name + ".json"),
                  dict(complete=True, spec=dict(runs=[dict(block="ai", name=folder.name)])))
            write(self.root / "window.json", dict(end="complete", planned=names[:i],
                  commit=self.meta["commit"], jarSha256=self.meta["jarSha256"]))
            if i == 1:
                self.publish(folder, dict(self.meta, stub=True))
                index(False)
                self.publish(folder, dict(self.meta, runId="run1"))
        index(True)
        for changes in [dict(stub=True), dict(valid=False), dict(runId="run1"),
                        dict(reusedCalls=1), dict(skipped=["f"]), dict(datasetSha256="d"*64),
                        dict(lockedBeforeFrozen=False), dict(timeouts=dict(profile="prod"))]:
            with self.subTest(changes=changes):
                self.publish(self.folder, dict(self.meta, **{k:v for k,v in changes.items() if k in self.meta}),
                             **{k:v for k,v in changes.items() if k not in self.meta})
                index(False)

    def test_compare_checks_data_identity_and_withholds_contact_values(self):
        newer = self.folder.with_name("posts-frozen-3")
        meta = dict(self.meta, runId="fresh")
        self.publish(newer, meta)
        row = dict(itemId="F-example", label="NORMAL", contacts=[])
        write(self.folder / "results.jsonl", row)
        marker = "synthetic-contact"
        write(newer / "results.jsonl", dict(row, contacts=[dict(type="WECHAT", value=marker)]))
        compare(self.folder, newer)
        report = (newer / "compare.md").read_text()
        self.assertIn("F-example", report)
        self.assertNotIn(marker, report)
        self.publish(newer, dict(meta, datasetSha256="d"*64))
        with self.assertRaises(ValueError):
            compare(self.folder, newer)
        self.publish(newer, meta)
        write(newer / "results.jsonl", dict(row, label="SCALPER"))
        with self.assertRaises(ValueError):
            compare(self.folder, newer)

    def test_human_contacts_never_written_to_published_partial_or_archived_detail(self):
        work = self.root.parent.parent
        (work / "token").write_text("fixture")
        number = "138" + "0000" + "1234"
        response = dict(ruleOnly=dict(outcome="PASS"), full=dict(outcome="PASS"),
                        contacts=[dict(type="PHONE", value=number)])
        data = dict(id="H-1", label="NORMAL", tags=["fixture"], source="human:1", contacts=[],
                    kind="POST", content="fixture " + number)
        write(work / "data", data)
        for archive, status in [("", "OK"), (".failed", "TIMEOUT"), (".rejected", "OK")]:
            folder = self.root / "ai/posts-human-1.partial"
            folder.mkdir()
            meta = dict(self.meta, split="human", maxCalls=2, promptVersion="v1",
                        lockedBeforeFrozen=None)
            reply = dict(response, aiCall=dict(attempts=1, status=status))
            with patch("run_eval.build_opener") as http:
                http.return_value.open.side_effect = lambda *args, **kwargs: io.BytesIO(json.dumps(reply).encode())
                rc = run_eval.run(meta, work / "data", 1, work / "token", folder)
            self.assertEqual(rc, int(status != "OK"))
            dest = self.root / "ai" / archive / "attempt" / "posts-human-1" if archive else folder.with_suffix("")
            dest.parent.mkdir(parents=True, exist_ok=True)
            folder.rename(dest)
            self.assertFalse(any(number in p.read_text() for p in dest.iterdir()))
            self.assertEqual(json.loads((dest/"score.json").read_text())["phoneRestore"]["extra"], int(status == "OK"))
            tracked = Path("bench/results/named") / dest.relative_to(self.root)
            self.assertEqual(subprocess.run(["git","check-ignore","--no-index","-q",tracked/"results.jsonl"],
                                            cwd=receipt.REPO).returncode, 0)
            self.assertEqual(subprocess.run(["git","check-ignore","--no-index","-q",tracked/"score.json"],
                                            cwd=receipt.REPO).returncode, 1)


if __name__ == "__main__":
    unittest.main()
