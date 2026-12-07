<template>
  <div>
    <!-- 文件列表（行式） -->
    <div class="app-card" style="padding:0;overflow:hidden">
      <div class="doc-row head-row">
        <span class="col-check"></span>
        <span class="col-name">文件名</span>
        <span class="col-num">知识块</span>
        <span class="col-num">命中</span>
        <span class="col-size">大小</span>
        <span class="col-status">状态</span>
        <span class="col-time">更新时间</span>
        <span class="col-act">操作</span>
      </div>
      <a-spin :spinning="loading">
        <template v-for="d in docs" :key="d.id">
          <div :class="['doc-row', { 'row-open': expandedDocId === d.id }]" @click="onRowClick(d, $event)">
            <span class="col-check" v-if="canManage"><a-checkbox :checked="selectedKeys.includes(d.id)" @change="e => emit('toggle-select', d.id, e)" /></span>
            <span v-else class="col-check"></span>
            <span class="col-name">
              <button class="doc-toggle" :title="expandedDocId === d.id ? '收起详情' : '展开详情'" @click.stop="emit('toggle-doc', d)">
                <down-outlined :class="{ flip: expandedDocId !== d.id }" />
              </button>
              <span class="file-ic" :style="{ background: typeColor(d.fileType).bg, color: typeColor(d.fileType).fg }">{{ (d.fileType || '?').toUpperCase().slice(0, 4) }}</span>
              <span class="file-name" :title="d.fileName + (d.description ? ' · ' + d.description : '') + (d.sourceUrl ? ' · 来源: ' + d.sourceUrl : '')">
                {{ d.fileName }}<i v-if="d.description" class="file-desc">{{ d.description }}</i>
              </span>
              <span v-if="docTags(d).length" class="doc-tags">
                <a-tag v-for="t in docTags(d)" :key="t" class="doc-tag-chip">{{ t }}</a-tag>
              </span>
            </span>
            <span class="col-num">{{ d.chunkCount || 0 }}</span>
            <span class="col-num">{{ d.hitCount || 0 }}</span>
            <span class="col-size">{{ fmtSize(d.fileSize) }}</span>
            <span class="col-status">
              <a-tooltip v-if="d.status === 0 || d.status === 1 || d.status === 3" :title="chipTip(d)">
                <span v-if="d.status === 0" class="app-pill ok">已入库</span>
                <span v-else-if="d.status === 1" class="app-pill warn">已弃用</span>
                <span v-else class="app-pill err" style="cursor:pointer" @click.stop="emit('show-fail-reason', d)">解析失败</span>
              </a-tooltip>
              <div v-else-if="d.status === 2" class="parse-cell">
                <span class="app-pill warn">解析中</span>
                <span class="parse-bar"><i :style="{ width: (d.parseProgress || 0) + '%' }"></i></span>
                <span class="parse-desc" :title="d.parseDesc || '解析中'">{{ d.parseDesc || '解析中' }}</span>
              </div>
            </span>
            <span class="col-time">{{ fmtTime(d.updateTime || d.createTime) }}</span>
            <span class="col-act">
              <!-- 行内只留「看内容 / 拿文件 / 换状态」三个高频动作，其余全收进 ⋯。 -->
              <template v-if="d.status === 0">
                <button class="app-link-btn" @click="emit('open-kb', d)">知识块</button>
                <button v-if="canManageDoc(d)" class="app-link-btn" @click="emit('toggle-status', d, 1)">弃用</button>
              </template>
              <button v-else-if="d.status === 1 && canManageDoc(d)" class="app-link-btn" @click="emit('toggle-status', d, 0)">启用</button>
              <!-- 源文件下载（个人文件区）：解析中的文档源文件可能正在读写，仅非解析中提供 -->
              <button v-if="d.status !== 2" class="app-link-btn" @click="emit('dl-source', d)">下载</button>
              <a-dropdown v-if="rowMenu(d).length" :trigger="['click']" placement="bottomRight">
                <button class="app-icon-btn row-more" type="button" title="更多操作"><more-outlined /></button>
                <template #overlay>
                  <a-menu @click="info => emit('row-menu', d, String(info && info.key))">
                    <a-menu-item v-for="m in rowMenu(d)" :key="m.key" :disabled="m.disabled">
                      <span :class="{ 'row-danger': m.danger }" :title="m.tip">{{ m.label }}</span>
                    </a-menu-item>
                  </a-menu>
                </template>
              </a-dropdown>
            </span>
          </div>
          <div v-if="expandedDocId === d.id" class="doc-expand">
            <div class="de-grid">
              <div class="de-item de-item-desc">
                <span class="de-k">描述</span>
                <span class="de-v" :class="{ 'de-muted': !d.description }"
                      :title="d.description || ''">{{ d.description || '暂无描述' }}</span>
              </div>
              <div class="de-item">
                <span class="de-k">标签</span>
                <span class="de-v">
                  <template v-if="docTags(d).length">
                    <a-tag v-for="t in docTags(d)" :key="t" class="doc-tag-chip">{{ t }}</a-tag>
                  </template>
                  <span v-else class="de-muted">未设置</span>
                </span>
              </div>
              <div class="de-item">
                <span class="de-k">来源</span>
                <span class="de-v de-ellipsis" :title="d.sourceUrl || '本地上传'">
                  <a v-if="d.sourceUrl" :href="d.sourceUrl" target="_blank" rel="noopener">{{ d.sourceUrl }}</a>
                  <span v-else>本地上传</span>
                </span>
              </div>
              <div class="de-item">
                <span class="de-k">解析</span>
                <span class="de-v">
                  <a-tooltip v-if="d.status === 3" :title="d.failReason || '点击查看失败原因'">
                    <span class="app-pill err" style="cursor:pointer" @click="emit('show-fail-reason', d)">解析失败</span>
                  </a-tooltip>
                  <span v-else-if="d.status === 2" class="de-parsing">{{ d.parseDesc || '解析中' }}<template v-if="d.parseProgress"> · {{ d.parseProgress }}%</template></span>
                  <span v-else class="app-pill" :class="d.status === 0 ? 'ok' : 'warn'">{{ statusText(d.status) }}</span>
                </span>
              </div>
              <div class="de-item">
                <span class="de-k">归属</span>
                <span class="de-v">
                  <span v-if="canManageDoc(d)" class="de-kbwrap"
                        :title="`当前归属：${kbNameOf(d)}，点击切换（决定哪些助手能检索到该文档）`">
                    <database-outlined class="de-kbic" />
                    <a-select :value="kbOf(d)" size="small" :bordered="false" class="de-kb"
                              :options="kbSelectOptions" :dropdown-match-select-width="false"
                              @change="v => emit('move-kb', d, v)" />
                  </span>
                  <template v-else>{{ kbNameOf(d) }}</template>
                </span>
              </div>
            </div>
            <div v-if="canManageDoc(d) || d.status !== 2" class="de-bar">
              <span v-if="canManageDoc(d)" class="de-hint">切换归属会决定哪些助手能检索到该文档</span>
              <span class="de-links">
                <button v-if="d.status !== 2" class="app-link-btn" @click="emit('open-kb', d)">查看知识块</button>
                <button v-if="canManageDoc(d)" class="app-link-btn" @click="emit('open-tag', d)">编辑标签</button>
                <button v-if="d.status !== 2" class="app-link-btn" @click="emit('dl-source', d)">下载源文件</button>
              </span>
            </div>
          </div>
        </template>
        <a-empty v-if="!loading && !docs.length" :description="`暂无匹配文档，点击右上角上传 ${uploadCfg.allowedExts.join(' / ')} 或导入网页`" style="padding:40px 0" />
      </a-spin>
      <div class="doc-foot">
        <span class="sp"></span>
        <span class="doc-foot-note">解析完成后自动参与检索</span>
      </div>
    </div>

    <!-- 上传队列：逐文件展示本轮提交与结果；收起后保留右下角悬浮入口，随时可展开 -->
    <button v-if="uploadQueue.length && queueCollapsed" class="uploadq-pill" type="button"
            @click="emit('update:queueCollapsed', false)">
      <upload-outlined />
      上传队列 · {{ uploading ? uploadPercent + '%' : uploadQueue.length + ' 项' }}
      <span v-if="uploading" class="upl-run">处理中</span>
      <span class="upl-open">展开</span>
    </button>
    <div v-else-if="uploadQueue.length" class="uploadq">
      <div class="uq-head">
        <upload-outlined />
        上传队列（{{ uploadQueue.length }}）
        <span class="sp"></span>
        <span class="uq-pct">{{ uploading ? uploadPercent + '%' : '完成' }}</span>
        <button class="app-link-btn uq-close" @click="emit('update:queueCollapsed', true)">收起</button>
      </div>
      <div v-for="(f, i) in uploadQueue" :key="i" class="uq-row">
        <file-outlined class="uq-ic" />
        <div class="uq-main">
          <div class="uq-name" :title="f.name">{{ f.name }}</div>
          <div class="uq-sub">{{ f.status === 'error' ? '提交失败，可重试' : (f.status === 'done' ? '已提交解析，后台处理中' : '上传中…') }}</div>
          <div class="uq-track"><i :style="{ width: (f.progress || 0) + '%' }"></i></div>
        </div>
        <span :class="['uq-state', f.status]">{{ f.status === 'error' ? '失败' : (f.status === 'done' ? '完成' : (f.progress || 0) + '%') }}</span>
      </div>
    </div>
  </div>
