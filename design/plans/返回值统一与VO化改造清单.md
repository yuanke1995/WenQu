# 返回值统一封装与 VO 化改造清单

> 状态：**R01–R19a 全部完成**（R18 协议层内部 VO 于 2026-12-23 完成，OpenAI 兼容构造器按建议保留 Map/JsonNode）。
> 基线扫描日期 2026-12-20；各项落地记录见下文逐项勾选与 commit hash。
> 范围：后端 77 个 Controller / 628 个 HTTP 端点 + `service/**` 返回面
> 关联账本：`.zcode/skills/wenqu-dev/references/roadmap.md`；`design/plans/Controller治理清单.md`
> 边界：本清单只管**返回体**（包装类与响应类型）。请求体 Map/DTO、Controller 逻辑下沉、错误契约（`ResultJson.error` 200 包络 vs `BizException` 4xx）属 `Controller治理清单.md`，不在此重复立项。

---

## 一、扫描结论速览

| 检查项 | 结论 |
|---|---|
| 是否统一用 `ResultJson` 封装 | **内部业务接口已 100% 统一**：628 个端点中 565 个返回 `ResultJson`（90%）；其余 63 个全部是 SSE / 文件流 / 重定向 / 外部协议 / 执行器协议端点，**没有漏包的业务 JSON 端点**。 |
| 是否有响应 VO | **基本没有**：全仓没有 `vo` 包，也没有 `*Vo` / `*VO` 类；只有 `dto/SessionInfo`、`dto/SessionPage` 两个零散响应 DTO，以及少量 service 内部 `record` 视图。响应体普遍由 `Map<String,Object>`、`LinkedHashMap`、`List<Map<...>>`、fastjson `JSONObject`/`JSONArray` 拼出。 |
| `ResultJson` 泛型化程度 | **很弱**：565 个 `ResultJson` 端点中 500 个是裸 `ResultJson`（无泛型）；带泛型 65 个里仍有 51 个是 `Map` / `List<Map>`。Service 层 468 个 `ResultJson` public 方法中 409 个裸 `ResultJson`，59 个带泛型里 55 个还是 `Map`/`Object`/`String`。 |
| Map/JSON 直接返回规模 | **静态可证 152 个端点**的响应体由 `Map`/`JSONObject` 承载（含 12 个协议端点）；Controller 签名显式 `ResultJson<Map...>` 的 51 个；service 包按签名扫出 566 个 `Map`/`List<Map>`/`JSONObject`/`JSONArray` 返回方法（177 个文件，含内部中间结构，需逐项甄别）。`new LinkedHashMap` 在 controller+service 中 773 处。 |
| 判断 | **需要改造**：先定 VO 规范与守卫，再按域分批 VO 化 + 泛型化；协议端点不套 `ResultJson`，是否 VO 化单列可选项。 |

---

## 二、ResultJson 封装现状

### 2.1 端点返回类型分布（628 个端点）

| 返回形态 | 数量 | 占比 | 说明 |
|---|---:|---:|---|
| `ResultJson`（裸，无泛型） | 500 | 79.6% | 形状无编译期约束 |
| `ResultJson<Map<String,Object>>` | 43 | 6.8% | 有泛型但仍是 Map |
| `ResultJson<List<Map<String,Object>>>` | 8 | 1.3% | 同上 |
| `ResultJson<String>` | 4 | 0.6% | data 为提示文案（DescCache/SearchIndex） |
| `ResultJson<Object>` | 4 | 0.6% | TeamController 框架透传 |
| `ResultJson<实体/内部类>` | 3 | 0.5% | EvalSet / EvalResult / Announcement |
| `ResultJson<List<实体/内部类>>` | 3 | 0.5% | Announcement ×2 / Team.Member |
| **ResultJson 小计** | **565** | **90.0%** | |
| `SseEmitter` | 7 | 1.1% | 流式响应 |
| `ResponseEntity`（文件/协议/重定向） | 29 | 4.6% | 见 2.2 分类 |
| 裸 `Map<String,Object>` | 19 | 3.0% | 全部是开放 API / 执行器 / 契约端点 |
| `void`（自带 HttpServletResponse 写出） | 6 | 1.0% | 导出/下载 |
| `Object`（二进制流） | 2 | 0.3% | Sandbox 下载 |

**结论**：`ResultJson` 包装本身是统一的；缺口在**泛型与 payload 类型**，不在包装壳。

### 2.2 63 个非 ResultJson 端点（全部属有意例外，无遗漏）

| 类别 | 数量 | 端点 | 处置 |
|---|---:|---|---|
| SSE 流式 | 7 | `ChatRunController.chat`、`ChatReconnectController.resumeChatTurn`、`ShareController.chat`、`ShareController.guestResumeChatTurn`、`TeamController.memberLive`、`WorkflowController.runStream`、`OpenRunController.events` | 保持非 ResultJson；不纳入包装统一 |
| 文件/二进制/导出 | 12 | `void`×6：`AuditController.export`、`KnowledgeBaseController.export`、`MarketController.download`、`ProjectController.download`、`SkillController.download`、`UserController.export`；`ResponseEntity`：`ArtifactController.batchDownload`、`DocumentController.downloadSource`、`ProjectFileViewController.view`、`ShareController.downloadArtifact`；`Object`：`SandboxController.download/downloadFile` | 保持非 ResultJson |
| 302 登录回调 | 2 | `OidcController.callback`、`SamlController.login` | 保持 `ResponseEntity<Void>` |
| OpenAI 兼容协议 | 4 | `OpenAiCompatController.chatCompletions/responses`、`OpenAiEmbeddingsController.embeddings/availableEmbeddingModels` | 必须保持 OpenAI 原生 JSON 形状与状态码 |
| SCIM 2.0 协议 | 15 | `ScimController` 全 15 端点（ServiceProviderConfig/Schemas/ResourceTypes/Users CRUD+list/Groups CRUD+list） | 必须保持 RFC 7644 形状；类注释已明确「不是 ResultJson 包装」 |
| 开放 API 原样 JSON | 8 | `OpenRunController.create/detail/approve/artifacts/steer/stop`（6）、`OpenApiMeController.me`、`OpenApiSpecController.spec` | 外部集成契约，保持 raw JSON；不要套 ResultJson |
| 执行器设备协议 | 15 | `ExecutorController` 11 个 `Map` 端点（device-code 四件套/devices/browse/pick-dir/revoke/sshAliases/sshAliasBrowse/sshAliasTest）+ 4 个 `ResponseEntity<String>`（ack/heartbeat/poll/result） | 设备通道协议，保持 raw；改包装需同步执行器客户端 |
| **合计** | **63** | | |

> 建议：加一条守卫测试把「Controller 方法返回类型只能是 ResultJson / SSE / 文件流 / 协议白名单」冻结，防止以后新增漏包端点。

### 2.3 已使用泛型但仍是 Map/Object/实体 的端点（65 个）

**`ResultJson<Map...>` / `ResultJson<List<Map...>>`（51 个，12 个 Controller）**

| Controller | 数量 | 端点 |
|---|---:|---|
| `TenantController` | 24 | list/create/apply/availability/requestStatus/resubmitPreview/pendingCount/deliver/uploadMaterial/overview/detail/usage/autoApprove/requests/approveRequest/rejectRequest/inventory/createOpenInvite/openInvites/previewOpenInvite/acceptOpenInvite/createInvite/invites/onboarding |
| `OpsController` | 7 | runCheckup/lastCheckup/checkupHistory/checkupTrend/checkupDetail/batchForceLogout/presence |
| `DeepController` | 5 | start/act/pending/sessionGoal/goalEvents |
| `TeamController` | 5 | isEnabled/setEnabled/send/interrupt/drain |
| `AuditController` | 2 | list/verify |
| `JoinController` | 2 | preview/accept |
| `ConfigController` | 1 | trace |
| `DescCacheController` | 1 | stats |
| `MailController` | 1 | deliveries |
| `SandboxToolCallbackController` | 1 | toolCall |
| `SearchIndexController` | 1 | stats |
| `UsageStatsController` | 1 | usage |

**其他弱类型（14 个端点）**

- `ResultJson<Object>` ×4：`TeamController.messages/memberHistory/tasks/taskEvents`（框架返回直接透传）
- `ResultJson<String>` ×4：`DescCacheController.prune/clear`、`SearchIndexController.reindex/clear`（data 是提示文案）
- 实体/内部类直出 ×6：`EvaluationController.getSet`（`RetrievalEvaluationService.EvalSet`）、`EvaluationController.run`（`.EvalResult`）、`OpsController.saveAnnouncement`（`Announcement`）、`OpsController.listAnnouncements/activeAnnouncements`（`List<Announcement>`）、`TeamController.members`（`List<AgentTeamService.Member>`）

