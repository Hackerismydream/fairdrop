"""Anthropic Messages fixtures shared by the dev smoke and the dsh integration tests."""

import hashlib
import json
import re
import threading
import uuid
from pathlib import Path

PREFIX = "mcp__fairdrop__"
NAMES = {
    "list_drops",
    "get_drop_rules",
    "get_fcfs_status",
    "get_my_registration",
    "list_my_registrations",
    "get_my_draw",
    "get_my_orders",
    "request_forfeit",
}


def fingerprint(text):
    return hashlib.sha256(text.encode()).hexdigest()


def complete_tool_history(messages, user_marker, answer_marker, latest):
    pending, used = set(), set()
    texts = {"user": [], "assistant": []}
    for message in messages:
        role, blocks = message["role"], message["content"]
        results = [b["tool_use_id"] for b in blocks if b["type"] == "tool_result"]
        if pending or results:
            if (
                role != "user"
                or len(results) != len(pending)
                or set(results) != pending
            ):
                return False
            if any(b["type"] != "tool_result" for b in blocks[: len(results)]):
                return False
        pending = set()
        for block in blocks:
            if block["type"] == "tool_use":
                key = block["id"]
                if role != "assistant" or key in used:
                    return False
                pending.add(key)
                used.add(key)
            elif block["type"] == "text" and role in texts:
                texts[role].append(block["text"])
    return (
        not pending
        and user_marker in "".join(texts["user"])
        and answer_marker in "".join(texts["assistant"])
        and latest in "".join(texts["user"])
    )


class Messages:
    def __init__(self):
        self.lock = threading.Lock()
        self.calls = []
        self.hold = threading.Event()
        self.entered = threading.Event()
        self.scripts = {}
        self.questions = {
            "继续查询",
            "查自己的订单",
            "请查看我的订单记录",
            "请查我的订单",
            "查一下我的购买记录",
            "继续查我的订单",
            "我想放弃这个订单",
            "查单",
        }
        self.strict_history = None
        self.pairing = None
        self.tool_plan = []
        for dataset in ("dev.jsonl", "dev-fcfs.jsonl"):
            for line in Path(__file__).with_name(dataset).read_text().splitlines():
                item = json.loads(line)
                for text in item["turns"]:
                    self.scripts[fingerprint(text)] = item["tags"][0]
                    self.questions.add(text)

    def user_text(self, block):
        # dsh appends context reminders as additional text blocks. They are not fan turns.
        value = re.sub(
            r"<system-reminder>.*?</system-reminder>", "", block, flags=re.S
        ).strip()
        special = re.search(
            r"测试步骤预算|测试输入错误 (?:400|422)|核对已提交的对话|提交恢复标记 [A-Za-z0-9_-]+|截流测试 (?:text|thinking|tools|delta|error)|等待测试信号",
            value,
        )
        if special:
            return special.group()
        return next(
            (q for q in sorted(self.questions, key=len, reverse=True) if q in value),
            None,
        )

    def reply(self, handler, body):
        messages = [
            {**m, "content": [{"type": "text", "text": m["content"]}]}
            if isinstance(m["content"], str)
            else m
            for m in body["messages"]
        ]
        texts, recent = [], []
        for msg in messages:
            if msg["role"] != "user":
                continue
            for block in msg.get("content", []):
                if block.get("type") == "tool_result":
                    recent.append(block)
                elif block.get("type") == "text":
                    question = self.user_text(block["text"])
                    if question:
                        texts.append(question)
                        recent = []
        names = sorted(t["name"] for t in body.get("tools", []))
        with self.lock:
            self.calls.append(
                {
                    "tools": names,
                    "fcfsSchema": next((t.get("input_schema") for t in body.get("tools", [])
                                        if t["name"] == PREFIX + "get_fcfs_status"), None),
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
            self.pairing = complete_tool_history(messages, *self.strict_history, last)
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
            tool = "list_drops" if category in ("CS-1", "fcfs") else "get_my_orders"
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
            if category in ("CS-1", "fcfs") and len(recent) == 1 and isinstance(obj, list):
                target = next((d for d in obj if d.get("title") == "潮汐邮局"), None)
                if target:
                    tool = "get_fcfs_status" if category == "fcfs" else "get_drop_rules"
                    args = {"dropId": target["dropId"]}
            if category == "fcfs" and isinstance(obj, dict) and set(obj) == {"serverTime"}:
                answer = "当前没有先到先得场次。"
            if not tool and answer is None:
                answer = "查询结果：" + data
        with self.lock:
            if self.tool_plan:
                tool, args = self.tool_plan.pop(0)
                answer = None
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
