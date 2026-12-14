# V87 运行时用例预存红 · 交接单

> 提请 `backend/src/test/java/com/fams/local/LocalMiniServerApplication.java` 的责任会话处理。
> 发现时间：2026-11-24 · 仓库：fams main · 状态：**未修改任何代码**（用户裁决"只登记，转给原会话"）

## 1. 症状

完整 Java 运行时门禁（`scripts/verify-d6-03a.py` 的 `verify_java_quality` 序列，约 83 步）
在第 51 步终止：

```
步骤：WeChat subscription one-shot quotas and in-app fallback V87
命令：./mvnw -pl backend -Pquality -Dd6.24.wechat.subscription.runtime=true
        -Dtest=WechatSubscriptionHttpRuntimeCase test
断言：WechatSubscriptionHttpRuntimeCase.subscriptionGrantsAreOneShotQuotasWithServerSideOwnershipAndInAppFallback
        :89 -> verifySubscriptionAndDeliver:99 -> miniLogin:386 -> ok:299
结果：{"code":"INTERNAL_ERROR","message":"The request could not be completed."}
      ==> expected: <200> but was: <500>
```

即 `POST /api/v1/mini/auth/login` 返回 500。前面的 V65/V66/V86 均 exit=0。

## 2. 归因：与 CONV 系列无关，是主线预存红

把该用例单独在 **`6431f06` 的纯净 `git archive` 副本**（不含 CONV-01~07 任何改动、无未跟踪文件）
重跑，得到**逐字符相同的失败**（`expected: <200> but was: <500>`，同一 `miniLogin:386 -> ok:299` 栈）。
因此这不是 CONV 系列引入的回归。

## 3. 定位线索

`backend/src/test/java/com/fams/local/LocalMiniServerApplication.java` 现在是**已跟踪文件**：

```java
@SpringBootApplication(scanBasePackages = "com.fams")
public class LocalMiniServerApplication {
    @Configuration
    static class LocalDoubles {   // 提供 MiniWechatIdentityPort / MiniSmsPort 的本地替身 Bean
```

它在**测试源集**里、带 `scanBasePackages = "com.fams"`，且 `LocalDoubles` 注册
`MiniWechatIdentityPort` 与 `MiniSmsPort` 的本地替代实现。任何扫描 `com.fams` 的 Spring 测试上下文
都会把它当组件拾取，从而与真实实现形成重复 Bean —— 这正是 `/mini/auth/login` 500 的成因。
系列记忆中该文件"尚未跟踪"时已记录过完全相同的症状与相同的失败用例，现在固化进了主线。

## 4. 候选修法（任选其一，需原会话按其联调需求定）

1. 给 `LocalDoubles`（或整个 `LocalMiniServerApplication`）加 `@Profile("local-mini")`，
   联调时显式激活该 profile，测试上下文默认不加载。
2. 把该类移出 `com.fams` 扫描面（例如换到 `com.fams.localdev` 且不给 `scanBasePackages`，
   或迁到独立 source set / 独立模块）。
3. 用 `@ConditionalOnMissingBean` 让本地替身仅在真实实现缺席时注册。

## 5. 影响

在该红修复前，CONV 系列的**运行时验证层不可用**：167 个 docker 支撑的并发/幂等/原子性用例无法跑完，
因此 CONV-07 的 138 条写链首次进事务、以及 CONV-08 将补的 70 个无事务入口，都只能拿单元测试与
人工读码作为证据。这是当前整改线最大的不确定性来源。

## 6. 借用原生回归的同类基线失败

2026-11-27，独立 MySQL 中的 `HandoverHttpTest.nativeBorrowReceiptAndM05HandlersPersistOneExtensionAndReturnAfterLostResponses` 在整改工作树和干净远端基线 `d947f397` 均于原生脚本登录阶段返回 HTTP 500，尚未执行借用签收。两边为同一 `NoUniqueBeanDefinitionException`，冲突 Bean 是 `localMiniWechatIdentity` 与该测试的 `requisitionWechatFixture`。本次只登记于此。整改工作树日志 `.worktrees/backend-persistence-loan-persistence.log`，基线隔离复验日志 `.worktrees/backend-persistence-loan-baseline-r1.log`。


## 7. 领用与交接扩展回归复现

2026-11-28，改后候选在真实 MySQL 运行完整 `RequisitionHttpTest` 与 `HandoverHttpTest` 时，领用 2 项、交接 7 项在小程序登录返回 HTTP 500。改前干净候选 `bb3054e8` 用同一开关逐项复跑，9 个测试方法全部复现相同的 `NoUniqueBeanDefinitionException`，冲突 Bean 为 `localMiniWechatIdentity` 与 `requisitionWechatFixture`。涉及领用登录、领用原生页面、交接签收、借用/归还、调拨改派及签收。候选日志 `.worktrees/backend-persistence-requisition-visibility.log`，改前对照日志 `.worktrees/backend-persistence-requisition-visibility-baseline.log`。两套独立数据库均已清理。


维修原生用例 `RepairProxyHttpRuntimeCase.nativeRepairHandlersUseOpaqueSessionsAndRetryOriginalEvidenceThroughActualHttp` 在业务结果通知整改前后均于登录阶段复现同一 Bean 冲突。本次改前基线为 `d8c190d9`，对照日志为 `.worktrees/backend-persistence-business-result-notice-baseline.log`。

## 8. 固定候选及远端基线的七类用例对照

2026-11-29，`a5efb276` 的默认产品门禁再次在 V87 小程序登录返回 HTTP 500 后退出。随后在同一候选补跑默认门禁的后续 Java 步骤，并在干净远端 `d947f397` 使用独立 MySQL 复跑受影响的 7 个测试类。两份 Surefire 结果逐项比对后，35 个失败的测试类、方法、Port 类型和冲突 Bean 名称完全一致。

| 测试类 | 失败数 | 冲突 Bean |
|---|---:|---|
| `HandoverHttpTest`、`RequisitionHttpTest` | 13 + 2 | `localMiniWechatIdentity` 与 `requisitionWechatFixture` |
| `InventoryObservationHttpRuntimeCase`、`InventoryTaskHttpRuntimeCase`、`RepairProxyHttpRuntimeCase` | 1 + 1 + 1 | `localMiniWechatIdentity` 与 `requisitionWechatFixture` |
| `MiniSessionHttpTest` | 6 | `localMiniWechatIdentity` 与 `testOnlyWechatExchange` |
| `MiniBindingHttpTest` | 11 | `localMiniSms` 与 `testOnlySms` |

原会话修复后，需同时复验微信身份和短信两个替身的装配，再运行默认完整门禁。候选日志为 `.worktrees/backend-persistence-a5efb276-post-v87-java.log`，基线日志为 `.worktrees/backend-persistence-d947f397-local-mini-baseline.log`。两套独立 MySQL 均已清理。

## 9. 开发阶段接手与定向复验

2026-12-04，按用户全权授权接手修复。模拟器启动器和两种联调替身受 `local-mini` profile 控制。手动启动器主动追加该 profile，常规产品测试环境只加载各自的装配。隔离 MySQL 上同时复跑 V87、上节受影响的七个测试类和 profile 装配测试，合计 183 项通过，0 失败、0 跳过，Compose 清理通过。日志为 `.worktrees/backend-persistence-local-mini-isolation.log`。完整门禁在固定提交上复跑，真机与真实渠道按开发完成后的安排执行。