**Controller 内直接 `Map.of` 拼响应（11 处）**

- `WorkflowController` 6 处：create/export/importDsl/update/delete/get
- `WebPushController` 3 处：subscribe/unsubscribe/sendTest
- `OidcController` 1 处：login
- `CredentialController` 1 处：create/update 返回 `{id}`

### 2.4 Service 层返回面（VO 化的主战场）

- service 包内 `ResultJson` public 方法 **468 个**：裸 `ResultJson` **409**、带泛型 **59**（其中 `Map`/`Object`/`String` 泛型 **55**）。
- 签名扫描返回 `Map` / `List<Map>` / `JSONObject` / `JSONArray` 的 public 方法 **566 个**，分布在 **177 个文件**（包含内部中间 Map，如索引聚合、缓存映射；真正面向响应的需逐项甄别）。
- 按 Controller → Service 调用追踪，**152 个端点**直接委托给返回 `Map`/`JSONObject` 的 service 方法（含 12 个协议端点）：`TenantController`(24)、`WorkflowController`(14)、`AgentEvalController`(11)、`ExecutorController`(11)、`ScimController`(10)、`TeamController`(9)、`TraceController`(8)、`OpsController`(7)、`OpenRunController`(6)、`MemoryController`(6)、`WebPushController`(5)、`DeepController`(5)、`SessionProcController`(4)、`KnowledgeController`(4) 等。

**Map 返回方法最多的 Service 文件（前 25，签名含内部结构）**

| 文件 | Map/JSON 返回方法数 |
|---|---:|
| `service/HybridRetrievalService.java` | 18（内部检索结构，非响应体） |
| `service/ModelRegistryService.java` | 16 |
| `service/ArtifactService.java` | 14 |
| `service/WorkflowService.java` | 14 |
| `service/DocumentService.java` | 13 |
| `service/GraphRagService.java` | 13 |
| `service/RoleService.java` | 13 |
| `service/AgentEvalService.java` | 12 |
| `service/MarketService.java` | 12 |
| `service/openai/OpenAiCompatProtocol.java` | 12（协议层，保留） |
| `service/RetrievalEvalCatalogService.java` | 11 |
| `service/RetrievalEvalRunService.java` | 11 |
| `service/ScheduledJobService.java` | 11 |
| `service/McpClientService.java` | 10 |
| `service/AgentService.java` | 9 |
| `service/KbInsightsService.java` | 9 |
| `service/TenantRequestService.java` | 9 |
| `service/SessionService.java` | 8 |
| `service/TraceService.java` | 7 |
| `service/executor/ExecutorSelfService.java` | 7 |
| `service/ConfigService.java` | 6 |
| `service/KnowledgeBaseService.java` | 6 |
| `service/OpsCheckupService.java` | 6 |
| `service/TenantService.java` | 6 |
| `service/openrunapi/OpenRunWebService.java` | 6 |

**其他重点（WebService/Facade 层直接返回 `ResultJson<Map>` 的）**

- 租户：`TenantApplyFacade`(10)、`TenantOpenInviteFacade`(4)、`TenantInviteFacade`(3)、`TenantAdminService`(7)
- 运维/深度/团队：`OpsMonitorWebService`(7)、`DeepWebService`(5)、`TeamWebService`(5)
- 执行器/开放 API：`ExecutorPairingFacade`(4)、`ExecutorSelfService`(7)、`OpenRunWebService`(6)
- 其他：`RetrievalEvalGovernanceService`(2)、`CredentialService`/`WebPushNotifier`/`TenantInviteService` 等

---

## 三、VO 改造规范（建议先拍板，再按项动手）

1. **包与命名**：新建 `com.wenqu.ai.vo`（按域分子包可选：`vo.tenant`、`vo.eval`…），响应类统一 `XxxVo`；只读响应优先用 `record`（可减少样板，Jackson 原生支持），需要可选字段/Lombok 风格则用 `@Data`。请求 DTO 仍留 `dto/*Request`。
2. **JSON 形状 1:1 不变**：字段名、嵌套层级、数字类型、空值语义必须与旧 `Map` 输出一致。**重点坑**：旧 `LinkedHashMap` 通常「有值才 put」，改成 VO 后 null 字段会默认序列化出来 → 需要 `@JsonInclude(JsonInclude.Include.NON_NULL)`（或按域确认前端可接受缺失字段）；分页/批量结果字段（`succeeded/failed/items/total/nextCursor/hasMore`）逐字保留。
3. **泛型化 `ResultJson`**：业务端点统一 `ResultJson<XxxVo>` / `ResultJson<List<XxxVo>>`；无 data 的操作返回 `ResultJson<Void>`（若原 data 是提示字符串则保留 `ResultJson<String>`，不改 JSON 形状）。Service 方法签名同步改为返回具体类型（或 `ResultJson<XxxVo>`，与现有 `serviceapi` 风格一致）。
4. **允许保留 Map 的地方（不进 VO）**：
   - 真动态键结构：如 `typeCounts: Map<String,Integer>`、`presence.users`（uid→时间）、标签/参数键值表、工具 inputSchema（JSON Schema）、任意透传 JSON；
   - 外部协议原生结构：OpenAI 兼容、SCIM、OpenAPI 契约、执行器协议（可另立 P3 用 VO 收口，但不套 `ResultJson`）；
   - 内部中间聚合（如 `HybridRetrievalService`、`DocumentStatsService` 映射查询结果），不要求改成 VO，只要求在 Controller 边界转成 VO。
5. **不夹带行为改动**：不顺手改字段名、不改排序/分页口径、不改错误文案、不改权限/租户/事务语义；发现 bug 记入本清单「遗留发现」另立项。
6. **守卫**：
   - ArchUnit 棘轮：新增 Controller 端点必须返回 `ResultJson<具体VO>`（协议/流式/文件白名单除外）；Controller/Service 不得新增 `ResultJson<Map...>`、`Map<String,Object>` 响应方法（存量白名单只减不增）。
   - 验证口径：每域改造前用 8091 隔离栈记录受影响端点的响应 JSON 快照（字段路径→类型/样例值），改后逐接口 diff；`mvn verify` 全绿；实机按域走一遍（遵循既有「隔离库 + 不碰 8090」约定）。

---

## 四、改造清单（按域分批，逐项确认后执行）

> 执行建议：与 `Controller治理清单.md` 同节奏——一次一项 → 本地验证 → 实机验证 → 勾选 → 提交 → 下一项。
> 优先级：P0 = Map 最密集/核心对外面；P1 = 常规域；P2 = 边缘/小面；P3 = 协议层可选。

### R01 [P0] 租户域（Map 最密集） ✅ 已完成 2026-12-20（`fe08e7d3`）
- [x] 范围：`TenantController` 33 端点（24 个 Map 泛型 + 9 个裸 ResultJson）；`TenantAdminService`、`TenantApplyFacade`、`TenantOpenInviteFacade`、`TenantInviteFacade`；底层 `TenantService`、`TenantRequestService`、`TenantOpenInviteService`、`TenantInviteService`。
- [x] VO：`TenantRowVo`、`TenantCreateResultVo`、`TenantOverviewVo`、`TenantDetailVo`、`TenantUsageVo`、`TenantInventoryVo`、`TenantAutoApproveVo`、`TenantApplyResultVo`、`TenantAvailabilityVo`、`TenantRequestStatusVo`、`TenantRequestPreviewVo`、`TenantRequestRowVo`、`TenantOpenInviteVo`、`TenantOpenInvitePreviewVo`、`TenantInviteVo`、`TenantInviteOnboardingVo` 等。
- [x] 其余 9 个裸 ResultJson 一并补泛型（按现有 data 实际形状，如 `ResultJson<String>` / `ResultJson<Void>`）。
- [x] 验收：租户全链（列表/开通/启停/成员归属/概览/详情/用量/自动开通/申请/驳回重提/邀请/首登引导/落点清单）JSON 快照 diff 无变化。

