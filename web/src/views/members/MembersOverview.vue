<template>
<!-- 概览条：数字即筛选。每张卡点一下就是一次预设筛选，不是装饰 -->
<div class="mem-overview">
  <button class="mem-stat" @click="preset('all')">
    <span class="sic"><TeamOutlined /></span>
    <span class="txt"><b>{{ numOrDash(overview.total) }}</b><span>在册成员</span></span>
  </button>
  <button class="mem-stat" @click="preset('active')">
    <span class="sic"><PlayCircleOutlined /></span>
    <span class="txt"><b>{{ numOrDash(overview.active) }}</b><span>启用中</span></span>
  </button>
  <button class="mem-stat" :class="{ info: overview.pendingInvites > 0 }" @click="preset('invites')">
    <span class="sic"><SendOutlined /></span>
    <span class="txt"><b>{{ numOrDash(overview.pendingInvites) }}</b><span>在途邀请</span></span>
    <span v-if="overview.pendingInvites" class="jump">看清单 ›</span>
  </button>
  <button class="mem-stat" :class="{ warn: overview.expiringGrants > 0 }" @click="preset('expiring')">
    <span class="sic"><ClockCircleOutlined /></span>
    <span class="txt"><b>{{ numOrDash(overview.expiringGrants) }}</b><span>临期授权</span></span>
    <span v-if="overview.expiringGrants" class="jump">看清单 ›</span>
  </button>
  <button class="mem-stat" @click="preset('unassigned')">
    <span class="sic"><FolderOutlined /></span>
    <span class="txt"><b>{{ numOrDash(overview.unassignedDept) }}</b><span>未分配部门</span></span>
  </button>
  <button class="mem-stat" @click="preset('today')">
    <span class="sic"><RiseOutlined /></span>
    <span class="txt"><b>{{ numOrDash(overview.loggedInToday) }}</b><span>今日登录</span></span>
  </button>
</div>
</template>

<script setup>
import { inject } from 'vue'
import {
  TeamOutlined, PlayCircleOutlined, SendOutlined, ClockCircleOutlined, FolderOutlined, RiseOutlined
} from '@ant-design/icons-vue'

// 概览条（从 MembersPage.vue 抽出）：数字即筛选，每张卡点一下就是一次预设筛选。
const { overview, numOrDash, preset } = inject('memPageCtx')
</script>

<style scoped src="./MembersPage.css"></style>
