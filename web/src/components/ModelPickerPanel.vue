<template>
  <!-- 对话页模型选择面板：左列=所选供应商下的模型，右列=供应商列表（含「管理模型」入口），
       底部由消费方（聊天页）挂运行设置尾栏。非 runSettings 消费方仍用 antd 默认下拉。 -->
  <div class="mp-wrap">
    <div class="mp-body">
      <div class="mp-models">
        <template v-if="orphanHere || models.length || loading">
          <button v-if="orphanHere" type="button" class="mp-model" :class="{ on: orphanRef === activeRef }" disabled>
            <ProviderIcon :icon="orphanIcon" :name="orphanLabel" :size="16" />
            <span class="mp-name">{{ orphanLabel }}</span>
            <span class="mp-flag mp-flag-dead">{{ issue || '已不可用' }}</span>
          </button>
          <button v-for="m in models" :key="m.ref" type="button" class="mp-model"
                  :class="{ on: m.ref === activeRef, blocked: isBlocked(m) }"
                  :disabled="isBlocked(m)" @mousedown.stop @click.stop="emit('pick', m)">
            <ProviderIcon :icon="selectedGroup && selectedGroup.icon" :name="selectedGroup && selectedGroup.name" :size="16" />
            <span class="mp-name">{{ m.displayName }}</span>
            <span v-if="isBlocked(m)" class="mp-flag" :title="blockedTip(m)">额度不足</span>
            <CheckOutlined v-if="m.ref === activeRef" class="mp-check" />
          </button>
        </template>
        <div v-else class="mp-empty">
          {{ loading ? '加载中…' : '暂无可用模型' }}
          <div v-if="adminTipVisible && !loading" class="mp-empty-tip">请先到「模型供应商」新建供应商并登记模型</div>
        </div>
      </div>
      <aside class="mp-providers">
        <div class="mp-prov-list">
          <button v-for="g in groups" :key="g.providerId" type="button" class="mp-prov"
                  :class="{ on: g.providerId === selectedProviderId }"
                  :title="g.name" @mousedown.stop @click.stop="pickProvider(g)">
            <ProviderIcon :icon="g.icon" :name="g.name" :size="16" />
            <span class="mp-prov-name">{{ g.name }}</span>
            <CheckOutlined v-if="g.providerId === activeProviderId" class="mp-prov-check" />
          </button>
          <div v-if="!groups.length" class="mp-prov-empty">暂无供应商</div>
        </div>
        <div class="mp-prov-foot">
          <button type="button" class="mp-manage" @mousedown.stop @click.stop="emit('manage')">管理模型</button>
        </div>
      </aside>
    </div>
    <div v-if="$slots.default" class="mp-bottom">
      <slot />
    </div>
  </div>
</template>

<script setup>
import { ref, computed, watch } from 'vue'
import { CheckOutlined } from '@ant-design/icons-vue'
import ProviderIcon from './ProviderIcon.vue'

const props = defineProps({
  /** 可用模型分组（已按 type 过滤）：[{providerId,name,icon,quotaBlocked,quotaMessage,models:[{ref,displayName,type,...}]}] */
  groups: { type: Array, default: () => [] },
  /** 当前生效引用（显式值或留空跟随时的生效模型） */
  activeRef: { type: String, default: '' },
  /** 面板是否打开：打开时把选中的供应商标回当前生效模型所属供应商 */
  open: { type: Boolean, default: false },
  loading: { type: Boolean, default: false },
  orphanRef: { type: String, default: '' },
  orphanLabel: { type: String, default: '' },
  issue: { type: String, default: '' },
  adminTipVisible: { type: Boolean, default: false },
})
const emit = defineEmits(['pick', 'manage'])

function providerIdOf (r) {
  if (!r) return ''
  for (const g of props.groups) {
    if ((g.models || []).some(m => m.ref === r)) return g.providerId
  }
  return ''
}

const activeProviderId = computed(() => providerIdOf(props.activeRef))
const orphanProviderId = computed(() => {
  const v = props.orphanRef
  if (!v) return ''
  const i = v.indexOf('/')
  return i === -1 ? v : v.slice(0, i)
})
const selectedProviderId = ref('')

