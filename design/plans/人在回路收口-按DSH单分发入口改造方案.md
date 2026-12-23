# 人在回路（HITL）收口方案：按 DSH「单一分发入口」重做审批 / 提问 / 计划三张卡的裁决链路

> 结论：三张卡（工具审批 / askUser 提问 / 执行计划）目前并存**两套投递通道**——新栈框架待办（`FrameworkAnswerService`）与旧阻塞引擎的内存挂起账（`HitlDecisionService` + `HitlPendingRegistry`）。
> 旧通道的产卡入口已经没有生产调用方（单一引擎已收敛），但四个裁决入口仍各自手写「框架先收 → 旧通道回退 → CONTINUED 收尾」，漏一处就是一次线上 bug，旧通道还会把框架卡片误写成 `TIMEOUT`。
>
> 按 DSH `user-approval` 的思路收口：**一个裁决服务、一份卡片状态真相源、闭合的投递结果、旧内存通道整体退役**，入口层只做协议适配。
> 借架构不搬代码：实现全部落在问渠服务层 + 现有 `Agentx*` 框架通道。

---

## 0. 症状与已核实的根因（2026-12-23 实查）

### 0.1 最近暴露的 bug

| 现象 | 根因 | 证据 |
| --- | --- | --- |
| 点「忽略」提示「提问已结束，这次作答没能送达智能体」 | `HitlWebService.answerAgentAsk` 的框架投递被 `if (!ignore && …)` 挡住，忽略只走旧内存注册表 `resolveAskIgnore`；框架待办的句柄只挂在框架会话上，旧表查不到 | 日志 `logs/wenqu.log` 21:10:12 `[ASK] 唤醒句柄已不在，忽略动作无处生效: askId=call_00_D7E3Etj74KENrqXlKsQW3315`；`HitlWebService.java:154-169` |
| 忽略失败的副作用：刷新后卡消失 | `HitlAskService.resolveAskIgnore` 查不到句柄时执行 `markAskResolved(askId, "TIMEOUT", …)`，把框架仍挂着的卡在 DB 里标成终态 | `HitlAskService.java:104-108` |
| 会出现「可多选」却没有选项、只能自己输入 | 模型传 `options: []` + `multi: true`；工具 schema 只 `required: question`，`multi` 与 `options` 无联动校验，建卡/落库/读侧都不归一 | `AskUserTool.java:33-46`；事件 5426 payload；`AgentxAskCard.java:25-43` |
| 分享页 / 开放运行 v1 各写一份裁决顺序 | 同一语义在四个入口各写一遍：`HitlWebService`、`ShareTurnControlService`、`RunControlService`；本次忽略 bug 在 `RunControlService.resolveAsk` 同样存在 | `RunControlService.java:128-140` |

### 0.2 现状事实（代码实查，不是推测）

- **只有一张引擎**：`ChatEngineFactory` 单一分派 AgentScope 框架引擎，手写运行时已下线（`ChatEngineFactory.java` 类注释）。
- **旧通道产卡入口已死**：`HitlDecisionService.openAsk / openPlan / openApproval` 在 `src/main/java` 中**零调用方**；`AskUserTools.askUser` 的 `CTX_ASK` 从未被注入（任何调用都只会回「工具当前不可用」）。`HitlPendingRegistry` 的三张 `ConcurrentMap` 只被旧 `resolve*` 方法读取。
- **旧通道裁决入口仍在被当成兜底调用**：
  - 登录侧 `HitlWebService`：`resolveToolApproval` / `answerAgentAsk` / `resolvePlanApproval`
  - 游客分享 `ShareTurnControlService`：`guestAnswerAsk` / `guestResolvePlan`（游客侧只走框架，忽略文案硬编码）
  - 开放运行 v1 `RunControlService`：`resolveTool` / `resolveAsk` / `resolvePlan`
  - 恢复列表三套：`listPendingToolApprovals` / `listPendingAsks` / `listPendingPlans`（+ 分享页 `guestPending*`），`live` 判定与死卡清扫散在 `HitlWebService` 的静态方法里
