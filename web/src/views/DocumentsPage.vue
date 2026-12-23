<template>
  <div class="app-page" @dragover.prevent @dragenter.prevent="dragDepth++" @dragleave.prevent="dragDepth = Math.max(0, dragDepth - 1)" @drop.prevent="onDrop">
    <div class="app-page-head">
      <a-breadcrumb>
        <a-breadcrumb-item><a @click="router.push('/knowledge')">知识库</a></a-breadcrumb-item>
        <a-breadcrumb-item>{{ currentKbName }}<a-tag v-if="currentKbBuiltin" color="gold" style="margin-left:6px">官方 · 随版本自动同步</a-tag></a-breadcrumb-item>
      </a-breadcrumb>
      <span class="head-stat">{{ summaryText }}</span>
      <!-- 解析队列指示：上传只登记任务，队列逐个执行。让用户看到"在排队"而不是"没反应/丢了" -->
      <a-tooltip v-if="queueText" :title="'上传只登记解析任务，后台队列按并发逐个执行（队列满会直接拒绝新上传，不会先收下再丢）+ 失败任务可点「重解析」重试'">
        <span class="app-pill warn queue-chip">{{ queueText }}</span>
      </a-tooltip>
      <!-- 作废（终态失败）任务：可点击下钻看明细并处理，不是悬空数字 -->
      <a-tooltip v-if="queueStats.dead > 0" title="终态失败的解析任务——点击查看明细，可重解析或清理">
        <span class="app-pill err queue-chip dead-chip" @click="openDeadDrawer">作废 {{ queueStats.dead }}</span>
      </a-tooltip>
      <div class="doc-tools">
        <button v-if="canManageCurrentKb" class="app-btn ghost" @click="openProbe">
          <play-circle-outlined /> 试检索
        </button>
        <button v-if="canManageCurrentKb" class="app-btn ghost" @click="graphModal = true">
          <apartment-outlined /> 图谱
        </button>
        <a-popconfirm v-if="canManageCurrentKb" title="按当前库筛选 xlsx/csv 文档并重新解析？" @confirm="reparseTables">
          <button class="app-btn ghost">表格重解析</button>
        </a-popconfirm>
        <a-dropdown :trigger="['click']">
          <button class="app-btn ghost"><more-outlined /> 更多</button>
          <template #overlay>
            <a-menu @click="onMoreMenu">
              <a-menu-item key="recycle">回收站<span v-if="recycleCount" class="menu-badge">{{ recycleCount }}</span></a-menu-item>
              <a-menu-item v-if="canConfigKb" key="config">知识库配置</a-menu-item>
              <a-menu-item key="dead" :disabled="!queueStats.dead">作废任务 {{ queueStats.dead }}</a-menu-item>
            </a-menu>
          </template>
        </a-dropdown>
        <!-- 上传门槛：对当前库有管理权（自己的库，或管理员）。内置库内容随版本同步，
             后端 DocumentController 会明确拒绝，故此处不开放——放开只会让用户点完吃到一句报错 -->
        <button v-if="canUploadToKb" class="app-btn ghost" :disabled="uploading || importing" @click="urlVisible = true">
          <link-outlined /> 网页导入
        </button>
        <button v-if="canUploadToKb" class="app-btn" :disabled="uploading" @click="openUpload">
          <upload-outlined /> {{ uploading ? '上传中…' : '上传文档' }}
        </button>
      </div>
    </div>
    <a-progress v-if="uploading" :percent="uploadPercent" size="small" style="max-width:420px;margin:10px 20px 0" />

    <!-- 网页导入：抓取 URL 正文入库（fileType=url，源文件为 HTML 快照） -->
    <a-modal v-model:open="urlVisible" title="网页导入" :confirm-loading="importing" :width="540" ok-text="抓取并导入" @ok="submitImportUrl">
      <a-alert type="info" show-icon message="每行一个 URL（最多 20 个），抓取正文后按与上传相同的链路分块入库" style="margin-bottom:10px" />
      <a-textarea v-model:value="urlText" :rows="5" placeholder="https://example.com/article" />
      <a-input v-model:value="urlDesc" placeholder="文档描述（可选）" style="margin-top:10px" allow-clear />
      <div style="margin-top:8px;color:var(--app-text3);font-size:12px">
        同名页面重复导入会替换旧内容；仅支持 http/https 公网地址
      </div>
    </a-modal>

    <!-- 上传文档：选文件 + 描述一个弹窗内完成 -->
    <a-modal v-model:open="uploadVisible" title="上传文档" :confirm-loading="uploading" :width="560" ok-text="开始上传" @ok="submitUpload">
      <a-upload-dragger :before-upload="collectPendingFile" :show-upload-list="false"
                        :accept="'.' + uploadCfg.allowedExts.join(',.')" multiple :disabled="uploading">
        <p class="ant-upload-drag-icon"><inbox-outlined /></p>
        <p class="ant-upload-text">点击或拖拽文件到此处</p>
        <p class="ant-upload-hint">支持 {{ uploadCfg.allowedExts.join(' / ') }}，单文件不超过 {{ uploadCfg.maxFileSizeLabel }}，可多选</p>
      </a-upload-dragger>
      <div v-if="pendingFiles.length" class="upload-pending">
        <div v-for="(f, i) in pendingFiles" :key="i" class="upload-pending-row">
          <file-outlined class="upf-ic" />
          <span class="upf-name" :title="f.name">{{ f.name }}</span>
          <span class="upf-size">{{ fmtSize(f.size) }}</span>
          <button class="app-icon-btn" :disabled="uploading" title="移除" @click="pendingFiles.splice(i, 1)"><close-outlined /></button>
        </div>
      </div>
      <a-input v-model:value="uploadDesc" placeholder="文档描述（可选）" style="margin-top:10px" allow-clear />
      <!-- 图片理解模型：高级项默认折叠成一行摘要，点「修改」才展开选择器（小白无感，直接上传即可） -->
      <div class="uv-row">
        <span class="uv-label">图片理解模型</span>
        <span v-if="!visionEditing" class="uv-summary" :title="visionSummary">{{ visionSummary }}</span>
        <button class="app-link-btn uv-toggle" @click="visionEditing = !visionEditing">{{ visionEditing ? '收起' : '修改' }}</button>
      </div>
      <div v-if="visionEditing" class="uv-edit">
        <ModelSelect v-model="uploadVisionRef" type="vision,ocr" width="100%" allow-clear
                     :inherit-label="visionInheritLabel" :placeholder="visionInheritLabel" />
        <div class="uv-hint">{{ visionHint }}</div>
      </div>
    </a-modal>

    <div class="app-page-body">
      <!-- 拖拽遮罩（仅对可管理的库提示上传） -->
      <div v-if="dragDepth > 0 && canManageCurrentKb" class="drag-mask">
        <div class="drag-mask-tip"><upload-outlined style="font-size:36px" /><div>松开鼠标上传到知识库</div></div>
      </div>

      <!-- 状态概览：点击即筛选，替代逐行扫描状态 -->
      <div class="doc-statusbar">
        <span :class="['st-chip', { on: statusFilter === 'all' }]" @click="statusFilter = 'all'">
          <b>全部 {{ statusCounts.all }}</b>
        </span>
        <span :class="['st-chip', { on: statusFilter === 'ok' }]" @click="statusFilter = 'ok'">
          <i class="d ok"></i>已入库 <b>{{ statusCounts.ok }}</b>
        </span>
        <span :class="['st-chip', { on: statusFilter === 'parsing', warn: statusCounts.parsing > 0 }]"
              @click="statusFilter = 'parsing'">
          <i class="d run"></i>解析中 <b>{{ statusCounts.parsing }}</b>
        </span>
        <span :class="['st-chip', { on: statusFilter === 'failed' }]" @click="statusFilter = 'failed'">
          <i class="d err"></i>失败 <b>{{ statusCounts.failed }}</b>
        </span>
        <span :class="['st-chip', { on: statusFilter === 'disabled' }]" @click="statusFilter = 'disabled'">
          <i class="d off"></i>已弃用 <b>{{ statusCounts.disabled }}</b>
        </span>
        <span class="st-chip" @click="openRecycle"><i class="d off"></i>回收站 <b>{{ recycleCount }}</b></span>
        <span class="sp"></span>
        <span v-if="queueText" class="queue-chip"><clock-circle-outlined /> {{ queueText }}</span>
      </div>

      <div class="doc-toolbar">
        <a-input v-model:value="docSearch" placeholder="搜索文件名、标签…" allow-clear style="width:240px">
          <template #prefix><search-outlined style="color:var(--app-text3)" /></template>
        </a-input>
        <span class="filter-field">
          <span class="filter-label">标签：</span>
          <a-select v-model:value="tagFilter" allow-clear :options="tagOptions" :bordered="false"
                    placeholder="全部" style="width:84px" :dropdown-match-select-width="false" />
        </span>
        <span class="sp"></span>
        <button class="app-btn ghost sm" @click="openGlobalSearch"><search-outlined /> 全局搜索</button>
        <button class="app-btn ghost sm" @click="fetchList"><reload-outlined /> 刷新</button>
      </div>

      <!-- 批量操作栏（需要当前库管理权） -->
      <div v-if="selectedKeys.length && canManageCurrentKb" class="batch-bar">
        <span>已选 {{ selectedKeys.length }} 项：</span>
        <button class="app-btn ghost" @click="batchStatus(0)">批量启用</button>
        <button class="app-btn ghost" @click="batchStatus(1)">批量弃用</button>
        <a-popconfirm title="确定删除选中的文档？知识库将同步移除" @confirm="batchDelete">
          <button class="app-btn danger">批量删除</button>
        </a-popconfirm>
        <a-popconfirm title="对选中文档重新解析+向量化？" @confirm="batchReparse">
          <button class="app-btn ghost">批量重解析</button>
        </a-popconfirm>
        <button class="app-link-btn" @click="selectedKeys = []">取消选择</button>
      </div>

      <!-- 文件列表 + 上传队列（见 ./documents/DocumentList.vue） -->
      <DocumentList :docs="shownList" :loading="loading" :expanded-doc-id="expandedDocId"
                    :selected-keys="selectedKeys" :can-manage="canManageCurrentKb"
                    :can-manage-doc="canManageDoc" :doc-tags="docTags" :row-menu="rowMenu"
                    :status-text="statusText" :kb-of="kbOf" :kb-name-of="kbNameOf"
                    :kb-select-options="kbSelectOptions" :upload-cfg="uploadCfg"
                    :upload-queue="uploadQueue" :uploading="uploading" :upload-percent="uploadPercent"
                    :queue-collapsed="queueCollapsed"
                    @toggle-doc="toggleDoc" @row-click="d => toggleDoc(d)"
                    @toggle-select="toggleSelect" @open-kb="openKb" @open-tag="openTagEdit"
                    @dl-source="dlSource" @toggle-status="toggleStatus" @show-fail-reason="showFailReason"
                    @row-menu="onRowMenu" @move-kb="onMoveKb"
                    @update:queue-collapsed="v => queueCollapsed = v" />
    </div>

    <!-- 回收站：本库软删文档。恢复=原样回来（向量未动，检索即时可用）；彻底删除=物理清除不可恢复 -->
    <a-modal v-model:open="recycleVisible" :title="`回收站 · ${currentKbName || '当前知识库'}`" :footer="null" :width="900">
      <div style="display:flex;align-items:center;gap:8px;margin-bottom:10px">
        <span style="font-size:12px;color:var(--app-text3)">共 {{ recycleRows.length }} 个已删除文档，内容保留中（向量/知识块/源文件不动，可随时恢复）</span>
        <a-popconfirm v-if="recycleRows.length" title="彻底删除本库回收站全部文档？不可恢复" @confirm="doPurgeRecycle">
          <button class="app-btn ghost sm" :disabled="recycleBusy" style="margin-left:auto">清空回收站</button>
        </a-popconfirm>
      </div>
      <!-- 批量操作栏：勾选后才出现，与文档列表同款（清空=整库，批量=选中项） -->
      <div v-if="recycleSelected.length" class="batch-bar">
        <span>已选 {{ recycleSelected.length }} 项：</span>
        <button class="app-btn ghost" :disabled="recycleBusy" @click="doBatchRestore">批量恢复</button>
        <a-popconfirm title="彻底删除选中文档？向量/知识块/源文件物理清除，不可恢复" @confirm="doBatchPurge">
          <button class="app-btn danger" :disabled="recycleBusy">批量彻底删除</button>
        </a-popconfirm>
        <button class="app-link-btn" @click="recycleSelected = []">取消选择</button>
      </div>
      <!-- 列宽走 :columns 声明：a-table-column 上的 width 不进 colgroup -->
      <a-table :data-source="recycleRows" :columns="recycleCols" size="small" row-key="id"
               :loading="recycleLoading" table-layout="fixed"
               :row-selection="{ selectedRowKeys: recycleSelected, onChange: keys => recycleSelected = keys, columnWidth: 44 }"
               :pagination="{ pageSize: 20, size: 'small', hideOnSinglePage: true, showTotal: t => `共 ${t} 条` }">
        <template #bodyCell="{ column, record }">
          <template v-if="column.key === 'size'"><span class="rc-nowrap">{{ fmtSize(record.fileSize) }}</span></template>
          <template v-else-if="column.key === 'deletedAt'">
            <span class="rc-nowrap">{{ String(record.deletedAt || '').replace('T', ' ').slice(0, 19) || '—' }}</span>
          </template>
          <template v-else-if="column.key === 'act'">
            <span class="rc-nowrap">
              <button class="app-link-btn" :disabled="recycleBusy" @click="doRestore(record)">恢复</button>
              <a-popconfirm title="彻底删除？向量/知识块/源文件物理清除，不可恢复" @confirm="doPurge(record)">
                <button class="app-link-btn danger" :disabled="recycleBusy" style="margin-left:10px">彻底删除</button>
              </a-popconfirm>
            </span>
          </template>
        </template>
      </a-table>
    </a-modal>

    <!-- 知识块整块（预览 / 编辑 / 详情 / 全局搜索 / 灯箱）：见 ./documents/KbPreviewModal.vue -->
    <KbPreviewModal v-model:open="kbVisible" v-model:search-open="gSearchVisible"
                    :doc="currentDoc" :can-manage="canManageDoc(currentDoc || {})"
                    :kb-available="!!currentKb" @probe="onProbeQuestion" @reparse-doc="reparse"
                    @refresh-docs="fetchList" />

    <!-- 作废（终态失败）解析任务明细：下钻看是哪些任务失败、为何失败，可重解析或清理孤儿任务 -->
    <a-drawer v-model:open="deadDrawerVisible" title="作废的解析任务" width="640" :footer="null">
      <a-spin :spinning="deadLoading">
        <a-empty v-if="!deadLoading && deadList.length === 0" description="没有终态失败的解析任务" />
        <div v-else class="dead-list">
          <div v-for="row in deadList" :key="row.taskId" class="dead-card">
            <div class="dead-card-head">
              <span class="dead-name">{{ row.fileName }}</span>
              <span class="dead-meta">尝试 {{ row.attempt }}/{{ row.maxAttempt }}</span>
            </div>
            <div class="dead-reason">{{ row.error }}</div>
            <div class="dead-foot">
              <span class="dead-time">{{ row.finishTime || '—' }}</span>
              <span class="dead-acts">
                <a-button size="small" type="link" :loading="deadReparsingId === row.taskId" @click="reparseFromDead(row)">重解析</a-button>
                <a-button size="small" type="link" danger :loading="deadDeletingId === row.taskId" @click="deleteDeadTask(row)">删除任务</a-button>
              </span>
            </div>
          </div>
        </div>
      </a-spin>
    </a-drawer>

    <!-- 版本管理 -->
    <a-modal v-model:open="verVisible" :title="'版本历史 · ' + verDocName" :footer="null" :width="560">
      <a-spin :spinning="verLoading">
        <a-table :data-source="verList" size="small" row-key="version" :pagination="false" :locale="{ emptyText: '暂无版本记录' }">
          <a-table-column key="version" title="版本" data-index="version" width="80" />
          <a-table-column key="chunkCount" title="知识块数" data-index="chunkCount" width="100" />
          <a-table-column key="createTime" title="创建时间" data-index="createTime" />
          <a-table-column key="action" title="操作" width="100">
            <template #default="{ record }">
              <a-popconfirm v-if="canManageDoc(currentDoc)" :title="`确定回滚到 v${record.version}？当前版本将被覆盖`" ok-text="回滚" cancel-text="取消" @confirm="doRollback(record.version)">
                <button class="app-link-btn">回滚</button>
              </a-popconfirm>
            </template>
          </a-table-column>
        </a-table>
      </a-spin>
    </a-modal>

    <!-- 文档标签：从行内 ⋯ 打开（即改即存，检索侧直接生效，无需重建索引） -->
    <a-modal v-model:open="tagVisible" :title="'文档标签 · ' + tagDocName" :width="480" ok-text="保存" @ok="saveTags">
      <a-select v-model:value="tagDraft" mode="tags" style="width:100%" :token-separators="[',', '，']"
                placeholder="输入后回车添加标签" />
      <div class="modal-note">供智能体「检索标签收窄」与列表筛选；检索侧即时生效，无需重建索引</div>
    </a-modal>

    <!-- 网页源自动刷新：草稿式编辑，点取消不会把行数据改脏 -->
    <a-modal v-model:open="refreshVisible" :title="'自动刷新网页源 · ' + refreshDocName" :width="480" ok-text="保存" @ok="saveRefresh">
      <div class="rf-row">
        <a-switch v-model:checked="refreshDraft.enabled" />
        <span>开启后按周期重新抓网重建</span>
      </div>
      <template v-if="refreshDraft.enabled">
        <div class="modal-note">刷新周期（5 段：分 时 日 月 周）</div>
        <a-input v-model:value="refreshDraft.cron" placeholder="0 3 * * *" />
        <div class="modal-note">下次刷新：{{ refreshDraft.nextAt || '—' }}</div>
      </template>
    </a-modal>

    <!-- 知识库配置（与知识库列表页同一弹窗组件）：当前库的解析/检索参数就地改，保存后刷新库信息 -->
    <KnowledgeBaseEditModal v-model:open="kbCfgVisible" :kb="currentKb" :fix="kbCfgFix" @saved="fetchKbs" />

    <!-- 知识图谱（与知识库列表页同一弹窗组件）：库详情页的「图谱」入口 -->
    <KnowledgeGraphModal v-model:open="graphModal" :kb="currentKb" />

    <!-- 试检索：只走检索/重排链路，验证本库召回质量。从问答对日志打开时预填问题并自动执行，
         检索弹窗叠在知识块预览之上（z-index 更高），预览不关闭、展开态保留 -->
    <KbProbeModal v-model:open="probeOpen" :kb="currentKb"
                  :initial-query="probeQuery" :auto-run="probeAutoRun" />
  </div>
