# D6-27 开发候选交接

内部功能开发和开发自验已完成，D6-26 已按开发模式关闭。当前具备提交业务验证的条件。正式 QA 环境和资源尚未确认，签收待办。状态见[现役台账](../superpowers/plans/2026-09-12-fams-stage6-development-plan.md#5-里程碑与任务台账)。

## 2026-12-19 双端响应兼容性

交接时固定包含契约修复 `362d3c53` 和 Vite 补丁 `d96ef085` 的版本，先部署后端，再同步 Web 和小程序。记录三端实际 SHA 和对应 [CI](https://github.com/LiXuD/fams-manage/actions/workflows/required-ci.yml)。[之前的失败记录](../superpowers/plans/2026-09-12-fams-stage6-development-plan.md#2026-12-14-主线交接与远端检查)保留追溯。反向代理须透传 `Accept`，保留 `Vary: Accept`。

| 范围 | 默认 application/json | 显式 Accept 为 application/vnd.fams.v1.1+json |
|---|---|---|
| 消息列表及已读 | 列表、总数和未读数排除 RESULT，调拨父类型为空串。直接读 RESULT 返回 404 | 支持 RESULT 和 TRANSFER，按当前账号及原单关系核验 |
| 返厂详情和写入回执 | 无费用授权时省略 costSummary 和 costPolicy，申请原因显示“已隐藏”，申请依据为空对象 | 未授权的费用摘要、策略、申请原因和依据为 null |
| 返厂运营报表 | 无 REPAIR_COST 时返回 403，避免把隐藏轮数解释为零 | 未授权的确认轮数和费用为 null，可读取其他获准字段。已授权的零元与未确认费用分开 |

新版双端只对列明的 31 个操作协商成功响应。CSV、附件下载、请求体、会话、幂等键与数据库结构不变。外部客户端若依赖中间版本 `fb3ed1ed` 的 RESULT 或未授权报表视图，也要显式请求扩展格式。如需撤回响应变更，以 `5788de74` 的三端行为为参考，保留 Vite 安全补丁。复测权限、分页及原键重放，重新记录历史兼容差异，不回滚业务库。

## 版本与验证顺序

- 复演 12 月 13 日的历史全量门禁时选用 `2ae87389ae2e35e995c625dd8dc6cec26a9c1aa8`。完整门禁和验证范围见[开发覆盖记录](D6-26-coverage.md#固定候选开发门禁)，证据摘要见[清单](../../output/d6-26/2026-12-13-2ae87389/manifest.json)。
- 造数、负载、矩阵检查及证据取 `46637dae89eb267fc14af13f239516ea9e4edac2` 或包含它的本次交接版本。该历史工具版本的产品端与依赖锁和原候选一致。下面的完整门禁在产品候选执行，造数与恢复命令在含工具修正的开发工作树执行。
- 业务人员可按[业务验证表](D6-27-business-verification.csv)逐项核对。预期结果来自 PRD V1.5 §19。另存工作副本，填写实际受测版本、环境、角色及脱敏样本，区分通过、未通过和未执行。失败时附证据、问题编号与复验结果。表中未预填任何实际结论或签收。
- 外部联调按 D6-09B 的实际服务和存储、D6-10B 的微信绑定与短信、D6-12B 的实机交接、D6-17C 的弱网及回执、D6-24D 的真实通道触达分别留证。准备受控账号、AppID、HTTPS、模板、测试设备和允许接收消息的号码。开发数据及凭证不得复用为生产数据。
- 独立 QA 环境就绪后校对部署版本、隔离库和附件存储、参数、角色、时间基线和回滚点，再执行正式接口、性能、安全、恢复及业务验收。远端 CI、业务签收、正式 QA、上线审批和生产验收分别记录。

## 环境与样本

使用 Java 21、Node 24.18.0、npm 11.16.0、Python 3.12、Docker、本机 Chrome。MySQL 8.4.11 和 ClamAV 使用项目脚本的固定镜像。构造数据只用于隔离开发栈。不要复用正式身份、外部通知凭证或生产存储。保留实际提交号、工具版本、时区、配置摘要、命令、退出码和脱敏结果。开发样本曾并行运行产品构建，延迟受本机负载影响。

在干净的候选工作树根目录先运行完整产品门禁。开始前确认 `backend/target` 和 `packages/api-types/target` 不存在。另用包含 `46637dae` 工具修正的交接版本启动可丢弃运行栈。将以下命令中的私有目录设为仓库外受限路径。

```sh
rtk git rev-parse HEAD
rtk git status --short --branch
rtk proxy npm ci --no-audit --no-fund
rtk proxy python3 -u scripts/verify-product-development.py
```

在启动终端选择空闲端口，运行以下命令，记下打印的私有目录。

```sh
PRIVATE="$(rtk proxy mktemp -d)" || exit 1
rtk proxy printf '%s\n' "$PRIVATE"
rtk proxy npm ci --no-audit --no-fund
rtk proxy python3 scripts/test_d6_27_stack.py
rtk proxy ./mvnw -pl backend -DskipTests package
rtk proxy env FAMS_ARCH_NODE_BIN="$(rtk proxy dirname "$(rtk proxy which node)")" python3 scripts/run-arch-ui-stack.py --backend-port 18287 --web-port 5287 --info-file "$PRIVATE/stack.json"
```

等本轮栈显示 `READY` 后，在第二个终端将 `PRIVATE` 设为上一步打印的目录，使用同一交接版本执行以下命令。造数与负载从 `stack.json` 的 `backendPort` 读取端口，示例使用 18287。

```sh
rtk proxy test -d "${PRIVATE:?请先设置为启动终端打印的目录}" || exit 1
rtk proxy python3 scripts/seed-arch-ui-docs.py --info "$PRIVATE/stack.json" --out "$PRIVATE/ids.json"
rtk proxy python3 scripts/verify-d6-27-workload.py --info "$PRIVATE/stack.json" --cycles 20
rtk proxy python3 scripts/verify-d6-08.py --capacity
```

核对生成的业务 ID 和 `failures`，即使退出码为 0 也要排查失败明细。运行栈的身份文件含一次性凭据，仅保存在受限目录。运行期间保留进程，结束后在原终端中断，核实它已清理本轮容器、卷和附件。

## 性能与容量

- [容量记录](../../output/d6-26/2026-12-13-c2e0a52c/capacity.log)来自 c2e0a52c 的独立库。万行预检 1512 毫秒，峰值堆 562 MiB。两万行通过，20001 行及 20971521 字节拒绝。十批各一万张卡，八万在库、两万在用。列表、详情、扫码 SQL 分别命中 idx_asset_ledger、PRIMARY、uk_asset_tag_hash，单次耗时 10、7、6 毫秒。
- [HTTP 开发测量](../../output/d6-26/2026-12-13-90813357/qa/fams-9081-perf.json)和[定时模式](../../output/d6-26/2026-12-13-90813357/qa/fams-9081-perf-timed.json)使用 90813357 的 47 卡专用库。两账号每轮共八次读取和两次领用草稿创建，写入后比对数据库增量。20 轮 200 请求、40 条新增，定时 2 秒 160 请求、32 条新增。两次错误数均为零。编码查询只测 PC 输入，未测真机扫码。
- 下一阶段独立环境准备 10 万张资产卡和 50 个不同活跃账号。以 `--users "$PRIVATE/users.json" --seconds 1800` 运行对应隔离栈。JSON 数组交替放资产读者和申请人，每项有 username、password、assetId、assetCode，申请人另给本人合法的 draft 请求体。默认草稿仅适合内置 employee。独立容量脚本会销毁其数据库，须另行在负载库分批准备数据。确保无其他草稿写入，预留空间，隔离并销毁测试批次。确认 8:2、持续时间、实际并发、请求量、失败率、数据库增量与 CPU、内存、连接、锁等待和慢查询。另以有效小程序绑定测扫码。常用列表与详情 p95 ≤ 2 秒，扫码 p95 ≤ 1.5 秒，错误率低于 0.5%。脚本退出成功仅表示正确性及数量吻合。

## 备份与恢复

```sh
rtk proxy python3 scripts/test_d6_27_recovery.py
rtk proxy python3 scripts/verify-d6-27-recovery.py --info "$PRIVATE/stack.json" --directory "$PRIVATE/backup"
rtk proxy python3 scripts/verify-d6-27-recovery.py --directory "$PRIVATE/backup"
```

备份前暂停写入及附件变动。脚本只接受开发栈，创建新目录，导出业务库、权限和附件，再启动无网络的新 MySQL，恢复后比较完整重导出 SHA-256 和附件清单、字节数及校验值，读取权限表与库存视图，最后移除恢复容器及卷。第二条命令已含一次恢复，第三条可单独重演。仅使用可信来源备份。SQL、附件和清单均不得入库或发送。校验失败保留原备份排查，不以恢复副本覆盖原库。

[开发演练](../../output/d6-26/2026-12-13-90813357/qa/fams-9081-recovery.log)覆盖 173 个表和视图、6 个附件、8 个账号、10 个角色关联和字段权限，离线恢复校验耗时 14.79 秒。另验同长度篡改、文件缺失、链接替换及 SQL 损坏。下一阶段按 PRD §17.5 验证异机备份、每日全量、增量日志、恢复时间点、附件与权限一致、应用重新登录和关键业务读写。记录最后可恢复事务和恢复服务时间，核对 RPO ≤ 15 分钟、RTO ≤ 4 小时及每半年演练安排。

## 下一阶段安全与业务检查清单

| 范围 | 核对内容及留档 |
|---|---|
| 身份与授权 | 按账号、角色、组织、办理人和资产关系复核列表与详情。退出、停用、解绑、撤权和重授后核对旧会话、旧链接、待办及离线队列 |
| 敏感字段 | 分开核对手机号、维修费用、业务与报废附件、批量导出、系统操作日志。核对界面、原始响应、分页汇总、CSV、历史和原键重放 |
| 附件 | 检查上传类型和大小、扫描状态、下载授权、跨账号隔离、撤权和过期。核对文件摘要、业务对象、版本、签收人及采集方式 |
| 写入一致性 | 复核双人竞争、旧版本、同键异载荷、审计失败回滚、事务重启、数量与锁守恒、跨审批恢复 |
| 消息与外部服务 | 站内按人已读、无人处理升级、投递去重、结果未知与恢复。外部适配另用正式联调资源确认，不在开发栈发信 |
| 门禁与变更 | 核对依赖审计、构建、CI、数据库版本、回退方案、操作审计及日志脱敏。按严重度记录未闭环缺陷 |
| 业务验证 | 对照 40 页、10 流程和 53 项 AC，保留业务操作人、样本、预期、实际、失败与复验记录。真实设备、正式 QA 及生产验收各自签收 |

## 隔离端口复演

产品候选 2ae87389 配合端口修正后的工具，使用独立的 18287 和 5287。先创建 [26 个样本标识](../../output/d6-26/2026-12-13-2ae87389/qa/seed.json)，无失败，再做 [200 次请求](../../output/d6-26/2026-12-13-2ae87389/qa/workload.json)，40 条新增草稿全部落库。负载停止后在加入巡检账号前[离线恢复](../../output/d6-26/2026-12-13-2ae87389/qa/recovery.log)，5 个账号、7 个角色关联、47 张资产卡、173 个表和视图及 6 个附件验证通过，恢复耗时 15.77 秒。这是本机小样本，不能推算正式负载表现。

## 干净工作树复现注意事项

每个专用工作树分别安装锁定依赖。完整门禁退出时清理 Maven 生成物。只补跑前端检查时先在专用工作树执行 `rtk proxy ./mvnw -pl backend -DskipTests package` 生成契约类型。再次运行完整门禁前换回没有生成目录的干净工作树。

c2e0a52c 的 [Java 检查和首次中断](../../output/d6-26/2026-12-13-c2e0a52c/gate.log)记录质量报告 588 项，行 93.81%，分支 75.52%，Checkstyle、SpotBugs 均为零。该工作树没有安装 ESLint，lint 退出 127。安装依赖后[缺生成类型](../../output/d6-26/2026-12-13-c2e0a52c/no-generated-types.log)，重新生成后[前端、依赖与重启恢复补测](../../output/d6-26/2026-12-13-c2e0a52c/remainder.log)通过。保留分段结果，整体门禁以最终候选为准。与 2ae87389 相同的 npm 锁文件[全量审计](../../output/d6-26/2026-12-13-c2e0a52c/npm-audit.json)有 15 项中风险，排除开发依赖为零。未更改依赖版本，后续按工具链升级计划处理并复跑。

## 2026-12-19 依赖复验

12 月 13 日的 15 项中风险为历史值。12 月 19 日重新安装时，npm 审计报告 Vite 8.3.4 命中 [GHSA-p4f5-76q4-ffq7](https://github.com/advisories/GHSA-p4f5-76q4-ffq7)。按更新后的锁文件执行 `npm ci`，以实际包与构建日志核对 8.3.7。全量审计剩余 16 项中风险，`npm audit --omit=dev` 为零。复验使用 Java 21.0.7 和 Node 24.18.0，独立工作树须显式检查运行版本。
