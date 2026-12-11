import fs from 'node:fs/promises'
import path from 'node:path'
import { SpreadsheetFile, Workbook } from '@oai/artifact-tool'

const outputDir = path.dirname(new URL(import.meta.url).pathname)
const outputPath = path.join(outputDir, '问渠功能清单.xlsx')
const font = 'Helvetica Neue'
const theme = {
  primary: '#233B50',
  secondary: '#336B87',
  pale: '#EAF0F5',
  neutral: '#F2F2F2',
  border: '#C9D3DC',
  text: '#1F2D3A',
  muted: '#5B6B7A',
  ok: '#D9EAD3',
  warn: '#FFF2CC',
  danger: '#F4CCCC',
  planning: '#D9E2F3'
}

const commonColumns = [
  ['功能ID', 13],
  ['一级模块', 16],
  ['功能名称', 24],
  ['状态', 12],
  ['优先级', 10],
  ['目标用户', 18],
  ['用户价值', 42],
  ['入口', 28],
  ['核心功能点', 58],
  ['验收口径', 48],
  ['依赖', 30],
  ['版本包', 20],
  ['相关文档', 42],
  ['备注', 30]
]

const functions = [
  ['QA-001', '问答与会话', '知识库问答', '已上线', 'P0', '普通用户', '围绕知识库提问并获得带引用 Evidence 的回答', '/chat', '问题输入、流式回答、引用来源、继续追问、重新生成、停止生成', '普通问题能完成一轮问答并展示来源；异常有明确提示', 'RAG 检索、模型供应商、会话存储', '基础问答', 'router.js:/chat；web/src/views/ChatPage.vue', '核心主链路'],
  ['QA-002', '问答与会话', '会话列表与历史恢复', '已上线', 'P0', '普通用户', '能够回到历史会话继续工作', '/chat 侧栏、工作区', '会话分组、重命名、删除、历史消息恢复', '刷新或重新进入后历史消息仍可恢复', '会话接口', '基础问答', 'web/src/chat；web/src/views/ProjectPage.vue', ''],
  ['QA-003', '问答与会话', '只读分享链接', '已上线', 'P1', '分享接收者', '把一段对话安全地分享给他人查看', '/shared/:token', '生成只读分享链接、访客查看正文与来源、不能续聊', '链接可打开；访客无法继续提问', 'Share 服务', '协作分享', 'router.js:/shared/:token', ''],
  ['QA-004', '问答与会话', '智能体公开分享', '已上线', 'P1', '外部访客', '将智能体作为公开对话入口嵌入或分享', '/s/:token', '免登录对话、embed 模式、权限边界', '分享页可对话；嵌入模式可用', 'Agent、Share', '协作分享', 'router.js:/s/:token', ''],
  ['QA-005', '问答与会话', '回答反馈与差评回流', '部分上线', 'P1', '普通用户、运营', '把用户反馈变成知识库和评估集的输入', '回答区 👍/👎、反馈接口', '点赞点踩、文字反馈、反馈回流到知识库或评估集', '反馈能落库并可在后续治理中查到', 'Feedback、Eval 用例', '闭环治理', 'web/src/api/workflow.js；TraceService.java', '需确认是否完整覆盖匿名分享场景'],
  ['QA-006', '问答与会话', '追问改写评估', '部分上线', 'P2', '研发、运营', '判断多轮追问改写是否提升检索', '质量/检索评估', '从会话回放前文+追问，对比改写开关的 recall/MRR', '同一会话可回放并输出对比结论', 'Eval、QuerySplitter、模型', '检索评估 P2', 'RetrievalEvaluationService.runFollowUpEval', '已有接口'],

  ['KB-001', '知识库与文档', '知识库列表与搜索', '已上线', 'P0', '知识库运营', '快速找到并进入知识库', '/knowledge', '搜索、筛选、排序、卡片/表格切换', '可按名称/状态找到知识库', 'KnowledgeBase 服务', '知识库运营台', 'web/src/views/KnowledgeBasePage.vue；design/plans/知识库升级方案.md', ''],
  ['KB-002', '知识库与文档', '知识库健康卡片', '已上线', 'P1', '知识库运营', '在列表页判断库是否健康、是否被使用', '/knowledge 卡片', '文档数、知识块数、90天命中、解析失败、队列、智能体引用数', '卡片能看到核心健康指标并下钻', '文档、命中日志、智能体绑定', '知识库运营台', 'design/plans/知识库升级方案.md', ''],
  ['KB-003', '知识库与文档', '知识库概览抽屉', '已上线', 'P1', '知识库运营', '不离开列表页就能看库的全貌', '知识库卡片点击', '概览、文档、图谱、设置、未命中、智能体六个 Tab', '抽屉各 Tab 有数据且入口可用', 'KB 聚合、Graph、Document', '知识库运营台', 'web/src/components 相关抽屉', ''],
  ['KB-004', '知识库与文档', '试检索', '已上线', 'P1', '运营、研发', '上传或调参前先验证某个库能否召回正确资料', '知识库卡片/概览抽屉', '单库检索、分数拆解、命中判定、记录为未命中、加入评测', '输入问题能返回 topK 和向量/关键词/融合/重排分', 'HybridRetrievalService', '知识库运营台', '设计计划 KB F6', ''],
  ['KB-005', '知识库与文档', '新建知识库向导', '已上线', 'P1', '知识库运营', '按场景建库而不是面对一堆高级参数', '/knowledge 新建', '场景模板、基础信息、导入资料三步', '按模板创建后参数合理并可导入资料', '模板、导入服务', '知识库运营台', 'design/plans/知识库升级方案.md', ''],
  ['KB-006', '知识库与文档', '导入预览与冲突策略', '已上线', 'P1', '知识库运营', '导入前知道会发生什么，避免覆盖资料', '新建/导入弹窗', '文件清单预览、替换/跳过/保留两份、逐文件进度', '导入结果可核对且失败可重试', '导入服务', '知识库运营台', 'design/plans/知识库升级方案.md', ''],
  ['KB-007', '知识库与文档', '文档管理与上传队列', '已上线', 'P0', '知识库运营', '管理文档生命周期和解析状态', '/knowledge/:kbId/docs', '状态概览、批量上传、逐文件进度、行内展开、文档状态筛选', '上传、解析、失败重试流程可见', 'Document、解析队列', '知识库运营台', 'web/src/views/DocumentsPage.vue', ''],
  ['KB-008', '知识库与文档', '知识块查看', '已上线', 'P1', '运营、研发', '检查切分结果和引用片段', '文档页知识块弹窗', '按文档查看知识块、内容片段、来源定位', '能从文档定位到知识块内容', 'Document 服务', '知识库运营台', 'web/src/views/DocumentsPage.vue', ''],
  ['KB-009', '知识库与文档', '图谱工作台', '部分上线', 'P2', '知识库运营', '用图谱增强关联检索和内容理解', '知识库图谱入口', '实体/三元组查看、构建状态、重建、清空', '图谱可构建并可浏览实体关系', 'GraphRAG', '图谱增强', 'design/plans/知识库升级方案.md', '全屏工作台已做，持续增强中'],
  ['KB-010', '知识库与文档', '归档与删除影响面', '已上线', 'P1', '管理员、运营', '删除或停用知识库时知道影响范围', '知识库卡片更多菜单', '归档、恢复、删除确认、引用智能体清单', '归档后从检索和智能体绑定摘除，可恢复', 'KB、Agent 绑定', '知识库运营台', 'design/plans/知识库升级方案.md', ''],
  ['KB-011', '知识库与文档', '未命中问题回流', '部分上线', 'P1', '运营', '从真实未命中问题补充知识或评测', '概览抽屉未命中、试检索', '未命中列表、加入评测、补充资料入口', '未命中问题可进入治理闭环', 'Trace、Eval', '闭环治理', 'design/plans/知识库升级方案.md', '与检索评估 P0/P1 依赖较强'],

  ['RT-001', '检索与召回', '混合检索', '已上线', 'P0', '普通用户', '同时利用向量与关键词提升召回', '问答链路、试检索', '向量检索、关键词检索、融合排序、弃用过滤', '问答和试检索都能召回知识块', '向量库、关键词引擎', '基础问答', 'HybridRetrievalService.java', ''],
  ['RT-002', '检索与召回', '知识库范围过滤', '已上线', 'P0', '普通用户、运营', '只检索指定知识库，避免跨库污染', '问答、智能体绑定、试检索', 'scopeKbIds 参数、库级参数、可见性过滤', '指定库时检索日志只出现该库文档', 'KB、权限', '检索评估 P0', 'HybridRetrievalService.java', '评估链路尚未完全贯通'],
  ['RT-003', '检索与召回', '重排', '已上线', 'P1', '普通用户', '提升 topK 排序质量', '问答、试检索', '库绑重排模型、失败回退融合分', '有模型时重排生效，失败不影响问答', '模型供应商', '知识库运营台', 'design/plans/重排退役下放库级方案.md', ''],
  ['RT-004', '检索与召回', '低置信策略', '已上线', 'P1', '普通用户', '低置信时避免完全落空', '检索配置', 'top1 保底、off 严格门、保底分', '不同策略下检索行为可解释', 'ConfigService', '检索实验', 'RetrievalEvaluationService.java', ''],
  ['RT-005', '检索与召回', '多路召回', '已上线', 'P1', '普通用户', '复杂问题拆多路后合并证据', '问答、评估', '问题拆分、并行检索、共识加分、超时降级', '复杂问题能召回多个子问题证据', 'QuerySplitter、HybridRetrieval', '检索实验', 'design/plans/问句分解按轮判定详细方案.md', ''],
  ['RT-006', '检索与召回', '图谱扩展', '部分上线', 'P2', '运营、研发', '通过实体关系补充相关证据', '图谱增强问答', '实体识别、邻居扩展、结果注入', '有图谱时扩展结果可解释', 'GraphRAG', '图谱增强', 'design/plans/知识库升级方案.md', ''],
  ['RT-007', '检索与召回', '检索调试', '已上线', 'P1', '研发、管理员', '查看一次检索各阶段分数与降级原因', '质量/检索调试', '召回数、向量分、关键词分、重排分、耗时、失败原因', '调试面板能解释召回结果', 'HybridRetrievalService', '检索评估 P0', 'ApiEndpointScanner.java RetrievalDebug', ''],

  ['EV-001', '质量与评估', '检索评估口径闭环', '已上线', 'P0', '管理员、研发、运营', '选哪个知识库就只评哪个库，结果可复现', '质量/检索评估', 'scopeKbIds 贯通生成、运行、检索、历史、报告；运行记录保存 scope 与视角', '单库评估时检索日志只含该库；运行详情显示库和版本', 'Eval、Retrieval、KB', '检索评估 P0', 'design/plans/知识库检索评估分期建设方案.md', '已部署线上并实机验收通过；d69fa4e1 修补运行后异常、切库残留、单库空集提示；2026-12-11 10:16 全库运行验证正常'],
  ['EV-002', '质量与评估', '评估集生成', '已上线', 'P0', '运营、研发', '从历史问答快速生成一批弱监督用例', '质量/检索评估', '从 assistant sources 回放生成用例、按 KB 过滤期望块、版本递增', '能生成 vN 评估集并列出用例', '历史消息、知识块', '检索评估基础', 'RetrievalEvalCatalogService.java', '当前只生成有答案题'],
  ['EV-003', '质量与评估', '黄金集与样本标签', '建设中', 'P1', '运营、知识库负责人', '区分有答案、无答案、越界、权限、前提错误', '质量/检索评估', 'answerability、expectedAction、qrels、goldFacts、人工确认；正式 recall/MRR 只计入已确认的有答案题', '五类标签可编辑校验；每核心库≥30条黄金题，确认率≥80%', 'Eval 数据结构、Flyway V47', '检索评估 P1', 'design/plans/知识库检索评估分期建设方案.md', '代码完成并通过闸门，待部署验收；首批黄金集仍需运营标注'],
  ['EV-004', '质量与评估', '参数组对比实验', '已上线', 'P1', '研发、运营', '比较不同检索参数的效果', '质量/检索评估', '多参数组、K 值、运行进度、逐组结果、置信区间、结论', '实验能完成并给出可解释比较', 'Eval Runner', '检索评估基础', 'web/src/views/eval/EvalLabPane.vue', ''],
  ['EV-005', '质量与评估', '答案质量评测', '部分上线', 'P2', '运营、研发', '判断检索命中的资料是否被正确用于回答', '质量/检索评估', '忠实度、相关性、逐题展开、历史评测', '报告能展示分数和典型失败', '模型 Judge、Eval', '检索评估 P2', 'web/src/views/eval/EvalAnswerPane.vue', '当前独立 Tab，后续按命中/未命中分组'],
  ['EV-006', '质量与评估', '分层报告与诊断台', '规划中', 'P2', '管理员、运营、研发', '从指标下钻到具体题和具体块', '质量/检索评估', '检索/拒答/路由/权限四块报告；nDCG@10、误答率、路由准确率、权限泄漏率；诊断抽屉', '每个指标能解释分子分母并定位失败样本', 'Eval P1 标签', '检索评估 P2', 'design/plans/知识库检索评估分期建设方案.md', ''],
  ['EV-007', '质量与评估', '自动体检与下滑预警', '部分上线', 'P2', '管理员', '无需手动跑就能发现质量下降', '质量/数据看板、通知', '定时体检、下滑通知、下钻 runId', '下滑时通知包含库、版本、指标和链接', 'Scheduler、Notification', '检索评估 P3', 'ScheduleCenter.java；useNotifications.js', ''],
  ['EV-008', '质量与评估', '回归门禁', '规划中', 'P3', '研发、管理员', '配置或模型变更前用同一把尺子验证', '发布前检查', '变更预跑、阈值门禁、人工豁免、失败样本回流', '核心指标退化超过阈值时阻断或明确告警', 'Eval 黄金集', '检索评估 P3', 'design/plans/知识库检索评估分期建设方案.md', ''],
  ['EV-009', '质量与评估', '智能体评测', '已上线', 'P1', '全员/管理员', '评估智能体任务完成质量', '质量/智能体评测', '用例、运行、评分、复核', '能运行智能体评测并查看结果', 'Agent、模型', '质量平台', 'web/src/views/AgentEvalPage.vue', ''],
  ['EV-010', '质量与评估', '数据看板', '已上线', 'P1', '管理员、运营', '从全局看问答质量和趋势', '质量/数据看板', '问答量、质量趋势、体检状态、视图保存', '看板可打开并切换时间窗', 'QA、Eval、Trace', '质量平台', 'web/src/views/DashboardPage.vue', ''],

  ['AG-001', '智能体与团队', '智能体管理', '已上线', 'P0', '普通用户', '创建和管理自己的智能体', '/agents', '智能体列表、创建、编辑、权限、能力绑定', '可创建并配置智能体', 'Agent 服务', '智能体平台', 'web/src/views/AgentsHubPage.vue', ''],
  ['AG-002', '智能体与团队', '技能 Skills', '已上线', 'P1', '普通用户', '复用提示词和操作模板', '/agents?tab=skills', '技能列表、创建、触发词、绑定到智能体', '技能可被智能体调用', 'Skill 服务', '智能体平台', 'web/src/views/skills', ''],
  ['AG-003', '智能体与团队', 'MCP 外部工具', '已上线', 'P1', '普通用户', '让智能体调用外部 HTTP 工具', '/agents?tab=mcp', 'MCP 配置、授权、工具目录、调用审批', '工具可注册并在会话中调用', 'MCP、审批', '智能体平台', 'design/plans/MCP面板升级方案.md', ''],
  ['AG-004', '智能体与团队', '工作流', '已上线', 'P1', '普通用户', '编排多步骤任务', '/agents?tab=workflow', '工作流画布、节点、运行、API 暴露', '工作流可保存并运行', 'Workflow 引擎', '智能体平台', 'design/plans/工作流第4期升级计划.md', ''],
  ['AG-005', '智能体与团队', '定时任务', '已上线', 'P1', '普通用户', '让智能体按时自动执行', '/agents?tab=scheduled', '任务创建、周期、运行记录、失败处理', '任务按计划执行并可查看结果', 'Scheduler', '智能体平台', 'design/plans/定时任务升级方案.md', ''],
  ['AG-006', '智能体与团队', '子智能体团队', '部分上线', 'P2', '普通用户', '多个智能体协作完成复杂任务', '智能体团队', '成员会话、任务图、团队总览', '团队任务可分配并跟踪', 'Agent 团队', '智能体团队', 'design/plans/智能体团队-现状与未完项.md', ''],

  ['AU-001', '工作流与自动化', '定时质检', '部分上线', 'P2', '管理员', '周期性自动检查质量', '定时任务、质量页', '调度配置、执行记录、通知', '可按周期执行并留痕', 'Scheduler、Eval', '自动化治理', 'ScheduleCenter.java', ''],
  ['AU-002', '工作流与自动化', '本机执行器配对', '已上线', 'P2', '高级用户', '让云端任务调用本机工具', '/pair', '设备配对、授权确认、执行器状态', '配对后可执行本机任务', '执行器服务', '开放能力', 'router.js:/pair；design/plans/本机执行器设计.md', ''],
  ['AU-003', '工作流与自动化', '审批与工具调用确认', '已上线', 'P1', '普通用户', '工具调用前可控授权', '会话工具卡', '一次性/会话级批准、拒绝、审批记录', '工具调用需要时弹卡并生效', 'MCP、Chat', '智能体平台', 'web/src/api/chatturn.js approveToolCall', ''],

  ['DA-001', '数据与报表', '使用统计', '已上线', 'P1', '普通用户', '查看个人 Token 和用量', '/stats', '个人 Token 用量、按会话归属隔离', '统计页能看到本人用量', 'UsageStats', '数据看板', 'web/src/views/StatsPage.vue', ''],
  ['DA-002', '数据与报表', '问答日志与 Trace', '已上线', 'P1', '管理员、研发', '追踪一次问答的检索、工具和回答过程', '数据看板、Trace', '事件记录、引用、工具调用、耗时', '能从日志定位一次问答', 'TraceService', '质量平台', 'web/src/views/dashboard', ''],
  ['DA-003', '数据与报表', '我的产物', '已上线', 'P1', '普通用户', '集中查看智能体生成的产物', '/artifacts', '产物列表、预览、下载、分享', '产物可查找并打开', 'Artifact 服务', '协作分享', 'web/src/views/ArtifactsPage.vue', ''],

  ['RB-001', '权限与租户', '登录与单点登录', '已上线', 'P0', '全部用户', '安全进入问渠', '/login、/auth/oidc/callback', '本地登录、OIDC 回调、令牌', '登录成功后进入工作台', 'Auth、OIDC', '基础平台', 'design/plans/OIDC多认证源改造方案.md', ''],
  ['RB-002', '权限与租户', '成员管理', '已上线', 'P0', '管理员', '管理团队成员', '/members', '邀请、成员列表、角色、部门', '成员可加入并被授权', 'User、Role、Department', '基础平台', 'web/src/views/MembersPage.vue', ''],
  ['RB-003', '权限与租户', '角色与菜单权限', '已上线', 'P0', '管理员', '控制不同角色看到和使用的功能', '/permissions', '角色、菜单绑定、API 权限、数据范围', '角色调整后菜单和接口权限生效', 'RBAC、Menu', '基础平台', 'design/plans/RBAC升级方案.md', ''],
  ['RB-004', '权限与租户', '租户与开通', '已上线', 'P1', '平台管理员', '开通和管理租户', '/tenants', '租户清单、启停、直开、申请审批', '租户状态变更生效', 'Tenant', '基础平台', 'web/src/views/TenantsPage.vue', ''],
  ['RB-005', '权限与租户', '服务账号与 API Key', '已上线', 'P1', '管理员、开发者', '让外部系统安全访问问渠能力', '/permissions?tab=service、设置', '服务账号、API Key、scope、轮换', '密钥可创建、授权、轮换', 'ApiKey', '开放能力', 'web/src/api/agents.js', ''],

  ['SY-001', '系统设置与运维', '系统设置', '已上线', 'P0', '管理员', '配置系统级参数', '/settings', '模型、检索、解析、系统参数', '配置修改后生效并留痕', 'ConfigService', '基础平台', 'web/src/views/SettingsPage.vue', ''],
  ['SY-002', '系统设置与运维', '模型供应商', '已上线', 'P0', '管理员', '管理 LLM/Embedding/Rerank 供应商', '/agents?tab=providers', '供应商配置、模型列表、凭据、可用性', '模型可被问答和检索使用', 'Provider、Credential', '基础平台', 'design/plans/模型配置减法方案.md', ''],
  ['SY-003', '系统设置与运维', '安全与运维', '已上线', 'P1', '管理员', '巡检运行状态、会话治理、公告', '/security', '系统体检、强制下线、平台公告、审计入口', '运维动作可执行并留痕', 'Ops、Audit', '基础平台', 'web/src/views/SecurityOpsPage.vue', ''],
  ['SY-004', '系统设置与运维', '通知中心', '已上线', 'P1', '全部用户', '接收并处理系统事件', '/notifications', '通知列表、已读、下钻链接', '通知能打开并完成跳转', 'Notification', '基础平台', 'web/src/views/NotificationCenter.vue', ''],
  ['SY-005', '系统设置与运维', '帮助与对接文档', '已上线', 'P2', '全部用户、开发者', '查看手册和 API 文档', '/help、/docs', '内置手册、API Key 集成文档', '文档可访问且内容可用', 'Docs', '开放能力', 'web/src/views/HelpPage.vue；ApiDocsPage.vue', ''],

  ['OP-001', '开放能力与集成', 'API Key 对外接口', '已上线', 'P1', '开发者', '从外部系统调用问渠能力', '/docs', '鉴权、接口说明、scope', '外部请求能鉴权并调用', 'ApiKey、API', '开放能力', 'web/src/views/ApiDocsPage.vue', ''],
  ['OP-002', '开放能力与集成', '工作流 API', '已上线', 'P2', '开发者', '把工作流作为外部能力调用', '工作流节点/API', '运行原语、输入输出映射', '外部可触发工作流并拿结果', 'Workflow', '开放能力', 'design/plans/对外开放运行原语A1实现方案.md', ''],
  ['OP-003', '开放能力与集成', '市场技能安装', '已上线', 'P2', '普通用户', '发现并安装同事上架的技能', '/market', '技能列表、安装、上架、权限提示', '技能可安装到个人智能体', 'Marketplace、Skill', '开放能力', 'web/src/views/MarketplacePage.vue', '']
]

