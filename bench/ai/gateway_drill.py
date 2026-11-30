"""gateway-drill.sh 的六段探针和对账。"""
import collections
import concurrent.futures
import itertools
import json
from pathlib import Path
import subprocess
import sys
import threading
import time
import urllib.request

ANN = "ANNOUNCEMENT_CHECK"
POST = "POST_MODERATION"


class Drill:
    def __init__(self, app_port, stub_port, token_file, run_id, result, mysql_container, window):
        self.app = f"http://127.0.0.1:{int(app_port)}/api/admin"
        self.stub = f"http://127.0.0.1:{int(stub_port)}"
        self.token = Path(token_file).read_text().strip()
        self.run_id = run_id
        self.mysql_container = mysql_container
        self.window = window
        self.result = Path(result)
        self.sequence = itertools.count(1)
        self.sections = []

    def http(self, url, body=None):
        data = None if body is None else json.dumps(body).encode()
        headers = {"Content-Type": "application/json"}
        if url.startswith(self.app + "/"):
            headers["Authorization"] = "Bearer " + self.token
        req = urllib.request.Request(url, data=data, headers=headers)
        with urllib.request.urlopen(req, timeout=15) as response:
            return json.load(response)

    def stats(self):
        return self.http(self.stub + "/__stats")

    def config(self, **settings):
        return self.http(self.stub + "/__config", settings)

    def state(self, feature):
        features = self.http(self.app + "/ai/features")["features"]
        return next(f["breaker"]["state"] for f in features if f["feature"] == feature)

    def probe(self, feature, recover=False):
        n = next(self.sequence)
        run = self.run_id + ("-recover" if recover else "")
        result = self.http(self.app + "/bench/ai/probe", dict(feature=feature, n=n, runId=run, token=str(n)))
        if result["reused"]:
            raise RuntimeError("演练探针发生复用")
        return result

    def begin(self, feature=ANN, recovering=False, **settings):
        wait_for(lambda: self.stats()["inFlight"] == 0)
        normal = dict(latency_ms=0, timeout_rate=0, error_rate=0, rate_limit_rate=0,
                      malformed_rate=0, schema_bad_rate=0)
        if not recovering and self.state(feature) != "CLOSED":
            self.config(**normal)
            def recover():
                if self.state(feature) == "HALF_OPEN":
                    self.probe(feature, recover=True)
                return self.state(feature) == "CLOSED"
            wait_for(recover)
        self.config(reset=True)
        self.config(**{**normal, **settings})

    def batch(self, count, concurrency, feature=ANN, on_result=None, simultaneous=False):
        barrier = threading.Barrier(concurrency) if simultaneous else None
        def one():
            if barrier:
                barrier.wait(timeout=10)
            return self.probe(feature)
        rows = []
        with concurrent.futures.ThreadPoolExecutor(concurrency) as pool:
            futures = [pool.submit(one) for _ in range(count)]
            for future in concurrent.futures.as_completed(futures):
                row = future.result()
                if on_result:
                    on_result(row)
                rows.append(row)
        return rows

    def record(self, name, rows):
        stats = self.stats()
        report = dict(stage=name, statuses=dict(collections.Counter(r["status"] for r in rows)),
                      attempts=sum(r["attempts"] for r in rows), stub=stats)
        self.sections.append(report)
        print(json.dumps(report, ensure_ascii=False), flush=True)
        return report

    def run(self):
        self.begin()
        normal = self.record("正常", self.batch(50, 2))
        self.begin(error_rate=.2)
        partial = self.record("部分 500", self.batch(50, 2))
        self.begin(timeout_rate=1)
        first_open = []
        def observe(row):
            if row["status"] == "CIRCUIT_OPEN" and not first_open:
                first_open.append(self.stats()["requests"])

        timeout = self.record("全部超时", self.batch(30, 2, on_result=observe))
        still_open = self.state(ANN) == "OPEN"
        self.begin(recovering=True, latency_ms=500)
        wait_for(lambda: self.state(ANN) == "HALF_OPEN")
        peers = self.batch(10, 10, simultaneous=True)
        probe_requests = self.stats()["requests"]
        self.config(latency_ms=0)
        serial = self.batch(5, 1)
        self.record("恢复", peers + serial)
        closed = self.state(ANN) == "CLOSED"
        self.begin(POST)
        budget = self.record("预算", self.batch(60, 1, POST))
        self.begin(latency_ms=600)
        limited = self.record("并发", self.batch(20, 20, simultaneous=True))

        # run_id 由入口生成，只允许确切前缀，排除相同业务日的恢复探针。
        import re
        if not re.fullmatch(r"gateway-[0-9-]+", self.run_id):
            raise ValueError("演练编号格式错误")
        query = f"SELECT COALESCE(SUM(attempts),0) FROM fd_ai_call WHERE call_key LIKE 'PROBE:{self.run_id}:%'"
        total = int(subprocess.check_output(["docker", "exec", self.mysql_container, "mysql",
                    "-ufairdrop", "-pfairdrop", "-NB", "fairdrop_bench", "-e", query], stderr=subprocess.DEVNULL))
        invariants = dict(unrecordedRequests=sum(s["stub"]["requests"] for s in self.sections) - total,
                          maxInFlightOverLimit=limited["stub"]["maxInFlight"] - 2,
                          budgetOverrun=budget["stub"]["requests"] - 30,
                          requestsWhileOpen=timeout["stub"]["requests"] - first_open[0] if first_open else None)
        invariants["excessInFlight"] = max(0, invariants["maxInFlightOverLimit"])
        validity_checks = [
            (normal["statuses"] == {"OK": 50}, "正常段未全部成功"),
            (partial["stub"]["byResult"].get("500", 0) > 0 and partial["attempts"] > 50, "部分 500 段未触发故障或重试"),
            (timeout["stub"]["byResult"].get("timeout", 0) > 0 and still_open and first_open, "全部超时段未观测到超时和熔断"),
            (probe_requests == 1 and sum(r["status"] == "CIRCUIT_OPEN" for r in peers) == 9
             and all(r["status"] == "OK" for r in serial) and closed, "半开探测或后续恢复未达预期"),
            (budget["statuses"] == {"OK": 30, "BUDGET_EXCEEDED": 30}, "预算段未达到预期放行与拒绝数"),
            (limited["statuses"] == {"OK": 2, "CONCURRENCY_LIMITED": 18}, "并发段未达到预期放行与拒绝数"),
        ]
        failures = dict(invariant=[f"{k} = {invariants[k]}，要求为 0"
                                   for k in ("unrecordedRequests", "excessInFlight", "budgetOverrun", "requestsWhileOpen")
                                   if invariants[k] is not None and invariants[k] != 0],
                        validity=[reason for ok, reason in validity_checks if not ok])
        valid = not any(failures.values())
        doc = dict(runId=self.run_id, scope="冒烟，不上简历" if self.window.startswith("local-") else "窗口演练",
                   valid=valid, stages=self.sections, recoveryProbeRequests=probe_requests,
                   firstOpenRequestCount=first_open[0] if first_open else None, recordedAttempts=total, **invariants)
        path = self.result / "drill-summary.json"
        path.write_text(json.dumps(doc, indent=2, ensure_ascii=False) + "\n")
        (self.result / "checks.txt").write_text(
            "\n".join([f"{k} = {v}" for k, v in invariants.items()] + failures["invariant"] + failures["validity"])
            + ("\n六段有效性检查通过\n" if valid else "\n"))
        if not valid:
            (self.result / "FAILED").write_text(json.dumps(failures, ensure_ascii=False) + "\n")
        print(path, invariants, "valid =", valid)
        return valid


def wait_for(condition):
    deadline = time.monotonic() + 30
    while not condition():
        if time.monotonic() >= deadline:
            raise TimeoutError("等待在途归零或熔断状态变化超时")
        time.sleep(.1)


if __name__ == "__main__":
    sys.exit(0 if Drill(*sys.argv[1:]).run() else 1)
