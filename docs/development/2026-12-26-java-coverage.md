# Java 第五批审查 · 120 个未覆盖分支

2026-12-24 至 12-26，沿用[第四批 45 个入口](2026-12-24-java-branch-review.md)和 B01～B45 编号。基线为 `cecd9f66` 上第四批已测工作树。本批改动限于 2 个生产文件、14 个新增测试类、1 个报废共用测试夹具和既有小程序 HTTP 测试，另同步审查记录。未更改 OpenAPI、数据库结构、客户端、覆盖率门槛或排除项。

## 结果

**45 个入口的未命中分支从 120 降为 0。** 原先 36 个入口有缺口，9 个保持完整。补测命中 119 个分支，B04 合并一条无法用现存枚举触发的默认路径。分母减少 1，未伪造枚举值或排除代码。

| 指标 | 第四批 | 第五批 |
|---|---:|---:|
| 45 个入口的分支 | 709 / 829 | 828 / 828（100%） |
| 45 个入口的行 | 1,249 / 1,304 | 1,299 / 1,305（99.54%） |
| 全后端 JaCoCo 分支 | 9,927 / 13,075 | 10,056 / 13,074（76.92%） |
| 全后端 JaCoCo 行 | 30,607 / 32,521 | 30,656 / 32,522（94.26%） |

全后端还有 3,018 个未命中分支，均在本次目标方法之外。B12 和 B21 另有 3 个与入口共用源码行的 lambda 分支，本批也全部命中，未计入 120。B21 的 6 行未命中均为 `InventorySealEvidence.validate` 调用 `fail` 的位置（75、78、84、89、97、108 行）。该辅助方法直接抛出异常，JaCoCo 记录了 26/26 条判断分支和辅助方法内的抛出行，未将这 6 个调用点标为已覆盖。第 94 行无匹配观察记录时构造异常的独立 lambda 也没有行命中。

## 两处生产调整

- [AssetService.filters](../../backend/src/main/java/com/fams/asset/AssetService.java) 的直接调用方是列表查询和导出。第四批枚举已逐项匹配，`UNKNOWN` 显式抛错，编译器仍为 switch 生成一条没有现存枚举值可触发的默认边。改为用 `default` 拒绝所有未支持字段，保留 `ASSET_FILTER_INVALID` 和 400。该方法从 15 个分支变为 14 个，原合法字段、组合、未知参数及未指定盘点截止日的行为由 [AssetFilterRulesTest](../../backend/src/test/java/com/fams/asset/AssetFilterRulesTest.java) 回归。
- [MiniBindingService.bind](../../backend/src/main/java/com/fams/auth/MiniBindingService.java) 由 `miniVerifyBinding` 调用。初查到账号后，原加锁查询在零行时由 JDBC 抛异常，无法进入原空值分支。现按挑战主键查询列表，空结果沿用 400 拒绝。完成记录的绑定 ID 在 [V18](../../backend/src/main/resources/db/migration/d6_04/V18__create_mini_binding_challenges.sql) 可空，重放时改用空安全比较，缺失或不一致均返回 409。保留先锁账号再锁验证记录、有效身份校验、限流和事务边界。

GitNexus 上游分析中，这两处方法均为 LOW，AssetService 类为 MEDIUM。调拨目标校验、编号预留和返厂详情为 HIGH，仅增加测试。新增测试符号没有现成索引，按源码与运行结果核对。

全工作树的 `detect_changes(scope="all")` 返回 CRITICAL，涉及历次累积的 142 个已跟踪文件、598 个变更符号和 160 条流程。该统计没有列全未跟踪文件。本轮范围通过第四批和本批受测副本逐文件对照确认。

## 验证边界

依据《阿里巴巴 Java 开发手册》黄山版第三章 1～4、9、11，使用独立测试数据、可重复的时间输入、边界及错误路径断言。对六个内部校验或决策入口使用 Spring 反射工具，另用封存摘要构造一致的历史证据。此类测试依赖方法签名。业务入口测试优先检查错误码、收据和后续写操作。

