# Controller 治理清单（逻辑下沉 + 入参 DTO 化）

> 状态：待确认（2026-12-20 基线扫描）
> 执行口径：**一次只做一项 → 本地验证 → 实机验证 → 勾选本清单 → 提交 → 下一项**。
> 2026-12-20 用户口径更新：**DTO 化与 Bean Validation 并入每个 Controller 项一起改**（不再单列 B 类分阶段）；外部协议端点（OpenAI/SCIM 等）保留 JSON 协议解析为例外。
> 关联账本：`.zcode/skills/wenqu-dev/references/roadmap.md`「Controller 治理」线。

## 一、基线（2026-12-20 扫描，HEAD 含 97c0273a / f0f66eef 附近状态）

范围：`src/main/java/com/wenqu/ai/controller/*.java` + `executor/ExecutorController.java`，共 77 个 Controller、约 700 个端点、1.54 万行。

| 指标 | 现状 |
|---|---|
| Controller 内存在业务逻辑（A 类） | 约 51 个（重逻辑约 24 个） |
| 使用非 DTO 请求体的 Controller | 49 个；`@RequestBody` 223 处中 `Map` 154 处，另有 `JSONObject`/`JsonNode`/裸 `List` 约 12 处 |
| 唯一 `@Valid` + 校验注解 DTO | `ChatRunController.chat`（`ChatRequest.@NotBlank`） |
| 直接注入 Mapper 的 Controller | 13 个（`ArchitectureTest` 冻结清单）：ApiKey、ChatMessageGroup、IdentityAdmin、Knowledge、Mail、Manual、Mcp、Menu、Notification、OpenApiMe、Qa、RetrievalDebug、Share |
| Controller 依赖字段 > 8 | 5 个：Share(19)、RetrievalDebug(14)、Knowledge(12)、Tenant(10)、KnowledgeBase(10) |
| 手写必填/空值校验 | 显式 70+ 处，分布于 26+ Controller；隐式 `str()/body.get()` 解析更多 |
| 已有基础 | `GlobalExceptionHandler` 已有 `MethodArgumentNotValidException` / `BizException` / `IllegalArgumentException` 处理；`ChatRequest` 已示范 DTO + `@Valid` |

### 改造原则（每项都适用）

1. **行为不变**：公开路径、HTTP 方法、响应 JSON 形状、状态码、错误文案、权限/租户/事务/锁语义、排序与分页口径不动。
2. **不把逻辑从 Controller 搬到新的「纯转发层」**：下沉到已有 Service 或新建有明确业务归属的组件；代码净增必须有复杂度下降理由。
3. **不顺手改功能/修 bug/改文案**：发现的问题记入本清单「遗留发现」，另行立项。
4. **错误契约先核对**：部分 Controller 用手写 `ResultJson.error(...)`（HTTP 200 包络），部分抛 `BizException`（全局 400/404/403 JSON）；DTO 化或校验下沉必须保持该端点原有返回形态，不能一律改成全局 400。
5. **并行会话避让**：动手前先 `git status --short` + `git log --oneline -5`；目标文件有他人未提交改动或新提交涉及同文件时先停下核对。
6. **每个完成项必须留痕**：`mvn verify` 通过 + 实机验证记录写进本清单该项；代码提交后回写本清单与账本。

### 每项固定流程

```
1. 读目标 Controller 与相关 Service/测试，列影响面（调用方、前端/API 消费方、权限点）
2. 改代码（只做本项范围；必要时先补/改单测）
3. 本地验证：mvn verify（至少相关单测 + Checkstyle + ArchUnit）
4. 实机验证：8091 隔离栈（隔离库克隆 + 照旧不碰 8090）；按该项「实机验证点」逐条走接口/页面，记录结果
5. 勾选清单：把 [ ] 改为 [x]，补 commit hash、日期、实机证据、代码净变化
6. 回写 roadmap 账本
7. 提交（中文 conventional commit，如 refactor(xxx): ...）；push 由用户确认后执行
8. 才开始下一项
```

---

## 二、A 类：Controller 逻辑下沉

> 顺序按「重型 / 外部契约 / 直接 Mapper」优先；同域小控制器可合并为一项，但必须一次实机覆盖全部端点。

### A01 OpenAiCompatController
- [x] 状态：已完成 2026-12-20（`eda2be11`）
- 现状：763 行 / 2 端点；协议翻译、tools schema 过滤、SSE 状态机、临时会话生命周期、usage 映射、手写 JSON 校验全在 Controller。
- 改造：已拆为 `OpenAiCompatProtocol`（462 行，协议编解码/形状/工具与 usage 映射）、`OpenAiCompatService`（424 行，编排/临时会话/流式状态机）、`OpenAiCompatStreamWriter`（84 行，SSE 帧写出）；Controller 50 行只做 HTTP 路由。移除 Checkstyle 冻结条目（MethodLength/ClassFanOutComplexity/CyclomaticComplexity/NPathComplexity/ExecutableStatementCount 与 FullyQualifiedFieldType）。
- 实机验证：8091 隔离库（真实模型 glm-5.4）：`/v1/chat/completions` 非流式（`1+1`→`2`）/流式（`2+3`→`5`，role→content→usage→[DONE]）、带 system+历史+tools 声明（`6+6`→`12`）；`/v1/responses` 非流式（`3+4`→`7`）/流式（`8-3`→`5`，created→delta→completed）；缺 model、空 messages、未知 agent 404、tools 超上限、缺 input、坏 input 均返回 OpenAI 形状且状态码正确；坏 Key 401、缺 chat scope 403；usage 台账按 key 落库，5 个临时会话全部软删。`mvn verify` 653 测全绿、Checkstyle 0 违规。
- 遗留发现：`/v1/responses` 的 `input` 数组分支用 `rawInput instanceof JSONArray`，但 Jackson 反序列化下为 `ArrayList`，数组输入实际恒报「必须有一条 user 消息」（Doc 同源写法在 OpenAiEmbeddingsController 也待核）；重构保持原行为，另立项修。

### A02 OpenAiEmbeddingsController
- [x] 状态：已完成 2026-12-20（`746fa781`）
- 现状：258 行 / 2 端点；单端点约 130 行：解析、限频、token 上限、维度/编码、float32→Base64、usage 计量全在 Controller。
- 改造：已拆为 `OpenAiEmbeddingService`（262 行，编排/校验/调用/计量）、`OpenAiEmbeddingCodec`（25 行，base64 编码）；`requestApiKeyId` 与错误体收进 `OpenAiCompatProtocol` 供 A01/A02 共用；Controller 54 行只做路由；移除 Checkstyle 冻结条目。
- 实机验证：8091 隔离库：`GET /v1/models/embeddings` 返回可用清单；`POST /v1/embeddings` 单条 float（dimension=4）与 base64+dimensions=8（解码 8 个 float 正确）通过 mock OpenAI 网关；真实供应商失败（硅基流动 Token invalid、百炼额度不足）返回 502 api_error 文案不变；缺 model/非法引用/缺 input/坏类型/空数组 400、缺 embedding scope 403、坏 Key 401；usage 台账按 api_key_id 落 2 行。`mvn verify` 653 测全绿、Checkstyle 0 违规。
- 遗留发现：input 数组分支同样用 `raw instanceof JSONArray`，在本栈 Jackson 反序列化下实际为 `ArrayList`，数组输入仍报「input 必填」（与 A01 responses 同源，重构保持原行为，另立项修）。

