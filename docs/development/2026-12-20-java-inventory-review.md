# 盘点封存、决策和维修跨域接口整改

2026-12-20。本批接续 [12 月 19 日 Java 审查](2026-12-19-java-review.md) 的未提交工作树。Git HEAD 为 `cecd9f66`。统计对照是上一批受测源码，已在开工前比较后端文件。外部 HTTP 契约、表结构和既有封存数据均保持原样。

## 结果

[方法清单工具](../../tools/quality/MethodAudit.java) 扫描生产、测试源码。生产中超过 80 行的方法从 51 降至 46，分支计数至少 15 的方法从 68 降至 63。生产代码的完全相同方法体仍有 34 组。新增的维修接口复用了原服务的实现，形参至少 8 个的生产声明从 168 增至 173，包含与现有签名一致的接口声明。

| 方法 | 行数变化 | 分支计数变化 | 新的职责划分 |
|---|---:|---:|---|
| InventorySealService.seal | 202 → 75 | 20 → 6 | 同步声明例外、日期推进、快照投影、报告持久化 |
| InventoryLateDamageService.decide | 216 → 66 | 37 → 12 | 维修来源、决策写入、待办和回执 |
| InventorySelectionService.decideEvidence | 211 → 77 | 32 → 8 | 维度及版本核对、证据关联、关闭维度、记录处置 |
| InventoryDifferenceService.decide | 192 → 54 | 35 → 4 | 联合主体锁定、调拨状态、发起调拨、写入决策 |
| InventoryDifferenceService.decideRepair | 175 → 70 | 33 → 10 | 复用维修校验与处置写入，保留独立条件校验 |

计数含注解，分支含短路运算符。数值下降说明入口收敛，具体业务判断仍由拆分后的方法负责。依据为黄山版 01-(三)11【推荐】、06-(一)1【推荐】、07-14【推荐】。

## 封存查询和数据兼容

[封存服务](../../backend/src/main/java/com/fams/inventory/InventorySealService.java) 仍在原事务内先复核身份，锁定任务、核对版本和幂等回执，检查证据和同步声明后推进资产日期。审计、报告和回执维持原提交与失败回滚边界。已封存报告继续从冻结记录读取。

[来源仓储](../../backend/src/main/java/com/fams/inventory/InventorySealSourceRepository.java) 用 Spring 命名参数绑定已锁定的 ID，每批不超过 200 个。按项目获取选择历史和未观察历史，按观察获取复核主体、决策、调拨、维修、处置、发现关联及复采。每类查询按关联 ID 及轮次、维度、版本等键明确排序。项目和观察的外层顺序由原列表决定，不取分组容器的迭代顺序。无输入跳过查询，缺少关联仍输出空数组。依据为 04-3【强制】和 05-(二)5【推荐】。

[快照投影](../../backend/src/main/java/com/fams/inventory/InventorySealSnapshots.java) 每批组装、序列化，保留明细文本供原摘要与写入使用。原先部分关系查询缺少显式排序，批量查询依据现有主键和唯一键固定顺序。原有 Map.of 的键迭代顺序不保证跨 JVM 一致。因此保留存储的原文和摘要，不重算旧报告。新用例使用落库文本独立核算项目、证据、同步明细和整份报告的摘要，对照数据库和 HTTP 回执。

### 开发对照实验

同一 JVM、同一 MySQL 连接，用合成临时表对照上批和本批的查询与投影，按会话 Com_select 取差。每组项目数与观察数相等，故查询数由 9 × 行数变为 9 × 向上取整（行数 / 200）。实际通式为 2 × 项目批数 + 7 × 观察批数。两组样本均有缺失关联，第二组另有一对多关联。下列耗时和堆数字取后一组的单次运行。

| 项目数 / 观察数 | 原查询数 | 新查询数 | 明细原文 | 耗时 ms（前 → 后） | 堆内存池峰值之和 KiB（前 → 后） |
|---|---:|---:|---|---:|---:|
| 0 / 0 | 0 | 0 | 一致 | 0 → 0 | 12,306 → 12,356 |
| 2 / 2 | 18 | 9 | 一致 | 172 → 32 | 22,686 → 14,629 |
| 200 / 200 | 1,800 | 9 | 一致 | 2,831 → 104 | 35,250 → 36,097 |
| 201 / 201 | 1,809 | 18 | 一致 | 1,985 → 70 | 36,923 → 39,154 |
| 401 / 401 | 3,609 | 27 | 一致 | 5,178 → 148 | 51,144 → 50,371 |

只统计快照组装中的九类读取，不含带锁的证据核验、日期更新、逐条持久化、网络和事务提交。临时表模拟字段和索引，不含全套业务约束。堆峰值为各内存池的独立峰值之和，不能据此认定内存一定降低。真实表、权限和事务由 HTTP 回归另外验证。

## 维修联动的边界

