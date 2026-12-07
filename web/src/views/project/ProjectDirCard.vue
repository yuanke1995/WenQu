<template>
  <section class="app-card pj-card pj-dir-card">
    <div class="pj-card-head">
      <h2 class="pj-card-title">工作区目录</h2>
      <span class="pj-spacer"></span>
      <button class="pj-text-btn" type="button" :disabled="rootPicking || rootBusy" @click="addRoot">
        {{ rootPicking ? '选择中…' : '＋ 添加文件夹' }}
      </button>
    </div>

    <div class="pj-roots">
      <div v-for="r in form.roots" :key="r.path" class="pj-root"
           :class="{ on: activeRoot && activeRoot.alias === r.alias }">
        <button class="pj-root-main" type="button" :title="'查看「' + r.alias + '」的目录内容'" @click="selectRoot(r)">
          <folder-filled class="pj-root-ic" />
          <span class="pj-root-name">
            {{ r.alias }}<span v-if="r.primary" class="pj-mini-pill" title="主目录：cwd 与相对路径的基准">主要</span>
          </span>
        </button>
        <button class="pj-root-path" type="button" title="点击复制完整路径" @click="copyRootPath(r)">{{ r.path }}</button>
        <span class="pj-root-acts">
          <button v-if="!form.isSshAlias" class="pj-text-btn" type="button" @click="openRoot(r)">打开</button>
          <button class="pj-text-btn danger" type="button"
                  :disabled="rootBusy || form.roots.length <= 1" @click="removeRoot(r)">移除</button>
        </span>
      </div>

      <div v-if="!form.roots.length" class="pj-empty">
        {{ form.isSshAlias ? '还没有绑定远端目录。' : '还没有绑定本机目录。' }}
        <button class="pj-text-btn" type="button" @click="addRoot">添加文件夹</button>
      </div>
      <div v-if="form.isSshAlias" class="pj-exec-pick">
        <span class="pj-mini-pill">本机 SSH</span>
        <span>{{ form.sshAlias }}（{{ executorId }}）</span>
      </div>
      <div v-if="!form.isSshAlias && !executorId" class="pj-exec-pick">
        <a-select size="small" style="min-width: 200px" :value="executorPick"
                  :options="executorOptions" placeholder="先选择一台在线的电脑" @change="chooseExecutor" />
      </div>
    </div>

    <div class="pj-divider"></div>

    <div class="pj-filebar">
      <span class="pj-filebar-title">文件</span>
      <span class="pj-filebar-count">{{ fileTotal }} 项</span>
      <span class="pj-spacer"></span>
      <a-input v-model:value="fileKw" size="small" allow-clear class="pj-search"
               placeholder="搜索当前文件夹" />
    </div>

    <div v-if="crumbs.length > 1" class="pj-crumbs">
      <template v-for="(c, i) in crumbs" :key="c.path">
        <span v-if="i" class="pj-crumb-sep">/</span>
        <button class="pj-crumb" :class="{ last: i === crumbs.length - 1 }"
                type="button" :disabled="i === crumbs.length - 1" @click="openDir(c.path)">{{ c.label }}</button>
      </template>
    </div>

    <div class="pj-files">
    <a-spin :spinning="fileLoading">
      <div v-if="fileError" class="pj-empty err">
        {{ fileError }}
        <button class="pj-text-btn" type="button" @click="loadFiles">重试</button>
      </div>
      <div v-else-if="!form.roots.length" class="pj-empty">绑定文件夹后，这里会列出目录内容。</div>
      <div v-else-if="!visibleFiles.length" class="pj-empty">
        {{ fileKw ? '没有匹配的文件' : '这个文件夹是空的' }}
      </div>
      <div v-else class="pj-file-list">
        <div class="pj-file-row pj-file-head">
          <span></span>
          <span>名称</span>
          <span class="pj-col-size">大小</span>
          <span class="pj-col-time">时间</span>
        </div>
        <button v-for="e in visibleFiles" :key="e.path" class="pj-file-row" type="button"
                :class="{ on: previewEntry && previewEntry.path === e.path }"
                :title="e.kind === 'dir' ? '打开文件夹' : (e.viewUrl || previewKindOf(e) !== PV.NONE ? '预览' : '下载')"
                @click="onFileClick(e)">
          <folder-filled v-if="e.kind === 'dir'" class="pj-dir-ic" />
          <file-text-outlined v-else class="pj-file-ic" />
          <span class="pj-file-name">{{ e.name }}</span>
          <span class="pj-col-size">{{ e.kind === 'dir' ? '—' : fmtSize(e.size) }}</span>
          <span class="pj-col-time">{{ e.kind === 'dir' ? '—' : fmtAgo(e.mtime) }}</span>
        </button>
      </div>
      <div v-if="fileTruncated" class="pj-note pj-list-note">
        这一层只列了前 {{ fileEntries.length }} 项，共 {{ fileTotal }} 项。
      </div>
    </a-spin>
    </div>
  </section>
</template>

<script setup>
// @ts-check
// 工作区目录卡（从 ProjectPage.vue 抽出）：源文件夹列表 + 面包屑 + 当前文件夹内容。

import { inject } from 'vue'
import { FolderFilled, FileTextOutlined } from '@ant-design/icons-vue'
import { PV } from '../../utils/artifactView'
import { fmtSize, fmtAgo } from './projectFormat'

const ctx = inject('pjPageCtx')
const {
  form, activeRoot, executorId, executorPick, executorOptions, rootPicking, rootBusy,
  fileDir, fileEntries, fileTotal, fileKw, fileLoading, fileError, fileTruncated,
  crumbs, visibleFiles, previewEntry, previewKindOf,
  addRoot, removeRoot, chooseExecutor, selectRoot, openRoot, copyRootPath,
  loadFiles, openDir, onFileClick
} = ctx
</script>

<style scoped src="./ProjectPage.css"></style>