function initialProvider () {
  return activeProviderId.value || orphanProviderId.value
    || (props.groups[0] && props.groups[0].providerId) || ''
}
function ensureProvider () {
  const cur = selectedProviderId.value
  if (cur && (props.groups.some(g => g.providerId === cur) || cur === orphanProviderId.value)) return
  selectedProviderId.value = initialProvider()
}
function pickProvider (g) {
  selectedProviderId.value = g.providerId
}

watch(() => props.open, v => { if (v) selectedProviderId.value = initialProvider() })
watch(() => props.activeRef, () => { if (props.open) selectedProviderId.value = activeProviderId.value || selectedProviderId.value })
watch(() => props.groups, ensureProvider, { immediate: true })

const selectedGroup = computed(() =>
  props.groups.find(g => g.providerId === selectedProviderId.value) || null)
const models = computed(() => (selectedGroup.value && selectedGroup.value.models) || [])
const orphanHere = computed(() =>
  !!props.orphanRef && selectedProviderId.value === orphanProviderId.value)
const orphanIcon = computed(() => (selectedGroup.value && selectedGroup.value.icon) || '')

function isBlocked (m) {
  return !!(m.quotaBlocked || (selectedGroup.value && selectedGroup.value.quotaBlocked))
}
function blockedTip (m) {
  const g = selectedGroup.value
  const why = (g && g.quotaMessage) ? `（${g.quotaMessage}）` : ''
  return `${(g && g.name) || '该供应商'}额度不足或套餐已到期${why}。充值或换用其他供应商后即可重新选择；`
    + '若已充值，点该供应商的「测试连接」验证一下就会恢复可选。'
}
</script>

<style scoped>
.mp-body { display: flex; align-items: stretch; }
.mp-models {
  width: 292px; min-width: 0; max-height: 280px; overflow-y: auto;
  padding: 2px;
}
.mp-model {
  display: flex; align-items: center; gap: 8px; width: 100%; min-height: 34px;
  padding: 6px 10px; border: 0; border-radius: 8px; background: transparent;
  color: var(--app-text); font: inherit; font-size: 13px; text-align: left; cursor: pointer;
}
.mp-model:hover { background: var(--app-bg-layer-3); }
.mp-model.on { background: var(--app-accent-weak); color: var(--app-accent); font-weight: 500; }
.mp-model:disabled { opacity: .55; cursor: default; }
.mp-name { min-width: 0; flex: 1 1 auto; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.mp-flag {
  flex: none; padding: 0 6px; border-radius: 999px; font-size: 10px; line-height: 17px;
  color: var(--app-warn-text); white-space: nowrap;
}
.mp-flag-dead { color: var(--app-danger-text); background: var(--app-danger-weak); }
.mp-check { flex: none; font-size: 12px; color: var(--app-accent); }
.mp-empty { padding: 14px 8px; text-align: center; color: var(--app-text3); font-size: 12px; }
.mp-empty-tip { margin-top: 2px; font-size: 11px; }
.mp-providers {
  display: flex; flex-direction: column; width: 156px; flex: none;
  border-left: 1px solid var(--app-border);
}
.mp-prov-list { flex: 1; max-height: 280px; overflow-y: auto; padding: 2px 2px 2px 6px; }
.mp-prov {
  display: flex; align-items: center; gap: 7px; width: 100%; min-height: 32px;
  padding: 5px 8px; border: 0; border-radius: 8px; background: transparent;
  color: var(--app-text2); font: inherit; font-size: 12px; text-align: left; cursor: pointer;
}
.mp-prov:hover { background: var(--app-bg-layer-3); color: var(--app-text); }
.mp-prov.on { background: var(--app-bg-layer-3); color: var(--app-text); font-weight: 500; }
.mp-prov-name { min-width: 0; flex: 1; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.mp-prov-check { flex: none; font-size: 11px; color: var(--app-accent); }
.mp-prov-empty { padding: 12px 6px; font-size: 11px; color: var(--app-text3); }
.mp-prov-foot { padding: 6px 4px 2px 6px; border-top: 1px solid var(--app-border); }
.mp-manage {
  width: 100%; padding: 6px 8px; border: 0; border-radius: 8px; background: transparent;
  color: var(--app-text2); font: inherit; font-size: 12px; text-align: left; cursor: pointer;
}
.mp-manage:hover { background: var(--app-bg-layer-3); color: var(--app-text); }
.mp-bottom { border-top: 1px solid var(--app-border); }
</style>