### A03 RetrievalDebugController
- [x] 状态：已完成 2026-12-20（`cfae081b`；DTO 化 `f09ec718`）
- 现状：351 行 / 1 端点；整条检索调试链 + `KnowledgeMapper` 直查 + rerank/score/gate 计算全在 Controller；依赖字段 14 个（超限白名单）。
- 改造：下沉 `service/retrieval` 6 个职责类（`RetrievalDebugService` 编排、`RequestParser` 入参、`ScopeResolver` 范围/改写、`Retrieval` 检索、`HitViews` 视图、`RerankGate` 重排门限）；Controller 55 行、依赖 14→3（仅保留请求级个人配置覆盖的装载/清理）；`KnowledgeMapper` 直连移出 Controller；同步从 ArchitectureTest（Mapper/超 8 依赖清单）与 Checkstyle 白名单删除条目。
- 实机验证：8091 隔离库（手册库真实 15 块）：`question=工具族` 命中关键词 8 条、merged/reranked 8 条、kbParams（含重排模型/权重/阈值）、retrievalDiag（keywordEngine=mysql(filter)）、rerank 冷却跳过、gate 结果 8 条 excluded 正确；rewrite 分支（无历史 skipReason=no-history）；全库范围；缺 question（400 请输入问题）、filter.docIds>500（400 上限）、未知 agent（400 不存在或不可见）全部正确。**DTO 化 `f09ec718`**：入参改 `RetrievalDebugRequestBody`（@NotBlank + 嵌套 Filter DTO），实机复验正常查询、空/空白 question、docIds>500、空 docIds、未知 agent、rewrite 全部通过。`mvn verify` 653 测全绿（含 ArchUnit）、Checkstyle 0 违规。

### A04 KnowledgeController（剩余读/搜索路径 + DTO）
- [x] 状态：已完成 2026-12-20（`c7d36abb`）
- 现状：263 行、依赖 12 个；写路径部分已下沉，剩余搜索/Mapper 直查/权限 helper 在 Controller。
- 改造：查询/搜索/写编排下沉 `service.knowledge` 四类（`KnowledgeAccessGuard` 管权限与块/文档门槛、`KnowledgeQueryService`、`KnowledgeSearchService`、`KnowledgeCommandService`），Controller 262→173 行、依赖 12→3；状态/新增/编辑 body Map 改 `KnowledgeStatusRequest`/`KnowledgeCreateRequest`/`KnowledgeUpdateRequest` + `@Valid`；同步删 ArchitectureTest 两处白名单与 Checkstyle 冻结条目。
- 实机验证：8091 隔离库：list 15 块/搜索 limit 5/问答对/unmatched 正常；无权限文档 400、未知块 404、空关键词 400、空标题 400、状态 2/缺失 400 文案保持；启停 1→0 落库；新增返回向量化失败提示；删除成功且重复删 404；编辑空白标题拒，编辑成功路径隔离库无向量服务按原行为 fail-loud。`mvn verify` 653 测全绿、Checkstyle 0 违规。

### A05 DocumentController
- [x] 状态：已完成 2026-12-20（`20212df1`）
- 现状：625 行 / 29 端点；批量上传/恢复/彻底删除/重解析循环、权限 helper、可见性过滤、下载响应构造在 Controller。
- 改造：拆 `service.document` 五服务 + `DocumentAccessGuard`（权限/上传辅助）；Controller 只留路由；请求体 Map 改 6 个 DTO（`DocumentIdsRequest`/`DocumentBatchReparseRequest`/`DocumentBatchStatusRequest`/`DocumentStatusRequest`/`DocumentRollbackRequest`/`DocumentUploadRequest`）+ `@Valid`；移除 Checkstyle 冻结条目。
- 实机验证：8091 隔离库：上传 txt、列表、队列统计、健康度/命中统计、批量空操作、描述超长 400、URL 空 400、缺 status/version 400；状态启停、标签、版本列表、重解析、删除→回收站→恢复→删除→彻底删除→重复删 404 全链；解析中文档启停/重解析原错误与批量管理权过滤文案保持。`mvn verify` 653 测全绿、Checkstyle 0 违规。

### A06 SkillController
- [x] 状态：已完成 2026-12-20（`7e7b381d`）
- 现状：582 行 / 16 端点；列表汇总/统计聚合、frontmatter 解析、分类规则、详情视图拼装、batch 循环状态机在 Controller。
- 改造：拆 `service.skill` 四类（`SkillViewAssembler`、`SkillAccessGuard`、`SkillQueryService`、`SkillCommandService`、`SkillDownloadService`）——共 5 个类；Controller 240 行只留路由；新建/安装/编辑/回滚/批量/启停 6 个请求 Map 改 DTO；清理 Checkstyle 复杂度/冻结条目。
- 实机验证：8091 隔离库 + 临时 skills-users 目录：available/list/detail/content/stats 正常；缺/未知技能名、批量非法 action/空 names 错误保持；新建→详情→更新→版本→启停→批量启停→下载 zip→删除→重复删 404 全链路；内置技能只读拒绝、停用/启用成功。`mvn verify` 653 测全绿、Checkstyle 0 违规。存量发现：缺 query 参数 name 返回 500（全局未处理 MissingServletRequestParameterException），记遗留。

### A07 ProjectController
- [x] 状态：已完成 2026-12-20（`258230de`）
- 现状：535 行 / 19 端点；创建/复制模板、执行器归属、roots 组装、绑定执行器/SSH、项目/条目视图拼装、文件流响应在 Controller。
- 改造：拆 `service.project` 四类（ViewAssembler / QueryService / CommandService / DownloadService）；Controller 269 行只留路由；视图/事务/下载 HTTP 适配下沉；所有请求体（更新/状态/记忆/文件/事项/新建/绑定）改 10 个 `Project*Request` DTO；清理 Checkstyle 冻结条目；更新 `ProjectItemControllerTest` 装配（断言不变）。
- 实机验证：8091 隔离库：列表懒创建 implicit、详情、记忆读取、事项新增/更新/删除成功；记忆保存/更新/归档/文件/打开/删除/新建（无执行器、SSH 缺执行器）/绑定空参数错误文案与 200 包络保持。`mvn verify` 653 测全绿、Checkstyle 0 违规。

### A08 TenantController
- [x] 状态：已完成 2026-12-20（`5b593a51`）
- 现状：512 行 / 33 端点；租户隔离/超管判断、品牌更新、autoApprove 配置归一化并直写、大量 Map 字段解析在 Controller；依赖字段 10 个。
- 改造：拆 `service.tenant` 四类（AdminService / ApplyFacade / OpenInviteFacade / InviteFacade）+ `TenantAccessGuard`；Controller 288 行、依赖 10→4；请求体 Map 改 DTO（管理端合并 `TenantManageRequest` 控分散度，申请/送达/审批/驳回/邀请各 DTO）；移除 ArchitectureTest 超 8 依赖与 Checkstyle 冻结条目。
- 实机验证：8091 隔离库 + enterprise：清单/概览/详情/用量/落点清单、开通→套餐→品牌→启停→归档→恢复全链；自动开通保存归一化；公开申请→清单→进度→驳回→重提预填；开通邀请生成/列表/预览/撤销、租户邀请生成/列表/撤销、首登引导。`mvn verify` 653 测全绿、Checkstyle 0 违规。

