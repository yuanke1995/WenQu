<template>
  <!-- 列表视图：页头筛选 / 批量区 / 卡片网格 / 空态（是否显示由页面 v-if 决定） -->
  <div class="app-page-list">
      <div class="app-page-head">
        <!-- 页名与 Tab 名重复，标题仅保留给读屏器（sr-only），视觉上从筛选起头。
             类型分段器取代「共 N 个」纯计数：计数内嵌在分段里，筛选与清点同一动作完成 -->
        <h1 class="app-page-title sr-only">智能体</h1>
        <div class="ap-filter" role="group" aria-label="按类型筛选">
          <button v-for="f in FILTERS" :key="f.key" type="button" :class="{ on: filter === f.key }"
                  @click="filter = f.key">{{ f.label }} {{ typeCounts[f.key] }}</button>
        </div>
        <a-select v-model:value="sortBy" size="small" class="ap-sort" aria-label="排序方式"
                  :options="[{ value: 'updated', label: '按更新时间' }, { value: 'name', label: '按名称' }]" />
        <div class="ap-head-r">
          <a-input v-model:value="keyword" class="ap-search" size="small" allow-clear placeholder="搜索名称、描述或能力">
            <template #prefix><search-outlined class="ap-search-ic" /></template>
          </a-input>
          <a-tooltip title="刷新">
            <button class="app-icon-btn" :disabled="loading" aria-label="刷新列表" @click="reload"><reload-outlined /></button>
          </a-tooltip>
          <a-tooltip title="委派编排视图：主智能体 → 子智能体的委派关系图">
            <button class="app-icon-btn" :disabled="loading || !agents.length" aria-label="委派编排视图" @click="openTopo()"><apartment-outlined /></button>
          </a-tooltip>
          <button class="app-btn small" @click="openCreateEntry">新建智能体</button>
          <!-- 批量区（分隔线独立成区，不与搜索/新建挤作一堆）。默认收起，点「批量管理」进入批量模式；
               开关放最右：进出模式自身位置不动；内置智能体不可删，不进勾选范围 -->
          <div v-if="agents.length" class="batch-group">
            <template v-if="batchMode">
              <a-checkbox :checked="allChecked" :indeterminate="someChecked" @change="toggleAll">全选</a-checkbox>
              <button class="app-btn ghost small" :disabled="!selected.length || batchBusy" @click="doBatchExport">导出</button>
              <button class="app-btn ghost small batch-del" :disabled="!selected.length || batchBusy" @click="doBatchDelete">删除</button>
            </template>
            <button class="app-btn ghost small" :class="{ 'batch-on': batchMode }" @click="toggleBatchMode">{{ batchMode ? '退出管理' : '批量管理' }}</button>
          </div>
        </div>
      </div>

      <div class="app-page-body">
        <!-- 加载态用骨架屏占住卡片网格：整页 spinner 会让列表在慢网络下「闪成空白」，
             骨架保持了版式，用户视线不用重新找位置 -->
        <div v-if="loading" class="ap-grid" aria-busy="true" aria-label="智能体列表加载中">
          <div v-for="i in 6" :key="'sk' + i" class="ap-card ap-skel">
            <a-skeleton active :avatar="{ shape: 'square', size: 32 }" :paragraph="{ rows: 2 }" :title="false" />
          </div>
        </div>

        <div v-else-if="!agents.length" class="ap-empty">
          <div class="ap-empty-t">还没有智能体</div>
          <div class="ap-empty-d">
            一个智能体就是一组预设：写好角色提示词、圈定知识库范围、按需开启能力；模型在对话页选择。
            对话时在输入框上方切换，这一轮问答就按它的配置走；没配置的维度沿用系统设置。
          </div>
          <button class="app-btn small" @click="openCreateEntry">新建第一个智能体</button>
        </div>

        <div v-else-if="!sections.length" class="ap-empty">
          <div class="ap-empty-t">没有匹配的智能体</div>
          <div class="ap-empty-d">没有名称或描述包含「{{ keyword }}」的智能体。</div>
          <button class="app-btn ghost small" @click="keyword = ''">清除搜索</button>
        </div>

        <!-- 子智能体不再与主智能体混排：主智能体一组，子智能体单独一组 -->
        <div v-else class="ap-groups">
          <section v-for="sec in sections" :key="sec.key" class="ap-group">
            <!-- 只剩主智能体一组时不显示组头 -->
            <div v-if="sections.length > 1 || sec.key !== 'main'" class="ap-group-head">
              <span class="ap-group-title">{{ sec.title }}</span>
              <span v-if="sec.hint" class="ap-group-hint">{{ sec.hint }}</span>
              <span class="ap-group-count">{{ sec.members.length }}</span>
            </div>
            <div class="ap-grid">
              <!-- 卡片点击直达配置：仅可管理的智能体（不可管理时点卡片不做任何事，
                   否则弹出的编辑框保存必被后端拒绝，是"点了报错"的死路）。
                   信息架构：徽章与状态点说身份/发布态 → 一行描述 → meta 行说「资料/能力/委派/更新」
                   → 操作收敛为 试一试 + 配置 + ⋯ 菜单（低频与破坏性动作进菜单） -->
              <article v-for="a in sec.members" :key="sec.key + '-' + a.id" class="ap-card"
                       :class="{ 'ap-card-readonly': !a.manageable, 'ap-card-disabled': isDisabledAgent(a) }"
                       @click="a.manageable && openEdit(a)">
                <!-- 状态点：绿=公开链接已发布，灰=未发布。颜色之外配 title 文字，不单靠颜色编码 -->
                <span v-if="showPubDot(a)" class="ap-dot" :class="a.published === 1 ? 'pub' : 'off'"
                      :title="a.published === 1 ? '公开链接已发布：拿到链接的人可免登录对话，点 ⋯ → 发布管理 查看链接' : '公开链接未发布'"></span>
                <div class="ap-card-head">
                  <a-checkbox v-if="batchMode && !isBuiltin(a) && !isPreset(a)" class="ap-check" :checked="selected.includes(a.id)"
                              @click.stop @change="toggleSelect(a.id)" />
                  <AgentAvatar :agent="a" :size="24" />
                  <span class="ap-name" :title="a.name">{{ a.name }}</span>
                  <span v-if="isDefault(a) || isBuiltin(a) || isPreset(a) || isSub(a) || isDisabledAgent(a)" class="ap-card-tags">
                    <span v-if="isDisabledAgent(a)" class="ap-tag-disabled" title="已停用：对话页不可选，已有会话与分享链接不可用；配置与历史版本保留">⏸ 已停用</span>
                    <span v-if="isDefault(a)" class="ap-tag-default" title="默认智能体：对话页预选">★ 默认</span>
                    <span v-if="isBuiltin(a)" class="ap-tag-builtin" title="系统默认智能体：全员可用，仅管理员可配置"><lock-outlined />内置</span>
                    <span v-else-if="isPreset(a)" class="ap-tag-builtin" title="平台内置助手：全员可用，仅平台超级管理员可配置"><lock-outlined />内置</span>
                    <span v-if="isSub(a)" class="ap-tag-sub">子智能体</span>
                  </span>
                </div>
                <p class="ap-desc" :title="a.description || ''">{{ a.description || '未填写描述' }}</p>
                <div class="ap-meta">
                  <span class="ap-meta-i" title="资料范围"><database-outlined />{{ scopeText(a) }}</span>
                  <span v-if="capSummary(a)" class="ap-meta-i" :title="capSummaryTitle(a)"><control-outlined />{{ capSummary(a) }}</span>
                  <span v-if="delegText(a)" class="ap-meta-i ap-meta-link" title="在委派编排视图中查看完整链路" @click.stop="openTopo(a)">
                    <apartment-outlined />{{ delegText(a) }}
                  </span>
                  <span v-if="updatedAgo(a)" class="ap-meta-i ap-meta-time" :title="'配置最后保存于 ' + fmtTime(a.updateTime || a.createTime)"><history-outlined />{{ updatedAgo(a) }}</span>
                </div>
                <div class="ap-card-foot">
                  <!-- 管理入口按后端回填的 manageable 收起：不可管理的智能体不给"点了报错"的死路
                       （写路径后端还会按归属二次判定）。
                       「试一试」新开一条空白对话并预选该智能体——配置完立刻验证，不用去对话页手动找人；
                       子智能体不参与直接对话，不给这个入口 -->
                  <button v-if="!isSub(a) && !isDisabledAgent(a)" class="app-btn small ap-btn-try" @click.stop="tryAgent(a)">试一试</button>
                  <template v-if="a.manageable">
                    <button class="app-btn ghost small" @click.stop="openEdit(a)">配置</button>
                    <a-dropdown placement="bottomRight" :trigger="['click']">
                      <button class="ap-more-btn" aria-label="更多操作" @click.stop><more-outlined /></button>
                      <template #overlay>
                        <a-menu>
                          <!-- 停用期间分享链接本就失效：发布管理没有可做的事，先启用再发布 -->
                          <a-menu-item v-if="!isPreset(a) && !isDisabledAgent(a)" key="pub" @click="openPublish(a)">发布管理</a-menu-item>
                          <a-menu-item key="copy" @click="copyAgent(a)">复制</a-menu-item>
                          <a-menu-item key="export" @click="exportAgent(a)">导出 JSON</a-menu-item>
                          <a-menu-item v-if="!isPreset(a)" key="ver" @click="openEdit(a); openVersions()">历史版本</a-menu-item>
                          <!-- 「设为默认」是全局动作（影响所有人下拉的预选），后端仅管理员放行；
                               平台预置是能力型助手，不能设为全员默认 -->
                          <a-menu-item v-if="canSetDefault(a)" key="def" @click="doSetDefault(a.id)">设为默认</a-menu-item>
                          <!-- 停用/启用：生命周期动作，与保存解耦（点一下立即生效）；默认智能体后端拒绝停用 -->
                          <a-menu-item key="disabled" :danger="!isDisabledAgent(a)" @click="toggleDisabled(a)">
                            {{ isDisabledAgent(a) ? '启用' : '停用' }}
                          </a-menu-item>
                          <!-- 内置智能体不提供删除入口（后端也会拒绝），避免出现"点了报错"的死路 -->
                          <a-menu-item v-if="!isBuiltin(a) && !isPreset(a)" key="del" danger @click="confirmDelete(a)">删除</a-menu-item>
                        </a-menu>
                      </template>
                    </a-dropdown>
                  </template>
                  <span v-else class="ap-readonly-hint">{{ isDisabledAgent(a)
                    ? '已停用'
                    : (isBuiltin(a) ? '系统内置 · 管理员可配置' : (isPreset(a) ? '系统内置 · 仅平台管理员可配置' : '仅可使用')) }}</span>
                </div>
              </article>
            </div>
          </section>
        </div>
      </div>
  </div>