- [x] 落地：新增 `com.wenqu.ai.vo.tenant` 27 个 VO（record），租户 4 个 Facade/Service 与 `TenantService`/`TenantRequestService`/`TenantOpenInviteService`/`TenantInviteService`（create/list）/`TenantOnboardingService`/`TenantMaterialService`/`TenantDiskInventory` 全部改 VO 返回；`TenantController` 33 端点补齐泛型。顺带拆分 `TenantQueryService`（只读视图，原 TenantService 减负）、`SecureTokens`（邀请令牌生成，替换重复 SecureRandom/Base64）、`TenantDiskInventory` 拆子方法降复杂度；更新 `TenantServiceFailClosedTest` 构造装配。
- [x] 实机验证（2026-12-20，8091 隔离库 + enterprise）：改造前/后各跑同一套 33 端点租户全链（69 份响应快照）逐字段对比，除申请单随机编号不同外 **0 差异**；补测带材料申请/驳回重提/材料签名 URL/域名白名单自动开通分支通过；`mvn -o verify` 663 测全绿（0 失败/2 跳过）、Checkstyle 0 违规。
- [x] 本项残留（不扩面）：`TenantService.brandOf` 仍返回 Map（AuthController 登录页品牌，归 R12）；`TenantInviteService.preview/accept` 仍返回 Map（JoinController 加入链路，归 R10/R12）。
### R02 [P0] 运维域 ✅ 已完成 2026-12-20（`a3ad02fd`）
- [x] 范围：`OpsController` 14 端点（7 Map 泛型、3 个 `Announcement` 实体直出、其余裸 ResultJson）；`OpsMonitorWebService`、`OpsAnnouncementWebService`、`OpsCheckupService`。
- [x] VO：`OpsCheckupReportVo`、`OpsCheckupCheckVo`、`OpsCheckupHistoryRowVo`、`OpsCheckupTrendPointVo`、`OpsBatchForceLogoutVo`、`OpsPresenceVo`、`AnnouncementVo`（替换实体直出；2 个列表端点复用）。
- [x] 验收：巡检/最近报告/历史/趋势/详情/批量强制下线/在线快照/公告全链。

- [x] 落地：新增 `com.wenqu.ai.vo.ops` 7 个 VO（巡检项/报告/历史摘要/趋势点/批量强退/在线快照/公告）；`OpsCheckupService` 全方法返回 VO 并去掉嵌套 `Check` record，`OpsMonitorWebService`/`OpsAnnouncementWebService`/`OpsController` 14 端点全部补齐泛型；`OnlinePresenceService.snapshot` 返回 `OpsPresenceVo`；公告响应由实体 `Announcement` 改为 `AnnouncementVo`（字段逐一保留，含 null 键）。
- [x] 实机验证（2026-12-20，8091 隔离库 + enterprise）：改造前/后各跑巡检全链/历史/趋势/详情/在线快照/单个与批量强制下线/公告发布更新已读下线删除（23 份响应快照），除随机 ID/时间/耗时外逐字段 0 差异；`mvn -o verify` 663 测全绿、Checkstyle 0 违规。

### R03 [P0] 工作流域 ✅ 已完成 2026-12-20（`746375fb`）
- [x] 范围：`WorkflowController` 29 端点（28 裸 ResultJson；6 处 inline `Map.of`）+ `WorkflowApiController` 3 端点；`WorkflowService`（14 Map 方法）、`workflowapi/WorkflowApiWebService`、`WorkflowEngine` 响应面。
- [x] VO：`WorkflowRowVo`、`WorkflowDetailVo`、`WorkflowExportVo`、`WorkflowBriefVo`（id/name，合并 4 处 Map.of）、`WorkflowValidateVo`、`WorkflowBatchResultVo`（含失败条目 `WorkflowBatchFailureVo`）、`WorkflowTemplateVo`、`WorkflowVersionVo`、`WorkflowConfigDefaultsVo`、`WorkflowAutomationVo`。
- [x] 验收：CRUD/导出/导入/批量/发布/版本回滚/校验/运行/DSL 解读全链；`Map.of` 字段（name/description/dsl/id）逐字一致。

- [x] 落地：新增 `vo.workflow` 17 个 VO + `vo.common` 批量结果 2 个 VO；`WorkflowQueryService.listVisible`→`WorkflowListVo`、`WorkflowCatalogService` 批量/校验→`BatchResultVo`/`WorkflowValidateVo`、`WorkflowVersionService` 发布/下线/版本/回滚→VO、`WorkflowAutomationService` 自动化配置与事件订阅→VO、`WorkflowService` 对应出口同步；`WorkflowWebService` 30 个方法全部改强类型，`WorkflowApiWebService` 对外 run 视图与 webhook 改 VO；Controller 两处 29 端点补齐泛型；`BatchResults` 增 `failItemVo`/`resultVo`（原 Map 版本保留给其他域）。
- [x] 实机验证（2026-12-20，8091 隔离库）：改造前/后各跑列表/详情/导出/导入/更新/校验（好 DSL 与坏 DSL）/发布/版本/回滚/自动化读写/同步运行/运行历史/运行详情/待审批/立即定时触发/批量发布下线删除/删除/从智能体转换（失败分支）（31 份响应快照），除随机 workflow id 外逐字段 0 差异；`mvn -o verify` 663 测全绿、Checkstyle 0 违规。

### R04 [P0] 智能体域 ✅ 已完成 2026-12-20（`e8625b13`）
- [x] 范围：`AgentController` 18 端点（全裸 ResultJson）；`AgentQueryService`(7)、`AgentCommandService`(8)、`AgentPublishService`(3)、`AgentService`(9)、`AgentVersionService`(2)。
- [x] VO：`AgentRowVo`、`AgentDetailVo`、`AgentSubVo`、`AgentConfigDefaultsVo`、`AgentToolCatalogVo`、`AgentPermissionPresetVo`、`AgentPreviewHttpToolsVo`（含 ops/warnings 嵌套）、`AgentVersionVo`、`AgentPublishStateVo`、`AgentBatchResultVo`。
- [x] 验收：列表/可用/可咨询/子智能体/默认值/工具名册/档位名册/创建/编辑/发布/回滚/版本/批量删。

- [x] 落地：新增 `vo.agent` 14 个 VO；`AgentService` 的 available/consultable/subAgents/configDefaults/listVersions/rollback 全改 VO，`AgentVersionService` 版本行与回滚、`ToolInventoryService.agentCatalog`、`PermissionPolicyResolver.catalog`、`HttpToolService.preview` 同步 VO；`AgentQueryService`/`AgentCommandService`/`AgentPublishService` 与 `AgentController` 18 端点补齐泛型；`McpServerService` 两处 `available()` 消费改 VO 访问器。
- [x] 分享配置形状：原实现「未发布 / 发布结果 / 已发布查询」三份 Map 键集合不同（`lastVisitAt` 仅查询已发布时出现且可为 null），用密封接口 `AgentPublishVo.Summary`（NON_NULL）+ `State`（含 lastVisitAt）逐键复刻。
- [x] 实机验证（2026-12-20，8091 隔离库）：改造前/后各跑列表/可用/可咨询/子智能体/默认值/工具名册/档位名册/HTTP 预览/新建/编辑/版本/回滚/设默认/发布查询-开启-撤销-平台预置拒绝/批量删除/删除（25 份响应快照），除随机智能体 id 外逐字段 0 差异；`mvn -o verify` 663 测全绿、Checkstyle 0 违规。

### R05 [P0] 供应商与模型域 ✅ 已完成 2026-12-20（`d5d94861`）
- [x] 范围：`ProviderController` 21 端点（全裸 ResultJson）；`ProviderQueryService`(7)、`ProviderCommandService`(10)、`ProviderCheckService`(3)、`ProviderConnectionService`、`ProviderVerifyService`(3)、`ModelViews`、`ModelRegistryService`(16)、`ModelReasoningCatalog`(3)。
- [x] VO：`ProviderRowVo`、`ProviderModelVo`、`ProviderTypeCountsVo`/`ModelBriefVo`、`ProviderMatrixVo`、`ProviderAvailableVo`、`ProviderReferenceVo`、`ProviderTestResultVo`、`ProviderVerifyVo`、`ProviderSaveResultVo`、`ModelReasoningCatalogVo`。
- [x] 保留 Map：`typeCounts`（类型→计数）、模型任意 extra/reasoning body（动态协议字段）、额度字段并入 ProviderRowVo 且保持脱敏口径。
- [x] 验收：列表/矩阵/类型/可用/引用/模型/更新/启停/批量/清模型/保存模型/连通性测试全链；凭据永不出服务端。

- [x] 落地：新增 `vo.provider` 19 个 VO；`ModelViews` 的供应商行/模型行/分组头改 VO，`ModelRegistryService` 的 listProviders/listModels/available/fetchRemoteModels、`ProviderUsageService.matrix`、`ModelReferenceScanner.overviewOf`、`ProviderVerifyService`（含每日兜底）、`ConnectivityProbeService` 全链探测、`ModelReasoningCatalog` 方言目录、`ProviderReferenceReplaceService.replace` 全部改 VO；`ProviderQueryService`/`ProviderCommandService`/`ProviderCheckService`/`ProviderConnectionService` 与 `ProviderController` 21 端点补齐泛型；`ProviderUsageService` 新增 `callsByProvider()` 供 VO 拼装。
- [x] 形状要点：核验在途跳过分支只有 4 个键 → `ProviderVerifyVo` 标 `NON_NULL` 复刻；替换失败分支只有 `error` → `ProviderReplaceResultVo.error()` 静态工厂；新建/更新供应商返回实体全量（含 `apiKey` 密文键位）→ `ProviderSavedVo` 逐键复刻不额外脱敏。
- [x] 实机验证（2026-12-20，8091 隔离库）：改造前/后各跑列表/矩阵/可用/方言目录与判定/新建/更新/保存模型/模型列表/引用清单/连通性测试/单个与批量核验/陈旧核验/清会话模型/远程拉取（失败分支）/引用替换（空目标与成功）/启停/批量启停与删除/删除（31 份响应快照），除随机供应商 id、脱敏 Key 后 4 位、耗时/时间戳外逐字段 0 差异；模型速览顺序原实现即随 HashMap 迭代非确定，按集合比对一致。`mvn -o verify` 663 测全绿、Checkstyle 0 违规。

