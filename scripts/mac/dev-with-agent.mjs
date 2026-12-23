#!/usr/bin/env node
/**
 * 开发态一键启动：vite + 本机执行器。
 *
 * 为什么能"一起起"：这个脚本跑在你这台机器的 Node 里（页面代码在浏览器沙箱里没有这个权限）。
 * 执行器只跑在用户电脑上：线上服务只提供 HTTP 接口，不启动执行器；
 * 别的入口要连线上后端时，把 VITE_PROXY_TARGET 指过去即可，执行器会跟着连同一个 server。
 *
 * 环境变量：
 *   WENQU_EXECUTOR_SERVER  执行器连的服务器，默认取 VITE_PROXY_TARGET，再退 http://127.0.0.1:8090/ai
 *   WENQU_EXECUTOR_ROOT    浏览起点，默认 ~（--root / 可浏览整盘）
 *   WENQU_EXECUTOR_TOKEN   手工令牌，平时不需要——首次启动按终端提示在浏览器里授权即可
 *   WENQU_EXECUTOR_REQUIRE_HTTPS=1  强制远程服务器使用 https（默认临时允许 http，只告警）
 *   WENQU_EXECUTOR_INSECURE=1       与 REQUIRE_HTTPS 同时出现时仍允许 http（应急用）
 *
 * 首次启动时执行器会打印链接 + 6 位码；在浏览器里登录问渠、确认后令牌自动存到
 * ~/.wenqu/executor.json（0600），之后每次启动直接复用。
 */
import { spawn } from 'node:child_process'
import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const here = path.dirname(fileURLToPath(import.meta.url))
const repoRoot = path.resolve(here, '..', '..')
const webRoot = path.join(repoRoot, 'web')

// 环境变量仍是通用配置入口，但 npm script 不再依赖 POSIX 的 `VAR=value cmd` 语法：
// --proxy-target / --web-base 由脚本自己消费，不会透传给 vite。
// 注意「消费」不等于「生效」：vite 只读 VITE_PROXY_TARGET（web/vite.config.js），
// 所以下面必须把 --proxy-target 回填成这个 env，否则它只作用于执行器，前端照旧打本机 8090。
const argValue = (name, dflt) => {
  const i = process.argv.indexOf('--' + name)
  return i >= 0 && process.argv[i + 1] && !process.argv[i + 1].startsWith('--') ? process.argv[i + 1] : dflt
}
const consumedArgs = new Set(['--proxy-target', '--api-proxy-target', '--web-base', '--prod'])
const passthroughArgs = []
for (let i = 2; i < process.argv.length; i++) {
  const a = process.argv[i]
  if (consumedArgs.has(a)) { i++; continue }
  passthroughArgs.push(a)
}

const prodMode = process.argv.includes('--prod')
const prodOrigin = String(process.env.WENQU_PROD_ORIGIN || '').trim().replace(/\/$/, '')
if (prodMode && !prodOrigin) {
  console.error('[dev:prod] 请先设置 WENQU_PROD_ORIGIN（例如 export WENQU_PROD_ORIGIN=http://your-host）')
  process.exit(1)
}
const server = argValue('proxy-target', prodMode ? `${prodOrigin}/ai`
  : (process.env.WENQU_EXECUTOR_SERVER || process.env.VITE_PROXY_TARGET || 'http://127.0.0.1:8090/ai'))
// 执行器连后端的「服务器地址」（要带 /ai 上下文路径：执行器按 ${SERVER}/api/ai/... 拼）。
// vite 的「API 请求」转发目标可与它分开：线上 nginx 的 SSE 走 /api/（已关 proxy_buffering），
// 而 /ai/ 直通口在后端 context-path 下会缓冲——dev:prod 前端若把 /proxy/api/** 指向 /ai/**，
// 一帧孤立的 ask_user（长思考后单独产出）会卡在反代缓冲里迟迟不到浏览器（刷新才出现）。
// 所以 dev:prod 用 --api-proxy-target 指向根域，让 /proxy/api/** 走 /api/**，与生产同路；
// 媒体（/proxy/images|artifacts 等）仍走 --proxy-target 的 /ai，互不影响。
const apiProxyTargetArg = argValue('api-proxy-target', prodMode ? prodOrigin : '')
const root = process.env.WENQU_EXECUTOR_ROOT || '~'
const web = argValue('web-base', process.env.WENQU_WEB_BASE || 'http://localhost:5800')

