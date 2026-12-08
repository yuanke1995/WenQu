<template>
  <!-- 添加/编辑模型配置：全宽表单 + ? 悬浮说明 + 高级配置折叠 + 重置表单（对齐 ZCode 的模型配置交互） -->
  <a-modal :open="editOpen" :title="editIsNew ? '添加模型' : '编辑模型配置'" :width="600" :mask-closable="false" @cancel="emit('cancel')">
    <template #footer>
      <div class="pm-footer">
        <button class="app-link-btn" type="button" @click="emit('reset')">重置表单</button>
        <div class="pm-footer-actions">
          <button class="app-btn" type="button" @click="emit('cancel')">取消</button>
          <button class="app-btn primary" type="button" @click="emit('apply')">确定</button>
        </div>
      </div>
    </template>
    <template v-if="editForm">
      <div class="pm-form">
        <div class="pm-field">
          <div class="pm-label">
            模型 ID
            <a-tooltip title="调用网关 API 时原样透传的模型名，须与服务商文档一致（如 deepseek-chat）。登记后不可改名——各处绑定按「供应商/模型名」寻址，改名等于换模型。">
              <question-circle-outlined class="pm-q" />
            </a-tooltip>
          </div>
          <a-input v-model:value="editForm.modelId" :disabled="editIdLocked"
                   placeholder="调用 API 原样透传，如 deepseek-chat" />
        </div>
        <div class="pm-grid">
          <div class="pm-field">
            <div class="pm-label">
              展示名
              <a-tooltip title="模型选择器里展示的名称，留空直接用模型 ID。">
                <question-circle-outlined class="pm-q" />
              </a-tooltip>
            </div>
            <a-input v-model:value="editForm.displayName" placeholder="留空同模型 ID" />
          </div>
          <div class="pm-field">
            <div class="pm-label">
              模型类型
              <a-tooltip title="决定模型出现在哪些选择器与调用方式：聊天 / 视觉 / OCR 专用 / 向量 / 重排 / 语音 / 全模态。OCR 专用只产出解析文本，不能用于聊天图片理解。">
                <question-circle-outlined class="pm-q" />
              </a-tooltip>
            </div>
            <a-select v-model:value="editForm.modelType" :options="TYPE_OPTIONS" :popup-match-select-width="false" style="width:100%" />
          </div>
        </div>
        <div class="pm-grid">
          <div class="pm-field">
            <div class="pm-label">
              上下文窗口
              <a-tooltip title="模型一次能处理的最大 token 数（输入 + 输出合计）。对话类模型必填（未声明时保存会被拒）。窗口决定长对话什么时候开始折上下文，也决定输入侧还剩多少：登记小了会提前折、白丢历史，登记大了会在上游提前报超窗。">
                <question-circle-outlined class="pm-q" />
              </a-tooltip>
            </div>
            <a-input-number v-model:value="editForm.contextWindow" :min="1" :step="1024"
                            placeholder="对话类必填，如 1000000" style="width:100%" @press-enter="emit('apply')" />
          </div>
          <div class="pm-field">
            <div class="pm-label">
              最大输出 Token
              <a-tooltip title="单次回复最多生成的 token 数（作为 max_tokens 随请求下发），要从窗口里预留：不小于「窗口 × 0.7」时该模型的检索资料将无法填入。留空=不主动限制（按厂商默认）。">
                <question-circle-outlined class="pm-q" />
              </a-tooltip>
            </div>
            <a-input-number v-model:value="editForm.maxOutput" :min="1" :step="1024"
                            placeholder="留空=不限制（按厂商默认）" style="width:100%" @press-enter="emit('apply')" />
          </div>
        </div>
        <div class="pm-hint">
          <span v-if="budgetConflict" class="pm-hint-bad">
            最大输出 {{ fmtWindow(editForm.maxOutput) }} 已不小于窗口预算 {{ budgetConflict.toLocaleString('en-US') }} token
            （窗口 {{ fmtWindow(editForm.contextWindow) }} × 0.7），保存会被拒。
          </span>
        </div>

        <!-- 能力摘要（只读）：按类型/模型名/登记值解析，异常时点「纠正」再进高级改 -->
        <div v-if="ability" class="pm-ability">
          <span class="pm-ability-label">能力</span>
          <span class="pm-ability-badge" :class="{ off: ability.vision === '不支持' }">图片 {{ ability.vision }}</span>
          <span class="pm-ability-badge" :class="{ off: ability.tool === '不支持' }">工具 {{ ability.tool }}</span>
          <span class="pm-ability-badge" :class="{ off: ability.thinking === '不支持' }">思考 {{ ability.thinking }}</span>
          <span class="pm-ability-meta">{{ ability.levels }} · 方言 {{ ability.dialect }}</span>
          <button type="button" class="app-link-btn pm-ability-edit" @click="openAdvanced">纠正</button>
        </div>

        <!-- 高级配置：默认折叠（默认全部自动）；能力位 + 思考 + 计费 -->
        <a-collapse v-model:activeKey="advKeys" ghost class="pm-advanced">
          <a-collapse-panel key="adv" header="高级配置（默认自动，异常时再改）">
            <template v-if="editCapApplies">
              <div class="pm-field">
                <div class="pm-label">
                  图片输入
                  <a-tooltip placement="topLeft">
                    <template #title>
                      <div>设置模型能否接收图片输入（多模态）：</div>
                      <div>· 支持：可被选为视觉模型，聊天中可直接读图</div>
                      <div>· 自动：按模型类型与名称智能判定</div>
                      <div>· 不支持：明确禁用，即使模型名带 VL 也不放行</div>
                    </template>
                    <question-circle-outlined class="pm-q" />
                  </a-tooltip>
                </div>
                <a-segmented v-model:value="editForm.visionCapable" :options="triOptions" size="small" />
              </div>
              <div v-if="editToolApplies" class="pm-field">
                <div class="pm-label">
                  工具调用
                  <a-tooltip placement="topLeft">
                    <template #title>
                      <div>是否支持 Function Calling（工具调用）：</div>
                      <div>· 支持：正常下发工具</div>
                      <div>· 自动：按类型判定（聊天 / 全模态默认支持）</div>
                      <div>· 不支持：对话时不下发 tools——部分网关收到 tools 会直接报 400</div>
                    </template>
                    <question-circle-outlined class="pm-q" />
                  </a-tooltip>
                </div>
                <a-segmented v-model:value="editForm.toolCapable" :options="triOptions" size="small" />
              </div>
              <div v-if="editChatOnly" class="pm-field">
                <div class="pm-label">
                  思考模式
                  <a-tooltip placement="topLeft">
                    <template #title>
                      <div>思考能力的开关形态：</div>
                      <div>· 自动：按模型名判定</div>
                      <div>· 不支持：聊天页不出现深度思考入口</div>
                      <div>· 可开关：用户可开 / 关思考</div>
                      <div>· 恒思考：始终思考，无法关闭</div>
                    </template>
                    <question-circle-outlined class="pm-q" />
                  </a-tooltip>
                </div>
                <a-segmented v-model:value="editForm.thinking" :options="thinkingOptions" size="small" />
              </div>
              <div class="pm-field">
                <div class="pm-label">
                  思考强度档位
                  <a-tooltip placement="topLeft">
                    <template #title>
                      <div>勾选该模型真实支持的强度档位（由弱到强），留空 = 只支持思考开关、不支持强度调节。</div>
                      <div>下发哪些字段由下面的「参数方言」决定，默认按模型名判定；每一档实际发什么值可以在「档位参数映射」里覆盖。</div>
                    </template>
                    <question-circle-outlined class="pm-q" />
                  </a-tooltip>
                </div>
                <div class="pm-chips">
                  <a-checkable-tag v-for="lv in reasoningLevelOptions" :key="lv.value"
                                   :checked="editLevels.includes(lv.value)"
                                   @change="c => emit('toggle-level', lv.value, c)">{{ lv.label }}</a-checkable-tag>
                </div>
              </div>
              <div class="pm-field">
                <div class="pm-label">
                  默认思考强度
                  <a-tooltip title="开启深度思考时默认使用的档位，须在已勾选档位内；留空由网关默认决定。">
                    <question-circle-outlined class="pm-q" />
                  </a-tooltip>
                </div>
                <a-select v-model:value="editForm.defaultReasoningLevel" style="width:220px" allow-clear
                          placeholder="自动（由网关默认决定）" :options="defaultLevelOptions" />
              </div>
              <div class="pm-field">
                <div class="pm-label">
                  参数方言
                  <a-tooltip placement="topLeft">
                    <template #title>
                      <div>决定思考强度用哪些字段下发。默认按模型名判定，判定不准就在这里点名。</div>
                      <div>中转与私有网关常把模型改名，自动判定认不出时一个强度参数都不会发。</div>
                    </template>
                    <question-circle-outlined class="pm-q" />
                  </a-tooltip>
                </div>
                <a-select v-model:value="editForm.reasoningParams.dialect" style="width:320px" :options="dialectOptions" />
                <div class="pm-dialect-now">
                  此刻按 <b>{{ resolvedLabel }}</b> 下发<span v-if="!editForm.reasoningParams.dialect">（按模型名判定）</span>
                </div>
              </div>
              <div v-if="dialectWarn" class="pm-dialect-warn">{{ dialectWarn }}</div>
              <div v-if="editLevels.length" class="pm-field">
                <div class="pm-label">
                  档位参数映射
                  <a-tooltip placement="topLeft">
                    <template #title>
                      <div>留空 = 跟随内置表（内置值随各家文档修正会一起变）；填了 = 这台模型按你填的值发。</div>
                      <div>清空某一格即回到跟随；没勾选的档位不出现在这张表里。</div>
                    </template>
                    <question-circle-outlined class="pm-q" />
                  </a-tooltip>
                </div>
                <table class="pm-map">
                  <thead>
                    <tr><th>档位</th><th>reasoning_effort</th><th>思考预算 token</th><th>状态</th></tr>
                  </thead>
                  <tbody>
                    <tr v-for="lv in defaultLevelOptions" :key="lv.value">
                      <td>
                        <span class="pm-map-lv">{{ lv.label }}</span>
                        <span class="pm-map-code">{{ lv.value }}</span>
                      </td>
                      <td>
                        <a-input v-model:value="editForm.reasoningParams.effort[lv.value]" size="small"
                                 :placeholder="builtinEffort(lv.value)" :disabled="!dialectHasEffort" />
                      </td>
                      <td>
                        <a-input-number v-model:value="editForm.reasoningParams.budget[lv.value]" size="small"
                                        :min="1" :placeholder="builtinBudget(lv.value)" :disabled="!dialectHasBudget" />
                      </td>
                      <td>
                        <template v-if="overridden(lv.value)">
                          <span class="pm-map-ov">已覆盖</span>
                          <button type="button" class="app-link-btn" @click="emit('clear-override', lv.value)">回到跟随</button>
                        </template>
                        <span v-else class="pm-map-fl">跟随</span>
                      </td>
                    </tr>
                  </tbody>
                </table>
              </div>
            </template>
            <div v-else class="pm-hint">该类型无需配置对话能力</div>

            <!-- 计费：所有类型都适用，留空=未计价；0=免费 -->
            <div class="pm-subhead">计费（费用报表用，可留空）</div>
            <div class="pm-grid">
              <div class="pm-field">
                <div class="pm-label">
                  输入单价
                  <a-tooltip title="费用报表的计价输入：该模型每百万输入 token 的价格（元）。留空=未配置，费用报表对该模型显示「未计价」；0=免费模型。">
                    <question-circle-outlined class="pm-q" />
                  </a-tooltip>
                </div>
                <a-input-number v-model:value="editForm.inputPrice" :min="0" :step="0.5" :precision="2"
                                placeholder="元 / 百万 tokens" style="width:100%" />
              </div>
              <div class="pm-field">
                <div class="pm-label">
                  输出单价
                  <a-tooltip title="费用报表的计价输入：该模型每百万输出 token 的价格（元），通常高于输入价。留空=未配置；0=免费。">
                    <question-circle-outlined class="pm-q" />
                  </a-tooltip>
                </div>
                <a-input-number v-model:value="editForm.outputPrice" :min="0" :step="0.5" :precision="2"
                                placeholder="元 / 百万 tokens" style="width:100%" />
              </div>
            </div>
          </a-collapse-panel>
        </a-collapse>
      </div>
    </template>
  </a-modal>
