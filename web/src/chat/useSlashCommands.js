// @ts-check
// 服务端斜杠命令：目录拉取（按是否有会话缓存）、执行、effects 分发与发送前 inline 拦截。
// 本地命令（/deep、/compact、导出、新建会话）仍由 useCommandPanels 的本地表承担，
// 这里只消费服务端目录并把结果转成面板命令 / toast 语义。

import { ref, watch } from 'vue'
import { parseSlashLine, matchSlashCommand, serverCommandShape } from './slashCatalog.js'

const ICON_KEY = { team: 'RobotOutlined' }
const FALLBACK_ICON = 'ThunderboltOutlined'

/**
 * @param {any} ctx 注入：api(listSlashCommands/executeSlashCommand 可选)、sessionId、loading、
 *                   notify、icons、onTeamRefresh(效果键 team)
 */
export const useSlashCommands = (ctx = {}) => {
  const notify = ctx.notify || { info() {}, success() {}, error() {} }
  const icons = ctx.icons || {}
  const api = ctx.api || {}
  const sessionId = () => String((typeof ctx.sessionId === 'function' ? ctx.sessionId() : ctx.sessionId) || '')
  const isLoading = () => !!(typeof ctx.loading === 'function' ? ctx.loading() : ctx.loading)
  const busy = ref(false)
  const serverCommands = ref([])
  let lastKey = ''
  let pending = null

  const iconOf = key => icons[ICON_KEY[key] || key] || icons[FALLBACK_ICON] || null

  /** effects 约定键：team=true → 强刷团队状态（面板按钮与命令同一份数据源）。 */
  const applyEffects = (effects, sid) => {
    if (!effects || typeof effects !== 'object') return
    if (effects.team && typeof ctx.onTeamRefresh === 'function') ctx.onTeamRefresh(sid || sessionId())
  }

  const runServer = async (name, args) => {
    if (busy.value) return
    const sid = sessionId()
    const line = '/' + name + (args ? ' ' + args : '')
    busy.value = true
    try {
      const r = await api.executeSlashCommand(sid, line)
      const kind = r && r.kind
      const text = (r && r.text) || ''
      const effects = r && r.effects && typeof r.effects === 'object' ? r.effects : {}
      const hasEffects = Object.keys(effects).length > 0
      if (kind === 'error') notify.error(text || '命令执行失败')
      // 有 effects 的命令（如 /team 出 chip）靠界面状态本身就是反馈，成功不再另弹 toast
      else if (kind === 'success') { if (!hasEffects) notify.success(text || '已执行') }
      else if (text) notify.info(text)
      applyEffects(effects, sid)
    } catch (e) {
      notify.error((e && e.message) || '命令执行失败')
    } finally {
      busy.value = false
    }
  }

  const toPanelCommand = vo => ({
    ...serverCommandShape(vo),
    icon: iconOf(vo && vo.icon),
    run: args => runServer(vo.name, args)
  })

  /** 拉目录：有无会话两种目录各缓存一次；失败静默降级为仅本地命令，下次切换可重试。 */
  const load = sid => {
    const key = sid ? 'has-session' : 'no-session'
    if (key === lastKey) return pending || Promise.resolve(serverCommands.value)
    if (pending) return pending
    if (typeof api.listSlashCommands !== 'function') return Promise.resolve(serverCommands.value)
    pending = api.listSlashCommands(sid)
      .then(list => {
        serverCommands.value = (Array.isArray(list) ? list : [])
          .filter(vo => vo && vo.name)
          .map(toPanelCommand)
        lastKey = key
      })
      .catch(() => { /* 目录拉取失败：保留本地命令可用 */ })
      .finally(() => { pending = null })
    return pending
  }

  watch(() => (sessionId() ? 1 : 0), () => { load(sessionId()) }, { immediate: true })

  /** 发送前拦截：命中服务端命令则执行并返回 true（调用方清空输入框）；未命中原样发问。 */
  const tryRunInline = text => {
    const parsed = parseSlashLine(text)
    if (!parsed) return false
    const hit = matchSlashCommand(parsed, serverCommands.value)
    if (!hit) return false
    if (isLoading()) {
      notify.info('生成中，请等这轮回答结束后再执行')
      return true
    }
    runServer(hit.cmd, parsed.args)
    return true
  }

  return { serverCommands, busy, load, tryRunInline }
}
