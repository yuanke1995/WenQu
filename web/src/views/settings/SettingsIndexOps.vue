<template>
  <!-- 索引与健康页签：关键词索引漂移观察（已索引数 vs 库内块数）、向量索引库门诊断、知识库健康。
       三个动作接口均仅管理员；重建/清空为后台执行或下次解析增量写回，不阻塞本页。
       与「运行状态」分开放的缘故见上方页签条注释 -->
  <template v-if="current === 'maintenance' && maintTab === 'index'">
    <div class="key-usage-body sched-pane">
      <div class="idx-ops">
        <div class="idx-ops-head">
          <span class="cfg-sub">检索索引</span>
          <a-tooltip title="刷新索引状态">
            <button class="app-icon-btn" aria-label="刷新检索索引状态" :disabled="idxLoading" @click="loadIndexOps">
              <reload-outlined />
            </button>
          </a-tooltip>
        </div>
        <div class="idx-ops-row">
          <span class="idx-ops-name">关键词索引</span>
          <span class="audit-chip" :class="idxStats.available ? 'pass' : 'fail'">
            {{ idxStats.engine || '—' }} · {{ idxStats.available ? '可用' : '不可用' }}
          </span>
          <span v-if="idxStats.indexedCount != null || idxStats.mysqlCount != null" class="key-dim">
            已索引 <b>{{ idxStats.indexedCount ?? '—' }}</b> / 库内有效块 <b>{{ idxStats.mysqlCount ?? '—' }}</b>
            <a-tooltip v-if="idxDrift" title="已索引数与库内有效块数不一致（写入为最终一致 + 写失败会累积），可执行全量重建对齐">
              <span class="sched-err">!</span>
            </a-tooltip>
          </span>
          <span v-if="(idxStats.writeFailCount || 0) > 0" class="audit-chip fail">写失败 {{ idxStats.writeFailCount }}</span>
          <span v-if="!idxStats.available && idxStats.unavailableReason" class="key-dim">（{{ idxStats.unavailableReason }}）</span>
          <span class="idx-ops-act">
            <button class="app-btn ghost sm" :disabled="idxBusy" @click="doIndexReindex">全量重建</button>
            <a-popconfirm title="清空后解析/重解析会增量写回，也可再点「全量重建」" @confirm="doIndexClear">
              <button class="app-btn ghost sm" :disabled="idxBusy">清空</button>
            </a-popconfirm>
          </span>
        </div>
        <div class="idx-ops-row">
          <span class="idx-ops-name">向量索引诊断</span>
          <a-select v-model:value="diagKbId" size="small" style="width: 220px" show-search
                    option-filter-prop="label" :options="idxKbOptions" placeholder="选择知识库" />
          <button class="app-btn ghost sm" :disabled="!diagKbId || diagLoading" @click="doVectorDiagnose">诊断</button>
          <a-popconfirm v-if="diag && !diag.error && diag.kbGateUsable === false"
                        title="DROP 该库索引后按当前向量模型重新写回（异步，耗时取决于块数）？存量向量会补上 ACL 标签"
                        @confirm="doRebuildKb">
            <button class="app-btn ghost sm" :disabled="diagRebuilding">同模型重建库向量</button>
          </a-popconfirm>
        </div>
        <div v-if="diag" class="idx-ops-diag">
          <template v-if="diag.error">
            <span><span class="audit-chip fail">诊断失败</span> <span class="key-dim">{{ diag.error }}</span></span>
          </template>
          <template v-else>
            <span>
              <span class="audit-chip" :class="diag.schemaReady ? 'pass' : 'fail'">{{ diag.schemaReady ? '配置字段就绪' : '配置字段缺失' }}</span>
              <span class="key-dim" style="margin-left:8px">
                索引 <code>{{ diag.index }}</code> · 向量 {{ diag.indexedDocs < 0 ? '—' : diag.indexedDocs }} 条 · 抽样带 kbId 标签 {{ diag.docsWithKbIdSampled < 0 ? '—' : diag.docsWithKbIdSampled }} 条
              </span>
            </span>
            <span class="key-dim">{{ diag.hint }}</span>
          </template>
        </div>
      </div>

      <!-- 知识库健康：文档态分布 / 块规模 / 未向量化 / 索引漂移。
           只读聚合不触发修复；漂移与未向量化给出「去哪修」的指引 -->
      <div class="idx-ops">
        <div class="idx-ops-head">
          <span class="cfg-sub">知识库健康</span>
          <a-tooltip title="刷新健康度">
            <button class="app-icon-btn" aria-label="刷新知识库健康度" :disabled="healthLoading" @click="loadHealth">
              <reload-outlined />
            </button>
          </a-tooltip>
        </div>
        <a-alert v-if="healthIndex.drift" type="warning" show-icon style="margin-bottom:6px"
                 :message="`关键词索引漂移：索引 ${healthIndex.indexedCount ?? '—'} ≠ 库内有效块 ${healthIndex.mysqlCount ?? '—'}——可在上方「检索索引」执行全量重建对齐`" />
        <a-table :data-source="healthRows" size="small" row-key="kbId" :loading="healthLoading"
                 :pagination="{ pageSize: 10, size: 'small', hideOnSinglePage: true, showTotal: t => `共 ${t} 条` }"
                 :scroll="{ x: 840 }" :locale="{ emptyText: '暂无知识库数据' }">
          <a-table-column key="kbName" title="知识库" width="220">
            <template #default="{ record }">
              <span>{{ record.kbName }}</span>
              <a-tag v-if="record.builtin" color="gold" style="margin-left:6px">内置</a-tag>
            </template>
          </a-table-column>
          <a-table-column key="docs" title="文档 生效/弃用/解析中/失败" width="230">
            <template #default="{ record }">
              <span>{{ record.docActive }} / {{ record.docDeprecated }} / {{ record.docParsing }} /
                <span :class="{ 'sched-bad': record.docFailed > 0 }">{{ record.docFailed }}</span></span>
            </template>
          </a-table-column>
          <a-table-column key="chunks" title="知识块" width="100">
            <template #default="{ record }">{{ record.chunkTotal }}</template>
          </a-table-column>
          <a-table-column key="recycled" title="回收站块" width="100">
            <template #default="{ record }">
              <a-tooltip v-if="record.chunkRecycled > 0" title="回收站文档（可恢复，超期后连块一起清理）的块：不参与关键词索引">
                <span class="key-dim">{{ record.chunkRecycled }}</span>
              </a-tooltip>
              <span v-else class="key-dim">0</span>
            </template>
          </a-table-column>
          <a-table-column key="nv" title="未向量化" width="110">
            <template #default="{ record }">
              <span :class="{ 'sched-bad': record.chunkNoVector > 0 }">{{ record.chunkNoVector }}</span>
              <a-tooltip v-if="record.chunkNoVector > 0" title="重解析对应文档可补齐（向量模型换绑期间也会暂缺）">
                <span class="sched-err">!</span>
              </a-tooltip>
            </template>
          </a-table-column>
        </a-table>
      </div>
    </div>
  </template>

</template>

<script setup>
import { inject } from 'vue'
import { ReloadOutlined } from '@ant-design/icons-vue'
// 索引与健康页签（从 SettingsPage.vue 抽出）：关键词索引漂移、向量索引库门诊断、知识库健康。
// 只做渲染；取数与动作在 useSettingsIndex。
const {
  current, maintTab, idxLoading, loadIndexOps, idxStats,
  idxDrift, idxBusy, doIndexReindex, doIndexClear, diagKbId,
  idxKbOptions, diagLoading, doVectorDiagnose, diag, diagRebuilding,
  doRebuildKb, healthLoading, loadHealth, healthIndex, healthRows
} = inject('setPageCtx')
</script>

<style scoped src="./SettingsPage.css"></style>
