"""离线验证中断续跑和指标缺失，无需启动中间件。"""
import contextlib
import io
import json
import os
import pathlib
import subprocess
import sys
import tempfile
import unittest
from types import SimpleNamespace
from unittest.mock import patch

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import hostcheck
import schedule
import summarize


class ScaffoldTest(unittest.TestCase):
    def test_other_cpu_excludes_local_processes_in_addition_to_defaults(self):
        processes = ("101 1 10.0 bin/System Console\n"
                     "102 1 20.0 bin/Local Editor\n"
                     "103 1 30.0 bin/Local Editor Helper")
        with tempfile.TemporaryDirectory() as tmp, patch.object(hostcheck, "HERE", pathlib.Path(tmp)), \
                patch.object(hostcheck, "output", return_value=processes), \
                patch.dict(hostcheck.CONF, ALLOW_NAMES="System Console"), \
                patch.object(os, "getpid", return_value=100), patch.dict(os.environ, BENCH_ROOT_PID="100"):
            self.assertEqual(hostcheck.other_cpu(), 50)
            (pathlib.Path(tmp) / "hostcheck.local.conf").write_text("Local Editor\n")
            self.assertEqual(hostcheck.other_cpu(), 30)

    def test_resume_replays_interrupted_pair_before_skipping_completed_pair(self):
        group = next(schedule.mode_groups(["SYNC_DB", "BROKER_CONFIRM"], [50], 1, 100))
        options = SimpleNamespace(smoke=False, warmup=20, cooldown=0)
        with tempfile.TemporaryDirectory() as tmp, patch.dict(os.environ, BENCH_WINDOW="w"):
            root = pathlib.Path(tmp)
            calls = []

            def run(cmd, **kwargs):
                if cmd[0].name == "mode-run.sh":
                    calls.append(cmd[1])
                    if len(calls) == 2:
                        raise subprocess.CalledProcessError(1, cmd)
                    p = root / "modes" / cmd[2]
                    p.mkdir()
                    (p / "DONE").write_text('{"otherCpuMean": 0}')
                return subprocess.CompletedProcess(cmd, 0)

            with patch.object(subprocess, "run", side_effect=run):
                with self.assertRaises(subprocess.CalledProcessError):
                    schedule.execute(group, root, options, {})
                schedule.execute(group, root, options, {})
                schedule.execute(group, root, options, {})
            self.assertEqual(calls, ["SYNC_DB", "BROKER_CONFIRM", "SYNC_DB", "BROKER_CONFIRM"])
            self.assertEqual(len(list((root / "modes/.rejected").glob("*/*/DONE"))), 1)

    def test_clock_exception_requires_both_local_window_and_explicit_smoke(self):
        cases = [("w1", [], 3), ("local-check", [], 3), ("local-check", ["--smoke"], 0)]
        with patch.object(hostcheck, "Mysql"), patch.object(hostcheck, "clock", return_value=False):
            for window, flags, expected in cases:
                with self.subTest(window=window, flags=flags), patch.dict(os.environ, BENCH_WINDOW=window), \
                        patch.object(sys, "argv", ["hostcheck", "--clock", *flags]), \
                        contextlib.redirect_stdout(io.StringIO()) as log:
                    self.assertEqual(hostcheck.main(), expected)
                    self.assertIn("时钟超限，不作数", log.getvalue())
            with patch.dict(os.environ, BENCH_WINDOW="w1"), patch.object(sys, "argv", ["hostcheck", "--clock", "--smoke"]), \
                    contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit) as error:
                hostcheck.main()
            self.assertEqual(error.exception.code, 2)

    def test_missing_round_and_failed_invariant_leave_a_traceable_index(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = pathlib.Path(tmp)
            root = base / "results/local-fixture"
            paths = ["drill/mode-r1", "drill/mode-r2"]
            for name in paths:
                p = root / name
                p.mkdir(parents=True)
                (p / "DONE").write_text(json.dumps({"clockExceeded": name == paths[1]}))
                (p / "summary.json").write_text('{"reconcile":{"lost":0}}')
            (root / "window.json").write_text(json.dumps(dict(planned=paths, end="done")))
            spec = {"confirm": [{"glob": "drill/mode-r*/summary.json",
                                 "metrics": {"丢人": ["reconcile.lost", "all-zero"]}}]}
            (base / "resume-metrics.yaml").write_text(json.dumps(spec))
            with patch.object(summarize, "RESULTS", base / "results"), contextlib.redirect_stderr(io.StringIO()):
                self.assertEqual(summarize.window_index(root), 0)
                self.assertIn("时钟超限，不作数。涉及运行：[drill/mode-r2]", (root / "INDEX.md").read_text())
                (root / paths[0] / "summary.json").write_text('{"reconcile":{"lost":1}}')
                self.assertEqual(summarize.window_index(root), 1)
                self.assertIn("all-zero 未成立", (root / "INDEX.md").read_text())
                (root / paths[1] / "summary.json").unlink()
                self.assertEqual(summarize.window_index(root), 1)
                self.assertIn("drill/mode-r2/summary.json reconcile.lost 读取失败", (root / "INDEX.md").read_text())


if __name__ == "__main__":
    unittest.main()
