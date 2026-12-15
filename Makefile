# FairDrop 的常用命令入口。make help 列出全部 target 和说明。
#
# 每个 target 只是把下面的原始命令包了一层，不装 make 也可以直接敲原始命令。
# 变量可以在命令行上覆盖，比如 make test MVN_ARGS="-s ~/central-settings.xml"：
#   MVN       Maven 命令，默认 mvn
#   MVN_ARGS  加在每条 Maven 命令后面的参数，比如 -s <settings 文件>、-o
#   NPM       npm 命令，默认 npm
#   MODE      make bench 的确认模式：BROKER_CONFIRM（默认）、REDIS_STREAM 或 SYNC_DB
#   LEVELS    make bench 正式轮的并发档位，默认 "200 500"
#   BENCH_TAG make bench 的结果目录名前缀，默认 local-<模式>（比如 local-broker-confirm）。
#             不和仓库里已有的结果目录（broker-confirm-c200 这些，README 的数字出自它们）重名，
#             跑一次不会覆盖它们；local- 开头的目录在 .gitignore 里
#   COMPOSE   compose 命令：有 docker compose 子命令就用它，没有就用独立的 docker-compose
#   COMPOSE_DIR  在哪个目录执行 compose，默认是正在跑的 fairdrop 容器起的那个目录（见 bench/lib.sh 的 compose_dir）。
#             从 git worktree 里执行时不会在 worktree 里起 compose：项目名一样、挂载路径不同，会把容器重建掉
#   COMPOSE_LOCK compose 锁的目录，默认 $(HOME)/.cache/fairdrop-compose.lock（锁的做法见 bench/lib.sh）。
#             e2e 与 bench 共用开发 Compose 锁；实库测试每次创建私有项目。等锁的间隔和上限是环境变量
#             FAIRDROP_LOCK_INTERVAL（秒，默认 10）、FAIRDROP_LOCK_TIMEOUT（秒，默认 1800）
#   FAIRDROP_REAL_NAME_PEPPER  make run 用的实名 HMAC 密钥。默认是 .env.example 里的演示值，只能在本机开发用

MVN ?= mvn
MVN_ARGS ?=
NPM ?= npm
MODE ?= BROKER_CONFIRM
LEVELS ?= 200 500
BENCH_TAG ?= local-$(shell echo $(MODE) | tr 'A-Z_' 'a-z-')
COMPOSE ?= $(shell if docker compose version >/dev/null 2>&1; then echo "docker compose"; else echo docker-compose; fi)
COMPOSE_DIR ?= $(shell bash -c 'source bench/lib.sh && compose_dir')
COMPOSE_LOCK ?= $(HOME)/.cache/fairdrop-compose.lock
export FAIRDROP_COMPOSE_LOCK := $(COMPOSE_LOCK)
# 拿着 compose 锁执行后面的命令；已经在锁里（make lock-shell 打开的 shell、bench 脚本）时不再拿
LOCKED := bench/with-compose-lock.sh
# 演示值，和 .env.example 里的一样。dev 以外的环境一定要换成自己的密钥
FAIRDROP_REAL_NAME_PEPPER ?= dev-only-pepper-do-not-use-outside-local-machine

.DEFAULT_GOAL := help
.PHONY: help up down full-up test unit-test integration-test stress-test test-slow run package web-install web-dev web-build web-test \
	demo-data e2e bench bench-clock db-migrate lock-shell _test _integration-test _stress-test _test-slow _e2e

help: ## 列出所有 target
	@awk 'BEGIN {FS = ":.*## "} /^[a-z][a-zA-Z_-]*:.*## / {printf "  make %-17s %s\n", $$1, $$2}' $(MAKEFILE_LIST)

up: ## 起中间件（MySQL、Redis 主从、RabbitMQ、Toxiproxy），等全部健康后返回：docker compose up -d --wait（在 COMPOSE_DIR 里执行）
	cd "$(COMPOSE_DIR)" && $(COMPOSE) up -d --wait

down: ## 停掉 compose 起的所有容器，包括 full profile 的 app 和 web，数据卷保留：docker compose --profile full down
	cd "$(COMPOSE_DIR)" && $(COMPOSE) --profile full down

full-up: ## 中间件加容器里的后端和前端（full profile），前端 http://127.0.0.1:8081，后端 127.0.0.1:8080
	cd "$(COMPOSE_DIR)" && FAIRDROP_REAL_NAME_PEPPER="$(FAIRDROP_REAL_NAME_PEPPER)" $(COMPOSE) --profile full up -d --build --wait

test: ## 后端测试（单元 + 集成，不含 slow 和 stress），创建一次性中间件：mvn test
	scripts/test-instance.py $(MAKE) --no-print-directory _test

_test:
	$(MVN) $(MVN_ARGS) test

unit-test: ## 后端单元测试，不需要中间件，也不拿锁：mvn test -DexcludedGroups='integration | slow | stress | cs-e2e'
	$(MVN) $(MVN_ARGS) test -DexcludedGroups='integration | slow | stress | cs-e2e'

