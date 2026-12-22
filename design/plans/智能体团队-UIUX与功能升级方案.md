# 问渠「智能体团队」UI/UX 与功能升级方案

- 日期：2026-12-22
- 状态：**已按 v2 原型落地（本地实机验证，未提交）**——形态以最新为准，不保留旧三卡逻辑与旧 TeamPill
- 事实源：
  - [智能体团队-现状与未完项.md](智能体团队-现状与未完项.md)（ADR，底座与不变量）
  - [智能体派遣协作v2方案.md](智能体派遣协作v2方案.md)（审批范围/成员身份/denied 第三态）
  - [问渠2.0复审-智能体团队为底.md](问渠2.0复审-智能体团队为底.md)（任务导向的长期方向）
  - [智能体团队-缺陷修复方案.md](智能体团队-缺陷修复方案.md)（2026-11-24 的 P0/P1 缺陷修复，**至今未实施**，本文 P0 直接承接）
- 代码基线：2026-12-22 `b776827e`；团队最近改动 = 右栏页签跨刷新恢复 + 面板按账号缓存（`b2bd5339`）、智能体事件静默打开页签（`563c82c1`）、顶栏团队入口收成无框图标（`b776827e`）、子智能体委派默认不派遣。
- 原型（v2 结构重做）：`design/mockups/智能体团队-UIUX升级/智能体团队-UIUX升级.html`（7 景可交互静态页）；截图在 `design/mockups/智能体团队-UIUX升级/assets/`（01 任务指挥台总览 / 02 面板三视图 / 03 任务画布 / 04 任务详情弹层 / 05 成员抽屉 / 06 移动端 / 07 状态与边界）。

---

## 0. 一页结论

**底座已经齐了，欠的是「用户能不能看懂、能不能动手」。**

已有：会话级开关、持久成员会话（`kind=team`）、框架 teamsMode（任务板/邮箱/唤醒）、成员轮直播台、任务事件账本、根会话级审批放行与 denied 第三态、成员页单行头与实时直播、右栏页签恢复与面板缓存。这些不动。

现状的六个核心问题（均由当前代码核实）：

| # | 问题 | 证据 |
|---|---|---|
| 1 | **看不出来「谁在干什么、卡在哪」**：成员副标题是会话首问截 42 字（`AgentTeamService.roleOf`），不是职责/当前任务；没有待审批提示 | `AgentTeamService.listMembers`、`TeamPanel.vue` |
| 2 | **成员只能整页跳走看**：点成员跳 `/chat?sid=…&teamRoot=…`，没有成员切换器；回来只能点「返回主会话」 | `TeamPanel.openMember`、`ChatHeaderBar.vue` |
| 3 | **用户只能做 4 件事**：开关、看、发消息、叫停；不能建任务/指派/催办，也不能手动加成员；发消息是原生 `<select>` 盲选 | `TeamPanel.vue`、`TeamController.java` |
| 4 | **任务结果没露出**：`TeamTaskVo.result` 后端已下发，任务详情弹层与 DAG 右栏都没渲染；任务行也不显示负责人 | `TeamPanel.vue` 任务弹层、`TaskDagBoard.vue` |
| 5 | **团队动态不可用**：消息 `at` 恒为空串（框架无时间），混排时消息全沉底；无筛选、无未读；面板每次刷新对前 12 个任务逐个拉事件（N+1） | `TeamMessageVo`、`TeamPanel.buildFeed` |
| 6 | **底座缺陷仍在**：关团队把成员写成 `STOPPED` 且重开不恢复（无 `SUSPENDED`）；`interrupt` 不校验成员归属；`updateMemberState` 走 `updateById` 可静默写 0 行；`send` 不校验成员存在 | `AgentTeamService.setEnabled/interruptMember`、`TeamWebService.interrupt/send`、`SessionTeamService.updateMemberState` |

**一句话方向**：把右栏「团队」页签从「三张只读卡」升级为**协作台**——成员行说清「在做什么/卡在哪/产出了什么」，任务行点开看结果并能跳成员，动态带时间/筛选/未读；再补上用户侧的派活、指派、审批聚合与移动端入口。

**分期**：P0 修地基（状态机/归属/消息时间/统一动态口）→ P1 协作台 UI（PC 面板 + 成员页 + 移动端团队 sheet）→ P2 用户侧操作（建任务/指派/催办/加成员 + 待确认聚合）。

---

## 1. 现状盘点（代码核实）

