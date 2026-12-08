<template>
    <div class="app-card pf-card">
      <div class="pf-panel-head pf-pref-head">
        <div>
          <h2 class="app-card-title">{{ panelMeta.title }}</h2>
          <p class="pf-panel-sub">{{ panelMeta.hint }}</p>
        </div>
        <span class="pf-autosave">改动即时保存</span>
      </div>

      <!-- 默认聊天模型：决定「用哪个模型」，与下面决定「怎么检索」的个人配置分开 -->
      <div class="pf-grp">
        <div class="pf-grp-head">
          <h3 class="pf-grp-title">默认聊天模型</h3>
        </div>
        <div class="pf-grp-body">
          <div class="pf-row">
            <!-- 用组件声明的 v-model（而非 v-model:value——那是透传到根 a-select 的偶然生效路径） -->
            <ModelSelect v-model="pref[panelMeta.field]" type="chat"
                         :issue="defaultModelIssue"
                         inherit-label="不设默认" :width="isNarrow ? '100%' : 360"
                         :disabled="loading || prefSaving" @change="saveDefaultModel" />
            <span v-if="prefSaving" class="pf-sub-hint pf-saving-tip">生效中…</span>
          </div>
          <p class="pf-grp-hint">{{ panelMeta.tail }}</p>
        </div>
      </div>

      <!-- 个人可覆盖配置：按用途分块。联网搜索先让用户选「哪家」——
           DeepSeek 等预设把地址/模板/取数路径一并填好，普通用户只面对 Key 与条数；
           传输细节收进「高级配置」，自定义入口保留完整能力。值为空=用默认，改了就存。 -->
      <div v-for="g in personalGroups" :key="g.key" class="pf-grp">
        <div class="pf-grp-head">
          <div class="pf-grp-head-main">
            <h3 class="pf-grp-title">
              {{ g.title }}
              <span v-if="g.key === 'wsAdv' && wsPreset === 'deepseek'" class="pf-set-badge">已按 DeepSeek 填好</span>
              <span v-else-if="g.key === 'wsAdv' && wsPreset === 'custom' && wsAdvCustomized" class="pf-set-badge">已自定义</span>
            </h3>
            <p v-if="g.hint" class="pf-grp-hint">{{ g.hint }}</p>
          </div>
          <button v-if="g.collapsible" class="app-link-btn" type="button"
                  :aria-expanded="wsAdvOpen" @click="wsAdvOpen = !wsAdvOpen">
            {{ wsAdvOpen ? '收起' : '展开' }}
          </button>
        </div>
        <p v-if="g.collapsible && !wsAdvOpen" class="pf-ws-adv-summary">{{ wsAdvSummary }}</p>
        <div v-show="!g.collapsible || wsAdvOpen" class="pf-grp-body" :class="{ 'pf-fld-grid': g.collapsible }">
          <div v-if="g.key === 'ws'" class="pf-ws-presets">
            <button v-for="p in WS_PRESETS" :key="p.id" class="pf-ws-preset"
                    :class="{ on: wsPreset === p.id }" type="button"
                    :aria-pressed="wsPreset === p.id" @click="selectWsPreset(p.id)">
              <span v-if="wsPreset === p.id" class="pf-ws-check">✓</span>
              <span class="pf-ws-ico" :class="'ws-ico-' + p.id">{{ p.icon }}</span>
              <span class="pf-ws-name">{{ p.name }}</span>
              <span class="pf-ws-desc">{{ p.desc }}<br>{{ p.extra }}</span>
            </button>
          </div>
          <div v-if="g.key === 'ws'" class="pf-ws-status">
            <span class="pf-ws-dot"></span>
            <span>当前：<b>{{ wsStatusLabel }}</b></span>
            <span class="pf-ws-sep">·</span>
            <span>{{ wsKeyState }}</span>
            <span class="pf-ws-sep">·</span>
            <span>{{ wsCountLabel }}</span>
          </div>
          <div v-for="f in g.fields" :key="f.path" class="pf-fld"
               :class="{ 'pf-fld-wide': f.type === 'textarea' || (g.key === 'wsAdv' && f.key === 'baseUrl') }">
            <div class="pf-fld-head">
              <span class="pf-label">{{ f.label }}</span>
              <a-tooltip v-if="personal.tips[f.tips]" :title="personal.tips[f.tips]"
                         placement="top" :overlay-inner-style="{ whiteSpace: 'pre-line' }">
                <question-circle-outlined class="pf-tip-icon" />
              </a-tooltip>
              <span v-if="f.type === 'password' && personal.values[f.path] === '********'"
                    class="pf-set-badge">已设置</span>
            </div>
            <!-- switch：个人设置自己渲染（这里没走 SchemaField），必须给真开关而不是文本框，
                 否则用户能在布尔项里随便写字。个人配置落库是字符串 "true"/"false"，用计算属性双向转。 -->
            <a-switch v-if="f.type === 'switch'" v-model:checked="personalSwitch[f.path]"
                      class="pf-ctl" @change="commitPersonalSwitch(f, $event)" />
            <a-input-number v-else-if="f.type === 'number'" v-model:value="personalDrafts[f.path]"
                            :min="f.min" :max="f.max" :step="f.step || 1"
                            :placeholder="personalPlaceholder(f)" class="pf-ctl pf-ctl-sm"
                            @blur="commitPersonal(f)" @press-enter="commitPersonal(f)" />
            <a-select v-else-if="f.type === 'select'" v-model:value="personalDrafts[f.path]"
                      :options="f.options" class="pf-ctl" allow-clear
                      :style="{ width: g.collapsible ? '100%' : '240px' }"
                      :placeholder="personalPlaceholder(f)" @change="commitPersonal(f)" />
            <!-- password：服务端永不回填真值（values 里是 ******** 掩码），输入框恒空，输入新值才覆盖。
                 不用 type=password：浏览器会把本页当登录页，在 Key 框上弹「保存的密码」并自动填。
                 掩码改由 CSS（-webkit-text-security）实现；不支持该属性的浏览器退回 password 类型 -->
            <a-input v-else-if="f.type === 'password'" v-model:value="personalDrafts[f.path]"
                     :placeholder="personalPlaceholder(f)" class="pf-ctl pf-secret"
                     :class="{ 'is-masked': !secretVisible[f.path] }" :type="secretInputType(f.path)"
                     :style="{ width: g.collapsible ? '100%' : '280px' }"
                     autocomplete="off" @blur="commitPersonal(f)" @press-enter="commitPersonal(f)">
              <template #suffix>
                <span class="pf-secret-eye" @mousedown.prevent @click="toggleSecretVisible(f.path)">
                  <EyeOutlined v-if="secretVisible[f.path]" />
                  <EyeInvisibleOutlined v-else />
                </span>
              </template>
            </a-input>
            <a-textarea v-else-if="f.type === 'textarea'" v-model:value="personalDrafts[f.path]"
                        :rows="3" class="pf-ctl pf-ctl-block" :placeholder="personalPlaceholder(f)"
                        @blur="commitPersonal(f)" />
            <a-input v-else v-model:value="personalDrafts[f.path]" class="pf-ctl" allow-clear
                     :style="{ width: g.collapsible ? '100%' : (f.width ? f.width + 'px' : '280px') }"
                     :placeholder="personalPlaceholder(f)" @blur="commitPersonal(f)" @press-enter="commitPersonal(f)" />
            <p v-if="fieldNote(f) && !(wsPreset === 'deepseek' && g.key === 'wsAdv')" class="pf-fld-note">
              {{ f.key === 'apiKey' && wsKeyHint ? wsKeyHint : fieldNote(f) }}
            </p>
          </div>
        </div>
      </div>
      <!-- 探测按钮放在整块配置之后：高级配置展开时也仍在最后，符合「填完再测」。
           平台内置且用平台端点时无可测配置，只有自填了自建地址才给按钮 -->
      <div v-if="wsCanProbe" class="pf-grp-foot">
        <button class="app-btn ghost small" type="button" :disabled="wsProbing" @click="probeWebSearch">
          {{ wsProbing ? '测试中…' : '测试连接' }}
        </button>
        <span class="pf-grp-hint">按上方已保存的配置真搜一次（只取 1 条）</span>
        <span v-if="wsProbeHint" class="pf-probe-hint" :class="{ ok: wsProbeOk }">{{ wsProbeHint }}</span>
      </div>
    </div>
