# Java 第四批审查 · 45 个高分支方法

本批从 2026-12-21 建立清单，12-24 在独立副本复验。开工前核对[第三批受测代码](2026-12-20-java-method-review.md)与当前工作树，手写后端源码与清单一致。Git HEAD 为 `cecd9f66`，包含多批未提交改动的工作树另行核对。本文只描述第四批差异，共涉及 34 个生产 Java 文件和 3 个新测试文件。未改动契约文件、数据库迁移和双端源码。

## 结果与口径

**原 45 个目标均已整改，生产代码复扫没有分支计数达到 15 的方法。** 清单按改动主旨分为 23 项校验分离、12 项规则复用、7 项动作策略、3 项数据处理。下表使用同一份 [JDK 21 清单工具](../../tools/quality/MethodAudit.java)和相同阈值。

| 手写生产源码 | 第三批 | 第四批 |
|---|---:|---:|
| 显式方法和构造器声明 | 5,085 | 5,175 |
| 分支计数至少 15 | 45 | 0 |
| 单个方法最高分支计数 | 41 | 14 |
| 全部方法分支计数之和 | 6,496 | 6,422 |
| 超过 80 行 | 0 | 0 |
| 形参至少 8 个 | 173 | 173 |
| 至少 150 字符的相同方法体组 | 2 | 2 |
| 空 catch / 直接返回空引用的集合方法 | 0 / 0 | 0 / 0 |

15 是本项目沿用的复核阈值。计数涵盖 if、循环、短路表达式、三元表达式、case 和 catch，不能当作圈复杂度或执行覆盖率。依据为《阿里巴巴 Java 开发手册》黄山版 01-(八)7/8、06-(一)1、07-14【推荐】，权限与数据范围按 04-1【强制】复核。生产方法增加了 90 个，多个入口保留业务流程，规则下沉到具名校验、结果记录与领域策略。测试源码仍有 6 个高分支方法，不在这 45 个生产目标内。

第三批保留的两个重复组仍为附件投影和盘点历史列表防御性复制。它们对应不同类型和空值契约，本批未改写。其余高参数量方法仍需按不同业务语义单独判断。

## 关键边界

- [改派快照](../../backend/src/main/java/com/fams/business/ReassignmentSnapshot.java)只比较已锁定和已提交的项目。入库、归还和申领分别保留鉴权、上锁、错误码和审计。原逐项查询清单改成按 ID 建表后逐个移除，平均查找工作量从平方级变为线性，额外空间为线性。重复、缺少、多余、状态或版本不一致均拒绝。数据库返回重复项目时也会拒绝。
- [找回流程](../../backend/src/main/java/com/fams/loss/LossService.java)复用原报告与找回申请的去向、经办人、所有权和资产版本核对。归还和调拨仍先校验经办人再锁业务，留在维修中的资产先锁业务再核经办版本。没有把数据库锁移到事务外。
- [返厂详情](../../backend/src/main/java/com/fams/repair/RepairFactoryService.java)对同一可重复读事务中的实物处理和待收回状态只求值一次。费用可见性、未寄出、已寄出、原件销毁、首次审批和管理权限分别保留。没有跨请求缓存。
- [盘点上报](../../backend/src/main/java/com/fams/inventory/InventoryObservationService.java)先核来源和标识，再核人员、证据和照片作用域。过期只跳过已处置文件的字节检查，仍检查操作者、设备与绑定。时间复核区分不可信锚点、校时后异常与 72 小时过期。
- [附件注册](../../backend/src/main/java/com/fams/attachment/AttachmentRegistry.java)在同一事务下先检查元数据和文件，再持有范围锁读取用量并应用配额。原 SQL 及绑定方式保留。身份过滤器仍按精确公开路径放行，重复的小程序凭证头被拒绝。
- 影响分析覆盖各目标及其所在类型。B11 为 CRITICAL，B06、B27、B30、B32 为 HIGH。B34 所属的 RepairService 也是 HIGH。7 个原索引未解析的方法以源码补核，调用者在本地 decisions.csv 中标出。全工作树变更分析仍为 CRITICAL，包含前三批。GitNexus 未识别新符号不代表低风险。

## 对照与验证

**2026-12-24 本批开发自验通过。** 最终隔离副本的后端生产及测试源码、配置、契约、小程序源码及测试与工作树按字节比对一致。176 份 Surefire 报告共 1,152 项，失败、错误、跳过均为 0。没有重复累计定向复跑。所有 45 个目标都由自动测试实际执行。

