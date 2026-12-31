# 小程序页面视觉重构设计规范（2026-12-31）

## 1. 范围与背景

- **范围**：`apps/miniprogram/native/pages/**` 全部 35 个页面，重写 `index.wxml`、新增或重写 `index.wxss`（约 3,900 行 WXML、9,900 行 WXSS）。
- **不改**：`src/**` 业务逻辑与接口、`app.json`、`app.wxss`、`index.json` 导航栏标题。字段、事件、条件、跳转关系与权限判断一律保留。
- **目标**：把各页统一到「企业资产管理系统」视觉：深蓝藏青主色、浅灰画布、白色圆角卡片、清晰的信息层级与按钮层级；同时按文案规则去掉解释性文字。
- **前置基线**：沿用 [D0.4 视觉交接](2026-09-06-fams-ui/HANDOFF-D0.4.md) 的颜色与字号体系，只做落地细化，不新造品牌色。

## 2. 设计 Token（每页 WXSS 内硬编码，不引全局变量）

### 2.1 颜色

| 用途 | 取值 | 来源 | 典型类名 |
|---|---|---|---|
| 主色·藏青（标题、主按钮、行动文字） | `#153580` | [品牌] D0.4 blue800 | `.item-title` `.btn-primary` |
| 链接蓝（可点文字、选中态图标底） | `#2457D6` | [品牌] D0.4 blue600 | `.link-row` `.home-link` `.seg-btn-on` |
| 页面画布 | `#F0F3F8` | [品牌] D0.4 gray50 | `page { background }` |
| 卡片 / 内卡 | `#FFFFFF` / `#F7F9FC` | [品牌] | `.panel` / `.inner-card` `.field-input` `.field-picker` |
| 正文 | `#18263D` | [品牌] D0.4 gray900 | `.item-line` `.kv-val` |
| 辅助文字 | `#53657D` | [品牌] D0.4 gray500 | `.muted` `.field-label` `.kv-key` |
| 占位文字 | `#9AA8BA` | [品牌] D0.4 gray300 | `.field-ph` `.ph` |
| 控件边框 / 描边按钮边框 / 分隔线 / 内卡描边 | `#DCE3EE` / `#C9D4E1` / `#EEF1F6` / `#E6ECF4` | [通用] | `.field-input` / `.btn-outline` / `.kv` / `.pick-row` |
| 成功（文字 / 底） | `#206A45` / `#E8F5EE` | [品牌] | `.tag-ok` |
| 注意（文字 / 底） | `#8A5300` / `#FFF4DE` | [品牌] | `.warn-note` `.warn-text` `.blocker` |
| 错误·危险（文字 / 底 / 描边） | `#B4232E` / `#FFF0EF` / `#F4CFCC` | [品牌] | `.alert` `.btn-danger-soft` |
| 信息（文字 / 底） | `#1943AE` / `#EAF0FF` | [品牌] | `.notice` `.info-note` `.tag` |
| 确认卡描边 | `#F0D8A8` | [通用] | `.confirm-card` |

阴影：卡片 `box-shadow: 0 4rpx 16rpx rgba(24, 38, 61, 0.06)`；轻量块（链接行、统计条）`0 2rpx 8rpx rgba(24, 38, 61, 0.05)`。默认不用更重的阴影。

### 2.2 字号与字重（750 画板，rpx）

| 层级 | 字号/行高 | 字重 | 使用 |
|---|---|---|---|
| 页标题 | 40–52 / 56–72 | 600 | `.page-title`、`.brand-title` |
| 卡片标题 | 32 / 46 | 600 | `.item-title`、`.inner-title`（30/44） |
| 次级标题 | 28–30 / 42–44 | 500–600 | `.item-sub`、`.section-title`（28）、`.form-mode` |
| 正文 | 28 / 42 | 400 | `.item-line`、`.kv-val`、`.record-head` |
| 字段标签 | 26 / 40 | 500 | `.field-label`、`.kv-key` |
| 说明小字 | 24 / 36–38 | 400 | `.sub-notice`、`.record-sub`、`.stat-label`、`.pager-info` |
| 输入文本 | 32（文本域 30） | 400 | `.field-input` / `.field-picker` / `.field-textarea` |
| 按钮文本 | 32（小按钮 26–28） | 500 | `.btn` |
| 统计数字 | 40 / 56 | 600 | `.stat-value` |

约束：正文最小 24rpx（仅小字与辅助标签），不出现 20rpx 正文。

### 2.3 间距、圆角、尺寸

