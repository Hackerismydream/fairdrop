# 安全问题

FairDrop 是教学用的项目，没有对外提供的线上服务。代码里的登录、实名、登记这些逻辑如果有安全问题，读者照着写也会带着同样的问题，所以仍然请你报告。

## 怎么报告

请不要开公开的 issue。在 GitHub 上用 Security Advisory 私下报告：打开仓库的 **Security** 页，点 **Report a vulnerability**，写清楚：

- 问题在哪个接口或哪段代码；
- 复现步骤，用到的请求和响应（去掉 token 等敏感信息）；
- 你认为的影响。

收到后会在这个私下的报告里回复。确认是问题的，修好以后在 [CHANGELOG.md](CHANGELOG.md) 里写明，报告人愿意的话一起致谢。

## 范围

只维护 main 分支，修好以后随下一个版本发布，不给旧版本打补丁。

下面这些是有意的演示设定，写在了文档里，不算漏洞：

- dev profile 的验证码直接放在登录接口的响应里，页面上也会显示（[docs/design.md](docs/design.md)）；
- 实名只检查证件号的格式和校验位，没有接实名核验服务；
- `.env.example` 和 dev profile 里的密码、密钥都是演示用的值（`change-me`、`fairdrop` 这类），部署时要换掉。
