// @ts-check
// 思考档位状态：按模型的开关/强度记忆（localStorage 立即可用 + 登录后的服务端记忆）、
// 可选项与最终下发参数。悬浮面板、移动端模型面板与发送链路共用这一份口径；纯查表常量在 ./thinking.js。
import { ref, computed } from 'vue'
import { THINK_CAPS, REASONING_LEVELS, THINK_LEVEL_ON, levelLabel } from './thinking.js'

const KEY_THINK = 'ai_deep_think'
const KEY_LEVEL = 'ai_think_level'

// 服务端口径（c_ai_user_model_think.think_level）↔ 前端内部值：
// off=关闭；on=开思考但不下发强度（模型未登记档位时前端用 __on__ 表示）；auto=默认（不发送）；其余=具体档位
const fromServerLevel = v => (v === 'on' ? THINK_LEVEL_ON : v)
const toServerLevel = v => (v === THINK_LEVEL_ON ? 'on' : v)

const readMap = (storage, key) => {
  try {
    const raw = storage.getItem(key)
    const parsed = raw ? JSON.parse(raw) : {}
    return (parsed && typeof parsed === 'object') ? parsed : {}
  } catch (e) { return {} }
}

/**
 * @param modelIndexOf   () => ({ [ref]: 模型登记行 })
 * @param effectiveModelOf () => 当前生效的模型引用
 * @param isBusy         () => 是否有轮次在跑（跑动中禁改档位：改了也不影响已发出的这一轮）
 * @param storage        localStorage 等价物，测试可注入
 * @param remote         服务端记忆（登录后才有）：{save(ref, level)}。未登录/分享页传 null，退回纯本机记忆
 */