| 能力域 | 已有 | 缺口 |
|---|---|---|
| 开关与入口 | 会话行 `team_enabled`；右栏「团队」页签未开启空态可开启；顶栏 `TeamPill` 仅开启后出现；右栏页签跨刷新恢复、事件静默打开 | 页签无团队数字/未读；顶栏无待确认态；移动端无任何团队入口（`web/src/h5/**` 零 team 引用） |
| 成员 | 持久 `kind=team` 会话；递归树（`parentId` 展开）；真实智能体头像；本轮在跑/已回标签；状态点；进入会话/叫停；同名复用与换人 409（v2 落地） | 状态缺 `SUSPENDED`；`summary` 把非 RUNNING 全算「空闲/离线」；无当前任务/最近动作/待确认；无手动添加/移除 |
| 任务 | 框架任务板 + 依赖 DAG；状态归一（PENDING/READY/IN_PROGRESS/COMPLETED/FAILED/CANCELLED）；事件时间线；全画布 | 列表无负责人；详情不显示 `result`；无分组/排序/筛选；DAG 无图例/缩放；无用户建任务/指派 |
| 动态与消息 | 消息 + 任务事件混排；发送给成员走框架邮箱 + 唤醒；`wq:team-event` 事件驱动 + 15s/20s 轮询兜底 | 消息无时间（`at=""`）；无筛选/未读；`buildFeed` 12 次串行请求；发送对象是 `<select>` 盲选；发送失败提示笼统 |
| 成员会话页 | 整页 chat 复用；返回主会话；团队成员会话标签；轮直播（直播中/重连中）；隐藏智能体/权限选择器 | 无成员切换；无当前任务/团队上下文条；移动端 `/m/chat` 不认 `teamRoot`，无返回/身份提示 |
| 权限与状态机 | 成员权限封顶根会话；审批按根会话 grants；denied 第三态；团队开启才挂团队工具 | 11-24 缺陷修复三项未落地：`SUSPENDED`、成员归属校验、唤醒统一入口；状态写入 0 行不报错 |
| 实时与性能 | 事件推送 + 15s/20s 兜底；面板缓存按 uid 分区；成员轮直播台 800 帧积压 | 动态 N+1；消息与任务事件无统一时间轴；未读无游标 |

**已做得好、本轮不要动**：会话级开关（不新增系统配置）；框架 teamsMode 底座；`wq:team-event` 事件名与 `useChatEngine` 接线；`teamPanelCache` 按 uid 分区与 `resetSessionStore` 清理；右栏页签持久化；成员轮直播契约；根会话放行与 denied 第三态；默认不派遣的委派判据。

---

## 2. 设计原则

1. **不新增系统配置、不新增第二真相源**：开关仍只写 `c_ai_session.team_enabled`；成员状态只有一个出口（后端 `TeamMemberVo.state`）；状态文案/颜色收进前端单一模块 `teamStatus.js`（现在 `TeamPanel` 与 `TaskDagBoard` 各写一份 `statusLabel/taskLabel`）。
2. **不重写框架**：任务板/邮箱/唤醒/名册仍走框架 `LocalTeamClient`；问渠只补读侧汇聚（当前任务/待确认/统一动态）与用户侧操作。
3. **零开启成本不变**：团队关着时不新增入口、不新增轮询；普通问答零回归。
4. **信息密度优先，解释性旁注为零**：只写状态、硬约束、结果；说明进 title/tooltip（按 wenqu-dev 文案规范）。
5. **规模闸**：`TeamPanel.vue` 已 664 行，本轮**必拆**（子组件 + `useTeamPanel` 数据 composable），不往原文件继续追加。

---

## 3. 目标体验（v2 原型：任务指挥台）

> 原型对应：`design/mockups/智能体团队-UIUX升级/智能体团队-UIUX升级.html` 场景 01~07。
> 相对现状的四条结构改动：① 右栏从「三张只读卡堆叠」改为「任务指挥台」；② 主会话顶部新增「团队任务条」；③ 成员从整页跳转改为「右侧 480 成员抽屉」；④ 任务从平铺列表改为「流程带 + 结果预览」。

### 3.1 信息架构（PC）

```
主会话（聊天标题栏下）：
  [头像簇] 团队协作中 · 2 执行中 · 1 待确认   [▰▰▰▱▱ 1/5]   [待确认 1] [打开协作台]
  ─────────────────────────────────────────────────────────────────
右栏「团队」页签（任务指挥台）：
  [团队图标] 智能体团队                                      [开关]
  ┌ 周销售数据复盘                                1 / 5 完成 ┐
  │ ▰▰▰▱▱  2 执行中 · 1 空闲 · 1 已停止 · 实时              │
  └──────────────────────────────────────────────────────────┘
  ! 数据核对助手 · 等待确认   SQL 只读查询 · 3 分钟前   [去确认]
  [总览] [成员 4] [任务 5] [动态]
  ── 总览（默认）────────────────────────────────────────────
  正在发生 (2)
    [取数助手 · 执行中]  周销售 SQL 汇总
      ● 读取 sales_order.csv · 第 2 步               02:14  [发消息][叫停]
    [数据核对助手 · 待确认 1]  口径核对与冲突标注
      ● 等待确认：SQL 只读查询                       03:05  [去确认][发消息]
  任务流程 (5)                                        展开画布
    ◉ 周销售 SQL 汇总      取数助手        [执行中]
    ◉ 口径核对与冲突标注    数据核对助手    [可认领]
    ◉ 渠道异常归因          分析师          [完成]
      └ 渠道 A 近 7 天环比下滑 18.4%：退款口径差异 -11.2pt…
    ◉ 生成周报初稿          写手            [待前置]
    ◉ 终稿校对              未认领          [待前置]
  最近动态                                           全部动态
    消息 取数助手 → 数据核对助手 … 2 分钟前
    任务 渠道异常归因 · 完成 … 8 分钟前
  ─────────────────────────────────────────────────────────────
  [取数助手 ▾] [发给成员…                              ] [发送]   ← 常驻快捷发送
```