</template>

<script setup>
import { ref, computed, h, onMounted, onUnmounted, watch } from 'vue'
import { message, Modal } from 'ant-design-vue'
import { UploadOutlined, SearchOutlined, LinkOutlined,
         InboxOutlined, FileOutlined, CloseOutlined, ApartmentOutlined, MoreOutlined,
         PlayCircleOutlined, ClockCircleOutlined, ReloadOutlined } from '@ant-design/icons-vue'
import { useRoute, useRouter } from 'vue-router'
import {
  listKnowledgeBases, moveDocToKb,
  listKnowledgeByDoc, getKnowledgeDetail, listKnowledgeQa, updateKnowledge, deleteKnowledge,
  updateDocumentStatus, reparseDocument, deleteDocument, batchDeleteDocuments, batchUpdateDocumentStatus,
  getDocumentStats, listDocuments, uploadDocumentsBatch, listDocumentVersions, rollbackDocument,
  getRuntimeConfig, batchReparseDocuments, updateKnowledgeStatus, searchKnowledge,
  downloadDocumentSource, importDocumentFromUrl, refreshConfigDocument,
  getDocumentQueueStats, listAvailableModels, backfillDescriptions, setDocumentTags,
  getDocumentDeadTasks, deleteParseTask,
  listRecycleDocuments, restoreDocument, purgeDocument, purgeRecycleBin,
  batchRestoreRecycled, batchPurgeRecycled } from '../api'
