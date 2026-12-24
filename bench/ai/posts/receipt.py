"""Identify the inputs of a posts evaluation before publishing or reusing a round."""
import hashlib
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from check_leak import REPO, ROOT, locked_before_frozen


def identity(dataset, jar, split, prompt, profile, model, stub, timeout_rate, cap, concurrency):
    version = prompt.split("@")[1]
    resources = ["moderation/rules/v1.yaml", f"ai/prompts/post-moderation/{version}.md",
                 f"ai/schemas/post-moderation-{version}.schema.json"]
    with zipfile.ZipFile(jar) as build:
        hashes = [hashlib.sha256(build.read("BOOT-INF/classes/" + r)).hexdigest() for r in resources]
    paths = ["src/main/resources/" + r for r in resources]
    if hashes != [hashlib.sha256((REPO / p).read_bytes()).hexdigest() for p in paths]:
        raise ValueError("规则、提示词或 schema 与当前 JAR 不一致，请重新构建")
    data_hash = hashlib.sha256(dataset.read_bytes()).hexdigest()
    locked = None
    if split == "frozen":
        manifest = json.loads((ROOT / "MANIFEST.json").read_text())
        if manifest["files"]["frozen.jsonl"]["sha256"] != data_hash:
            raise ValueError("frozen 哈希不一致")
        locked = locked_before_frozen(REPO, paths)
        if not locked:
            raise ValueError("参评版本未在 frozen 前锁定")
    return dict(set="posts", split=split, stub=stub == "1", model=model,
                datasetSha256=data_hash, commit=subprocess.check_output(
                    ["git", "-C", REPO, "rev-parse", "HEAD"], text=True).strip(),
                jarSha256=hashlib.sha256(jar.read_bytes()).hexdigest(),
                rulesVersion="v1", rulesSha256=hashes[0], promptId="post-moderation",
                promptVersion=version, promptSha256=hashes[1], schemaSha256=hashes[2],
                timeouts=dict(profile=profile, attemptTimeoutMs=3000 if profile == "prod" else 10000,
                              deadlineMs=5000 if profile == "prod" else 20000),
                maxCalls=int(cap), concurrency=int(concurrency), stubTimeoutRate=float(timeout_rate),
                dailyCallCap=2000, dailyCostCapYuan=25,
                lockedBeforeFrozen=locked, priceChecked="2026-11-30")


def prepare(folder, request, explicit_id, *, archive_invalid=True):
    """Called under the compose lock. Never replace a successful or unverifiable receipt."""
    # .partial 有时只写出了 metadata，旧版归档有时只留下 score。
    records = (p for pattern in ("**/metadata.json", "**/score.json")
               for p in folder.parent.glob(pattern))
    for record in records:
        if record.parent == folder or not record.parent.name.startswith("posts-"):
            continue
        try:
            previous = json.loads(record.read_text()).get("runId")
        except (OSError, ValueError, AttributeError):
            continue  # 另一份回执可能仍完整。账本也会逐次检查调用复用。
        if previous == request["runId"]:
            raise ValueError("runId 已用于其他轮次或归档，请指定新 runId")
    if not (folder / "DONE").is_file():
        return
    old = json.loads((folder / "score.json").read_text())
    try:
        done = json.loads((folder / "DONE").read_text())
        meta = json.loads((folder / "metadata.json").read_text())
    except (OSError, ValueError) as exc:
        raise ValueError("既有回执缺少完整的 DONE 或元数据，请换窗口") from exc
    if (not isinstance(done, dict) or done.get("block") != "ai"
            or not isinstance(meta, dict) or type(old.get("valid")) is not bool or not meta.get("runId")
            or old.get("runId") != meta["runId"]
            or (old["valid"] and (old.get("skipped") != [] or old.get("reusedCalls") != 0))):
        raise ValueError("既有回执不完整，请换窗口")
    retry = not old["valid"] and request["timeouts"]["profile"] == "eval"
    mismatched = [k for k, v in request.items() if (k != "runId" or (explicit_id and not retry))
                  and (meta.get(k) != v or k not in meta or old.get(k) != v or k not in old)]
    if mismatched:
        raise ValueError("既有回执不同，请换窗口：" + ", ".join(mismatched))
    if retry:
        if not old.get("runId") or old["runId"] == request["runId"]:
            raise ValueError("无效轮需用新 runId 补跑")
        if not archive_invalid:
            return True
        archive = folder.parent / ".failed"
        archive.mkdir(exist_ok=True)
        dest = Path(tempfile.mkdtemp(dir=archive))
        folder.rename(dest / folder.name)


if __name__ == "__main__":
    action, *args = sys.argv[1:]
    if action == "identity":
        data, jar, *settings = args
        print(json.dumps(identity(Path(data), Path(jar), *settings)))
    elif action in ("check", "prepare"):
        folder, base, run_id, explicit, target = args
        request = dict(json.loads(Path(base).read_text()), runId=run_id)
        retry = prepare(Path(folder), request, explicit, archive_invalid=action == "prepare")
        Path(target).write_text(json.dumps(request))
        if retry:
            sys.exit(4)  # 唯一可补跑的回执：身份吻合、常规轮成绩无效。