integration-test: ## 后端集成测试（不含 slow 和 stress），创建一次性中间件：mvn test -Dgroups=integration
	scripts/test-instance.py $(MAKE) --no-print-directory _integration-test

_integration-test:
	$(MVN) $(MVN_ARGS) test -Dgroups=integration

stress-test: ## 在一次性实例跑登记压力测试，保留原并发数与确认时限
	scripts/test-instance.py $(MAKE) --no-print-directory _stress-test

_stress-test:
	$(MVN) $(MVN_ARGS) test -Dgroups=stress -DexcludedGroups=slow

test-slow: ## 在独立实例运行 @Tag("slow")，测试会重启 Redis 主节点和提升从节点
	scripts/test-instance.py $(MAKE) --no-print-directory _test-slow

_test-slow:
	$(MVN) $(MVN_ARGS) test -Dgroups=slow -DexcludedGroups=

bench-clock: ## 只读检查宿主机与 Colima MySQL 的时钟差；超过 50 ms 退出 3
	bench/hostcheck.sh --clock

lock-shell: ## 打开一个拿着 compose 锁的子 shell，exit 后放锁。起 compose、起 dev 应用、手动演练之前用
	$(LOCKED) $${SHELL:-/bin/sh}

db-migrate: ## 按文件名顺序对 fairdrop、fairdrop_bench 两个库执行 db/migrations/ 下的全部迁移（可重复执行，库不在就跳过）
	db/migrate.sh

.PHONY: run-e2e
run-e2e: ## 用固定信标和短窗口启动走查后端
	FAIRDROP_DRAW_BEACON=fixed FAIRDROP_DRAW_COMMIT_LEAD=5s FAIRDROP_DRAW_FREEZE_MARGIN=2s FAIRDROP_DRAW_CANCEL_GUARD=1s $(MAKE) run

run: up ## 在宿主机上启动后端（dev profile，8080），会先起中间件：mvn spring-boot:run
	FAIRDROP_REAL_NAME_PEPPER="$(FAIRDROP_REAL_NAME_PEPPER)" $(MVN) $(MVN_ARGS) spring-boot:run

package: ## 打包后端 jar 到 target/，跳过测试：mvn -DskipTests package
	$(MVN) $(MVN_ARGS) -DskipTests package

# 前端依赖：package.json 或 package-lock.json 比 node_modules 新时才重新 npm ci
web/node_modules: web/package.json web/package-lock.json
	cd web && $(NPM) ci
	@touch web/node_modules

web-install: web/node_modules ## 按 package-lock.json 装前端依赖（npm ci），锁文件没变时跳过

web-dev: web/node_modules ## 前端开发服务器 http://127.0.0.1:5173，/api 转发到 8080：npm run dev
	cd web && $(NPM) run dev

web-build: web/node_modules ## 前端类型检查后打包到 web/dist/：npm run build
	cd web && $(NPM) run build

web-test: web/node_modules ## 前端 lint、类型检查和 Vitest：npm run lint、typecheck、test
	cd web && $(NPM) run lint && $(NPM) run typecheck && $(NPM) test

e2e: web/node_modules ## Playwright 走查并截图到 docs/screenshots/，先拿 compose 锁。要先起好 dev 后端（make run），见 docs/frontend.md
	$(LOCKED) $(MAKE) --no-print-directory _e2e

_e2e:
	cd web && $(NPM) run e2e

.PHONY: cs-agent cs-agent-test cs-e2e

cs-agent/node_modules/.fairdrop-installed: cs-agent/package.json cs-agent/package-lock.json
	cd cs-agent && $(NPM) ci --registry=https://registry.npmjs.org --ignore-scripts --no-audit --no-fund
	@touch $@

cs-agent: cs-agent/node_modules/.fairdrop-installed ## 构建锁定版本的客服插件
	cd cs-agent && $(NPM) run build

cs-agent-test: cs-agent ## 客服插件和 MySQL 持久化契约测试
	scripts/test-instance.py cs-agent/test/run.sh

cs-e2e: cs-agent-test package ## 真 dsh、回环模型桩与客服业务入口
	scripts/test-instance.py $(MVN) $(MVN_ARGS) test -Dgroups=cs-e2e -DexcludedGroups='slow | stress'

bench: package ## 一种确认模式的整套登记压测（MODE=BROKER_CONFIRM|REDIS_STREAM|SYNC_DB）：bench/run-load-suite.sh。结果写到 bench/results/local-<模式>-*（BENCH_TAG 可改），不覆盖已有结果。会重建 fairdrop_bench 库、清空 Redis db 2，只在本机开发环境跑
	bench/run-load-suite.sh $(MODE) "$(LEVELS)" $(BENCH_TAG)

demo-data: ## 给已启动的本机球鞋 dev 后端填充演示数据
	python3 scripts/demo_data.py
