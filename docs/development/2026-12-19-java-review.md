# Java 全方法审查与整改记录

2026-12-19，基线 `cecd9f66`，受测对象为本地工作树。此次按《阿里巴巴 Java 开发手册》黄山版与项目协作规则检查后端。覆盖手写生产和测试源、MyBatis XML、SQL 迁移，以及涉及的 HTTP 和小程序调用。OpenAPI 生成物只参与构建和兼容性验证。没有调整对外契约、既有迁移、数据或业务验收状态。

## 核心结果

本批完成开发自验。隔离 Java 回归 166 份 Surefire 报告共 1,126 项，失败、错误、跳过各 0。Checkstyle、SpotBugs 均为 0，累计行覆盖率 93.91%，分支覆盖率 75.59%。生产代码重复体涉及方法减少 49 个。剩余热点和验证范围见下文。

| 指标 | 基线 | 整改后 |
|---|---:|---:|
| 生产 Java 文件 / 方法及构造器声明 | 569 / 4,954 | 578 / 4,928 |
| 测试 Java 文件 / 方法及构造器声明 | 183 / 2,639 | 191 / 2,664 |
| 生产完全相同的方法体组 / 涉及方法 | 45 / 127 | 34 / 78 |
| 生产跨度超过 80 行 | 54 | 51 |
| 生产分支计数至少 15 | 67 | 68 |
| 生产形参至少 8 个 | 168 | 168 |
| 生产空 catch / 直接返回空引用的集合方法 | 7 / 1 | 0 / 0 |
| 使用线程池工厂的生产 / 测试位置 | 1 / 39 | 0 / 0 |

后端共 7,593 条显式声明，整改后 7,592 条。独立的清单工具位于 tools 下，另行编译和样例校验。全部后端方法经过静态检查。人工语义复核集中在高风险调用链、重复实现与异常路径。没有对每个声明逐行人工签字。存量命名、样式和推荐项未全量改写。分支计数达到阈值的方法多了 1 个，原因包括将权限规则从组装流程独立出来，复杂的业务判定仍需单独维护。

### 复查方法

在仓库根目录用 JDK 21 执行下列命令。命令输出只含路径、方法定位和统计项。另一个检出目录可以作为最后一个参数传入。

```sh
rtk proxy java tools/quality/MethodAudit.java
```

[清单工具](../../tools/quality/MethodAudit.java)分别解析 `backend/src/main/java` 和 `backend/src/test/java`。每条记录对应一个显式方法或构造器，含接口声明，不含编译器合成方法。重载用文件和起止行定位。无方法的枚举、接口和记录类型仍计入扫描文件数。方法跨度含注解和注释，因此只用于筛选。分支计数覆盖 if、循环、case、三元、短路与 catch，包含 lambda，排除局部类的方法。该数字不代表圈复杂度或 JaCoCo 分支覆盖率。

同一源码集内，JDK 语法树还原后的方法体至少 150 字符且完全相同才分为一组。组号只在一次输出中有效。不同契约中的相同实现可能需要独立保留。空 catch 按有无语句判断，集合检查仅识别列出的泛型集合顶层类型和方法体中的直接空引用返回，无法证明动态路径永不返回空引用。脚本还用小型接口、lambda 与重复实现样本校验了计数和生产、测试分组隔离。

## 整改范围与依据