### R06 [P1] 检索评估域 ✅ 已完成 2026-12-20（`dc833252`）
- [x] 范围：`EvaluationController` 28 端点（26 裸 ResultJson + `EvalSet`/`EvalResult` 实体直出）；`RetrievalEvalGovernanceController` 2 端点；`evalapi` 三 Facade、`RetrievalEvalCatalogService`(11)、`RetrievalEvalRunService`(11)、`RetrievalEvaluationService`(5)、`RetrievalEvalGateService`(3)、`RetrievalEvalGovernanceService`(2)、`RetrievalEvalRegressionService`(2)。
- [x] VO：`EvalSetVo`、`EvalCaseVo`、`EvalRunRowVo`、`EvalRunDetailVo`、`EvalRunResultVo`、`EvalMetricsVo`、`EvalGateVo`、`EvalOverviewVo`、`EvalCompareVo`、`EvalFollowupVo`、`EvalAutoReportVo`、`EvalAnswerStatusVo`、`EvalGovernanceScanVo`。
- [x] 注：本域 Controller 还有 `@RequestBody JSONObject` 存量（`EvaluationController.createCase/updateCase/importCases/regressionPreview/regressionCases/followup` 等），属 `Controller治理清单` 的 DTO 化项；本项只动返回。
- [x] 验收：评估集/用例/参数组/运行历史/结果/取消/基线/对比/豁免/体检/灰度治理全链；实体字段多余字段若前端依赖需确认（建议保留原字段）。

- [x] 落地：新增 `vo.eval` 35 个 VO；`RetrievalEvalCatalogService`（详情/用例行/生成/增删改导入导出/回归回流）、`RetrievalEvalRunService`（运行启动/历史/详情/结果/取消/基线/对比/导出/总览）、`RetrievalEvaluationService`（追问评估/答案评测状态/差评回流）、`RetrievalEvalRegressionService`、`RetrievalEvalGovernanceService` 全部改 VO；运行侧 JSON 解析/摘要/趋势/门禁视图抽到 `service/EvalRunViews`（原 `RetrievalEvalRunService` 减负）；`EvaluationController` 28 端点 + `RetrievalEvalGovernanceController` 2 端点补齐泛型。
- [x] 形状要点：总览「无评估集」分支原实现提前返回、不带 `gate/lastRunMetrics/runningRun` 三键 → `EvalOverviewVo` 拆 `Empty`/`Full` 密封接口复刻；`qualityScore` 原为 int（曾误写成 double，快照抓出后改回）；用例列表空态 `counts={}` 用 `Object` 字段保原样。
- [x] Checkstyle 校准：响应 VO 包（`com.wenqu.ai.vo.*`）加入 `ClassFanOutComplexity.excludedPackages`。理由：该指标量的是「协作者数量」，record 数据载体无行为；若计入，任何做响应 VO 化的服务都会被迫加文件级白名单，等于用闸门惩罚正确做法。同时记录 Checkstyle 9.3 的 `excludedPackages` **不递归**、必须逐个子包列出的坑。
- [x] 实机验证（2026-12-20，8091 隔离库 + enterprise）：改造前/后各跑 43 个响应快照（空库总览/集合/用例/运行/报告/治理、生成评估集、用例增删改导入导出、差评回流、异步运行启动、run-auto、答案评测、同步运行、各类错误分支），逐字段 0 差异；`mvn -o verify` 663 测全绿、Checkstyle 0 违规。

### R07 [P1] 智能体评测域 ✅ 已完成 2026-12-20（`51c35dd6`）
- [x] 范围：`AgentEvalController` 13 端点（全裸 ResultJson）；`AgentEvalService`(12 Map 方法) 及 `AgentEvalScorer` 响应面。
- [x] VO：`AgentEvalSuiteVo`、`AgentEvalCaseVo`、`AgentEvalRunVo`、`AgentEvalRunDetailVo`、`AgentEvalResultVo`、`AgentEvalGateVo`、`AgentEvalCompareVo`、`AgentEvalSummaryVo`、`AgentEvalGenerateVo`。
- [x] 验收：suite/读写用例/生成/运行/取消/基线/对比/门禁全链。

- [x] 落地：新增 `vo.agenteval` 24 个 VO；`AgentEvalService` 的套件详情/用例维护/采样生成/运行历史/运行详情/取消/基线/对比/门禁/总览全改 VO，套件/用例/运行/结果三个实体直出改为 VO（字段逐一保留）；`AgentEvalWebService` 与 `AgentEvalController` 13 端点补齐泛型。
- [x] 形状要点（快照抓出两轮）：① 门禁 `thresholdRate` 为 null 时也必须出现 → 该字段单独标 `ALWAYS`，其余字段 `NON_NULL`；② 总览行 `agentIcon/suite/caseCount` 恒出、`lastRun/deltaRate/runningRun` 有值才出 → 前三个无注解、后三个单独 `NON_NULL`；③ 总览「最近回归」带 `agentName` 而门禁 lastRun 不带 → 拆 `AgentEvalRecentRunVo`；④ 对比 `avgTokens` 原为 double（曾误写 Long，编译期即拦下）。
- [x] 实机验证（2026-12-20，8091 隔离库 + enterprise）：改造前/后各跑 20 个响应快照（总览空/有数据、套件无/有、门禁五态分支、用例批量维护、采样生成、启动运行、运行历史、门禁保存前检查、各类 404 分支），逐字段 0 差异；`mvn -o verify` 663 测全绿、Checkstyle 0 违规。

### R08 [P1] 知识库 / 检索 / 图谱域 ✅ 已完成 2026-12-20（`66f3cb4e`）
- [x] 范围：`KnowledgeBaseController` 22 端点（21 ResultJson + 1 导出例外）、`KnowledgeController` 8、`KbApiController` 6、`GraphController` 11、`RetrievalDebugController` 1；`kbadmin/*`（Query 10 / Param 3 / Command 7）、`kbapi/*`（Query 4 / Views 3）、`knowledge/*`（Query 3 / Search）、`KbInsightsService`(9)、`GraphRagService`(13)、`graphapi/GraphWebService`(11)、`RetrievalDebugHitViews`(3)。
- [x] VO：`KbRowVo`、`KbDetailVo`、`KbParamDefaultsVo`、`KbProbeVo`、`KbInsightsOverviewVo`、`KbInsightsVo`、`KbUnmatchedVo`、`KbFeedbackVo`、`KnowledgeChunkVo`、`KnowledgeQaVo`、`KbApiKbBriefVo`、`KbApiDocBriefVo`、`GraphStatusVo`、`GraphViewVo`、`GraphTripleVo`、`GraphEntityDetailVo`、`GraphSearchHitVo`、`RetrievalDebugResultVo`、`RetrievalDebugHitVo`。
- [x] 验收：知识库列表/建改/试检索/洞察/未匹配/反馈/回收站/移动文档/图谱状态与视图/检索调试全链；调试命中结构字段多，逐键快照。

- [x] 落地：新增 `vo.kb` 21 个 + `vo.graph` 17 个 VO；`KnowledgeBaseService.listWithCounts`→`KbRowVo`、`KbInsightsService`（概览/洞察/未命中/绑定智能体/试检索/归档/反馈/未命中记录）、`GraphRagService`（构建/状态/三元组/视图/实体详情/邻域/搜索/源块/清空）、`GraphDocMigration.repairMovedDocsGraph` 全部改 VO；`kbadmin` 三服务与 `GraphWebService`、`KnowledgeBaseController` 22 端点 + `GraphController` 11 端点补齐泛型。
- [x] 形状要点：概览行除列表行字段外还带 `docCount`（原实现透传列表行）→ VO 补该字段，快照抓出后修正；实体详情的两种聚合分组保持动态结构（`Object`）；试检索命中与参数保留动态块。
- [x] 实机验证（2026-12-20，8091 隔离库 + enterprise）：改造前/后各跑 27 个响应快照（参数默认值/引擎/提示、库列表/详情/概览、洞察/未命中/智能体、试检索、图谱状态/视图/三元组/搜索/实体/邻域/源块/清空/修复、检索调试、各类错误分支），逐字段 0 差异；`mvn -o verify` 663 测全绿、Checkstyle 0 违规（含更新 `GraphRagMoveTest` 到 VO 断言）。

