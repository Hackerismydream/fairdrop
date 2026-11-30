#!/usr/bin/env bash
# 拿着 compose 锁执行一条命令，命令结束（包括出错、Ctrl-C）后放锁。锁的做法见 bench/lib.sh。
#   bench/with-compose-lock.sh mvn test
#   bench/with-compose-lock.sh "$SHELL"      # 打开一个持锁的子 shell（make lock-shell 就是这个），exit 后放锁
# 上层已经拿着锁（环境变量 FAIRDROP_COMPOSE_LOCK_HELD）时不再拿，直接执行。
source "$(dirname "$0")/lib.sh"

[[ $# -gt 0 ]] || { echo "用法：$0 <命令> [参数...]" >&2; exit 2; }
compose_lock_hold "$*"
trap 'exit 129' HUP
rc=0
"$@" || rc=$?
exit "$rc"