import KnowledgeBaseEditModal from '../components/KnowledgeBaseEditModal.vue'
import KnowledgeGraphModal from '../components/KnowledgeGraphModal.vue'
import KbProbeModal from '../components/KbProbeModal.vue'
import ModelSelect from '../components/ModelSelect.vue'
import { isAdminSync, ensureAuth } from '../utils/auth'
import { mobileShell } from '../h5/mobile'
import DocumentList from './documents/DocumentList.vue'
import KbPreviewModal from './documents/KbPreviewModal.vue'
import { useDocList, fmtSize } from './documents/useDocList'
import { useDocUpload } from './documents/useDocUpload'
import { useDocAdmin } from './documents/useDocAdmin'
import { useDocActions } from './documents/useDocActions'

const route = useRoute()
const router = useRouter()
const isAdmin = isAdminSync()
const myUid = ref('')
const dragDepth = ref(0)

// ==================== 知识库归属（文档属于哪个库，决定能被哪些助手检索到） ====================
const kbases = ref([])
const defaultKbId = computed(() => (kbases.value.find(k => k.isDefault === 1) || {}).id || '')
/** 移动目标选项：官方内置库不出现（内容随版本同步，移进去也会被下次同步清掉，后端同样明确拒绝） */
const kbSelectOptions = computed(() =>
  kbases.value.filter(k => k.builtin !== 1)
    .map(k => ({ value: k.id, label: k.name + (k.docCount != null ? `（${k.docCount}）` : '') })))
