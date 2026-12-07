// @ts-check
// 模型供应商页的共享常量与口径（从 ProvidersPage.vue 抽出）：类型元数据、能力门控。
//
// 抽出理由：卡片/表格/两个模型弹窗/矩阵都要用同一份「类型中文名 + 颜色」与
// 「哪些类型才有图片理解/工具调用」，留在页面里时这些组件拿不到，只能各自抄一份。

/** 模型类型 → 中文名与标签色（全站模型选择器同一份口径） */
export const TYPE_META = {
  chat: { label: '聊天', color: 'blue' },
  vision: { label: '视觉', color: 'geekblue' },
  ocr: { label: 'OCR', color: 'volcano' },
  embedding: { label: '向量', color: 'purple' },
  rerank: { label: '重排', color: 'cyan' },
  audio: { label: '语音', color: 'orange' },
  omni: { label: '全模态', color: 'gold' },
  other: { label: '其他', color: 'default' }
}

/** 模型类型下拉（登记/编辑模型时用） */
export const TYPE_OPTIONS = [
  { label: '聊天', value: 'chat' },
  { label: '视觉', value: 'vision' },
  { label: 'OCR 专用', value: 'ocr' },
  { label: '向量', value: 'embedding' },
  { label: '重排', value: 'rerank' },
  { label: '语音', value: 'audio' },
  { label: '全模态', value: 'omni' },
  { label: '其他', value: 'other' }
]

/** 图片理解仅对话类类型有意义（向量/重排/OCR/语音没有图片理解可言），其余类型禁选并按自动保存 */
export const visionApplies = record => ['chat', 'vision', 'omni'].includes(record.modelType)
