"""macOS 宿主机、Colima 和 bench 中间件的采样。"""
import argparse
import hashlib
import math
import os
import pathlib
import re
import socket
import statistics
import subprocess
import sys
import time

HERE = pathlib.Path(__file__).resolve().parent
CONF = dict(line.split("=", 1) for line in (HERE / "hostcheck.conf").read_text().splitlines()
            if line and not line.startswith("#"))


def output(*args):
    return subprocess.check_output(args, text=True, timeout=30).strip()


def allowed_names():
    allowed = set(CONF["ALLOW_NAMES"].split(","))
    local = HERE / "hostcheck.local.conf"
    if local.is_file():
        allowed.update(name.strip() for name in local.read_text().splitlines() if name.strip())
    return allowed


def allowlist_digest():
    return hashlib.sha256("\n".join(sorted(allowed_names())).encode()).hexdigest()


def other_cpu():
    root = int(os.environ.get("BENCH_ROOT_PID", os.getpid()))
    ignored = {root, os.getpid()}
    pid_file = HERE / "out/app.pid"
    if pid_file.exists():
        ignored.add(int(pid_file.read_text()))
    allowed = allowed_names()
    processes = [line.split(None, 3) for line in output("ps", "-axo", "pid=,ppid=,pcpu=,comm=").splitlines()]
    parents = {int(pid): int(ppid) for pid, ppid, _, _ in processes}

    def in_tree(pid):
        while pid in parents and pid:
            if pid in ignored:
                return True
            pid = parents[pid]
        return False

    return sum(float(cpu) for pid, _, cpu, cmd in processes
               if pathlib.Path(cmd).name not in allowed and not in_tree(int(pid)))


def host():
    first = other_cpu()
    top = output("top", "-l", "2", "-n", "0")
    idle = float(re.findall(r"([\d.]+)% idle", top)[-1])
    cpu = (first + other_cpu()) / 2
    foreign = sum(tag != "project=fairdrop" for tag in output(
        "docker", "ps", "--format", 'project={{.Label "com.docker.compose.project"}}'
    ).splitlines())  # 每行对应一个运行的容器，包括没有标签的容器
    print(f"idle={idle:.2f}% otherCpu={cpu:.2f}% foreignContainers={foreign}", flush=True)
    return idle, cpu, foreign


class Mysql:
    """一条长连接，避免把 docker exec 的启动耗时计入往返和时钟差。"""
    def __enter__(self):
        self.proc = subprocess.Popen(["docker", "exec", "-i", "fairdrop-mysql-1", "sh", "-c",
                                     'export MYSQL_PWD="$MYSQL_PASSWORD"; exec mysql -u"$MYSQL_USER" -NBn'],
                                    stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True)
        self.query("SELECT 1")
        return self

    def query(self, sql):
        self.proc.stdin.write(sql + ";\n")
        self.proc.stdin.flush()
        row = self.proc.stdout.readline().strip()
        if not row:
            raise RuntimeError("MySQL 探针没有返回数据")
        return row

    def __exit__(self, *_):
        self.proc.stdin.close()
        self.proc.wait(timeout=10)
        self.proc.stdout.close()


def clock(db):
    samples = []
    for _ in range(5):
        t = time.time_ns() / 1e6
        vm = float(db.query("SELECT UNIX_TIMESTAMP(NOW(3))*1000"))
        end = time.time_ns() / 1e6
        samples.append((end - t, vm - (t + end) / 2))
    rtt, delta = min(samples)
    print(f"vmMinusHostMs={delta:.3f} clockRttMs={rtt:.3f}", flush=True)
    return abs(delta) <= 50


def percentile(values, fraction):
    return sorted(values)[math.ceil(len(values) * fraction) - 1]


def rtts(label, probe):
    samples = []
    for _ in range(100):
        t = time.monotonic_ns()
        probe()
        samples.append((time.monotonic_ns() - t) / 1e6)
    print(f"{label} n=100 p50Ms={percentile(samples, .5):.3f} p99Ms={percentile(samples, .99):.3f}")


def env(db):
    with socket.create_connection(("127.0.0.1", 26379), timeout=5) as sock, sock.makefile("rb") as stream:
        def ping():
            sock.sendall(b"*1\r\n$4\r\nPING\r\n")
            if stream.readline() != b"+PONG\r\n":
                raise RuntimeError("Redis PING 失败")
        rtts("redisProxyPing", ping)
    rtts("mysqlExecSelect1", lambda: db.query("SELECT 1"))


def baseline_report(rows):
    for name, col in zip(("idle", "otherCpu", "foreignContainers"), zip(*rows)):
        print(name, "min/p10/p50/p90/max", *(round(x, 2) for x in
              (min(col), percentile(col, .1), statistics.median(col), percentile(col, .9), max(col))))
    quiet = [r for r in rows if r[2] == 0]
    if quiet:
        idle = math.floor(percentile([r[0] for r in quiet], .1))
        cpu = math.ceil(percentile([r[1] for r in quiet], .9))
    else:
        print("整段有其他容器，只能给出候选阈值；正式窗口前应重测空闲基线")
        idle = math.ceil(max(r[0] for r in rows))
        cpu = math.floor(min(r[1] for r in rows))
    print(f"建议 IDLE_MIN={idle} OTHER_CPU_MAX={cpu} foreignContainers=0")


def main():
    p = argparse.ArgumentParser()
    g = p.add_mutually_exclusive_group()
    for flag in ["clock", "env", "sample", "monitor"]:
        g.add_argument("--" + flag, action="store_true")
    g.add_argument("--baseline", type=int, metavar="MINUTES")
    p.add_argument("--smoke", action="store_true", help="仅 local- 窗口可记录偏差后继续")
    p.add_argument("--wait", type=float, default=10, metavar="MINUTES")
    a = p.parse_args()
    if a.smoke and not re.fullmatch(r"local-[A-Za-z0-9._-]+", os.getenv("BENCH_WINDOW", "")):
        p.error("--smoke 需要 local- 窗口")
    if a.sample:
        print(f"allowlistSha256={allowlist_digest()}", flush=True)
    if a.monitor:
        print("epochSeconds,otherCpuPercent", flush=True)
        while True:
            print(f"{int(time.time())},{other_cpu():.2f}", flush=True)
            time.sleep(5)
    if a.baseline is not None:
        if a.baseline <= 0:
            p.error("--baseline 要大于 0")
        rows = []
        end = time.monotonic() + a.baseline * 60
        while time.monotonic() < end:
            rows.append(host())
            time.sleep(max(0, min(5, end - time.monotonic())))
        baseline_report(rows)
        return 0
    with Mysql() as db:
        if not clock(db):
            print("时钟超限，不作数", flush=True)
            if not a.smoke:
                return 3
        if a.env:
            env(db)
            return 0
        if a.clock:
            return 0
    end = time.monotonic() + 60 * a.wait
    while True:
        idle, cpu, foreign = host()
        if idle >= float(CONF["IDLE_MIN"]) and cpu <= float(CONF["OTHER_CPU_MAX"]) and foreign == 0:
            return 0
        if a.sample or time.monotonic() >= end:
            return 2
        time.sleep(max(0, min(30, end - time.monotonic())))


if __name__ == "__main__":
    sys.exit(main())
