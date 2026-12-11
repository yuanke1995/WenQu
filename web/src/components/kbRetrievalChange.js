// @ts-check
/** 与后端 RetrievalEvalConfigFingerprint 对齐：只比较影响召回的库级字段。 */
const KEYS = ['queryParams', 'parseParams', 'embeddingRef', 'graphEnabled', 'graphModelRef']

/** @param {any} v */
const norm = v => (v == null ? '' : String(v))

/** @param {any} row */
export function retrievalConfigOf(row) {
  return KEYS.map(k => norm(row?.[k])).join('|')
}

/**
 * @param {any} original 保存前的知识库行
 * @param {any} next 本次提交的字段
 */
export function retrievalChanged(original, next) {
  return retrievalConfigOf(original) !== retrievalConfigOf(next)
}
