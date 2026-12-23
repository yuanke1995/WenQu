// @ts-check
// 聊天页外壳的纯判据：输入框 chip 键与描述、占位文案、锚点文案、右栏开合、
// 全局键盘意图、浮层命中与列表映射。响应式状态与副作用在 useChatChrome.js。

export const GOAL_KEY = 'goal'
export const TEAM_KEY = 'team'
export const PLAN_KEY = 'plan'
export const OVERLAY_ROOT_CLASSES = ['ant-modal-root', 'ant-dropdown']
export const MENTION_TIP = {
  kb: '本轮检索收窄到该知识库',
  agent: '本轮会强制咨询这位助手：它带着自己的知识库查一遍，回答仍由当前助手汇总',
  doc: '该文档内容直接带入本轮上下文'
}

export const fileKeyOf = f => f?.chipKey || ''
export const imgKeyOf = p => p?.chipKey || ''
export const menKeyOf = m => `m:${m.type}:${m.id}`
export const skillKeyOf = n => `s:${n}`
export const histKeyOf = h => `h:${h.messageId}`

/** 本轮引用反馈要回填的问题：向上找最近一条用户提问，没有则空串。 */
export const questionForIndex = (list, i) => {
  const msgs = list || []
  for (let j = i - 1; j >= 0; j--) {
    const m = msgs[j]
    if (m && m.role === 'user' && m.content) return m.content
  }
  return ''
}

/** 右栏「过程」卡取最近一条 AI 消息，含跑轮中 loading 的那条。 */
export const processMsgOf = list => {
  const msgs = list || []
  for (let i = msgs.length - 1; i >= 0; i--) if (msgs[i].role === 'ai') return msgs[i]
  return null
}

/** 主输入框占位文案：生成中的插话、目标待发、窄屏不提示 Enter/Shift+Enter。 */
/** @param {{loading?: any, goalTurnStreaming?: any, goalArmed?: any, hasSessionGoal?: any, isNarrow?: any}} ctx 输入卡状态 */
export const composerPlaceholderOf = ({ loading, goalTurnStreaming, goalArmed, hasSessionGoal }) => {
  if (loading) {
    if (goalTurnStreaming) return '插话：先回答你这句，目标随后自动继续'
    return '补一句方向（Enter 立刻插进本轮）'
  }
  if (goalArmed && !hasSessionGoal) return '写下目标，回车开始（助手会自己接着往下推进）'
  // 快捷键与 @ / # 用法下沉到输入卡下方那一行；placeholder 只留一句「问点什么」
  return '问点什么…'
}

/** 右栏锚点预览卡两行：问题截一行、回答摘录；截断口径由调用方注入。
 * @param {any} a
 * @param {(s: string, max?: number) => string} [oneLine]
 */
export const anchorQOf = (a, oneLine = (s => s)) => oneLine(a.q, 64) || '（随行图片 / 附件提问）'
/** @param {any} a
 * @param {(s: string, max?: number) => string} [oneLine]
 */
export const anchorAOf = (a, oneLine = (s => s)) =>
  a.loading ? '回答生成中…' : (a.hasAi ? oneLine(a.a, 120) : '')

/** 右栏是否展开：窄屏一律收起，宽屏按存储位。 */
export const panelOpenOf = (isNarrow, stored) => !isNarrow && !!stored
/** 未显式关过右栏、且视口够宽时默认展开。 */
export const panelStoredOf = (raw, innerWidth) => raw !== '0' && innerWidth > 1200

/** 事件路径命中挂在 body 上的浮层：这些层自己吃掉的那一下不算点了别处。 */
export const hitsOverlayPath = (path, classes = OVERLAY_ROOT_CLASSES) =>
  (path || []).some(n => n.classList && classes.some(c => n.classList.contains(c)))

/** 事件路径命中面板/输入卡/行内编辑区：这些都算点在面板内，不收起。 */
export const inPanelPath = path => (path || []).some(n => n && n.classList
  && (n.classList.contains('mention-panel') || n.classList.contains('ci-box')
      || n.classList.contains('msg-inline-edit')))

/** 全局 Esc 意图：输入法组合与灯箱方向键放行；生成中两段式停止，空闲时清输入或失焦。 */
export const globalKeydownIntent = (e, { loading, previewOpen, escArmed, composerFocused, hasText }) => {
  if (e.isComposing || e.keyCode === 229) return 'ignore'
  if (previewOpen && ['Escape', 'ArrowLeft', 'ArrowRight'].includes(e.key)) return 'ignore'
  if (e.key !== 'Escape') return 'ignore'
  if (loading) return escArmed ? 'stop' : 'arm'
  if (!composerFocused) return 'ignore'
  return hasText ? 'clear' : 'blur'
}

/** 数组里应有的 chip 键集合（集合语义，顺序由编辑区自己保持）。 */
export const desiredChipKeys = ({ goalModeOn, goalArmed, hasSessionGoal, teamEnabled, planModeOn,
                                 files = [], images = [], mentions = [], skills = [], histRefs = [] }) => [
  ...(goalModeOn && goalArmed && !hasSessionGoal ? [GOAL_KEY] : []),
  ...(teamEnabled ? [TEAM_KEY] : []),
  ...(planModeOn ? [PLAN_KEY] : []),
  ...files.map(fileKeyOf),
  ...images.map(imgKeyOf),
  ...mentions.map(menKeyOf),
  ...skills.map(skillKeyOf),
  ...histRefs.map(histKeyOf)
].filter(Boolean)