const versionPacks = [
  ['基础问答', 'V1.0', '完成从知识库到带引用回答的主链路', 'QA-001, QA-002, KB-001, KB-007, RT-001, RT-002, RB-001, RB-002, RB-003, SY-001, SY-002', '用户能登录、建库、上传文档、提问并看到来源'],
  ['知识库运营台', 'V1.1', '让运营能判断库健康、试检索和导入资料', 'KB-002, KB-003, KB-004, KB-005, KB-006, KB-008, KB-010, RT-003', '运营能看健康、试检索、按模板建库、导入预览'],
  ['智能体平台', 'V1.2', '让智能体拥有技能、工具、工作流和定时任务', 'AG-001, AG-002, AG-003, AG-004, AG-005, AU-003', '用户能配置智能体并调用工具、技能和自动化'],
  ['质量平台', 'V1.3', '把检索评估、智能体评测、数据看板收进质量页', 'EV-002, EV-004, EV-005, EV-009, EV-010, DA-002', '质量页能查看检索实验、智能体评测和数据看板'],
  ['检索评估 P0', 'V1.4.0', '修正评估口径，让库范围贯通生成、运行、检索和报告', 'EV-001, RT-007', '选哪个库就只评哪个库；运行详情可复现'],
  ['检索评估 P1', 'V1.4.1', '建立黄金集和样本标签', 'EV-003', '能区分有答案/无答案/越界/权限/前提错误'],
  ['检索评估 P2', 'V1.4.2', '分层报告与诊断台', 'EV-006, EV-005, QA-006', '报告分四块；指标可下钻到题和块'],
  ['检索评估 P3', 'V1.4.3', '自动化与回归门禁', 'EV-007, EV-008, AU-001, KB-011', '配置变更有回归；下滑有告警；黄金集保鲜'],
  ['开放与协作', 'V1.5', '分享、产物、API 和本机执行器', 'QA-003, QA-004, DA-003, OP-001, OP-002, OP-003, AU-002, SY-005', '用户能分享、开发者能集成、任务能连接本机'],
  ['智能体团队', 'V2.0', '多智能体协作', 'AG-006', '团队任务可分配、协作、跟踪']
]