/** 本机执行器身份：令牌文件按 server 分键，取出 executorId 注入给 vite，前端据此只列这台电脑的工作区。
 *  同一台电脑可以绑多个账号：授权文件里每个账号一条，带 uid 的按 uid 注入成映射，
 *  前端按当前登录账号取自己那条；旧版单账号结构继续走单值注入。
 *  首次授权前文件还不存在（vite 与执行器同时起），此时不注入——在页面「这台电脑」里选一次即可。 */
function localExecutors () {
  try {
    const cfg = JSON.parse(fs.readFileSync(path.join(os.homedir(), '.wenqu', 'executor.json'), 'utf8'))
    const entry = cfg && cfg.servers ? cfg.servers[server] : null
    if (!entry) return { byUid: {}, single: '' }
    const byUid = {}
    if (entry.accounts && typeof entry.accounts === 'object') {
      for (const v of Object.values(entry.accounts)) {
        if (v && v.executorId && v.uid) byUid[String(v.uid)] = String(v.executorId)
      }
    }
    return { byUid, single: entry.executorId ? String(entry.executorId) : '' }
  } catch { return { byUid: {}, single: '' } }
}
const viteEnv = { ...process.env }
// --proxy-target 只被本脚本消费掉了（consumedArgs），不会作为参数透传给 vite；
// 而 vite.config.js 读的是 process.env.VITE_PROXY_TARGET。不回填的话，`npm run dev:prod`
// 的执行器连的是线上，前端 /proxy 却仍指向本机 8090——本机没起后端时控制台就是一屏
// 「http proxy error: /api/ai/... ECONNREFUSED」。
const proxyTargetArg = argValue('proxy-target', '')
if (proxyTargetArg) viteEnv.VITE_PROXY_TARGET = proxyTargetArg
// API 单独目标：让 /proxy/api/** 走 /api/**（线上 nginx 关了缓冲），媒体仍走 /proxy → /ai。
if (apiProxyTargetArg) viteEnv.VITE_API_PROXY_TARGET = apiProxyTargetArg
if (!process.argv.includes('--pair')) {
  console.log(`[dev] /proxy 代理目标：${viteEnv.VITE_PROXY_TARGET || 'http://localhost:8090/ai（默认）'}`)
  if (viteEnv.VITE_API_PROXY_TARGET) console.log(`[dev] /proxy/api 专用目标：${viteEnv.VITE_API_PROXY_TARGET}`)
}
const local = localExecutors()
if (Object.keys(local.byUid).length) viteEnv.VITE_LOCAL_EXECUTORS = JSON.stringify(local.byUid)
if (local.single) viteEnv.VITE_LOCAL_EXECUTOR_ID = local.single

const args = [
  path.join(repoRoot, 'scripts', 'local-agent', 'wenqu-agent.mjs'),
  '--server', server,
  '--web', web,
  '--root', root
]
if (process.env.WENQU_EXECUTOR_TOKEN) args.push('--token', process.env.WENQU_EXECUTOR_TOKEN)
if (/^(1|true|yes)$/i.test(String(process.env.WENQU_EXECUTOR_REQUIRE_HTTPS || '').trim())) args.push('--require-https')
if (/^(1|true|yes)$/i.test(String(process.env.WENQU_EXECUTOR_INSECURE || '').trim())) args.push('--insecure')

// --pair：只给当前账号配对一次，不启动 vite。跑着的执行器会用文件监听自动接管新账号。
if (process.argv.includes('--pair')) {
  args.push('--pair')
  const child = spawn(process.execPath, args, { cwd: repoRoot, stdio: 'inherit' })
  child.on('exit', code => process.exit(code == null ? 0 : code))
} else {
  start()
}

function start () {
  const vite = spawn(process.execPath, [path.join(webRoot, 'node_modules', 'vite', 'bin', 'vite.js'), ...passthroughArgs], {
    cwd: webRoot,
    stdio: 'inherit',
    env: viteEnv
  })
  let agent = spawn(process.execPath, args, { cwd: repoRoot, stdio: 'inherit' })
  agent.on('exit', code => {
    if (code && code !== 0) console.log(`[dev] 本机执行器已退出（code=${code}），前端继续运行`)
    agent = null
  })

  const stopAgent = () => {
    if (!agent) return
    try { agent.kill('SIGTERM') } catch { /* 已退出 */ }
    agent = null
  }

  process.on('SIGINT', () => { stopAgent(); try { vite.kill('SIGTERM') } catch { /* ignore */ } process.exit(0) })
  process.on('SIGTERM', () => { stopAgent(); try { vite.kill('SIGTERM') } catch { /* ignore */ } process.exit(0) })

  vite.on('exit', code => {
    stopAgent()
    process.exit(code == null ? 0 : code)
  })
}
