<template>
  <section v-if="inlinePreview" class="app-card pj-card pj-pv-card">
    <div v-if="previewEntry" class="pj-pv-head">
      <file-text-outlined class="pj-pv-ic" />
      <span class="pj-pv-name" :title="previewEntry.name">{{ previewEntry.name }}</span>
      <span class="pj-pv-meta">{{ fmtSize(previewEntry.size) }} · {{ fmtAgo(previewEntry.mtime) }}</span>
      <span class="pj-spacer"></span>
      <span v-if="previewEditable && !previewLoading && !previewError" class="pj-pv-acts">
        <span v-if="previewDirty" class="pj-pv-dirty">未保存</span>
        <template v-if="previewEditing">
          <button class="pj-text-btn" type="button" :disabled="previewSaving || !previewDirty"
                  @click="saveEdit">{{ previewSaving ? '保存中…' : '保存' }}</button>
          <button class="pj-text-btn" type="button" :disabled="previewSaving" @click="cancelEdit">取消</button>
        </template>
        <button v-else class="pj-text-btn" type="button" @click="startEdit">编辑</button>
      </span>
    </div>
    <div class="pj-pv-body">
      <div v-if="!previewEntry" class="pj-pv-empty">
        <file-text-outlined class="pj-pv-empty-ic" />
        <div>从右侧目录选一个文件，预览会出现在这里</div>
        <div class="pj-pv-sub">图片 / PDF / Markdown / 代码可预览，其他可下载</div>
      </div>
      <a-spin v-else :spinning="previewLoading">
        <div v-if="previewEditing" class="pj-pv-editor">
          <!-- eslint-disable-next-line vue/no-v-html -- 内容经 sanitize 的受控 Markdown/公告 HTML -->
          <pre ref="previewEditHlEl" class="pj-pv-edit-hl" aria-hidden="true"><code class="hljs" v-html="previewDraftHtml"></code></pre>
          <textarea ref="previewEditEl" v-model="previewDraft" class="pj-pv-edit"
                    spellcheck="false" wrap="off" @scroll="syncEditScroll"></textarea>
        </div>
        <div v-else-if="previewError" class="pj-pv-none">
          {{ previewError }}
          <button class="pj-text-btn" type="button" @click="selectFile(previewEntry)">重试</button>
        </div>
        <div v-else-if="previewKind === PV.IMAGE" class="pj-pv-img-wrap">
          <img class="pj-pv-img" :src="previewUrl" :alt="previewEntry.name" />
        </div>
        <iframe v-else-if="previewKind === PV.PAGE || previewKind === PV.PDF"
                class="pj-pv-frame" :src="previewUrl" :title="previewEntry.name"></iframe>
        <div v-else-if="previewKind === PV.MD" class="pj-pv-md">
          <!-- eslint-disable-next-line vue/no-v-html -- 内容经 sanitize 的受控 Markdown/公告 HTML -->
          <div class="md" v-html="previewHtml"></div>
        </div>
        <!-- eslint-disable-next-line vue/no-v-html -- 内容经 sanitize 的受控 Markdown/公告 HTML -->
        <pre v-else-if="previewKind === PV.TEXT || previewKind === PV.TABLE" class="pj-pv-text"><code class="hljs" v-html="previewCodeHtml"></code></pre>
        <div v-else class="pj-pv-none">
          <p>这个类型暂不支持预览</p>
          <button class="app-btn" type="button" @click="downloadPreview">下载文件</button>
        </div>
      </a-spin>
      <div v-if="previewEntry && previewTruncated && !previewError" class="pj-pv-note">
        文件较大，只读回前一段；完整内容请下载查看。
      </div>
    </div>
  </section>
</template>

<script setup>
// @ts-check
// 内嵌文件预览（从 ProjectPage.vue 抽出）：图片/PDF/页面/Markdown/代码，可编辑保存。
// 只在桌面两栏放得下时渲染；窄屏点击文件走新标签或下载。

import { inject } from 'vue'
import { FileTextOutlined } from '@ant-design/icons-vue'
import { PV } from '../../utils/artifactView'
import { fmtSize, fmtAgo } from './projectFormat'

const ctx = inject('pjPageCtx')
const {
  inlinePreview,
  previewEntry, previewLoading, previewError, previewKind, previewUrl, previewHtml,
  previewCodeHtml, previewEditable, previewDirty, previewEditing, previewSaving, previewDraft,
  previewDraftHtml, previewTruncated, previewEditEl, previewEditHlEl,
  selectFile, startEdit, cancelEdit, saveEdit, downloadPreview, syncEditScroll
} = ctx
</script>

<style scoped src="./ProjectPage.css"></style>
