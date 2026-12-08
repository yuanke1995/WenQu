<template>
  <a-modal :open="open" title="导入资料" :width="640" :footer="null"
           @update:open="v => emit('update:open', v)">
    <div class="imp-row">
      <span class="imp-label">导入到</span>
      <a-select v-model:value="target" :options="targetOptions" style="width:260px"
                :disabled="importing || !!fixedKbId" @change="onTargetChange" />
    </div>

    <a-upload-dragger :before-upload="onFile" :show-upload-list="false"
                      :accept="acceptExts" multiple :disabled="importing || !target" style="margin-top:10px">
      <p class="ant-upload-drag-icon"><inbox-outlined /></p>
      <p class="ant-upload-text">点击或拖拽文件到此处，可多选</p>
      <p class="ant-upload-hint">
        支持 {{ allowedExts.join(' / ') }}，也可上传只装这些文件的 zip；单次最多 500 篇
      </p>
    </a-upload-dragger>

    <div v-if="pending.length" class="imp-files">
      <div v-for="(f, i) in pending" :key="i" class="imp-file">
        <file-outlined class="imp-ic" />
        <span class="imp-name" :title="f.name">{{ f.name }}</span>
        <span class="imp-size">{{ fmtSize(f.size) }}</span>
        <button class="imp-x" :disabled="importing" title="移除" @click="removeFile(i)"><close-outlined /></button>
      </div>
    </div>

    <a-spin :spinning="previewing">
      <div v-if="error" class="imp-error">{{ error }}</div>
      <div v-if="preview" class="imp-preview">
        <div class="imp-summary">
          <span>共 <b>{{ preview.total }}</b> 个文档</span>
          <span v-if="preview.conflicts" class="conflict">同名冲突 <b>{{ preview.conflicts }}</b></span>
          <span v-else class="ok">无同名冲突</span>
          <span v-if="preview.unsupported" class="muted">跳过 {{ preview.unsupported }}</span>
          <span class="sp"></span>
          <span class="imp-kb">{{ preview.kbName }}</span>
        </div>
        <div class="imp-list">
          <div v-for="d in preview.documents" :key="d.fileName" class="imp-item">
            <file-outlined class="imp-ic" />
            <span class="imp-name" :title="d.fileName">{{ d.fileName }}</span>
            <span class="imp-type">{{ (d.fileType || 'file').toUpperCase() }}</span>
            <span v-if="d.skipReason" class="imp-tag muted">{{ d.skipReason }}</span>
            <template v-else>
              <span v-if="d.exists" class="imp-tag warn">已存在</span>
              <span v-if="d.missingSourceFile" class="imp-tag err">源文件缺失</span>
            </template>
          </div>
        </div>
        <div v-if="preview.conflicts" class="imp-strategy">
          <span class="imp-label">同名冲突</span>
          <a-radio-group v-model:value="strategy" size="small">
            <a-radio-button value="replace">替换</a-radio-button>
            <a-radio-button value="skip">跳过</a-radio-button>
            <a-radio-button value="keepBoth">保留两份</a-radio-button>
          </a-radio-group>
        </div>
      </div>
    </a-spin>

    <div v-if="result" class="imp-result">
      <div class="imp-summary">
        <span class="ok">成功 {{ result.ok }}</span>
        <span v-if="result.skipped">跳过 {{ result.skipped }}</span>
        <span v-if="result.failed" class="conflict">失败 {{ result.failed }}</span>
        <span class="sp"></span>
        <span class="imp-kb">{{ strategyLabel(result.strategy) }}</span>
      </div>
      <div class="imp-list">
        <div v-for="r in result.results" :key="r.fileName" class="imp-item">
          <check-circle-outlined v-if="r.success && !r.skipped" class="imp-ic ok" />
          <minus-circle-outlined v-else-if="r.skipped" class="imp-ic muted" />
          <close-circle-outlined v-else class="imp-ic err" />
          <span class="imp-name" :title="r.fileName">{{ r.renamedTo || r.fileName }}</span>
          <span class="imp-msg">{{ r.msg || (r.skipped ? '已跳过' : '已提交解析') }}</span>
        </div>
      </div>
    </div>

    <div class="imp-foot">
      <span class="imp-hint">解析在后台队列执行，可在文档页查看进度</span>
      <span class="sp"></span>
      <a-button @click="emit('update:open', false)">{{ result ? '完成' : '取消' }}</a-button>
      <a-button type="primary" :disabled="!preview || !!result" :loading="importing" @click="doImport">
        开始导入
      </a-button>
    </div>
  </a-modal>