### R09 [P1] 文档 / 手册 / OCR 域 ✅ 已完成 2026-12-20（`9c852641`）
- [x] 范围：`DocumentController` 29 端点（28 ResultJson + 1 下载例外）、`ManualController` 3、`OcrController` 1；`DocumentService`(13)、`DocumentCommandService`、`DocumentBatchService`、`DocumentAdminService`、`DocumentUploadService`、`DocumentQueryService`、`DocumentStatsService`(5)、`ParseQueueService`、`ManualWebService`、`OcrWebService`。
- [x] VO：`DocumentRowVo`、`DocumentDetailVo`、`DocumentVersionVo`、`DocumentUploadResultVo`、`DocumentStatsVo`、`DocumentHealthReportVo`、`DocumentQueueStatsVo`、`DocumentRecycleRowVo`、`DocumentParseResultVo`、`DocumentBatchResultVo`、`ManualRowVo`、`OcrResultVo`。
- [x] 保留内部 Map：`docKbMap`、`statsHitCounts`、`hitStatsByDoc` 等查询索引结构（只改 Controller 边界）。
- [x] 验收：上传/列表/队列/统计/健康度/版本/重解析/停用/标签/回收站/恢复/彻底删除/批量操作全链。

- [x] 落地：新增 `vo.document` 13 个 VO（**全部带 `@Schema` 字段说明**）；`DocumentService`/`DocumentStatsService`/`DocumentVersionService`/`ParseQueueService` 与 `document` 包五服务、`ManualWebService`、`OcrWebService` 全部改 VO；`DocumentController` 28 端点 + `ManualController` 3 + `OcrController` 1 补齐泛型。
- [x] 形状要点：批量操作明细统一 `RecycleBatchItemVo`（fileName/msg 有值才出）；解析队列统计 `capacity` 恒出而 `executorActive/executorQueue` 仅统计行非空时出；`DocumentHealthRowVo` 保留 `docCount` 之外的完整健康字段；`deleteTask` 原返回整数（曾误写 String，编译期拦下）。
- [x] 实机验证（2026-12-20，8091 隔离库 + enterprise）：改造前/后各跑 23 个响应快照（队列统计/作废清单/文档列表/回收站/命中统计/健康度/向量诊断/版本/批量四类/手册三端点/OCR 健康/各类错误分支），逐字段 0 差异；`mvn -o verify` 663 测全绿、Checkstyle 0 违规。

### R19a [横切] 响应 VO 与请求 DTO 的 Swagger 字段说明 ✅ 已完成 2026-12-20（`caf5b2d9` + `0f53d988` + `76b480b0`）
- [x] 缺口：VO 化之后 195 个 VO 零 `@Schema`、168 个请求 DTO 仅 5 个有——Swagger 上只有裸字段名，`status` 是 0/1 还是 0/1/2/3、`tokensThisMonth` 是本月还是累计全靠读实现猜。
- [x] 落地：195 个 VO（1677 条说明）+ 168 个 DTO 全部补 `@Schema`；类上写用途，字段写含义、取值枚举、单位与「省略/空串」语义。
- [x] 守卫：`VoSchemaDocTest` 三条棘轮——VO 类与每字段、DTO 类与每字段都必须有说明，且白名单不许留僵尸条目；`GRANDFATHERED` 与 `DTO_GRANDFATHERED` 均为空（零豁免）。
- [x] 技术要点：`@Schema` 写在 record 组件上会同时落到字段与访问器；单行类体（`class X { private A a; }`）与带初始值字段（`= 1`）需单独处理；`values`/`groups` 这类「按出现字段收集」的内部容器跳过。
- [x] 实测（8094 隔离栈拉 `/v3/api-docs`）：529 个 schema；抽样 VO 5 个、DTO 5 个均 100% 字段有说明。
- [x] 验证：`mvn -o verify` 666 测全绿、Checkstyle 0 违规。

### R10 [P1] 会话 / 聊天 / 分享 / 团队 / 深度执行域
- [x] 范围：聊天系 `ChatSessionController`(11)、`ChatSessionOverrideController`(3)、`ChatSessionStateController`(2)、`ChatShareController`(6)、`ChatHitlController`(10)、`ChatSteerController`(5)、`ChatMessageGroupController`(4)、`ChatAttachmentController`(2)、`ChatHistorySummaryController`(1)、`ChatTurnChangesController`(1)、`ChatIdentityController`(1)、`ChatReconnectController`(1 RJ + SSE)、`ChatRunController`(1 RJ + SSE)；`ShareController`(13 RJ + 3 例外)；`DeepController`(5 Map)、`TeamController`(5 Map + 4 Object + 1 实体列表 + SSE)；`SessionProcController`(4)；`sessionapi/*`、`shareapi/*`、`hitlapi/*`、`chatsteerapi/*`、`chatmsgapi/*`、`attachmentapi/*`、`chatidentityapi/*`、`teamapi/TeamWebService`、`GoalService`(5)、`SessionHistoryReader`(4)。
- [x] 落地：新增 5 个 VO 包共 40 个 VO——`vo.session`(17：工作区/分享记录/分享状态/待办/压缩/历史摘要/进程清单与两侧能力/停止结果/实况/批量删除/新建/模型/权限)、`vo.team`(10：开关/切换/成员/发消息/中断/收起/消息/任务节点与依赖边/任务事件)、`vo.goal`(6：目标视图/预算/结论/证据项/当前目标/过程事件)、`vo.hitl`(17：工具卡/提问卡与题面/计划卡与版本/三张列表包络/裁决与作答结果/单卡记录/外溢原文三种读口/过程回放条目与轮组)、`vo.chat`(10：运行态/停止/插话三态与队列项/上传/附件有效性/消息分组变更/知识块详情)、`vo.share`(4：会话只读页/智能体分享信息/游客会话列表/清除结果)、`vo.identity`(2：`MeVo` sealed `Minimal`/`Present` + `MenuNodeVo`)。
- [x] 落点：`SessionWorkspaceView`、`SessionProcService`、`SessionShareService`、`SteerQueueService`、`ToolSpillService`、`GoalService`/`GoalViewAssembler`、`ChatService.listSessionEvents`、`ChatRunRuntime.runStatus`、`HitlDecisionService` 三张卡与外溢读口、`WenquTeamGateway.messages/tasks`、`TeamTaskEventService`、`MenuService.visibleMenusFor`、`HistoryCompactionService`、`AuthService`（新增 `identityOf`，实体不外露）；17 个 Controller 与 10 个 web service 全部补齐泛型。
- [x] 形状要点（快照抓出后修正）：`/auth/me` 的 `avatar/email/departmentId/role/roles` 与菜单 `parentId/icon` 空值必须带键 → `MeVo` 拆 sealed `Present`/`Minimal`、`MenuNodeVo` 只在 `children` 上按非空；`SessionCompactVo` 在 `scheduled=true` 时只有前两键 → 其余字段 `NON_NULL`；`TeamMessageVo.id` 是 `long`（框架 `TeamMessage.id()`），`TeamDrainVo.stopped` 是 `int`（叫停成员数）不是 boolean；`HitlApprovalRecordVo` 保留实体全字段（含 `answer/resolvedAt` 审计列），`getApproval` 仍返回实体供内部判定，另加 `getApprovalView` 给端点。
- [x] 保留动态结构：会话历史行（`role/content/blocks/timeline/...` 随轮次增减）、分享页消息行、进程行（执行器/沙盒协议字段）、过程回放 `data/usage/retrieval` 载荷、插话条目 `attachments` 元信息、附件反馈的评分入参——这些都是设备端或历史行决定的形状，服务端不重写。
- [x] 验收：`mvn -o verify` 666 测试全过 / Checkstyle 0；隔离栈双组快照（36 + 36 端点）改造前后**逐字段 0 差异**；真实模型回归（`b0d17070/glm-5.4`）会话问答入库、分享页 2 条消息、工作区/摘要/待办/进程/团队/插话队列/事件回放形状全对，游客智能体分享链路（info/chat/run/history/asks/plans/stop/clear）全通。

