# Checkstyle 白名单清零——批次 4 交接状态（2026-12-21）

目标：`config/checkstyle/suppressions.xml` 里最后 2 条全局豁免（`ParameterNumber` 250→219 处、`ClassDataAbstractionCoupling` 9 处）按用户拍板**全部清零**后删除。

## 已完成（全部已提交，mvn verify 全绿）

| 批 | commit | 内容 |
|---|---|---|
| CI 修复 | `c1eb4177` | 对账守卫跟上 VO 化 + VoSchemaDocTest Windows 路径分隔符 |
| 批次1 A 桶 | `4515c69b` | UnusedImports 405 / RedundantImport 5 / AvoidStarImport 16 / NewlineAtEndOfFile 41 |
| 批次2 C 桶 | `37c94309` | @Slf4j×32、file_path→filePath、on_xxx→驼峰、Objects_→BlankCheck、switch default、IllegalCatch 6 |
| 批次3 前三项 | `e085532c` | EmptyLineSeparator 356 / OneStatementPerLine 94 / WhitespaceAround 2 |
| 批次3 NeedBraces | `e72649e1` | 5896→0；4 个被撑爆的方法抽私有方法瘦身 |
| 批次3 LineLength | `3f85982b` + `dbd68f3b` | 526→0（脚本+手工折行）；全局豁免 17→2 |
| 批次4 第1批 | `3c9132e5` | TraceQuery/AuditQuery + AuditFilter record：trace/audit 全链收口（17 处） |
| 批次4 第2批 | `52f24e4d` | Notification/Artifact/EvalCase/Market/McpAudit 五个查询 DTO + DocumentUploadRequest 模型绑定（13 处） |
| 批次4 第3-5批 | `5d510c8b` + `88060a42` | GoalRoundSettler SettleCtx record 收口 11 处 |

## 剩余清单

- ParameterNumber：**194 处**（快照见 JSON；已完成：controller 层 17、trace/audit 全链 17、ScheduleCenter TaskSpec 5、GoalRoundSettler SettleCtx 11、AgentWebhookService TurnEvent/RunEvent 7、OrgService MemberFilter/BatchOp/UserUpdate 12、AgentxPendingAnnouncer PendingCtx 5、FrameworkSessions ResumeReq/PendingReq/OpenSpec/AnswerRoute 6），逐行清单在 `design/plans/checkstyle批次4-ParameterNumber剩余清单.json`（file/line/msg）。
- ClassDataAbstractionCoupling：**9 处**（KbInsightsService 21、MarketService 27、RoleService 22、WorkflowService 27、AgentEvalService 27、GraphRagService 27、RetrievalEvaluationService 22、WenquAgentxTools 30、AgentscopeChatEngine 62——全部是「大类引用类型数」超 20，需按职责拆类）。

## 方法论（来自已完成批次）

1. **查询链**（Controller GET → WebService → Service）：建 `dto.XxxQuery`（@Data + @Schema，Spring 按名字绑定 query 参数，HTTP 契约不变），三层签名 1 参贯穿。
2. **透传链**（类内 private 多方法共享同一数据流）：包内/private `record XxxCtx(...)` 收口，配 `with(...)` 复制器；重载收口到单实现方法。
3. **注册/工厂类**：`record XxxSpec(...)` + 工厂方法（record 规范构造器不算 METHOD_DEF，checkstyle 不查构造器参数数）。
4. **public API 11 参**：record 改 public，调用方构造（null 占位由被调方重读回填）。
5. **每批验证**：`mvn -q -Dcheckstyle.skip=true compile` 快验 → 相关单测 → `mvn -B verify` 全绿 → 单独 commit。
6. **实测口径**：`/tmp/suppressions-noglobal.xml`（无全局豁免的临时 suppressions）跑 `checkstyle:check -Dcheckstyle.failOnViolation=false` 生成 `target/checkstyle-result.xml`，python 解析出清单。**注意：验证完必须恢复 suppressions.xml**（历史教训：多次 `cp` 恢复覆盖了已做的删除编辑，导致豁免行"复活"进了提交）。
7. **`record` 访问器改名注意**：record→class 时 `req.x()` 要改 `req.getX()`。

## 大文件分布（剩余 Top）

AgentscopeChatEngine 7、HitlDecisionService 5、ToolAssemblyService 5、WorkflowService 5、HitlDecisionService 5、NotificationService 4、RetrievalEvalGateService 4、GoalService 4、ScheduleCenter 4（530/540/551/732——参照第4批 TaskSpec 模式）等 46 个文件，Top 均为 4~7 处。

## 提交纪律

每批一个 commit（`refactor(域): xxx——ParameterNumber 批次4 第N批`）；全部清零后删 suppressions.xml 里 `<suppress checks="ParameterNumber"/>` 与 `<suppress checks="ClassDataAbstractionCoupling"/>` 两行，`mvn verify` 全绿后提交收口；最后回写账本 `.zcode/skills/wenqu-dev/references/roadmap.md` 活跃线。
