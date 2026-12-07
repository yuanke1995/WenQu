// @ts-check
// 智能体能力定义（从 AgentsPage.vue 抽出）：能力清单、分组、图标候选、记忆域选项、检索过滤选项。
//
// 抽出理由：这是一张纯数据表（约 100 行，含每条能力的悬浮解释与全局开关路径），
// 页面、生效摘要、能力行渲染三处都要读它；摊在 2800 行 SFC 里时改一条文案要翻整页。

import {
  FileSearchOutlined, GlobalOutlined, ApiOutlined, PartitionOutlined, QuestionCircleOutlined,
  FileDoneOutlined, AppstoreOutlined, LinkOutlined
} from '@ant-design/icons-vue'

// path：该能力在全局配置里的开关路径；gate：还受此总闸制约（关掉总闸时能力不生效）
// desc 只留一行给紧凑行版式；detail 是悬浮时看的完整解释（不占页面高度）
export const CAPS = [
  { key: 'toolKnowledge', group: '检索与知识', label: '知识库检索', desc: '回答时检索选定的知识库', icon: FileSearchOutlined,
    detail: '回答过程中可自主检索知识库补充依据',
    kind: 'switch', gate: ['tool', 'enabled'] },
  { key: 'toolWebsearch', group: '检索与知识', label: '联网搜索', desc: '联网检索，结果登记为网页来源', icon: GlobalOutlined,
    detail: '模型可自主联网检索；命中结果登记为网页来源，与知识库来源共用引用编号',
    kind: 'switch', path: ['webSearch', 'enabled'], gate: ['tool', 'enabled'] },
  { key: 'toolMcp', group: '工具与扩展', label: 'MCP 外部工具', desc: '连接外部 MCP 服务', icon: ApiOutlined,
    detail: '跟随系统=挂你登记的全部已启用 MCP（不含平台内置）；指定=只挂勾选的（可勾平台内置）',
    kind: 'list', modeKey: 'mcpMode', listKey: 'mcps', optionsKey: 'mcpOptions',
    gate: ['tool', 'enabled'] },
  { key: 'toolBrowser', group: '工具与扩展', label: '浏览器操作', desc: '让助手操作网页并读回页面内容', icon: GlobalOutlined,
    detail: '跟随系统=按平台 tool.browser.enabled；执行位置（本机/内置云端）在个人设置里选，本开关只管开不开',
    kind: 'switch', gate: ['tool', 'enabled'] },
  // HTTP 工具（OpenAPI 导入）：工具集是智能体自有配置（不是个人资产引用），开启后在本行下方管理；
  // 没有独立全局开关（httpTool.enabled 已退役），只受「工具调用」总闸制约
  { key: 'toolHttp', group: '工具与扩展', label: 'HTTP 工具', desc: '按 OpenAPI 导入宿主 API 工具集', icon: LinkOutlined,
    detail: '导入 OpenAPI 生成工具，模型可自主调用（游客不暴露）',
    kind: 'switch', gate: ['tool', 'enabled'] },
  // 工作流工具：把已发布工作流挂载为对话工具（智能体自有配置），开启后在本行下方勾选；
  // 没有独立全局开关（workflowTool.enabled 已退役），只受「工具调用」总闸制约
  { key: 'toolWorkflow', group: '工具与扩展', label: '工作流工具', desc: '把已发布工作流挂为对话工具', icon: PartitionOutlined,
    detail: '已发布工作流（≤8 个），模型按需运行；嵌套上限 2 层，游客不暴露',
    kind: 'switch', gate: ['tool', 'enabled'] },
  // 向用户提问：ask_user 族只有 askUser 一项，配置面是一个三态开关；
  // 存量兼容见 effectiveAskUserTri（保存时恒清 builtinTools，见 save）
  { key: 'toolBuiltin', group: '执行与交付', label: '向用户提问', desc: '人在回路：回答中向你提出问题，答后继续', icon: QuestionCircleOutlined,
    detail: '提问卡（可多选的题会标出）；原「内置高频工具」族退役后仅剩此项',
    kind: 'switch', gate: ['tool', 'enabled'] },
  { key: 'toolArtifact', group: '执行与交付', label: '产物交付', desc: '生成可下载的交付文件', icon: FileDoneOutlined,
    detail: '生成 Markdown / CSV / JSON / HTML 文件并附下载卡片',
    kind: 'switch', gate: ['tool', 'enabled'] },
  // 技能是**个人资产**：这里选中的是「引用串」——个人资源存 {uid}/{name}，
  // 只对该资源的归属人生效（别人的同名资源不会被拿来顶替）；内置技能存裸名，对所有人按名字生效。
  // 没有独立的全局开关（配置里已无 skill.enabled），只受「工具调用」总闸制约。
  { key: 'toolSkill', group: '执行与交付', label: '技能 Skills', desc: '按需调用技能，正文逐字进提示词', icon: AppstoreOutlined,
    detail: '跟随系统=使用全部可用技能；指定=只注入勾选的技能',
    kind: 'list', modeKey: 'skillMode', listKey: 'skills', optionsKey: 'skillOptions',
    gate: ['tool', 'enabled'] }
]
// 能力分组（渲染顺序即此顺序；目标模式行单独渲染进「执行与交付」组头部）
export const CAP_GROUPS = ['检索与知识', '工具与扩展', '执行与交付']
export const capsOfGroup = g => CAPS.filter(c => c.group === g)

