# 第 01 章「这门课怎么学」的数字出处和挪出来的材料

这份是写作用的过程材料，读者不看。章在 [../../chapters/01-how-to-learn.md](../../chapters/01-how-to-learn.md)。

这一章没有自己跑的数，用到的数都是第 12 章已经核对过出处的，这里只记从哪来。

## 数字出处

| 数字 | 章里哪一节 | 出处 |
|---|---|---|
| Apple M1 Pro（10 核、16GB），Colima 虚拟机 4 vCPU、6GiB，应用和压测客户端在宿主机上 | 五、简历上的数字从哪来 | `bench/REPORT.md` 第 1 节 |
| 切主演练条件：10 万人、并发 200、复制链路 1000ms、第 20 秒切主、3 次 | 同上 | 见 [12-registration.md](12-registration.md)「演练条件」那一行 |
| 对照组 3 次分别 20、113、23 人提示成功却不在名单里 | 同上 | 见 [12-registration.md](12-registration.md) 第一行 |
| 同一份代码前后隔 10 分钟左右 1267 和 359 QPS（predict 的答案） | 五、predict | `broker-confirm-ab-before-c200`（02:37 开始）和 `broker-confirm-ab2-before-c200`（02:47 开始）的 `main.qps`；条件是 10 万人、并发 200、BROKER_CONFIRM、不切主。同一份代码、jar 分别打，见 [12-registration.md](12-registration.md) |
| predict 的干扰项 1028 | 五、predict | `broker-confirm-ab-after-c200`（02:40 开始）的 `main.qps`，修复后的代码，和 1267 是同一对 A/B |
| 「不下 20 份写点评的简历」 | 2.2 为什么不直接做黑马点评 | 作者在 `legacy/00-overview.md` 第一节写的，没有别的出处 |

## 和底稿不一样的地方

- 底稿第一节「先说结论」「换场景，不是换名字」这类说法按 style.md 改掉了，意思保留在 2.2。
- 底稿第四节「我拿潮玩和演唱会两份简历逐条对比过」那张对比表没有搬，简历的写法归第 24 章。
- 底稿里的旧章号（第 3、4、5 章等）都换成了新章号或章名。
- 「和原版点评的关系」那张表照 `docs/design.md`「和黑马点评的差异」重写，删掉了「上传接口可以路径穿越」那一行（参考项目没有上传接口，章里讲不出东西）。
