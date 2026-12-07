<template>
    <div class="app-card pf-card mem-card">
      <div class="pf-panel-head">
        <h2 class="app-card-title">
          我的记忆
          <span v-if="memOverview.daily && memOverview.daily.length" class="mem-count">
            {{ memOverview.daily.length }} 天日账
          </span>
        </h2>
        <a-select v-model:value="memAgentId" class="mem-agent-select" size="small"
                  :options="memAgentOptions" style="width: 240px" placeholder="用户级记忆"
                  @change="loadMemory" />
        <div class="pf-sub-hint" style="margin-top:4px">
          可切换查看各智能体的专属记忆（该智能体「记忆域」配为专属/叠加时才产生）；用户级记忆是全体智能体共享的那一份。
        </div>
        <p class="pf-panel-sub">
          助手会在问答结束后把值得长期记住的信息整理进下面的「长期记忆」，日账则是每天追加的原始记录。
          日账是只读的，删除后无法恢复。
        </p>
      </div>

      <!-- 长期记忆的生成闸（即时生效，不参与任何保存）：只关「问答后自动提炼」这一步，
           已沉淀的记忆在后续问答里照常被提起。关掉后下一轮起才停（正在跑的那一轮不受影响）。 -->
      <div class="mem-auto-row" style="display:flex;align-items:flex-start;gap:12px">
        <div class="mem-auto-text">
          <div class="mem-auto-title">自动提炼记忆</div>
          <p class="pf-sub-hint">关掉后不再记录新内容</p>
        </div>
        <a-switch :checked="memAutoEnabled" :loading="memAutoSaving" @change="toggleMemAuto" />
      </div>

      <a-spin :spinning="memLoading">
        <div v-if="memOverview.over" class="mem-warn">
          当前约 {{ memOverview.tokens }} token，超过硬上限 {{ memOverview.maxTokens }} token；
          超出部分不会进入模型上下文。
          <button class="app-link-btn" @click="onCompactMemory">按上限裁剪</button>
        </div>

        <div class="mem-toolbar">
          <button class="app-btn" :disabled="memEditing || memSaving" @click="startMemEdit">编辑</button>
          <button class="app-btn ghost" :disabled="!memOverview.content" @click="downloadMemory">下载</button>
          <button class="app-btn ghost mem-danger"
                  :disabled="memClearing || (!memOverview.content && !(memOverview.daily && memOverview.daily.length))"
                  @click="onClearMemory">清除全部</button>
          <span class="mem-meta">
            {{ memOverview.size || 0 }} 字符 · 约 {{ memOverview.tokens || 0 }} token
            / 上限 {{ memOverview.maxTokens || 0 }}
          </span>
        </div>

        <!-- 阅读态：按分类结构化呈现（用户不需要懂 Markdown） -->
        <div v-if="!memEditing" class="mem-view">
          <template v-if="memDocView.sections.length">
            <div v-for="sec in memDocView.sections" :key="sec.id" class="mem-sec">
              <div class="mem-sec-title">{{ sec.title }}</div>
              <template v-for="r in secRows(sec)" :key="r.e.id">
                <div v-if="r.kind === 'sub'" class="mem-sub-title">{{ r.e.title }}</div>
                <div v-else class="mem-line" :class="{ raw: r.e.kind === 'raw', indent: r.indent }">
                  <span v-if="r.e.kind === 'item'" class="mem-dot">•</span>
                  <span class="mem-line-text">{{ r.e.text }}</span>
                </div>
              </template>
            </div>
          </template>
          <p v-else class="mem-view-empty">还没有沉淀任何记忆</p>
        </div>

        <!-- 编辑态：结构化编辑（默认）+ 原文编辑（高级）。改动只在本地，保存后才落盘 -->
        <template v-if="memEditing">
          <p class="pf-sub-hint mem-edit-hint">
            按「分类 → 条目」编辑：点条目文字即可修改；删错了也不要紧，点「取消」可放弃本次全部改动，保存后才会生效。
          </p>
          <div v-if="!memRawMode" class="mem-edit">
            <div v-for="sec in memDoc.sections" :key="sec.id" class="mem-sec">
              <div class="mem-sec-head">
                <template v-if="sec._renaming">
                  <a-input v-model:value="sec._draft" size="small" class="mem-sec-input"
                           placeholder="分类名，如 用户偏好" @press-enter="commitSecRename(sec)" />
                  <button class="app-link-btn" @click="commitSecRename(sec)">确定</button>
                  <button class="app-link-btn" @click="sec._renaming = false">取消</button>
                </template>
                <template v-else>
                  <span class="mem-sec-title" title="点击重命名" @click="startSecRename(sec)">{{ sec.title || '未命名分类' }}</span>
                  <div class="mem-sec-acts">
                    <button class="app-link-btn" @click="addEntry(sec)">添加一条</button>
                    <button class="app-link-btn danger" @click="delSection(sec)">删除分类</button>
                  </div>
                </template>
              </div>
              <template v-for="r in secRows(sec)" :key="r.e.id">
                <div v-if="r.kind === 'sub'" class="mem-sub-head">
                  <template v-if="r.e._renaming">
                    <a-input v-model:value="r.e._draft" size="small" class="mem-sec-input"
                             placeholder="小节名" @press-enter="commitSubRename(r.e)" />
                    <button class="app-link-btn" @click="commitSubRename(r.e)">确定</button>
                    <button class="app-link-btn" @click="r.e._renaming = false">取消</button>
                  </template>
                  <template v-else>
                    <span class="mem-sub-title" title="点击重命名" @click="startSubRename(r.e)">{{ r.e.title || '未命名小节' }}</span>
                    <div class="mem-sec-acts">
                      <button class="app-link-btn" @click="addSubItem(r.e)">添加一条</button>
                      <button class="app-link-btn danger" @click="delSub(r.e)">删除小节</button>
                    </div>
                  </template>
                </div>
                <div v-else class="mem-line" :class="{ editing: memEditId === r.e.id, raw: r.e.kind === 'raw', indent: r.indent }">
                  <span v-if="r.e.kind === 'item'" class="mem-dot">•</span>
                  <template v-if="memEditId === r.e.id">
                    <a-textarea v-model:value="memEditDraft" class="mem-line-input"
                                :auto-size="{ minRows: 1, maxRows: 8 }" />
                    <div class="mem-line-acts">
                      <button class="app-link-btn" @click="commitEntryEdit">确定</button>
                      <button class="app-link-btn" @click="memEditId = ''">取消</button>
                    </div>
                  </template>
                  <template v-else>
                    <span class="mem-line-text" @click="startEntryEdit(r.e)">{{ r.e.text }}</span>
                    <div class="mem-line-acts">
                      <button class="app-link-btn" @click="startEntryEdit(r.e)">编辑</button>
                      <button class="app-link-btn danger" @click="removeEntryById(r.e.id)">删除</button>
                    </div>
                  </template>
                </div>
              </template>
            </div>
            <button class="app-btn ghost mem-add-sec" @click="addSection">+ 添加分类</button>
          </div>
          <a-textarea v-else v-model:value="memEditText" :rows="16"
                      show-count class="mem-edit-area" placeholder="MEMORY.md 内容（Markdown）" />
          <div class="mem-edit-foot">
            <span class="mem-edit-count" :class="{ over: memEditOver }">
              {{ memEditLen }} / {{ memOverview.maxChars || 0 }} 字符<template v-if="memEditOver">，已超上限</template>
            </span>
            <button class="app-link-btn" @click="toggleMemRaw">
              {{ memRawMode ? '切换为可视化编辑' : '切换为原文编辑' }}
            </button>
            <button class="app-btn" :disabled="memSaving || memEditOver" @click="saveMemory">
              {{ memSaving ? '保存中…' : '保存' }}
            </button>
            <button class="app-btn ghost" :disabled="memSaving" @click="cancelMemEdit">取消</button>
          </div>
        </template>

        <div class="mem-days">
          <div class="mem-days-head">日账</div>
          <div v-if="!memOverview.daily || !memOverview.daily.length" class="pf-sub-hint">还没有日账。</div>
          <div v-for="d in (memOverview.daily || [])" :key="d.date" class="mem-day-row">
            <span class="mem-day-date">{{ d.date }}</span>
            <span class="mem-meta">{{ fmtSize(d.size) }}</span>
            <div class="mem-day-acts">
              <button class="app-link-btn" @click="viewDaily(d.date)">查看</button>
              <button class="app-link-btn danger" @click="onDeleteDaily(d.date)">删除</button>
            </div>
          </div>
        </div>
        <p class="pf-sub-hint">
          最后合并：{{ memOverview.lastConsolidatedAt ? fmtTime(memOverview.lastConsolidatedAt) : '尚未合并' }}
          <template v-if="memOverview.lastConsolidatedAt">（后台大约每 30 分钟合并一次）</template>
        </p>
      </a-spin>

      <a-modal v-model:open="memViewOpen" :title="memViewTitle" :footer="null"
               :width="isNarrow ? '92%' : 720">
        <pre class="mem-md">{{ memViewText }}</pre>
      </a-modal>
    </div>
