<template>
<div class="skill-grid">
  <div v-for="s in sorted" :key="s.source + ':' + s.name" class="app-card skill-card"
       :class="{ off: s.disabled, zero: isZero(s), picked: isSelected(s), 'has-check': batchMode }"
       @click="onCardClick(s)">
    <a-checkbox v-if="batchMode" class="card-check" :checked="isSelected(s)"
                @click.stop @change="toggleSelect(s)" />
    <div class="skill-card-head">
      <span class="cat-ic" :class="'cat-' + catKey(s)"><component :is="catIcon(s)" /></span>
      <span class="skill-card-name" :title="s.name">{{ s.name }}</span>
      <span class="app-pill" :class="pillCls(s)">{{ pillText(s) }}</span>
    </div>
    <div class="skill-card-tags">
      <span class="skill-tag">{{ s.category || '通用' }}</span>
      <span class="skill-tag src">{{ sourceLabel(s.source) }}</span>
    </div>
    <div class="skill-card-desc" :class="{ miss: !s.description }" :title="s.description || ''">
      {{ descText(s) }}
    </div>
    <div class="skill-card-data" :class="{ zero: isZero(s) }">
      <span>30 天 <b>{{ s.reads30d || 0 }}</b> 次</span>
      <span class="dot">·</span>
      <span>{{ s.disabled ? '停用中' : (s.lastUsedAt ? '最近 ' + relTime(s.lastUsedAt) : '从未被读取') }}</span>
      <svg v-if="sparkPoints(s)" class="spark" :class="'cat-' + catKey(s)"
           width="64" height="18" viewBox="0 0 64 18">
        <polyline :points="sparkPoints(s)" fill="none" stroke="currentColor" stroke-width="1.6" />
      </svg>
    </div>
    <div class="skill-card-foot" @click.stop>
      <a-switch v-if="s.disableable" size="small" :checked="!s.disabled"
                :loading="switching === s.name" @change="onSwitch(s, $event)" />
      <span v-else class="foot-dim">{{ s.disabled ? '已停用' : '生效中' }}</span>
      <button class="btn-view" @click="openDetail(s)"><line-chart-outlined /> 查看详情</button>
      <a-dropdown :trigger="['click']" placement="bottomRight">
        <button class="dots-btn" aria-label="更多操作"><more-outlined /></button>
        <template #overlay>
          <a-menu @click="({ key }) => onCardMenu(key, s)">
            <a-menu-item v-if="s.editable" key="edit"><edit-outlined /> 编辑</a-menu-item>
            <a-menu-item key="copy"><copy-outlined /> 复制为新技能</a-menu-item>
            <a-menu-item v-if="s.editable" key="versions"><history-outlined /> 版本历史</a-menu-item>
            <a-menu-item v-if="s.deletable" key="download"><download-outlined /> 下载 zip</a-menu-item>
            <a-menu-item v-if="s.editable" key="publish"><shop-outlined /> 上架到市场</a-menu-item>
            <template v-if="s.deletable">
              <a-menu-divider />
              <a-menu-item key="remove" danger><delete-outlined /> 删除</a-menu-item>
            </template>
          </a-menu>
        </template>
      </a-dropdown>
    </div>
  </div>
</div>
</template>

<script setup>
import { inject } from 'vue'
import { LineChartOutlined, MoreOutlined, EditOutlined, CopyOutlined, HistoryOutlined, DownloadOutlined, ShopOutlined, DeleteOutlined } from '@ant-design/icons-vue'
// 技能卡片网格（从 SkillsPage.vue 抽出）：卡面 + 开关 + ⋯ 菜单。
// 只做渲染；数据与动作都在 useSkillsList / useSkillsEditor。
const {
  sorted, source, batchMode, isSelected, toggleSelect,
  onCardClick, catKey, catIcon, pillCls, pillText,
  sourceLabel, descText, isZero, relTime, sparkPoints,
  switching, onSwitch, openDetail, onCardMenu
} = inject('skCtx')
</script>

<style scoped src="./SkillsPage.css"></style>
