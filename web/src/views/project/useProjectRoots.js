// @ts-check
// 工作区页「源文件夹与执行器」域（从 ProjectPage.vue 抽出）：执行器清单、添加/移除文件夹、
// SSH 远端目录、打开目录、复制路径。
//
// 抽出理由：约 180 行，只关心「这个工作区挂在哪台电脑的哪些目录上」；
// 与文件列表、预览编辑、事项、记忆无关。
// 内部再拆两个小工厂：createBinder（写回根目录）、createRootOps（增删/选择执行器）。

import { computed, ref } from 'vue'
import { message } from 'ant-design-vue'
import {
  bindProjectExecutor, bindProjectSshAlias, pickExecutorDir, openProjectFolder, listExecutors
} from '../../api'
import { copyText } from '../../utils/clipboard'
import { baseNameOf } from './projectFormat'

/**
 * @param {object} deps
 * @param {any} deps.id 工作区 id computed
 * @param {any} deps.form 工作区表单 ref
 * @param {any} deps.fileDir 当前目录 ref（加完目录要跳过去）
 * @param {() => Promise<void>} deps.loadFiles 目录内容重拉
 */
export function useProjectRoots({ id, form, fileDir, loadFiles }) {
  const executorId = ref('')
  const executors = ref([])
  const executorPick = ref(undefined)
  const rootPicking = ref(false)
  const rootBusy = ref(false)
  const sshAliasBrowseOpen = ref(false)
  const executorOptions = computed(() => executors.value
    .filter(e => e.online)
    .map(e => ({ value: e.id, label: `${e.name || e.id}（在线）` })))

  const loadExecutors = async () => {
    try {
      const r = await listExecutors()
      executors.value = (r && r.data) || []
    } catch (e) {
      executors.value = []
    }
  }

  /** 目录改完即存：服务端返回整份工作区，根别名以它为准（重名会被它去重） */
  const bindRoots = async (executor, roots) => {
    const r = await bindProjectExecutor(id.value, executor, roots.map(x => ({ path: x.path, alias: x.alias })))
    const p = (r && r.data) || {}
    if (Array.isArray(p.roots)) form.value.roots = p.roots.map(x => ({ ...x }))
    executorId.value = p.executorId || executor
    return p
  }

  /** SSH 工作区：目录改完即存（替换式） */
  const bindSshAliasRoots = async roots => {
    const r = await bindProjectSshAlias(id.value, executorId.value, form.value.sshAlias,
      roots.map(x => ({ path: x.path, alias: x.alias })))
    const p = (r && r.data) || {}
    if (Array.isArray(p.roots)) form.value.roots = p.roots.map(x => ({ ...x }))
    return p
  }

  /** 目录列表变了以后，当前浏览目录可能已不存在：回落到主目录 */
  const ensureFileDir = () => {
    const roots = form.value.roots
    if (!roots.length) { fileDir.value = ''; return }
    const ok = roots.some(x => fileDir.value === x.alias || fileDir.value.startsWith(x.alias + '/'))
    if (!ok) {
      const primary = roots.find(x => x.primary) || roots[0]
      fileDir.value = primary ? primary.alias : ''
    }
  }

  async function onSshAliasRootPicked(picked) {
    if (!picked) return
    if (form.value.roots.some(x => x.path === picked)) { message.info('这个文件夹已经添加过了'); return }
    rootBusy.value = true
    try {
      await bindSshAliasRoots([...form.value.roots, { path: picked, alias: baseNameOf(picked) }])
      const added = form.value.roots.find(x => x.path === picked)
      if (added) fileDir.value = added.alias
      message.success('已添加远端文件夹')
      await loadFiles()
    } catch (e) {
      message.error('添加失败：' + (e.message || '请重试'))
    } finally {
      rootBusy.value = false
    }
  }

  /** 系统目录选择框：返回选中路径，取消/无选中返回空串 */
  async function pickDir(ex) {
    const r = await pickExecutorDir(ex)
    if (r && r.success === false) {
      const msg = String(r.msg || '')
      if (!/没有选择目录/.test(msg)) message.warning(msg || '没有选到目录')
      return ''
    }
    return (r && r.data && r.data.path) || ''
  }

  async function addRoot() {
    if (rootPicking.value || rootBusy.value) return
    if (form.value.isSshAlias) { sshAliasBrowseOpen.value = true; return }
    const ex = executorId.value || executorPick.value
    if (!ex) { message.warning('先选择一台在线的电脑'); return }
    rootPicking.value = true
    try {
      const picked = await pickDir(ex)
      if (!picked) return
      if (form.value.roots.some(x => x.path === picked)) { message.info('这个文件夹已经添加过了'); return }
      rootBusy.value = true
      await bindRoots(ex, [...form.value.roots, { path: picked, alias: baseNameOf(picked) }])
      const added = form.value.roots.find(x => x.path === picked)
      if (added) fileDir.value = added.alias
      message.success('已添加文件夹')
      await loadFiles()
    } catch (e) {
      const msg = String(e.message || '')
      // 用户在系统选择框里点了取消：不是失败，静默返回
      if (/没有选择目录|E_CANCELLED/.test(msg)) return
      message.error('添加失败：' + (msg || '请重试'))
    } finally {
      rootPicking.value = false
      rootBusy.value = false
    }
  }

  async function removeRoot(root) {
    if (rootBusy.value || rootPicking.value) return
    if (form.value.roots.length <= 1) { message.warning('至少保留一个文件夹'); return }
    if (form.value.isSshAlias) {
      rootBusy.value = true
      try {
        await bindSshAliasRoots(form.value.roots.filter(x => x.path !== root.path))
        ensureFileDir()
        message.success('已移除')
        await loadFiles()
      } catch (e) {
        message.error('移除失败：' + (e.message || '请重试'))
      } finally {
        rootBusy.value = false
      }
      return
    }
    if (!executorId.value) { message.warning('这个工作区还没有绑定执行器'); return }
    rootBusy.value = true
    try {
      await bindRoots(executorId.value, form.value.roots.filter(x => x.path !== root.path))
      ensureFileDir()
      message.success('已移除')
      await loadFiles()
    } catch (e) {
      message.error('移除失败：' + (e.message || '请重试'))
    } finally {
      rootBusy.value = false
    }
  }

  async function chooseExecutor(v) {
    executorPick.value = v
    if (!form.value.roots.length) return
    rootBusy.value = true
    try {
      await bindRoots(v, form.value.roots)
      message.success('已绑定这台电脑')
      await loadFiles()
    } catch (e) {
      message.error('绑定失败：' + (e.message || '请重试'))
    } finally {
      rootBusy.value = false
    }
  }

  async function openRoot(root) {
    if (form.value.isSshAlias) { message.info('远程主机没有桌面文件管理器，请用下方文件列表浏览/下载'); return }
    try {
      await openProjectFolder(id.value, root.alias)
    } catch (e) {
      message.warning(e.message || '打开失败：先确认那台电脑上的执行器在线')
    }
  }

  const copyRootPath = root => copyText(root.path, '路径已复制')

  return {
    executorId, executors, executorPick, rootPicking, rootBusy, sshAliasBrowseOpen, executorOptions,
    loadExecutors, ensureFileDir, onSshAliasRootPicked, addRoot, removeRoot, chooseExecutor,
    openRoot, copyRootPath
  }
}
