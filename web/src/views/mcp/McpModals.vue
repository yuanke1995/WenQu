<template>
<!-- 添加 / 编辑弹窗：先测再存（地址填错当场就能发现，不用先存再回来删） -->
<a-modal v-model:open="formOpen" :footer="null" :width="580"
         wrap-class-name="mcp-form-modal" :body-style="{ padding: '0' }">
  <div class="fm-head">
    <div class="fm-title">
      <span>{{ form.id ? '编辑服务' : '添加服务' }}</span>
      <button v-if="!form.id" class="app-link-btn import-entry" @click="openImport">粘贴 JSON 导入</button>
    </div>
    <div class="fm-sub">{{ formSub }}</div>
  </div>
  <div class="fm-body">
    <a-form layout="vertical">
      <a-form-item label="名称" required :validate-status="nameError ? 'error' : ''" :help="nameError">
        <a-input v-model:value="form.name" placeholder="如：时间工具 / 内部系统查询" :maxlength="40" />
      </a-form-item>
      <a-form-item label="服务地址" required>
        <a-input v-model:value="form.url" placeholder="http://127.0.0.1:8931 或 http://host:port/mcp"
                 @blur="onUrlBlur" />
      </a-form-item>
      <a-form-item label="传输类型">
        <div class="type-radios">
          <button type="button" class="type-radio" :class="{ on: form.type === 'streamable' }"
                  @click="pickType('streamable')">
            <span class="rd"></span>streamable<span class="rec">推荐</span>
          </button>
          <button type="button" class="type-radio" :class="{ on: form.type === 'sse' }" @click="pickType('sse')">
            <span class="rd"></span>SSE
          </button>
        </div>
        <div v-if="autoTypeHint" class="form-tip ok">已按地址自动识别传输类型：{{ form.type }}</div>
        <div class="form-tip">streamable：标准 MCP 传输，默认端点 /mcp；SSE：旧版传输，默认端点 /sse</div>
      </a-form-item>
      <div class="auth-fold">
        <button type="button" class="auth-fold-head" @click="authOpen = !authOpen">
          <down-outlined :class="{ up: authOpen }" />
          <span>认证与请求头</span>
          <span v-if="form.id && savedHeaderKeys.length" class="auth-n">已保存 {{ savedHeaderKeys.length }} 个键名</span>
        </button>
        <div v-if="authOpen" class="auth-fold-body">
          <div v-if="form.id && savedHeaderKeys.length && !clearHeaders" class="hdr-chips">
            <span v-for="k in savedHeaderKeys" :key="k" class="hdr-chip"
                  :class="{ removed: removedKeys.includes(k) }"
                  :title="removedKeys.includes(k) ? '已标记移除，点击恢复' : '点击标记移除（保存后生效）'"
                  @click="toggleRemovedKey(k)">
              {{ k }}<span class="x">×</span>
            </span>
          </div>
          <div v-if="clearHeaders" class="hdr-clear">
            保存后将清除全部已保存的请求头（连接会按无凭据重建）。
            <button class="app-link-btn" @click="clearHeaders = false">取消清除</button>
          </div>
          <template v-else>
            <div v-for="(row, i) in headerRows" :key="i" class="hdr-row">
              <a-input v-model:value="row.key" placeholder="键名，如 Authorization" class="hdr-key"
                       autocomplete="off" />
              <!-- 不用 a-input-password：type=password 会被 Chrome 密码管理器挂「保存的密码」快选面板，
                   autocomplete 关不掉；文本框 + -webkit-text-security 遮罩可彻底避开 -->
              <a-input v-model:value="row.value" class="hdr-value" :class="{ shown: revealed.has(row) }"
                       :placeholder="form.id && form.hasHeaders ? '留空即沿用已存值' : '值'"
                       autocomplete="off">
                <template #suffix>
                  <span class="hdr-eye" role="button" tabindex="0"
                        :title="revealed.has(row) ? '隐藏值' : '显示值'"
                        @click="toggleReveal(row)">
                    <eye-outlined v-if="revealed.has(row)" />
                    <eye-invisible-outlined v-else />
                  </span>
                </template>
              </a-input>
              <button class="app-icon-btn" aria-label="删除这一行" title="删除这一行" @click="headerRows.splice(i, 1)">
                <delete-outlined />
              </button>
            </div>
            <div class="hdr-actions">
              <button class="app-link-btn" @click="addHeaderRow()">+ 添加一行</button>
              <button v-if="form.id && form.hasHeaders" class="app-link-btn danger" @click="clearHeaders = true">清除全部凭据</button>
            </div>
            <div class="hdr-extra">{{ form.id && form.hasHeaders
              ? '请求头的值加密入库、不回显；编辑时不动认证区即保持原凭据。'
              : '请求头的值加密入库、不回显。' }}</div>
          </template>
        </div>
      </div>
      <a-form-item v-if="probe.done" label="测试结果">
        <div v-if="probe.available" class="mcp-probe-ok">连接正常，提供 {{ probe.tools.length }} 个工具</div>
        <div v-else class="mcp-probe-bad">连接失败：{{ probe.error }}</div>
        <div v-if="probe.available && probe.tools.length" class="mcp-tools" style="margin-top:6px">
          <div v-for="t in probe.tools" :key="t.name" class="mcp-tool">
            <code>{{ t.name }}</code>
            <span class="mcp-tool-desc">{{ t.description || '（无描述）' }}</span>
          </div>
        </div>
      </a-form-item>
    </a-form>
  </div>
  <div class="fm-foot">
    <button class="app-btn ghost fm-test" :disabled="probe.loading" @click="testForm">
      <reload-outlined /> {{ probe.loading ? '测试中…' : '测试连接' }}
    </button>
    <button class="app-btn ghost" @click="formOpen = false">取消</button>
    <button class="app-btn" :disabled="saving" @click="submitForm">
      {{ saving ? '保存中…' : (form.id ? '保存' : '添加') }}
    </button>
  </div>