</template>

<script setup>
// @ts-check
// 问答偏好面板（从 ProfilePage.vue 抽出）：个人默认聊天模型 + 个人可覆盖配置分组 + 联网搜索。
// 展示与转发；状态与动作来自页面 provide 的 pfPageCtx。

import { inject } from 'vue'
import { EyeInvisibleOutlined, EyeOutlined, QuestionCircleOutlined } from '@ant-design/icons-vue'
import ModelSelect from '../../components/ModelSelect.vue'
import { isNarrow } from '../../h5/mobile'

const ctx = inject('pfPageCtx')
const {
  loading, pref, prefSaving, defaultModelIssue, saveDefaultModel,
  panelMeta, personal, personalDrafts, personalGroups, personalSwitch, secretVisible,
  hasGlobalLayer, hasPersonalValue, personalPlaceholder, secretInputType, toggleSecretVisible,
  commitPersonal, commitPersonalSwitch, fieldNote,
  WS_PRESETS, wsPreset, wsStatusLabel, wsKeyState, wsCountLabel, wsCanProbe,
  wsAdvOpen, wsAdvSummary, wsAdvHint, wsAdvCustomized, wsKeyHint, selectWsPreset, wsProbing, wsProbeOk, wsProbeHint,
  probeWebSearch
} = ctx

</script>

<style scoped src="./ProfilePage.css"></style>
