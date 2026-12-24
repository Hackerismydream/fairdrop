"""编排配对、续跑、机器空闲检查。块按 segment 的先后顺序登记。"""
import argparse
from collections.abc import Callable
import datetime as dt
from functools import cache
import hashlib
import json
import math
import os
import pathlib
import re
import signal
import subprocess
import sys
import tempfile
import time
from dataclasses import asdict, dataclass

HERE = pathlib.Path(__file__).resolve().parent
RESULTS = HERE / "results"
sys.path.insert(0, str(HERE))
from hostcheck import CONF, allowlist_digest

MODES = ["SYNC_DB", "BROKER_CONFIRM", "REDIS_STREAM"]
SEGMENTS = {1: ["modes", "drill"], 2: ["draw", "payment", "fcfs"], 3: ["ai"]}
hung_up = False


def request_stop(signum, frame):
    # 共享锁由外层持有。终端挂断时等运行脚本恢复 MySQL 和 Redis 再退出。
    global hung_up
    hung_up = True


def check_stop():
    if hung_up:
        sys.exit(129)


@dataclass(frozen=True)
class Run:
    block: str
    mode: str
    name: str
    concurrency: int
    users: int
    cpus: str = ""
    switch: bool = False


def mode_groups(modes, levels, rounds, users, cpus="", aa=False):
    for r in range(rounds):
        order = modes[r % len(modes):] + modes[:r % len(modes)]
        for c in levels:
            group = []
            for i, mode in enumerate(order):
                prefix = f"aa{i+1}-" if aa else f"cpu{cpus}-" if cpus else ""
                group.append(Run("modes", mode, f"{prefix}{mode}-c{c}-r{r+1}", c, users, cpus))
            yield group


def window_modes(a):
    yield from mode_groups(["BROKER_CONFIRM"] * 2, [200], 1, a.users, aa=True)
    yield from mode_groups(MODES, [50, 200, 500], a.rounds, a.users)
    yield from mode_groups(MODES[:2], [200], a.rounds, a.users, cpus="0.5")


def window_drills(a):
    for switch in [False, True]:
        kind = "skuswitch" if switch else "drill"
        for r in range(1, a.rounds + 1):
            yield [Run("drill", m, f"{m}-{kind}-r{r}", a.concurrency, a.users, switch=switch)
                   for m in MODES[1:]]
    for r in range(1, a.rounds + 1):
        yield [Run("drill", "SYNC_DB", f"SYNC_DB-drill-r{r}", a.concurrency, a.users)]


def window_draws(a):
    if not a.smoke and a.users != 100000:
        raise SystemExit("正式 draw 窗口使用十万条登记")
    seeds = ("s1", "s2", "s3")
    for i, seed in enumerate(seeds[:a.rounds] if a.smoke else seeds, 1):
        yield [Run("draw", seed, f"seed-{i}", 10, a.users)]


def payment_runs(a):
    for i in range(1, (1 if a.smoke else 3) + 1):
        yield [Run("payment", "race", f"run-{i}", 4, 300 if a.smoke else 3000)]


def fcfs_runs(a):
    for i in range(1, (1 if a.smoke else 3) + 1):
        yield [Run("fcfs", "kill", f"run-{i}", 200, 10000 if a.smoke else 100000)]


def gateway_drills(a):
    for round_number in range(1, a.rounds + 1):
        yield [Run("ai", "gateway-drill", f"gateway-drill-{round_number}", 20, 225)]


def ai_runs(a):
    yield from gateway_drills(a)
    yield [Run("ai", "moderation-drill", "moderation-drill-1", 100, 2000)]
    for n in range(1, (a.rounds if a.smoke else 3) + 1):
        yield [Run("ai", "posts", f"posts-frozen-{n}", 4, 350)]
    yield [Run("ai", "posts", "posts-prodtimeout-frozen-1", 4, 350)]
    split, items = ("dev", 30) if a.smoke else ("frozen", 120)
    for round_number in range(1, (a.rounds if a.smoke else 3) + 1):
        yield [Run("ai", "announcements", f"announcements-{split}-{round_number}", 4, items)]


