# FAMS 阶段交接

**2026-12-14 · 第 6 步交接中。** 内部功能开发和开发自验已完成。主线 `main` 已在 `6636235e` 合入整改与交接材料。产品候选 `2ae87389` 通过[本地开发门禁](docs/development/D6-26-coverage.md#固定候选开发门禁)，合并提交的[远端 CI](https://github.com/LiXuD/fams-manage/actions/runs/49198191349) 失败。正式 QA、业务签收和生产验收尚未完成。

## 接手顺序

1. 核对当前分支、工作树及提交。按[开发计划检查点](docs/superpowers/plans/2026-09-12-fams-stage6-development-plan.md#2-当前检查点)区分产品候选、验证工具与主线合并提交。先排查 Maven 下载和 OpenAPI 兼容性，再核验修复提交的 CI。
2. 按 [D6-27 交接单](docs/development/D6-27-handoff.md)准备独立 QA 环境、隔离数据和恢复点，确认实际受测版本。分别安排存储、微信、短信、真机交接及弱网回执联调。
3. 业务人员按[验证表](docs/development/D6-27-business-verification.csv)记录实际结果、缺陷和复验。用户确认阶段切换后进入正式 QA。

开发状态只查[计划 §四.5 的父子任务台账](docs/superpowers/plans/2026-09-12-fams-stage6-development-plan.md#5-里程碑与任务台账)。环境与启动见 [README](README.md)，设计、契约及历史证据见[文档索引](docs/README.md)。

## 八步开发流程

| 步骤 | 阶段 | 英文 | 阶段目标 | 当前状态 | 依据 / 下一步 |
|---:|---|---|---|---|---|
| 1 | 用户研究与立项 | Discovery | 市场与用户洞察，验证问题是否存在 | `COMPLETED` | 项目决策已确认 |
| 2 | 需求定义与产品规划 | Define | 锁定目标用户、核心场景与 MVP 范围 | `COMPLETED` | [PRD V1.5](docs/superpowers/specs/2026-09-03-fixed-asset-product-design.md) |
| 3 | 信息架构与交互设计 | Design | 流程、页面结构与交互原型 | `COMPLETED` | [IA D0.2](docs/superpowers/specs/2026-09-06-fixed-asset-ia-interaction-design.md) |
| 4 | 视觉设计与规范 | UI | 视觉风格、组件库与设计系统 | `COMPLETED` | [D0.4 设计交接](docs/superpowers/designs/2026-09-06-fams-ui/HANDOFF-D0.4.md) |
| 5 | 原型验证与可用性测试 | Validate | 核对设计稿是否覆盖功能设计文档 | `COMPLETED` | [轻量功能覆盖验证](docs/superpowers/specs/2026-09-11-fams-prototype-validation-usability-test.md)通过 |
| 6 | 技术开发与实现 | Develop | 实现、联调、开发自验与交接 | `IN_PROGRESS` | 处理主线 CI 失败并推进 D6-27 |
| 7 | 测试与质量保障 | QA | 完整接口、性能、安全、恢复及正式验收 | `NOT_STARTED` | 待环境和交接确认 |
| 8 | 灰度发布与上线运营 | Launch | 灰度、监控与持续迭代 | `NOT_STARTED` | 待 QA 与上线审批 |

第 5 步只核对[设计覆盖](docs/superpowers/specs/2026-09-11-fams-usability-test-matrix.csv)。第 6 步使用开发适配器和模拟器的结果仅证明相应内部行为。真实渠道、设备、业务签收和生产验收分别留证。