</template>

<script setup>
// 智能体列表视图（页头筛选 / 批量区 / 卡片网格 / 空态）：从 AgentsPage.vue 抽出。
// 状态经 provide('agentPageCtx') 交进来（筛选、批量勾选与卡片动作都在页面侧），
// 本组件只负责列表这一屏的渲染。
import { inject } from 'vue'
import { ReloadOutlined, SearchOutlined, ApartmentOutlined, MoreOutlined, LockOutlined,
         DatabaseOutlined, ControlOutlined, HistoryOutlined } from '@ant-design/icons-vue'
import AgentAvatar from '../../components/AgentAvatar.vue'

const ctx = inject('agentPageCtx')
const {
  FILTERS, agents, sections, loading, filter, sortBy, keyword, typeCounts,
  batchMode, selected, allChecked, someChecked, toggleSelect, toggleAll, toggleBatchMode,
  batchBusy, doBatchExport, doBatchDelete, reload, openTopo, openCreateEntry, openEdit, tryAgent,
  openPublish, copyAgent, exportAgent, openVersions, doSetDefault, toggleDisabled, confirmDelete,
  isDefault, isBuiltin, isPreset, isSub, isDisabledAgent, canSetDefault, showPubDot,
  scopeText, capSummary, capSummaryTitle, delegText, updatedAgo, fmtTime
} = ctx
</script>

<style scoped src="./AgentsPage.css"></style>