</a-modal>

<!-- JSON 粘贴导入：Claude/Cursor 的 mcpServers 片段，先预览再一次性导入 -->
<a-modal v-model:open="importOpen" title="粘贴 JSON 导入" :width="640" :footer="null">
  <a-form layout="vertical">
    <a-form-item label="mcpServers 片段" extra="只导入 http(s) 地址型条目；本地进程（command / stdio）型会跳过并说明原因">
      <a-textarea v-model:value="importText" :rows="7"
                  placeholder="{&quot;mcpServers&quot;:{&quot;github&quot;:{&quot;url&quot;:&quot;https://api.githubcopilot.com/mcp/&quot;,&quot;headers&quot;:{&quot;Authorization&quot;:&quot;Bearer xxx&quot;}}}}" />
    </a-form-item>
  </a-form>
  <div class="import-actions">
    <button class="app-btn ghost" :disabled="importBusy" @click="parseImportText">解析预览</button>
  </div>
  <div v-if="importPreview.length" class="import-list">
    <div v-for="it in importPreview" :key="it.key" class="import-item" :class="{ bad: !it.ok }">
      <span class="import-mark">{{ it.ok ? '可导入' : '跳过' }}</span>
      <span class="import-name">{{ it.name || '（未命名）' }}</span>
      <span class="import-reason">{{ it.ok ? it.url : it.reason }}</span>
    </div>
  </div>
  <div v-if="importPreview.length" class="key-modal-foot">
    <button class="app-btn ghost" @click="importOpen = false">取消</button>
    <button class="app-btn" :disabled="importBusy || !importable.length" @click="doImport">
      {{ importBusy ? '导入中…' : `导入 ${importable.length} 个` }}
    </button>
  </div>
</a-modal>

<!-- 导出：纯前端构造 mcpServers JSON；带凭据的服务只列名单、不导出值 -->
<a-modal v-model:open="exportOpen" :footer="null" :width="470"
         wrap-class-name="mcp-form-modal" :body-style="{ padding: '0' }">
  <div class="fm-head">
    <div class="fm-title"><span>导出 MCP 服务</span></div>
    <div class="fm-sub">将把 {{ servers.length }} 个服务导出为 mcpServers JSON（Claude / Cursor 兼容）</div>
  </div>
  <div class="fm-body">
    <div class="export-list">
      <div v-for="s in servers" :key="s.id" class="export-row">
        <database-outlined />
        <span class="nm" :title="s.name">{{ s.name }}</span>
        <span v-if="s.hasHeaders" class="tag-cred">含凭据，导入后需重填</span>
        <span v-else-if="isPlatform(s)" class="tag-plat">平台服务</span>
      </div>
    </div>
    <div v-if="exportWithHeaders.length" class="export-warn">
      <warning-outlined />
      <span>请求头的值不会导出：带凭据的服务导入后需重新填写请求头。</span>
    </div>
  </div>
  <div class="fm-foot">
    <button class="app-btn ghost" @click="exportOpen = false">取消</button>
    <button class="app-btn" @click="confirmExport"><download-outlined /> 导出全部</button>
  </div>
</a-modal>

<McpInvokeModal v-model:open="invokeOpen" :server="invokeServer" :tool="invokeTool" @executed="onInvoked" />
<McpStatsDrawer v-model:open="statsOpen" :stats="stats" :loading="statsLoading" :labels="toolLabels" />
</template>

<script setup>
import { inject, reactive } from 'vue'
import {
  DeleteOutlined, DownloadOutlined, ReloadOutlined, DownOutlined, WarningOutlined, DatabaseOutlined,
  EyeOutlined, EyeInvisibleOutlined
} from '@ant-design/icons-vue'
import McpInvokeModal from '../../components/McpInvokeModal.vue'
import McpStatsDrawer from '../../components/McpStatsDrawer.vue'

// 添加/编辑、JSON 导入、导出三个弹窗 + 试调用/统计两个组件（从 McpPanel.vue 抽出）。
// 只做渲染；表单与导入导出逻辑在 useMcpForm / useMcpTransfer。
const {
  formOpen, form, formSub, nameError, autoTypeHint,
  onUrlBlur, pickType, authOpen, savedHeaderKeys, clearHeaders,
  removedKeys, toggleRemovedKey, headerRows, addHeaderRow, probe,
  testForm, saving, submitForm, importOpen, importText, openImport,
  parseImportText, importBusy, importPreview, importable, doImport,
  exportOpen, servers, exportWithHeaders, isPlatform, confirmExport,
  invokeOpen, invokeServer, invokeTool, onInvoked, statsOpen,
  stats, statsLoading, toolLabels
} = inject('mcpCtx')

// 请求头值的明文显示状态：按行对象记录，删行不会错位；纯展示，不进提交载荷
const revealed = reactive(new Set())
const toggleReveal = row => {
  if (revealed.has(row)) revealed.delete(row)
  else revealed.add(row)
}
</script>

<style scoped src="./McpPanel.css"></style>