const goalChipDescriptor = () => ({
  kind: 'goal', icon: 'aim', name: '目标', head: true,
  title: '目标：写下任务，回车开始（跨轮自动推进，直到完成）',
  delTitle: '退出目标'
})

const teamChipDescriptor = () => ({
  kind: 'team', icon: 'agent', name: '智能体团队', head: true,
  title: '当前会话已开启智能体团队（删除即关闭）',
  delTitle: '关闭智能体团队'
})

const planChipDescriptor = () => ({
  kind: 'plan', icon: 'plan', name: '计划', head: true,
  title: '计划模式：这一轮先产出执行计划，等你批准或修改后才开始回答（发出去就取消，下一轮要用再开）',
  delTitle: '关闭计划模式'
})

const MODE_CHIP_DESCRIPTORS = {
  [GOAL_KEY]: goalChipDescriptor,
  [TEAM_KEY]: teamChipDescriptor,
  [PLAN_KEY]: planChipDescriptor
}

const fileChipDescriptor = (key, files, { isPastedText, pasteTitle, pasteSub, fmtSize }) => {
  const f = files.find(x => fileKeyOf(x) === key)
  if (!f) return null
  const paste = isPastedText(f)
  return {
    kind: 'file', icon: 'file', paste,
    name: paste ? pasteTitle(f.name) : f.name,
    sub: paste ? pasteSub(f) : (f.uploading ? '上传中…' : (f.error ? '上传失败' : fmtSize(f.size))),
    state: f.uploading ? 'uploading' : (f.error ? 'err' : (f.expired ? 'expired' : '')),
    title: f.error || (paste ? '点击查看粘贴的全文' : f.name),
    delTitle: '移除该附件',
    fileId: f.fileId || '', mime: f.mime || '', size: f.size || 0
  }
}

const imageChipDescriptor = (key, images) => {
  const p = images.find(x => imgKeyOf(x) === key)
  if (!p) return null
  return { kind: 'img', icon: 'img', name: '', thumb: p.dataUrl,
           title: '待发送图片（悬浮可看大图）', delTitle: '移除该图片' }
}

const mentionChipDescriptor = (key, mentions) => {
  const mm = mentions.find(x => menKeyOf(x) === key)
  if (!mm) return null
  return {
    kind: 'mention', mod: mm.type, icon: mm.type === 'doc' ? 'mention' : mm.type,
    name: mm.name || mm.id,
    title: MENTION_TIP[mm.type] || '该引用只对本轮生效', delTitle: '移除该引用',
    mtype: mm.type, id: mm.id
  }
}

const skillChipDescriptor = (key, skills) => {
  const n = key.slice(2)
  if (!skills.includes(n)) return null
  return { kind: 'skill', name: n, avatar: n.slice(0, 1),
           title: '本轮带上这个技能', delTitle: '移除该技能' }
}

const histChipDescriptor = (key, histRefs, histChipLabel) => {
  const h = histRefs.find(x => histKeyOf(x) === key)
  if (!h) return null
  return {
    kind: 'hist', icon: 'hist', name: histChipLabel(h) || h.messageId,
    title: '作为本轮上下文带给模型', delTitle: '移除该引用', messageId: h.messageId
  }
}

/** key → 画一颗 chip 所需的全部信息；随行数组与格式化口径以参数注入。 */
export const chipDescriptorOf = (key, state, deps = {}) => {
  const { isPastedText = () => false, pasteTitle = (n => n), pasteSub = () => '',
          fmtSize = () => '', histChipLabel = () => '' } = deps
  const { files = [], images = [], mentions = [], skills = [], histRefs = [] } = state
  if (!key) return null
  if (MODE_CHIP_DESCRIPTORS[key]) return MODE_CHIP_DESCRIPTORS[key]()
  if (/^f\d+$/.test(key)) {
    return fileChipDescriptor(key, files, { isPastedText, pasteTitle, pasteSub, fmtSize })
  }
  if (/^p\d+$/.test(key)) return imageChipDescriptor(key, images)
  if (key.startsWith('m:')) return mentionChipDescriptor(key, mentions)
  if (key.startsWith('s:')) return skillChipDescriptor(key, skills)
  if (key.startsWith('h:')) return histChipDescriptor(key, histRefs, histChipLabel)
  return null
}

/** DOM 报回顺序 → 需要剪掉的键；目标模式 / 团队 / 计划 chip 被删即退出对应模式。 */
export const prunedChipKeys = (keys, inlineKeys) => {
  const keep = new Set(keys)
  const removed = (inlineKeys || []).filter(k => !keep.has(k))
  return {
    removed,
    goalOff: removed.includes(GOAL_KEY),
    teamOff: removed.includes(TEAM_KEY),
    planOff: removed.includes(PLAN_KEY)
  }
}
