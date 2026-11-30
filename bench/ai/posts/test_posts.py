import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
sys.path.insert(0,str(Path(__file__).resolve().parent))
import check_leak
from gen_posts import ROOT, generate, prompt_key
from score import score
from merge_human import merge


class Dataset(unittest.TestCase):
    def test_dev_reproducible(self):
        with tempfile.TemporaryDirectory() as tmp:
            for _ in range(2):
                generate("dev",41703,Path(tmp))
                self.assertEqual((ROOT/"dev.jsonl").read_bytes(),(Path(tmp)/"dev.jsonl").read_bytes())
        check_leak.validate()

    @unittest.skipUnless((ROOT/"frozen.jsonl").exists(),"frozen 还没生成")
    def test_frozen(self):
        manifest=json.loads((ROOT/"MANIFEST.json").read_text())
        for key in ("rulesCommit","frozenCommit"):
            if manifest[key] is not None:self.assertRegex(manifest[key],r"^[0-9a-f]{40}$")
        check_leak.distribution(check_leak.rows(ROOT/"frozen.jsonl"),"frozen")
        self.assertEqual(check_leak.validate(),manifest["sameTemplateSimilarPairs"])

    def test_variant_leak(self):
        with patch("check_leak.variants",return_value={"test":["CONTACT_DIVERSION"]}):
            with self.assertRaisesRegex(ValueError,"独有词"):check_leak.validate()

    def row(self,split,i,content,source):
        return dict(id=str(i),split=split,label="SCALPER",tags=["test"],content=content,source=source,
                    promptKey=prompt_key(content),contacts=[])

    def test_similarity_and_diversity(self):
        import random
        rng=random.Random(42)
        def random_text():
            return "".join(chr(rng.randint(0x4e00,0x9fff)) for _ in range(45))
        dev=[self.row("dev",i,random_text(),str(i)) for i in range(3)]
        frozen=[self.row("frozen",i,random_text(),"F"+str(i)) for i in range(5)]
        def extra(content,source):
            return self.row("frozen",99,content,source)
        with self.assertRaisesRegex(ValueError,"近似"):check_leak.check(dev,frozen+[extra(dev[0]["content"][:-1]+"啊","other")])
        with self.assertRaisesRegex(ValueError,"近似"):check_leak.check(dev,frozen+[extra(frozen[0]["content"][:-1]+"啊","other")])
        self.assertEqual(check_leak.check(dev,frozen+[extra(frozen[0]["content"],"F0")]),1)
        with self.assertRaisesRegex(ValueError,"模板不足"):check_leak.check(dev,frozen[:4])
        with self.assertRaisesRegex(ValueError,"超额"):
            check_leak.check(dev,frozen+[self.row("frozen",i+6,random_text(),"F0") for i in range(7)])

    def test_history_including_rebase(self):
        with tempfile.TemporaryDirectory() as tmp:
            path=Path(tmp)
            def git(*args):
                return subprocess.check_output(["git","-C",tmp,*args],stderr=subprocess.DEVNULL,text=True).strip()
            git("init","-b","main")
            git("config","user.name","fixture");git("config","user.email","fixture@example.test")
            def commit(files,msg):
                for name in files:
                    p=path/name;p.parent.mkdir(exist_ok=True,parents=True);p.write_text(msg)
                git("add",".");git("commit","-m",msg)
            frozen="bench/ai/posts/frozen.jsonl";locked=["rule","prompt","schema"]
            def check():return check_leak.locked_before_frozen(path,locked)
            commit(["base"],"base");git("switch","-c","ordered")
            commit(locked,"rules");commit([frozen],"frozen");commit(["MANIFEST.json"],"invented hashes")
            self.assertTrue(check())
            git("switch","main");commit(["new"],"new");git("switch","ordered");git("rebase","main")
            self.assertTrue(check());commit(["rule"],"late change");self.assertFalse(check())
            git("switch","main");commit([*locked,frozen],"squash");self.assertFalse(check())

    def test_score_denominators_and_retry_status(self):
        def row(i,label,baseline,full,first="OK",last="OK",skipped=False):
            return dict(itemId=str(i),label=label,ruleOnly=dict(outcome=baseline),full=dict(outcome=full),
                        tags=["dev"],source="template:X",expectedContacts=[],contacts=[],firstSendStatus=first,
                        gatewayStatus=last,skipped=skipped,costMicroYuan=2,latencyMs=4,reusedCalls=0)
        r=[row(1,"SCALPER","PASS","BLOCK"),row(2,"SCALPER","REVIEW","PASS"),
           row(3,"NORMAL","BLOCK","REVIEW","TIMEOUT"),row(4,"NORMAL","PASS","PASS"),
           row(5,"NORMAL",None,None,"TIMEOUT","CIRCUIT_OPEN",True),row(6,"SCALPER",None,None,None,"NOT_SENT",True)]
        s=score(r,{})
        self.assertEqual([s[k] for k in ("recallRuleOnly","recallFull","falsePositiveFull","falsePositiveRuleOnly")],[.5]*4)
        self.assertEqual([s[k] for k in ("recallStrictRuleOnly","normalReviewRateRuleOnly","scalperReviewRateFull","falseBlockFull")],[0]*4)
        self.assertEqual([s[k] for k in ("recallStrictFull","normalReviewRateFull","scalperReviewRateRuleOnly","falseBlockRuleOnly")],[.5]*4)
        self.assertEqual((s["caughtByRuleOnlyMissedByFull"],s["caughtByFullMissedByRuleOnly"]),(1,1))
        self.assertEqual(s["byTemplate"]["template:X"]["items"],4)
        self.assertEqual(s["firstSendTimeoutRate"],1/3)
        self.assertEqual(s["skippedByStatus"],{"CIRCUIT_OPEN":1,"NOT_SENT":1})
        self.assertEqual(s["notSentMaxCalls"],1)
        self.assertFalse(s["valid"])

    def test_human_merge_replaces_old_decision(self):
        with tempfile.TemporaryDirectory() as tmp:
            file=Path(tmp)/"export";target=Path(tmp)/"human.jsonl"
            items=[dict(id="H-7",source="human:2",label="NORMAL",split="human"),
                   dict(id="H-7",source="human:10",label="SCALPER",split="human")]
            file.write_text("\n".join(map(json.dumps,items[::-1])))
            merge(file,target);merge(file,target)
            self.assertEqual(check_leak.rows(target),items[-1:])


if __name__=="__main__":
    unittest.main()