| 业务边界 | 调整 | 保留与验证 |
|---|---|---|
| 附件扫描 | [ClamdScanner](../../backend/src/main/java/com/fams/attachment/ClamdScanner.java) 每实例复用一个具名定时线程，扫描结束取消并移除截止任务，关闭后拒绝新扫描。拆开发送、读回与超时处理。01-(七)2～4、02-(二)4/6【强制】 | 不接管调用方的输入流。保留网络写阻塞超时、响应大小上限与失败隔离。真实 ClamAV、MySQL、HTTP 测试覆盖正常、感染和停服。另在回环套接字并发验证 20 次正常响应和 1 次超时。 |
| 附件错误 | [AttachmentErrorResponses](../../backend/src/main/java/com/fams/attachment/AttachmentErrorResponses.java) 复用入库、盘点、代办附件的六类错误映射。04-2【强制】、07-14【推荐】 | 各域保留 advice 范围和优先级，日志改为请求 ID、错误码和异常类型，避免原路径、原始错误消息。 |
| 身份与参数 | 登录和改密的会话替换复用幂等注销，处理并发失效。资产三处解析归入 [AssetIds](../../backend/src/main/java/com/fams/asset/AssetIds.java)，入库引用错误直接转业务异常。02-(二)4、04-1【强制】 | 保留合法十进制形式、资产 404 和入库 400。补充并发注销替身、空值、负数、越界测试。 |
| 主数据 | [CatalogWrites](../../backend/src/main/java/com/fams/masterdata/CatalogWrites.java) 承接分类、品牌、厂商、仓库、位置的幂等回放、回执和审计。[CatalogRules](../../backend/src/main/java/com/fams/masterdata/CatalogRules.java) 复用校验与编码规范化，编号规则仅复用同义校验。06-(一)1、07-14【推荐】 | 服务持有原事务边界，资源类型仍由各域指定。保留摘要冲突、24 小时有效期、单行写入断言、说明字段空白和原错误码。 |
| 盘点 | [InventoryReviewAccess](../../backend/src/main/java/com/fams/inventory/InventoryReviewAccess.java) 集中 8 个服务的管理员再验证及其中 4 个服务的任务可见性，5 处复用摘要计算。04-1【强制】、07-14【推荐】 | 先复核身份再锁任务。迟到证据保持独立可见性，复核冲突检查保留共享锁与原匹配范围。 |
| 导入 | [AssetImportPreflight](../../backend/src/main/java/com/fams/assetimport/AssetImportPreflight.java) 按批建立编码和分范围的启用名称索引，分离期初事实、日常入库与保管位置。01-(三)11、07-14【推荐】 | 首个编码匹配仍优先，禁用编码不回退到名称。错误行继续占用标识，保留行序、错误序和仓库范围。 |
| 回滚与协作 | [导入执行仓储](../../backend/src/main/java/com/fams/assetimport/AssetImportExecutionRepository.java) 使用命名参数绑定资产列表。维修协作的数量统计、重复邀请与意见附件检查移入仓储，四处存在性判断只取首行。04-3【强制】、05-(三)、06-(一)1【推荐分层】 | 保留每批 500 个资产、同批初始锁排除规则、正式列表总数和变更前的授权检查。 |
| 详情与快照 | [报失](../../backend/src/main/java/com/fams/loss/LossReportPolicy.java)、[维修](../../backend/src/main/java/com/fams/repair/RepairDetailPolicy.java)、[报废](../../backend/src/main/java/com/fams/scrap/ScrapActionPolicy.java) 分离动作判定与响应投影。返厂费用授权以 Optional 表达缺失。01-(六)及技能 P0、07-14【推荐复用】 | 不修改写入权限。保留审核只读、联动处理人、返厂跟进冻结、未授权管理字段省略，以及缺失授权在旧快照中的显式 JSON null。 |
| 测试基础设施 | [TestWorkers](../../backend/src/test/java/com/fams/testsupport/TestWorkers.java) 统一并发用例的具名有界工作池和单任务调度器。[NativeProcess](../../backend/src/test/java/com/fams/testsupport/NativeProcess.java) 统一 35 处进程输出读取、超时和回收。01-(七)2～4、02-(二)6、03-3/4【强制】 | 保留每个场景的超时和断言。双任务竞争使用两个工作线程，原虚拟线程用例改为平台线程池。临时进程探针覆盖 1 MiB 输出、非零退出及超时。Checkstyle 增加空 catch、禁止导入和显式创建线程的规则。 |

### 消息兼容性回归

