<template>
<a-modal v-model:open="topoOpen" title="委派编排视图" :width="1000" :footer="null" class="ap-topo-modal">
      <div class="ap-topo-head">
        <div class="ap-topo-seg">
          <button type="button" :class="{ on: topoMode === 'list' }" @click="topoMode = 'list'">列表</button>
          <button type="button" :class="{ on: topoMode === 'topo' }" :disabled="!topoFocus" @click="topoMode = 'topo'">拓扑</button>
        </div>
        <div class="ap-topo-sum">
          <span>主智能体 <b>{{ topoSummary.mains }}</b></span>
          <span>子智能体 <b>{{ topoSummary.subs }}</b></span>
          <span :class="{ warn: topoSummary.orphans > 0 }" :title="topoOrphanTitle">未进入清单 <b>{{ topoSummary.orphans }}</b></span>
          <span :class="{ danger: topoSummary.missing > 0 }">失效引用 <b>{{ topoSummary.missing }}</b></span>
        </div>
      </div>

      <!-- 列表：行内直接看委派，点一行进聚焦拓扑 -->
      <template v-if="topoMode === 'list'">
        <div class="ap-topo-bar">
          <input v-model.trim="topoQuery" class="ap-topo-q" type="text" placeholder="搜索主智能体名称 / 描述" />
          <button v-for="f in topoFilters" :key="f.key" type="button" class="ap-topo-chip"
                  :class="{ on: topoFilter === f.key }" @click="topoFilter = f.key">{{ f.label }}<em>{{ f.count }}</em></button>
        </div>
        <div v-if="!topoFiltered.length" class="ap-topo-empty">
          {{ topoRows.length ? '没有匹配的智能体' : '还没有主智能体' }}
        </div>
        <template v-else>
          <div class="ap-topo-thead">
            <span class="c-name">主智能体</span>
            <span class="c-sub">委派子智能体</span>
            <span class="c-st">状态</span>
          </div>
          <div ref="topoListEl" class="ap-topo-rows" @scroll="onTopoScroll">
            <div :style="{ height: topoWin.padTop + 'px' }"></div>
            <div v-for="r in topoWin.rows" :key="r.agent.id" class="ap-topo-row"
                 :class="{ sel: topoFocusId === r.agent.id }" @click="focusTopo(r.agent)">
              <span class="c-name">
                <AgentAvatar :agent="r.agent" :size="24" />
                <span class="ap-topo-who">
                  <b>{{ r.agent.name }}</b>
                  <small>{{ r.agent.description || '未填写描述' }}</small>
                </span>
              </span>
              <span class="c-sub">
                <template v-if="r.subs.length">
                  <span v-for="s in r.subs.slice(0, 3)" :key="s.id" class="ap-topo-tg">{{ s.name }}</span>
                  <span v-if="r.subs.length > 3" class="ap-topo-tg more">+{{ r.subs.length - 3 }}</span>
                </template>
                <span v-else class="ap-topo-unb">不限（全部可派遣）</span>
              </span>
              <span class="c-st">
                <span v-if="r.missingIds.length" class="ap-topo-badge err">失效引用 {{ r.missingIds.length }}</span>
                <span v-else-if="r.subs.length" class="ap-topo-badge ok">已配置</span>
                <span v-else class="ap-topo-badge">默认不限</span>
              </span>
            </div>
            <div :style="{ height: topoWin.padBottom + 'px' }"></div>
          </div>
          <div class="ap-topo-foot">
            显示 {{ topoWin.from }}–{{ topoWin.to }} / {{ topoFiltered.length }}
            <span class="sp"></span>
            <span>滚轮浏览 · 点任意一行看委派链路</span>
          </div>
        </template>
      </template>

      <!-- 聚焦拓扑：画布只随这一位的委派数增长，与智能体总量无关 -->
      <template v-else-if="topoFocus">
        <div class="ap-topo-crumb">
          <button type="button" class="app-link-btn" @click="topoMode = 'list'">← 返回列表</button>
          <span class="sep">/</span>
          <b>{{ topoFocus.agent.name }}</b>
          <span class="sep">/</span>
          <span>{{ topoFocus.subs.length ? `委派 ${topoFocus.subs.length} 个子智能体` : '未配置委派（默认不限）' }}</span>
          <span class="sp"></span>
          <a-select :value="topoFocus.agent.id" :options="topoMainOptions" size="small" show-search
                    option-filter-prop="label" style="width: 200px" @change="v => (topoFocusId = v)" />
          <button v-if="topoFocus.agent.manageable" type="button" class="app-btn small"
                  @click="openEdit(topoFocus.agent); topoOpen = false">编辑委派</button>
        </div>
        <div class="ap-topo-legend">
          <span class="ap-lg"><span class="ap-lg-dot main" />主智能体</span>
          <span class="ap-lg"><span class="ap-lg-dot sub" />子智能体</span>
          <span class="ap-lg"><svg width="30" height="8"><line x1="0" y1="4" x2="30" y2="4" class="ap-edge miss" /></svg>失效引用（子智能体已删除）</span>
          <span class="ap-lg">悬停高亮链路 · 点击节点进配置</span>
        </div>
        <div v-if="!topoGraph.nodes.length" class="ap-topo-empty">
          这一位没有配置委派：清单为空时默认允许派遣全部子智能体。到「高级设置 → 子智能体委派」里勾选即可收窄。
        </div>
        <div v-else class="ap-topo-canvas">
          <svg :viewBox="`0 0 ${topoGraph.W} ${topoGraph.H}`" :width="topoGraph.W" :height="topoGraph.H" class="ap-topo-svg">
            <path v-for="e in topoGraph.edges" :key="e.key" :d="e.d" class="ap-edge" :class="[edgeCls(e), { miss: e.miss }]" />
            <g v-for="n in topoGraph.nodes" :key="'n' + n.key" class="ap-node" :class="nodeCls(n.key)"
               @mouseenter="topoHover = n.key" @mouseleave="topoHover = ''"
               @click="n.agent && n.agent.manageable ? (openEdit(n.agent), topoOpen = false) : null">
              <rect :x="n.x" :y="n.y" :width="TOPO.subW" :height="TOPO.rowH" rx="8"
                    class="ap-nrect" :class="n.miss ? 'miss' : 'sub'" />
              <text class="ap-nname" :x="n.x + 12" :y="n.y + 22">{{ n.miss ? '已删除的子智能体' : trunc(n.agent.name, SUB_NAME) }}</text>
              <text class="ap-ndesc" :x="n.x + 12" :y="n.y + 40">{{ n.miss ? `#${n.id}` : trunc(n.agent.description || '未填写描述', SUB_LINE) }}</text>
              <text class="ap-nmeta" :x="n.x + 12" :y="n.y + 56">{{ n.miss ? '该委派不会生效' : subMeta(n.agent) }}</text>
            </g>
            <g class="ap-node" :class="nodeCls('m')" @mouseenter="topoHover = 'm'" @mouseleave="topoHover = ''"
               @click="topoFocus.agent.manageable ? (openEdit(topoFocus.agent), topoOpen = false) : null">
              <rect :x="topoGraph.mainX" :y="topoGraph.mainY" :width="TOPO.nodeW" :height="TOPO.rowH" rx="8" class="ap-nrect main" />
              <text class="ap-nname" :x="topoGraph.mainX + 12" :y="topoGraph.mainY + 22">{{ trunc(topoFocus.agent.name, MAIN_NAME) }}</text>
              <text class="ap-ndesc" :x="topoGraph.mainX + 12" :y="topoGraph.mainY + 40">{{ trunc(topoFocus.agent.description || '未填写描述', MAIN_LINE) }}</text>
              <text class="ap-nmeta" :x="topoGraph.mainX + 12" :y="topoGraph.mainY + 56">{{ topoFocus.subs.length ? `委派 ${topoFocus.subs.length} 个子智能体` : '委派不限（默认全部）' }}</text>
            </g>
          </svg>
        </div>
        <div v-if="topoSummary.orphans" class="ap-topo-note">
          <span>{{ topoSummary.orphans }} 个子智能体没进入任何委派清单：{{ topoOrphanNames }}</span>
          <span class="sp"></span>
          <span>{{ topoSummary.defaultMains ? '清单为空的主智能体派遣不受限' : '所有主智能体都配了清单，它们暂时派不动' }}</span>
        </div>
      </template>
    </a-modal>

