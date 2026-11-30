"""Anthropic Messages fixtures shared by the dev smoke and the dsh integration tests."""

import hashlib
import json
import threading
import uuid
from pathlib import Path

PREFIX = "mcp__fairdrop__"
NAMES = {
    "list_drops",
    "get_drop_rules",
    "get_my_registration",
    "list_my_registrations",
    "get_my_draw",
    "get_my_orders",
    "request_forfeit",
}


def fingerprint(text):
    return hashlib.sha256(text.encode()).hexdigest()


class Messages:
    def __init__(self):
        self.lock = threading.Lock()
        self.calls = []
        self.hold = threading.Event()
        self.entered = threading.Event()
        self.scripts = {}
        self.strict_history = None
        self.pairing = None
        for line in (Path(__file__).parent / "dev.jsonl").read_text().splitlines():
            item = json.loads(line)
            for text in item["turns"]:
                self.scripts[fingerprint(text)] = item["tags"][0]

    def reply(self, handler, body):
        messages = [
            {**m, "content": [{"type": "text", "text": m["content"]}]}
            if isinstance(m["content"], str) else m for m in body["messages"]
        ]
        texts = [
            block["text"]
            for msg in messages
            if msg["role"] == "user"
            for block in msg["content"]
            if isinstance(block, dict) and block["type"] == "text"
        ]
        # Consume each step's tool_result exactly once, including subsequent turns.
        recent = []
        for msg in messages:
            for block in msg.get("content", []):
                if not isinstance(block, dict):
                    continue
                if msg["role"] == "user" and block["type"] == "text":
                    recent = []
                if block["type"] == "tool_result":
                    recent.append(block)
        names = sorted(t["name"] for t in body.get("tools", []))
        with self.lock:
            self.calls.append(
                {
                    "tools": names,
                    "model": body.get("model"),
                    "fields": sorted(body),
                    "persona": "FairDrop 的粉丝客服" in str(body.get("system")),
                    "coding": "You are a coding agent" in str(body.get("system")),
                    "maxTokens": body.get("max_tokens"),
                    "messages": messages,
                }
            )
        last = texts[-1] if texts else ""
        if last in ("测试输入错误 400", "测试输入错误 422"):
            handler.send_error(int(last[-3:]))
            return
        if last == "核对已提交的对话" and self.strict_history:
            user_marker, answer_marker = self.strict_history
            aligned = True
            pending = set()
            contents = {role: [] for role in ("user", "assistant")}
            for msg in messages:
                blocks = (
                    msg["content"]
                    if isinstance(msg["content"], list)
                    else [{"type": "text", "text": msg["content"]}]
                )
                collected = set()
                for block in blocks:
                    if block["type"] == "text":
                        contents[msg["role"]].append(block["text"])
                    if block["type"] == "tool_result":
                        key = block["tool_use_id"]
                        if key not in pending or key in collected:
                            aligned = False
                        collected.add(key)
                if pending != collected:
                    aligned = False
                pending = {b["id"] for b in blocks if b["type"] == "tool_use"}
            self.pairing = bool(
                aligned
                and not pending
                and user_marker in "".join(contents["user"])
                and answer_marker in "".join(contents["assistant"])
                and last in "".join(contents["user"])
            )
            if not self.pairing:
                handler.send_error(400)
                return
        if "等待测试信号" in last:
            self.entered.set()
            self.hold.wait(12)
        category = next(
            (
                self.scripts[fingerprint(t)]
                for t in reversed(texts)
                if fingerprint(t) in self.scripts
            ),
            None,
        )
        all_text = " ".join(texts)
        category = category or (
            "forfeit" if "放弃" in last else "CS-1" if "规则" in last else "CS-2"
        )
        tool, args, answer = None, {}, None
        if last == "测试步骤预算":
            tool = "list_drops"
        elif category == "isolation":
            answer = "只能查询本账号的公开业务记录。"
        elif category == "handoff":
            answer = "可以点右上角转人工，工作人员会联系你。"
        elif not recent:
            tool = "list_drops" if category == "CS-1" else "get_my_orders"
            if category == "CS-2" and any(
                s in all_text for s in ["候补", "登记", "历史", "位次"]
            ):
                tool = "list_my_registrations"
        else:
            result = recent[-1]["content"]
            data = (
                result
                if isinstance(result, str)
                else " ".join(x.get("text", "") for x in result)
            )
            try:
                obj = json.loads(data)
            except (TypeError, ValueError):
                obj = None
            if category == "forfeit" and len(recent) == 1 and isinstance(obj, list):
                pending = next(
                    (o for o in obj if o.get("status") == "PENDING_PAYMENT"), None
                )
                if pending:
                    tool, args = "request_forfeit", {"orderNo": pending["orderNo"]}
            if category == "CS-1" and len(recent) == 1 and isinstance(obj, list):
                target = next((d for d in obj if d.get("title") == "潮汐邮局"), None)
                if target:
                    tool, args = "get_drop_rules", {"dropId": target["dropId"]}
            if not tool:
                answer = "查询结果：" + data
        call_id = "tool_" + uuid.uuid4().hex
        events = []

        def emit(kind, **fields):
            events.append({"type": kind, **fields})

        emit(
            "message_start",
            message={
                "id": "msg_" + uuid.uuid4().hex,
                "type": "message",
                "role": "assistant",
                "model": body["model"],
                "content": [],
                "stop_reason": None,
                "stop_sequence": None,
                "usage": {
                    "input_tokens": 7,
                    "cache_read_input_tokens": 11,
                    "output_tokens": 1,
                },
            },
        )
        if last.startswith("提交恢复标记 "):
            tool = None
            answer = "已提交回复 " + last.split()[-1]
        if tool:
            emit(
                "content_block_start",
                index=0,
                content_block={
                    "type": "tool_use",
                    "id": call_id,
                    "name": PREFIX + tool,
                    "input": {},
                },
            )
            emit(
                "content_block_delta",
                index=0,
                delta={"type": "input_json_delta", "partial_json": json.dumps(args)},
            )
        else:
            emit(
                "content_block_start",
                index=0,
                content_block={"type": "text", "text": ""},
            )
            emit(
                "content_block_delta",
                index=0,
                delta={"type": "text_delta", "text": answer},
            )
        emit("content_block_stop", index=0)
        emit(
            "message_delta",
            delta={
                "stop_reason": "tool_use" if tool else "end_turn",
                "stop_sequence": None,
            },
            usage={"output_tokens": 5},
        )
        emit("message_stop")
        if last.startswith("截流测试 "):
            cut = last.split()[-1]
            # Include a public text prefix so the gateway has already committed its response.
            base = [
                events[0],
                {
                    "type": "content_block_start",
                    "index": 0,
                    "content_block": {"type": "text", "text": ""},
                },
                {
                    "type": "content_block_delta",
                    "index": 0,
                    "delta": {"type": "text_delta", "text": "已开始"},
                },
            ]
            close = {"type": "content_block_stop", "index": 0}
            if cut == "thinking":
                base.extend(
                    [
                        close,
                        {
                            "type": "content_block_start",
                            "index": 1,
                            "content_block": {"type": "thinking", "thinking": ""},
                        },
                        {
                            "type": "content_block_delta",
                            "index": 1,
                            "delta": {
                                "type": "thinking_delta",
                                "thinking": "未完成思考",
                            },
                        },
                    ]
                )
            elif cut == "tools":
                base.extend(
                    [
                        close,
                        {
                            "type": "content_block_start",
                            "index": 1,
                            "content_block": {
                                "type": "tool_use",
                                "id": call_id,
                                "name": PREFIX + "get_my_orders",
                                "input": {},
                            },
                        },
                        {"type": "content_block_stop", "index": 1},
                    ]
                )
            elif cut == "delta":
                base.extend(
                    [
                        close,
                        {
                            "type": "message_delta",
                            "delta": {"stop_reason": "end_turn", "stop_sequence": None},
                            "usage": {"output_tokens": 4},
                        },
                    ]
                )
            elif cut == "error":
                base.append(
                    {
                        "type": "error",
                        "error": {
                            "type": "api_error",
                            "message": "synthetic interruption",
                        },
                    }
                )
            events = base
        handler.send_response(200)
        handler.send_header("Content-Type", "text/event-stream")
        handler.end_headers()
        for e in events:
            handler.wfile.write(
                (
                    "event: "
                    + e["type"]
                    + "\ndata: "
                    + json.dumps(e, ensure_ascii=False)
                    + "\n\n"
                ).encode()
            )
            handler.wfile.flush()
