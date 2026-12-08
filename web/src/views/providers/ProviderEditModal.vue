<template>
  <!-- 新建/编辑供应商：品牌快捷区置顶（仅新建，点一下自动填好配置）→ 名称/网关/Key 主流程
       → 图标弱化成一行（网格收进展开）→ 高级折叠；测试连接进 footer 与保存并列，必填项失焦即校验 -->
  <a-modal :open="showEdit" :title="editing ? '编辑供应商' : '新建供应商'" :width="560"
           @cancel="emit('update:showEdit', false)">
    <!-- 品牌快捷区：把原来藏在图标点击里的预设联动提到第一入口；编辑已有供应商时不显示，避免误点覆盖 -->
    <div v-if="!editing" class="pv-brand-zone">
      <div class="pv-brand-head">
        <span class="pv-brand-label">常用品牌</span>
        <span class="pv-brand-hint">点一下自动填好名称、图标与网关地址，之后可改</span>
      </div>
      <div class="pv-brand-chips">
        <button v-for="b in brandChips" :key="b.key" type="button"
                class="pv-brand-chip" :class="{ on: pickedBrand === b.key }"
                @click="emit('pick-brand', b.key)">
          <ProviderIcon :icon="b.key" :name="b.label" :size="16" />
          {{ b.label }}
        </button>
        <button type="button" class="pv-brand-chip ghost" @click="emit('pick-brand', '')">自定义 ›</button>
      </div>
    </div>
    <a-form :label-col="{ span: 5 }" :wrapper-col="{ span: 18 }">
      <a-form-item label="名称" required :validate-status="nameError ? 'error' : ''" :help="nameError || undefined">
        <a-input v-model:value="form.name" :maxlength="100" placeholder="如：DeepSeek / 智谱GLM / 自托管 Ollama" @blur="emit('touch-name')" />
      </a-form-item>
      <a-form-item label="网关地址" required :validate-status="urlError ? 'error' : ''" :help="urlError || undefined">
        <a-input v-model:value="form.baseUrl" placeholder="如 https://api.deepseek.com；…/v1、…/v4 等版本尾缀可自动识别" @blur="emit('touch-url')" />
        <div v-if="form.icon === 'ollama' || /^https?:\/\/(localhost|127\.0\.0\.1)/.test(form.baseUrl || '')" class="pv-hint">
          地址由问渠服务器发起访问：localhost 指部署问渠的机器，不是你自己的电脑；Ollama 装在你自己电脑上时，请填它对服务器可达的地址（如 http://192.168.x.x:11434），并让 Ollama 监听 0.0.0.0。
        </div>
      </a-form-item>
      <a-form-item label="API Key">
        <!-- 不用 type=password：浏览器会把这张表单当登录框，往「网关地址」塞账号、在密钥框上弹已保存的密码。
             掩码改由 CSS（-webkit-text-security）实现；不支持该属性的浏览器退回 password 类型 -->
        <a-input v-model:value="form.apiKey" autocomplete="off"
                 :type="apiKeyType" class="pv-secret" :class="{ 'is-masked': !apiKeyVisible }"
                 :placeholder="editing ? '留空以沿用当前 API Key' : '部分自托管服务（Ollama 等）可留空'">
          <template #suffix>
            <span class="pv-secret-eye" @mousedown.prevent @click="emit('toggle-key')">
              <eye-outlined v-if="apiKeyVisible" />
              <eye-invisible-outlined v-else />
            </span>
          </template>
        </a-input>
      </a-form-item>
      <a-form-item label="图标">
        <!-- 弱化成一行：默认自动按名称生成（左侧预览即最终效果），网格与 URL 收进「从品牌库更换」 -->
        <div class="pv-icon-row">
          <ProviderIcon :icon="form.icon" :name="form.name || '?'" :size="22" />
          <span class="pv-icon-row-text">{{ iconRowText }}</span>
          <button class="app-link-btn" type="button" @click="emit('toggle-icons')">
            {{ iconExpanded ? '收起' : '从品牌库更换' }}
          </button>
        </div>
        <template v-if="iconExpanded">
          <div class="pv-icon-picker" style="margin-top:8px">
            <button v-for="k in iconKeys" :key="k.key" type="button"
                    class="pv-icon-cell" :class="{ active: form.icon === k.key }"
                    :title="k.name" @click="emit('pick-icon', k.key)">
              <ProviderIcon :icon="k.key" :name="form.name || k.name" :tooltip="k.name" :size="20" />
            </button>
          </div>
          <div class="pv-hint">留空按名称生成；也可贴图片 URL</div>
          <a-input :value="iconUrl" placeholder="自定义图片 URL（可留空，http(s)://…）" style="margin-top:6px"
                 @update:value="v => emit('update:icon-url', v)" />
        </template>
      </a-form-item>
      <a-collapse ghost class="pv-advanced">
        <a-collapse-panel key="adv" header="高级（路径覆盖，一般留空自动识别）">
          <a-form-item label="补全路径" :label-col="{ span: 5 }" :wrapper-col="{ span: 18 }">
            <a-input v-model:value="form.completionsPath" placeholder="默认 /v1/chat/completions；智谱 /v4、方舟 /v3（留空自动识别）" />
          </a-form-item>
          <a-form-item label="向量路径" :label-col="{ span: 5 }" :wrapper-col="{ span: 18 }">
            <a-input v-model:value="form.embeddingsPath" placeholder="默认 /v1/embeddings（留空自动识别）" />
          </a-form-item>
        </a-collapse-panel>
      </a-collapse>
      <a-form-item label="备注">
        <a-input v-model:value="form.remark" :maxlength="255" placeholder="用途/计费说明等" />
      </a-form-item>
    </a-form>
    <template #footer>
      <!-- 测试连接是填完地址后的第一动作，提进 footer 与保存并列；结果就地显示，超长省略 + title 看全文 -->
      <div class="pv-edit-foot">
        <button class="app-link-btn" type="button" :disabled="testing" title="拉取一次模型列表，顺带验证地址与 Key" @click="emit('test')">
          {{ testing ? '测试中…' : '测试连接' }}
        </button>
        <span v-if="testResult" :class="testResult.ok ? 'pv-test-ok' : 'pv-test-err'" :title="testResult.text">{{ testResult.text }}</span>
        <div class="pv-edit-foot-acts">
          <button class="app-btn" type="button" @click="emit('update:showEdit', false)">取消</button>
          <button class="app-btn primary" type="button" :disabled="saving" @click="emit('save')">{{ saving ? '保存中…' : '保存' }}</button>
        </div>
      </div>
    </template>
  </a-modal>
</template>

<script setup>
// 供应商新建/编辑弹窗：从 ProvidersPage.vue 抽出。
// 表单对象经 provide('providerFormCtx') 交进来（对表单是双向绑定，props 只读且被代理成只读对象）；
// 其余动作（品牌/图标/测试/保存）一律 emit 回页面。
import { inject } from 'vue'
import { EyeOutlined, EyeInvisibleOutlined } from '@ant-design/icons-vue'
import ProviderIcon from '../../components/ProviderIcon.vue'
import { brandChips } from './useProviderForm'

const ctx = inject('providerFormCtx')
const {
  showEdit, editing, form, saving, testing, testResult, apiKeyVisible, apiKeyType,
  pickedBrand, iconExpanded, iconKeys, iconRowText, iconUrl, nameError, urlError
} = ctx
const emit = defineEmits([
  'update:showEdit', 'update:icon-url', 'pick-brand', 'pick-icon', 'toggle-key', 'toggle-icons',
  'touch-name', 'touch-url', 'test', 'save'
])
</script>

<style scoped src="./ProvidersPage.css"></style>
