# 第 12 章检验题：参考答案和评分表（冻结 v1）

题目在 [questions.md](questions.md)。这份不给读者看。

## 依据和约定

- 参考答案对着代码、测试和压测原始文件写，不引第 12 章正文。`docs/`、`bench/REPORT.md`、`README.md` 里的说法只当旁证；只有文档记下了的测量（比如管理 API 的统计延迟），出处就是那份文档。代码以 main 的 `70b76c1` 为准；那之后到冻结时 main（`0945ff5`）上只多了 `course/` 下的文件（第 04、10 章和 `course/notes/experiments/12/` 下的文件），`src/`、`bench/`、`docs/` 和第 12 章都没变。
- 出处写到文件和字段。`bench/results/<目录>/summary.json` 里的字段按 JSON 路径写，路径里的 `·` 是层级，`[0]` 是数组的第一项。`failover·oldMasterAtIsolation` 和 `failover·newMasterAfterPromotion` 两份快照下，以 `streamGroup.`、`repl.` 开头的六个键名字本身带点（比如 `streamGroup.lag`），照原样写。
- 少数几处是 Redis、RabbitMQ、Tomcat 本身的行为，仓库里没有写成文字。这些地方标「通用」，再给仓库里的旁证。
- 每个得分点 1 分，只有对和不对。得分点之间不互相依赖：前一步错了，后一步自己对就给分。
- 状态名（`REGISTERED`、`ALREADY_REGISTERED`、`PROCESSING`）不计分，读者写「登记成功」「已登记」「处理中」都算。状态码要对。
- 「常见错答」一栏把错误说法对到 [../misconceptions.md](../misconceptions.md) 的编号，给阅卷的人归类用，本身不扣分。
- 读者引用了仓库里不存在的数字（比如编一个同步写库的 QPS），这个数字所在的得分点不给分。
- 仓库里有两处注释和现在的代码对不上，读者照着写会答错，按代码判：`RegistrationController.java` 第 46 行说「请求线程发完消息就归还给 Tomcat」，发送其实早就挪到了发送线程池（见 Q3-2）；`schema.sql` 第 94 行 `accepted_at` 的列注释写「服务端时钟」，实际记的是 Redis 的时钟（见 Q7-4）。

各题分值：

| 题 | 目标 | 分值 |
|---|---|---|
| Q1 | G1 | 7 |
| Q2 | G1 | 8 |
| Q3 | G2 | 8 |
| Q4 | G2 | 10 |
| Q5 | G3 | 7 |
| Q6 | G3 | 6 |
| Q7 | G4 | 8 |
| Q8 | G4 | 6 |
| Q9 | G5 | 8 |
| Q10 | G5 | 6 |
| Q11 | 迁移 | 9 |
| 合计 | | 83 |

---

## Q1（G1，7 分）

**参考答案。** 第 1 问是 90 人。对照组里，一个告诉了成功的人最后不在名单里，要两件事同时成立：他那条 Stream 条目还没投递给消费者，也还没复制到从节点。已投递、没 `XACK` 的 300 条已经在消费者手里，消费者先写库再 `XACK`，这 300 条照样落库。1500 是新主上少了多少去重位，这些人里多数的条目早就投递或者落库了，不等于名单少了多少人。剩下的 90 条没投递，又是最后 50 毫秒写的，复制延迟约 1 秒，从节点上没有，新主上也就没有，再也不会被消费。

第 2 问是 0。正式方案在 broker 确认之后才回 200，那时这条登记已经是持久队列里的一条持久消息，不在 Redis 上。切主丢的去重位只影响去重和回显（由唯一索引和核对模式兜住，见 Q2），不影响落库。

第 3 问约 150 人。断开之前 1 秒以前写进去的 450 条已经复制到从节点，新主的 Stream 里还有，消费者改连新主以后照样读出来落库；只有最后 1 秒内写的 150 条既没投递、也没复制。演练里「丢的人数正好等于未投递数」，是因为那几次未投递的条目全在最后几十毫秒里，不是规律。

| 编号 | 得分点 | 算对的标准 | 出处 |
|---|---|---|---|
| Q1-1 | 第 1 问答 90 | 写出 90，或者写出「未投递且未复制的那 90 条」 | `redis-stream-drill-run1..3/summary.json`：`reconcile·toldSuccessButNotInDb` 20/113/23，等于 `failover·oldMasterAtIsolation·streamGroup.lag` 20/113/23 |
| Q1-2 | 已投递未 `XACK` 的会落库 | 说出这 300 条在消费者手里，消费者先写库再 `XACK`，所以会落库 | `StreamRegistrationConsumer.java`：`process` 先 `writer.write`，再 `acknowledgeAndDelete`；演练里 `failover·oldMasterAtIsolation·streamGroup.pending` 是 128/218/384，丢的人数却是 20/113/23 |
| Q1-3 | 丢的去重位数不等于丢的人数 | 说出 1500 只是 Redis 少了多少位，这些人里多数的条目已经投递或落库 | `redis-stream-drill-run1..3/summary.json`：`failover·lostOnFailover·bitsOnOldMasterNotOnNewMaster` 1619/2001/1933，对比 `reconcile·toldSuccessButNotInDb` 20/113/23 |
| Q1-4 | 丢的条件 | 说出要同时满足「没投递」和「没复制到从节点」两条；只说其中一条不给分 | 同 Q1-1、Q1-2；`redis-stream-drill-run1..3/summary.json`：`reconcile·lostResponseEndMsRelativeToIsolation` 的范围是 −32..−13、−60..−10、−19..−8 毫秒，都在复制延迟（`failover·replicationLagBeforeFailoverMs·p99` 约 1060ms）之内 |
| Q1-5 | 第 2 问答 0 | 写出 0 | `broker-confirm-drill-run1..3/summary.json`：`reconcile·toldSuccessButNotInDb` 都是 0，`failover·lostOnFailover·bitsOnOldMasterNotOnNewMaster` 是 1548/1281/1657 |
| Q1-6 | 正式方案为什么是 0 | 说出 200 在 broker 确认之后才回，这条登记那时已经在 RabbitMQ 的持久队列里，不靠 Redis | `RegistrationService.java`：`publishAndAwait` 只有 `result.confirmed()` 才回 `REGISTERED`；`BrokerConfirmPublisher.java` `toAmqp` 用 `MessageDeliveryMode.PERSISTENT`；`RegistrationBrokerConfig.java` 第 46 行 `QueueBuilder.durable` |
| Q1-7 | 第 3 问答约 150 | 写出 150（或「约 150」），并说出 450 条已经复制到新主、会被消费 | 按 Q1-4 的条件推；Stream 条目和消费组状态都随复制到从节点（通用）。演练没有覆盖「没投递但已复制」的条目，这一条是按原理推的。`redis-stream-drill-run1/summary.json` 新主上 `failover·newMasterAfterPromotion·streamGroup.lag` 138只说明消费组状态也随复制滞后，新主会把旧主已投递的条目再投一遍，写库是幂等的 |

常见错答：答 1500（M12）；答 390，把已投递未 `XACK` 的也算丢（M13 的反面）；第 2 问说「也会丢一些，因为 Redis 丢了位」（M33）；第 3 问答 600，把未投递数当成丢失数（M12）。