/** 文档当前所属库：kb_id 为空即默认库（后端把"未指定"视作归入默认库） */
const kbOf = d => d.kbId || defaultKbId.value
async function fetchKbs () {
  try {
    const r = await listKnowledgeBases()
    if (r && r.success !== false) kbases.value = r.data || []
  } catch (e) { /* 拉取失败不影响文档管理主流程，仅归属列留空 */ }
}
/** 文档所属库显示名（只读视角用） */
const kbNameOf = d => (kbases.value.find(k => k.id === (d.kbId || defaultKbId.value)) || {}).name || '默认知识库'
/** 切换文档归属：选默认库时后端存 null（与"未指定"等价） */
const onMoveKb = async (d, v) => {
  const target = v === defaultKbId.value ? null : v
  const name = (kbases.value.find(k => k.id === v) || {}).name || '默认知识库'
  try {
    const r = await moveDocToKb(d.id, target)
    if (r && r.success === false) { message.warning(r.msg || '移动失败'); return }
    message.success('已移动到「' + name + '」')
    await fetchList()
  } catch (e) { message.error('移动失败') }
}

// ==================== 权限 ====================
/** 当前所在知识库（路由参数）：列表/上传都限定在该库 */
const currentKbId = computed(() => String(route.params.kbId || ''))
const currentKbName = computed(() => {
  const k = kbases.value.find(x => x.id === currentKbId.value)
  return k ? k.name : '知识库'
})
/** 当前库是否官方内置（内容随版本自动同步，对所有人只读，含管理员） */
const currentKbBuiltin = computed(() => {
  const k = kbases.value.find(x => x.id === currentKbId.value)
  return !!k && k.builtin === 1
})
/**
 * 当前库是否可管理（上传/批量操作的门槛；官方内置库对所有人只读）。
 * 移动壳（H5）只读：这是 DesktopOnlyGuard 对 /knowledge/:id/docs 的承诺（文档列表 + 知识块预览），
 * 上传/导入/批量/删除/重解析/配置/图谱一律不渲染。判据用 mobileShell 而不是 isNarrow：
 * 手机横屏不算「窄屏」但仍是 H5，桌面把窗口拖窄仍该保留 PC 行为。
 * 收在这两个根判定上而不是逐个按钮加 v-if：漏一处就是假文案。
 */
