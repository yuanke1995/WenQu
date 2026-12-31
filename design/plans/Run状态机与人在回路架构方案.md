# Run 状态机与人在回路架构方案

> 2026-12-31（2026-12-31 修订：收敛硬不变量、CAS 迁移、lease/心跳、事件/快照/token 三件套、通用 Interaction 适配器）。
> 定位：在「人在回路无超时与挂起复活」连续打补丁（线程不占 → 挂起缓存 → 内存配额 → 淘汰/冷热串台/API 配额）之后，
> 重新收敛目标架构。**本方案只定架构与迁移路线，不动代码**；落地按阶段拆批，每批可独立回滚。

## 1. 为什么需要重画

### 1.1 现状的真实结构

当前一轮问答的生命周期横跨七份状态：

| 层 | 当前载体 | 生命周期 |
| --- | --- | --- |
| 待办卡片 | `c_ai_tool_approval`（DB） | 持久 |
| 会话日志/状态 | AgentScope `RedisAgentStateStore` | 持久（受 TTL/归档影响） |
| 框架实例 | `FrameworkSessions.held`（内存） | 进程内 LRU（但挂起时被刻意保留） |
| 挂起续跑上下文 | `SuspendedTurnRegistry`（静态内存） | 进程内，512 条/单用户 8 条/30 分钟卸载 |
| 轮把子/锁 | `TurnRegistry` + `TurnStateStore`（Redis） | 进程内 + Redis 租约 |
| 运行总线/重连 | `ChatRunBus` + `RunEventReplay`（Redis） | 进程内 + Redis 回放缓冲 |
| 流连接 | `SseEmitter`（挂在 `TurnHandle`、`SuspendedTurn.ctx.channel`、总线订阅里） | 连接 |

答复/停止/卸载/重启/子智能体完成都要同时改多份状态。本轮实机暴露的三个 bug 都是这个结构的直接产物：

1. 启动循环依赖：`ChatRunRuntime → HitlCardStore → ToolRegistry → BrowserTools → BrowserSnapshotStore → ChatRunRuntime`；
2. `TurnFollowLoop` 复用未清 `suspended`，停止唤醒后在 `agentx-resume-1` 上无限自旋；
3. 卸载只摘了挂起上下文/把手/总线，没摘 `FrameworkSessions.held` 的旧 `AgentSession`，答复走 live 会话又起冷跟随，双实例互相中断；
   同时答复刚投递时旧卡仍在 `session.pending()`，新跟随一进来就误判再次挂起。

### 1.2 根因不是「超时/配额没调好」

根因是**执行生命周期、持久状态、流连接三件事没有拆开**：

- Run 没有独立、持久的状态机：`running / waiting_human / done / stopped` 散落在内存句柄、卡片行与 Redis 租约里；
- Worker 必须长期持有 `AgentSession` 才能「等人」；于是不占线程要靠退出循环，不占内存要靠卸载，卸载又会动到流；
- SSE/OpenRun 订阅者直接绑在执行上下文上：执行释放不了连接，连接断开又可能影响执行；
- 资源治理按「用户」硬编码，缺少 `tenant / principal（用户或 API Key）` 维度；OpenRun 的 API Key 全撞在代表账号上。

## 2. 目标与非目标

### 目标

1. **Run 是持久业务对象**：状态在库里，任何进程都可以承接；进程重启、内存淘汰、副本切换不改变 Run 的正确性。
2. **等待人不占任何执行资源**：不占线程、不占 `AgentSession`、不占 SSE 连接、不占内存配额；等待时长无限。
3. **流是只读订阅**：SSE/OpenRun 事件流只读 Run 事件/快照；断线、刷新、淘汰、换副本都不影响 Run，也不再出现「淘汰顺手关流」。
4. **内存只是缓存**：`AgentSession`、录制器、快照、工具状态是可按 LRU 随时丢弃的热缓存；丢弃后从持久状态恢复（仅 `WAITING_HUMAN` 保证恢复成功）。
5. **身份与配额一次定义**：`tenant + principal`（登录用户 / API Key / 系统任务）贯穿 Run、配额、流与审计。
6. **拆掉反向依赖**：引擎不依赖 HITL/流/轮次登记表；HITL 通过命令面驱动，流通过事件/快照读。

### 非目标（本期不做）

- 不升级 AgentScope 2.1.0-beta2 / Durable（仍用 beta1 `AgentSession` + `RedisAgentStateStore`，封装在 `SessionRuntime` 端口后面，未来可替换）。
- 不重写模型、工具、检索、沙箱。
- 不改 SSE 事件名（`turn_start/token/tool_status/approval_required/ask_user/deep_plan_approval/done` 等）和 OpenRun v1 契约；内部换实现、外部保持兼容。
- 不把工作流引擎整体迁进 Run；工作流人工审核节点由通用 Interaction 适配器接入，保留工作流自身状态机。

## 3. 硬不变量（必须守住的规则）

1. **仅 `WAITING_HUMAN` 保证可跨进程恢复**：等待拐点没有在飞工具调用，会话状态在 `stateStore`、卡片在 DB。
   `RUNNING` 中崩溃 / lease 过期**不自动重投**，由调度器收敛为 `INTERRUPTED`（`error_code=run_interrupted`）；调用方要重试就显式新建 Run。
2. **正确性不依赖进程内对象**：`SuspendedTurnRegistry`、`TurnRegistry`、`ChatRunBus`、`FrameworkSessions.held`、`SseEmitter` 都只是缓存/连接。
   进程内对象丢了只会造成恢复延迟或显式失败，不能改变 Run 的业务语义。