---

## Q2（G1，8 分）

**参考答案。** 没有核对模式时，新主上没有 V 的去重位和首次受理记录，脚本把 B 当成新登记：写去重位、记首次受理为 B、发 B 的消息，确认之后回 200「登记成功」，款式 B。可是 A 的消息排在队列前面，先落库；B 那条到库里撞上 `(drop_id, user_id)` 唯一索引，`ON DUPLICATE KEY UPDATE user_id = user_id` 不改原来的行。库里是 A，用户被告知 B。

每个新登记先查库也堵不住：出事的正是 A 还在队列里、库里还没有行的这段时间，查库查不到。（A 已经落库的那部分人，查库能堵住；读者另外说出这一点不扣分。）

核对模式：脚本每次拿登记窗口里记的 `runId` 和当前 Redis 进程的 `run_id`（`INFO server`）比，不一样就说明换过进程（切主或重启），把 `runId` 改成当前进程、记下 `verifySince`，这场发售进入核对模式。核对模式里，新登记照常发消息，确认了也只回 202，不带款式；去重位已经在的提交先查库，有行就按库回答。所以 V 改选 B 那一次拿到 202、不带款式；等 A 落了库，V 再提交 B，回 409 并点名款式 A。这一步不管核对模式退没退都一样：没退时查库查到 A；已经退了，首次受理记录已经按库重建成 A，脚本发现款式不同就回 409。

`RegistrationVerifyRecovery` 每 5 秒查一次，三条都满足才退出：窗口里记的是当前进程；从 `verifySince` 起（按 Redis 的时钟）过了 `settle-after-close`（15 秒）；主队列和死信队列的 ready、unacked 都是 0。满足以后按库重建去重位和首次受理记录，再由 `verify_leave.lua` 删掉 `verifySince`。代价落在核对期间来登记的人身上：确认了也只拿到 202，要自己去「我的登记」看，或者再提交一次。演练里每次有八万到九万多个 202；核对模式在主轮结束后 13–22 秒就退出了，补登的人在主轮结束约 3.5 秒后开始陆续拿到 200「已登记」，可是补登一轮本身要跑很久，最后一个人第一次拿到 200 已经是主轮结束后 85–133 秒。

| 编号 | 得分点 | 算对的标准 | 出处 |
|---|---|---|---|
| Q2-1 | 没有核对模式时回 200 和款式 B | 写出 200（成功）且款式是 B | `broker-confirm-drill-skuswitch-before1/summary.json`：`failover·skuSwitch·byStatus·200:REGISTERED` 1795，`reconcile·toldSkuDiffersFromDb` 1795 |
| Q2-2 | 库里是 A，以及原因 | 说出库里是 A，因为 A 先落库，B 被唯一索引挡下、不更新原行 | `RegistrationMapper.java` 第 34 行 `ON DUPLICATE KEY UPDATE user_id = user_id`；同上 `toldSkuDiffersFromDb` |
| Q2-3 | 查库堵不住 | 说出 A 还在队列里、库里还没行，查不到；另外说出「A 已落库的那部分能堵住」不扣分 | `RegistrationService.java` 类注释「为什么要有核对模式」（「而他的第一条消息还在队列里排着」）、第 145–147 行；`RegistrationFailoverSkuIntegrationTest.lostOnFailover_switchingSkuWhileTheFirstIsStillQueued_neverTells200WithTheOtherSku` 测的正是第一条还在排队的情况 |
| Q2-4 | 怎么发现缺了数据 | 说出比较窗口里记的 `runId` 和当前进程的 `run_id`，不一样就进入核对模式 | `register.lua` 第 50–57 行 |
| Q2-5 | 核对模式里改选 B 回 202、不带款式 | 写出 202，并说出不带（不回显）款式；只写 202 不给分 | `RegistrationService.java` `publishAndAwait`：`accepted.verify()` 时回 `new Outcome(PROCESSING, dropId, null, null)`；`broker-confirm-drill-skuswitch-after1..3/summary.json`：`failover·skuSwitch·byStatus·202:PROCESSING` 1082/581/352（后两次另有 `409:REGISTRATION_SKU_LOCKED` 各 1 个），`reconcile·toldSkuDiffersFromDb` 0 |
| Q2-6 | A 落库后再提交 B 回 409 点名 A | 写出 409，并说出点名的是库里的款式 A | 核对模式没退：`RegistrationService.java` `whileVerifying` 查到行且款式不同 → `skuLocked(existing.getSkuId())`；已经退了：`RegistrationGate.restoreFromDb` 按库重建首次受理记录，`register.lua` 第 86–88 行返回 −4；`RegistrationFailoverSkuIntegrationTest.lostOnFailover_switchingSkuWhileTheFirstIsStillQueued_neverTells200WithTheOtherSku` |
| Q2-7 | 退出条件 | 说出「过了 `settle-after-close`（静置期）」和「主队列、死信队列排空」两条。静置期从进入核对模式（`verifySince`）算起；没说从哪算起的给分，说成从截止算起的不给分。说出退出前按库重建去重位和首次受理记录更好，不要求 | `RegistrationVerifyRecovery.java` 类注释第 1–3 条、第 108–109 行（`verifySinceMs() + settleAfterClose()` 和 `redisNowMs()` 比）；`verify_leave.lua` |
| Q2-8 | 代价在谁身上 | 说出核对期间新来的人确认了也只拿到 202（不必写数字） | `broker-confirm-drill-skuswitch-after1..3/summary.json`：`main·http202` 81182/81045/91650，`retryRounds[0]·byStatus·200:ALREADY_REGISTERED` 同样是 81182/81045/91650，`retryRounds[0]·seconds` 81.78/129.24/125.52；`bench/REPORT.md` 第 227 行（核对模式在主轮结束后 13.4–22.4 秒退出；最后一个人第一次拿到 200 在主轮结束后 85.5、133.1、129.3 秒） |

常见错答：说库里是 B，或者说「后到的覆盖先到的」（M26 的反面）；说先查库就能解决（M34）；说切主以后库是对的所以没影响（M33）；说核对模式靠 `BITCOUNT` 发现缺数据。

---

## Q3（G2，8 分）

**参考答案。**

1. 处理请求的线程（Tomcat）：第一层拦截器 `TokenRefreshInterceptor` 把 token 对应的用户放进 `UserContext`，第二层 `LoginRequiredInterceptor` 判断要不要登录；Controller 在这个线程上取出用户 id；Service 查发售、查款式、查用户、判外壳资格（不合格 403，不占去重位）；执行 `register.lua`：用 Redis 的 `TIME` 判窗口，`SETBIT` 去重，记首次受理（款式和时间），开始重发冷却。
2. 还是这个线程：交出去之前先看有没有过截止时刻、broker 有没有阻塞发消息的连接，被阻塞就直接 202、不进线程池；接着挂上 `completeOnTimeout` 计时器，确认的计时从这里开始；然后把「发消息」交给发送线程池，拿回一个 `CompletableFuture` 就返回。线程还给 Tomcat，拦截器在 `afterConcurrentHandlingStarted` 里清掉 `ThreadLocal`。
3. 发送线程：从 `CachingConnectionFactory` 拿连接和通道；写进 socket 之前再查一次有没有过截止时刻、连接有没有被阻塞；发一条持久消息，带 `CorrelationData`，`mandatory`。
4. broker：路由到持久队列，写盘（攒一批一起刷），回 `basic.ack`；路由不到就先 `basic.return` 再 ack。
5. 确认回调（跑在 AMQP 客户端的线程上，通用）：看等确认有没有出错、有没有被退回、是不是 ack，再完成第 2 步的 future。截止时刻不是回调检查的：第 2 步挂的计时器到点会先把这个 future 完成成 202，迟到的确认再完成它也不生效。future 完成以后，Servlet 异步再分派（`DispatcherType.ASYNC`），Tomcat 的线程把 200 写回去，带首次受理的款式和时间。
6. 之后：消费者攒一批（最多 500 条、最多等 1 秒）一条多行 INSERT 写进 MySQL，提交以后 ack。

