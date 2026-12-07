// @ts-check
// 知识图谱弹窗的展示口径（从 KnowledgeGraphModal.vue 抽出）：实体类型与配色、类型归一。
//
// 抽出理由：类型白名单与后端抽取 prompt 同口径（改了这里等于改了抽取语义），
// 单独成文件才看得出它是契约；颜色只做视觉区分，不表达优先级。

/** 实体类型：与后端抽取 prompt/白名单同口径 */
export const ENTITY_TYPE_ORDER = ['人物', '机构', '法规', '概念', '产品', '地点', '时间', '其他']

const TYPE_COLORS = {
  人物: '#7c5cd6', 机构: '#2e6be6', 法规: '#c77c14', 概念: '#0f8a8a',
  产品: '#3b8f4e', 地点: '#c2477d', 时间: '#8fa3bf', 其他: '#a8b6c8'
}

export const typeColor = t => TYPE_COLORS[t] || TYPE_COLORS['其他']

/** 未知类型一律归「其他」（后端可能给出新类型名，不能让节点没颜色） */
export const typeOf = n => (TYPE_COLORS[n.type] ? n.type : '其他')

export const GRAPH_VIEWS = [
  { label: '图视图', value: 'graph' },
  { label: '列表', value: 'list' }
]

/**
 * 右栏视图：按来源文档 / 按关系类型 聚合（服务端算好分组），全部=原平铺卡。
 * 默认「按来源文档」——谓词由模型自由抽取、天然发散（实测同库 381 个谓词、六成只出现一次），
 * 拿它当分组轴会把「属于/属性/属性为」拆成多组；来源文档是确定的结构维度。
 */
export const DETAIL_VIEWS = [
  { key: 'doc', label: '按来源文档' },
  { key: 'predicate', label: '按关系类型' },
  { key: 'all', label: '全部' }
]

export const tripleCols = [
  { title: '主体', dataIndex: 'subject', key: 'subject', width: 150, ellipsis: true },
  { title: '关系', dataIndex: 'predicate', key: 'predicate', width: 90 },
  // 客体是最长的一列，吃掉剩余弹性宽度；来源文档基本是同名文件，固定宽即可
  { title: '客体', dataIndex: 'object', key: 'object', ellipsis: true },
  { title: '来源文档', dataIndex: 'doc', key: 'doc', width: 180, ellipsis: true }
]