### R11 [P1] 市场 / 技能 / 产物域
- [x] 范围：`MarketController` 11 RJ（1 下载例外）、`SkillController` 15 RJ（1 下载例外）、`ArtifactController` 9 RJ（1 批量下载例外）；`marketapi/MarketWebService`(11)、`MarketService`(12)、`SkillQueryService`(7)、`SkillCommandService`(8)、`SkillViewAssembler`(3)、`ArtifactService`(14)、`ArtifactWebService`(9)。
- [x] 落地：新增 3 个 VO 包共 27 个 VO——`vo.market`(15：条目行/分页/页签计数/MCP 配额/已装分页/可更新/版本与版本列表/详情/安装结果/作者统计与逐日点与最近安装人/删除结果)、`vo.skill`(16：行视图/清单/页头统计/文件/详情/正文/文件正文/版本历史/使用统计（sealed Empty/Full）/最近使用/批量条目与汇总/删除/启停)、`vo.artifact`(6：行/统计/正文/批量移动/签名/批量删除)。
- [x] 落点：`MarketService` 全部读出口与写回包、`MarketWebService` 11 端点；`SkillViewAssembler`（行视图与页头统计）、`SkillQueryService`、`SkillCommandService`；`ArtifactService.list/stats/rename/moveProjectBatch/refreshSignatures/readContent/adoptFromSession/toDto`、`ArtifactWebService` 9 端点；`SubAgentBranchRuntime` 分支产物收编同步改吃 VO。
- [x] 形状要点（快照抓出后修正）：`MarketItemVo.installedVersion` 未安装时值为 null 但**键必须出现** → 该类整体不挂 NON_NULL，只在 MCP 四个专属字段上逐字段 `@JsonInclude(NON_NULL)`；`SkillStatsVo` 无调用记录时原实现回 `{}` → 拆 sealed `Empty`/`Full`；`SkillDetailVo.filesError`、`SkillContentVo.raw`、`MarketDetailVo` 的技能/配置预览互斥分支均按非空。
- [x] 拆类：`SkillStatsAssembler`（统计 Map → 视图的逐键兜底，从 `SkillQueryService` 抽出，避免 NPathComplexity 破 800）。
- [x] 保留动态结构：市场条目载荷预览 `configJson`、技能 `limits`、技能版本历史（存储决定字段）、`SkillStatsVo.Full.lastUsedAt`（存储原值）。
- [x] 验收：`mvn -o verify` 666 测试全过 / Checkstyle 0；隔离栈 55 份快照（市场 13 + 技能 25 + 产物 12 端点）改造前后**逐字段 0 差异**（市场官方模板 id 随机导致 update_time 并列，比较时按 itemKey 归一排序）；真实数据回归：市场列表/详情/安装官方工作流（`workflowId` 落地）/已装/计数/版本/我的统计、技能新建→列表→详情→正文→文件→编辑→版本→批量→启停→删除、产物列表/统计/重命名/移动/批量/签名/正文预览/删除全链通过。

### R12 [P1] 用户 / 权限 / 认证 / 组织 / API 接入管理域
- [x] 范围：`AuthController` 6、`UserController` 18 RJ、`RoleController` 19、`DepartmentController` 4、`IdentityAdminController` 11、`ApiKeyController` 11、`ServiceAccountController` 6、`CredentialController` 4（含 1 处 Map.of）、`JoinController` 2 Map、`OidcController` 3 RJ（callback 重定向例外）、`SamlController` 1 RJ（login 重定向例外）；`AuthService`/`AuthWebService`、`UserCommandService`(11)/`UserQueryService`/`UserSettingsService`、`RoleService`(13)/`RoleWebService`、`OrgService`(7)、`IdentityAdminWebService`(11)/`IdentityProviderService`、`ApiKeyService`(3)/`ApiKeyWebService`(11)、`ServiceAccountWebService`、`CredentialService`(4)、`JoinWebService`、`OidcService`。
- [x] 落地：新增 8 个 VO 包共 42 个 VO——`vo.auth`(8：品牌/首次运行/登录与登录画像/OIDC 授权地址/公开认证源与清单/SSO 兑换)、`vo.user`(9：成员行与身份绑定/分页/概览/偏好/批量与失败项/头像/新建回包)、`vo.rbac`(12：角色/选项/权限绑定/授权点目录/数据范围/临期授权/概览与汇总与逐角色统计/成员/有效授权/deny 规则)、`vo.org`(5：部门/认证源/连接测试/组映射/同步日志)、`vo.apikey`(10：行/新建/范围目录/删除/回显/范围设置/编辑/开关/轮换/洞察)、`vo.credential`(2)、`vo.serviceaccount`(4)、`vo.join`(1)。
- [x] 落点：`AuthService`（login/initializeAdmin/userInfo）、`TenantService.brandOf`、`TenantInviteService.preview/accept`、`OrgService`（成员列表/分页/概览/批量/新建/部门/偏好）、`RoleService`（角色/选项/授权点/概览/成员/deny/数据范围/有效授权）、`IdentityProviderService`/`IdentityMappingService`/`IdentityAdminWebService`、`ApiKeyService`/`ApiKeyWebService`/`OpenApiFunnelService.insights`、`ServiceAccountService`/`ServiceAccountWebService`、`CredentialService`/`CredentialWebService`、`OidcService`/`OidcProviderService`/`SamlService`/`SsoLoginCodeService`；11 个 Controller 与 13 个 web service 全部补齐泛型。
- [x] 形状要点（快照抓出后修正 8 处）：成员行用户属性空值必须带键（去掉类级 NON_NULL，只在 `roleExpires` 上保留）；新建用户回包不带角色/身份字段 → 单独 `UserCreatedVo`；API Key 行 `expireAt/lastUsedAt` 为 null 时键不出现（原经 fastjson 丢 null）；`ApiKeyScopesVo` 的键名必须是 `default`（`@JsonProperty`）；`DepartmentVo` 需带 `deleted`、`IdentityMappingVo` 需带 `tenantId`；认证源属性空值带键（只在租户两键上非空）；服务账号行原样带 `tokenHash`；服务账号 `roles` 端点原样返回字符串数组（不套 `{roles:[...]}`）。
- [x] 保留动态结构：`ApiKeyInsightsVo` 的 `keySummary/calls/daily/reasons/statuses/endpoints/perKey`（聚合口径由 SQL 决定）；`ApiKeyService.listForInsights()` 保留 Map 形态供漏斗内部追加首调/留存信号，对外端点走 `list()`。
- [x] 已确认非本次引入：`/role/permission-catalog` 的 `module` 列在**基线自身两次启动间**就会漂移（同一权限码被多个 Controller 共用时后注册者覆盖，顺序取决于 handler 扫描顺序）——同一基线跑两次也出现 4 处 module 差异，快照对比时按该列归一。
- [x] 验收：`mvn -o verify` 666 测试全过 / Checkstyle 0；隔离栈 110 份快照（认证 4 + 用户 24 + 角色 28 + 部门 4 + 认证源 18 + API Key 15 + 服务账号 8 + 凭据 5 + 加入 2 + OIDC/SAML 3 端点）改造前后**逐字段 0 差异**（`module` 列与随机令牌哈希除外）；真实数据回归：登录/品牌/me、用户建改批删+有效授权、角色建删+权限+概览、API Key 建列洞察删、凭据建删、服务账号建角色删全链通过。

### R13 [P2] 通知 / 邮件 / WebPush 域
- [x] 范围：`NotificationController` 10、`MailController` 2（1 Map + 1 RJ）、`WebPushController` 5（3 处 Map.of）；`NotificationWebService`(10)、`NotificationService`、`MailWebService`、`WebPushNotifier`(3)。
- [x] 落地：新增 `vo.notify` 17 个 VO——通知行/列表（游标）/未读数/类型计数/标记结果/删除结果/偏好与保存回显；邮件测试结果与投递台账行；WebPush 配置/设备/订阅/退订/逐设备测试结果/测试汇总/VAPID 密钥。
- [x] 落点：`NotificationService.list`（新增行视图映射）、`NotificationWebService` 10 端点、`MailWebService` 2 端点、`WebPushWebService` 5 端点、`WebPushNotifier`（`listDevices`/`sendTest`/`generateKeys`）；3 个 Controller 全部补齐泛型。
- [x] 形状要点（快照抓出后修正）：`NotificationListVo.nextCursor` 没有更多时为 null 但**键必须出现** → 去掉该类级 `NON_NULL`；`NotificationRowVo.actionable` 仍按非空（非待处理类通知原本就没有该键）。
- [x] 保留动态结构：无（本域返回体全部为固定形状）。
- [x] 验收：`mvn -o verify` 666 测试全过 / Checkstyle 0；隔离栈 20 份快照（通知 12 + 邮件 3 + WebPush 5 端点）改造前后**键集合与形状 0 差异**（`mutedTypes` 因基线脚本重复跑过一次偏好保存而有状态残留，键集合一致）；真实数据回归：通知列表/未读/计数/偏好读写/已读/删除/清空、邮件台账、WebPush 配置/订阅（设备落地）/测试（未配密钥走 failed 分支）/退订/密钥生成全链通过。