- 定向验证使用回环 HTTP 和隔离 MySQL，执行 `rtk ./mvnw -pl backend -Pquality -Dd6.04.runtime=true '-Dtest=*BranchTest,MiniBindingHttpTest,AssetFilterRulesTest' test`。135 项通过，退出 0。其中 116 项为新单测，另有 16 项绑定 HTTP 和 3 项筛选回归。定向结果与汇总重叠，不重复计数。
- [新增 HTTP 用例](../../backend/src/test/java/com/fams/auth/MiniBindingHttpTest.java) 在测试账号绑定成功后将完成记录的关联置空。相同请求重放返回 `409 MINI_BINDING_CONFLICT`，查库仍只有原 ID 对应的有效绑定。短信、微信为测试替身。锁前记录消失、插入后读取为空、条件更新零行等由模拟依赖触发，未实测这些竞态的数据库调度或逐项回滚。
- 全量开发自验按[仓库 Java 验证清单](../../scripts/verify-d6-03a.py)的 `verify_java_quality` 参数执行。Temurin 21.0.13.1、Maven 3.9.16、回环监听和独立 MySQL。先 `rtk ./mvnw -pl backend -Pquality clean test-compile`，按清单逐组执行依赖属性、JaCoCo prepare-agent、Surefire test，再按原参数执行 verify。运行态分组期间同步新增单测文件，在汇总前复核整个 backend/src 与工作树一致。沿用仓库对真实 ClamAV 专项的独立安排。
- [MethodAudit](../../tools/quality/MethodAudit.java) 复扫 5,175 个生产方法及构造器，最长 80 行，最高分支计数 14，空 catch 和直接返回空引用的集合方法均为 0。该静态计数和 JaCoCo 指标分别统计。

- 对照实验只替换 `MiniBindingService.java`，在旧实现执行相同 HTTP 用例 `incompleteReplayReceiptReturnsConflictAndPreservesActiveBinding`，预期 409 实得 500，退出 1。最终实现该用例通过。早期副本以旧绑定实现运行新测试也退出 1，4 项绑定单测失败，涉及 JDBC 模拟接口差异，未把这 4 项当作线上缺陷或计入最终结果。所有实验各用独立数据库。

最终副本 76 组运行态用例 416 项、汇总 853 项，按 Surefire XML 共 1,269 项，失败、错误、跳过均为 0。Checkstyle、SpotBugs 及其分析错误均为 0。构建、报告校验、Compose 清理和资源残留检查退出 0。独立副本仅用于开发自验，未执行远端 CI、正式 QA、真机或业务签收。

## 逐项复核

用第四批源码路径、方法名和声明行区间在 JaCoCo XML 定位方法，再按同一类名、方法名和 JVM 描述符匹配最终报告的 method 级 BRANCH 计数。B25、B26 有重载，分别选第四批第 1652、1776 行的实现。B11 无分支，仅核对行覆盖。分离统计 lambda，避免按源码行汇总重复计算。表中链接指向主要补测文件，未增加测试的 9 项沿用现有回归。

