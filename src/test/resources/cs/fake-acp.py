"""A deterministic ACP peer for testing Java routing, cancellation and replay."""

import json
import os
import sys
import threading
import uuid

write_lock = threading.Lock()
pending = {}


def write(message):
    with write_lock:
        print(json.dumps({"jsonrpc": "2.0", **message}), flush=True)


def result(request, value):
    write({"id": request["id"], "result": value})


for line in sys.stdin:
    request = json.loads(line)
    method = request.get("method")
    params = request.get("params", {})
    session = params.get("sessionId")
    if method == "initialize":
        result(
            request,
            {
                "protocolVersion": 1,
                "agentCapabilities": {
                    "sessionCapabilities": {"resume": {}, "close": {}}
                },
            },
        )
    elif method == "session/new":
        result(request, {"sessionId": str(uuid.uuid4())})
    elif method in ("session/resume", "session/close"):
        result(request, {})
    elif method == "session/prompt":
        text = params["prompt"][0]["text"]
        if text == "等待取消":
            pending[session] = request
            continue
        if text == "检查运行环境":
            safe = set(os.environ) <= {
                "LC_CTYPE",
                "PATH",
                "HOME",
                "DSH_HOME",
                "TZ",
                "DSH_TELEMETRY_DISABLED",
                "DEEPSEEK_BASE_URL",
                "DEEPSEEK_API_KEY",
                "FAIRDROP_CS_JAVA_PID",
                "FAIRDROP_CS_PROCESS_ID",
                "FAIRDROP_CS_DB_HOST",
                "FAIRDROP_CS_DB_PORT",
                "FAIRDROP_CS_DB_NAME",
                "FAIRDROP_CS_DB_USER",
                "FAIRDROP_CS_DB_PASSWORD",
                "FAIRDROP_CS_LEASE_MS",
                "FAIRDROP_CS_LEASE_WAIT_MS",
                "FAIRDROP_CS_MAX_STEPS_PER_TURN",
                "FAIRDROP_CS_MAX_SESSION_TOKENS",
                "FAIRDROP_CS_CACHE_READ_WEIGHT",
                "FAIRDROP_CS_PROMPT_VERSION",
            }
            text = "隔离正确" if safe else "多余变量"
        write(
            {
                "method": "session/update",
                "params": {
                    "sessionId": session,
                    "update": {
                        "sessionUpdate": "agent_message_chunk",
                        "content": {"type": "text", "text": text},
                    },
                },
            }
        )
        result(
            request, {"stopReason": "max_tokens" if text == "提前结束" else "end_turn"}
        )
    elif method == "session/cancel" and session in pending:
        result(pending.pop(session), {"stopReason": "cancelled"})
    elif method and "id" in request:
        write(
            {
                "id": request["id"],
                "error": {"code": -32601, "message": "unknown method"},
            }
        )
