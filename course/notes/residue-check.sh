#!/usr/bin/env bash
# 课程文件的残留检查。用法（在仓库根目录）：
#   bash course/notes/residue-check.sh                      # 查 course/README.md 和 course/chapters/ 下所有章
#   bash course/notes/residue-check.sh course/chapters/12-registration.md   # 只查给出的文件
# 每一节打印命中的行。命中不等于错：逐条看，是领域词就留下，是过程残留或腔调就改掉。
# 写法和规则见 course/notes/style.md 第 12 节。要用 bash 跑：zsh 下通配符没匹配时会直接报错。

cd "$(git rev-parse --show-toplevel)" || exit 2

if [ "$#" -gt 0 ]; then
  files=("$@")
else
  files=(course/README.md)
  while IFS= read -r f; do files+=("$f"); done < <(find course/chapters -name '*.md' 2>/dev/null | sort)
fi

section() { printf '\n== %s\n' "$1"; }

section 'A 过程残留（必须处理）'
grep -HnE '为准|草稿|初稿|TODO|待定|待核|待补|图位|PR #|issue|看板|晨报|审稿|<!--|待写|待重写|未完成|敬请期待|即将推出|【实测】|行号|第 [0-9]+(–[0-9]+)? 行|这一批|20[0-9]{2}-[0-9]{2}-[0-9]{2}|20[0-9]{2} 年 [0-9]{1,2} 月' "${files[@]}"

section 'A2 像提交号的十六进制串（同时有字母和数字，7 到 40 位）'
grep -HnoE '[0-9a-f]{7,40}' "${files[@]}" | grep -E ':[0-9a-f]*[a-f][0-9a-f]*$' | grep -E ':[0-9a-f]*[0-9][0-9a-f]*$'

section 'B 硬性要求：本机路径、用户名、邮箱、内网源、密钥（必须处理）'
grep -HnE '/U[s]ers/|/priv[a]te/|/ho[m]e/[A-Za-z]|[A-Za-z]:\\|[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+\.[A-Za-z.]{2,}|nexus|artifactory|内网|intranet|registry\.[a-z]' "${files[@]}"
grep -Hn "$(whoami)" "${files[@]}"
grep -HniE 'sk-[A-Za-z0-9]{16,}|AKIA[0-9A-Z]{16}|(api[_-]?key|secret|password|token)[[:space:]]*[:=][[:space:]]*[A-Za-z0-9]{12,}' "${files[@]}"

section 'C 腔调（逐条看）'
grep -HnE '先说结论|说白了|本质上|值钱|闭环|拉开差距|工程感|真正的|一句话总结|总结一下|总而言之|综上|不难发现|值得注意的是|毋庸置疑|显而易见|显然|众所周知|即可|彻底|完美|赋能|抓手|硬核|干货|有没有想过|让我们|接下来我们|后面会讲|后文|稍后|会看到|下一节会|下一章会' "${files[@]}"

section 'D1 口号式标题：标题里有逗号，或者带对照、带判断的词（编号和冒号可以用）'
grep -HnE '^#{2,4} .*([，,]|不是|而是|才是|说明不了|真正|值钱|本质)' "${files[@]}"

section 'D2 一级标题个数（代码块里的 # 不算，每个文件应该是 1）'
for f in "${files[@]}"; do
  n=$(awk '{ if (match($0, /^`+/) && RLENGTH >= 3) { if (!c) { c = 1; L = RLENGTH; next } else if (RLENGTH >= L && $0 ~ /^`+[ \t]*$/) { c = 0; next } } } !c' "$f" | grep -c '^# ')
  [ "$n" = 1 ] || echo "$f: $n 个一级标题"
done

section 'D3 整句加粗（加粗超过 20 个字符；小节开头的结论句、问答的「**问：」行和「**问题1：」这种分条标签除外）'
# 小节开头的结论句：这一行开头就是一整段 20 个字符以上的加粗，上一个非空行是 ### 或 #### 标题
perl -Mutf8 -CSD -ne 'if (/\S/) { print "$ARGV:$.:$_" if /\*\*[^*]{20,}\*\*/ && !/^\*\*(问|问题[0-9]+)：/ && !(/^\*\*[^*]{20,}\*\*/ && $prev =~ /^#{3,4} /); $prev = $_ } if (eof) { $prev = ""; close ARGV }' "${files[@]}"

section 'D4 勾叉、emoji'
perl -CSD -ne 'print "$ARGV:$.: $_" if /[\x{2600}-\x{27BF}\x{1F300}-\x{1FAFF}]/; close ARGV if eof' "${files[@]}"

section 'D5 短平快：一行或一段以 8 个字以内的短句结尾（逐条看）'
perl -Mutf8 -CSD -ne 'next if /^\s*([#|>`-]|\d+\.)/; print "$ARGV:$.: $_" if /(^|[。！？])[^。！？\s]{1,8}[。！？]\s*$/; close ARGV if eof' "${files[@]}"

section 'E 链接的 .md 文件不存在（代码块里的不算）'
for f in "${files[@]}"; do
  awk '{ if (match($0, /^`+/) && RLENGTH >= 3) { if (!c) { c = 1; L = RLENGTH; next } else if (RLENGTH >= L && $0 ~ /^`+[ \t]*$/) { c = 0; next } } } !c' "$f" | grep -oE '\]\([^)#[:space:]]+\.md' | sed 's/^](//' | while IFS= read -r p; do
    [ -e "$(dirname "$f")/$p" ] || echo "$f: 链接的文件不存在：$p"
  done
done

section 'F 对照句：先否定、再纠正（逐条看，代码块里摘来的行不改）'
grep -HnE '不是[^。]{0,30}[，,][^。]{0,6}是|而是|才是|与其' "${files[@]}"

section 'F2 F 抓不到的同类句式：「不是……也不……」、倒过来的「是 A，不是 B」、「不只」「光是」「宁可」（逐条看）'
grep -HnE '不是|并非|不只|光是|宁可|不在于' "${files[@]}"

section 'G 提示框和组件：提示框开头的格式、提示框里的英文双引号、predict 的选项、组件文件和组件链接'
perl -ne 'if (/^<callout /) { $in = 1; print "$ARGV:$.: 提示框开头的格式不对：$_" unless /^<callout kind="(abstract|question|predict|info|warning|danger|note)" title="[^"]*">\s*$/; if (/kind="predict"/) { ($p, $o, $x, $st) = (1, 0, 0, $.) } } elsif (/^<\/callout>/) { print "$ARGV:$st: predict 有 $o 个选项、$x 个 [x]\n" if $p && !($o >= 2 && $x == 1); ($in, $p) = (0, 0) } elsif ($in) { print "$ARGV:$.: 提示框里有英文双引号：$_" if /"/; if ($p && /^- \[[ x]\] /) { $o++; $x++ if /^- \[x\]/ } } close ARGV if eof' "${files[@]}"
for f in "${files[@]}"; do
  grep -oE '^:::widget [^ ]+' "$f" | awk '{print $2}' | while IFS= read -r w; do [ -e "course/$w" ] || echo "$f: 组件文件不存在：$w"; done
  grep -oE '#widget:[A-Za-z0-9_-]+' "$f" | sed 's/#widget://' | sort -u | while IFS= read -r w; do [ -e "course/widgets/$w.html" ] || echo "$f: 链接的组件不存在：$w"; done
done

exit 0
