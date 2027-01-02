<template>
  <a-drawer :open="open" :title="sub ? '编辑回调订阅' : '新建回调订阅'" width="640" :footer="null"
            class="wh-sub-drawer" @close="$emit('close')">
    <div class="wh-d-body">
      <div class="wh-sec">基本信息</div>
      <div class="wh-field">
        <label>订阅名称</label>
        <a-input v-model:value="form.name" size="small" max-length="100" placeholder="如：CRM 回写" />
      </div>
      <div class="wh-field">
        <label>回调地址</label>
        <a-input v-model:value="form.url" size="small" allow-clear autocomplete="off"
                 placeholder="https://宿主系统.example.com/wenqu/callback" />
        <div class="wh-tip">每收到一次事件，就向这里 POST 一条 JSON；不得指向内网或本机，超时 10 秒。</div>
      </div>
      <div class="wh-field">
        <label>签名密钥 <span class="wh-opt">只写不读</span></label>
        <div class="wh-secret-row">
          <div class="wh-secret-box">
            <key-outlined />
            <span>{{ sub?.secretSet ? '已配置 · 留空沿用旧密钥' : '未配置 · 留空则不带签名头' }}</span>
            <em v-if="sub?.secretUpdatedAt">上次更新 {{ fmtTime(sub.secretUpdatedAt) }}</em>
          </div>
          <a-button size="small" @click="rotateOpen = true"><reload-outlined /> 轮换密钥</a-button>
        </div>
        <a-input v-if="!sub" v-model:value="form.secret" size="small" class="wh-secret-input"
                 autocomplete="new-password" placeholder="签名密钥（可选，留空则不带签名头）" />
        <div class="wh-tip">密钥加密保存、永不回显；轮换后旧密钥在 24 小时内仍参与双签，宿主可平滑切换。</div>
      </div>
      <div class="wh-field wh-switch-line">
        <a-switch v-model:checked="form.enabled" size="small" />
        <span>启用这个订阅</span>
        <small>关闭后不再新发，已投递记录保留</small>
      </div>

      <div class="wh-sec">订阅事件 <small>勾选哪些事件发生时通知</small></div>
      <div class="wh-evt-list">
        <button v-for="ev in eventOrder" :key="ev" type="button" class="wh-evt-item"
                :class="{ on: form.events.includes(ev) }" @click="toggleEvent(ev)">
          <span class="wh-ck" :class="{ on: form.events.includes(ev) }"><check-outlined /></span>
          <span class="wh-evt-l">
            <b>{{ metaOf(ev).label }} <code>{{ ev }}</code>
              <span v-if="metaOf(ev).recommended" class="wh-rec">推荐</span>
            </b>
            <small>{{ metaOf(ev).desc }}</small>
          </span>
        </button>
      </div>

      <div class="wh-sec">触发来源 <small>默认只发用户与 API 密钥发起的顶层轮</small></div>
      <div class="wh-src-row">
        <label v-for="(label, key) in sourceMeta" :key="key" class="wh-src-item">
          <input v-model="form.sources" type="checkbox" :value="key" /> {{ label }}
        </label>
      </div>
      <div class="wh-tip">不勾选时，定时任务、子轮与游客轮不会触发回调（与现网一致）。</div>

      <div class="wh-field">
        <label>自定义请求头 <span class="wh-opt">可选</span></label>
        <div class="wh-headers">
          <div v-for="(h, idx) in headerList" :key="idx" class="wh-header-row">
            <a-input v-model:value="h.key" size="small" class="wh-hdr-key" autocomplete="off"
                     placeholder="头名称，如 Authorization" />
            <!-- 不用 a-input-password：type=password 会被浏览器密码管理器当成登录框自动填充
                 （右侧紧跟的文本框会被填成账号、值被填成密码），autocomplete 关不掉；
                 文本框 + -webkit-text-security 遮罩可彻底避开 -->
            <a-input v-model:value="h.value" size="small" class="wh-hdr-val"
                     :class="{ shown: revealed.has(h) }" autocomplete="off"
                     placeholder="值（加密保存，不回显）">
              <template #suffix>
                <span class="wh-hdr-eye" role="button" tabindex="0"
                      :title="revealed.has(h) ? '隐藏值' : '显示值'"
                      @click="toggleReveal(h)">
                  <eye-outlined v-if="revealed.has(h)" />
                  <eye-invisible-outlined v-else />
                </span>
              </template>
            </a-input>
            <button type="button" class="wh-icon-btn" @click="headerList.splice(idx, 1)"><close-outlined /></button>
          </div>
          <button type="button" class="wh-add-link" @click="headerList.push({ key: '', value: '' })">+ 添加请求头</button>
        </div>
      </div>

      <div v-if="test" class="wh-banner" :class="{ bad: !test.ok }">
        <check-circle-outlined v-if="test.ok" />
        <exclamation-circle-outlined v-else />
        <div><b>{{ testMessage(test) }}</b><small>{{ test.signature ? '签名头：' + test.signature.slice(0, 60) + '…' : '' }}</small></div>
      </div>
      <div v-if="rotated" class="wh-banner">
        <key-outlined />
        <div>
          <b>新密钥已生成（仅此一次可见）</b>
          <small><code>{{ rotated.secret }}</code> · 旧密钥双签至 {{ fmtTime(rotated.prevExpireAt) }}</small>
        </div>
      </div>
    </div>
    <template #footer>
      <div class="wh-d-foot">
        <a-button v-if="sub" size="small" :loading="busy" @click="doTest">
          <send-outlined /> 发送测试
        </a-button>
        <span class="wh-sp" />
        <a-button size="small" @click="$emit('close')">取消</a-button>
        <a-button size="small" type="primary" :loading="busy" @click="doSave">保存订阅</a-button>
      </div>
    </template>

    <a-modal :open="rotateOpen" title="轮换签名密钥" :ok-text="'确认轮换'" :cancel-text="'取消'"
             :confirm-loading="busy" @ok="doRotate" @cancel="rotateOpen = false">
      <div class="wh-modal-tip">轮换后新密钥立即生效，旧密钥在 24 小时内仍参与双签；新密钥只显示一次，请立即更新宿主系统的验签配置。</div>
      <a-input-password v-model:value="newSecret" autocomplete="new-password"
                        placeholder="输入新签名密钥（建议 32 位以上随机字符串）" />
    </a-modal>
  </a-drawer>
