# FairDrop 限量发售系统

老周报了 42 码，店里只有两双，他抽到第三名，得等前面有人放弃才能买。到了付款截止时间，排第一的阿宁还没付钱，系统给老周开了订单。几秒钟后，阿宁的付款通知也到了。店里该把这双鞋留给谁？

这门课从一家球鞋店的抽签发售讲起，沿着登记、抽签、付款和取货的过程，介绍一个 Java 后端系统怎么处理这些问题。

[导读 · 球鞋店的抽签发售](site/overview.md) · [下载离线版](preview/index.html?raw=1)

离线版包含全书插图和交互演示，下载后用浏览器打开即可阅读。

## 业务和设计

- [01 FairDrop 项目介绍](chapters/01-how-to-learn.md)
- [02 登记请求的处理过程](chapters/02-setup.md)
- [03 限量发售的业务规则](chapters/03-requirements.md)
- [04 一场发售在数据库里怎么存](chapters/04-schema.md)
- [05 登记服务的架构](chapters/05-architecture.md)

## 第一版登记

- [06 门店管理接口](chapters/06-store-crud.md)
- [07 发售草稿的修改和发布](chapters/07-drop-admin.md)
- [08 短信验证码和登录状态](chapters/08-login.md)
- [09 实名登记和报名资格](chapters/09-real-name.md)
- [10 直接写入 MySQL 的登记接口](chapters/10-first-registration.md)

## 并发与公平

- [11 登记压测里的吞吐量和延迟](chapters/11-load-testing.md)
- [12 登记高峰和截止后的名单核对](chapters/12-registration.md)
- [13 抽签算法和结果复算](chapters/13-draw.md)
- [14 中签订单的付款和递补](chapters/14-payment.md)
- [15 补货抢购和库存预留](chapters/15-fcfs.md)
- [16 提货码和门店核销](chapters/16-pickup.md)

## AI 应用

- [17 大模型调用网关和费用控制](chapters/17-ai-gateway.md)
- [18 发售公告和后台配置的核对](chapters/18-ai-rule-check.md)
- [19 代抽帖审核和抽签名单复核](chapters/19-ai-moderation.md)
- [20 智能客服查单和办理放弃中签](chapters/20-ai-fan-agent.md)

## 上线与求职

- [21 单机部署和数据恢复](chapters/21-go-live.md)
- [22 简历里的 FairDrop 项目](chapters/22-resume.md)
- [23 面试时怎么介绍这个项目](chapters/23-pitch.md)
- [24 FairDrop 面试追问](chapters/24-interview-questions.md)