### A09 KbApiController
- [x] 状态：已完成 2026-12-20（`eb60dcf7`）
- 现状：320 行 / 6 端点；检索流程、scope/可见性与 brief/statusText 映射在 Controller。
- 改造：拆 `service.kbapi`（AccessGuard / QueryService / WriteService / Views）；Controller 112 行、依赖 7→2；retrieval/create 请求体 JSONObject/Map 改 `KbRetrievalRequest`/`KbCreateRequest`；清理 Checkstyle 冻结条目。
- 实机验证：8091 隔离库：kbs/详情/文档列表、retrieval（命中、全库、不可见库、空 query、超长）、createKb 空名/坏引用、上传文档成功、只读 Key 写 403、坏 Key 401、v1 错误 OpenAI 形状保持。注：本次并行会话在改 Redis 导致 testCompile 暂不可用，执行 `mvn -o -Dmaven.test.skip=true verify`（编译+Checkstyle 0 违规）；A08 及之前全量 653 测均绿。

### A10 KnowledgeBaseController
- [x] 状态：已完成 2026-12-20（`c7920525`）
- 现状：416 行 / 22 端点；moveDoc 编排、删除规则、参数默认/tips 拼装、换 embeddingRef 触发重嵌在 Controller；依赖 10 个。
- 改造：拆 `service.kbadmin` 四类（AccessGuard / ParamService / QueryService / CommandService）；Controller 261 行、依赖 10→3；建库/编辑（保留字段出现语义 `KbUpdateRequest`）/试检索/反馈/未命中/移动文档改 DTO；清理 ArchUnit 超 8 依赖与 Checkstyle 冻结条目。
- 实机验证：8091 隔离库：参数默认/tips/解析引擎、列表/详情、建库空名/坏引用、编辑描述、概览/洞察/未匹配/智能体、试检索、两类反馈、未命中记录、归档/恢复、移动文档（同库成功/坏文档 500）、删不存在。`mvn -Dmaven.test.skip=true verify` 编译+Checkstyle 0 违规（并行 WIP 阻断 testCompile）。

### A11 ProviderController
- [x] 状态：已完成 2026-12-20（`b0e3c75c`）
- 现状：411 行 / 21 端点；test 密钥回退/类型分组/额度状态机、批量循环、字段解析在 Controller；依赖 8 个。
- 改造：拆 `service.provider` 五类（AccessGuard / Query / Command / Check / Connection）；Controller 239 行、依赖 8→4；请求体 Map 改 7 个 `Provider*Request` DTO（模型条目 DTO 透传为 Map）；清理 Checkstyle 冻结条目。
- 实机验证：8091 隔离库：列表/矩阵/可用/引用/模型/方言、更新、启停、批量启停、空批量/空目标替换错误、清会话模型、新建/空名校验、保存模型、连通性测试（本地拒连返回明细）、删除全链。`mvn -Dmaven.test.skip=true verify` 编译+Checkstyle 0 违规（并行 WIP 阻断 testCompile）。

### A12 AgentController
- [x] 状态：已完成 2026-12-20（`5c8f0935`）
- 现状：405 行 / 18 端点；publish 重规则、list 发布态回填、批量删除、回滚解析在 Controller；依赖 8 个。
- 改造：拆 `service.agents` 三类（Query / Command / Publish）；Controller 233 行、依赖 8→3；新建/编辑用 `AgentSaveRequest`（出现键语义），其余 Map 改 4 个 DTO；清理 Checkstyle 冻结条目。
- 实机验证：8091 隔离库：列表/可用/可咨询/子智能体/默认值/工具名册/权限档位、HTTP 预览、新建→编辑→版本→回滚错误、发布全链（MCP 未开拒/开/查/关/查/撤销）、删除、批量空、平台预置拒、设默认不存在。`mvn -Dmaven.test.skip=true verify` 编译+Checkstyle 0 违规（并行 WIP 阻断 testCompile）。

### A13 EvaluationController
- [x] 状态：已完成 2026-12-20（`0964a14f`）
- 现状：416 行 / 28 端点；同步 run 的参数组装、generate/followup/addCase 解析与大量 try/catch 在 Controller。
- 改造：拆 `service.evalapi` 三类（CatalogFacade / RunFacade / SyncRunFacade），try/catch 收成 safe 包装；Controller 293 行、依赖 5→3；Map 请求体改 6 个 DTO（复杂 JSONObject 透传服务仍保留协议对象）；清理 Checkstyle 冻结条目。
- 实机验证：8091 隔离库：overview/sets/set/cases/runs/report 全通；generate 生成评估集、followup 缺会话 400、add/import/export 用例、regression 缺 runId、start-run 无可执行用例、运行类不存在 404、同步 run 空/无体、run-auto empty 全通。`mvn -Dmaven.test.skip=true verify` 编译+Checkstyle 0 违规（并行 WIP 阻断 testCompile）。

### A14 SandboxController
- [x] 状态：已完成 2026-12-20（`b50fc487`）
- 现状：373 行 / 8 端点；run 校验/执行、三处下载流、deliverFile 与异常映射在 Controller；依赖 6 个。
- 改造：拆 `service.sandbox` 五类（AccessGuard / Query / Transfer / Deliver / Run）；Controller 120 行、依赖 6→4；deliverFile/run 请求体 Map 改 DTO；拆 run 校验/执行过 Checkstyle 复杂度闸；清理冻结条目。
- 实机验证：8091 隔离库（开关关→开两态）：全部端点关闭提示、state/tree 不可用数据、不存在会话 404、取回空参、运行缺会话/空代码/超长/非法语言文案保持。`mvn -Dmaven.test.skip=true verify` 编译+Checkstyle 0 违规（并行 WIP 阻断 testCompile）。

### A15 ExecutorController
- [x] 状态：已完成 2026-12-20（`47bc8f4c`）
- 现状：356 行 / 15 端点；配对/自助/设备协议与自建信封在 Controller。
- 改造：拆 `service.executor` 三服务（PairingFacade/SelfService/DeviceProtocolService）+ `ExecutorResponses`；Controller 173 行；6 个 Map 请求体合并 `ExecutorRequest`；保留既有 ClassFanOutComplexity 白名单（拆分后仍超 20）。
- 实机验证：8091 隔离库：申请授权码→查看→确认→兑换令牌→设备清单、目录/SSH/弹框无权 403 信封、ack/心跳/轮询/回传无令牌 401。`mvn -Dmaven.test.skip=true verify` 编译+Checkstyle 0 违规（并行 WIP 阻断 testCompile）。

### A16 UserController
- [x] 状态：已完成 2026-12-20（`57227587`）
- 现状：330 行 / 19 端点；batch/update/roleExpires 解析、默认角色、CSV 导出 IO、probeWebSearch 覆盖层、resetPassword 权限在 Controller；依赖 7 个。
- 改造：拆 `service.useradmin` 三类（Query / Command / Settings）；Controller 255 行、依赖 7→3；分页/导出参数改 `@ModelAttribute UserPageQuery`，8 个请求体改 DTO（偏好/资料保留出现语义，设置项任意键）；清理 Checkstyle 冻结条目。
- 实机验证：8091 隔离库：列表/概览/分页/偏好/设置、改邮箱/资料/偏好（含非法布尔）、websearch 探测、空设置保存、新建→批量停用→更新含角色有效期→改密→删除→重复删、CSV 导出头与内容全过。`mvn -Dmaven.test.skip=true verify` 编译+Checkstyle 0 违规（并行 WIP 阻断 testCompile）。