### 3.2 团队任务条（主会话顶部）

- 位置：聊天标题栏下、消息区上；**仅团队开启且有名册时显示**；团队关着零存在。
- 内容：成员头像簇（最多 4 个 + 余量）、「团队协作中」、`N 执行中 · N 待确认`、5 段任务进度条（完成绿 / 执行中蓝 / 可认领琥珀 / 待前置灰）、`1/5`、待确认角标、`打开协作台`（等价激活右栏「团队」页签）。
- 取代原顶栏 `TeamPill`：团队状态与入口收在这一条，避免顶栏再挂一颗重复的 pill。
- 数据来自现有 members + tasks（或统一聚合接口一次取回），不新开轮询：沿用 `wq:team-event` 去抖 + 15s 兜底。

### 3.3 右栏：任务指挥台

- **头部**：图标 + 标题 + 开关（沿用）；关闭时回「团队未开启」空态（场景 07）；有成员在跑先弹确认（场景 07）。
- **进度 hero**：会话标题 + `1 / 5 完成` + 5 段状态条 + 状态汇总（各状态分别计数，不再混写「空闲/离线」）。
- **待确认横幅**：有成员待审批/待回答时置顶——`成员 · 等待确认 / 工具 · N 分钟前 / 去确认`；点击打开该成员抽屉并定位审批卡（聚合接口见 §5.1）。
- **四个内嵌页签**（一个面板只做一件事）：
  - **总览**（默认）：正在发生（仅 RUNNING / 待确认成员的工作卡：当前任务、当前步骤、耗时、发消息/叫停/去确认）+ 任务流程（流程带，完成项带结果预览，点击任务弹详情）+ 最近动态（2 条）。
  - **成员**：完整名册（lead + 递归成员树），行内当前焦点、待确认黄标、行内动作；顶部「给 lead 派活」。
  - **任务**：状态筛选（全部/进行中/可认领/待前置/完成）+ 任务卡（负责人、结果首行）+「＋ 新建任务」（P2）+ 展开画布；点任务弹详情。
  - **动态**：统一时间轴（消息+任务事件，真实时间）、`全部/消息/任务` 筛选、未读；点消息打开成员抽屉，点任务开详情。
- **底部常驻快捷发送**：成员下拉（头像 + 状态点）+ 输入 + 发送，跨页签常驻。

### 3.4 任务详情与任务画布

- **任务详情弹层**：三段式——说明 / **结果**（`result`，保留换行可滚动）/ 事件时间线；头部状态 + 负责人；底部 `查看负责人会话`（打开成员抽屉）、`催办`（P2）、`关闭`。
- **全画布 DAG**：图例（五态色）+ `− / 100% / ＋ / 适应` 缩放；点节点右侧显示说明、结果、负责人（点击打开成员抽屉）与时间线；宽图可横向滚动；空态沿用。
- 不改任务板写语义（框架 CAS/依赖不动）。

### 3.5 成员抽屉（替代整页跳转）

- **入口**：成员行、总览工作卡、动态消息、任务负责人、待确认横幅。
- **形态**：右侧 480px 抽屉（覆盖在聊天主区右缘）：
  - 顶部：头像 + 成员名 + `所属团队`；动作 `叫停` / `展开整页 ↗` / 关闭；标签（绑定智能体 + 权限档位只读 + 直播中）。
  - 成员切换条：全部成员（头像 + 名字 + 状态点），一键切换。
  - 当前任务卡：任务标题 + 状态 + 当前步骤/结果摘要。
  - 成员会话：复用成员轮直播契约（`useMemberLiveView` / 同一套事件），底部输入框直接发给该成员（走 `/team/{root}/send` 或成员轮命令）。
  - 底部：`在主会话中展开整页 ↗`——仍然保留现有成员会话页（`/chat?sid=成员&teamRoot=根`）作为直链/刷新/完整 chat 能力的回退，成员页头部沿用「返回主会话」。
- 不显示「团队」页签的成员页约束保留；抽屉打开时不改变路由（可随时关掉回到主会话）。

### 3.6 顶栏与页签徽标

- 右栏「团队」页签数字 = 成员数；红点 = 未读/待确认（合用一个提醒，不叠两套）。
- 主会话顶部「团队任务条」承担原来的顶栏 `TeamPill` 状态与入口（未开启不出现）；成员会话页没有团队条与团队页签。
- `tabCount` 补 `team`；「+」菜单仍可打开团队页签（未开启时显示空态 + 开启按钮）。

