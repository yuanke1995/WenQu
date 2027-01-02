<template>
  <!-- 产物列表视图（按工作区分组，行内可重命名） -->
<!-- 列表视图：按工作区分组 -->
<div v-if="viewMode === 'list'" class="art-list">
  <template v-for="g in groups" :key="g.key || '__unassigned__'">
    <div v-if="groups.length > 1" class="art-group">
      <span class="art-group-name">{{ g.title }}</span>
      <span class="art-group-count">{{ g.rows.length }}</span>
    </div>
    <div v-for="r in g.rows" :key="r.id"
         :class="['art-row', { picked: selectedIds.includes(r.id), selecting: selectionMode }]"
         @click="onRowClick(r)">
      <label class="art-check" @click.stop>
        <a-checkbox :checked="selectedIds.includes(r.id)"
                    :aria-label="'选择 ' + (r.displayName || r.filename)"
                    @change="e => toggleSelect(r.id, e.target.checked)" />
      </label>
      <span class="art-type" :class="'k-' + kindOfRow(r)">
        <component :is="kindIcon(r)" />
      </span>
      <div class="art-main">
        <div class="art-line">
          <template v-if="renameId === r.id">
            <div class="art-rename" @click.stop>
              <a-input :ref="setRenameInput" v-model:value="renameDraft" size="small"
                       :maxlength="60" placeholder="显示名" @press-enter="saveRename(r)"
                       @keydown.esc="cancelRename" />
              <button type="button" class="art-rename-ok" :disabled="renameSaving"
                      title="保存" @click="saveRename(r)"><check-outlined /></button>
              <button type="button" class="art-rename-no" title="取消" @click="cancelRename">
                <close-outlined />
              </button>
            </div>
          </template>
          <template v-else>
            <span class="art-name" :title="r.displayName || r.filename"
                  @dblclick.stop="startRename(r)">{{ r.displayName || baseName(r.filename) }}</span>
            <span class="art-badge" :class="'k-' + kindOfRow(r)">{{ extOfRow(r) }}</span>
            <span v-if="isArtifactMissing(r)" class="art-gone" title="文件已被清理，无法预览或下载">文件已清理</span>
          </template>
        </div>
        <div v-if="r.description" class="art-desc" :title="r.description">{{ r.description }}</div>
        <div class="art-meta">
          <span>{{ fmtSize(r.size) }}</span>
          <i class="art-dotsep">·</i>
          <span>{{ fmtTime(r.createTime) }}</span>
          <i class="art-dotsep">·</i>
          <span :class="['art-expire', { warn: expireSoon(r.expireTime) }]"
                :title="r.expireTime ? '预计清理时间：' + fmtTime(r.expireTime) : '产物不会被自动清理'">
            {{ fmtExpire(r.expireTime) }}
          </span>
          <template v-if="isRenamed(r)">
            <i class="art-dotsep">·</i>
            <span class="art-origin" :title="r.originalFilename || r.filename">
              原名：{{ r.originalFilename || r.filename }}
            </span>
          </template>
          <template v-if="r.sessionId">
            <i class="art-dotsep">·</i>
            <router-link v-if="r.sessionExists" class="art-src"
                         :to="{ path: '/chat', query: { sid: r.sessionId } }"
                         :title="'来源：' + sourceTitle(r)" @click.stop>
              <link-outlined /><span>来源：{{ sourceTitle(r) }}</span><arrow-right-outlined class="art-src-arrow" />
            </router-link>
            <span v-else class="art-src gone" title="来源会话已删除">
              <link-outlined /><span>来源会话已删除</span>
            </span>
          </template>
        </div>
      </div>
      <div class="art-acts" @click.stop>
        <a v-if="canPreview(r) && !isArtifactMissing(r)" :href="resolveImg(r.url)" target="_blank" rel="noopener"
           data-pv :data-pv-name="r.filename" :data-pv-ext="r.ext"
           :data-pv-kind="previewKindOf(r)" :data-pv-size="r.size" :data-pv-id="r.id"
           class="app-btn ghost small art-preview"
           title="预览（按住 Ctrl 或中键开成新标签页）">
          <eye-outlined /> 预览
        </a>
        <template v-if="!selectionMode">
          <a v-if="!isArtifactMissing(r)" :href="resolveImg(r.url)" :download="sanitizeFileName(r.originalFilename || r.filename)"
             class="app-btn ghost small art-icon-act" title="下载">
            <download-outlined />
          </a>
          <a-dropdown :trigger="['click']" placement="bottomRight">
            <button type="button" class="app-btn ghost small art-icon-act" title="更多操作"
                    aria-label="更多操作"><more-outlined /></button>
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
        </template>
      </div>
    </div>
  </template>
</div>
</template>

<script setup>
// 产物列表视图（按工作区分组，行内可重命名）（从 ArtifactsPage.vue 抽出）。
// 状态经 provide('artPageCtx') 交进来——页面持有数据与动作，本组件只负责这一块的渲染。
import { inject } from 'vue'
import {
  ArrowRightOutlined, CheckOutlined, CloseOutlined, DeleteOutlined, DownloadOutlined,
  EditOutlined, EyeOutlined, FolderOpenOutlined, LinkOutlined, MoreOutlined
} from '@ant-design/icons-vue'
import { resolveImg, onImgError } from '../../utils/markdown'
import { canPreview, previewKindOf } from '../../utils/artifactView'
import { isArtifactMissing } from '../../utils/artifactMissing'
import { sanitizeFileName } from '../../utils/fileName'
import {
  baseName, expireSoon, extOfRow, fmtExpire, fmtSize, fmtTime, isRenamed, kindIcon, kindOfRow, sourceTitle
} from './artifactFormat'
const ctx = inject('artPageCtx')
const {
  viewMode, groups, selectedIds, selectionMode, onRowClick, toggleSelect, onMenuClick,
  renameId, renameDraft, renameSaving, setRenameInput, startRename, cancelRename, saveRename
} = ctx
</script>

<style scoped src="./ArtifactsPage.css"></style>
