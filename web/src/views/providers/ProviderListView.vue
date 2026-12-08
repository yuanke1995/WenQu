<template>
  <div>
    <!-- 首屏骨架：先见结构再见数据（整页转圈在慢网络下读起来像「卡死」）；后续刷新仍走 spin -->
    <div v-if="firstLoad" class="pv-grid">
      <div v-for="i in 6" :key="i" class="app-card pv-card pv-skeleton">
        <a-skeleton active :paragraph="{ rows: 3 }" :title="{ width: '55%' }" />
      </div>
    </div>
    <a-spin v-else :spinning="loading">
      <!-- 卡片视图 -->
      <div v-if="filteredList.length && view === 'card'" class="pv-grid">
        <div v-for="p in filteredList" :key="p.id" class="app-card pv-card">
          <div class="pv-head">
            <a-checkbox v-if="batchMode && p.manageable" class="pv-check" :checked="selected.includes(p.id)"
                        @change="toggleSelect(p.id)" />
            <ProviderIcon :icon="p.icon" :name="p.name" :size="34" />
            <div class="pv-title">
              <div class="pv-name">
                {{ p.name }}
                <!-- 归属提示：只在看到别人的供应商时出现（管理员视角）；自己的不显示避免噪音 -->
                <a-tag v-if="p.ownerUid && p.ownerUid !== me" color="default" class="pv-owner-tag">
                  归属 {{ p.ownerUid }}
                </a-tag>
                <a-tag v-if="!p.enabled" color="default" class="pv-disabled-tag">已停用</a-tag>
                <!-- 额度不足标记：这是「模型用不了」最常见的真实原因，列表上直接标出来，
                     用户不必先发起一次注定失败的问答去撞出错误 -->
                <a-tag v-if="p.quotaBlocked" color="error" class="pv-quota-tag">额度不足</a-tag>
              </div>
              <div class="pv-url" :title="p.baseUrl">{{ p.baseUrl }}</div>
            </div>
            <!-- 健康状态点：颜色 + 文字双编码（暗色下同样可辨、读屏有字），悬浮 title 给原因与延迟 -->
            <span class="pv-health" :class="'pv-h-' + health(p).cls" :title="health(p).tip">
              <i class="pv-dot"></i>{{ health(p).label }}
            </span>
            <a-switch v-if="p.manageable" :checked="p.enabled" size="small"
                      @change="v => emit('toggle', p, v)" />
          </div>
          <!-- 额度不足时的处置条：说清「哪里用不到」+ 直接给查看引用入口。
               没有它的话用户只知道「这个供应商坏了」，不知道自己的哪些库/配置在依赖它。
               「重新核验」给充值/换 Key 之后的即时出口，不必等每日兜底任务 -->
          <div v-if="p.quotaBlocked" class="pv-quota-bar">
            <span class="pv-quota-msg" :title="p.quotaMessage || ''">
              {{ p.quotaMessage || '账户余额不足或套餐已到期' }}
            </span>
            <!-- 核验要写权限：别人归属的供应商只给查看引用，不给点了必 403 的按钮 -->
            <button v-if="p.manageable" class="app-link-btn" :disabled="!!verifyingIds[p.id]" @click="emit('verify', p)">
              {{ verifyingIds[p.id] ? '核验中…' : '重新核验' }}
            </button>
            <button class="app-link-btn" @click="emit('open-refs', p)">查看引用</button>
          </div>
          <!-- 停用不等于「处理完了」：开关只让模型不再可选，钉着它的地方一处都没解开。
               弹窗关掉就再没有入口回到那份清单，所以这条提醒常驻在卡片上，直到引用改干净或重新启用 -->
          <div v-if="!p.enabled && p.refCount" class="pv-refs-bar">
            <span class="pv-refs-msg">停用后仍有 <b>{{ p.refCount }}</b> 处在用它的模型</span>
            <button class="app-link-btn" @click="emit('open-refs', p)">查看引用</button>
          </div>
          <!-- 模型速览 chips：登记了什么、什么价，不开「管理模型」也看得见；超过 3 个折叠进矩阵 -->
          <div class="pv-models">
            <a-tag v-for="b in (p.modelBriefs || []).slice(0, 3)" :key="b.modelId"
                   class="pv-type-tag pv-model-chip" :title="chipTitle(b)">
              {{ b.displayName || b.modelId }}<i class="pv-chip-type">{{ TYPE_META[b.modelType]?.label || '其他' }}</i>
            </a-tag>
            <button v-if="(p.modelBriefs || []).length > 3" class="app-link-btn pv-chip-more"
                    title="在模型矩阵中查看全部" @click="emit('open-matrix')">+{{ (p.modelBriefs || []).length - 3 }}</button>
            <span v-if="!p.modelCount" class="pv-none">未登记模型</span>
          </div>
          <div class="pv-remark" v-if="p.remark">{{ p.remark }}</div>
          <!-- meta 行：核验新鲜度 + 近 7 天用量/费用，回答「这家现在能不能用、花得多不多」 -->
          <div class="pv-meta">
            <span>上次核验 {{ p.lastVerifiedAt ? relTime(p.lastVerifiedAt) : '从未' }}<template v-if="p.lastVerifiedAt && p.lastVerifyMs != null"> · {{ p.lastVerifyMs }}ms</template></span>
            <span class="pv-meta-sep">｜</span>
            <span>近 7 天 {{ (p.usage7d && p.usage7d.calls) || 0 }} 次</span>
            <span class="pv-meta-sep">｜</span>
            <span>费用 {{ costText(p) }}</span>
          </div>
          <div class="pv-actions">
            <template v-if="p.manageable">
              <button class="app-link-btn" @click="emit('open-models', p)">
                <database-outlined /> 管理模型（{{ p.modelCount }}）
              </button>
              <!-- 编辑/核验/删除收进「⋯」：主操作只留「管理模型」，低频项不再和它抢视线；
                   删除仍先确认再走 onDelete，确认语义与原行内 popconfirm 一致 -->
              <a-dropdown :trigger="['click']" placement="bottomRight">
                <button class="app-link-btn pv-more-btn" aria-label="更多操作"><more-outlined /></button>
                <template #overlay>
                  <a-menu>
                    <a-menu-item key="edit" @click="emit('edit', p)">编辑</a-menu-item>
                    <a-menu-item key="verify" :disabled="!!verifyingIds[p.id]" @click="emit('verify', p)">
                      {{ verifyingIds[p.id] ? '核验中…' : '重新核验' }}
                    </a-menu-item>
                    <a-menu-divider />
                    <a-menu-item key="del" danger @click="emit('confirm-delete', p)">删除</a-menu-item>
                  </a-menu>
                </template>
              </a-dropdown>
            </template>
          </div>
        </div>
      </div>
      <!-- 表格视图：与卡片同一数据源（filteredList），横向扫读多家状态/用量比卡片墙快 -->
      <a-table v-else-if="filteredList.length" :columns="tableCols" :data-source="filteredList"
               row-key="id" size="small" :pagination="false" :scroll="{ x: 900 }">
        <template #bodyCell="{ column, record: p }">
          <template v-if="column.key === 'prov'">
            <div class="pv-tp-prov">
              <ProviderIcon :icon="p.icon" :name="p.name" :size="22" />
              <span class="pv-tp-name" :title="p.baseUrl">{{ p.name }}</span>
              <a-tag v-if="p.ownerUid && p.ownerUid !== me" color="default" class="pv-type-tag" :title="'归属 ' + p.ownerUid">归属</a-tag>
            </div>
          </template>
          <template v-else-if="column.key === 'health'">
            <span class="pv-health" :class="'pv-h-' + health(p).cls" :title="health(p).tip">
              <i class="pv-dot"></i>{{ health(p).label }}
            </span>
          </template>
          <template v-else-if="column.key === 'models'">
            <b class="pv-tp-count">{{ p.modelCount }}</b>
            <span class="pv-tp-types" :title="typeSummary(p)">{{ typeSummary(p) }}</span>
          </template>
          <template v-else-if="column.key === 'verify'">
            <span class="pm-ctx" :title="p.verifyMessage || health(p).tip">
              {{ p.lastVerifiedAt ? relTime(p.lastVerifiedAt) : '未核验' }}<template v-if="p.lastVerifyMs != null"> · {{ p.lastVerifyMs }}ms</template>
            </span>
          </template>
          <template v-else-if="column.key === 'calls'">{{ (p.usage7d && p.usage7d.calls) || 0 }}</template>
          <template v-else-if="column.key === 'cost'">{{ costText(p) }}</template>
          <template v-else-if="column.key === 'refs'">
            <button v-if="!p.enabled && p.refCount" class="app-link-btn" @click="emit('open-refs', p)">{{ p.refCount }} 处</button>
            <span v-else class="pv-hint">—</span>
          </template>
          <template v-else-if="column.key === 'action'">
            <div v-if="p.manageable" class="pv-row-actions">
              <button class="app-link-btn" @click="emit('open-models', p)">管理模型</button>
              <a-dropdown :trigger="['click']" placement="bottomRight">
                <button class="app-link-btn pv-more-btn" aria-label="更多操作"><more-outlined /></button>
                <template #overlay>
                  <a-menu>
                    <a-menu-item key="edit" @click="emit('edit', p)">编辑</a-menu-item>
                    <a-menu-item key="verify" :disabled="!!verifyingIds[p.id]" @click="emit('verify', p)">
                      {{ verifyingIds[p.id] ? '核验中…' : '重新核验' }}
                    </a-menu-item>
                    <a-menu-divider />
                    <a-menu-item key="del" danger @click="emit('confirm-delete', p)">删除</a-menu-item>
                  </a-menu>
                </template>
              </a-dropdown>
            </div>
            <span v-else class="pv-hint">—</span>
          </template>
        </template>
      </a-table>
      <!-- 空态分两种：一家都没有（引导从品牌预设开始新建）vs 被筛选/搜索滤掉（一键清条件）。
           滤空却显示「还没有供应商」会把人引去重建一家本来就存在的供应商 -->
      <div v-else-if="!loading" class="app-card pv-empty">
        <template v-if="!list.length">
          <div class="pv-empty-title">还没有供应商</div>
          <div class="pv-empty-desc">接入一个模型网关（DeepSeek、智谱、自托管 Ollama 等），它登记的模型就能在对话、知识库与工作流里被选用。</div>
          <button class="app-btn primary" style="margin-top:14px" @click="emit('create')"><plus-outlined /> 从品牌开始新建</button>
        </template>
        <template v-else>
          <div class="pv-empty-title">没有符合当前筛选的供应商</div>
          <button class="app-link-btn" @click="emit('reset-filters')">清除筛选与搜索</button>
        </template>
      </div>
    </a-spin>
  </div>
