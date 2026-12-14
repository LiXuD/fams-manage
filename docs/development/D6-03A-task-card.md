# D6-03A task card — 本地统一检查

## 任务身份与目标

- **ID：** D6-03A 本地统一检查。
- **目标：** 在 D6-02 已验证的契约、运行组合和首批设计包上，建立可重复的本地 Compose 环境与单一质量入口，使 G1 业务编码从第一笔提交起受到明确、可失败的静态、架构、覆盖率、依赖、密钥、契约漂移和指标暴露规则约束。
- **状态：** `DEV_VERIFIED`（2026-09-21；用户本人复核全项 `PASS`，签署记录提交上的完整门禁退出 0）。
- **分支 / 基线：** `feat/D6-03A-local-quality-gate`；`5676bd9823e27ef65988568acd940a7532ab82b7`。
- **前置条件：** D6-01A、D6-02A、D6-02B、D6-02C 均为 `DEV_VERIFIED`；D6-01B 不阻塞本地任务。
- **规模：** M；只交付本地开发环境与质量门禁，不实现业务功能。

## 已批准范围

1. 建立项目级 Compose：复用 D6-02B 已冻结的 MySQL 8.4.11 摘要，提供健康检查、隔离名称、持久卷、明确端口和可重复启动/销毁入口；应用只承载现有契约/兼容性探针。
2. 为现有 Java 21 后端固定 Checkstyle、SpotBugs、ArchUnit 与 JaCoCo 版本和规则；禁止模块循环、跨模块 Mapper 访问和 Controller 事务边界，并为规则建立可证明会失败的负例。
3. 为当前共享 TypeScript 及后续 PC、原生微信小程序源目录固定 ESLint 与 TypeScript 检查；不存在的产品目录不冒充已构建，新增目录后必须自动纳入。
4. 固定依赖、密钥、生成产物和契约漂移检查的实际工具版本、作用范围及失败等级；已有 D6-01A、D6-02A/B/C 门禁必须保留。
5. 接入 Actuator/Micrometer；指标只在本地 Compose 的回环绑定管理端口暴露，业务端口不得公开指标，健康与指标边界需由真实 HTTP 断言证明。
6. 先测量当前有效源码的行/分支覆盖率，再冻结不高于实测值的初始阻断阈值；生成代码、配置类或其他排除项必须逐项说明，不能用覆盖率代替权限、状态、事务、恢复和幂等用例。

## 明确排除

- 不创建登录、基础资料、资产或入库业务实现，不创建 PC 页面或小程序页面。
- 不创建产品表或伪造产品迁移通过；`db/migration/product` 与 D6-02B 探针迁移继续隔离，未来共享迁移只允许前向追加。
- 不配置远端 GitHub Actions、分支保护或 `required-ci`；这些属于 D6-03B，并受 D6-01B 外部权限约束。
- 不把本地 Compose、静态工具或探针 HTTP 结果写成 QA、生产或业务验收通过。

## 实施与验证顺序

1. 为统一验证器的必需文件、固定版本、失败传播、清理和负例行为先建立可复现 RED。
2. 以最小配置接入各工具，逐项取得 GREEN；任何不兼容都记录证据后再选择等价替代，不静默删项。
3. 运行 JaCoCo 报告并记录当前源码分母、生成代码排除及实测行/分支覆盖率，再确定初始阈值。
4. 在干净 Compose 项目中启动 MySQL 与现有后端，验证迁移、健康、受限指标、重启和同卷恢复，最后精确清理本任务容器、网络和卷。
5. 从统一入口复跑 D6-01A 与 D6-02A/B/C 保留门禁、Java/TypeScript 质量检查、依赖/密钥/产物检查和 `git diff --check`。

## 基线证据

- 新工作树首次运行 `scripts/verify-d6-02c.py` 时，D6-02A 保留门禁因 `tools/git/node_modules/.bin/commitlint` 不存在而退出 1；这是新工作树缺少锁定开发依赖，不是产品逻辑失败。
- 执行根目录及 `tools/git` 的锁文件安装后，同一完整入口在固定 Java 21、Node 24.18.0、npm 11.16.0 环境退出 0：81 个 D6-02C 单元测试、102 个 operation / 162 个示例、Java 163 / TypeScript 159 个生成文件、D6-02A/B 保留门禁及差异检查全部通过，生成目录已清理。

## 已完成实现与送审证据

