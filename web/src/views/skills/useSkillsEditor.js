// @ts-check
// 技能页「新建 / 安装 / 编辑 / 删除」域（从 SkillsPage.vue 抽出）：模板画廊与实时预览、
// zip 与 URL 两种安装、编辑弹窗（含未保存拦截）、启停、删除、下载。
//
// 抽出理由：约 380 行，只关心「一个技能怎么进来、怎么改、怎么走」；与列表筛选、批量无关。

import { ref, computed } from 'vue'
import { Modal, message } from 'ant-design-vue'
import {
  createSkill, deleteSkill, downloadSkillZip, getSkillDetail, installSkillFromUrl,
  installSkillZip, setSkillDisabled, updateSkill
} from '../../api'
import { TEMPLATES, descHintOf, errText } from './skillsFormat'

/**
 * @param {object} deps
 * @param {any} deps.limits 上传上限（zip 大小与文件数）
 * @param {() => Promise<void>} deps.load 列表重载
 * @param {any} deps.drawerOpen 详情抽屉开关（删掉的正是抽屉里的技能时要关掉）
 * @param {any} deps.drawerSkill 当前抽屉技能
 * @param {any} deps.publishOpen 上架弹窗开关
 * @param {any} deps.publishName 上架预填名
 */
/** 安装（从 useSkillsEditor 再拆）：zip 与 URL 两种入口，同一套「安装→刷新列表→关弹窗」收口 */
function useSkillsInstall({ limits, load, closeCreate }) {
  const installOpen = ref(false)
  const installTab = ref('zip')
  const installing = ref(false)
  const uploadPct = ref(0)
  const zipFile = ref(/** @type {any} */ (null))
  const installForm = ref(/** @type {any} */ ({ url: '', name: '', overwrite: false }))

  const openInstall = tab => {
    installTab.value = tab || 'zip'
    installForm.value = { url: '', name: '', overwrite: false }
    zipFile.value = null
    uploadPct.value = 0
    installOpen.value = true
  }
  const goImportZip = () => {
    closeCreate()
    openInstall('zip')
  }
  /** before-upload 返回 false：只接管文件，不走组件自带上传（安装按钮统一提交） */
  const pickZip = file => {
    if (file.size > (limits.value.zipMB || 24) * 1024 * 1024) {
      message.warning('技能包超过 ' + (limits.value.zipMB || 24) + 'MB 上限')
      return false
    }
    zipFile.value = file
    return false
  }
  const submitZip = async () => {
    if (!zipFile.value) { message.warning('请选择 zip 文件'); return }
    installing.value = true
    uploadPct.value = 0
    try {
      const r = await installSkillZip(zipFile.value,
        { name: installForm.value.name.trim(), overwrite: installForm.value.overwrite },
        p => { uploadPct.value = p })
      if (!r || !r.success) throw new Error((r && r.msg) || '安装失败')
      message.success('已安装技能「' + (r.data?.name || '') + '」')
      installOpen.value = false
      await load()
    } catch (e) {
      message.error('安装失败：' + errText(e))
    } finally {
      installing.value = false
      uploadPct.value = 0
    }
  }
  const submitUrl = async () => {
    if (!installForm.value.url.trim()) { message.warning('请填写技能文件地址'); return }
    installing.value = true
    try {
      const r = await installSkillFromUrl({
        url: installForm.value.url.trim(),
        name: installForm.value.name.trim(),
        overwrite: installForm.value.overwrite
      })
      if (!r || !r.success) throw new Error((r && r.msg) || '安装失败')
      message.success('已安装技能「' + (r.data?.name || '') + '」')
      installOpen.value = false
      await load()
    } catch (e) {
      message.error('安装失败：' + errText(e))
    } finally {
      installing.value = false
    }
  }

  return {
    installOpen, installTab, installing, uploadPct, zipFile, installForm,
    openInstall, goImportZip, pickZip, submitZip, submitUrl
  }
}

/** 编辑（从 useSkillsEditor 再拆）：打开时留基线快照，关窗前比对未保存改动 */
function useSkillsEdit({ load }) {
  const editOpen = ref(false)
  const saving = ref(false)
  const editForm = ref(/** @type {any} */ ({ name: '', description: '', category: '', content: '' }))
  // 打开时的基线快照：关窗前比对，有未保存改动就拦一道——蒙版已禁点，剩下的是 X/取消/离开
  let editBaseline = ''
  const openEdit = async s => {
    try {
      const r = await getSkillDetail(s.name)
      if (!r || !r.success) throw new Error((r && r.msg) || '读取失败')
      editForm.value = {
        name: r.data.name,
        description: r.data.description || '',
        category: r.data.category || s.category || '通用',
        content: r.data.raw || r.data.content || ''
      }
      editBaseline = JSON.stringify(editForm.value)
      editOpen.value = true
    } catch (e) {
      message.error('读取技能失败：' + errText(e))
    }
  }
  const tryCloseEdit = () => {
    if (JSON.stringify(editForm.value) === editBaseline) { editOpen.value = false; return }
    Modal.confirm({
      title: '有未保存的修改',
      content: '关闭后这次的修改会丢失（未写入版本快照）。',
      okText: '放弃修改并关闭',
      okButtonProps: { danger: true },
      cancelText: '继续编辑',
      onOk: () => { editOpen.value = false }
    })
  }
  const submitEdit = async () => {
    const f = editForm.value
    if (!f.description.trim()) { message.warning('请填写描述'); return }
    if (!f.content.trim()) { message.warning('SKILL.md 不能为空'); return }
    saving.value = true
    try {
      const r = await updateSkill(f.name, { description: f.description.trim(), content: f.content, category: f.category || '' })
      if (!r || !r.success) throw new Error((r && r.msg) || '保存失败')
      message.success('已保存，下一轮生效')
      editBaseline = JSON.stringify(f)
      editOpen.value = false
      await load()
    } catch (e) {
      message.error('保存失败：' + errText(e))
    } finally {
      saving.value = false
    }
  }
  return { editOpen, saving, editForm, openEdit, tryCloseEdit, submitEdit }
}

