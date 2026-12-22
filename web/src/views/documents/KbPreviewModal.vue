<template>
  <!-- 知识块预览。勿加 destroy-on-close：关闭会销毁 Portal，重开时容器被重新追加到 body 末尾，
       而本页弹窗 z-index 同值（zIndexPopupBase），DOM 靠后者在上——会反把「编辑知识块」弹窗盖住。 -->
  <a-modal :open="open" :title="'知识块预览 · ' + kbDocName" :footer="null" :width="1080" :keyboard="!kbImgUrl"
           @update:open="v => emit('update:open', v)">
    <div style="margin-bottom:10px; display:flex; gap:8px; align-items:center">
      <a-input-search v-model:value="kbSearch" placeholder="按标题/内容过滤知识块" allow-clear style="flex:1" />
      <a-radio-group v-model:value="kbView" size="small" button-style="solid">
        <a-radio-button value="list">切片列表</a-radio-button>
        <a-radio-button value="tree">结构导图</a-radio-button>
      </a-radio-group>
    </div>
    <!-- 切片统计（2.9）：块数 / 合计与平均 token / 未向量化块数，随过滤实时变化 -->
    <div class="kb-stat">
      <span>共 <b>{{ kbFilteredList.length }}</b> 块</span>
      <span>合计 <b>{{ fmtTokens(kbStatTokens) }}</b> tokens</span>
      <span>平均 <b>{{ kbFilteredList.length ? Math.round(kbStatTokens / kbFilteredList.length) : 0 }}</b></span>
      <span class="kb-stat-qa" :class="{ zero: !kbQaTotal }"
            :title="kbQaTotal ? '解析期生成的问答对总数：问法参与召回，答案仅排查展示' : '该文档未生成问答对：解析时未开启问答对增强，或生成失败'">
        问答对 <b>{{ kbQaTotal }}</b> 条
      </span>
      <span v-if="kbNoVector" class="kb-stat-warn">未向量化 {{ kbNoVector }} 块</span>
    </div>
    <a-spin :spinning="kbLoading">
      <!-- 结构导图（3.3 知识导图 / 3.5 文件元数据导图）：按 titlePath 聚合成章节树，
           每节点带块数/token/图片数，点章节名可直接过滤到该章节的切片 -->
      <div v-if="kbView === 'tree'" class="kb-tree">
        <div class="kb-tree-head">
          <span>章节结构</span>
        </div>
        <div class="kb-tree-body">
          <div v-for="r in kbTreeRows" :key="r.path" class="kb-tree-row" :style="{ paddingLeft: (r.depth * 16 + 4) + 'px' }">
            <span class="kb-tree-toggle" @click="toggleTreeNode(r.path)">{{ r.hasChild ? (r.open ? '−' : '+') : '·' }}</span>
            <span class="kb-tree-name" :title="r.path" @click="focusTreeNode(r)">{{ r.name }}</span>
            <span class="kb-tree-meta">{{ r.count }} 块 · {{ fmtTokens(r.tokens) }} · {{ r.imgs }} 图</span>
          </div>
          <div v-if="!kbTreeRows.length" class="kb-tree-empty">暂无结构数据（该文档知识块缺少章节路径）</div>
        </div>
      </div>
      <template v-else>
      <!-- 章节筛选标识（结构导图点章节名后按路径精确过滤），可一键清除 -->
      <div v-if="kbPathFilter" class="kb-path-chip">
        章节：<b :title="kbPathFilter">{{ kbPathFilter }}</b>
        <button class="kb-path-chip-x" title="清除章节筛选" @click="kbPathFilter = ''">×</button>
      </div>
      <!-- 表体内部滚动（表头固定）：一页 20 条在矮屏会超出屏幕，高度随视口自适应。
           点行内联展开完整内容（对齐片段卡片：内容直读，不再叠二级弹窗） -->
      <a-table :key="kbDocId" :data-source="kbFilteredList" size="small" row-key="id"
               :pagination="{ pageSize: 20, size: 'small', hideOnSinglePage: true, showTotal: t => `共 ${t} 条` }"
               :scroll="{ y: kbScrollY }"
               :locale="{ emptyText: kbEmptyText }"
               :expand-row-by-click="true"
               :expanded-row-keys="kbExpandedKeys"
               style="cursor:pointer"
               @expand="onKbExpand">
        <a-table-column key="chunkIndex" title="#" data-index="chunkIndex" width="40" />
        <a-table-column key="status" title="状态" width="76">
          <template #default="{ record }">
            <span v-if="(record.status ?? 0) === 0" class="app-pill ok">生效</span>
            <span v-else class="app-pill warn">已停用</span>
          </template>
        </a-table-column>
        <a-table-column key="title" title="标题" ellipsis>
          <template #default="{ record }">
            <span><template v-for="(p, pi) in kbHighlightParts(record.title)" :key="pi"><mark v-if="p.hit" class="kb-hl">{{ p.t }}</mark><template v-else>{{ p.t }}</template></template></span>
            <span v-if="record.qaCount" class="kb-qa-tag" :title="`已生成 ${record.qaCount} 条问答对，展开本行查看`">QA {{ record.qaCount }}</span>
            <a-tag v-if="!record.vectorId" color="orange" style="margin-left:6px;font-size:11px">未向量化</a-tag>
          </template>
        </a-table-column>
        <a-table-column key="tokens" title="Token" width="64" align="right">
          <template #default="{ record }">
            <span class="kb-tok" :title="'估算值（前端量级参考）：标题+正文'">{{ estimateTokens((record.title || '') + (record.content || '')) }}</span>
          </template>
        </a-table-column>
        <a-table-column key="snippet" title="内容摘要">
          <template #default="{ record }">
            <div class="kb-snippet"><template v-for="(p, pi) in kbHighlightParts(kbCollapseWs(record.content))" :key="pi"><mark v-if="p.hit" class="kb-hl">{{ p.t }}</mark><template v-else>{{ p.t }}</template></template></div>
          </template>
        </a-table-column>
        <a-table-column key="action" title="操作" width="130">
          <template #default="{ record }">
            <!-- 知识块编辑/停用/删除是文档管理动作：仅对文档有管理权的人可见 -->
            <template v-if="canManage">
              <button class="app-link-btn" @click.stop="openKbEdit(record)">编辑</button>
              <button v-if="(record.status ?? 0) === 0" class="app-link-btn" @click.stop="toggleKbStatus(record, 1)">停用</button>
              <button v-else class="app-link-btn" @click.stop="toggleKbStatus(record, 0)">启用</button>
              <a-popconfirm title="确定删除该知识块？向量将同步移除" ok-text="删除" cancel-text="取消" @confirm.stop="delKnowledge(record.id)">
                <button class="app-link-btn danger" @click.stop>删除</button>
              </a-popconfirm>
            </template>
            <span v-else class="key-dim" style="font-size:11px">只读</span>
          </template>
        </a-table-column>
        <!-- 行内展开直读：元信息（章节/Token/图片）+ 完整 Markdown；图片走详情接口签名，先用列表数据即时渲染 -->
        <template #expandedRowRender="{ record }">
          <div class="kb-expand">
            <div class="kb-expand-meta">
              <span v-if="record.titlePath" class="kb-expand-path" :title="record.titlePath">{{ record.titlePath }}</span>
              <span>~{{ estimateTokens((record.title || '') + (record.content || '')) }} tokens</span>
              <span v-if="imgCountOf(record)">{{ imgCountOf(record) }} 图</span>
              <button class="app-link-btn kb-expand-copy" @click.stop="copyKbContent(record)">复制内容</button>
            </div>
            <!-- eslint-disable-next-line vue/no-v-html -- 内容经 sanitize 的受控 Markdown/公告 HTML -->
            <div class="md kb-expand-md" @click="openKbImgPreview" v-html="kbChunkHtml(record)"></div>

            <!-- 问答对：解析期按块生成。问法参与召回，答案仅排查展示；展开行才按块拉取 -->
            <div v-if="record.qaCount" class="kb-qa">
              <div class="kb-qa-head">
                <span class="kb-qa-title">问答对</span>
                <span class="kb-qa-count">{{ record.qaCount }} 条</span>
                <span class="kb-qa-note">问法参与召回，命中后取本块正文作答；答案仅排查展示</span>
              </div>
              <div v-if="kbQaState(record.id).loading" class="kb-qa-tip">加载中…</div>
              <div v-else-if="kbQaState(record.id).error" class="kb-qa-tip err">
                {{ kbQaState(record.id).error }}
                <button class="app-link-btn" @click.stop="loadKbQa(record.id, true)">重试</button>
              </div>
              <template v-else>
                <div v-for="qa in kbQaState(record.id).list" :key="qa.id" class="kb-qa-item">
                  <div class="kb-qa-line">
                    <span class="kb-qa-k q">问</span>
                    <span class="kb-qa-q">{{ qa.question }}</span>
                    <span class="kb-qa-acts">
                      <button class="kb-qa-act" title="复制问题" @click.stop="copyKbQaQuestion(qa)">复制</button>
                      <button v-if="!mobileShell" class="kb-qa-act"
                              title="用这个问题做一次检索测试（只检索、不生成回答，预览不关闭）"
                              :disabled="!kbAvailable" @click.stop="onProbeQuestion(qa)">检索</button>
                    </span>
                  </div>
                  <div class="kb-qa-line">
                    <span class="kb-qa-k a">答</span>
                    <span class="kb-qa-a-wrap">
                      <span :ref="el => setKbQaAnswerRef(qa.id, el)" class="kb-qa-a"
                            :class="{ open: kbQaOpenAnswers.has(qa.id) }">{{ qa.answer || '（无答案）' }}</span>
                      <button v-if="kbQaOverflow.has(qa.id)" class="kb-qa-more"
                              @click.stop="toggleKbQaAnswer(qa.id)">{{ kbQaOpenAnswers.has(qa.id) ? '收起' : '展开' }}</button>
                    </span>
                  </div>
                </div>
              </template>
            </div>

            <!-- 未生成：说明原因与出口（老文档解析时未开启 / 模型调用失败） -->
            <div v-else class="kb-qa">
              <div class="kb-qa-head">
                <span class="kb-qa-title">问答对</span>
                <span class="kb-qa-count zero">0 条</span>
                <span class="kb-qa-note">未生成</span>
              </div>
              <div class="kb-qa-empty">
                <span class="kb-qa-empty-ic">!</span>
                <div class="kb-qa-empty-main">
                  <div class="kb-qa-empty-t">该知识块没有问答对</div>
                  <div class="kb-qa-empty-d">
                    解析时「问答对增强」未开启、文本过短（不足 100 字）未生成，或生成时模型调用失败（库主未设置默认聊天模型 / 调用异常）。
                    在「知识库编辑 → 解析参数」开启后重新解析即可补齐；重解析会重建该文档全部知识块。
                  </div>
                </div>
                <button class="app-btn ghost kb-qa-empty-act" @click.stop="reparseKbDoc">重新解析</button>
              </div>
            </div>
          </div>
        </template>
      </a-table>
      </template>
    </a-spin>
  </a-modal>

  <!-- 知识块编辑弹窗：Markdown 工具栏快捷插入 + 左写右看实时预览 + [图片N] 点选插入 + 未保存关闭提醒 -->
  <a-modal :open="kbEditVisible" title="编辑知识块" :footer="null" :width="900" :keyboard="!kbImgUrl" @cancel="closeKbEdit">
    <a-form layout="vertical">
      <a-form-item label="标题"><a-input v-model:value="kbEditForm.title" :maxlength="200" placeholder="知识块标题" /></a-form-item>
      <a-form-item label="内容">
        <div class="kb-md-bar">
          <a-space :size="2" wrap>
            <a-button size="small" type="text" title="二级标题" @click="kbLinePrefix('## ')">H2</a-button>
            <a-button size="small" type="text" title="三级标题" @click="kbLinePrefix('### ')">H3</a-button>
            <a-button size="small" type="text" title="加粗（Ctrl/⌘+B）" style="font-weight:700" @click="kbWrap('**', '**', '加粗文字')">B</a-button>
            <a-button size="small" type="text" title="无序列表" @click="kbLinePrefix('- ')">列表</a-button>
            <a-button size="small" type="text" title="有序列表" @click="kbLinePrefix('', true)">1. 列表</a-button>
            <a-button size="small" type="text" title="引用" @click="kbLinePrefix('> ')">引用</a-button>
            <a-button size="small" type="text" title="插入表格模板" @click="kbInsertTable">表格</a-button>
            <a-button size="small" type="text" title="代码块" @click="kbWrap('\n```\n', '\n```\n', '代码')">代码</a-button>
            <a-button size="small" type="text" title="链接" @click="kbWrap('[', '](https://)', '链接文字')">链接</a-button>
          </a-space>
          <a-dropdown :trigger="['click']">
            <a-button size="small" type="text" :disabled="!kbEditImages.length"
                      :title="kbEditImages.length ? '点击插入图片占位符' : '该知识块无关联图片'">
              图片<down-outlined style="font-size:10px;margin-left:3px" />
            </a-button>
            <template #overlay>
              <a-menu @click="e => kbWrap(`[图片${e.key}]`)">
                <a-menu-item v-for="(u, i) in kbEditImages" :key="i + 1" class="kb-img-item">
                  <img class="kb-img-thumb" :src="resolveImg(u)" @error="onImgError" />图片{{ i + 1 }}
                </a-menu-item>
              </a-menu>
            </template>
          </a-dropdown>
        </div>
        <div class="kb-edit-split">
          <a-textarea ref="kbTaRef" v-model:value="kbEditForm.content" class="kb-edit-ta"
                      placeholder="支持 Markdown 语法，可用上方工具栏快捷插入；右侧为实时预览"
                      @keydown="onTaKeydown" />
          <!-- eslint-disable-next-line vue/no-v-html -- 内容经 sanitize 的受控 Markdown/公告 HTML -->
          <div class="kb-edit-preview md" @click="openKbImgPreview" v-html="kbEditPreviewHtml"></div>
        </div>
      </a-form-item>
    </a-form>
    <div style="text-align:right">
      <button class="app-btn ghost" style="margin-right:8px" @click="closeKbEdit">取消</button>
      <button class="app-btn" :disabled="kbEditSaving" @click="saveKnowledgeEdit">{{ kbEditSaving ? '保存中...' : '保存' }}</button>
    </div>
  </a-modal>

  <!-- 知识块全局搜索 -->
  <a-modal :open="searchOpen" title="知识块全局搜索" :footer="null" :width="820"
           @update:open="v => emit('update:searchOpen', v)">
    <div style="display:flex;gap:8px;margin-bottom:12px">
      <a-input-search v-model:value="gSearchKw" placeholder="输入关键词，跨全部文档搜索知识块（含已停用）" enter-button="搜索" :loading="gSearchLoading" @search="doGlobalSearch" />
    </div>
    <a-table :data-source="gResults" size="small" row-key="id"
             :pagination="{ pageSize: 10, size: 'small', hideOnSinglePage: true, showTotal: t => `共 ${t} 条` }"
             :locale="{ emptyText: '输入关键词后搜索' }"
             :custom-row="r => ({ onClick: () => openKbDetail(r) })" style="cursor:pointer">
      <a-table-column key="docName" title="文档" data-index="docName" width="160" ellipsis />
      <a-table-column key="title" title="标题" width="150" ellipsis>
        <template #default="{ record }">{{ record.title || '（无标题）' }}</template>
      </a-table-column>
      <a-table-column key="snippet" title="内容摘要" ellipsis>
        <template #default="{ record }">{{ record.snippet }}</template>
      </a-table-column>
    </a-table>
  </a-modal>

  <!-- 知识块详情（全局搜索打开）：加载/失败态齐全，失败可重试 -->
  <a-modal v-model:open="kbDetailVisible" :title="kbDetail?.title || '知识块详情'" :footer="null" :width="720" :keyboard="!kbImgUrl">
    <a-spin :spinning="kbDetailLoading">
      <div v-if="kbDetailErr" class="kb-detail-err">
        {{ kbDetailErr }}
        <button class="app-link-btn" @click="openKbDetail(kbDetailRow)">重试</button>
      </div>
      <!-- eslint-disable-next-line vue/no-v-html -- 内容经 sanitize 的受控 Markdown/公告 HTML -->
      <div v-else class="md" style="max-height:60vh;overflow-y:auto;font-size:14px;line-height:1.7;min-height:80px" @click="openKbImgPreview" v-html="kbDetailHtml"></div>
    </a-spin>
  </a-modal>

  <!-- 图片灯箱（知识块内容里的图片点击放大）：多图切换 / 滚轮缩放 / 拖动平移 / ESC 关闭 -->
  <div v-if="kbImgUrl" class="lightbox" @click="closeKbImg" @wheel.prevent="onKbImgWheel">
    <img :src="kbImgUrl" alt="大图预览" class="lightbox-img" :style="{ transform: 'translate(' + kbImgOffset.x + 'px,' + kbImgOffset.y + 'px) scale(' + kbImgZoom + ')' }" @click.stop
         @error="onImgError"
         @mousedown="onKbImgMouseDown" @mousemove="onKbImgMouseMove" @mouseup="onKbImgMouseUp" @mouseleave="onKbImgMouseUp" @dblclick="resetKbImgView" />
    <button v-if="kbImgList.length > 1" class="lightbox-prev" :disabled="kbImgIndex === 0" @click.stop="kbImgPrev">‹</button>
    <button v-if="kbImgList.length > 1" class="lightbox-next" :disabled="kbImgIndex === kbImgList.length - 1" @click.stop="kbImgNext">›</button>
    <span class="lightbox-close" @click.stop="closeKbImg">×</span>
    <span v-if="kbImgList.length > 1" class="lightbox-count">{{ kbImgIndex + 1 }} / {{ kbImgList.length }}</span>
    <span class="lightbox-tip">滚轮缩放 · 拖动平移 · 双击重置 · ESC 关闭</span>
  </div>