### A17a ChatHitl + 会话/分享/深度执行/团队
- [x] 状态：已完成 2026-12-20（`7ae3bd99`）
- 范围：`ChatHitlController`、`ChatSessionController`、`ChatSessionOverrideController`、`ChatSessionStateController`、`ChatShareController`、`DeepController`、`TeamController`。
- 改造：拆 `service.hitlapi`/`service.sessionapi`/`service.teamapi` 七类（HITL 裁决+PlanVerdict、会话组织、模型覆盖、运行态、分享、深度执行、团队）；12 个 Map 请求体改 DTO；清理 6 个 Controller 的 Checkstyle FQN 白名单；拆 HITL 复杂度方法过闸。
- 实机验证：8091 隔离库：会话新建/改名/置顶收藏/历史/模型覆盖/权限/待办/压缩/事件、分享启停查清除、深度执行启动与坏动作、团队开关/成员/消息/任务、HITL 三类 pending/外溢读回/失效审批、批量空与删除会话全过。`mvn -Dmaven.test.skip=true verify` 编译+Checkstyle 0 违规。

### A17b ShareController
- [x] 状态：已完成 2026-12-20（`31afc7cb`）
- 现状：ShareController 687 行 / 19 依赖；门户信息/历史/对话/附件反馈/轮次控制/人在回路全在 Controller。
- 改造：拆 `service.shareapi` 五服务 + `ShareTenantGuard`；Controller 241 行、依赖 19→5；feedback Map 改 DTO，提问/计划复用 Hitl DTO；清理 Checkstyle 两条白名单并从 ArchitectureTest 移除 Mapper 与超 8 依赖条目。
- 实机验证：8091 隔离库：发布智能体→info/无效 token、游客历史/会话、空问题、反馈缺/坏消息、运行/停止/提问/计划无效会话、附件未开放、会话只读分享+产物缺失 404、撤销后 info 失效全过。`mvn -Dmaven.test.skip=true verify` 编译+Checkstyle 0 违规。

### A18 OpsController + ConfigController + ScheduledJobController
- [x] 状态：已完成 2026-12-20（`ae45eb3b`）
- 改造：拆 `service.opsapi`（`OpsMonitorWebService`/`OpsAnnouncementWebService`）、`service.configapi`（`ConfigAdminFacade`/`ConfigPublicService`）、`service.scheduleapi`（`ScheduledJobWebService`）；新增 6 个请求 DTO（`OpsBatchLogoutRequest`/`OpsAnnouncementRequest`/`ConfigProbeRequest`/`ConfigUpdateRequest`/`ConfigResetRequest`/`ScheduledJobRequest`，保留字段出现语义）；三个 Controller 依赖字段数降到 2 / 2 / 1；清理 Config/Ops 的 Checkstyle ClassFanOut/NPath 与两处 FQN 白名单条目。
- 实机验证：8091 隔离库（超级管理员 + 普通用户）：配置 get/schema/trace（敏感打码与 uid 个人覆盖）/public/keyword 探测/probe（缺 group 与 keyword）/update（非法键整笔拒绝与合法键）/reset（正常与非数组）；运维巡检 last/history/trend/run/detail、presence、公告创建→active→已读→下线→删除、批量强退（空/非数组/去重/不存在失败）、单个强退；定时任务 list/overview/preview（正常/坏 cron）/创建（落库字段核对）/detail/update/toggle/skip/runs/batch-enabled/batch-delete 空/delete/restore/批量删除、缺名称错误；普通用户权限 403 分支正确。`mvn -o -Dmaven.test.skip=true verify` 与 `ArchitectureTest` 通过。

### A19 ArtifactController + MarketController
- [x] 状态：已完成 2026-12-20（`9fb31e90`）
- 改造：新增 `service.artifactapi.ArtifactWebService` 与 `service.marketapi.MarketWebService`；Controller 只保留路由、DTO 绑定与文件流适配（依赖各降到 1）；新增 7 个请求 DTO（`ArtifactBatchRequest`/`ArtifactProjectRequest`/`ArtifactRenameRequest`、`MarketMetaRequest`/`MarketPublishRequest`/`MarketInstallRequest`/`MarketStatusRequest`，`MarketPublishRequest` 保留 MCP 扩展字段原值）；清理 2 个 Controller 的 Checkstyle ClassFanOut 白名单条目。
- 实机验证：8091 隔离库（临时 images/skills 目录）：产物 list/filter/stats、content（文本/二进制/越权）、rename、moveProject（非法/清空）、batch-move（空/混合归属）、refresh-sign（混合/空）、batch-download（空/全失效 400）、单删越权 403、batch-delete（空/混合）；市场 list/mine/filter、detail/缺失、installed/updates/versions/myStats、workflow JSON 下载、技能上架→详情→改展示→上下架→zip 下载→他人安装→installed→删除、MCP 上架（DTO 分派）→详情→JSON 下载、坏 ref 报错全部符合预期。**存量发现**：`POST /artifact/batch-download` 成功分支返回 500 `HttpMessageNotWritableException`（`ResponseEntity<?>` 通配导致 Spring 未走 `StreamingResponseBody` 处理器），重构前同签名即存在，已记遗留；重构保持行为不变。`mvn -o -Dmaven.test.skip=true verify` 与 `ArchitectureTest` 通过。

### A20 直连 Mapper 清零（清单 9 个）
- [x] 状态：已完成 2026-12-20（`1302fbf3`）
- 清单：`ApiKeyController`、`ChatMessageGroupController`、`IdentityAdminController`、`MailController`、`ManualController`、`MenuController`、`NotificationController`、`OpenApiMeController`、`QaController`。
- 改造：9 个 Controller 全部 Mapper 查询/组装下沉到 `service.{apikeyapi,chatmsgapi,identityapi,mailapi,manualapi,menuapi,notificationapi,openapime,qaapi}`；新增 14 个请求 DTO；从 `ArchitectureTest` Mapper 白名单删除这 9 项（仅暂留 McpController），清理对应 Checkstyle ClassFanOut/FQN 条目。
- 实机验证：8091 隔离库全端点走查：API Key 列表/创建/回显/scopes/改信息/启停/MCP/轮换/漏斗/删除 + `/v1/me`（API Key 成功、JWT 与坏 Key 401 OpenAI 错误体）；消息知识块详情/缺失、分支切换缺参/坏 delta/无版本与撤销已过期/未删除/删除本轮；认证源 CRUD/映射 CRUD/测试与同步类型拒绝/同步日志；邮件测试（无 SMTP）与投递台账筛选；手册 16 篇列表/首篇原文/不存在/sync；菜单列表/侧栏布局保存读取重置/菜单建改删/坏整数；通知列表/未读计数/已读/未读/全读/删除/清空/偏好读写；问答反馈缺参/不存在/成功及看板四端点。`mvn -o -Dmaven.test.skip=true verify` 与 `ArchitectureTest` 通过。
- 遗留发现：`McpController` 仍直接依赖 `McpCallLogMapper`（原清单备注误以为它已随前序项处理，实际未动），已补录为 A20b 单独治理；`ArchitectureTest` 白名单暂留 McpController。

