<template>
<!-- 统计条：每个数字可点击下钻成筛选（效果图 SCENE 1 ①） -->
<div class="statbar">
  <button class="stat" @click="setStatFilter('all')">
    <span class="n">{{ summary.total }}</span><span class="l">全部技能</span>
    <span class="jump">全部 <right-outlined /></span>
  </button>
  <button class="stat" @click="setStatFilter('active')">
    <span class="n ok">{{ summary.active }}</span><span class="l">生效中</span>
    <span class="jump">筛选 <right-outlined /></span>
  </button>
  <button class="stat" @click="setStatFilter('sortMost')">
    <span class="n">{{ summary.reads30dTotal }}</span><span class="l">30 天被模型读取</span>
    <span class="jump">按使用排序 <right-outlined /></span>
  </button>
  <button class="stat warn" @click="setStatFilter('zero')">
    <warning-outlined class="s-ic" />
    <span class="n">{{ summary.zeroCall }}</span><span class="l">零调用</span>
    <span class="jump">去处理 <right-outlined /></span>
  </button>
  <button class="stat warn" @click="setStatFilter('missing')">
    <warning-outlined class="s-ic" />
    <span class="n">{{ summary.missingDesc }}</span><span class="l">缺描述</span>
    <span class="jump">去处理 <right-outlined /></span>
  </button>
  <!-- 原页头操作组：搜索 + 安装/新建，收进统计条右侧 -->
  <div class="stat-acts">
    <a-tooltip title="技能用来固化「这类问题该怎么做」：步骤、输出格式、禁忌。模型先看清单，需要时再读正文">
      <info-circle-outlined class="stat-hint-ic" />
    </a-tooltip>
    <a-input v-model:value="keyword" class="head-search" size="small" allow-clear placeholder="搜索名称、描述或分类">
      <template #prefix><search-outlined class="head-search-ic" /></template>
    </a-input>
    <a-tooltip title="刷新列表">
      <button class="app-icon-btn" aria-label="刷新技能列表" :disabled="loading" @click="load"><reload-outlined /></button>
    </a-tooltip>
    <a-tooltip title="上传 zip 安装">
      <button class="app-icon-btn" aria-label="上传 zip 安装" @click="openInstall('zip')"><upload-outlined /></button>
    </a-tooltip>
    <a-tooltip title="从 URL 安装">
      <button class="app-icon-btn" aria-label="从 URL 安装" @click="openInstall('url')"><link-outlined /></button>
    </a-tooltip>
    <button class="app-btn" @click="openCreate"><plus-outlined /> 新建技能</button>
  </div>
</div>
</template>

<script setup>
import { inject } from 'vue'
import { RightOutlined, SearchOutlined, ReloadOutlined, UploadOutlined, LinkOutlined, PlusOutlined, InfoCircleOutlined, WarningOutlined } from '@ant-design/icons-vue'
// 统计条（从 SkillsPage.vue 抽出）：每个数字可点击下钻成筛选，搜索/安装/新建收进右侧。
const {
  summary, setStatFilter, keyword, loading, load,
  openInstall, openCreate
} = inject('skCtx')
</script>

<style scoped src="./SkillsPage.css"></style>
