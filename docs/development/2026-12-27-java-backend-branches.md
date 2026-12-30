# Java 第六批 · 全后端未覆盖分支

2026-12-26 至 12-30，按[第五批报告](2026-12-26-java-coverage.md)的全后端 JaCoCo 数据展开。HEAD 为 `cecd9f66`，各批差异以相邻受测工作树比较。**分支审查与开发自验已完成。** 11 个分支仍未命中，详见下方清单。

## 真实 HTTP、MySQL 与全量回归

**2026-12-30 本地产品门禁通过。** 本次从空的 Java 生成目录和新建 MySQL 开始，未沿用 06k 的测试报告或覆盖数据。根工作树 `main` 基线为 `cecd9f66`，包含未提交和未跟踪文件。独立临时仓库的候选 `622ef0f7cb5edf12786eaca1b5d47350ca69b2b0` 仅用于本机验证。排除文档和历史输出后，1,979 个输入文件与当前工作树逐一匹配。未在项目仓库提交或推送。

### 修复与复验

- [主数据迁移测试](../../backend/src/test/java/com/fams/masterdata/FlywayUpgradeRuntimeCase.java)首跑期望 6 条成功记录，实际 93 条。原用例没有限定中间目标。现在先验证 V3 → V6 新增 3 条迁移、重复执行 0 条、旧仓库及表结构保留，再升级至当前 V93，确认无待执行迁移、仓库名称和版本不变。未修改已发布 SQL。
- [D6-05A 脚本](../../scripts/verify-d6-05a.py)原先按大版本选择了 21.0.13.1，随后要求 21.0.7；现精确选择 21.0.7。身份集成套件已从 24 增至 27 项，要求至少 27 项且无失败、错误、跳过。独立复跑 27 项与 1 项迁移测试通过。
- npm 预检发现开发依赖 parse5 高危告警。仅更新锁文件中的 parse5 8.0.1 → 8.1.1 及其嵌套 entities 8.1.0 → 9.0.0。初始候选停止并清理，修正后重新从第一项运行完整门禁。高危、严重均为 0，仍有 17 项中危告警。另一个临时副本尝试升级 ESLint、typescript-eslint 和 Vitest，仍有 5 项告警且会偏离项目固定工具版本，未将该试验应用到候选。未使用强制降级或更改审计阈值。

### 最终验证

在干净副本以 JDK 21.0.7、Node 24.18.0、npm 11.16.0 和 Docker MySQL 8.4.11 执行 `rtk proxy npm ci --no-audit --no-fund` 和 [verify-product-development.py](../../scripts/verify-product-development.py)。外层 Python 只在清理前采集 Surefire 和质量报告的脱敏计数。全部检查成功，Compose 清理及工作树后检退出 0。

| 范围 | 实测结果 |
|---|---|
| [76 组专项明细](2026-12-30-java-runtime-results.csv) | 416 项，其中 24 组 HttpRuntimeCase 356 项、48 组 UpgradeRuntimeCase 56 项、另 4 组 4 项。包含真实业务 HTTP、MySQL、迁移、权限拒绝、并发和重放。 |
| Java 全量 | 423 套件 3,027 项全部实跑，失败、错误、跳过均为 0。包含上述 416 项及汇总 verify 的 2,611 项。必查子集 593 项不重复计数。 |
| 质量 | Checkstyle、SpotBugs 均为 0。JaCoCo 行 31,938 / 32,478（98.34%），分支 12,967 / 12,978（99.92%）。 |
| Web 与小程序 | Web 104 个测试文件 465 项全过，直接核对 Vitest JSON。小程序 380 项全过。lint、类型检查、反例拒绝、Web 构建和原生小程序打包通过。打包未注入外部 HTTPS 地址。 |
| 运行恢复 | 业务端指标地址 404，管理端仅监听回环、健康为 UP 且有 JVM 指标。应用重启和 MySQL 同卷重启后均复读探针，健康检查恢复。 |
| 独立专项 | 真实 ClamAV 1.4.6、HTTP 和 MySQL 验证干净文件下载、EICAR 隔离、停服拒绝下载。独立 clamd 模式跳过互斥的模拟扫描用例，后者已在产品门禁执行。附件 V7 → V12、返厂 V52/V53/V54 历史样本通过。 |
| 独立导入与作业 | 10,000 行预览 1,504 ms，20,000 行边界通过，20,001 行及 20 MiB 加 1 字节拒绝。10 万资产样本列表、计数、详情、扫码分别为 11、9、5、4 ms。单机测量不作生产性能承诺。 |
| 独立故障与重放 | 发布故障后资产、标签、发布和重复记录均为 0。作业强停后跨 JVM 接管，导入恢复发布 1 条、重复 0 条。关联发布 5 条重启后快照不变，小程序处理器实连执行 5 条、重放 5 条。 |

独立专项使用 `scripts/verify-d6-05a.py`、`scripts/verify-d6-09-clamd.py`、`scripts/verify-d6-08.py`（默认、`--capacity`、`--restart-linked-import`、`--restart-import`、`--failure-import`、`--mini-linked-import`），补充迁移样本按各自运行开关使用独立 Compose 环境。独立专项与产品门禁有交集，不累加到总数。本机 `output/java-review-2026-12-30-live/` 保存输入哈希、套件计数、门禁摘要、独立专项及审计结果。未执行远端 CI、历史治理审计、生产写入、真机或正式 QA 和业务签收。

## 第十一轮至收尾

2026-12-30，按[第十轮清单](2026-12-30-java-branch-round10.csv)逐项核对 408 个方法、486 个分支。**新增命中 475 个分支，397 个方法补至全部命中，11 个方法各保留 1 个未命中分支。** 同一批 1,960 个含分支方法按类名、方法名、JVM 描述符逐项对比，分母未变、无回退。未调整排除项、质量门槛、生产代码或业务契约。

[11 个未命中分支的依据与复查条件](2026-12-30-java-branch-disposition.csv)逐条保存源码位置和描述符。当前有效业务输入无法通过前置校验、构造约束或固定取值范围触发其中 9 个，另 2 个是当前 JDK 的资源关闭和枚举分派路径。全部计入覆盖分母。修改账户状态、草稿权限、上传结果、主数据枚举、引用键集或 JDK 后按清单重新审查。

### 分批整改

| 验证节点 | 定向测试 | 主要范围 |
|---|---:|---|
| 盘点首批 | 47 | 差异处置、迟报 99/100 条、回执身份和旧分派、无效校准、复核状态与仓储查询 |
| 跨域回归 | 419 | 资产、主数据、权限、维修、返厂、领用、报失、报废、借用和归还。隔离 verify 重跑 1,686 项，累计缺口 137 |
| 业务边界 | 548 | 交接与变更、审批、快照、条件更新失败、锁恢复、权限撤销和历史回执 |
| 证据与状态 | 612 | 盘点选证、同步豁免、封存、并发提交与清理、损坏维修、代理签收及报废恢复 |
| 最终定向 | 625 | 53 个测试类，补齐组织停用成功、绑定时钟回拨和错误路径，最终结果由独立隔离副本汇总 |

