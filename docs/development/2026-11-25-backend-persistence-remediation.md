# 后端持久层整改执行记录

> 整改成果已随 `6636235e` 合入 `main`。下文的工作树、复验顺序和阻断均为分批记录。接手请看[阶段交接](../../DESIGN-HANDOFF.md)。

## 基线与工作树

2026-11-25，从刷新后的 `origin/main` 建立 `codex/backend-persistence-refactor`。基线为 `d947f397f3b6627da36e350cc58aadc0df255bf3`，与根工作树 `main` 的共同祖先为 `6a273bf1ba3c9e83debd29e92b267312da009632`。已用祖先检查验证原 77 个提交和当前远端主线均在整改分支历史中。

`JAVA-18` 的 HTTP 响应、跨域 Port 类型化和 `CONV-05/05b` 的 Repository 边界作为现有基础。应保留项目现有的 JSON 字段形状、历史快照、幂等指纹，以及按方法划定的事务。固定字段的业务查询、写入和结果使用具名类型。动态 JSON、审计载荷和按键索引的集合可继续使用 Map。

基线门禁已从同一提交的干净 `origin-main` 工作树启动，使用 JDK 21 和项目产品门禁 `scripts/verify-product-development.py`。原始日志在共享仓库的 `.worktrees/backend-persistence-baseline-d947f397.log`。门禁包括 Java 质量和真实 MySQL 用例。已在另一份干净的 `d947f397` 工作树独立复验 V87，成功迁移至 V87 后，`WechatSubscriptionHttpRuntimeCase` 的小程序登录仍返回 HTTP 500；异常为 `NoUniqueBeanDefinitionException`，同时匹配 `localMiniWechatIdentity` 与 `wechatIdentityPort`，与原[交接记录](V87-runtime-red-handoff.md)描述一致。复验退出 1，独立数据库已清理，日志为 `.worktrees/backend-persistence-v87-d947f397.log`。完整基线门禁也在同一 V87 登录断言退出 1。之前的 P25/V86 用例退出 0，门禁已清理 Compose 并通过干净工作树检查。

## 远端 77 个提交的复核顺序

从共同祖先到基线共 77 个提交，累计涉及 526 个路径，其中后端 359 个，包括 314 个 Java 生产源码路径、42 个测试路径和 2 个迁移脚本。其余路径包括应用端 87 个、文档 67 个、契约 7 个、脚本 4 个及两个根目录入口。末尾清单保存完整提交号。每次固定候选时逐个校验 77 个提交均为候选祖先，并单独校验最新 `origin/main` 的祖先关系。

| 复核对象 | 具体做法 | 交付证据 |
|---|---|---|
| 升级与已有行为 | 按基线中已生效的 Flyway 版本顺序复验，重点覆盖 V86 通道配置和 V87 微信订阅。按现有授权口径回放日志读取、通知暂停、订阅和小程序登录。 | 迁移输出、真实 MySQL 结果和对应 HTTP 断言。基线已有失败单独登记。 |
| 固定字段与复杂 SQL | 从 77 个提交涉及的后端源码和各域实际调用点定位 Service、Repository、Mapper、JDBC 查询。对每个有整改需要的方法登记入参、结果列、调用方、权限与锁语义，归入下方批次。 | 已整改签名、XML 注册和结果映射，仍保留的动态结构及其用途。 |
| 应用端与接口契约 | 对照契约、前端调用及相关测试，抽查字段名、字符串 ID、显式 `null`、错误码、排序与 CSV 字节。根工作树的独有变更逐条与远端行为比对，确需保留的差异用独立提交纳入。 | 契约和应用端测试、改动归属记录、根工作树路径核对结果。 |
| 更新远端后复验 | 每批送审及最终合并前重新拉取。发现新增远端提交时先按影响范围纳入变更，再复验相关路径。固定最终候选后运行全量门禁。 | 候选和远端 SHA、77 条祖先检查、`HEAD..origin/main` 为 0、产品门禁和独立复核结果。 |

### 送审版本核对

每次开始批次、送审及最终合并前执行 `rtk git fetch origin`。在整改工作树记录 `rtk git rev-parse HEAD origin/main` 的两个完整 SHA。对清单中的 77 个原始 SHA 逐个执行 `rtk git merge-base --is-ancestor <SHA> HEAD`，再核对 `rtk git merge-base --is-ancestor origin/main HEAD` 成功，且 `rtk git rev-list --count HEAD..origin/main` 返回 0。两组检查都通过后才能登记候选已包含最新远端代码。

若远端有新增提交，先按提交列出新增路径、契约、迁移和测试变化，纳入最新主线历史，再核对 77 个原始 SHA 和新增提交。复验与新增提交有交集的整改方法，更新日志和候选 SHA，最终在该候选复跑完整产品门禁。逐条复核结论应区分已验证、基线故障和待验证，Git 祖先检查仅用于确认版本纳入。

## 批次与复验