</template>

<script setup>
// 文档页「知识块」整块（从 DocumentsPage.vue 抽出）：预览表格 / 结构导图 / 行内展开直读 /
// 问答对懒加载 / 编辑弹窗 / 全局搜索 / 详情 / 图片灯箱。
//
// 抽出理由：这一块有自己的一份数据（切片列表）与七个弹层，只与「当前打开哪篇文档」和
// 「我能不能管」两个外部输入有关；留在 2400 行页面里时，任何一处改动都要跨模板与脚本对翻。
//
// 对外接口：v-model:open（预览开关）、v-model:searchOpen（全局搜索开关）、doc（当前文档行）、
// canManage（是否可编辑知识块）、kbAvailable（是否有当前库，决定「检索」按钮可用）。
// 需要页面配合的两件事走 emit：probe（带问题打开试检索）、refresh-docs（删块后列表计数变化）。
import { ref, computed, nextTick, watch } from 'vue'
import { message, Modal } from 'ant-design-vue'
import { DownOutlined } from '@ant-design/icons-vue'
import {
  listKnowledgeByDoc, getKnowledgeDetail, listKnowledgeQa,
  updateKnowledge, deleteKnowledge, updateKnowledgeStatus, searchKnowledge
} from '../../api'
import { renderMd, prepKnowledgeContent, resolveImg, onImgError, copyCode } from '../../utils/markdown'
import { copyText } from '../../utils/clipboard'
import { estimateTokens, fmtTokens } from '../../utils/token'
import { mobileShell } from '../../h5/mobile'
import { useKbDomain } from './useKbDomain'
import { useKbLightbox } from './useKbLightbox'
import { useKbMarkdownTools } from './useKbMarkdownTools'