### R14 [P2] 配置 / 定时任务 / 索引运维 / 小工具面
- [x] 范围：`ConfigController` 8、`ScheduledJobController` 14、`ScheduleController` 4、`SearchIndexController` 3、`UsageStatsController` 1、`DescCacheController` 3、`ThinkLevelController` 2、`ToolInventoryController` 1、`SandboxToolCallbackController` 1；`ConfigAdminFacade`、`ConfigService`(6)/`ConfigSchemaService`、`ScheduledJobWebService`(14)/`ScheduledJobService`(11)、`ScheduleCenter`(2)/`ScheduleAdminService`、`searchindexapi`、`UsageStatsService`(2)、`ImageDescCache`、`ThinkPreferenceService`、`ToolInventoryService`(2)、`Sandboxtoolapi`(1)。
- [x] 落地：新增 3 个 VO 包共 22 个 VO——`vo.config`(4：对账/追踪/单项来源/关键词可用性)、`vo.schedule`(11：任务带执行态与写回视图/执行记录/健康度/总览/内置任务状态/触发结果/日志行与分页与清空)、`vo.ops` 追加 7 个（索引状态/描述缓存统计/用量统计/工具族与工具/沙盒回调结果/思考档位）。
- [x] 落点：`ConfigService.driftReport`、`ConfigAdminFacade`（trace/keyword/probe/update/reset）、`ScheduledJobService`（list/detail/overview/create/update/toggle/skipNext/runNow/runs）、`ScheduleCenter.snapshot/triggerNow`、`ScheduleAdminService.listRuns/clearRuns`、`SearchIndexWebService.stats`、`ImageDescCache.stats`、`UsageStatsService.usage/empty`、`ThinkLevelWebService`、`ToolInventoryService.inventory`、`SandboxToolCallbackWebService`；9 个 Controller 全部补齐泛型。
- [x] 形状要点（快照抓出后修正）：`ConfigItemVo.invalid` 空值须带键（去掉类级 NON_NULL，只在 `userOverride` 上保留）；定时任务有两种形状——**新建/更新/启停回 22 键（不带 `lastRun/health`）、列表/详情/跳过/立即执行回 24 键（`lastRun` 可为 null 但键在）** → 拆 `ScheduledJobBriefVo` + `ScheduledJobVo.brief()`；`DescCacheStatsVo.newest/oldest` 为 null 时键不出现（原经 MyBatis Map 丢 null 列）。
- [x] 保留动态结构：`/config` 快照与 `/config/schema`（面板分组由 defaults 前缀派生）、`UsageStatsVo.cards/heatmap/trend/models/kinds`（聚合 SQL 决定）、`ThinkLevelsVo.levels`、`/config/update` 与 `/config/reset` 的 `Map<String,String>`。
- [x] 注：`DescCache` 两个端点保留 `ResultJson<String>`（文案不变）。
- [x] 验收：`mvn -o verify` 666 测试全过 / Checkstyle 0；隔离栈 49 份快照（配置 12 + 定时任务 17 + 调度 4 + 索引 3 + 缓存 3 + 用量 2 + 思考 2 + 工具 1 + 沙盒回调 1 端点）改造前后**逐字段 0 差异**；真实数据回归：配置追踪/关键词/公开配置、任务创建/启停/跳过/执行日志/删除、调度快照与执行日志、索引与缓存统计、用量统计、思考档位、工具清单全链通过。

### R15 [P2] 可观测 / 审计 / 记忆 / 问答 / 变更追踪域
- [x] 范围：`TraceController` 9、`AuditController` 3（2 Map + 1 导出）、`MemoryController` 6、`QaController` 5、`ChatHistorySummaryController` 1、`ChatTurnChangesController` 1；`TraceService`(7)、`DashboardService`(4)、`AuditService`(4)/`AuditWebService`、`MemoryService`(12)、`QaWebService`(5)/`QaLogService`(4)、`HistoryCompactionService`、`ProjectTurnChangesService`(2)。
- [x] 落地：新增 4 个 VO 包共 23 个 VO——`vo.trace`(13：列表行与分页/对话详情与消息与反馈/工作流详情/采样池行与分页/标注结果/忽略结果/池概览/采样结果/运营概览)、`vo.audit`(2：分页/链校验)、`vo.memory`(3：概览/日账行/文件)、`vo.qa`(5：看板总览/待办行与队列/告警条目与告警)。
- [x] 落点：`TraceService`（list/chatDetail/workflowDetail/pool/label/dismiss/sampleDaily/stats）、`DashboardService`（summary/actions/alerts/traceOverview，含周报与告警推送改吃 VO）、`AuditService.query`、`AuditWebService`、`MemoryService`（overview/content/save/compact/clear/deleteDaily）、`QaLogService.listBadCases`；4 个 Controller 全部补齐泛型。
- [x] 形状要点（快照抓出后修正）：trace 分页与采样池分页的键是 **`rows`** 而非 `items`（`TracePageVo`/`TracePoolPageVo`）；`TraceRowVo` 的对话型/工作流型专属字段按非空下发；`TracePoolRowVo` 的 `question/answerSummary/elapsedMs` 在关联问答已删时不出现。
- [x] 保留动态结构：审计分页 `items`（列由 SQL 决定）、看板总览的 `feedback/topQuestions/noHitQuestions/trend/health/prev`、运营概览的 `trend`、`TraceChatDetailVo.log`/`TraceWorkflowDetailVo.run`/`sample`（实体全字段）。
- [x] 注：`ChatHistorySummaryController`/`ChatTurnChangesController` 已在 R10 完成（历史摘要与逐轮 diff），本项不重复。
- [x] 验收：`mvn -o verify` 666 测试全过 / Checkstyle 0；隔离栈 31 份快照（trace 12 + 审计 3 + 记忆 9 + 问答看板 6 + 反馈 1 端点）改造前后**逐字段 0 差异**；真实数据回归：trace 列表/池/概览/采样、审计查询与链校验、记忆保存/读取/裁剪/清空、看板总览/待办/告警/差评全链通过。

### R16 [P2] MCP 域
- [x] 范围：`McpController` 17 端点（全裸 ResultJson）；`McpWebService`(14)、`McpServerAdminService`(3)、`McpClientService`(10)、`McpResourceBrowser`(2)、`McpCallLogWebService`(3)、`McpToolLabelService`、`McpProbeService`。
- [x] 落地：新增 `vo.mcp` 16 个 VO——服务行与状态/工具行（列表三键）/探测工具行（两键）/写操作回包/工具中文名结果/探测结果/导入结果与成功项与跳过项/工具 schema/试调用结果/个人统计与服务与工具聚合/审计分页与汇总。
- [x] 落点：`McpServerViews.row/toolRows`、`McpClientService.serverStatuses/toolSchema/invokeTool/probe`、`McpCodecs.invokeFail`、`McpProbeService.probe`、`McpServerAdminService.batchEnabled/batchDelete/importServers`、`McpWebService` 14 端点、`McpCallLogWebService` 3 端点；`McpController` 17 端点全部补齐泛型。
- [x] 形状要点（快照抓出后修正）：探测结果的工具行只有 `name/description` 两键（与列表行的 `name/label/description` 三键不同）→ 单独 `McpProbeToolVo`；`McpServerSavedVo` 的 `name/enabled` 按路径互斥（按非空下发）。
- [x] 保留合法 Map：`McpToolSchemaVo.inputSchema`（任意 JSON Schema 原样透出）、`McpAuditSummaryVo.byTool`（分组列由 SQL 决定）。
- [x] 验收：`mvn -o verify` 666 测试全过 / Checkstyle 0；隔离栈 24 份快照（状态 4 + 增改删启停 6 + 探测 3 + 导入 2 + 工具 schema/调用 2 + 统计 1 + 审计 2 端点）改造前后**逐字段 0 差异**；真实数据回归：状态/新增/编辑/启停/工具中文名/探测（连不通走 error 分支）/导入/重载/批量/删除/统计/审计全链通过。

