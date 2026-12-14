# FAMS 项目协作规则

## 开工前

1. 涉及阶段、候选、开发、评审或交接时，先读 [DESIGN-HANDOFF.md](DESIGN-HANDOFF.md)。分支、版本和完成度以现有证据为准。
2. 所有 shell 命令使用 `rtk` 前缀，原始输出用 `rtk proxy`。依赖仓库状态或准备写入时，在根目录核对以下信息，保留他人改动。

   ```sh
   rtk git status --short --branch
   rtk git worktree list
   rtk git remote -v
   rtk git rev-parse HEAD
   ```

3. 主线为 `main`，指定远端为 `https://github.com/LiXuD/fams-manage.git`。先确认当前工作树与任务归属。旧分支名、历史交接和本地远端跟踪引用都不能证明远端现状。
4. 续接开发时，从[开发计划 §四.5](docs/superpowers/plans/2026-09-12-fams-stage6-development-plan.md#5-里程碑与任务台账)选取任务，核对必需子项、依赖、任务卡和证据。历史计划和旧评审仅供追溯，不据此恢复已完成任务。

## 范围与实现

- 需求以 [PRD V1.5](docs/superpowers/specs/2026-09-03-fixed-asset-product-design.md) 为准，流程看 [IA D0.2](docs/superpowers/specs/2026-09-06-fixed-asset-ia-interaction-design.md)，视觉看 [D0.4](docs/superpowers/designs/2026-09-06-fams-ui/HANDOFF-D0.4.md)。其余材料查[文档索引](docs/README.md)。
- 先明确可验证的结果，针对一个业务边界做最小改动，沿用现有实现与风格。事实不清先查源码与证据，仍有影响范围或验收的歧义再向用户确认。默认顺序实施，未经授权不并行派发。
- 改接口先核对 [OpenAPI](contracts/fams-core-v1.yaml) 和双端调用方，通过生成流程更新类型。数据库使用前向迁移，保留既有版本和历史数据。
- 用户决定范围、阶段切换、业务验收和合并。按 2026-12-04 授权，AI 自主完成开发与开发自验，保留证据，不另设开发复核人。不得代签业务验收。
- 第 5 步仅核对设计覆盖，不恢复 15～22 人招募或 R0/R1/R2 方案。流程体验优化留到上线后的二期、三期。

## GitNexus

- 用 `list_repos` 按工作树绝对路径选择索引，核对 `lastCommit` 和 `HEAD`。不要按仓库简称猜测。索引过期时，若有本地入口，运行 `rtk proxy node .gitnexus/run.cjs analyze --index-only`。新克隆无入口时使用 `rtk proxy npx gitnexus analyze --index-only`。
- 探索陌生代码用 `query({search_query: "业务概念"})`，查调用方和执行流程用 `context({name: "符号名"})`。安全审查可在有 PDG 索引时用 `explain`。结果须与当前源码及实际验证相互印证。
- **修改函数、类或方法前必须先执行** `impact({target: "符号名", direction: "upstream"})`，向用户报告直接调用方、受影响流程与风险等级。遇到 HIGH 或 CRITICAL 必须在修改前明确警告。无结果不能当作低风险。
- 符号改名使用 `rename`，禁止全局文本替换。**提交前必须运行** `detect_changes({scope: "all"})`，确认变更范围与预期一致。分支回归对比使用 `detect_changes({scope: "compare", base_ref: "main"})`。

## 验证与交接

- 环境、构建和门禁见 [README](README.md#开发验证)。第 6 步按改动核验契约、权限及拒绝路径、并发、恢复和开发性能冒烟。涉及业务写入时核对实际 HTTP、数据库结果和相关客户端行为。完整接口、性能、安全专项与正式验收归第 7 步 QA。
- 开发任务开始、受阻、验证或验收时同步更新计划 §四.5 与 [§六执行记录](docs/superpowers/plans/2026-09-12-fams-stage6-development-plan.md#3-执行记录)。记录候选、环境、命令、退出码、脱敏证据、限制和恢复动作。具体过程放任务卡，阶段或下一步变化才改根交接页。
- 全部必需开发子项通过后，父项才可记 `DEV_VERIFIED`。按[交接单](docs/development/D6-27-handoff.md)另记开发完成后的真实短信、微信、存储、真机和业务人员验证。区分替身、实测、失败、跳过、未执行及签收。
- 本地 hook、远端 `required-ci` 和分支保护分别核验，按 D6-01B/03B 记录实际结果。旧候选的成功不转移给新提交。勿提交密钥、运行栈身份文件、原始业务数据或未脱敏日志。

## 提交

遵守[计划 §四.4](docs/superpowers/plans/2026-09-12-fams-stage6-development-plan.md#4-git-commit-强制格式)，包括最终合并提交。标题为 `<type>(<scope>): <summary>`，空一行写背景、动机和主要变化，再空一行依次写四个必填字段，每项独占一行。

- `Agent-Task` 填任务编号或原始请求。
- `Agent-Model` 填真实模型，无法核实时写“无法核实”。
- `Agent-Decision` 说明关键决策及理由。
- `Agent-Limitation` 说明局限和遗留事项，没有则写“无”。