3. **同一 Run 任意时刻最多一个有效 worker**：DB lease + 心跳续期 + fencing token；旧 worker 的所有状态/事件写入按 fencing 条件被拒绝。
4. **同一会话同时最多一个非终态 Run**：由 DB 唯一约束 + 事务保证（替代现 `TurnStateStore` 轮锁）；`WAITING_HUMAN` 也算活跃 Run。
5. **流订阅只读**：订阅只读 `c_ai_run_event` / `c_ai_run_snapshot` / Redis token 流，不修改 Run 状态；断流、重连、缓存淘汰永远不关闭或影响 Run。
6. **配额是策略层，不是缓存淘汰**：并发 `RUNNING` / `WAITING_HUMAN` 超限时显式拒绝（429/业务码）；只有内存缓存做 LRU，不允许用「淘汰业务上下文」掩盖配额。

## 4. 核心模型

### 4.1 四个概念

```
Run（一次执行） ──< RunEvent（结构事件日志，DB）
   │              ├─< RunSnapshot（快照检查点，DB）
   │              └─< RunTokenStream（token 增量，Redis 短期流，不承诺持久）
   │
   ├──< Interaction（工具审批 / 提问 / 计划 / 工作流人工节点；真相源沿用 c_ai_tool_approval）
   │
   └──< Command（answer / stop / steer / resume 的幂等收件箱，按 owner_type+owner_id 寻址）
```

- **Run**：一次智能体执行实例（站内问答、OpenRun、定时/目标/团队轮次）。`run_id` 沿用 `turnId` 语义，OpenRun 对外 `runId` 不变。
- **RunEvent**：结构事件（`turn_start`、`approval_required`、`ask_user`、`deep_plan_approval`、工具 start/done、`done/error/stop`、快照点标记等），带每 Run 单调 `seq`。
- **RunSnapshot**：在某 `seq` 上的快照检查点，字段与现有 `/chat/resume` 快照对齐（`content/processText/thinking/toolCalls/timeline/blocks/mirror/plan` 等），保证刷新恢复不依赖进程内 mirror。
- **Interaction**：人在回路待办；`c_ai_tool_approval` 是它唯一状态真相源。三张卡字段不变，增加 `owner_type`（`run` / `workflow_run`）/`owner_id`（首期 `run_id=turn_id`）。
- **Command**：外部动作的幂等收件箱；与 Interaction CAS 同事务写入；按 `owner_type+owner_id` 由对应执行器消费（Run worker 或 Workflow 适配器）。

### 4.2 单一权威与状态机

**唯一权威**：
- `c_ai_run.status` 是 Run 执行状态唯一真相源（不再写「由卡片 PENDING 派生」）；
- `c_ai_tool_approval.status` 是 Interaction 状态唯一真相源；
- 两者在同一 MySQL 事务中更新（同库），并同事务追加 `RunEvent`；任一步失败整笔回滚。
- 不变量：`c_ai_run.status='WAITING_HUMAN'` ⇔ 存在 `owner_type='run', owner_id=run_id, status='PENDING'` 的 Interaction；若有 `waiting_ref` 必须指向其中一张 PENDING 卡。

```
             create
               │
               ▼
           QUEUED ──────────────► RUNNING ──────────► SUCCEEDED
             ▲                     │  │  │
             │                     │  │  ├─ error ──────────► FAILED
             │                     │  │  ├─ stop(handled) ──► STOPPED
             │                     │  │  └─ lease 过期 ──────► INTERRUPTED
             │                     │
             │               落卡挂起（PENDING interaction）
             │                     ▼
             └── answer/stop ── WAITING_HUMAN ── stop ───────► STOPPED
                                   │
                                   └── answer 被消费 → QUEUED（重新调度）
```

补充：
- **等待子 Run**：父 Run 不单设 `WAITING_CHILD`；父 Run 置 `WAITING_HUMAN`，`waiting_ref=child_run_id`（无 PENDING 卡片时以 `waiting_kind='child'` 区分），子 Run 终态写命令唤醒父 Run 回 `QUEUED`。
- **终态**：`SUCCEEDED / FAILED / STOPPED / INTERRUPTED` 不可逆。
- **stop 语义**：`QUEUED`/`WAITING_HUMAN` 收到 stop 立即 CAS 到 `STOPPED`；`RUNNING` 收到 stop 先写 stop 命令并置 `stop_requested_at`（Run 仍为 `RUNNING`，由 worker 在下一安全检查点收口到 `STOPPED`）；若 worker 在此窗口 lease 过期，调度器按「有 stop 请求」落 `STOPPED` 而非 `INTERRUPTED`。
- **版本/围栏**：所有 Run 状态写入条件带 `fencing_token = ?`（及允许的旧状态），失败即拒写；事件 `seq` 在同一事务里用 `(run_id, seq)` 唯一 + Run 行上的 `next_seq` 递增。

### 4.3 状态迁移表（CAS 条件）