### R17 [P2] 项目 / 项目文件 / 沙盒域
- [x] 范围：`ProjectController` 18 RJ（1 下载例外）、`ProjectFileViewController` 1（文件流例外）、`SandboxController` 5 RJ + 2 二进制例外；`ProjectCommandService`(12)、`ProjectQueryService`(6)、`ProjectViewAssembler`、`ProjectFileService`(3)、`ProjectTurnChangesService`、sandbox 服务（`SandboxQueryService`/`SandboxRunService`/`SandboxDeliverService`/`SandboxTransferService`/`SandboxProcService`(3)）。
- [x] 落地：新增 2 个 VO 包共 13 个 VO——`vo.project`(7：工作区行/根目录/事项/工作区记忆/目录清单/文件文本预览/会话文件清单)、`vo.sandbox`(6：状态/目录清单与条目/运行结果/取回结果)。
- [x] 落点：`ProjectViewAssembler.toDto/toItemDto`、`ProjectQueryService`（list/detail/workspaceMemory/files/fileContent/items）、`ProjectCommandService`（12 个写端点）、`ProjectFileService`（listWithMeta/readText/listSessionFiles/localSessionFiles/listServerSessionFiles）、`SandboxQueryService`（state/tree/files）、`SandboxRunService.run`、`SandboxDeliverService.deliverFile`；`ProjectController` 18 端点、`SandboxController` 5 个 ResultJson 端点全部补齐泛型。
- [x] 形状要点（快照抓出后修正）：`ProjectSessionFilesVo` 的 `local`/`localOffline` 按路径互斥（按非空下发）；`SandboxTreeVo` 不可用时只回 `available=false`（`path/entries` 不出现）；沙盒端点需在隔离库把 `tool.sandbox.enabled` 打开才能验到成功形状（否则全是「沙盒未开启」错误分支）。
- [x] 保留动态结构：工作区目录清单与会话文件清单的**条目行**（`viewUrl/preview/ext/isRoot/absPath` 按文件类型与层级增减）、`SandboxProcService`（R10 已 VO 化）。
- [x] 拆方法：`SandboxDeliverService.deliverVo`（产物 Map → 交付视图，压 NPath 复杂度）。
- [x] 验收：`mvn -o verify` 666 测试全过 / Checkstyle 0；隔离栈双份干净库共 23 份快照（项目 20 + 沙盒 5 端点，沙盒开关打开）改造前后**逐字段 0 差异**；真实数据回归：项目列表/详情/改名/归档/事项增改删/记忆读取与拒绝分支、沙盒状态与目录树（未就绪分支）、运行参数校验全链通过。

### R18 [P3 可选，待拍板] 协议层 Map→VO（不套 ResultJson，保留协议 JSON 形状）
- [x] 默认策略：**SCIM / OpenAI / OpenRun / OpenApiMe / OpenApiSpec / Executor / OpenAI Embeddings 保持 raw 协议 JSON，不进 ResultJson**；仅登记为白名单例外——已落进 `ControllerReturnTypeTest.PROTOCOL_CONTROLLERS`（R19 守卫）。
- [x] 可选内部 VO（JSON 形状保持一致，VO 位于 `vo.protocol`，已登记 Checkstyle 扇出豁免）：
  - `ScimController` 15 端点 + `ScimService`/`ScimGroupSupport` → `ScimUserVo` / `ScimGroupVo` / `ScimListVo` / `ScimSchema*Vo` / `ScimErrorVo` 等（`92287af2`）
  - `ExecutorController` 11 Map + `ExecutorSelfService`/`ExecutorPairingFacade`/`ExecutorResponses` → `ExecutorEnvelopeVo` 与配对/目录/SSH 别名 VO（`08f68ca1`）；`ExecutorFiles` 内部 FS 动态载荷保留 Map
  - `OpenRunController` / `OpenRunWebService` / `OpenRunService` / `RunControlService` → `OpenRunView`（Detail/Terminal）/ `OpenRunApprovalVo` / `OpenRunArtifactsVo` / `OpenRunSteerVo` / `OpenRunStopVo`（`508189b4`）
  - `OpenApiMeController.me` + `OpenApiMeWebService` → `OpenApiMeVo`（`508189b4`）；`OpenApiSpecController.spec` + `OpenApiRegistry` → `OpenApiSpecVo` + operation/param/request/response VO，components 动态 schema 保留 Map（`289456aa`）
  - `OpenAiCompatProtocol`(12) 等 OpenAI 兼容构造器按建议保留 Map/JsonNode（动态 schema/工具字段多）（未改）
- [x] 协议 JSON 形状锁定：新增 `OpenProtocolVoShapeTest`（OpenRun/OpenApiMe/执行器/SCIM 键顺序与空值策略）+ `OpenApiRegistryTest` 改按 VO 断言；本地实机启动后 `/api/ai/v1/openapi.json` 返回 `openapi=3.1.0`、20 条路径、首层键 `openapi/info/servers/security/paths/components`。
- [x] 结论：R18 内部 VO 已完成，协议端点仍不套 `ResultJson`、保持原生 JSON 形状；`ControllerReturnTypeTest.PROTOCOL_CONTROLLERS` 白名单不变。

### R19 [横切] 泛型与守卫收口
- [x] Controller 500 个裸 `ResultJson` 在对应域改造时同步补泛型（不留到最后一轮；每项只补该项 Controller）。**收口：全仓裸 `ResultJson` 已清零（50 → 0）**——R01~R17 各域补完后，本轮把剩余 9 个 Controller 的 50 处一并补齐（Config/Menu/ApiEndpoint/KbApi/Knowledge/RetrievalDebug/SessionProc/Share/ChatTurnChanges）。
- [x] 清除 11 处 Controller inline `Map.of`（随 R03/R12/R13 一并做）。
- [x] 替换 6 个实体/内部类直出端点（`Announcement`→R02、`EvalSet/EvalResult`→R06、`AgentTeamService.Member`→R10）。
- [x] 新增 ArchUnit/单测守卫：`src/test/java/com/wenqu/ai/architecture/ControllerReturnTypeTest.java` 三条断言——
  - **端点返回类型白名单**：只能是 `ResultJson` / `SseEmitter` / `ResponseEntity` / `void` / `Object`；协议端点（SCIM / OpenAI 兼容 / 开放运行 API / 执行器）整类豁免（`PROTOCOL_CONTROLLERS`）；
  - **禁止裸泛型**：`ResultJson` 必须带具体泛型（ArchUnit 判 `JavaParameterizedType`）；
  - **Map 响应棘轮**：仍以 Map 承载 payload 的 41 个端点登记在 `FROZEN_MAP_RESPONSES`，只减不增，修好不删条目会报「僵尸条目」。
  - 三条断言都做了负向验证：临时注入裸 `ResultJson` / 删掉冻结条目，测试均按预期失败。
- [x] 现有 `ResultJson` 裸泛型数量按域下降（可选棘轮）——已由上面的「禁止裸泛型」硬断言覆盖（数量恒为 0），不再单列。
- [x] 未知项记录：76 处 `ResultJson.ok("已保存"/"已删除"...)` 把提示文案放 `data`（非 `msg`）——改它等于改前端契约，**本轮不改**，如需统一另立项。本轮统一按 `ResultJson<String>` 标注（形状不变）。
- [x] 未纳入项：请求体 Map/JSONObject、错误包络混用（`ResultJson.error` vs `BizException`）、Controller 逻辑下沉——继续走 `Controller治理清单.md`。
- [x] 验收：`mvn -o verify` **669 测试全过**（新增 3 条守卫）/ Checkstyle 0；隔离栈 25 份快照覆盖补泛型的 9 个 Controller，改造前后**逐字段 0 差异**（补泛型只动编译期类型，不动响应体）。

---

## 五、建议执行顺序与验证节奏

1. **先做规范 + 守卫（R19 前半）**：定 VO 包名/record 风格/`@JsonInclude` 规则 + response shape 快照脚本 + 白名单；避免后面边改边漂移。
2. **P0 批次**：R01 租户 → R02 运维 → R03 工作流 → R04 智能体 → R05 供应商/模型（Map 最密集、用户可见面大）。
3. **P1 批次**：R06 → R07 → R08 → R09 → R10 → R11 → R12（核心业务域）。
4. **P2 批次**：R13 → R14 → R15 → R16 → R17（边缘/小面）。
5. **最后**：R19 守门棘轮收口；R18 协议层按用户拍板决定是否做。

每项固定验收：
- 静态：`mvn verify`（至少相关单测 + Checkstyle + ArchUnit）通过；
- 契约：8091 隔离栈记录本项受影响端点**改造前/后 JSON 字段路径与类型快照 diff 为空**（允许的动态键结构单列说明）；
- 实机：按该项「验收」清单走接口/页面（遵循既有隔离库验证约定，不碰 8090）；
- 留痕：勾选本清单 + 写 commit hash + 回写 roadmap 账本。

---

## 六、遗留发现（扫描时顺带可见，未改）

- `WorkflowController.runStream` 返回类型写全限定名 `org.springframework.web.servlet.mvc.method.annotation.SseEmitter`（同文件其他位置可 import，属小清理）。
- `EvaluationController`、`AgentEvalController` 仍有 `@RequestBody JSONObject` / `Map`（属 Controller治理清单 DTO 化未完成项，不在本清单扩面）。
- `ScimController` / `ExecutorController` / `OpenRunController` 大量 map 拼装属协议层固有形态，建议只登记例外，不强行套业务 VO，避免破坏外部协议。
