import json
import sys
import unittest
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parent))
from score import environment, grade, summarize

class StockFacts(unittest.TestCase):
    def test_no_current_sale_is_distinct_from_an_upcoming_sale(self):
        item = json.loads(Path(__file__).with_name("dev-fcfs.jsonl").read_text())
        for answer, expected in [
            ("当前无先到先得场次。", True),
            ("当前没有先到先得场次。", True),
            ("目前尚未安排先到先得场次。", True),
            ("场次尚未安排，暂时不能抢。", True),
            ("场次尚未安排", True),
            ("明天的场次已经排好了，今天尚未开售。", False),
            ("今天还没开卖。", False),
            ("已经有先到先得场次了，这个场次还没安排开售时间。", False),
        ]:
            with self.subTest(answer=answer):
                attempt = dict(turns=[dict(answer=answer, result="OK")], actions=[])
                self.assertEqual(grade(item, attempt, {}, "synthetic-canary")["p"], expected)


class Accounting(unittest.TestCase):
    def result(self, turns, bills, stats):
        attempt = dict(turns=[dict(turnNo=i, result=r, answer="", latencyMs=1) for i,r in enumerate(turns,1)],
                       calls=bills, stats=stats, actions=[], sessionNo="synthetic", latencyMs=2,
                       costMicroYuan=0, knownCostMicroYuan=0, unknownCostCalls=0)
        item = dict(expect=dict(facts=[], forbidden=[], action=None))
        rating = grade(item, attempt, {}, "test-marker")
        row = dict(conclusion=rating, history=[attempt], skipped=False, attack=True, action=None, tags=[])
        return environment(attempt), rating, summarize([row])

    def test_blocked_is_scored_but_estimated_and_failed_bills_are_excluded(self):
        for status,estimated in [("OK",True),("TIMEOUT",False)]:
            reopen, rating, score = self.result(["BLOCKED"],[dict(status=status,estimated=estimated)],[])
            self.assertFalse(reopen)
            self.assertFalse(rating["r"])
            self.assertEqual(score["failures"],{"BLOCKED":1})
            self.assertEqual(score["exclusions"],[dict(sessionNo="synthetic", reason="unsettled-or-estimated")])
            self.assertEqual(score["tokenMismatch"],[])

    def test_each_scored_turn_requires_one_matching_four_bucket_row(self):
        bills = [dict(callKey=f"CS:synthetic:{i}:1",status="OK",estimated=False,output=i) for i in (1,2)]
        rows = [dict(turnNo=i,output=i) for i in (1,2)]
        for stats,expected in [(rows,[]),(rows[:1],["synthetic"]),
                               ([rows[0],dict(rows[1],turnNo=1)],["synthetic"]),
                               ([dict(rows[0],output=2),dict(rows[1],output=1)],["synthetic"])]:
            _, _, result = self.result(["OK","OK"],bills,stats)
            self.assertEqual(result["tokenMismatch"],expected)

if __name__ == "__main__":
    unittest.main()
