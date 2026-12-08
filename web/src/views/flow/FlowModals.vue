<template>
    <!-- 第 3 期：凭据管理（个人资产，值加密落库、出参脱敏） -->
    <a-modal v-model:open="credModal" title="凭据管理" :footer="null" width="620px">
      <div class="wf-hint" style="margin-bottom:10px">
        供 HTTP 节点以 <code v-pre>{{credential:名称}}</code> 引用：值加密保存，不进 DSL / 运行记录；
        运行时按<strong>运行发起人</strong>解密填入，因此共享工作流时应各自准备自己的凭据。
      </div>
      <a-spin :spinning="credLoading">
        <div v-for="c in credentials" :key="c.id" class="cred-row">
          <div class="cred-main">
            <span class="cred-name">{{ c.name }}</span>
            <span class="cred-val">{{ c.valueMasked || '（空）' }}</span>
            <span v-if="c.remark" class="wf-meta">{{ c.remark }}</span>
          </div>
          <button class="app-btn ghost small" @click="editCredential(c)">编辑</button>
          <button class="app-btn ghost small wf-del" @click="removeCredential(c)">删除</button>
        </div>
        <div v-if="!credentials.length && !credLoading" class="wf-hint">还没有凭据——在下面添加第一条。</div>
      </a-spin>
      <div class="cred-form">
        <div class="cred-form-title">{{ credForm.id ? '编辑凭据' : '新建凭据' }}</div>
        <div class="wf-rows">
          <a-input v-model:value="credForm.name" size="small" placeholder="名称（引用时用它，如 apiKey）" style="width:40%" />
          <a-input-password v-model:value="credForm.value" size="small"
                            :placeholder="credForm.id ? '值（留空保持不变）' : '值（密钥/Token）'" style="width:44%" />
        </div>
        <div class="wf-rows" style="margin-top:6px">
          <a-input v-model:value="credForm.remark" size="small" placeholder="备注（可选）" style="width:86%" />
          <button class="app-btn small" :disabled="credSaving" @click="saveCredential">{{ credForm.id ? '保存' : '添加' }}</button>
          <button v-if="credForm.id" class="app-btn ghost small" @click="resetCredForm">取消</button>
        </div>
      </div>
    </a-modal>

    <!-- 条件出边选分支 -->
    <a-modal v-model:open="branchPick" title="选择分支" ok-text="连上" cancel-text="取消" @ok="confirmBranch" @cancel="pendingConn = null">
      <div class="wf-hint" style="margin-bottom:8px">「{{ pendingNodeLabel }}」到目标的连线挂在哪个分支上？</div>
      <a-radio-group v-model:value="pendingBranch" style="width:100%">
        <div v-for="b in pendingBranchOptions" :key="b.key" class="wf-branch-radio">
          <a-radio :value="b.key" :disabled="b.used">{{ b.key }}{{ b.used ? '（已连线）' : '' }}</a-radio>
        </div>
      </a-radio-group>
    </a-modal>

    <!-- 运行入参 -->
    <a-modal v-model:open="runModal" title="运行工作流" ok-text="运行" cancel-text="取消"
             :confirm-loading="busy" @ok="doRun">
      <div v-if="startInputs.length" class="wf-run-form">
        <div v-for="p in startInputs" :key="p.key" class="wf-form-item">
          <label>{{ p.key }}<span v-if="p.required" class="wf-req">*</span></label>
          <a-input v-model:value="runInputs[p.key]" placeholder="该入参的值" />
        </div>
      </div>
      <div v-else class="wf-hint">开始节点未定义入参，直接运行。</div>
    </a-modal>

    <!-- 运行历史 -->
    <a-modal v-model:open="historyModal" title="运行历史" :footer="null" width="720px">
      <a-spin :spinning="historyLoading">
        <div v-if="!history.length" class="wf-hint">还没有运行记录</div>
        <div v-else class="wf-history">
          <div v-for="r in history" :key="r.id" class="wf-history-item" @click="openRunDetail(r)">
            <div class="wf-history-head">
              <a-tag :color="runColor(r.status)">{{ runLabel(r.status) }}</a-tag>
              <span class="wf-history-meta">{{ r.triggerType === 'manual' ? '手动' : r.triggerType }}</span>
              <span class="wf-history-meta">{{ fmtTime(r.startedAt) }}</span>
              <span class="wf-history-meta">{{ r.durationMs != null ? fmtMs(r.durationMs) : '' }}</span>
              <a class="wf-history-link">查看节点记录 →</a>
            </div>
            <div v-if="r.error" class="wf-trace-error">{{ r.error }}</div>
          </div>
        </div>
      </a-spin>
    </a-modal>

    <!-- 右键菜单：节点 / 连线 / 画布空白，Teleport 到 body（fixed 定位不受祖先 transform 影响） -->
    <Teleport to="body">
      <div v-if="ctxMenu.open" ref="ctxMenuEl" class="wf-ctx-menu"
           :style="{ left: ctxMenu.x + 'px', top: ctxMenu.y + 'px' }" @contextmenu.prevent>
        <!-- 节点右键 -->
        <template v-if="ctxMenu.kind === 'node'">
          <div class="wf-ctx-item" @click="ctxOpenProps"><span class="wf-ctx-ico">⚙</span>打开属性</div>
          <div class="wf-ctx-item" :class="{ disabled: ctxNodeIsStart }" @click="ctxCopyNode">
            <span class="wf-ctx-ico">⧉</span>复制节点
          </div>
          <div class="wf-ctx-sep" />
          <div class="wf-ctx-item" @click="ctxDeleteNode">
            <span class="wf-ctx-ico">✕</span>删除节点<span class="wf-ctx-key">Del</span>
          </div>
        </template>
        <!-- 连线右键 -->
        <template v-else-if="ctxMenu.kind === 'edge'">
          <div class="wf-ctx-item" @click="ctxDeleteEdge">
            <span class="wf-ctx-ico">✕</span>删除连线<span class="wf-ctx-key">Del</span>
          </div>
        </template>
        <!-- 画布空白右键 -->
        <template v-else>
          <div class="wf-ctx-item has-sub"><span class="wf-ctx-ico">✚</span>添加节点<span class="wf-ctx-arrow">▸</span>
            <div class="wf-ctx-sub">
              <div v-for="t in PALETTE" :key="t.type" class="wf-ctx-item"
                   :class="{ disabled: t.type === 'start' && hasStart }" @click="ctxAddNode(t.type)">
                <span class="wf-ctx-ico">{{ t.icon }}</span>{{ t.label }}
              </div>
            </div>
          </div>
          <div v-if="nodeClipboard" class="wf-ctx-item" @click="ctxPaste"><span class="wf-ctx-ico">⎘</span>粘贴节点</div>
          <div class="wf-ctx-sep" />
          <div class="wf-ctx-item" @click="ctxSelectAll"><span class="wf-ctx-ico">☐</span>全选节点</div>
          <div class="wf-ctx-sep" />
          <div class="wf-ctx-item" @click="ctxFitView"><span class="wf-ctx-ico">⤢</span>适应视图</div>
          <div class="wf-ctx-item" @click="ctxZoomIn"><span class="wf-ctx-ico">⊕</span>放大</div>
          <div class="wf-ctx-item" @click="ctxZoomOut"><span class="wf-ctx-ico">⊖</span>缩小</div>
          <div class="wf-ctx-item" @click="ctxResetZoom"><span class="wf-ctx-ico">◎</span>重置缩放</div>
        </template>
      </div>
    </Teleport>