节点间用例重叠，不相加。第九轮留下的绑定失败计数条件已从公开入口验证。测试在员工版本复核期间模拟锁定期限后时钟回拨，确认不会清空失败历史。迟报损坏事实与原记录一致时，分别断言迟报复核和损坏维修待办。测试中发现的默认时区、空引用、回执缺字段和待办数量等夹具问题已修正并复跑。

### 本地证据与边界

- 根工作树 `main`，HEAD `cecd9f669c0fce57af37f37b0544cb0c78eea040`。开工核对 06j 全部 1,148 个文件。新建 13 个测试类，扩展 40 个，净增 285 项。06k 的 1,161 个后端文件与受测副本一致。前轮累计改动仍在本机，单独检出 HEAD 无法还原。GitNexus 的全工作树影响为 CRITICAL，未跟踪测试另以源码清单和实际执行核对。
- JDK 21 隔离执行 `rtk ./mvnw -pl backend -Pquality -Dtest=<类名列表> test`，按 `focus` 执行 625 项。最终隔离副本以 06j 的 JaCoCo 数据为起点，按 `selected` 将目标改为 `verify`，238 类 1,785 项通过。沿用 185 类 1,242 项，去重累计 423 套件 3,027 项，失败、错误和跳过均为 0。定向结果未再次计入总数。Maven、`verify_java_reports()`、源码比对和 `git diff --check` 退出 0，Checkstyle、SpotBugs 均为 0。
- 累计行覆盖 **31,938 / 32,478（98.34%）**，分支覆盖 **12,967 / 12,978（99.92%）**。[MethodAudit](../../tools/quality/MethodAudit.java)复扫 5,176 个生产方法及构造器，最长 80 行，最高分支计数 14。本次涉及的测试类共 545 个方法及构造器，最长 32 行，最高分支计数 4。
- 本机忽略目录 `output/java-review-2026-12-30-06k/` 保留 `sources.csv`、`suites.csv`、`reviewed.csv`、`changes.csv`、`remaining.csv`、字节码摘录、JaCoCo 数据及清单。仓储、身份、附件、时钟和 JDBC 存在替身，部分内部规则以反射验证。本轮未重跑真实 HTTP、MySQL 专项，未提交、推送、执行远端 CI、正式 QA 或代签业务验收。第 6 步交接与后续外部验收状态不变。

## 第十轮结果

2026-12-30，新增 2 个测试类，扩展 7 个，增加 46 项测试。生产代码、接口、历史数据和覆盖规则未变。对比 06i 同一批 1,960 个含分支的方法，20 个改善，19 个全部命中，无回退。缺口 520 → 486。