确认点在第 5 步：broker 的确认回来、没被退回、是 ack，而且赶在计时器到点之前，这一刻才算成功。拿到 200 的那一刻：Redis 里有去重位、首次受理记录和冷却；RabbitMQ 的持久队列里有这条持久消息（broker 写了盘才回 ack）；MySQL 里多半还没有这一行，要等消费者。

请求线程不陪着等，是因为持久消息的确认要等写盘，负载高时几百毫秒；陪着等的话，每个在等确认的请求都占着一个 Tomcat 线程，洪峰里线程很快不够用（通用）。发消息本身也不放在请求线程上，是因为发送本身会卡住：`CachingConnectionFactory` 在一把锁里建连接，broker 断开、新连接又建不起来时，并发的请求排在这把锁上，每个都要耗完建连或握手的超时（amqp-client 默认握手 10 秒）；broker 阻塞连接时，发送也会卡住。卡在请求线程上，连不碰 MQ 的接口也一起卡住。挪到有界线程池以后，卡住的只是池里的线程，池和队列都满了直接回 202。

| 编号 | 得分点 | 算对的标准 | 出处 |
|---|---|---|---|
| Q3-1 | Lua 在发消息之前，资格判断在 Lua 之前 | 两个先后都对 | `RegistrationService.java` `register`：`eligibility` → `gate.tryAccept` → `publishAndAwait`；`RegistrationIntegrationTest.ineligibleUser_isRejected_beforeTakingTheDedupBit` |
| Q3-2 | 三个线程分对 | 请求线程做到交出发送为止、不发消息；发送线程发消息；确认回调完成结果。写 200 的，说「回调触发写 200」或「异步再分派的 Tomcat 线程写 200」都算对。说请求线程自己发消息（照 `RegistrationController.java` 第 46 行的旧注释写），或者说最初那个请求线程一直等着、自己写 200，不给分 | `BrokerConfirmPublisher.java` 第 32 行（「请求线程只把发送交给一个有界线程池，既不等确认，也不等发送」）、`publish` 里 `sender.execute(...)`、`send` 里 `correlation.getFuture().whenComplete(...)`；`TokenRefreshInterceptor.java` 第 20–21 行（结果出来后 Spring 再分派一次，`DispatcherType.ASYNC`） |
| Q3-3 | 确认点 | 说出是 broker 的确认（publisher confirm）回来那一步；说成 Lua 返回或者落库都不给分 | `BrokerConfirmPublisher.java` 第 34–42 行类注释（「『确认成功』要同时满足三条」）；`application.yml` `publisher-confirm-type: correlated` |
| Q3-4 | 200 时 Redis 的状态 | 说出去重位已经是 1、首次受理记录已经写了 | `register.lua` 第 64–72 行 |
| Q3-5 | 200 时 RabbitMQ 的状态 | 说出持久队列里有这条持久消息（已写盘） | `BrokerConfirmPublisher.java` 第 43 行（「持久消息进持久队列时，broker 写盘之后才回 ack」）；`toAmqp` 的 `PERSISTENT`；`RegistrationBrokerConfig.java` `QueueBuilder.durable` |
| Q3-6 | 200 时 MySQL 的状态 | 说出库里多半还没有这一行，要等消费者批量写 | `RegistrationBatchListener.java` `onMessageBatch`：写库成功后才 `basicAck`；`application.yml` `batch-size: 500`、`batch-max-wait: 1s`；`RegistrationService.findMine` 的 PROCESSING 分支（去重位在、库里没行） |
| Q3-7 | 不陪着等确认的理由 | 说出确认要等（写盘，几百毫秒），陪着等会占住 Tomcat 线程 | `BrokerConfirmPublisher.java` 第 32 行、第 43 行（攒批写盘，负载高时几百毫秒）；`application.yml` 第 39–40 行注释（「登记接口返回 CompletableFuture，请求线程不等确认」）；`docs/design.md` 第 151 行；「占住 Tomcat 线程」是通用推理 |
| Q3-8 | 发送也不在请求线程上的理由 | 说出发送本身会卡住线程，放在请求线程上就会占住 Tomcat 线程、连不碰 MQ 的接口也被拖住；举建连锁上排队、各耗完握手超时，或者 broker 阻塞连接时发送卡住，任一种都给分 | `BrokerConfirmPublisher.java` 第 45–47 行（「为什么发送也不能放在请求线程上」）；`GuardedCorrelationData.java` 第 12 行；提交 `ffe02a6` 的说明（三种复现）；`PublisherFaultIntegrationTest.handshakeHangs…` |

常见错答：说确认点是 Lua 返回（M16）或落库；说 200 时库里已经有行（M27）；说「放进回调就不占线程」而让请求线程自己发（M28）。

---

## Q4（G2，10 分）

**参考答案。**

| 情况 | 这次拿到 | 以后会不会自己落库 | 理由 |
|---|---|---|---|
| (a) 绑定被误删 | 202 | 不会 | `mandatory` 消息路由不到任何队列，broker 退回；消息不在任何队列里。连接没有重建，绑定不会被重新声明 |
| (b) 确认迟到 3.5 秒 | 202（从 `register.lua` 返回算起第 3 秒就回） | 会 | 3 秒到点回 202，迟到的确认改不了结果；消息已经在队列里，消费者照样落库 |
| (c) 线程池和队列都满 | 202 | 不会 | 线程池拒收，消息根本没发 |
| (d) 连接已经被阻塞 | 202 | 不会 | 应用收到阻塞通知以后，请求线程直接回 202，不进线程池，不往这条连接里写 |

四种情况下去重位都已经是 1：`register.lua` 在发消息之前就写了，没等到确认也不撤。用户以后同款再提交，库里没行、过了冷却，就按首次受理的款式和时间重发一次。

(e)：`mandatory` 消息路由不到队列时，broker 先 `basic.return` 退回，再回 `basic.ack`。这个 ack 只说明 broker 处理完了这次发布，不说明消息进了队列。所以应用要先看有没有被退回，再看是不是 ack。