<a-modal v-model:open="createOpen" title="新建智能体" :width="680" :footer="null" class="ap-create-modal" destroy-on-close>
      <p class="ap-block-hint" style="margin-top:0">
        从一个现有智能体复制起步，或从空白创建。复制会带出名称、描述、提示词、资料范围与能力配置，创建后均可修改。
      </p>
      <div class="ap-tpl-grid">
        <button class="ap-tpl" type="button" @click="startBlank">
          <span class="ap-tpl-ic"><plus-outlined /></span>
          <b>空白创建</b><small>从零配置提示词、能力与资料范围</small>
        </button>
        <button v-for="a in copyableAgents" :key="a.id" class="ap-tpl" type="button" @click="copyAgent(a)">
          <span class="ap-tpl-ic"><AgentAvatar :agent="a" :size="24" /></span>
          <b>{{ a.name }}</b><small>{{ a.description || '未填写描述' }}</small>
        </button>
      </div>
      <div class="ap-tpl-foot">
        <button class="app-btn ghost small" type="button" @click="pickImportFile"><import-outlined /> 导入 JSON 配置</button>
        <span class="ap-hint">导入「导出 JSON」或「批量管理 → 导出」生成的文件；载入后可先检查再保存</span>
      </div>
      <input ref="importInput" type="file" accept="application/json,.json" class="ap-import-input" @change="onImportFile" />
    </a-modal>
</template>

<script setup>
// 委派编排视图 + 新建入口：从 AgentsPage.vue 抽出（两个弹窗共用页面上下文）。
import { inject } from 'vue'
import { PlusOutlined, ImportOutlined } from '@ant-design/icons-vue'
import AgentAvatar from '../../components/AgentAvatar.vue'

const ctx = inject('agentPageCtx')
const {
  topoOpen, topoMode, topoQuery, topoFilter, topoFilters, topoRows, topoFiltered, topoSummary,
  topoOrphanTitle, topoOrphanNames, topoFocusId, topoFocus, topoMainOptions, topoHover,
  topoGraph, topoWin, topoListEl, onTopoScroll, focusTopo, edgeCls, nodeCls, subMeta, trunc,
  TOPO, MAIN_NAME, MAIN_LINE, SUB_NAME, SUB_LINE, openEdit,
  createOpen, copyableAgents, startBlank, copyAgent, pickImportFile, onImportFile, importInput
} = ctx
</script>

<style scoped src="./AgentsPage.css"></style>