</template>

<script setup>
// @ts-check
// 我的记忆面板（从 ProfilePage.vue 抽出）：自动提炼开关 + 智能体记忆域切换 + 结构化阅读/编辑
// + 日账 + 裁剪/清空。展示与转发；状态与动作来自页面 provide 的 pfPageCtx。

import { inject } from 'vue'
import { isNarrow } from '../../h5/mobile'

const ctx = inject('pfPageCtx')
const {
  memLoading, memAgentId, memAgentOptions, memOverview, memDocView, secRows,
  memAutoEnabled, memAutoSaving, toggleMemAuto,
  memEditing, memRawMode, memDoc, memEditText, memEditId, memEditDraft, memEditLen, memEditOver,
  memSaving, memClearing, memViewOpen, memViewTitle, memViewText,
  loadMemory, startMemEdit, cancelMemEdit, toggleMemRaw, saveMemory,
  startEntryEdit, commitEntryEdit, removeEntryById, addEntry, addSubItem,
  startSecRename, commitSecRename, startSubRename, commitSubRename,
  addSection, delSection, delSub, onCompactMemory, onClearMemory, downloadMemory,
  viewDaily, onDeleteDaily, fmtSize, fmtTime
} = ctx

</script>

<style scoped src="./ProfilePage.css"></style>