[盘点维修决策](../../backend/src/main/java/com/fams/inventory/InventoryRepairDecision.java) 共用发现时刻精度与未来时间校验、照片解析、创建、关联、进度读取和错误映射。普通损坏保留原始故障描述、证据及调用方幂等键。迟到损坏强制保留原照片、使用去首尾空白的文本和独立的派生键。普通损坏只在刷新时按维修终态更新复核状态。两个入口的锁顺序、权限判断与审计均保留在原服务。

报失注入 [内部维修接口](../../backend/src/main/java/com/fams/repair/InternalRepairLossPort.java) 和 [返厂维修接口](../../backend/src/main/java/com/fams/repair/FactoryRepairLossPort.java)。报废申请、期初报废和复核注入 [维修报废接口](../../backend/src/main/java/com/fams/repair/RepairScrapPort.java)。17 个方法均沿用原实现上的 MANDATORY 事务传播。保留原嵌套记录类型，报废模块仍引用相关数据类型。用 javap 对照可见方法，三个公开服务构造器的形参改为接口，另有一个包内构造器同样调整。外部若有直接构造服务的已编译调用方，需随本次源码重编。仓库内未找到这四类服务的直接构造调用。

GitNexus 的上游检查将 RepairService、factoryLossScrap 和 resumeAfterLoss 标记为 HIGH。涉及报失后的原单恢复、返厂核销、报废和调拨。整体未提交变更为 CRITICAL，包含上批改动。新符号不在原索引中，另以受测源码、编译、构造器边界和运行用例核对。未将索引缺失当作低风险。

## 验证与剩余事项

本批开发自验通过。独立副本的源码、测试、配置和契约已与工作树比对。JDK 21、Maven 3.9.16、隔离 MySQL 8.4.11。169 份 Surefire 报告合计 1,137 项，失败、错误、跳过均为 0。未累计重复执行次数。

| 检查 | 实测结果 |
|---|---|
| 盘点定向回归 | 先执行 114 项单元和架构测试、9 组 135 项盘点运行用例，退出 0。覆盖双人竞争、封存与补传竞争、权限撤销、审计失败回滚、丢失回复和原单复读。 |
| 最终副本专项 | 按 [仓库 Java 检查清单](../../scripts/verify-d6-03a.py) 依次执行 76 组 416 项，退出 0。包含盘点封存 14 项、盘点复核 24 项、迟到损坏 8 项、维修来源 9 项、报失 46 项、返厂 47 项和报废 18 项。 |
| 最终汇总 | 其余 93 份报告 721 项，含 11 项新增用例。Maven verify 和仓库报告检查均退出 0。指定必查子集 589 项。Checkstyle、SpotBugs 均为 0。JaCoCo 行覆盖 30,420 / 32,395（93.90%），分支 10,031 / 13,258（75.66%）。隔离 Compose 清理及残留核对退出 0。 |
| 边界和工具 | 单独 JDK 21 清单检查及 `git diff --check` 退出 0。初次编译出现无用导入和泛型推断失败，已修正。临时对照表初版漏建维度列，补列后重新执行，失败运行未计入实验结果。 |

复现时在独立副本使用 `scripts/verify-d6-03a.py` 的隔离环境和 `verify_java_quality` 所列运行标志。此次先执行 `rtk ./mvnw -pl backend -Pquality clean test-compile`，组间复用同一批编译产物，逐组执行 Maven dependency:properties、jacoco:prepare-agent 和 surefire:test。最后按仓库原参数执行 `verify` 并核对测试、覆盖率和静态报告。各组清单、脱敏汇总和分方法覆盖记录见本地输出的 suites.csv、summary.json、coverage.csv。发现关联投影 findingLinkSnapshot 在本次 JaCoCo 汇总中未命中，另由 MySQL 合成对照覆盖。未将合成样本算入 HTTP 用例。

- 测试入口包括 [跨批及乱序分组](../../backend/src/test/java/com/fams/inventory/InventorySealSnapshotsTest.java)、[维修差异规则](../../backend/src/test/java/com/fams/inventory/InventoryRepairDecisionTest.java)、[维修调用与事务约束](../../backend/src/test/java/com/fams/architecture/RepairPortBoundaryTest.java) 以及 [封存 HTTP、落库、幂等和恢复](../../backend/src/test/java/com/fams/auth/InventorySealHttpRuntimeCase.java)。
- 本地派生清单位于 `output/java-review-2026-12-20/`，含离线 `index.html`、上批与本批方法 CSV、查询实验记录及脱敏测试摘要。可用 `rtk proxy java tools/quality/MethodAudit.java` 复查当前方法。仓库忽略 output 下的派生产物。
- 仍有维修 20、盘点 13、申领 7、资产 2、入库、报失、报废和调拨各 1 个超过 80 行的生产方法。下批可优先核对 InventoryObservationService.submit、InventoryFindingService.decide、InventorySelectionService.select 的并发、回执和拒绝路径。带锁的逐项检查与逐条写入仍需单独性能评估。
- 本批无数据库迁移。恢复时按本次范围成组还原封存、盘点决策和维修接口及其调用方，保留上批和他人改动。未执行完整双端产品门禁、远端 CI、正式 QA、真机和业务签收。
