# AGENTS.md

## 项目入口

- 先读 `DESIGN-HANDOFF.md`；它是项目阶段、当前进度和下一步的唯一现役入口。
- 第 1～5 步完成，第 6 步进行中。执行依据为[开发计划 V1.2](docs/superpowers/plans/2026-09-12-fams-stage6-development-plan.md)。开工先核对 `git status --short --branch` 和 `git worktree list`，按交接入口识别主线、当前工作区与已交付候选。
- 远端为用户指定的 `https://github.com/LiXuD/fams-manage.git`。远端协作设置和 CI 依 D6-01B/03B 验收。2026-12-04 用户授权 AI 自主完成开发和开发验收。真实短信、微信、真机和业务人员功能验证在功能开发完成后安排，均按实际证据记录。
- 开发任务以计划 §四.5 的 D6-01～D6-27 及其必需子任务台账为唯一进度明细；每次任务开始、受阻、验证及验收时同步更新状态、证据和 §六 执行记录，交接入口只维护阶段与下一步。所有必需开发子任务都须通过相应检查，才能将父任务记为 DEV_VERIFIED。开发验收由 AI 自审并保留证据，阶段内无需指定其他核验或复核人员。
- Git 提交必须遵守计划 §四.4：`<type>(<scope>): <summary>`，空行后写背景/动机/主要变化正文，再空行写各占一行的 `Agent-Task`、`Agent-Model`、`Agent-Decision`、`Agent-Limitation`。字段均必填；模型必须真实，无法核实写“无法核实”；无局限写“无”。本地 hook、CI 和最终合并提交均按计划校验，尚未配置不得声称已生效。
- 不恢复15～22人招募或R0/R1/R2测试方案；流程体验优化留到上线后的二期、三期。第6步执行契约、权限、并发、恢复检查及开发性能冒烟；完整接口、性能、安全专项与正式验收属于第7步QA。
- 需求以 `docs/superpowers/specs/2026-09-03-fixed-asset-product-design.md` 的 PRD V1.5 为准；页面流程以 IA D0.2 为准；视觉基线为 D0.4。
- 所有 shell 命令使用 `rtk` 前缀。历史计划和评审只作证据，不从其中恢复已完成任务。

## 核心原则

1. **Think Before Coding** — 不确定就问，不要假设
2. **Simplicity First** — 最小代码解决问题，不造轮子
3. **Surgical Changes** — 只改必须改的，匹配已有风格
4. **Goal-Driven** — 定义可验证的成功标准

<!-- gitnexus:start -->
# GitNexus — Code Intelligence

This project is indexed by GitNexus as **fams-manage** (24028 symbols, 58404 relationships, 300 execution flows). Use the GitNexus MCP tools to understand code, assess impact, and navigate safely.

> Index stale? Run `node .gitnexus/run.cjs analyze` from the project root — it auto-selects an available runner. No `.gitnexus/run.cjs` yet? `npx gitnexus analyze` (npm 11 crash → `npm i -g gitnexus`; #1939).

## Always Do

- **MUST run impact analysis before editing any symbol.** Before modifying a function, class, or method, run `impact({target: "symbolName", direction: "upstream"})` and report the blast radius (direct callers, affected processes, risk level) to the user.
- **MUST run `detect_changes()` before committing** to verify your changes only affect expected symbols and execution flows. For regression review, compare against the default branch: `detect_changes({scope: "compare", base_ref: "main"})`.
- **MUST warn the user** if impact analysis returns HIGH or CRITICAL risk before proceeding with edits.
- When exploring unfamiliar code, use `query({search_query: "concept"})` to find execution flows instead of grepping. It returns process-grouped results ranked by relevance.
- When you need full context on a specific symbol — callers, callees, which execution flows it participates in — use `context({name: "symbolName"})`.
- For security review, `explain({target: "fileOrSymbol"})` lists taint findings (source→sink flows; needs `analyze --pdg`).

## Never Do

- NEVER edit a function, class, or method without first running `impact` on it.
- NEVER ignore HIGH or CRITICAL risk warnings from impact analysis.
- NEVER rename symbols with find-and-replace — use `rename` which understands the call graph.
- NEVER commit changes without running `detect_changes()` to check affected scope.

## Resources

| Resource | Use for |
|----------|---------|
| `gitnexus://repo/fams-manage/context` | Codebase overview, check index freshness |
| `gitnexus://repo/fams-manage/clusters` | All functional areas |
| `gitnexus://repo/fams-manage/processes` | All execution flows |
| `gitnexus://repo/fams-manage/process/{name}` | Step-by-step execution trace |

## CLI

| Task | Read this skill file |
|------|---------------------|
| Understand architecture / "How does X work?" | `.claude/skills/gitnexus/gitnexus-exploring/SKILL.md` |
| Blast radius / "What breaks if I change X?" | `.claude/skills/gitnexus/gitnexus-impact-analysis/SKILL.md` |
| Trace bugs / "Why is X failing?" | `.claude/skills/gitnexus/gitnexus-debugging/SKILL.md` |
| Rename / extract / split / refactor | `.claude/skills/gitnexus/gitnexus-refactoring/SKILL.md` |
| Tools, resources, schema reference | `.claude/skills/gitnexus/gitnexus-guide/SKILL.md` |
| Index, status, clean, wiki CLI commands | `.claude/skills/gitnexus/gitnexus-cli/SKILL.md` |

<!-- gitnexus:end -->
