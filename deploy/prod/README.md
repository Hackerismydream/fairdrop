# 潮玩限量发售生产部署

本配置在单台 Docker 主机上运行五个容器，停机维护和冷备需要业务窗口。示例为 MySQL 和 RabbitMQ 各设 1 GiB 上限，Redis 512 MiB（键空间上限 256 MiB，满后拒写），应用 768 MiB，Nginx 64 MiB。主机还需为系统和构建留出余量，容量按实测调整。准备 Docker、支持 `up --wait` 的 Compose、OpenSSL 和 Python 3。下列命令从仓库根目录执行。独立安装的 Compose 使用 `docker-compose`。

## 首次启动

1. 准备域名、DNS、可信证书与独立主机，按实际部署地区与接入商核对开通条件。防火墙只向访客开放 HTTPS 443。证书目录需含完整链 `fullchain.pem` 与私钥 `privkey.pem`。挂载 Docker 守护进程可读且包含实际文件的目录（桌面虚拟机需共享此目录），续期后执行 `dc exec web nginx -s reload`。
2. 在密钥管理系统或受保护文件中填写下表。可用 `umask 077; cp deploy/prod/.env.example deploy/prod/.env` 建立本地配置。环境文件使用 Compose dotenv 格式，特殊字符用单引号保护。MySQL、Redis 与 RabbitMQ 通过内部网络访问。后端需要出站访问短信与 drand。
3. 检查配置并启动。首次启动只在空卷中建正式数据库与业务表。已有开发、测试、压测卷包含这些环境的账号、会话和队列，请用全新项目和卷。

```sh
dc() { docker compose -f deploy/prod/compose.yml --env-file deploy/prod/.env "$@"; }
dc config --quiet
dc up -d --build --wait
dc exec web nginx -t
curl -fsS https://YOUR-DOMAIN/api/skin
```

| 变量 | 来源或用途 |
|---|---|
| FAIRDROP_MYSQL_IMAGE | 可选，默认 mysql:8.4.13。可按平台固定该版本的镜像摘要，恢复时保持相同镜像 |
| MYSQL_ROOT_PASSWORD、FAIRDROP_DB_PASSWORD | 分别生成 MySQL 运维、应用口令 |
| FAIRDROP_REDIS_PASSWORD、FAIRDROP_RABBITMQ_PASSWORD | 各自生成独立随机口令 |
| FAIRDROP_REAL_NAME_PEPPER、FAIRDROP_DRAW_ENTRY_PEPPER | 各自执行 `openssl rand -hex 32` |
| FAIRDROP_PICKUP_DERIVATION_KEY、FAIRDROP_PICKUP_INDEX_KEY | 分别执行 `openssl rand -base64 32`，两项必须不同 |
| FAIRDROP_SMS_ACCESS_KEY_ID、FAIRDROP_SMS_ACCESS_KEY_SECRET | 运营方配置的 RAM 身份，仅授权 dysms:SendSms |
| FAIRDROP_SMS_SIGNATURE、FAIRDROP_SMS_TEMPLATE | 审核通过的国内短信签名、含单一 code 变量的验证码模板编号 |
| FAIRDROP_TLS_DIR | 证书目录的绝对路径 |
| FAIRDROP_HTTPS_BIND | 可选，默认监听所有接口的 443。隔离验收可设为 127.0.0.1:8443 |

通过后端镜像的 JAR 入口启动，单独启用 prod。镜像内 Nginx 终止 TLS，前端路由返回静态首页，`/api/` 转发至 app:8080。MySQL schema 使用业务时区 UTC+8，RabbitMQ 使用固定节点 rabbit@rabbitmq。容器重建后使用原项目名、卷、密钥与凭据；修改环境文件中的口令不会自动更新现有数据库或 broker 用户。

## 登录与运营

