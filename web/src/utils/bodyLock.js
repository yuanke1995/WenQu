// @ts-check
// body 滚动锁的引用计数实现：多层弹窗共存时只有全关完才恢复原 overflow。
let holders = 0
let prevOverflow = ''

/** 锁住 body 滚动；返回释放函数（幂等，可重复调用）。 */
export function lockBodyScroll () {
  if (holders++ === 0) {
    prevOverflow = document.body.style.overflow
    document.body.style.overflow = 'hidden'
  }
  let released = false
  return () => {
    if (released) return
    released = true
    holders = Math.max(0, holders - 1)
    if (holders === 0) document.body.style.overflow = prevOverflow
  }
}