| 编号 | 得分点 | 算对的标准 | 出处 |
|---|---|---|---|
| Q4-1 | (a) 回 202 | 202 | `BrokerConfirmPublisher.java` `toOutcome`：`getReturned() != null` → 失败；`RegistrationIntegrationTest.unroutableMessage_returns202_thenRetryAfterFixSucceeds` |
| Q4-2 | (a) 不会落库 | 答「不会」，理由是被退回、没进队列 | 同上；`application.yml` `template.mandatory: true`、`publisher-returns: true`；`RegistrationIntegrationTest.java` 第 121–122 行（新建连接时 `RabbitAdmin` 会重新声明拓扑，题目写明了连接没有重建） |
| Q4-3 | (b) 回 202 | 202，并说出是到点（3 秒）就回、迟到的确认不改结果 | `BrokerConfirmPublisher.java` `publish` 里 `completeOnTimeout`；`RegistrationIntegrationTest.confirmTimeout_returns202_andTheMessageMayStillLand` |
| Q4-4 | (b) 会落库 | 答「会」（或「可能会」并说出消息其实在队列里） | 同上测试：消息落库，再提交回 200 已登记 |
| Q4-5 | (c) 回 202 | 202 | `BrokerConfirmPublisher.java` `publish`：`RejectedExecutionException` → 失败；`application.yml` `publisher.threads: 8`、`queue-capacity: 2000` |
| Q4-6 | (c) 不会落库 | 答「不会」，理由是没发出去 | 同上 |
| Q4-7 | (d) 回 202 | 202 | `BrokerConfirmPublisher.java` 第 106–109 行（`publish` 里看 `blockedReason`）、第 53 行（内存或磁盘水位都一样处理）；`PublisherFaultIntegrationTest.brokerBlocksPublishers…`（测试用的是内存告警，代码对两种水位走同一条路） |
| Q4-8 | (d) 不会落库 | 答「不会」，理由是没往被阻塞的连接里写。补充说「通知之前已经写进 socket 缓冲区的别的消息可能在解除阻塞后进队列」也算对 | `BrokerConfirmPublisher.java` 第 49–53 行；`docs/design.md` 第 304 行 |
| Q4-9 | 去重位的状态 | 说出四种情况去重位都已经是 1、不撤 | `register.lua` 第 64 行 `SETBIT` 在应用发消息之前；`RegistrationService.java` 没有撤位的代码 |
| Q4-10 | (e) | 说出 broker 对退回的消息也回 ack，ack 不等于进了队列，要另外检查退回 | `application.yml` 第 30–32 行注释；`BrokerConfirmPublisher.java` 第 40–41 行；提交 `6a14764` |

常见错答：(a) 说 200，因为 broker 回了 ack（M03）；(b) 说 500 或「登记失败」（M20）；(b) 说「不会落库」（M20）；(c)(d) 说请求会一直等到 broker 恢复（M28）；说去重位会被撤掉（M22）。

---

## Q5（G3，7 分）

**参考答案。**

- 第 0 秒：新登记。脚本写去重位、记首次受理（款式 A，第 0 秒），冷却从这时开始，3 秒。消息被退回，回 202。
- 第 1 秒：去重位在、款式一样。库里没行；还在第 0 秒开始的冷却里，脚本的 `SET NX` 抢不到，不给发消息的许可，直接回 202，不重发。
- 第 4 秒：库里还是没行；冷却过了，拿到许可，按首次受理的款式 A 和受理时间第 0 秒重发。绑定已经恢复，确认回来，回 200，款式 A，受理时间第 0 秒。
- 第 5 秒：款式 B 和首次受理的 A 不一样，脚本直接返回「款式已锁」，回 409，点名款式 A。

最后库里这一行是款式 A、受理时间第 0 秒（Redis 的时间）。

第 1 秒不重发，是因为冷却只看时间：冷却和 `confirm-timeout` 一样长，从新登记那一刻算，冷却期内一律不给许可。系统没有记下第 0 秒那条是被退回的，所以哪怕上一条已经肯定没进队列，这一次也不重发（`docs/design.md` 把这一点列在已知的不足里）。设冷却的本意是：冷却期里上一条一般还在等确认或者已经进了队列，队列积压时同一个人每点一次就多一条持久消息。

第 4 秒重发，款式和时间都取自首次受理记录。款式上这一次本来就是 A（选别的款式，脚本在重发之前就回 409 了）。关键在时间：上一条如果其实已经在队列里，落库的是先到的那条，它带的是第 0 秒；重发要是带第 4 秒，200 的回显和「我的登记」就会和库里对不上。

| 编号 | 得分点 | 算对的标准 | 出处 |
|---|---|---|---|
| Q5-1 | 第 0 秒 202 | 202 | 同 Q4-1 |
| Q5-2 | 第 1 秒 202，不重发 | 202，并说出这次不重发 | `register.lua` 第 71 行（新登记时 `SET ... PX` 开始冷却）、第 92–95 行（冷却期内 `permit = 0`）；`RegistrationService.java` `onAlreadyMarked`：`!accepted.publishPermit()` → `PROCESSING`；`RegistrationResendIntegrationTest.retriesWithinTheCooldown_get202WithoutPublishing_afterTheCooldownOneResend` |
| Q5-3 | 第 4 秒 200，款式 A | 200，款式 A | `RegistrationService.java` `onAlreadyMarked` → `publishAndAwait(..., true)`；`RegistrationResendIntegrationTest.changingSkuAfterA202_is409_resubmittingTheFirstSkuLandsWithTheFirstAcceptedTime` |
| Q5-4 | 第 5 秒 409 点名 A | 409，并说出点名款式 A | `register.lua` 第 86–88 行返回 −4；`RegistrationService.java` `skuLocked(accepted.firstSkuId())`；同上测试，以及 `RegistrationResendIntegrationTest.changingSkuWhileTheFirstIsStillQueued_is409_andTheListKeepsTheFirstSkuAndTime`（409 的说明里点名首次的款式） |
| Q5-5 | 最终行 | 款式 A、受理时间第 0 秒；只答对款式不给分 | `RegistrationService.java` `publishAndAwait`：`firstSkuId`、`firstAcceptedAtMs`；`RegistrationBatchListener.java`：`acceptedAt` 取消息里的 `acceptedAtMs`；`RegistrationResendIntegrationTest.changingSkuAfterA202_is409_resubmittingTheFirstSkuLandsWithTheFirstAcceptedTime`（断言库里是首次的款式和受理时间） |
| Q5-6 | 冷却的理由 | 说出冷却从新登记开始、和确认超时一样长、冷却期内不重发。理由答「冷却 key 还没过期、拿不到许可」「系统只看时间，不知道上一条已经失败」或「冷却期内上一条可能还在等确认或已在队列里，多发只加重积压」，任一种都给分 | `register.lua` 第 71、93 行；`RegistrationService.java` 类注释「为什么重发要冷却」；`docs/design.md` 第 290–291 行；提交 `7d572ad`；`RegistrationResendIntegrationTest.burstFromOneUserWhileTheQueueIsBacklogged_publishesAtMostOneMessagePerCooldown` |
| Q5-7 | 重发内容取自首次受理记录及理由 | 说出款式和时间取自首次受理记录，并说出理由：回显（或「我的登记」）要和先到、先落库的那条一致。说「这次的款式本来就和首次一样，关键是受理时间要和先到的那条一致」也算对 | `register.lua` 第 66–68 行注释；`RegistrationService.java` 第 47–49 行（「为什么重发要用首次受理的款式和时间」）；`docs/design.md` 第 142 行；提交 `a66de1f` |

