import hashlib
import hmac
import json
import subprocess
import sys
import tempfile
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from threading import Thread

from verify_draw import canonical, rank, round_after, sha


class V1Test(unittest.TestCase):
    def test_shared_java_vector(self):
        entries = []
        for user in range(11, 15):
            ref = hmac.new(b"vector-pepper", f"42:{user}".encode(), hashlib.sha256).hexdigest()[:16]
            entries.append((ref, "sku:1" if user < 14 else "sku:2", "1"))
        expected = Path(__file__).resolve().parents[2] / "src/test/resources/draw/v1-results.csv"
        result = rank(42, "0123456789abcdef" * 4, entries, {"sku:1": 1, "sku:2": 1})
        self.assertEqual(expected.read_text(), "".join(",".join(row) + "\n" for row in result))

    def test_late_publication_and_invalid_rounds(self):
        # 原轮次 3 在 01:46 产生。01:43 承诺加 5 秒提前量，第一轮可用的是 01:49 的第 4 轮。
        raw = ('{"beacon":{"chain":{"chainHash":"fixture","genesis":100,"period":3,'
               '"source":"fixed"},"round":3},"closesAt":"1970-01-01T08:01:42.001+08:00",'
               '"commitLeadMillis":5000,"drawAt":"1970-01-01T08:01:43.001+08:00","dropId":42,'
               '"opensAt":"1970-01-01T08:01:41.001+08:00","paymentWindowMinutes":30,'
               '"schemaVersion":1,"skin":"trendy-toy","skus":[{"id":1,"name":"甲","quota":1},'
               '{"id":2,"name":"乙","quota":2}]}')
        config_hash = "43e7daeddb46a0b0c4412dd7382d55764c613b576e7aeb6fb59ab67a1c590384"
        entry = b"a187cb70bb110f98,sku:1,1\n"
        results = ("sku:1,1,a187cb70bb110f98,"
                   "1015c0b6cd2db71d2814454d13b39701e88348a73d3edb8aac59cdd11ab28270,true\n")
        committed = "1970-01-01T08:01:43.000+08:00"
        seeded = "1970-01-01T08:01:49.000+08:00"
        commitment = {"algorithmVersion": "v1", "configHash": config_hash, "dropId": 42, "roundNo": 1,
                      "originalRound": 3, "frozenAt": committed, "committedAt": committed,
                      "listHash": hashlib.sha256(entry).hexdigest(), "exclusionHash": hashlib.sha256(b"").hexdigest(),
                      "entryCount": 1, "excludedCount": 0}
        doc = {"status": "PUBLISHED", "commitment": commitment, "configHash": config_hash, "configSnapshot": raw,
               "freezeAt": "1970-01-01T08:01:41.000+08:00", "seededAt": seeded,
               "drawnAt": seeded, "publishedAt": seeded, "randomness": "0123456789abcdef" * 4,
               "seed": "0123456789abcdef" * 4, "winnersByBucket": {"sku:1": 1, "sku:2": 0}}
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp)
            (directory / "entries.csv").write_bytes(entry)
            (directory / "exclusions.csv").write_bytes(b"")
            (directory / "results.csv").write_text(results, encoding="utf-8")
            for late, actual, exit_code in [(True, 4, 0), (False, 4, 1), (False, 3, 1), (True, 5, 1)]:
                with self.subTest(late=late, actual=actual):
                    commitment.update(lateCommit=late, beaconRound=actual)
                    (directory / "draw.json").write_text(json.dumps(doc), encoding="utf-8")
                    proc = subprocess.run([sys.executable, Path(__file__).with_name("verify_draw.py"), directory],
                                          capture_output=True, text=True)
                    self.assertEqual(proc.returncode, exit_code, proc.stderr)
                    if exit_code == 0:
                        self.assertIn("1 行一致，承诺迟到，已核对顺延轮次", proc.stdout)
                        self.assertIn("没有核对公示日志", proc.stdout)
                    else:
                        self.assertIn("实际轮次或迟到标志不符", proc.stderr)

    def test_round_boundaries(self):
        chain = {"genesis": 100, "period": 3}
        self.assertEqual([1, 1, 2, 2, 3], [round_after(t, chain) for t in (0, 100000, 100001, 103000, 103001)])