const canManageCurrentKb = computed(() => {
  if (mobileShell.value) return false
  // 官方内置库：文档内容只读，但「知识库配置」对管理员开放——检索/解析参数与向量模型是运行时配置，
  // 管理员要能改（后端 KnowledgeBaseService.update 的内置库白名单即这三个字段）。
  // 管理员级也要放行：内置库 createdBy=system ⇒ 任何人都拿不到 MANAGE，只判「是否本人创建」
  // 的话管理员也会被误挡在门外。这与后端 requireManage 对内置库走 roleService.isAdminCode 同口径。
  if (currentKbBuiltin.value) return isAdmin
  if (isAdmin) return true
  const k = kbases.value.find(x => x.id === currentKbId.value)
  return !!k && k.createdBy === myUid.value
})
/**
 * 「知识库配置」是否可见：内置库对管理员开放，其余按常规管理权。
 * 与 canManageCurrentKb 拆开的原因：这两个能力的粒度不同——配置是运行时参数（管理员可改），
 * 写入内容则受内置库的只读约束。合成一个判定会让「放开配置」顺带放开「上传」（后端会拒），
 * 或反之把配置也一起挡掉。
 */
const canConfigKb = computed(() => canManageCurrentKb.value)
/** 能否往当前库写入内容：内置库一律不可（内容随版本同步，后端会明确拒绝） */
const canUploadToKb = computed(() => canManageCurrentKb.value && !currentKbBuiltin.value)
/** 单个文档是否可管理（创建者或管理员；后端还会按共享范围二次判定；官方内置库的篇目只读） */
const canManageDoc = d => !mobileShell.value && !currentKbBuiltin.value && (isAdmin || (myUid.value && d.createdBy === myUid.value))