- **框架通道才是活路**：`AgentxPendingAnnouncer` 发帧并落 `c_ai_tool_approval`；`FrameworkAnswerService` 负责投递（本副本 `session.respond` / 跨副本 `AgentxCluster.forwardAnswer` / 重启后 `resume` 接回）；`AgentxTurnSupport` 前台超时落 `CONTINUED`；`AgentxPendingAbandoner` 叫停/超时落终态。
- **返回类型太粗**：`FrameworkAnswerService.respondAsk / respond / respondPlanApproval` 全返回 `boolean`，把「不属于框架」「会话忙可重试」「已终态」「投递成功」混成一个 false；调用方只能盲猜着回退旧通道。
- **终态写入多路、规则不一致**：`HitlApprovalStore.resolveFrameworkPending` 无条件覆盖任意状态；`HitlAskService.markAskResolved` 只认 `PENDING`；`closeContinuedAsk` 只认 `CONTINUED`；`markAskContinued` 只认 `PENDING`——各写各的 CAS 判据。

---

## 1. 对照 DSH 的「基本路线」

依据：本机 `~/IdeaProjects/deepseek-harness/docs/subsystems/approval.zh.md` + `packages/interaction/user-approval/src/index.ts`。

| DSH 的做法 | 我们现状 | 本方案收口到 |
| --- | --- | --- |
| 单一 seam `ctx.approval`：共享请求/结果词汇、唯一分发服务、审计成对 | 四个入口各自拼「框架→旧→continued」三段式 | 一个 `HitlCardService`，入口只做协议转换 |
| 闭合 outcome（`allowed-once / rejected / cancelled / unavailable`），`unavailable` fail-closed | `boolean` 混了四种含义；失败回退旧通道还会写坏 DB | 闭合 `HitlOutcome`：`DELIVERED / LATE_ANSWER / BUSY_RETRY / NOT_FOUND / FORBIDDEN / GONE`；不确定一律 fail-closed |
| 请求不带参数副本，UI 按 `callId` 挂到已流式的工具调用 | 卡片参数 `request_args` + SSE 帧两处各自拼 | 保留 DB 行作为请求体唯一副本，恢复/帧都从同一处解析（已接近，收口解析函数） |
| 会话日志持久化，回放可重建待办 | 卡片行在 `c_ai_tool_approval`，框架状态在 stateStore；靠 `live` 标注区分可答/死卡 | DB 行 = 卡片真相源；框架会话 = 唯一唤醒句柄；`live` 统一由服务计算 |
| 没有第二套内存挂起账 | 旧 `CompletableFuture` 三张内存表仍在被入口调用 | 整体退役（唯一引擎已定，无存量需要它） |

---

## 2. 不变量（设计与验收都以此为准）

1. **唯一真相源**：卡片本体 = `c_ai_tool_approval` 行；唤醒句柄 = 框架会话（`AgentSession.respond`）。内存只允许存「归属缓存」（`pendingOwner` / `held`），**不允许再出现第二套等待 future**。
2. **唯一裁决入口**：登录 / 游客 / 开放运行 v1 / 未来任何入口都只调 `HitlCardService.resolve*(id, decision, actor)`；入口层不做「哪条通道试一下」的判断。
3. **闭合结果、fail-closed**：裁决返回闭合枚举；`BUSY_RETRY` 不写 DB、不改状态、提示稍后重试；`NOT_FOUND / GONE / FORBIDDEN` 不改 DB；**任何失败路径都不允许顺手把行写成终态**。
4. **终态单写、CAS 迁移**：所有状态迁移经同一个 `HitlCardStore.transition(id, expectStatus, newStatus, …)`；只允许 `PENDING` 进入终态（`CONTINUED` 例外，走专属迁移 `CONTINUED → ANSWERED`）；重复提交幂等。
5. **卡片状态机一处定义**：
   ```
   PENDING ──作答/批准/拒绝/忽略──► ANSWERED | APPROVED | REJECTED
   PENDING ──前台等待超时────────► CONTINUED ──迟到作答──► ANSWERED
   PENDING ──叫停/宽限超时/进程中断► STOPPED | TIMEOUT | INTERRUPTED
   ```
   每个箭头只有一个写入点，禁止「先写终态再投递」。
