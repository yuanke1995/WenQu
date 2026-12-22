<template>
  <!-- 整块与上方页签条之间留一条缝：页签条自身 margin-bottom 是 0，贴着会喘不过气。
       只在出表单的页签渲染：定时任务的运行状态/日志/索引页签各自有内容，字段块为空，
       留在这里会露出一句按了没反应的「显示工程参数」空态 -->
  <div v-if="showsConfigForm && (cfgGroupsAll.length || engineHiddenCount)" class="cfg-fold-wrap">
    <!-- 工具条只在两组以上出现：单组面板里搜索和「全部展开」都只是在重复那一个标题 -->
    <div v-if="showCfgBar" class="cfg-fold-bar">
      <a-input v-model:value="cfgKeyword" size="small" allow-clear
               placeholder="搜参数名 / 配置键，如 重试、graphrag." style="width: 240px">
        <template #prefix><search-outlined class="res-search-ic" /></template>
      </a-input>
      <span class="key-dim">{{ cfgGroups.length }} 组 · 共 {{ cfgTotalCount }} 项<span v-if="engineHiddenCount && !showEngine">· 另收起 {{ engineHiddenCount }} 项工程参数</span></span>
      <button class="app-link-btn" @click="toggleAllFold">{{ allCfgOpen ? '全部收起' : '全部展开' }}</button>
    </div>
    <div v-if="!cfgGroups.length" class="key-usage-list key-dim">
      <!-- 空组有两种：搜不到，以及整组都是收起的工程参数。后者不说一句，
           看上去就是「这个面板坏了」——「调试设置」11 项全是 tier3，正是这种 -->
      <template v-if="cfgKeyword">没有匹配「{{ cfgKeyword }}」的参数</template>
      <template v-else>
        本组 {{ engineHiddenCount }} 项都是工程参数（排障时才用），当前已收起。
        <button class="app-link-btn" @click="showEngine = true">显示工程参数</button>
      </template>
    </div>
    <div v-for="g in cfgGroups" :key="g.title" class="cfg-fold">
      <!-- 整节都是工程参数的占位行：不把这一节整个抹掉（抹掉会让人以为 schema 里没有超时/图片限制这些事），
           而是留一行「展开本节 N 项」，点一下按节摊开 -->
      <div v-if="g.engineOnly" class="cfg-fold-engine" @click="openEngineSection(g.title)">
        <span class="fold-caret">▸</span>
        <span>展开本节 {{ g.engineOnly }} 项工程参数</span>
        <span class="key-dim">排障/运维用，动之前先看说明</span>
      </div>
      <template v-else>
      <div class="fold-head cfg-fold-head" @click="toggleFold(g.title)">
        <span class="fold-caret">{{ isFoldOpen(g.title) ? '▾' : '▸' }}</span>
        <span>{{ g.title }}</span>
        <span class="cfg-fold-n">{{ g.fields.length }} 项</span>
      </div>
      <template v-if="isFoldOpen(g.title)">
        <template v-for="(blk, i) in g.blocks" :key="i">
          <!-- 超时档位：一次写齐四个超时，避免单项调整配出自相矛盾的组合 -->
          <TimeoutPreset v-if="blk.type === 'timeoutPreset'" :form="form" @apply="applyTimeoutTier" />

          <!-- 常规字段（SchemaField 全量复用：类型控件/条件显隐/参数说明）。
               MCP 的管理界面在「智能体」页的个人 Tab -->
          <template v-else-if="blk.type === 'field'">
            <SchemaField :field="blk.field" :form="form" :tips="TIPS"
                         :source="sources[blk.field.backendKey]" :secret-hints="secretHints">
              <template v-if="probeKey(blk.field)" #extra>
                <button class="app-btn ghost small probe-btn" :disabled="probeStates[probeKey(blk.field)].loading" @click="doProbe(probeKey(blk.field))">
                  {{ probeStates[probeKey(blk.field)].loading ? '测试中…' : '测试连接' }}
                </button>
                <a-tooltip v-if="probeStates[probeKey(blk.field)].result" :title="probeStates[probeKey(blk.field)].result.detail">
                  <span class="probe-chip" :class="probeStates[probeKey(blk.field)].result.available ? 'ok' : 'bad'">
                    {{ probeStates[probeKey(blk.field)].result.available ? '可达' : '不可达' }} {{ probeStates[probeKey(blk.field)].result.latencyMs }}ms
                  </span>
                </a-tooltip>
              </template>
            </SchemaField>
          </template>
        </template>
      </template>
      </template>
    </div>
  </div>
</template>

<script setup>
import { inject } from 'vue'
import SchemaField from '../../components/SchemaField.vue'
import TimeoutPreset from '../../components/TimeoutPreset.vue'
import { SearchOutlined } from '@ant-design/icons-vue'
// 配置字段折叠视图（从 SettingsPage.vue 抽出）：按 schema 分节折叠 + 搜索 + 工程参数占位行。
// 只做渲染；分组计算在 useSettingsFold，字段控件复用 SchemaField。
const {
  showsConfigForm, cfgGroupsAll, engineHiddenCount, isMaintConfig, showCfgBar,
  cfgKeyword, cfgGroups, cfgTotalCount, showEngine, toggleAllFold,
  allCfgOpen, openEngineSection, isFoldOpen, toggleFold, form,
  TIPS, sources, secretHints, probeKey, probeStates,
  doProbe
} = inject('setPageCtx')

/** 耐心档位控件不直接改 prop，由父级把档位值写回表单 */
const applyTimeoutTier = values => {
  if (form?.chat) Object.assign(form.chat, values)
}
</script>

<style scoped src="./SettingsPage.css"></style>