首次隔离汇总测试在 `HandoverHttpTest.assertTargetApprovalLink` 失败。原用例未协商扩展格式，却要求默认消息包含调拨父类型。核对 [OpenAPI](../../contracts/fams-core-v1.yaml)、[消息投影](../../backend/src/main/java/com/fams/reminder/ReminderViews.java)和双端请求后，保留生产行为。对申领和调拨分别用默认请求及 `Accept: application/vnd.fams.v1.1+json` 读取同一待办，核对类型、原单 ID 和消息 ID。默认格式的调拨父类型必须是空字符串，扩展格式必须是 TRANSFER。申领在两种格式下均为 REQUISITION。

### 关键方法对照

| 原方法 | 跨度变化 | 分支计数变化 | 对照证据 |
|---|---:|---:|---|
| AssetImportPreflight.check 五参数 | 150 → 49 | 54 → 11 | 两种模式各 4,000 行合成样本，期初 411 行就绪、14,498 条错误，日常 302 行就绪、6,540 条错误。基线与新版就绪行、错误列表及顺序逐字节相同。 |
| LossService.get | 101 → 40 | 56 → 4 | 报失关联处理人、搜寻、找回、核销条件 |
| RepairService.getDetail | 171 → 85 | 44 → 7 | 返厂未完跟进、收回人、改派与管理字段 |
| ScrapViews.request | 117 → 63 | 62 → 16 | 更正、撤销、找回和审核只读 |

临时差分程序从 `cecd9f66` 提取上述三个动作判断块，使用相同输入比较新旧 actions 的每个字段。固定种子 1219，每域 100,000 组均一致。外部读库、收件人匹配等前置事实按输入给定。差分不证明全部数据库状态可达，真实 HTTP、事务和持久化另验。

导入对照使用同一目录和故障样本、512 MiB 堆。每模式先执行一次，再取三次中位数。期初 142 → 19 ms，日常 128 → 6 ms。仅计内存预检，属于开发冒烟，不能据此外推生产吞吐。

## 审查范围和保留事项

- Java 与 SQL 扫描覆盖 96 个 SQL 迁移文件和 11 个 Mapper XML。检查 Java 中 397 处候选更新或删除片段及 XML 的 2 个更新节点，初筛缺少条件的 4 处均是调试日志。检查了返厂、提醒、消息、导入及入库的动态表名或列名来源，来自固定分支、允许清单或常量调用。未发现将用户值通过模板插入 Mapper SQL 的情况。该检查没有穷举所有动态语句和执行计划。
- GitNexus 对报失详情标记 CRITICAL，对维修详情和导入四参数入口标记 HIGH。前两者涉及找回、调拨、返厂和维修联动，四参数入口签名及委托保留。整体变更也是 CRITICAL。索引以初始提交为准，新增文件另由源码、编译、ArchUnit 和回归核对。
- 另有 55 处分页或列表模型在构造时保留传入的空引用，属于潜在空值传播点。这类构造器与直接返回空引用的集合方法分开统计。历史响应中显式 null、缺键和空数组有不同含义，尚未逐一验证这些模型的全部旧数据和调用路径，未统一更改序列化。
- 生产还有 51 个跨度超过 80 行的方法，分布为维修 20、盘点 18、申领 7、资产 2、入库、报失、报废和调拨各 1。测试有 156 个长方法和 84 组重复体，包含冻结的历史契约对照，不能与被测实现共用同一个转换器。
- 剩余 34 组生产重复体是候选清单。优先核对盘点审计写入和时间投影、改派摘要、事件写入。相同的异常适配、不同域的历史快照、类型各异的构造器和独立锁查询需保留语义差异，不能仅凭文本相同合并。

### 下一批建议

1. [盘点封存](../../backend/src/main/java/com/fams/inventory/InventorySealService.java) 每个项目分别获取选择历史和未观察历史，每条观察又分别读取七类关联事实。可按有界 ID 批次分组查询。先记录 SQL 次数、内存峰值、项目与证据排序、封存摘要、并发失败及回滚，再逐类替换。本次未调整封存数据顺序和锁范围。
2. [迟到损坏决策](../../backend/src/main/java/com/fams/inventory/InventoryLateDamageService.java) 216 行、[证据处置](../../backend/src/main/java/com/fams/inventory/InventorySelectionService.java) 211 行、[差异决策](../../backend/src/main/java/com/fams/inventory/InventoryDifferenceService.java) 192 行。先提取不访问数据库的输入校验和证据组装，核对管理员竞争、原始照片、权限撤销、版本冲突与失败审计。
3. 报失和报废服务仍调用具体维修服务。下一步按已有联动入口提取最小接口，保留同一事务、加锁顺序、幂等回复、复原路径和旧快照。对照返厂、内部维修、报失找回和核销后再替换。