const definitions = [
  ['状态', '已上线', '功能已在生产可用'],
  ['状态', '部分上线', '主流程可用，但仍有明确缺口'],
  ['状态', '建设中', '正在开发或刚完成开发尚未稳定'],
  ['状态', '规划中', '已形成方案，尚未进入开发'],
  ['状态', '待评估', '有需求但未确认价值或方案'],
  ['状态', '暂缓', '认可但当前不做'],
  ['状态', '不做', '明确排除，留档避免反复讨论'],
  ['优先级', 'P0', '核心闭环，缺失后产品不可用'],
  ['优先级', 'P1', '近期重要，显著提升能力或效率'],
  ['优先级', 'P2', '增强体验或探索能力'],
  ['优先级', 'P3', '长期或锦上添花'],
  ['维护规则', '功能ID', '新增功能先分配唯一ID，不允许重名复用'],
  ['维护规则', '状态', '状态变化必须伴随提交或方案链接'],
  ['维护规则', '版本包', '每个功能必须归入至少一个版本包'],
  ['维护规则', '相关文档', '优先链接 design/plans 方案；没有方案时链代码或提交说明'],
  ['使用建议', '更新频率', '每完成一个功能闭环，当天更新对应行'],
  ['使用建议', '评审方式', '按模块 Sheet 评审细节，按功能总表看全貌'],
  ['使用建议', '防走偏', '新增需求先写功能ID和验收口径，再进入开发']
]