- 页面左右内边距 `32rpx`；底部 `calc(48rpx + env(safe-area-inset-bottom))`（安全区）。
- 区块（`.panel`）上下外边距 `20rpx`；小节标题 `.section-title` 上 `32–36rpx`、下 `16rpx`；页内组间距 `20–28rpx`。
- 卡片圆角 `24rpx`，内卡与控件圆角 `16rpx`，按钮 `16rpx`，标签胶囊 `999rpx`；小徽标/选中块 `12–16rpx`。
- 卡片内边距：`.panel` `28rpx`；`.inner-card` `24rpx`；字段间距 `24rpx`。
- 按钮高 `88rpx`（行高 `84rpx`）；紧凑按钮 `72–76rpx`；选择行小按钮 `pick-action` `148×64rpx`（长文案 `pick-action-lg` `220rpx`）。
- 输入框高 `88rpx`；textarea 最小高 `140–160rpx`；点击热区不小于 `88rpx`。
- 图标尺寸：菜单/条目图标容器 `48rpx`、图形 `40rpx`；箭头 `28rpx`。

## 3. 页面骨架

```
.page                     页面容器（浅灰画布、左右 32rpx、底部安全区）
├─ .alert / .notice       错误（红底）/ 提示（蓝底）——条件出现
├─ .warn-note / .info-note 注意（琥珀）/ 信息（蓝色）块
├─ .toolbar               顶部动作条：.toolbar-grow（flex:1）+ .toolbar-side（固定宽）
├─ .section-title         分组标题（灰 28rpx 600）
├─ .panel                 白色圆角卡片（主内容单元）
│   ├─ .row-head          左右两端对齐（左标题 + 右状态胶囊）
│   ├─ .item-title / .item-sub / .item-line
│   ├─ .kv / .kv-key / .kv-val      字段行（左 26rpx 灰标签，右值右对齐）
│   ├─ .inner-card        浅灰圆角内卡（子流程/子表单分组）
│   └─ .btn …             卡片内主要动作
├─ .pager-info + .pager   分页：居中信息行 + 两个 .pager-btn
├─ .link-row              带箭头的整行链接卡（navigator）
└─ .home-link             底部居中文字链接
```

层级顺序固定为「错误/提示 → 顶部动作 → 分组标题/主体卡 → 子卡（inner-card）→ 分页 → 链接 → 底部链接」。

## 4. 组件规范

### 4.1 按钮（三档 + 语义扩展）

| 类 | 外观 | 用途 |
|---|---|---|
| `.btn-primary` | 实心 `#153580`、白字 | 每屏/每卡唯一主操作 |
| `.btn-outline` | 白底、`#C9D4E1` 描边、藏青字 | 次操作、条件动作、分页、列表项 |
| `.btn-danger-soft` | `#FFF0EF` 底、`#B4232E` 字、`#F4CFCC` 描边 | 驳回、取消、拒收、放弃等破坏性动作 |
| `.list-btn`（叠加 `.btn-outline`） | 左对齐、`min-height:84rpx`、可换行 | 整行列表按钮（条目、单据、记录） |
| `.pick-action` / `.pick-action-lg` | 选择行右侧小按钮（64rpx 高、148/220rpx 宽） | 「选择 / 已选」 |
| `.pager-btn` | 76rpx 高、28rpx 字、`flex:1` | 分页 |

规则：
- 基础 `.btn` 定义 `display/box-sizing/width:100%/height:88rpx/margin:0/line-height:84rpx/...`，`::after { border: none }` 去掉小程序原生按钮边框。
- **所有覆盖 `.btn` 尺寸、宽度、外边距的类（`.action-btn` `.block-btn` `.list-btn` `.pick-action` `.pager-btn` `.toolbar-grow` `.toolbar-side` 等）必须写在 `.btn` 规则之后**；写在前面会被 `.btn` 的 `margin:0 / width:100% / height:88rpx` 覆盖（本次多次踩坑的根因，见 §7.2）。
- 禁用态统一 `.btn[disabled]{opacity:.5}`，不隐藏按钮。
- 不再使用微信 `size="mini"` 属性，尺寸由类控制。
- 导航跳转若是 `navigator` 且要做主按钮，可直接套 `.btn.btn-primary`；状态切换的按钮用 `.btn-primary` 表示已选、`.btn-outline` 表示未选（选择行 `pick-action` 同理）。

### 4.2 输入类控件（与按钮区分）