const props = defineProps({
  open: { type: Boolean, default: false },
  searchOpen: { type: Boolean, default: false },
  doc: { type: Object, default: null },
  canManage: { type: Boolean, default: false },
  kbAvailable: { type: Boolean, default: false }
})
const emit = defineEmits(['update:open', 'update:searchOpen', 'probe', 'refresh-docs', 'reparse-doc'])

/** 图片数（images 列可能是 JSON 串或数组；坏数据按 0 计） */
const imgCountOf = r => {
  try {
    const im = typeof r.images === 'string' ? JSON.parse(r.images || '[]') : (r.images || [])
    return Array.isArray(im) ? im.length : 0
  } catch (e) { return 0 }
}

const {
  kbVisible, kbLoading, kbList, kbDocName, kbDocId, kbSearch, kbPathFilter, kbScrollY,
  kbView, kbCollapsed, kbTreeRows, toggleTreeNode, focusTreeNode,
  kbStatTokens, kbNoVector, kbFilteredList, kbEmptyText,
  kbDetailVisible, kbDetail, kbDetailRow, kbDetailLoading, kbDetailErr, kbDetailHtml,
  kbExpandedKeys, kbExpandedDetail, onKbExpand, refreshKbExpandedDetail,
  kbQaCache, kbQaOpenAnswers, kbQaOverflow, kbQaState, kbQaTotal, setKbQaAnswerRef,
  measureKbQaOverflow, loadKbQa, toggleKbQaAnswer, copyKbQaQuestion,
  resetKbQaView, reparseKbDoc, kbChunkHtml, copyKbContent, kbCollapseWs, kbHighlightParts
} = useKbDomain({
  api: { getKnowledgeDetail, listKnowledgeByDoc, listKnowledgeQa },
  copyText, renderMd, prepKnowledgeContent, estimateTokens,
  reparse: id => emit('reparse-doc', id),
  probe: { open: ref(false), query: ref(''), autoRun: ref(false) }
})

