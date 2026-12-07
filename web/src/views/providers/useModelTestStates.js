// @ts-check
// 单模型连通性测试状态（从 ProvidersPage.vue 抽出）：rowKey → {loading, ok, latencyMs, text}。
//
// 抽出理由：这份状态被两处写、一处读——模型列表弹窗执行测试、编辑弹窗在类型变更后作废旧结果、
// 列表表格渲染按钮文案。放在页面里时两个域模块只能互相回调，抽出来就解开了环。

import { ref } from 'vue'

export function useModelTestStates() {
  const testStates = ref(/** @type {any} */ ({}))
  const testState = record => testStates.value[record.rowKey] || { loading: false, ok: null, latencyMs: 0, text: '' }
  const setTestState = (rowKey, st) => { testStates.value = { ...testStates.value, [rowKey]: st } }
  /** 模型名/类型改动后旧测试结果失效，清除 */
  const clearTestState = record => {
    if (!testStates.value[record.rowKey]) return
    const next = { ...testStates.value }
    delete next[record.rowKey]
    testStates.value = next
  }
  return { testStates, testState, setTestState, clearTestState }
}