</template>

<script setup>
import { inject, ref, computed } from 'vue'
import { QuestionCircleOutlined } from '@ant-design/icons-vue'
import { fmtWindow } from '../../chat/projections'
import { TYPE_OPTIONS } from './providerTypes'
import { triOptions, thinkingOptions, reasoningLevelOptions } from './useModelEditForm'

const ctx = inject('modelEditCtx')
const {
  editOpen, editIsNew, editIdLocked, editForm, editLevels, defaultLevelOptions, budgetConflict,
  editCapApplies, editToolApplies, editChatOnly, dialectOptions, resolvedLabel, dialectWarn,
  dialectHasEffort, dialectHasBudget, builtinEffort, builtinBudget, overridden, autoProfile
} = ctx
const emit = defineEmits(['cancel', 'reset', 'apply', 'toggle-level', 'clear-override'])

/** 高级区默认折叠：能力与档位都有自动判定，只有异常时才需要展开纠正 */
const advKeys = ref(/** @type {string[]} */ ([]))
const openAdvanced = () => { advKeys.value = ['adv'] }

/**
 * 能力摘要（只读）：显式值优先，否则用后端按模型族/类型给的解析结果。
 * 这里只做展示，真正的判定仍在服务端（ModelRegistryService/ModelProfileResolver）。
 */
const ability = computed(() => {
  const f = editForm.value || {}
  if (!editCapApplies.value) return null
  const auto = autoProfile.value || {}
  const tri = v => (v === '1' ? '支持' : v === '0' ? '不支持' : null)
  const vision = ['vision', 'omni'].includes(f.modelType)
    ? '支持'
    : (tri(f.visionCapable) || (auto.visionCapable ? '支持' : '不支持'))
  const tool = editToolApplies.value ? (tri(f.toolCapable) || '支持') : '不支持'
  const thinkingKey = f.thinking === 'auto' ? (auto.thinking || 'auto') : f.thinking
  const thinking = { none: '不支持', switchable: '可开关', always: '恒思考', auto: '按模型判定' }[thinkingKey] || '按模型判定'
  return {
    vision,
    tool,
    thinking,
    levels: editLevels.value.length ? `${editLevels.value.length} 档` : '无强度',
    dialect: resolvedLabel.value
  }
})
</script>

<style scoped src="./ProvidersPage.css"></style>
