<template>
  <!-- 侧栏底部：个人设置入口 + 通知铃铛 popover + 主题 + 退出 -->
  <div class="side-foot">
    <!-- 头像+昵称即「个人设置」入口。
         身份两行：名字在上，租户/角色退为副信息——租户不再用强调色药丸抢在头像前面 -->
    <a-tooltip :title="collapsed ? '个人设置（' + (userName || '未登录') + '）' : '个人设置'" placement="top">
      <button class="foot-user" @click="emit('profile')">
        <UserAvatar :avatar="userAvatar" :name="userName" :size="28" />
        <span v-if="!collapsed" class="foot-identity">
          <span class="user-name">{{ userName || '未登录' }}</span>
          <span v-if="footMeta" class="foot-meta" :title="tenantTitle">{{ footMeta }}</span>
        </span>
      </button>
    </a-tooltip>
    <!-- 站内通知铃铛：Badge=未读数（30s 轮询），点开拉列表；popover 挂 body，样式走底部非 scoped 块 -->
    <a-popover v-model:open="notifOpen" trigger="click" placement="topRight" overlay-class-name="notif-popover" @open-change="onNotifOpen">
      <template #content>
        <div class="notif-panel">
          <div class="notif-head">
            <span class="notif-title">通知</span>
            <span v-if="unreadCount" class="notif-unread">{{ unreadCount }} 条未读</span>
            <div class="notif-head-actions">
              <button v-if="unreadCount > 0" class="notif-readall" @click="markAllRead">全部已读</button>
            </div>
          </div>
          <div class="notif-tabs" role="tablist" aria-label="通知范围">
            <button class="notif-tab" :class="{ on: notifTab === 'action' }" type="button"
                    role="tab" :aria-selected="notifTab === 'action'" @click="notifTab = 'action'">
              待处理 <span v-if="notifActionCount" class="notif-tab-b">{{ notifActionCount }}</span>
            </button>
            <button class="notif-tab" :class="{ on: notifTab === 'all' }" type="button"
                    role="tab" :aria-selected="notifTab === 'all'" @click="notifTab = 'all'">
              全部
            </button>
          </div>
          <div class="notif-list">
            <NotificationList
              :items="notifVisibleItems"
              variant="popover"
              :loading="notifLoading"
              :error="notifError"
              :empty-title="notifTab === 'action' ? '没有待处理的通知' : '还没有通知'"
              :empty-desc="notifTab === 'action' ? '需要你处理的审批、提问或计划确认会出现在这里。' : '有新动静时会出现在这里。'"
              @open="openNotif"
              @mark-unread="markNotifUnread"
              @delete="deleteNotif"
            />
          </div>
          <div class="notif-foot">
            <span>共 {{ notifItems.length }} 条</span>
            <div class="notif-foot-links">
              <button class="notif-link" type="button" @click="emit('notif-center')">查看全部通知</button>
              <a-tooltip title="通知与推送设置" placement="top">
                <button class="app-icon-btn notif-set" type="button" @click="emit('notif-settings')">
                  <setting-outlined />
                </button>
              </a-tooltip>
            </div>
          </div>
        </div>
      </template>
      <a-badge :count="unreadCount" :offset="[-4, 4]" size="small" :title="''">
        <a-tooltip title="通知" placement="top">
          <button class="app-icon-btn notif-bell"><bell-outlined /></button>
        </a-tooltip>
      </a-badge>
    </a-popover>
    <!-- 我的侧栏布局的入口已移到 logo 行（紧挨折叠按钮）：改的是这列菜单本身，
         属侧栏自身的形态操作，不该混在底部这排「通知/主题/退出」的全局动作里 -->
    <a-tooltip :title="themeState === 'dark' ? '切换到亮色主题' : '切换到暗色主题'" placement="top">
      <button class="app-icon-btn" @click="toggleTheme">
        <!-- 主题切换：亮色显月亮（点去暗色）、暗色显太阳（点去亮色） -->
        <svg v-if="themeState === 'dark'" class="theme-ico" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <circle cx="12" cy="12" r="4" />
          <path d="M12 2v2M12 20v2M4.93 4.93l1.41 1.41M17.66 17.66l1.41 1.41M2 12h2M20 12h2M4.93 19.07l1.41-1.41M17.66 6.34l1.41-1.41" />
        </svg>
        <svg v-else class="theme-ico" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <path d="M21 12.79A9 9 0 1 1 11.21 3 7 7 0 0 0 21 12.79z" />
        </svg>
      </button>
    </a-tooltip>
    <a-tooltip title="退出登录" placement="top">
      <button class="app-icon-btn" @click="emit('logout')"><logout-outlined /></button>
    </a-tooltip>
  </div>
</template>

<script setup>
// 侧栏底部（个人入口 / 通知铃铛 / 主题 / 退出）：从 AppLayout.vue 抽出。
// 状态经 provide('sideFootCtx') 交进来（通知 popover 与 H5 sheet 共用同一份实例），
// 动作 emit 回页面。
import { inject } from 'vue'
import { BellOutlined, SettingOutlined, LogoutOutlined } from '@ant-design/icons-vue'
import NotificationList from '../../components/notification/NotificationList.vue'
import UserAvatar from '../../components/UserAvatar.vue'
import { themeState, toggleTheme } from '../../utils/theme'

const ctx = inject('sideFootCtx')
const {
  collapsed, userName, userAvatar, footMeta, tenantTitle,
  notifOpen, notifTab, notifItems, notifLoading, notifError, unreadCount,
  notifActionCount, notifVisibleItems, onNotifOpen, markAllRead, markNotifUnread, deleteNotif, openNotif
} = ctx
const emit = defineEmits(['profile', 'logout', 'notif-center', 'notif-settings'])
</script>

<!-- 样式必须由本组件自己 scoped 引入：scoped CSS 只把父级 scope id 继承到子组件**根节点**，
     规则留在 AppLayout.css 时 .foot-user / .user-name / .foot-meta 这些内部节点一条都匹配不到
     （2026-12 拆分后实测：按钮退回浏览器默认外观、名字失去 nowrap 折成两行）。 -->
<style scoped src="./SidebarFoot.css"></style>