## 验证与复现

本地基线为 `main@cecd9f66`，JDK 21，Maven 3.9.16，开发数据库为独立回环端口的 MySQL 8.4.11。测试数据为构造样本。旧副本首次使用 JDK 8，OpenAPI 插件在运行用例前拒绝，切换 JDK 21 后重跑。开发过程中中止了已被后续修改取代的副本，已确认其 Compose 清理成功。以下结果只采用重新核对源文件的版本。

| 检查 | 结果和适用范围 |
|---|---|
| `rtk proxy ./mvnw -pl backend -Pquality test spotbugs:check` | 退出 0，711 项中执行 528，跳过 183。两处多行 SQL 格式串曾触发 SpotBugs，改为命名参数后 0 项。默认命令的跳过项不计入运行通过。 |
| Checkstyle 负向对照 | 新规则在隔离基线执行 `validate` 预期退出 1。报告含 40 个工厂调用、7 个相关导入、3 个无注释空 catch。AST 另能识别仅含注释的空块。当前版本退出 0。 |
| `rtk proxy python3 -u scripts/verify-d6-09-clamd.py` | 退出 0。真实 ClamAV 1.4.6、HTTP、MySQL，包含干净文件、EICAR 和守护进程停止。 |
| `rtk proxy python3 -u scripts/verify-d6-08.py --capacity` | 退出 0。1 万行预览 1,560 ms、峰值堆 424 MiB。2 万行通过，20,001 行和 20 MiB 加 1 字节拒绝。10 万资产样本列表 12 ms、计数 12 ms、详情 5 ms、扫码 5 ms。 |
| 隔离运行专项 | 76 组共 416 项，退出 0，含升级、资产导入、回滚、协作、复核和封存等真实 HTTP/MySQL 与部分 Node 小程序处理器。报失 46、返厂 47、报废 18、盘点封存 14、维修协作 11 项。 |
| 汇总验证 | 首次 verify 退出 1，见消息兼容性回归。仅改测试辅助方法，另起全新隔离数据库重跑 verify，退出 0，90 份报告共 710 项，包含交接模块 105 项。专项组未重复计数。脚本指定必查子集 589 项。两次数据库清理及残留检查均为 0。 |
| 质量报告 | 仓库配置的 Checkstyle、SpotBugs 分别 0 项。JaCoCo 在同一生产字节码上累计专项和汇总执行，含首次失败时已执行的路径。行 30,458 / 32,432，分支 10,039 / 13,281，方法 6,167 / 6,393。字节码方法含编译器生成项，与源声明口径不同。 |
| 命令与门禁边界 | 在独立源码副本按 `scripts/verify-d6-03a.py` 中 `verify_java_quality` 的顺序和参数执行。先 `rtk ./mvnw -pl backend -Pquality clean test-compile`，专项组复用编译结果，每组单独执行 Maven 依赖属性、JaCoCo prepare-agent 和 Surefire test。最后按仓库的 verify 参数执行并核对质量报告。完整产品门禁另需双端构建、依赖审计、重启恢复等。 |

本地交互清单在 `output/java-review-2026-12-19/index.html`，另存 `before.csv`、`methods.csv`、`coverage.csv`、`suites.csv` 和 `summary.json`。已按字节比对受测副本与工作树的后端源码、配置、契约、小程序源码和测试。这些派生产物受仓库忽略规则管理。源代码和清单工具可独立复查。未运行远端 CI、正式 QA、真机或业务验收，未写生产环境。恢复时按业务边界成组还原服务、配套组件和测试，保留其他工作树改动，无数据库降级动作。
