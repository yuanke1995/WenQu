// @ts-check
// 技能页「列表与筛选」域（从 SkillsPage.vue 抽出）：拉列表与汇总、关键词/来源/分类过滤、
// 状态筛选与排序、统计条下钻、批量选择与批量动作。
//
// 抽出理由：约 220 行，只关心「这一页显示哪些技能、批量改什么」；与新建/安装/编辑无关。

import { ref, computed } from 'vue'
import { message } from 'ant-design-vue'
import { listSkills, batchSkills } from '../../api'
import { useBatchSelect } from '../../utils/useBatchSelect'
import { isZero, isAttention, errText } from './skillsFormat'

/**
 * @param {object} deps
 * @param {any} deps.drawerOpen 详情抽屉开关（列表刷新时要同步当前行）
 * @param {any} deps.drawerSkill 当前抽屉技能
 */
export function useSkillsList({ drawerOpen, drawerSkill }) {
  const skills = ref([])
  const summary = ref({ total: 0, active: 0, reads30dTotal: 0, zeroCall: 0, missingDesc: 0 })
  const limits = ref({})
  const loading = ref(false)
  const keyword = ref('')
  const status = ref('all')
  const category = ref('all')
  const source = ref('all')
  const sortBy = ref('lastUsed')

  const load = async () => {
    loading.value = true
    try {
      const r = await listSkills()
      if (!r || !r.success) throw new Error((r && r.msg) || '读取失败')
      skills.value = Array.isArray(r.data?.skills) ? r.data.skills : []
      summary.value = r.data?.summary || {
        total: skills.value.length,
        active: skills.value.filter(s => !s.disabled).length,
        reads30dTotal: skills.value.reduce((n, s) => n + (s.reads30d || 0), 0),
        zeroCall: skills.value.filter(isZero).length,
        missingDesc: skills.value.filter(s => !s.description).length
      }
      limits.value = r.data?.limits || {}
      // 抽屉打开时同步刷新对应行（开关/编辑/批量后状态与统计跟着变）
      if (drawerOpen.value && drawerSkill.value) {
        const cur = skills.value.find(s => s.name === drawerSkill.value.name && s.source === drawerSkill.value.source)
        if (cur) drawerSkill.value = cur
      }
    } catch (e) {
      message.error('加载技能失败：' + errText(e))
    } finally {
      loading.value = false
    }
  }

  /** 关键词/来源/分类先过滤（状态计数与分段共用），状态与排序最后 */
  const baseList = computed(() => {
    const k = keyword.value.trim().toLowerCase()
    let list = skills.value
    if (k) list = list.filter(s =>
      (s.name || '').toLowerCase().includes(k) ||
      (s.description || '').toLowerCase().includes(k) ||
      (s.category || '').toLowerCase().includes(k))
    if (source.value !== 'all') list = list.filter(s => s.source === source.value)
    if (category.value !== 'all') list = list.filter(s => (s.category || '通用') === category.value)
    return list
  })
  const statusCounts = computed(() => {
    const l = baseList.value
    return {
      all: l.length,
      active: l.filter(s => !s.disabled).length,
      disabled: l.filter(s => s.disabled).length,
      attention: l.filter(isAttention).length
    }
  })
  const categoryChips = computed(() => {
    const m = new Map()
    skills.value.forEach(s => {
      const c = s.category || '通用'
      m.set(c, (m.get(c) || 0) + 1)
    })
    return [...m.entries()].sort((a, b) => b[1] - a[1]).map(([name]) => ({ name }))
  })
  const sorted = computed(() => {
    let list = baseList.value
    const st = status.value
    if (st === 'active') list = list.filter(s => !s.disabled)
    else if (st === 'disabled') list = list.filter(s => s.disabled)
    else if (st === 'attention') list = list.filter(isAttention)
    else if (st === 'zero') list = list.filter(isZero)
    else if (st === 'missing') list = list.filter(s => !s.description)
    const arr = [...list]
    const by = sortBy.value
    if (by === 'lastUsed') arr.sort((a, b) => (b.lastUsedAt || 0) - (a.lastUsedAt || 0) || (b.reads30d || 0) - (a.reads30d || 0))
    else if (by === 'mostUsed') arr.sort((a, b) => (b.reads30d || 0) - (a.reads30d || 0) || (b.lastUsedAt || 0) - (a.lastUsedAt || 0))
    else if (by === 'updated') arr.sort((a, b) => (b.updatedAt || 0) - (a.updatedAt || 0))
    else arr.sort((a, b) => (a.name || '').localeCompare(b.name || '', 'zh'))
    return arr
  })

  const setStatFilter = f => {
    if (f === 'all') status.value = 'all'
    else if (f === 'active') status.value = 'active'
    else if (f === 'sortMost') sortBy.value = 'mostUsed'
    else if (f === 'zero') status.value = 'zero'
    else if (f === 'missing') status.value = 'missing'
  }
  const clearFilters = () => {
    keyword.value = ''
    status.value = 'all'
    category.value = 'all'
    source.value = 'all'
  }

  /* ==================== 批量操作 ==================== */
  // 技能的「身份」是 来源+名称（同名技能在不同来源下是两条），故以该复合键勾选
  const batching = ref(false)
  const skillKey = s => `${s.source}::${s.name}`
  // 键 ↔ 技能对象并行维护：批量接口只收名称，但名称可能自带 '::'，不能靠拆键还原
  const selectedSkills = ref([])
  const batch = useBatchSelect(computed(() => sorted.value || []), { keyOf: skillKey })
  const { batchMode, selected, toggleBatchMode } = batch
  // 模板传的是技能对象而不是键，这里包一层，避免模板里到处拼 key
  const isSelected = s => batch.isSelected(skillKey(s))
  const toggleSelect = s => {
    const k = skillKey(s)
    const had = batch.isSelected(k)
    batch.toggleSelect(k)
    selectedSkills.value = had
      ? selectedSkills.value.filter(x => skillKey(x) !== k)
      : [...selectedSkills.value, s]
  }
  const exitBatch = () => {
    batch.exitBatch()
    selectedSkills.value = []
  }
  /** 批量接口只收名称；保留来源相同、名称也相同的两条（它们本就是不同技能） */
  const selectedNames = () => selectedSkills.value.map(s => s.name)
  const runBatch = async action => {
    if (!selected.value.length) return
    batching.value = true
    try {
      const r = await batchSkills({ names: selectedNames(), action })
      if (!r || !r.success) throw new Error((r && r.msg) || '批量操作失败')
      const ok = r.data?.ok || 0
      const failed = r.data?.failed || 0
      const fails = (r.data?.results || []).filter(x => !x.ok)
      const verb = action === 'disable' ? '停用' : action === 'enable' ? '启用' : '删除'
      if (failed) message.warning(`批量${verb}：成功 ${ok}，失败 ${failed}：` + fails.slice(0, 3).map(f => f.name + (f.msg ? `（${f.msg}）` : '')).join('、'))
      else message.success(`已${verb} ${ok} 个技能`)
      selected.value = []
      selectedSkills.value = []
      await load()
    } catch (e) {
      message.error('批量操作失败：' + errText(e))
    } finally {
      batching.value = false
    }
  }

  return {
    skills, summary, limits, loading, keyword, status, category, source, sortBy,
    load, baseList, statusCounts, categoryChips, sorted, setStatFilter, clearFilters,
    batching, batchMode, selected, toggleBatchMode, isSelected, toggleSelect, exitBatch, runBatch
  }
}
