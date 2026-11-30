"""用真实 HTTP、数据库时间戳和独立复算进程核对一场 FixedBeacon 抽签。"""
import collections
import concurrent.futures
import datetime as dt
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.request

HERE = Path(__file__).resolve().parent
VERIFY = HERE.parent / "tools/draw-verify/verify_draw.py"
FILES = ("draw.json", "entries.csv", "exclusions.csv", "results.csv", "log.ndjson")


class InvariantError(ValueError):
    pass


def require(condition, reason):
    if not condition:
        raise InvariantError(reason)


def write(path, data):
    path.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", encoding="utf8")


class Api:
    def __init__(self, port, token):
        self.base = f"http://127.0.0.1:{int(port)}"
        self.token = token

    def get(self, path, method="GET"):
        headers = {"Authorization": "Bearer " + self.token} if path.startswith("/api/admin/") else {}
        req = urllib.request.Request(self.base + path, method=method, headers=headers)
        try:
            with urllib.request.urlopen(req, timeout=120) as response:
                return response.read()
        except urllib.error.HTTPError as exc:
            raise RuntimeError(f"{method} {path} 返回 HTTP {exc.code}，{exc.read(500).decode()}") from exc

    def fixture(self, users):
        result = json.loads(self.get(f"/api/admin/bench/draw-fixtures?users={users}", "POST"))
        require(result["registrations"] == users, "实际造数人数与请求不同")
        return result

    def ready(self, drop, users):
        path = f"/api/admin/drops/{drop}/draw-readiness"
        initial = json.loads(self.get(path))
        if not initial["ready"]:
            # 只估算第一次重查的时间，最终以服务端 ready 为准。
            wait = (dt.datetime.fromisoformat(initial["closesAt"][:19]) - dt.datetime.fromisoformat(initial["redisTime"][:19])
                    + dt.timedelta(milliseconds=initial["settleAfterCloseMillis"])).total_seconds()
            time.sleep(min(120, max(0, wait)))
        state = poll(lambda: json.loads(self.get(path)), lambda doc: doc["ready"], "发售可冻结")
        require(state["dbRegistrations"] == users, "readiness 的库中登记人数不符")
        return state

    def public_log(self):
        data = bytearray()
        after = 0
        while True:
            page = self.get(f"/api/draws/log?after={after}")
            if not page:
                return bytes(data)
            last = json.loads(page.splitlines()[-1])["seq"]
            require(last > after, "公示日志游标未推进")
            after = last
            data.extend(page)


def poll(get, done, target, timeout=240):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        doc = get()
        if done(doc):
            return doc
        time.sleep(0.3)
    raise RuntimeError(f"等待{target}超时，最后状态 {doc.get('status', doc.get('reasons'))}")


def observe_commitment(initial, committed, log, observed, drop):
    c = committed["commitment"]
    cfg = json.loads(initial["configSnapshot"])
    chain = cfg["beacon"]["chain"]
    round_time = dt.datetime.fromtimestamp(chain["genesis"] + (c["beaconRound"]-1)*chain["period"], dt.timezone.utc)
    committed_at = dt.datetime.fromisoformat(c["committedAt"])
    require(initial["configHash"] == c["configHash"] and cfg["beacon"]["round"] == c["originalRound"],
            "发布时的配置或轮次与承诺不符")
    require(any(json.loads(line)["dropId"] == drop for line in log.splitlines()), "轮次产生前公示日志中没有本场")
    require(dt.datetime.fromisoformat(cfg["closesAt"]) <= committed_at <= observed < round_time
            and committed_at + dt.timedelta(milliseconds=cfg["commitLeadMillis"]) <= round_time,
            "未观察到截止后且实际轮次产生前的名单承诺")
    return dict(observedAt=observed.isoformat(), roundAt=round_time.isoformat(),
                document=committed, lastPublicSeq=json.loads(log.splitlines()[-1])["seq"])


def collect(api, drop, users, out, publish_timeout):
    path = f"/api/drops/{drop}/draw"
    def document():
        return json.loads(api.get(path))
    initial = document()
    require(initial["status"] == "PENDING", "未在冻结前观察到已发布的配置")
    write(out / "readiness.json", api.ready(drop, users))
    committed = poll(document, lambda d: d["status"] != "PENDING", "自动冻结")
    require(committed["status"] == "COMMITTED", "观察承诺时已经取种")
    log = api.public_log()
    observed = dt.datetime.now(dt.timezone.utc)
    write(out / "commit-observation.json", observe_commitment(initial, committed, log, observed, drop))
    (out / "log.ndjson").write_bytes(log)
    poll(document, lambda d: d["status"] == "PUBLISHED", "结果公布", publish_timeout)
    (out / "draw.json").write_bytes(api.get(path))
    final = json.loads((out / "draw.json").read_bytes())
    require(final["commitment"] == committed["commitment"] and final["configSnapshot"] == initial["configSnapshot"],
            "公布结果时的承诺或配置发生变化")
    for name in FILES[1:4]:
        (out / name).write_bytes(api.get(path + "/" + name))
    return final


