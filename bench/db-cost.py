"""由 LoadGen 在主轮开始前启动，按这场发售的落库进度截取全局计数。"""
import json
import pathlib
import select
import subprocess
import sys
import time

# -I 不把脚本目录放进 sys.path，只导入同目录的采样代码。
sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
from hostcheck import Mysql


def snapshot(db):
    counters = {}
    db.proc.stdin.write("SHOW GLOBAL STATUS WHERE Variable_name IN "
                        "('Com_commit','Com_insert','Innodb_os_log_fsyncs','Innodb_data_fsyncs');\n"
                        "SELECT 'end';\n")
    db.proc.stdin.flush()
    for line in db.proc.stdout:
        if line.strip() == "end":
            break
        name, count = line.split()
        counters[name] = int(count)
    if "Innodb_os_log_fsyncs" not in counters and "Innodb_data_fsyncs" not in counters:
        raise ValueError("MySQL 没有可用的 fsync 计数器")
    stat = subprocess.check_output(["docker", "exec", "fairdrop-mysql-1", "cat", "/sys/fs/cgroup/cpu.stat"], text=True)
    counters["usage_usec"] = int(dict(line.split() for line in stat.splitlines())["usage_usec"])
    return counters


def main():
    directory = pathlib.Path(sys.argv[1])
    drop, users = map(int, sys.argv[2:4])
    with Mysql() as db:
        before = snapshot(db)
        print("ready", flush=True)
        while True:
            n = int(db.query(f"SELECT COUNT(*) FROM fairdrop_bench.fd_registration WHERE drop_id={drop}"))
            if n == users:
                break
            # 父进程完成对账仍不足 N 行或中断，放弃这份成本。
            if select.select([sys.stdin], [], [], .25)[0]:
                sys.exit(f"发售 {drop} 观测到 {n}/{users} 行")
        after = snapshot(db)
    delta = {k: after[k] - v for k, v in before.items()}
    if min(delta.values()) < 0:
        sys.exit("采样期间计数器被重置")
    fsync = "Innodb_os_log_fsyncs" if "Innodb_os_log_fsyncs" in delta else "Innodb_data_fsyncs"
    per_k = 1000 / users
    cost = dict(dropId=drop, requests=users, dbRows=n, before=before, after=after, delta=delta, fsyncCounter=fsync,
                commitsPer1000=delta["Com_commit"] * per_k, insertsPer1000=delta["Com_insert"] * per_k,
                fsyncsPer1000=delta[fsync] * per_k, mysqlCpuSecondsPer1000=delta["usage_usec"] * per_k / 1e6)
    (directory / "db-cost.json").write_text(json.dumps(cost, indent=2) + "\n")


if __name__ == "__main__":
    main()