const {
  kbImgList, kbImgIndex, kbImgUrl, kbImgZoom, kbImgOffset,
  resetKbImgView, kbImgPrev, kbImgNext, closeKbImg, openKbImgPreview,
  onKbImgWheel, onKbImgMouseDown, onKbImgMouseMove, onKbImgMouseUp
} = useKbLightbox({ copyCode })

/** 试检索入口交给页面（弹窗在页面层，叠在预览之上） */
const onProbeQuestion = qa => emit('probe', String(qa.question || ''))

// 打开预览：把 v-model:open 落到域内状态，并按文档重置过滤/展开（避免上一次残留）
watch(() => props.open, async v => {
  kbVisible.value = v
  if (!v || !props.doc) return
  kbDocName.value = props.doc.fileName
  kbDocId.value = props.doc.id
  kbLoading.value = true
  kbList.value = []
  kbSearch.value = ''
  kbPathFilter.value = ''
  kbView.value = 'list'
  kbCollapsed.value = new Set()
  kbExpandedKeys.value = []
  kbExpandedDetail.value = null
  kbQaCache.value = {}
  resetKbQaView()
  try {
    const r = await listKnowledgeByDoc(props.doc.id)
    kbList.value = r.success && Array.isArray(r.data) ? r.data : []
  } catch (e) { message.error(e.message || '加载知识块失败') }
  finally { kbLoading.value = false }
}, { immediate: true })
// 预览关闭（X/遮罩/ESC）同步回页面，避免页面侧 kbVisible 与组件内状态分叉
watch(kbVisible, v => { if (!v && props.open) emit('update:open', false) })

