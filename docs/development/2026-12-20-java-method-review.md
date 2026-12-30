# Java 第三批审查 · 46 个长方法与 34 组重复实现

2026-12-20 至 2026-12-21，承接[第二批受测工作树](2026-12-20-java-inventory-review.md)。开工时后端目录和方法清单均与第二批相同。Git HEAD 为 `cecd9f66`，该提交不含三批未提交的改动。以下对照以第二批本地源码为准。

**46 个长方法已全部拆分，32 组重复体已共用实现，2 组保留并补测。** 本批共涉及 91 个生产 Java 文件和 5 个测试文件。未修改接口契约文件、迁移和双端代码。

| 手写生产代码 | 第二批 | 本批 |
|---|---:|---:|
| Java 文件 / 方法及构造器声明 | 583 / 4,974 | 599 / 5,085 |
| 超过 80 行 | 46 | 0 |
| 重复方法体组 / 涉及方法 | 34 / 78 | 2 / 4 |
| 分支计数至少 15 | 63 | 45 |
| 形参至少 8 个 | 173 | 173 |
| 空 catch / 集合方法直接返回空引用 | 0 / 0 | 0 / 0 |

覆盖手写生产代码，测试中原有 156 个长方法、84 组重复体不在本批 80 个目标中。将决策、校验和持久化拆成具名步骤后，生产总行数从 86,798 增至 87,187。方法变短不代表业务条件减少。仍需关注报废审批、期初资产状态校验和盘点发现等多分支逻辑。

## 原则和兼容性

- **方法拆分**按手册 01-(三)11【推荐】、06-(一)1【推荐】保留原事务入口，围绕事实校验、状态判定、加锁、业务写入、回执和审计拆分。多值结果用局部领域记录传递，例如 FindingResolution、LateResolution、SelectionTime 和 RecordedParts。分支计数用于定位复核范围，不等同圈复杂度。
- **复用**按 07-14【推荐】合并同义实现。业务身份、锁、已存指纹、权限和回执保持原语义。盘点实时审计和迟到审计分别使用当前版本与封存版本。维修和返厂共用待办和原始回执写入，调用方继续持有事务。时间转换分别提供必填、可空及保留既有快照值三种行为。
- **安全与资源**按 04-1、04-3、02-(二)4/6【强制】保留操作主体获取、参数绑定、异常传播与输入流关闭。下载继续使用附件响应、禁止缓存和内容类型嗅探。锁争用只重试一次，其他失败原样传递。
- **保留的两组**为 D7 与 D14。D7 是不同业务域的两个公开响应类型，保留各自构造映射可避免引入跨域类型依赖或 11 参数转换工厂。D14 是两个记录的防御性复制，差异列表还携带 client_event_id。两者必须同时区分缺失值、显式 null 和空数组。保留的共同代码只有三条复制语句。已补充[附件投影对照](../../backend/src/test/java/com/fams/inbound/AttachmentProjectionContractTest.java)和[历史列表契约](../../backend/src/test/java/com/fams/inventory/SubjectHistoryContractTest.java)。
- **风险**为跨域改动。GitNexus 的 46 个入口中维修详情和调拨实物动作标为 HIGH。重复组内的时间投影、锁重试、原始指纹、资产锁、回执和待办调用链有 HIGH 或 CRITICAL。整体工作树包含前两批改动，影响分析为 CRITICAL。记录构造器和新增符号在原索引中可能缺失，已对照编译结果、源码和回归。具体上游调用方及流程见本地 impacts.csv。

## 复查与证据