常见错答：第 1 秒说 200 已登记，因为去重位在（M21）；第 1 秒说会重发（M24）；第 5 秒说 200 改成 B（M23）；最终行的受理时间写第 4 秒。

---

## Q6（G3，6 分）

**参考答案。** 「没等到确认」不等于「没进队列」：确认超时、确认迟到时，消息可能已经在队列里，照样会落库。按同事的做法，一个会出错的序列是：U 选 A，3 秒没等到确认（消息其实进了队列）；系统删掉他的去重位和首次受理记录，告诉他失败；U 改选 B 再提交，脚本当成新登记，确认之后回 200，款式 B；A 先落库，B 被唯一索引挡下，库里是 A，U 被告知 B。U 要是同款 A 再提交，回显的是这一次的新受理时间，库里却是第一条的旧时间。U 要是被告知失败以后没再提交，他其实在名单里，却以为自己没登记上。

项目的做法是不撤：去重位和首次受理记录一直留着，换款式一律 409；同款再提交先查库，有行回已登记，没行、过了冷却就按首次受理的款式和时间重发，确认了回 200。

broker 断开、消息确实没进队列的那种情况：U 要在截止前、首次受理后的冷却（3 秒）过去以后、broker 恢复以后，用原来的款式 A 再提交。这一次查库没行、拿到冷却许可，按首次受理的款式和时间重发，确认了才回 200。冷却期内再点还是 202、不发消息；换款式一律 409；截止前最后一个冷却期里才拿到 202 的人来不及补。他要是一直不再提交，就不在名单里：去重位一直占着，截止以后脚本一律拒收，补不了，这种人会让 `BITCOUNT` 比库里的行数多。他拿到的是 202，系统没有告诉过他成功，「我的登记」会提示他截止前按原款式重新提交。

| 编号 | 得分点 | 算对的标准 | 出处 |
|---|---|---|---|
| Q6-1 | 没确认不等于没进队列 | 说出超时或确认迟到时消息可能已经在队列里 | `RegistrationIntegrationTest.confirmTimeout_returns202_andTheMessageMayStillLand` |
| Q6-2 | 具体的出错序列和结果 | 给出一个序列，并说出最后用户看到的和库里的对不上（款式不一致、受理时间不一致，或者被告知失败却在名单里） | 推理同 Q2-1、Q2-2；`RegistrationMapper.java` 第 34 行；`register.lua` 第 64–72 行（新登记时把首次受理记成这一次的时间） |
| Q6-3 | 项目不撤位、同款重发 | 说出去重位留着，库里没行、过了冷却按首次受理的内容重发 | `RegistrationService.java` `onAlreadyMarked`；`RegistrationIntegrationTest.brokerDisconnected_returns202_thenRetryAfterRecoverySucceeds` |
| Q6-4 | 换款式一律 409 | 说出去重位在时换款式回 409 | `register.lua` 第 86–88 行 |
| Q6-5 | 要做什么才能进名单 | 说出要在截止前用原款式再提交，并说出冷却过后（或 broker 恢复以后）才会重发；只说「再提交一次」不给分 | `docs/design.md` 第 214 行（「去重位已经在 → 查库 → 没行 → 冷却已过 → 重发」，截止之后不能再补）、第 291–292 行；`RegistrationIntegrationTest.brokerDisconnected_returns202_thenRetryAfterRecoverySucceeds`（先等恢复、等过冷却再重试） |
| Q6-6 | 一直不再提交的后果 | 说出他不在名单里，并且截止以后也补不了（脚本拒收）；去重位还占着可以不说 | `register.lua` 第 40–43 行（截止后一律拒收）；`docs/design.md` 第 309 行；`DrawReadinessRules.java` 类注释（确认失败的人也占着位） |

常见错答：赞成撤位（M22）；说没确认就是失败，让用户从头来（M20）；说他再点一次马上就能进名单，不提冷却和截止。

---

## Q7（G4，8 分）

**参考答案。** Y 拿到 409「登记已截止」：截止时间本身不含，Redis 时间等于截止时间就算已截止。Z 也拿到 409「登记已截止」：脚本先判窗口再判去重，截止以后谁都拒收，已经登记过的人也不例外（他仍在名单里，只是这次请求被拒）。

X 和 W 都算截止前的登记，都进名单。看的是登记脚本受理那一刻 Redis 的时间，也就是库里的 `accepted_at`；确认什么时候回来、什么时候落库（`created_at`）都不算数。W 拿到的是 202，但他的消息在队列里，会落库，「我的登记」之后会变成已登记。

开抽前检查最早在 T + 15 秒通过，五条都要满足：按 Redis 时钟过了截止时间；截止后过了静置期（15 秒）；主队列和死信队列的 ready、unacked 都是 0；Stream 的 pending、未投递、死信都是 0；上面这些都查得到，查不到就当没排空。静置期 15 秒 = 确认超时 3 秒 + 管理 API 队列统计的延迟 + 余量：截止前一刻受理的登记，应用这边最多等到截止后 3 秒，过了这个时刻还没写出去的消息就不发了（已经写进 socket 缓冲区的帧除外，它们可能更晚才进队列，是已知的不足）；管理 API 报的队列深度又要再过几秒才刷新，compose 里的配置（`collect_statistics_interval = 1000`）实测最长约 5.3 秒，RabbitMQ 默认配置实测最长约 9.3 秒。

| 编号 | 得分点 | 算对的标准 | 出处 |
|---|---|---|---|
| Q7-1 | Y 回 409 已截止 | 409，并说出等于截止时间也算截止 | `register.lua` 第 17 行注释、第 41 行 `if now >= tonumber(window[2])`（`window[2]` 是第 33 行 `HMGET` 取出的 `closesAtMs`）；`RegistrationService.java` 第 125 行 `REGISTRATION_CLOSED` |
| Q7-2 | Z 回 409 已截止 | 409，并说出先判窗口再判去重、已登记的人截止后也被拒 | `register.lua` 第 40–43 行；`RegistrationIntegrationTest.afterDeadline_registrationIsRejected_evenForSomeoneAlreadyRegistered` |
| Q7-3 | X、W 都进名单 | 两个都答对 | `docs/design.md` 第 25 行（「判断是不是截止前登记的，只看 accepted_at」）；`RegistrationIntegrationTest.confirmTimeout_returns202_andTheMessageMayStillLand` |
| Q7-4 | 判断看哪个时间 | 说出看 Redis 受理时的时间（`accepted_at`），不看确认时间和落库时间。写「看 Lua 受理那一刻 Redis 的时钟」、没点名 `accepted_at` 也算对；照 `schema.sql` 的列注释说「服务端时钟」的不给分 | `register.lua` 第 29–30 行（`TIME`）、第 68 行（记下受理时间）；`RegistrationMessage.java`（`acceptedAtMs` 是 Redis 受理时的时间，落库成 `accepted_at`）；`docs/design.md` 第 25 行 |
| Q7-5 | 最早 T + 15 秒 | 写出 T + 15 秒 | `application.yml` `settle-after-close: 15s`；`DrawReadinessRules.java` `evaluate`：`settled = redisNowMs >= closesAtMs + settleMs` |
| Q7-6 | 队列排空，包括死信 | 说出主队列和死信队列都要 ready、unacked 为 0；漏了死信不给分 | `DrawReadinessRules.java` 类注释第 3 条、`checkQueue` |
| Q7-7 | 查不到算没就绪 | 说出队列深度查不到时不能判 ready | `DrawReadinessRules.java` 类注释第 5 条、`checkQueue` 里 `!q.known()` |
| Q7-8 | 静置期怎么定 | 说出由确认超时（3 秒）加管理 API 统计延迟加余量组成；统计延迟写约 5 秒或最长约 9 秒都给分 | `docs/design.md` 第 232–239 行（默认配置 4.23–9.27 秒，`collect_statistics_interval = 1000` 时 4.14–5.33 秒；「默认静置期 15 秒 = 确认超时 3 秒 + 统计延迟最长约 5.3 秒 + 余量」）；`application.yml` 第 83 行注释；`docs/design.md` 第 221 行 |

