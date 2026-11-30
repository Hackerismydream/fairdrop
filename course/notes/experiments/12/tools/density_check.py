"""第 12 章压密度的自查：标题、分节字数、数字出处、代码摘录。

在仓库根目录运行：
    python3 -B course/notes/experiments/12/tools/density_check.py --old-ref ccf2fab

--old-ref 是压密度之前的提交，旧稿从这个提交的 course/drafts/12-registration.md 读（草稿转正以前的提交里才有这个文件）。
新稿默认读工作区里的正式章 course/chapters/12-registration.md，代码摘录和 main 比。
"""
import argparse
import glob
import os
import re
import subprocess
import sys

CJK = r'[一-鿿　-〿＀-￯「」『』—…·]'


def git_show(spec):
    r = subprocess.run(['git', 'show', spec], capture_output=True, text=True)
    if r.returncode != 0:
        sys.exit(f'git show {spec} 失败：{r.stderr.strip()}')
    return r.stdout


def strip_code(text):
    out, code = [], False
    for line in text.split('\n'):
        if line.startswith('```'):
            code = not code
            continue
        if not code:
            out.append(line)
    return out


def headings(text):
    return [l for l in strip_code(text) if re.match(r'^#{1,3} ', l)]


def words(text):
    """汉字和中文标点各算 1，英文单词、数字各算 1。"""
    cjk = len(re.findall(CJK, text))
    rest = re.sub(CJK, ' ', text)
    return cjk + len(re.findall(r"[A-Za-z0-9]+(?:[._'-][A-Za-z0-9]+)*", rest))


def sections(text):
    secs, cur, prose, code, in_code = [], '(开头)', [], [], False
    for line in text.split('\n'):
        if line.startswith('```'):
            in_code = not in_code
            continue
        if not in_code and re.match(r'^#{2,3} ', line):
            secs.append((cur, words('\n'.join(prose)), words('\n'.join(code))))
            cur, prose, code = line.strip('# ').strip(), [], []
            continue
        (code if in_code else prose).append(line)
    secs.append((cur, words('\n'.join(prose)), words('\n'.join(code))))
    return secs


def number_sources(new, old):
    srcs = {'旧稿': old}
    paths = ['bench/REPORT.md', 'docs/design.md', 'course/notes/numbers/12-registration.md']
    paths += glob.glob('bench/results/**/*', recursive=True)
    for p in paths:
        if os.path.isfile(p):
            srcs[p] = open(p, encoding='utf-8', errors='ignore').read()
    body = re.sub(r'\]\([^)]*\)', ']', '\n'.join(strip_code(new)))
    nums = sorted(set(re.findall(r'\d[\d,]*(?:\.\d+)?', body)), key=lambda x: (len(x), x))
    rows = []
    for n in nums:
        pat = r'(?<![\d.])' + re.escape(n) + r'(?![\d])'
        found = [k for k, v in srcs.items() if re.search(pat, v)]
        rows.append((n, '旧稿' if '旧稿' in found else (found[0] if found else None)))
    return rows


def code_blocks(new, ref):
    lines = new.split('\n')
    blocks, cur, start, in_code = [], None, 0, False
    for i, l in enumerate(lines):
        if l.startswith('```'):
            if not in_code:
                in_code, cur, start = True, [], i
            else:
                in_code = False
                blocks.append((start, cur))
            continue
        if in_code:
            cur.append(l)
    result = []
    for start, block in blocks:
        path = None
        for j in range(start, max(0, start - 8), -1):
            m = re.findall(r'`(src/[^`]+)`', lines[j])
            if m:
                path = m[-1]
                break
        src = git_show(f'{ref}:{path}').split('\n') if path else []
        segs = [[]]
        for l in block:
            if l.strip() in ('// ...', '-- ...'):
                segs.append([])
            else:
                segs[-1].append(l)
        pos, bad = 0, []
        for s in (s for s in segs if s):
            hit = next((k for k in range(pos, len(src) - len(s) + 1) if src[k:k + len(s)] == s), -1)
            if hit < 0:
                bad.append(s[0].strip()[:60])
            else:
                pos = hit + len(s)
        result.append((start + 1, path, bad))
    return result


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--old-ref', required=True)
    ap.add_argument('--new', default='course/chapters/12-registration.md')
    ap.add_argument('--code-ref', default='main')
    a = ap.parse_args()
    old = git_show(f'{a.old_ref}:course/drafts/12-registration.md')
    new = open(a.new, encoding='utf-8').read()
    ok = True

    ho, hn = headings(old), headings(new)
    print(f'== 标题：旧 {len(ho)} 个，新 {len(hn)} 个，{"一致" if ho == hn else "不一致"}')
    ok &= ho == hn

    print('\n== 分节字数（正文 / 代码）')
    so, sn = dict((s[0], s[1:]) for s in sections(old)), sections(new)
    for name, p, c in sn:
        op, oc = so.get(name, (0, 0))
        print(f'{name[:22]:<24}{op + oc:>6} → {p + c:>6}（正文 {p}，代码 {c}）')
    print(f'{"合计":<24}{sum(sum(v) for v in so.values()):>6} → {sum(p + c for _, p, c in sn):>6}')

    print('\n== 数字出处')
    rows = number_sources(new, old)
    missing = [n for n, s in rows if s is None]
    for n, s in rows:
        print(f'{n:>10}  {s}')
    print('找不到出处：', missing or '无')
    ok &= not missing

    print(f'\n== 代码摘录（和 {a.code_ref} 逐行连续比）')
    for line, path, bad in code_blocks(new, a.code_ref):
        print(f'第 {line} 行  {path}  {"对上" if not bad else "对不上：" + "；".join(bad)}')
        ok &= not bad

    sys.exit(0 if ok else 1)


if __name__ == '__main__':
    main()