// ==================== 知识库配置 / 图谱 ====================
const kbCfgVisible = ref(false)
const currentKb = computed(() => kbases.value.find(x => x.id === currentKbId.value) || null)
// 深链定位键：模型供应商的「查看引用」点「去修改」时带 ?kbcfg=1&fix=<槽位>，
// 要落进这个弹窗里的那一项，而不是把人丢在文档列表页自己找右上角按钮
const kbCfgFix = ref('')
watch(kbCfgVisible, open => { if (!open) kbCfgFix.value = '' })
const applyKbCfgDeepLink = async () => {
  if (route.query.kbcfg !== '1') return
  kbCfgFix.value = typeof route.query.fix === 'string' ? route.query.fix : ''
  // currentKb 要等 fetchKbs 回来；拿不到库行就开不出弹窗（组件按 kb 回填表单）
  if (!currentKb.value) {
    await new Promise(resolve => {
      let timer = 0
      const stop = watch(currentKb, v => {
        if (!v) return
        stop(); clearTimeout(timer); resolve()
      })
      timer = setTimeout(() => { stop(); resolve() }, 3000)
    })
  }
  if (!currentKb.value) {
    message.warning('知识库信息没加载出来，请点右上角「知识库配置」重试')
    return
  }
  kbCfgVisible.value = true
  // 参数用完就摘掉：留着的话刷新一次再弹一次，用户会以为改动没存住
  router.replace({ path: route.path, query: { ...route.query, kbcfg: undefined, fix: undefined } })
}
const graphModal = ref(false)
const openKbConfig = () => {
  if (!currentKb.value) {
    message.warning('知识库信息尚未加载完成，请稍候重试')
    return
  }
  kbCfgVisible.value = true
}

