<template>
    <div class="app-card pf-card">
      <div class="pf-panel-head">
        <h2 class="app-card-title">个人资料</h2>
      </div>

      <!-- 头像：点预览或「上传图片」都能换图；上传图片与选图标互斥，两者都为空则显示昵称首字 -->
      <div class="pf-identity">
        <button class="pf-avatar-btn" type="button" :disabled="avatarSaving"
                :aria-label="avatarIsImage ? '更换头像图片' : '上传头像图片'" @click="pickAvatar">
          <UserAvatar :avatar="avatarPreview" :name="nickForm.username" :size="84" />
          <span class="pf-avatar-mask" aria-hidden="true"><CameraOutlined /></span>
        </button>
        <div class="pf-identity-main">
          <div class="pf-identity-name">{{ nickForm.username || '未设置昵称' }}</div>
          <div class="pf-identity-state">{{ avatarStateText }}</div>
          <div class="pf-op-row">
            <button type="button" class="app-btn" :disabled="avatarSaving" @click="pickAvatar">
              {{ avatarSaving ? '处理中…' : (avatarIsImage ? '更换图片' : '上传图片') }}
            </button>
            <button type="button" class="app-btn ghost" :disabled="!avatarPreview || avatarSaving" @click="clearAvatar">
              {{ avatarIsImage ? '清除图片' : '恢复昵称首字' }}
            </button>
          </div>
          <p class="pf-sub-hint">PNG / JPEG / GIF / WebP，≤2MB</p>
        </div>
        <input ref="avatarFileEl" type="file" accept="image/png,image/jpeg,image/gif,image/webp" hidden
               :disabled="avatarSaving" @change="onAvatarFile" />
      </div>

      <div class="pf-section">
        <div class="pf-section-head">
          <div>
            <span class="pf-label">或选择一个图标</span>
            <p class="pf-sub-hint">{{ emojiHint }}</p>
          </div>
        </div>
        <div class="pf-emoji-pick" role="group" aria-label="选择头像图标">
          <button v-for="e in AVATAR_EMOJIS" :key="e" class="pf-emoji-opt" type="button"
                  :class="{ on: avatarPreview === e }" :disabled="avatarSaving"
                  :aria-pressed="avatarPreview === e" :aria-label="'使用图标 ' + e"
                  @click="pickEmoji(e)">{{ e }}</button>
        </div>
      </div>

      <div class="pf-section">
        <div class="pf-section-head">
          <div>
            <label class="pf-label" for="pf-nickname">昵称</label>
            <p class="pf-sub-hint">仅展示用，最多 100 字</p>
          </div>
          <span class="pf-meta-right">
            <span v-if="nickDirty" class="pf-dirty">未保存</span>
            <span class="pf-count">{{ nickForm.username.length }}/100</span>
          </span>
        </div>
        <div class="pf-row">
          <a-input id="pf-nickname" v-model:value="nickForm.username" :maxlength="100" allow-clear class="pf-nick-input"
                   placeholder="显示昵称，如 张三" @press-enter="saveNickname" />
          <button class="app-btn" :disabled="nickSaving || !nickDirty" @click="saveNickname">
            {{ nickSaving ? '保存中…' : '保存' }}
          </button>
        </div>
      </div>

      <div class="pf-section pf-account-row">
        <span class="pf-label">登录账号</span>
        <span class="pf-account-value">{{ authAccount || '—' }}</span>
        <span class="pf-sub-hint">昵称可改，登录账号不可修改</span>
      </div>
    </div>
</template>

<script setup>
// @ts-check
// 个人资料面板（从 ProfilePage.vue 抽出）：昵称、头像（上传/emoji/清除）、登录账号只读。
// 展示与转发；状态与动作来自页面 provide 的 pfPageCtx。

import { inject } from 'vue'
import { CameraOutlined } from '@ant-design/icons-vue'
import UserAvatar from '../../components/UserAvatar.vue'

const ctx = inject('pfPageCtx')
const {
  nickForm, nickSaving, nickDirty, saveNickname, authAccount,
  avatarPreview, avatarSaving, avatarFileEl, avatarIsImage, avatarStateText, emojiHint,
  AVATAR_EMOJIS, pickAvatar, pickEmoji, onAvatarFile, clearAvatar
} = ctx

</script>

<style scoped src="./ProfilePage.css"></style>
