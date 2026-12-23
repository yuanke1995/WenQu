<!-- 个人设置。长期记忆面板：框架仍负责写入（MEMORY.md + 日账），
     这里只提供「看得见、改得动、删得掉」的个人治理入口；日账只读，MEMORY.md 可编辑/清空。 -->
<template>
  <div class="app-page">
    <div class="app-page-head">
      <div class="pf-page-head">
        <h1 class="app-page-title">个人设置</h1>
        <p class="pf-page-sub">头像、偏好、记忆与密钥。</p>
      </div>
    </div>
    <div class="pf-body">
      <ProfileNav />
      <section class="pf-content">
        <ProfileProfilePane v-if="current === 'profile'" />
        <ProfileChatPane v-else-if="current === 'chat'" />
        <ProfileNotifyPane v-else-if="current === 'notify'" />
        <ProfileMemoryPane v-else-if="current === 'memory'" />
        <ProfileSecurityPane v-else-if="current === 'security'" />
        <ProfileSharesPane v-else-if="current === 'shares'" />
        <ProfileArchivesPane v-else-if="current === 'archives'" />
        <ApiKeysPanel v-else-if="current === 'apikeys'" class="app-card akp-card" />
      </section>
    </div>
  </div>
</template>

<script setup>
// @ts-check
// 个人设置页（装配层）：左侧分类导航 + 六个面板子视图 + 五个域
// （identity 账号、chat 问答偏好、notify 通知与推送、memory 我的记忆、shares 分享管理）。
// 本文件只负责取数与串联，通过 pfPageCtx 下发；展示细节都在子视图里。

import { computed, nextTick, onMounted, provide, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ensureAuth } from '../utils/auth'
import {
  BellOutlined, InboxOutlined, KeyOutlined, ReadOutlined, SafetyCertificateOutlined,
  SettingOutlined, ShareAltOutlined, UserOutlined
} from '@ant-design/icons-vue'
import ApiKeysPanel from '../components/ApiKeysPanel.vue'
import ProfileNav from './profile/ProfileNav.vue'
import ProfileProfilePane from './profile/ProfileProfilePane.vue'
import ProfileChatPane from './profile/ProfileChatPane.vue'
import ProfileNotifyPane from './profile/ProfileNotifyPane.vue'
import ProfileMemoryPane from './profile/ProfileMemoryPane.vue'
import ProfileSecurityPane from './profile/ProfileSecurityPane.vue'
import ProfileSharesPane from './profile/ProfileSharesPane.vue'
import ProfileArchivesPane from './profile/ProfileArchivesPane.vue'
import { fmtSize, fmtTime } from './profile/profileFormat'
import { useProfileIdentity } from './profile/useProfileIdentity'
import { useProfileChat } from './profile/useProfileChat'
import { useProfileNotify } from './profile/useProfileNotify'
import { useProfileMemory } from './profile/useProfileMemory'
import { useProfileShares } from './profile/useProfileShares'
import { useProfileArchives } from './profile/useProfileArchives'
import { shareUrlOf } from './shareSession'
import { pushBusy, pushSubscribedHere } from '../utils/webpush'
import { isNarrow } from '../h5/mobile'

const router = useRouter()
const route = useRoute()

const identity = useProfileIdentity({ router })
const chat = useProfileChat({})
const notify = useProfileNotify()
const memory = useProfileMemory()
const shares = useProfileShares({ router })
const archives = useProfileArchives({ router })

// 导航清单与当前面板（?panel= 深链；未知值回落个人资料）
const NAV_GROUPS = [
  { label: '账号', items: [
    { key: 'profile', label: '个人资料', icon: UserOutlined },
    { key: 'security', label: '账号安全', icon: SafetyCertificateOutlined }
  ] },
  { label: '偏好', items: [
    { key: 'chat', label: '问答偏好', icon: SettingOutlined },
    { key: 'notify', label: '通知与推送', icon: BellOutlined }
  ] },
  { label: '数据与应用', items: [
    { key: 'memory', label: '我的记忆', icon: ReadOutlined },
    { key: 'shares', label: '分享管理', icon: ShareAltOutlined },
    { key: 'archives', label: '归档管理', icon: InboxOutlined },
    { key: 'apikeys', label: 'API 密钥', icon: KeyOutlined }
  ] }
]
const navGroups = NAV_GROUPS
const PANEL_KEYS = navGroups.flatMap(g => g.items.map(n => n.key))
const current = ref(PANEL_KEYS.includes(String(route.query.panel)) ? String(route.query.panel) : 'profile')
watch(() => route.query.panel, v => { if (PANEL_KEYS.includes(v)) current.value = v })
const selectPanel = key => { current.value = key }

// 窄屏 Tab 是顶部横滑条：激活项必须滚进可视区（点相邻项浏览器自己看得见，
// 但 ?panel= 深链直达最后一个 Tab 时条停在起点，激活项藏在屏外像「点了没反应」）
const pfNavEl = ref(/** @type {any} */ (null))
watch(current, () => nextTick(() => {
  pfNavEl.value?.querySelector('.pf-nav-item.active')
    ?.scrollIntoView({ inline: 'center', block: 'nearest', behavior: 'smooth' })
}))

const panelMeta = computed(() => chat.PANELS[current.value] || chat.PANELS.chat)

// 面板切换才拉：个人设置是常驻页，进页就拉会白跑；深链直达时 watch 不触发，onMounted 补一次
watch(current, v => {
  if (v === 'chat') chat.loadChat()
  if (v === 'shares') {
    shares.focusSid.value = String(route.query.sid || '')
    shares.loadShares()
  }
  if (v === 'archives') archives.openArchives()
  if (v === 'memory') { memory.loadMemory(); memory.loadMemAgents(); chat.load() }
})
// 从别处回到这一屏（切 Tab、通知中心点「通知与推送设置」跳来）重新判一次能力：
// 用户可能刚在浏览器站点设置里把通知改回允许，不重判就会一直显示旧结论
watch(current, v => { if (v === 'notify') notify.recheckPush() })

onMounted(() => {
  chat.load()
  ensureAuth().then(me => identity.seedIdentity(me))
  // 深链直达（?panel=xxx）时 watch 不会触发，首拉在这里补齐
  if (current.value === 'shares') shares.loadShares()
  if (current.value === 'archives') archives.openArchives()
  if (current.value === 'memory') memory.loadMemory()
  if (current.value === 'chat') chat.loadChat()
  notify.initNotify()
})

const pageCtx = {
  // 导航
  navGroups, current, selectPanel, pfNavEl, panelMeta,
  // 账号
  ...identity,
  // 问答偏好
  ...chat,
  // 通知与推送
  ...notify, pushBusy, pushSubscribedHere,
  // 我的记忆
  ...memory,
  // 分享管理
  ...shares,
  // 归档管理
  ...archives,
  // 模板要用的纯函数 / 常量
  fmtSize, fmtTime, shareUrlOf, isNarrow
}
provide('pfPageCtx', pageCtx)
</script>

<style scoped src="./profile/ProfilePage.css"></style>
<!-- 头像浮层 teleport 到 body，scoped 样式不生效，走单独的非 scoped 样式块 -->
<style src="./profile/AvatarPopover.global.css"></style>