</template>

<script setup>
// 文档列表表格 + 上传队列浮层（从 DocumentsPage.vue 抽出）：纯展示，状态全部由页面持有。
//
// 抽出理由：这一块模板占页面正文一半以上（行内操作、展开详情、解析进度、队列卡片），
// 但自身无状态、无接口调用；抽出来页面正文只剩筛选与批量操作条。
import { DownOutlined, MoreOutlined, DatabaseOutlined, FileOutlined, UploadOutlined } from '@ant-design/icons-vue'
import { fmtSize } from './useDocList'

defineProps({
  docs: { type: Array, default: () => [] },
  loading: { type: Boolean, default: false },
  expandedDocId: { type: String, default: '' },
  selectedKeys: { type: Array, default: () => [] },
  canManage: { type: Boolean, default: false },
  canManageDoc: { type: Function, required: true },
  docTags: { type: Function, required: true },
  rowMenu: { type: Function, required: true },
  statusText: { type: Function, required: true },
  kbOf: { type: Function, required: true },
  kbNameOf: { type: Function, required: true },
  kbSelectOptions: { type: Array, default: () => [] },
  uploadCfg: { type: Object, required: true },
  uploadQueue: { type: Array, default: () => [] },
  uploading: { type: Boolean, default: false },
  uploadPercent: { type: Number, default: 0 },
  queueCollapsed: { type: Boolean, default: false }
})
const emit = defineEmits([
  'toggle-doc', 'row-click', 'toggle-select', 'open-kb', 'open-tag', 'dl-source', 'toggle-status',
  'show-fail-reason', 'row-menu', 'move-kb', 'update:queueCollapsed'
])