1. 采用[原 JDK 21 方法清单工具](../../tools/quality/MethodAudit.java)，在根目录执行 `rtk proxy java tools/quality/MethodAudit.java`。相同源码集、相同 150 字符阈值，方法长度包含注解。相似代码片段、不同命名和运行分支仍需按语义判断。
2. 对比两次编译产物，原有公开类型上的 6,864 条公开或受保护方法签名记录全部保留。新增 19 条。Spring Web 注解和事务注解的符号与取值集合相同。提取 SQL 字符串及动态拼接模板，折叠空白并规范逗号、括号附近空白后，两个版本各 1,445 个不同片段，集合一致。静态对照不证明绑定值、执行次序或锁的覆盖范围。
3. 独立加载新旧实现，对照 10,000 个合成请求在报失、返厂的 F1 结果，共 20,000 次一致。另按五个入口分别验证空值、Timestamp、LocalDateTime 的输出，15,000 次一致。这是旧记录兼容性对照。
4. 首次检查发现 2 个无用导入，清理后 SpotBugs 又在被注入的服务上报出 8 项 EI_EXPOSE_REP2。将新增写入移入维修持久化协作者与盘点同步仓储后，19 项定向测试及 SpotBugs 复查通过，未更改规则或豁免清单。新增[时间和重试测试](../../backend/src/test/java/com/fams/persistence/PersistenceRulesTest.java)及[文件流和下载测试](../../backend/src/test/java/com/fams/attachment/AttachmentHttpAdapterTest.java)。
5. 本地派生产物在 `output/java-review-2026-12-20-03/`。index.html 可按目标编号筛选或切换全量方法。dispositions.csv 为本批逐项结论，before.csv、methods.csv 对应两次静态清单。派生产物由仓库忽略规则管理，不包含原始业务数据或会话信息。

### 运行验证与恢复

**2026-12-21 开发自验通过。** 受测生产源码与工作树一致，交接测试回环配置已同步到最终副本。173 份 Surefire 报告中，专项 76 组 416 项、汇总 97 组 729 项，共 1,145 项。失败、错误和跳过均为 0。报告检查指定的 589 项属于必查子集，未额外累加。

| 最终检查 | 结果 |
|---|---|
| Maven verify 与仓库报告检查 | 退出 0。最终换库复验显式使用 SERVER_ADDRESS=127.0.0.1，交接模块 105 项全部通过。 |
| Checkstyle / SpotBugs | 0 项 / 0 项，无静态分析错误，未新增排除规则。 |
| JaCoCo | 行 30,462 / 32,387（94.06%），分支 9,994 / 13,184（75.80%）。数据累计同一生产字节码的专项和汇总执行，含首轮失败前执行的路径。 |
| 隔离环境 | 每次 Compose 清理及残留检查均退出 0。测试汇总与明细见本地 summary.json、suites.csv、coverage.csv。 |

- 独立副本采用 JDK 21、Maven 3.9.16 和仅绑定回环端口的 MySQL 8.4.11。按 [Java 门禁](../../scripts/verify-d6-03a.py) 的用例顺序和运行标志，执行 `rtk ./mvnw -pl backend -Pquality clean test-compile`，在 76 组专项之间复用编译结果，逐组运行依赖属性、JaCoCo 和 Surefire，再用仓库原有的 `verify` 参数和报告检查。专项 416 项，失败、错误、跳过均为 0。
- 首次汇总退出 1。105 个交接用例在同一登录准备步骤收到 404，未进入业务断言。日志中的随机端口与本机另一个应用的回环监听相同，测试服务没有初始化 DispatcherServlet。证据支持端口冲突判断，无法仅凭日志确认响应来源。使用合成账号，未触碰其他应用。换库复跑原配置成功。随后仅对 [HandoverHttpTest](../../backend/src/test/java/com/fams/auth/HandoverHttpTest.java) 显式指定 `server.address=127.0.0.1`，保留随机端口、请求和断言。独立换库执行 105 项全部通过，已观察到只绑定该回环地址。复跑次数不重复计入测试总数。
- `rtk proxy python3 -u scripts/verify-d6-09-clamd.py` 退出 0，真实 ClamAV、HTTP、MySQL 联测覆盖正常、感染与停服场景。`rtk proxy python3 -u scripts/verify-d6-08.py --restart-linked-import` 退出 0，5 条关联导入发布后跨进程复读，快照保持一致。
- 本地 Java 结果不覆盖全量双端产品门禁、远端 CI、正式 QA、真机、业务或生产验收。恢复时对照第二批工作树，按领域成组回退服务、协作者和测试，不能对整个工作树直接还原到 HEAD。无需回退数据迁移。

## 46 个长方法

评级来自基线索引的上游调用分析。方法行数含注解和空行，分支包括短路条件、循环、case、三元和 catch。链接指向当前源码，方法名和行号可在清单检索。