### 3.7 移动端（H5）

- 当前 `/m/chat` 零团队入口；本轮补最小闭环：
  1. 会话开启团队时：顶栏团队图标（成员数/待确认点）+ 对话页顶部精简团队任务条（头像簇 + `2 执行中 · 待确认 1` + 5 段进度），点击打开**全高团队 sheet**。
  2. 团队 sheet 与指挥台同构：进度 hero + 待确认横幅 + 正在发生 + 任务流程 + 快捷发送；成员/任务/动态在 sheet 内切换。
  3. 点成员打开成员抽屉（移动端以全高 sheet 承载成员会话：当前任务 + 直播/历史 + 输入框 + 返回团队）；路由直链仍走 `/m/chat`（守卫已透传 query，需在 `MobileChatPage` 消费 `teamRoot`/`memberName`）。
  4. 移动端成员轮直播 P2 再评估（本轮成员会话退回历史回显即可）。
- 复用 `useTeamPanel` 数据层，移动端不另写取数逻辑。

---

## 4. 功能升级清单

### P0 — 地基修复（UI 之前必须做；承接 11-24 缺陷修复方案）

| 项 | 现状（代码证据） | 改法 | 验收 |
|---|---|---|---|
| **状态机闭合** | `AgentTeamService.setEnabled(false)` 调 `interruptMember` 写 `STOPPED`；重开不回落；无 `SUSPENDED` | 新增 `SUSPENDED`；关开关 → `suspendTree`（停轮 + evict + 落 `SUSPENDED`）；开开关 → `resumeTree`（`SUSPENDED/STOPPED` 回 `IDLE`）；唤醒起轮写 `RUNNING`、轮末写 `IDLE`；`listMembers` 保留显式态 | 关→全部已暂停，开→空闲，发消息→执行中→空闲；面板文案/样式同步 |
| **归属校验** | `TeamWebService.interrupt` 只验根归属，`interruptMember` 只判 `kind=team`；`send` 不校验成员存在 | `assertTeamMemberOf(rootId, memberId, uid)`：成员必须属于该根会话且归属当前用户；`send` 目标不存在 404；`interrupt`、`memberHistory`、`memberLive` 共用同一断言 | 拿别的树的成员 id 调 interrupt → 403；向不存在成员 send → 404 |
| **状态写入可靠** | `SessionTeamService.updateMemberState` 走 `updateById`，租户谓词下可能 0 行无异常 | 显式 wrapper + 校验影响行数（0 行抛 500）；团队所有写统一套 `asOwner(rootUserId)` 身份/租户 | 不存在的成员状态写入报错；面板状态实时翻转 |
| **唤醒统一入口** | `TeamWakeService.wake` 先查 `turnIdOf` 再异步起轮（check-then-act），并发只记 warn；多个入口各自调用 | 收口 `AgentTeamService.wakeMember`：本地占坑 Set 防并发 + 起轮失败回滚 `IDLE` + 轮末回调；`TeamWakeService` 只被这一入口调用（`WenquTeamClient` 的 MemberController.wake 改委托它） | 并发两次唤醒只起一轮且消息不丢；起轮异常状态回落 IDLE |
| **消息时间** | `TeamMessageVo.at` 恒为空串（`TeamMessagingOperations` 传 `""`） | 写读侧补时间：复用 `c_ai_team_store` 已有 `seq/updated_at`（消息落库行按 message id 取时间；经现有 `WenquMysqlBaseStore` 暴露批量查询，新代码不写裸 JDBC），`TeamMessageVo.at` 出真值 | 动态里消息带时间且排序正确 |
| **统一动态口** | `TeamPanel.buildFeed` 每次刷新对前 12 个任务逐个拉事件（N+1），消息/任务无统一排序 | 新增 `GET /team/{rootId}/feed?limit=50`：服务端合并「最近消息 + 根会话任务事件」按时间倒序返回统一条目（新读模型 + Mapper；任务事件读写收编到 Mapper，避免继续裸 JDBC） | 面板一次请求拿到完整动态；无 N+1 |
| 成员唯一性约束（可选） | 代码已有同名复用/换人 409；DB 无唯一索引 | 先查存量有无同名重复；无重复再评估是否加唯一键（有重复先收敛） | 同名 spawn 两次只有一条会话（代码路径已满足，索引作为兜底） |

### P1 — 协作台 UI（核心）

