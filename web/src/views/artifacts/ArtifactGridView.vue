<template>
  <!-- 产物网格视图（真实缩略：图片直出 / 网页 iframe / 文本前几行） -->
<div class="art-cards">
  <div v-for="r in visibleRows" :key="r.id"
       :class="['art-card', { picked: selectedIds.includes(r.id) }]"
       @click="onCardClick(r)">
    <div :ref="el => registerThumb(r, el)" class="art-thumb" :class="'k-' + kindOfRow(r)">
      <span class="art-thumb-badge" :class="'k-' + kindOfRow(r)">{{ extOfRow(r) }}</span>
      <a-checkbox :checked="selectedIds.includes(r.id)"
                  :class="['art-thumb-check', { on: selectionMode }]"
                  :aria-label="'选择 ' + (r.displayName || r.filename)"
                  @click.stop
                  @change="e => toggleSelect(r.id, e.target.checked)" />
      <div v-if="isArtifactMissing(r)" class="art-mini art-mini-missing" title="文件已被清理，无法预览">
        <file-exclamation-outlined class="art-mini-glyph" />
        <em class="art-missing-text">文件已清理</em>
      </div>
      <img v-else-if="kindOfRow(r) === 'image'" class="art-thumb-img"
           :src="resolveImg(r.url)" :alt="r.displayName || r.filename" @error="onThumbImgError(r, $event)" />
      <template v-else-if="previewKindOf(r) === 'page'">
        <iframe v-if="frameReady.has(r.id)" :ref="el => bindFrame(r.id, el)"
                class="art-thumb-frame" scrolling="no"
                :style="{ transform: 'scale(' + (frameScale[r.id] || 0.45) + ')' }"
                :src="resolveImg(r.url)" sandbox="allow-scripts" loading="lazy"
                referrerpolicy="no-referrer" tabindex="-1" aria-hidden="true"
                title="产物首屏预览" @load="onFrameLoad(r, $event)"></iframe>
        <div v-else class="art-mini art-mini-page">
          <div class="art-mini-bar"><i></i><i></i><i></i></div>
          <div class="art-mini-line accent"></div>
          <div class="art-mini-line"></div>
          <div class="art-mini-line short"></div>
        </div>
      </template>
      <div v-else-if="thumbLines(r)" class="art-thumb-text" :class="{ 'is-code': kindOfRow(r) === 'code' }">
        <div v-for="(l, i) in thumbLines(r)" :key="i"
             :class="['art-thumb-text-line', { head: l.head }]">{{ l.text }}</div>
      </div>
      <div v-else class="art-mini" :class="'art-mini-' + kindOfRow(r)">
        <template v-if="kindOfRow(r) === 'doc'">
          <div class="art-mini-line accent"></div>
          <div class="art-mini-line"></div>
          <div class="art-mini-line"></div>
          <div class="art-mini-line short"></div>
        </template>
        <template v-else-if="kindOfRow(r) === 'sheet'">
          <div class="art-mini-table">
            <i v-for="n in 9" :key="n" :class="{ head: n <= 3 }"></i>
          </div>
        </template>
        <template v-else-if="kindOfRow(r) === 'code'">
          <div class="art-mini-code">
            <i v-for="n in 4" :key="n" :class="{ short: n === 2 || n === 4 }"></i>
          </div>
        </template>
        <template v-else-if="kindOfRow(r) === 'archive'">
          <div class="art-archive-stack"><i></i><i></i><i></i></div>
        </template>
        <template v-else>
          <component :is="kindIcon(r)" class="art-mini-glyph" />
        </template>
      </div>
      <div v-if="!selectionMode" class="art-card-acts" @click.stop>
        <a v-if="canPreview(r) && !isArtifactMissing(r)" :href="resolveImg(r.url)" target="_blank" rel="noopener"
           data-pv :data-pv-name="r.filename" :data-pv-ext="r.ext"
           :data-pv-kind="previewKindOf(r)" :data-pv-size="r.size" :data-pv-id="r.id"
           class="art-card-act" title="预览"><eye-outlined /></a>
        <a-dropdown :trigger="['click']" placement="bottomRight">
          <button type="button" class="art-card-act" title="更多操作" aria-label="更多操作">
            <more-outlined />
          </button>
          <template #overlay>
            <a-menu class="art-menu" @click="e => onMenuClick(e.key, r)">
              <a-menu-item key="rename"><edit-outlined /> 重命名</a-menu-item>
              <a-menu-item key="move"><folder-open-outlined /> 移动到工作区</a-menu-item>
              <a-menu-item key="copy"><link-outlined /> 复制下载链接</a-menu-item>
              <a-menu-divider />
              <a-menu-item key="delete" danger><delete-outlined /> 删除</a-menu-item>
            </a-menu>
          </template>
        </a-dropdown>
      </div>
    </div>
    <div class="art-card-body">
      <div class="art-card-name" :title="r.displayName || r.filename">
        {{ r.displayName || baseName(r.filename) }}
      </div>
      <div class="art-card-meta">
        <span>{{ fmtSize(r.size) }}</span><span>·</span><span>{{ gridTime(r.createTime) }}</span>
      </div>
      <div v-if="r.sessionId" class="art-card-src" :class="{ gone: !r.sessionExists }"
           :title="r.sessionExists ? '来源：' + sourceTitle(r) : '来源会话已删除'">
        {{ r.sessionExists ? '来源：' + sourceTitle(r) : '来源会话已删除' }}
      </div>
    </div>
  </div>
</div>
</template>

<script setup>
// 产物网格视图（真实缩略：图片直出 / 网页 iframe / 文本前几行）（从 ArtifactsPage.vue 抽出）。
// 状态经 provide('artPageCtx') 交进来——页面持有数据与动作，本组件只负责这一块的渲染。
import { inject } from 'vue'
import {
  DeleteOutlined, EditOutlined, EyeOutlined, FileExclamationOutlined, FolderOpenOutlined,
  LinkOutlined, MoreOutlined
} from '@ant-design/icons-vue'
import { resolveImg, onImgError } from '../../utils/markdown'
import { canPreview, previewKindOf } from '../../utils/artifactView'
import {
  isArtifactMissing, markArtifactMissing, isMissingStatus, resourceStatusOf
} from '../../utils/artifactMissing'
import {
  baseName, extOfRow, fmtSize, gridTime, kindIcon, kindOfRow, sourceTitle
} from './artifactFormat'
const ctx = inject('artPageCtx')
const {
  viewMode, visibleRows, selectedIds, selectionMode, onCardClick, toggleSelect, onMenuClick,
  registerThumb, bindFrame, frameReady, frameScale, thumbLines, onFrameLoad
} = ctx

/** 图片加载失败：Resource Timing 里读到 404/410 就记为缺失并切占位；其余错误仍换灰底占位图 */
const onThumbImgError = (r, e) => {
  const src = (e && e.target && e.target.src) || resolveImg(r.url)
  if (isMissingStatus(resourceStatusOf(src))) { markArtifactMissing(r); return }
  onImgError(e)
}
</script>

<style scoped src="./ArtifactsPage.css"></style>
