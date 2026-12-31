<template>
<a-spin v-if="loading && !items.length" style="display:block;margin:48px auto" />

<template v-else>
  <!-- 工具行：普通浏览/我的上架；搜索与「我安装的」隐藏（后者只看已装清单） -->
  <div v-if="!searching && tab !== 'installed'" class="mk-toolbar">
    <a-select v-model:value="sort" size="small" class="mk-sort" :options="SORT_OPTIONS"
              aria-label="排序方式" @change="onSortChange" />
    <div class="mk-chip-row">
      <button type="button" class="mk-chip" :class="{ on: !tag }" @click="pickTag('')">全部</button>
      <button v-for="t in tagOptions" :key="t" type="button" class="mk-chip"
              :class="{ on: tag === t }" @click="pickTag(t)">{{ t }}</button>
    </div>
    <MarketSearch />
  </div>
  <!-- 我安装的：汇总条 + 批量更新入口（数量与侧栏红点同源） -->
  <div v-if="tab === 'installed' && !searching" class="mk-summary">
    <span class="mk-summary-text">
      已装 <b>{{ counts?.installed || 0 }}</b> 个内容，其中 <b>{{ counts?.updates || 0 }}</b> 个可以更新
    </span>
    <button class="app-btn small" :disabled="!counts?.updates" @click="openBatch">
      <reload-outlined /> 批量更新
    </button>
    <MarketSearch />
  </div>
  <div v-else-if="searching" class="mk-search-hint">
    <span class="mk-search-hint-text">
      <template v-if="drill">在「{{ tabLabel(tab) }}」中找到 <b>{{ total }}</b> 条与「{{ appliedKeyword }}」相关的内容</template>
      <template v-else>在 {{ TYPE_TABS.length }} 个类型中找到 <b>{{ total }}</b> 条与「{{ appliedKeyword }}」相关的内容</template>
    </span>
    <MarketSearch />
  </div>

  <!-- 空态 -->
  <div v-if="!items.length" class="app-card key-empty">
    <template v-if="searching">
      <div class="key-empty-title">没有匹配的内容</div>
      <div class="key-empty-desc">没有名称、简介或标签包含「{{ appliedKeyword }}」的内容。</div>
      <div class="key-empty-ops">
        <button class="app-btn ghost small" @click="clearSearch">清除搜索</button>
      </div>
    </template>
    <template v-else-if="tag">
      <div class="key-empty-title">没有带「{{ tag }}」标签的内容</div>
      <div class="key-empty-desc">清除标签可以查看这个页签的全部内容。</div>
      <div class="key-empty-ops">
        <button class="app-btn ghost small" @click="pickTag('')">清除标签</button>
      </div>
    </template>
    <template v-else-if="tab === 'installed'">
      <div class="key-empty-title">还没有安装过内容</div>
      <div class="key-empty-desc">装过的技能、应用模板、工作流与 MCP 服务都会出现在这里，更新也会第一时间提示。</div>
      <div class="key-empty-ops">
        <button class="app-btn" @click="goTab(firstBrowseTab)">去逛逛</button>
      </div>
    </template>
    <template v-else-if="tab === 'mine'">
      <div class="key-empty-title">你还没有上架过内容</div>
      <div class="key-empty-desc">把自己的好东西上架，同事就能一键安装：固化的做法、配好的智能体、画好的流程都值得分享。</div>
      <div class="key-empty-ops">
        <button class="app-btn" @click="publishOpen = true"><cloud-upload-outlined /> 上架</button>
      </div>
    </template>
    <template v-else>
      <div class="key-empty-title">这个页签还是空的</div>
      <div class="key-empty-desc">
        <template v-if="otherTypeCount">其他页签还有 {{ otherTypeCount }} 件内容</template>
        <template v-else>第一个上架的人就是你。</template>
      </div>
      <div class="key-empty-ops">
        <button v-if="firstOtherTab" class="app-btn ghost small" @click="goTab(firstOtherTab.key)">
          去{{ firstOtherTab.label }}页签
        </button>
        <button v-if="tab !== 'mcp'" class="app-btn" @click="publishOpen = true"><cloud-upload-outlined /> 上架</button>
        <button v-else-if="isAdmin" class="app-btn" @click="openMcpModal()"><plus-outlined /> 新增 MCP 服务</button>
      </div>
    </template>
  </div>

  <!-- 全局搜索：按类型分组的紧凑行 -->
  <template v-else-if="searching && !drill">
    <div v-for="g in searchGroups" :key="g.key" class="mk-res-group">
      <div class="mk-res-head">
        <span class="t">{{ g.label }}</span><span class="n">{{ g.items.length }}</span>
        <button type="button" class="mk-res-more" @click="drillTo(g.key)">在{{ g.label }}页签查看 →</button>
      </div>
      <div v-for="it in g.items" :key="it.id" class="mk-res-row">
        <span class="mk-type-icon" :class="it.itemType"><component :is="typeIcon(it.itemType)" /></span>
        <div class="mk-res-main">
          <div class="mk-res-name">
            <span class="txt">{{ it.name }}</span>
            <span v-if="it.authorUid === 'system'" class="app-pill plain key-tag mk-official">平台官方</span>
            <span v-if="stateOf(it)" class="app-pill key-tag" :class="stateOf(it).cls">{{ stateOf(it).label }}</span>
          </div>
          <div class="mk-res-desc">{{ it.summary || '暂无简介' }}</div>
        </div>
        <div class="mk-res-meta">
          <span v-if="versionLabel(it)" class="mk-ver" :class="{ delta: it.hasUpdate }">{{ versionLabel(it) }}</span>
          <span class="mk-author">{{ it.authorName }}</span>
          <span v-if="it.installCount">{{ it.installCount }} 次安装</span>
        </div>
        <div class="mk-res-act">
          <button class="app-link-btn" @click="openDetail(it)">详情</button>
          <template v-if="actionOf(it)">
            <span v-if="actionOf(it).text" class="mk-note">{{ actionOf(it).label }}</span>
            <button v-else class="app-link-btn accent" :disabled="actionOf(it).disabled"
                    @click="actionOf(it).run()">{{ actionOf(it).label }}</button>
          </template>
        </div>
      </div>
    </div>
    <div v-if="hasMore" class="mk-load-more">
      <button class="app-btn ghost small" :disabled="loadingMore" @click="loadMore">
        {{ loadingMore ? '加载中…' : `加载更多（还有 ${total - items.length} 个）` }}
      </button>
    </div>
  </template>

  <!-- 卡片网格 -->
  <template v-else>
    <div class="mk-grid">
      <div v-for="it in items" :key="it.id" class="app-card mk-card">
        <div class="mk-card-head">
          <span class="mk-type-icon" :class="it.itemType"><component :is="typeIcon(it.itemType)" /></span>
          <span class="mk-card-name" :title="it.name">{{ it.name }}</span>
          <span v-if="it.authorUid === 'system'" class="app-pill plain key-tag mk-official">平台官方</span>
          <span v-if="it.itemType === 'mcp' && it.requiresAuth" class="app-pill warn plain key-tag">需认证</span>
          <span v-if="stateOf(it)" class="app-pill key-tag" :class="stateOf(it).cls">{{ stateOf(it).label }}</span>
        </div>
        <div class="mk-card-desc" :title="it.summary || ''">{{ it.summary || '暂无简介' }}</div>
        <!-- MCP：目录只下发地址与传输类型（等宽字体一眼可辨），不含任何凭据 -->
        <div v-if="it.itemType === 'mcp' && it.url" class="mk-url-row">
          <span class="mk-transport">{{ it.mcpType || 'streamable' }}</span>
          <span class="mk-url" :title="it.url">{{ it.url }}</span>
        </div>
        <div v-if="it.tags && it.tags.length" class="mk-card-tags">
          <button v-for="t in it.tags" :key="t" class="mk-tag" type="button" @click="pickTag(t)">{{ t }}</button>
        </div>
        <div class="mk-card-meta">
          <span class="mk-author" :title="it.authorUid">{{ it.authorName }}</span>
          <span v-if="versionLabel(it)" class="mk-ver" :class="{ delta: it.hasUpdate }">{{ versionLabel(it) }}</span>
          <span v-if="it.installCount">{{ it.installCount }} 次安装</span>
          <span v-if="it.updateTime">{{ fmtDate(it.updateTime) }}</span>
        </div>
        <!-- 我的上架：作者数据（近 30 天安装趋势 + 最近安装人），没有流水就不占位 -->
        <div v-if="tab === 'mine' && statsOf(it)" class="mk-stats">
          <div class="mk-stats-line">
            <span>近 30 天 <b>{{ statsOf(it).count30 }}</b> 次安装</span>
            <span class="mk-spark">
              <i v-for="(p, i) in statsOf(it).series" :key="i"
                 :style="{ height: barHeight(p.count, statsOf(it)) }" />
            </span>
          </div>
          <div v-if="statsOf(it).recent && statsOf(it).recent.length" class="mk-installers">
            <span v-for="p in statsOf(it).recent" :key="p.uid" class="mk-ava"
                  :title="p.name">{{ initialOf(p.name) }}</span>
          </div>
        </div>
        <div class="mk-card-foot">
          <button class="app-link-btn" @click="openDetail(it)">详情</button>
          <!-- MCP 目录：管理员=编辑/下架；用户按四态分流（已装>同名>超限>可装）。
               「我安装的」只做使用者视角，不暴露目录管理动作 -->
          <template v-if="it.itemType === 'mcp' && isAdmin && tab !== 'installed'">
            <button class="app-link-btn" @click="openMcpModal(it)">编辑</button>
            <button class="app-link-btn" @click="toggleOnline(it)">{{ it.online ? '下架' : '重新上架' }}</button>
          </template>
          <template v-else-if="it.mine && tab !== 'installed'">
            <button class="app-link-btn" @click="openMeta(it)">编辑上架信息</button>
            <button class="app-link-btn" @click="toggleOnline(it)">{{ it.online ? '下架' : '重新上架' }}</button>
            <button class="app-link-btn danger" @click="removeItem(it)">删除</button>
          </template>
          <template v-else-if="actionOf(it)">
            <span v-if="actionOf(it).text" class="mk-note">{{ actionOf(it).label }}</span>
            <button v-else class="app-link-btn accent" :disabled="actionOf(it).disabled"
                    @click="actionOf(it).run()">{{ actionOf(it).label }}</button>
          </template>
        </div>
      </div>
    </div>
    <div v-if="hasMore" class="mk-load-more">
      <button class="app-btn ghost small" :disabled="loadingMore" @click="loadMore">
        {{ loadingMore ? '加载中…' : `加载更多（还有 ${total - items.length} 个）` }}
      </button>
    </div>
    <p v-if="tab === 'mcp'" class="mk-foot-hint">
      安装后出现在「智能体 → MCP 外部工具」；需要认证的服务请在那里补充请求头。每人最多 {{ mcpQuota.max }} 个。
    </p>
  </template>
</template>
</template>

<script setup>
import { inject } from 'vue'
import { CloudUploadOutlined, PlusOutlined, ReloadOutlined } from '@ant-design/icons-vue'
import MarketSearch from './MarketSearch.vue'
// 页签内容（从 MarketplacePage.vue 抽出）：工具行 + 空态 + 全局搜索结果 + 卡片网格。
// 只做渲染；列表与筛选在 useMarketList，动作在 useMarketActions。口径表统一从 mkCtx 取，勿再 import。
const {
  loading, items, searching, tab, sort,
  SORT_OPTIONS, onSortChange, tag, tagOptions, pickTag,
  counts, openBatch, drill, tabLabel, TYPE_TABS,
  total, appliedKeyword, clearSearch, goTab, firstBrowseTab,
  otherTypeCount, firstOtherTab, openMcpModal, publishOpen, isAdmin,
  searchGroups, drillTo, typeIcon, stateOf, versionLabel,
  openDetail, actionOf, hasMore, loadingMore, loadMore,
  statsOf, barHeight, initialOf, fmtDate, openMeta,
  toggleOnline, removeItem, mcpQuota
} = inject('mkCtx')
</script>

<style scoped src="./MarketplacePage.css"></style>