def ai_command(run, a):
    if run.mode == "gateway-drill":
        return ["ai/gateway-drill.sh"]
    if run.mode == "moderation-drill":
        return ["ai/moderation-drill.sh"]
    if run.mode == "announcements":
        split = "dev" if a.smoke else "frozen"
        return ["ai/eval.sh", "announcements", "--split", split, "--concurrency",
                str(run.concurrency), "--max-calls", "200"] + (["--stub"] if a.smoke else [])
    profile = "prod" if "prodtimeout" in run.name else "eval"
    return ["ai/eval.sh", "posts", "--round", run.name.rsplit("-", 1)[1], "--timeouts", profile,
            "--concurrency", str(run.concurrency)] + (["--stub"] if a.smoke else [])


def drill_command(run, a):
    return ["drill.sh", run.mode, "1000", str(a.failover_at), str(run.concurrency),
            str(run.users), run.name] + (["--sku-switch"] if run.switch else [])


def mode_command(run, a):
    return ["mode-run.sh", run.mode, run.name, str(run.concurrency), str(run.users), run.cpus]


@dataclass(frozen=True)
class Block:
    plan: Callable
    command: Callable


BLOCKS = {
    "drill": Block(window_drills, drill_command),
    "modes": Block(window_modes, mode_command),
    "draw": Block(window_draws, lambda run, a: ["draw-bench.sh", "--seed", run.mode, "--users", str(run.users)]),
    "fcfs": Block(fcfs_runs, lambda run, a: ["fcfs-kill-drill.sh"]),
    "payment": Block(payment_runs, lambda run, a: ["payment-race.sh"]),
    "ai": Block(ai_runs, ai_command),
}


def read(p):
    return json.loads(p.read_text())


def write(p, data):
    tmp = p.with_suffix(".tmp")
    tmp.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n")
    tmp.replace(p)


def cmd(*args):
    return subprocess.check_output(args, text=True).strip()


def build():
    jar = HERE.parent / "target/fairdrop-1.0.0.jar"
    return dict(commit=cmd("git", "-C", HERE.parent, "rev-parse", "HEAD"),
                jarSha256=hashlib.sha256(jar.read_bytes()).hexdigest())


def run_path(root, run):
    return root / run.block / run.name if os.getenv("BENCH_WINDOW") else root / run.name


def estimate(run, smoke=False):
    candidates = []
    drill = run.mode in ("gateway-drill", "moderation-drill")
    evaluation = run.mode in ("posts", "announcements")
    filename = "drill-summary.json" if drill else "score.json" if evaluation else "summary.json"
    for p in RESULTS.glob("**/DONE"):
        parent = p.parent
        if any(part.startswith(".") or part.endswith(".partial") for part in parent.relative_to(RESULTS).parts):
            continue
        flat = parent.parent == RESULTS
        if not flat and parent.parent.name != run.block:
            continue
        source = parent / filename
        if not source.is_file():
            continue
        done = read(p)
        if not isinstance(done, dict) or (flat and done.get("block") != run.block):
            continue
        if not all(isinstance(done.get(k), (int, float)) for k in ("end", "seconds")):
            continue
        if drill:
            # 六段探针数与并发固定，轮次不影响规模。
            if re.fullmatch(rf"{run.mode}-[0-9]+", parent.name):
                candidates.append((done["end"], done["seconds"]))
            continue
        s = read(source)
        if not isinstance(s, dict):
            continue
        if evaluation:
            # Only an equivalent corpus and timeout profile can supply a duration.
            if (s.get("set") == run.mode and s.get("split") in ("dev", "frozen")
                    and re.sub(r"-[0-9]+$", "", parent.name) == re.sub(r"-[0-9]+$", "", run.name)
                    and s.get("items") == run.users and s.get("concurrency") == run.concurrency
                    and s.get("stub") is smoke and s.get("valid") is True):
                candidates.append((done["end"], done["seconds"]))
            continue
        if run.block not in ("modes", "drill"):
            if parent.name == run.name and isinstance(s.get("users"), int) and s["users"] > 0:
                candidates.append((done["end"], done["seconds"] * run.users / s["users"]))
            continue
        is_drill = isinstance(s.get("failover"), dict)
        if (s.get("ackMode") == run.mode and s.get("concurrency") == run.concurrency and
                isinstance(s.get("users"), int) and s["users"] > 0 and
                is_drill == (run.block == "drill") and ("skuSwitch" in (s.get("failover") or {})) == run.switch and
                (parent.name.startswith("cpu" + run.cpus + "-") if run.cpus else not parent.name.startswith("cpu"))):
            candidates.append((done["end"], done["seconds"] * run.users / s["users"]))
    return f"约 {max(candidates)[1]:.0f} 秒" if candidates else "未测"