def replay(directory, drop):
    return subprocess.run([sys.executable, "-I", VERIFY, directory, "--drop", str(drop), "--log"],
                          stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)


def flip(value):
    return ("0" if value[0] != "0" else "1") + value[1:]


def check_tampering(out, drop):
    expected = {"results.csv": "results.csv 第 1 行不符", "entries.csv": "entries.csv 哈希不符",
                "draw.json": "种子与随机数不符", "log.ndjson": "日志第 1 行哈希不符"}
    evidence = {}
    with tempfile.TemporaryDirectory() as tmp:
        sample = Path(tmp)
        for name in FILES:
            shutil.copyfile(out / name, sample / name)
        for name, message in expected.items():
            file = sample / name
            if name.endswith(".csv"):
                with file.open("r+b") as f:
                    first = f.read(1)
                    f.seek(0)
                    f.write(b"0" if first != b"0" else b"1")
            elif name == "draw.json":
                doc = json.loads(file.read_bytes())
                doc["seed"] = flip(doc["seed"])
                write(file, doc)
            else:
                lines = file.read_bytes().splitlines()
                entry = json.loads(lines[0])
                entry["entryHash"] = flip(entry["entryHash"])
                lines[0] = json.dumps(entry).encode()
                file.write_bytes(b"\n".join(lines) + b"\n")
            check = replay(sample, drop)
            evidence[name] = dict(exitCode=check.returncode, output=check.stdout.strip())
            write(out / "tamper.json", evidence)
            require(check.returncode != 0 and message in check.stdout, f"{name} 篡改未按预期检出")
            shutil.copyfile(out / name, file)


def sql(query):
    return subprocess.check_output(["bash", "-c", 'source "$1"; mysql_bench -e "$2"',
                                    "_", HERE / "lib.sh", query], text=True).strip().split("\t")


def freeze_race(api, out):
    fixture = api.fixture(2)
    drop = int(fixture["dropId"])
    api.ready(drop, 2)
    barrier = threading.Barrier(10)
    def freeze(_):
        barrier.wait(timeout=20)
        return json.loads(api.get(f"/api/admin/drops/{drop}/draw", "POST"))["commitment"]
    with concurrent.futures.ThreadPoolExecutor(max_workers=10) as pool:
        commitments = list(pool.map(freeze, range(10)))
    counts = sql(f"SELECT (SELECT COUNT(*) FROM fd_draw WHERE drop_id={drop}), "
                 f"(SELECT COUNT(*) FROM fd_draw_commit_log WHERE drop_id={drop}), "
                 f"(SELECT COUNT(*) FROM fd_draw_entry WHERE drop_id={drop})")
    require(counts == ["1", "1", "2"] and commitments[0] and all(c == commitments[0] for c in commitments),
            "并发冻结的场次、承诺、日志或名单人数不符")
    poll(lambda: json.loads(api.get(f"/api/drops/{drop}/draw")), lambda d: d["status"] == "PUBLISHED",
         "并发场公布", 240 + fixture["freezeMarginMillis"] / 1000)
    write(out / "freeze-race.json", dict(dropId=drop, requests=len(commitments), draws=1, logEntries=1, entries=2))


