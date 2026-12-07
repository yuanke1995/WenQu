<template>
    <div class="app-card pf-card">
      <div class="pf-panel-head pf-pref-head">
        <div>
          <h2 class="app-card-title">通知与推送</h2>
          <p class="pf-panel-sub">收哪些、怎么收；关掉的只停新通知，已有的不受影响。</p>
        </div>
        <span class="pf-autosave">{{ notifySaving ? '保存中…' : '改动即时保存' }}</span>
      </div>

      <!-- 通知方式：两行卡片。开启失败的每种原因（VAPID 未配 / 非 https / 未装到主屏幕 / 浏览器拒绝）
           都是「用户下一步该做什么」，随状态作为副文案出现，不再常驻两段说明 -->
      <div class="np-ways">
        <div class="np-way">
          <span class="np-way-ic" aria-hidden="true"><BellOutlined /></span>
          <div class="np-way-main">
            <div class="np-way-name">
              系统级通知
              <span class="np-badge" :class="{ on: pushSubscribedHere }">{{ pushBadge }}</span>
            </div>
            <div class="np-way-sub">{{ pushSubLine }}</div>
          </div>
          <div class="np-way-acts">
            <button v-if="!pushSubscribedHere" class="app-btn small" type="button"
                    :disabled="!pushCanEnable || pushBusy" @click="onEnablePush">允许通知</button>
            <template v-else>
              <button class="app-btn small" type="button" :disabled="pushBusy" @click="onTestPush">发一条测试</button>
              <button class="app-btn ghost small" type="button" :disabled="pushBusy" @click="onDisablePush">取消这台设备</button>
            </template>
          </div>
        </div>
        <div class="np-way">
          <span class="np-way-ic" aria-hidden="true"><MailOutlined /></span>
          <div class="np-way-main">
            <div class="np-way-name">
              邮件提醒
              <span class="np-badge" :class="{ on: mailEnabled && mailEmail.trim() }">{{ mailBadge }}</span>
            </div>
            <div class="np-way-sub">{{ mailSubLine }}</div>
          </div>
          <div v-if="mailEnabled" class="np-way-acts">
            <a-input v-model:value="mailEmail" size="small" :maxlength="160"
                     placeholder="你的通知邮箱，如 name@company.com" />
            <button class="app-btn ghost small" type="button" :disabled="mailSaving" @click="saveMailEmail">
              {{ mailSaving ? '保存中…' : '保存' }}
            </button>
          </div>
        </div>
      </div>

      <div class="pf-field">
        <div class="pf-field-head">
          <div class="np-field-main">
            <span class="pf-label">接收哪些通知</span>
            <p class="pf-sub-hint">静音的类型既不发站内，也不发邮件。</p>
          </div>
          <span class="np-head-acts">
            <button v-if="mutedTypes.length" type="button" class="np-chip" :class="{ on: onlyMuted }"
                    :aria-pressed="onlyMuted" @click="onlyMuted = !onlyMuted">
              <span class="np-chip-box" aria-hidden="true"></span>只看已静音
            </button>
            <span v-if="mutedTypes.length" class="pf-sub-hint">已静音 {{ mutedTypes.length }} 类</span>
            <button v-if="mutedTypes.length" class="app-link-btn" type="button" @click="receiveAll">全部开启</button>
          </span>
        </div>
        <div class="np-groups">
          <div v-for="g in notifGroups" :key="g.key" class="np-group">
            <div class="np-group-head">
              <span class="np-dot" :class="'tone-' + g.tone"></span>
              <span class="np-group-title">{{ g.label }}</span>
              <span class="np-group-count">
                {{ g.types.length }} 类<template v-if="groupMutedCount(g)"> · 已静音 {{ groupMutedCount(g) }}</template>
              </span>
              <span v-if="!groupOpen(g)" class="np-collapsed-tag">· 已收起</span>
              <div class="np-group-acts">
                <template v-if="groupOpen(g)">
                  <button class="app-link-btn" type="button" @click="setGroupMuted(g, false)">全开</button>
                  <button class="app-link-btn" type="button" @click="setGroupMuted(g, true)">全关</button>
                </template>
                <button v-if="!onlyMuted" class="app-link-btn" type="button"
                        :aria-expanded="groupOpen(g)" @click="toggleGroupCollapse(g.key)">
                  {{ groupOpen(g) ? '收起' : '展开 ▾' }}
                </button>
              </div>
            </div>
            <div v-show="groupOpen(g)" class="np-grid">
              <div v-for="t in g.types" :key="t.type" class="np-item" :class="{ muted: muted(t.type) }">
                <a-switch :checked="!muted(t.type)" size="small" @change="v => toggleMute(t.type, v)" />
                <component :is="t.icon" class="np-ic" :class="t.tone" />
                <span class="np-item-label" :title="t.hint || null">{{ t.label }}</span>
                <a-tooltip v-if="mailEnabled" :title="mailTip(t)">
                  <span class="np-mail-wrap">
                    <button type="button" class="np-mail" :class="{ on: mailOn(t.type), off: mailLocked(t) }"
                            :disabled="mailLocked(t)" :aria-pressed="mailOn(t.type)"
                            :aria-label="'邮件提醒：' + t.label"
                            @click.stop="toggleMail(t.type, !mailOn(t.type))">
                      <MailOutlined />
                    </button>
                  </span>
                </a-tooltip>
              </div>
            </div>
          </div>
          <p v-if="!notifGroups.length" class="pf-sub-hint">没有已静音的类别。</p>
        </div>
      </div>

      <p class="np-foot-note">
        通知保留期由管理员配置；网页推送需要 https 或 localhost，iPhone 需先把本站添加到主屏幕。
      </p>
    </div>
</template>

<script setup>
// @ts-check
// 通知与推送面板（从 ProfilePage.vue 抽出）：系统级推送 / 邮件两行通道卡 + 按语义分组的类型清单。
// 展示与转发；状态与动作来自页面 provide 的 pfPageCtx。

import { inject } from 'vue'
import { BellOutlined, MailOutlined } from '@ant-design/icons-vue'

const ctx = inject('pfPageCtx')
const {
  pushBadge, pushSubLine, pushSubscribedHere, pushCanEnable, pushReason, pushBusy,
  onEnablePush, onDisablePush, onTestPush,
  mailEnabled, mailEmail, mailSaving, mailBadge, mailSubLine, saveMailEmail,
  mailOn, mailLocked, mailTip, toggleMail,
  mutedTypes, muted, toggleMute, onlyMuted, notifGroups, groupMutedCount,
  groupOpen, toggleGroupCollapse, setGroupMuted, receiveAll, notifySaving
} = ctx

</script>

<style scoped src="./ProfilePage.css"></style>
