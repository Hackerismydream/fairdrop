"""离线验证中断续跑和指标缺失，无需启动中间件。"""
import contextlib
import fnmatch
import io
import json
import os
import pathlib
import pty
import shutil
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
    def test_draw_window_requires_all_three_seeds_even_with_one_formal_round(self):
        block = schedule.BLOCKS["draw"]
        options = SimpleNamespace(rounds=1, users=100000, smoke=False)
        runs = [run for run, in block.plan(options)]
        self.assertEqual([(r.name, r.mode) for r in runs], [("seed-1", "s1"), ("seed-2", "s2"), ("seed-3", "s3")])
        for run in runs:
            self.assertEqual(block.command(run, options), ["draw-bench.sh", "--seed", run.mode, "--users", "100000"])
        options.users = 10000
        with self.assertRaises(SystemExit):
            list(block.plan(options))
        options.smoke = True
        smoke, = list(block.plan(options))
        self.assertEqual([r.mode for r in smoke], ["s1"])

    def test_draw_index_withholds_range_when_old_or_late_run_has_a_duration(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = pathlib.Path(tmp)
            root = base / "results/local-draw"
            run = root / "draw/seed-1"
            run.mkdir(parents=True)
            (run / "DONE").write_text("{}")
            registry = json.loads((schedule.HERE / "resume-metrics.yaml").read_text())
            (base / "resume-metrics.yaml").write_text(json.dumps({"draw-replay": registry["draw-replay"]}))
            summary = dict(seededToPublishedSeconds=5.383, replayVerified=True, commitBeforeRound=True, tamperDetected=True)
            with patch.object(summarize, "RESULTS", root.parent), contextlib.redirect_stderr(io.StringIO()):
                for flags, rc in [({}, 1), ({"hitOriginalRound": False}, 1), ({"hitOriginalRound": True}, 0)]:
                    (run / "summary.json").write_text(json.dumps(dict(summary, **flags)))
                    self.assertEqual(summarize.window_index(root), rc)
                    row = next(l for l in (root / "INDEX.md").read_text().splitlines() if "| range |" in l)
                    self.assertIn("失败" if rc else "5.383–5.383", row)

    def test_ai_window_rounds_and_scoped_credential(self):
        for smoke in (False, True):
            options = SimpleNamespace(smoke=smoke, rounds=1, warmup=20, cooldown=0)
            groups = list(schedule.BLOCKS["ai"].plan(options))
            rounds = range(1, 2 if smoke else 4)
            split = "dev" if smoke else "frozen"
            expected = ["gateway-drill-1", "moderation-drill-1"] + [f"posts-frozen-{i}" for i in rounds]
            expected += ["posts-prodtimeout-frozen-1"] + [f"announcements-{split}-{i}" for i in rounds]
            self.assertEqual([r.name for r, in groups], expected)
            marker = "synthetic-window-only"
            with tempfile.TemporaryDirectory() as tmp, patch.dict(os.environ, {"BENCH_WINDOW": "w"}, clear=True):
                root = pathlib.Path(tmp)
                for group in groups:
                    run, = group
                    def invoke(argv, **kwargs):
                        env = kwargs.get("env", os.environ)
                        eval_cmd = argv[0].name == "eval.sh"
                        verify = "--verify-done" in argv
                        expected_key = marker if eval_cmd and not smoke and not verify else None
                        self.assertEqual(env.get("DEEPSEEK_API_KEY"), expected_key)
                        self.assertNotIn(marker, str(argv))
                        if argv[0].name != "hostcheck.sh" and not verify:
                            dest = root / "ai" / env["BENCH_RUN_NAME"]
                            dest.mkdir()
                            (dest / "DONE").write_text('{"clockExceeded": false, "otherCpuMean": 0}')
                        if eval_cmd:
                            self.assertEqual(argv[1], run.mode)
                            self.assertEqual("--stub" in argv, smoke)
                            if run.mode == "posts":
                                self.assertEqual(argv[argv.index("--round")+1], run.name.split("-")[-1])
                                self.assertEqual(argv[argv.index("--timeouts")+1], "prod" if "prodtimeout" in run.name else "eval")
                            else:
                                self.assertEqual(argv[argv.index("--split")+1], split)
                                self.assertEqual(argv[argv.index("--max-calls")+1], "200")
                        elif "env" in kwargs:
                            self.assertEqual(argv[0].name, run.mode + ".sh")
                        return subprocess.CompletedProcess(argv, 0)
                    with patch.object(subprocess, "run", side_effect=invoke) as launched:
                        schedule.execute(group, root, options, {}, credential=marker)
                        launched.reset_mock()
                        schedule.execute(group, root, options, {}, credential=marker)
                        if run.mode in ("posts", "announcements"):
                            self.assertIn("--verify-done", launched.call_args.args[0])
                        else:
                            launched.assert_not_called()

    def test_completed_announcement_group_checks_live_conditions_on_resume(self):
        options = SimpleNamespace(rounds=1, smoke=True, warmup=1, cooldown=0)
        group = next(g for g in schedule.ai_runs(options) if g[0].mode == "announcements")
        with tempfile.TemporaryDirectory() as tmp, patch.dict(os.environ, {"BENCH_WINDOW": "local-test"}, clear=True):
            root = pathlib.Path(tmp)
            dest = schedule.run_path(root, group[0])

            def launch(args, **kwargs):
                if args[0].name == "eval.sh":
                    if "--verify-done" in args:
                        raise subprocess.CalledProcessError(1, args)
                    dest.mkdir()
                    (dest / "DONE").write_text('{"clockExceeded": false, "otherCpuMean": 0}')
                return subprocess.CompletedProcess(args, 0)

            with patch.object(subprocess, "run", side_effect=launch):
                schedule.execute(group, root, options, {})
                with self.assertRaises(subprocess.CalledProcessError) as error:
                    schedule.execute(group, root, options, {})
            self.assertIn("--verify-done", error.exception.cmd)
            self.assertTrue((dest / "DONE").exists())

    def test_interrupted_eval_recovers_original_before_sampling_or_loading_key(self):
        from unittest.mock import Mock
        options = SimpleNamespace(smoke=False, warmup=1, cooldown=0, rounds=1)
        for suite in ("announcements", "posts"):
            with self.subTest(suite=suite), tempfile.TemporaryDirectory() as tmp, patch.dict(
                    os.environ, {"BENCH_WINDOW": "recovery"}, clear=True):
                root = pathlib.Path(tmp)
                group = next(g for g in schedule.ai_runs(options) if g[0].mode == suite)
                path = schedule.run_path(root, group[0])
                receipt = path.parent / (".group-" + path.name + ".json")
                calls = []
                samples = []
                identity = dict(set=suite, runId="first-" + suite, maxCalls=800 if suite == "posts" else 200)
                original = json.dumps(dict(identity, valid=True), indent=4).encode() + b"\n"
                host = dict(clockExceeded=False, otherCpuMean=0)
                def launch(args, **kwargs):
                    if args[0].name == "hostcheck.sh":
                        if "--sample" in args:
                            samples.append(1)
                            return subprocess.CompletedProcess(args, 2 if len(samples) == 1 else 0)
                    elif "--verify-done" in args:
                        self.assertNotIn("DEEPSEEK_API_KEY", kwargs["env"])
                        if schedule.read(path / "metadata.json") != identity:
                            raise subprocess.CalledProcessError(1, args)
                    else:
                        self.assertEqual(kwargs["env"]["DEEPSEEK_API_KEY"], "synthetic-only")
                        calls.append(suite)
                        path.mkdir()
                        (path / "score.json").write_bytes(original)
                        schedule.write(path / "metadata.json", identity)
                        schedule.write(path / "DONE", host)
                    return subprocess.CompletedProcess(args, 0)

                def interrupt():
                    state = schedule.read(receipt)
                    schedule.write(receipt, dict(state, complete=False))

                with patch.object(subprocess, "run", side_effect=launch):
                    key = Mock(return_value="synthetic-only")
                    schedule.execute(group, root, options, {}, credential=key)
                    self.assertEqual(samples, [1, 1])
                    self.assertEqual(calls, [suite])
                    key.assert_called_once()
                    samples.clear()
                    calls.clear()
                    key = Mock(side_effect=AssertionError("read-only recovery accessed the credential"))
                    clock = Mock(side_effect=AssertionError("read-only recovery sampled the current host"))
                    interrupt()
                    archived = {p.name: p.read_bytes() for p in path.iterdir()}
                    schedule.execute(group, root, options, {}, block_clock=clock, credential=key)
                    self.assertTrue(schedule.read(receipt)["complete"])
                    self.assertEqual({p.name: p.read_bytes() for p in path.iterdir()}, archived)
                    self.assertEqual(schedule.read(path / "score.json")["runId"], identity["runId"])
                    self.assertFalse((path.parent / ".rejected").exists())

                    interrupt()
                    schedule.write(path / "metadata.json", dict(identity, maxCalls=1))
                    with self.assertRaises(subprocess.CalledProcessError):
                        schedule.execute(group, root, options, {}, block_clock=clock, credential=key)
                    self.assertFalse(schedule.read(receipt)["complete"])
                    self.assertEqual((path / "score.json").read_bytes(), original)
                    self.assertEqual(schedule.read(path / "metadata.json")["maxCalls"], 1)
                    schedule.write(path / "metadata.json", identity)
                    for bad in ({"otherCpuMean": 0}, dict(host, otherCpuMean=None)):
                        schedule.write(path / "DONE", bad)
                        with self.assertRaisesRegex(SystemExit, "原轮"):
                            schedule.execute(group, root, options, {}, block_clock=clock, credential=key)
                        self.assertFalse(schedule.read(receipt)["complete"])
                    self.assertEqual(calls, [])
                    self.assertEqual(samples, [])
                    key.assert_not_called()
                    clock.assert_not_called()

                    schedule.write(path / "DONE", dict(host, otherCpuMean=float(schedule.CONF["OTHER_CPU_MAX"]) + 1))
                    with self.assertRaisesRegex(SystemExit, "DEEPSEEK_API_KEY"):
                        schedule.execute(group, root, options, {})
                    self.assertTrue((path / "DONE").is_file())
                    schedule.execute(group, root, options, {}, credential="synthetic-only")
                    self.assertEqual(calls, [suite])
                    rejected, = path.parent.glob(".rejected/*/*/score.json")
                    self.assertEqual(rejected.read_bytes(), original)

    def test_invalid_posts_round_requires_the_original_host_evidence_before_retry(self):
        from unittest.mock import Mock
        options = SimpleNamespace(smoke=False, warmup=1, cooldown=0, rounds=1)
        group = next(g for g in schedule.ai_runs(options) if g[0].mode == "posts")
        runner = schedule.HERE / "ai/posts/receipt.py"
        invoke = subprocess.run
        for reason, host, rc, archive in [
                ("missing CPU", dict(clockExceeded=False), 1, None),
                ("clock exceeded", dict(clockExceeded=True, otherCpuMean=0), 3, ".rejected"),
                ("busy host", dict(clockExceeded=False, otherCpuMean=float(schedule.CONF["OTHER_CPU_MAX"]) + 1), 0, ".rejected"),
                ("eligible retry", dict(clockExceeded=False, otherCpuMean=0), 0, ".failed")]:
            with self.subTest(reason=reason), tempfile.TemporaryDirectory() as tmp, patch.dict(
                    os.environ, {"BENCH_WINDOW": "invalid-posts"}, clear=True):
                root = pathlib.Path(tmp)
                path = schedule.run_path(root, group[0])
                path.mkdir(parents=True)
                receipt = path.parent / (".group-" + path.name + ".json")
                spec = dict(build={}, runs=[schedule.asdict(group[0])], smoke=False, warmup=1, failover=None)
                schedule.write(receipt, dict(complete=False, spec=spec))
                identity = dict(set="posts", split="frozen", datasetSha256="f"*64, maxCalls=800,
                                timeouts=dict(profile="eval"))
                base = root / "request-identity.json"
                schedule.write(base, identity)
                meta = dict(identity, runId="original")
                schedule.write(path / "metadata.json", meta)
                schedule.write(path / "score.json", dict(meta, valid=False, skipped=["F-0001"], reusedCalls=0))
                schedule.write(path / "DONE", dict(block="ai", **host))
                original = {p.name: p.read_bytes() for p in path.iterdir()}
                dispatches = []
                key = Mock(return_value="synthetic-only")

                def launch(args, **kwargs):
                    if args[0].name != "eval.sh":
                        return subprocess.CompletedProcess(args, 0)
                    verify = "--verify-done" in args
                    env = kwargs["env"]
                    self.assertEqual(env.get("DEEPSEEK_API_KEY"), None if verify else "synthetic-only")
                    call = [sys.executable, "-BI", runner, "check" if verify else "prepare",
                            path, base, "replacement", "", root / "request.json"]
                    result = invoke(call, env=env, capture_output=True)
                    if verify:
                        self.assertEqual(result.returncode, 4, result.stderr)
                        if kwargs.get("check"):
                            result.check_returncode()
                        return result
                    result.check_returncode()
                    dispatches.append("replacement")
                    path.mkdir(exist_ok=True)
                    fresh = dict(identity, runId="replacement")
                    schedule.write(path / "metadata.json", fresh)
                    schedule.write(path / "score.json", dict(fresh, valid=True, skipped=[], reusedCalls=0))
                    schedule.write(path / "DONE", dict(block="ai", clockExceeded=False, otherCpuMean=0))
                    return subprocess.CompletedProcess(args, 0)

                with patch.object(subprocess, "run", side_effect=launch):
                    if rc:
                        with self.assertRaises(SystemExit) as error:
                            schedule.execute(group, root, options, {}, credential=key)
                        if rc == 3:
                            self.assertEqual(error.exception.code, 3)
                        else:
                            self.assertIn("原轮时钟或 CPU", str(error.exception))
                    else:
                        schedule.execute(group, root, options, {}, credential=key)
                self.assertEqual(schedule.read(receipt)["complete"], rc == 0)
                self.assertEqual(dispatches, [] if rc else ["replacement"])
                self.assertEqual(key.call_count, 0 if rc else 1)
                old = next(path.parent.glob(archive + "/*/" + path.name)) if archive else path
                self.assertEqual({p.name: p.read_bytes() for p in old.iterdir()}, original)
                self.assertEqual(path.exists(), rc == 0 or not archive)
                self.assertEqual((path.parent / ".failed").exists(), archive == ".failed")
                self.assertEqual((path.parent / ".rejected").exists(), archive == ".rejected")

    def test_gateway_rounds_audit_each_receipt_and_keep_archived_overruns(self):
        options = SimpleNamespace(rounds=3)
        groups = list(schedule.gateway_drills(options))
        with tempfile.TemporaryDirectory() as tmp:
            base = pathlib.Path(tmp)
            root = base / "results/local-ai"
            registry = json.loads((schedule.HERE / "resume-metrics.yaml").read_text())
            (base / "resume-metrics.yaml").write_text(json.dumps({"ai-gateway": registry["ai-gateway"]}))
            plan = []
            counts = dict(unrecordedRequests=0, excessInFlight=0, budgetOverrun=0, requestsWhileOpen=0)
            for run, in groups:
                d = root / run.block / run.name
                d.mkdir(parents=True)
                (d / "drill-summary.json").write_text(json.dumps(counts))
                (d / "DONE").write_text("{}")
                receipt = dict(complete=True, spec=dict(runs=[dict(block=run.block, name=run.name)]))
                (d.parent / (".group-" + run.name + ".json")).write_text(json.dumps(receipt))
                plan.append(str(d.relative_to(root)))
            self.assertEqual(plan, [f"ai/gateway-drill-{r}" for r in (1, 2, 3)])
            (root / "window.json").write_text(json.dumps(dict(planned=plan, end="done")))
            with patch.object(summarize, "RESULTS", root.parent), contextlib.redirect_stderr(io.StringIO()):
                self.assertEqual(summarize.window_index(root), 0)
                self.assertEqual((root / "INDEX.md").read_text().count("全部为 0"), 4)
                archived = root / "ai/.failed/run1/gateway-drill-2"
                archived.mkdir(parents=True)
                report = archived / "drill-summary.json"
                missing_open = dict(counts, valid=False, firstOpenRequestCount=None, requestsWhileOpen=None)
                report.write_text(json.dumps(missing_open))
                (archived / "FAILED").write_text(json.dumps(dict(invariant=[], validity=["未观测到熔断"])))
                self.assertEqual(summarize.window_index(root), 0)
                self.assertIn("未观测到熔断", (root / "INDEX.md").read_text())
                published = root / plan[1] / "drill-summary.json"
                published.write_text(json.dumps(missing_open))
                self.assertEqual(summarize.window_index(root), 1)
                published.write_text(json.dumps(counts))
                # 已经观测到熔断时，缺读数和真实非零差值都必须留在索引中。
                report.write_text(json.dumps(dict(missing_open, firstOpenRequestCount=8)))
                self.assertEqual(summarize.window_index(root), 1)
                report.write_text(json.dumps(dict(missing_open, firstOpenRequestCount=8, requestsWhileOpen=2)))
                self.assertEqual(summarize.window_index(root), 1)
                (archived / "drill-summary.json").write_text(json.dumps(dict(counts, excessInFlight=1)))
                self.assertEqual(summarize.window_index(root), 1)
                index = (root / "INDEX.md").read_text()
                self.assertIn("观测值 1", index)
                self.assertIn(str(archived.relative_to(root)), index)

    def test_retry_preserves_failed_attempt_and_keeps_index_red(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = pathlib.Path(tmp)
            root = base / "results/local-test"
            name = "BROKER_CONFIRM-drill-r1"
            partial = root / "drill" / (name + ".partial")
            partial.mkdir(parents=True)
            (partial / "drill-summary.json").write_text('{"lostUsers":1}')
            (partial / "FAILED").write_text("名单缺少一人")
            # 在重新开始同名运行后终止探针，隔离实际的主机和中间件。
            subprocess.run(["bash", "-c", """
source "$1/lib.sh"
RESULTS_DIR="$2"; BENCH_WINDOW=local-test; BENCH_DIR="$3"
docker() { return 1; }
bench_begin drill "$4"
""", "_", str(schedule.HERE), str(root.parent), str(base), name], capture_output=True)
            archive, = (root / "drill/.failed").glob("*/*/FAILED")
            self.assertEqual(archive.read_text(), "名单缺少一人")
            final = root / "drill" / name
            partial.rename(final)
            (final / "drill-summary.json").write_text('{"lostUsers":0}')
            (final / "DONE").write_text("{}")
            rejected = root / "drill/.rejected/1" / name
            rejected.mkdir(parents=True)
            (rejected / "DONE").write_text("{}")
            (rejected / "drill-summary.json").write_text('{"lostUsers":2}')
            (base / "resume-metrics.yaml").write_text(json.dumps({"confirm": [{
                "glob": "drill/*-r*/drill-summary.json", "metrics": {"丢人": ["lostUsers", "all-zero"]}}]}))
            with patch.object(summarize, "RESULTS", root.parent), contextlib.redirect_stderr(io.StringIO()):
                self.assertEqual(summarize.window_index(root), 1)
            index = (root / "INDEX.md").read_text()
            self.assertIn(str(archive.relative_to(root)), index)
            self.assertIn(str(rejected.relative_to(root)), index)
            self.assertIn("all-zero 未成立", index)

    @contextlib.contextmanager
    def completed_window(self):
        # 同一逻辑轮已有合格结果和完整回执，单独验证旧现场对正式 INDEX 的影响。
        with tempfile.TemporaryDirectory() as tmp:
            base = pathlib.Path(tmp)
            root = base / "results/w1"
            drill = "BROKER_CONFIRM-skuswitch-r1"
            mode = "SYNC_DB-c50-r1"
            drill_values = dict(lostUsers=0, switchToldSuccessButNotInDb=0, skuMismatch=0,
                                allUsersConfirmed=True, bitsReallyLost=True)
            registry = json.loads((schedule.HERE / "resume-metrics.yaml").read_text())
            groups = []
            for group in registry["reg-confirm"]:
                fields = {k: v for k, v in group["metrics"].items() if v[1] in ("all-zero", "all-true")}
                pattern = group["glob"].format(mode="BROKER_CONFIRM", kind="skuswitch")
                if fields and fnmatch.fnmatchcase(f"drill/{drill}/drill-summary.json", pattern):
                    groups.append(dict(group, glob=pattern, dimensions={}, metrics=fields))
            groups.append(next(g for g in registry["modes"] if "提示成功却不在名单" in g["metrics"]))
            (base / "resume-metrics.yaml").write_text(json.dumps({"check": groups}))
            planned = []
            for block, name, file, contents in [
                    ("drill", drill, "drill-summary.json", drill_values),
                    ("modes", mode, "summary.json", {"reconcile": {"toldSuccessButNotInDb": 0, "dbRowsEqualsUsers": True}})]:
                d = root / block / name
                d.mkdir(parents=True)
                (d / "DONE").write_text("{}")
                (d / file).write_text(json.dumps(contents))
                group = dict(complete=True, spec=dict(runs=[dict(block=block, name=name)]))
                (d.parent / ".group-r1.json").write_text(json.dumps(group))
                planned.append(f"{block}/{name}")
            (root / "window.json").write_text(json.dumps(dict(planned=planned, end="done")))
            with patch.object(summarize, "RESULTS", root.parent), contextlib.redirect_stderr(io.StringIO()):
                self.assertEqual(summarize.window_index(root), 0)
                yield root, root / "drill/.failed/attempt1" / drill, root / "modes/.failed/attempt2" / mode

    def test_interruption_before_failover_or_mode_reconciliation_is_only_listed(self):
        with self.completed_window() as (root, drill, mode):
            for d in (drill, mode):
                d.mkdir(parents=True)
                (d / "build.txt").write_text("cpu.max before=50000 100000")
                (d / "env.txt").write_text("时钟超限，不作数")
            self.assertEqual(summarize.window_index(root), 0)
            index = (root / "INDEX.md").read_text()
            for d, note in [(drill, "切主前中断，不作证据"), (mode, "对账前中断，不作证据")]:
                self.assertIn(str(d.relative_to(root)), index)
                self.assertIn(note, index)

    def test_unreconciled_failover_requires_a_reason_for_that_exact_archive(self):
        with self.completed_window() as (root, drill, _):
            drill.mkdir(parents=True)
            (drill / "failover.json").write_text("{}")
            rel = str(drill.relative_to(root))
            self.assertEqual(summarize.window_index(root), 1)
            index = (root / "INDEX.md").read_text()
            self.assertIn("已开始隔离，尚无对账汇总", index)
            self.assertIn("逐轮零丢人 | all-zero | 失败", index)
            for record in [{rel: " "}, {rel.replace("attempt1", "another"): "取证后终止"}]:
                (root / "waivers.json").write_text(json.dumps(record))
                self.assertEqual(summarize.window_index(root), 1)
            (root / "waivers.json").write_text(json.dumps({rel: "人工终止后数据库现场已释放"}))
            self.assertEqual(summarize.window_index(root), 0)
            index = (root / "INDEX.md").read_text()
            self.assertIn(rel, index)
            self.assertIn("人工终止后数据库现场已释放", index)
            self.assertIn("(waivers.json)", index)

    def test_isolation_marker_is_visible_during_the_first_proxy_request(self):
        with self.completed_window() as (root, drill, _), tempfile.TemporaryDirectory() as tmp:
            d = pathlib.Path(tmp)
            drill.mkdir(parents=True)
            (d / "tokens.csv").write_text("id,token\n1,x\n")
            source = d / "InterruptedFailover.java"
            source.write_text("""
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;

public class InterruptedFailover {
    public static void main(String[] args) throws Exception {
        Path out = Path.of(args[0]);
        var proxy = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        proxy.createContext("/proxies/redis-app", exchange -> {
            Path marker = out.resolve("failover.json");
            if (Files.exists(marker)) Files.copy(marker, out.resolve("at-first-request.json"));
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
        });
        proxy.start();
        try {
            LoadGen.http = HttpClient.newHttpClient();
            var run = new LoadGen.Run(LoadGen.Args.parse(new String[]{
                "--out", args[0], "--tokens", args[1], "--failover-at-s", "0", "--sku-switch",
                "--toxiproxy", "http://127.0.0.1:" + proxy.getAddress().getPort()
            }));
            run.mainStartNs = System.nanoTime();
            new LoadGen.Drill(run).failover();
            throw new AssertionError("隔离请求应失败");
        } catch (IllegalStateException rejected) {
            if (!rejected.getMessage().contains("503")) throw rejected;
        } finally {
            proxy.stop(0);
        }
    }
}
""")
            subprocess.run(["javac", "--release", "17", "-d", d, schedule.HERE / "LoadGen.java", source], check=True)
            subprocess.run(["java", "-cp", d, "InterruptedFailover", drill, d / "tokens.csv"], check=True)
            observed = drill / "at-first-request.json"
            self.assertTrue(observed.is_file(), "第一条隔离请求到达时还没有开始记录")
            marker = json.loads(observed.read_text())
            self.assertGreaterEqual(marker["isolationStartedAtMsSinceMainStart"], 0)
            self.assertNotIn("isolatedAtMsSinceMainStart", marker)
            self.assertEqual(json.loads((drill / "failover.json").read_text()), marker)
            self.assertEqual(summarize.window_index(root), 1)
            (root / "waivers.json").write_text(json.dumps({str(drill.relative_to(root)): "代理拒绝了第一条隔离请求"}))
            self.assertEqual(summarize.window_index(root), 0)

    def test_written_loss_lists_block_waiver_before_summary_exists(self):
        lists = {
            "lost-users.csv": ("userId,round,status,acceptedAt,startMsSinceMainStart,endMsSinceMainStart,endMsSinceMasterIsolated",
                               "1,0,REGISTERED,,1,3,1\n2,0,REGISTERED,,1,4,2\n"),
            "switch-lost-users.csv": ("userId", "1\n2\n"),
            "sku-mismatch.csv": ("userId,round,switchPass,requestedSku,toldSku,status,dbSku,endMsSinceMainStart,endMsSinceMasterIsolated",
                                 "1,0,true,8,8,REGISTERED,7,3,1\n2,0,true,8,8,REGISTERED,7,4,2\n"),
        }
        with self.completed_window() as (root, drill, mode):
            drill.mkdir(parents=True)
            (drill / "failover.json").write_text("{}")
            (root / "waivers.json").write_text(json.dumps({str(drill.relative_to(root)): "进程在汇总前终止"}))
            for filename, (header, rows) in lists.items():
                path = drill / filename
                with self.subTest(file=filename):
                    path.write_text(header + "\n" + rows)
                    self.assertEqual(summarize.window_index(root), 1)
                    index = (root / "INDEX.md").read_text()
                    self.assertIn(str(path.relative_to(root)), index)
                    self.assertIn("2 条数据行", index)
                    self.assertIn("逐轮零丢人 | all-zero | 失败", index)
                    path.write_text(header[:-2])
                    self.assertEqual(summarize.window_index(root), 1)
                    self.assertIn("表头不完整或不匹配", (root / "INDEX.md").read_text())
                    path.write_text(header + "\n" + '"1')
                    self.assertEqual(summarize.window_index(root), 1)
                    self.assertIn("无法核对清单", (root / "INDEX.md").read_text())
                    path.write_text(header + "\n")
                    self.assertEqual(summarize.window_index(root), 0)
                    path.unlink()
            # 普通模式没有 failover.json，也可能在写完对账清单后退出。
            mode.mkdir(parents=True)
            header, rows = lists["lost-users.csv"]
            (mode / "lost-users.csv").write_text(header + "\n" + rows)
            self.assertEqual(summarize.window_index(root), 1)
            self.assertIn(str((mode / "lost-users.csv").relative_to(root)), (root / "INDEX.md").read_text())

    def test_archived_raw_reconciliation_survives_missing_drill_summary(self):
        with self.completed_window() as (root, drill, _):
            drill.mkdir(parents=True)
            (drill / "failover.json").write_text("{}")
            r = dict(toldSuccessButNotInDb=0, switchToldSuccessButNotInDb=0,
                     toldSkuDiffersFromDb=0, dbRows=10, usersToldSuccess=10)
            raw = drill / "summary.json"
            for field, value in [("toldSuccessButNotInDb", 1), ("switchToldSuccessButNotInDb", 1),
                                 ("toldSkuDiffersFromDb", 1), ("dbRows", 9), ("usersToldSuccess", 9)]:
                with self.subTest(field=field):
                    raw.write_text(json.dumps(dict(users=10, reconcile=dict(r, **{field: value}))))
                    self.assertEqual(summarize.window_index(root), 1)
                    index = (root / "INDEX.md").read_text()
                    self.assertIn(str(raw.relative_to(root)), index)
                    self.assertNotIn("读取失败", index)
            # 有效性没过的记录留在 INDEX，仍要逐项查实际对账值。
            (drill / "FAILED").write_text(json.dumps({"validity": ["新主少 0 个去重位"], "invariant": []}))
            (drill / "drill-summary.json").write_text(json.dumps(dict(bitsReallyLost=False, allUsersConfirmed=True,
                lostUsers=0, switchToldSuccessButNotInDb=0, skuMismatch=0)))
            self.assertEqual(summarize.window_index(root), 1)  # 最后一份原始对账仍少一人。
            raw.write_text(json.dumps(dict(users=10, reconcile=r)))
            self.assertEqual(summarize.window_index(root), 0)
            self.assertIn("新主少 0 个去重位", (root / "INDEX.md").read_text())
            (drill / "FAILED").write_text(json.dumps({"validity": ["负载中断"], "invariant": ["缺席名单有 1 行"]}))
            (root / "waivers.json").write_text(json.dumps({str(drill.relative_to(root)): "尝试放过已知丢失"}))
            self.assertEqual(summarize.window_index(root), 1)
            self.assertIn("缺席名单有 1 行", (root / "INDEX.md").read_text())

    def test_cleanup_continues_after_terminal_disconnects(self):
        with tempfile.TemporaryDirectory() as tmp:
            marker = pathlib.Path(tmp) / "cleaned"
            master, slave = pty.openpty()
            os.close(master)
            try:
                for close_stderr in ("no", "yes"):
                    with self.subTest(close_stderr=close_stderr):
                        proc = subprocess.run(["bash", "-c", """
source "$1/lib.sh"
if [[ "$3" == yes ]]; then exec 2>&-; fi
trap 'log "恢复资源"; touch "$2"' EXIT
trap 'exit 129' HUP
kill -HUP "$$"
""", "_", str(schedule.HERE), str(marker), close_stderr], stderr=slave)
                        self.assertEqual(proc.returncode, 129)
                        self.assertTrue(marker.is_file())
                        marker.unlink()
            finally:
                os.close(slave)

    def test_switch_success_missing_from_db_is_counted_once_even_without_sku(self):
        with tempfile.TemporaryDirectory() as tmp:
            d = pathlib.Path(tmp)
            (d / "tokens.csv").write_text("id,token\n1,x\n2,y\n")
            # 模拟最终名单：2 在库、1 不在。两次换款式 200 均来自 1，且没有回显 SKU。
            (d / "docker").write_text("#!/bin/sh\nprintf '2\\t7\\n'\n")
            (d / "docker").chmod(0o755)
            (d / "SwitchLoss.java").write_text("""
import java.util.List;
public class SwitchLoss {
    public static void main(String[] args) throws Exception {
        var run = new LoadGen.Run(LoadGen.Args.parse(args));
        var ok = new LoadGen.Attempt();
        ok.userId = 2;
        ok.http = 200;
        var switched = new LoadGen.Attempt();
        switched.userId = 1;
        switched.http = 200;
        switched.switchPass = true;
        var counters = run.reconcile(List.of(ok, switched, switched), null);
        System.out.println(LoadGen.Json.write(counters, 0));
    }
}
""")
            subprocess.run(["javac", "--release", "17", "-d", d, schedule.HERE / "LoadGen.java",
                            d / "SwitchLoss.java"], check=True)
            proc = subprocess.run(["java", "-cp", d, "SwitchLoss", "--out", d, "--tokens", d / "tokens.csv",
                                   "--failover-at-s", "1", "--sku-switch"],
                                  env=dict(os.environ, PATH=str(d) + os.pathsep + os.environ["PATH"]),
                                  check=True, text=True, capture_output=True)
            r = json.loads(proc.stdout)
            self.assertEqual(r["toldSuccessButNotInDb"], 0)
            self.assertEqual(r["switchToldSuccessButNotInDb"], 1)
            self.assertEqual((d / "switch-lost-users.csv").read_text().splitlines(), ["userId", "1"])
            self.assertEqual(self.drill_check(d, 2, r["switchToldSuccessButNotInDb"]).returncode, 1)
            failures = json.loads((d / "FAILED").read_text())
            self.assertIn("换款式确认后缺席 1 人，清单 1 行，要求均为 0", failures["invariant"])
            self.assertEqual(failures["validity"], [])
            self.assertFalse((d / "DONE").exists())

    def drill_check(self, directory, bits, switch_lost=None, switch_status=None, split_fails=False):
        s = {"ackMode": "BROKER_CONFIRM", "users": 4, "mainDurationMs": 80, "afterClose": {"ready": True},
             "main": {"requests": 4, "http200": 2, "http202": 2, "byStatus": {"200:REGISTERED": 2, "202:PROCESSING": 2}},
             "retryRounds": [{"byStatus": {"200:REGISTERED": 2}}],
             "reconcile": {"toldSuccessButNotInDb": 0, "dbRows": 4, "switchToldSuccessButNotInDb": 0,
                           "toldSkuDiffersFromDb": 0}}
        args = []
        if switch_lost is not None:
            args.append("--sku-switch")
            s["reconcile"]["switchToldSuccessButNotInDb"] = switch_lost
            (directory / "switch-lost-users.csv").write_text("userId\n" + "1\n"*switch_lost)
        (directory / "summary.json").write_text(json.dumps(s))
        failover = {"isolatedAtMsSinceMainStart": 50, "lostOnFailover": {"bitsOnOldMasterNotOnNewMaster": bits}}
        if switch_lost is not None:
            failover["skuSwitch"] = {"byStatus": switch_status or {}}
        (directory / "failover.json").write_text(json.dumps(failover))
        for name in ("lost-users.csv", "sku-mismatch.csv"):
            (directory / name).write_text("userId\n")
        (directory / "verify-mode.log").write_text("登记进入核对模式\n")
        (directory / "requests.csv").write_text(
            "userId,http,switchPass,startMs,latencyMs,round,status,code,error\n"
            "1,202,false,0,40,0,PROCESSING,,\n2,202,false,40,10,0,PROCESSING,,\n"
            "3,200,false,40,20,0,REGISTERED,,\n4,200,false,45,25,0,REGISTERED,,\n"
            "1,200,false,90,10,1,REGISTERED,,\n2,200,false,92,15,1,REGISTERED,,\n")
        # 从正式演练入口验证汇总与发布顺序；隔离、负载和应用日志用同一份可控现场代替。
        scripts = directory / "bench"
        scripts.mkdir()
        for name in ("drill.sh", "failover_windows.py", "check-run.py", "http_invariants.py"):
            if (schedule.HERE / name).exists():
                shutil.copy(schedule.HERE / name, scripts / name)
        if split_fails:
            with (scripts / "failover_windows.py").open("a") as script:
                script.write("\nraise SystemExit(1)\n")
        (scripts / "lib.sh").write_text("""
set -euo pipefail
BENCH_DIR="$TEST_DIR/bench"; OUT_DIR="$TEST_DIR"; REDIS_DB=2; TOXI=fixture
compose_lock_hold() { :; }; compose_lock_release() { :; }; bench_stop_monitor() { :; }
bench_smoke_option() { return 1; }; bench_warmup() { :; }; toxi_reset() { :; }
bench_begin() { dir="$TEST_DIR"; bench_skipped=0; }; bench_end() { touch "$dir/DONE"; }
redis_master() { echo 1; }; redis_replica() { echo 1; }; log() { :; }; sleep() { :; }; curl() { :; }
""")
        for name in ("app.sh", "load.sh", "prepare.sh", "restore-redis.sh"):
            (scripts / name).write_text("#!/bin/sh\nexit 0\n")
            (scripts / name).chmod(0o755)
        (directory / "app.log.path").write_text(str(directory / "app.log"))
        (directory / "app.log").write_text("登记进入核对模式\n")
        (directory / "tokens.csv").write_text("id,token\n1,x\n")
        return subprocess.run(["bash", scripts / "drill.sh", "BROKER_CONFIRM", "1000", "1", "1", "4", "fixture", *args],
                              env=dict(os.environ, TEST_DIR=str(directory)), capture_output=True, text=True)

    def test_legacy_load_summary_counts_503_separately_and_checks_retries(self):
        with tempfile.TemporaryDirectory() as tmp:
            d = pathlib.Path(tmp)
            main = dict(requests=5, seconds=1, qps=5, http202=0,
                        byStatus={"200:REGISTERED": 1, "503:SERVICE_BUSY": 3, "409:CLOSED": 1},
                        latencyMs={"p50": 5, "p95": 5, "p99": 5, "max": 5})
            s = dict(main=main, ackMode="BROKER_CONFIRM", users=5, concurrency=5, afterClose={"ready": True},
                     retryRounds=[{"byStatus": {"200": 1, "503:ASYNC_TIMEOUT": 1, "502": 2}}],
                     reconcile={"dbRowsEqualsUsers": True, "toldSuccessButNotInDb": 0, "dbRows": 5},
                     cpu={"appCpuMillis": 10})
            (d / "summary.json").write_text(json.dumps(s))
            (d / "db-cost.json").write_text('{"requests":5}')
            report = io.StringIO()
            with patch.object(summarize, "RESULTS", d.parent), contextlib.redirect_stdout(report):
                summarize.load_table([d.name])
            self.assertIn("20.00% | 3（60.00%） | 1 |", report.getvalue())
            check = subprocess.run([sys.executable, schedule.HERE / "check-run.py", "modes", d, "BROKER_CONFIRM"],
                                   capture_output=True, text=True)
            self.assertEqual(check.returncode, 1)
            failed = json.loads((d / "FAILED").read_text())
            self.assertEqual(failed["invariant"], ["503 以外的 5xx 共 2 次，要求 0", "ASYNC_TIMEOUT 共 1 次，要求 0"])

    def test_switch_responses_count_toward_both_http_invariants(self):
        with tempfile.TemporaryDirectory() as tmp:
            d = pathlib.Path(tmp)
            statuses = {"503:SERVICE_BUSY": 2, "503:ASYNC_TIMEOUT": 1, "500:INTERNAL_ERROR": 3}
            self.assertEqual(self.drill_check(d, 2, switch_lost=0, switch_status=statuses).returncode, 1)
            failures = json.loads((d / "FAILED").read_text())
            self.assertEqual(failures["invariant"], ["503 以外的 5xx 共 3 次，要求 0", "ASYNC_TIMEOUT 共 1 次，要求 0"])

    def test_failed_split_records_http_failures_before_rejecting_the_run(self):
        with tempfile.TemporaryDirectory() as tmp:
            d = pathlib.Path(tmp)
            (d / "windows.json").write_text("{}")
            proc = self.drill_check(d, 2, 0, {"500": 1, "503:ASYNC_TIMEOUT": 1}, split_fails=True)
            self.assertEqual(proc.returncode, 1)
            failures = json.loads((d / "FAILED").read_text())
            self.assertEqual(failures["invariant"], ["503 以外的 5xx 共 1 次，要求 0", "ASYNC_TIMEOUT 共 1 次，要求 0"])
            self.assertTrue(any("windows.json" in item for item in failures["validity"]))
            self.assertFalse((d / "windows.json").exists())
            self.assertFalse((d / "DONE").exists())

    def test_successful_rerun_cannot_hide_http_failures_without_windows_or_marker(self):
        # 完整回执来自成功的重跑。旧轮可在生成分段、甚至写 FAILED 之前中断。
        with self.completed_window() as (root, drill, _):
            drill.mkdir(parents=True)
            batch = {"byStatus": {"500:INTERNAL_ERROR": 1, "503:ASYNC_TIMEOUT": 1}}
            summary = dict(users=4, ackMode="BROKER_CONFIRM", afterClose={"ready": True},
                           main=dict(batch, requests=4), retryRounds=[batch],
                           reconcile=dict(toldSuccessButNotInDb=0, switchToldSuccessButNotInDb=0,
                                          toldSkuDiffersFromDb=0, dbRows=4, usersToldSuccess=4))
            summary["failover"] = {"skuSwitch": batch}
            (drill / "summary.json").write_text(json.dumps(summary))
            (drill / "failover.json").write_text(json.dumps({"skuSwitch": batch}))
            proc = subprocess.run([sys.executable, "-I", schedule.HERE / "check-run.py", "drill", drill,
                                   "BROKER_CONFIRM", "--sku-switch"], capture_output=True)
            self.assertEqual(proc.returncode, 1)
            failed = json.loads((drill / "FAILED").read_text())
            self.assertEqual(failed["invariant"], ["503 以外的 5xx 共 3 次，要求 0", "ASYNC_TIMEOUT 共 3 次，要求 0"])
            self.assertTrue(any("windows.json" in item for item in failed["validity"]))
            for marker in (failed, dict(invariant=[], validity=["分段失败"]), None):
                if marker is None:
                    (drill / "FAILED").unlink()
                else:
                    (drill / "FAILED").write_text(json.dumps(marker))
                self.assertEqual(summarize.window_index(root), 1)
                index = (root / "INDEX.md").read_text()
                self.assertIn("逐轮零丢人 | all-zero | 失败", index)
                for reason in failed["invariant"]:
                    self.assertIn(reason, index)
            (drill / "failover.json").unlink()
            self.assertEqual(summarize.window_index(root), 1)
            self.assertIn("ASYNC_TIMEOUT 共 3 次", (root / "INDEX.md").read_text())
            (drill / "failover.json").write_text(json.dumps({"skuSwitch": batch}))
            # 换款式比总汇总更早落盘，缺总汇总的豁免也不能遮住已知 HTTP 失败。
            (drill / "summary.json").unlink()
            (root / "waivers.json").write_text(json.dumps({str(drill.relative_to(root)): "切主后中断"}))
            self.assertEqual(summarize.window_index(root), 1)
            self.assertIn("ASYNC_TIMEOUT 共 1 次", (root / "INDEX.md").read_text())

    def test_http_failures_survive_both_csv_checkpoints_before_reconciliation(self):
        with self.completed_window() as (root, _, mode):
            mode.mkdir(parents=True)
            timeline = mode / "timeline.csv"
            timeline.write_text("second,http200,http202,http4xx,http503,http5xx,exception\n0,0,0,0,1,1,0\n")
            expected = ["503 以外的 5xx 共 1 次，要求 0"]
            for name in ("timeline.csv", "requests.csv"):
                with self.subTest(checkpoint=name):
                    if name == "requests.csv":
                        (mode / name).write_text(
                            "userId,round,startMs,latencyMs,http,status,code,acceptedAt,error,switchPass,requestedSku,toldSku\n"
                            "1,0,0,2,500,,INTERNAL_ERROR,,,false,1,\n"
                            "2,0,0,2,503,,SERVICE_BUSY,,,false,1,\n"
                            "1,1,4000,2,503,,ASYNC_TIMEOUT,,,false,1,\n")
                        expected.append("ASYNC_TIMEOUT 共 1 次，要求 0")
                    result = subprocess.run([sys.executable, "-IB", schedule.HERE / "check-run.py", "modes",
                                             mode, "SYNC_DB", "--load-exit", "1"], capture_output=True)
                    self.assertEqual(result.returncode, 1)
                    self.assertEqual(json.loads((mode / "FAILED").read_text())["invariant"], expected)
                    (mode / "FAILED").unlink()  # 归档只能从原始 CSV 补查。
                    self.assertEqual(summarize.window_index(root), 1)
                    index = (root / "INDEX.md").read_text()
                    self.assertIn(str((mode / name).relative_to(root)), index)
                    for reason in expected:
                        self.assertIn(reason, index)

    def test_legacy_combined_5xx_bucket_cannot_identify_other_5xx_or_async_timeouts(self):
        with self.completed_window() as (root, _, mode):
            mode.mkdir(parents=True)
            (mode / "timeline.csv").write_text("second,http200,http202,http4xx,http5xx,exception\n0,0,0,0,3,0\n")
            result = subprocess.run([sys.executable, "-IB", schedule.HERE / "check-run.py", "modes",
                                     mode, "SYNC_DB"], capture_output=True)
            self.assertEqual(result.returncode, 1)  # 缺对账汇总。
            self.assertEqual(json.loads((mode / "FAILED").read_text())["invariant"], [])
            self.assertEqual(summarize.window_index(root), 0)
            # 旧明细没有 switchPass，但 http 和 code 仍能识别实际错误。
            (mode / "requests.csv").write_text("userId,round,startMs,latencyMs,http,status,code,acceptedAt,error\n"
                                               "1,0,0,2,502,,,,\n2,0,0,2,503,,SERVICE_BUSY,,\n")
            self.assertEqual(summarize.window_index(root), 1)
            index = (root / "INDEX.md").read_text()
            self.assertIn("503 以外的 5xx 共 1 次", index)
            self.assertNotIn("ASYNC_TIMEOUT 共", index)

    def test_switch_main_and_retry_counts_overlap_only_with_their_own_round(self):
        with self.completed_window() as (root, drill, _):
            drill.mkdir(parents=True)
            (drill / "timeline.csv").write_text("second,http200,http202,http4xx,http503,http5xx,exception\n"
                                                "0,0,0,0,1,1,0\n1,0,0,0,0,1,0\n")
            (drill / "requests.csv").write_text(
                "userId,round,startMs,latencyMs,http,status,code,acceptedAt,error,switchPass,requestedSku,toldSku\n"
                "1,0,0,2,500,,INTERNAL_ERROR,,,false,1,\n"
                "1,0,3,2,500,,INTERNAL_ERROR,,,true,2,\n"
                "2,0,3,2,503,,ASYNC_TIMEOUT,,,true,2,\n"
                "1,1,4000,2,503,,ASYNC_TIMEOUT,,,false,1,\n"
                "1,2,8000,2,502,,BAD_GATEWAY,,,false,1,\n")
            switch = {"byStatus": {"500": 1, "503:ASYNC_TIMEOUT": 1}}
            (drill / "failover.json").write_text(json.dumps({"skuSwitch": switch}))
            summary = dict(main={"byStatus": {"503:ASYNC_TIMEOUT": 1}, "http5xxOther": 2},
                           retryRounds=[{"byStatus": {"503:ASYNC_TIMEOUT": 1}}],
                           asyncTimeouts=2, failover={"skuSwitch": switch})
            for has_summary, timeouts in ((False, 2), (True, 3)):
                if has_summary:
                    (drill / "summary.json").write_text(json.dumps(summary))
                result = subprocess.run([sys.executable, "-IB", schedule.HERE / "check-run.py", "drill", drill,
                                         "BROKER_CONFIRM", "--sku-switch"], capture_output=True)
                self.assertEqual(result.returncode, 1)
                self.assertEqual(json.loads((drill / "FAILED").read_text())["invariant"],
                                 ["503 以外的 5xx 共 4 次，要求 0", f"ASYNC_TIMEOUT 共 {timeouts} 次，要求 0"])

    def test_partial_last_request_retains_observed_status_without_doubling_the_timeline(self):
        with self.completed_window() as (root, _, mode):
            mode.mkdir(parents=True)
            path = mode / "requests.csv"
            path.write_text("userId,round,startMs,latencyMs,http,status,code,acceptedAt,error,switchPass,requestedSku,toldSku\n"
                            "1,0,0,2,500,,INTERNAL_ERROR,,,false,1,\n2,0,3,2,500,")
            for has_timeline in (False, True):
                if has_timeline:
                    (mode / "timeline.csv").write_text("second,http200,http202,http4xx,http503,http5xx,exception\n"
                                                       "0,0,0,0,0,2,0\n")
                self.assertEqual(summarize.window_index(root), 1)
                self.assertIn("503 以外的 5xx 共 2 次", (root / "INDEX.md").read_text())

    def test_zero_lost_bits_invalidates_a_zero_loss_drill(self):
        with tempfile.TemporaryDirectory() as tmp:
            d = pathlib.Path(tmp)
            self.assertEqual(self.drill_check(d, 0).returncode, 1)
            self.assertEqual(json.loads((d / "drill-summary.json").read_text())["bitsLostOnFailover"], 0)
            failures = json.loads((d / "FAILED").read_text())
            self.assertEqual(failures["invariant"], [])
            self.assertIn("新主比旧主少 0 个去重位，要求大于 0", failures["validity"])
            self.assertFalse((d / "DONE").exists())

    def test_processing_responses_split_at_isolation_by_completion_time(self):
        with tempfile.TemporaryDirectory() as tmp:
            d = pathlib.Path(tmp)
            self.assertEqual(self.drill_check(d, 2).returncode, 0)
            s = json.loads((d / "drill-summary.json").read_text())
            self.assertEqual((s["main202BeforeIsolation"], s["main202AfterIsolation"], s["main202"]), (1, 1, 2))
            self.assertEqual(s["main202BeforeIsolationPercent"], 100)
            self.assertAlmostEqual(s["main202AfterIsolationPercent"], 100/3)
            self.assertEqual(s["main202AfterIsolationPercentOfMain"], 25)
            self.assertEqual(s["main202Percent"], 50)

    def test_hup_restores_mysql_and_lingering_cap_prevents_next_run(self):
        with tempfile.TemporaryDirectory() as tmp:
            d = pathlib.Path(tmp)
            (d / "lib.sh").write_text((schedule.HERE / "lib.sh").read_text() + """
compose_lock_hold() { :; }
compose_lock_release() { :; }
bench_snapshot() { :; }
JAR="$BENCH_DIR/quota"
""")
            (d / "mode-run.sh").write_bytes((schedule.HERE / "mode-run.sh").read_bytes())
            stubs = {
                "hostcheck.sh": "exit 0",
                "prepare.sh": 'touch "$TEST_ROOT/prepared"',
                "app.sh": '[ "$1" != start ] || { cat "$TEST_ROOT/quota" > "$TEST_ROOT/at-start"; kill -HUP "$PPID"; }',
                "docker": """case "$1" in
  exec) cat "$TEST_ROOT/quota" ;;
  update) case "$2" in
    --cpu-quota=-1) echo 'max 100000' > "$TEST_ROOT/quota" ;;
    --cpu-quota=50000) echo '50000 100000' > "$TEST_ROOT/quota" ;;
    *) exit 1 ;;
  esac ;;
  inspect) echo 0 ;;
esac"""}
            for name, body in stubs.items():
                (d / name).write_text("#!/bin/bash\n" + body + "\n")
                (d / name).chmod(0o755)
            quota = d / "quota"
            quota.write_text("max 100000\n")
            def run(cpus, label):
                return subprocess.run(["bash", d / "mode-run.sh", "SYNC_DB", label, "1", "1", cpus],
                                      env=dict(os.environ, TEST_ROOT=tmp, PATH=tmp + os.pathsep + os.environ["PATH"],
                                               BENCH_WINDOW="local-test"), capture_output=True)
            self.assertIn(run("0.5", "interrupted").returncode, (129, -1))
            self.assertEqual((d / "at-start").read_text().strip(), "50000 100000")
            self.assertEqual(quota.read_text().strip(), "max 100000")
            (d / "prepared").unlink()
            quota.write_text("50000 100000\n")
            for label, cap in [("regular", ""), ("limited", "0.5")]:
                attempt = run(cap, label)
                self.assertNotEqual(attempt.returncode, 0, attempt.stderr.decode(errors="replace"))
                self.assertFalse((d / "prepared").exists())
                self.assertIn("50000 100000", (d / f"results/local-test/modes/{label}.partial/build.txt").read_text())
            self.assertEqual(quota.read_text().strip(), "50000 100000")

    def test_dry_run_ignores_other_blocks_and_unknown_summary_formats(self):
        run = next(schedule.mode_groups(["SYNC_DB"], [50], 1, 100))[0]
        with tempfile.TemporaryDirectory() as tmp, patch.object(schedule, "RESULTS", pathlib.Path(tmp)):
            root = pathlib.Path(tmp) / "local-old"
            for path, s, seconds in [
                ("draw/unknown", {"draws": 10}, 1), ("modes/incomplete", {"ackMode": "SYNC_DB"}, 100),
                ("modes/valid", {"ackMode": "SYNC_DB", "concurrency": 50, "users": 10}, 2),
                ("draw/lookalike", {"ackMode": "SYNC_DB", "concurrency": 50, "users": 10}, 90)
            ]:
                d = root / path
                d.mkdir(parents=True)
                (d / "DONE").write_text(json.dumps({"end": seconds, "seconds": seconds}))
                (d / "summary.json").write_text(json.dumps(s))
            flat = schedule.RESULTS / "old-flat"
            flat.mkdir()
            (flat / "DONE").write_text('{"end": 99, "seconds": 99}')
            (flat / "summary.json").write_text('{"ackMode":"SYNC_DB","users":10,"concurrency":50}')
            self.assertEqual(schedule.estimate(run), "约 20 秒")

    def test_formal_end_clock_failure_archives_pair_and_exits_three(self):
        group = next(schedule.mode_groups(["SYNC_DB", "BROKER_CONFIRM"], [50], 1, 100))
        a = SimpleNamespace(smoke=False, warmup=20, cooldown=0)
        with tempfile.TemporaryDirectory() as tmp, patch.dict(os.environ, BENCH_WINDOW="w"):
            root = pathlib.Path(tmp)

            def run(cmd, **kwargs):
                if cmd[0].name == "mode-run.sh":
                    path = root / "modes" / cmd[2]
                    path.mkdir()
                    (path / "DONE").write_text(json.dumps(dict(otherCpuMean=0, clockExceeded=cmd[1]=="BROKER_CONFIRM")))
                return subprocess.CompletedProcess(cmd, 0)

            with patch.object(subprocess, "run", side_effect=run), self.assertRaises(SystemExit) as error:
                schedule.execute(group, root, a, {})
            self.assertEqual(error.exception.code, 3)
            self.assertEqual(len(list(root.glob("modes/.rejected/*/*/DONE"))), 2)
            self.assertFalse(list(root.glob("modes/*/DONE")))
            script = root / "hostcheck.sh"
            script.write_text("#!/bin/sh\necho '时钟超限，不作数'\nexit 3\n")
            script.chmod(0o755)
            direct = subprocess.run(["bash", "-c", """
source "$1/lib.sh"
BENCH_DIR="$2"; result="$2/direct"; dir="$result.partial"; bench_block=modes
bench_started=0; bench_probe_flags=(); bench_snapshot() { :; }
mkdir -p "$dir"; touch "$dir/host-before.txt" "$dir/env.txt"
printf 'epochSeconds,otherCpuPercent\n1,0\n' > "$dir/host-cpu.csv"
bench_end
""", "_", str(schedule.HERE), str(root)], capture_output=True)
            self.assertEqual(direct.returncode, 3)
            self.assertFalse((root / "direct/DONE").exists())
            rejected, = root.glob(".rejected/*/direct/DONE")
            self.assertTrue(json.loads(rejected.read_text())["clockExceeded"])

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

    def test_standalone_block_can_share_a_window_with_a_scheduled_block(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp) / "results/local-mixed"
            for name, lost in [("drill/direct", 0), ("modes/paired", 0), ("modes/unplanned", 1)]:
                path = root / name
                path.mkdir(parents=True)
                (path / "DONE").write_text("{}")
                (path / "summary.json").write_text(json.dumps({"lost": lost}))
            group = {"complete": True, "spec": {"runs": [{"block": "modes", "name": "paired"}]}}
            (root / "modes/.group-paired.json").write_text(json.dumps(group))
            spec = {"confirm": [{"glob": f"{block}/*/summary.json", "metrics": {"丢人": ["lost", "all-zero"]}}
                                for block in ["drill", "modes"]]}
            (pathlib.Path(tmp) / "resume-metrics.yaml").write_text(json.dumps(spec))
            with patch.object(summarize, "RESULTS", root.parent):
                self.assertEqual(summarize.window_index(root), 0)
            index = (root / "INDEX.md").read_text()
            self.assertIn("drill/direct/summary.json", index)
            self.assertNotIn("modes/unplanned/summary.json", index)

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
            runs = [dict(block="drill", name=name.split("/")[1]) for name in paths]
            (root / "drill/.group-mode.json").write_text(json.dumps(dict(complete=True, spec=dict(runs=runs))))
            (root / "window.json").write_text(json.dumps(dict(planned=paths, end="done")))
            spec = {"confirm": [{"glob": "drill/mode-r*/summary.json",
                                 "metrics": {"丢人": ["reconcile.lost", "all-zero"]}}]}
            (base / "resume-metrics.yaml").write_text(json.dumps(spec))
            with patch.object(summarize, "RESULTS", base / "results"), contextlib.redirect_stderr(io.StringIO()):
                extra = root / "drill/mode-r3"
                extra.mkdir()
                (extra / "DONE").write_text("{}")
                (extra / "summary.json").write_text('{"reconcile":{"lost":7}}')
                self.assertEqual(summarize.window_index(root), 0)
                self.assertNotIn("mode-r3/summary.json", (root / "INDEX.md").read_text())
                self.assertIn("时钟超限，不作数。涉及运行：[drill/mode-r2]", (root / "INDEX.md").read_text())
                (root / paths[0] / "summary.json").write_text('{"reconcile":{"lost":1}}')
                self.assertEqual(summarize.window_index(root), 1)
                self.assertIn("all-zero 未成立", (root / "INDEX.md").read_text())
                (root / paths[1] / "summary.json").unlink()
                self.assertEqual(summarize.window_index(root), 1)
                self.assertIn("drill/mode-r2/summary.json reconcile.lost 读取失败", (root / "INDEX.md").read_text())


if __name__ == "__main__":
    unittest.main()
