// @ts-check
// 全局自定义事件名的单一出处：避免散落的字符串字面量在改名时漏改监听方。
export const EVENTS = Object.freeze({
  TEAM: 'wq:team-event',
  NOTIF_CHANGED: 'app:notif-changed',
  NOTIF_GOTO: 'app:notif-goto',
  APP_PUSH: 'app:push',
  OPEN_HELP: 'app:open-help',
  SANDBOX_RAN: 'app:sandbox-ran',
  KEYBOARD: 'app:kb',
  UNAUTHORIZED: 'app:unauthorized',
  FORBIDDEN: 'app:forbidden'
})