class PublicationTest(unittest.TestCase):
    committed = "1970-01-01T08:01:42.000+08:00"
    produced = "1970-01-01T08:01:49.000+08:00"

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.directory = Path(tmp.name)
        self.signature = "ab" * 48
        self.value = sha(bytes.fromhex(self.signature))
        self.chain = dict(source="drand", chainHash="a" * 64, genesis=100, period=3)
        self.cfg = dict(
            schemaVersion=1,
            dropId=42,
            skin="toy",
            closesAt=self.committed,
            drawAt=self.produced,
            skus=[],
            commitLeadMillis=5000,
            beacon=dict(chain=self.chain, round=4),
        )
        self.c = dict(
            algorithmVersion="v1",
            dropId=42,
            roundNo=1,
            originalRound=4,
            beaconRound=4,
            lateCommit=False,
            committedAt=self.committed,
            frozenAt=self.committed,
            listHash=sha(b""),
            exclusionHash=sha(b""),
            entryCount=0,
            excludedCount=0,
        )
        self.doc = dict(
            status="PUBLISHED",
            commitment=self.c,
            freezeAt="1970-01-01T08:01:44.000+08:00",
            seededAt=self.produced,
            drawnAt=self.produced,
            publishedAt=self.produced,
            seed=self.value,
            randomness=self.value,
            signature=self.signature,
            winnersByBucket={},
        )
        self.pin()
        self.anchor = dict(
            type="announcement",
            anchorVersion=1,
            dropId=42,
            announcementId=1,
            version=1,
            bodySha256=sha("标题\n正文".encode()),
            configHash=self.c["configHash"],
            checkId=3,
            verdict="UNDETERMINED",
            publishedAt=self.committed,
        )
        self.override = dict(
            checkId=3,
            reason="已核实",
            fields=["quota"],
            requestedAt=self.committed,
            approvedAt=self.committed,
        )
        self.anchor["overrideSha256"] = sha(canonical(self.override))
        self.doc["announcement"] = dict(
            title="标题",
            body="正文",
            anchor=canonical(self.anchor).decode(),
            overrideRecord=canonical(self.override).decode(),
        )
        self.lines = []
        self.add_line(0, canonical(self.anchor), self.committed)
        self.add_line(1, canonical(self.c), self.committed)
        for name in ("entries.csv", "exclusions.csv", "results.csv"):
            (self.directory / name).write_bytes(b"")
        self.requests = []
        self.missing = False

    def pin(self):
        self.doc["configSnapshot"] = canonical(self.cfg).decode()
        self.doc["configHash"] = self.c["configHash"] = sha(canonical(self.cfg))

    def add_line(self, number, raw, at):
        prev = self.lines[-1]["entryHash"] if self.lines else "0" * 64
        seq = len(self.lines) + 1
        digest = sha(raw)
        content = "\n".join(map(str, (prev, "toy", seq, 42, number, digest, at)))
        self.lines.append(
            dict(
                prevHash=prev,
                skin="toy",
                seq=seq,
                dropId=42,
                roundNo=number,
                drawJsonSha256=digest,
                createdAt=at,
                entryHash=sha(content.encode()),
            )
        )

    def log_bytes(self):
        return b"".join(canonical(line) + b"\n" for line in self.lines)

    def cli(self, *args, code=0, message="", base=None):
        (self.directory / "draw.json").write_bytes(canonical(self.doc))
        (self.directory / "log.ndjson").write_bytes(self.log_bytes())
        source = ["--base-url", base, "--drop", "42"] if base else [str(self.directory)]
        p = subprocess.run(
            [sys.executable, Path(__file__).with_name("verify_draw.py"), *source, *args],
            capture_output=True,
            text=True,
            timeout=10,
        )
        self.assertEqual(code, p.returncode, p.stdout + p.stderr)
        self.assertIn(message, p.stdout + p.stderr)
        return p.stdout

    def server(self):
        fixture = self
        self.remote_info = dict(hash=self.chain["chainHash"], genesis_time=100, period=3)
        self.remote_round = dict(round=4, randomness=self.value, signature=self.signature)

        class Relay(BaseHTTPRequestHandler):
            def log_message(self, *_):
                pass

            def do_GET(self):
                fixture.requests.append(self.path)
                if self.path.endswith("/info"):
                    data = canonical(fixture.remote_info)
                elif self.path.endswith("/public/4"):
                    data = canonical(fixture.remote_round)
                elif self.path.endswith("/draw") and not fixture.missing:
                    data = canonical(fixture.doc)
                elif self.path.startswith("/api/draws/log?"):
                    data = fixture.log_bytes() if self.path.endswith(("after=0", "dropId=42")) else b""
                elif self.path.endswith(("entries.csv", "exclusions.csv", "results.csv")):
                    data = b""
                else:
                    self.send_error(404)
                    return
                self.send_response(200)
                self.end_headers()
                self.wfile.write(data)

        server = ThreadingHTTPServer(("127.0.0.1", 0), Relay)
        thread = Thread(target=server.serve_forever, daemon=True)
        thread.start()
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        return "http://127.0.0.1:" + str(server.server_port)

    def test_drand_and_relay_fallback(self):
        url = self.server()
        # A stopped local server gives a real refused connection.
        closed = ThreadingHTTPServer(("127.0.0.1", 0), BaseHTTPRequestHandler)
        down = "http://127.0.0.1:" + str(closed.server_port)
        closed.server_close()
        self.cli("--check-drand", "--drand-url", down, "--drand-url", url, message="drand 第 4 轮一致")
        self.cli("--check-drand", "--drand-url", down, code=2)
        for field, value in (("period", 4), ("round", 5), ("signature", "00"), ("randomness", "0" * 64)):
            with self.subTest(field=field):
                obj = self.remote_info if field == "period" else self.remote_round
                old, obj[field] = obj[field], value
                self.cli("--check-drand", "--drand-url", url, code=1, message="drand")
                obj[field] = old
        self.chain["source"] = "fixed"
        self.pin()
        del self.doc["announcement"]
        self.cli("--check-drand", "--drand-url", url, code=1, message="本地固定信标")

    def test_announcement_both_modes_and_tampering(self):
        section = self.doc["announcement"]
        for status in ("PUBLISHED", "COMMITTED"):
            self.doc["status"] = status
            self.cli("--log", message="由人工确认。原因是已核实")
            self.cli(message="没有核对公示日志")
            for field, changed, err in (
                ("body", "正本", "公告正文和锚定的哈希不符"),
                (
                    "overrideRecord",
                    section["overrideRecord"].replace("已核实", "改过"),
                    "放行记录和锚定的哈希不符",
                ),
                ("anchor", canonical(dict(self.anchor, configHash="bad")).decode(), "公告配置哈希不符"),
                ("anchor", canonical(dict(self.anchor, verdict="CONSISTENT")).decode(), "放行和公告结论不符"),
            ):
                with self.subTest(status=status, field=field, error=err):
                    old, section[field] = section[field], changed
                    self.cli("--log", code=1, message=err)
                    section[field] = old
        del section["overrideRecord"]
        section["anchor"] = canonical(dict(self.anchor, overrideSha256=None)).decode()
        self.cli(code=1, message="公告未通过且无放行记录")
        section["anchor"] = canonical(dict(self.anchor, verdict="CONSISTENT", overrideSha256=None)).decode()
        self.cli("--log", code=1, message="日志哈希")
        del self.doc["announcement"]
        self.cli("--log", code=1, message="公示文件没有公告")
        self.cli(code=1, message="结果尚未公布")

    def test_unpublished_requires_an_actual_announcement(self):
        self.doc["status"] = "SEEDED"
        self.lines.clear()
        self.doc.pop("announcement")
        for value in ("missing", None):
            if value is None:
                self.doc["announcement"] = None
            for args in ((), ("--log",)):
                with self.subTest(announcement=value, args=args):
                    self.cli(*args, code=1, message="结果尚未公布")

    def test_announcement_title_must_be_single_line(self):
        self.doc["announcement"]["title"] = "标题\n副标题"
        self.cli("--log", code=1, message="公告标题不能有换行")

    def test_before_draw_downloads_only_announcement(self):
        url = self.server()
        self.doc["status"] = "PENDING"
        del self.doc["commitment"]
        self.lines.pop()
        self.cli("--log", base=url, message="抽签结果还没公布，只核对了公告")
        self.assertFalse(any(p.endswith(".csv") for p in self.requests))
        self.lines.clear()
        self.cli("--log", code=1, message="没有本场公告锚定行")

    def test_reversed_log_entries_rejected_before_and_after_publication(self):
        self.lines.clear()
        self.add_line(1, canonical(self.c), self.committed)
        self.add_line(0, canonical(self.anchor), self.committed)
        for status in ("COMMITTED", "PUBLISHED"):
            self.doc["status"] = status
            self.cli("--log", code=1, message="公告锚定行晚于承诺行")

    def test_archive_prefix_content_and_length(self):
        archive = self.directory / "archive.ndjson"
        archive.write_bytes(canonical(self.lines[0]) + b"\n")
        self.cli("--log", "--log-archive", archive)
        archive.write_bytes(canonical(dict(self.lines[0], entryHash="0" * 64)) + b"\n")
        self.cli("--log", "--log-archive", archive, code=1, message="和存档不一致")
        archive.write_bytes(self.log_bytes() + canonical(dict(self.lines[-1], seq=3)) + b"\n")
        self.cli("--log", "--log-archive", archive, code=1, message="比存档短")

    def cancelled(self, at):
        for key in (
            "randomness",
            "seed",
            "signature",
            "seededAt",
            "drawnAt",
            "publishedAt",
            "winnersByBucket",
        ):
            self.doc.pop(key, None)
        self.doc["status"] = "CANCELLED"
        record = dict(
            type="cancel",
            cancelVersion=1,
            dropId=42,
            beaconRound=4,
            commitmentSha256=sha(canonical(self.c)),
            cancelledAt=at,
            reason="停业",
        )
        self.doc["cancellation"] = dict(record=canonical(record).decode())
        self.lines = self.lines[:2]
        self.add_line(-1, canonical(record), at)
        return record

    def test_cancel_boundaries_and_conditional_downloads(self):
        url = self.server()
        self.cancelled(self.committed)
        self.cli("--log", base=url, message="早 7 秒。记录的原因是停业")
        self.assertFalse(any(p.endswith("results.csv") for p in self.requests))
        self.cli(message="没有核对公示日志，取消记录有没有写进日志没有查")
        for at, err in (
            ("1970-01-01T08:01:41.999+08:00", "取消记录早于承诺"),
            (self.produced, "取消记录未早于随机数产生"),
            ("1970-01-01T08:01:49.001+08:00", "取消记录未早于随机数产生"),
        ):
            self.cancelled(at)
            self.cli("--log", code=1, message=err)

    def test_cancel_tampering(self):
        record = self.cancelled(self.committed)
        raw = self.doc["cancellation"]
        raw["record"] = canonical(dict(record, reason="开业")).decode()
        self.cli("--log", code=1, message="日志哈希")
        raw["record"] = canonical(dict(record, commitmentSha256="bad")).decode()
        self.cli("--log", code=1, message="取消记录与承诺不符")
        raw["record"] = canonical(record).decode()
        self.doc["randomness"] = "x"
        self.cli("--log", code=1, message="已取消的抽签不该有随机数和结果")
        self.doc["status"] = "PUBLISHED"
        self.cli("--log", code=1, message="日志里有取消行，公示文件不是已取消")

    def test_missing_publication_checks_commitment(self):
        url = self.server()
        self.missing = True
        self.cli(base=url, code=1, message="公示日志里有这场的承诺，公示文件却取不到")
        self.lines.clear()
        self.cli(base=url, code=1, message="404")


if __name__ == "__main__":
    unittest.main()
