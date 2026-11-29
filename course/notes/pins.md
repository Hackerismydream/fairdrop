# 代码基线

章里不写提交号、不写行号，代码对应的是哪个版本，记在这里。章里的代码片段从这里记的提交上摘。

## 写这批规划时读的 main

`e3b2fdab217a6836ec653aa1ed7b7435232c1c7d`（`e3b2fda`，「文档：改写提交作者后，同步引用的提交号」）

写规划的过程中，main 又进了两个提交，第 06、07 章的代码就在里面：

| 提交 | 内容 |
|---|---|
| `67d25899fbf15430e99f772f267d0bd60dae5b53` | 门店管理接口：新建、修改、按 id 查、分页模糊查、停用和启用 |
| `06e5b455795e44febb1c6e27e911f1e79eff4306` | 发售管理接口：草稿新建和修改、发布、取消、分页列表、详情 |

plan.md 里「对应的代码」一项说的「已有」「部分」「没有」：第 06、07 章按 `06e5b45` 看，其余各章按 `e3b2fda` 看（这两个提交只动了门店、发售、`common/` 和 `schema.sql`）。`docs/` 下的产品文档当时还在工作区里、没有提交，不算在基线里。

旧稿最后一次改动的提交：

| 旧稿 | 提交 |
|---|---|
| `course/03-registration.md` | `e3b2fda` |
| `course/notes/legacy/00-overview.md`（原 `course/00-overview.md`） | `dac16d0` |

## 每章的基线

一章写完记一行；之后改这一章的代码段，也更新这一行。