| 最终检查 | 结果 |
|---|---|
| 隔离专项 | 76 组 416 项，包含真实 HTTP、MySQL、并发、拒绝、幂等和重启场景。 |
| 汇总验证 | 100 组 736 项，Maven verify 与仓库质量报告核对退出 0。仓库指定必查子集 589 项，已计入总数。 |
| 静态质量 | Checkstyle 0，SpotBugs 0，无分析错误，未修改规则、阈值或豁免。 |
| 生产字节码覆盖 | JaCoCo 行 30,607 / 32,521（94.11%），分支 9,927 / 13,075（75.92%）。 |
| 45 个原入口 | 按源码路径、方法名及行号定位，累计行 1,249 / 1,304，分支 709 / 829。仍有 120 个字节码分支未命中。该统计不含拆出的新方法，完整范围看生产字节码报告。 |

隔离运行使用 JDK 21、Maven 3.9.16、MySQL 8.4.11 和回环监听。按[仓库 Java 清单](../../scripts/verify-d6-03a.py)先执行 `rtk ./mvnw -pl backend -Pquality clean test-compile`，按同一源码和运行标志逐组执行 Maven 依赖属性、JaCoCo prepare-agent、Surefire test，最后按仓库原参数执行 verify 并核对报告。Compose 清理和剩余容器、网络、卷检查退出 0。以下实验在专项总数之外单独记录。临时时间对照样本首轮将可空扫码时间和必填观察时间写反，已纠正样本并完整重跑。

| 检查 | 结果和限制 |
|---|---|
| 定向测试 | `rtk proxy ./mvnw -pl backend -Pquality -Dtest=ReassignmentSnapshotTest,AssetFilterRulesTest,IdentityImportCsvTest,InventoryObservationTimeTest,RepairDetailPolicyTest,LossReportPolicyTest,ScrapWireShapeTest,AssetImportPreflightTest,FamsArchitectureTest test spotbugs:check` 退出 0，51 项全部通过。新增用例覆盖[改派完整性](../../backend/src/test/java/com/fams/business/ReassignmentSnapshotTest.java)、[资产筛选](../../backend/src/test/java/com/fams/asset/AssetFilterRulesTest.java)、[引号与换行](../../backend/src/test/java/com/fams/masterdata/IdentityImportCsvTest.java)。 |
| 动作与时间 | 同一批固定种子输入，分别加载第三批和第四批编译产物。报失、维修、报废动作各 100,000 组，盘点时间 100,000 组，新旧结果逐项一致。临时样本最初把扫码和观察时刻的位置写反，修正构造参数后完整重跑。 |
| 返厂详情 | 从原方法保留动作判断作为对照，模拟查询结果并枚举 4,096 组角色、处理状态、审批、轮次、费用权限和原件状态。9 个动作字段一致。实物处理与待收回的模拟查询合计从 576 次降至 480 次，核对销毁原件的查询条件未放宽。该数字不代表生产吞吐。 |
| 筛选与改派 | 20,000 组筛选对照中 8,811 组合法、11,189 组按同一错误码和消息拒绝。另用 10,000 组锁定项目和乱序、重复、过期提交样本，对照原匹配条件，结果一致。 |
| 导入 | 期初、日常各 12,000 行，分别生成 5,089 和 2,227 行就绪数据、9,983 和 9,775 条错误。结果与错误顺序逐字节一致。10,000 份合成 CSV 文件的内容或拒绝结果一致。 |
| 编译产物 | 原公开类型上的 6,883 条公开或受保护签名均保留，新增 10 条来自共享快照记录。Spring Web 和事务注解取值集合一致。提取、折叠空白后，SQL 字符串和动态片段集合各 1,453 条，相同。静态对照不证明并发时序，运行用例另验。 |
| 独立链路 | `rtk proxy python3 -u scripts/verify-d6-09-clamd.py`、`rtk proxy python3 -u scripts/verify-d6-08.py --restart-linked-import` 均退出 0。真实 ClamAV、HTTP 和 MySQL 联测通过，5 条关联导入发布后跨进程复读，快照不变。 |

在根目录执行 `rtk proxy java tools/quality/MethodAudit.java` 可复扫。工作树本地派生产物位于 `output/java-review-2026-12-23-04/`，含交互清单 index.html、逐项处理 decisions.csv、前后两次方法清单、suites.csv、summary.json、coverage.csv 及 45 项入口覆盖明细 target-coverage.csv。派生产物受仓库忽略规则管理。恢复时按第三批工作树和本批清单回退对应领域的改动，避免覆盖前三批未提交代码。无数据库降级动作。

## 仍需关注