| 迁移 | 触发者 | 原子条件与动作 |
| --- | --- | --- |
| `∅ → QUEUED` | 建 Run 端点/调度 | 插入 Run（`fencing_token=?`）；同一会话活跃唯一约束冲突即拒绝（409/429）；写 create 事件 |
| `QUEUED → RUNNING` | worker 抢 lease | `UPDATE ... WHERE run_id=? AND status='QUEUED' AND stop_requested_at IS NULL SET status='RUNNING', lease_owner=?, lease_until=?, fencing_token=?`；抢到后以新 token 读最新状态 |
| `RUNNING → WAITING_HUMAN` | worker 发现 pending | 同事务：确保 Interaction 已落库且仍 `PENDING`；`UPDATE run WHERE status='RUNNING' AND fencing_token=? SET status='WAITING_HUMAN', waiting_ref=?, waiting_kind='interaction', lease_owner=NULL, lease_until=NULL`；写 `approval_required/ask_user/...` 事件与快照。若卡片已被答/已 stop：**不迁移**，worker 按对应命令继续或收口 |
| `WAITING_HUMAN → QUEUED` | answer 端点 | 同事务：CAS Interaction `PENDING→APPROVED/ANSWERED`（否则幂等/冲突返回）；插入 answer Command（幂等键）；`UPDATE run WHERE status='WAITING_HUMAN' SET status='QUEUED', waiting_ref=NULL, waiting_kind=NULL`；写事件。若 Run 尚为 `RUNNING`（挂起提交窄窗口）：卡片 CAS 成功、Command 保留 `PENDING`，worker 下一检查点消费，不强行改 Run 状态 |
| `WAITING_HUMAN → STOPPED` | stop 端点 | 同事务：CAS run `WAITING_HUMAN→STOPPED`；该 Run 的 `PENDING` Interaction 批量 CAS `STOPPED`（写 resolved_at）；写 stop 命令/事件 |
| `QUEUED → STOPPED` | stop 端点 | 同事务 CAS + 取消未消费命令 + 写事件 |
| `RUNNING → STOPPED` | worker 消费 stop | worker 在安全点（无工具执行中）校验 fencing，CAS run → STOPPED，取消 pending Interaction，写事件；响应原 stop 请求为已受理/已停止 |
| `RUNNING → INTERRUPTED` | 调度器收敛 | `lease_until < now` 且无 heartbeats：CAS run（`status='RUNNING' AND fencing_token=?`）→ `INTERRUPTED`，清 lease，`error_code=run_interrupted`，写 `run.error` + 终态快照；**不自动 requeue** |
| 终态 → 任意 | 任何 | 拒绝（CAS 失败）；重复 answer/stop 幂等返回既有结果 |

**竞态规则**：
- worker 挂起 vs answer 并发：两者都 CAS Interaction；answer 先成功则 worker 的挂起条件（卡仍 PENDING）失败，worker 见命令/卡终态后进入续跑而非挂起；worker 先提交则 answer 永远能命中 `WAITING_HUMAN`。
- answer vs stop 并发：同事务 CAS 卡片，只有一个成功；stop 成功后续 answer 因 Run 已终态被拒。
- 重复答复：`(owner_type, owner_id, kind, idempotency_key)` 唯一；同一 `idempotency_key` 重放返回首次结果；无幂等键时以 Interaction CAS 结果为准（`PENDING` 才能成功）。
- 同一会话并发建 Run：DB 唯一约束（见 5.1 活跃唯一键）拒绝第二个非终态 Run。

## 5. 数据模型

### 5.1 表设计（V9+ 迁移，不塞 V1 基线）

**`c_ai_run`（统一 Run 表，站内 + OpenRun 共用）**

| 列 | 说明 |
| --- | --- |
| `run_id` | 主键，语义=`turnId`；OpenRun 对外 runId 不变 |
| `tenant_id` | 租户 |
| `principal_type` / `principal_id` | `user` + uid，或 `api_key` + keyId，或 `system`；**配额按 principal 计** |
| `user_id` / `api_key_id` | 兼容现有归属与审计；API Key 调用时 `user_id=actAsUid`、`api_key_id=keyId` 都留 |
| `session_id` / `agent_id` | 会话与智能体 |
| `source` | `chat` / `openrun` / `workflow` / `schedule` / `team` / `goal` |
| `status` | `QUEUED/RUNNING/WAITING_HUMAN/SUCCEEDED/FAILED/STOPPED/INTERRUPTED` |
| `waiting_ref` / `waiting_kind` | `WAITING_HUMAN` 时指向 `c_ai_tool_approval.id` 或子 `run_id` |
| `parent_run_id` | 子智能体/委派父 Run |
| `idempotency_key` | 外部幂等（OpenRun/API）；唯一键 `(tenant_id, principal_type, principal_id, idempotency_key)` |
| `lease_owner` / `lease_until` / `fencing_token` / `heartbeat_at` | worker 租约，`RUNNING` 时有效；等待人工时**必须为空** |
| `stop_requested_at` | 用户 stop 请求时刻（`RUNNING` 时由 worker 收口） |
| `next_seq` | 下一个 Run 事件序号（单写者事务内递增） |
| `error_code` / `error_message` | 终态原因 |
| `create_time/update_time/finish_time` | 时间 |
| `active_session_id` | 生成列：仅非终态时等于 `session_id`，否则 NULL；唯一索引保证同会话最多一个非终态 Run |

索引：`(status, lease_until)` 供调度扫描；`(tenant_id, principal_type, principal_id, status)` 供配额与列表；`(session_id, create_time)`；`(parent_run_id)`；`(active_session_id)` 唯一。

**`c_ai_run_event`（结构事件日志，DB）**

- `(run_id, seq)` 唯一；`event_type`、`payload_json`、`created_at`、`schema_version`。
- **只落结构事件**，不含逐 token：开轮/工具 start/done/pending/裁决/停止/错误/终态/快照点标记等。
- 保留期（默认 7 天，可配置）；定时清理过期行；`WAITING_HUMAN` 期间的 Run 事件不因保留期被提前删（至少保到终态后保留期）。

**`c_ai_run_snapshot`（快照检查点，DB）**