| 编号 | 原方法 | 行数 | 分支计数 | 影响 | 处理 |
|---|---|---:|---:|---|---|
| L1 | [AssetInitialPublicationPort.create](../../backend/src/main/java/com/fams/asset/AssetInitialPublicationPort.java) | 84 → 55 | 43 → 28 | LOW | 提取借出与维修、遗失时间先后校验，分开处理期初报废来源 |
| L2 | [AssetService.update](../../backend/src/main/java/com/fams/asset/AssetService.java) | 85 → 20 | 38 → 2 | LOW | 分离台账可编辑性、主数据引用、服务信息和扩展值校验，保留锁与版本校验顺序 |
| L3 | [InboundService.accept](../../backend/src/main/java/com/fams/inbound/InboundService.java) | 82 → 69 | 18 → 13 | LOW | 拆出审批范围核验和最后一项验收后的整单推进，保留单据、项目和资产的读取顺序 |
| L4 | [InventoryDifferenceService.requiredDimensions](../../backend/src/main/java/com/fams/inventory/InventoryDifferenceService.java) | 93 → 46 | 25 → 13 | LOW | 将实物差异与期间变动分开计算，继续为盘点准备和封存提供同一维度判定 |
| L5 | [InventoryFindingService.decide](../../backend/src/main/java/com/fams/inventory/InventoryFindingService.java) | 171 → 71 | 39 → 10 | LOW | 用 FindingResolution 区分非企业资产、重复资产和入库关联，独立校验刷新目标 |
| L6 | [InventoryFindingService.recollect](../../backend/src/main/java/com/fams/inventory/InventoryFindingService.java) | 131 → 69 | 17 → 8 | LOW | 提取复采时间窗口、原主体关闭及复采关联写入 |
| L7 | [InventoryLateEvidencePort.append](../../backend/src/main/java/com/fams/inventory/InventoryLateEvidencePort.java) | 118 → 61 | 24 → 11 | LOW | 独立读取封存基准，区分事实比对、待复核与迟到损坏 |
| L8 | [InventoryLateService.decide](../../backend/src/main/java/com/fams/inventory/InventoryLateService.java) | 150 → 76 | 26 → 7 | LOW | 用 LateResolution 承载补证结果与复盘单，分离待办更新 |
| L9 | [InventoryObservationService.submit](../../backend/src/main/java/com/fams/inventory/InventoryObservationService.java) | 172 → 40 | 32 → 5 | LOW | 分离上报分类、过期数据最小化、回执、计数与审计，保留先验身份后重放 |
| L10 | [InventoryPhotoService.upload](../../backend/src/main/java/com/fams/inventory/InventoryPhotoService.java) | 121 → 64 | 15 → 7 | LOW | 提取扫描结果、锁定上传范围与照片审计，保留重放时清理新隔离文件 |
| L11 | [InventoryReadinessService.record](../../backend/src/main/java/com/fams/inventory/InventoryReadinessService.java) | 101 → 72 | 11 → 11 | LOW | 抽取未观察原因及复核写入，保持生成键读取位置 |
| L12 | [InventoryReviewService.acceptNormal](../../backend/src/main/java/com/fams/inventory/InventoryReviewService.java) | 94 → 40 | 16 → 7 | LOW | 按原资产锁顺序分组验收，保留逐项冲突和部分成功语义 |
| L13 | [InventorySelectionService.select](../../backend/src/main/java/com/fams/inventory/InventorySelectionService.java) | 151 → 72 | 21 → 11 | LOW | 区分管理员校时与校准时间，分离选择记录和选择事件 |
| L14 | [InventorySelectionService.acceptSelected](../../backend/src/main/java/com/fams/inventory/InventorySelectionService.java) | 126 → 63 | 9 → 3 | LOW | 先核对反证处置，再写入选定证据的验收结论 |
| L15 | [InventoryService.assign](../../backend/src/main/java/com/fams/inventory/InventoryService.java) | 91 → 58 | 13 → 6 | LOW | 抽取逐项分派和移交，保持任务版本与人员范围校验 |
| L16 | [InventorySynchronizationService.declare](../../backend/src/main/java/com/fams/inventory/InventorySynchronizationService.java) | 96 → 70 | 9 → 9 | LOW | 仓储保存设备同步声明，服务保留身份、队列水位和审计 |
| L17 | [LossService.requestRecovery](../../backend/src/main/java/com/fams/loss/LossService.java) | 108 → 70 | 19 → 12 | LOW | 单独核对找回去向，区分归还、调拨、返厂、内部维修和损坏 |
| L18 | [RepairCollaborationService.opinion](../../backend/src/main/java/com/fams/repair/RepairCollaborationService.java) | 107 → 78 | 11 → 2 | LOW | 分离技术意见校验、附件范围及通知收件人 |
| L19 | [RepairCollaborationService.registerAttachment](../../backend/src/main/java/com/fams/repair/RepairCollaborationService.java) | 85 → 67 | 5 → 2 | LOW | 分离协作照片登记，保留原邀请、当前角色和原始回执核验 |
| L20 | [RepairFactoryService.endScope](../../backend/src/main/java/com/fams/repair/RepairFactoryService.java) | 86 → 65 | 18 → 10 | LOW | 抽取返厂范围核准条件，保持撤回与审批的差异 |
| L21 | [RepairFactoryService.createRound](../../backend/src/main/java/com/fams/repair/RepairFactoryService.java) | 83 → 60 | 10 → 10 | LOW | 独立保存返厂轮次，保留原序号查询与生成键顺序 |
| L22 | [RepairFactoryService.dispatch](../../backend/src/main/java/com/fams/repair/RepairFactoryService.java) | 87 → 62 | 3 → 1 | LOW | 分开校验寄出范围、实物时刻和资产状态变更 |
| L23 | [RepairFactoryService.receive](../../backend/src/main/java/com/fams/repair/RepairFactoryService.java) | 107 → 69 | 17 → 1 | LOW | 分离实物收回与费用授权，保留无费用权限用户的已核价事实 |
| L24 | [RepairFactoryService.recordParts](../../backend/src/main/java/com/fams/repair/RepairFactoryService.java) | 123 → 80 | 7 → 2 | LOW | 用 PartDetails 和 RecordedParts 保存更换前后事实，隔离时刻校验和写入 |
| L25 | [RepairFactoryService.recordMoney](../../backend/src/main/java/com/fams/repair/RepairFactoryService.java) | 99 → 66 | 12 → 11 | LOW | 提取报价与实际费用落库，保留旧授权快照的显式空值 |
| L26 | [RepairFactoryService.registerEvidence](../../backend/src/main/java/com/fams/repair/RepairFactoryService.java) | 112 → 65 | 17 → 3 | LOW | 分离凭证元数据、阶段限制和登记，保留金额与替换权限 |
| L27 | [RepairService.submitReturned](../../backend/src/main/java/com/fams/repair/RepairService.java) | 87 → 69 | 6 → 6 | LOW | 归还转维修保留时区校验，由 RepairWorkflowWrites 执行工单插入和主键读取 |
| L28 | [RepairService.getDetail](../../backend/src/main/java/com/fams/repair/RepairService.java) | 85 → 78 | 7 → 5 | HIGH | 分开核对维修可见范围、盘点证据与详情投影，授权仍先于明细读取 |
| L29 | [RepairService.submitSource](../../backend/src/main/java/com/fams/repair/RepairService.java) | 125 → 78 | 22 → 13 | LOW | 拆出借用状态、参数快照与来源锁，保持报失联动的独立路径 |
| L30 | [RepairService.decide](../../backend/src/main/java/com/fams/repair/RepairService.java) | 127 → 73 | 21 → 17 | LOW | 分离审批依据冻结、决策写入和审批后分流，保留首次返厂审批 |
| L31 | [RepairService.inPlace](../../backend/src/main/java/com/fams/repair/RepairService.java) | 95 → 57 | 13 → 5 | LOW | 提取原地接修前提与完工处理，保持借用身份复核 |
| L32 | [RepairService.acceptAway](../../backend/src/main/java/com/fams/repair/RepairService.java) | 81 → 61 | 5 → 5 | LOW | 独立登记移出接修和经办信息，保留实物校验 |
| L33 | [RepairService.closeInbound](../../backend/src/main/java/com/fams/repair/RepairService.java) | 91 → 70 | 3 → 3 | LOW | 抽取入库完工写入，保留原借用关闭和业务锁释放顺序 |
| L34 | [RepairService.receiveReturn](../../backend/src/main/java/com/fams/repair/RepairService.java) | 105 → 68 | 10 → 8 | LOW | 区分收货与拒收，保留原交接身份和去向校验 |
| L35 | [RepairService.reassign](../../backend/src/main/java/com/fams/repair/RepairService.java) | 85 → 55 | 9 → 4 | LOW | 分离新处理人资格、受控转移和关联原单推进 |
| L36 | [RepairService.proxyReceipt](../../backend/src/main/java/com/fams/repair/RepairService.java) | 111 → 60 | 9 → 1 | LOW | 分离代收凭证验证、交接记录和审计，保留原确认范围 |
| L37 | [RepairService.registerPhoto](../../backend/src/main/java/com/fams/repair/RepairService.java) | 82 → 69 | 6 → 2 | LOW | 独立登记故障照片，保留申请人资格、扫描结果与幂等顺序 |
| L38 | [RequisitionHandoverService.deliver](../../backend/src/main/java/com/fams/requisition/RequisitionHandoverService.java) | 91 → 67 | 4 → 4 | LOW | 提取交付时刻、冻结期限与交接事实写入 |
| L39 | [RequisitionHandoverService.warehouseAction](../../backend/src/main/java/com/fams/requisition/RequisitionHandoverService.java) | 97 → 63 | 23 → 6 | LOW | 用 WarehouseAction 承载取消、申请收回和实物收回的不同条件 |
| L40 | [RequisitionHandoverService.receipt](../../backend/src/main/java/com/fams/requisition/RequisitionHandoverService.java) | 98 → 79 | 22 → 12 | LOW | 单独验证收货凭证，保留接收人、版本、过期和消费条件 |
| L41 | [RequisitionProxyConfirmationService.create](../../backend/src/main/java/com/fams/requisition/RequisitionProxyConfirmationService.java) | 84 → 56 | 15 → 1 | LOW | 区分代办资格、实物证明、原确认事实和签收时刻 |
| L42 | [RequisitionService.decideChange](../../backend/src/main/java/com/fams/requisition/RequisitionService.java) | 110 → 56 | 7 → 3 | LOW | 隔离申请变更获批后的明细处理，保留驳回与领取状态 |
| L43 | [RequisitionService.allocate](../../backend/src/main/java/com/fams/requisition/RequisitionService.java) | 128 → 49 | 23 → 2 | LOW | 分开锁前序分配、按序锁资产、替换旧分配和登记新锁 |
| L44 | [RequisitionService.followup](../../backend/src/main/java/com/fams/requisition/RequisitionService.java) | 89 → 65 | 14 → 6 | LOW | 独立刷新后续申领引用和草稿，保留原未满足理由 |
| L45 | [ScrapReviewService.decide](../../backend/src/main/java/com/fams/scrap/ScrapReviewService.java) | 96 → 77 | 42 → 30 | LOW | 单独核验继承维修处理人与返厂遗失来源，保留驳回恢复逻辑 |
| L46 | [TransferService.physical](../../backend/src/main/java/com/fams/transfer/TransferService.java) | 111 → 74 | 17 → 9 | HIGH | 拆分调拨交出和目的地验收，保留取消、收回、凭证失效与汇总顺序 |

