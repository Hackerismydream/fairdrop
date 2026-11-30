"""Measure the process trees of three initialized idle ACP clients, without a model call."""

import json
import os
from pathlib import Path
import select
import signal
import subprocess
import tempfile


def request(process, request_id, method, params):
    request = {"jsonrpc": "2.0", "id": request_id, "method": method, "params": params}
    process.stdin.write(json.dumps(request) + "\n")
    process.stdin.flush()
    if not select.select([process.stdout], [], [], 90)[0]:
        raise TimeoutError(method)
    line = process.stdout.readline()
    if not line:
        raise RuntimeError(f"dsh exited during {method}")
    response = json.loads(line)
    if response.get("id") != request_id or "error" in response:
        raise RuntimeError(f"{method} failed")
    return response["result"]


def rss_kib(pid, rows):
    total = rows[pid][1]
    for child, (parent, _) in rows.items():
        if parent == pid:
            total += rss_kib(child, rows)
    return total


def measure():
    executable = Path(__file__).resolve().parent / "node_modules/.bin/dsh"
    processes = []
    with tempfile.TemporaryDirectory() as root:
        try:
            for index in range(3):
                path = Path(root, str(index))
                path.mkdir()
                env = {"PATH": os.environ["PATH"], "HOME": str(path), "DSH_HOME": str(path / "dsh"),
                       "DSH_TELEMETRY_DISABLED": "1"}
                process = subprocess.Popen([executable, "--profile", "acp"], cwd=path, env=env,
                                           stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                           stderr=subprocess.DEVNULL, text=True, start_new_session=True)
                processes.append(process)
                init = request(process, 1, "initialize", {"protocolVersion": 1, "clientCapabilities": {}})
                if init["protocolVersion"] != 1 or init["authMethods"]:
                    raise RuntimeError("Unexpected initialize result")
                if request(process, 2, "authenticate", {"methodId": "spike-unknown"}) != {}:
                    raise RuntimeError("Unexpected authenticate result")
            snapshot = subprocess.check_output(["ps", "-axo", "pid=,ppid=,rss="], text=True)
            rows = {pid: (parent, rss) for pid, parent, rss in
                    (map(int, line.split()) for line in snapshot.splitlines())}
            sizes = [rss_kib(p.pid, rows) for p in processes]
            print("ACP v1: authMethods=[], authenticate(spike-unknown)={} on all three")
            print(f"RSS KiB per initialized dsh tree: {sizes}; sum: {sum(sizes)}")
        finally:
            for process in processes:
                process.stdin.close()
                try:
                    process.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    os.killpg(process.pid, signal.SIGKILL)
                    process.wait()
                process.stdout.close()


if __name__ == "__main__":
    measure()
