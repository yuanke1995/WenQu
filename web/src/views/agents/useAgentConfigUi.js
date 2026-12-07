// @ts-check
// 智能体配置页的「视图偏好与小控件」域（从 AgentsPage.vue 抽出）：提示词编辑器工具栏、
// 书写/分屏/预览档位（跟人走）、能力行分段控件、重排两态、「恢复跟随」批量复位。
//
// 抽出理由：约 110 行，都是「这一页怎么显示、这几个小控件怎么取值」；
// 与列表、保存、发布、拓扑无关。

import { ref, computed, watch } from 'vue'
import { Modal } from 'ant-design-vue'
import { themeState } from '../../utils/theme'
import { saveKeyLabel } from '../../utils/shortcuts'
import { CAPS, ICON_OPTIONS } from './agentCaps'

/**
 * @param {object} deps
 * @param {any} deps.form 编辑表单 ref
 * @param {any} deps.globalSuffix 能力行的「跟随系统」段小字（来自 useAgentDefaults）
 */
export function useAgentConfigUi({ form, globalSuffix }) {
  // 系统提示词 md 编辑器（md-editor-v3）：提示词一般是 markdown（组件契约由 npm run spec 生成），
  // 主体工作是「整份粘贴 + 校对」，不是从零写作——工具栏只留基础排版与撤销，图片上传/图表/公式
  // 这些会把 base64 或大段语法塞进纯文本契约的项一律不要；预览与全屏保留（长文档要能看能铺开）。
  const mdToolbars = ['bold', 'underline', 'italic', '-', 'strikeThrough', 'quote', 'unorderedList', 'orderedList',
    '-', 'code', 'codeRow', 'table', '-', 'revoke', 'next', '=', 'preview', 'previewOnly', 'pageFullscreen', 'fullscreen']
  const mdTheme = computed(() => (themeState.value === 'dark' ? 'dark' : 'light'))

  // 布局偏好跟人走：记 localStorage，下次打开这页保持（编辑=全宽书写，分屏=边写边看，预览=纯阅读）。
  // :key 带 promptPane 是因为编辑器的 preview 等只认初始值，换档重挂一次最稳（内容在 v-model 里不丢）。
  const PROMPT_PANE_KEY = 'wenqu-agent-prompt-pane'
  const promptPane = ref(['edit', 'split', 'preview'].includes(localStorage.getItem(PROMPT_PANE_KEY))
    ? localStorage.getItem(PROMPT_PANE_KEY)
    : 'split')
  watch(promptPane, v => localStorage.setItem(PROMPT_PANE_KEY, v))

  // 图标可选集：问渠品牌标为内置「问渠」专属（后端同样强制），非内置智能体的选项里不出现。
  // 内置问渠整块「图标」已隐藏，这里恒走过滤分支
  const iconOptions = computed(() => ICON_OPTIONS.filter(o => o.value !== 'wenqu'))

  /** 重排两态：跟随（库绑了模型才重排）/ 强制关 */
  const rerankOptions = computed(() => [
    { label: '跟随（绑了模型才重排）', value: 'inherit' },
    { label: '强制关', value: 'off' }
  ])

  // 分段控件：当前值 + 段列表；「跟随系统」段点名系统默认在哪一侧，
  // 多实例「指定」段实时点名已选几项——状态、默认值、已选数全部不离开控件本身
  const capSegValue = c => (c.kind === 'switch' ? form.value[c.key] : form.value[c.modeKey])
  const capSegItems = c => (c.kind === 'switch'
    ? [{ v: '', label: '跟随系统', gv: globalSuffix(c) }, { v: '1', label: '开' }, { v: '0', label: '关' }]
    : [{ v: 'inherit', label: '跟随系统', gv: globalSuffix(c) },
      { v: 'pick', label: '指定', gv: (form.value[c.listKey] || []).length ? `${(form.value[c.listKey] || []).length} 项` : '' },
      { v: 'none', label: '不使用', gv: '' }])

  /** 一键把「能力 + 高级设置」恢复为跟随系统默认；资料范围与提示词不动 */
  const resetOverrides = () => {
    Modal.confirm({
      title: '恢复跟随系统默认？',
      content: '会清空本页的能力覆盖、执行确认、工具黑名单、步数与委派设置，全部改回跟随系统默认；资料范围与提示词不受影响。',
      okText: '恢复',
      cancelText: '取消',
      onOk: () => {
        form.value.goalEnabled = 1
        for (const c of CAPS) {
          if (c.kind === 'switch') form.value[c.key] = ''
          else { form.value[c.modeKey] = 'inherit'; form.value[c.listKey] = [] }
        }
        form.value.qpRerank = 'inherit'
        form.value.permissionPreset = null
        form.value.toolApprovalMode = ''
        form.value.toolDeny = []
        form.value.maxToolSteps = null
        form.value.subAgentIds = []
        form.value.memoryMode = ''
      }
    })
  }

  return {
    mdToolbars, mdTheme, promptPane, iconOptions, rerankOptions,
    capSegValue, capSegItems, resetOverrides, saveKeyLabel
  }
}