// ==================== 域模块装配 ====================
const {
  list, loading, statusFilter, docSearch, expandedDocId, selectedKeys,
  queueStats, queueText, fetchQueueStats,
  deadDrawerVisible, deadLoading, deadList, deadReparsingId, deadDeletingId,
  openDeadDrawer, reparseFromDead, deleteDeadTask,
  summaryText, statusCounts, statusText, toggleDoc, toggleSelect,
  docTags, tagFilter, tagOptions, shownList, fetchList, startPolling
} = useDocList({ api: { listDocuments, getDocumentStats, getDocumentQueueStats, getDocumentDeadTasks, reparseDocument, deleteParseTask }, message, route, currentKbId, isAdmin })

const {
  uploadCfg, loadUploadCfg, uploading, uploadPercent, uploadQueue, queueCollapsed,
  beforeUpload, uploadVisible, uploadDesc, uploadVisionRef, visionEditing, pendingFiles,
  visionSummary, visionInheritLabel, visionHint,
  openUpload, collectPendingFile, submitUpload, onDrop, onPaste,
  urlVisible, urlText, urlDesc, importing, submitImportUrl
} = useDocUpload({
  api: { getRuntimeConfig, uploadDocumentsBatch, listAvailableModels, importDocumentFromUrl },
  message, Modal, h,
  route, currentKb, canManageCurrentKb, fetchList
})