6. **卡片数据发卡前归一**：`options` 为空/缺省时 `multi` 不成立（不落库、不下发「可多选」）；选项截断规则与工具描述一致；读侧不再二次猜。
7. **投递成功才写终态**：框架投递（本副本/跨副本/重启 resume）返回 `DELIVERED` 后才落终态并回成功；旧文案口径不变（忽略 = `AskAnswerText.IGNORED`，不替用户选）。

---

## 3. 目标结构

### 3.1 新协作者：`HitlCardService`（唯一裁决 + 卡片查询门面）

放在 `com.wenqu.ai.agent.hitl`（或 `service/hitlapi`，见待拍板）。对外只暴露三类裁决 + 三类恢复查询：

```java
// 裁决（闭合结果）
AskOutcome   resolveAsk(String cardId, AskDecision decision, String actorUid)
ApprovalOutcome resolveApproval(String cardId, ApprovalDecision decision, String actorUid)
PlanOutcome  resolvePlan(String cardId, PlanDecision decision, String actorUid)

// 恢复/查询（与当前 VO 契约不变）
List<HitlAskCardVo>    listPendingAsks(String sessionId, String actorUid)
List<HitlToolApprovalVo> listPendingApprovals(String sessionId, String actorUid)
List<HitlPlanCardVo>   listPendingPlans(String sessionId, String actorUid)
```

内部流程（三类卡同一骨架，差异只在参数拼装与文案）：

```
resolve(cardId, decision, actor):
  1. card = store.find(cardId)                    // 行不存在 → NOT_FOUND
  2. 校验 actor 归属（登录按 uid；游客按会话归属的 caller 判定）→ 不符 FORBIDDEN
  3. 按行状态分流：
       PENDING   → 4
       CONTINUED → 仅作答：store.closeContinued() → LATE_ANSWER（调用方回 continued=true）
       其他终态   → GONE（幂等，不改 DB）
  4. 按卡类型拼投递体：
       askUser:       ignore ? AskAnswerText.IGNORED : AskAnswerText.toModelText(answers)
       planApproval:  approve/revise/supersede/reject 的 reason + outcome
       approval:      approve(scope)/reject(reason)
  5. delivery = framework.deliver(cardId, kind, body)   // 返回 DELIVERED | BUSY | NOT_FOUND
  6. DELIVERED → store.transition(PENDING → 对应终态) → return DELIVERED
     BUSY      → return BUSY_RETRY（不写 DB；入口提示稍后可重试）
     NOT_FOUND → 这是历史孤儿行：store.transition(PENDING → INTERRUPTED) → return GONE
```

要点：
- **删掉「框架不认就回退旧通道」**：唯一引擎下 `NOT_FOUND` 只能说明句柄已随进程/重启消失（历史孤儿），收口为 `GONE` 并在恢复列表里清扫，**不做旧通道投递**。
- 归属校验从 `HitlWebService` / `RunControlService` / `ShareTurnControlService` 三处挪进来；入口层只保留 HTTP 语义翻译（`ResultJson` / `BizException` / 游客文案）。
- 「本次会话都允许」的批量放行（`resolveSiblingsAfterSessionGrant`）留在框架侧，由 `resolveApproval(scope=session)` 委派。

### 3.2 `FrameworkAnswerService` 返回闭合投递结果

- 新增 `enum Delivery { DELIVERED, BUSY, NOT_FOUND }`（或 record 带原因），替换 `respond*` 的 `boolean`：
  - 本副本 `respondWhenIdle` 超时仍忙 → `BUSY`（不再与「不属于框架」混淆）
  - 没有 `pendingOwner` 且 `resume` 返回 null → `NOT_FOUND`
  - 跨副本 `forwardAnswer` 无回话 → `BUSY`（持有者未确认，可按重试处理）
  - `respondRaw` 等内部入口同步适配
- `HitlWebService` / `RunControlService` / `ShareTurnControlService` 只消费 `HitlOutcome`，不再直接碰 `frameworkSessions.respond*`。

### 3.3 旧通道退役清单