</template>

<script setup>
// 供应商列表（卡片 / 表格 / 空态）：从 ProvidersPage.vue 抽出。
// 纯展示组件——状态由页面持有，动作一律 emit，避免与页面域模块互相 import。
import { PlusOutlined, DatabaseOutlined, MoreOutlined } from '@ant-design/icons-vue'
import ProviderIcon from '../../components/ProviderIcon.vue'
import { TYPE_META } from './providerTypes'
import { health, relTime, costText, chipTitle as buildChipTitle } from './useProviderList'
import { fmtWindow } from '../../chat/projections'

const props = defineProps({
  list: { type: Array, default: () => [] },
  filteredList: { type: Array, default: () => [] },
  loading: { type: Boolean, default: false },
  firstLoad: { type: Boolean, default: false },
  view: { type: String, default: 'card' },
  batchMode: { type: Boolean, default: false },
  selected: { type: Array, default: () => [] },
  verifyingIds: { type: Object, default: () => ({}) },
  me: { type: String, default: '' },
  tableCols: { type: Array, default: () => [] },
  typeSummary: { type: Function, required: true }
})
const emit = defineEmits([
  'toggle', 'verify', 'open-refs', 'open-matrix', 'open-models', 'edit', 'confirm-delete',
  'create', 'reset-filters', 'toggle-select'
])

const toggleSelect = id => emit('toggle-select', id)
const chipTitle = b => buildChipTitle(b, TYPE_META, fmtWindow)
</script>

<style scoped src="./ProvidersPage.css"></style>
