# FAMS 固定资产管理系统

面向企业的固定资产管理项目，包含 PC 管理端、原生微信小程序和 Java 后端。覆盖资产台账、入库、领退、借还、调拨、盘点、维修、报失与报废，提供身份权限、附件和审计能力。

> 从[阶段交接](DESIGN-HANDOFF.md)查看当前版本、未完成事项和下一步。按任务查阅[文档索引](docs/README.md)，准备业务验证与 QA 请使用 [D6-27 交接单](docs/development/D6-27-handoff.md)。

## 当前能力

- PC 登录、会话、角色、数据范围和字段权限。
- 组织、人员、仓库、位置等主数据，以及资产台账。
- 常规入库、Excel 导入、期初核验发布及受控回滚。
- 附件隔离存储、扫描、受控下载与审计。
- 小程序身份会话、短信绑定与换绑的内部实现。
- 领用申请与审批、交出接收、借用归还、调拨和人员交接。
- 盘点任务、离线采集、差异复核与封存，内部维修、返厂、报失找回与报废处置。
- 双端消息中心、配置异常和转派提醒，通知通道设置及系统操作日志。
- 资产管理员与库管工作台、运营报表、明细下钻和授权导出。

真实短信、微信、外部存储与真机的验收范围见[交接单](docs/development/D6-27-handoff.md#版本与验证顺序)。

## 技术栈

| 层次 | 技术 |
|---|---|
| PC 管理端 | Vue 3、TypeScript、Vite、Element Plus、Pinia |
| 小程序 | 原生 WXML/WXSS、TypeScript |
| 后端 | Java 21、Spring Boot 4.1.1、MyBatis、Spring Session JDBC |
| 数据与迁移 | MySQL 8.4.11、Flyway |
| 接口契约 | OpenAPI、Java / TypeScript 类型生成 |
| 开发验证 | Vitest、Node Test、JUnit、ArchUnit、Checkstyle、SpotBugs、JaCoCo |

依赖版本以各模块的 `pom.xml`、`package.json` 和锁文件为准。

## 目录结构

```text
apps/web/             PC 管理端
apps/miniprogram/     原生微信小程序
backend/              Java 服务、数据库迁移与测试
contracts/            OpenAPI 契约及示例
packages/api-types/   前端共享接口类型
config/               静态检查配置
tools/git/            提交信息校验、依赖锁文件与测试
.githooks/            项目共享 Git hooks
scripts/              开发验证与隔离运行环境脚本
docs/                 需求、设计、开发计划和验证证据
compose.yaml          本地 MySQL 服务
```

## 环境准备

| 工具 | 要求 |
|---|---|
| JDK | 21，确保 `JAVA_HOME` 与 `PATH` 指向同一版本 |
| Node.js | 24.18.0 |
| npm | 11.16.0 |
| Maven | Wrapper 固定 3.9.16，无需另装同版本 Maven |
| Python | 建议 Python 3.12，与交接复验环境一致 |
| Docker | 支持 Compose，执行数据库与真实运行态验证时需启动 Docker |
| RTK | 现有 npm 脚本和验证入口依赖 `rtk` 命令 |

先克隆项目。

```sh
rtk git clone https://github.com/LiXuD/fams-manage.git
```

进入 `fams-manage` 仓库根目录，安装锁定依赖并启用提交检查。

```sh
rtk npm ci
rtk npm ci --prefix tools/git --ignore-scripts
rtk git config --local core.hooksPath .githooks
rtk ./mvnw --version
```

macOS 可通过系统 JDK 选择器配置 Java 21；其他系统使用对应的 JDK 安装路径。用 `rtk ./mvnw --version` 确认实际运行的是 Java 21。

## 本地开发

### 后端

先检查契约并构建服务，同时生成双端需要的契约类型。只运行前端检查时也要先生成类型。

```sh
rtk ./mvnw -pl backend validate -DskipTests
rtk ./mvnw -pl backend -DskipTests package
```

产品服务需要显式启用 `fams-product` profile，并连接真实 MySQL。默认 profile 用于契约与传输验证，不提供完整产品运行环境。

若使用仓库的 `compose.yaml`，需提供 `FAMS_MYSQL_DATABASE`、`FAMS_MYSQL_USER`、`FAMS_MYSQL_PASSWORD`、`FAMS_MYSQL_ROOT_PASSWORD`，然后启动：

```sh
rtk docker compose up -d mysql
```

MySQL 默认绑定 `127.0.0.1:33306`，可用 `FAMS_MYSQL_PORT` 覆盖。数据库数据保存在命名卷中。Compose 可读取本地 `.env`；Java 进程不会自动读取该文件，应用所需配置必须单独导入运行环境。

数据库就绪后，在 Java 进程的运行环境中设置以下配置。

| 环境变量 | 用途 |
|---|---|
| `SPRING_DATASOURCE_URL` | MySQL JDBC URL，数据库使用 UTF-8，时区为 UTC |
| `SPRING_DATASOURCE_USERNAME` | 数据库账号 |
| `SPRING_DATASOURCE_PASSWORD` | 数据库密码 |
| `FAMS_SECURITY_IDEMPOTENCY_HMAC_KEY` | 持久且保密的幂等摘要密钥 |
| `FAMS_EMPLOYEE_PHONE_KEY` | 人员与资产敏感字段加密密钥；应显式配置并稳定保存 |
| `FAMS_ATTACHMENTS_QUARANTINE_ROOT` | 启用附件能力时的本地隔离存储目录 |
| `FAMS_ATTACHMENTS_CLAMD_HOST` / `FAMS_ATTACHMENTS_CLAMD_PORT` | 附件扫描服务地址，默认 `127.0.0.1:3310` |

```sh
rtk ./mvnw -pl backend spring-boot:run -Dspring-boot.run.profiles=fams-product
```

后端默认端口为 `8080`。Flyway 按产品 profile 执行版本化迁移，不提供默认管理员账号；数据库初始化、账号与权限应按实际环境准备。附件扫描需另行配置 clamd，当前 Compose 文件只包含 MySQL。

### PC 管理端

```sh
rtk npm run dev --workspace @fams/web
```

开发入口为 `http://127.0.0.1:5173`，Vite 默认将 `/api` 代理到 `http://127.0.0.1:8080`。若后端使用其他端口，启动 Vite 前设置 `FAMS_ARCH_BACKEND_PORT`。页面依赖真实后端、有效账号和对应权限。会话使用 HttpOnly、Secure Cookie；共享或部署环境需要正确的 HTTPS 入口。

### 微信小程序

```sh
rtk npm run test:mini
rtk proxy env FAMS_MINI_API_ORIGIN=https://your-corporate-api.example rtk npm run build --workspace @fams/miniprogram
```

将 `apps/miniprogram/dist` 导入微信开发者工具，并使用自己的 AppID 和合法 HTTPS 请求域名。示例 API 域名需要替换；未配置 API 源时页面会显示服务未就绪。详细配置与外部验证边界见 [小程序说明](apps/miniprogram/README.md)。

## 开发验证

前端与小程序的常用检查：

```sh
rtk npm run lint
rtk npm run typecheck
rtk npm run test:web
rtk npm run test:mini
rtk npm run build:web
```

### 完整产品门禁

在**单独的干净工作树**运行。启动 Docker，确认 `backend/target` 和 `packages/api-types/target` 均不存在。每份工作树单独安装锁定依赖，直接运行门禁，跳过上面的手动构建步骤。

```sh
rtk git status --short --branch
rtk proxy npm ci --no-audit --no-fund
rtk proxy python3 -u scripts/verify-product-development.py
```

门禁创建隔离数据库，执行 Java 和双端检查、依赖审计及重启恢复，结束时清理本次运行资源与生成目录。后续单跑前端检查前需要重新生成类型。本地结果只覆盖对应候选，远端 CI、正式 QA 和生产验收各自留证。

### 核对已提交的开发证据

在包含交接工具和证据的版本执行以下命令，无需启动应用。脚本核对页面、流程、验收项及已记录的测试结果，不会重新执行业务用例。

```sh
rtk proxy python3 scripts/verify-d6-26-evidence.py --index output/d6-26/2026-12-13-2ae87389 --cases output/d6-26/2026-12-13-2ae87389/cases.json
```

## 提交规范与本地文件

提交信息遵守[开发计划 §四.4](docs/superpowers/plans/2026-09-12-fams-stage6-development-plan.md#4-git-commit-强制格式)。安装 `tools/git` 依赖、设置 `core.hooksPath` 后，本地 [commit-msg](.githooks/commit-msg) 才会生效。远端检查见 [GitHub Actions](.github/workflows/required-ci.yml)，分支保护需另行核实。

运行日志、凭证、个人工具配置及构建产物按 [.gitignore](.gitignore) 留在本机。`output/` 默认忽略，已跟踪的脱敏验收证据随仓库提供。勿提交运行栈身份文件、数据库备份或业务附件。