| 类 | 规格 |
|---|---|
| `.field-input` | 88rpx 高，`2rpx solid #DCE3EE`，背景 `#F7F9FC`，圆角 16rpx，字号 32rpx |
| `.field-picker` | 选择器展示框，同输入框外观，`min-height:88rpx`，字号 30rpx，多行可换行 |
| `.field-textarea` | `min-height:140–160rpx`，其余同上 |
| `.field-label` | 26rpx/500 `#53657D`，位于控件上方，`margin-bottom:12rpx` |
| `.field-ph` / `.ph` | 占位文字颜色 `#9AA8BA`（`placeholder-class`）；未选状态显示「请选择」时加 `.ph` |
| `.field-row` / `.field-half` / `.field-half-gap` | 成对控件（日期+时间）两栏并排 |
| `.check-group` / `.check-label` / `.switch-row` / `.switch-label` | 复选/开关行：`checkbox`/`radio`/`switch` 在前，文字 28rpx；`switch-row` 左开关右说明 |

约束：输入类用浅灰底 + 浅描边，与白底描边按钮形成对比；不要给输入框套按钮外观（历史问题见 §7.3）。独立无标签的原因输入框曾按特例使用 `.reason-input`（白底居中）——新页面统一加标签或占位提示，不沿用该特例。

### 4.3 选择行（替代「长文字按钮」）

```
<view class="pick-row">
  <view class="pick-info">
    <view class="pick-name">联想 ThinkPad E14</view>
    <view class="pick-code">FA-00000010</view>
  </view>
  <button class="btn btn-outline pick-action">选择</button>
</view>
```
- 左侧信息区为主体（名称 28–30rpx 正文色，编码/位置 24–26rpx 灰字），右侧为独立小按钮；
- 已选：按钮 `btn-primary` + 文案「已选」；未选：`btn-outline` + 「选择」；
- 名称可换行，编码单行灰字，避免长文案挤压按钮或被截断。

### 4.4 状态与信息展示

| 模式 | 类 | 说明 |
|---|---|---|
| 键值行 | `.kv` `.kv-key` `.kv-val` | 左灰标签（固定宽 100–180rpx）右值；`padding:14–16rpx 0`，下划线 `#EEF1F6`；把「A：x；B：y」长句拆成多行 kv |
| 状态胶囊 | `.tag` + `.tag-ok` / `.tag-warn` / `.tag-info` / `.tag-muted` / `.tag-danger` | 仅展示态/读态；状态标签放 `.row-head` 右侧或标题下方独立行 |
| 统计卡 | `.stats` `.stat` `.stat-value` `.stat-label` | 两栏或三栏大数字 + 标签，中间 1rpx 竖线 |
| 记录块 | `.record` `.record-head` `.record-sub` | 列表内多条记录（浅灰底圆角块，头部深色、副行灰色） |
| 信息/警告条 | `.alert`（红）、`.notice`/`.info-note`（蓝）、`.warn-note`/`.warn-text`（琥珀）、`.sub-notice`（无底色灰字） | 错误、提示、注意、说明四级；一行说明不要写成多行 |
| 链接 | `.link-row`（白底圆角卡 + 右侧箭头背景图）、`.home-link`（底部居中文字） | 跨页入口统一 `.link-row` |

### 4.5 分段控件

```
<view class="seg">
  <button class="seg-btn seg-btn-on">公用</button>
  <button class="seg-btn">个人</button>
</view>
```
轨道 `#F7F9FC`/`#E7ECF3` 圆角 16rpx，按钮 72rpx 高、圆角 12rpx；激活项白底、藏青字、600、轻阴影；当前项 `disabled` 时用 `opacity:1` 保持高亮。

### 4.6 图标

- 用**内联 SVG data URI**写在 wxss 的 `background-image`（不新增图片文件、不依赖网络）：统一 24×24 viewBox、`stroke-width='1.6'`、`stroke-linecap/linejoin=round`、单色 `#53657D`；箭头统一 `#9AA8BA`、1.8 描边。
- 菜单图标容器 48rpx、图形 40rpx；图标只作辅助，始终配文字，不单独作为可点区域。
- 选中/悬停用按钮底色与 `hover-class` 表达，不给图标换色。`hover-class` 统一 `hover-class` 名称：`menu-hover`（列表行 `#F0F3F8`）、`link-hover`/`home-hover`/`btn-hover`（`opacity:.6~.88`）、`scan-hover`。

### 4.7 其他约定

- 确认/提交前提示卡：`.confirm-card`（白底 + 2rpx `#F0D8A8` 描边），内含说明与「确认 / 返回」按钮；要点说明用 `.confirm-list` 圆点列表，避免长句堆叠（见 `repair-return-sources`）。
- 跨页只读入口：`.link-row` 一行一个，不塞进大段文字里。
- 图片：`.photo-box`（白卡/内卡容器）+ `.photo-img`（圆角 16rpx）；缩略图行 `.photo-row` + `.photo-thumb`。