| 章 | 依据的提交（完整 40 位） | 这一章摘了哪些文件 | 写完或更新的日期 |
|---|---|---|---|
| 01 | `90ea519329eb7846d56704c82019c0ac30f48973` | 没有摘代码；正文引用了 `docs/requirements.md` 第 6 节、`docs/architecture.md` 第 5 节、`docs/design.md`「和黑马点评的差异」 | 2026-11-29 |
| 02 | `4966751599218f944724f0c4546c13aaea410548`（摘的文件从 `a2af30b128ce292ad1d72306fc4d01065309dbe9` 起没有改过） | `pom.xml`、`src/main/resources/application.yml`、`src/main/resources/application-dev.yml`、`src/main/java/com/fairdrop/FairdropApplication.java`；正文讲了但没摘代码：`docker-compose.yml`、`src/main/java/com/fairdrop/dev/DevDataInitializer.java` | 2026-11-29 |
| 03 | `4c1275fd8ecadc27007c6d43f6f1b3a1403af411` | 没有摘代码；正文引用了 `docs/requirements.md` 第 1、2、3、4.5、5、7 节，「跑起来验证」调的是参考项目的登记、我的登记、开抽前检查和发布接口 | 2026-11-29 |
| 04 | `0f63a90b66c5ee64a9f96ddc8d5cedc9df0e013a`（摘的文件从 `70f8464e86974e5311e46babc6d410ee55bcb847` 起没有改过） | `src/main/resources/db/schema.sql`（整个文件，分五段摘）、`docker-compose.yml`（`mysql` 服务那一段）；正文讲了但没摘代码：`docker/mysql/init/00-databases.sql`、`src/main/java/com/fairdrop/dev/DevDataInitializer.java` | 2026-11-29 |
| 05 | `9d968a26f85737a56ba83488592ad7214ce621eb`（摘的文件从 `a2af30b128ce292ad1d72306fc4d01065309dbe9` 起没有改过） | `src/main/resources/application.yml`（`fairdrop:` 下的 `skin`、`zone`、`auth`、`real-name`）、`src/main/java/com/fairdrop/config/FairdropProperties.java`、`src/main/java/com/fairdrop/config/ClockConfig.java`、`src/main/java/com/fairdrop/FairdropApplication.java`、`src/main/java/com/fairdrop/skin/EligibilityPolicy.java`、`src/main/java/com/fairdrop/skin/Registrant.java`、`src/main/java/com/fairdrop/skin/EligibilityResult.java`、`src/main/java/com/fairdrop/skin/QuotaBucketing.java`、`src/main/java/com/fairdrop/skin/FulfillmentMethod.java`、`src/main/java/com/fairdrop/skin/SkinRegistry.java`、`src/main/java/com/fairdrop/skin/trendytoy/TrendyToySkin.java`、`src/main/java/com/fairdrop/skin/trendytoy/TrendyToyEligibilityPolicy.java`；正文讲了但没摘代码：`src/main/java/com/fairdrop/skin/trendytoy/TrendyToyQuotaBucketing.java`、`TrendyToyFulfillmentMethod.java`，`src/test/java/com/fairdrop/skin/SkinRegistryTest.java` | 2026-11-29 |
| 06 | `9973d553abdf071a5cc1cebc6788731b9f2e93ca`（摘的文件从 `67d25899fbf15430e99f772f267d0bd60dae5b53` 起没有改过） | `src/main/resources/db/schema.sql`、`src/main/java/com/fairdrop/store/Store.java`、`src/main/java/com/fairdrop/store/StoreMapper.java`、`src/main/java/com/fairdrop/store/StoreForm.java`、`src/main/java/com/fairdrop/store/StoreView.java`、`src/main/java/com/fairdrop/store/StoreService.java`、`src/main/java/com/fairdrop/store/AdminStoreController.java`、`src/main/java/com/fairdrop/store/StoreController.java`、`src/main/java/com/fairdrop/common/BizException.java`、`src/main/java/com/fairdrop/common/ErrorCodes.java`、`src/main/java/com/fairdrop/common/GlobalExceptionHandler.java`、`src/main/java/com/fairdrop/common/PageResult.java`；正文提到但没摘代码：`src/test/java/com/fairdrop/store/AdminStoreIntegrationTest.java` | 2026-11-29 |
| 07 | `b5e0b9ef3ab4038eb7c0df8ed4159aa09236fc54`（`drop/` 下摘的文件从 `06e5b455795e44febb1c6e27e911f1e79eff4306` 起没有改过；`schema.sql` 之后只改了 `fd_store` 的一处注释，摘的 `fd_drop`、`fd_drop_sku` 两段没动） | `src/main/resources/db/schema.sql`、`src/main/java/com/fairdrop/drop/DropStatus.java`、`src/main/java/com/fairdrop/drop/DropPhase.java`、`src/main/java/com/fairdrop/drop/Drop.java`、`src/main/java/com/fairdrop/drop/DropSku.java`、`src/main/java/com/fairdrop/drop/DropForm.java`、`src/main/java/com/fairdrop/drop/DropView.java`、`src/main/java/com/fairdrop/drop/DropSkuMapper.java`、`src/main/java/com/fairdrop/drop/DropMapper.java`、`src/main/java/com/fairdrop/drop/AdminDropService.java`、`src/main/java/com/fairdrop/drop/AdminDropController.java`、`src/main/java/com/fairdrop/drop/DropQueryService.java`、`src/main/java/com/fairdrop/drop/DropController.java`；正文提到但没摘代码：`src/test/java/com/fairdrop/drop/AdminDropIntegrationTest.java`、`PublishRulesTest.java`、`DropPhaseTest.java`，`src/main/java/com/fairdrop/skin/SkinRegistry.java`、`src/main/java/com/fairdrop/config/ClockConfig.java` | 2026-11-29 |
| 08 | `4966751599218f944724f0c4546c13aaea410548`（`src/` 和 `04fe849e67922a65277aea06805d42a27e30967f` 一样；`auth/` 下摘的文件从 `ba3bd5cb7a56f1389d807d60e3dacc054d5029c1` 起没有改过，`user/`、`WebMvcConfig.java`、`verify_login_code.lua` 从 `eaece156cee2efa516087dd4c61e2f4a781d08be` 起没有改过） | `src/main/resources/application.yml`、`src/main/resources/application-dev.yml`、`src/main/resources/lua/verify_login_code.lua`、`src/main/java/com/fairdrop/user/User.java`、`src/main/java/com/fairdrop/user/UserRole.java`、`src/main/java/com/fairdrop/user/UserMapper.java`、`src/main/java/com/fairdrop/user/UserService.java`、`src/main/java/com/fairdrop/user/MeView.java`、`src/main/java/com/fairdrop/user/UserController.java`、`src/main/java/com/fairdrop/auth/RedisKeys.java`、`src/main/java/com/fairdrop/auth/LoginUser.java`、`src/main/java/com/fairdrop/auth/TokenStore.java`、`src/main/java/com/fairdrop/auth/sms/SmsGateway.java`、`src/main/java/com/fairdrop/auth/sms/SmsGatewayConfig.java`、`src/main/java/com/fairdrop/auth/AuthService.java`、`src/main/java/com/fairdrop/auth/PublicApi.java`、`src/main/java/com/fairdrop/auth/AuthController.java`、`src/main/java/com/fairdrop/auth/BearerToken.java`、`src/main/java/com/fairdrop/auth/UserContext.java`、`src/main/java/com/fairdrop/auth/TokenRefreshInterceptor.java`、`src/main/java/com/fairdrop/config/WebMvcConfig.java`、`src/main/java/com/fairdrop/auth/LoginRequiredInterceptor.java`、`src/main/java/com/fairdrop/store/StoreController.java`、`src/main/java/com/fairdrop/common/BizException.java`；正文提到但没摘代码：`src/main/java/com/fairdrop/skin/SkinController.java`、`src/main/java/com/fairdrop/drop/DropController.java`，`src/test/java/com/fairdrop/auth/AuthFlowIntegrationTest.java`、`AdminAccessIntegrationTest.java`、`TokenRefreshInterceptorTest.java` | 2026-11-29 |
| 09 | `4966751599218f944724f0c4546c13aaea410548`（`src/` 和 `9d968a26f85737a56ba83488592ad7214ce621eb` 一样；摘的文件里最晚改的是 `application.yml`，从 `a2af30b128ce292ad1d72306fc4d01065309dbe9` 起没有改过，`user/` 下摘的文件和 `DropController.java` 从 `eaece156cee2efa516087dd4c61e2f4a781d08be` 起没有改过） | `src/main/resources/application.yml`、`src/main/java/com/fairdrop/user/ChineseIdNumber.java`、`src/main/java/com/fairdrop/user/RealNameHasher.java`、`src/main/java/com/fairdrop/user/UserService.java`、`src/main/java/com/fairdrop/user/UserController.java`、`src/main/java/com/fairdrop/skin/EligibilityPolicy.java`、`src/main/java/com/fairdrop/skin/Registrant.java`、`src/main/java/com/fairdrop/skin/EligibilityResult.java`、`src/main/java/com/fairdrop/skin/trendytoy/TrendyToyEligibilityPolicy.java`、`src/main/java/com/fairdrop/skin/SkinRegistry.java`、`src/main/java/com/fairdrop/drop/DropQueryService.java`、`src/main/java/com/fairdrop/drop/DropController.java`；正文提到但没摘代码：`src/main/resources/application-dev.yml`、`src/main/java/com/fairdrop/config/FairdropProperties.java`、`src/main/java/com/fairdrop/skin/trendytoy/TrendyToySkin.java`、`TrendyToyQuotaBucketing.java`、`TrendyToyFulfillmentMethod.java`，`docs/requirements.md`（三个外壳），`src/test/java/com/fairdrop/user/RealNameTest.java`、`RealNameIntegrationTest.java`、`src/test/java/com/fairdrop/skin/SkinRegistryTest.java` | 2026-11-29 |
| 10 | `9cb1cbf4fa77dc0b06de3319721c15704e934c18`（`src/` 和 `90ea519329eb7846d56704c82019c0ac30f48973` 一样，同步写库的几个文件从 `95f7eb7beb47788dc0a9afcb4a8f5aba184133c1` 起没有改过；摘的其他文件里，`RegistrationMapper.java` 最晚改在 `f88f000d0747fc9c781d3b3f0c518d2b56b9c0fb`，`BizException.java` 在 `6a147644235a430e73ce1809a3e09d2122ac9341`，`schema.sql` 在 `70f8464e86974e5311e46babc6d410ee55bcb847`，`application.yml` 在 `a2af30b128ce292ad1d72306fc4d01065309dbe9`） | `src/main/resources/db/schema.sql`、`src/main/java/com/fairdrop/registration/Registration.java`、`src/main/java/com/fairdrop/registration/RegistrationMapper.java`、`src/main/java/com/fairdrop/registration/RegistrationStatus.java`、`src/main/java/com/fairdrop/common/BizException.java`、`src/main/java/com/fairdrop/registration/syncdb/SyncDbRegistrationService.java`、`src/main/java/com/fairdrop/registration/syncdb/SyncDbRegistrationController.java`、`src/main/resources/application.yml`、`src/test/java/com/fairdrop/registration/syncdb/SyncDbRegistrationServiceTest.java`；正文提到但没摘代码：`src/main/java/com/fairdrop/drop/Drop.java`（`phaseAt`）、`src/main/java/com/fairdrop/config/ClockConfig.java`、`src/main/java/com/fairdrop/registration/AckModeConditions.java`、`src/test/java/com/fairdrop/registration/SyncDbAckModeIntegrationTest.java` | 2026-11-29 |
| 12 | `340fbec54f0d8525e1035e94066a54ec6bdff681`（`src/` 和 `7ef4746c503602c642975d8020777e1399aba57e` 一样，这两个提交之间只有旧稿改名） | `src/main/resources/application.yml`、`src/main/resources/lua/register.lua`、`src/main/java/com/fairdrop/drop/AdminDropService.java`、`src/main/java/com/fairdrop/registration/broker/BrokerConfirmPublisher.java`、`src/main/java/com/fairdrop/registration/RegistrationController.java`、`src/main/java/com/fairdrop/auth/TokenRefreshInterceptor.java`、`src/main/java/com/fairdrop/registration/RegistrationService.java`、`src/main/java/com/fairdrop/registration/RegistrationMapper.java`、`src/main/java/com/fairdrop/registration/broker/RegistrationBatchListener.java`、`src/main/java/com/fairdrop/registration/readiness/DrawReadinessRules.java`、`src/test/java/com/fairdrop/registration/RegistrationIntegrationTest.java` | 2026-11-29 |

## 怎么用

- 写一章之前，先在 main 上确认这一章要的代码都进来了，记下当时的提交号。
- 写完，在上表加一行：提交号、章里摘过代码的文件（从仓库根目录算）、日期。日期只写在这里，不写进章里。
- 代码后来变了，用下面的命令看这一章摘过的文件有没有动；动了就改章里的代码段，再更新这一行：

  ```bash
  git diff <这一行的提交>..main --stat -- <这一章摘过的文件>
  ```

- 压测和演练的数字不跟着这里走。后来补跑的那几个结果目录（A/B 和丢位后换款式）里有 `build.txt`，记着跑那一轮用的提交；早先的目录没有，跑的是哪一版要看提交历史和 `bench/REPORT.md`。数字出处写在 `numbers/NN-slug.md`。