| 删除/退役 | 理由 |
| --- | --- |
| `HitlPendingRegistry` 三张内存表 + `HitlDecisionService.WaitHandle` | 唯一等待句柄是框架会话；旧 `CompletableFuture` 零生产产卡方 |
| `HitlAskService.openAsk / resolveAsk / resolveAskIgnore / buildCombinedAnswer` | 产卡零调用；裁决由 `HitlCardService` 接管；`resolveAskIgnore` 的 TIMEOUT 污染一并消失 |
| `HitlPlanService.openPlan / resolvePlanApproval / handle* / releasePlans`（等待分支） | 同上 |
| `HitlApprovalStore.openApproval / resolveApproval / releaseSessionWaits / releaseAsks`（等待分支） | 同上 |
| `AskUserTools.askUser`（Spring AI @Tool）+ `AskUserToolProvider` | `CTX_ASK` 从未注入；框架侧 `AskUserTool` 是唯一提问工具；确认 `ToolFamily` 装配不引用后删除（注意当前工作区有未提交的 `ToolFamily` 改动，分开核对） |
| `HitlDecisionService.terminateSessionWaits / release*` 旧等待解绑 | 收口时点唯一在 `AgentxPendingAbandoner` / `FrameworkPendingService.markPendingTerminal`（框架侧已有） |

**保留并抽出的读/写侧**（新类 `HitlCardStore`）：
- `find(id)` / `getView(id, actor)` / `listPending*(sessionId, actor)` / `planVersionOf` / `parsePlanDraft`
- `recordPending(...)`（现 `recordFrameworkPending`）
- `transition(id, expectStatus, newStatus, answer)`（CAS，单写口）
- 列表的 `live` 标注与死卡清扫（现 `HitlWebService.withFrameworkLive*` / `pruneDead*` 静态方法收进来，登录/分享/开放运行共用）
- `pendingInteractionRemainingMs` / `pendingSameToolUnderRoot` 等读方法保留并迁到新服务
- 调用方迁移：`SubAgentBranchExecutor`、`PlanLineageService`、`TeamWebService`、`ChatService` 按需改调 `HitlCardStore` / `HitlCardService`

### 3.4 卡片数据归一（并入本次）

- 在**建卡唯一入口**（`AgentxAskCard.askCard` / 落库前）做归一：`options` 去空/截断至 3 项；`options` 为空时不下发、不落 `multi`；`multi` 仅在有候选时成立。前后端共享同一口径（前端 `askUserView` 已按 `options`/`multi` 渲染，归一后自然不再出现「可多选无选项」）。
- 工具描述（`AskUserTool`、`AskUserTools`）补一句「无候选时不要置 multi」。
- 注意：已落库的历史卡片（含当前会话 5426）保持只读历史展示，不回改数据。

---

## 4. 分批实施

> 每批独立可上线、可回滚；批内不夹带 UI 交互改动，恢复接口字段保持不变（前端无需改）。

### 批 1：裁决收口 + 闭合投递结果（止血，改行为）

- 改 `FrameworkAnswerService`：`respondAsk / respond / respondPlanApproval` 返回 `Delivery`（新增小枚举，类内或公共）；`AgentxCluster.forwardAnswer` 无回话归 `BUSY`。
- 新增 `HitlCardService` 的**裁决路径**：接入登录 `HitlWebService`、分享 `ShareTurnControlService`、开放运行 `RunControlService` 三处；删除三处各自的三段式与硬编码文案。
- 改 `HitlWebService.answerAgentAsk`：忽略走统一裁决（与本轮已修的热修等价，但由服务内部处理）；`BUSY` 返回可重试提示而不是「提问已结束」；`NOT_FOUND` 才落 `INTERRUPTED`。
- 同步停用旧 `resolve*` 调用（本批先保留旧类编译，入口不再调用）。
- 测试矩阵（新 `HitlCardServiceTest`）：
  - 卡类型 × 裁决（answer/ignore、approve/reject(+scope)、approve/revise/reject/supersede）× 持有态：
    `本副本 live`、`跨副本 live`、`BUSY`（会话忙）、`NOT_FOUND`（孤儿行）、`CONTINUED`（仅回答合法、忽略 → GONE）、`已终态`、`非本人`
  - 断言：BUSY/终态/越权时 **DB 状态不变**；成功时终态只写一次；重复提交幂等
  - 迁移 `HitlWebServiceAskIgnoreTest` 的断言到新服务

### 批 2：旧通道退役 + `HitlCardStore` 提取（去结构，不改行为）