const acceptanceRecords = [
  ['EV-001', '检索评估口径闭环', 'd69fa4e1', '已上线', '2026-12-11', '线上页面实机验收', '运维部署 + 页面操作', '全库 13 条用例保留；切到单库显示 0 条且无旧数据残留；切回全库仍为 13 条；重新运行无页面异常，历史出现 10:16 手动运行；指标 recall@5=0.038、MRR=0.027、命中率=15%', '功能总表 EV-001 备注；版本包 检索评估 P0', '线上 yuanke 账号实机验收，未用 API 替代页面操作'],
  ['EV-001', '检索评估口径闭环', 'd69fa4e1', '已上线', '2026-12-11', '工程闸门', '本机命令', 'typecheck 通过；lint 0 error；npm test 705 passed；e2e 24 passed；mvn verify 通过；Checkstyle 0 violations', '提交历史与 CI 输出', '与线上实机验收配套记录'],
  ['EV-001', '检索评估口径闭环', 'd69fa4e1', '已上线', '2026-12-11', '线上部署', 'SSH + Docker', '服务器重置到 origin/master d69fa4e1；后端容器重建；前端部署到 /var/www/wenqu；/ai/actuator/health 返回 UP；部署前备份 wenqu-pre-sync-20261211-101140.tar.gz', '服务器操作记录', '5801 仅用于不涉及后端的页面验证；本次涉及后端，按线上部署验收'],
  ['EV-003', '黄金集与样本标签', '待提交', '建设中', '2026-12-11', '工程闸门', '本机命令', 'mvn verify 通过（600 tests，Checkstyle 0）；npm typecheck/lint/test/e2e 通过（705 单测、24 e2e）；五类标签校验单测新增并全部通过', '提交历史与闸门输出', '代码完成待部署；涉及后端与 Flyway，不能把 5801 当本地后端验收']
]

const allSheets = new Map()
for (const row of functions) {
  if (!allSheets.has(row[1])) allSheets.set(row[1], [])
  allSheets.get(row[1]).push(row)
}