常见错答：Z 拿到 200 已登记（先判去重）；各实例用本机时钟判截止（M30）；W 不算，因为落库在截止以后（M31）；截止一到就能开抽（M32）。

---

## Q8（G4，6 分）

**参考答案。** 不能开抽：死信队列里还有 1 条。死信队列是所有发售共用的，里面可能是这场或别的发售落不了库的坏行（数据类错误），也可能是格式不对的消息，或者消费端出了意外错误被整批送进来的。不管是哪场的，都要人处理完才能开抽。如果是这场的登记，broker 确认过，那个用户可能已经拿到 200。

不用等 `BITCOUNT` 和行数对上，它不参与判断；也等不来：截止以后脚本一律拒收，这几个人不会再走到重发。去重位是在确认之前写的、不撤，多出来的是去重位在、截止前却没有一条消息进队列落库的人：拿了 202 以后没再提交、只在冷却期内再提交、换了款式吃 409、或者 202 拿得太晚来不及补。死信里那 1 条也可能是其中之一。该做的是核对这几个人是不是都拿过 202。

主队列空了能说明问题，靠的是三件事：确认的前提是消息进了队列（被退回的不算确认）；消费者写库提交以后才 ack，消息落了库（或者被唯一索引判成重复）才离开队列；能定位到个别坏行的数据类错误才把那几行送进死信，所以死信也要求是空的。库整体写不进去时，消费者退避重试、不 ack、不进死信，已经投递的那一批是 unacked，没投递的还是 ready，主队列一直不空。

| 编号 | 得分点 | 算对的标准 | 出处 |
|---|---|---|---|
| Q8-1 | 不能开抽，因为死信有 1 条 | 答「不能」并指出死信 | `DrawReadinessRules.java` `checkQueue("死信队列", ...)`；`RegistrationIntegrationTest.badMessages_goToDeadLetterQueue_andBlockTheDraw` |
| Q8-2 | 死信不空要人处理 | 说出死信不空就不能开抽、要人工处理；说出死信可能是确认过、却落不了库的登记更好，但不要求说清一定是这场的数据坏行 | `DrawReadinessRules.java` 类注释（「死信不空说明有登记没落库，要人处理」「队列和 Stream 是所有发售共用的」）；`RegistrationBatchListener.java` 第 62–66 行（格式不对）、第 82–83 行（坏行）、第 104–110 行（意外错误整批）；`docs/design.md` 第 298 行 |
| Q8-3 | `BITCOUNT` 不参与判断 | 说出不用等它和行数对上，或者说出等也等不来（截止后拒收、不会再重发） | `DrawReadinessRules.java` 类注释「Redis BITCOUNT 不参与判断」；`register.lua` 第 40–43 行；`docs/design.md` 第 214、309 行 |
| Q8-4 | 多出来的 3 个是谁 | 说出是去重位在、截止前没有消息进队列落库的人（拿了 202 没再提交、只在冷却期内再提交、换款式吃 409、来不及补，或者死信里那一条），说出其中任一种，并说出去重位写在确认之前、不撤 | 同上注释「确认失败的人也占着位」；`register.lua` 第 64 行；`docs/design.md` 第 292、309 行；`DrawReadinessService.java` 类注释（多出来的部分要核对是不是告诉过「处理中」的人） |
| Q8-5 | 消费者落库提交后才 ack | 说出这一点 | `RegistrationBatchListener.java` 第 91 行 `basicAck` 在 `writer.write` 之后；`DrawReadinessRules.java` 类注释第 3 条 |
| Q8-6 | 库挂了不进死信、留在队列里 | 说出非数据错误只重试、不 ack、不进死信 | `application.yml` `db-retry-backoff: 200ms`、`db-retry-max-backoff: 5s`；`RegistrationWriter.java` 类注释（库整体写不进去、整批都坏都不进死信）、第 113–115 行；`ConsumerDatabaseOutageIntegrationTest.readOnlyDatabase…`；提交 `b4c0074`（修复前 read_only 时 3 秒内 5 条进了死信） |

常见错答：`BITCOUNT` 等于行数就能开抽，或者要等它对上（M32）；死信就算处理过了（M07）；消费者拿到就 ack（M06）。

---

## Q9（G5，8 分）

**参考答案。**

1. 同步写库的确认点是 INSERT 提交，提交了才说成功，不会出现「告诉成功、库里却没有」，所以不选它不是因为它不可靠。（仓库只记了一个没测过的边角：洪峰时 INSERT 在连接池上排队，提交可能晚于开抽前检查。）不选它是因为写库的峰：每个请求都要在请求线程里同步做一次提交，写库压力跟着请求的峰走，连接池上排队，请求线程被拖住。走 MQ 以后，消费者按批写（最多 500 条一条多行 INSERT），把写库的峰摊平。这个项目没有压过同步写库的数，也没有测出过积压，答的时候不能报一个数。
2. AOF 管的是这个节点自己重启时从磁盘恢复。切主是把从节点提升成新主，新主上只有已经复制过去的数据，复制是异步的；旧主 AOF 里那段没复制出去的写（演练里约 1 秒），新主上没有。生产上旧主回来会被降成新主的从节点，重新同步时丢掉自己多出来的写（通用，这个项目的演练没做这一步）。演练时主从都开着 AOF，先断开复制链路、再 kill 旧主，照样丢了位，对照组照样有人提示成功却不在名单里。
3. 正式方案里「成功」的依据不在 Redis 上，Redis 丢的只是去重位和首次受理记录，重复消息由库里的唯一索引挡下，换款式回错 200 由核对模式挡住，用不着 `WAIT`。另外 `WAIT` 超时并不撤销主节点上已经做了的写，照样要有一个「没确认」的回答和重试，等于再造一套 202；它也只保证从节点收到，不保证切主时选中的就是这个从节点，也不保证落盘；每次登记还要多等一次复制往返。项目里没有实现 `WAIT`，也没有测过它。
4. 本地消息表要和业务写在同一个本地事务里，登记的受理状态在 Redis，请求路径上没有这样的事务；用它就得在请求路径上先写一次库，等于把洪峰又压回 MySQL，那还不如直接同步写登记行。这里「发不出去」已经有着落：没确认回 202，去重位不撤，用户再提交时按首次受理的内容重发。代价也要说：拿了 202、消息又确实没进队列的人，不再提交就不会被补上，本地消息表的补发任务能补，这是取舍。

