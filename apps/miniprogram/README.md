# FAMS 原生小程序

小程序提供微信登录与短信绑定、领用借用与实物接收、调拨、盘点采集和离线回执、维修返厂、报失找回、报废及消息中心。页面注册见 [native/app.json](native/app.json)，各功能的候选和验收范围见[项目交接入口](../../DESIGN-HANDOFF.md)。

先按[环境准备](../../README.md#环境准备)配置 Java 21 和 Node.js。新工作树需生成共享契约类型，在仓库根目录执行以下命令。

```sh
rtk npm ci
rtk proxy ./mvnw -pl backend -DskipTests package
rtk npm run test:mini
rtk proxy env FAMS_MINI_API_ORIGIN=https://your-corporate-api.example rtk npm run build --workspace @fams/miniprogram
```

将 `apps/miniprogram/dist` 导入微信开发者工具，选择企业自己的 AppID；HTTPS 域名须在企业微信小程序后台配置为合法请求域名。示例域名不是可用服务，AppID/AppSecret/短信密钥不得写入客户端。未配置 API 源时仍可构建，页面显示服务未就绪。

构建输出 CommonJS JavaScript、app.json、WXML/WXSS 和项目配置；`dist` 为忽略的生成物。`src/config.ts` 只声明空默认值，构建时通过 `FAMS_MINI_API_ORIGIN` 写入输出配置，不修改源码。所有身份请求均走服务端 `MiniWechatIdentityPort`；短信由 `MiniSmsPort` 发送至与登记摘要匹配的号码。生产适配未配置时服务返回 503，不回退为自动绑定。

后端管理员更正：`POST /api/v1/employees/{id}/phone-correction`，携带 PC Cookie、CSRF、幂等键、员工版本及 phone/verificationMethod/reason。管理员解除绑定：`POST /api/v1/system-accounts/{id}/mini-binding/unbind`，携带相同安全头及绑定版本和核验方式/原因。管理员没有直接绑定接口。普通人员 PATCH/CSV UPDATE 中非空 phone 返回 `EMPLOYEE_PHONE_CORRECTION_REQUIRED`，号码必须通过核验更正；CSV CREATE 可初次登记。

验证码有效 5 分钟、发送间隔 60 秒、按 UTC 日期每人/设备最多 10 次；连续 5 次验证错误锁绑定 30 分钟。验证码、工号输入和手机号仅留页面内存，不保存到缓存；离开页面销毁验证上下文。确认丢失时在当前页面以原幂等键重试。换绑撤销原绑定及所有旧会话，号码更正推进员工版本并使旧验证码失效，但保留既有绑定。

隐私与授权：`native/app.json` 显式开启 `__usePrivacyCheck__`，客户端不接管 `wx.onNeedPrivacyAuthorization`，由微信平台默认隐私弹窗完成授权。上线前须在微信公众平台《用户隐私保护指引》声明本小程序实际使用的信息类型——摄像头（现场拍照、扫码识别）、你选择的照片或视频信息（选择现场照片）、选中的文件（选择业务附件与原件）；声明后约 5 分钟生效，无须重新提审代码。未声明时相关接口返回 errno 112（`api scope is not declared in the privacy agreement`）；用户取消、拒绝隐私授权或拒绝权限时，`src/wx-runtime.ts` 的 `wxFailureMessage` 分别给出取消、去设置开启、联系管理员三类提示，页面保留按编码查询、手工记录等降级入口。若需自建隐私弹窗，必须改用 `wx.onNeedPrivacyAuthorization` 接管并提供 `<button open-type="agreePrivacyAuthorization">`，不得用普通按钮代替。

离线存储：待上传事件存于主信封 `fams.identity.<accountId>.<bindingId>`，保存时按约 700KB 预算拦截并提示先同步；任务快照按 256KB 分块存放于 `<主键>.task.<taskId>.<generation>.<index>`，切换代次或清理身份时删除旧块与子键。采集页 `onShow` 30 秒内不重复查询，超过后以 `pageSize=1` 探测任务头版本，未变更则复用本机快照。`native/project.config.json` 固定基础库 `libVersion` 为 3.16.3，开发者工具本机使用值记录在 `project.private.config.json`，两者应一致。

交互与诊断：登录页与「我的」之间使用 `wx.reLaunch` 重置页面栈（其余业务跳转仍为 `wx.redirectTo`），避免会话过期重登累积页面层数；打开原件时 `wx.openDocument` 关闭转发菜单（`showMenu: false`）。未捕获错误与未处理拒绝只把 240 字符内的脱敏摘要写入 `wx.getRealtimeLogManager`（API 缺失或失败静默降级）。本地离线文件按 `USER_DATA_PATH` 约 160MB 预算拦截（平台上限 200MB），上传/下载超时 120 秒；采集页未保存照片草稿在页面隐藏/卸载/放弃/保存/撤销时释放保护，进入页面仅清理无任何在用页引用的草稿。`App` 配置对象上的方法在开发者工具中会被运行时包装，内部抛错可能先进入 `onError` 再向调用方返回 `undefined`；因此 `getServices` 在 `onLaunch` 内重新绑定为实例上的普通函数（`loadServices`），保证构造失败能被页面 `try/catch` 捕获并显示“服务未就绪”。

`test/binding.test.mjs` 验证同一原生页面处理器与 wx 端口；`test/runtime-binding-http.mjs` 只由真实 MySQL/HTTP 测试启动，驱动页面处理器访问真实 Spring 服务并核对持久化效果。该测试的微信身份、短信捕获和 loopback 传输均是明确替身，不是 WXML 渲染、真实短信、HTTPS 或真机证据。真实绑定按 D6-10B 验证，其余设备与通道检查见 [D6-27 交接单](../../docs/development/D6-27-handoff.md#版本与验证顺序)。