export function useSkillsEditor({ limits, load, drawerOpen, drawerSkill, publishOpen, publishName }) {
  /* ==================== 新建 ==================== */
  const createOpen = ref(false)
  const creating = ref(false)
  const createMode = ref('template')
  const tplKey = ref('form')
  const editBody = ref(false)
  const createForm = ref(/** @type {any} */ ({ name: '', description: '', category: '表单表格', content: '' }))

  const openCreate = () => {
    const t = TEMPLATES[0]
    createMode.value = 'template'
    tplKey.value = t.key
    editBody.value = false
    createForm.value = { name: '', description: '', category: t.category, content: t.body }
    createOpen.value = true
  }
  const pickTemplate = t => {
    tplKey.value = t.key
    const f = createForm.value
    f.content = t.body
    f.category = t.category
    if (!f.description.trim()) f.description = t.desc
  }
  const pickBlank = () => {
    createMode.value = 'blank'
    editBody.value = true
    const f = createForm.value
    if (!f.content.trim()) f.content = TEMPLATES[TEMPLATES.length - 1].body
  }

  const previewMd = computed(() => {
    const f = createForm.value
    const lines = ['---', 'name: ' + (f.name.trim() || '（未填）'),
      'description: ' + (f.description.trim() || '（未填——模型不会主动读取）')]
    if (f.category) lines.push('category: ' + f.category)
    lines.push('---', '', f.content || '（正文为空）')
    return lines.join('\n')
  })
  const descHint = computed(() => descHintOf(createForm.value.description))

  const submitCreate = async () => {
    const f = createForm.value
    if (!f.name.trim()) { message.warning('请填写技能名'); return }
    if (!f.description.trim()) { message.warning('请填写描述——模型靠它判断何时读取'); return }
    if (!f.content.trim()) { message.warning('请填写技能正文'); return }
    creating.value = true
    try {
      const r = await createSkill({
        name: f.name.trim(), description: f.description.trim(), content: f.content,
        overwrite: false, category: f.category || ''
      })
      if (!r || !r.success) throw new Error((r && r.msg) || '创建失败')
      message.success('已创建技能「' + (r.data?.name || f.name) + '」')
      createOpen.value = false
      await load()
    } catch (e) {
      message.error('创建失败：' + errText(e))
    } finally {
      creating.value = false
    }
  }

  const inst = useSkillsInstall({ limits, load, closeCreate: () => { createOpen.value = false } })
  const {
    installOpen, installTab, installing, uploadPct, zipFile, installForm,
    openInstall, goImportZip, pickZip, submitZip, submitUrl
  } = inst

  /* ==================== 复制为新技能 ==================== */
  const openCopy = async s => {
    try {
      const r = await getSkillDetail(s.name)
      if (!r || !r.success) throw new Error((r && r.msg) || '读取失败')
      const d = r.data || {}
      createMode.value = 'blank'
      tplKey.value = ''
      editBody.value = true
      createForm.value = {
        name: (s.name + '-copy').slice(0, 64),
        description: d.description || '',
        category: d.category || s.category || '通用',
        content: d.content || ''
      }
      createOpen.value = true
    } catch (e) {
      message.error('读取技能失败：' + errText(e))
    }
  }

  const ed = useSkillsEdit({ load })
  const { editOpen, saving, editForm, openEdit, tryCloseEdit, submitEdit } = ed

  /* ==================== 启停 / 删除 / 下载 / 上架 ==================== */
  const switching = ref('')
  const onSwitch = async (s, checked) => {
    switching.value = s.name
    try {
      const r = await setSkillDisabled(s.name, !checked)
      if (!r || !r.success) throw new Error((r && r.msg) || '操作失败')
      if (!checked) message.success(r.msg || '已停用')
      await load()
    } catch (e) {
      message.error('操作失败：' + errText(e))
    } finally {
      switching.value = ''
    }
  }
  const remove = async s => {
    try {
      const r = await deleteSkill(s.name)
      if (!r || !r.success) throw new Error((r && r.msg) || '删除失败')
      message.success('已删除')
      if (drawerSkill.value && drawerSkill.value.name === s.name) drawerOpen.value = false
      await load()
    } catch (e) {
      message.error('删除失败：' + errText(e))
    }
  }
  const confirmDelete = s => {
    Modal.confirm({
      title: '删除技能「' + s.name + '」？',
      content: '删除后不可恢复（技能包连同附属文件一起删除）。',
      okText: '删除', okType: 'danger', cancelText: '取消',
      onOk: () => remove(s)
    })
  }
  const download = async s => {
    try {
      await downloadSkillZip(s.name)
    } catch (e) {
      message.error('下载失败：' + errText(e))
    }
  }
  const openPublish = s => {
    publishName.value = s.name
    publishOpen.value = true
  }

  return {
    createOpen, creating, createMode, tplKey, editBody, createForm,
    openCreate, pickTemplate, pickBlank, previewMd, descHint, submitCreate,
    installOpen, installTab, installing, uploadPct, zipFile, installForm,
    openInstall, goImportZip, pickZip, submitZip, submitUrl, openCopy,
    editOpen, saving, editForm, openEdit, tryCloseEdit, submitEdit,
    switching, onSwitch, confirmDelete, download, openPublish
  }
}