- 从 `HitlDecisionService / HitlAskService / HitlPlanService / HitlApprovalStore / HitlPendingRegistry` 抽出 `HitlCardStore`（行读写 + CAS 状态迁移 + 查询/版本链/live 清扫）。
- 删除旧 `open*` / `resolve*` 等待路径、`WaitHandle`、三张内存表、`terminateSessionWaits` 旧解绑；删除 `AskUserTools` / `AskUserToolProvider`（先确认工具面装配无引用）。
- 迁移 4 个读调用方（`SubAgentBranchExecutor` / `PlanLineageService` / `TeamWebService` / `ChatService`）。
- 迁移/重写依赖旧通道的测试：`ApprovalRecoveryLocalTest`、`AskContinuedAnswerLocalTest`（保留 DB 状态机断言，改调新 store/service）。
- 恢复端点的 `live` / `pruneDead` 收进 `HitlCardService`，删 `HitlWebService` 静态重复（分享页同步改调）。

### 批 3：卡片数据归一 + 描述收紧（小改动，可独立）

- `AgentxAskCard` + 落库前归一（options 空 → 去掉 multi；选项截断与描述对齐）；补单测（含会话 5426 同形 payload）。
- `AskUserTool` / `AskUserTools` 描述补「无候选不要置 multi」。
- 前端 `askUserView` 兜底：`options` 为空时忽略 `multi`（已落库历史卡片若仍带 multi，也能正常渲染；只改渲染判断不改数据）。

### 批 4（可选，按需再议）：审计与事件对齐 DSH

- 把「问 / 决」成对审计事件收进会话事件账本（如已有 `ask_user` / `approval_required` 事件则只补 decided 侧），列出可查阅的卡片终态轨迹；如线上不需要检索轨迹，本批可不做。

---

## 5. 影响面与风险

| 项 | 说明 | 缓解 |
| --- | --- | --- |
| 入口 4 处 | `HitlWebService`（含恢复）、`ShareTurnControlService`、`RunControlService` | 入口只做结果翻译；契约测试逐入口覆盖 |
| 旧类删除 | `HitlDecisionService` 465 行、`HitlApprovalStore` 534 行等；3 个现有测试依赖旧通道 | 批 2 前先抽热路径读方法；测试同步迁移；`mvn verify` 全量 |
| BUSY 语义 | 以前 busy 被吞成「已失效」并回退旧通道写坏 DB；现在如实提示重试 | 矩阵测试断言 busy 不写 DB；前端已有重试路径（按钮保留可重点） |
| 跨副本 | `forwardAnswer` 无回话归 BUSY；重启接回由 `resume` 负责 | 已有 `FrameworkAnswerIdleTest` 等保留；补跨副本分支单测 |
| 历史孤儿 PENDING 行 | 旧进程残留、无框架句柄 | `NOT_FOUND → INTERRUPTED` 落终态；恢复列表清扫；不回改历史已答数据 |
| 工作区已有未提交改动 | `ToolFamily` / `ToolMountContext` / 聊天意图等并行改动 | 本方案只动 HITL 相关文件；删除 `AskUserToolProvider` 前核对 `ToolFamily` 改动，分批提交 |
| 无 Docker 环境 | 本地验证边界 | 单测 + 临时实例（独立库、8096/8097，不碰用户 8090）做冒烟；线上部署后再实测 |

---

## 6. 非目标

- 不改 workflow 审批（`WorkflowController` / `WorkflowWebService`，独立业务域）。
- 不改前端卡片交互与恢复接口字段（`GET /ask-user/pending` 等 VO 不变）。
- 不搬 DSH 代码，只借「单一 seam + 闭合结果 + 单一状态机」结构。
- 不引入新的消息队列/外部中间件。

---

## 7. 已拍板（2026-12-23）

1. **旧通道处理**：**直接删**（确认单一引擎，旧产卡入口零调用；旧 `AskUserTools` / `AskUserToolProvider` 一并删）。
2. **落地节奏**：**一次大改一次上**（批 1 + 批 2 + 批 3 合并为一个改动，统一回归）。
3. **归一（批 3）并入本次**：建卡/落库归一 + 前端渲染兜底 + 描述收紧一起上。
4. **代码落点**：`HitlCardService` / `HitlCardStore` 放 `com.wenqu.ai.agent.hitl`。
