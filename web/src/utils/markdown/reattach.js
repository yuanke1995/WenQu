// @ts-check
// 图表节点的搬回（从 utils/markdown.js 抽出）：流式期间每帧把已画好的 canvas 搬回新容器。
//
// 抽出理由：只依赖 echarts 运行时缓存与卡头挂载，是独立的一件小事；放在绘制层里会让
// 「画」与「搬」混成一团。

import { adoptEChartHost } from './echartsPaint'
import { getEcharts, ecNodeCache } from './runtime'
import { mountChartHead } from './chartCard'

/**
 * 同步把已画好的图表搬回**当前**容器——流式期间每帧都要调一次，否则图表会闪。
 *
 * <p>为什么画图那套幂等不够：v-html 每 120ms 换掉整棵正文，图表容器随之变成空节点；
 * 而补画走 300ms 节流。中间这段窗口里图表根本不在屏上，用户看到的就是「图一闪一闪」
 * ——canvas 自始至终只有一个，说明闪的不是重画，是**离场**。
 *
 * <p>所以搬回必须和 DOM 更新在同一个任务里（渲染后、浏览器绘制前）做完，绘制时才带着图出场；
 * 顺带写上 data-done，节流那一拍再跑到时直接跳过，不会再 init 一遍。
 */
export const reattachCharts = root => {
  if (!root || !getEcharts() || !ecNodeCache.size) return
  for (const el of root.querySelectorAll('.md-diagram[data-md-echart]')) {
    if (el.dataset.done) continue
    const srcPre = el.querySelector('.md-diagram-src-code')
    const code = srcPre?.querySelector('code')?.textContent || ''
    if (!code) continue
    const host = ecNodeCache.get(code)
    // 只搬「已离场」的宿主：还在别的容器里连着（同一份源码画了两处）就不抢，交给补画那拍处理
    if (!host || host.dataset.ecCode !== code || host.isConnected) continue
    if (!getEcharts().getInstanceByDom(host)) { ecNodeCache.delete(code); continue }
    adoptEChartHost(el, host, code, srcPre, mountChartHead)
  }
}