// 记忆域三态（对外能力第二批）：''=跟随用户级记忆 1=专属 2=叠加；后端认 0/1/2/null
// 唯一不叫「跟随系统」的跟随档：它的默认值是用户自己的全局记忆，不是管理员侧的系统设置
export const memoryModeOptions = [
  { label: '跟随用户级记忆', value: '' },
  { label: '专属（独立记忆，不注入用户级记忆）', value: '1' },
  { label: '叠加（独立记忆 + 用户级记忆只读打底）', value: '2' }
]

// 图标可选集（与后端 c_ai_agent.icon 口径一致）：''=默认机器人图标；'wenqu'=问渠品牌标；其余 emoji 原样存库、原样渲染
export const ICON_OPTIONS = [
  { value: '', label: '默认图标' },
  { value: 'wenqu', label: '问渠品牌标' },
  { value: '🤖', label: '机器人' },
  { value: '🧠', label: '知识大脑' },
  { value: '💡', label: '点子' },
  { value: '📚', label: '资料' },
  { value: '⚖️', label: '法律' },
  { value: '📊', label: '报表' },
  { value: '✍️', label: '写作' },
  { value: '🔍', label: '检索' },
  { value: '🛠️', label: '工具' },
  { value: '💬', label: '客服' },
  { value: '🎯', label: '目标' },
  { value: '🧭', label: '导航' },
  { value: '📝', label: '笔记' },
  { value: '🌐', label: '全网' },
  { value: '⚡', label: '效率' }
]

/** 检索文档类型（值与 c_ai_document.file_type 一致，后端保存期按同一白名单校验） */
export const KB_FILE_TYPE_OPTIONS = [
  { value: 'pdf', label: 'PDF' },
  { value: 'docx', label: 'Word' },
  { value: 'xlsx', label: 'Excel' },
  { value: 'pptx', label: 'PPT' },
  { value: 'url', label: '网页' },
  { value: 'txt', label: '纯文本' },
  { value: 'md', label: 'Markdown' },
  { value: 'csv', label: 'CSV' }
]
/** 最近更新（按文档更新时间；与后端 updatedWithinDays 同义） */
export const KB_UPDATED_OPTIONS = [
  { value: 7, label: '近 7 天' },
  { value: 30, label: '近 30 天' },
  { value: 90, label: '近 90 天' },
  { value: 365, label: '近一年' }
]

/** 资料范围三档（配置页的资料范围卡片） */
export const SCOPE_OPTIONS = [
  { value: 'all', label: '全部知识库', hint: '能检索所有资料' },
  { value: 'pick', label: '指定知识库', hint: '只查下面这几个' },
  { value: 'none', label: '不使用', hint: '仅凭提示词作答' }
]

/** 新建表单的空白值（字段口径与后端保存请求一一对应） */
export const blankAgentForm = () => ({
  name: '', description: '', systemPrompt: '', knowledgeBaseIds: [], knowledgeTags: [],
  // 检索文档条件：类型多选 + 最近更新天数（null=不限）；保存时合成 knowledgeFilter JSON
  knowledgeFileTypes: [], knowledgeUpdatedDays: null,
  isDefault: false,
  // 启停状态（0=启用 1=停用）：配置页的开关走独立的「立即生效」接口，不随保存提交
  disabled: 0,
  // 图标：''=默认展示（内置「问渠」用问渠品牌标，其余机器人）；'wenqu'=品牌标；emoji=表情
  icon: '', isBuiltin: 0,
  // 开关型：'' = 跟随系统默认 / '1' = 开启 / '0' = 关闭
  toolKnowledge: '', toolBuiltin: '', toolSkill: '', toolArtifact: '', toolMcp: '', toolWebsearch: '',
  toolBrowser: '',  // 浏览器操作（BROWSER 族）：''=跟随平台 tool.browser.enabled
  toolHttp: '',  // HTTP 工具集（数组，HttpToolsEditor 双向绑定；保存整包提交、后端归一+凭据加密）
  httpTools: [],
  toolWorkflow: '',  // 工作流工具集（数组，WorkflowToolsEditor 双向绑定；保存整包提交、后端归一校验）
  workflowTools: [],
  // 轮终回调（v2 对外能力第二批）：URL 明文；密钥不回显（callbackSecretSet 只表「已配置」）
  callbackUrl: '', callbackSecret: '', callbackSecretSet: false,
  memoryMode: '',  // ''=跟随用户级记忆 / '1'=专属 / '2'=叠加（对外能力第二批·agent 级记忆）
  // 深度执行（资源级二态）：1=开 0=关。平台级总闸已去掉，这一格是唯一判据。
  goalEnabled: 1,
  // 有副作用工具（沙盒/MCP）执行审批：''=跟随档位（默认） auto=自动执行 ask=执行前确认 off=禁用
  toolApprovalMode: '',
  // 权限档位：null=跟随平台默认档（standard）；可选项来自 /agent/permission-presets
  permissionPreset: null,
  // 工具黑名单：本轮要拿掉的具体工具名（多选，选项=能力名册全族）；空=不禁用
  toolDeny: [],
  // 单轮工具调用步数上限：null=跟随系统默认当前值（agent.maxToolSteps）；0=不限制
  maxToolSteps: null,
  // 多实例能力：模式（inherit/none/pick）+ 选「指定」时的具体项
  skillMode: 'inherit', skills: [],
  mcpMode: 'inherit', mcps: [],
  // 新增时必须给出默认值：save() 会直接读这两个字段，缺失会让整个保存动作抛错
  isSubagent: 0, subAgentIds: [],
  // 检索开关覆盖：只有「强制关」一种覆盖语义（重排=库绑了模型才重排，智能体只能关、不能开；
  // 阈值/权重/召回量归知识库，不在这里配）
  qpRerank: 'inherit'
})