| 列 | 说明 |
| --- | --- |
| `run_id` / `seq` | 联合主键；快照对应的 Run 事件序号（含 token 消耗的同一序号空间） |
| `snapshot_json` | 与现有 `/chat/resume` 快照同构的字段（正文、过程、思考、工具卡、时间线、blocks、mirror、plan 等） |
| `created_at` | 时间 |

快照点：Run 创建/开轮、每个工具完成、进入 `WAITING_HUMAN` 前、周期性（如每 1~2 秒或每 N 个 token 合并一次）、终态。保留策略：每 Run 保留最新 1 份 + 终态快照（+ 可配置窗口内若干份），供断线重连与刷新恢复。

**`c_ai_command`（命令收件箱；覆盖 Run 与 WorkflowRun 等 owner）**

| 列 | 说明 |
| --- | --- |
| `id`（PK） / `owner_type` / `owner_id` | 目标 owner（`run` + run_id、`workflow_run` + workflowRunId） |
| `kind` | `answer` / `stop` / `steer` / `resume` |
| `payload_json` | 答案/reason/scope/steer 文本等 |
| `idempotency_key` | 唯一约束 `(owner_type, owner_id, kind, idempotency_key)` |
| `status` | `PENDING/CONSUMED/CANCELLED` |
| `created_by/created_at/consumed_at` | 审计 |

**Interaction（继续用 `c_ai_tool_approval`，保持 UI/历史兼容）**

- 现有字段保留；新增 `owner_type`（默认 `run`）、`owner_id`（旧行可由 `turn_id` 回填）、`run_id`（兼容读）。
- `PENDING` 时其 owner Run 必为 `WAITING_HUMAN`（同事务保证）；裁决后卡片终态 + Command + Run 状态同事务。
- `live` 语义 = owner Run 处于 `WAITING_HUMAN` 且 stateStore 可重建（不再由内存句柄推断）。
- 工作流人工审核节点：`owner_type='workflow_run'`，复用同一卡片表/回答端点，但工作流 run 不进入 `c_ai_run`。

### 5.2 存储分工

| 数据 | 真相源 | 缓存/副本 |
| --- | --- | --- |
| Run 状态、命令、结构事件、快照 | MySQL | Redis 发布订阅唤醒（可丢）；进程内无权威副本 |
| 待办卡片 | MySQL `c_ai_tool_approval` | 无（按 session/owner/principal 查询） |
| token 增量 | Redis 短期流（key: `run:tokens:{runId}`，按 seq 追加，TTL 如 10 分钟） | **不承诺持久**；丢了由快照 + 结构事件补齐 |
| AgentScope 会话状态 | Redis `RedisAgentStateStore`（后续可换 Durable/对象存储） | 进程内 `held` 仅为热缓存 |
| 内存执行上下文 | 进程内 LRU | 可随时丢弃，不成为正确性依赖 |

## 6. 执行与唤醒

### 6.1 调度（Dispatcher + Worker）

1. 建 Run：写 `c_ai_run(QUEUED)` + create 事件 + Redis 发布唤醒（失败由轮询兜底）。
2. Worker 抢 lease：`SELECT ... WHERE status='QUEUED' AND stop_requested_at IS NULL ORDER BY create_time LIMIT n FOR UPDATE SKIP LOCKED`，
   再 CAS `QUEUED→RUNNING`、`fencing_token=?`、`lease_until = now + TTL`。
3. Worker 启动心跳：每 `TTL/3` 续期 `UPDATE ... SET lease_until=? WHERE run_id=? AND fencing_token=? AND status='RUNNING'`；
   续期失败（被抢占/已停止）立即停止调度后续工具调用，不再写任何状态。
4. Worker 从 `SessionRuntime` 取/建 `AgentSession`（优先 LRU 缓存；没有则从 `stateStore` 重建），跑跟随循环：
   - 结构事件 → 追加 `RunEvent`；token 增量 → Redis token 流 + 周期快照；
   - 遇到 `session.pending()` → 按 4.3 事务落 Interaction + `WAITING_HUMAN` + 快照 + 释放 lease/线程/执行上下文（**不关流、不删事件/快照**）；
   - 正常完成/异常/停止 → 按状态机写终态 + 终态快照 + `done/error/stop` 事件，释放 lease/线程。
5. 答复/停止进入：
   - 端点校验归属（用户/API Key scope/租户）与卡片状态；
   - 同事务 CAS Interaction + 写 Command + Run 状态迁移（见 4.3），发布唤醒；
   - 不要求本副本持有任何内存对象；任意副本可抢到 lease 并冷恢复。

### 6.2 Lease / 心跳 / 崩溃语义

- lease TTL、心跳周期、重试上限均可配置；默认 TTL 30s、心跳 10s（须结合最长单步工具执行评估；心跳与工具执行解耦，工具执行期间 worker 线程仍会发心跳）。
- `RUNNING` lease 过期：调度器（或读路径收敛）将 Run CAS 为 `INTERRUPTED`（`error_code=run_interrupted`，清 lease，写 `run.error` + 终态快照）；**不自动重投**。
- 旧 worker 即使恢复：所有更新都带旧 `fencing_token`，条件不满足即失败；worker 发现写失败应停止当前工具链（已发出的工具调用无法撤回，属已知 at-most-once 边界，文档明确）。
- `WAITING_HUMAN`：无 lease、无超时；重启/副本切换不影响；answer 后写 `QUEUED` 触发冷恢复。
- 冷恢复失败（stateStore 缺状态/模型不可用/框架重建异常）→ 显式 `FAILED`（或 `INTERRUPTED`，带错误码与原因），卡片按既有口径收口并提示，不静默丢回答。
- 显式重试：新建 Run（可带 `idempotency_key` 引用/新键），不重放旧 Run。

