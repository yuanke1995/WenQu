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

  ['EV-001', '质量与评估', '检索评估口径闭环', '已上线', 'P0', '管理员、研发、运营', '选哪个知识库就只评哪个库，结果可复现', '质量/检索评估', 'scopeKbIds 贯通生成、运行、检索、历史、报告；运行记录保存 scope 与视角', '单库评估时检索日志只含该库；运行详情显示库和版本', 'Eval、Retrieval、KB', '检索评估 P0', 'design/plans/知识库检索评估分期建设方案.md', '代码完成并通过闸门，待部署验收'],
  ['EV-002', '质量与评估', '评估集生成', '已上线', 'P0', '运营、研发', '从历史问答快速生成一批弱监督用例', '质量/检索评估', '从 assistant sources 回放生成用例、按 KB 过滤期望块、版本递增', '能生成 vN 评估集并列出用例', '历史消息、知识块', '检索评估基础', 'RetrievalEvalCatalogService.java', '当前只生成有答案题'],
  ['EV-003', '质量与评估', '黄金集与样本标签', '规划中', 'P1', '运营、知识库负责人', '区分有答案、无答案、越界、权限、前提错误', '质量/检索评估', 'answerability、expectedAction、qrels、gold/distractor、人工确认', '每核心库≥30条黄金题，确认率≥80%', 'Eval 数据结构', '检索评估 P1', 'design/plans/知识库检索评估分期建设方案.md', ''],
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

const allSheets = new Map()
for (const row of functions) {
  if (!allSheets.has(row[1])) allSheets.set(row[1], [])
  allSheets.get(row[1]).push(row)
}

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

workbook.recalculate()
const xlsx = await SpreadsheetFile.exportXlsx(workbook)
await xlsx.save(outputPath)
console.log(outputPath)