</template>

<script setup>
import { ref, reactive, watch, computed } from 'vue'
import { message } from 'ant-design-vue'
import {
  CheckOutlined, CloseOutlined, KeyOutlined, ReloadOutlined, SendOutlined,
  CheckCircleOutlined, ExclamationCircleOutlined, EyeOutlined, EyeInvisibleOutlined
} from '@ant-design/icons-vue'
import { EVENT_META, EVENT_ORDER, SOURCE_META, fmtTime, testMessage } from './webhookCopy.js'

const props = defineProps({
  open: { type: Boolean, default: false },
  sub: { type: Object, default: null },
  busy: { type: Boolean, default: false },
  test: { type: Object, default: null },
  rotated: { type: Object, default: null },
  onSave: { type: Function, required: true },
  onTest: { type: Function, required: true },
  onRotate: { type: Function, required: true }
})
const emit = defineEmits(['close'])

const eventOrder = EVENT_ORDER
const sourceMeta = SOURCE_META
const metaOf = ev => EVENT_META[ev] || { label: ev, desc: '' }
const form = reactive(blank())
const headerList = ref([])
const revealed = reactive(new Set())
const rotateOpen = ref(false)
const newSecret = ref('')
const test = computed(() => props.test)
const rotated = computed(() => props.rotated)
const busy = computed(() => props.busy)

function blank () {
  return {
    name: '', url: '', secret: '', enabled: true,
    events: ['agent.turn.finished'], sources: [],
  }
}

watch(() => [props.open, props.sub], () => {
  if (!props.open) return
  Object.assign(form, blank())
  headerList.value = []
  revealed.clear()
  if (props.sub) {
    form.name = props.sub.name || ''
    form.url = props.sub.url || ''
    form.enabled = !!props.sub.enabled
    form.events = [...(props.sub.events || [])]
    form.sources = [...(props.sub.sources || [])]
  }
}, { immediate: true })

function toggleEvent (ev) {
  const i = form.events.indexOf(ev)
  if (i >= 0) form.events.splice(i, 1)
  else form.events.push(ev)
}

function toggleReveal (row) {
  if (revealed.has(row)) revealed.delete(row)
  else revealed.add(row)
}

async function doSave () {
  if (!form.name.trim()) { message.warning('请填写订阅名称'); return }
  if (!form.url.trim()) { message.warning('请填写回调地址'); return }
  if (!form.events.length) { message.warning('请至少选择一个订阅事件'); return }
  const customHeaders = {}
  for (const h of headerList.value) {
    if (h.key && h.value) customHeaders[h.key.trim()] = h.value
  }
  const ok = await props.onSave({ ...form, customHeaders }, props.sub?.id)
  if (ok) { rotateOpen.value = false; emit('close') }
}

function doTest () { return props.onTest(props.sub?.id) }

async function doRotate () {
  if (!newSecret.value.trim()) { message.warning('请填写新密钥'); return }
  const r = await props.onRotate(props.sub.id, newSecret.value.trim())
  if (r) { rotateOpen.value = false; newSecret.value = '' }
}
</script>

<style scoped>
.wh-d-body { padding: 4px 2px 10px; }
.wh-sec { display: flex; align-items: center; gap: 8px; margin: 14px 0 8px; font-size: 12px; font-weight: 600; color: var(--app-text); }
.wh-sec:first-child { margin-top: 0; }
.wh-sec small { font-size: 10.5px; font-weight: 400; color: var(--app-text3); margin-left: auto; }
.wh-field { margin-bottom: 10px; }
.wh-field > label { display: block; margin-bottom: 5px; font-size: 11.5px; color: var(--app-text2); }
.wh-opt { font-size: 10.5px; color: var(--app-text3); }
.wh-tip { margin-top: 4px; font-size: 10.5px; line-height: 1.5; color: var(--app-text3); }
.wh-secret-row { display: flex; gap: 8px; align-items: center; }
.wh-secret-box { flex: 1; min-width: 0; height: 30px; display: flex; align-items: center; gap: 6px;
  padding: 0 10px; border: 1px solid var(--app-border); border-radius: 7px; background: var(--app-panel-2);
  font-size: 11.5px; color: var(--app-text2); }