const subfunctions = [
  ['QA-001', '输入问题并发送', '用户输入一个知识库相关问题并发送', '/chat 输入框', '问题发出后进入流式回答状态', '发送后可看到答案开始输出'],
  ['QA-001', '流式回答与停止', '答案流式输出，可手动停止生成', '/chat 回答区', '回答逐段显示，停止后可保留已有正文', '停止后不再继续输出'],
  ['QA-001', '引用来源展示', '回答附带引用知识块与来源信息', '/chat 回答引用区', '答案可展开或查看引用来源', '能定位到知识库原文内容'],
  ['QA-001', '继续追问与重新生成', '基于当前回答继续提问或重新生成', '/chat 回答操作', '新问题进入新一轮，重新生成可得到新答案', '操作后回答状态与来源同步更新'],
  ['QA-001', '回答异常提示', '模型、检索或服务异常时给出可理解提示', '/chat', '异常出现在对应步骤，且不展示假的完整答案', '无答案时明确说明失败原因'],
  ['QA-002', '会话分组与列表', '历史会话按时间或项目分组展示', '/chat 侧栏', '会话列表可查找并进入', '刷新后仍能看到会话分组'],
  ['QA-002', '会话重命名与删除', '重命名或删除不需要的会话', '/chat 侧栏', '修改立即生效', '删除后从默认列表消失，数据处理符合产品规则'],
  ['QA-002', '历史消息恢复', '从历史会话恢复完整问答内容', '/chat', '进入会话后还原消息、引用或过程信息', '重新进入后历史仍可恢复'],
  ['QA-003', '生成只读分享链接', '把指定会话生成只读链接', '/chat 分享操作', '链接可复制并打开', '链接打开后只展示该会话内容'],
  ['QA-003', '访客查看正文与来源', '未登录访客可阅读内容与引用', '/shared/:token', '正文、来源和上下文可见', '无法查看隐私内容或继续对话'],
  ['QA-003', '禁止续聊', '分享页不提供发送问题入口', '/shared/:token', '问题输入或发送不可用', '访客不能续聊或修改原会话'],
  ['QA-004', '智能体公开分享页', '通过链接直接进入智能体对话页', '/s/:token', '免登录可打开并开始对话', '页面可用且权限边界清晰'],
  ['QA-004', '嵌入模式', '把智能体对话嵌入外部页面', '/s/:token 支持嵌入', '嵌入后可正常显示和交互', '嵌入页可完成一轮问答'],
  ['QA-004', '权限边界', '访客只能使用允许的能力', '/s/:token', '未授权能力不可调用或不可见', '匿名场景不越权访问数据或工具'],
  ['QA-005', '点赞点踩', '用户对回答表达满意或不满意', '/chat 回答反馈', '反馈被记录并返回成功状态', '反馈可追溯到对应问答'],
  ['QA-005', '文字反馈', '用户对回答补充文字原因', '/chat 反馈入口', '提交后反馈内容随问答保存', '运营可按问题查看文字反馈'],
  ['QA-005', '反馈回流治理', '差评或低分进入知识库治理与评测闭环', '/chat 反馈接口', '反馈可进入治理或评测清单', '后续可跟踪处理结果'],
  ['QA-006', '多轮追问回放', '用会话前文和当前追问生成评估用例', '质量/检索评估', '能恢复上下文并执行对比', '同一会话可回放'],
  ['QA-006', '改写开关对比', '对比追问改写开启与关闭的召回效果', '质量/检索评估', '输出 recall/MRR 对比结论', '指标口径明确且结果可复现'],
  ['KB-001', '搜索知识库', '按名称和关键词查找目标知识库', '/knowledge 搜索', '结果集中在相关知识库', '错误或空结果有明确反馈'],
  ['KB-001', '筛选与排序', '按归属、健康、状态等条件缩小列表', '/knowledge 筛选行', '条件生效且结果可理解', '筛选后可继续搜索或排序'],
  ['KB-001', '卡片/表格切换', '在卡片和列表视图间切换', '/knowledge 视图切换', '两种视图展示同批知识库', '切换后筛选条件和数据一致'],
  ['KB-002', '健康指标展示', '卡片显示文档、知识块、命中等关键数据', '/knowledge 卡面', '指标实时或可下钻', '可判断库是否健康'],
  ['KB-002', '解析失败与队列提示', '展示解析失败、解析中或待处理状态', '/knowledge 卡面', '异常状态与数量可见', '能从卡片定位到问题文档'],
  ['KB-002', '智能体引用数', '展示知识库被智能体绑定的数量', '/knowledge 卡面', '引用数和入口可用', '可下钻到引用智能体清单'],
  ['KB-003', '概览查看', '不离开列表查看知识库概况', '知识库卡片点击', '可见核心指标和趋势', '概览数据来自聚合结果'],
  ['KB-003', '文档与图谱入口', '在抽屉内进入文档管理和图谱工作台', '概览抽屉 Tab', '入口可跳转且状态正确', '各 Tab 与主入口一致'],
  ['KB-003', '设置与未命中入口', '查看库配置并发现无命中问题', '概览抽屉 Tab', '可编辑设置或进入未命中清单', '设置修改按权限生效'],
  ['KB-004', '发起单库试检索', '在试检索中输入问题并选择本库', '知识库卡片/概览抽屉', '返回相关候选块', '查询只命中本库内容'],
  ['KB-004', '分数拆解', '展示向量、关键词、融合与重排分数', '试检索结果', '每个候选块分数和来源可见', '能解释排序原因'],
  ['KB-004', '命中判定', '标记命中、低分或无结果', '试检索诊断', '判定结果可查看', '不同阈值下结果可解释'],
  ['KB-004', '记录未命中', '把低分或无结果问题归入未命中清单', '试检索结果', '问题进入未命中池', '后续可治理或补资料'],
  ['KB-004', '加入评测集', '把试检索问题转成评测用例', '试检索结果', '成功返回并可在评测列表查看', '用例内容完整且可运行'],
  ['KB-005', '选择场景模板', '按法规、手册、客服、研发等场景选择预设', '/knowledge 新建', '模板参数自动填充', '参数合理，高级项可修改'],
  ['KB-005', '填写基础信息', '完成名称、描述、向量模型和可见范围', '/knowledge 新建', '信息保存并展示在列表', '必填项缺失时有提示'],
  ['KB-005', '导入资料并创建', '导入文件后创建知识库', '/knowledge 新建', '创建成功后进入文档管理', '创建失败信息清楚'],
  ['KB-006', '文件清单预览', '导入前展示待处理文件与冲突', '新建/导入弹窗', '用户能看到文件清单和冲突', '清单与实际提交一致'],
  ['KB-006', '冲突策略选择', '支持替换、跳过或保留两份', '导入弹窗', '策略保存并按文件执行', '冲突处理结果可核对'],
  ['KB-006', '逐文件进度与重试', '展示每个文件导入状态和失败原因', '导入结果', '单个文件失败不影响其他文件', '失败可重试且不重复成功结果'],
  ['KB-007', '状态概览', '展示已入库、解析中、失败和回收状态', '/knowledge/:kbId/docs', '状态数量与筛选可用', '可快速定位异常文档'],
  ['KB-007', '批量上传与逐文件进度', '批量上传并跟踪每个文件进度', '上传队列', '队列实时更新且失败可重试', '大文件上传状态可见'],
  ['KB-007', '行内展开与筛选', '展开文档预览并按状态过滤', '文档列表', '展开信息与原文一致', '筛选后行数和状态正确'],
  ['KB-008', '查看知识块', '从文档定位到切分后的知识内容', '文档页知识块弹窗', '块内容、章节和来源可查看', '能定位到引用片段'],
  ['KB-009', '实体与三元组浏览', '查看图谱实体、关系和源知识块', '知识库图谱入口', '图谱展示实体及关联', '可查看实体详情和来源'],
  ['KB-009', '构建状态与重建', '启动构建、查看进度并重建图谱', '图谱工作台', '构建状态实时更新', '重建后实体关系可刷新'],
  ['KB-009', '清空与确认', '清空图谱前进行二次确认', '图谱工作台写操作', '操作确认后清空图谱', '误操作前有明确提醒'],
  ['KB-010', '归档与恢复', '可逆归档知识库并从列表恢复', '知识库卡片更多菜单', '归档后不可被检索，可恢复', '恢复后状态与绑定关系正确'],
  ['KB-010', '删除影响面确认', '删除前展示引用智能体和影响范围', '知识库卡片更多菜单', '用户可确认影响后再删除', '删除后引用链路清楚'],
  ['KB-011', '未命中问题列表', '汇总低分或无命中问题', '概览抽屉未命中', '问题包含来源与时间', '可定位到相关知识库'],
  ['KB-011', '加入评测', '把未命中问题加入评估集', '未命中问题操作', '生成评测用例', '评测集能看到该问题'],
  ['KB-011', '补充资料入口', '引导运营补充缺失知识', '未命中问题操作', '可跳转文档或知识库补充入口', '补充后问题可重新试检索'],
  ['RT-001', '向量检索', '按问题向量召回知识块', '问答与试检索', '返回相似度候选', '向量检索记录可查看'],
  ['RT-001', '关键词检索', '按词面匹配召回知识块', '问答与试检索', '关键词命中结果可见', '能补充向量检索遗漏'],
  ['RT-001', '融合排序与过滤', '合并多路结果并过滤不可见内容', '问答与试检索', '最终候选按融合分排序', '不可见文档不进入结果'],
  ['RT-002', '指定知识库范围', '问答只检索绑定的知识库', '问答参数/智能体绑定', '检索请求限定库范围', '检索日志只出现指定库'],
  ['RT-002', '库级参数生效', '不同知识库可配置参数', '知识库设置', '查询按目标库参数执行', '参数修改后效果可观察'],
  ['RT-002', '可见性过滤', '只展示当前用户有权看到的内容', '问答与试检索', '跨库不可见内容被过滤', '权限变更后同步生效'],
  ['RT-003', '绑定重排模型', '知识库单独绑定重排模型', '知识库设置', '有模型时启用重排', '模型配置可被识别'],
  ['RT-003', '重排与失败回退', '重排失败时回退融合排序', '问答与试检索', '有模型时排序提升', '模型失败不影响回答可用'],
  ['RT-004', '低置信门控', '按阈值判断是否直接回答', '检索配置', '低置信时按策略处理', '策略结果可解释'],
  ['RT-004', '保底与严格模式', '支持 top1 保底或严格拒绝', '检索配置', '不同模式行为符合配置', '配置切换后可验证'],
  ['RT-005', '问题拆分', '把复杂问题拆成多个子问题', '问答与评估', '拆分结果用于并行召回', '子问题覆盖原问题'],
  ['RT-005', '并行召回与合并', '多路检索并合并证据', '问答与评估', '结果含多个子问题证据', '合并结果可解释'],
  ['RT-005', '共识加分与超时降级', '多路命中加权，超时降级', '问答与评估', '高分证据优先', '超时或失败不阻塞整轮'],
  ['RT-006', '实体识别', '从问题和知识中识别图谱实体', '图谱增强问答', '实体与来源可查看', '无法识别时有降级说明'],
  ['RT-006', '邻居扩展与结果注入', '扩展相关实体并注入答案上下文', '图谱增强问答', '答案获得额外关联证据', '扩展结果不覆盖原检索'],
  ['RT-007', '检索调试面板', '查看召回数、分数、重排和耗时', '质量/检索调试', '各阶段数据完整展示', '可解释一次检索结果'],
  ['RT-007', '失败原因展示', '展示降级、重排失败或超时原因', '质量/检索调试', '异常原因可查看', '修复后可对比前后结果'],
  ['EV-001', '生成阶段库范围', '生成评估集时保存目标库范围', '质量/检索评估', '生成结果限定目标库', '非目标库文档不进入用例'],
  ['EV-001', '运行阶段库范围', '运行评估时检索限定目标库', '质量/检索评估', '检索请求只命中目标库', '检索日志可复核'],
  ['EV-001', '历史与报告口径', '运行历史保存库范围与版本', '质量/检索评估', '报告可复现运行状态', '切换会话后口径不丢'],
  ['EV-002', '从会话生成用例', '从历史问答回答和引用生成评估题', '质量/检索评估', '生成版本化评估集', '用例覆盖原问题'],
  ['EV-002', '按库过滤期望块', '过滤期望知识块并生成期望答案', '质量/检索评估', '期望块属于目标库', '评测结果可核对来源'],
  ['EV-003', '标签体系', '定义有答案、无答案、越界、权限等标签', '黄金集配置', '每个标签可用且互斥', '标签结果可统计'],
  ['EV-003', '黄金题维护', '为每个核心库维护黄金题', '质量/检索评估', '每个核心库达到数量要求', '黄金题确认率可追溯'],
  ['EV-003', '人工确认', '运营确认题目标签和期望动作', '黄金集审核', '确认结果保存并可复核', '未确认题不进入正式评测'],
  ['EV-004', '参数组配置', '配置多组检索参数', '质量/检索评估', '参数组独立可运行', '配置保存不互相覆盖'],
  ['EV-004', '运行与进度', '批量运行并展示进度', '质量/检索评估', '运行可按组查看状态', '中断或失败清楚提示'],
  ['EV-004', '逐组结果比较', '比较各组分数、置信区间和结论', '质量/检索评估', '比较结果可解释', '选择参数有数据依据'],
  ['EV-005', '忠实度评测', '判断回答是否忠于检索证据', '质量/检索评估', '输出忠实度分数和样本', '失败样本可展开查看'],
  ['EV-005', '相关性评测', '判断回答与问题相关性', '质量/检索评估', '输出相关性分数', '典型失败可定位'],
  ['EV-005', '历史评测结果', '查看历史评测和趋势', '质量/检索评估', '历史结果可复现', '比较结果可持续跟踪'],
  ['EV-006', '分层指标报告', '按检索、拒答、路由、权限四类报告', '质量/检索评估', '每类指标有分子分母', '可定位失败样本'],
  ['EV-006', '诊断台', '下钻指标到题目和知识块', '质量/检索评估', '指标可展开到具体题', '失败原因可查看'],
  ['EV-007', '定时体检', '按计划自动执行质量体检', '数据看板/定时任务', '体检任务按期运行', '运行记录可查'],
  ['EV-007', '下滑通知', '指标下降时发送站内通知', '通知中心/数据看板', '通知包含库、版本、指标和链接', '下滑可被管理员发现'],
  ['EV-007', '下钻运行', '从通知进入对应运行详情', '通知链接', '能定位 runId 和样本', '下钻结果可复核'],
  ['EV-008', '变更预跑', '配置或模型变更前运行黄金题', '发布前检查', '预跑报告可查看', '预跑结果与正式口径一致'],
  ['EV-008', '阈值门禁', '核心指标退化超过阈值时阻断发布', '发布前检查', '门禁状态明确', '达标可放行，不达标有提示'],
  ['EV-008', '人工豁免', '允许有依据的临时豁免并记录', '发布前检查', '豁免必须填写原因', '豁免记录可审计'],
  ['EV-009', '评测用例管理', '创建、编辑和运行智能体评测用例', '/evaluation/agents', '用例可保存并执行', '用例内容完整'],
  ['EV-009', '执行与评分', '运行智能体并展示评分', '/evaluation/agents', '结果可查看样本和分数', '失败样本可复核'],
  ['EV-009', '人工复核', '对自动评分结果进行人工确认', '/evaluation/agents', '复核意见可保存', '复核后最终结果一致'],
  ['EV-010', '问答量趋势', '查看问答量和时间趋势', '/quality 看板', '趋势图可切换时间窗', '数据与日志口径一致'],
  ['EV-010', '质量趋势与体检状态', '查看质量指标、趋势和体检状态', '/quality 看板', '状态可下钻', '下滑指标可定位'],
  ['EV-010', '视图保存', '管理员保存常用看板视图', '/quality 看板', '视图可保存和切换', '刷新后视图保留'],
  ['AG-001', '智能体列表与创建', '创建并查看自己的智能体', '/agents', '智能体创建成功', '创建后列表可搜到'],
  ['AG-001', '智能体编辑', '修改名称、描述、能力配置', '/agents 编辑', '配置保存并生效', '修改后可用新配置'],
  ['AG-001', '权限与能力绑定', '为智能体配置权限和能力', '/agents 权限', '能力按授权显示和调用', '越权能力不可用'],
  ['AG-002', '技能列表与创建', '创建并管理可复用提示词模板', '/agents?tab=skills', '技能可保存和查看', '技能内容可复用'],
  ['AG-002', '触发词配置', '配置技能的自动或手动触发条件', '/agents?tab=skills', '触发词保存后可用', '触发行为符合配置'],
  ['AG-002', '绑定到智能体', '把技能分配给指定智能体', '/agents?tab=skills', '绑定后可按规则调用', '解绑后不再调用'],
  ['AG-003', 'MCP 配置', '配置外部工具服务和认证信息', '/agents?tab=mcp', '配置保存并可测试', '无效配置有明确提示'],
  ['AG-003', '授权与工具目录', '查看工具列表并设置调用权限', '/agents?tab=mcp', '允许或拒绝工具被调用', '未授权工具不可调用'],
  ['AG-003', '调用审批', '智能体调用工具时按规则审批', '会话工具卡片', '审批后工具结果返回', '审批记录可查询'],
  ['AG-004', '工作流编辑', '在画布中编排步骤和配置节点', '/agents?tab=workflow', '工作流可保存和预览', '节点配置保存不丢失'],
  ['AG-004', '运行与查看结果', '执行工作流并跟踪步骤输出', '/agents?tab=workflow', '运行状态与结果可见', '失败步骤可查看原因'],
  ['AG-004', 'API 暴露', '把工作流配置为外部可调接口', '/agents?tab=workflow', '接口可触发工作流', '输入输出映射正确'],
  ['AG-005', '创建定时任务', '配置执行周期和绑定智能体', '/agents?tab=scheduled', '任务保存并显示在列表', '周期配置可解析'],
  ['AG-005', '运行记录与失败处理', '查看执行结果并处理失败', '/agents?tab=scheduled', '运行记录和错误可见', '失败可重试或定位'],
  ['AG-006', '任务分配', '为团队成员分配子任务', '智能体团队', '任务状态可跟踪', '成员只看到自己的任务'],
  ['AG-006', '成员会话与总览', '查看成员会话和团队进度', '智能体团队', '总览能汇总团队状态', '成员历史可核对'],
  ['AU-001', '定时任务配置', '配置自动质检周期与范围', '质量页/定时任务', '任务按周期执行', '执行记录有历史'],
  ['AU-001', '执行记录与通知', '查看质检结果并通知相关人', '质量页/通知', '记录和通知可用于下钻', '失败或下滑清晰通知'],
  ['AU-002', '设备配对', '本机执行器与平台完成授权配对', '/pair', '配对成功后设备可见', '未授权设备不能调用'],
  ['AU-002', '执行器状态', '查看设备在线与任务执行状态', '/pair', '状态实时或可刷新', '任务结果可查看'],
  ['AU-003', '使用前授权', '工具调用需要用户同意', '会话工具卡片', '未批准不执行敏感操作', '批准后可执行'],
  ['AU-003', '一次性或会话批准的记录', '记录审批类型和结果', '会话工具卡片', '审批结果可追溯', '拒绝或过期不继续执行'],
  ['DA-001', '个人用量查看', '查看本人 Token 与用量分布', '/stats', '只显示本人数据', '用户间数据隔离'],
  ['DA-002', '事件记录查看', '查看一次问答的检索、工具、回答事件', '/trace', '事件序列完整', '可定位耗时和失败阶段'],
  ['DA-002', '引用与耗时追踪', '查看引用、工具调用及请求耗时', '/trace', '事件带时间和来源', '复杂问题可逐段解释'],
  ['DA-003', '产物列表与搜索', '集中查看智能体生成的产物', '/artifacts', '可按时间和类型筛选', '产物可找到并打开'],
  ['DA-003', '预览、下载与分享', '预览产物内容、下载或生成分享入口', '/artifacts', '文件可预览或下载', '分享权限符合访问边界'],
  ['RB-001', '本地登录', '用户使用账号进入问渠', '/login', '登录成功后进入工作台', '失败时提示清晰'],
  ['RB-001', '单点登录回调', '从统一身份平台完成登录', '/auth/oidc/callback', '回调后生成有效会话', '重复回调不会创建重复用户'],
  ['RB-002', '成员列表与邀请', '查看成员并邀请新成员', '/members', '成员加入团队后可登录', '邀请记录可追踪'],
  ['RB-002', '角色与部门调整', '为成员分配角色和部门', '/members', '调整保存后生效', '数据权限按新角色计算'],
  ['RB-003', '角色管理', '创建角色并配置菜单权限', '/permissions', '角色权限保存并生效', '角色调整不影响他人'],
  ['RB-003', '菜单与 API 权限', '控制角色可见页面和可调接口', '/permissions', '无权限页面或接口被拦截', '权限变更后访问策略一致'],
  ['RB-003', '数据范围', '按租户、部门或成员限制数据', '/permissions', '用户只能访问授权范围', '跨范围查询被过滤'],
  ['RB-004', '租户清单', '查看租户和开通状态', '/tenants', '租户信息完整', '状态变更可追踪'],
  ['RB-004', '启停、直开与审批', '开通或关闭租户并处理申请', '/tenants', '操作后租户状态生效', '操作留痕且有确认'],
  ['RB-005', '服务账号创建', '创建服务账号并配置权限', '/permissions?tab=service', '服务账号可登录或调用 API', '账号信息仅授权用户可见'],
  ['RB-005', 'API Key 创建与轮换', '生成密钥并支持轮换', '/permissions?tab=service', '新密钥可调用，旧密钥失效', '轮换过程不中断服务'],
  ['RB-005', 'Scope 授权', '限制密钥可调用的接口范围', '/permissions?tab=service', '越 scope 请求被拒绝', '权限越小越安全'],
  ['SY-001', '模型参数配置', '配置问答、检索和解析的默认参数', '/settings', '保存后按配置运行', '修改留痕且可回看'],
  ['SY-001', '检索与系统参数', '配置检索阈值、解析和系统级开关', '/settings', '对应能力按配置生效', '修改失败给出明确提示'],
  ['SY-002', '供应商配置', '添加模型供应商和连接信息', '/agents?tab=providers', '配置可保存和测试', '连接失败原因可定位'],
  ['SY-002', '模型列表与可用性', '维护各类型模型并检查可用性', '/agents?tab=providers', '可用模型可被选择', '停用模型不再可用'],
  ['SY-002', '凭据管理', '安全存储或更新供应商凭据', '/agents?tab=providers', '凭据保存且不公开显示', '无效凭据触发明确告警'],
  ['SY-003', '系统体检', '巡检运行状态和资源健康', '/security', '能发现服务和资源问题', '问题可追踪处理'],
  ['SY-003', '会话治理', '处理异常会话或强制下线', '/security', '操作后状态正确', '操作有审计记录'],
  ['SY-003', '公告与审计入口', '发布平台公告并查看审计轨迹', '/security', '公告可见，操作可审计', '公告内容与审计时间一致'],
  ['SY-004', '通知列表', '查看系统事件通知', '/notifications', '未读与已读状态清晰', '能打开并处理通知'],
  ['SY-004', '已读与下钻', '标记已读并跳转到对应对象', '/notifications', '跳转链接有效', '处理后状态同步'],
  ['SY-005', '内置手册访问', '查看产品使用手册和配置说明', '/help', '手册目录和内容可访问', '文档内容与当前版本一致'],
  ['SY-005', 'API 集成文档', '查看外部系统接入说明', '/docs', '鉴权和接口示例可用', '文档示例可直接复制使用'],
  ['OP-001', 'API 鉴权', '外部调用方使用密钥调用接口', '/docs API', '有效密钥调用成功', '无效或过期密钥被拒绝'],
  ['OP-001', '接口说明与 Scope', '说明每个接口的能力和权限范围', '/docs', '接口口径清楚', 'Scope 不足时返回明确错误'],
  ['OP-002', '工作流运行原语', '外部系统通过 API 触发工作流', '工作流 API', '请求可执行并返回结果', '参数缺失时返回清楚错误'],
  ['OP-002', '输入输出映射', '把外部参数映射到工作流节点', '工作流 API', '映射结果正确进入工作流', '非法映射会被拦截'],
  ['OP-003', '市场技能浏览', '浏览同事上架的技能', '/market', '技能列表、分类和详情可查看', '信息完整且有展示说明'],
  ['OP-003', '安装到个人智能体', '一键安装技能到个人智能体', '/market', '技能出现在可使用列表', '安装权限和结果清楚'],
  ['OP-003', '上架与权限提示', '上架自己的技能并看到使用权限', '/market', '技能上架后其他人可见', '违规或越权内容会被提示']
]