def run(api, out, seed, users):
    fixture = api.fixture(users)
    drop = int(fixture["dropId"])
    margin = fixture["freezeMarginMillis"]
    doc = collect(api, drop, users, out, 240 + margin / 1000)
    c = doc["commitment"]
    require(doc["randomness"] == hashlib.sha256(f"fixed:{seed}:{c['beaconRound']}".encode()).hexdigest(),
            "实际随机数与启动种子和轮次不符")
    buckets = collections.Counter(row.split(",")[1] for row in (out / "entries.csv").read_text().splitlines())
    require(c["entryCount"] == users and c["excludedCount"] == 0
            and sorted(buckets.values()) == [users // 2, (users + 1) // 2], "两款式的实际人数不符")
    check = replay(out, drop)
    (out / "verify.txt").write_text(check.stdout)
    require(check.returncode == 0 and f"{users} 行一致" in check.stdout, "公示文件未能逐条复算，见 verify.txt")
    check_tampering(out, drop)
    freeze_race(api, out)
    # 只有公开观察、复算、四项篡改和并发对账都成功，才留下这一份回执。
    write(out / "checks.json", dict(users=users, seed=seed, dropId=drop, freezeMarginMillis=margin,
          bucketEntries=buckets, winnersByBucket=doc["winnersByBucket"], replayVerified=True,
          tamperDetected=True, commitBeforeRound=True))


def finish(out, app_log):
    # JVM 退出后再读完整日志，覆盖初始化与关闭时仍在进行的扫描。
    summary = json.loads((out / "checks.json").read_bytes())
    doc = json.loads((out / "draw.json").read_bytes())
    c = doc["commitment"]
    cfg = json.loads(doc["configSnapshot"])
    drop = summary["dropId"]
    race = json.loads((out / "freeze-race.json").read_bytes())["dropId"]
    require(c["dropId"] == drop and race != drop, "计时场和并发场编号不符")
    chain = cfg["beacon"]["chain"]
    original = cfg["beacon"]["round"]
    original_time = dt.datetime.fromtimestamp(chain["genesis"] + (original-1)*chain["period"], dt.timezone.utc)
    deadline = original_time - dt.timedelta(milliseconds=cfg["commitLeadMillis"])
    slack = (deadline - dt.datetime.fromisoformat(c["committedAt"])) // dt.timedelta(milliseconds=1)
    hit = c["lateCommit"] is False
    summary.update(originalRound=original, beaconRound=c["beaconRound"], lateCommit=c["lateCommit"],
                   hitOriginalRound=hit, originalRoundSlackMillis=slack)
    write(out / "summary.json", summary)

    logs = app_log.read_text()
    records = re.findall(r"\b((?:freeze|results|roster-read|roster-written) drop=(\d+) [^\n]+)", logs)
    (out / "timing.log").write_text("".join(line + "\n" for line, _ in records))
    foreign = sorted({int(identity) for _, identity in records} - {drop, race})
    if foreign:
        raise RuntimeError(f"同一 JVM 还处理了其他发售，dropId={foreign}")
    if not hit or slack <= 0:
        raise RuntimeError(f"原轮次取样要求准时且余裕为正，lateCommit={c['lateCommit']}，余裕 {slack} ms")
    require(c["beaconRound"] == original, "准时标记与实际轮次不符")
    freeze = re.findall(rf"freeze drop={drop} automatic=(true|false) nanos=(\d+)$", logs, re.M)
    results = re.findall(rf"results drop={drop} rankNanos=(\d+) writeNanos=(\d+)$", logs, re.M)
    manual = re.findall(rf"freeze drop={race} automatic=(true|false) nanos=\d+$", logs, re.M)
    if len(freeze) != 1 or freeze[0][0] != "true" or len(results) != 1 or manual != ["false"]:
        raise RuntimeError("缺少唯一一次自动冻结、打分写入或并发场手动冻结的计时")

    status, micros = sql(f"SELECT status,TIMESTAMPDIFF(MICROSECOND,seeded_at,published_at) FROM fd_draw WHERE drop_id={drop}")
    elapsed = dt.datetime.fromisoformat(doc["publishedAt"]) - dt.datetime.fromisoformat(doc["seededAt"])
    require(status == "PUBLISHED" and int(micros) >= 0 and dt.timedelta(microseconds=int(micros)) == elapsed,
            "数据库取种至公布用时与公示时间不符")
    summary.update(seededAt=doc["seededAt"], publishedAt=doc["publishedAt"], seededToPublishedSeconds=int(micros)/1e6,
                   freezeMillis=int(freeze[0][1])/1e6, rankMillis=int(results[0][0])/1e6,
                   writeMillis=int(results[0][1])/1e6)
    write(out / "summary.json", summary)
    print(json.dumps(summary, ensure_ascii=False))


def main(argv):
    action, directory, *args = argv
    out = Path(directory)
    try:
        if action == "collect":
            port, token_file, seed, users = args
            run(Api(port, Path(token_file).read_text().strip()), out, seed, int(users))
        elif action == "finish":
            finish(out, Path(args[0]))
        else:
            raise ValueError(f"未知操作 {action}")
    except (OSError, ValueError, RuntimeError, KeyError, subprocess.SubprocessError) as exc:
        failed = dict(invariant=[], validity=[])
        failed["invariant" if isinstance(exc, InvariantError) else "validity"].append(str(exc))
        write(out / "FAILED", failed)
        (out / "checks.txt").write_text(str(exc) + "\n")
        print(str(exc), file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
