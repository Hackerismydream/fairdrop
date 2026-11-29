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

MVN ?= mvn
MVN_ARGS ?=
NPM ?= npm
MODE ?= BROKER_CONFIRM
LEVELS ?= 200 500
BENCH_TAG ?= local-$(shell echo $(MODE) | tr 'A-Z_' 'a-z-')
COMPOSE ?= $(shell if docker compose version >/dev/null 2>&1; then echo "docker compose"; else echo docker-compose; fi)

.DEFAULT_GOAL := help
.PHONY: help up down full-up test unit-test integration-test run package web-install web-dev web-build web-test bench

help: ## 列出所有 target
	@awk 'BEGIN {FS = ":.*## "} /^[a-z][a-zA-Z_-]*:.*## / {printf "  make %-17s %s\n", $$1, $$2}' $(MAKEFILE_LIST)

up: ## 起中间件（MySQL、Redis 主从、RabbitMQ、Toxiproxy），等全部健康后返回：docker compose up -d --wait
	$(COMPOSE) up -d --wait

down: ## 停掉 compose 起的所有容器，包括 full profile 的 app 和 web，数据卷保留：docker compose --profile full down
	$(COMPOSE) --profile full down

full-up: ## 中间件加容器里的后端和前端（full profile），前端 http://127.0.0.1:8081，后端 127.0.0.1:8080
	$(COMPOSE) --profile full up -d --build --wait

test: up ## 后端全部测试（单元 + 集成），会先起中间件：mvn test
	$(MVN) $(MVN_ARGS) test

unit-test: ## 后端单元测试，不需要中间件：mvn test -DexcludedGroups=integration
	$(MVN) $(MVN_ARGS) test -DexcludedGroups=integration

integration-test: up ## 后端集成测试，会先起中间件：mvn test -Dgroups=integration
	$(MVN) $(MVN_ARGS) test -Dgroups=integration

run: up ## 在宿主机上启动后端（dev profile，8080），会先起中间件：mvn spring-boot:run
	$(MVN) $(MVN_ARGS) spring-boot:run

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

bench: package ## 一种确认模式的整套登记压测（MODE=BROKER_CONFIRM|REDIS_STREAM|SYNC_DB）：bench/run-load-suite.sh。结果写到 bench/results/local-<模式>-*（BENCH_TAG 可改），不覆盖已有结果。会重建 fairdrop_bench 库、清空 Redis db 2，只在本机开发环境跑
	bench/run-load-suite.sh $(MODE) "$(LEVELS)" $(BENCH_TAG)
