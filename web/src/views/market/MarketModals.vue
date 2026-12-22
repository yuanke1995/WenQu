<template>
<!-- 详情 -->
<a-modal v-model:open="detailOpen" :title="detail.name || ''" :footer="null" :width="820" destroy-on-close>
  <a-spin v-if="detailLoading" style="display:block;margin:36px auto" />
  <template v-else>
    <div class="mk-view-meta">
      <span class="mk-author">{{ detail.authorName }}</span>
      <span class="mk-ver">{{ fmtVersion(detail.version) }}</span>
      <span v-if="detail.installCount">{{ detail.installCount }} 次安装</span>
      <span v-if="detail.updateTime">更新于 {{ fmtDate(detail.updateTime) }}</span>
      <span v-if="stateOf(detail)" class="app-pill key-tag" :class="stateOf(detail).cls">{{ stateOf(detail).label }}</span>
    </div>
    <!-- MCP：地址与传输类型常驻可见（装前可核对装的是什么） -->
    <div v-if="detail.itemType === 'mcp' && detail.url" class="mk-url-row" style="margin:0 0 8px">
      <span class="mk-transport">{{ detail.mcpType || 'streamable' }}</span>
      <span class="mk-url" :title="detail.url">{{ detail.url }}</span>
    </div>
    <div v-if="detail.tags && detail.tags.length" class="mk-card-tags" style="margin-bottom:8px">
      <button v-for="t in detail.tags" :key="t" class="mk-tag" type="button"
              @click="pickTag(t); detailOpen = false">{{ t }}</button>
    </div>
    <div class="mk-view-tabs">
      <button class="app-link-btn" :class="{ on: detailTab === 'desc' }" @click="detailTab = 'desc'">介绍</button>
      <button class="app-link-btn" :class="{ on: detailTab === 'content' }" @click="detailTab = 'content'">内容</button>
      <button class="app-link-btn" :class="{ on: detailTab === 'versions' }" @click="detailTab = 'versions'">版本历史</button>
    </div>
    <!-- eslint-disable-next-line vue/no-v-html -- 内容经 sanitize 的受控 Markdown/公告 HTML -->
    <div v-if="detailTab === 'desc'" class="md mk-view-body" v-html="renderMd(detail.description || detail.summary || '暂无介绍')" />
    <!-- 内容页签：按类型给结构化预览（技能正文/能力摘要/只读流程/参数表），原始配置折叠可查 -->
    <MarketItemContentView v-else-if="detailTab === 'content'" :item="detail" :quota="mcpQuota" />
    <div v-else class="mk-versions">
      <div v-if="detailVersionsLoading" class="mk-versions-empty">加载中…</div>
      <div v-else-if="detailVersionsError" class="mk-versions-empty">版本历史读取失败。</div>
      <div v-else-if="!detailVersions.length" class="mk-versions-empty">还没有版本记录。</div>
      <div v-for="(v, i) in detailVersions" :key="i" class="mk-version">
        <div class="mk-version-head">
          <span class="mk-version-no">{{ fmtVersion(v.version) }}</span>
          <span class="mk-version-date">{{ fmtDate(v.createTime) }}</span>
        </div>
        <div class="mk-version-note" :class="{ muted: !v.releaseNote }">
          {{ v.releaseNote || '作者没有填写这次更新说明' }}
        </div>
      </div>
    </div>

    <!-- MCP：认证提醒常驻可见（不随页签切换消失） -->
    <div v-if="detail.itemType === 'mcp' && detail.requiresAuth" class="mk-auth-note">
      该服务需要认证请求头。这里只提供地址与传输类型，不含任何凭据；
      安装后请在「智能体 → MCP 外部工具」编辑该服务，补充请求头凭据。
    </div>

    <div class="key-modal-foot">
      <button v-if="detail.mine && detail.itemType !== 'mcp'" class="app-btn ghost" @click="goManageAsset(detail)">管理原资产</button>
      <button v-if="detail.itemType !== 'mcp' && detail.online" class="app-btn ghost" @click="download(detail)">下载物品包</button>
      <!-- MCP：按四态分流（与卡片同口径）；非 MCP 走原有安装流（作者也能装：上架后自己装一遍验证是常事） -->
      <template v-if="detail.itemType === 'mcp' && detail.online">
        <button v-if="detail.mcpState === 'installed'" class="app-btn ghost" @click="goMcpPanel">去 MCP 页</button>
        <button v-else-if="detail.mcpState === 'name_conflict'" class="app-btn ghost" @click="goMcpPanel">去 MCP 页处理</button>
        <button v-else-if="detail.mcpState === 'quota_full'" class="app-btn" disabled>已达上限</button>
        <button v-else-if="detail.mcpState !== 'broken'" class="app-btn" :disabled="busy(detail.id)" @click="doInstall(detail, false)">
          {{ busy(detail.id) ? '安装中…' : '安装到我的 MCP' }}
        </button>
      </template>
      <button v-else-if="detail.itemType !== 'mcp' && detail.online" class="app-btn" :disabled="busy(detail.id)"
              @click="onDetailPrimary(detail)">
        {{ busy(detail.id) ? '安装中…' : installLabel(detail) }}
      </button>
      <button class="app-btn ghost" @click="detailOpen = false">关闭</button>
    </div>
  </template>
</a-modal>

<!-- 上架（与技能页共用弹窗组件） -->
<MarketPublishModal v-model:open="publishOpen" @published="onPublished" />
<!-- 更新说明 / 批量更新 / 编辑信息 -->
<MarketUpdateModal v-model:open="updateOpen" :item="updateItem" :versions="updateVersions"
                   :loading="updateLoading" @confirm="onUpdateConfirm" />
<MarketBatchUpdateModal v-model:open="batchOpen" :items="updatesList" @done="onBatchDone" />
<MarketMetaModal v-model:open="metaOpen" :item="metaItem" @saved="onMetaSaved" />
<!-- MCP 目录条目（仅管理员；新增与编辑共用） -->
<MarketMcpPublishModal v-model:open="mcpModalOpen" :edit-item="mcpEditItem" @published="refresh" />
</template>

<script setup>
import { inject } from 'vue'
import { renderMd } from '../../utils/markdown'
import MarketPublishModal from '../../components/MarketPublishModal.vue'
import MarketUpdateModal from '../../components/MarketUpdateModal.vue'
import MarketBatchUpdateModal from '../../components/MarketBatchUpdateModal.vue'
import MarketMetaModal from '../../components/MarketMetaModal.vue'
import MarketItemContentView from '../../components/MarketItemContentView.vue'
import MarketMcpPublishModal from '../../components/MarketMcpPublishModal.vue'
import { fmtVersion, fmtDate, stateOf, installLabel } from './marketFormat'
// 详情 / 上架 / 更新说明 / 批量更新 / 编辑信息 / MCP 目录 六个弹窗（从 MarketplacePage.vue 抽出）。
const {
  detailOpen, detail, detailLoading, detailTab, mcpQuota, detailVersionsLoading,
  detailVersionsError, detailVersions, pickTag, goManageAsset, download,
  goMcpPanel, busy, doInstall, onDetailPrimary,
  publishOpen, onPublished, updateOpen, updateItem, updateVersions,
  updateLoading, onUpdateConfirm, batchOpen, updatesList, onBatchDone,
  metaOpen, metaItem, onMetaSaved, mcpModalOpen, mcpEditItem,
  refresh
} = inject('mkCtx')
</script>

<style scoped src="./MarketplacePage.css"></style>
