<template>
    <div class="app-card pf-card shm-card">
      <div class="pf-panel-head">
        <h2 class="app-card-title">
          分享管理
          <span v-if="shareOnCount" class="mem-count">{{ shareOnCount }} 条生效中</span>
        </h2>
        <p class="pf-panel-sub">
          会话分享生成的是<strong>只读链接</strong>：拿到链接的人可以查看这段对话，不能继续提问。
          链接展示的是会话<strong>最新内容而非快照</strong>——分享后继续在这段对话里聊到敏感内容，链接页也会跟着变。
          停止分享后链接立即失效，记录保留到清理周期结束（与会话保留期一致），也可以随时手动清除。
        </p>
      </div>
      <a-spin :spinning="shareLoading">
        <div v-if="!shares.length" class="mem-empty">
          <div class="mem-empty-ico">🔗</div>
          <p class="mem-empty-title">还没有分享过任何会话</p>
          <p class="pf-sub-hint">在对话页顶栏生成只读链接</p>
        </div>
        <div v-else class="shm-list">
          <div v-for="s in shares" :key="s.sessionId" class="shm-item"
               :class="{ off: !s.enabled, focus: focusSid === s.sessionId }">
            <div class="shm-main">
              <div class="shm-title">
                {{ s.title }}
                <span v-if="s.orphaned" class="shm-tag warn">会话已删除</span>
                <span v-else-if="s.enabled" class="shm-tag on">生效中</span>
                <span v-else class="shm-tag">已停止</span>
              </div>
              <div class="shm-meta">
                分享于 {{ fmtTime(s.createTime) }}
                <template v-if="s.visitCount">
                  · 已被访问 {{ s.visitCount }} 次<template v-if="s.lastVisitAt">，最近 {{ fmtTime(s.lastVisitAt) }}</template>
                </template>
                <template v-else> · 尚未被访问</template>
              </div>
              <!-- 已停止的链接不再展示地址栏：给一个打不开的链接不如明确说"已停止" -->
              <div v-if="s.enabled" class="shm-link">
                <span class="shm-url">{{ shareUrlOf(s.token) }}</span>
              </div>
              <div v-if="s.orphaned" class="shm-note">会话已删除，链接失效</div>
            </div>
            <div class="shm-acts">
              <template v-if="s.enabled">
                <button class="app-link-btn" @click="copyShare(s)">复制链接</button>
                <a class="app-link-btn" :href="shareUrlOf(s.token)" target="_blank" rel="noopener">预览</a>
                <button class="app-link-btn" @click="regenShare(s)">换新链接</button>
                <button class="app-link-btn" @click="goSharedSession(s)">查看会话</button>
                <button class="app-link-btn danger" @click="stopShare(s)">停止分享</button>
              </template>
              <template v-else>
                <span class="shm-off-note">已停止</span>
                <button v-if="!s.orphaned" class="app-link-btn" @click="restartShare(s)">重新开启</button>
                <!-- 清除记录：已停用才给。悬空行没有信息价值（标题已退化、内容不可访问），
                     是堆积面板的主要来源，需要一个立即清掉的出口而不必等 30 天保留期 -->
                <button class="app-link-btn danger" @click="purgeRecord(s)">清除记录</button>
              </template>
            </div>
          </div>
        </div>
      </a-spin>
    </div>
</template>

<script setup>
// @ts-check
// 分享管理面板（从 ProfilePage.vue 抽出）：会话只读链接的统一回看、复制、停用、换新、清除。

import { inject } from 'vue'

const ctx = inject('pfPageCtx')
const {
  shares, shareLoading, shareBusy, focusSid, shareOnCount,
  copyShare, goSharedSession, stopShare, regenShare, restartShare, purgeRecord, fmtTime, shareUrlOf
} = ctx

</script>

<style scoped src="./ProfilePage.css"></style>