| 项 | 改动 |
|---|---|
| **组件拆分** | `TeamPanel.vue`（壳 + 头部/开关）拆出 `components/team/TeamPanelShell.vue`、`TeamMissionHeader.vue`、`TeamOverviewTab.vue`、`TeamMemberTab.vue`、`TeamTaskTab.vue`、`TeamFeedTab.vue`；新增 `TeamStrip.vue`（主会话顶部任务条）与 `MemberDrawer.vue`（成员抽屉）；数据/轮询/缓存/未读抽 `chat/useTeamPanel.js`（`@ts-check`）；状态映射抽 `chat/teamStatus.js` 单一真源。拆分时 scoped 样式随子组件走，过 `test/templateBindings.test.mjs`、`test/splitChildStyles.test.mjs` |
| **任务指挥台** | 进度 hero + 待确认横幅 + 总览/成员/任务/动态四个页签 + 底部常驻快捷发送；总览只放「正在发生（工作卡）+ 任务流程 + 最近动态」；状态汇总修正为各状态分别计数 |
| **团队任务条** | 主会话顶部：头像簇 + 执行中/待确认计数 + 5 段进度 + 待确认角标 +「打开协作台」；取代原顶栏 TeamPill；事件去抖刷新 + 15s 兜底 |
| **任务流程带** | 从平铺列表改为流程带（状态圆点连线、负责人、完成项结果预览）；任务页签支持状态筛选 + 任务卡 + 结果首行 +「＋ 新建任务」（P2）；详情弹层补 `result` 段与「查看负责人会话」；DAG 加图例/缩放/结果与成员跳转 |
| **成员抽屉** | 右侧 480px 抽屉：身份标签 + 叫停/展开整页 + 成员切换条 + 当前任务卡 + 成员轮直播会话 + 输入框；复用 `useMemberLiveView`，直链仍走成员会话页 |
| **动态区** | 统一 feed 时间轴；`全部/消息/任务` 筛选；未读红点（页签 + 任务条角标）；消息点击打开成员抽屉；成员下拉带状态/头像 |
| **顶栏/页签** | `tabCount` 补 `team`（成员数）；团队数字/红点口径统一；移除顶栏 TeamPill 重复状态 |
| **移动端** | 顶栏团队图标 + 对话页团队任务条 + 全高团队 sheet（指挥台同构）+ 成员 sheet / 成员页 query 透传 |

### P2 — 用户侧操作与审批聚合

| 项 | 内容 |
|---|---|
| **用户建任务/指派** | `POST /team/{rootId}/tasks`（标题/说明/指派给成员/前置依赖）→ 调框架 `createTask` + 可选 `assignTask`（触发既有的指派唤醒与事件账本）；任务详情加「指派 / 催办（发消息给负责人）/ 标记失败」；任务卡头部加「＋ 新建任务」 |
| **待确认聚合** | 根会话下所有成员会话的待审批/待回答计数：复用 `/tool-approval/pending` 同源查询按 `rootSessionId` 聚合，进 `TeamMemberVo` 或独立 `GET /team/{rootId}/pending`；面板成员行黄标 + 顶栏黄点 + 点击跳成员页对应卡 |
| **手动加成员** | 用户指定智能体建成员：`POST /team/{rootId}/members`（可选成员名 + `agentId`，必须在该 lead 的 `consultCandidates` 清单或 lead 自身）；复用 `spawnMemberSession` 的解析/复用/409 规则；空清单时只可选 lead 自身；改名/移除沿用框架 shutdownMember（标记 `STOPPED`），不做硬删 |
| **成员负责范围/产出** | 与 2.0 P1「每个成员绑定负责范围 + 允许工具 + 产出物」对齐的延伸项，需单独数据设计，本方案不展开 |

### P3 — 与 2.0 主线的衔接（本方案不做）

目标/团队/交付共用 `goalId`、任务交付包与证据卡、团队模板上市场——属于《问渠2.0复审》P0/P1/P2 的独立线，本方案只保证团队数据形状可被后续引用（成员/任务/动态都按 `rootSessionId` 归集）。

---

## 5. 接口与数据改动

### 5.1 后端

| 类型 | 接口/数据 | 说明 |
|---|---|---|
| 行为修正（不改形状） | `POST /team/{rootId}/enabled`、`/interrupt`、`/send` | 开关语义改 `SUSPENDED/IDLE`；interrupt/send 归属与存在性校验；状态写入行数校验 |
| 字段补值 | `GET /team/{rootId}/messages`（`TeamMessageVo.at`） | 从 `c_ai_team_store` 取时间；形状不变 |
| 新增（P1） | `GET /team/{rootId}/feed?limit=50` | 汇总「消息 + 任务事件」统一时间轴条目；替代前端 N+1 拉取 |
| 新增（P2） | `POST /team/{rootId}/tasks`、`POST /team/{rootId}/tasks/{taskId}/assign`、`POST /team/{rootId}/tasks/{taskId}/nudge` | 用户侧写操作走 `TeamWebService` → 新协作服务 → 框架 `TeamClient`；Controller 保持薄、依赖 ≤8、不注入 Mapper |
| 新增（P2） | `POST /team/{rootId}/members`、`GET /team/{rootId}/pending` | 手动加成员 / 待确认聚合；成员 VO 可加 `pendingCount`（默认 0） |
| 数据表 | 无新系统配置；无必改表 | 消息时间读现有 `c_ai_team_store`；任务事件与动态口按规范用 Mapper（不新增裸 JDBC）；`c_ai_session` 唯一索引可选 |