function setupTitle(sheet, title, lastCol = 'N', extraNote = '') {
  sheet.showGridLines = false
  sheet.getRange('B2').values = [[title]]
  sheet.getRange('B3').values = [[sheet.name]]
  sheet.getRange(`B2:${lastCol}2`).format.borders = { bottom: { style: 'thin', color: theme.border } }
  sheet.getRange('B2').format.font = { name: font, size: 14, bold: true, color: theme.primary }
  sheet.getRange('B3').format.font = { name: font, size: 10, color: theme.muted }
  sheet.getRange('B3').values = [[sheet.name + ' | ' + extraNote]]
  sheet.freezePanes.freezeRows(6)
  sheet.getRange('A:A').format.columnWidth = 2.83203125

}

function styleInventorySheet(sheet, headerRow = 6, lastRow = headerRow + 1) {
  const lastCol = commonColumns.length
  const headers = sheet.getRangeByIndexes(headerRow - 1, 1, 1, lastCol)
  headers.values = [commonColumns.map(c => c[0])]
  headers.format.fill = theme.primary
  headers.format.font = { name: font, size: 10, bold: true, color: '#FFFFFF' }
  headers.format.verticalAlignment = 'center'
  headers.format.horizontalAlignment = 'center'
  headers.format.wrapText = true
  commonColumns.forEach((col, index) => {
    sheet.getCell(headerRow - 1, index + 1).format.columnWidth = col[1]
  })
  if (lastRow > headerRow) {
    const body = sheet.getRangeByIndexes(headerRow, 1, lastRow - headerRow, lastCol)
    body.format.font = { name: font, size: 10, color: theme.text }
    body.format.verticalAlignment = 'center'
    body.format.wrapText = true
    body.format.borders = { preset: 'inside', style: 'thin', color: '#E4E9EE' }
    const statusRange = sheet.getRangeByIndexes(headerRow, 4, lastRow - headerRow, 1)
    statusRange.conditionalFormats.clear()
    statusRange.conditionalFormats.addCustom(`=$D${headerRow + 1}="已上线"`, { fill: theme.ok })
    statusRange.conditionalFormats.addCustom(`=$D${headerRow + 1}="部分上线"`, { fill: theme.warn })
    statusRange.conditionalFormats.addCustom(`=$D${headerRow + 1}="建设中"`, { fill: theme.warn })
    statusRange.conditionalFormats.addCustom(`=$D${headerRow + 1}="规划中"`, { fill: theme.planning })
    const priorityRange = sheet.getRangeByIndexes(headerRow, 5, lastRow - headerRow, 1)
    priorityRange.conditionalFormats.clear()
    priorityRange.conditionalFormats.addCustom(`=$E${headerRow + 1}="P0"`, { fill: theme.danger })
    priorityRange.conditionalFormats.addCustom(`=$E${headerRow + 1}="P1"`, { fill: theme.warn })
  }
}

