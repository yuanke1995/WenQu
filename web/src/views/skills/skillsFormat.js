// @ts-check
// 技能页的展示口径与静态表（从 SkillsPage.vue 抽出）：来源/状态/排序选项、分类图标与色键、
// 卡面描述补全、7 天迷你趋势、相对时间、文件大小、新建模板库。
//
// 抽出理由：模板库与分类色键是「产品口径」（改了等于改了新人建技能的默认写法），
// 单独成文件才看得出它是内容资产而不是装饰。

import {
  CodeOutlined, FileTextOutlined, SkinOutlined, TableOutlined, ToolOutlined
} from '@ant-design/icons-vue'

export const SOURCE_LABEL = { user: '我的技能', builtin: '内置技能', workspace: '工作区技能' }

export const STATUS_OPTIONS = [
  { value: 'all', label: '全部' },
  { value: 'active', label: '生效中' },
  { value: 'disabled', label: '已停用' },
  { value: 'attention', label: '需关注' }
]
export const SOURCE_OPTIONS = [
  { value: 'all', label: '全部来源' },
  { value: 'user', label: '我的技能' },
  { value: 'builtin', label: '内置技能' },
  { value: 'workspace', label: '工作区技能' }
]
export const SORT_OPTIONS = [
  { value: 'lastUsed', label: '最近使用' },
  { value: 'mostUsed', label: '使用最多' },
  { value: 'updated', label: '最近更新' },
  { value: 'name', label: '名称' }
]

export const CAT_ICONS = {
  form: TableOutlined, doc: FileTextOutlined, code: CodeOutlined, design: SkinOutlined, general: ToolOutlined
}

export const catKey = s => {
  const c = (s && s.category) || ''
  if (c.includes('表单') || c.includes('表格')) return 'form'
  if (c.includes('文档') || c.includes('写作')) return 'doc'
  if (c.includes('代码') || c.includes('审查')) return 'code'
  if (c.includes('设计') || c.includes('走查')) return 'design'
  return 'general'
}
export const catIcon = s => CAT_ICONS[catKey(s)]

export const isZero = s => !s.disabled && (s.reads30d || 0) === 0
export const isAttention = s => isZero(s) || !s.description

export const pillCls = s => (s.disabled ? 'muted' : 'ok')
export const pillText = s => (s.disabled ? '我停用了' : '生效中')

/** 描述短（<40 字）时续显正文首段摘录，把卡面描述区填到至少两行；hover title 仍是完整描述 */
export const descText = s => {
  const d = s.description || ''
  if (!d) return '（未填描述：模型不会主动读取它）'
  if (d.length >= 40 || !s.bodyExcerpt) return d
  return d + ' ' + s.bodyExcerpt
}

/** 7 天迷你趋势：series7d 旧→新；全 0 不画（返回空串） */
export const sparkPoints = s => {
  const arr = Array.isArray(s.series7d) ? s.series7d : []
  if (!arr.length || !arr.some(v => v > 0)) return ''
  const max = Math.max(...arr, 1)
  return arr.map((v, i) => `${(i * 64 / (arr.length - 1)).toFixed(1)},${(16 - (v / max) * 12).toFixed(1)}`).join(' ')
}

export const sourceLabel = s => SOURCE_LABEL[s] || s || '技能'

export const fmtSize = n => {
  if (!n) return ''
  if (n >= 1024 * 1024) return (n / 1024 / 1024).toFixed(1) + 'MB'
  if (n >= 1024) return Math.round(n / 1024) + 'KB'
  return n + 'B'
}

export const relTime = ts => {
  if (!ts) return '从未'
  const m = Math.floor((Date.now() - ts) / 60000)
  if (m < 1) return '刚刚'
  if (m < 60) return m + ' 分钟前'
  const h = Math.floor(m / 60)
  if (h < 24) return h + ' 小时前'
  const d = Math.floor(h / 24)
  if (d < 30) return d + ' 天前'
  return Math.floor(d / 30) + ' 个月前'
}

export const errText = e => (e && e.message) || String(e)

export const CATEGORY_OPTIONS = ['表单表格', '文档写作', '代码审查', '设计走查', '检索问答', '回答规范', '通用']
  .map(v => ({ value: v, label: v }))