- `compose.yaml` 固定 MySQL 8.4.11 摘要、回环端口、健康检查、运行时必填凭据和命名卷；统一入口使用随机项目名/端口，验证首次与重复启动、应用重启、数据库同卷重启及精确清理。
- Java `quality` profile 固定 Enforcer、Surefire 显式 Mockito agent、Checkstyle、SpotBugs、ArchUnit 和 JaCoCo；顶层模块循环、跨模块 Mapper 访问及 Controller 事务均有故意失败夹具。
- TypeScript 根工作区固定 ESLint 10.10.0、`@eslint/js` 10.0.1、typescript-eslint 8.70.0，并覆盖当前共享类型和未来 PC/小程序源路径；临时负例必须同时被 `no-unused-vars`、`no-explicit-any` 拒绝。
- 当前手写 Java 实测行覆盖 77/101（76.24%）、分支 6/8（75.00%），初始阻断阈值均为 75%；仅排除由权威 OpenAPI 生成并由确定性门禁另验的 Java 包。
- Actuator/Micrometer 只在 `127.0.0.1` 独立管理端口暴露 health/prometheus；真实 HTTP 证明业务端口 metrics 404、管理 health UP 且无详情、Prometheus 有 JVM 指标，`lsof` 证明回环监听。
- 实现候选 `a6b4a56` 的首轮完整入口退出 0：D6-01A 与 D6-02A/B/C 保留门禁、23 个 Java 测试 0 skipped、Checkstyle/SpotBugs 0、覆盖率、TS lint/typecheck/负例、高危 npm audit 0 finding、指标、应用/数据库重启和清理全部通过，共 77 项阻断观察。
- `c72db1c` 又将 28 个验证器单元测试纳入统一阻断入口；详细版本、范围、排除、修复轮次和边界见 [D6-03A 本地统一质量门禁证据](D6-03A-local-quality-gate.md)。送审 HEAD 仍须完整复跑。
- 用户本人已对固定送审 SHA `1d9852670e11189a7a85eca0b670eca93072b80c` 完成复核：范围符合、质量规则与负例、Compose/指标与恢复及总评均为 `PASS`，问题清单为“无”。签署记录提交上的完整门禁通过前，本任务仍保持 `IN_REVIEW`，不自授 `DEV_VERIFIED`。
- 签署记录提交 `22b45e68d6e58438f5e86adc5e3d8b729e4cfc89` 上的完整统一入口退出 0：84 项阻断观察、28 个验证器测试、23 个 Java 测试、Checkstyle/SpotBugs、行/分支覆盖率、TypeScript 与负例、高危依赖审计、受限指标、应用/数据库恢复和精确清理全部通过；据此关闭为 `DEV_VERIFIED`。

## 数据、回滚与恢复边界

- Compose 只使用任务专属项目名、容器、网络和卷；清理目标必须精确，不操作其他 Docker 资源。
- D6-03A 不发布产品迁移，因此没有产品数据变更；探针库可由 Compose 重建，持久卷恢复只证明开发环境重启路径。
- 未共享分支上的配置按功能提交逆序回退；已冻结的 D6-02B 版本和迁移文件不得被改写。
- 远端 CI、真实业务权限/事务、备份恢复演练、QA 和生产均保持未验证。

## 关闭条件

1. 全部候选工具版本、规则、范围、排除依据、失败等级和实测覆盖率阈值记录在任务产物中。
2. 统一入口在干净环境退出 0；至少一个故意违反 Java 静态/架构规则和一个违反 TypeScript 规则的临时负例被拒绝，随后清除。
3. Compose 首次启动、重复启动、应用/数据库重启、迁移和受限指标 HTTP 检查通过，且任务资源精确清理。
4. D6-01A 与 D6-02A/B/C 保留门禁全部通过；不存在跳过、取消或未运行被汇总成成功。
5. 非实施者完成任务级规格与质量复核；控制器对 reviewed HEAD 完整复跑后才可写 `DEV_VERIFIED`。

## 2026-11-18 后继页面候选的门禁交接

历史 D6-03A 已验证证据保留，后继固定 `ea93e29` 和 `e878a7f` 均在 npm 高危审计退出 1，不能据此宣称当前开发 HEAD 全量通过。`e878a7f` 与 `7d92dc0` 文件树一致；Java 553 项、Web 267 项、小程序 347 项、类型/lint/双端构建通过，Checkstyle/SpotBugs 均为 0，行覆盖率 93.01%、分支 75.81%。审计之后的通用同卷恢复未执行，最终 Compose 清理和干净工作树后检通过。

当时 `ea13045` 只完成定向验证。原始日志保存在对应隔离工作树的 `output/`，详见[证据摘要](evidence/stage6-handoff-20261118.json)及[历史交接](2026-11-18-current-progress-handoff.md)。后续 picomatch 审计阻断的解决记录见[开发计划 §四.5](../superpowers/plans/2026-09-12-fams-stage6-development-plan.md#5-里程碑与任务台账)。固定产品的[开发门禁](D6-26-coverage.md#固定候选开发门禁)与[主线 CI](../superpowers/plans/2026-09-12-fams-stage6-development-plan.md#2-当前检查点)分别核对。