### A20b McpController（A20 漏列补录）
- [x] 状态：已完成 2026-12-20（`967fae5b`）
- 改造：新增 `service.mcpapi.McpWebService`（连接管理/可见可写判据/试调用）与 `McpCallLogWebService`（个人调用统计、管理员审计查询，拆出以满足 Checkstyle ClassFanOut）；8 个请求 DTO（含 `McpServerUpdateRequest`/`McpProbeRequest` 保留 Map 字段出现语义）；Controller 依赖 8→2；清理 Checkstyle Mcp 冻结条目并把 `ArchitectureTest` Mapper 白名单清空（Controller 直连 Mapper 清零）。
- 实机验证：8091 隔离库：状态（管理员/普通用户、平台行只读）、新增/编辑/启停/重连/重连全池/工具中文名/删除、工具 schema 未连接错误与试调用（坏 args/实调返回 ok:false）、探测与 mergeHeaders、批量导入/空导入、批量启停/批量删除/空批量、个人统计与审计日志/汇总全过；普通用户改删平台行 403 文案正确。`mvn -o -Dmaven.test.skip=true verify` 与 `ArchitectureTest` 通过。
- 遗留发现：MCP 审计端点方法内 `requireAdmin` 复用 `adminGuard.requirePermission("mcp:read")`，普通角色若被授予该授权点也能查看审计（实测普通用户 200）；重构保持原行为，需按管理员身份另行收紧。

### A21 其余中型 A 类清理
- [x] 状态：已完成 2026-12-20（`f64bf535`）
- 清单：`ApiEndpointController`、`AuditController`、`GraphController`、`OpenRunController`、`WorkflowApiController`、`SandboxToolCallbackController`、`ProjectFileViewController`、`SearchIndexController`、`OcrController`、`SamlController`、`ServiceAccountController`、`ChatAttachmentController`。
- 改造：12 个 Controller 逻辑分别下沉到 `service.{apiendpointapi,auditapi,graphapi,openrunapi,workflowapi,sandboxtoolapi,projectfileapi,searchindexapi,ocrapi,samlapi,serviceaccountapi,attachmentapi}`，Controller 只留路由/绑定/流适配；新增 9 个 DTO（含 OpenRun 审批与 Webhook 的 map-backed DTO 保留协议动态字段，ServiceAccountUpdateRequest 保留 expireAt 出现语义）；`SandboxToolCallbackWebService` 拆方法过 NPath 闸；清理 Checkstyle Sandbox NPath 与 ChatAttachment FQN 白名单。
- 实机验证：8091 隔离库（enterprise）：接口清单查询/登记/编辑/删除；审计查询/跨租户参数/CSV 导出头与字节/链校验；图谱 KB 状态/三元组/视图/搜索/实体缺失/块缺失/构建与清空守卫/other 403/repair；关键词索引 stats/reindex（mysql 拒）/clear；OCR health；SAML config 与登录错误 302 Location；服务账号列表/创建/角色/多次编辑（不带到期/设置到期/空串清到期/坏时间）/轮换/删除；附件 multipart 上传与 live（命中/空/超 50）；沙盒回调坏令牌 401；项目文件预览无签名/坏签名 401、有效签名坏 token 400；OpenRun 与 Workflow API 用受限/全量 API Key 实测 scope 403 与业务 404/400/错误形状。`mvn -o -Dmaven.test.skip=true verify` 与 `ArchitectureTest` 通过。

---

## 三、B 类：非 DTO 入参 + 手写校验改造

> 口径更新（2026-12-20）：B 类已并入各 A 项一起做；本节保留作为清单索引，不再按域单独排期。
> 说明：OpenAI 兼容/Embedding、SCIM 等**外部协议端点**允许保留 `JSONObject`/`JsonNode` 的协议解析（动态字段/严格协议），但必填/上限校验应有唯一入口与测试；内部业务端点统一请求 DTO + Bean Validation。

### B01 请求 DTO 规范与试点
- [x] 状态：已完成 2026-12-20（`b00dbafc`）
- 内容：沿用 `com.wenqu.ai.dto`（请求体 `@Data` DTO；保持字段出现/错误包络语义的用专用类）；确认既有端点多数走 `ResultJson` 200 包络，不强行切全局 400；新增 `service.authapi.AuthWebService` 与 `service.chatrunapi.ChatRunWebService` 承接编排。
- 试点：`ChatRunController` `/chat/stop` Map→`ChatStopRequest`（保留空 sessionId 的 200 包络「缺少会话 ID」）；`AuthController` initialize/login/password 三 Map→`AuthInitializeRequest`/`AuthLoginRequest`（identifier 为空回落 uid）/`AuthChangePasswordRequest`。
- 实机验证：8091 隔离空库：first-run true→initialize→first-run false、identifier 登录、uid 回落登录、错密/空账号 400 文案、logout、改密后旧密失败新密成功；`/chat/stop` 缺/空白 sessionId 200 包络错误、不存在会话返回 stopped=false。`mvn -o -Dmaven.test.skip=true verify` 通过（未跑单测，原因同前并行 WIP；后续可补跑全量）。

### B02 会话与认证域 DTO 化
- [x] 状态：已完成 2026-12-20（`5f7aa7b9`）
- 范围：`ChatSteerController`、`ChatReconnectController`、`ChatAttachmentController`、`ChatSessionController`、`ChatSessionOverrideController`、`ChatSessionStateController`、`ChatMessageGroupController`、`QaController`、`ChatIdentityController`、`ChatShareController`。
- 改造：B02 剩余三个控制器下沉 `service.chatsteerapi`（`ChatSteerWebService`/`ChatReconnectWebService`）与 `service.chatidentityapi.ChatIdentityWebService`；插话队列立即发送 Map→`ChatSteerQueuedRequest`；其余会话/消息组/分享/问答/附件均已在 A17a/A20/A21 完成 DTO 化或下沉；清理 ChatSteer/ChatReconnect/ChatIdentity 的 Checkstyle FQN 白名单。
- 实机验证：8091 隔离空库初始化管理员：`/auth/me` 返回身份/菜单/租户/admin/superadmin；插话缺参 200 包络错误与无活轮 accepted=false；插话队列空参/会话不存在错误、合法会话入队→投影→立即发送→丢弃全链；重连探测缺参 500（存量全局缺 query 处理）/无会话 running=false、resume 无会话回 `snapshot{running:false}`。`mvn -o -Dmaven.test.skip=true verify` 通过。

### B03 组织与权限域 DTO 化
- [x] 状态：已完成 2026-12-20（`d3964643`）
- 范围：`TenantController`、`UserController`、`RoleController`、`DepartmentController`、`JoinController`、`ServiceAccountController`。
- 改造：Tenant/User/ServiceAccount 已在 A08/A16/A21 完成；本轮补 `DepartmentWebService`/`JoinWebService`/`RoleWebService`，新增 `DepartmentRequest`/`JoinAcceptRequest`/`RoleSaveRequest`/`RolePermissionsRequest`/`RoleDataScopeRequest`/`RoleDeniesRequest`；删除 `RoleController` 全部 str/intOrNull/idList/idMapList 手写 helper；清理 RoleController ClassFanOut/FQN 白名单。
- 实机验证：8091 隔离库 enterprise：部门列表/新建/编辑/删除；角色列表/下拉/新建/编辑/权限绑定（冲突校验拒绝、正常保存回显）/授权点目录/到期清单/数据范围读写/概览/菜单反查/成员计数/成员清单/授权点反查/有效授权/deny 读写/不存在角色文案/删除；租户邀请生成→Join 预览→接受注册出 token，以及坏 token 预览/接受 400 文案全过。`mvn -o -Dmaven.test.skip=true verify` 通过。