</template>

<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { message } from 'ant-design-vue'
import {
  CheckCircleOutlined, CloseCircleOutlined, CloseOutlined, FileOutlined, InboxOutlined, MinusCircleOutlined
} from '@ant-design/icons-vue'
import { getRuntimeConfig, importKnowledgeBase, previewKnowledgeBaseImport } from '../api'

const props = defineProps({
  open: { type: Boolean, default: false },
  kbList: { type: Array, default: () => [] },
  defaultKbId: { type: String, default: '' },
  fixedKbId: { type: String, default: '' }
})
const emit = defineEmits(['update:open', 'done'])

/** 支持的格式以服务端解析器声明为准（与文档页上传同一份清单） */
const allowedExts = ref(['csv', 'docx', 'md', 'pdf', 'ppt', 'pptx', 'txt', 'xlsx'])
const acceptExts = computed(() => ['.zip', ...allowedExts.value.map(e => '.' + e)].join(','))

const target = ref('')
const pending = ref([])
const preview = ref(null)
const previewing = ref(false)
const importing = ref(false)
const strategy = ref('replace')
const result = ref(null)
const error = ref('')
/** 预览请求序号：并发预览只让最后一次发出的请求落屏 */
let previewSeq = 0

const targetOptions = computed(() => (props.kbList || [])
  .filter(k => k.builtin !== 1 && k.archived !== 1)
  .map(k => ({ value: k.id, label: k.name + (k.embeddingRef ? '' : '（未绑定向量模型）') })))

onMounted(async () => {
  try {
    const r = await getRuntimeConfig()
    const exts = r?.data?.upload?.allowedExts
    if (Array.isArray(exts) && exts.length) allowedExts.value = exts
  } catch (e) { /* 保持默认清单 */ }
})

watch(() => props.open, v => {
  if (!v) return
  target.value = props.fixedKbId || props.defaultKbId || targetOptions.value[0]?.value || ''
  pending.value = []
  preview.value = null
  result.value = null
  error.value = ''
  strategy.value = 'replace'
})

async function onFile (f) {
  if (!target.value) { message.warning('请先选择目标知识库'); return false }
  if (pending.value.some(x => x.name === f.name && x.size === f.size)) return false
  pending.value.push(f)
  result.value = null
  await loadPreview()
  return false
}

function removeFile (i) {
  pending.value.splice(i, 1)
  result.value = null
  if (pending.value.length) loadPreview()
  else { preview.value = null; error.value = '' }
}

async function loadPreview () {
  if (!pending.value.length || !target.value) return
  // 多选时 before-upload 会逐个同步触发，多个预览请求并发；只认最后一次发出的结果，
  // 否则先发后到的响应会把清单覆盖成「只含当时已选文件」的旧快照
  const seq = ++previewSeq
  previewing.value = true
  error.value = ''
  try {
    const r = await previewKnowledgeBaseImport(target.value, pending.value.slice())
    if (seq !== previewSeq) return
    preview.value = r.data || null
    if (preview.value?.conflicts) strategy.value = 'replace'
  } catch (e) {
    if (seq !== previewSeq) return
    preview.value = null
    error.value = e.message || '读取文件失败'
  } finally {
    if (seq === previewSeq) previewing.value = false
  }
}

function onTargetChange () {
  result.value = null
  if (pending.value.length) loadPreview()
}