def eval_receipt_status(run, path, options):
    """Verify the existing round in place before observing the current host or acquiring a key."""
    args = ai_command(run, options)
    flags = ["--smoke"] if options.smoke else []
    env = dict(os.environ, BENCH_RUN_NAME=run.name)
    env.pop("DEEPSEEK_API_KEY", None)
    result = subprocess.run([HERE / args[0], *args[1:], *flags, "--verify-done"], env=env)
    # Code 4 identifies a matching, invalid regular posts round; the original host still owns its verdict.
    retry = run.mode == "posts" and result.returncode == 4
    if not retry:
        result.check_returncode()
    done = read(path / "DONE")
    cpu, clock = done.get("otherCpuMean"), done.get("clockExceeded")
    if type(clock) is not bool or type(cpu) not in (int, float) or not math.isfinite(cpu) or cpu < 0:
        sys.exit(f"{path} 缺少原轮时钟或 CPU 证据，请换窗口")
    if not options.smoke:
        if clock:
            return "clock"
        if cpu > float(CONF["OTHER_CPU_MAX"]):
            return "busy"
    return "retry" if retry else "complete"


def execute(group, root, a, identity, block_clock="", credential=""):
    paths = [run_path(root, run) for run in group]
    base = paths[0].parent
    base.mkdir(parents=True, exist_ok=True)
    receipt = base / (".group-" + paths[0].name + ".json")
    spec = dict(build=identity, runs=[asdict(run) for run in group], smoke=a.smoke,
                warmup=a.warmup, failover=a.failover_at if group[0].block == "drill" else None)
    eval_round = group[0].mode in ("posts", "announcements")
    previous = read(receipt) if receipt.exists() else None
    if previous is not None:
        if previous["spec"] != spec:
            sys.exit(f"{receipt.name} 的配置或构建已经变化，请换窗口")
        if not eval_round and previous["complete"] and all((p / "DONE").is_file() for p in paths):
            return
    elif group[0].mode != "posts" and any(p.exists() for p in paths):
        sys.exit(f"{base} 下已有同名结果，无法确认来自同一配对，请换窗口")

    def restart():
        # 同轮已发布的成员整组移走，仍参与窗口不变量检查。
        old = [p for p in paths if p.exists()]
        if old:
            dest = base / ".rejected" / str(time.time_ns())
            dest.mkdir(parents=True)
            for p in old:
                if not (p / "DONE").is_file():
                    sys.exit(f"保留已有目录 {p}，请换窗口")
                p.rename(dest / p.name)

    flags = ["--smoke"] if a.smoke else []
    key = ""
    if eval_round:
        # 每组 AI 评测只有一轮；DONE 发布后可能尚未来得及写组回执。
        run, = group
        path, = paths
        status = eval_receipt_status(run, path, a) if (path / "DONE").is_file() else "missing"
        if status == "complete":
            if not previous or not previous["complete"]:
                write(receipt, dict(spec=spec, complete=True))
            return
        if status == "clock":
            restart()
            sys.exit(3)
        if not a.smoke:
            key = credential() if callable(credential) else credential
            if not key:
                sys.exit("正式评测需要 DEEPSEEK_API_KEY")
        if status == "busy":
            restart()
    write(receipt, dict(spec=spec, complete=False))
    for _ in range(3):
        if not eval_round:
            restart()
        for run, path in zip(group, paths):
            check_stop()
            with tempfile.NamedTemporaryFile(mode="w+", dir=base) as snapshot:
                snapshot.write(block_clock() if callable(block_clock) else block_clock)
                snapshot.flush()
                gate = subprocess.run([HERE / "hostcheck.sh", "--sample", *flags], stdout=snapshot)
                snapshot.flush()
                if gate.returncode == 2 and not a.smoke:
                    if not eval_round:
                        restart()
                    subprocess.run([HERE / "hostcheck.sh"], check=True)
                    break
                if gate.returncode != 2 or not a.smoke:
                    gate.check_returncode()
                env = dict(os.environ, BENCH_HOST_BEFORE=snapshot.name, BENCH_RUN_NAME=run.name,
                           BENCH_WARMUP_USERS=str(a.warmup))
                args = BLOCKS[run.block].command(run, a)
                try:
                    if key:
                        env["DEEPSEEK_API_KEY"] = key
                    command = [HERE / args[0], *args[1:], *flags] if eval_round else [HERE / args[0], *flags, *args[1:]]
                    subprocess.run(command, env=env, check=True)
                except subprocess.CalledProcessError as exc:
                    if exc.returncode == 3:
                        restart()
                    raise
            check_stop()
            done = read(path / "DONE")
            if done.get("clockExceeded") and not a.smoke:
                restart()
                sys.exit(3)
            busy = done["otherCpuMean"] > float(CONF["OTHER_CPU_MAX"])
            if busy and not a.smoke:
                restart()
                time.sleep(a.cooldown)
                break
            time.sleep(a.cooldown)
        else:
            write(receipt, dict(spec=spec, complete=True))
            return
    sys.exit("配对连续三次被打断，已留档，请在空闲时续跑")


