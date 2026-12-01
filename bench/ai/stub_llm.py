#!/usr/bin/env python3
"""本机演练用的非流式模型桩。控制接口只监听回环地址。"""
import argparse
import hashlib
import json
import random
import re
import sys
import threading
import time
from pathlib import Path
from collections import Counter
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

RATES = ("timeout_rate", "error_rate", "rate_limit_rate", "malformed_rate", "schema_bad_rate")
OUTCOMES = ("timeout", "500", "429", "malformed", "schema_bad")


class State:
    def __init__(self, config, seed):
        self.lock = threading.Lock()
        self.random = random.Random(seed)
        self.config = {}
        self.counts = Counter()
        self.active = self.peak = 0
        self.configure(config)

    def configure(self, changes):
        with self.lock:
            settings = self.config.copy()
            for key, value in changes.items():
                key = key.replace("-", "_")
                if key in RATES and isinstance(value, (float, int)) and 0 <= value <= 1:
                    settings[key] = value
                elif key in ("latency_ms", "hang_ms") and isinstance(value, int) and value >= 0:
                    settings[key] = value
                elif key != "reset":
                    raise ValueError("参数无效")
            if sum(settings[k] for k in RATES) > 1:
                raise ValueError("故障比例之和超过 1")
            self.config = settings
            if changes.get("reset"):
                self.counts.clear()
                self.peak = self.active

    def begin(self, known):
        with self.lock:
            self.active += 1
            self.peak = max(self.active, self.peak)
            value = self.random.random()
            outcome = "ok"
            for name, key in zip(OUTCOMES, RATES):
                value -= self.config[key]
                if value < 0:
                    outcome = name
                    break
            if not known:
                outcome = "400"
            self.counts[outcome] += 1
            return outcome, self.config.copy()

    def end(self):
        with self.lock:
            self.active -= 1

    def stats(self):
        with self.lock:
            return dict(requests=sum(self.counts.values()), byResult=dict(self.counts),
                        inFlight=self.active, maxInFlight=self.peak)


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def send_json(self, status, doc, retry_after=None):
        data = json.dumps(doc, ensure_ascii=False).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        if retry_after:
            self.send_header("Retry-After", str(retry_after))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        if self.path == "/__stats":
            self.send_json(200, self.server.state.stats())
        else:
            self.send_json(404, {})

    def do_POST(self):
        try:
            data = json.loads(self.rfile.read(int(self.headers.get("Content-Length", 0))))
            if not isinstance(data, dict):
                raise ValueError()
            if self.path == "/__config":
                self.server.state.configure(data)
                self.send_json(200, self.server.state.stats())
            elif self.path == "/v1/messages":
                self.server.cs.reply(self, data)
            elif self.path == "/chat/completions":
                self.completion(data)
            else:
                self.send_json(404, {})
        except (ValueError, KeyError, IndexError, TypeError):
            self.send_json(400, {"error": "请求格式无效"})
        except (BrokenPipeError, ConnectionResetError):
            pass

    def completion(self, data):
        tag = self.headers.get("X-Fairdrop-Prompt", "")
        prompt_id = tag.partition("@")[0] if "@" in tag else ""
        outcome, config = self.server.state.begin(prompt_id in ("gateway-probe", "post-moderation", "announcement-extract"))
        try:
            time.sleep(config["latency_ms"] / 1000)
            if outcome == "timeout":
                time.sleep(config["hang_ms"] / 1000)
                self.close_connection = True
                return
            if outcome == "400":
                self.send_json(400, {"error": "未知提示词 " + tag})
                return
            if outcome in ("429", "500"):
                self.send_json(int(outcome), {}, 1 if outcome == "429" else None)
                return
            text = data["messages"][1]["content"]
            match = re.search(r"<<<正文开始>>>\n(.*?)\n<<<正文结束>>>", text, re.S)
            if not match:
                raise ValueError("缺少正文")
            block = match.group(1)
            if prompt_id == "gateway-probe":
                answer = {"ok": True, "echo": block}
            else:
                key = hashlib.sha256(block.encode()).hexdigest()
                answer = self.server.oracles[prompt_id].get(key)
                if answer is None:
                    self.send_json(400, {"error": "未知条目"})
                    return
            content = json.dumps(answer, ensure_ascii=False)
            if outcome == "malformed":
                content = "{"
            elif outcome == "schema_bad":
                content = "{}"
            self.send_json(200, {"choices": [{"message": {"role": "assistant", "content": content}}],
                                 "usage": {"prompt_cache_hit_tokens": 10, "prompt_cache_miss_tokens": 15,
                                           "prompt_tokens": 25, "completion_tokens": 7}})
        finally:
            self.server.state.end()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", type=int, default=18091)
    parser.add_argument("--latency-ms", type=int, default=0)
    parser.add_argument("--hang-ms", type=int, default=5000)
    parser.add_argument("--seed", type=int, default=42)
    for key in RATES:
        parser.add_argument("--" + key.replace("_", "-"), type=float, default=0)
    parser.add_argument("--posts-oracle", nargs="+", default=[])
    parser.add_argument("--oracle", nargs="+", default=[])
    params = vars(parser.parse_args())
    server = ThreadingHTTPServer(("127.0.0.1", params.pop("port")), Handler)
    server.oracles = {"post-moderation": {}, "announcement-extract": {}}
    for option, prompt_id in (("posts_oracle", "post-moderation"), ("oracle", "announcement-extract")):
        for path in params.pop(option):
            with open(path, encoding="utf-8") as rows:
                for line in rows:
                    row = json.loads(line)
                    if prompt_id == "post-moderation":
                        label = row["label"]
                        answer = {"verdict": label, "categories": ["OTHER"] if label == "SCALPER" else [], "evasion": []}
                    else:
                        answer = row["truth"]
                    server.oracles[prompt_id][row["promptKey"]] = answer
    server.state = State(params, params.pop("seed"))
    # The posts runner starts this script with Python isolated mode.
    sys.path.insert(0, str(Path(__file__).resolve().parent))
    from cs.stub import Messages
    server.cs = Messages()
    server.serve_forever()


if __name__ == "__main__":
    main()