## 5. 文案规范（强约束）

1. **菜单/列表入口只显示功能名称**，不重复解释性小字；普通入口不加「用于……」这类描述。
2. 仅四类允许辅助说明：① 必须告知的关键风险（如「审批通过不代表凭证已鉴真，仅凭自述不能代确认。」「退出登录会清除本设备身份资料……」）；② 表单字段填写说明（占位/标签，如「金额（元，最多两位小数）」）；③ 空态/错误态/确认弹窗；④ 真实业务信息（账号、绑定状态、节点状态、时间、单号）。
3. **禁止**把功能说明、权限规则、接口逻辑、开发注释渲染到页面；冗长的流程解释句（「仅用于……，批准后仍须……」）不展示。
4. 避免标题与副标题表达同一件事；WXML/页面标题与 `index.json` 导航栏标题重复时，删除页内大标题（如「我的账号」「登录与绑定」等页已删）。
5. 不得删改业务字段文案；确需拆分长句时只做「分行 / 拆字段」处理（「A：x；B：y」→ 两行 kv），不得改变原意。
6. 显示值可用页面内 WXS 转换（仅展示层）：如 `sealing` 的校验值截取后 12 位、`repair-replacement` 旧机去向编码转中文、`inventory-reviews` 的 `custodyType` 转中文。WXS 模块名与函数名保持稳定（测试会读）。

## 6. 技术实现规范

1. **页面级作用域**：每个页面自己的 `index.wxss` 独立定义全部所需类；不修改 `app.wxss`、不新增全局类，避免跨页连带影响。类名沿用本规范（`.panel` `.inner-card` `.btn` `.kv` `.tag` `.record` `.pick-row` 等），保证各页视觉一致。
2. **保留业务契约**：
   - 所有 `bindtap` / `bindchange` / `bindinput` 事件名与 `data-*` 属性（`data-id` `data-field` `data-action` `data-mode` `data-kind` `data-delta` `data-result` 等）原样保留，计数与旧版一致。
   - `wx:if` / `wx:elif` / `wx:else` 条件表达式原样保留；`wx:else` 必须紧邻其 `wx:if`/`wx:elif` 兄弟节点（拆分容器时注意相邻关系）。`wx:for` 与 `wx:if` 同元素时保持原语义。
   - `wx:for` / `wx:key`（含 `wx:for-item` 自定义变量名）、`maxlength`、`placeholder`、`checked`、`disabled` 条件、`navigator` 的 `url` 与 `open-type`、`aria-*`、`selectable`、`<switch>`/`<radio>`/`<checkbox>` 结构均不变。
   - 页面内的 `<wxs>` 模块逐字保留（`mine` 无 WXS；`loans` 的 `progress`、`repairs` 的 `labels`、`loss-reports`/`scrap-requests` 的 `labels`+`pick`、`proxy-confirmations` 的 `labels`、`target-changes` 的 `pick`、`repair-factory` 的 `labels` 等被测试或业务依赖）。新增展示用 WXS 只做纯函数格式化。
3. **WXML 书写约束**（`build.mjs` 会校验）：`wx:if/elif/for` 必须含 `{{}}`；不要把 `&amp;`/`&lt;`/`&gt;` 写进属性，直接用原始 `&&`、`<`、`>`；`{{}}` 内括号必须配对。
4. **换行与转义**：SVG data URI 在 wxss 中使用双引号包裹、内部单引号，并 `%23` 编码 `#`；`%3C/%3E` 编码尖括号。
5. **不新增图片资源；不新增组件；不改变导航栏配置**（`index.json` 保持原样）。

## 7. 本次踩坑与防复发

### 7.1 「文字太多、太挤」的典型解法
- 「A · B · C」或「A：x；B：y」→ 拆成 `.kv` 字段行；
- 长状态说明 → 状态用 `.tag`，解释用 `.sub-notice` 或直接删除；
- 可点条目里塞长文字 → `.pick-row`（信息区 + 小按钮）；
- 不可操作条目与可操作条目同样式 → 用 `.panel-muted`（灰底无阴影）+ 次级字号区分；
- 长数字/哈希 → 页面 WXS 截取后段显示（`sealing` 校验值只显示后 12 位）；
- 英文台账编码 → WXS 映射中文（保管方式、旧机去向等）。