export const CAT_PICKS = [
  { key: 'form', category: '表单表格' },
  { key: 'doc', category: '文档写作' },
  { key: 'code', category: '代码审查' },
  { key: 'design', category: '设计走查' },
  { key: 'general', category: '通用' }
]

/** 新建模板库：每份都是「步骤骨架 + 输出格式 + 禁忌」三段式，是技能正文的推荐写法 */
export const TEMPLATES = [
  { key: 'form', icon: 'form', label: '表单录入', category: '表单表格', desc: '字段清单、校验规则、子表分轮建', meta: '步骤骨架', body:
    '# 做法\n\n1. 先明确场景与字段清单：字段名、类型、必填、校验规则。\n2. 有子表（一行对多条）时：先建主表，第二轮再追加子表。\n3. 几十个字段的大表分轮建，每轮 ≤ 15 个字段。\n4. 输出：表格形态，字段说明列全。\n\n# 禁忌\n\n- 不要一轮塞进全部字段。\n- 不要猜字段类型；拿不准先问。' },
  { key: 'doc', icon: 'doc', label: '文档写作', category: '文档写作', desc: '场景→结构→再搭骨架的写法约定', meta: '步骤骨架', body:
    '# 做法\n\n1. 先明确读者与场景：给谁看、解决什么问题。\n2. 再定结构：章节提纲，每节一句话目标。\n3. 然后搭骨架：标题、段落、示例，再填内容。\n4. 输出：Markdown，标题层级不跳级。\n\n# 禁忌\n\n- 不要堆功能不写场景。\n- 接口文档不要缺请求/响应示例。' },
  { key: 'code', icon: 'code', label: '代码审查', category: '代码审查', desc: '安全、健壮性、可读性三清单', meta: '分栈清单', body:
    '# 做法\n\n按三张清单逐项核对，只报可操作、可复现的问题：\n\n1. 安全：注入、越权边界、密钥泄漏、未校验输入。\n2. 健壮：异常处理、空值与边界、并发与重试。\n3. 可读：命名、函数长度、重复逻辑、缺测试。\n\n# 输出格式\n\n- 按文件与行号列问题：现象、影响、建议修法。\n- 纯风格偏好不写成问题。' },
  { key: 'general', icon: 'general', label: '数据排查', category: '通用', desc: '状态→模块→报错路径定位法', meta: '步骤骨架', body:
    '# 做法\n\n1. 先确认现象：时间、人物、期望与实际的差。\n2. 沿状态定位：状态机、数据状态、缓存一致性。\n3. 沿模块定位：数据经过哪些服务/表/任务。\n4. 沿报错定位：日志、堆栈、上游调用链。\n5. 给结论：根因、影响面、修复动作。\n\n# 禁忌\n\n- 没证据不要先改线上数据。' },
  { key: 'design', icon: 'design', label: '设计走查', category: '设计走查', desc: '一致性、可达性、状态反馈核对', meta: '清单骨架', body:
    '# 做法\n\n评审设计稿按清单逐项核对：\n\n1. 布局一致性：间距、对齐、同类组件复用。\n2. 状态完整：默认/悬停/按下/禁用/加载/错误/空态。\n3. 可达性：对比度、点击热区、文字截断。\n4. 边界情况：超长文案、小屏、弱网。\n\n# 输出格式\n\n- 问题按严重度列：阻塞 / 建议改 / 可选。' },
  { key: 'blank', icon: 'general', label: '空白自定义', category: '通用', desc: '只给骨架，自由发挥', meta: '自由发挥', body:
    '# 做法\n\n1. \n2. \n\n# 输出格式\n\n\n\n# 禁忌\n\n' }
]

/** 触发词质量即时提示：含引号或场景词 ≥2 判「优」；太短/太单调警 */
export function descHintOf(description) {
  const d = (description || '').trim()
  if (!d) return { cls: '', text: '一句话说明什么场景用它；模型先看这句，决定要不要读正文。' }
  const quoted = /[「」『』“”"']/.test(d)
  const tokens = d.split(/[，,、；;/／\s。]+/).filter(t => t.length >= 2)
  if (quoted || tokens.length >= 2) return { cls: 'ok', text: `含 ${Math.max(tokens.length, 2)} 个场景触发词，判断质量：优` }
  if (d.length < 15) return { cls: 'warn', text: '描述太短，模型可能判断不出何时该读取它' }
  return { cls: 'warn', text: '建议用 / 或、分隔多个场景触发词，提高命中率' }
}