**当前任务推导**：不新增接口字段——前端用 `tasks.nodes` 中 `ownerName === 成员名` 且 `state === IN_PROGRESS`（或已指派 READY）取第一条作为「当前任务」；数据源仍是任务板唯一真相。

### 5.2 前端拆分与文件落点

| 文件 | 职责 | 备注 |
|---|---|---|
| `web/src/components/team/TeamPanelShell.vue` | 右栏壳：标题、开关、内嵌页签容器、底部快捷发送 | 从现 `TeamPanel.vue` 迁入 |
| `web/src/components/team/TeamMissionHeader.vue` | 进度 hero + 待确认横幅 | 进度条按任务状态分段 |
| `web/src/components/team/TeamOverviewTab.vue` | 正在发生（工作卡）+ 任务流程 + 最近动态 | 默认页签 |
| `web/src/components/team/TeamMemberTab.vue` | 成员树 + 行内当前焦点/动作 + 给 lead 派活 | 复用 `AgentAvatar` |
| `web/src/components/team/TeamTaskTab.vue` | 状态筛选 + 任务卡 + 任务流程/详情 + 画布入口 | 详情含 `result` 与成员跳转 |
| `web/src/components/team/TeamFeedTab.vue` | 统一时间轴 + 筛选 + 未读 | 点击消息打开成员抽屉 |
| `web/src/components/TeamStrip.vue` | 主会话顶部团队任务条 | 取代顶栏 TeamPill；仅团队开启且有名册时显示 |
| `web/src/components/team/MemberDrawer.vue` | 右侧成员抽屉（切换条/当前任务/直播/输入框） | 复用 `useMemberLiveView`；直链仍走成员会话页 |
| `web/src/chat/useTeamPanel.js` | 取数、轮询、`wq:team-event` 去抖、缓存、未读游标、待确认聚合 | `@ts-check`；可单测 |
| `web/src/chat/teamStatus.js` | 成员/任务状态 label/class/排序权重 | 单一真相源，`TaskDagBoard`/`TeamStrip`/抽屉共用 |
| `web/src/h5/MobileTeamSheet.vue` | 移动端团队 sheet（指挥台同构） | 复用 `useTeamPanel`；懒加载守住首屏预算 |

### 5.3 文案调整（遵循「只写状态与约束」）

| 位置 | 现在 | 改为 |
|---|---|---|
| 成员空态 | 还没有成员，让助手「委派」一位试试 | 还没有成员 + 按钮「给 lead 派活」 |
| 团队未开启 | 开启后，本会话派出的子助手会变成可继续、可发消息的成员 | 保留主句；必要时只在 title 给细节（不写解释型旁注） |
| 发送成功 | 已发给成员，空闲的会被叫起 | 已唤醒成员 / 已进入收件箱，本轮结束后处理 |
| 成员状态 | 空闲/离线混写 | 执行中 / 空闲 / 已暂停 / 已停止 / 离线（各自计数） |
| 任务状态 | 待前置 / 可认领 / 执行中 / 完成 / 失败 / 已取消 | 保留；任务详情补「结果」段标题 |

---

## 6. 分期与交付顺序

| 批 | 内容 | 改动面 | 验证 |
|---|---|---|---|
| **B0 原型与效果图** | ✅ 已出（v2 结构重做）：7 景可交互 HTML + PNG 截图（指挥台总览 / 面板三视图 / 任务画布 / 任务详情 / 成员抽屉 / 移动端 / 状态边界） | `design/mockups/智能体团队-UIUX升级/` | 用户确认视觉与交互后再进入 B1 |
| **B1 P0 地基** | 状态机/归属/写入校验/唤醒入口 + 消息时间 + 统一 feed + 后端单测 | `AgentTeamService`、`TeamWebService`、`SessionTeamService`、`TeamWakeService`、`WenquTeamClient`、`TeamMessagingOperations`、新 feed 读模型、`TeamController` | `mvn verify` 全绿 + 8091 实机：开关两态、叫停、越权 403、并发唤醒、消息时间 |
| **B2 P1 指挥台** | 组件拆分 + 状态模块 + 任务指挥台（进度 hero/待确认横幅/总览·成员·任务·动态页签/流程带/快捷发送）+ 主会话团队任务条 + 页签角标 | `web/src/components/team/**`、`components/TeamStrip.vue`、`useTeamPanel.js`、`teamStatus.js`、`ChatRightPanel.vue`、`ChatPage.vue`、`useChatPageView.js` | 前端 lint/typecheck/test/e2e 全绿 + 5802 真机走查（含 iPad 400px） |
| **B3 P1 成员抽屉/移动端** | 右侧 480 成员抽屉（切换条/当前任务/直播/输入框/展开整页）+ 移动端团队图标/任务条/sheet/成员页返回 | `components/team/MemberDrawer.vue`、`ChatPage.vue`、`ChatHeaderBar.vue`、`MobileChatPage.vue`、`MobileTopBar.vue`、`MobileTeamSheet.vue` | 390×844 与 1280×800 真机 + 成员切换 + 展开整页 + 返回主会话 |
| **B4 P2 用户操作** | 建任务/指派/催办、待确认聚合、手动加成员 | `TeamWebService` + 新协作服务 + `TeamController` + 前端弹窗/黄标 | 8091 实机全链 + 权限/归属回归 |