/** 知识块详情（全局搜索打开）：带加载/失败态，失败可重试 */
const openKbDetail = async row => {
  kbDetailRow.value = row
  kbDetail.value = null
  kbDetailErr.value = ''
  kbDetailLoading.value = true
  kbDetailVisible.value = true
  try {
    const r = await getKnowledgeDetail(row.id)
    if (r.success) kbDetail.value = r.data
    else kbDetailErr.value = r.msg || '加载详情失败'
  } catch (e) { kbDetailErr.value = e.message || '加载详情失败' }
  finally { kbDetailLoading.value = false }
}

// ── 编辑弹窗 ──
const kbEditVisible = ref(false)
const kbEditSaving = ref(false)
const kbEditForm = ref({ id: '', title: '', content: '' })
const kbEditImages = ref([])
const kbEditSnapshot = ref('')      // 打开时的标题+内容快照，用于未保存判断
const kbTaRef = ref(null)
const kbEditDirty = computed(() =>
  kbEditForm.value.title + '\u0000' + kbEditForm.value.content !== kbEditSnapshot.value)
const kbEditPreviewHtml = computed(() =>
  renderMd(prepKnowledgeContent(kbEditForm.value.content, kbEditImages.value), kbEditImages.value))
const openKbEdit = async row => {
  kbEditForm.value = { id: row.id, title: row.title || '', content: row.content || '' }
  kbEditImages.value = []
  kbEditSnapshot.value = kbEditForm.value.title + '\u0000' + kbEditForm.value.content
  kbEditVisible.value = true
  // 图片列表：预览渲染 + 「图片」插入菜单都要用（失败降级为空数组，预览显示 [图片] 原文）
  try {
    const r = await getKnowledgeDetail(row.id)
    if (r.success && Array.isArray(r.data?.images)) kbEditImages.value = r.data.images
  } catch (e) { /* 预览降级为无图，不阻塞编辑 */ }
}
// 关闭（X/遮罩/ESC/取消按钮共用）：有未保存修改先确认，防误关丢稿
const closeKbEdit = () => {
  if (!kbEditDirty.value) { kbEditVisible.value = false; return }
  Modal.confirm({
    title: '放弃未保存的修改？',
    content: '标题或内容已修改但尚未保存',
    okText: '放弃修改', okType: 'danger', cancelText: '继续编辑',
    onOk: () => { kbEditVisible.value = false }
  })
}
const {
  wrap: kbWrap, linePrefix: kbLinePrefix, insertTable: kbInsertTable, onKeydown: onTaKeydown
} = useKbMarkdownTools({ taRef: kbTaRef, form: kbEditForm })