| 编号 | 得分点 | 算对的标准 | 出处 |
|---|---|---|---|
| Q9-1 | 同步写库本身不丢 | 说出同步写库的确认点是提交，不会告诉成功却不在名单，不选它不是因为不可靠 | `SyncDbRegistrationService.java`（请求线程里 INSERT 提交后才回答）；`docs/design.md` 第 163 行；边角见第 313 行 |
| Q9-2 | 不选同步写库的理由 | 说出每个请求都要在请求线程里同步做一次提交，写库压力随请求峰走（连接池排队、请求被拖住），MQ 加批量多行 INSERT 是为了把它摊平；说「连接池被打满、请求排队」也给分；报了仓库里没有的同步写库数字不给分 | `RegistrationService.java` 类注释最后一段（「写库的洪峰交给消息队列削平」）；`RegistrationMapper.java` 多行 INSERT；`application.yml` `batch-size: 500`；`docs/design.md` 第 313 行（INSERT 从连接池拿连接，洪峰时可能排队）；`docs/benchmark.md` 第 67 行（`SYNC_DB` 还没有正式跑过） |
| Q9-3 | AOF 管不了切主 | 说出新主是从节点、只有复制过去的数据，复制异步，旧主的 AOF 用不上 | 通用；旁证 `docker-compose.yml` 主从都是 `--appendonly yes`（第 63–64、111–112 行）；`bench/REPORT.md` 第 282 行（旧主没有重新加回成为从节点） |
| Q9-4 | 用演练作证据 | 说出开着 AOF 的演练里照样丢了（不必写准数字）；说成「只 kill 主节点就丢了」不给分，演练是先断开复制链路再 kill | `redis-stream-drill-run1..3/summary.json`：`failover·lostOnFailover·bitsOnOldMasterNotOnNewMaster` 1619/2001/1933，`reconcile·toldSuccessButNotInDb` 20/113/23；`bench/REPORT.md` 第 131–135 行（只 kill 主节点时延迟里的复制数据照样送到）、第 146–151 行 |
| Q9-5 | 正式方案不靠 Redis 说成功 | 说出成功的依据是 broker 确认，Redis 丢位由唯一索引（挡重复）或核对模式（挡换款式回错 200）兜住，说出其中任一个就给分 | `RegistrationService.java` `publishAndAwait`、第 45 行（重复消息被唯一索引拦下）、第 55–59 行；`register.lua` 第 21–26 行注释 |
| Q9-6 | `WAIT` 的局限 | 说出下面任一条：`WAIT` 超时时写已经在主节点上做了，还是要处理「没确认」；`WAIT` 只保证从节点收到，不保证切主选中它、不保证落盘；每次登记多等一次复制往返 | 通用；旁证：`src/` 里没有 `WAIT` 调用，`bench/results/` 里没有 `WAIT` 的结果；演练复制延迟 `failover·replicationLagBeforeFailoverMs·p50` 约 1 秒 |
| Q9-7 | 本地消息表把峰压回库 | 说出它要在请求路径上先写一次库；或者说出本地消息表要和业务写在同一个本地事务里，登记请求路径上没有这样的事务 | 通用推理；对照 `RegistrationService.java` 类注释最后一段；`docs/database.md` 第 380–382 行（`fd_outbox` 和业务状态写在同一个本地事务里）；`docs/architecture.md` 第 74 行 |
| Q9-8 | 这里怎么处理发不出去，以及代价 | 说出 202 + 不撤位 + 再提交时重发，并说出拿了 202、消息又没进队列的人，不再提交就不会被补上 | `RegistrationService.java` `onAlreadyMarked`、`findMine` 的提示语；`docs/design.md` 第 304、309 行 |

常见错答：说同步写库会丢数据、异步才可靠（M35）；说同步写库一定扛不住，当成测过的事实（M35）；说开了 AOF 不会丢（M09）；说加 `WAIT` 就不会丢（M14）；说这个项目也该用本地消息表，没说代价（M08）。

---

## Q10（G5，6 分）

**参考答案。** 这两个范围来自同一台机器上、10 万人、并发 200 的四组对比。一组是单独的一次压测：`BROKER_CONFIRM` 1462 QPS、P99 489.5ms，对照组 1861 QPS、P99 366.1ms，吞吐低 21.4%，P99 多 123.4ms。另外三组是切主演练的主轮，两种模式穿插着各跑 3 次，吞吐低 12.6%、15.8%、15.8%，P99 多 42.3、47.0、50.6ms；演练主轮的条件和单次压测不一样，复制链路加了 1000ms 延迟，第 20 秒切了一次主；而且这几组都是 11-28 加核对模式之前的代码测的，现在的代码切主后新登记回 202，这一端不代表现在的代码。

写范围，是因为四组的条件不同、每种条件的样本又少，只能如实写观测到的上下界，不合成一个数；这台机器上单次的数也会飘：11-28 单次压测 `BROKER_CONFIRM` 是 1462 QPS，十几分钟后条件更重的演练主轮反而是 1569–1654；11-29 同一提交的 `src/main` 各自重新打包，前后隔约十分钟，跑出 1267 和 359 QPS（那天宿主机上还有别的负载）。QPS 只有一千多，是因为应用、压测客户端和所有中间件挤在同一台笔记本上（M1 Pro，容器虚拟机 4 vCPU、6GiB），宿主机 CPU 基本打满：上面八组是 94%–97%，11-29 那两次是 98%–99.5%。这些数只能拿来比两种模式，不能当成系统的容量。

| 编号 | 得分点 | 算对的标准 | 出处 |
|---|---|---|---|
| Q10-1 | 范围来自四组对比 | 说出是一次单独压测加三次演练主轮，都是 10 万人、并发 200 | `broker-confirm-c200`、`redis-stream-c200`、`broker-confirm-drill-run1..3`、`redis-stream-drill-run1..3` 的 `summary.json`：`users` 100000、`concurrency` 200 |
| Q10-2 | 单次压测的数 | 说出 21.4% 和 123.4ms 出自那一次单独压测 | `broker-confirm-c200/summary.json` `main·qps` 1462、`main·latencyMs·p99` 489.5；`redis-stream-c200/summary.json` 1861、366.1 |
| Q10-3 | 演练主轮的数 | 说出另一端（12.6%、42.3ms）出自演练主轮 | `broker-confirm-drill-run1..3/summary.json` `main·qps` 1654/1616/1569、`main·latencyMs·p99` 410.1/423.2/449.0；`redis-stream-drill-run1..3` 1893/1919/1863、367.8/376.2/398.4 |
| Q10-4 | 演练主轮的条件不同 | 说出复制链路加了延迟、中途切了一次主，或者说出演练是加核对模式之前的代码测的（任一项即可） | `broker-confirm-drill-run1..3/summary.json`、`redis-stream-drill-run1..3/summary.json`：`failover·failoverAtSecond` 20，`failover·replicationLagBeforeFailoverMs·p99` 约 1060ms；`bench/REPORT.md` 第 144 行（1000ms 延迟毒性）；`README.md` 第 231 行（除最后一行外都是加核对模式之前测的） |
| Q10-5 | 为什么写范围 | 说出单次的数会飘并举例，或者说出四组条件不同、样本少，所以写观测到的上下界 | `broker-confirm-c200/summary.json` `main·qps` 1462 对 `broker-confirm-drill-run1..3` 1654/1616/1569；`broker-confirm-ab-before-c200/summary.json` `main·qps` 1267、`broker-confirm-ab2-before-c200/summary.json` 359（两份 `build.txt` 的提交都是 `533487e`，jar 各自打包）；`bench/REPORT.md` 第 207、245 行 |
| Q10-6 | 为什么 QPS 低 | 说出所有东西挤在一台笔记本上、CPU 打满，数字只能比较不能当容量 | `bench/REPORT.md` 第 10–17 行、第 280 行；`README.md` 第 233 行；上面引到的各个 `summary.json` 的 `cpu·hostCpuLoadAvg` 在 0.937–0.995 之间 |