### 6.3 会话缓存（唯一允许淘汰的东西）

- `FrameworkSessions.held` 改为**进程内纯 LRU**（条数/估算字节/空闲时间，可配置）；只缓存已完成或已释放的会话实例，不参与正确性。
- Worker 执行中的会话不淘汰；**进入 `WAITING_HUMAN` / 收尾 / 线程归还时立即释放**（挂起的 Run 不持有 `AgentSession`）。
- 挂起前必须完成 `stateStore` 持久化（`SessionRuntime.suspendCheckpoint` 显式 flush 并校验；失败则 Run 转 `FAILED`，不伪装挂起成功）。
- 会话缓存与配额解耦：缓存按进程/可选的 tenant 预算 LRU；业务配额见第 7 节。

### 6.4 流订阅（与执行彻底解耦）

**三件套职责**：
- DB `c_ai_run_event`：结构事件，持久回放；
- DB `c_ai_run_snapshot`：快照检查点，刷新/重连重建界面；
- Redis `run:tokens:{runId}`：token 增量短期流（按 seq 存 `{seq, delta}`，TTL 可配），不保证跨重启存活。

**订阅协议（站内 SSE、`/chat/resume`、OpenRun `/v1/runs/{id}/events` 共用）**：
1. 客户端连接带 `Last-Event-ID = seq`（0/缺省 = 从头或最新快照，按端点语义定）。
2. 服务端读最新快照 S：
   - 若 `Last-Event-ID < S.seq`：先发快照（客户端用快照覆盖当前态，视为已到 `S.seq`），再从 `S.seq+1` 续读 DB 事件/Redis token；
   - 若 `Last-Event-ID >= S.seq`：从 `Last-Event-ID+1` 续读。
3. 服务端回放 `(S.seq, ...]` 的 DB 结构事件 + Redis token 增量（按 seq 合并；Redis 缺段时用「新快照 + 结构事件」补齐后继续）。
4. 追上 head 后订阅 Redis pub/sub 唤醒（5s 轮询 DB 兜底）；写入 `SseEmitter` 失败只摘订阅，不影响 Run。
5. 终态以 DB `c_ai_run.status` + 终态快照为准；DB 事件超保留期且无可用快照覆盖 `Last-Event-ID` 时，返回既有 `resume_expired`（OpenRun）并支持 `GET /runs/{id}` 拉终态。
- `SseEmitter` 只属于连接对象；执行侧不持有 emitter；**不存在「淘汰关流」**。
- OpenRun `reapIfAbandoned` 改为调度器状态收敛：`WAITING_HUMAN` 永不因无事件判中断；只有 `RUNNING` 且 lease 过期才收敛为 `INTERRUPTED`（OpenRun 映射 `failed + run_interrupted`；若客户端期望原 `run_interrupted` 语义则对齐 SDK 文档）。

### 6.5 子智能体 / 委派 / 工作流

- 子智能体 = 子 Run（`parent_run_id`）；父 Run 等子时 `WAITING_HUMAN`（`waiting_ref=child_run_id`，`waiting_kind='child'`）并释放全部执行资源；子 Run 终态写 `child_finished` 命令唤醒父 Run。
- 删除 `WenquConsultSubagent` 的同步阻塞线程等待与 `SubAgentBranchExecutor.awaitSettled` 专用池；改为父 Run 挂起 + 子 Run 完成唤醒。
- 工作流人工审核节点：**工作流保留自身 run/节点状态机**，只把等待实现换成通用 Interaction + Command：
  - 工作流节点写 `c_ai_tool_approval(owner_type='workflow_run', owner_id=...)` PENDING，自身进入等待（不占线程）；
  - 审批端点走同一 CAS + 写 `c_ai_command`（`owner_type='workflow_run'`）；
  - `WorkflowApprovalAdapter` 消费命令后推进工作流节点；超时/孤儿回收逻辑与人工等待彻底分开（人工等待不设时限）。

## 7. 身份、配额与公平性

- **Principal**：`user:{uid}` 与 `api_key:{keyId}` 是不同主体；API Key 的 `actAsUid` 只决定权限/数据归属，不决定配额桶。
- **Run 配额（业务级）**：按 `tenant` / `principal` 限制并发 `RUNNING` Run 数与 `WAITING_HUMAN` 活跃 Run 数；超限显式拒绝（HTTP 429 或统一业务码），不靠淘汰上下文；默认值可配置（交互用户、API Key、系统任务分别配置）。
- **内存缓存（基础设施级）**：按进程总预算 LRU，必要时按 tenant 限额；缓存淘汰只影响恢复延迟，不影响 Run、流、待办。
- **公平性**：API Key 与站内交互共享执行池时按租户/主体加权；需要强隔离时可把 OpenRun worker 池与站内池分池。
- **可观测**：按 tenant/principal 统计 `QUEUED/RUNNING/WAITING_HUMAN`、lease 心跳失败/过期、INTERRUPTED 次数、冷恢复成功/失败、快照命中、token 缺口次数、SSE 订阅数。

## 8. 模块边界（拆环）

目标依赖方向：

```
controller / v1 API
        │
        ▼
application: RunService / InteractionService / RunStreamService / QuotaService
        │                 │
        ▼                 ▼
RunRepository/EventLog/Snapshot/Command  |  InteractionStore（c_ai_tool_approval）
        │
        ▼
RunScheduler（lease/queued） ──► RunWorker ──► SessionRuntime（AgentSession + stateStore + LRU 缓存）
                                      │
                                      ▼
                               AgentScope 引擎/工具（只产出结构事件、token、待办；不认识 SSE/Hitl 表/Command）
```