`POST /api/auth/code` 对单个 11 位手机号调用阿里云 SendSms。SDK 对 HTTPS 请求签名。模板参数是含六位字符串的 JSON，保留前导零。只有返回业务码 OK 才向用户报告已发送。超时或拒绝返回 503 SMS_SEND_FAILED，当前验证码和冷却键按登录流程作废。超时也可能已提交，运营方可在短信控制台核对回执。生产响应无验证码，缺少短信配置会阻止启动。配置独立短信预算、频控与告警后，由运营方授权验证其号码实际收取和一次性登录。[阿里云 SendSms 接口](https://help.aliyun.com/zh/sms/developer-reference/api-dysmsapi-2017-05-25-sendsms)

首次登录自动创建普通用户。由获授权的数据库运维核对管理员身份，在内网交互式 MySQL 会话按已核实的用户 id 与手机号同时限定，执行 `UPDATE fd_user SET role='ADMIN' WHERE id=? AND phone=? AND role='USER'`（问号替换为已核实的值），核对影响一行，登出后重新登录。公告发布保留既有审核规则，需要人工放行时由两名不同管理员办理。模型凭据不属于本配置。

后台可设置活动、门店和款式，用户可登记、查结果和订单。零元抽签中签单和递补单进入已支付状态后可以领取提货码。先到先得（FCFS）订单可查看，无论金额均不在提货核销范围。生产环境的正价订单没有线上付款入口，到期按既有关单规则处理。模拟收银台、创建支付和模拟成功回调在 prod 均无对应入口。证件绑定仅检查格式、校验位和去重。

## 备份与空环境恢复

由一名运维独占维护窗口，禁止其他操作者、自动部署和外部客户端重启容器或写卷，直到三卷备份完成。先从公网摘流并等待在途请求结束，再停 web、app，最后正常停三个存储服务。正在消费的持久化消息在客户端断连后由 broker 重新入队。保持容器存在以核对项目、卷、退出码与镜像身份。该方案备份完整 RabbitMQ 节点卷，包含 cookie、定义和持久队列中的持久消息，无需排空队列。临时队列与非持久消息没有恢复保证。

```sh
dc stop web
dc stop -t 90 app
dc stop mysql redis rabbitmq
python3 deploy/prod/snapshot.py backup fairdrop-prod /backup/fairdrop-NEW
dc up -d --wait
```

备份目录必须全新，包含 MySQL 整个数据目录（含用户和授权）、Redis 整卷（含 AOF、会话和去重状态）、RabbitMQ 整卷及最后写入的 SHA-256 清单。Redis 键按原过期时间失效。把已完成备份加密、限制访问并异机保存。另存原版配置、代码、相同平台和镜像、环境凭据、pepper、核销密钥与证书。缺少原密钥可能导致实名匹配或已有提货码失效。

在隔离主机上检出相同版本，加载相同镜像和原凭据，配置隔离 HTTPS 绑定。仅从可信备份恢复。脚本先校验三份归档，再随机创建独立项目和空卷，检查镜像与卷状态后依次还原 MySQL、Redis、RabbitMQ。将返回的项目名用于后续所有命令。恢复中断时保留该项目供排查，重新执行会分配新项目。

```sh
project=$(python3 deploy/prod/snapshot.py restore /backup/fairdrop-NEW --env-file deploy/prod/.env) || exit 1
dc -p "$project" up -d --wait mysql redis rabbitmq
# 先按备份时的业务样本核对数据库行、尚未过期的键、队列与消息数量，再启动消费者。
dc -p "$project" up -d --build --wait
```

隔离演练入口为 `bench/with-compose-lock.sh deploy/prod/drill.sh`。它在一次性项目写样例，验证运行中备份和不完整还原均被拒绝，然后在另一个项目实际读回行、键和持久消息。演练只清理自己新建的项目。恢复后的业务流量切换、DNS、真实证书续期与真实短信到达率由运营方另行验收。

启动验收时，用访客浏览器刷新一条前端深链并检查静态资源，再从同一域请求 `/api/drops`。空库不应出现用户或活动。尝试 POST 到 `/api/orders/probe/payments`、`/api/mock-channel/payments/probe/succeed` 与 `/api/payments/callbacks/mock` 应返回 404。登录页不应展示演示账号，真实短信联调获准后再验证生产登录响应没有 devCode、登出可撤销会话。

上线前的后端实库验收使用仓库根目录的 `make test` 和一次性测试项目。运行条件、指定用例和清理办法见[后端测试说明](../../docs/testing.md)。
