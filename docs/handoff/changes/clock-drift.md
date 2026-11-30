# 事项 77 · 正式压测前的时钟偏差

**偏差出在 macOS 宿主机与 Colima VM 之间。** VM 内有两个校时者。Lima 越过约 100 ms 才直接拨钟，期间 VM 仍按公网 NTP 渐调。实际观测到拨钟后再次越过 FairDrop 的 50 ms 门槛。建议在协调好的维护窗口让 VM 就近跟随宿主机，验证稳定后再开正式压测。

## 分层测量

2026-11-30 20:57:24–21:12:19（UTC+8），每 5 秒一组，共 180 组。保留已有负载，只读取 FairDrop 的 MySQL 容器。每条通道先预热长连接，再取 5 次中往返最短的一次。偏差均为远端时间减本地收发中点，正数表示远端快。

| 测量端 → 取时处 | 偏差最小～最大（ms） | 往返 P50 / P95（ms） |
|---|---:|---:|
| 宿主机 → VM 墙钟（SSH） | +10.10 ～ +99.44 | 0.58 / 1.44 |
| 宿主机 → MySQL（hostcheck 同口径） | +9.23 ～ +98.71 | 0.83 / 1.86 |
| VM → 容器墙钟（date） | +0.21 ～ +1.37 | 1.19 / 1.99 |
| VM → MySQL（NOW(6)） | -0.13 ～ +0.09 | 0.33 / 0.57 |

hostcheck 预热一条 MySQL 会话，对 `NOW(3)` 连查五次，用最短往返的墙钟中点判定。在一次查询内两端不跳钟时，中点误差至多为半个 RTT，另留 1 ms 给 SQL 精度。本轮 176/180 组超限，扣除各自的误差上界后仍有 176 组超限。换用 `NOW(6)`，并从宿主机经常驻 SSH 直接读 VM 墙钟，在 SQL 取时前后各读一次 VM 并按时间插值，两条路径的绝对差 P95 为 0.11 ms。Linux 时间命名空间共享墙钟。[hostcheck 实现](../../../bench/hostcheck.py#L68-L100) · [Linux 时间命名空间](https://man7.org/linux/man-pages/man7/time_namespaces.7.html)

宿主机用每 5 秒 CPU 计数差计算空闲率。按 <25%、25% 至 <71%、≥71% 分组，超限数/总数依次为 **13/13、152/156、11/11**，绝对偏差中位数分别为 65.0、69.9、62.3 ms。CPU 较空时仍会超限。各组是同一时间序列中的自然负载，不能据此把偏差大小归因于 CPU，也未验证整机独占。

## 两个校时者

- **Lima 2.1.4** 每 10 秒发送宿主机时间，guestagent 用收到时的 VM 时间与之比较，绝对差超过 100 ms 就直接设置 VM 墙钟，RPC 单程延迟也计入差值。当天 20:00–20:54 已有 170 条实际拨钟日志（+100.5～+135.7 ms）。21:00:47 日志记下 +100.953 ms。在覆盖这一秒的采样间隔，独立探针测到 VM 墙钟相对单调钟倒退 100.981 ms。MySQL 从 21:00:44 的 +98.7 ms 降到 21:00:49 的 +9.2 ms，到 21:01:09 又升至 +53.0 ms。[宿主机采样周期](https://github.com/lima-vm/lima/blob/v2.1.4/pkg/hostagent/timesync.go) · [VM 阈值和设置时间](https://github.com/lima-vm/lima/blob/v2.1.4/pkg/guestagent/api/server/server.go)
- **systemd-timesyncd 255.4** 处于已同步状态，使用回退源 `ntp.ubuntu.com`（stratum 2），chronyd 未运行。宿主机的 `timed` 已运行，配置的公共时间源与 VM 不同。截至采样末，最近成功校时为 21:08:48.719，由同步标记 mtime 与已接受的 NTP 包交叉确认。该包报告源减 VM 为 -64.37 ms、往返 213.85 ms、抖动 33.74 ms，轮询间隔 256 秒，频率修正 +98.0 ppm。该版本对绝对偏差小于 400 ms 的样本渐调，较大的才步进。

独立的 1 Hz 观测持续约 12 分钟，VM 单调钟相对原始计数器累计变化 +94.3 ms，同期宿主机墙钟相对自身原始计数器变化 +6.2 ms。VM 墙钟相对单调钟有 1 次超过 5 ms 的跳变。可分辨渐调和拨钟。单程网络不对称与真实 UTC 误差各占多少，这些数据无法区分。[timesyncd 校时实现](https://github.com/systemd/systemd/blob/v255/src/timesync/timesyncd-manager.c) · [成功同步时间标记](https://www.freedesktop.org/software/systemd/man/255/systemd-timesyncd.service.html)

## 维护窗口可选方案

| 做法 | 影响与恢复 |
|---|---|
| **优先试宿主机供时。** 让宿主机继续由现有服务校时，仅通过回环向 VM 提供宿主机墙钟的 NTP 应答。先在 VM 验证往返、源和偏差，再把现有 timesyncd 的 `NTP=` 指向此源。 | 本次从 VM 向 Lima 的宿主机别名查询 UDP 123 超时，需先安排只供本机访问的时间服务。修改 VM 上游影响所有容器。撤掉新增配置、恢复原上游、移除宿主机监听即可回到原配置。 |
| 若需要过滤抖动或跟踪频差，在 VM 用 chrony 接同一宿主机源，或先试双方都可达、低延迟的同一外部源。 | VM 仅启用一个 NTP 客户端，用 `chronyc tracking` 和 `chronyc sources -v` 验证。保留 Lima 并观察是否再次拨钟。先记录原服务状态及配置，回退时恢复原服务与上游。换源或换服务都要重新实测。已经发生的墙钟跳变无法撤销。[chrony 时间源配置](https://chrony-project.org/doc/4.5/chrony.conf.html#server) |
| 改进 hostcheck 的测量。用单调钟计 RTT、SQL 改为 NOW(6)，记录五次原值和误差边界。区间跨越 50 ms 时重新取样，仍无法确认合格就停止。 | 只影响脚手架判定和输出，回退脚本即可。真实越线仍退出 3，提高取时精度不能校正 VM。 |

**窗口验收建议。** 维护前备份时间源和服务状态，与共享 VM 的项目约好窗口并持 compose 锁。先让时间收敛，再在正式空闲条件和一次代表性负载下复查。建议连续观测至少 15 分钟并覆盖三次成功 NTP 更新，每 5 秒取一组。每组的绝对偏差加测量误差均不超过 50 ms，且期间没有拨钟，才开跑。正式窗口沿用原有逐块检查与退出码 3。一次校准或重启后的单点合格不能证明稳定。

只读复查入口为 `bench/hostcheck.sh --clock`、`colima ssh -- timedatectl timesync-status`、`colima ssh -- stat /run/systemd/timesync/synchronized` 和 `colima ssh -- journalctl -u lima-guestagent --since '15 min ago' --grep=SyncTime`。