明确退役/收编：

| 现有 | 去向 |
| --- | --- |
| `SuspendedTurnRegistry` / `SuspendedTurnResumer` / `TurnLockBridge` | 退役；由 Run 状态 + Command + lease 替代，不再有内存挂起表与用户配额 |
| `TurnRegistry` / `TurnHandle` / `ChatSseFrames` | 退役或收编进 RunEvent 写入器与订阅连接表；不参与执行正确性 |
| `ChatRunBus` | 拆成 `RunEventWriter`（写 DB + Redis token/pubsub）+ `RunStreamService`（读） |
| `FrameworkSessions.held` | 缩为 `SessionRuntime` 的 LRU 热缓存 |
| `HitlCardStore/Service` | 保留卡片表职责；接口从「唤醒挂起轮」改为「CAS 卡片 + 写 Command + 调度」 |
| `OpenRunEventStream/RunEventReplay` | 收编到统一 `RunStreamService`，保留 OpenRun v1 帧与错误码语义 |
| `TurnStateStore`（Redis 轮锁） | 由 Run 状态 + `active_session_id` 唯一约束替代 |
| `c_ai_open_run` | **直接退役**：V9 一次性迁移存量行到 `c_ai_run(source=openrun)`，随后删除旧表；不双写、不双读、不留兼容窗口 |
| `c_ai_session_event` | 不再写入新行，退为历史会话轨迹只读表；新 Run 的过程回放改读 `c_ai_run_event`/`c_ai_run_snapshot` |

## 9. 兼容与迁移

### 必须守住的对外契约

- SSE 事件名、字段、顺序语义；`turn_start/token/tool_status/approval_required/ask_user/deep_plan_approval/done/error` 不改名不删。
- 三个恢复端点与 `live` 字段保留；`live` 语义改为「可从持久状态恢复」。
- 卡片表 `c_ai_tool_approval` 行状态与 CAS 单写；历史 `TIMEOUT/CONTINUED` 行可展示，新流程不再产生。
- OpenRun v1：`POST/GET /v1/runs`、`/events` 的 `Last-Event-ID` 回放、`run.done/run.error`、幂等键、错误码语义不变；`resume_expired` 仅在 DB 事件超保留期且快照无法覆盖时返回。

### 直接切换（不双写、不双读、不保留过渡链）

**总原则**：开发可分批提交，但运行时只有一条链路（Run）。**禁止**对旧 `c_ai_open_run`/旧调度/旧回放做双写、双读、feature flag 回退、只读兼容窗口；新代码完成并通过 8091 验证后一次性替换，旧类/旧表在同一发布里退役。

**Step 1：新 Run 内核开发（不接生产流量、不旁路写旧表）**
- 实现 V9 迁移（`c_ai_run`、`c_ai_run_event`、`c_ai_run_snapshot`、`c_ai_command`、`c_ai_tool_approval` 加 `owner_type/owner_id/run_id`）；
- 实现 `RunScheduler` / `RunWorker` / `SessionRuntime` / `RunStreamService` / 配额与 principal 解析；
- 全部单测 + 8091 独立验证新链路（临时数据），旧链路保持原样直到切换日；不向旧表旁路写新 Run 数据。
- **不双写**：不做「新旧双写 + 对账」；新内核测试数据只走新表，旧库不被污染。

**Step 2：一次性切换 + 直接退役**
- V9 迁移一次性处理存量：
  - `c_ai_open_run` 行按状态映射写入 `c_ai_run(source=openrun)`：已完成/失败/停止行保留历史；迁移时仍 `running` 的行统一落 `INTERRUPTED`（旧挂起上下文只在内存，无法跨版本恢复）；
  - `c_ai_tool_approval` 旧行回填 `owner_type='run'`，`owner_id` 取 `turn_id`（无 turn_id 的行保持历史原样）；
  - `c_ai_open_run` 迁移后不再读写，旧代码退役后在同一发布的后续迁移 **DROP**（不双写/不双读）；`c_ai_session_event` 停止新写入，历史读接口保留。
- 站内 `/chat`、`/chat/resume`、`/chat/stop`、三张卡裁决端点、OpenRun `/v1/runs/*` 与事件流同一发布切到 Run/Command/Stream；
- 同一发布删除：`SuspendedTurnRegistry`、`SuspendedTurnResumer`、`TurnRegistry`、`TurnHandle`、`TurnLockBridge`、`ChatRunBus`、`TurnStateStore` 轮锁、`OpenRunEventStream` / `RunEventReplay`、`ChatSseFrames` 相关调度；
- 不保留旧路径开关；回滚依赖发布回滚/数据库备份，而不是运行时双链。
- 验收（8091 真机）：三张卡、多卡顺序、停止、刷新重连、`WAITING_HUMAN` 重启作答、`RUNNING` 杀进程落 `INTERRUPTED` 不自动重跑、同会话并发建 Run 拒绝、同 API Key 高并发挂起/审批不互挤、OpenRun 断线重连、`WAITING_HUMAN` 不被判中断。

**Step 3：子智能体与工作流（同一 Run/Interaction 模型，不做双路径）**
- 子智能体改子 Run + 父子命令唤醒，删除同步等待线程池；
- `WorkflowApprovalAdapter` 接入通用 Interaction/Command（工作流保留自身状态机）；
- 清理历史残留与文档/SDK 对齐。

### 验证与风险重点

