<template>
  <!-- 技能（Skills）：把「这类问题该怎么做」固化成能力包，模型按需读取后照做。
       本页是「能力运营台」：统计条可下钻、筛选排序、卡面带使用数据、操作分级（开关 + ⋯ 菜单），
       详情走右侧抽屉（SkillDrawer）。市场安装/自己新建的技能可以编辑/删除/下载/上架。 -->
  <div class="app-page">
    <!-- 无独立页头行：搜索/安装/新建并入统计条右侧，3 行压成 2 行；标题仅留给读屏 -->
    <h1 class="app-page-title sr-only">技能</h1>

    <div class="app-page-body">
      <a-spin v-if="loading && !skills.length" style="display:block;margin:48px auto" />

      <div v-else-if="!skills.length" class="app-card key-empty">
        <div class="key-empty-title">还没有技能</div>
        <div class="key-empty-desc">
          技能用来固化「这类问题该怎么做」——步骤、输出格式、禁忌。模型按需读取后照做，不必每次在提问里重复交代。
        </div>
        <div class="key-empty-ops">
          <button class="app-btn" @click="openCreate">新建第一个技能</button>
          <button class="app-btn ghost" @click="openInstall('zip')">上传 zip 安装</button>
          <button class="app-btn ghost" @click="openInstall('url')">从 URL 安装</button>
        </div>
      </div>

      <template v-else>
        <SkillsStatBar />
        <SkillsFilterBar />

        <div v-if="!sorted.length" class="app-card key-empty">
          <div class="key-empty-title">没有匹配的技能</div>
          <div class="key-empty-desc">当前搜索与筛选条件下没有技能。</div>
          <button class="app-btn ghost small" @click="clearFilters">清除筛选</button>
        </div>

        <template v-else>
          <!-- 原按来源分组取消，来源降级为筛选维度；说明文案在选中对应来源时提示 -->
          <div v-if="source === 'workspace'" class="skill-tip">
            工作区技能是助手在对话里沉淀到当前会话的，随会话走；换个会话就看不到了。
          </div>

          <SkillsGrid />

          <p class="skill-foot-hint">
            已停用的技能不会进模型清单，但本轮仍可在输入框里点名使用一次。
            助手在对话里沉淀的技能落在当前会话的沙盒工作区，不占「我的技能」。
          </p>
        </template>
      </template>
    </div>

    <SkillsBatchBar />
    <SkillsModals />
  </div>
</template>

<script setup>
// 技能页（2026-12 拆分）：1028 → 装配层 + 五个子视图 + 两个域模块 + 一份口径表。
// 子视图只做渲染；列表筛选与批量、新建安装编辑各自成域。
import { ref, computed, onMounted, provide } from 'vue'
import { useSaveShortcut } from '../utils/shortcuts'
import { themeState } from '../utils/theme'
import SkillsStatBar from './skills/SkillsStatBar.vue'
import SkillsFilterBar from './skills/SkillsFilterBar.vue'
import SkillsGrid from './skills/SkillsGrid.vue'
import SkillsBatchBar from './skills/SkillsBatchBar.vue'
import SkillsModals from './skills/SkillsModals.vue'
import { useSkillsList } from './skills/useSkillsList'
import { useSkillsEditor } from './skills/useSkillsEditor'
import {
  STATUS_OPTIONS, SOURCE_OPTIONS, SORT_OPTIONS, CAT_ICONS, CAT_PICKS, CATEGORY_OPTIONS, TEMPLATES,
  catKey, catIcon, isZero, isAttention, pillCls, pillText, descText, sparkPoints,
  sourceLabel, fmtSize, relTime
} from './skills/skillsFormat'

const mdTheme = computed(() => (themeState.value === 'dark' ? 'dark' : 'light'))
// 工具栏只留基础排版与预览：与智能体页系统提示词编辑器同一套取舍（图片上传/公式会把大段
// 语法塞进 SKILL.md 纯文本契约，一律不要）；⌘S 由 on-save 接保存。
const MD_TOOLBARS = ['bold', 'underline', 'italic', '-', 'strikeThrough', 'quote', 'unorderedList', 'orderedList',
  '-', 'code', 'codeRow', 'table', '-', 'revoke', 'next', '=', 'preview', 'previewOnly', 'pageFullscreen', 'fullscreen']

/* ==================== 详情抽屉 / 上架弹窗（两域共用） ==================== */
const drawerOpen = ref(false)
const drawerSkill = ref(/** @type {any} */ (null))
const drawerTab = ref('content')
const openDetail = (s, t = 'content') => {
  drawerTab.value = t
  drawerSkill.value = s
  drawerOpen.value = true
}
const publishOpen = ref(false)
const publishName = ref('')

/* ==================== 两个域模块 ==================== */
const list = useSkillsList({ drawerOpen, drawerSkill })
const { skills, loading, source, sorted, batchMode, clearFilters } = list
const editor = useSkillsEditor({
  limits: list.limits, load: list.load,
  drawerOpen, drawerSkill, publishOpen, publishName
})
const { openCreate, openInstall, openEdit, openCopy, download, openPublish, confirmDelete } = editor

const onCardClick = s => {
  if (batchMode.value) list.toggleSelect(s)
  else openDetail(s)
}
const onCardMenu = (key, s) => {
  if (key === 'edit') openEdit(s)
  else if (key === 'copy') openCopy(s)
  else if (key === 'versions') openDetail(s, 'versions')
  else if (key === 'download') download(s)
  else if (key === 'publish') openPublish(s)
  else if (key === 'remove') confirmDelete(s)
}

onMounted(list.load)
useSaveShortcut(() => editor.editOpen.value, editor.submitEdit)

// ==================== 子视图上下文 ====================
provide('skCtx', {
  // 口径表
  STATUS_OPTIONS, SOURCE_OPTIONS, SORT_OPTIONS, CAT_ICONS, CAT_PICKS, CATEGORY_OPTIONS, TEMPLATES,
  catKey, catIcon, isZero, isAttention, pillCls, pillText, descText, sparkPoints,
  sourceLabel, fmtSize, relTime, mdTheme, MD_TOOLBARS,
  // 页面级
  drawerOpen, drawerSkill, drawerTab, openDetail, publishOpen, publishName, onCardClick, onCardMenu,
  // 两域
  ...list, ...editor
})
</script>

<style scoped src="./skills/SkillsPage.css"></style>