function writeInventoryRows(sheet, rows, startRow = 7) {
  rows.forEach((row, index) => {
    sheet.getRangeByIndexes(startRow - 1 + index, 1, 1, row.length).values = [row]
  })
}

const workbook = Workbook.create()

const overview = workbook.worksheets.add('总览')
setupTitle(overview, '问渠功能清单总览', 'D', '唯一主账：按模块分 Sheet 维护，本页统计会自动更新。')
overview.getRange('B6').values = [['状态统计']]
overview.getRange('B7').values = [['状态', '数量']]
overview.getRange('B13').values = [['优先级统计']]
overview.getRange('B14').values = [['优先级', '数量']]
overview.getRange('B20').values = [['模块统计']]
overview.getRange('B21').values = [['一级模块', '数量']]
overview.getRange('B33').values = [['功能总数']]
overview.getRange('C33').formulas = [[`=COUNTA('功能总表'!$B$7:$B$${6 + functions.length})`]]
const statuses = ['已上线', '部分上线', '建设中', '规划中', '待评估', '暂缓', '不做']
const priorities = ['P0', 'P1', 'P2', 'P3']
statuses.forEach((s, i) => {
  overview.getRange(`B${8 + i}`).values = [[s]]
  overview.getRange(`C${8 + i}`).formulas = [[`=COUNTIF('功能总表'!$D$7:$D$${6 + functions.length},B${8 + i})`]]
})
priorities.forEach((p, i) => {
  overview.getRange(`B${15 + i}`).values = [[p]]
  overview.getRange(`C${15 + i}`).formulas = [[`=COUNTIF('功能总表'!$E$7:$E$${6 + functions.length},B${15 + i})`]]
})
Array.from(allSheets.keys()).forEach((m, i) => {
  overview.getRange(`B${22 + i}`).values = [[m]]
  overview.getRange(`C${22 + i}`).formulas = [[`=COUNTIF('功能总表'!$B$7:$B$${6 + functions.length},B${22 + i})`]]
})
for (const range of ['B7:C14', 'B14:C18', 'B21:C31']) {
  overview.getRange(range).format.font = { name: font, size: 10, color: theme.text }
  overview.getRange(range).format.verticalAlignment = 'center'
}
overview.getRange('B7:C7').format.fill = theme.primary
overview.getRange('B7:C7').format.font = { name: font, size: 10, bold: true, color: '#FFFFFF' }
overview.getRange('B14:C14').format.fill = theme.primary
overview.getRange('B14:C14').format.font = { name: font, size: 10, bold: true, color: '#FFFFFF' }
overview.getRange('B21:C21').format.fill = theme.primary
overview.getRange('B21:C21').format.font = { name: font, size: 10, bold: true, color: '#FFFFFF' }
for (const addr of ['B6', 'B13', 'B20', 'B33']) {
  overview.getRange(addr).format.font = { name: font, size: 10, bold: true, color: theme.primary }
}
overview.getRange('B:C').format.columnWidth = 22
overview.getRange('C:C').format.columnWidth = 18
overview.getRange('B7:C31').format.rowHeight = 14
overview.getRange('C33').format.font = { name: font, size: 10, color: theme.text }

const main = workbook.worksheets.add('功能总表')
setupTitle(main, '问渠功能总账', 'N', '所有功能的唯一主账。新增功能先加 ID、状态和验收口径，再进入开发。')
writeInventoryRows(main, functions)
styleInventorySheet(main, 6, 6 + functions.length)
main.tables.add('B6:N' + (6 + functions.length), true, 'FeatureInventory')
main.tables.items[0].showFilterButton = true
main.tables.items[0].showBandedColumns = true

for (const [moduleName, rows] of allSheets) {
  const sheetName = moduleName.replace(/[\\/?*[\]:]/g, '').slice(0, 28)
  const sheet = workbook.worksheets.add(sheetName)
  setupTitle(sheet, moduleName + '功能清单', 'N', '本 Sheet 与功能总表同源，适合逐模块评审和补录。')
  writeInventoryRows(sheet, rows)
  styleInventorySheet(sheet, 6, 6 + rows.length)
  sheet.tables.add('B6:N' + (6 + rows.length), true, 'T_' + sheetName.replace(/\s/g, ''))
  sheet.tables.items[0].showFilterButton = true
  sheet.tables.items[0].showBandedColumns = true
}