1. **stateStore 完整性**：挂起 checkpoint / 冷恢复覆盖三张卡、多卡、子 Run、goal turn；恢复失败显式失败，不静默丢回答。
2. **单写者**：SessionLog 单写者约束下，lease 心跳 + fencing 保证同一 Run 任意时刻只有一个有效 worker 写；`RUNNING` 崩溃按 `INTERRUPTED` 收敛，绝不自动重投。
3. **事务边界**：Interaction CAS / Command 落库 / Run 状态 / 事件/快照同事务；跨副本重复答复幂等；stop 与 answer 竞态按 4.3 测试。
4. **快照一致性**：快照必须是同一 seq 上的一致投影（正文/工具卡/时间线镜像同源），不能拼半新半旧；刷新/重连以快照为基准后再追增量。
5. **事件量**：结构事件入 DB；token 走 Redis 短期流；快照按检查点/周期合并，避免逐帧写库。
6. **一次性切换风险**：无运行时双链/feature flag，切换前必须在 8091 跑完完整回归 + MySQL 备份；切换后旧表已 DROP，回滚走发布回滚/备份恢复，不设计在线新旧共存。
7. **真机验收**（8091）：挂起→重启→作答；`RUNNING` 杀进程→`INTERRUPTED`；同 Key 并发挂起/审批；OpenRun 断线重连；同会话并发建 Run 拒绝；`WAITING_HUMAN` 不被判中断。

## 10. 决策记录

已拍板：
1. **崩溃恢复**：仅 `WAITING_HUMAN` 保证可恢复；`RUNNING` lease 过期标 `INTERRUPTED`，不自动重投；重试需显式新建 Run。
2. **事件持久化**：结构事件 + 快照入 DB；token 增量走 Redis 短期流，不承诺持久；重连用快照 + 事件对齐。
3. **工作流边界**：通用 Interaction + Command 适配器，工作流保留自身状态机，不纳入 Run 状态机。
4. **直接退役、不双写、不过渡**：统一新建 `c_ai_run`；`c_ai_open_run` 一次性迁移后删除；旧调度/挂起表/回放/轮锁在同一发布退役；不做双写/双读/feature flag 兼容窗口；`c_ai_session_event` 停写新行、退为历史只读。开发与新链路验证可先在独立栈进行，但生产切换只有一次性发布。

## 11. 实施进度