// 文件类型图标配色
const typeColor = t => {
  const map = {
    docx: { bg: 'var(--app-info-weak)', fg: 'var(--app-accent)' }, doc: { bg: 'var(--app-info-weak)', fg: 'var(--app-accent)' },
    pdf: { bg: 'var(--app-danger-weak)', fg: 'var(--app-danger-text)' }, xlsx: { bg: 'var(--app-ok-weak)', fg: 'var(--app-ok)' }, xls: { bg: 'var(--app-ok-weak)', fg: 'var(--app-ok)' },
    ppt: { bg: 'var(--app-accent-weak)', fg: 'var(--app-accent)' }, pptx: { bg: 'var(--app-accent-weak)', fg: 'var(--app-accent)' },
    url: { bg: 'var(--app-accent-weak)', fg: 'var(--app-accent)' }
  }
  return map[(t || '').toLowerCase()] || { bg: 'var(--app-panel-2)', fg: 'var(--app-text2)' }
}

/** 状态芯片悬浮：只展示终态描述（解析完成/解析失败…）。
 *  历史数据可能残留"重新解析中"等过程态描述而状态已是已入库——与状态矛盾的过程态不出悬浮 */
const chipTip = d => {
  const desc = d.parseDesc || ''
  if (d.status === 3) return d.failReason || desc || ''
  return desc.startsWith('解析完成') || desc.startsWith('解析失败') ? desc : ''
}

/** 整行都是展开热区：行内勾选、按钮、下拉各自处理，点击不抢展开 */
const onRowClick = (d, e) => {
  if (e.target.closest('button, a, input, label, .ant-checkbox-wrapper, .ant-dropdown-trigger')) return
  emit('row-click', d)
}

const fmtTime = t => {
  if (!t) return '-'
  const d = new Date(t)
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')} ${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`
}
</script>

<style scoped src="./DocumentsPage.css"></style>
