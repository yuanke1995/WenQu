// @ts-check
/** Blob → data URL（画面/导出重发共用）。 */
export function blobToDataUrl (blob) {
  return new Promise((resolve, reject) => {
    const fr = new FileReader()
    fr.onload = () => resolve(fr.result)
    fr.onerror = () => reject(new Error('读取失败'))
    fr.readAsDataURL(blob)
  })
}

/** 服务端图片 URL → data URL：失败时抛出（HTTP 状态或读取失败），由调用方决定降级。 */
export async function fetchToDataUrl (url) {
  const r = await fetch(url)
  if (!r.ok) throw new Error('HTTP ' + r.status)
  return blobToDataUrl(await r.blob())
}