- 资产时间线验证第 2 页请求偏移 30，取 31 条，刚好满页和多一条时均只返回 30 条。普通员工看不到业务类型、业务 ID 和摘要。此处替换了 JDBC 查询，仅验证服务层字段投影与分页。
- 报失找回验证停用卡片、返厂状态、归还和调拨来源差异、保管人变化。维修归还分别改变保管类型、借用人和使用组织。报废验证保管快照与未释放的业务锁。调拨验证历史版本扩展键的序列化与相等性，以及单独变更部门责任人或仓库的判定。
- 身份验证覆盖账户创建冲突、状态和授权回执重放、撤权版本、密码变更凭证、锁定到期、CSRF 检查、小程序身份和账号状态复核。前 15 个目标方法中 14 个全部命中。[changeStatus 第 198 行](../../backend/src/main/java/com/fams/auth/AccountAdminService.java#L198)保留 1 个缺口。解锁先要求当前状态为 LOCKED，目标为 ENABLED，二者相等时无法再进入解锁分支。已验证正常解锁只递增一次版本，换键重复解锁被拒绝。
- 隔离 JDK 21 下修正测试导入后执行 `rtk ./mvnw -pl backend -Pquality -Dtest=<类名列表> test`，9 类 118 项通过。沿用 06i 的 JaCoCo 基线，在允许绑定本地端口的隔离副本中将目标改为 `verify`，按 `06j/selected` 重跑 223 类 1,491 项。沿用 187 类 1,251 项，累计 410 套件 2,742 项，无失败、错误或跳过。Maven、报告校验、源码对比和 `git diff --check` 退出 0，Checkstyle 与 SpotBugs 均为 0。累计行覆盖 31,692 / 32,478（97.58%），分支覆盖 12,492 / 12,978（96.26%）。

本机 `output/java-review-2026-12-30-06j/` 保留套件来源、文件哈希、JaCoCo、`changes.csv` 和 `remaining.csv`。测试使用仓储、会话和 JDBC 替身，部分内部校验通过反射执行。本轮未重跑真实 HTTP 和 MySQL 专项，未提交、推送、执行远端 CI、QA 或业务签收。

## 第十轮接手

在本机根工作树 `main`、HEAD `cecd9f669c0fce57af37f37b0544cb0c78eea040` 上继续。前九轮包含未跟踪文件，单独检出 HEAD 无法恢复。先核对 `output/java-review-2026-12-30-06i/sources.csv` 中的 1,146 个文件和根目录协作规则。前轮累计影响为 CRITICAL，修改前逐符号重查上游。

按[第九轮剩余清单](2026-12-30-java-branch-handoff.csv)中的类、方法和 JVM 描述符定位。先查资产查询分页刚好满页和多一条时的截断及可见字段，再查报失找回的卡片状态、关联来源和保管快照，随后查维修归还目标与借用人、组织变化。仍有 93 个方法各缺 2 个分支，334 个各缺 1 个。新建证据目录，保留 06i。隔离 JDK 21 定向验证后，按改动重跑相应专项并核对全后端 JaCoCo 数据，分列沿用与实跑结果。

## 第九轮结果

2026-12-30，新增 4 个测试类、扩展 7 个测试类，共增加 45 项。生产代码、契约、排除项与门槛未变。前 15 个方法中 14 个全部命中，另补齐 `AssetService.assertReference`。对比第八轮同一批 1,960 个含分支的方法，16 个改善，无回退。缺口 565 → 520，分布在 427 个方法、504 处源码位置。

- 维修协作验证过期版本的同请求回执重放、技术资格撤销、重复邀请仅写拒绝事件、附件服务缺失时返回不可用及两个空集合。返厂审批验证处理人、费用上限、旧快照和费用依据变化，另查换货操作权限。
- 期初借用按冻结时区验证维修接收和报失最后见到时间的同日、次日边界。报失验证部门权限与使用组织，主数据区分可选引用和显式版本冲突。
- 代理凭证分别改变前次业务类型、业务 ID、明细 ID，并保留匹配对照。领用与维修快照检查权限、争议、实物处理、资产错配和版本变化。另查盘点结束重放、终止条件、报废回滚歧义与维修恢复失败。
- 小程序绑定验证身份不匹配的统一拒绝、第五次失败锁定、到期重计及锁定期间不改计数。[fail 第 301 行](../../backend/src/main/java/com/fams/auth/MiniBindingService.java#L301)仍缺一个分支。正常时钟不回拨时，`bind` 在锁定截止前已拒绝，无法携带同一未到期的限制进入 `fail`。保留防御条件和缺口。

**本地验证。** 隔离 JDK 21 下用 `rtk ./mvnw -pl backend -Pquality -Dtest=<类名列表> test` 定向执行 11 类 120 项。首轮修正了测试导入、隔离副本缺少模板和替身默认值。扩大回归时沙箱拒绝扫描测试绑定端口，恢复 06h 的 JaCoCo 数据后在获准环境重跑。将目标换成 `verify`，选取 06h 新增类和本轮变更类的并集（见 `06i/selected`），220 类 1,442 项通过。其余 188 类 1,254 项沿用 06h，去重累计 408 套件 2,696 项，失败、错误、跳过均为 0。Maven、`verify_java_reports()`、源码对比及 `git diff --check` 退出 0。Checkstyle、SpotBugs 均为 0。累计行覆盖 31,681 / 32,478（97.55%），分支覆盖 12,458 / 12,978（95.99%）。

本机 `output/java-review-2026-12-30-06i/` 保存套件来源、源码哈希、JaCoCo 数据、`changes.csv` 和 `remaining.csv`。本轮使用仓储、身份与 JDBC 替身，部分内部校验用反射调用。未重跑 HTTP、MySQL 专项，未提交、推送或执行远端 CI、QA、业务签收。

## 第九轮接手

2026-12-29 交接，状态为 **IN_PROGRESS**。按《阿里巴巴 Java 开发手册》继续全后端分支审查、补测与整改，兼顾复用、解耦和可读性，保留接口、权限、幂等、事务和历史数据契约。以下保留第八轮结束时的交接依据。

**先恢复现场。** 使用本机 FAMS 根工作树 `main`，基线 `cecd9f669c0fce57af37f37b0544cb0c78eea040`。前八轮工作包含未提交和未跟踪文件，单独检出 HEAD 无法恢复。先按根目录 AGENTS.md 核对状态，保留现有改动。交接时核对了 `06h/sources.csv` 中全部 1,142 个文件，哈希均匹配。GitNexus 上轮对累积变更评为 CRITICAL，修改前按符号重新做上游影响分析，新增文件用实际源码和测试核验。

**从[待复核方法清单](2026-12-29-java-branch-handoff.csv)接续。** 清单按缺口数降序排列，含 442 个方法及其 JVM 描述符。`line:miss` 中的 `207:2` 表示第 207 行有两个分支未命中。行号对应第八轮源码，复合条件需对照源码与断言。首批建议先看前 15 行，每个方法各有 3 个缺口。

1. [维修协作](../../backend/src/main/java/com/fams/repair/RepairCollaborationService.java#L123)先查 `invite` 的回执重放、技术人员失去资格和重复邀请，再查 `get` 在附件服务缺失时的返回值。验证拒绝与重放不会新增邀请。
2. [期初保管](../../backend/src/main/java/com/fams/asset/AssetInitialPublicationPort.java#L214)核对借用日期与维修接收、最后见到时间的先后及同日边界。再复核资产报失的归属和主数据引用版本。
3. [代理交接](../../backend/src/main/java/com/fams/requisition/RequisitionProxyConfirmationService.java#L214)分别改变前次确认的业务类型、业务 ID 和明细 ID，确认拒绝错配；再核对领用和维修的代理快照。

**验证与记录。** 先在隔离副本用 JDK 21 定向运行 `rtk ./mvnw -pl backend -Pquality -Dtest=<测试类名> test`，将占位符替换为实际类名。涉及生产行为时按 [Java 门禁](../../scripts/verify-d6-03a.py#L1253)选择相应的真实 HTTP 和 MySQL 专项及汇总验证。不得以定向测试替代全后端覆盖报告。另建证据目录，保留 `06h` 原快照，分别记录本轮重跑和沿用结果，按类、方法、描述符对比缺口。无法通过有效输入触发的防御分支应说明依据，保留保护。同步更新本报告及开发计划 §四.5、§六。当前未提交或推送，无对应远端 CI、QA 或签收结论。

## 第八轮结果

**剩余 565 个分支，涉及 12 个包、442 个方法和 546 处源码位置。** 本轮改善 12 个方法，新增命中 28 个分支，未发现回退。第五批以来，命中增加 2,357 个，分母减少 96 个，缺口净减少 2,453 个。基线 1,283 个方法中 833 个全部命中、68 个部分改善、374 个未变、8 个迁出。尚有 15 个方法各缺 3 个分支、93 个各缺 2 个、334 个各缺 1 个。

- [领用规则](../../backend/src/test/java/com/fams/requisition/RequisitionSourcePolicyTest.java)直接验证来源数量、后续申请关联、审批版本和多需求状态汇总。跟进引用失效通过服务入口验证。内部规则使用反射调用，尚未逐项进行接口验证。
- [盘点差异准备](../../backend/src/test/java/com/fams/inventory/DifferencePreparationContractTest.java)验证重复准备不递增版本，新建差异才递增。[正常复核](../../backend/src/test/java/com/fams/inventory/NormalReviewDetailTest.java)检查缺失资产上下文、已结束任务和跨任务查询。[迟报处理](../../backend/src/test/java/com/fams/inventory/LateDecisionValidationTest.java)检查无效方法和去除首尾空白后的依据长度。
- [报废库位](../../backend/src/test/java/com/fams/scrap/CorrectionLocationAccessTest.java)检查恢复来源、在途纠正、在途冲销及待处置条件，拒绝时不查询候选库位。

2026-12-29，新增 5 类 21 项单测，定向执行 816 项通过。生产源码保持第六轮版本，1,142 个后端文件与隔离副本一致。按第七轮命令在 JDK 21 下复跑累计新增的 214 类 1,379 项，Maven verify、报告校验和 `git diff --check` 退出 0。另 1,272 项沿用前轮。合计 404 个套件 2,651 项，失败、错误、跳过均为 0。累计行覆盖 31,664 / 32,478（97.49%），分支覆盖 12,413 / 12,978（95.65%），Checkstyle 与 SpotBugs 均为 0。未调整排除项和门槛。未重跑 HTTP 和 MySQL 专项，未提交、推送或执行远端 CI、正式 QA 与业务签收。

本机 `output/java-review-2026-12-29-06h/` 的 `remaining.csv` 按源码位置列出剩余条件和未命中数，`branches.csv` 保留方法描述符及前后差异，`sources.csv` 保存文件校验值。建议继续复核维修协作、期初保管与代理交接。附带前置条件的缺口仍计入未覆盖数。

| 包 | 原方法 | 原缺口 | 其余净减少 | 迁出 | 剩余缺口 | 剩余方法 |
|---|---:|---:|---:|---:|---:|---:|
| inventory | 223 | 488 | 370 | 5 | 113 | 90 |
| repair | 166 | 375 | 276 | 0 | 99 | 77 |
| requisition | 100 | 215 | 141 | 0 | 74 | 54 |
| asset | 153 | 457 | 389 | 0 | 68 | 54 |
| masterdata | 114 | 213 | 142 | 7 | 64 | 55 |
| scrap | 68 | 185 | 137 | 0 | 48 | 35 |
| auth | 61 | 108 | 66 | 0 | 42 | 31 |
| loss | 49 | 127 | 102 | 0 | 25 | 21 |
| loan | 49 | 130 | 106 | 0 | 24 | 17 |
| reminder | 34 | 83 | 80 | 0 | 3 | 3 |
| attachment | 31 | 78 | 75 | 0 | 3 | 3 |
| report | 72 | 121 | 112 | 7 | 2 | 2 |
| transfer | 41 | 76 | 76 | 0 | 0 | 0 |
| inbound | 40 | 86 | 86 | 0 | 0 | 0 |
| assetimport | 61 | 231 | 231 | 0 | 0 | 0 |
| targetchange | 10 | 12 | 12 | 0 | 0 | 0 |
| job | 5 | 24 | 24 | 0 | 0 | 0 |
| runtime | 1 | 2 | 2 | 0 | 0 | 0 |
| proxy | 1 | 1 | 1 | 0 | 0 | 0 |
| persistence | 1 | 1 | 1 | 0 | 0 | 0 |
| business | 1 | 1 | 1 | 0 | 0 | 0 |
| contract | 2 | 4 | 4 | 0 | 0 | 0 |

## 第七轮结果

**剩余 593 个分支，涉及 12 个包、453 个方法和 570 处源码位置。** 本轮只补测试，分支分母未变，38 个方法的缺口共减少 66 个，没有方法新增缺口。与第五批对比，实际命中分支增加 2,329 个，分母减少 96 个，未命中净减少 2,425 个。原 1,283 个方法中 822 个全命中、67 个部分改善、386 个缺口数未变、8 个迁出。剩余方法中，23 个各缺 3 个分支，94 个各缺 2 个，336 个各缺 1 个。

- [盘点选证](../../backend/src/test/java/com/fams/inventory/SelectionAcceptanceGuardTest.java)从详情取当前上下文摘要，核对选定记录、反证处理、任务版本与差异维度。[封存](../../backend/src/test/java/com/fams/inventory/SealSubjectResolutionTest.java)要求无清单项的时间争议先补采，且时间和盘盈两类差异均须处理完毕。
- [返厂派送](../../backend/src/test/java/com/fams/repair/FactoryDispatchBoundaryTest.java)按新报价替换本轮原成本，验证金额恰好达到上限与超出一分钱的区别。[代签](../../backend/src/test/java/com/fams/requisition/ProxyEvidenceIntegrityTest.java)拒绝无效尺寸、不可读或长度变化的附件，并核对拒绝前仅尝试清理已过期的幂等记录。
- [报失找回](../../backend/src/test/java/com/fams/loss/LossTransitionBoundaryTest.java)校验发现时间和实物证据。[角色变更](../../backend/src/test/java/com/fams/auth/AccountRoleChangeBoundaryTest.java)核对插入失败、版本冲突时不发布值班人员变更事件。其余覆盖归还改派、借用延期、报废附件和分类编号。

2026-12-29，生产源码与第六轮相同。新增 10 个测试类 47 项，扩展既有报失测试 5 项。定向执行 795 项通过。隔离副本使用 JDK 21、Maven 3.9.16，按 `new-tests.csv` 中的全部 209 类运行 `./mvnw -pl backend -Pquality -Dtest=<类名列表> verify`，1,358 项通过，报告校验退出 0，Checkstyle、SpotBugs 均为 0。其余 1,272 项沿用前轮，按 Surefire XML 去重后共 399 套件 2,630 项，失败、错误和跳过均为 0。新增测试采用仓储、权限或存储替身，本轮未重跑 HTTP 与 MySQL 专项。未提交、推送或执行远端 CI、正式 QA 与业务签收。

源码 1,137 个文件与受测副本逐一比对，生产方法 5,176 个，最高分支计数 14、最长 80 行，新增测试方法最长 40 行。累计 JaCoCo 行覆盖 31,655 / 32,478（97.47%），分支 12,385 / 12,978（95.43%）。本机 `output/java-review-2026-12-29-06g/` 保存 `branches.csv`、`remaining.csv`、`sources.csv`、`new-tests.csv`、`suites.csv`、`methods.csv`、`summary.json` 与覆盖原始计数。优先复核盘点差异准备、维修协作邀请和领用来源数量校验。

| 包 | 原方法 | 原缺口 | 其余净减少 | 迁出 | 剩余缺口 | 剩余方法 |
|---|---:|---:|---:|---:|---:|---:|
| inventory | 223 | 488 | 358 | 5 | 125 | 96 |
| repair | 166 | 375 | 276 | 0 | 99 | 77 |
| requisition | 100 | 215 | 130 | 0 | 85 | 57 |
| asset | 153 | 457 | 389 | 0 | 68 | 54 |
| masterdata | 114 | 213 | 142 | 7 | 64 | 55 |
| scrap | 68 | 185 | 132 | 0 | 53 | 37 |
| auth | 61 | 108 | 66 | 0 | 42 | 31 |
| loss | 49 | 127 | 102 | 0 | 25 | 21 |
| loan | 49 | 130 | 106 | 0 | 24 | 17 |
| reminder | 34 | 83 | 80 | 0 | 3 | 3 |
| attachment | 31 | 78 | 75 | 0 | 3 | 3 |
| report | 72 | 121 | 112 | 7 | 2 | 2 |
| inbound | 40 | 86 | 86 | 0 | 0 | 0 |
| transfer | 41 | 76 | 76 | 0 | 0 | 0 |
| assetimport | 61 | 231 | 231 | 0 | 0 | 0 |
| proxy | 1 | 1 | 1 | 0 | 0 | 0 |
| job | 5 | 24 | 24 | 0 | 0 | 0 |
| targetchange | 10 | 12 | 12 | 0 | 0 | 0 |
| business | 1 | 1 | 1 | 0 | 0 | 0 |
| runtime | 1 | 2 | 2 | 0 | 0 | 0 |
| contract | 2 | 4 | 4 | 0 | 0 | 0 |
| persistence | 1 | 1 | 1 | 0 | 0 | 0 |

## 第六轮结果

**剩余 659 个分支，涉及 12 个包的 488 个方法。** 盘点迟报、迟报损坏与封存的控制器统一调用 [LockRetry](../../backend/src/main/java/com/fams/persistence/LockRetry.java)。捕获操作者一次，仅在获取锁失败时重新进入服务事务一次。重复锁冲突直接抛出第二次异常，完整性错误不重试。[控制器回归](../../backend/src/test/java/com/fams/inventory/InventoryRetryBoundaryTest.java)与其他定向测试在重构前后各通过 733 项，追加配置与错误处理边界后通过 743 项。

2026-12-29，基于第五轮隔离副本增量编译，JDK 21、新建隔离 MySQL。重新执行盘点迟报损坏、封存与迟报三组真实 HTTP 专项 40 项，以及原 Java 汇总 Maven verify 2,162 项。另 73 组专项 376 项沿用第五轮结果。本轮实际重跑 2,202 项，合并记录 389 个套件共 2,578 项，失败、错误与跳过均为 0。命令与 Compose 清理退出 0。Checkstyle、SpotBugs 为 0。1,127 个后端文件与隔离副本一致。工作树整体影响 CRITICAL，三个控制器各自为 LOW。未提交、推送或进行远端 CI、正式 QA、业务签收。

累积探针按字节码匹配，行 31,624 / 32,478（97.37%），分支 12,319 / 12,978（94.92%）。较第五轮命中增加 18 个，合并重试后分母减少 6 个，缺口净减少 24 个。原 1,283 个方法中 787 个全命中、66 个部分改善、422 个未变、8 个迁出。未改变覆盖门槛与排除项。本机 `output/java-review-2026-12-29-06f/` 保存方法对照及 626 处源码行的待复核清单，指标和证据口径同第五轮。继续检查盘点、维修和领用。

| 包 | 原方法 | 原缺口 | 其余净减少 | 迁出 | 剩余缺口 | 剩余方法 |
|---|---:|---:|---:|---:|---:|---:|
| inventory | 223 | 488 | 338 | 5 | 145 | 106 |
| repair | 166 | 375 | 268 | 0 | 107 | 82 |
| requisition | 100 | 215 | 126 | 0 | 89 | 59 |
| asset | 153 | 457 | 389 | 0 | 68 | 54 |
| masterdata | 114 | 213 | 138 | 7 | 68 | 57 |
| scrap | 68 | 185 | 124 | 0 | 61 | 42 |
| auth | 61 | 108 | 60 | 0 | 48 | 35 |
| loan | 49 | 130 | 97 | 0 | 33 | 21 |
| loss | 49 | 127 | 95 | 0 | 32 | 24 |
| reminder | 34 | 83 | 80 | 0 | 3 | 3 |
| attachment | 31 | 78 | 75 | 0 | 3 | 3 |
| report | 72 | 121 | 112 | 7 | 2 | 2 |
| inbound | 40 | 86 | 86 | 0 | 0 | 0 |
| assetimport | 61 | 231 | 231 | 0 | 0 | 0 |
| transfer | 41 | 76 | 76 | 0 | 0 | 0 |
| job | 5 | 24 | 24 | 0 | 0 | 0 |
| persistence | 1 | 1 | 1 | 0 | 0 | 0 |
| contract | 2 | 4 | 4 | 0 | 0 | 0 |
| runtime | 1 | 2 | 2 | 0 | 0 | 0 |
| proxy | 1 | 1 | 1 | 0 | 0 | 0 |
| targetchange | 10 | 12 | 12 | 0 | 0 | 0 |
| business | 1 | 1 | 1 | 0 | 0 | 0 |

## 第五轮结果

**全后端分支覆盖率 94.74%，剩余 683 个分支，分布在 12 个包的 503 个方法。** 本轮比第四轮文档快照净减少 465 个缺口。对比第五批，未命中减少 2,335，实际命中增加 2,245，分支总数减少 90。未修改 JaCoCo 阈值或排除项。

第四轮文档冻结时有 139 个新增测试类、1,148 个缺口。之后本机 `06d` 目录又追加两类维修测试，现存汇总是 141 类、2,290 项、1,123 个缺口。与该追加结果相比，本轮再减少 440 个缺口。以上快照分别保留，以下累计对照均从第五批的 3,018 个缺口起算。

对照最初 1,283 个方法，775 个已全命中，66 个部分改善，437 个缺口数量未变，5 个已合并至共享校验。剩余清单含 641 处源码位置。资产导入包的字节码分支已全命中。

### 修复与回归

- [资产导入](../../backend/src/main/java/com/fams/assetimport/AssetImportWorkbook.java)区分工作表校验异常和解析库异常。不可读文件统一返回 `ASSET_IMPORT_INVALID_XLSX`，缺表、行数超限和表头错误保留原错误码。[HTTP 回归](../../backend/src/test/java/com/fams/assetimport/AssetImportHttpRuntimeCase.java)验证 400、错误码和按上传键查库为零条。
- [组织导入](../../backend/src/main/java/com/fams/masterdata/IdentityMasterDataService.java)更新根组织时，省略父级会让条件表达式把空的父级编号拆箱，先于名称校验抛出空指针异常。[名称边界测试](../../backend/src/test/java/com/fams/masterdata/IdentityWriteBoundaryTest.java)修复前 3 项失败。现在先保留现有父级，仅当提供父级编码时查询有效组织，保留循环与版本校验。[HTTP 回归](../../backend/src/test/java/com/fams/masterdata/IdentityMasterDataHttpTest.java)两次提交同一导入键，均返回 200 和一条更新结果。MySQL 确认名称更新、父级仍为空、版本仅增加一次。
- [盘点差异](../../backend/src/test/java/com/fams/inventory/InventoryDimensionEvidenceTest.java)验证共享资产的部门责任人、快照变化与缺失上下文。[维修恢复](../../backend/src/test/java/com/fams/repair/RepairRecoveryContextTest.java)和[借用找回](../../backend/src/test/java/com/fams/loan/LoanRecoveryIdentityTest.java)检查锁、处理人和借用身份变化。[领用重放](../../backend/src/test/java/com/fams/requisition/RequisitionReceiptReplayTest.java)验证重放前仍需当前可见权限，且不会重新分配资产。竞争更新通过仓储替身模拟。
- [报表超限](../../backend/src/test/java/com/fams/report/ReportExportLimitTest.java)检查拒绝时不写成功审计。[通知轮询](../../backend/src/test/java/com/fams/reminder/DeliveryPollingTest.java)验证动态停用和两条通道各自的 100 条上限。附件使用临时文件系统与本地套接字对端，通知使用替身，未连接真实 Clamd、短信或微信服务。

### 验证与剩余项

2026-12-29，基于 `cecd9f66` 的未提交工作树，JDK 21、Maven 3.9.16、隔离 MySQL。按 `scripts/verify-d6-03a.py` 的 Java 选集执行一次 `clean test-compile`，76 组专项分别运行 JaCoCo 与 Surefire，再跑原参数 `-pl backend -Pquality verify`。专项执行期间追加的普通单测由汇总阶段编译运行。汇总启动后又在报失查询测试中加入 5 个角色组合，在同一副本追加 Maven verify 复核全部新增测试类，按套件名去重。命令和报告校验退出 0，Compose 清理通过。按 Surefire XML 统计 384 个套件 2,561 项（专项 416、汇总 2,145），失败、错误、跳过均为 0。累计新增 194 个测试类 1,289 项，另有既有测试文件内的回归。Checkstyle、SpotBugs 均为 0，行覆盖 31,603 / 32,490（97.27%），分支覆盖 12,301 / 12,984（94.74%）。

生产方法 5,176 个，最长 80 行、最高分支计数 14。新增测试类的方法最长 40 行。GitNexus 对累积工作树评为 CRITICAL，新增测试另以文件哈希核对。未提交、推送，未执行远端 CI、正式 QA 或业务签收。

本机忽略目录 `output/java-review-2026-12-29-06e/` 保存 `branches.csv`（基线方法与 JVM 描述符）、`remaining.csv`（未命中源码行及数量）、`sources.csv`（最终文件哈希）、`methods.csv`、`new-tests.csv`、`suites.csv` 和 `summary.json`。行号可定位复合条件，不能单凭行号推断哪一侧缺测。后续优先复核inventory（156）、repair（110）、requisition（89）、masterdata（75）。

以下防御条件仍计入缺口。附件清理只遍历目录子项，无法通过普通文件构造空文件名。提醒跟进 SQL 限定了三种来源，已逐项验证其锁定表，其他来源仍由默认分支拒绝。逾期借用查询达到数量上限就立即返回，不能用重复游标制造循环退出。保留这些保护，不用删分支或放宽校验提高数字。

| 包 | 原方法 | 原缺口 | 其余净减少 | 迁出 | 剩余缺口 | 剩余方法 |
|---|---:|---:|---:|---:|---:|---:|
| inventory | 223 | 488 | 332 | 0 | 156 | 112 |
| repair | 166 | 375 | 265 | 0 | 110 | 84 |
| requisition | 100 | 215 | 126 | 0 | 89 | 59 |
| masterdata | 114 | 213 | 131 | 7 | 75 | 62 |
| asset | 153 | 457 | 386 | 0 | 71 | 56 |
| scrap | 68 | 185 | 124 | 0 | 61 | 42 |
| auth | 61 | 108 | 60 | 0 | 48 | 35 |
| loan | 49 | 130 | 97 | 0 | 33 | 21 |
| loss | 49 | 127 | 95 | 0 | 32 | 24 |
| reminder | 34 | 83 | 80 | 0 | 3 | 3 |
| attachment | 31 | 78 | 75 | 0 | 3 | 3 |
| report | 72 | 121 | 112 | 7 | 2 | 2 |
| assetimport | 61 | 231 | 231 | 0 | 0 | 0 |
| targetchange | 10 | 12 | 12 | 0 | 0 | 0 |
| inbound | 40 | 86 | 86 | 0 | 0 | 0 |
| transfer | 41 | 76 | 76 | 0 | 0 | 0 |
| job | 5 | 24 | 24 | 0 | 0 | 0 |
| contract | 2 | 4 | 4 | 0 | 0 | 0 |
| proxy | 1 | 1 | 1 | 0 | 0 | 0 |
| business | 1 | 1 | 1 | 0 | 0 | 0 |
| persistence | 1 | 1 | 1 | 0 | 0 | 0 |
| runtime | 1 | 2 | 2 | 0 | 0 | 0 |

## 第四轮结果

**未命中分支 3,018 → 2,363 → 1,991 → 1,641 → 1,148。** 入库与调拨清零，累计 9 个包无缺口。其余 13 个包还有 756 个方法未完全命中。与第五批按 JVM 描述符匹配，522 个方法全命中，63 个部分改善，5 个原方法不再包含分支，693 个计数未变。原分母 13,074 变为 12,986，净减少 88 个分支，未调整门槛或排除项。

- [保存筛选](../../backend/src/main/java/com/fams/asset/AssetPreferenceService.java)不再把序列化后的空值字段误认作有效条件。创建和更新保留原错误码。旧版本 [HTTP 对照](../../backend/src/test/java/com/fams/asset/AssetHttpTest.java)提交空条件得到 201，断言失败退出 1。新版本同一用例通过，创建、更新空对象均返回 400，查库确认创建未写入，失败更新保留原值和版本，显式布尔值 false 可保存。历史数据未迁移，已有空筛选再次保存时需提供有效条件。
- [入库撤销](../../backend/src/test/java/com/fams/inbound/InboundTransitionGuardTest.java)逐次验证释放锁、恢复卡片、关闭待办和版本更新失败时中止。[调拨重放](../../backend/src/test/java/com/fams/transfer/TransferReplayAndLossTest.java)校验现有角色和处理人，防止回执绕过授权。[附件事务](../../backend/src/test/java/com/fams/attachment/AttachmentTransactionBoundaryTest.java)区分明确回滚和提交结果不确定，存储使用替身。上述拒绝路径由单元测试验证，未逐项复现真实竞态。
- 2026-12-27 至 12-28，按第三轮步骤在新隔离副本 clean 编译，执行 76 组专项及原汇总 verify，随后在同一副本对新增单测补跑 Maven verify。命令和报告校验退出 0，Compose 残留检查通过。最终 backend/src 与工作树逐文件一致。Surefire XML 去重 329 个套件共 2,273 项（416 项专项、1,857 项汇总），失败、错误和跳过均为 0。含累计 139 个新增测试类 1,002 项及 2 个新增目录 HTTP 用例。行 31,381 / 32,488（96.59%），分支 11,838 / 12,986（91.16%），Checkstyle 和 SpotBugs 均为 0。未提交或推送，远端 CI、QA 与业务签收未执行。
- [静态复扫工具](../../tools/quality/MethodAudit.java)统计生产方法 5,175 个，最高分支计数 14、最长 80 行，新增测试方法最长 40 行。全工作树影响检查为 CRITICAL，包含历史多批改动。本机忽略目录 `output/java-review-2026-12-27-06d/` 保存方法缺口 `branches.csv`、新增测试清单 `new-tests.csv`、静态清单 `methods.csv`、套件明细 `suites.csv` 及汇总 `summary.json`。继续优先处理盘点、维修、领用和主数据。

| 包 | 原方法 | 原缺口 | 其余净减少 | 迁出 | 剩余缺口 | 剩余方法 |
|---|---:|---:|---:|---:|---:|---:|
| inventory | 223 | 488 | 280 | 0 | 208 | 136 |
| repair | 166 | 375 | 209 | 0 | 166 | 116 |
| requisition | 100 | 215 | 95 | 0 | 120 | 74 |
| masterdata | 114 | 213 | 89 | 7 | 117 | 88 |
| scrap | 68 | 185 | 88 | 0 | 97 | 52 |
| asset | 153 | 457 | 375 | 0 | 82 | 59 |
| loss | 49 | 127 | 62 | 0 | 65 | 36 |
| assetimport | 61 | 231 | 172 | 0 | 59 | 33 |
| report | 72 | 121 | 56 | 7 | 58 | 50 |
| loan | 49 | 130 | 73 | 0 | 57 | 33 |
| auth | 61 | 108 | 53 | 0 | 55 | 41 |
| reminder | 34 | 83 | 36 | 0 | 47 | 28 |
| attachment | 31 | 78 | 61 | 0 | 17 | 10 |
| transfer | 41 | 76 | 76 | 0 | 0 | 0 |
| inbound | 40 | 86 | 86 | 0 | 0 | 0 |
| targetchange | 10 | 12 | 12 | 0 | 0 | 0 |
| job | 5 | 24 | 24 | 0 | 0 | 0 |
| contract | 2 | 4 | 4 | 0 | 0 | 0 |
| business | 1 | 1 | 1 | 0 | 0 | 0 |
| persistence | 1 | 1 | 1 | 0 | 0 | 0 |
| proxy | 1 | 1 | 1 | 0 | 0 | 0 |
| runtime | 1 | 2 | 2 | 0 | 0 | 0 |

## 第三轮结果

**3,018 → 2,363 → 1,991 → 1,641 个未命中分支。** 15 个包、921 个方法仍有缺口，单个方法最多缺 5 个分支。原来有缺口的 1,283 个方法中，357 个全命中，41 个部分改善，5 个原方法不再含分支，880 个缺口数不变。分支总数因共用逻辑调整而减少 86，缺口减少 1,377，不能将差值全部计为新增测试命中。

- 位置与资产分类使用 [CatalogRules.walkAncestors](../../backend/src/main/java/com/fams/masterdata/CatalogRules.java) 防止上级之间已成环时反复查询。保留原加锁顺序及循环、缺失、停用的不同错误码。[HTTP 回归](../../backend/src/test/java/com/fams/masterdata/IdentityMasterDataHttpTest.java) 在两种目录分别构造 A → B → A，新增下级均收到 409，查库确认未插入，修复测试数据后重新创建成功。仅使用测试专属 MySQL。
- [LossService](../../backend/src/main/java/com/fams/loss/LossService.java) 将返厂、转调拨、转归还和损坏找回共用的校验提取为 requireRecoveryEvidence，保留每种处置条件、事务顺序与原有拒绝码。GitNexus 评级 CRITICAL，直接影响申请与四类执行路径。[边界测试](../../backend/src/test/java/com/fams/loss/RecoveryRouteContractTest.java) 校验时间上下界、实物确认及说明长度。未改变正在查找阶段的独立错误语义。
- 2026-12-27，Temurin 21 和回环 MySQL 独立副本先执行 76 组专项与汇总。增加目录循环用例后按原参数重跑汇总，再在相同生产字节码上选中新增单测补跑 `verify`。各次均退出 0，最终逐文件核对 backend/src 一致。按最终 Surefire XML 去重共 2,041 项（416 项专项、1,625 项汇总），含本批累计 91 个新测试类的 770 项与 2 项新增 HTTP 回归。失败、错误、跳过均为 0。Checkstyle 和 SpotBugs 均为 0，行覆盖 31,156 / 32,487（95.90%），分支覆盖 11,347 / 12,988（87.37%）。数据库清理和残留检查通过。未执行远端 CI、正式 QA 或签收。
- 本机 `output/java-review-2026-12-27-06c/branches.csv` 按方法列出剩余行号、分支数与基线对照。按包统计中的“迁出”只计算不再含分支的原方法，其余提取共用逻辑导致的变化计入净减少。下轮优先处理盘点、维修与资产。

| 包 | 原方法 | 原缺口 | 其余净减少 | 迁出 | 剩余缺口 | 剩余方法 |
|---|---:|---:|---:|---:|---:|---:|
| inventory | 223 | 488 | 207 | 0 | 281 | 155 |
| repair | 166 | 375 | 137 | 0 | 238 | 130 |
| asset | 153 | 457 | 267 | 0 | 190 | 94 |
| masterdata | 114 | 213 | 49 | 7 | 157 | 99 |
| requisition | 100 | 215 | 68 | 0 | 147 | 84 |
| scrap | 68 | 185 | 65 | 0 | 120 | 56 |
| loss | 49 | 127 | 47 | 0 | 80 | 39 |
| loan | 49 | 130 | 60 | 0 | 70 | 36 |
| assetimport | 61 | 231 | 168 | 0 | 63 | 34 |
| report | 72 | 121 | 56 | 7 | 58 | 50 |
| auth | 61 | 108 | 53 | 0 | 55 | 41 |
| attachment | 31 | 78 | 24 | 0 | 54 | 25 |
| reminder | 34 | 83 | 30 | 0 | 53 | 29 |
| transfer | 41 | 76 | 36 | 0 | 40 | 28 |
| inbound | 40 | 86 | 51 | 0 | 35 | 21 |
| targetchange | 10 | 12 | 12 | 0 | 0 | 0 |
| proxy | 1 | 1 | 1 | 0 | 0 | 0 |
| job | 5 | 24 | 24 | 0 | 0 | 0 |
| contract | 2 | 4 | 4 | 0 | 0 | 0 |
| business | 1 | 1 | 1 | 0 | 0 | 0 |
| runtime | 1 | 2 | 2 | 0 | 0 | 0 |
| persistence | 1 | 1 | 1 | 0 | 0 | 0 |

## 第二轮结果

**未覆盖分支 3,018 → 2,363 → 1,991。** 现有 15 个包的 1,000 个方法仍有缺口。相对第五批，281 个目标方法全部命中、28 个部分改善、2 个合并、972 个计数不变。

- [ScrapReviewService](../../backend/src/main/java/com/fams/scrap/ScrapReviewService.java) 的实物确认、说明长度和时间校验由四份合为一份。原报废以单据更新时间为下界，纠正与撤销用创建时间，找回用发现时间。核对上界允许 2 秒偏差、精度为毫秒。缺失证据或时间沿用 400 拒绝。四条流程及其上游控制器评估为 LOW，私有方法未索引。见[四入口测试](../../backend/src/test/java/com/fams/scrap/ScrapExecutionGuardTest.java)。
- 对照第五批，报表删除的 16 个分支含 7 个原缺口，报废合并的 30 个分支含 13 个原缺口，共享校验增加 4 个分支且全部命中。因此 1,027 个缺口的净减少中有 20 个来自合并。按业务用途关联签名变化的私有方法 validatePhysicalEvidence，其余用类名、名称、描述符精确定位。未改变统计范围。
- 本轮补测含[返修交付](../../backend/src/test/java/com/fams/asset/RepairRecipientIntegrityTest.java)、[盘点同步](../../backend/src/test/java/com/fams/inventory/SyncDeclarationGuardTest.java)、[迟到证据](../../backend/src/test/java/com/fams/inventory/LateEvidenceRegistrationTest.java)、[入库验收](../../backend/src/test/java/com/fams/inbound/InboundAcceptanceGuardTest.java)和[领用履约](../../backend/src/test/java/com/fams/requisition/ImmutableDemandChangeTest.java)。第六批累计 65 个新测试类，Maven 定向 586 项全部通过。
- 2026-12-27，在新的隔离副本重新执行 76 组运行态用例及汇总 verify。业务源码在 clean 前固定，汇总前同步新增测试，最终 backend/src 逐文件一致。按 Surefire XML 去重，416 项运行态与 1,439 项汇总共 1,855 项，失败、错误、跳过均为 0。Checkstyle、SpotBugs 均为 0。行 30,998 / 32,509（95.35%），分支 11,041 / 13,032（84.72%）。验证及清理退出 0。未执行远端 CI 或正式验收。明细见本机忽略目录 `output/java-review-2026-12-27-06b/`。

### 第二轮分布（相对第五批）

| 包 | 原方法 | 原缺口 | 其他净减少 | 报表合并消除 | 剩余缺口 | 剩余方法 |
|---|---:|---:|---:|---:|---:|---:|
| inventory | 223 | 488 | 161 | 0 | 327 | 169 |
| repair | 166 | 375 | 79 | 0 | 296 | 145 |
| asset | 153 | 457 | 225 | 0 | 232 | 104 |
| masterdata | 114 | 213 | 19 | 0 | 194 | 108 |
| requisition | 100 | 215 | 46 | 0 | 169 | 88 |
| scrap | 68 | 185 | 53 | 0 | 132 | 57 |
| assetimport | 61 | 231 | 117 | 0 | 114 | 44 |
| loss | 49 | 127 | 22 | 0 | 105 | 44 |
| loan | 49 | 130 | 28 | 0 | 102 | 41 |
| reminder | 34 | 83 | 17 | 0 | 66 | 31 |
| report | 72 | 121 | 56 | 7 | 58 | 50 |
| auth | 61 | 108 | 53 | 0 | 55 | 41 |
| attachment | 31 | 78 | 24 | 0 | 54 | 25 |
| transfer | 41 | 76 | 24 | 0 | 52 | 32 |
| inbound | 40 | 86 | 51 | 0 | 35 | 21 |
| targetchange | 10 | 12 | 12 | 0 | 0 | 0 |
| job | 5 | 24 | 24 | 0 | 0 | 0 |
| proxy | 1 | 1 | 1 | 0 | 0 | 0 |
| persistence | 1 | 1 | 1 | 0 | 0 | 0 |
| business | 1 | 1 | 1 | 0 | 0 | 0 |
| runtime | 1 | 2 | 2 | 0 | 0 | 0 |
| contract | 2 | 4 | 4 | 0 | 0 | 0 |

“其他净减少”含报废合并消除的 13 个原缺口。

## 首轮结果

| 指标 | 第五批 | 第六批首轮 |
|---|---:|---:|
| 分支命中 | 10,056 / 13,074（76.92%） | 10,695 / 13,058（81.90%） |
| 行命中 | 30,656 / 32,522（94.26%） | 30,851 / 32,518（94.87%） |
| 未命中分支 | 3,018 | 2,363 |
| 有缺口的方法（含构造器和 lambda） | 1,283 | 1,092 |

按类、方法名和 JVM 描述符对照，保留方法净补中 648 个分支。两个控制器共删除 16 个重复分支，其中 9 个此前已命中、7 个未命中。因此缺口减少 655，命中数增加 639。189 个原有缺口的方法达到全覆盖，15 个部分改善，2 个重复方法合并，1,077 个缺口计数不变。未变更 JaCoCo 排除、阈值或生成流程。

## 实现与验证

- [封存盘点](../../backend/src/main/java/com/fams/report/SealedInventoryReportController.java)与[异常发现](../../backend/src/main/java/com/fams/report/ExceptionDiscoveryReportController.java)合并至 [ReportWindow](../../backend/src/main/java/com/fams/report/ReportWindow.java)。6 个入口均先校验权限，保留数据库年份范围、左闭右开窗口和最长 366 天。GitNexus 两个原日期方法均为 LOW。整个未提交工作树含历史改动，综合评估 CRITICAL，包含 144 个已跟踪文件。新增测试不依靠索引确认。
- 按《阿里巴巴 Java 开发手册》黄山版第三章的独立、可重复和边界测试要求，用有明确结果的参数组合覆盖异常行为。重点包括[账号权限撤销](../../backend/src/test/java/com/fams/auth/OperationLogRevocationTest.java)、[交接归属消失与锁错配](../../backend/src/test/java/com/fams/requisition/HandoverLockContractTest.java)、[租约失效](../../backend/src/test/java/com/fams/job/DurableJobContractTest.java)、[封存证据](../../backend/src/test/java/com/fams/inventory/SealLineageTest.java)、[报废恢复](../../backend/src/test/java/com/fams/asset/ScrapStockReturnTest.java)和[导入发布](../../backend/src/test/java/com/fams/assetimport/ImportPublicationBoundaryTest.java)。首次回归中交接归属消失路径漏测，增加确定性断言后恢复。
- [集合快照](../../backend/src/test/java/com/fams/architecture/CollectionSnapshotTest.java)检查 90 种记录，保留可空字段与人员交接必需队列的差别，测试外部变更隔离和只读性。反射测试依赖私有签名或记录组件名。[工作簿](../../backend/src/test/java/com/fams/assetimport/WorkbookLimitsTest.java)使用内存 XLSX 实测。模拟的 JDBC 条件写失败、权限变化和租约过期仅证明代码处理行为，未逐场景执行真实并发与数据库回滚。
- 以 JDK 21、Maven 3.9.16、回环监听和隔离 MySQL 执行[仓库验证脚本](../../scripts/verify-d6-03a.py)的 Java 清单。先执行 `rtk ./mvnw -pl backend -Pquality clean test-compile`，再按原标志逐组执行 76 组运行态用例和汇总 verify，退出 0。运行态期间仅同步新增单测。后续新增单测在同一隔离副本按类选择补跑 `verify`，沿用本批相同生产字节码的执行数据，未混入第五批探针。按最终 Surefire XML 去重，416 项运行态和 1,235 项其余测试共 1,651 项，含 43 个测试类的 382 项新增用例。失败、错误和跳过均为 0。Checkstyle、SpotBugs 及分析错误为 0。Compose 清理和资源残留检查退出 0。未执行远端 CI、正式 QA 或业务签收。
- 使用 [MethodAudit](../../tools/quality/MethodAudit.java) 复扫，5,173 个生产方法及构造器，最长 80 行，最大分支计数 14。详单在本机忽略目录 `output/java-review-2026-12-26-06/`，其中 `branches.csv` 包含方法描述符及前后行号与缺口数，`new-tests.csv` 包含测试文件及摘要，`suites.csv` 包含分套件结果。

## 首轮按包复核

| 包 | 原有缺口方法 | 原缺口 | 保留方法净补中 | 合并消除 | 剩余缺口 | 剩余方法 |
|---|---:|---:|---:|---:|---:|---:|
| inventory | 223 | 488 | 100 | 0 | 388 | 179 |
| asset | 153 | 457 | 101 | 0 | 356 | 137 |
| repair | 166 | 375 | 47 | 0 | 328 | 150 |
| masterdata | 114 | 213 | 19 | 0 | 194 | 108 |
| requisition | 100 | 215 | 38 | 0 | 177 | 89 |
| scrap | 68 | 185 | 16 | 0 | 169 | 64 |
| assetimport | 61 | 231 | 117 | 0 | 114 | 44 |
| loss | 49 | 127 | 13 | 0 | 114 | 45 |
| loan | 49 | 130 | 25 | 0 | 105 | 42 |
| auth | 61 | 108 | 19 | 0 | 89 | 57 |
| inbound | 40 | 86 | 6 | 0 | 80 | 35 |
| reminder | 34 | 83 | 9 | 0 | 74 | 32 |
| transfer | 41 | 76 | 13 | 0 | 63 | 35 |
| report | 72 | 121 | 56 | 7 | 58 | 50 |
| attachment | 31 | 78 | 24 | 0 | 54 | 25 |
| persistence | 1 | 1 | 1 | 0 | 0 | 0 |
| targetchange | 10 | 12 | 12 | 0 | 0 | 0 |
| job | 5 | 24 | 24 | 0 | 0 | 0 |
| contract | 2 | 4 | 4 | 0 | 0 | 0 |
| business | 1 | 1 | 1 | 0 | 0 | 0 |
| proxy | 1 | 1 | 1 | 0 | 0 | 0 |
| runtime | 1 | 2 | 2 | 0 | 0 | 0 |