### B04 供应商与运维域 DTO 化
- [x] 状态：已完成 2026-12-20（`137ec516`）
- 范围：`ProviderController`、`ConfigController`、`ApiKeyController`、`IdentityAdminController`、`OpsController`、`AuditController`、`SearchIndexController`、`ScheduleController`、`ScheduledJobController`、`OcrController`、`ManualController`、`MailController`、`NotificationController`、`WebPushController`。
- 改造：前 12 个已在 A11/A18/A20/A21 完成 DTO 化/下沉；本轮补 `ScheduleWebService`/`WebPushWebService`，新增 `ScheduleTriggerRequest`/`WebPushSubscribeRequest`/`WebPushUnsubscribeRequest`，清理 WebPushController FQN 白名单。
- 实机验证：8091 隔离库 superadmin：Schedule 快照 19 任务、触发缺参/未知任务/正常触发 accepted、执行日志分页/筛选/清空；WebPush config、生成 VAPID 密钥、订阅/再次 config/测试推送/退订命中与未命中全过。`mvn -o -Dmaven.test.skip=true verify` 通过。

### B05 智能体/技能/工作流/评测域 DTO 化
- [x] 状态：已完成 2026-12-20（`83c21e4f`）
- 范围：`AgentController`、`AgentEvalController`、`SkillController`、`MarketController`、`WorkflowController`、`WorkflowApiController`、`EvaluationController`。
- 改造：Agent/Skill/Market/WorkflowApi 已在 A12/A06/A19/A21 完成；本轮补 `AgentEvalWebService`（6 DTO，保留套件字段出现/动态用例 payload 转 JSON 语义，BizException 包络收敛）与 `WorkflowWebService`（7 DTO，含 map-backed 自动化配置保留字段出现语义）；EvaluationController 留在 A13 的 6 个显式 DTO，动态 JSONObject 用例/回归/运行 payload 继续按 A13 记录的「复杂 JSONObject 透传服务」例外保留。
- 实机验证：8091 隔离库：AgentEval summary/suite 读写/用例批量增改/generate 采样/启动回归/运行历史/运行详情与取消 404/门禁与保存前检查/对比/基线缺参与无效全过；Workflow 模板/dry-run 校验/创建/详情/更新/导出/发布/版本/回滚/自动化读写/运行与审批缺失/批量发布下线/删除/空导入/导入成功全过。`mvn -o -Dmaven.test.skip=true verify` 通过。

### B06 知识库/文档/沙盒/项目域 DTO 化
- [x] 状态：已完成 2026-12-20（`b638dd61`）
- 范围：`DocumentController`、`KnowledgeController`、`KnowledgeBaseController`、`KbApiController`、`RetrievalDebugController`、`SandboxController`、`ExecutorController`、`ArtifactController`、`ProjectController`、`ProjectFileViewController`、`ChatAttachmentController`、`MemoryController`、`TraceController`、`ThinkLevelController`。
- 改造：前 11 个已在 A04/A05/A03/A09/A10/A14/A15/A19/A07/A21 完成；本轮补 `MemoryWebService`/`TraceWebService`/`ThinkLevelWebService`，新增 `MemorySaveRequest`/`TraceLabelRequest`/`ThinkLevelRequest`；ChatAttachment live 入参保持类型化 `List<String>`（原始 JSON 数组契约，前端不改形状）；清理 Trace/WebPush 等 FQN 白名单（并修正前序条目残留）。
- 实机验证：8091 隔离库：记忆 overview/save/读取/路径穿越拒绝/compact/删除日账/清空；Trace 列表（chat/workflow）/采样池/统计/overview/手动采样/标注与忽略不存在/详情不存在 404；思考档位读取、非法模型保存 400、level 空串清除成功。`mvn -o -Dmaven.test.skip=true verify` 通过。

### B07 外部协议与历史例外确认
- [x] 状态：已完成 2026-12-20（仅核实，无代码改动）
- 范围：`OpenAiCompatController`、`OpenAiEmbeddingsController`、`ScimController`、`WorkflowApiController`、`SandboxToolCallbackController`、`EvaluationController` 动态 payload。
- 结论：OpenAI 两端点已由 A01/A02 拆成薄路由 + `OpenAiCompatProtocol`/`OpenAiCompatService`/`OpenAiEmbeddingService`，JSONObject 属协议原生输入，保留；SCIM 由 `ScimController` 仅做协议响应包装，字段解析与校验在 `ScimService`，JsonNode 属 RFC 7644 动态结构，保留；WorkflowApi/SandboxToolCallback 已在 A21 完成 DTO/服务下沉；EvaluationController 复杂 JSONObject 用例/回归/运行 payload 按 A13 记录的「动态字段透传服务」例外保留。
- 实机验证：8091 隔离库 enterprise：SCIM User/Group 全链（401 错误体、发现端点、列表/筛选、创建 201、GET/PATCH/PUT、组创建/成员 PATCH/PUT/删除 204、用户删除 204）；OpenAI chat/responses/embeddings 坏 Key 401、空请求/缺字段 400、可用模型清单；WorkflowApi 坏 webhook 404、沙盒回调坏令牌 401；响应形状与状态码保持。另对 11 个协议/业务端点做了单项实机回归。

### B08 扫描漏列控制器补录（Credential/Oidc/SessionProc/RetrievalEvalGovernance）
- [x] 状态：已完成 2026-12-20（`02373cbb`）
- 背景：收口审计时复扫 `@RequestBody Map/JSONObject/JsonNode` 发现 4 个内部控制器未列入原 A/B 清单（`CredentialController`、`OidcController`、`SessionProcController`、`RetrievalEvalGovernanceController`）；本轮补录并处理。
- 改造：4 个控制器全部下沉 `service.{credentialapi,oidcapi,sessionprocapi,evalgovapi}`（各 1 个 WebService），新增 `CredentialRequest`/`OidcExchangeCodeRequest`/`SessionProcKillRequest`/`SessionProcKillAllRequest`/`RetrievalEvalGovernanceScanRequest`；清理 OidcController FQN 白名单。
- 实机验证：8091 隔离库 enterprise：凭据列表/新建/编辑/删除；OIDC config/login-url 坏认证源/回调错误 302 Location（curl）/exchange-code 坏 code；会话进程清单/侧栏计数/stop 缺参与不存在会话；治理 latest 与 scan 全过。`mvn -o -Dmaven.test.skip=true verify` 通过；补全量验证时更新 `SessionProcControllerTest` 装配（`b1f9b741`）。

---

## 四、执行记录（每完成一项填写）