.wh-secret-box em { margin-left: auto; font-style: normal; font-size: 10.5px; color: var(--app-ok-text); white-space: nowrap; }
.wh-secret-input { margin-top: 8px; }
.wh-switch-line { display: flex; align-items: center; gap: 8px; font-size: 11.5px; color: var(--app-text2); }
.wh-switch-line small { margin-left: auto; font-size: 10.5px; color: var(--app-text3); }
.wh-evt-list { border: 1px solid var(--app-border); border-radius: 9px; overflow: hidden; }
.wh-evt-item { display: flex; align-items: flex-start; gap: 9px; width: 100%; text-align: left;
  padding: 7px 10px; border: 0; border-bottom: 1px solid #f1f3f5; background: var(--app-panel);
  font: inherit; cursor: pointer; }
.wh-evt-item:last-child { border-bottom: 0; }
.wh-evt-item.on { background: var(--app-accent-faint); }
.wh-ck { width: 15px; height: 15px; border-radius: 4px; border: 1px solid var(--app-border-strong);
  flex: none; display: inline-flex; align-items: center; justify-content: center;
  color: transparent; margin-top: 1px; background: var(--app-panel); font-size: 9px; }
.wh-ck.on { border-color: var(--app-accent); background: var(--app-accent); color: #fff; }
.wh-evt-l { flex: 1; min-width: 0; }
.wh-evt-l b { font-size: 12px; color: var(--app-text); font-weight: 500; }
.wh-evt-l code { font-family: var(--mono, ui-monospace, monospace); font-size: 10px; color: var(--app-text3); margin-left: 5px; }
.wh-rec { display: inline-block; margin-left: 5px; padding: 1px 5px; border-radius: 999px;
  background: var(--app-accent-weak); color: var(--app-accent); font-size: 9.5px; font-weight: 400; }
.wh-evt-l small { display: block; margin-top: 1px; font-size: 10.5px; color: var(--app-text3); line-height: 1.4; }
.wh-src-row { display: flex; flex-wrap: wrap; gap: 8px 16px; padding: 9px 11px;
  border: 1px solid var(--app-border); border-radius: 9px; background: var(--app-panel-2); }
.wh-src-item { display: inline-flex; align-items: center; gap: 6px; font-size: 11.5px; color: var(--app-text2); cursor: pointer; }
.wh-seg { display: flex; border: 1px solid var(--app-border-strong); border-radius: 7px; overflow: hidden; }
.wh-seg button { flex: 1; height: 28px; border: 0; border-left: 1px solid var(--app-border);
  background: var(--app-panel); font: inherit; font-size: 11px; color: var(--app-text2); cursor: pointer; }
.wh-seg button:first-child { border-left: 0; }
.wh-seg button.on { background: var(--app-accent); color: #fff; font-weight: 500; }
.wh-headers { display: flex; flex-direction: column; gap: 6px; }
.wh-header-row { display: flex; gap: 6px; align-items: center; }
.wh-hdr-key, .wh-hdr-val { flex: 1; min-width: 0; }
.wh-hdr-val :deep(input) { -webkit-text-security: disc; letter-spacing: .5px; }
.wh-hdr-val.shown :deep(input) { -webkit-text-security: none; letter-spacing: normal; }
.wh-hdr-eye { display: inline-flex; align-items: center; cursor: pointer; color: var(--app-text3); }
.wh-hdr-eye:hover { color: var(--app-text2); }
.wh-icon-btn { border: 0; background: transparent; color: var(--app-text3); cursor: pointer; padding: 4px; }
.wh-add-link { align-self: flex-start; border: 0; background: transparent; color: var(--app-accent);
  font: inherit; font-size: 11px; cursor: pointer; padding: 2px 0; }
.wh-banner { display: flex; gap: 8px; align-items: flex-start; margin-top: 12px; padding: 8px 10px;
  border: 1px solid var(--app-ok-border); background: var(--app-ok-weak); border-radius: 8px;
  color: var(--app-ok-text); font-size: 11.5px; }
.wh-banner.bad { border-color: var(--app-danger-border); background: var(--app-danger-weak); color: var(--app-danger-text); }
.wh-banner small { display: block; margin-top: 2px; font-size: 10.5px; opacity: .85; word-break: break-all; }
.wh-banner code { font-family: var(--mono, ui-monospace, monospace); }
.wh-d-foot { display: flex; align-items: center; gap: 8px; }
.wh-sp { flex: 1; }
.wh-modal-tip { margin-bottom: 12px; font-size: 12px; line-height: 1.7; color: var(--app-text2); }
</style>