## 34 组重复体

编号固定对应第二批的重复组。D7 和 D14 的实现有意独立保留，其余组收敛到共同实现。相同方法体的识别阈值仍为 JDK 21 还原文本至少 150 字符，并未调整检测规则。

| 编号 | 原方法或构造器 | 结果 | 处理依据 |
|---|---|---|---|
| D1 | [AssetImportReviewService.event](../../backend/src/main/java/com/fams/assetimport/AssetImportReviewService.java)、[AssetImportRollbackService.event](../../backend/src/main/java/com/fams/assetimport/AssetImportRollbackService.java) | 已复用 | AssetImportEvents 统一审批与回滚的批次事件写入 |
| D2 | [AttachmentReadService.hash](../../backend/src/main/java/com/fams/attachment/AttachmentReadService.java)、[RequisitionProxyConfirmationService.hash](../../backend/src/main/java/com/fams/requisition/RequisitionProxyConfirmationService.java) | 已复用 | StoredFingerprint.hash 统一附件原始字节摘要 |
| D3 | [AccountAdminService.normalizeUsername](../../backend/src/main/java/com/fams/auth/AccountAdminService.java)、[AuthApplicationService.normalizeUsername](../../backend/src/main/java/com/fams/auth/AuthApplicationService.java) | 已复用 | AccountNames 统一开户与登录的 NFKC 规范化及大小写规则 |
| D4 | [InboundReassignmentRepository.lockEligibleOperator](../../backend/src/main/java/com/fams/inbound/InboundReassignmentRepository.java)、[RequisitionReassignmentRepository.lockEligibleOperator](../../backend/src/main/java/com/fams/requisition/RequisitionReassignmentRepository.java) | 已复用 | AccountQueries 复用库管资格检查与 FOR UPDATE |
| D5 | [InboundReassignmentService.digest](../../backend/src/main/java/com/fams/inbound/InboundReassignmentService.java)、[AssetReturnReassignmentService.digest](../../backend/src/main/java/com/fams/loan/AssetReturnReassignmentService.java)、[RequisitionReassignmentService.digest](../../backend/src/main/java/com/fams/requisition/RequisitionReassignmentService.java) | 已复用 | StoredFingerprint.reassignment 保持改派标识、版本和载荷分隔格式 |
| D6 | [InboundTransitionRepository.currentParameters](../../backend/src/main/java/com/fams/inbound/InboundTransitionRepository.java)、[RequisitionWorkflowRepository.parameters](../../backend/src/main/java/com/fams/requisition/RequisitionWorkflowRepository.java) | 已复用 | CurrentParameterQuery 复用当前参数读取，保留业务域各自的行映射 |
| D7 | [InboundViews.attachmentEvidence](../../backend/src/main/java/com/fams/inbound/InboundViews.java)、[ProxyConfirmationViews.attachmentEvidence](../../backend/src/main/java/com/fams/requisition/ProxyConfirmationViews.java) | 保留并补测 | 保留两个附件响应记录的显式映射。两端类型不同，合并需改变公开类型或引入 11 参数工厂。已补字段、顺序、修订链与空值对照 |
| D8 | [InventoryDifferenceService.audit](../../backend/src/main/java/com/fams/inventory/InventoryDifferenceService.java)、[InventorySelectionService.audit](../../backend/src/main/java/com/fams/inventory/InventorySelectionService.java) | 已复用 | InventoryReviewAudit.review 统一写入任务事件并读取实际后版本 |
| D9 | [InventoryErrorHandler.response](../../backend/src/main/java/com/fams/inventory/InventoryErrorHandler.java)、[TargetChangeErrorHandler.response](../../backend/src/main/java/com/fams/targetchange/TargetChangeErrorHandler.java) | 已复用 | ErrorResponses 统一错误体与请求 ID 回退 |
| D10 | [InventoryLateDamageService.audit](../../backend/src/main/java/com/fams/inventory/InventoryLateDamageService.java)、[InventoryLateService.audit](../../backend/src/main/java/com/fams/inventory/InventoryLateService.java) | 已复用 | InventoryReviewAudit.late 复用审计写入，保持封存版本和同一时间戳 |
| D11 | [InventoryObservationService.sha](../../backend/src/main/java/com/fams/inventory/InventoryObservationService.java)、[RequisitionHandoverService.hash](../../backend/src/main/java/com/fams/requisition/RequisitionHandoverService.java) | 已复用 | StoredFingerprint.hash 统一 UTF-8 文本摘要，保留各自载荷 |
| D12 | [InventoryTaskRepository.lockedReceipt](../../backend/src/main/java/com/fams/inventory/InventoryTaskRepository.java)、[TransferReadRepository.lockedReceipt](../../backend/src/main/java/com/fams/transfer/TransferReadRepository.java) | 已复用 | IdempotencyRecords 复用按账号、操作和键锁回执的查询 |
| D13 | [SealViews.timeValue](../../backend/src/main/java/com/fams/inventory/SealViews.java)、[SelectionViews.timeValue](../../backend/src/main/java/com/fams/inventory/SelectionViews.java)、[RepairViews.timeValue](../../backend/src/main/java/com/fams/repair/RepairViews.java) | 已复用 | JdbcTimes.timeValue 统一驱动时间转 UTC 文本，保留空值 |
| D14 | [EvidenceSubjectRow](../../backend/src/main/java/com/fams/inventory/SelectionViews.java)、[DifferenceSubjectRow](../../backend/src/main/java/com/fams/inventory/SelectionViews.java) | 保留并补测 | 保留两个不可变记录的紧凑构造器。差异列表独有 client_event_id，三个历史列表都要区分 null 和空数组。已补防御性复制和序列化测试 |
| D15 | [LossController.retry](../../backend/src/main/java/com/fams/loss/LossController.java)、[RepairCollaborationController.retry](../../backend/src/main/java/com/fams/repair/RepairCollaborationController.java) | 已复用 | LockRetry 将锁争用限制在原单次重试，其他失败直接上抛 |
| D16 | [LossErrorHandler.failure](../../backend/src/main/java/com/fams/loss/LossErrorHandler.java)、[LossErrorHandler.asset](../../backend/src/main/java/com/fams/loss/LossErrorHandler.java)、[LossErrorHandler.repair](../../backend/src/main/java/com/fams/loss/LossErrorHandler.java)、[LossErrorHandler.factorySource](../../backend/src/main/java/com/fams/loss/LossErrorHandler.java)、[LossErrorHandler.returned](../../backend/src/main/java/com/fams/loss/LossErrorHandler.java)、[LossErrorHandler.transfer](../../backend/src/main/java/com/fams/loss/LossErrorHandler.java) | 已复用 | LossErrorHandler.reject 统一映射领域状态和日志，保留 Spring 异常类型 |
| D17 | [LossErrorHandler.response](../../backend/src/main/java/com/fams/loss/LossErrorHandler.java)、[RepairErrorHandler.response](../../backend/src/main/java/com/fams/repair/RepairErrorHandler.java) | 已复用 | ErrorResponses 复用携带字段错误的响应，保留领域错误码 |
| D18 | [LossPayloads.fingerprint](../../backend/src/main/java/com/fams/loss/LossPayloads.java)、[RepairFactoryPayloads.fingerprint](../../backend/src/main/java/com/fams/repair/RepairFactoryPayloads.java) | 已复用 | StoredFingerprint.fingerprintV1 复用 F1 编码，原领域静态入口仍可调用 |
| D19 | [LossPayloads.canonical](../../backend/src/main/java/com/fams/loss/LossPayloads.java)、[RepairFactoryPayloads.canonical](../../backend/src/main/java/com/fams/repair/RepairFactoryPayloads.java) | 已复用 | F1 规范化只保留一份，对象属性排序，数组顺序不变 |
| D20 | [LossPhotoController.upload](../../backend/src/main/java/com/fams/loss/LossPhotoController.java)、[RepairPhotoController.upload](../../backend/src/main/java/com/fams/repair/RepairPhotoController.java) | 已复用 | AttachmentHttp.upload 统一文件流生命周期，调用前仍先获取身份 |
| D21 | [LossPhotoController.content](../../backend/src/main/java/com/fams/loss/LossPhotoController.java)、[RepairPhotoController.content](../../backend/src/main/java/com/fams/repair/RepairPhotoController.java) | 已复用 | AttachmentHttp.download 集中下载头和禁止缓存策略，每次读取一次字节副本 |
| D22 | [LossReadRepository.hasLockedAssetBusinessLock](../../backend/src/main/java/com/fams/loss/LossReadRepository.java)、[ScrapInitialRepository.lockHasOpenAssetBusiness](../../backend/src/main/java/com/fams/scrap/ScrapInitialRepository.java) | 已复用 | AssetBusinessLocks.lockOpen 复用开放锁查询，覆盖报失、期初报废及申领 |
| D23 | [LossService.photoTime](../../backend/src/main/java/com/fams/loss/LossService.java)、[RepairService.wireTime](../../backend/src/main/java/com/fams/repair/RepairService.java) | 已复用 | JdbcTimes.snapshotValue 保留已序列化值，仅转换两种 JDBC 时间类型 |
| D24 | [AssetCategoryService.lockNumberingConfiguration](../../backend/src/main/java/com/fams/masterdata/AssetCategoryService.java)、[NumberingRuleService.lockConfiguration](../../backend/src/main/java/com/fams/masterdata/NumberingRuleService.java) | 已复用 | NumberingRuleRepository.requireConfigurationLock 统一编号配置锁及冲突处理 |
| D25 | [IdentityMasterDataService.audit](../../backend/src/main/java/com/fams/masterdata/IdentityMasterDataService.java)、[NumberingRuleService.audit](../../backend/src/main/java/com/fams/masterdata/NumberingRuleService.java) | 已复用 | MasterDataAudit 统一审计持久化，编号、组织与目录仍各自处理受影响行数 |
| D26 | [NewManufacturerRow](../../backend/src/main/java/com/fams/masterdata/ManufacturerRow.java)、[NewWarehouseRow](../../backend/src/main/java/com/fams/masterdata/WarehouseRow.java) | 已复用 | NewCatalogRow 共用新增对象字段和生成键，保留厂商与仓库各自的 MyBatis 参数类型 |
| D27 | [MessageController.rejection](../../backend/src/main/java/com/fams/reminder/MessageController.java)、[ReminderFollowupController.rejection](../../backend/src/main/java/com/fams/reminder/ReminderFollowupController.java)、[WechatSubscriptionController.rejection](../../backend/src/main/java/com/fams/reminder/WechatSubscriptionController.java)、[ScrapController.repairRejection](../../backend/src/main/java/com/fams/scrap/ScrapController.java)、[ScrapController.lossRejection](../../backend/src/main/java/com/fams/scrap/ScrapController.java) | 已复用 | ErrorResponses 统一消息、跟进、订阅及报废失败映射 |
| D28 | [ReminderScanRepository.enabledAccountForEmployee](../../backend/src/main/java/com/fams/reminder/ReminderScanRepository.java)、[RequisitionHandoverRepository.receiverAccount](../../backend/src/main/java/com/fams/requisition/RequisitionHandoverRepository.java) | 已复用 | AccountQueries 统一有效员工账号查询，未引入额外锁 |
| D29 | [RepairFactoryReplacementRepository.instant](../../backend/src/main/java/com/fams/repair/RepairFactoryReplacementRepository.java)、[ScrapFollowUpRepository.instant](../../backend/src/main/java/com/fams/scrap/ScrapFollowUpRepository.java)、[ScrapReviewRepository.instant](../../backend/src/main/java/com/fams/scrap/ScrapReviewRepository.java) | 已复用 | JdbcTimes.requiredInstant 对必填时间保持 SQLException 语义 |
| D30 | [RepairFactoryRoundRepository.instant](../../backend/src/main/java/com/fams/repair/RepairFactoryRoundRepository.java)、[RepairFactoryScopeRepository.instant](../../backend/src/main/java/com/fams/repair/RepairFactoryScopeRepository.java) | 已复用 | JdbcTimes.nullableInstant 区分可空时刻和必填时刻 |
| D31 | [RepairFactoryService.save](../../backend/src/main/java/com/fams/repair/RepairFactoryService.java)、[RepairService.saveReceipt](../../backend/src/main/java/com/fams/repair/RepairService.java) | 已复用 | RepairWorkflowWrites.receipt 统一维修及返厂原始回执写入，保持毫秒精度 |
| D32 | [RepairFactoryService.todo](../../backend/src/main/java/com/fams/repair/RepairFactoryService.java)、[RepairService.todo](../../backend/src/main/java/com/fams/repair/RepairService.java) | 已复用 | RepairWorkflowWrites.todo 统一维修待办，保留角色池与指定处理人 |
| D33 | [AssetMovementReportService.valid](../../backend/src/main/java/com/fams/report/AssetMovementReportService.java)、[OperationsReportController.validWindow](../../backend/src/main/java/com/fams/report/OperationsReportController.java) | 已复用 | ReportWindow 统一半开日期区间、数据库年份与 366 天边界 |
| D34 | [ScrapController.repairLoanRejection](../../backend/src/main/java/com/fams/scrap/ScrapController.java)、[ScrapController.loanRejection](../../backend/src/main/java/com/fams/scrap/ScrapController.java) | 已复用 | ErrorResponses 统一借用及维修借用冲突响应，状态码保持 409 |
