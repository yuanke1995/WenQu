<template>
  <!-- 被引用清单：三处共用同一个入口——额度不足、停用之后、删除被拒。
       逐条给出引用类型、名称、后果与跳转，逐处可改而不是只给一句「仍被引用」；
       否则用户只能全局搜模型名碰运气 -->
  <a-modal :open="showRefs" :title="refsTitle" :width="660" :footer="null" @cancel="emit('update:showRefs', false)">
    <a-spin :spinning="refsLoading">
      <template v-if="refsData">
        <div v-if="refsData.error" class="pv-refs-error">{{ refsData.error }}</div>
        <template v-else>
          <!-- 批量替换条：逐处「去修改」之外给一条一次换干净的路——多数场景只是「这家坏了/贵了，
               整体搬到同源的另一家」。只对可管理供应商给这个入口（后端 replace 同样要求写权限） -->
          <div v-if="replaceableCount > 0 && refsProvider?.manageable && replaceOptions.length"
               class="pv-replace-bar">
            <span class="pv-replace-lead">一次替换这 <b>{{ replaceableCount }}</b> 处 →</span>
            <a-select :value="replaceTarget" :options="replaceOptions" size="small"
                      class="pv-replace-select" placeholder="目标供应商" :popup-match-select-width="false"
                      @update:value="v => emit('update:replaceTarget', v)" />
            <button class="app-btn ghost small" :disabled="replacing || !replaceTarget" @click="emit('replace-all')">
              {{ replacing ? '替换中…' : '批量替换' }}
            </button>
          </div>
          <div class="pv-refs-head">
            <template v-if="refsOff">
              开关只是让模型<b>不再可选</b>，不会把已经钉住它的地方解开——下面
              <b>{{ refsData.total || 0 }}</b> 处还在用它，逐处换成别的模型才会真正恢复。
            </template>
            <template v-else>
              共 <b>{{ refsData.total || 0 }}</b> 处引用
              <template v-if="refsData.total">
                ，其中 <b>{{ refsData.editableCount || 0 }}</b> 处可在下列位置直接修改
              </template>
            </template>
          </div>
        </template>
        <div v-if="!refsData.error && (!refsData.items || !refsData.items.length)" class="pv-refs-empty">
          当前没有任何地方引用它的模型，可直接在这里处理。
        </div>
        <div v-else class="pv-refs-list">
          <div v-for="(r, i) in refsData.items" :key="r.kind + '-' + i" class="pv-ref-item">
            <div class="pv-ref-main">
              <a-tag :color="refKindColor(r.kind)" class="pv-ref-kind">{{ r.label }}</a-tag>
              <span class="pv-ref-name" :title="r.name">{{ r.name }}</span>
            </div>
            <div class="pv-ref-hint" :title="r.hint">{{ r.hint }}</div>
            <a-button v-if="refJumpOf(r, me)" size="small" class="pv-ref-go" @click="emit('jump', r)">
              去修改
            </a-button>
            <!-- 历史会话这一类没有管理页可跳，但能一次清干净：给按钮而不是只留一句「进每条会话里切」 -->
            <a-button v-else-if="r.kind === 'session' && refsData.sessionOverrideCount"
                      size="small" class="pv-ref-go" :loading="clearing" @click="emit('clear-sessions')">
              清除这 {{ refsData.sessionOverrideCount }} 条会话的选择
            </a-button>
            <span v-else class="pv-ref-note">{{ refNoteOf(r) }}</span>
          </div>
        </div>
        <!-- 反悔的出口：引用改不动、或只是想先让功能恢复，重新启用比逐处改快得多。
             不给这一条，用户只能关掉弹窗回列表找那颗开关 -->
        <div v-if="refsOff && !refsLoading" class="pv-refs-foot">
          <button class="app-link-btn" :disabled="reEnabling" @click="emit('re-enable')">
            重新启用「{{ refsProvider?.name }}」
          </button>
        </div>
      </template>
    </a-spin>
  </a-modal>
</template>

<script setup>
// 被引用清单弹窗：从 ProvidersPage.vue 抽出。
// 批量替换的目标选择用 v-model（父页持有 replaceTarget），其余动作 emit。
import { refJumpOf, refNoteOf, refKindColor } from './useProviderRefs'

defineProps({
  showRefs: { type: Boolean, default: false },
  refsTitle: { type: String, default: '' },
  refsLoading: { type: Boolean, default: false },
  refsData: { type: Object, default: null },
  refsOff: { type: Boolean, default: false },
  refsProvider: { type: Object, default: null },
  me: { type: String, default: '' },
  replaceTarget: { type: String, default: '' },
  replaceOptions: { type: Array, default: () => [] },
  replaceableCount: { type: Number, default: 0 },
  replacing: { type: Boolean, default: false },
  clearing: { type: Boolean, default: false },
  reEnabling: { type: Boolean, default: false }
})
const emit = defineEmits(['update:showRefs', 'update:replaceTarget', 'replace-all', 'jump', 'clear-sessions', 're-enable'])
</script>

<style scoped src="./ProvidersPage.css"></style>
