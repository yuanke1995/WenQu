// @ts-check
// 数据看板「总览」域的派生指标（从 DashboardPage.vue 抽出）：健康度评分、四张指标卡（含环比与 sparkline）、
// 命中构成、待办队列、体检指标。
//
// 抽出理由：这一域全是「从 summary 派生」的纯计算，与页签状态/加载逻辑无关；
// 摊在 800 行的页面里时，改一个权重要在模板与其它三个页签之间翻找。

import { computed } from 'vue'
import { accentColor, fmtInt, deltaText, deltaClass, sparkOf } from './dashboardFormat'

/**
 * @param {object} deps
 * @param {any} deps.summary 总览数据（ref）
 * @param {any} deps.compare 是否对比上期（ref）
 * @param {any} deps.fb 反馈汇总（ref）
 */
export function useOverviewDomain({ summary, compare, fb }) {
  /** 体检分（正常 100 / 下滑 45 / 异常 50 / 未跑 80） */
  const checkupPart = () => ({ ok: 100, decline: 45, error: 50 }[healthOf(summary.value).parts?.checkup] ?? 80)

  function scoreOf(hitRate, citationRate, likeRate, part = 80) {
    const like = likeRate == null ? 88 : Number(likeRate)
    return Math.round((Number(hitRate) * 0.4 + Number(citationRate) * 0.2 + like * 0.3 + part * 0.1) * 10) / 10
  }

  const health = computed(() => healthOf(summary.value))

  const healthDelta = computed(() => {
    const p = summary.value.prev
    if (!p) return null
    const parts = health.value.parts || {}
    if (parts.hitRate == null) return null
    // 体检是「最近一次」的全局状态，不属于某个时间窗：两期用同一个体检分，delta 才只反映质量变化。
    // 两期都按同一公式现算（后端给的本期 score 也来自这套权重，这里只为补齐上期值）。
    const cur = scoreOf(parts.hitRate, parts.citationRate, parts.likeRate, checkupPart())
    const prev = scoreOf(100 - Number(p.noHitRate || 0), p.citationRate, p.feedback?.likeRate, checkupPart())
    return Math.round((cur - prev) * 10) / 10
  })

  const metrics = computed(() => buildMetrics({
    s: summary.value,
    likeRate: fb.value.likeRate,
    likes: fb.value.likes,
    dislikes: fb.value.dislikes,
    compare: compare.value
  }))

  return { health, healthDelta, metrics, scoreOf, checkupPart }
}

/** 趋势序列 → 比率序列（like 直接取 likeRate；其余按 total 折算成百分比） */
function rateSeries(trend, key, part) {
  return trend.map(t => {
    if (key === 'like') return t.likeRate == null ? null : Number(t.likeRate)
    const total = Number(t.total) || 0
    return total ? Math.round(Number(t[part] || 0) / total * 1000) / 10 : null
  })
}

/** 健康度缺省值（后端没给时按「暂无数据」渲染） */
function healthOf(summary) {
  return summary.health || { score: 0, status: 'empty', parts: {} }
}

/** 四张指标卡：逐张构造（字段各不相同，抽象成同一模板只会更难读） */
function buildMetrics({ s, likeRate, likes, dislikes, compare }) {
  const p = s.prev || null
  const trend = s.trend || []
  return [
    totalCard(s, p, trend, compare),
    noHitCard(s, p, trend, compare),
    citeCard(s, p, trend, compare),
    likeCard({ likeRate, likes, dislikes }, p, trend, compare)
  ]
}

function totalCard(s, p, trend, compare) {
  return {
    key: 'total', label: '问答总数', value: fmtInt(s.total), unit: '',
    deltaText: deltaText(p?.total, s.total, false, compare),
    deltaClass: deltaClass(p?.total, s.total, false, true, compare),
    hint: p ? '上期 ' + fmtInt(p.total) : '全部时间',
    color: accentColor(), ...sparkOf(trend.map(t => Number(t.total) || 0))
  }
}

function noHitCard(s, p, trend, compare) {
  return {
    key: 'nohit', label: '无命中率', value: Number(s.noHitRate || 0).toFixed(1), unit: '%',
    deltaText: deltaText(p?.noHitRate, s.noHitRate, true, compare),
    deltaClass: deltaClass(p?.noHitRate, s.noHitRate, true, false, compare),
    hint: p ? '上期 ' + Number(p.noHitRate || 0).toFixed(1) + '%' : '越低越好',
    color: '#3b8f4e', ...sparkOf(rateSeries(trend, 'nohit', 'noHit'))
  }
}

function citeCard(s, p, trend, compare) {
  return {
    key: 'cite', label: '有引用标注', value: Number(s.citationRate || 0).toFixed(1), unit: '%',
    deltaText: deltaText(p?.citationRate, s.citationRate, true, compare),
    deltaClass: deltaClass(p?.citationRate, s.citationRate, true, true, compare),
    hint: p ? '上期 ' + Number(p.citationRate || 0).toFixed(1) + '%' : '越高越好',
    color: accentColor(), ...sparkOf(rateSeries(trend, 'cite', 'cited'))
  }
}

function likeCard(fb, p, trend, compare) {
  return {
    key: 'like', label: '反馈满意率', value: fb.likeRate == null ? '—' : Number(fb.likeRate).toFixed(1),
    unit: fb.likeRate == null ? '' : '%',
    deltaText: deltaText(p?.feedback?.likeRate, fb.likeRate, true, compare),
    deltaClass: deltaClass(p?.feedback?.likeRate, fb.likeRate, true, true, compare),
    hint: `👍 ${fb.likes || 0} · 👎 ${fb.dislikes || 0}`,
    color: '#3b8f4e', ...sparkOf(rateSeries(trend, 'like', 'likeRate'))
  }
}