async function doImport () {
  if (!preview.value || !pending.value.length || !target.value) return
  importing.value = true
  try {
    const r = await importKnowledgeBase(target.value, pending.value, strategy.value)
    if (r.success === false) { message.error(r.msg || '导入失败'); return }
    result.value = r.data || null
    message.success(`导入完成：成功 ${result.value?.ok || 0}/${result.value?.total || 0}`)
    emit('done', target.value)
  } catch (e) {
    message.error(e.message || '导入失败')
  } finally {
    importing.value = false
  }
}

function fmtSize (n) {
  if (!n) return ''
  if (n >= 1024 * 1024) return (n / 1024 / 1024).toFixed(1) + 'MB'
  if (n >= 1024) return Math.round(n / 1024) + 'KB'
  return n + 'B'
}

function strategyLabel (s) {
  return { replace: '同名替换', skip: '同名跳过', keepBoth: '同名保留两份' }[s] || ''
}
</script>

<style scoped>
.imp-row { display: flex; align-items: center; gap: 8px; }
.imp-label { font-size: 12px; color: var(--app-text2); }
.imp-hint { font-size: 11px; color: var(--app-text3); }
.imp-error { margin-top: 10px; color: var(--app-danger); font-size: 12px; }
.imp-files { margin-top: 10px; border: 1px solid var(--app-border); border-radius: 6px; max-height: 140px; overflow-y: auto; }
.imp-file { display: flex; align-items: center; gap: 8px; padding: 5px 10px; font-size: 11.5px; }
.imp-file + .imp-file { border-top: 1px solid var(--app-border); }
.imp-size { color: var(--app-text3); font-size: 10.5px; flex: none; }
.imp-x { border: 0; background: none; color: var(--app-text3); cursor: pointer; padding: 0 2px; }
.imp-x:hover { color: var(--app-danger); }
.imp-preview, .imp-result { margin-top: 12px; border: 1px solid var(--app-border); border-radius: 8px; overflow: hidden; }
.imp-summary { display: flex; align-items: center; gap: 12px; padding: 8px 10px; background: var(--app-panel-2);
  font-size: 11.5px; color: var(--app-text3); }
.imp-summary b { color: var(--app-text); }
.imp-summary .conflict { color: var(--app-warn-text); }
.imp-summary .ok { color: var(--app-ok); }
.imp-summary .muted { color: var(--app-text3); }
.imp-summary .sp, .imp-foot .sp { flex: 1; }
.imp-kb { margin-left: auto; color: var(--app-text2); }
.imp-list { max-height: 230px; overflow-y: auto; }
.imp-item { display: flex; align-items: center; gap: 8px; padding: 6px 10px; border-top: 1px solid var(--app-border);
  font-size: 11.5px; }
.imp-ic { color: var(--app-text3); flex: none; }
.imp-ic.ok { color: var(--app-ok); }
.imp-ic.err { color: var(--app-danger); }
.imp-ic.muted { color: var(--app-text3); }
.imp-name { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: var(--app-text); }
.imp-type { font-size: 9px; color: var(--app-text3); background: var(--app-panel-2); border: 1px solid var(--app-border);
  border-radius: 3px; padding: 0 4px; }
.imp-tag { font-size: 9.5px; border-radius: 3px; padding: 1px 5px; }
.imp-tag.warn { color: var(--app-warn-text); background: var(--app-warn-weak); }
.imp-tag.err { color: var(--app-danger); background: var(--app-danger-weak); }
.imp-tag.muted { color: var(--app-text3); background: var(--app-panel-2); }
.imp-msg { font-size: 10.5px; color: var(--app-text3); max-width: 220px; overflow: hidden; text-overflow: ellipsis;
  white-space: nowrap; }
.imp-strategy { display: flex; align-items: center; gap: 10px; padding: 8px 10px; border-top: 1px solid var(--app-border);
  background: var(--app-warn-weak); }
.imp-foot { display: flex; align-items: center; gap: 8px; margin-top: 14px; }
</style>