| 编号 | 方法 | 第四批命中 | 本批命中 | 核对场景 |
|---|---|---:|---:|---|
| B01 | [AssetInitialPublicationPort.create](../../backend/src/main/java/com/fams/asset/AssetInitialPublicationPort.java) | 27/30 | 30/30 | 期初无编码时预留，插卡后按预留 ID 核销。 [测试](../../backend/src/test/java/com/fams/asset/AssetBoundaryBranchTest.java) |
| B02 | [AssetRepairPort.approvedReturnTarget](../../backend/src/main/java/com/fams/asset/AssetRepairPort.java) | 5/8 | 8/8 | 审批交付同时校验原生命周期、保管类型、借用人及库位类型。 [测试](../../backend/src/test/java/com/fams/asset/AssetBoundaryBranchTest.java) |
| B03 | [AssetRepairPort.proxyReturnTarget](../../backend/src/main/java/com/fams/asset/AssetRepairPort.java) | 6/10 | 10/10 | 代收拒绝更换借用人、非使用中来源和仓库库位。 [测试](../../backend/src/test/java/com/fams/asset/AssetBoundaryBranchTest.java) |
| B04 | [AssetService.filters](../../backend/src/main/java/com/fams/asset/AssetService.java) | 14/15 | 14/14 | 未知字段拒绝保留 400 错误码，编译器兜底与 UNKNOWN 合并。 [测试](../../backend/src/test/java/com/fams/asset/AssetFilterRulesTest.java) |
| B05 | [AssetService.validateExtensions](../../backend/src/main/java/com/fams/asset/AssetService.java) | 13/20 | 20/20 | 空扩展免查库，拒绝缺失分类、异常模板、未知键和空值，重复键遵循首个定义。 [测试](../../backend/src/test/java/com/fams/asset/AssetBoundaryBranchTest.java) |
| B06 | [AssetTransferPort.validateTarget](../../backend/src/main/java/com/fams/asset/AssetTransferPort.java) | 15/18 | 18/18 | 缺少版本、库存与保管方式冲突、未知保管方式在加锁前拒绝。 [测试](../../backend/src/test/java/com/fams/asset/AssetBoundaryBranchTest.java) |
| B07 | [AssetImportPreflight.initialOpening](../../backend/src/main/java/com/fams/assetimport/AssetImportPreflight.java) | 15/16 | 16/16 | 区分未填和不支持的维修前状态。 [测试](../../backend/src/test/java/com/fams/assetimport/ImportReviewBranchTest.java) |
| B08 | [AssetImportPreflight.factoryFacts](../../backend/src/main/java/com/fams/assetimport/AssetImportPreflight.java) | 7/14 | 14/14 | 返厂轮次缺失或非法，接修和寄出时间缺失或倒置。 [测试](../../backend/src/test/java/com/fams/assetimport/ImportReviewBranchTest.java) |
| B09 | [AssetImportReviewService.decide](../../backend/src/main/java/com/fams/assetimport/AssetImportReviewService.java) | 12/14 | 14/14 | 关闭窗口、恰好到期及已过期均不可提交导入任务。 [测试](../../backend/src/test/java/com/fams/assetimport/ImportReviewBranchTest.java) |
| B10 | [InitialImportIssueService.validate](../../backend/src/main/java/com/fams/assetimport/InitialImportIssueService.java) | 3/6 | 6/6 | 页码、行号和天数越界在查询前拒绝。 [测试](../../backend/src/test/java/com/fams/assetimport/ImportReviewBranchTest.java) |
| B11 | [AttachmentRegistry.register](../../backend/src/main/java/com/fams/attachment/AttachmentRegistry.java) | 无分支 | 无分支 | 原方法无分支，核对原有行覆盖。 |
| B12 | [AccountAdminService.validateAuthorization](../../backend/src/main/java/com/fams/auth/AccountAdminService.java) | 7/10 | 10/10 | 系统管理员不能获授业务范围或敏感字段，另验过期组织版本。 [测试](../../backend/src/test/java/com/fams/auth/AuthorizationBranchTest.java) |
| B13 | [AuthRequestFilter.doFilterInternal](../../backend/src/main/java/com/fams/auth/AuthRequestFilter.java) | 12/14 | 14/14 | 区分授权拒绝与其他拒绝的审计事件，核对响应状态和错误码。 [测试](../../backend/src/test/java/com/fams/auth/AuthorizationBranchTest.java) |
| B14 | [MiniBindingService.bind](../../backend/src/main/java/com/fams/auth/MiniBindingService.java) | 21/26 | 26/26 | 验证记录消失、重放关联异常、重复绑定和写入后读不到记录。 [测试](../../backend/src/test/java/com/fams/auth/MiniBindingBranchTest.java) |
| B15 | [MiniBindingService.unbind](../../backend/src/main/java/com/fams/auth/MiniBindingService.java) | 12/14 | 14/14 | 缺少绑定、版本过期或绑定已换时不执行撤销。 [测试](../../backend/src/test/java/com/fams/auth/MiniBindingBranchTest.java) |
| B16 | [InboundReassignmentService.reassign](../../backend/src/main/java/com/fams/inbound/InboundReassignmentService.java) | 19/22 | 22/22 | 禁用、初始密码、原处理人及所有权版本冲突。 [测试](../../backend/src/test/java/com/fams/inbound/InboundReassignmentBranchTest.java) |
| B17 | [InventoryFindingService.resolveInbound](../../backend/src/main/java/com/fams/inventory/InventoryFindingService.java) | 15/22 | 22/22 | 入库关联缺项、版本过期、重复占用、撤销及验收状态组合。 [测试](../../backend/src/test/java/com/fams/inventory/InventoryDecisionBranchTest.java) |
| B18 | [InventoryLateService.resolveLateCase](../../backend/src/main/java/com/fams/inventory/InventoryLateService.java) | 16/22 | 22/22 | 迟到处置拒绝多余复盘数据、未关联任务和未知方式。 [测试](../../backend/src/test/java/com/fams/inventory/InventoryDecisionBranchTest.java) |
| B19 | [InventoryObservationService.validateFacts](../../backend/src/main/java/com/fams/inventory/InventoryObservationService.java) | 4/4 | 4/4 | 原有盘点事实校验完整回归。 |
| B20 | [InventoryObservationTime.evaluate](../../backend/src/main/java/com/fams/inventory/InventoryObservationTime.java) | 11/14 | 14/14 | 72 小时保留期及正负 2 秒容差边界。 [测试](../../backend/src/test/java/com/fams/inventory/InventoryDecisionBranchTest.java) |
| B21 | [InventorySealEvidence.validate](../../backend/src/main/java/com/fams/inventory/InventorySealEvidence.java) | 17/26 | 26/26 | 封存复核状态、未观察原因、过期与重复记录、选中版本和反证处置。 [测试](../../backend/src/test/java/com/fams/inventory/SealEvidenceBranchTest.java) |
| B22 | [AssetReturnReassignmentService.reassign](../../backend/src/main/java/com/fams/loan/AssetReturnReassignmentService.java) | 20/22 | 22/22 | 归还改派拒绝不合格账号、过期所有权及同一处理人。 [测试](../../backend/src/test/java/com/fams/loan/ReturnDecisionBranchTest.java) |
| B23 | [AssetReturnService.inspect](../../backend/src/main/java/com/fams/loan/AssetReturnService.java) | 25/26 | 26/26 | 关闭借用更新为零时不再释放或完成归还。 [测试](../../backend/src/test/java/com/fams/loan/ReturnDecisionBranchTest.java) |
| B24 | [LossReportPolicy.actions](../../backend/src/main/java/com/fams/loss/LossReportPolicy.java) | 23/26 | 26/26 | 报失待审动作按申请人、管理员与照片能力判断，核查核实中的处理人。 [测试](../../backend/src/test/java/com/fams/loss/LossActionBranchTest.java) |
| B25 | [LossService.recoverToReturn](../../backend/src/main/java/com/fams/loss/LossService.java) | 20/20 | 20/20 | 原有找回转归还回归。 |
| B26 | [LossService.recoverToTransfer](../../backend/src/main/java/com/fams/loss/LossService.java) | 16/16 | 16/16 | 原有找回转调拨回归。 |
| B27 | [LossService.recoverToRetainedRepair](../../backend/src/main/java/com/fams/loss/LossService.java) | 24/24 | 24/24 | 原有保留维修关联回归。 |
| B28 | [BusinessParameterService.validate](../../backend/src/main/java/com/fams/masterdata/BusinessParameterService.java) | 7/10 | 10/10 | 缺少快照、工作周为空、假日和调休日期重叠。 [测试](../../backend/src/test/java/com/fams/masterdata/MasterDataBranchTest.java) |
| B29 | [IdentityImportParser.records](../../backend/src/main/java/com/fams/masterdata/IdentityImportParser.java) | 25/26 | 26/26 | 独立 CR 分行，保留下一行首字符及行号。 [测试](../../backend/src/test/java/com/fams/masterdata/MasterDataBranchTest.java) |
| B30 | [NumberAllocationService.reserve](../../backend/src/main/java/com/fams/masterdata/NumberAllocationService.java) | 18/20 | 20/20 | 无前缀与空前缀共享命名空间，预留插入零行抛写冲突。 [测试](../../backend/src/test/java/com/fams/masterdata/MasterDataBranchTest.java) |
| B31 | [RepairDetailPolicy.actions](../../backend/src/main/java/com/fams/repair/RepairDetailPolicy.java) | 30/32 | 32/32 | 维修改派同时要求业务锁与处理人。 [测试](../../backend/src/test/java/com/fams/repair/RepairDecisionBranchTest.java) |
| B32 | [RepairFactoryService.get](../../backend/src/main/java/com/fams/repair/RepairFactoryService.java) | 13/14 | 14/14 | 证据存储缺席时不可添加照片，费用保持隐藏。 [测试](../../backend/src/test/java/com/fams/repair/RepairDecisionBranchTest.java) |
| B33 | [RepairFactoryService.verifyReceiptCost](../../backend/src/main/java/com/fams/repair/RepairFactoryService.java) | 10/12 | 12/12 | 拒绝不支持的实物结论和无权核价。 [测试](../../backend/src/test/java/com/fams/repair/RepairDecisionBranchTest.java) |
| B34 | [RepairService.decide](../../backend/src/main/java/com/fams/repair/RepairService.java) | 20/20 | 20/20 | 原有维修审批回归。 |
| B35 | [RequisitionReassignmentService.reassign](../../backend/src/main/java/com/fams/requisition/RequisitionReassignmentService.java) | 20/22 | 22/22 | 领用改派拒绝不合格账号、过期所有权及同一处理人。 [测试](../../backend/src/test/java/com/fams/requisition/RequisitionReassignmentBranchTest.java) |
| B36 | [RequisitionService.resolve](../../backend/src/main/java/com/fams/requisition/RequisitionService.java) | 2/2 | 2/2 | 原有领用解析回归。 |
| B37 | [ScrapActionPolicy.actions](../../backend/src/main/java/com/fams/scrap/ScrapActionPolicy.java) | 42/42 | 42/42 | 原有报废动作判定回归。 |
| B38 | [ScrapReadService.catalog](../../backend/src/main/java/com/fams/scrap/ScrapReadService.java) | 21/22 | 22/22 | 能查看单据不等于可查询处理目录。 [测试](../../backend/src/test/java/com/fams/scrap/ScrapDecisionBranchTest.java) |
| B39 | [ScrapReviewService.requestRecovery](../../backend/src/main/java/com/fams/scrap/ScrapReviewService.java) | 17/20 | 20/20 | 普通发起人、单据和版本、遗失核销处置状态校验。 [测试](../../backend/src/test/java/com/fams/scrap/ScrapDecisionBranchTest.java) |
| B40 | [ScrapReviewService.decide](../../backend/src/main/java/com/fams/scrap/ScrapReviewService.java) | 25/26 | 26/26 | 维修来源缺少原处理人时驳回保留恢复任务和锁。 [测试](../../backend/src/test/java/com/fams/scrap/ScrapDecisionBranchTest.java) |
| B41 | [ScrapReviewService.execute](../../backend/src/main/java/com/fams/scrap/ScrapReviewService.java) | 12/18 | 18/18 | 实物来源、权属、批准方式、保管人、过期日期和默认 30 日截止。 [测试](../../backend/src/test/java/com/fams/scrap/ScrapDecisionBranchTest.java) |
| B42 | [ScrapReviewService.executeFactory](../../backend/src/main/java/com/fams/scrap/ScrapReviewService.java) | 15/20 | 20/20 | 返厂来源、权属、处置证据及批准方式，核对借用终止参数。 [测试](../../backend/src/test/java/com/fams/scrap/ScrapDecisionBranchTest.java) |
| B43 | [ScrapReviewService.executeLoss](../../backend/src/main/java/com/fams/scrap/ScrapReviewService.java) | 14/18 | 18/18 | 核销时缺少返厂证据或维修、轮次、处理人不匹配则中止。 [测试](../../backend/src/test/java/com/fams/scrap/ScrapDecisionBranchTest.java) |
| B44 | [ScrapReviewService.completeDisposition](../../backend/src/main/java/com/fams/scrap/ScrapReviewService.java) | 15/22 | 22/22 | 处置人、时间精度、操作员变更、处置或待办更新行数异常。 [测试](../../backend/src/test/java/com/fams/scrap/ScrapDispositionBranchTest.java) |
| B45 | [ScrapViews.request](../../backend/src/main/java/com/fams/scrap/ScrapViews.java) | 24/24 | 24/24 | 原有报废视图回归。 |