- **2026-12-31 Step 1–4 已完成（未提交）**：
  - 迁移：`V14__session_workspace_nullable.sql` 修复临时子会话 `c_ai_session.workspace_id` 被基线误写 NOT NULL 导致子智能体无法创建的问题；`V9__run_state_machine.sql` 建 `c_ai_run`（活跃会话唯一约束/lease/fencing/next_seq）、`c_ai_run_event`、`c_ai_run_snapshot`、`c_ai_command`，`c_ai_tool_approval` 加 `owner_type/owner_id/run_id` 并回填，旧 `c_ai_open_run` 一次性迁入；`V10__run_tables_tenant_id.sql` 给三张从表补 `tenant_id`；`V11__drop_open_run.sql` 直接 DROP 旧 `c_ai_open_run`；`V12__workflow_approval_owner.sql` 把历史工作流审批卡归到 `workflow_run` owner；`V13__command_kind_width.sql` 放宽 `c_ai_command.kind` 承载 `workflow_approval`/`child_resume`。
  - 内核：`RunStateService`/`RunInteractionService`（CAS/lease/fencing/答复/停止/过期 `INTERRUPTED`）、`RunEventStore`（结构事件+快照，`RunSeqService` 统一序号）、`RunTokenStore`（Redis token 短期流）、`RunCommandStore`、`RunQuotaService`/`RunPrincipal`（tenant+principal 配额）、`RunExecutionRegistry`（进程内活跃执行/通道/子待办信号，仅缓存）。
  - 执行与流：`RunInitialExecutor` / `RunContinuationExecutor` / `RunWorker`（lease+心跳续期） / `RunScheduler`（过期收敛+QUEUED answer/子唤醒调度）；`RunStreamService`（快照+DB 结构事件+Redis token 合并按 seq 下发）；`RunAnswerService` / `RunChatService`；`RunChildWakeService`（子 Run 收尾清除子待办信号并以 `child_resume` 命令把父 Run 从 WAITING_HUMAN 放回队列，带竞态短重试）。
  - 切换：`ChatTurnLauncher`、`ChatService.chat/tryTeamWake`、`ChatRunWebService.stop`、`ChatReconnectWebService`、`HitlCardService`（改为 RunAnswerService）、`OpenRunService`/`OpenRunEventStream`/`RunControlService` 全部切到 Run；`TurnFollowLoop` 不再写挂起表，引擎用 `ChatCommand.turnId` + `RunExecutionRegistry` 判停止/子待办；新旧链路不双写。
  - 父子归属持久化与冷恢复：`RunChatService` 创建 Run 时把子轮 `parent_run_id` 落库；`RunWorker` 在子 Run 终态后调用 `RunChildWakeService.onChildTerminal`，按 `parent_run_id` 检查无活跃子 Run 后写 `child_resume` 命令（payload 保留 `parentRunId/childRunId/childSessionId`）；`RunScheduler` 周期扫描 `WAITING_HUMAN(child)` 父 Run，子 Run 已全部终态时补写唤醒命令。进程重启后的父轮冷恢复先 `recoverInterruptedSession` + `reconcileStalledTurn` 收口上一进程残留写者/未决工具，再把子 Run 终态 `done.finalContent` 作为上下文交回模型续答（`AgentxResumeHandler.resumeTaskAfterColdChild`）。
  - 子智能体异步化：删除 `WenquConsultSubagent` 的同步等待线程池 `CONSULT_POOL` 与 `SubAgentBranchExecutor` 的 `awaitDone` 阻塞等待，改为 `CollectingSseEmitter.onSettled` 回调 + `CompletableFuture`/`Mono.fromFuture`；父轮等待子轮期间 `RunInitialExecutor`/`RunContinuationExecutor` 保留父会话实例并落 `WAITING_HUMAN(child)`，子轮收尾由 `RunChildWakeService` 发 `child_resume` 命令唤醒，`AgentxResumeHandler.followSync` 优先 `attachHeld` 复用存活父会话并按原 Run.agentId 续跑；修复 `AgentxLivePolicy` 在框架弹性线程刷新策略时丢失 `RequestUser` 身份导致审批档回落 ask 的问题（子轮派遣由此可正常走 ask 卡）。
  - 旧设施退役：删除 `SuspendedTurnRegistry`/`SuspendedTurnResumer`/`ChatTurnRunner`/旧 `OpenRunStarter/Finisher/Emitter/RunEventReplay/OpenRunMapper/OpenRun`、`ChatRunBus`、`ChatRunRuntime`、`ChatRemoteCommandBinder`、`ChatRuntimeConfiguration`、`ChatSseFrames`、`ChatSteerSupport`、`RunBusCluster`、`TurnRegistry`、`TurnHandle`、`TurnStateStore`、`RedisTurnStateStore`、`TurnLockBridge`；以 `RunLiveControl`（会话门/停止/状态/接流）、`RunSteerControl`（插话）、`RunSseDispatcher`/`RunSseSupport`（SSE/账本）、`RunSessionGate`（目标轮/压缩会话门）、`RunLiveEventPublisher`/`RunSseFrames` 承接非回合内事件与帧格式；`AgentxEngineWiring`/`TeamWakeCoordinator`/`SubAgentBranchExecutor`/`BrowserSnapshotStore` 等已切到 Run 执行登记与清理监听。goal/team/steer/runcode/子智能体/工作流均不再引用旧设施。
  - 工作流审批：`WorkflowApprovalAdapter` 接入通用 Interaction/Command——审核卡写 `owner_type=workflow_run`/`owner_id=runId`，裁决 CAS 卡片并写 `workflow_approval` 命令，恢复侧消费命令按快照续跑；等待无超时，`WorkflowApprovalReaper` 仅收孤儿卡。
  - 单测：`RunKernelLocalTest`（本地 MySQL + Flyway V1-V13）覆盖 CAS/lease/fencing/挂起答复/停止/过期/快照/命令幂等/子 Run 唤醒命令；全量 `mvn clean test` 753 测通过（0 失败/0 错误）；`mvn verify` Checkstyle 通过。
  - 真机（8091）：普通问答流（SUCCEEDED + 落库）、`ssh_exec` 审批挂起→同连接批准续跑、挂起态停止、重启后冷态批准续跑、`/chat/resume` 快照接流、OpenRun `/v1` 创建/事件/详情、工作流审批卡 `workflow_run` owner→批准续跑 SUCCESS 且命令 CONSUMED、RUNNING 强杀进程→重启后 scheduler 收敛 `INTERRUPTED`/`run_interrupted` 不自动重投、普通聊天已在旧设施删除后回归通过。
  - 子智能体父子挂卡续跑：**8091 真机全链已通过**——父轮 `图表助手` 派 `取数助手`，父 Run 落 `WAITING_HUMAN/child`（无线程阻塞），子 Run 落 `WAITING_HUMAN/interaction` 并上翻 `ssh_exec` 审批卡；批准子卡后子 Run SUCCEEDED，`RunChildWakeService` 写 `child_resume` 命令并调度，父 Run 经 `attachHeld`/原 `Run.agentId` 续跑至 SUCCEEDED，父回答正确引用了子助手回报并落库；命令状态 CONSUMED。本地 `RunKernelLocalTest` 同样覆盖子 Run 唤醒命令。
  - 子智能体挂卡跨进程重启真机验收：**8091 全链通过**——父轮 `WAITING_HUMAN(child)` 落库后 `kill -9` 重启服务，批准子轮 `ssh_exec` 卡 → 子 Run 冷恢复 SUCCEEDED → `child_resume` 命令（含 `parentRunId/childRunId/childSessionId`）唤醒父 Run → 父轮冷恢复注入子 Run 终态回报并续答至 SUCCEEDED，最终回答包含子助手回报；另本地 `RunKernelLocalTest` 覆盖 `parent_run_id` 持久化与冷扫描唤醒。
  - API Key 挂起/审批口径与真机验收：明确口径——普通 API Key 直连轮仍为 headless；OpenRun v1 协议（source=`openrun`）按文档约定支持交互，`AgentxTextUtil.canInteract` 对 OpenRun 放行（审批/提问卡经 `approval.required` 事件 + `POST /v1/runs/{id}/approvals` 提交）。真机：同一 API Key 并发发起两个 OpenRun，均落 `WAITING_HUMAN(interaction)`（`askUser` 卡），并发调用 OpenRun 审批接口 `decision=answer` 后两卡均 ANSWERED、两 Run 均 SUCCEEDED 并落库回答；另用户桶满（用户配额临时压到 1，普通 user 运行 429）时同 API Key 两路 OpenRun 并发仍被允许并成功（`principal_type=api_key`、`principal_id=apiKeyId`），证明不与 actAs 用户共享配额。测试数据、临时 Key、临时智能体配置与 8091/6380 进程已清理恢复；全量 `mvn clean verify` 755 测通过（0 失败/0 错误）+ Checkstyle 通过。
