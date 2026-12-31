# FAMS 文档索引

先读[阶段交接](../DESIGN-HANDOFF.md)确定下一步。搭建环境请看[根目录 README](../README.md#环境准备)。

## 按任务查资料

| 要解决的问题 | 从这里开始 |
|---|---|
| 一期做什么，验收什么 | [PRD V1.5](superpowers/specs/2026-09-03-fixed-asset-product-design.md) 的业务规则与 §19 验收项 |
| 页面和流程如何对应 | [IA D0.2](superpowers/specs/2026-09-06-fixed-asset-ia-interaction-design.md)、[交互原型](superpowers/prototypes/2026-09-06-fixed-asset/README.md)、[D0.4 视觉交接](superpowers/designs/2026-09-06-fams-ui/HANDOFF-D0.4.md) |
| 小程序页面按什么标准改 | [小程序页面视觉重构设计规范](superpowers/designs/2026-12-31-miniprogram-ui-restyle-standard.md) |
| 第 5 步核对了什么 | [设计覆盖结论](superpowers/specs/2026-09-11-fams-prototype-validation-usability-test.md)和[功能映射](superpowers/specs/2026-09-11-fams-usability-test-matrix.csv)，范围限于设计 |
| 开发任务还有哪些依赖 | [开发计划 §四.5](superpowers/plans/2026-09-12-fams-stage6-development-plan.md#5-里程碑与任务台账)的父子任务表，版本和执行记录见[§六](superpowers/plans/2026-09-12-fams-stage6-development-plan.md#2-当前检查点) |
| 接口、权限与数据如何实现 | [OpenAPI 契约](../contracts/fams-core-v1.yaml)、[权限与错误设计](development/D6-02C-permission-error-contract.md)、[领域设计](development/D6-02C-domain-data-design.md)、[版本化迁移](../backend/src/main/resources/db/migration/d6_04/) |
| 如何复查 Java 方法 | [第六批全后端分支](development/2026-12-27-java-backend-branches.md)、[第五批 120 个未覆盖分支](development/2026-12-26-java-coverage.md)、[第四批 45 个高分支方法](development/2026-12-24-java-branch-review.md)、[第三批 80 项整改对照](development/2026-12-20-java-method-review.md)、[第二批盘点与维修](development/2026-12-20-java-inventory-review.md)、[首次全量审查](development/2026-12-19-java-review.md)及 [JDK 21 方法清单工具](../tools/quality/MethodAudit.java) |
| 如何追溯一次验收 | 在[开发追溯矩阵](development/traceability-matrix.csv)查 AC 编号，沿页面、流程、接口、测试和证据定位，再按 [D6-26](development/D6-26-coverage.md#固定候选开发门禁) 核对版本与覆盖范围 |
| 如何复现样本或准备验收 | [D6-27 交接单](development/D6-27-handoff.md)含隔离环境、造数、负载和恢复步骤。业务人员另存[业务验证表](development/D6-27-business-verification.csv)，按实测填写 |

## 历史记录的使用范围

- [开发记录](development/)中的任务卡、送审包和日期快照保留当时的分支、阻断和复核证据。旧文中的“待审”“下一步”只对该批次有效。任务状态统一在开发计划维护。
- 前端结构与布局按 `ARCH-*`、`UI-*` 查找。后端按 [JAVA 系列总结](development/JAVA-18-series-closeout-summary.md)、`CONV-*` 和[持久层整改](development/2026-11-25-backend-persistence-remediation.md)查找。专项工作单不自动进入开发排期。
- [早期模型分析](../FIXED_ASSET_SYSTEM_DESIGN.md)用于理解旧系统。历史评审、[设计归档](superpowers/designs/2026-09-06-fams-ui/archive/README.md)及[分支整合记录](development/2026-11-18-branch-consolidation.md)用于追溯决策。
- 共用证据见 [evidence](development/evidence/) 和矩阵明确引用的已跟踪文件。[文件分类清单](development/file-classification-manifest.md)说明本机日志、截图和凭证的边界。只保存在本机的路径不随克隆提供。