### 7.2 按钮变形 / 间距失效（必须避免）
- 现象：工具栏按钮被压成细条、文字截断；`.action-btn` 间距不出现在页面上。
- 原因：`.btn` 定义了 `width:100%; height:88rpx; margin:0`，若覆盖类（`.toolbar-grow` `.action-btn` `.row-btn` `.pager-btn` …）写在 `.btn` 之前，会被后者覆盖（同优先级后者胜）。
- 规则：**所有依赖 `.btn` 的尺寸/宽度/间距覆盖类一律放在 `.btn` 及相关变体之后**；工具栏按钮用 `flex:1 1 0; width:auto; min-width:0`（主按钮）+ `flex:none; width:220–280rpx`（副按钮）。
- 页面 `.wxss` 中 `.toolbar-side` 宽度按文案长度取 220–280rpx，保证「刷新 / 重试XX」一行不换行。

### 7.3 输入框看起来像按钮
- 独立无标签的输入框若沿用按钮外观（白底、同款描边、左对齐文字），会被误认为「没居中的按钮」。统一：输入类控件浅灰底 `#F7F9FC` + `#DCE3EE` 描边；必须保留的独立原因输入框放在有标签的 `.field` 内。
- `pages/*/index.wxml` 中所有 `<input>`/`<textarea>`/`<picker>` 都加 `class`（`.field-input` / `.field-textarea` / `.field-picker`）。

### 7.4 坏味道检查清单（提交前自查）
- [ ] 是否有写裸按钮/裸文字未套类？
- [ ] 是否遗留 `size="mini"`？是否遗留无类 `button`/`input`？
- [ ] `.btn` 之后是否还有 `.btn-*` 之外的尺寸/间距覆盖类被前置？
- [ ] `wx:else` 是否仍紧邻 `wx:if`/`wx:elif`？
- [ ] 新增的文字是否都是字段标签（允许）而非解释句（禁止）？

## 8. 验证流程（每页必做）

```sh
# 1) 旧版留档并做静态比对（bind 事件集合、wx:if/elif/else、data-* 计数、wxs 逐字）
git show HEAD:apps/miniprogram/native/pages/<page>/index.wxml > /tmp/old.wxml
# 2) 构建（WXML 校验 + tsc）
cd apps/miniprogram && rtk proxy node build.mjs
# 3) 小程序测试
rtk npm run test:mini        # 期望 398 项全过
# 4) 生成 375 宽预览并肉眼核对（rpx×0.5，本地 output/ 不入库）
node /tmp/gen-<page>-preview.mjs
```
- 比对口径：`bind*` 调用与旧版**逐项一致**；`wx:if/elif/else` 条件**逐项一致**（允许为了拆分布局把同一条件重复到多行，但不得改变可见性语义）；`data-*` / `maxlength` / `placeholder` / `checked` / `wx:key` / `wx:for` / `range` / `<navigator>` 计数一致；`<wxs>` 逐字一致。
- 已知测试字面量依赖（改动前先确认）：
  - `loans`：`progress.label(item.recoveryReturnStatus)` 恰好出现 2 次；`<wxs module="progress">` 可被 `new Function` 执行。
  - `loss-reports`：`<wxs module="labels">` 可执行；`labels.status(...)` / `labels.reason(...)` 保留。
  - `repairs`：`<wxs module="labels">` 可执行；`bind*` 全为真实处理器。
  - `scrap-requests`：所有 `bind*` 必须为页面处理器函数（测试遍历）。
  - `proxy-confirmations`：`labels.evidence(...)`、`labels.collection(...)`、字面量「仅凭自述不能代确认」。
  - `repair-factory`：包含 `confirmation` 与 `detail.actions.receive` 字面量；`bind*` 全为处理器。
  - `department-assets` / `receipts` / `transfer-receipts` 等的页面事件由 `runtime-*` 驱动，不要改事件名与 `data-*`。

## 9. 现状与未验证项

- 35 个页面已全部完成重构，`build` 通过、`npm run test:mini` 398 项全过。
- **未验证**：真机 / 微信开发者工具渲染（含内联 SVG 背景在真机的显示、`textarea` 样式、安全区 `env()` 实测效果）；每页的交互态（键盘弹起、加载态）未逐页截图走查。上线前建议在开发者工具对关键页（`mine` `login` `chat` 类长表单页）过一遍真机渲染。
- 少数页面为保持含义新增了字段标签（如「状态」「方式」「原因」「依据」「费用约束」「决定意见」「业务类型」「旧机实际去向」），若后续审计文案，需确认这些标签符合业务方口径。
- 改动目前仍是本地未提交状态（`apps/miniprogram/native/pages/**` 36 个 wxss 中 11 个为新增、25 个为改写，`wxml` 全部为改写）。