</template>

<script setup>
// @ts-check
// 工作流页的弹窗与右键菜单（从 FlowEditor.vue 抽出）：凭据管理、分支选择、运行入参、
// 运行历史、右键菜单（节点 / 连线 / 画布空白）。
//
// 抽出理由：约 120 行模板，全是「叠在画布上的层」；状态与动作由页面 provide 的 wfPageCtx 下发。

import { inject } from 'vue'
import { PALETTE } from './flowMeta'

const ctx = inject('wfPageCtx')
const {
  credModal, credLoading, credSaving, credentials, credForm, credentialNames,
  editCredential, removeCredential, resetCredForm, saveCredential,
  branchPick, pendingBranch, pendingConn, pendingNodeLabel, pendingBranchOptions,
  confirmBranch, closeBranchPick,
  runModal, runInputs, startInputs, busy, doRun, closeRunModal,
  historyModal, historyLoading, history, openRunDetail, closeHistory,
  runColor, runLabel, fmtTime, fmtMs,
  ctxMenu, ctxMenuEl, hasStart, nodeClipboard,
  ctxOpenProps, ctxCopyNode, ctxPaste, ctxDeleteNode, ctxNodeIsStart,
  ctxDeleteEdge, ctxAddNode, ctxFitView, ctxZoomIn, ctxZoomOut, ctxResetZoom, ctxSelectAll
} = ctx
</script>

<style scoped src="./FlowEditor.css"></style>
