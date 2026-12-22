<template>
    <div class="app-card pf-card">
      <div class="pf-panel-head">
        <h2 class="app-card-title">个人资料</h2>
      </div>

      <!-- 头像：点头像弹出浮层，上传图片 / 恢复昵称首字 / 30 个图标都在浮层里；
           上传图片与选图标互斥，两者都为空则显示昵称首字 -->
      <div class="pf-identity">
        <a-popover v-model:open="avatarPopOpen" trigger="click" placement="bottomLeft"
                   overlay-class-name="avatar-popover">
          <template #content>
            <div class="av-pop">
              <div class="av-pop-head">
                <span class="av-pop-title">更换头像</span>
                <button type="button" class="av-pop-close" aria-label="关闭" @click="avatarPopOpen = false">×</button>
              </div>
              <div class="av-pop-ops">
                <button type="button" class="av-pop-op" :disabled="avatarSaving" @click="pickAvatar">
                  <CameraOutlined /> {{ avatarSaving ? '处理中…' : (avatarIsImage ? '更换图片' : '上传图片') }}
                </button>
                <button type="button" class="av-pop-op" :disabled="!avatarPreview || avatarSaving" @click="clearAvatar">
                  <span class="av-pop-letter">{{ nickForm.username.charAt(0).toUpperCase() || '游' }}</span>
                  {{ avatarIsImage ? '清除图片' : '恢复昵称首字' }}
                </button>
              </div>
              <p class="av-pop-hint">PNG / JPEG / GIF / WebP，≤2MB</p>
              <div class="av-pop-sep"></div>
              <p class="av-pop-hint">{{ emojiHint }}</p>
              <div class="av-pop-grid" role="group" aria-label="选择头像图标">
                <button v-for="e in AVATAR_EMOJIS" :key="e" class="av-pop-emoji" type="button"
                        :class="{ on: avatarPreview === e }" :disabled="avatarSaving"
                        :aria-pressed="avatarPreview === e" :aria-label="'使用图标 ' + e"
                        @click="pickEmoji(e)">{{ e }}</button>
              </div>
            </div>
          </template>
          <button class="pf-avatar-btn" type="button" :disabled="avatarSaving" aria-label="更换头像">
            <UserAvatar :avatar="avatarPreview" :name="nickForm.username" :size="84" />
            <span class="pf-avatar-mask" aria-hidden="true"><CameraOutlined /></span>
          </button>
        </a-popover>
        <div class="pf-identity-main">
          <!-- 昵称就地编辑：点头像右边直接改，不再单独占一块 -->
          <div class="pf-nick-line">
            <a-input id="pf-nickname" v-model:value="nickForm.username" :maxlength="100" allow-clear
                     class="pf-nick-inline" placeholder="显示昵称，如 张三" @press-enter="saveNickname" />
            <button class="app-btn" :disabled="nickSaving || !nickDirty" @click="saveNickname">
              {{ nickSaving ? '保存中…' : '保存' }}
            </button>
          </div>
          <div class="pf-identity-state">{{ avatarStateText }}</div>
          <div class="pf-identity-account">登录账号 {{ authAccount || '—' }} · 不可修改</div>
        </div>
        <input ref="avatarFileEl" type="file" accept="image/png,image/jpeg,image/gif,image/webp" hidden
               :disabled="avatarSaving" @change="onAvatarFile" />
      </div>
    </div>
</template>

<script setup>
// @ts-check
// 个人资料面板（从 ProfilePage.vue 抽出）：头像（点头像弹浮层换图/选图标）+ 昵称就地编辑，登录账号作副信息。
// 展示与转发；状态与动作来自页面 provide 的 pfPageCtx。

import { inject } from 'vue'
import { CameraOutlined } from '@ant-design/icons-vue'
import UserAvatar from '../../components/UserAvatar.vue'

const ctx = inject('pfPageCtx')
const {
  nickForm, nickSaving, nickDirty, saveNickname, authAccount,
  avatarPreview, avatarSaving, avatarFileEl, avatarPopOpen, avatarIsImage, avatarStateText, emojiHint,
  AVATAR_EMOJIS, pickAvatar, pickEmoji, onAvatarFile, clearAvatar
} = ctx

</script>

<style scoped src="./ProfilePage.css"></style>