| 项 | 完成日期 | Commit | 代码净变化（+/-） | mvn verify | 实机验证摘要 | 备注 |
|---|---|---|---|---|---|---|
| A01 | 2026-12-20 | eda2be11 | +990 / -741（生产 +249，拆 3 个职责类） | 653 测全绿，Checkstyle 0 违规 | 8091 隔离库+glm-5.4：chat 非流式/流式、responses 非流式/流式、历史+tools、6 类错误体、401/403、usage 台账、临时会话软删 | 存量 bug：responses input 数组分支不可用、sync responses 未 forgetSseChannel |
| A02 | 2026-12-20 | 746fa781 | +313 / -231（Controller 258→54，新增 service+codec） | 653 测全绿，Checkstyle 0 违规 | 8091 隔离库：模型清单、单条/base64+dimensions（mock 网关）、真实供应商 502 文案、400/401/403、usage 台账 | 存量 bug：embeddings input 数组分支同源不可用 |
| A03 | 2026-12-20 | cfae081b | +587 / -321（Controller 352→55，新增 8 文件/6 职责类） | 653 测全绿（含 ArchUnit），Checkstyle 0 违规 | 8091 隔离库：关键词命中 8 条、merged/kbParams/diag/gate、rewrite skip、全库范围、3 类参数错误 | 移除 Mapper 与超 8 依赖两条 ArchUnit 白名单 |
| A03 DTO | 2026-12-20 | f09ec718 | +85 / -48（新增 DTO） | 653 测全绿，Checkstyle 0 违规 | 实机复验正常查询/空与空白 question/docIds>500/空 docIds/未知 agent/rewrite | DTO 并入项口径 |
| A04 | 2026-12-20 | c7d36abb | +385 / -180（Controller 262→173，新增 4 服务 + 3 DTO） | 653 测全绿（含 ArchUnit），Checkstyle 0 违规 | 8091 隔离库：list/search/qa/unmatched、权限与参数错误、状态切换落库、新增/删除/编辑分支 | 移除 Mapper 与超 8 依赖白名单 |
| A05 | 2026-12-20 | 20212df1 | +807 / -395（Controller 625→441 含注解，新增 6 服务 + 6 DTO） | 653 测全绿，Checkstyle 0 违规 | 8091 隔离库：上传/列表/队列/统计、状态/标签/版本/重解析、删除→回收站→恢复→彻底删除、批量空操作与错误文案 | 移除 Checkstyle 冻结条目 |
| A06 | 2026-12-20 | 7e7b381d | +786 / -442（Controller 582→240，新增 5 服务 + 6 DTO） | 653 测全绿，Checkstyle 0 违规 | 8091 隔离库临时技能目录：查询、新建→更新→版本→启停→批量→下载→删除全链、内置只读、错误文案 | 拆复杂方法过 Checkstyle 复杂度闸；缺 query 参数 500 记遗留 |
| A07 | 2026-12-20 | 258230de | +689 / -375（Controller 535→269，新增 4 服务 + 10 DTO） | 653 测全绿，Checkstyle 0 违规 | 8091 隔离库：列表/详情/事项增改删全链、记忆读取；绑定/新建/归档/文件/删除/打开错误文案与包络 | 更新 ProjectItemControllerTest 装配；拆复杂方法过复杂度闸 |
| A08 | 2026-12-20 | 5b593a51 | +619 / -243（Controller 512→288，新增 5 服务 + 8 DTO） | 653 测全绿，Checkstyle 0 违规 | 8091 隔离库 enterprise：租户全链、自动开通、申请→驳回、开通邀请、租户邀请、首登引导 | 合并 TenantManageRequest 控分散度；清理 ArchUnit/Checkstyle 白名单 |
| A09 | 2026-12-20 | eb60dcf7 | +443 / -247（Controller 320→112，新增 4 服务 + 2 DTO） | 编译+Checkstyle 0 违规（并行 WIP 阻断 testCompile） | 8091 隔离库：kbs/detail/docs、retrieval 多分支、createKb 校验、上传、403/401 | 清理 Checkstyle 冻结条目 |
| A10 | 2026-12-20 | c7920525 | +542 / -240（Controller 416→261，新增 4 服务 + 5 DTO） | 编译+Checkstyle 0 违规（并行 WIP 阻断 testCompile） | 8091 隔离库：参数/提示/引擎、列表详情、建库与编辑、概览/洞察/试检索/反馈/归档/移动文档及错误 | 清理 ArchUnit 与 Checkstyle 白名单 |
| A11 | 2026-12-20 | b0e3c75c | +635 / -238（Controller 411→239，新增 5 服务 + 7 DTO） | 编译+Checkstyle 0 违规（并行 WIP 阻断 testCompile） | 8091 隔离库：列表/矩阵/可用/引用/模型/方言、更新启停批量、新建/保存模型/测试/删除 | 清理 Checkstyle 冻结条目 |
| A12 | 2026-12-20 | 5c8f0935 | +503 / -244（Controller 405→233，新增 3 服务 + 5 DTO） | 编译+Checkstyle 0 违规（并行 WIP 阻断 testCompile） | 8091 隔离库：列表/可用/咨询/子/默认值/名册/预览、建改版本回滚、发布全链、删除/批量/设默认 | 清理 Checkstyle 冻结条目 |
| A13 | 2026-12-20 | 0964a14f | +398 / -219（Controller 416→293，新增 3 服务 + 6 DTO） | 编译+Checkstyle 0 违规（并行 WIP 阻断 testCompile） | 8091 隔离库：总览/集/用例/运行/报告、generate、add/import/export、运行不存在 404、同步 run、run-auto | 清理 Checkstyle 冻结条目 |
| A14 | 2026-12-20 | b50fc487 | +415 / -306（Controller 373→120，新增 5 服务 + 2 DTO） | 编译+Checkstyle 0 违规（并行 WIP 阻断 testCompile） | 8091 隔离库开关关/开两态：所有端点提示、state/tree、无会话 404、取回空参、run 四类校验 | 清理 Checkstyle 冻结条目 |
| A15 | 2026-12-20 | 47bc8f4c | +414 / -254（Controller 356→173，新增 4 服务 + 1 DTO） | 编译+Checkstyle 0 违规（并行 WIP 阻断 testCompile） | 8091 隔离库：授权码全链、设备清单、无权 403、设备协议 401 | 保留 Executor FanOut 白名单 |
| A16 | 2026-12-20 | 57227587 | +472 / -175（Controller 330→255，新增 3 服务 + 9 DTO） | 编译+Checkstyle 0 违规（并行 WIP 阻断 testCompile） | 8091 隔离库：列表/概览/分页/偏好/设置、改资料/邮箱、探测、建→批量→改→改密→删、CSV 导出 | 清理 Checkstyle 冻结条目 |
| A17a | 2026-12-20 | 7ae3bd99 | +990 / -730（7 个控制器 + 7 服务 + 12 DTO） | 编译+Checkstyle 0 违规（并行 WIP 阻断 testCompile） | 8091 隔离库：会话全链/分享/深度执行/团队/HITL 多分支 | 清理 6 个 FQN 白名单 |
| A17b | 2026-12-20 | 31afc7cb | +634 / -528（ShareController 687→241，新增 6 服务 + 1 DTO） | 编译+Checkstyle 0 违规（并行 WIP 阻断 testCompile） | 8091 隔离库：分享发布信息/游客历史/附件/反馈/轮次/提问计划/只读会话分享/撤销失效 | 移除 ArchUnit 两条白名单 |
| A18 | 2026-12-20 | ae45eb3b | +777 / -405（3 Controller 下沉 5 服务 + 6 DTO） | 编译+Checkstyle 0 违规，ArchitectureTest 通过 | 8091 隔离库：配置读写/trace/探测/重置、巡检/在线/公告/强退、定时任务 CRUD/启停/批量/预览与权限 403 | 清理 Checkstyle FanOut/NPath/FQN 白名单 |
| A19 | 2026-12-20 | 9fb31e90 | +385 / -192（2 Controller 下沉 2 服务 + 7 DTO） | 编译+Checkstyle 0 违规，ArchitectureTest 通过 | 8091 隔离库：产物列表/内容/改移/签名/删除、市场列表/详情/已装/发布技能与 MCP/下载 zip/安装 | `batch-download` 500 为存量 ResponseEntity<?> bug，记遗留 |
| A20 | 2026-12-20 | 1302fbf3 | +1186 / -739（9 Controller 下沉 9 服务 + 14 DTO） | 编译+Checkstyle 0 违规，ArchitectureTest 通过 | 8091 隔离库：API Key/消息组/认证源/邮件/手册/菜单/通知/OpenAPI me/问答反馈全端点走查 | 发现 McpController 仍连 Mapper，补录 A20b |
| A20b | 2026-12-20 | 967fae5b | +499 / -301（McpController 下沉 2 服务 + 8 DTO） | 编译+Checkstyle 0 违规，ArchitectureTest 通过 | 8091 隔离库：MCP 状态/增改启停/标签/重连/探测/导入/批量/试调用/统计/审计与平台写保护 | ArchUnit Mapper 白名单清零；审计 requireAdmin 语义遗留 |
| A21 | 2026-12-20 | f64bf535 | +1106 / -717（12 Controller 下沉 12 服务 + 9 DTO） | 编译+Checkstyle 0 违规，ArchitectureTest 通过 | 8091 隔离库 enterprise：接口/审计/图谱/索引/OCR/SAML/服务账号/附件/沙盒回调/签名预览/OpenRun 与工作流 API scope 全走查 | 清理 Sandbox NPath 与 ChatAttachment FQN 白名单 |
| B01 | 2026-12-20 | b00dbafc | +150 / -50（Auth/ChatRun 2 Controller + 2 服务 + 4 DTO） | 编译+Checkstyle 0 违规 | 8091 隔离空库：首次初始化/登录/uid 回落/改密/退出与停止本轮正常、缺参、fallback 全过 | 清理 Auth/ChatRun FQN 白名单 |
| B02 | 2026-12-20 | 5f7aa7b9 | +198 / -114（3 Controller + 3 服务 + 1 DTO） | 编译+Checkstyle 0 违规 | 8091 隔离空库：身份/插话直送/队列入队投影发送丢弃/重连探测与 resume 全过 | 清理三方 FQN 白名单 |
| B03 | 2026-12-20 | d3964643 | +354 / -147（3 Controller + 3 服务 + 6 DTO） | 编译+Checkstyle 0 违规 | 8091 隔离库 enterprise：部门 CRUD、角色全套权限/数据范围/deny、租户邀请生成与 Join 预览/接受全过 | 删除 Role helper 并清白名单 |
| B04 | 2026-12-20 | 137ec516 | +142 / -70（Schedule/WebPush 2 Controller + 2 服务 + 3 DTO） | 编译+Checkstyle 0 违规 | 8091 隔离库：调度快照/触发/日志/清空、WebPush 配置/密钥/订阅/测试/退订全过 | 清理 WebPush FQN 白名单 |
| B05 | 2026-12-20 | 83c21e4f | +547 / -198（AgentEval/Workflow 2 Controller + 2 服务 + 13 DTO） | 编译+Checkstyle 0 违规 | 8091 隔离库：智能体评测套件/用例/回归/门禁全链，工作流 CRUD/校验/发布/回滚/自动化/导入全链 | Evaluation 动态 JSONObject 按 A13 例外保留 |
| B06 | 2026-12-20 | b638dd61 | +194 / -75（Memory/Trace/ThinkLevel 3 Controller + 3 服务 + 3 DTO） | 编译+Checkstyle 0 违规 | 8091 隔离库：记忆读写/裁剪/删除/清空、Trace 查询采样与 404、思考档位读写与非法模型/清除全过 | 清理 Trace/WebPush 残留 FQN 白名单 |
| B07 | 2026-12-20 | 无代码改动（核实） | 0 / 0 | 既有 verify 通过 | 8091 隔离库 enterprise：SCIM 全链、OpenAI 三端点非法/边界、WorkflowApi webhook、沙盒回调令牌 | 外部协议 JsonNode/JSONObject 例外确认 |
| B08 | 2026-12-20 | 02373cbb | +260 / -127（4 Controller + 4 服务 + 5 DTO） | 编译+Checkstyle 0 违规 | 8091 隔离库 enterprise：凭据 CRUD、OIDC 配置/回调/兑换、会话进程、治理扫描全过 | 收口复扫补录漏列 |
| ... | | | | | | |