const detail = workbook.worksheets.add('功能细项')
const detailColumns = [
  ['功能ID', 13],
  ['功能名称', 22],
  ['细项ID', 12],
  ['细项名称', 26],
  ['用户场景', 42],
  ['入口', 26],
  ['预期结果', 38],
  ['验收口径', 42],
  ['状态', 10],
  ['优先级', 10],
  ['依赖/文档', 38],
  ['备注', 34]
]
setupTitle(detail, '问渠功能细项', 'L', '总表回答“有哪些功能”，细项回答“具体做什么、怎么验收”。')
const subfunctionCounters = new Map()
const detailRows = subfunctions.map((row) => {
  const feature = functions.find(f => f[0] === row[0])
  const nextIndex = (subfunctionCounters.get(row[0]) || 0) + 1
  subfunctionCounters.set(row[0], nextIndex)
  return [
    row[0],
    feature?.[2] || '',
    `${row[0]}-S${String(nextIndex).padStart(2, '0')}`,
    row[1],
    row[2],
    row[3],
    row[4],
    row[5],
    feature?.[3] || '',
    feature?.[4] || '',
    feature?.[10] || '',
    feature?.[13] || ''
  ]
})
detail.getRangeByIndexes(5, 1, 1, detailColumns.length).values = [detailColumns.map(c => c[0])]
detailColumns.forEach((col, index) => {
  detail.getCell(5, index + 1).format.columnWidth = col[1]
})
detail.getRangeByIndexes(5, 1, 1, detailColumns.length).format.fill = theme.primary
detail.getRangeByIndexes(5, 1, 1, detailColumns.length).format.font = { name: font, size: 10, bold: true, color: '#FFFFFF' }
detail.getRangeByIndexes(5, 1, 1, detailColumns.length).format.verticalAlignment = 'center'
detail.getRangeByIndexes(5, 1, 1, detailColumns.length).format.horizontalAlignment = 'center'
detailRows.forEach((row, index) => {
  detail.getRangeByIndexes(6 + index, 1, 1, row.length).values = [row]
})
const detailBody = detail.getRangeByIndexes(6, 1, detailRows.length, detailColumns.length)
detailBody.format.font = { name: font, size: 10, color: theme.text }
detailBody.format.verticalAlignment = 'center'
detailBody.format.wrapText = true
detailBody.format.borders = { preset: 'inside', style: 'thin', color: '#E4E9EE' }
detail.tables.add('B6:L' + (5 + detailRows.length), true, 'FeatureDetails')
detail.tables.items[0].showFilterButton = true
detail.tables.items[0].showBandedColumns = true
const detailStatus = detail.getRangeByIndexes(6, 8, detailRows.length, 1)
detailStatus.conditionalFormats.clear()
for (const [status, fill] of [['已上线', theme.ok], ['部分上线', theme.warn], ['建设中', theme.warn], ['规划中', theme.planning]]) {
  detailStatus.conditionalFormats.addCustom(`=$H${6}="${status}"`, { fill })
}
const detailPriority = detail.getRangeByIndexes(6, 9, detailRows.length, 1)
detailPriority.conditionalFormats.clear()
for (const [priority, fill] of [['P0', theme.danger], ['P1', theme.warn]]) {
  detailPriority.conditionalFormats.addCustom(`=$I${6}="${priority}"`, { fill })
}

const versions = workbook.worksheets.add('版本功能包')
setupTitle(versions, '问渠版本功能包', 'F', '版本包用于回答“这一版做到什么程度、包含哪些功能、用户看到什么效果”。')
const versionColumns = [['版本包', 20], ['版本号', 12], ['版本目标', 42], ['包含功能ID', 60], ['用户可见效果', 48]]
versions.getRangeByIndexes(5, 1, 1, versionColumns.length).values = [versionColumns.map(c => c[0])]
versionColumns.forEach((col, i) => versions.getCell(5, i + 1).format.columnWidth = col[1])
versions.getRangeByIndexes(5, 1, 1, versionColumns.length).format.fill = theme.primary
versions.getRangeByIndexes(5, 1, 1, versionColumns.length).format.font = { name: font, size: 10, bold: true, color: '#FFFFFF' }
versions.getRangeByIndexes(5, 1, 1, versionColumns.length).format.horizontalAlignment = 'center'
versions.getRangeByIndexes(5, 1, 1, versionColumns.length).format.verticalAlignment = 'center'
versionPacks.forEach((row, i) => versions.getRangeByIndexes(6 + i, 1, 1, row.length).values = [row])
const versionBody = versions.getRangeByIndexes(6, 1, versionPacks.length, versionColumns.length)
versionBody.format.font = { name: font, size: 10, color: theme.text }
versionBody.format.verticalAlignment = 'center'
versionBody.format.wrapText = true
versionBody.format.borders = { preset: 'inside', style: 'thin', color: '#E4E9EE' }
versions.tables.add('B6:F' + (5 + versionPacks.length), true, 'VersionPacks')
versions.tables.items[0].showFilterButton = true
versions.tables.items[0].showBandedColumns = true

const defs = workbook.worksheets.add('口径说明')
setupTitle(defs, '口径与维护规则', 'D', '一个人用 AI 做功能时，最重要的是让每个决定有 ID、有状态、有证据。')
defs.getRange('B6').values = [['字段', '值', '说明']]
defs.getRange('B6:D6').format.fill = theme.primary
defs.getRange('B6:D6').format.font = { name: font, size: 10, bold: true, color: '#FFFFFF' }
definitions.forEach((row, i) => defs.getRangeByIndexes(6 + i, 1, 1, row.length).values = [row])
defs.getRange('B7:D' + (6 + definitions.length)).format.font = { name: font, size: 10, color: theme.text }
defs.getRange('B7:D' + (6 + definitions.length)).format.verticalAlignment = 'center'
defs.getRange('B7:D' + (6 + definitions.length)).format.wrapText = true
defs.getRange('B:B').format.columnWidth = 16
defs.getRange('C:C').format.columnWidth = 16
defs.getRange('D:D').format.columnWidth = 76

const acceptance = workbook.worksheets.add('验收记录')
const acceptanceColumns = [
  ['功能ID', 13],
  ['功能名称', 24],
  ['版本/提交', 20],
  ['结果', 12],
  ['验收日期', 14],
  ['验收方式', 18],
  ['执行者/环境', 22],
  ['验收结论与证据', 76],
  ['关联记录', 36],
  ['备注', 46]
]
setupTitle(acceptance, '问渠验收记录', 'J', '记录“做到什么程度、证据在哪里”；功能状态变化必须有对应记录。')
acceptance.getRangeByIndexes(5, 1, 1, acceptanceColumns.length).values = [acceptanceColumns.map(c => c[0])]
acceptanceColumns.forEach((col, index) => acceptance.getCell(5, index + 1).format.columnWidth = col[1])
acceptance.getRangeByIndexes(5, 1, 1, acceptanceColumns.length).format.fill = theme.primary
acceptance.getRangeByIndexes(5, 1, 1, acceptanceColumns.length).format.font = { name: font, size: 10, bold: true, color: '#FFFFFF' }
acceptance.getRangeByIndexes(5, 1, 1, acceptanceColumns.length).format.verticalAlignment = 'center'
acceptance.getRangeByIndexes(5, 1, 1, acceptanceColumns.length).format.horizontalAlignment = 'center'
acceptanceRecords.forEach((row, index) => {
  acceptance.getRangeByIndexes(6 + index, 1, 1, row.length).values = [row]
})
const acceptanceBody = acceptance.getRangeByIndexes(6, 1, acceptanceRecords.length, acceptanceColumns.length)
acceptanceBody.format.font = { name: font, size: 10, color: theme.text }
acceptanceBody.format.verticalAlignment = 'center'
acceptanceBody.format.wrapText = true
acceptanceBody.format.borders = { preset: 'inside', style: 'thin', color: '#E4E9EE' }
acceptance.tables.add('B6:J' + (5 + acceptanceRecords.length), true, 'AcceptanceRecords')
acceptance.tables.items[0].showFilterButton = true
acceptance.tables.items[0].showBandedColumns = true
const acceptanceResult = acceptance.getRangeByIndexes(6, 4, acceptanceRecords.length, 1)
acceptanceResult.conditionalFormats.clear()
for (const [result, fill] of [['已上线', theme.ok], ['通过', theme.ok], ['部分通过', theme.warn], ['失败', theme.danger]]) {
  acceptanceResult.conditionalFormats.addCustom(`=$D${6}="${result}"`, { fill })
}

workbook.recalculate()
const xlsx = await SpreadsheetFile.exportXlsx(workbook)
await xlsx.save(outputPath)
console.log(outputPath)