每批独立可回滚：B1 行为变化对存量团队等价（除关→开状态修正），B2/B3 是纯 UI，B4 是加法。

---

## 7. 验证与回归清单

**后端单测（新增/补充）**
1. `setEnabled(false)` → 成员 `SUSPENDED`；`setEnabled(true)` → `IDLE`；`interrupt` → `STOPPED`；唤醒 → `RUNNING` → `IDLE`。
2. `interruptMember` / `send` 传入别的树的成员 → 403/404，目标状态不变。
3. `updateMemberState` 写 0 行 → 抛 500。
4. `wakeMember` 连续两次 → 只起一轮；起轮异常 → 状态回 `IDLE`。
5. `TeamMessageVo.at` 非空且按时间倒序；`/feed` 合并排序与条数正确。
6. 用户建任务/指派 → 框架任务板可见、事件账本有记录、被指派成员收到唤醒；空委派清单时手动加成员只允许 lead 自身。

**前端单测**
7. `teamStatus.js` 状态映射与排序权重；`useTeamPanel` feed 排序/未读游标/成员下拉默认值；组件拆分后装配守卫（`templateBindings`、`splitChildStyles`）零新增白名单。

**真机回归（按 wenqu-dev 第三闸）**
8. 8091 + 5802 真实模型：开团队 → 派 2 成员 → 面板看到当前任务/状态 → 发消息唤醒 → 关开关（全员已暂停）→ 开开关（空闲）→ 叫停 → 成员页直播 → 任务 A→B 依赖 → 任务详情看到结果。
9. 回归面：普通问答（团队关闭）零新入口/零回归；右栏页签恢复与缓存；`wq:team-event` 静默开页签；iPad 400px 名字不被挤；移动端 390 宽度团队 sheet 无横向溢出；成员页返回主会话恢复团队页签。
10. 越权与身份：A 用户对 B 团队的成员调 interrupt/send → 403/404；切换账号无上账号缓存。

---

## 8. 风险与边界

| 风险 | 处理 |
|---|---|
| 拆 `TeamPanel.vue` 引发装配回归（2026-11/12 事故史：漏 scoped 样式、`_ctx.X` 未绑定、TDZ） | 拆分前先补装配/数据层单测；样式随子组件带 `src`；过 `templateBindings.test.mjs` 与 `splitChildStyles.test.mjs`；不夹带接口改名 |
| 后端改 belong/状态写入后暴露原本静默的失败 | 按 11-24 方案：状态写入 wrapper 与 `asOwner` 同批上线；不吞异常 |
| 动态 feed 读模型与框架 store 语义漂移 | feed 只读不写；任务状态仍以框架任务板为准；消息时间只补展示字段 |
| 多副本限制 | 维持 ADR §6 单副本前提；本方案不解决跨副本唤醒/序号（不在本轮范围） |
| 框架限制（任务板 500 / 名册 100 / 无消息时间） | 读侧补齐；分页/换 TeamClient 不在本轮 |
| 移动端补齐后 H5 包体 | 团队 sheet 懒加载（动态 import），不进入首屏预算（`check-h5-budget` 守住 300KB gzip） |
| 用户写操作扩大权限面 | 建任务/指派/加成员全部只对会话属主开放；成员权限仍封顶根会话；不跨会话、不跨用户 |

---

## 9. 待拍板

1. **成员查看形态**：v2 原型已按「右侧 480 成员抽屉」做（就地直播 + 发消息 + 切换成员 + 展开整页保留）。抽屉需复用 `useMemberLiveView` 的渲染层，工作量高于整页切换器；**建议采用抽屉**（用户明确嫌原方案「和现在差不多」），成员会话页继续作为直链回退。
2. **用户侧写操作范围**：只做「建任务 + 指派 + 催办」，还是把「手动加成员」一起做？**建议分两批**：B4 先任务操作 + 待确认聚合，手动加成员随后。
3. **关闭团队确认**：有 RUNNING 成员时关闭是否弹二次确认（说明成员与任务保留、可重开）？**建议弹一次**。
4. **未读游标**：localStorage（按 uid+根会话，随 `teamPanelCache` 清理）还是后端事件游标？**建议 localStorage**，不新增表和后端状态。
5. **移动端范围**：本轮做「查看成员/任务/动态 + 发消息 + 进入成员页（历史）」，成员轮直播是否同步上移动端？**建议直播放 P2**。
6. **原型确认**：v2 原型已出（7 景可交互 HTML + 截图，见文首「原型」）；请确认视觉与交互口径后再进入 B1 编码。