const {
  recycleVisible, recycleRows, recycleLoading, recycleBusy, recycleSelected, recycleCols, recycleCount,
  loadRecycle, openRecycle, doRestore, doPurge, doPurgeRecycle, doBatchRestore, doBatchPurge,
  tagDraft, tagVisible, tagDocName, openTagEdit, saveTags,
  refreshVisible, refreshDraft, refreshDocName, openRefreshEdit, saveRefresh,
  verVisible, verLoading, verList, verDocName, openVersions, doRollback
} = useDocAdmin({
  api: { listRecycleDocuments, restoreDocument, purgeDocument, purgeRecycleBin, batchRestoreRecycled, batchPurgeRecycled,
    setDocumentTags, refreshConfigDocument, listDocumentVersions, rollbackDocument },
  message, currentKbId, list, docTags, fetchList
})

/** 行内重解析/补描述的进行态：只驱动 ⋯ 菜单里的禁用与「解析中」提示 */
const reparsingId = ref('')
const backfillingId = ref('')

// ==================== 知识块弹层（预览/编辑/搜索由子组件自治） ====================
const currentDoc = ref(/** @type {any} */ (null))
const kbVisible = ref(false)
const gSearchVisible = ref(false)
const probeOpen = ref(false)
const probeQuery = ref('')
const probeAutoRun = ref(false)
const openKb = record => { currentDoc.value = record; kbVisible.value = true }
const openGlobalSearch = () => { gSearchVisible.value = true }
/** 顶栏「试检索」：清掉上一次的预填问题，避免旧问题残留 */
const openProbe = () => {
  probeQuery.value = ''
  probeAutoRun.value = false
  probeOpen.value = true
}
/** 知识块里点「检索」：预填该问题并自动执行，预览不关闭、展开态保留 */
const onProbeQuestion = q => {
  probeQuery.value = q
  probeAutoRun.value = true
  probeOpen.value = true
}

const {
  toggleStatus, batchStatus, batchDelete, batchReparse, reparseTables, reparse, dlSource,
  rowMenu, onRowMenu, showFailReason
} = useDocActions({
  api: { updateDocumentStatus, batchUpdateDocumentStatus, batchDeleteDocuments, batchReparseDocuments,
    reparseDocument, backfillDescriptions, downloadDocumentSource, deleteDocument },
  message, Modal, route, selectedKeys,
  reparsingId, backfillingId,
  fetchList, startPolling, canManageDoc, docTags,
  openVersions, openTagEdit, openRefreshEdit
})

function onMoreMenu ({ key }) {
  if (key === 'recycle') openRecycle()
  else if (key === 'config') openKbConfig()
  else if (key === 'dead') openDeadDrawer()
}

onMounted(() => {
  fetchList(); fetchKbs(); loadUploadCfg(); loadRecycle()
  ensureAuth().then(me => { myUid.value = me.user || '' })
  window.addEventListener('paste', onPaste)
  applyKbCfgDeepLink()
})
watch(currentKbId, () => { fetchList(); loadRecycle() })
onUnmounted(() => { window.removeEventListener('paste', onPaste) })
</script>

<style scoped src="./documents/DocumentsPage.css"></style>