def main():
    entry = sys.argv[1]
    os.environ.pop("DEEPSEEK_API_KEY", None)
    p = argparse.ArgumentParser(prog="bench/window.sh" if entry == "window" else "bench/run-mode-matrix.sh")
    if entry == "window":
        p.add_argument("--credential-fd", type=int, help=argparse.SUPPRESS)
        p.add_argument("--window", required=True)
        p.add_argument("--segment", type=int, choices=SEGMENTS)
        choice = p.add_mutually_exclusive_group()
        choice.add_argument("--only", choices=sum(SEGMENTS.values(), []))
        choice.add_argument("--from", dest="start", choices=sum(SEGMENTS.values(), []))
        p.add_argument("--concurrency", type=int, default=200, help="演练块的并发")
        p.add_argument("--failover-at", type=int, default=20)
    else:
        p.set_defaults(window=os.getenv("BENCH_WINDOW"), failover_at=20)
        p.add_argument("--concurrency", default="50,200,500")
        p.add_argument("--modes", default=",".join(MODES))
        p.add_argument("--mysql-cpus", default="")
        p.add_argument("--aa", choices=MODES)
        p.add_argument("--profile", choices=["bench"], default="bench")
    p.add_argument("--dry-run", action="store_true")
    p.add_argument("--users", type=int, default=100000)
    p.add_argument("--rounds", type=int, default=3)
    p.add_argument("--smoke", action="store_true", help="仅 local- 窗口，记录干扰并继续演练")
    p.add_argument("--warmup", type=int, default=20000)
    p.add_argument("--cooldown", type=int, default=60)
    a = p.parse_args(sys.argv[2:])
    @cache
    def credential():
        if entry == "window" and a.credential_fd is not None:
            with os.fdopen(a.credential_fd) as pipe:
                return pipe.read()
        return ""

    if a.window and (not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._-]*", a.window) or a.window.endswith(".partial")):
        p.error("无效的窗口名")
    if a.smoke and not (a.window or "").startswith("local-"):
        p.error("--smoke 只接受 local- 窗口")
    if min(a.users, a.rounds, a.warmup, a.failover_at) < 1 or a.cooldown < 0:
        p.error("人数、轮数和切主秒数必须为正，冷却秒数不能为负")
    if a.window:
        os.environ["BENCH_WINDOW"] = a.window
    root = RESULTS / a.window if a.window else RESULTS
    if entry == "window":
        blocks = list(SEGMENTS[a.segment]) if a.segment else sum(SEGMENTS.values(), [])
        for block in [a.only, a.start]:
            if block and block not in blocks:
                p.error(f"{block} 不属于这个 segment")
        blocks = [a.only] if a.only else blocks[blocks.index(a.start):] if a.start else blocks
        if not blocks:
            print(f"segment {a.segment} 尚无可执行块")
            return
        if a.concurrency < 1:
            p.error("并发必须为正")
        groups = [g for block in blocks for g in BLOCKS[block].plan(a)]
    else:
        if not re.fullmatch(r"[0-9]+(,[0-9]+)*", a.concurrency):
            p.error("--concurrency 需要以逗号分隔的整数")
        levels = [int(x) for x in a.concurrency.split(",")]
        modes = a.modes.split(",")
        if min(levels) < 1 or len(set(levels)) != len(levels) or len(set(modes)) != len(modes) or set(modes)-set(MODES):
            p.error("并发或模式列表无效")
        if a.mysql_cpus and not re.fullmatch(r"[0-9]+(\.[0-9]+)?", a.mysql_cpus):
            p.error("--mysql-cpus 必须是正数")
        if a.mysql_cpus and (float(a.mysql_cpus) <= 0 or a.aa):
            p.error("限核档需要正数，并与 A/A 分开")
        groups = list(mode_groups([a.aa]*2 if a.aa else modes, levels, a.rounds, a.users, a.mysql_cpus, bool(a.aa)))
    if a.dry_run:
        for g in groups:
            for run in g:
                unit = {"gateway-drill": "次探针 峰值并发", "posts": "条帖子 并发",
                        "announcements": "条公告 并发"}.get(run.mode, "人 并发")
                print(f"{run.block}/{run.name}  {run.users} {unit} {run.concurrency}  {estimate(run, a.smoke)} + 冷却 {a.cooldown} 秒")
        return
    root.mkdir(parents=True, exist_ok=True)
    identity = build()
    manifest = root / "window.json"
    if entry == "window":
        machine = dict(model=cmd("sysctl", "-n", "hw.model"), cpu=cmd("sysctl", "-n", "machdep.cpu.brand_string"),
                       cores=cmd("sysctl", "-n", "hw.logicalcpu"),
                       memoryBytes=cmd("sysctl", "-n", "hw.memsize"),
                       vm=cmd("docker", "info", "-f", "{{.NCPU}} CPUs {{.MemTotal}} bytes"))
        attributes = dict(**identity, machine=machine, thresholds=CONF, allowlistSha256=allowlist_digest(), smoke=a.smoke)
        data = read(manifest) if manifest.exists() else dict(**attributes, start=now(), planned=[])
        if any(data[k] != v for k, v in attributes.items()):
            sys.exit("同名窗口的构建或环境已变，请换窗口")
        data.pop("end", None)
        data["planned"] = sorted(set(data["planned"]) | {f"{r.block}/{r.name}" for g in groups for r in g})
        write(manifest, data)
    @cache
    def block_clock(block):
        flags = ["--smoke"] if a.smoke else []
        probe = subprocess.run([HERE / "hostcheck.sh", "--clock", *flags], text=True, stdout=subprocess.PIPE)
        print(probe.stdout, end="", flush=True)
        probe.check_returncode()
        return "blockClock " + probe.stdout

    for g in groups:
        check_stop()
        execute(g, root, a, identity, lambda: block_clock(g[0].block), credential)
    check_stop()
    if entry == "window":
        complete = all((root / name / "DONE").is_file() for name in data["planned"])
        if complete and all(read(p)["complete"] for p in root.glob("*/.group-*.json")):
            data["end"] = now()
        write(manifest, data)


def now():
    return dt.datetime.now(dt.timezone.utc).isoformat()


if __name__ == "__main__":
    signal.signal(signal.SIGHUP, request_stop)
    try:
        main()
    except subprocess.CalledProcessError as exc:
        sys.exit(exc.returncode)