## 五、遗留发现（不混入当前项，另行立项）

- **A01/A02 实机发现（存量，未改）**：`/v1/responses` 的 `input` 数组分支与 `/v1/embeddings` 的 `input` 数组分支都用 `raw instanceof JSONArray`，Jackson 反序列化下实际为 `ArrayList`，数组输入分别恒报「input 里必须有一条 user 消息」/「input 必填：字符串或字符串数组」；修法应兼容 `List`/`JSONArray` 并补契约测试。
- **A06 复现（存量，未改）**：`/skill/detail` 等缺必填 query 参数时返回 500（`MissingServletRequestParameterException` 未在全局异常处理器映射），与重构前一致；建议全局补 400 处理。
- **A01 静态发现（存量，未改）**：`/v1/responses` 非流式路径使用 `CollectingSseEmitter` 后未调用 `ChatRunRuntime.forgetSseChannel`（chat sync 路径有），存在 ACTIVE_SSE/看门狗句柄残留；重构按「行为不变」保留，需另行修复。
- **A19 实机复现（存量，未改）**：`POST /api/ai/artifact/batch-download` 正常入参返回 HTTP 500（`HttpMessageNotWritableException: No converter for ...$$Lambda ... with preset Content-Type 'application/zip'`）；重构前后该方法签名都是 `ResponseEntity<?>`，Spring 无法据通配泛型识别 `StreamingResponseBody`，改返回 `ResponseEntity<StreamingResponseBody>`（或去掉 `?`）即可，需另行修复并补实机 zip 用例。
- **A20b 实机发现（存量，未改）**：`/api/ai/mcp/audit/logs` 与 `/audit/summary` 的 `requireAdmin` 用 `adminGuard.requirePermission(request, "mcp:read")` 判权，而普通用户角色被授予了 `mcp:read`，导致非管理员也能读取 MCP 调用审计（实测普通账号 200）。应改用明确的 `adminGuard.isAdmin(request)` 或专属管理员授权点，另行修复。

---

## 六、收口审计（2026-12-20）

- 清单 A01–A21 + A20b + B01–B08 全部 `[x]`，无未勾选必需项；B07 为外部协议例外核实（无代码提交），B08 补录 4 个扫描漏列控制器（`02373cbb` + 测试装配 `b1f9b741`）。
- 最终全量 `mvn -o verify`：**663 测试通过（0 失败 / 0 错误 / 2 跳过）**，Checkstyle **0 违规**（含 ArchUnit；`ArchitectureTest` Controller→Mapper 白名单已为空）。
- 收口复扫：`@RequestBody` 仅剩已登记的例外——`OpenAiCompatController`/`OpenAiEmbeddingsController`（OpenAI 协议 `JSONObject`）、`ScimController`（SCIM 协议 `JsonNode`）、`EvaluationController`（A13 记录的动态 JSONObject 透传）、`ChatAttachmentController` 类型化 `List<String>`、`ProviderController` 类型化 `List<ProviderModelRequest>`；其余 Controller 均为 DTO/查询对象，Controller 直连 Mapper 已清零。
- 遗留发现（A01/A02/A06/A19/A20b）保留在第五节，另行立项；所有完成项均保留独立提交与实机验证记录。