常见错答：把 1462 QPS 当系统容量（M36）；只报一个数（M36）；说并发 50 时只慢 3.6ms 所以代价很小，不提那也只压了一次（M36）。

---

## Q11（迁移，9 分，按原理推）

仓库里没有演唱会外壳的代码（`docs/requirements.md` 第 673 行写的是「计划中」，第 677 行写的是「没有写」）。下面每一点都是拿潮玩已经实现的机制推出来的，出处写的是被推的那个机制。改写稿里不能出现这个场景，否则这道题作废。

**参考答案。**

1. 一个原子操作里要判：登记窗口（用 Redis 的时钟）；登记人的证件和同行人的证件在这场演出里都还没出现过，不管它们之前是以登记人还是同行人的身份出现的。两个都判过了才写，任何一个已经被占，就在写之前返回，什么都不留。Lua 脚本出错不会回滚，所以不能照搬潮玩 `SETBIT` 那种「判和写是同一条命令」的做法：先占一个、再发现另一个不行，就留下半截状态；要先把两个都读出来判，都没占再写。Redis Cluster 下，脚本用到的 key 要用同一个 hash tag（比如场次 id），落在同一个 slot，不然报 `CROSSSLOT`。
2. 持久消息进了持久队列、拿到 broker 确认才告诉这一组成功；最好一组一条消息、两个人都在里面，拆成两条的话可能只落了一半。没等到确认回 202，两个证件的去重记录都留着，不撤。再提交时先查库，有这一组就回已登记；没有、冷却也过了，按首次受理记录（连同行人一起记下的）重发并等确认；冷却期内直接 202；换了同行人按第 4 问处理。
3. 丢了 P 的证件记录，P 的证件就可能被另一组（作为同行人或登记人）再登记一次，同一个证件出现在两组里，违反一证一次；库里只靠登记人的唯一索引挡不住，要让每个证件在这场演出里在库里也唯一。加了这个约束以后，后来那一组写库时撞上约束会被悄悄吞掉，所以还要靠核对模式只回 202，才不会变成告诉成功却不在名单。对账按组数：拿到 200 的一组，名单里要有这一组；名单里有、成员却和告诉他们的不一样，像潮玩的「告诉的款式和库里不一样」那样另记一项。按人数逐个核对也行，但要核对每个被告诉成功的人在不在告诉他的那一组里。
4. 回 409，不能换。同行人和潮玩的款式一样，是首次受理时就定下的：换了同行人如果回成功，落库的可能是排在队列前面的旧组，告诉用户的却是新同行人；新同行人的证件也会被这一次占掉。要换，只能走单独的改约流程。

| 编号 | 得分点 | 算对的标准 | 出处（被推的机制） |
|---|---|---|---|
| Q11-1 | 原子地判两个证件 | 说出在一个操作里判两个证件都没出现过，且不分登记人、同行人 | `docs/requirements.md` 第 673、681 行；`register.lua` 第 63–64 行（判和写在一个原子操作里；两个证件不能照搬单个 key 的 `SETBIT`，要先都读出来判，都没占再写） |
| Q11-2 | 先判完再写，拒绝时不留状态 | 说出任何一个被占就在写之前返回；或者说出 Lua 不回滚、不能先写一个 | `register.lua` 第 34–43 行（窗口类拒绝在任何写之前 `return`）；第 64 行 `SETBIT` 一条命令同时判和写；第 86–88 行的 −4 在 `SETBIT` 之后才返回，但那一位本来就是 1，第 81 行 `HSETNX` 只补缺失的记录，所以不留半截状态 |
| Q11-3 | Cluster 下同一个 hash tag | 说出 key 要落在同一个 slot / 用同一个 hash tag | `register.lua` 第 9 行注释；`RegistrationKeys.java`；提交 `8f64b09`（`CROSSSLOT`） |
| Q11-4 | 确认后才说成功 | 说出持久消息进持久队列、拿到 broker 确认之后才说这一组成功；说出一组一条消息更好，不要求 | `RegistrationService.java` `publishAndAwait`；`docs/requirements.md` 第 681 行（「脚本和消息格式都和潮玩不一样」） |
| Q11-5 | 没确认回 202、不撤 | 202，并说出两个证件的记录都不撤 | `BrokerConfirmPublisher.java` `publish`；`RegistrationService.java` `onAlreadyMarked` |
| Q11-6 | 再提交按首次受理记录重发 | 说出重发用首次受理时记下的这一组（含同行人），不用这次请求的 | `register.lua` 第 66–68 行；`RegistrationService.java` 第 179–189 行（先查库，冷却期内 202，拿到许可才重发）；提交 `a66de1f` |
| Q11-7 | 丢记录会让一个证件进两组，库里要每个证件唯一 | 说出同一个证件可能出现在两组里，并说出库里要对每个证件加唯一约束（不能只靠登记人） | 推自 `schema.sql` 第 98 行 `uk_registration_drop_user (drop_id, user_id)`（`RegistrationMapper.java` 第 34 行靠它吞重复）；第 29 行 `uk_user_real_name_hash` 说明登记人的证件已经由用户表管住；`broker-confirm-drill-run1..3` `failover·lostOnFailover·bitsOnOldMasterNotOnNewMaster`（切主确实会丢去重记录） |
| Q11-8 | 按组对账 | 说出按组数「提示成功却不在名单」；成员不一致算进去或者另记一项都给分；按人数逐个核对、并核对是否在告诉他的那一组里，也给分 | 推自 `bench/results/*-drill-skuswitch-*/summary.json`：`reconcile·toldSuccessButNotInDb` 和 `reconcile·toldSkuDiffersFromDb` 分开数；`bench/REPORT.md` 第 230 行 |
| Q11-9 | 换同行人回 409 及理由 | 409，并说出理由和换款式一样（落库的可能是旧组） | `register.lua` 第 86–88 行；`RegistrationService.java` 第 47–49 行（「为什么重发要用首次受理的款式和时间」） |

常见错答：先写登记人的、再判同行人的（M15）；只防登记人重复（M17）；换同行人回 200（M23）；按人数对账、不核对是否同组。