本批仅为 Java 开发自验。未跑完整双端产品门禁、远端 CI、正式 QA、真机或业务签收。下一轮优先补齐盘点封存证据、入库关联、扩展字段和报废处置的拒绝分支。分支计数降到阈值以内不能替代行为覆盖。

## B01 至 B45 逐项记录

评级来自本批开始前的 GitNexus 方法级上游查询。UNKNOWN 表示当时索引不能覆盖该方法，已从源码追踪调用者。每行的数字只统计该入口。全生产源码另行复扫，包含全部新增辅助方法。

| 编号 | 方法 | 分支计数 | 行数 | 影响 | 处理及保留行为 |
|---|---|---:|---:|---|---|
| B01 | [AssetInitialPublicationPort.create](../../backend/src/main/java/com/fams/asset/AssetInitialPublicationPort.java) | 28 → 13 | 55 → 43 | LOW | 分开校验期初来源、编码与名称，独立生成保管与责任人字段，保留编码预留和发布顺序。 |
| B02 | [AssetRepairPort.approvedReturnTarget](../../backend/src/main/java/com/fams/asset/AssetRepairPort.java) | 19 → 4 | 49 → 27 | LOW | 与代收共用原保管状态及借用人核对。审批后另核接收账号及三类主数据版本。 |
| B03 | [AssetRepairPort.proxyReturnTarget](../../backend/src/main/java/com/fams/asset/AssetRepairPort.java) | 18 → 5 | 64 → 47 | LOW | 代收保留员工、组织、账号绑定及部门角色检查，继续区分账号登录能力与代收时的人员资格。 |
| B04 | [AssetService.filters](../../backend/src/main/java/com/fams/asset/AssetService.java) | 29 → 11 | 78 → 46 | LOW | 按筛选字段类型解析引用、日期、文本和布尔值，保留输入顺序及首个失败原因。 |
| B05 | [AssetService.validateExtensions](../../backend/src/main/java/com/fams/asset/AssetService.java) | 18 → 10 | 38 → 25 | LOW | 模板按字段键建索引，重复键仍取首项。单独核对扩展值类型和原日期格式要求。 |
| B06 | [AssetTransferPort.validateTarget](../../backend/src/main/java/com/fams/asset/AssetTransferPort.java) | 28 → 9 | 79 → 33 | HIGH | 区分库内库位与使用人交接，分别校验仓库、人员、组织和部门角色，最后检查实际变化。 |
| B07 | [AssetImportPreflight.initialOpening](../../backend/src/main/java/com/fams/assetimport/AssetImportPreflight.java) | 24 → 7 | 69 → 47 | UNKNOWN | 将遗失核销、厂家留置或销毁、普通处置的期初事实独立判定，保留错误行序。 |
| B08 | [AssetImportPreflight.factoryFacts](../../backend/src/main/java/com/fams/assetimport/AssetImportPreflight.java) | 16 → 7 | 39 → 29 | LOW | 返厂时序和费用规则分离，保留零费用、限额精度、无限额及非法值的不同结果。 |
| B09 | [AssetImportReviewService.decide](../../backend/src/main/java/com/fams/assetimport/AssetImportReviewService.java) | 23 → 7 | 42 → 30 | LOW | 分开处理输入、加锁复核及确认数量，保留双人制、窗口到期和排队条件。 |
| B10 | [InitialImportIssueService.validate](../../backend/src/main/java/com/fams/assetimport/InitialImportIssueService.java) | 17 → 3 | 14 → 5 | LOW | 分组校验来源行号、列名、账号、账龄及时间范围，统一返回原筛选错误。 |
| B11 | [AttachmentRegistry.register](../../backend/src/main/java/com/fams/attachment/AttachmentRegistry.java) | 19 → 0 | 31 → 23 | CRITICAL | 隔离请求元数据、文件大小与摘要和配额检查，范围锁、未删除用量统计和登记仍处于原事务。 |
| B12 | [AccountAdminService.validateAuthorization](../../backend/src/main/java/com/fams/auth/AccountAdminService.java) | 17 → 7 | 46 → 28 | LOW | 角色限制和重复范围仍在外层核对，组织与仓库的互斥规则独立判断，再核对引用版本。 |
| B13 | [AuthRequestFilter.doFilterInternal](../../backend/src/main/java/com/fams/auth/AuthRequestFilter.java) | 16 → 10 | 60 → 46 | LOW | 集中维护五个公开路径，按精确路径匹配。小程序凭证独立验证，PC 写入仍检查 CSRF。 |
| B14 | [MiniBindingService.bind](../../backend/src/main/java/com/fams/auth/MiniBindingService.java) | 21 → 13 | 71 → 62 | LOW | 拆开身份、设备、验证码匹配与账号有效性，保留失败计数、过期校验及幂等重放顺序。 |
| B15 | [MiniBindingService.unbind](../../backend/src/main/java/com/fams/auth/MiniBindingService.java) | 17 → 7 | 48 → 33 | LOW | 在写入事务中重新核验小程序或 PC 身份，保持账户锁顺序、解绑权限和版本控制。 |
| B16 | [InboundReassignmentService.reassign](../../backend/src/main/java/com/fams/inbound/InboundReassignmentService.java) | 17 → 11 | 70 → 67 | LOW | 入库改派使用统一的明细版本快照核对，保留入库专属错误码和锁顺序。 |
| B17 | [InventoryFindingService.resolveInbound](../../backend/src/main/java/com/fams/inventory/InventoryFindingService.java) | 16 → 11 | 29 → 25 | UNKNOWN | 独立核对刷新时的原资产、正式入库关联和入库单，继续拒绝跨观察重复挂接。 |
| B18 | [InventoryLateService.resolveLateCase](../../backend/src/main/java/com/fams/inventory/InventoryLateService.java) | 18 → 12 | 63 → 50 | UNKNOWN | 区分新联复盘和替换复盘的前置状态，保留已有复盘单的终态检查及派生幂等键。 |
| B19 | [InventoryObservationService.validateFacts](../../backend/src/main/java/com/fams/inventory/InventoryObservationService.java) | 41 → 2 | 77 → 16 | LOW | 分开校验采集来源、标识、发现证据、人员范围、未知原因、重复照片和上传范围，过期仍验身份。 |
| B20 | [InventoryObservationTime.evaluate](../../backend/src/main/java/com/fams/inventory/InventoryObservationTime.java) | 15 → 7 | 33 → 22 | LOW | 区分不可信时间锚、校准后异常和过期。集中 5 分钟偏差、2 秒容差、72 小时保留期。 |
| B21 | [InventorySealEvidence.validate](../../backend/src/main/java/com/fams/inventory/InventorySealEvidence.java) | 20 → 13 | 55 → 40 | LOW | 验收版本溯源独立处理，保留正常验收、人工选择、反证处置和封存时限判断。 |
| B22 | [AssetReturnReassignmentService.reassign](../../backend/src/main/java/com/fams/loan/AssetReturnReassignmentService.java) | 17 → 11 | 69 → 66 | LOW | 归还改派与入库、申领共用快照比对，保留归还域接管、版本和资格冲突。 |
| B23 | [AssetReturnService.inspect](../../backend/src/main/java/com/fams/loan/AssetReturnService.java) | 25 → 13 | 75 → 43 | LOW | 将归还验收版本、实物与缺失目标、损坏转修与遗失后续分开处理，保留借用结清顺序。 |
| B24 | [LossReportPolicy.actions](../../backend/src/main/java/com/fams/loss/LossReportPolicy.java) | 29 → 7 | 31 → 16 | UNKNOWN | 分开计算搜寻、认领和确认遗失后的找回动作，保留原处理人、返厂及内部维修限制。 |
| B25 | [LossService.recoverToReturn](../../backend/src/main/java/com/fams/loss/LossService.java) | 17 → 10 | 55 → 42 | LOW | 找回转归还共用用途与版本检查，先验处理人与资产版本再锁定业务，保留借用身份复核。 |
| B26 | [LossService.recoverToTransfer](../../backend/src/main/java/com/fams/loss/LossService.java) | 15 → 8 | 55 → 39 | LOW | 找回转调拨复用同一校验，继续使用调拨专属来源、冻结目标和回执。 |
| B27 | [LossService.recoverToRetainedRepair](../../backend/src/main/java/com/fams/loss/LossService.java) | 21 → 12 | 72 → 57 | HIGH | 返厂与内部维修复用找回用途及锁校验，保持先核原维修经办人、再加锁、后校验处理版本的顺序。 |
| B28 | [BusinessParameterService.validate](../../backend/src/main/java/com/fams/masterdata/BusinessParameterService.java) | 16 → 5 | 41 → 20 | LOW | 时区、工作周与节假日冲突、业务期限和通知阈值分开校验，保留原错误码。 |
| B29 | [IdentityImportParser.records](../../backend/src/main/java/com/fams/masterdata/IdentityImportParser.java) | 16 → 12 | 40 → 32 | LOW | 复用行尾与文件尾的字段收口，保留 CRLF、引号转义、引号内换行、空行及末行行为。 |
| B30 | [NumberAllocationService.reserve](../../backend/src/main/java/com/fams/masterdata/NumberAllocationService.java) | 21 → 10 | 61 → 31 | HIGH | 按顺序锁定有效编号规则、解析分类前缀并推进序列，保留耗尽检查、乐观更新及整批回滚。 |
| B31 | [RepairDetailPolicy.actions](../../backend/src/main/java/com/fams/repair/RepairDetailPolicy.java) | 33 → 11 | 42 → 21 | UNKNOWN | 将待审批、实物办理和返还操作拆成独立结果，保留返厂跟进冻结与可选管理字段。 |
| B32 | [RepairFactoryService.get](../../backend/src/main/java/com/fams/repair/RepairFactoryService.java) | 39 → 5 | 69 → 32 | HIGH | 返厂详情隔离数据脱敏与动作判定。同一事务共用一次处理和待收回资格查询，保留销毁原件检查。 |
| B33 | [RepairFactoryService.verifyReceiptCost](../../backend/src/main/java/com/fams/repair/RepairFactoryService.java) | 16 → 6 | 29 → 22 | UNKNOWN | 分离未授权者的费用保护与有权限者的金额复核，继续拒绝用实物收回改写已核价金额。 |
| B34 | [RepairService.decide](../../backend/src/main/java/com/fams/repair/RepairService.java) | 17 → 9 | 73 → 66 | LOW | 独立校验批准、拒绝和首次返厂范围，保留公开理由与受限费用依据的分离。 |
| B35 | [RequisitionReassignmentService.reassign](../../backend/src/main/java/com/fams/requisition/RequisitionReassignmentService.java) | 17 → 11 | 76 → 71 | LOW | 申领改派复用明细版本检查，仍按原顺序锁定需求、分配与资产，保留申领冲突码。 |
| B36 | [RequisitionService.resolve](../../backend/src/main/java/com/fams/requisition/RequisitionService.java) | 23 → 1 | 41 → 14 | MEDIUM | 区分整单类型与归还日期、单项数量与保管方式、引用解析及申请人范围。 |
| B37 | [ScrapActionPolicy.actions](../../backend/src/main/java/com/fams/scrap/ScrapActionPolicy.java) | 23 → 11 | 39 → 32 | UNKNOWN | 单独判定处置、更正、撤销和找回权限，保留审核只读与已有后续单据的限制。 |
| B38 | [ScrapReadService.catalog](../../backend/src/main/java/com/fams/scrap/ScrapReadService.java) | 21 → 9 | 25 → 20 | LOW | 按更正、撤销、找回划分目录可见性，保留库管处理权限和处置人资格。 |
| B39 | [ScrapReviewService.requestRecovery](../../backend/src/main/java/com/fams/scrap/ScrapReviewService.java) | 16 → 10 | 62 → 47 | LOW | 将核销后的时间、暂存地点、保管人及目标库位校验集中，保留秒级核销下界。 |
| B40 | [ScrapReviewService.decide](../../backend/src/main/java/com/fams/scrap/ScrapReviewService.java) | 30 → 11 | 77 → 45 | LOW | 分离审批输入、锁定附件、驳回恢复和待办分派，保留来源联动与锁转移逻辑。 |
| B41 | [ScrapReviewService.execute](../../backend/src/main/java/com/fams/scrap/ScrapReviewService.java) | 16 → 9 | 80 → 69 | LOW | 普通报废与返厂报废执行共用当前经办人锁，实物证据仍按普通报废规则校验。 |
| B42 | [ScrapReviewService.executeFactory](../../backend/src/main/java/com/fams/scrap/ScrapReviewService.java) | 16 → 9 | 71 → 61 | LOW | 复用执行人锁定，独立核验厂家处置窗口与期初处置时刻，保持凭证授权要求。 |
| B43 | [ScrapReviewService.executeLoss](../../backend/src/main/java/com/fams/scrap/ScrapReviewService.java) | 20 → 9 | 76 → 59 | LOW | 分开检查核销权限和已确认遗失的原始事实，保留返厂、借出和普通资产的关闭路径。 |
| B44 | [ScrapReviewService.completeDisposition](../../backend/src/main/java/com/fams/scrap/ScrapReviewService.java) | 21 → 11 | 77 → 59 | LOW | 处置完成前分开核对请求版本、已批准方式、执行时刻及干净附件，保持待办关闭检查。 |
| B45 | [ScrapViews.request](../../backend/src/main/java/com/fams/scrap/ScrapViews.java) | 16 → 11 | 63 → 57 | LOW | 分离审批投影和执行投影，保留附件证据移除、遗失核销的最小字段和返厂初始证据可见性。 |