export const createThinkingLevels = ({ modelIndexOf, effectiveModelOf, isBusy = () => false,
  storage = globalThis.localStorage, remote = null }) => {
  /** 按模型引用取思考能力 / 支持档位（悬浮面板与发送链路共用同一套口径） */
  const thinkCapsOf = modelRef => THINK_CAPS[modelIndexOf()[modelRef]?.thinking || 'switchable'] || THINK_CAPS.switchable
  const reasoningLevelsOf = modelRef => {
    const raw = modelIndexOf()[modelRef]?.reasoningLevels
    return Array.isArray(raw) ? raw : []
  }
  /** 思考开关的按模型记忆：{ref: 0|1}（可带 __default 作未单独选择时的默认）。 */
  const deepThinkMap = ref(readMap(storage, KEY_THINK))
  /** 等级选择的按模型记忆（与开关同一套 per-model 风格）。 */
  const levelMap = ref(readMap(storage, KEY_LEVEL))

  /** 本地落盘：存储不可用时静默（服务端记忆仍是登录用户的准） */
  const writeLocal = () => {
    try {
      storage.setItem(KEY_THINK, JSON.stringify(deepThinkMap.value))
      storage.setItem(KEY_LEVEL, JSON.stringify(levelMap.value))
    } catch (e) { /* 存储不可用忽略 */ }
  }

  /** 服务端记忆写穿透：失败不阻塞面板（本机 localStorage 已是立即可用的值） */
  const saveRemote = (modelRef, v) => {
    if (!remote || !remote.save) return
    try {
      Promise.resolve(remote.save(modelRef, toServerLevel(v))).catch(() => {})
    } catch (e) { /* 忽略：下一轮仍按本机值 */ }
  }

  /** 登录后回灌服务端记忆：服务端为准；只有本机选过、服务端还没有行的模型补写上行（换设备不丢已选档位） */
  const hydrateThinkLevels = serverLevels => {
    const srv = (serverLevels && typeof serverLevels === 'object') ? serverLevels : {}
    const nextOn = { ...deepThinkMap.value }
    const nextLevel = { ...levelMap.value }
    for (const modelRef of Object.keys(srv)) {
      const raw = srv[modelRef]
      if (!modelRef || modelRef === '__default' || typeof raw !== 'string' || !raw) continue
      const v = fromServerLevel(raw)
      nextOn[modelRef] = (v === 'off' || v === 'auto') ? 0 : 1
      nextLevel[modelRef] = v
    }
    deepThinkMap.value = nextOn
    levelMap.value = nextLevel
    writeLocal()
    if (!remote || !remote.save) return
    const known = modelIndexOf() || {}
    for (const modelRef of Object.keys(nextLevel)) {
      if (modelRef === '__default' || modelRef in srv) continue
      // 只搬仍然存在的模型：本机记忆里可能留着已失效的引用（换过后端、模型库重建后的旧 key），
      // 服务端按设计不给不可用模型写记忆，搬过去每次进页面都会撞一次 400 且永远不会成功。
      // 这类 key 留在本机不清（模型回来时它仍是用户的旧选择），只是不再上行。
      if (!nextLevel[modelRef] || !known[modelRef]) continue
      saveRemote(modelRef, nextLevel[modelRef])
    }
  }

  /** 某模型本轮是否思考：恒思考强制开；否则按模型记忆（「关闭」「默认」写 0，选档位/开启写 1）
   *  注意「默认」是关思考 + 档位 auto：本轮不发思考字段，但不代表网关不会思考。 */
  const deepOnOf = modelRef => {
    if (thinkCapsOf(modelRef).locked) return true
    const explicit = deepThinkMap.value[modelRef]
    if (explicit !== undefined) return explicit === 1
    return deepThinkMap.value.__default === true
  }
  /** 生效模型本轮是否思考（状态栏展示 + 发送链路取值） */
  const deepThinkOn = computed(() => deepOnOf(effectiveModelOf()))

  /** 等级下拉可选项：恒思考锁定为开；可开关模型给「默认（不发送）」+「关闭思考」+ 其支持档位；
   *  未登记档位时给「开启思考 / 关闭思考」两项（强度不可选但思考可开，不留死角）。
   *  默认与关闭的区别：默认=思考字段整段不发（交网关）；关闭=按方言发 disabled（网关得真关掉）。 */
  const levelOptionsOf = modelRef => {
    const caps = thinkCapsOf(modelRef)
    const levels = reasoningLevelsOf(modelRef)
    if (caps.locked) return [{ value: levels[0] || THINK_LEVEL_ON, label: '恒思考 · ' + levelLabel(levels[0]) }]
    if (!levels.length) {
      // 模型未登记强度档位：只给开关，强度交网关默认（此时「开启」本身就是不发思考字段）
      return [{ value: THINK_LEVEL_ON, label: '开启思考' }, { value: 'off', label: '关闭思考' }]
    }
    const opts = [
      { value: 'auto', label: '默认（不发送，交网关决定）' },
      { value: 'off', label: '关闭思考' }
    ]
    for (const lv of REASONING_LEVELS) {
      if (levels.includes(lv.value)) opts.push({ value: lv.value, label: '思考 · ' + lv.label })
    }
    return opts
  }
  /** 某模型当前选中：auto=不发送；off=不思考；档位/ON=思考；恒思考模型恒为开（其首个支持档位） */
  const currentLevelOf = modelRef => {
    const levels = reasoningLevelsOf(modelRef)
    if (thinkCapsOf(modelRef).locked) return levels[0] || THINK_LEVEL_ON
    const explicit = levelMap.value[modelRef]
    if (explicit === 'auto') return 'auto'
    if (!deepOnOf(modelRef)) return 'off'
    if (explicit && levelOptionsOf(modelRef).some(o => o.value === explicit)) return explicit
    const modelDefault = modelIndexOf()[modelRef]?.defaultReasoningLevel
    if (modelDefault && levels.includes(modelDefault)) return modelDefault
    return levels[0] || THINK_LEVEL_ON
  }
  /** 写入某模型的思考档位（面板点档位按悬浮模型写；不传=生效模型）：
   *  档位与开关联动记忆，选档位/开启=开思考、选关闭/默认=关思考（默认另外把档位记成 auto）；本机立即生效并尽力同步到本人名下 */
  const setThinkLevel = (v, modelRef) => {
    const target = modelRef || effectiveModelOf()
    if (isBusy() || thinkCapsOf(target).locked) return
    const on = v !== 'off' && v !== 'auto'
    deepThinkMap.value = { ...deepThinkMap.value, [target]: on ? 1 : 0 }
    levelMap.value = { ...levelMap.value, [target]: v }
    writeLocal()
    saveRemote(target, v)
  }
  /** 生效模型的当前档位 / 本轮下发给后端的思考档位：
   *  auto 原样上行（后端据此整段不发思考字段）；关闭发空串 + deepThink=false（后端按方言 disabled）；其余=档位 */
  const currentThinkLevel = computed(() => currentLevelOf(effectiveModelOf()))
  const reasoningLevelParam = computed(() => {
    const level = currentThinkLevel.value
    if (level === 'auto') return 'auto'
    if (!deepThinkOn.value) return ''
    return (level && level !== 'off' && level !== THINK_LEVEL_ON) ? level : ''
  })

  return { thinkCapsOf, reasoningLevelsOf, deepThinkMap, levelMap, deepOnOf, deepThinkOn,
           levelOptionsOf, currentLevelOf, setThinkLevel, currentThinkLevel, reasoningLevelParam,
           hydrateThinkLevels }
}