| 批次 | 落点与现有调用 | 验收重点 | 当前进度 |
|---|---|---|---|
| 0 基线 | 固定 77 个提交和远端 HEAD，复核根工作树独有变更，运行旧代码门禁 | Git 祖先、基线质量与运行时用例、V87 实际结果 | 两端 77/77，根工作树 46/46 路径与处置表匹配。V87 基线预存失败已独立复现 |
| 1 资产查询 | `AssetMapper.find/list/count/referenceViews`、`AssetSearchSql`、`AssetReferenceBatchSql` → `AssetRepository` → `AssetService.get/list`、`AssetLedgerExportService.export` | MyBatis XML 共享筛选，验证分页、草稿与取消可见范围、逾期时区、空值、批量引用次数、CSV 字节和审计载荷 | 筛选、列表、计数、详情、批量引用和锁定读取已实施，候选定向 8 项通过。另有 [14 个 HTTP 响应与远端基线一致](#资产查询结果映射) |
| 2 资产写入 | `AssetMapper.insert/update/insertInitial/lock` → Repository、`AssetService.create/update/copy`、`AssetInitialPublicationPort` | 生成键和版本条件、锁顺序、事务回滚、期初承接、历史快照、幂等回执 | 具名写入和生成键回填已实现，7 项定向通过 |
| 3 主数据和账号 | `LocationMapper.find/findForUpdate/findByCode/list/listActive`、`IdentityMasterDataMapper` 的组织及员工投影、`AccountAdminMapper` 的账号及授权投影 → 各域 Repository | 复用具名 Row；授权范围、层级、停用及锁语义，打包产物加载 Mapper XML 且映射唯一 | 累计迁移 34 条 SQL，按切片通过真实 MySQL 定向验证和包启动验证 |
| 4 JDBC 业务域 | 从 `ScrapReadService.list/visible/view` 和 `ScrapViews.request` 开始，再细化维修、报失、调拨、盘点和报表各域方法、调用方及相关测试 | 固定列在 JDBC 边界映射为具名类型，回归可见范围、状态、事务、历史恢复与报表聚合 | 各域落点、快照兼容及定向回归见[已验证切片](#已验证切片)。[报表投影](#报表显式投影)和封存列表、明细、CSV 已有 MySQL 定向证据。受联调替身冲突影响的原生场景待复验 |
| 5 门禁与交付 | 现有架构约束和产品门禁，最终提交比对 | 远端最新祖先、全量门禁、独立复核，按实际证据登记 CI 和 QA | 18 项架构检查通过。[完整门禁](#固定候选完整门禁结果)在 V87 阶段失败。独立复核、远端 CI 和正式 QA 待对应证据 |

每批开始和送审前刷新远端，记录候选 SHA、调用影响和复验结果。确认最终候选同时包含 `d947f397` 和最新 `origin/main`。远端推进时先整合新增提交，再复验受影响路径。

## JDBC 业务域实施顺序

| 子批 | 代码入口与拆分顺序 | 复验与退出条件 |
|---|---|---|
| 4.1 报废 | 请求列表、详情、逾期、处置履历与目录资格先走具名投影；随后复核提交、处置与冲正/找回路径中供状态和权限判断使用的固定字段 | 报废提交、审批、执行、角色数据范围、冲正找回、事务回滚和历史响应 |
| 4.2 维修 | 列表、详情、事件、目标与归还交接先迁移；复核返厂、找回续修与锁定写入的固定字段及跨域调用 | 权限、认领、改派、归还拒收/收回、返厂换新、关联报废与回滚 |
| 4.3 报失 | `LossService.list/followUps` 先迁移筛选、计数及返回列；再覆盖 `get` 的锁定主行、履历、找回记录、可操作状态与相关写路径的锁定读取 | 报失人和责任人范围、仓库角色分支、待跟进排序分页、确认与历史升级、原路/跨来源找回、快照和幂等回执 |
| 4.4 调拨 | 将 `TransferService` 的目录、单据列表/详情和待签收分页移入 Repository；随后处理审批、改派、交接和签收使用的固定字段与版本条件 | 来源/接收方权限、批量状态汇总、拒收与取消释放、报失转调拨关联及并发版本冲突 |
| 4.5 盘点 | 按任务与范围选择、观察与差异、复核与封存、迟到与补盘的顺序迁移；为各阶段单独定义锁定行及查询投影 | 按权限范围、观察并发、补盘和迟到复验持久化；封存前后快照、差异统计及升级结果一致 |
| 4.6 报表 | 先盘点封存与迟到，再做报失、维修、调拨、报废及相应资产专题；每个专题按筛选、汇总、明细、导出定义投影及共享口径 | 相同条件下总数、汇总、明细、排序、分页和 CSV 字段一致；核对时区、空结果、审计账号和跨组织权限 |

每个子批从现役调用方和测试建立方法清单，同时登记读写方向、固定字段、动态字段、权限谓词和事务锁顺序。完成后复核先前批次残留的固定字段 Map，再进入门禁阶段。已持久化的 JSON 载荷保留原字段、类型和解析规则。

## 批次实施与验收要求

| 顺序 | 工作项 | 完成证据 |
|---|---|---|
| 1 | 维修资产所有权边界。完成库位及仓库状态的共享锁投影后，清点 `AssetRepairPort` 的资产行锁、资格列表、目标目录及来源快照。资产行按锁定、状态守卫及快照所需的列定义具名投影。复用已有快照契约并核对其落库顺序、字符串 ID 和显式空值。 | 具名 SQL 结果、原有错误码与锁顺序的源码对照，真实 MySQL 覆盖申请、交接拒收与收回、改址、现场处理、返厂以及历史快照重放。 |
| 2 | 对报废、报失、调拨、盘点、借用和报表逐域做一次残留扫描。按入口登记仍使用固定字段 `Map` 的方法、调用者、列、权限和事务。先完成控制权限或写入状态的调用，再处理只读目录、报表分页及导出的投影。 | 每域有方法清单和有效测试。报表核对同筛选下的总数、汇总、明细及 CSV，动态载荷逐项记录继续使用 Map 的理由。 |
| 3 | 复核全部 MyBatis Mapper 的动态、多表和复用条件 SQL。按已建 XML、简单单行语句及待迁移 SQL 形成清单。对待迁移语句保留绑定和条件，将结果类型或 `resultMap` 一同落进 Mapper XML。 | 审查语句唯一注册、列表与计数同口径、显式列名及空值，打包启动验证适用 Mapper XML。 |
| 4 | 汇总并补齐现有架构门禁。检查新改造的固定字段跨层接口、复杂 SQL 归属，以及已保留的动态结构。每个提交对应独立切片、调用影响、通过及失败用例和日志。 | 质量检查及架构检查通过，当前候选 SHA 与回归证据可追溯。 |
| 5 | 送审前重新 fetch。将新出现的远端提交按原 SHA 纳入候选历史并按变更路径复验，依次核对清单中的 77 个 SHA、最新远端 SHA 和远端独有提交数。 | 77/77 为祖先，最新 `origin/main` 为祖先，`HEAD..origin/main` 为 0。记录远端和候选完整 SHA。 |
| 6 | 在固定候选执行完整产品开发门禁。V87 基线登录故障按原交接推进，收到修复后在纳入该修复的候选上复跑。门禁通过后做独立复核，并按各自证据登记远端 CI 与正式 QA。 | 完整门禁日志与候选 SHA 对应，V87 登录断言通过，独立复核结论已登记。 |

### 历史扫描与定位记录

- MyBatis 源码扫描覆盖 14 个 Java 文件的 157 个 SQL 注解（86 个查询、37 个更新、34 个插入）。逐个扫描注解体字面量，未发现联表、子查询、分组、动态脚本、窗口函数或 SQL Provider 语句。最终候选仍需复核复杂 XML 的注册、唯一性及运行时结果。
- JDBC 签名扫描将 `queryForList(sql, Class, …)` 与返回通用行的重载区分。优先复核 `TargetChangeWorkflow` 的列表、待审批冲突读取、幂等回执及锁定主行，其次补齐 `AssetHandoverPort`、资产盘点 Port、`ScrapReviewService`、盘点附件与留存读取。按真实调用核对各字段、锁和时间转换，再区分固定结构与业务载荷。扫描只用于定位，两种 JDBC 方法之外的固定字典接口仍需结合调用方核对。

盘点附件批次后对 Java 生产源中的 JDBC 行字典调用作全目录定位。按显式类参数排除单列重载后，`queryForMap` 与未指定列类型的 `queryForList` 合计辨识 143 个候选调用。领用 44、期初导入 28、附件和入库各 21、提醒 16、认证 6、任务 3、主数据与维修各 2。后续先核对维修的盘点来源与共用附件读写，再处理领用领办交接、入库和期初边界。数字用于确定核对顺序，逐项用源码和实际调用确认固定投影及动态载荷。

领用主服务清理后重新定位生产源码，排除显式声明单列类型的 `queryForList`，其余两种 JDBC 调用共 17 处。业务结果通知 5 处，认证 6 处，提醒 3 处，主数据 2 处，期初导入 1 处。其中包含可改为标量的存在性查询。下一批先处理业务结果通知，随后按调用关系核对认证、主数据、提醒和期初导入。还需单独审查固定字段的跨域 Map 接口和动态 JSON 载荷。

业务结果通知切片完成后，以相同口径复扫，候选调用剩余 12 处，覆盖认证 6 处、提醒 3 处、主数据 2 处、期初导入 1 处。接续认证员工和组织的加锁读取、盘点执行人资格与同步状态，再核对其余调用。

认证与盘点身份切片后，按相同口径定位到 6 处候选调用。逐处核对确认期初导入原文件已显式使用 `byte[].class` 返回单列。剩余 JDBC 通用行调用为提醒 3 处、主数据 2 处。下一批核对领用主数据目录与锁定参考、提醒归属和业务锁。

### 产品门禁复跑记录

2026-11-29，干净候选 `d8ef09c3b92c081eb085077c24ca7e0714bd8fb6` 的默认产品门禁退出 1。门禁通过 V86 系统操作日志和渠道版本检查，在 `WechatSubscriptionHttpRuntimeCase` 小程序登录步骤复现基线 HTTP 500。后续 Java 用例、前端质量、依赖和恢复检查未执行。Compose 清理、Git 差异检查和工作树干净后检均通过。原始日志为 `.worktrees/backend-persistence-product-d8ef09c3.log`。V87 仍按[原交接](V87-runtime-red-handoff.md)跟踪。候选之后的入库、补证和资产筛选变更均已有各自定向验证，最终候选仍需重跑全量门禁。

### 固定候选补充验收

2026-11-29，固定候选 `a5efb2767650dfc02563bca27f6a9f2741d6a53d` 完成以下检查。

| 检查项 | 结果与证据 |
|---|---|
| 远端与本地来源 | 刷新远端后 `origin/main` 为 `d947f397f3b6627da36e350cc58aadc0df255bf3`。逐个比对原始 SHA，远端和候选均包含 77/77，`HEAD..origin/main` 为 0，提交差异检查通过。根工作树当前 46 个改动路径与下方两张处置表逐项匹配。 |
| JDBC 与跨层签名 | Java 生产源码扫描未发现 `queryForMap` 或通用行 `queryForList`，扫到的 240 处 `queryForList` 均有显式单列类型。Service、Repository、Mapper 和 Port 文件的公开 `Map` 签名扫描命中四处。三处用 Long 键索引具名值，分别为报失进度、资产盘点上下文与同步身份状态。第四处为调拨历史参考版本的序列化转换。 |
| MyBatis 组织与打包 | 扫描 157 个 SQL 注解，未发现命中联表、子查询、分组、集合合并、动态脚本、窗口函数或 Provider 检测规则的语句。归档中 8 个 Mapper XML 各出现一次，内容与源文件逐字节一致，XML 内 49 个语句 ID 唯一。架构用例通过 MyBatis 实际注册，验证指定语句来自对应 XML。 |
| Java 质量与恢复 | JDK 21 下执行 `rtk ./mvnw -f backend/pom.xml -Pquality -Dtest=PersistenceBoundaryTest,FamsArchitectureRulesTest,FamsArchitectureTest package`，15 项通过，Checkstyle 0。可执行 JAR 用产品配置启动，在隔离 MySQL 完成 87 个迁移，管理健康端点返回 HTTP 200 和 UP。另用原有运行时兼容配置验证同一 JAR 的任务探针在应用重启及 MySQL 重启后仍可读取，Compose 清理通过。 |

日志为 `.worktrees/backend-persistence-a5efb276-package-audit.log` 和 `.worktrees/backend-persistence-a5efb276-packaged-runtime.log`。

### 固定候选完整门禁结果

| 检查项 | 实际结果 |
|---|---|
| 默认产品开发门禁 | `a5efb276` 的默认门禁退出 1。V87 前的 51 个 Java 运行时步骤均通过，含 V86 操作日志授权、脱敏及通知配置版本链。V87 小程序登录断言收到 HTTP 500，与干净 `d947f397` 基线复现一致，继续按 [V87 交接](V87-runtime-red-handoff.md)跟踪。Compose 清理和工作树后检通过。 |
| V87 后续 Java 步骤补验 | 对同一候选代码及隔离 MySQL，独立执行默认门禁在 V87 后配置的 23 个定向步骤和 Java 总套件。20 个定向步骤通过。维修代确认、盘点任务和盘点采集的 3 个原生场景均因 `MiniWechatIdentityPort` 重复注册失败。Java 总套件另有领用 2、交接 13、小程序会话 6、绑定 11 个失败，Surefire 报告均出现 `NoUniqueBeanDefinitionException`。绑定 11 个用例涉及 `MiniSmsPort`，其余涉及 `MiniWechatIdentityPort`。Compose 清理通过。 |
| TypeScript 与依赖补验 | 现有门禁的 TypeScript 检查全部通过。Web 427 项、小程序 359 项均通过，生产 Web 和原生小程序打包通过，lint、类型检查及负样例通过。依赖树与版本核对、npm 高危等级审计命令通过。 |

将补验中受影响的 7 个测试类在干净的 `d947f397` 独立工作树复跑。35 个失败与候选的类、方法、Port 类型及两个冲突 Bean 名称均一一匹配，见 [V87 交接补证](V87-runtime-red-handoff.md#8-固定候选及远端基线的七类用例对照)。

日志为 `.worktrees/backend-persistence-product-a5efb276.log`、`.worktrees/backend-persistence-a5efb276-post-v87-java.log`、`.worktrees/backend-persistence-a5efb276-typescript.log` 和 `.worktrees/backend-persistence-a5efb276-dependencies.log`。候选仍待联调替身冲突修复及完整门禁通过，独立复核、远端 CI 和正式 QA 分别以对应结果登记。

## 最终验收

2026-11-29，审核分支 `822bf4bad25a9d33dee891cfad969ec543470161` 存有原 77 个提交，`HEAD..origin/main` 为 0，远端仍为 `d947f397`。根工作树 46 个路径与处置表相符。当前生产代码、契约、应用和门禁脚本与完整门禁实跑候选 `a5efb276` 相同，此后增量为测试规则和验证记录。远端无整改分支、开放的 PR 或该分支 CI 运行记录。

恢复验收的前提是原任务交付测试替身隔离修复。整合后先复验 V87 微信登录，以及同一装配问题影响的微信身份和短信测试，然后在包含最新远端主线的固定候选上跑默认完整门禁。独立复核、远端 CI 和正式 QA 按各自结果登记。

2026-11-29，在既有 XML 加载和 JDBC 具名行检查上补充复杂 SQL 注解防回退。生产 `@Mapper` 接口的 SQL 注解包含联表、动态脚本、子查询、分组、集合查询、窗口函数或 CTE 时，架构检查会报告具体方法。简单注解及 SQL 字符串中的同名词通过。JDK 21 复跑三组架构测试共 18 项通过，Checkstyle 0，日志为 `.worktrees/backend-persistence-complex-sql-rule.log`。此改动在测试源集，默认产品门禁仍需在纳入联调替身修复后复跑。

1. 对 1 个根工作树独有提交及 46 个本地改动路径完成逐项语义核对。记录远端替代证据、仅本地保留原因或应纳入的独立提交。迁移号冲突以已纳入远端历史的脚本为基础，仅为确需新增的数据结构安排后续版本。
2. 在现有架构检查中约束已整改的 Service、Repository 和 Mapper 边界。固定业务参数及返回投影使用具名类型，复杂 MyBatis SQL 在 XML 显式映射，动态字段保留有明确用途的结构。检查 MyBatis 语句注册、JDBC 列名、参数绑定、空值语义及锁顺序。
3. 在固定候选上刷新 `origin/main`，验证原 77 个提交及当前远端 HEAD 的祖先关系。记录候选和远端 SHA。新远端提交进入分支后重新执行受影响的用例，并从更新后的候选运行完整产品开发门禁。
4. 完整门禁记录质量检查、契约、真实 MySQL、升级和运行时结果。V87 登录失败仍需按已登记的基线问题闭环，并在最终候选复跑。实际产品门禁通过后提交独立复核，远端 CI 和正式 QA 分别登记对应运行记录。

## 已验证切片

列表、计数和 CSV 导出已改用同一个 `AssetSearchQuery`。原有可见范围、盘点日期、逾期时区和流程筛选已迁到 `AssetMapper.xml`，列表和计数共用 XML 条件。GitNexus 对列表/计数的 Mapper 和 Repository，以及导出调用点判为低风险，源码核对覆盖导出及 Service。独立 MySQL 上执行 `./mvnw -pl backend -Pquality -Dd6.06.asset.runtime=true -Dtest=AssetHttpTest,AssetListReferenceQueryTest test`，2 项通过，Checkstyle 0，任务容器和数据卷已清理。HTTP 用例覆盖按名称、序列号和类别筛选，草稿详情可见范围，CSV 字段、转义和其他人的草稿排除。原始日志在共享仓库的 `.worktrees/backend-persistence-asset-query.log`。此处证据绑定首个筛选切片，查询结果映射的后续证据见下。

### 资产查询结果映射

2026-11-29，针对远端基线 `d947f397f3b6627da36e350cc58aadc0df255bf3` 与整改候选 `1a0b8008c883c6dd2764767e01a116755717a573` 运行同一 HTTP 夹具。两个独立 MySQL 环境分别使用相同的仓库员、另一仓库员、管理员、主数据和固定业务日期。夹具通过 HTTP 新建、复制和重放创建请求，随后对物理状态与日期使用相同的数据设置。14 个响应的状态码、正文及 Cache-Control 值逐项匹配，包含资产列表两页的排序与总数、组合筛选、盘点截点空结果、详情引用及空值、跨账号访问、非法筛选、失效版本和 CSV 导出权限。比较时只剔除错误响应的随机请求 ID。导出正文 UTF-8 编码 632 字节，两端完全相同，含 BOM。

两侧各 1 项真实 MySQL HTTP 测试通过，Checkstyle 均为 0，隔离资源已清理。完整 HTTP 响应快照和原始日志为 `.worktrees/backend-persistence-asset-comparison-{base,candidate}.json` 和 `.worktrees/backend-persistence-asset-comparison-{base,candidate}-r2.log`。

列表、详情和写入前的行锁统一返回 `AssetLedgerRow`，读侧引用返回 `AssetReferenceRow`。XML 声明显式列和构造器映射，读侧的列表与详情只取展示字段，锁定读取另取编辑所需的归一化序列号和密文。Service、导出、返厂换新及期初撤销通过具名访问器读取字段。SQL 保留列表排序、分页条件、详情物理去向和原行锁谓词。

刷新后的 GitNexus 索引将 `AssetMapper.lock` 标为高风险，直接调用路径为资产 Repository、返厂换新及期初撤销。暂存区检查为中风险，提示的退还流程来自同文件命中，源码 diff 中 `assetIdByTokenHash` 的查询和签名保持一致。候选需覆盖资产 HTTP、50 条批量引用次数、D6-24 盘点日期与逾期时区、返厂换新及期初导入撤销。

候选运行 `AssetHttpTest`、`AssetListReferenceQueryTest`、`DutyHttpRuntimeCase` 及两项 `RepairFactoryHttpRuntimeCase` 换新和迟到审计回滚用例，共 5 项通过，Checkstyle 0。覆盖 50 条查询的批量引用次数、分页筛选和 CSV、返厂换新创建及回滚。期初导入用例单独运行时，在角色种子 SQL 因账号 ID 1 缺失中止，未进入产品路径。按产品门禁顺序先跑任务持久化和导入批次，再跑期初导入 HTTP，3 项均通过，数据库已清理。追加验证绑定候选 `c33d6904`，原始日志为 `.worktrees/backend-persistence-asset-typed-row-r2.log`。候选定向原始日志为 `.worktrees/backend-persistence-asset-typed-row-r3.log`。

前置切片 `cce5490f` 的 D6-24 Duty 运行用例通过。维修改派 18 项在 Node 24 重跑通过，其中首次运行使用旧 Node，原生用例因不能加载 TypeScript 失败。日志分别记录在 `.worktrees/backend-persistence-asset-dynamic-cce5490f.log` 和 `.worktrees/backend-persistence-repair-cce5490f-node24.log`。

### 资产写入

草稿创建和复制、资产更正、期初导入分别使用 `AssetWrite.Draft`、`AssetWrite.Correction`、`AssetWrite.Initial`。Repository 检查写入行数并返回 MyBatis 回填的主键。创建、更正、期初发布 SQL 已迁到资产 Mapper XML。按绑定路径归一化后的三条 SQL 与迁移前的列、值和谓词一致。入库引用的锁定查询改用 `AssetLockedReference`。选择未归属任何仓库的位置时，沿用「位置不属于指定仓库」的冲突码并返回 HTTP 409，避免空值转换触发 500。

GitNexus 把 `AssetMapper.insertInitial` 标为高风险，期初发布是直接调用方，导入和提醒域亦受影响。由隔离 MySQL 定向覆盖创建、更正、幂等与版本、持久任务、导入批次、期初 HTTP 发布和撤销。首轮 5 项通过，期初复验实际执行报废审批和执行、维修/返厂承接、报失及报废原路回滚。原始日志为 `.worktrees/backend-persistence-asset-write-r1.log`。最终轮 4 项通过，其中资产 HTTP 和 50 条批量引用为复跑，新增了位置空仓库的 409 断言，另有两项返厂换新及迟到审计回滚用例。合计覆盖 7 项不同的定向用例，两轮 Checkstyle 均为 0，隔离数据库均已清理。最终轮日志为 `.worktrees/backend-persistence-asset-write-final.log`。候选完整门禁和独立复核尚待执行。

### 主数据和账号映射

库位的 7 条 SQL、组织员工的 6 条 SQL、账号授权的 7 条 SQL 已迁入各自命名空间的 Mapper XML。展开公共 SQL 片段后逐条和基线比对，20 条语句的列、联表、条件、分页和锁子句均一致。复用现有具名 Row，应用显式构造器映射。GitNexus 将账号会话使用的有效授权、数据范围及组织仓库引用查询标为高风险，直接调用方涉及 `MyBatisAuthAccountStore` 和 `AccountAdminRepository`。

隔离 MySQL 的 `IdentityMasterDataHttpTest` 24 项、`SystemSettingsHttpRuntimeCase` 1 项、`AuthHttpTest` 7 项分别通过，覆盖组织库位关系、停用限制、账号授权与会话失效。日志位于 `.worktrees/backend-persistence-masterdata-mapper.log` 和 `.worktrees/backend-persistence-account-mapper.log`。后端可执行 JAR 中三个 Mapper XML 各收录一次。用隔离 MySQL 启动 JAR 的 `fams-product` profile，Actuator 健康为 `UP`，并完成数据库清理。原始日志为 `.worktrees/backend-persistence-mapper-jar-smoke.log`。

### 主数据联表与递归 SQL

补齐类别的 5 条、品牌的 4 条、组织的 2 条及仓库的 1 条复杂查询。类别和品牌各自复用显式构造器映射和联表投影。逐条展开 XML 后与迁移前 SQL 对比，12 条语句的绑定、条件、排序、分页与锁子句一致。GitNexus 标记每条语句各有一个直接仓储调用，均为低风险。

隔离 MySQL 的主数据 HTTP 24 项、响应结构 6 项及架构检查 2 项通过。HTTP 新增组织循环拒绝后原父节点和版本未变化的断言，原用例继续覆盖类别树、品牌制造商状态和仓库的未结入库引用拒绝。Checkstyle 0。四份 Mapper XML 在 JAR 内各出现一次，文件内容与源码一致。JAR 以产品配置连接另一个隔离 MySQL，Actuator 返回 `UP`，两组资源均已清理。日志为 `.worktrees/backend-persistence-masterdata-complex-sql.log` 和 `.worktrees/backend-persistence-masterdata-complex-sql-jar.log`。

### 认证账号与员工联表

通过用户名和 ID 读取认证账号的查询，共用 `AuthAccountMapper.xml` 的联表投影和 `AuthAccountRow` 构造器映射。展开片段后，两条 SQL 和九个构造器参数均与迁移前一致，员工停用仍使有效账号状态为禁用。GitNexus 报告按 ID 读取涉及 39 条执行流程并标为关键风险，源码核对两条 Mapper 查询各有一个直接调用入口，均在 `MyBatisAuthAccountStore`。

架构门禁新增认证 Mapper 和 Store、类别、品牌、仓库以及报废资产 Port 的具名类型检查，并校验本批和前批 14 条语句均从对应 XML 注册。扫描后端生产 Java 的 MyBatis SQL 注解，未发现包含联表、集合查询、递归 CTE、子查询存在谓词、分组或动态脚本的注解，也未发现 SQL Provider。单表计数、状态更新和其他简单语句仍可用注解。

隔离 MySQL 上通过 7 项认证 HTTP、1 项实际应用重启会话、24 项主数据 HTTP、1 项系统设置 HTTP 和 2 项架构检查，共 35 项。覆盖登录失败与锁定、授权或停用后旧会话失效、重新启动后合法会话恢复。Checkstyle 0。认证 XML 在 JAR 内与源码一致且只收录一次，产品 JAR 连接测试库后 Actuator 为 `UP`，Compose 已清理。日志为 `.worktrees/backend-persistence-auth-account-xml.log`。

### 报废 JDBC 读取

`ScrapReadRepository` 集中处理列表、详情、逾期清单、目录资格及其固定列。请求、处置、纠正、冲正、找回和目录行通过 `DataClassRowMapper` 读为具名投影。列表和计数继续共享可见范围，资格存在性查询保留原谓词，事件历史保留原 JDBC 时间值和 JSON 字段。状态和角色判断由 Service 及视图组装持有，审计身份动作全关，已存快照按原形解析。取消按钮与实际操作共用相同的角色和状态规则。

`ScrapSubmitHttpRuntimeCase` 13 项、`ScrapWireShapeTest` 12 项通过。HTTP 用例覆盖报废全流程、权限、原路回滚和迟到审计失败，线形用例与旧投影比对字段、显式空值和时间类型。D6-24 Duty 联合运行时用例 1 项通过，共 26 项。Checkstyle 为 0，隔离 MySQL 容器和数据卷已清理。原始日志为 `.worktrees/backend-persistence-scrap-read-r1.log`。

### 报废资产锁定读取与恢复

独立、报失和维修来源读取直接返回资产来源对象。原保管关系、纠正、冲正、找回、处置核身与资格列表使用具名字段，目标库位返回仓库 ID。锁谓词、取得锁的顺序、错误码及历史快照的数字 ID 规则沿用原实现。

GitNexus 将来源资产锁定及独立报废恢复判为高风险，各有 3 个直接调用方。暂存区检查命中报失报废执行及来源资产锁定的一条流程，整体风险为中。

同一隔离 MySQL 中，普通报废、报失及返厂的 105 项真实 HTTP 和响应、架构的 18 项检查均通过。提交后实际落库的来源快照与旧 JDBC 行序列化结果逐字节一致。覆盖授权、审计失败回滚、原保管关系恢复、冲正、关联报废和遗失核销后找回。Checkstyle 0，Compose 已清理。日志为 `.worktrees/backend-persistence-asset-scrap-locks.log`。

### 报废纠正、冲正和找回写入

`ScrapFollowUpRepository` 以显式列和具名记录提供纠正、冲正、找回的锁定读取，覆盖审批、认领和执行。纠正保持子记录后父单的加锁顺序以及执行前的经办人检查；冲正和找回仍按父单、子记录、处置行的顺序加锁。沿用历史证据时间转换、授权错误码、审计载荷和幂等回执结构。架构检查覆盖新 Repository 签名。

GitNexus 将三处事务校验方法判为低风险，各有 3 个直接调用，涉及报废域的三个执行入口。整批改动检测标为高影响，列出 14 条关联流程。三个申请入口的方法体已与基线逐字节比对一致。隔离 MySQL 的报废 HTTP 13 项、持久层架构 2 项、遗失核销后找回原卡 HTTP 1 项通过，Checkstyle 0。初次启动使用系统旧 Node，原生 TypeScript 用例失败；切换项目 Node 24 后通过。Compose 已清理，日志为 `.worktrees/backend-persistence-scrap-follow-up-r2.log`。

下一组写入核对从维修主单 `RepairService.header`、返厂主单 `RepairFactoryService.header` 及返厂轮次 `round`、授权范围 `scope` 的锁定读取开始。报废主单、处置和附件写入的固定字段继续分批处理。

### 报废主单、处置锁与期初证据

`ScrapReviewRepository` 用 17 个显式列承接取消、纠正申请、冲正申请、找回申请、审批、认领、三类执行和处置的主单读取。执行与处置的经办人校验仍先于回执重放，处置仍先锁主单，再检查活动冲正和处置记录。期初厂家证据的联查返回具名投影，沿用原记录中的派出、处置时间及证据来源。域内持久层架构检查覆盖新增 Repository。

整批改动检测列出 8 条关联流程，逐条复核原写入和回执 SQL。隔离 MySQL 的业务 HTTP 17 项、响应结构和架构 14 项通过，另有 2 项共享数据准备通过。覆盖取消、认领、实物处置、关联返厂和遗失核销、原键重放，以及 V77 留厂证据、销毁、驳回恢复和整批撤回。Checkstyle 0，Compose 已清理，日志为 `.worktrees/backend-persistence-scrap-main-r1.log`。附件登记与期初写入另行收敛。

### 报废附件与幂等回执

附件能力查询、上传预检及登记复用报废主单和处置的具名锁定结果。请求附件继续比对主单版本和活动业务锁，处置附件仍只锁待处置版本。报废提交、审批及后续操作、处置和附件登记的回执读写统一由 `ScrapReviewRepository` 承接。按原调用顺序校验权限和指纹，历史回执分别按原响应类型解析。

GitNexus 对回执重放和写入各识别到 18 个直接调用。已用源码核对原键字段、四种写入来源和各事务边界。隔离 MySQL 的报废、关联报失及返厂 HTTP 共 17 项，响应结构及架构 14 项，全部通过。覆盖扫描竞态、过期版本、原键重放、撤权和附件登记失败回滚。Checkstyle 0，Compose 资源已清理，日志为 `.worktrees/backend-persistence-scrap-attachment-receipt-r1.log`。

### 期初报废发布与撤回

`ScrapInitialRepository` 提供在库/在用资产、维修原单、返厂轮次和撤回事实的具名查询。四类期初报废来源共用写入对象，保持来源 ID、处理权初始版本、生成键及原资产业务锁转移。期初独立来源复用 `AssetScrapPort.SourceRow` 与现有扁平快照，保留数值 ID、显式空值和原责任情况。撤回沿用原状态及版本条件。

隔离 MySQL 的期初导入 HTTP 1 项、响应结构和持久层架构 18 项通过，另有 2 项共享数据准备通过。实际 HTTP 覆盖在库/在用、维修、普通遗失、返厂遗失、厂家留厂及销毁，并核对错误时间拒绝、驳回恢复和整批撤回。两条独立来源的持久化 JSON 与原列投影逐字节一致。Checkstyle 0，Compose 资源已清理，日志为 `.worktrees/backend-persistence-initial-scrap-r1.log`。

### 维修 JDBC 读取

`RepairReadRepository` 承接维修列表、详情主行、决定、履历、锁版本、实体处理、入库、归还、目标与收回记录查询。列表和计数使用相同角色范围。详情继续先重验操作者、锁定维修主行，再检查已批准接收人和普通角色权限；读取待收货或拒收交接继续使用 `FOR UPDATE`。固定列通过独立投影进入视图，旧写侧回执复用相同的序列化逻辑，冻结业务 JSON 仍按原形解析。返厂详情芯片依赖的既有跨模块接口继续由返厂域拥有。

GitNexus 将详情判为关键风险（5 个直接调用、6 个受影响流程），列表判为高风险。静态比对确认列表与计数谓词一致、主行和交接锁保留。改动检测把报价/成本的 `id` 及拒收链部分方法也列入范围，经核对相关 SQL 和写入体保持原样。定向验证全部通过，维修 HTTP 与线形测试各 18 项、归还 19 项、改派 18 项、返厂换新与回滚 2 项、关联报废 13 项，共 88 项。Node 24 执行原生调用，Checkstyle 为 0，隔离 MySQL 资源已清理。原始日志为 `.worktrees/backend-persistence-repair-read-r1.log`。

### 维修返厂授权与费用依据

`RepairFactoryScopeRepository` 显式选择授权记录的固定列。待审、已批准和回执查询共用具名授权记录，费用检查及派出前读取继续使用原来的当前读。授权 DTO 仍使用字符串 ID 和显式空值，已入库的费用授权快照保持原列名、列顺序、数值 ID、金额文本和内嵌 JSON。轮次和维修主单的固定字段安排在后续批次。

开工影响检查将返厂授权查询判为关键影响，定位到 6 个直接调用，以及返厂派出、范围审批、费用核验和回执路径。整批改动检测标为高影响，列出 12 条关联流程。费用授权快照与原投影逐字节比对，并核对 V52/V53 的 16 个实际列顺序。隔离 MySQL 的返厂 HTTP 及原生 Page 47 项、线形 15 项、持久层架构 2 项均通过，覆盖行锁等待后采用新预算、并发认领费用版本、晚审计回滚和原键重放。Checkstyle 0，容器和数据卷已清理。日志为 `.worktrees/backend-persistence-repair-factory-scope-r1.log`。

### 维修返厂轮次

`RepairFactoryRoundRepository` 为分页、轮次详情和活动轮次加锁读取提供具名投影。派出、验收、费用、换新、部件、原件登记及返厂遗失续修通过轮次字段访问器校验业务状态。详情与回执复用同一个映射，保留字符串 ID、金额文本、显式空值和原机快照。V71 的历史期初撤回轮次继续显示原派出凭证；活动轮次过滤仍只选待派出和已派出。

GitNexus 将轮次加锁读取判为关键影响，定位 17 个直接调用和 7 类关联流程。整批改动检测标为关键影响，列出 18 条关联流程。核对了与 V52/V53/V71 一致的 27 个投影列。隔离 MySQL 的返厂 HTTP/原生 47 项通过，另有线形 16 项和架构 2 项通过，Checkstyle 0。覆盖费用审批、返厂报失和找回续修、原机收回、并发换新、晚审计回滚和原键重放；增加历史期初撤回轮次的响应结构对照。Compose 资源已清理。日志为 `.worktrees/backend-persistence-repair-factory-round-r1.log` 与 `.worktrees/backend-persistence-repair-factory-round-wire-r2.log`。维修主单与换新关联查询的固定字段继续在后续分批处理。

### 维修返厂换新与关联报废证据

`RepairFactoryReplacementRepository` 为换新列表、写入、原机销毁和报废证据提供具名字段。保留维修主单和轮次锁顺序、V77 期初处置证据的查询顺序及原机报废资格。新卡与入库草稿仍由各自域负责，正式入库单的权限决定换新资产 ID 是否可见。换新快照、证据标识与原键回执沿用原字段。

GitNexus 将原机销毁读取判为关键影响，命中 4 个直接调用及 6 类关联流程。隔离 MySQL 的返厂 HTTP 与原生 Page 47 项、线形 16 项、持久层架构 2 项通过，覆盖并发换新、新卡及入库草稿、原机销毁后拒绝收回和报失、报废取证、事务回滚和原键重放。改动检测未发现额外关联流程，另逐字节核对原收回与报失资格入口的方法体。单独复验 V77 已有期初处置的留厂、销毁、错误时间拒绝、驳回恢复和整批撤回，1 项 HTTP 用例通过，另 2 项为共享数据准备。Checkstyle 0，日志为 `.worktrees/backend-persistence-repair-factory-replacement-r1.log`、`.worktrees/backend-persistence-repair-factory-opening-disposition-r1.log`。

### 维修返厂主单与业务锁

`RepairFactoryHeaderRepository` 以 11 个显式列承接返厂主单加锁读取，分离回执查询的业务锁版本与命令执行的锁定校验。审批、派出、收回、换新、报失续修和证据入口通过具名字段处理权限、状态和版本。四处资产版本流转采用具名记录中的新版本，原始审批和冲突审计继续以各自版本写入。转派的返厂身份校验改为直接传递维修、资产及版本值。

GitNexus 将返厂主单加锁读取判为关键影响，识别出 26 个直接调用及 11 类关联流程，整批改动检测列出 10 条关联流程。真实 MySQL 的返厂 HTTP/原生 47 项、转派 HTTP/原生 18 项、响应结构 16 项及持久层架构 2 项通过，覆盖并发锁等待、处理权转移、报失续修和晚审计回滚。Checkstyle 0，Compose 资源已清理，日志为 `.worktrees/backend-persistence-repair-factory-header-r1.log`。维修主服务的通用主单、报废主单及返厂剩余独立快照查询继续分批处理。

### 维修返厂事件、费用与配件

`RepairFactoryFactsRepository` 为返厂事件、报价、实际费用、配件和附件提供显式列与具名投影。工厂明细沿用原排序、十进制金额文本及实际费用为空时的显式空值。返厂回执复用锁定回执查询，冲突履历保留排除两种冲突事件的条件和共享锁。范围审批快照沿用意见顺序、数字型操作人 ID 和附件数组。配件处理继续核对最近一次收回时间和原有行锁。

GitNexus 将轮次视图、附件选择、重放与冲突列为 HIGH。隔离 MySQL 的 134 项 HTTP 和原生检查，以及 16 项响应结构和 2 项架构检查全部通过。覆盖并发实际费用、报价变化使范围依据失效、原卡配件记录、晚审计回滚、附件权限及跨域报失和报废。Checkstyle 0，隔离数据库资源已清理，日志为 `.worktrees/backend-persistence-repair-factory-facts.log`。接续返厂处理摘要、费用审批依据和报表等剩余固定查询。

### 维修返厂摘要与费用审批依据

返厂守卫使用范围与轮次的具名摘要，只读取可公开的字段。维修详情、改派和返厂详情共用摘要响应。收回、现场处理和返厂实收时间继续按原顺序和 UTC 口径比较。费用累计及报价读取使用标量映射，费用依据返回具名对象并保留 `confirmedTotal`、`unassessedCount`、`confirmedRoundCount`、`latestQuoteId` 的顺序和类型。计算中的加锁读、空费用和报价缺失语义沿用原流程。

GitNexus 将守卫摘要和后续处理判为 CRITICAL，暂存改动检测识别 17 条关联执行流程。隔离 MySQL 的 110 项 HTTP 与原生检查、34 项响应结构、2 项架构检查及 1 项独立 V52→V53 有数据升级通过。新断言逐字节核对初始费用依据，并验证报价变化后旧审批依据失效。首轮编译检测到报价标量缺少目标类型，补齐后整组复验通过，Checkstyle 0。两组隔离数据库资源均已清理，日志为 `.worktrees/backend-persistence-repair-factory-summary-r2.log`。接续剩余报表和根工作树差异语义核对。

### 通用维修主单与事务读取

`RepairService` 复用 `RepairReadRepository.lockedHeader` 的具名主单投影，补齐借用快照、业务时区和创建时间，并使用显式列代替事务主单的 `SELECT *`。可见性、处理人、状态、版本、实物守卫、退回和改派直接读取具名字段。审计调用仅传主单 ID，移除三个为传递 ID 创建的临时 Map。原锁定顺序、404 错误、快照 JSON、HTTP 响应及回执序列化由原业务入口继续处理。

GitNexus 将主单入口列为 CRITICAL，识别 33 个直接调用。暂存区检测识别 23 条关联执行流程，覆盖维修提交、受理、完工、退回及跨域关联。定向验证共执行 223 项，222 项通过。隔离 MySQL 下的审批、实物、归还、改派、返厂、报失、报废及盘点关联均通过，含 18 项响应结构和 2 项架构检查。代确认原生登录 1 项返回 HTTP 500，纯远端基线 `d947f397` 单独复现同一 HTTP 500，均因 `localMiniWechatIdentity` 与 `requisitionWechatFixture` 重复注册，按既有身份问题登记。Checkstyle 0，Compose 资源已清理，日志为 `.worktrees/backend-persistence-repair-main-runtime.log` 和 `.worktrees/backend-persistence-repair-proxy-baseline.log`。下一批核对归还交接、已批准目标、来源及冲突记录等独立查询。

### 维修归还交接与来源

`RepairReadRepository` 统一读取归还来源、待处理交接、指定交接、已批准目标及实物处理。交接列表和事务读取共用显式列，指定交接继续按维修单与交接 ID 锁定，待处理查询仍锁定待签收及拒收记录。可见性、目标变更、再次送达、撤回、归还转维修及代确认通过具名字段读取。关联报废及改派的实物和目标快照复用现有线形投影。

GitNexus 将来源和详情列为 CRITICAL，分别识别 9 个和 5 个直接调用。交接与目标为 HIGH。暂存改动检测列出 25 条关联执行流程。隔离 MySQL 执行 102 项 HTTP 及原生用例，101 项通过，另有 18 项响应结构及 2 项架构检查通过。报废引用中的实物处理与已批准目标按原 LinkedHashMap 组装逐字节核对。唯一失败仍为已在纯远端基线复现的代确认原生登录 500，测试环境的微信身份 Bean 重复注册。Checkstyle 0，隔离数据库资源已清理，日志为 `.worktrees/backend-persistence-repair-return-rows.log`。后续收敛维修回执、冲突履历及业务锁等固定查询。

### 维修回执、冲突履历与业务锁

`RepairReadRepository` 提供锁定回执和最近有效事件投影。幂等重放继续先锁回执，随后锁维修主单并重验可见性，再校验请求指纹和读取原响应。冲突读取继续排除冲突事件并使用共享锁，错误字段与审计载荷沿用原格式。活动业务锁共用相同条件，同时保留详情允许缺失、快照要求唯一、事务写入加锁校验三种语义。改派的候选账号与目标账号状态使用具名字段，保留先锁账号再锁维修主单的顺序。

GitNexus 将重放、业务锁、冲突处理判为 HIGH，直接调用分别为 14、11 和 7 个。改动检测识别 10 条关联流程。真实 MySQL 上的 101 项 HTTP 与原生检查、18 项响应结构、2 项架构检查通过，覆盖改派权限撤销后重放拒绝、并发实体收回、原键重放、快照字段顺序兼容及晚审计回滚。定向运行单独排除了已在远端基线复现的代确认原生登录测试，保留其他 15 项代确认用例。Checkstyle 0，日志为 `.worktrees/backend-persistence-repair-receipt-lock.log`。下一批处理维修审批证据和协作链路的固定字段。

### 维修审批证据与技术协作

`RepairCollaborationRepository` 将协作邀请、候选技师、本人邀请及意见读取改为具名投影。技师目录和本人邀请的列表与计数共享条件。协作服务复用维修主单和回执读取，保留先定位主单、锁主单、再锁邀请的顺序，并在原键重放前核验参与人及当前权限。审批冻结的照片和技术意见使用显式投影，意见快照继续包含字符串化的操作人 ID 和原附件数组。审批后的追加意见不会改写已冻结快照。

GitNexus 将复用的主单和回执入口分别评为 CRITICAL 和 HIGH。隔离 MySQL 的 146 项 HTTP 与原生检查、28 项响应结构和 2 项架构检查通过。覆盖邀请竞态、当前角色撤销、附件作用域、幂等重放、晚审计失败回滚及审批冻结。实际落库技术意见片段与旧列投影逐字节一致。保留此前已登记的代确认原生登录用例排除，其他 15 项代确认用例通过。Checkstyle 0，日志为 `.worktrees/backend-persistence-repair-collaboration.log`。接续返厂事件、费用和配件中剩余的固定字段查询。

### 报失列表与待跟进

`LossReadRepository` 承接报失列表及待跟进的分页与计数，选择显式列并映射为具名投影。普通列表的仓库可见范围仍以审批快照为条件，待跟进继续保留仓库角色例外和原审查日期排序。已存回执与详情使用的旧行映射和新投影共用响应序列化。详情主行、履历、找回及写操作的锁定读取仍待迁移。

`LossHttpRuntimeCase` 45 项、`LossWireShapeTest` 7 项通过。复验追加核对同一已确认报失记录在普通列表、待跟进与确认回执中的完整字段，相邻页的空结果与总数，以及非相关账号的可见范围。补测 1 项通过，两轮 Checkstyle 为 0，隔离 MySQL 资源已清理。GitNexus 将列表及响应映射判为关键风险，变更检测命中的 `search`、`clock` 和 `withRepairId` 经源码核对未改其逻辑。原始日志为 `.worktrees/backend-persistence-loss-list-r1.log` 和 `.worktrees/backend-persistence-loss-list-paging.log`。

### 报失详情、找回及锁定读取

`LossReadRepository` 承接报失主行、找回记录、事件履历、业务锁及幂等回执。报失 Service 和报失转报废 Port 共用同一锁定主行投影，固定字段直接参与可见性、来源资格、处理人、版本及状态校验。详情的事件与找回数量限制、排序及计数规则沿用原 SQL。找回保留先定位父单，再锁父单、找回单与业务锁的顺序；幂等重放仍先锁回执，再重验报失详情权限。JSON 业务快照和已存回执格式保持兼容。

GitNexus 将详情、主行锁定、权限与确认遗失来源判为关键风险。详情为 39 个直接引用、31 条流程，主行锁定为 23 个直接引用、31 条流程。隔离 MySQL 上通过报失 HTTP 45 项、线形等价 7 项、关联报废 HTTP 13 项，共 65 项。用例覆盖权限拒绝、并发确认、迟到审计回滚、跨维修/返厂/归还/调拨找回、历史回执及报失转关联报废。另外在独立 MySQL 上顺序通过 V56、V57、V58 带数据升级与重复迁移验证 3 项，覆盖历史事件、回执与快照保留。各轮 Checkstyle 0，隔离资源已清理。原始日志为 `.worktrees/backend-persistence-loss-detail-r1.log` 和 `.worktrees/backend-persistence-loss-detail-upgrade-r1.log`。

### 借用签收与延期读取

借用列表、明细、延期、提醒及幂等回执由仓储用显式列映射为具名记录。列表及总数共用绑定后的角色范围，明细先锁借用并授权，再读资产和履历。签收在原事务中以具名来源记录检查已批借用与日期。签收之前的延期通过 `BorrowRequestDatePort.BorrowRequestSnapshot` 传递申请人、状态、日期、版本及参数快照。

GitNexus 将借用详情、锁定读取与原数字字段转换标为中风险，签收和延期入口为低风险。源码核对签收由领用交接事务调用，延期保留版本、锁顺序、幂等指纹和响应形状。架构检查覆盖新增仓储、签收 Port 与借用日期接口。

两组隔离 MySQL 共通过 9 项 HTTP、13 项响应形状与 2 项架构检查。覆盖签收后持久化一条开放关系、签收失败回滚、签收前后延期、权限、状态冲突及历史回执重放。Checkstyle 0，数据库和 Compose 已清理。日志为 `.worktrees/backend-persistence-loan-candidate-r1.log` 和 `.worktrees/backend-persistence-loan-before-receipt.log`。

原生借用界面断网重放用例在登录阶段因两个身份测试 Bean 冲突返回 500，整改工作树与干净远端 `d947f397` 均复现。该用例计为失败并已登记到[原交接单](V87-runtime-red-handoff.md#6-借用原生回归的同类基线失败)。

### 归还列表、明细及核验读取

归还主表、后续事项、待核验资产、仓库库位与回执读取使用具名投影或标量。列表与总数共用绑定后的可见范围，明细先锁定并校验归还单权限，再读取资产、锁版本和后续事项。正常、损坏、遗失及报失找回相关的核验维持原版本条件和锁定顺序，历史回执保持原字段和来源 JSON。

GitNexus 把详情标为高风险，报告命中 16 个直接调用点。源码按控制器、归还事项及跨域触发路径核对，暂存范围限于归还服务、仓储、视图和对应测试。新增仓储已纳入具名类型架构门禁。

两组隔离 MySQL 共验证 19 项不同的 HTTP 用例和 13 项响应结构及架构检查，均通过。覆盖列表与遗失跟进摘要、权限、原路退回、损坏转维修、遗失报告重试、改派后核验和审计失败回滚。仓库与库位目录补测有效条目和非库管拒绝，首次断言使用 ROOM 夹具，改为在既有拣选库位准备完成后执行并复跑通过。Checkstyle 0，Compose 已清理。日志为 `.worktrees/backend-persistence-return-repository.log` 和 `.worktrees/backend-persistence-return-catalog-repair-r1.log`。

### 归还改派与处理人不可用声明

归还改派复用已锁定的归还单和资产状态。候选处理人、回执和核验事项均使用具名类型。声明回放与改派回放沿用各自的过期时间条件，处理人校验、资产锁、所有权版本和有效待办的持久化规则沿用原链路。改派审计记录使用与核验响应相同的具名事项。

GitNexus 将改派、声明和锁定资产读取标为低风险。源码核对覆盖两个控制器和归还详情回读。架构检查增加归还改派服务的具名边界约束。

隔离 MySQL 的 6 项真实 HTTP、11 项响应结构和 2 项架构检查均通过。覆盖重复声明去重、旧回执重放、目标资格、版本和锁漂移、审计失败回滚、并发改派只有一个成功方及新处理人完成核验。实际落库的改派审计事项与核验响应一致。Checkstyle 0，Compose 已清理。日志为 `.worktrees/backend-persistence-return-reassignment.log`。

### 借用提醒与归还转维修

借用提醒复用锁定借用和资产投影，按原冻结时区计算到期及逾期，已关闭关系和已报废资产仍按原待办规则处理。归还转维修的来源列表、锁定的损坏归还、活动锁版本及已关联资产使用具名记录或标量。保持原退回借用的历史来源、维修处理人、幂等与后续事项状态转换。

GitNexus 将维修进度回写标为中风险，报告识别 5 个直接调用与 2 条流程。借用提醒和维修来源锁定入口为低风险。架构检查纳入提醒服务及归还转维修 Port。

隔离 MySQL 的 13 项真实 HTTP、16 项响应结构及 2 项架构检查通过。覆盖逾期待办去重及遗失责任切换、维修来源唯一接单、驳回或撤销时原锁恢复、归还后的借用历史、审计失败回滚和原回执重放。Checkstyle 0，Compose 已清理。日志为 `.worktrees/backend-persistence-loan-reminder-return-repair.log`。

### 报失、找回、维修及期初借用读取

报失、找回和维修通过同一仓储读取开放借用的具名记录。报失所有人过滤仍在加锁 SQL 内，维修上下文继续携带借用版本和到期日。期初撤回读取来源、批次、关系状态及版本专用投影，保留只允许回滚该批开放且未变更借用的条件。架构检查覆盖这三个 Port。

GitNexus 将维修读取开放借用标为关键风险，报告命中 18 个直接调用及 6 条流程。报失找回及期初撤回的读取为低风险。存量维修快照的字段和核销、找回、撤回的状态更新条件均沿用原语义。

报失、维修归还及返厂的 13 项真实 HTTP、5 项响应结构及 2 项架构检查通过。另按 D6-08 门禁顺序在新隔离 MySQL 跑过持久任务、导入批次和期初发布撤回 HTTP 各 1 项，共 23 项通过。首次将整个导入用例类混入定向测试，命中了缺前置账户与跨进程标记的用例，按正式测试选择与顺序重跑后期初发布撤回通过。Checkstyle 0，两组 Compose 已清理。日志为 `.worktrees/backend-persistence-loan-cross-domain.log` 和 `.worktrees/backend-persistence-loan-initial-r1.log`。

### 期初维修发布与撤回

新增 `RepairInitialRepository`，集中读取期初维修单、实物库位版本、可撤回的业务锁及已变化的返厂轮次。维修单读取返回具名记录，其他读取采用标量。锁定条件和调用顺序保持一致。期初维修事件以已序列化的 JSON 字符串入库，沿用原载荷字段。

GitNexus 将发布、撤回及事件入口判为高风险，涉及维修、期初导入和资产。暂存检测用于核对实现与对应门禁范围。

按正式 D6-08 顺序，隔离 MySQL 的持久任务、导入批次、期初发布撤回 HTTP 各 1 项，以及架构检查 2 项均通过。HTTP 覆盖内部维修、已寄出返厂、成功撤回及下游变化后拒绝撤回。首次架构检查命中审计 Map 参数，已改用显式 JSON 字符串并补齐发布与撤回两处调用。最终 Checkstyle 0，Compose 已清理。日志为 `.worktrees/backend-persistence-repair-initial-r2.log`。

### 资产报失与找回读取

`AssetLossRepository` 集中具名化报失资格、锁定资产、找回详情、原保管人与库位及库位选择。报失与不同去向的找回共用相同的锁定资产投影和七个保管字段比较，保留各去向的业务限制和错误码。单独报失使用原字段迭代顺序生成存量格式，其他来源沿用既有具名快照。

GitNexus 将资格、资产锁定、快照及找回核验标为关键风险。暂存检测命中 9 条报失搜索、确认遗失和跨来源找回流程。验证以源码调用、真实 MySQL 和存量序列化对照为准。

报失 45 项、返厂关联报失 4 项、遗失归还 2 项，以及序列化和架构 9 项均通过。覆盖资产资格、原保管找回、转调拨、转归还、转维修、状态漂移、审计失败回滚和幂等。测试同时证明普通及共享资产的新报失快照与旧序列化逐字节一致。

随后按正式顺序通过期初持久任务、导入批次及发布撤回 3 项，共 63 项，含 54 项真实 MySQL。Checkstyle 0，Compose 已清理。日志为 `.worktrees/backend-persistence-asset-loss.log`。

### 调拨列表、目录和人员交接

`TransferReadRepository` 持有调拨申请列表、可调拨资产、待签收、目标目录和人员交接查询。可调拨资产及调拨申请的列表和计数共用可见条件，并绑定账号、组织和员工参数。待签收保留接收人、签收状态和可选单项筛选，沿用原分页顺序及总数口径。人员交接的七组事实分别使用具名投影，保留借用日期的既有驱动值及 HTTP 字段。调拨详情、写入前的锁定读取、改派和幂等回执仍待迁移。

最终候选定向通过 23 项，其中 HTTP 5 项、线形等价 17 项、日历 1 项。HTTP 核对列表分页、创建人范围、五类目录、人员交接授权及待签收，另覆盖改派回滚、并发签收和拒收恢复。Checkstyle 0，隔离 MySQL 资源已清理。定向日志为 `.worktrees/backend-persistence-transfer-read-focused.log`。

隔离 MySQL 上另运行交接 HTTP 全套、调拨线形和日历用例。第二轮合计 110 项，85 项通过、18 项按用例开关跳过、7 项失败。全部 7 项失败在干净的 `origin/main` 再次复现，小程序登录发现两个 `MiniWechatIdentityPort` 候选 `localMiniWechatIdentity` 和 `requisitionWechatFixture`，导致 HTTP 500。这个测试装配问题与 V87 的重复身份 Bean 来源相同。日志为 `.worktrees/backend-persistence-transfer-read-r2.log` 和 `.worktrees/backend-persistence-transfer-remote-baseline.log`。

### 调拨详情与事务读取

`TransferReadRepository` 增加锁定主单、按资产 ID 排序锁定明细、履历、签收凭证、改派账号、业务锁及幂等回执。审批、移交、签收、拒收恢复、目标更改、改派和报失转调拨沿用原业务条件、错误码、事务顺序和历史响应字段。改派将明细行与业务锁版本放在具名对象中，既有 JSON 快照、审计和回执哈希规则沿用原实现。代理签收主单及处理人查询只读取单列 ID。

GitNexus 将详情和主单锁定判为关键风险，分别有 32 个、14 个直接引用；代理签收锁定判为高风险。交接、报失、调拨线形和日历综合复跑 155 项，130 项通过、18 项按用例开关跳过、7 项失败。7 项均在纯远端基线复现，仍为小程序登录的身份 Bean 重复。45 项报失 HTTP 全部通过，包括跨域报失转调拨。综合日志为 `.worktrees/backend-persistence-transfer-detail-r1.log`。

最终代码通过 30 项定向用例，包括调拨 HTTP 12 项、线形等价 17 项和日历 1 项。HTTP 核对签收凭证过期或错码、并发签收、拒收恢复、不可用声明、改派回滚、代理签收和目标更改。独立 MySQL 上另通过 V26、V27 带数据升级与重复迁移验证各 1 项。Checkstyle 0，隔离容器与数据卷已清理。定向和升级日志见 `.worktrees/backend-persistence-transfer-detail-focused.log`。

### 盘点任务、范围和分配

`InventoryTaskRepository` 承接任务与明细列表、锁定主行、定时启动、执行人分配检查和幂等回执。管理员和执行人的分页、计数继续应用原可见条件，执行人必须仍参与任务且分配到明细。发布仍在同一事务锁定任务，按资产 ID 顺序冻结范围、校验预览摘要并更新状态；定时启动沿用 `FOR UPDATE SKIP LOCKED`。响应保留角色差异、历史范围 JSON 的 ID 字符串化规则与回执归一化。

最终候选在隔离 MySQL 上通过 30 项，涵盖 V31 带数据升级与重复迁移 1 项、盘点任务 HTTP 8 项、主档响应等价 20 项、观察终止与工作台 1 项。Checkstyle 0，隔离容器和数据卷均已清理。任务用例覆盖管理员与执行人可见范围、发布摘要漂移回滚、分配历史、定时并发和大整数标识。定向日志为 `.worktrees/backend-persistence-inventory-task-focused.log`。

综合运行 82 项，79 项通过，其余 3 项均在干净远端基线复现。2 项为小程序身份 Bean 重复，另一项为复核与观察测试共用数据库时工作台用例统计到其他夹具，断言期望 1 条、实际 14 条；在隔离数据库单独复测已通过。综合日志为 `.worktrees/backend-persistence-inventory-task-r1.log`，基线对照为 `.worktrees/backend-persistence-inventory-task-remote-baseline.log` 及 `.worktrees/backend-persistence-inventory-shared-db-baseline.log`。

### 盘点观察、校准与照片采集

`InventoryObservationRepository` 读取时钟校准、事件回执、盘点轮次指纹、上传范围、照片回执及冻结范围人员。观察和照片采集共用任务、明细、参与人及上传范围投影。继续先锁定任务并重验参与资格，再读取历史回执；校准仍核对账号、绑定和设备。照片处理继续在写入回调中锁定上传范围，保留已上传字节重放、过期处置和终态迟到证据的原条件与事务边界。

隔离验证通过 75 项，其中 V32 带数据升级 1 项、观察 HTTP 28 项、校准时间 2 项、复核 HTTP 24 项、盘点封存响应等价 20 项。覆盖身份撤销、旧分配、计数竞争、过期照片、回执重放和迟到证据转复核。观测与复核使用独立 MySQL，Checkstyle 0，容器和数据卷均已清理。原始日志为 `.worktrees/backend-persistence-inventory-observation-r2.log`。已在纯远端复现身份 Bean 冲突的原生采集登录用例未纳入本轮定向运行。

### 盘点选择与证据处置

`InventorySelectionRepository` 显式映射复核状态、选择历史、观察、回执、校准与证据处置，并复用任务与明细投影。服务使用具名字段检查轮次版本、复核资格、处置结果和跨域单据关联。原加锁顺序、回执指纹、已选证据接受及历史审计继续使用既有规则。差异维度共用具名证据入参，差异与封存尚待迁移的调用继续使用兼容入口。动态物理快照沿用已落库 JSON 契约。

通过 51 项定向验证，含 V35 和 V36 带数据升级各 1 项、复核 HTTP 24 项、响应结构 19 项、封存和就绪各 3 项。MySQL 场景分别隔离，覆盖历史回执、轮次冲突、处置后接受、封存阻断及重新收集。Checkstyle 为 0。日志为 `.worktrees/backend-persistence-inventory-selection-r2.log` 和 `.worktrees/backend-persistence-inventory-selection-cross-r1.log`。GitNexus 暂存检测报告低风险，0 条已索引流程受影响，运行时范围以实际用例为准。

### 盘点差异复核

差异列表和准备动作通过盘点复核仓储读取主体、观察、决策历史与关联单据。差异决策和维修上下文读取改用任务、主体、维修观察和单据 ID 的具名投影。保留主体版本检查、原有锁顺序、正式调拨或维修的调用次序、联合决策的事务边界及历史回执回放。封存仍有一个旧的差异维度入口，待封存批次迁移调用方后移除。

通过 53 项定向验证，含 V34 带数据升级 1 项、复核 HTTP 24 项、响应结构 19 项、盘点维修 HTTP 9 项。覆盖联合决策冲突、正式调拨和维修回滚、已有维修关联、原生会话及历史回执。三个 MySQL 场景独立运行并清理，Checkstyle 为 0。日志为 `.worktrees/backend-persistence-inventory-difference-r2.log`。GitNexus 暂存检测为低风险，未识别受影响流程。

### 盘点普通复核事务读取

普通复核详情、候选观察、观察分页、复核结果和胜出记录均使用具名投影。复用任务主行锁、已有复核结果及锁定回执查询。任务明细和批量复核保持按资产 ID 排序，逐明细仍在原位置加锁，原观察与分页查询继续用共享锁。观察、任务和明细的快照 JSON 沿用递归 ID 字符串化，未复核状态保留 `{"version":0}`，历史回执按原指纹重放。

定向复验 81 项通过，包括隔离 MySQL HTTP 及原生 58 项、响应兼容 21 项和架构 2 项，另有独立 V32→V33 有数据升级及重复迁移 1 项通过。覆盖大整数观察 ID、混合正常与冲突结果、两管理员并发、原键重放、关闭及迟到损坏；两组 Compose 资源已清理。首轮 Checkstyle 报告未使用导入，移除后复验 0。日志为 `.worktrees/backend-persistence-inventory-normal-review-r2.log`。接续盘点发现与同步剩余固定行读取。

### 盘点发现观察与同步事务读取

发现详情和补采读取复用具名任务及观察投影，补采候选和计数共享筛选。发现处置与补采使用原有锁定回执，继续在任务和观察校验后检查请求指纹。同步名册、设备、声明和回执采用具名字段，保留先锁任务再校验参与人的顺序、设备去重及排序、绑定和水位检查、声明可选字段与封存摘要输入。发现决定历史、主体和关联记录的固定列继续单独收敛。

定向 83 项通过，包括隔离 MySQL HTTP 及原生 60 项、响应结构 21 项、架构 2 项。覆盖发现回执和补采、同步撤权与水位变化、JVM 中断后原键回放，以及封存摘要和失败回滚。另在独立数据库分别通过 V36→V37 与 V37→V38 有数据升级和重复迁移。Checkstyle 0，三组 Compose 资源已清理，见 `.worktrees/backend-persistence-inventory-finding-sync.log`。

### 盘点发现主体、决定与关联履历

发现与时间主体复用具名复核行，分别保留原有普通读和事务加锁读取。决定历史、正式入库关联和补采履历以显式列读取，保留按版本倒序、结果上限、字符串化 ID 和左联缺失时的空字段。刷新入库和跨观察去重继续在原位置加锁，当前主体与回执授权检查顺序沿用原流程。

隔离 MySQL 业务及原生用例 49 项、响应结构 21 项及架构 2 项通过。覆盖非企业与重复卡、正式入库关联直至验收、被拒或取消后重开、并发决定、补采回滚及提交 JVM 中断后的原键重放。独立 V36→V37 有数据升级及重复迁移另通过 1 项。Checkstyle 0，两组 Compose 资源已清理，见 `.worktrees/backend-persistence-inventory-finding-history.log`。接续封存证据包的固定关系投影。

### 盘点就绪与未观察原因

`InventoryReadinessRepository` 显式映射就绪视图、历史原因、缺失原因的轮次及原始回执，统一维护完成度计数。就绪服务复用任务、明细和锁定复核投影，通过具名字段判断可采集、未观察、缺失报失重试和进入待复核。保留按资产 ID 分页、按轮次读取原因、已有观察阻断、报失关联及回执的原有锁和事务边界。

定向验证通过 46 项，含 V39 带数据升级 1 项、就绪 HTTP 12 项、响应结构 19 项、封存 HTTP 14 项。覆盖未观察原因分页、重复回执、缺失报失转交与重试、待复核流转以及封存阅读。各 MySQL 验证独立运行，Checkstyle 为 0。日志为 `.worktrees/backend-persistence-inventory-readiness-r1.log`。

### 盘点封存报告读取

封存报告头、审计处理人和封存明细分页由 `InventorySealRepository` 返回具名投影。报告节以固定枚举关联表和排序列，各页保持已有排序、计数、权限检查和共享锁。报告中的封存 JSON、摘要以及原响应字段继续按已有契约输出。封存形成前的证据链与快照组装在下一批迁移。

定向验证通过 35 项，含 V40 带数据升级 1 项、封存 HTTP 14 项、封存响应结构 20 项。覆盖已封存清单和证据读取、分页、历史回执、同步声明及封存冲突表现；Checkstyle 为 0，两套隔离 MySQL 均已清理。日志为 `.worktrees/backend-persistence-inventory-seal-report-r1.log`。

### 盘点封存证据与写入

`InventorySealSourceRepository` 为封存验证提供任务、盘点明细、复核结果、观察和回执的具名投影。封存验证与差异复核共用具名证据输入，移除了旧的 Map 适配入口。未观察原因、已选证据的前后版本和原始观察回溯仍遵循既有共享锁，写入仍在同一任务锁和事务内执行。

快照组装保留历史 JSON 列名、显式空值、标识字符串化和摘要计算方法。仅序列化边界读取快照字段，业务判断使用具名投影。13 份快照投影已逐项与迁移定义的原列顺序核对一致。

定向验证通过 53 项，含 V40 带数据升级 1 项、封存 HTTP 14 项、封存响应结构 20 项、迟到证据 HTTP 18 项。覆盖封存写入和回滚、复核版本竞争、进程退出后重放、迟到证据与原报告隔离。三个 MySQL 场景独立运行，Checkstyle 为 0。日志为 `.worktrees/backend-persistence-inventory-seal-write-r1.log`。

### 盘点迟到证据复核

`InventoryLateRepository` 具名映射迟到案件、决策历史、维修摘要和历史回执。复核服务复用锁定任务投影，对补盘确认仍校验关联任务版本、资产和封存结论。待补证列表按照原查询锁定顺序及 100 条批次准备，已封存的证据仍被排除。迟到案件快照继续作为存档 JSON 保存和投影。

定向验证通过 47 项，含 V41 带数据升级 1 项、迟到证据 HTTP 18 项、迟到损坏维修 HTTP 8 项和响应结构 20 项。覆盖并发决策、终态任务隔离、原始回执、补盘及损坏维修各自的待办和状态。三个 MySQL 场景独立运行并清理，Checkstyle 为 0。日志为 `.worktrees/backend-persistence-inventory-late-service-r1.log`。

### 盘点迟到损坏维修

迟到损坏维修复用迟到证据仓储中的锁定损坏状态、任务和回执投影，历史、来源观察及决策冲突使用具名字段。来源校验仍比较原快照摘要、事实、结果和资产对应关系，保留与普通补盘各自独立的版本、待办以及既有维修关联事务。

定向验证通过 47 项，含 V51 带数据升级 1 项、迟到损坏维修 HTTP 8 项、迟到证据 HTTP 18 项和响应结构 20 项。覆盖与补盘分别收口、同资产正式维修关联、并发、审计写入失败回滚和原生照片访问。三个 MySQL 场景独立运行并清理，Checkstyle 为 0。日志为 `.worktrees/backend-persistence-inventory-late-damage-r1.log`。

### 盘点终态补证登记

终态补证的观察、封存摘要、资产关联和原始观测摘要走具名读取。已采信复核复用封存来源投影，历史复核字段仍按照原顺序组装进补证快照。登记保留重复提交短路、锁顺序、分类口径、证据摘要及与原始观察同一事务写入。

定向验证通过 53 项，含 V41 与 V51 带数据升级各 1 项、迟到证据和损坏维修 HTTP 26 项、响应与跨域投影结构 25 项。覆盖过期证据、按原任务终态分类、补证回放、原封存结果隔离和维修侧事务。四套隔离 MySQL 均已清理，Checkstyle 为 0。日志为 `.worktrees/backend-persistence-inventory-late-registration-r1.log`。

### 封存证据关系与选择历史

封存选择历史、复核主体、决定、调拨、维修、反证处置、发现关联及补采履历使用显式列与具名结果。快照继续采用原有字段顺序、空值、字符串 ID 与嵌套证据转换。已移除架构门禁对两个关系读取方法的 Map 豁免。既有基础行保留生成原始快照的副本，业务判断使用各自的具名字段。

真实 MySQL 场景按原 JDBC 投影和序列化结果，逐字节比对新落库的选择历史、主体、决定和反证处置片段。隔离 MySQL 的 46 项 HTTP 与原生检查、39 项响应形状和 2 项架构检查通过，另通过独立 V39→V40 有数据升级和重复迁移 1 项。Checkstyle 0，两组 Compose 资源已清理，日志为 `.worktrees/backend-persistence-seal-relations.log`。

### 封存基础行快照

封存任务、明细、复核、观察和未观察原因在仓储只映射具名结果。Service 使用这些结果进行预检、封存和终态补证登记。冻结时保留原字段顺序、显式空值、字符串 ID 及嵌套 JSON 的转换规则。GitNexus 对仓储读取、封存和补证入口评为低风险，源码核对覆盖两个入口对已采信复核的用法。

隔离 MySQL 的封存、普通复核、迟到补证及迟到损坏 HTTP 共 64 项，响应结构 41 项、架构检查 2 项，另有独立 V39→V40 有数据升级 1 项，全部通过。五类新增断言直接比较数据库中的冻结片段与旧 JDBC 字节投影，包括预封存任务经状态和版本更新后的快照。两组 Checkstyle 0，Compose 已清理。日志为 `.worktrees/backend-persistence-seal-base.log`。

### 封存盘点报表差异口径

封存任务分页和 CSV 共用同一个查询。只统计至少一个非 `NORMAL` 主题的封存观察，按观察 ID 去重，冲突明细与原计数规则一致。与根工作树核对后独立合入了对应的查询修正和测试夹具。

定向验证通过 16 项，含隔离 MySQL 的职责与报表 HTTP 综合用例 1 项、报告响应结构 15 项。夹具同时含多差异主题的观察和仅有正常主题的观察，列表和 CSV 均保留预期的 1 条差异和 1 条冲突。HTTP 验证同时覆盖 UTC 窗口、分页、权限拒绝和导出审计。日志为 `.worktrees/backend-persistence-inventory-report-difference-r1.log`。

### 报表显式投影

逐文件核对 `com.fams.report` 中 15 个报表及工作台服务的 JDBC 调用。未发现固定列以 `Map<String,Object>` 在业务边界透传。资产移动报表的枚举和月份映射用于聚合；封存及迟到报告通过具名投影承载历史 JSON。入库时效和业务异常的派生表外层改为显式列清单，各自的分页和导出继续共用查询。

定向验证通过 16 项，含隔离 MySQL 的职责与报表 HTTP 综合用例 1 项及报表响应结构 15 项。覆盖入库时效及业务异常的筛选、列表和 CSV，Checkstyle 为 0。日志为 `.worktrees/backend-persistence-report-explicit-projections-r1.log`。

### 资产流水维修来源

独立纳入根工作树的资产流水维修来源增量。普通维修的资产事件写入 `repairId`，列表和 CSV 共用的查询用同资产维修单确认其业务来源。无效历史标识保留原资产来源，返厂事件继续按原轮次关联。

定向验证通过 16 项，含隔离 MySQL 的职责与报表 HTTP 综合用例及报表响应结构。夹具验证了普通维修来源、返厂轮次、异常历史标识、游标分页和 CSV 业务单号。Checkstyle 为 0。日志为 `.worktrees/backend-persistence-report-asset-timeline-r1.log`。

### 盘点进度、资产分布和移动趋势导出

远端已有三个具名查询端点，根工作树另外提供对应的 CSV 下载。已整合 CSV 契约、Web 入口及后端实现，导出复用已有查询所用的具名结果，并统一使用现有 CSV 响应处理。每次下载重验资管角色与 `BULK_EXPORT`，保留公式安全处理、导出行数限制及审计。

隔离 MySQL 的职责与报表 HTTP 综合用例及响应结构共 16 项通过，覆盖库管拒绝、仅查询资管拒绝下载、带导出权限的资管下载和审计落库。Web 测试 424 项、Web 类型和 lint 通过。全仓 lint 发现远端基线已有的小程序未使用变量，另行核对。日志为 `.worktrees/backend-persistence-root-report-summary-csv-r1.log` 及 `.worktrees/backend-persistence-root-report-summary-web-*.log`。

### 质量检查与持久层防回退

全仓 lint 在远端基线的小程序改址页发现未使用变量。改为复制交接行并去除展示键后，全仓 lint、小程序类型检查和 359 项小程序测试通过，提交为 `46d62464`。

新增架构检查覆盖 20 个 Mapper 和 Repository 的具名入参与返回类型。另用 MyBatis 配置实际加载 4 个 Mapper 的 27 条已迁移 XML 语句。资产标签、流水、回执、打印和保存筛选仍有 11 个既有方法返回或接受 Map，作为待收敛清单保留；封存的两处动态快照投影单列。

初次架构复验发现具名差异维度方法的事务可见性需恢复为公开。已调整为公开方法，并将旧的 Map 签名断言更新为具名签名断言。复验通过架构、持久层检查和封存响应结构共 31 项。日志为 `.worktrees/backend-persistence-guard-r1.log`。完整产品门禁继续验证。

### 资产批量引用 SQL

资产页的七种引用查询使用具名枚举与 `AssetMapper.xml` 的固定表白名单，ID 继续逐项绑定。删除 Java SQL Provider，XML 注册加入防回退检查。隔离 MySQL 的资产 HTTP、50 条资产批量引用次数和架构检查共 4 项通过。日志为 `.worktrees/backend-persistence-asset-reference-xml-r1.log`。

### 资产保存筛选和幂等回执

回执读取、保存筛选列表和锁定详情采用具名返回对象，明确 XML 列和构造器映射。保存筛选写入使用具名参数，新建返回生成主键。保留筛选条件 JSON、所有者约束、版本冲突、失效时间与回执内容。防回退检查移除这五个已迁移例外，资产边界剩余六个 Map 方法属于标签、流水和打印。

隔离 MySQL 的资产 HTTP、批量引用和持久层防回退共 4 项通过。HTTP 覆盖保存筛选创建和重放、冲突、更新、删除以及所有者隔离。Mapper XML 防回退累计覆盖 31 条已迁移语句。日志为 `.worktrees/backend-persistence-asset-saved-filter-types-r1.log`。

### 资产标签、打印和时间线

标签锁定读取、贴标时间、打印批次与条目、资产时间线使用具名结果。打印批次使用具名写入和原生成键回填，复杂读取移至 `AssetMapper.xml`，使用显式构造器映射。已移除架构检查中的 6 个资产固定字段 Map 例外。GitNexus 将标签读取标为高影响，对应 Repository 与期初取消调用；复核权限、原锁顺序和回滚路径。

Java 21 与独立 MySQL 的定向验证覆盖标签更换、贴标确认、打印批次、旧令牌响应、导入回滚及盘点扫码历史脱敏。资产 HTTP、引用查询及架构检查共 4 项通过，另执行导入和扫码链路的 4 项测试（含 2 项共享数据准备）。日志为 `.worktrees/backend-persistence-asset-tag-print-timeline-types-r1.log` 与 `.worktrees/backend-persistence-asset-tag-print-timeline-types-r3.log`。

### 维修目标库位锁定读取

`AssetRepairPort` 的库位共享锁返回具名投影，仓库状态使用标量查询。库位存在性、状态、版本和仓库状态按原顺序校验，保留可空仓库 ID、两次共享锁和已有错误码。GitNexus 对库位锁入口识别 6 个直接调用并评为 MEDIUM，审批目标为 HIGH，有 4 个直接调用方，涉及维修签收、拒收和目标变更。

定向回归共执行 118 项，99 项真实 MySQL 用例、18 项序列化结构检查通过。返厂、归还、归还转维修及实物处理全部通过。代确认 16 项中 15 项通过，原生登录 1 项因 `localMiniWechatIdentity` 与 `requisitionWechatFixture` 重复注册返回 HTTP 500，与已在纯远端基线复现的故障相同。Checkstyle 0，Compose 已清理，日志为 `.worktrees/backend-persistence-repair-location.log`。接续资产行锁、资格目录及原始来源快照的类型化与历史兼容性验证。

### 维修资产行锁、候选资产与来源快照

`AssetRepairPort` 的资格分页与资产行锁共用显式列及具名 JDBC 投影。权限、版本、状态和保管关系由具名字段参与判断。资产与库位原有连接及 `FOR UPDATE` 保持一致，普通申请、找回转维修、损坏归还及期初维修继续使用各自原先的快照序列化方式。归还、改址、代确认及现场结案共用冻结保管字段的校验，兼容缺省和显式空值。GitNexus 对资产行锁识别 14 个直接调用、4 条流程，风险为 HIGH，主要涉及维修、资产和报失。

本轮累计通过 174 项真实 MySQL 检查和 26 项响应结构与架构检查。旧快照按完整字段和可空字段两种样本逐字节比较。期初导入验证两张维修单发布、就地处理、返厂收货和撤销，以及关联报废驳回恢复、执行与撤销。首次把要求从 V74 起步的升级用例放到已迁移至 V87 的 HTTP 测试之后，升级断言失败。改用全新数据库先独立验证 V74→V77，再按产品顺序执行 D6-08 三个用例，全部通过。已登记的代确认原生登录失败从本轮定向选择中排除。Checkstyle 0，两套 Compose 资源已清理。日志为 `.worktrees/backend-persistence-repair-asset.log` 和 `.worktrees/backend-persistence-repair-asset-initial.log`。

余下固定字段集中在实物目录、入库仓库版本和归还目标的员工、组织及账号投影。归还目标显示接口仍传递固定三字段字典，改造时需核对上游目标变更接口和缺失引用标签。

### 维修实物目录、仓库与归还目标

维修实物目录以仓库和库位的既有响应投影直接接收 JDBC 结果。仓库入库校验、接收员工与组织使用具名记录，账号、库位版本和活动锁 ID 使用单列类型。普通归还与代确认共用员工和组织共享锁查询，各自保留原账号资格条件、加锁顺序、版本守卫和错误码。资产 Port 使用具名目标引用和标签。目标变更适配器继续生成现有三字段显示载荷，失效引用使用原提示。架构检查已覆盖 `AssetRepairPort` 的方法入参和返回值。

隔离 MySQL 的 163 项运行时用例及 42 项响应契约与架构检查全部通过。新增实物目录 HTTP 用例核对仓库、货位、普通房间的准确字段集及可空仓库 ID。维修归还、改址、代确认、锁冲突、返厂及关联报失检查通过。已登记的代确认原生登录失败排除于本轮运行选择。Checkstyle 0，Compose 已清理，原始日志为 `.worktrees/backend-persistence-repair-targets.log`。

### 跨域目标变更主行与幂等回执

`TargetChangeRepository` 统一列表和主行读取，使用显式列、具名分页条件、主单和回执投影，并接管原申请、决策、待办、审计和回执写入。保留先确认业务域、锁业务头、再锁提案的决策顺序，以及回执过期处理和重放签名。领用、调拨与维修共享工作流。显示标签在 Port 间使用具名字段，旧回执的可选标签字典和各域目标 JSON 继续按原格式读写。主行日期保留 UTC 转换和显式空值。架构检查覆盖目标变更 Repository 和业务 Port。

隔离 MySQL 的 57 项真实 HTTP 检查、18 项序列化和架构检查全部通过。领用与调拨的 23 项覆盖原签名、列表范围、竞争、审计回滚、同键重放和已批准代确认失效；维修归还与代确认 34 项覆盖接收目标、角色、版本、保管变更和重复提交。定向选择避开已登记的小程序原生登录冲突。Checkstyle 0，Compose 已清理，日志为 `.worktrees/backend-persistence-target-change.log`。后续优先核对资产交接与盘点 Port 的锁定投影。

### 资产交接与盘点识别、复核及封存

资产交接库存使用显式行锁列和具名库存状态，实物核身以单列读取资产编码。库存的八字段冻结 JSON 继续使用原数字 ID、键名和显式空值。盘点编号与扫码识别直接映射具名结果，扫码元数据按 JDBC 原值传递，源快照保持数据库原文。复核的快照与移动分别读取并按资产 ID 归集，保留加锁顺序、移动筛选和事件排序；复核及封存的版本和卡片阶段按具名字段或单列校验。复核返回的资产 ID 索引继续使用 `Map<Long, Context>`。GitNexus 将库存入口评为 HIGH，实物核身为 CRITICAL，识别 21 个直接调用和 3 条关联流程。

组合回归执行 311 项真实 MySQL 检查、63 项响应和架构检查，组合有 3 项失败。两项盘点原生登录失败与纯远端基线的重复身份 Bean 一致。第三项盘点异常待办计数在共享数据库中期望 1、实际 14，纯远端同一组合也复现；在独立数据库复跑通过。合计 309 项真实 MySQL 和 63 项结构与架构检查通过。领用、调拨、借用和归还交接 79 项通过。首轮编译发现两个旧测试夹具仍调用已移除的 Map 工厂，改为直接构建记录后通过编译及该组测试。Checkstyle 0，Compose 均清理。日志为 `.worktrees/backend-persistence-asset-handover-inventory-r2.log`、`.worktrees/backend-persistence-asset-handover-inventory-isolated.log`、`.worktrees/backend-persistence-inventory-task-remote-baseline.log` 和 `.worktrees/backend-persistence-inventory-shared-db-baseline.log`。

后续优先处理资产归还与调拨的锁定主行，并核对返厂资产、替换来源及报废剩余单列查询。

### 资产归还与调拨锁定读取

归还实物核验及报失找回承接共用具名资产锁定行，并保留各自的缺失资产错误。调拨锁定资产直接映射已有快照，明确查询列；库位、员工和其他主数据用具名状态行，公用接收人资格用单列账号 ID。固定版本键在校验入口提取为具名字段，既有请求及落库快照的 `referenceVersions` JSON 继续兼容。组织、库位、仓库或使用组织及员工的加锁顺序、角色条件和版本校验保留。两支资产 Port 已纳入架构检查。GitNexus 对调拨目标校验识别 7 个直接调用和 2 条关联流程，风险为 HIGH。

隔离 MySQL 的 134 项检查和 33 项响应契约及架构检查全部通过。交接与调拨 79 项、报失及找回 45 项、归还转维修 10 项，覆盖版本冲突、稳定错误码、角色、原锁转移、实物接收及回滚。定向选择排除了已登记身份冲突相关的小程序登录路径。Checkstyle 0，Compose 已清理，原始日志为 `.worktrees/backend-persistence-asset-return-transfer.log`。接续返厂资产锁定行、收货位置与换新来源。

### 返厂资产锁定、收货位置与换新来源

原机快照用显式列直接生成具名身份，卡片阶段、异常状态、版本和生命周期仍在原行锁下检查。收货库位以单列仓库 ID 区分普通房间和关联仓库，原活动状态、版本及库位排他锁、仓库共享锁顺序保持。换新溯源直接映射九个具名字段，保留原机与替换机双向查询、卡片可见性及记录排序。两个资产 Port 已纳入架构防回退。GitNexus 判定原机快照 CRITICAL，识别 9 个直接调用与 8 条关联流程。

92 项真实 MySQL 回归和 32 项快照、响应与架构检查通过，包含出入厂、原机身份、换新双向查询与隐藏草稿、报失找回和事务回滚。Checkstyle 0，Compose 已清理，日志为 `.worktrees/backend-persistence-factory-asset.log`。接续报废资产单列锁查询，以及报废审核的处置、纠正和冲正固定读取。

### 报废资产锁与审核读取

报废资产、位置和活动业务锁的单列查询使用标量读取。审核 Repository 负责纠正、冲正和找回的活动记录锁、处置状态、处置完成快照以及保管人和经办人校验。找回申请继续从原样保存的处置完成 JSON 读取核销时间。既有错误码、事务边界、加锁条件和顺序均保持。GitNexus 将待报废资产校验、独立报废恢复及临时位置校验标为 HIGH，其中待报废校验有 7 个直接调用与 3 条关联流程。

105 项真实 MySQL 回归及 25 项快照、响应与架构检查通过。覆盖独立报废取消、纠正、冲正、实体处置、遗失核销和找回，以及关联返厂报废。Checkstyle 0，Compose 已清理，日志为 `.worktrees/backend-persistence-scrap-locks.log`。接续盘点附件权限、照片读取与留存清理的固定字段。

### 盘点附件读取、照片和留存清理

上传作用域和观察证据使用具名行，照片范围与盘点使用记录使用单列 ID。参与撤销仍优先拒绝，普通盘点照片和正式维修证据分别保留各自的角色校验、事实比对与锁。留存清理的候选按作用域、任务及事件组成具名记录，保留每个作用域的事务、72 小时截止时间和任务、作用域、观察的重验顺序。相关入口已纳入持久层架构检查。

70 项真实 MySQL 和 29 项结构、架构检查通过。覆盖参与撤权、任务照片、正式维修及迟到损坏的原始证据，以及未提交附件的过期清理和重复执行。观察采集使用独立数据库，保留共享数据库下已记录的全局待办计数夹具差异。已登记的原生登录夹具失败排除于本轮选择。Checkstyle 0，两套 Compose 已清理。日志为 `.worktrees/backend-persistence-inventory-attachment.log`。后续处理维修端盘点来源和共享附件仓储。

### 维修盘点来源与共用附件读取

维修盘点来源直接调用具名维修摘要及详情，删除只供该 Port 使用的 Map 镜像。原始证据 JSON 按单列读取，保留锁定后的原始事实比较。共用附件的清单、下载校验和留存记录使用具名投影，附件登记配额和修订版本用具名统计或单列读取。授权、附件状态、字节与摘要校验、清理审计和配额事务保留。GitNexus 将附件元数据锁定与登记评为 CRITICAL，登记有 9 个直接调用及 2 条关联流程。三个新整改边界已纳入架构检查。

85 项真实 MySQL 检查及 71 项结构、契约和架构检查通过。覆盖附件额度和清理、盘点照片回收、常规及迟到盘点维修、返厂与报废。ClamAV 专项按独立开关跳过一项。首轮编译发现两处测试还引用旧 Map 工厂，已改用具名夹具并完整复跑。两套 Compose 均清理，日志为 `.worktrees/backend-persistence-shared-attachment-r2.log`。后续处理通用附件下载、上传回执和异步清理读取。

### 通用附件下载、上传回执和异步清理

下载列表、授权前的业务归属和锁定文件元数据使用具名投影。入库与代确认适配器继续输出原字段，保留可空修订信息及数据库原始日期值。普通上传和修订的回执共用显式列，继续比较来源、文件名、长度、摘要、业务版本及修订理由。草稿过期、删除重试、对象守卫与孤儿清理使用具名候选或标量，保留原授权复查、事务顺序和退避。GitNexus 将上传回执判为 HIGH，识别入库上传与修订两条流程。

复跑 94 项通过，包括 6 项真实 MySQL 检查和 88 项单测、响应与架构检查。覆盖入库和代确认附件列表、下载权限、上传修订回执、过期候选并发复查、删除重试和孤儿协调。首轮 Checkstyle 检出一项无用导入，移除后 Checkstyle 0。ClamAV 专项按独立开关跳过一项。Compose 已清理，日志为 `.worktrees/backend-persistence-attachment-read-clean-r2.log`。接续领用及入库的固定业务投影。

### 入库转派和处理人不可用声明

转派的收货主单、当前处理权、候选账号和幂等回执以具名结果读取。逐行核对入库明细、资产版本及活动锁，保留处理账号到主单、处理权、明细及资产的加锁顺序。已执行明细继续返回锁版本 `-1`，原回执及审计的 JSON 字段保持兼容。声明处理人不可用时沿用先锁主单和处理权再读回执的顺序。仓储已加入持久层架构检查。

50 项真实 MySQL 回归及 25 项响应和架构检查通过，ClamAV 专项一项按开关跳过。入库 HTTP 覆盖已执行明细、失败回滚、重复键与实际接手。单独使用干净数据库运行值班回归，覆盖入库处理人主动声明和转派待办。两个 Compose 任务均已清理。日志为 `.worktrees/backend-persistence-inbound-reassignment.log` 和 `.worktrees/backend-persistence-inbound-reassignment-duty.log`。接续入库主单、明细及批量目标。

### 入库主单和验收事务投影

入库保存、提交、撤销、审批、领办和实物验收使用具名锁定主单。提交、审批及撤销按原顺序读取明细，验收使用具名审批范围、处理权、明细与业务锁。列表主键及回执资源版本改用标量，重放查询保留账号锁优先和既有指纹。入库业务日期以 `LocalDate` 读取与写入，快照 JSON 和响应字段沿用原序列化。仓储已纳入持久层架构检查。详情装配和建单目标投影另有固定字段，继续按实际调用收敛。

49 项真实 MySQL 和 25 项响应及架构检查通过。入库 HTTP 用例覆盖草稿、取消、审批、领办、分批验收、回滚和重放。47 项返厂回归覆盖换新草稿至验收的复用路径；盘点照片上传的跨域用例也通过。Checkstyle 0，Compose 已清理，日志为 `.worktrees/backend-persistence-inbound-transitions.log`。接续入库建单目标、详情装配及附件权限查询。

### 入库建单目标与附件权限

草稿资产与仓库、库位、换新来源和参数版本使用具名结果。批量建单在 HTTP 边界解析原 JSON，再使用具名目标和明细。保留草稿条件、目标版本、收货字段、换新来源及原幂等签名。无所属仓库的库位复用仓库库位不匹配的业务错误。附件可读、可写主单和处理权使用具名结果或标量，保留原权限、错误码及锁定顺序。GitNexus 将附件写权限标为 HIGH，识别 4 个直接调用和 2 条关联流程。

50 项真实 MySQL、29 项单测、响应与架构检查通过，另在独立数据库复跑更新后的入库 HTTP 用例，确认无所属仓库的有效库位返回 409 和既有错误码。ClamAV 专项一项按开关跳过。两套 Compose 已清理，日志为 `.worktrees/backend-persistence-inbound-targets.log` 和 `.worktrees/backend-persistence-inbound-targets-location.log`。接续入库详情装配和跨域来源。

### 入库详情单据头与返厂换新来源

入库详情权限判断和回执组装共用具名单据头，返厂换新来源复用具名来源投影，SQL 显式列出所需字段。保留两次单据头的读取时机、草稿可见范围、回执日期与期限的 UTC 序列化、字符串 ID 和可选字段。GitNexus 将详情入口和回执组装标为 HIGH，分别识别 3 个和 9 个直接调用点。

48 项真实 MySQL HTTP 和 25 项响应、架构检查全部通过。Checkstyle 0，Compose 已清理，日志为 `.worktrees/backend-persistence-inbound-detail.log`。接续详情明细、审批、处理权和跨域 Port 的固定字段。

### 入库详情明细、审批和验收

入库详情明细、最后一次业务锁、实物验收、审批决定、审批范围及最新处理权均通过仓储返回具名投影。实物验收回执的资产状态使用具名投影，仓库和库位版本使用标量。保留按明细 ID 和审批范围明细 ID 排序、读取已释放的最后一把业务锁及已归档处理权，沿用回执字段、时间和快照格式。现有持久层架构检查覆盖仓储方法签名。

48 项真实 MySQL HTTP 和 25 项回执结构与架构检查通过，覆盖入库审批、领办、验收、回放及返厂换新。Checkstyle 0。日志为 `.worktrees/backend-persistence-inbound-detail-items.log`。接续盘点和返厂换新 Port 的固定字段。

### 盘点与返厂换新的入库接口

盘点候选由仓储返回具名投影，仍先共享锁查找已提交单据，再重新校验账号并锁定单据和资产明细，沿用验收事实判断。返厂换新使用具名建单输入和回执，由仓储返回候选 ID，沿用已完成、处理中、主键倒序的候选排序。跳过不可见单据时继续由外层事务管理，保留换新建单的原输入序列化、幂等键和回执字段。入库期限读取冻结参数版本的 JSON 标量。

50 项真实 MySQL HTTP 和 30 项回执、接口与架构检查通过。覆盖不可见草稿、原生盘点单据查找、真实验收后闭环、驳回或取消后保留历史，以及返厂换新。首轮测试编译发现一个旧 Map 工厂引用，更新测试后两组均通过，Checkstyle 0，Compose 已清理。日志为 `.worktrees/backend-persistence-inbound-ports-r2.log`。接续期初导入的固定字段读取。

### 期初导入发布和撤回的锁定读取

发布读取显式列出的批次、工作簿、审批和窗口字段，使用具名对象检查任务归属、审批、窗口有效期及预检行数。撤回申请、审批、排队和执行共用具名的批次及撤回记录，按资产主键锁定发布资产后复查版本、卡片状态和下游活动。角色校验复用带行锁的单列查询。沿用事务顺序、批次源摘要、历史回执和审计载荷，仓储方法签名已纳入持久层架构检查。

3 项真实 MySQL 检查和 19 项响应与架构检查通过。HTTP 覆盖角色撤销后阻止发布、期初承接、驳回恢复及整批撤回。Checkstyle 0，Compose 已清理，日志为 `.worktrees/backend-persistence-import-execution.log`。另以独立 MySQL 执行 `--restart-linked-import`，原 JVM 强制退出后，5 条发布记录、任务代次和关联快照均保持一致，日志为 `.worktrees/backend-persistence-import-execution-restart.log`。接续预览、初始化窗口和导入审核读取。

### 期初导入预览、初始化窗口和审核

上传重放、批次票据、工作簿预览及报告来源使用具名结果或单列读取。审核申请和决定使用具名批次、窗口与审核状态，保留批次归属、预览版本、抽样确认及计数校验。继续按原顺序锁定账号、批次、窗口与审核记录。CSV 保留原工作簿列顺序和现有结果集处理方式。工作簿列映射及原始行 JSON 继续支持动态列，具名仓储已加入持久层架构检查。

3 项真实 MySQL 检查和 19 项响应与架构检查通过。HTTP 覆盖上传版本、错误报告、其他角色拒绝访问、开关窗口、审核及发布结果。容量复验完成 10,000 行预览与落库，验证 20,000 行上限和 100,000 条资产的索引读取。Checkstyle 0。运行时和容量日志为 `.worktrees/backend-persistence-import-intake.log` 与 `.worktrees/backend-persistence-import-intake-capacity.log`。首轮并行 Maven 执行时架构扫描未能读全构建产物，等容量测试结束后串行复跑，19 项响应与架构检查全部通过，日志为 `.worktrees/backend-persistence-import-intake-architecture.log`。接续提醒、值班和消息服务的固定字段。

### 值班配置和消息中心读取

值班配置的当前联系人、锁定版本及历史幂等回执使用具名投影。保留成员有效性、替换顺序和已保存的回执。消息中心显式读取分页结果列与业务父级关联，继续复用列表、总数和未读数的可见范围。标记已读仍锁定可访问的消息，只写入个人已读记录。保留分页顺序、字符串 ID、空字段和 UTC 时间。两个仓储均纳入持久层架构检查。

2 项真实 MySQL HTTP 与 17 项响应和架构检查通过。覆盖值班权限、版本冲突、幂等重放、消息列表范围和个人已读。Checkstyle 0，日志为 `.worktrees/backend-persistence-duty-messages.log`。接续日常提醒、值班升级和处理人改派的扫描投影。

### 日常提醒、值班升级和改派扫描

日常提醒的入库、领用签收、调拨签收、盘点、返厂、借用、报失和报废来源使用具名行。扫描继续按业务主键每批 200 条，保留日期、冻结时区、历史快照及收件规则。值班升级使用具名通知和主备联系人。改派扫描使用具名首执记录及到期标识，通过原有 JSON 属性绑定数据库查询，首执 SQL 与基线逐字节一致。仓储已纳入持久层架构检查。

6 项真实 MySQL 及 17 项响应与架构检查通过。覆盖重复扫描去重、冻结时区、值班主备、未读升级、调拨显式改派及维修实际接收后关闭首执待办。首轮调拨测试的反射构造引用旧签名，更新调拨与维修测试夹具后两项均通过。Checkstyle 0，两套 Compose 已清理。日志为 `.worktrees/backend-persistence-reminder-scan.log` 和 `.worktrees/backend-persistence-reminder-scan-reassignment.log`。接续持久任务和领用改派的固定字段。

### 持久任务租约和领用改派

持久任务提交、领取和租约校验显式读取所需列，并返回具名记录。保留领取顺序、跳过并发锁、执行代次、持有者、有效期和退避规则。领用改派的申请、处理权、候选账号、明细和历史回执使用具名投影，继续按原序锁定账号、主单、处理权、需求、分配和资产。历史审计保留原字段名与数值类型，已完成项继续使用锁版本 `-1`。两个仓储均纳入持久层架构检查。

8 项真实 MySQL 与 17 项单测、响应及架构检查通过。覆盖租约过期、旧代次拒绝、通知重试、改派竞争、审计失败回滚及代确认原处理人权限失效。代确认用例首轮按开关跳过，启用开关后已通过。独立强制重启验证以代次 2 接管期初发布，发布 1 条且无重复。日志为 `.worktrees/backend-persistence-job-requisition.log`、`.worktrees/backend-persistence-job-requisition-ownership.log` 和 `.worktrees/backend-persistence-job-requisition-restart.log`。接续领用交接与代确认的固定字段。

### 代确认单据、证据与交接授权

代确认列表、详情、执行及回执使用显式列和具名记录。附件授权按原序读取确认单归属、锁定业务单据，再复读确认单。签名证据的有效修订、扫描状态、摘要及长度通过仓储投影参与核对，冻结证据仍按原字段顺序、字符串数值及数据库时间值序列化。领用交接授权改用单列查询，保留最新处理权和当前活动处理权的原有判断。两个边界已加入持久层架构检查。

15 项真实 MySQL HTTP 和 27 项响应与架构检查通过。覆盖领用、调拨和维修代确认，验证证据漂移拒绝、历史回执、实际接收竞争、旧处理人权限失效以及事务回滚。Checkstyle 0，Compose 已清理，日志为 `.worktrees/backend-persistence-proxy-confirmation.log`。本批执行 PC HTTP 定向用例。接续普通领用交接主行、实物明细和回执。

### 普通领用交接主单、实物明细与回执

领用交接的主单、分配、需求、业务锁、处理权、接收凭证及幂等回执使用具名仓储投影。待接收分页共用可见范围与计数条件，原 JDBC 时间表示在响应映射处保留。已批准目标通过具名需求对象覆盖，历史快照仍使用原 JSON，保留参考对象校验顺序。保留原接收授权、凭证消费、数量结算、回收和跨域代确认锁定顺序。仓储已纳入持久层架构检查。

18 项真实 MySQL HTTP 和 33 项响应与架构检查全部通过。覆盖凭证过期、交接回滚、收货与回收竞争、借用到期、历史目标覆盖、已批准目标变更和代确认。Checkstyle 0，Compose 已清理。日志为 `.worktrees/backend-persistence-requisition-handover.log`。接续领用申请、审批和分配的固定字段。

### 领用申请主单、审批与资产分配

锁定主单、待审批变更、处理权、续单指针、分配的前序记录、资产和锁校验改用具名对象或标量。资产继续按 ID 升序锁定，批准范围和幂等指纹仍按原条件核对。分配快照保留原字段顺序、字符串 ID 和显式空值。仓储已加入持久层架构检查。

12 项真实 MySQL HTTP 和 24 项响应与架构检查通过。覆盖审批与认领并发、替换分配、续单、已批变更、过期幂等键以及交接回执。首轮编译发现续单调用仍读取旧 Map，改为具名主单和标量续单指针后复跑通过。Checkstyle 0。日志为 `.worktrees/backend-persistence-requisition-workflow-r2.log`。接续领用需求行、参考数据与详情固定字段。

### 领用需求行、参考版本和批准快照

申请、审批、分配、无法满足、补单和详情共用具名需求行。保存需求时通过具名对象传入锁定后的参考数据，当前参数版本使用具名结果。需求数量、已履行数量、员工与部门保管人的区别、补单参考版本检查继续使用原规则。审批及无法满足的冻结需求保留字段顺序、字符串 ID 和显式空值，已在响应测试中加入逐字节对照。

12 项真实 MySQL HTTP 和 31 项响应与架构检查通过。覆盖参考停用、补单重新绑定版本、已完成数量保护、并发分配及实物交接。Checkstyle 0，Compose 已清理，日志为 `.worktrees/backend-persistence-requisition-demand.log`。接续领用详情其余关联投影。

### 领用列表、库存和详情关联投影

领用列表及库存分页、审批、处理权、分配、无法满足记录、交接、变更和续单历史使用显式列与具名投影。列表与计数沿用相同的可见范围和状态筛选。响应层保留字符串 ID、显式空值，以及历史 JSON 和 UTC 时间表示。读取仓储加入架构检查。

12 项真实 MySQL HTTP 和 31 项响应与架构检查通过，Checkstyle 0。覆盖可见范围、并发认领、分配回滚、补单、交接及历史详情结构。首轮编译发现库存测试仍直接传入旧 Map，调整为使用具名投影并复跑。日志为 `.worktrees/backend-persistence-requisition-detail.log`。接续领用剩余的可见性、审批存在校验和补单原因读取。

### 领用可见范围、审批校验和补单原因

列表、计数和详情权限共用仓储侧可见范围，继续使用已重新验证的身份，保留原角色优先级和绑定条件。活动处理权和待审批变更使用单列查询。补单原因使用具名投影，持久化快照保留原四个字段、显式空值、记录次序和 UTC 时间。

定向回归 43 项通过，其中 12 项为真实 MySQL HTTP，覆盖列表范围、审批冲突、补单已落库快照及交接。Checkstyle 0。扩展套件共 138 项，111 项通过、18 项跳过、9 项失败。修改前的干净候选 `bb3054e8` 逐项复现相同 9 项，均在小程序登录遇到相同的 Bean 冲突，见 [V87 交接](V87-runtime-red-handoff.md)。三次运行均完成 Compose 清理，日志为 `.worktrees/backend-persistence-requisition-visibility.log`，以及同名前缀的 `-targeted.log` 和 `-baseline.log`。

### 业务结果通知、已读和异议回执

领用、调拨与维修代确认的通知列表、管理员复核队列、收件人校验及异议回执集中到域内仓储。列表显式声明响应列，复核列表、计数共用条件。异议处理保留收件人行锁、过期清理、幂等回执锁和写入顺序。响应继续使用字符串 ID、原 JDBC 时间文本和历史内容 JSON。

定向 21 项通过，包括 5 项真实 MySQL HTTP 和 16 项响应与架构检查。覆盖大整数 ID、通知与复核的原 JDBC 时间文本、已读、越权、异议幂等和审计写入失败回滚。Checkstyle 0，日志为 `.worktrees/backend-persistence-business-result-notice-targeted.log`。

扩大回归 35 项中 34 项通过。维修原生用例因两个 `MiniWechatIdentityPort` Bean 在登录阶段返回 HTTP 500，改前干净候选 `d8c190d9` 同法复现。继续按 [V87 交接](V87-runtime-red-handoff.md)跟踪。日志为 `.worktrees/backend-persistence-business-result-notice.log`，基线对照日志为同一前缀的 `-baseline.log`。

### 认证重验、盘点执行人及同步身份

领用及共用业务身份重验的员工和组织字段映射为具名记录。操作日志权限重验和盘点执行人资格改用单列锁查询。执行人目录直接映射原有响应类型，同步身份读取账号、员工、组织、角色和当前设备绑定后生成具名状态，继续按账号 ID 索引。原事务隔离、账号和人员锁顺序及权限谓词保持一致。

GitNexus 将共用身份重验入口标为 CRITICAL，识别 196 个直接调用、46 条关联流程及 15 个模块。改动范围为锁定查询的结果映射，验证覆盖领用、维修、盘点发布、盘点同步和系统操作日志。

定向回归 54 项通过，其中 38 项真实 MySQL HTTP，包含执行人字符串 ID、当前绑定及撤权后的拒绝、领用抢占和维修写入回滚。Checkstyle 0，日志为 `.worktrees/backend-persistence-auth-executor.log`。本批选择 PC 与持久化用例，先前登记的小程序登录失败仍按 V87 原交接跟踪，强制重启另验。

暂存区影响分析纳入相关授权入口后标记 92 条执行流程。补跑 12 项真实 MySQL HTTP，覆盖当前审计授权、报废纠正与冲正、报失找回转维修/归还/调拨、调拨签收与改派回滚，全部通过。日志为 `.worktrees/backend-persistence-auth-executor-cross-domain.log`。

### 领用主数据参考与提醒锁定读取

领用的锁定参考与目录直接映射具名结果。员工组织 ID 和非员工组织字段的省略规则保持一致，目录及分页保持原筛选，持久化参考保留原字段名和数值类型。提醒业务对象锁、当前超期阶段校验及微信订阅归属查询使用单列 ID，保留原 SQL 条件、参数绑定和锁顺序。

GitNexus 将旧主数据快照转换标为 HIGH，共 6 个直接调用。对生产 Java 源的复扫已区分包括 `byte[].class` 在内的单列重载，`queryForMap` 及无显式结果类型的 `queryForList` 为 0。同轮核对 8 个 Mapper XML 共 49 条语句。157 个 SQL 注解未匹配联表、分组、子查询、窗口函数或动态脚本，生产源码也未发现 SQL Provider 注解。后续接续报失转维修的固定字段回执、调拨参考版本及持久层防回退规则。

定向 33 项通过，包括 17 项真实 MySQL HTTP 和 16 项响应与架构检查。覆盖主数据可见范围、参考停用、续单重绑、已批准目标、提醒对象和阶段变化、提醒跟进权限以及回滚。日志为 `.worktrees/backend-persistence-masterdata-reminder.log`。

微信订阅 V87 在独立 MySQL 中通过 1 项 HTTP 复验，覆盖归属拒绝、幂等、一次性额度及站内信回退。复验仅临时移出编译后的手动联调启动类和其 Bean 配置，结束后恢复产物，源码维持原配置。直接调用 Surefire 的首轮未初始化 Mockito 代理，补齐 Maven `initialize` 后重跑成功。成功日志为 `.worktrees/backend-persistence-masterdata-reminder-v87-isolated.log`。原装配故障及完整产品门禁仍按 [V87 交接](V87-runtime-red-handoff.md)跟踪。

### 报失转维修回执与 JDBC 防回退

查找中和已结案找回转维修共用原维修提交及重放逻辑。维修服务以既有具名摘要返回结果，跨域端口提取字符串维修 ID。查询与事务、损坏资产锁接续、原始幂等指纹及已落库回执结构保持一致。

架构规则检查生产 Java 字节码中的 Spring JDBC 方法调用。直接和命名参数 JDBC 的通用行字典重载会被拒绝，具名 RowMapper 及显式单列类型仍可使用。规则用例验证拒绝两类通用重载，同时允许包括 `byte[].class` 在内的单列参数及具名行映射。

定向 27 项全部通过，其中 7 项真实 MySQL HTTP 和 20 项响应与架构检查，覆盖原键重放、同锁接续、双目的地竞争、晚审计回滚及结案后重新授权。首轮快照测试样本漏填旧回执中的资产版本及处理权版本，补齐后复跑。Checkstyle 0，Compose 已清理。通过日志 `.worktrees/backend-persistence-loss-repair-receipt-r2.log`。

### 调拨目标参考版本

调拨、找回转调拨及盘点转调拨共用具名参考版本。资产校验通过具名字段读取归属组织、库位、仓库、使用组织和员工版本，沿用原加锁顺序。Jackson 边界兼容原 JSON 对象，包括历史额外键、缺省字段及原幂等序列化。调拨目标变更继续校验提交的所有版本。

定向 52 项全部通过。其中 16 项为真实 MySQL HTTP，覆盖调拨审批、实物接收、版本漂移、原键重放、并发、晚期回滚、报失找回转调拨和盘点联动。其余 36 项覆盖历史目标 JSON 和架构规则。额外参考键的序列化字节与旧版本字典一致。Checkstyle 0，Compose 已清理。日志为 `.worktrees/backend-persistence-transfer-reference-versions.log`。

### 报失来源快照

归还报失、内部维修报失、返厂报失和期初导入使用具名来源。保留报失来源对象的扁平资产字段、字符串标识、原日期格式及可选来源键。内部维修原始处置文档继续以 JSON 节点嵌入。返厂期初场景保留 `factorySource` 和 `initialSource` 并存，期初确认快照复用同一具名来源。历史快照读取、原键重放和交接锁规则沿用原路径。

期初确认、复查日程及撤回审计使用具名载荷。首轮编译发现复查日程仍按旧 Map 复制来源，改为扁平具名记录。扩大回归 37 项中 36 项通过，期初 HTTP 因缺少账号与目录夹具未进入业务。依产品门禁顺序在同一独立 MySQL 内依次复跑持久任务、期初批次和期初 HTTP，3 项全部通过，验证期初确认、遗失核销、返厂派发事实和撤回。合计 39 项通过，含 10 项 MySQL 和 29 项响应与架构检查。Checkstyle 0。日志为 `.worktrees/backend-persistence-loss-source-r2.log` 和 `.worktrees/backend-persistence-loss-source-initial.log`。

### 入库草稿创建与更新

HTTP 边界保留原请求的序列化字节供幂等指纹使用。入库 Service 通过具名草稿、明细行和参考版本读取业务字段。保留显式空值、目标缺省回退、字符串及数值 ID、先重放再校验的顺序、资产和目标锁顺序。返厂换新继续使用相同创建逻辑，并沿用旧指纹的字段及数值表示。

定向 31 项通过，其中 4 项为真实 MySQL HTTP，包含普通入库草稿校验、审批并发、唯一签收，以及返厂换新来源保留、回滚和重试。响应及架构另外 27 项通过，明确验证额外字段保留在旧序列化指纹中、超大字符串 ID、显式空值及默认目标。Checkstyle 0。日志为 `.worktrees/backend-persistence-inbound-draft.log`。后续处理取消、审批、验收载荷。

### 入库取消、审批与验收请求

取消、审批和验收各使用具名输入。HTTP 请求沿用原指纹序列化，用到字段时再校验，以维持原键重放、非法状态与版本冲突的优先顺序。审批只校验生效的原因或备注，验收保留资产、业务锁和实物码校验。入库 Service 签名纳入持久层类型门禁。

定向 32 项通过。4 项真实 MySQL HTTP 覆盖取消、审批、并发验收和返厂换新上下游。28 项契约形状与架构检查通过，包含原指纹字节、审批非生效字段、验收版本解析及缺省备注。Checkstyle 0，日志为 `.worktrees/backend-persistence-inbound-commands.log`。

### 终态盘点补证快照

终态补证的任务身份只通过具名对象传递，移除测试专用的行字典转换。补证快照使用具名记录，显式固定字段顺序、显式空值及可选的封存、复核段，以保持参与 SHA-256 的序列化字节。动态观察事实、冻结项保存原有 JSON 内容。架构检查纳入补证端口和任务身份的公开类型。

定向 46 项全部通过，其中 10 项真实 MySQL HTTP，覆盖封存前后补证、原键重放、过期排除、终态取消与终止、损坏维修独立结算以及晚审计回滚。36 项响应和架构检查通过，冻结快照序列化逐字节对照有封存项和无封存项两种分支。Checkstyle 0，日志为 `.worktrees/backend-persistence-late-evidence-packet.log`。

### 资产列表与 CSV 筛选输入

HTTP 参数转换为按原顺序排列的具名筛选项，资产列表与导出共用原有 `AssetSearchQuery`、可见范围和 SQL 条件。导出在事务内先重验权限，再校验筛选，保留原分页忽略规则、筛选审计字段及 CSV 行列输出。导出 Service 签名加入防回退检查。

12 项全部通过。真实 MySQL HTTP 集成用例覆盖列表筛选、草稿可见范围、CSV 字段与转义，并确认无权限时未知筛选仍返回 403、有权限时返回 400。批量引用次数及 10 项架构检查通过，Checkstyle 0。日志为 `.worktrees/backend-persistence-asset-search-request.log`。

## 根工作树独有变更

根工作树独有提交 `42ae4708` 只修改 `AGENTS.md` 中的 AOCI 接入段，与远端 `AGENTS.md` 有路径重叠。已核对远端变更仅刷新 GitNexus 元数据，远端仍保留与本地删除前逐字节相同的 AOCI 规则区块，远端树无 `.aoci` 目录。已将该本地提交的 119 行删除补丁独立合入整改分支，逐字节确认远端 GitNexus 区块保留。

根工作树共有 33 个已跟踪文件的未提交改动和 13 个未跟踪文件。下表记录 46 个路径的语义核对与去向，需接续的验证也列在相应路径。对 33 个已跟踪文件以 `6a273bf` 为共同祖先做只读三方比较，12 个有文本冲突，8 个可作文本合并，12 个在远端区间内未改，1 个（`apps/web/src/router.test.ts`）的文本变化已由远端覆盖。文本合并结果仅用于定位，功能是否重复仍需使用各自的接口、持久化和用例证据。

远端已有 `V86__create_notification_channel_config.sql` 和 `V87__create_wechat_subscription_grants.sql`。本地未跟踪的 `V86__create_notification_channel_settings.sql` 与远端 V86 的版本号冲突。操作日志及微信订阅在远端也有独立入口。整合时逐项比较业务契约和存储差异，以远端已入库迁移为基础处理确有欠缺的增量。

封存差异证据口径已从根工作树单独核对。根工作树改动的 `SealedInventoryReportService` 中，列表和 CSV 应与执行人报表使用相同的差异定义，只统计拥有非 `NORMAL` 主题的封存观察，每条观察最多计一次。远端执行人查询已有该规则，任务明细查询仍按主题数组非空计数。将根工作树这一修正及对应 HTTP 夹具独立合入，`DutyHttpRuntimeCase` 同路径的其他本地改动继续逐项核对。

资产流水已核对 `AssetRepairPort` 的实际事件类型和 `repairId`，根工作树的普通维修关联已独立纳入。仅整合了 `DutyHttpRuntimeCase` 对应的资产流水夹具和断言，其余本地变更继续复核。

盘点进度、资产分布和移动趋势的三个 CSV 路径在远端缺失。已纳入根工作树的两个后端类及三个报表面板的下载入口。契约和职责 HTTP 综合用例只纳入对应三个端点及授权、审计断言，其余同文件改动继续核对。

入库时效、借用逾期与迟到证据三个报表面板的其余本地差异已独立纳入。现役路由已提供入库单和借用单详情，报表按原单 ID 直接下钻；两种补盘状态根据已有后端字段分别提示。三项组件回归、全部 427 项 Web 测试、Web 类型和全仓 lint 通过。

### P25 操作日志本地差异核对

现役计划在 `0518820` 对应记录中注明用户裁定「管理员天然+审计需授权」。当前 `/operation-logs` 支持业务与安全日志合并、条件筛选、分页和脱敏。旧工作树使用另一路径，只查安全事件，并要求管理员、审计权限和字段授权同时具备。根工作树仍保存旧实现，整改分支采用现役契约。

| 本地路径或改动 | 核对结果 |
|---|---|
| `SystemOperationLogController.java` 和 `SystemOperationLogService.java` | 由远端 `OperationLogController`、`OperationLogService` 及 `OperationLogAccess` 承接 |
| `SystemOperationLogView.vue` 和 `SystemOperationLogView.test.ts` | 由远端 `OperationLogView` 与同名测试承接，覆盖查询、筛选和分页 |
| `AppChrome.vue`、`router.ts` 及 OpenAPI 的旧日志片段 | 现役路径和授权保持与远端契约一致，同文件的其他本地差异继续核对 |
| `AuthHttpTest.java` 的日志用例 | 现役 `SystemSettingsHttpRuntimeCase` 有授权、撤销、停用、分页和脱敏断言；同文件的通道用例另核对 |

当前证据为直接比对现役代码、契约、用例及计划中的真实 Chrome 验证记录。通知通道的远端 V86 配置表和页面已经替代本地同号迁移，已补齐短信投递循环的暂停语义。领取前重新读取现役 V86 配置，停用后停止领取下一项，已领取任务按原规则处理。回归用例在修改前复现多领取一次，修改后通知和持久层架构共 3 项通过。隔离 MySQL 上的职责投递链路及操作日志与配置版本链均通过，任务数据库已清理。日志为 `.worktrees/backend-persistence-notification-pause-green.log` 和 `.worktrees/backend-persistence-p25-pause-runtime.log`。

补齐旧接口已有的 `Cache-Control: no-store` 行为到现役路径。Service 使用具名查询，SQL 指定投影列并让列表与计数共用过滤条件，最大合法页号的偏移以长整数计算。隔离 MySQL 的 P25 和职责/报表 HTTP 各 1 项，以及 2 项架构检查通过，覆盖匿名拒绝、动态撤权、脱敏、页大小上限、极大页号与导出，Checkstyle 0。证据见 `.worktrees/backend-persistence-root-operation-log.log`。

### P25 通知通道 V86 升级验证

根工作树的升级用例依赖旧版同号迁移及默认启用记录。已按远端生效的 V86 状态表和版本表移植验证意图，保持迁移脚本历史。用例从有审计数据的 V85 升级，核对旧审计行、版本 0 的初始空配置、版本链写入及重复迁移后的已配置状态。产品门禁在 V83 夹具之后执行本项，并要求其 Surefire 报告存在且通过。

按现役顺序在同一隔离 Compose 环境复验 V78、V83、V86、值班投递和操作日志/通道配置 HTTP，5 项通过，Checkstyle 0。Compose 资源已清理，日志为 `.worktrees/backend-persistence-p25-v86-upgrade-r1.log`。

### 消息中心和小程序订阅入口

根工作树消息中心的借用与借用延期消息原先带查询参数打开列表。现役应用已有 `loan-detail`，已纳入本地直达借用单的改动，延期使用父借用单号。路由和消息组件共 8 项定向验证通过。现役 V87 小程序在签收详情按签收分配 ID 发起订阅，接受后调用 `/api/v1/mini/subscription-grants` 登记服务端凭据。根工作树旧版签收后弹出的独立入口只保存客户端接受状态。小程序订阅沿用远端服务端凭据流程；其运行时状态仍依据 V87 交接单。

### 浏览器联调脚本的运行时选择

已把根工作树的环境继承行为纳入 `run-arch-ui-stack.py`。默认从调用环境选用 Java 和 Node，保留远端已有的 `FAMS_ARCH_JAVA_HOME` 与 `FAMS_ARCH_NODE_BIN` 显式覆盖。验证了仅 PATH、传入标准 JAVA_HOME、两个显式覆盖共三组子进程环境，以及本机 Java 21 和 Node 24 下 Vite 的解析。已有 JVM 占用脚本固定的 8080 端口，完整联调栈启动本批未复验。

同组的 ARCH-03、ARCH-16 和 ARCH-21 复现命令采用调用环境提供的 JDK 21、Node 24。远端 `20015988` 已将绝对个人目录改为用户目录路径，本地增量进一步去除对特定 Java 安装目录和 Node 版本管理器的依赖。以 Java 21 验证 Maven 启动，以 Node 24 验证 Vite 解析、Web 类型检查及 HTTP 客户端两份用例共 16 项。历史浏览器报告的数据和结论保留。

### 阶段覆盖表与历史交接

D6-26 覆盖表已纳入本地 P24/P25 补充，并按实际路由统一到 `/asset-initialization`、`/notification-channels`、`/operation-logs` 等入口。P24 停用及正式退库的记录来自根工作树 2026-11-19 历史计划，需要在最终候选上复验。P25 沿用远端 `0518820` 的浏览器证据及本轮 V86/HTTP 验证。历史交接页指向现役计划，D6-26A 状态仍按主台账。

README 已接入第六阶段检查点入口。D6-24 任务卡将本地的跨 JVM 恢复摘要指向现有受控发送器证据，并由现役 V87 订阅契约和故障交接承接旧 M09 说明。核对了目标文档和章节入口；历史用例记录继续按对应候选使用。

### 11 月 19 日报表历史证据

根工作树 `output/stage6-1119-p25-d624-d625/` 仍保存产品接口造数后的 Chrome、CSV 和持久化记录。核对了 `browser-product-inbound.json`、`browser-product-inbound-reassignment.json`、`browser-product-repair.json`、`browser-product-loss.json`、`loan-after-return.json`、`sealed-inventory-web.json` 和 `browser-product-scrap-overdue.json` 的文件入口。它们随原工作树哈希记录保留，用于定位入库、维修、报失、借用退出、封存与处置实样本。第六阶段最终候选仍需覆盖规定的专题样本、页间游标、CSV 勾稽、抽样和独立复核。当前双 HTTP 复验可证明数据库与契约路径，浏览器和固定候选证据分别登记。

### 已被远端修改的路径（21）

| 根工作树路径 | 语义核对与去向 |
|---|---|
| `DESIGN-HANDOFF.md` | 本次更新现役整改入口，远端各阶段和旧章节锚点保留。 |
| `apps/miniprogram/native/pages/receipts/index.wxml` | 现役 V87 由 `1d3a41a9` 承接，使用可见性查询及服务端单次额度。 接收详情展示主动订阅入口及站内降级提示。 |
| `apps/miniprogram/src/receipt-pages.ts` | 现役 V87 由 `1d3a41a9` 承接，使用可见性查询及服务端单次额度。 按签收分配 ID 登记额度，旧版完成后仅本地接受的入口保留在根工作树。 |
| `apps/miniprogram/test/receipt-pages.test.mjs` | 现役 V87 由 `1d3a41a9` 承接，使用可见性查询及服务端单次额度。 现役签收页面测试沿用模板获取与额度登记流程。V87 运行时失败继续登记。 |
| `apps/web/src/components/AppChrome.vue` | 现役 P25 路由及授权由 `0518820e` 承接。日志保留系统管理员与已授权审计员两个入口。 |
| `apps/web/src/features/reminder/views/MessageCenterView.vue` | 已由 `6f76f6a8` 纳入，借用及延期跳转到原单详情。 |
| `apps/web/src/router.test.ts` | 现役用例断言 48 条懒加载路由并解析全部工厂。 |
| `apps/web/src/router.ts` | 现役 P25 路由及授权由 `0518820e` 承接。日志保留系统管理员与已授权审计员两个入口。 |
| `backend/src/main/java/com/fams/reminder/NotificationDeliveryWorker.java` | 已由 `6f19a16a` 纳入领取下一项前重读 SMS 配置。 |
| `backend/src/main/java/com/fams/report/AssetTimelineReportService.java` | 已由 `19661971` 纳入同资产维修来源，历史无效引用保留资产来源。 |
| `backend/src/main/java/com/fams/report/SealedInventoryReportService.java` | 已由 `7e5f866e` 纳入只统计带非 NORMAL 主题的观察。 |
| `backend/src/test/java/com/fams/reminder/DutyHttpRuntimeCase.java` | 封存计数、流水来源、三个 CSV 及 SMS 暂停和恢复夹具均已复验。当前报告仍与 11 月 19 日 Chrome 证据按候选分别登记。 |
| `contracts/fams-core-v1.yaml` | 本地新增的三个 CSV 已纳入。日志、通道及订阅沿用现役操作及版本模型，日志缓存约束随 `f2452350` 纳入。 |
| `docs/development/ARCH-03-shared-http-base.md` | 已由 `bc3e4534` 纳入调用方 Java 与 Node 环境入口，保留原历史结果。 |
| `docs/development/ARCH-16-loss-linked-scrap-zero-frontend-delta.md` | 已由 `bc3e4534` 纳入调用方 Java 与 Node 环境入口，保留原历史结果。 |
| `docs/development/ARCH-21-masterdata-account-message-closeout.md` | 已由 `bc3e4534` 纳入调用方 Java 与 Node 环境入口，保留原历史结果。 |
| `docs/development/D6-24-task-card.md` | 已由 `fad414c7` 纳入恢复证据入口。旧 M09 工作树记录由现役 V87 交接承接。 |
| `docs/development/D6-26-coverage.md` | 已由 `c073899b` 纳入 P24/P25 路由及覆盖，历史样本仍需在最终候选执行。 |
| `docs/superpowers/plans/2026-09-12-fams-stage6-development-plan.md` | 现役状态和远端证据优先，本次接入根工作树的 D6-25 历史证据和待复验项。 |
| `scripts/run-arch-ui-stack.py` | 已由 `2d51f91d` 纳入环境继承，保留显式覆盖。 |
| `scripts/verify-d6-03a.py` | 现役 V86 升级用例已由 `70c63b09` 接入原门禁顺序。 |

### 远端提交区间未改动的本地路径（25）

| 根工作树路径 | 语义核对与去向 |
|---|---|
| `README.md` | 已由 `fad414c7` 纳入第六阶段检查点入口。 |
| `apps/miniprogram/src/pages/receipts/index.ts` | 现役 V87 由 `1d3a41a9` 承接，使用可见性查询及服务端单次额度。 平台订阅能力由应用根服务接入。 |
| `apps/miniprogram/src/wechat-subscription.ts` | 现役 V87 由 `1d3a41a9` 承接，使用可见性查询及服务端单次额度。 现役实现集中在 subscription.ts。 |
| `apps/web/src/features/auth/views/SystemOperationLogView.test.ts` | 现役 P25 合并日志与字段授权由 `0518820e` 承接，采用 /operation-logs。 现役 OperationLogView 测试覆盖筛选和分页。 |
| `apps/web/src/features/auth/views/SystemOperationLogView.vue` | 现役 P25 合并日志与字段授权由 `0518820e` 承接，采用 /operation-logs。 |
| `apps/web/src/features/reminder/views/MessageCenterView.test.ts` | 已由 `6f76f6a8` 纳入，借用及延期跳转到原单详情。 保留借用及以借用为父单的延期断言。 |
| `apps/web/src/features/reminder/views/NotificationChannelsView.vue` | 现役 V86 版本链由 `0518820e` 承接。未配置用空模板表示，暂停会停止领取后续任务。 现役页面为 NotificationChannelView。 |
| `apps/web/src/features/report/panels/AssetDistribution.vue` | 已由 `3b653b3b` 纳入，复用具名投影和独立导出权限。 |
| `apps/web/src/features/report/panels/AssetMovementTrend.vue` | 已由 `3b653b3b` 纳入，复用具名投影和独立导出权限。 |
| `apps/web/src/features/report/panels/InboundTimingReport.vue` | 已由 `6c4cb79e` 纳入入库原单下钻。 |
| `apps/web/src/features/report/panels/InventoryLateReport.vue` | 已由 `6c4cb79e` 纳入补盘待闭环与封存待确认的提示。 |
| `apps/web/src/features/report/panels/InventoryProgressReport.vue` | 已由 `3b653b3b` 纳入，复用具名投影和独立导出权限。 |
| `apps/web/src/features/report/panels/OverdueLoanReport.vue` | 已由 `6c4cb79e` 纳入借用原单下钻。 |
| `backend/src/main/java/com/fams/auth/SystemOperationLogController.java` | 现役 P25 合并日志与字段授权由 `0518820e` 承接，采用 /operation-logs。 缓存控制由 `f2452350` 纳入现役路径。 |
| `backend/src/main/java/com/fams/auth/SystemOperationLogService.java` | 现役 P25 合并日志与字段授权由 `0518820e` 承接，采用 /operation-logs。 现役服务使用具名查询及显式结果列。 |
| `backend/src/main/java/com/fams/reminder/MiniSubscriptionOfferController.java` | 现役 V87 由 `1d3a41a9` 承接，使用可见性查询及服务端单次额度。 旧 offer 路径留在根工作树。现役订阅可见性路由的缓存行为仍需随 V87 对照。 |
| `backend/src/main/java/com/fams/reminder/NotificationChannelSettings.java` | 现役 V86 版本链由 `0518820e` 承接。未配置用空模板表示，暂停会停止领取后续任务。 |
| `backend/src/main/java/com/fams/reminder/NotificationChannelSettingsController.java` | 现役 V86 版本链由 `0518820e` 承接。未配置用空模板表示，暂停会停止领取后续任务。 保存使用整组模板的新版本接口。 |
| `backend/src/main/java/com/fams/report/ReportSummaryCsvController.java` | 已由 `3b653b3b` 纳入，复用具名投影和独立导出权限。 |
| `backend/src/main/java/com/fams/report/ReportSummaryCsvService.java` | 已由 `3b653b3b` 纳入，复用具名投影和独立导出权限。 |
| `backend/src/main/resources/db/migration/d6_04/V86__create_notification_channel_settings.sql` | 现役 V86 版本链由 `0518820e` 承接。未配置用空模板表示，暂停会停止领取后续任务。 同版本旧表迁移留在根工作树。 |
| `backend/src/test/java/com/fams/auth/AuthHttpTest.java` | 授权、脱敏、分页和通道版本冲突由现役 SystemSettingsHttpRuntimeCase 覆盖。缓存、匿名拒绝及分页边界由 `f2452350` 复验。 |
| `backend/src/test/java/com/fams/auth/MiniSessionHttpTest.java` | 现役 V87 由 `1d3a41a9` 承接，使用可见性查询及服务端单次额度。 旧 offer 会话测试随旧接口保留。当前 V87 实际登录 HTTP 500 已转交。 |
| `backend/src/test/java/com/fams/reminder/NotificationChannelSettingsUpgradeRuntimeCase.java` | 已由 `70c63b09` 移植为现役 V85→V86 有数据升级用例。 |
| `docs/development/2026-11-18-current-progress-handoff.md` | 已由 `c073899b` 接入现役计划，同时保留历史交接时间点。 |

## 纳入基线的 77 个提交

```text
766296f6236d3a8a2296dc2b2e93ddff79e7e551 docs(handoff): 登记前端架构批合入 main 与 UI 分支删除收尾
20015988e7b7b84f970898138f750f156646d102 fix(ci): 清除实测脚本与 ARCH 记录中的本机绝对路径
0518820e5c7c1d9633bc34b3faed9910d1ed4996 feat(masterdata): 补齐 P25 通知通道配置与系统操作日志只读查询
dd1e0a0de7e4d9c94ef961acd434f6e1e33f7075 docs(stage6): 登记 P25 设置补齐与 D6-01B/03B 门禁收口
93057175d0bccf6e9ceb1dd2d6319a6df5da9f94 fix(backend): P25 运行时用例结束时清理共享库种子
88b3cb8cfd8f3f9cd7714ce65113f5dc1244cf19 fix(backend): P25 用例清理覆盖授权幂等记录的外键残留
1d3a41a9f0d2fb1182f101fed4c825842a702f14 feat(backend): 微信订阅一次额度投递与报表 CSV 转义收口
8696b3cbda4cc1f943bf7ba4928e07c162154bf7 docs(stage6): 登记微信订阅一次额度与报表浏览器实跑证据
764a2356bf166abb75d3759dc242df0e55070870 refactor(backend): transfer 域响应与跨域 Port 类型化（JAVA-01 打样）
8624d831c27234c5c7544700cda2adf27b5fc46a refactor(backend): loan 域响应与域内 Port 类型化（JAVA-02）
44e5c4969aac48a8527a2abcbace52a110418c96 refactor(backend): scrap 域读侧与附件响应类型化（JAVA-03）
2676458f95f0417c8721c54aff16e115c4f56ab4 refactor(backend): 跨域 proxy/targetchange 信封接口类型化（JAVA-04）
c3718fb4d5c1983674238410899fb17ba3459ecd refactor(backend): BorrowRequestDatePort.eligible 信封类型化（JAVA-05）
d8b169a20dccc34b1581eb48098d7530bb056d68 refactor(backend): AttachmentEvidencePort.list 信封类型化（JAVA-06）
e1eef653c551ead6570f87c2eab39949f69a6658 refactor(backend): AssetScrapPort.eligible 信封类型化（JAVA-07）
a68413875f54163098657188baf0aeb65de3e1b4 refactor(backend): loan 深耦合 Port 残留面类型化（JAVA-08）
b82e46a000ffd2e9ffc46a1c6e4bb9d90f7f1c7a refactor(backend): 三个小跨域 Port 类型化（JAVA-09）
e4a74f362d1a150492f16c0c8caf29344cc6fe6f refactor(backend): asset 轻量 Port 五件类型化（JAVA-10a）
3d2a0a72e117814d876af5bb38796c6f9e6f7402 feat(ui): 暖陶玻璃拟态底座（UI-U1）
f3c119fc5940cc559dd8c80414dca3713599ec9f feat(ui): 液态高亮菜单胶囊（UI-U2）
7be5daaf932e4e9da4446e556c7332cd600539c5 feat(ui): 鼠标随光倾斜（UI-U3）
8d59e80978947032ed3a459bc729f00db3639bc4 feat(ui): Command+K 命令面板（UI-U4）
1998293bb5632a0f8db290885bb7711d747a96fc feat(ui): 水滴筛选与数字滚动（UI-U5）
a41b199fc8b147c7efce25700e5f2d4d26f8cb9e feat(ui): 模块原位放大（UI-U6）
d434b9ae6fd56a49fa0c1bb7384f533ad128027c feat(ui): 底部玻璃停靠栏（UI-U7）
13a5b4f85d59393836912ea9d5249a6facd42544 docs(ui): U1–U7 暖陶玻璃改造批次记录
5e553c776ff3a84fe3846610de51bbac7b931578 docs(ui): U 系列补认证态视觉回归与页头契约实测
33a4a73cb0764b938ec6d396a25095555712de29 fix(miniprogram): 审查修复 H1-H3 与 M-A 批并加 WXML 编译门禁
a5f700a432da6d762c547adcc68d9d4443c2bd20 test(backend): 新增小程序模拟器联调用本地替身启动器
73844e4af1101ec72af68e36767c688028cc450a refactor(backend): asset 重 Port 三面 22 出口类型化（JAVA-10b）
d703d6e450142fff9e31f71af82d79cae32e56b4 refactor(backend): initial 系与剩余 Port 收口，public Map 归零（JAVA-10c）
8d685a6d92999f4ef0f669586d3809e3472c310f refactor(backend): loss 域 31 个 HTTP 出口类型化（JAVA-11a）
c0a37001c0ad7bc88dd1bf26459316e6af0dd7c4 refactor(backend): reminder 域消息中心 HTTP 出口类型化（JAVA-11b）
2fe28805fcc01c516f17d745eda8b5ea11be24d5 refactor(backend): assetimport 域 HTTP 出口完成态核证与防退化判据（JAVA-11c）
33aea14eb3db2ea805ae33164a8ec108a7ef5f4c refactor(backend): report 域 HTTP 出口完成态核证与防退化冻结（JAVA-12a）
5a4bc5d3d7d47cc592cb7e449d398f4312a20933 refactor(backend): masterdata 三选择器出口类型化与不可变镜像修复（JAVA-12b）
90aa4b13428f78731f03b09302cb8339eba8bea8 refactor(backend): auth 域 HTTP 出口完成态核证与防退化冻结（JAVA-14a）
3dde750cec5772e6001cbfa56b36ee241a97ec4d refactor(backend): 业务结果通知四出口类型化（JAVA-14b2）
7bd0feaa8821547a1353ce0cc24c4b09809cd5d3 refactor(backend): 代确认回执域四出口类型化与附件面冻结（JAVA-14b3）
dd43a5ca8496d0800edc25981863f01bbcb812a8 refactor(backend): requisition 核心/交接/改派全出口类型化并删兼容包装（JAVA-14b1+14c）
699724aed8a5a873c3ee9d29747c296b697883f3 refactor(backend): inbound 域 16 出口类型化与永久 convertValue 兼容包装（JAVA-15）
09396d07699f35237ae31eca53344a48bb1957c4 refactor(backend): repair 域核心/厂内/协同全出口类型化（JAVA-16a+16b+16c）
ace1ed257f3ce6b9e4a127f8dbf8830505d446da refactor(backend): 盘点选择/差异/就绪 15 出口类型化（JAVA-17a）
99bb8bf433cfbf72a50de663b6476cfa2edfd6dd refactor(backend): 封账/同步/观测 11 出口类型化（JAVA-17b）
c271edb8624ea6ea81b7f46a7f5f92f4938fa6ad refactor(backend): 差异认定/复核/照片 14 出口类型化（JAVA-17c）
59055d3ada3e359451e514b9d06a746fda9bf80d refactor(backend): 盘点主档/迟交/迟交损坏 16 出口类型化（JAVA-17d）
87ec34ebdfd464d121a466525e18307a6303dd91 docs(backend): JAVA 系列收官总结记录（JAVA-18）
6431f06e6eedefb864ee0b38932a71eb5b96fc64 chore(docs): GitNexus 索引元数据再生成随批入库
4ec93f138e03579c703e5b70f9b2e726f054ed9b refactor(backend): 启动类归位根包并解除探针入口耦合（CONV-01）
c51038b457dbf0b82fd7e77b2ddbfba0c836c0fe refactor(backend): Controller 异常收敛并纠正 A4 误判口径（CONV-02）
900a62c252d5653b947d167a50a7bfe50b8fc1a8 refactor(backend): 事务注解下沉方法级并固化 readOnly 硬约束（CONV-03）
822cae72759b2b5d5bf15cb2a9bc7413201caee4 build(backend): 规范门禁移入默认生命周期并锁住启动类与事务改造（CONV-04）
4a639918c4e496f6d9e486702de467740ce71688 refactor(backend): masterdata 建立 Repository 数据访问边界（CONV-05）
9a398695b384a8b051430116fdd20c215e89af5a refactor(backend): 收尾 6 个 Service 的 Mapper 边界并启用全局规则（CONV-05b）
ae18743365cca37f9cae6bf48aebc13b3731b251 docs(backend): 登记 CONV-03 审计口径缺陷与开放风险
0090a69044033c3fc90f3172b92270ce750fbf5b docs(backend): 按事务三类失效场景修订 CONV-03 并裁决开放风险（CONV-03R）
da8d51311e22191c896d166c6393dfa5121c456f fix(backend): 补齐结构化日志并将 138 个事务入口提为 public（CONV-06+07）
2366a348ddb47f7d84156ccad1f0cd3790cf9c26 docs(backend): 更正 A 类无事务入口口径并登记 V87 预存红交接单
936778e605fddb89d1de9ac5cc97474fdd766b0e chore(backend): 新增 Controller 直达入口事务覆盖门禁脚本
953ec22d147d6cd0b08e2b199599156f556c8b59 fix(backend): 事务覆盖脚本改用花括号配平取方法体并三次校准口径
2c266d79fd4aec7ebf9965f15bc4df4efe4afb66 fix(backend): 补齐 Controller 直达入口事务边界并固化覆盖门禁（CONV-08，未验收）
5cdea4fa3bf9dda9d7a302017b39fd0ae4bb0c37 docs(backend): 以 checkstyle 实测 A8/A6 工作面并定推进政策（CONV-09 规划）
c08ac4c37f44c8d5b3cabb632f3d3f7c5d1fbe96 docs(backend): 定 LineLength 门禁口径，测试源冻结断言不重排（CONV-09 补充）
cb92f3ecf59e2923b21833352c3ca8b5e41d04fe fix(backend): 回退 19 处过度整改并确认 8 处真缺口，CONV-08 收口验收
5e906e2ba627ea46adf9545a1f99d4c0423dff0c fix(backend): 事务覆盖脚本补 Store 识别并明确放弃调用图判定
84a54d232e404561c45e3c85eac54fcf2bd387fa docs(backend): 更正文本块归属判定并撤销禁拆字面量红线，report 域先行 OFF 包裹
03be4bf0e3365adb98da446889ede1c56768c10f style(backend): reminder 域冻结 SQL 文本块用 CHECKSTYLE.OFF 包裹（CONV-09）
a017913765a165352daf7c961072a940c7119e20 style(backend): requisition 与 loan 两域超长行清零（CONV-09 A8 第一、二档）
56aeb515529de272779dea36bb4562d95e892e96 docs(backend): 量准 A5 状态枚举工作面并废弃原 661 处口径（CONV-10 规划）
35fc395010264f5a84ad045f9c356da3a78661c1 chore(backend): 新增 Javadoc 质量检查器并给出 A6 验收口径
6a6a6009a20c7e88db23e4342968fdd67f08947b style(backend): masterdata/transfer/report 超长行清零并修复误插文本块的抑制标记
99141f25cd989cd460cf32bf1a00bbfc7f61530f docs(backend): loss/auth/assetimport/inbound 四域补齐 public Javadoc（CONV-09 A6 J-C）
4974b82976669a3ccf5c2e40c6c8dff172d178c1 docs(backend): asset/scrap 补齐 201 处 Javadoc，并修检查器多行签名盲区
b69221c852339ba7b2ca04c252295104e8bbdb3b docs(backend): 登记 A6 标签完整性剩余面与门禁启用收口清单
619d13b56db73dddb000d291f1545af463321c5b style(backend): loss/auth/assetimport/inbound 超长行清零并包裹 loss 冻结文本块
4607044ed6139915f79202d44c28cd8cc0e8f31f style(backend): inventory 域超长行清零并合入触顶代理已写完的 Javadoc
d947f397f3b6627da36e350cc58aadc0df255bf3 style(backend): asset 与 scrap 超长行清零并补根包入口注释
```