---

## 10. 变更记录

| 日期 | 变更 |
|---|---|
| 2026-12-22 | 首版方案：现状盘点（代码核实 6 个核心问题）+ P0 地基修复 + P1 协作台 UI + P2 用户侧操作 + 待拍板 6 项 |
| 2026-12-22 | 补可交互原型：`design/mockups/智能体团队-UIUX升级/智能体团队-UIUX升级.html` + 6 张截图（assets/） |
| 2026-12-22 | 用户反馈「和现在差不多」→ 原型 v2 结构重做：右栏改任务指挥台（进度 hero/待确认横幅/四页签/流程带）、主会话加团队任务条、成员改右侧抽屉、移动端同步；方案 §3/§4/§5.2/§6/§9 同步；7 张截图 |

## 11. 落地记录（2026-12-22）

- **后端**：`GET /team/{rootId}/feed`（消息+任务事件统一时间轴，消息 `at` 取 c_ai_team_store.updated_at）、`GET /team/{rootId}/pending`（成员待确认聚合）；
  `setEnabled` 关闭落 `SUSPENDED` / 开启恢复 `IDLE`；`interrupt`/`send`/成员历史补成员归属与存在性校验；`updateMemberState` 写 0 行抛错；`TeamWakeService` 起轮/收尾写 RUNNING/IDLE 且保留 STOPPED/SUSPENDED。
- **前端**：右栏改为任务指挥台（进度 hero / 待确认横幅 / 总览·成员·任务·动态四页签 / 底部快捷发送）；主会话顶部 `TeamStrip` 团队任务条取代旧 TeamPill；新增 `TeamMemberDrawer` 右侧成员抽屉（历史、实时直播、切换、发消息、展开整页）；任务详情/画布补结果与负责人跳转；移动端 `MobileTeamBar` + `MobileTeamSheet` + 成员抽屉。
- **移除旧逻辑**：删除 `TeamPill.vue`、旧 `TeamPanel` 三卡实现、前端旧「逐任务拉事件」拼动态逻辑，不做旧形态兼容。
- **验证**：`mvn -o -B verify` 709 测通过 / Checkstyle 0；前端 lint、typecheck、`npm test` 770、build、e2e 24 全绿；8091 实机接口 + Playwright 真机页面（PC 总览/成员/任务/详情/画布/抽屉、移动端 bar+sheet）走查通过。
- **本地真机全链路（最终验证）**：用生产同步来的真实模型 `qwen3.8-max` + 真实团队智能体在 8091 跑完「周销售数据复盘」：4 个任务按依赖全部 `COMPLETED`，4 位成员全部 `IDLE`，成员完成自动唤醒 lead，lead 最终交付汇总里任务板四项均 ✅；聊天消息 `fail_msg/warn_msg` 为 0，5 个会话过程台账 error/warn/error-tool 为 0；Playwright 走查 5802：团队条 `4 / 4 · 0 执行中`、指挥台总览/任务页签全绿、页面无 error/warning 告警条（仅 ant-design 既有弃用 console 提示）。
- **真机排障发现并修复（已进最终 `mvn verify` 711 测 / Checkstyle 0）**：
  - 成员轮 `AgentxTeamMode` 也调 `ensureTeam` 把 `leadAgentByRoot/meta.leadRef` 覆盖成成员智能体 → 后续 `spawnMember` 委派清单校验误报「未列入清单」；改为只有 lead 轮更新 lead 身份。
  - 并行 `createTask` 在 `LocalTeamClient` 里读到同一任务数、撞出相同 `task-1` 报 `create cas failed`；`WenquTeamClient.createTask` 按团队串行化创建。
  - 活轮中到达的团队唤醒被跳过、活轮收尾后不再被叫醒（lead 汇总停在旧状态）；新增 `TeamWakeDeferrer` 等活轮收尾补唤醒；`TeamLeadResolver` 从团队 `meta.leadRef` 解析根会话 lead 身份，避免会话行不锁智能体时回落到默认 `wenqu`（还会把团队工具弹成待审批）。
  - lead 先 `assignTask` 再 `spawnMember` 时成员永远停在 IDLE；`spawnMemberSession` 只对「名下任务已可认领」的新成员补唤醒，阻塞任务留给 lead 收完成通知后叫起，避免一建出来就撞 blocked conflict。
  - 团队唤醒轮收件箱 `<system-notification>…</system-notification>` 被模型带回正文开头；`AnswerBody` 显示层剥离该协议块（团队动态仍在协作台）。
- **本地实机数据**：`wenqu_ai` 库最终实机会话 `c90c47bba3804199a8924d7db3e850b4`（2026-12-22，4 成员 / 4 任务 / 全完成，真实模型执行，无演示种子）；8091 + 5802 已启动供查看。
