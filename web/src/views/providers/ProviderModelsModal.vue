<template>
  <!-- 模型管理 -->
  <a-modal :open="showModels" :title="`管理模型 — ${modelProvider ? modelProvider.name : ''}`"
           :width="960" :footer="null" @cancel="emit('cancel')">
    <div class="pv-models-toolbar">
      <button class="app-btn" :disabled="fetching" @click="emit('fetch')">
        <cloud-download-outlined /> {{ fetching ? '拉取中…' : '从服务拉取' }}
      </button>
      <button class="app-btn" @click="emit('add-model')">添加模型</button>
    </div>

    <!-- 拉取候选：搜索 + 按行添加（类型在下方表格可改，无需勾选） -->
    <div v-if="candidates.length" class="pv-candidates">
      <div class="pv-candidates-head">
        <a-input :value="candidateKeyword" size="small" allow-clear
                 placeholder="搜索模型名" class="pv-candidate-search"
                 @update:value="v => emit('update:candidateKeyword', v)" />
        <span class="pv-hint">{{ filteredCandidates.length }} / {{ candidates.length }}</span>
        <button class="app-link-btn" :disabled="!filteredCandidates.length" @click="emit('import-all')">
          全部导入（{{ filteredCandidates.length }}）
        </button>
        <button class="app-link-btn" @click="emit('collapse-candidates')">收起</button>
      </div>
      <div class="pv-candidate-list">
        <div v-for="c in filteredCandidates" :key="c.modelId" class="pv-candidate">
          <span class="pv-candidate-name" :title="c.modelId">{{ c.modelId }}</span>
          <a-tag :color="TYPE_META[c.guessedType]?.color" class="pv-type-tag">{{ TYPE_META[c.guessedType]?.label }}</a-tag>
          <a-tag v-if="c.guessVisionCapable && c.guessedType === 'chat'" color="blue"
                 title="该模型名识别为「聊天+图片理解」一体，加入后图片理解自动预填为支持" class="pv-type-tag">图</a-tag>
          <a-tag v-if="c.exists" class="pv-type-tag" color="default">已登记</a-tag>
          <button class="app-link-btn" :disabled="c.exists || inModels(c.modelId)" @click="emit('add-candidate', c)">
            {{ c.exists || inModels(c.modelId) ? '已加入' : '添加' }}
          </button>
        </div>
        <div v-if="!filteredCandidates.length" class="pv-hint" style="padding:8px 2px">无匹配模型</div>
      </div>
    </div>

    <!-- 已登记模型：表格只做速览（展示名/能力/窗口输出只读汇总），配置统一进「编辑模型配置」弹窗 -->
    <a-table :columns="modelCols" :data-source="models" row-key="rowKey" size="small" :pagination="false">
      <template #bodyCell="{ column, record }">
        <template v-if="column.key === 'modelId'">
          <div class="pm-mid">
            <div class="pm-name" :title="record.modelId">{{ record.modelId || '（未填写模型名）' }}</div>
            <div v-if="record.displayName" class="pm-display">{{ record.displayName }}</div>
          </div>
        </template>
        <template v-else-if="column.key === 'modelType'">
          <!-- 多个 tag 用 flex 容器承载：a-tag 是 inline-block，裸放单元格内换行会因 line-height < 高度而上下压叠 -->
          <div class="pv-tags">
            <a-tag :color="TYPE_META[record.modelType]?.color" class="pv-type-tag">{{ TYPE_META[record.modelType]?.label }}</a-tag>
            <a-tag v-if="record.isNew || rowChanged(record)" color="default" class="pv-type-tag">待保存</a-tag>
          </div>
        </template>
        <template v-else-if="column.key === 'caps'">
          <div class="pv-tags">
            <a-tag v-for="c in capsOf(record)" :key="c" color="blue" class="pv-type-tag">{{ c }}</a-tag>
            <span v-if="!capsOf(record).length" class="pv-hint">—</span>
          </div>
        </template>
        <template v-else-if="column.key === 'ctx'">
          <span class="pm-ctx" :title="ctxTitle(record)">{{ ctxText(record) }}</span>
        </template>
        <template v-else-if="column.key === 'enabled'">
          <a-switch v-model:checked="record.enabled" size="small" />
        </template>
        <template v-else-if="column.key === 'action'">
          <div class="pv-row-actions">
            <button class="app-link-btn" @click="emit('edit-model', record)">编辑</button>
            <!-- 测试按钮即状态：测完原位变为「可达 Nms」（绿）/「失败」（红），悬浮看详情，再点重测 -->
            <a-tooltip :title="testState(record).text || '发一次最小真实调用验证可达性'">
              <button class="app-link-btn" :class="testState(record).ok === true ? 't-ok' : (testState(record).ok === false ? 't-bad' : '')"
                      :disabled="testState(record).loading" @click="emit('test-model', record)">
                {{ testState(record).loading ? '测试中…'
                   : (testState(record).ok === true ? '可达 ' + testState(record).latencyMs + 'ms'
                   : (testState(record).ok === false ? '失败' : '测试')) }}
              </button>
            </a-tooltip>
            <!-- 未点保存前移除都可恢复（关闭弹窗即放弃），无需确认 -->
            <button class="app-link-btn danger" @click="emit('remove-row', record)">移除</button>
          </div>
        </template>
      </template>
    </a-table>

    <div class="pv-models-footer">
      <button class="app-btn primary" :disabled="savingModels" @click="emit('save')">
        {{ savingModels ? '保存中…' : `保存（${models.filter(m => m.modelId && m.modelId.trim() && m.enabled !== false).length} 个启用）` }}
      </button>
    </div>
  </a-modal>
</template>

<script setup>
// 「管理模型」弹窗：从 ProvidersPage.vue 抽出。列表 + 拉取候选 + 单模型测试 + 保存，全部动作 emit。
import { CloudDownloadOutlined } from '@ant-design/icons-vue'
import { TYPE_META } from './providerTypes'
import { modelCols, capsOf, ctxText, ctxTitle } from './useProviderModels'

defineProps({
  showModels: { type: Boolean, default: false },
  modelProvider: { type: Object, default: null },
  models: { type: Array, default: () => [] },
  candidates: { type: Array, default: () => [] },
  candidateKeyword: { type: String, default: '' },
  fetching: { type: Boolean, default: false },
  savingModels: { type: Boolean, default: false },
  filteredCandidates: { type: Array, default: () => [] },
  inModels: { type: Function, required: true },
  rowChanged: { type: Function, required: true },
  testState: { type: Function, required: true }
})
const emit = defineEmits([
  'cancel', 'fetch', 'add-model', 'import-all', 'add-candidate', 'edit-model', 'test-model', 'remove-row', 'save',
  'collapse-candidates', 'update:candidateKeyword'
])
</script>

<style scoped src="./ProvidersPage.css"></style>