const saveKnowledgeEdit = async () => {
  if (!kbEditForm.value.title.trim()) { message.warning('标题不能为空'); return }
  if (!kbEditForm.value.content.trim()) { message.warning('内容不能为空'); return }
  kbEditSaving.value = true
  try {
    const r = await updateKnowledge(kbEditForm.value.id, kbEditForm.value.title.trim(), kbEditForm.value.content)
    if (r.success) {
      message.success('知识块已更新')
      kbEditVisible.value = false
      if (kbVisible.value) {
        const rr = await listKnowledgeByDoc(kbDocId.value)
        kbList.value = rr.success && Array.isArray(rr.data) ? rr.data : []
        refreshKbExpandedDetail()   // 正在展开的块同步刷新（含图片签名）
        // 编辑会重建该块问答对：缓存作废，展开态立即重取
        const editedId = kbEditForm.value.id
        delete kbQaCache.value[editedId]
        if (kbExpandedKeys.value[0] === editedId) loadKbQa(editedId, true)
      }
    } else message.error(r.msg || '更新失败')
  } catch (e) { message.error(e.message || '更新失败') }
  finally { kbEditSaving.value = false }
}
const toggleKbStatus = async (record, status) => {
  try {
    const r = await updateKnowledgeStatus(record.id, status)
    if (r.success) {
      message.success(status === 1 ? '已停用，该知识块不再参与召回' : '已启用，恢复召回')
      kbSearch.value = ''
      const res = await listKnowledgeByDoc(record.docId)
      if (res.success) kbList.value = res.data || []
    } else message.error(r.msg || '操作失败')
  } catch (e) { message.error(e.message || '操作失败') }
}
const delKnowledge = async id => {
  try {
    const r = await deleteKnowledge(id)
    if (r.success) {
      message.success('知识块已删除')
      delete kbQaCache.value[id]
      if (kbVisible.value) {
        const rr = await listKnowledgeByDoc(kbDocId.value)
        kbList.value = rr.success && Array.isArray(rr.data) ? rr.data : []
      }
      if (kbExpandedKeys.value[0] === id) { kbExpandedKeys.value = []; kbExpandedDetail.value = null }
      emit('refresh-docs')
    } else message.error(r.msg || '删除失败')
  } catch (e) { message.error(e.message || '删除失败') }
}

// ── 全局搜索 ──
const gSearchKw = ref('')
const gSearchLoading = ref(false)
const gResults = ref([])
watch(() => props.searchOpen, v => { if (v) { gSearchKw.value = ''; gResults.value = [] } })
const doGlobalSearch = async () => {
  const kw = gSearchKw.value.trim()
  if (!kw) { message.warning('请输入关键词'); return }
  gSearchLoading.value = true
  try {
    const r = await searchKnowledge(kw)
    if (r.success) gResults.value = r.data || []
    else message.error(r.msg || '搜索失败')
  } catch (e) { message.error(e.message || '搜索失败') }
  finally { gSearchLoading.value = false }
}
</script>

<style scoped src="./KbPreviewModal.css"></style>
