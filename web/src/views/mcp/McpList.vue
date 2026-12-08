<template>
<!-- 工具调用总开关由管理员在系统设置里控制：没开时连上了也调不动，必须让用户看见 -->
<a-alert v-if="!toolsEnabled" type="warning" show-icon style="margin-bottom:12px"
         message="平台未开启「工具调用」总开关"
         description="服务照常连接与展示，但模型暂时无法调用任何工具（含 MCP 工具）。需管理员在「系统设置 → 工具调用」中开启总开关。" />

<div v-if="loading && !servers.length" class="app-card key-empty">
  <div class="key-dim">加载中…</div>
</div>
<div v-else-if="!servers.length" class="app-card key-empty">
  <div class="key-empty-title">还没有 MCP 服务</div>
  <div class="key-empty-desc">
    接入外部 MCP 服务（如时间工具、内部系统查询），它的工具会自动注册给模型，与内置工具一样可被调用。
  </div>
  <button class="app-btn small" @click="openAdd">添加第一个服务</button>
</div>
<div v-else-if="!filtered.length" class="app-card key-empty">
  <div class="key-empty-title">没有匹配的服务</div>
  <div class="key-empty-desc">没有名称或地址包含「{{ keyword }}」的服务。</div>
  <button class="app-btn ghost small" @click="keyword = ''">清除搜索</button>
</div>

<template v-else>
  <div v-for="s in filtered" :key="s.id" class="app-card mcp-card">
    <div class="mcp-card-top" :class="{ clickable: expandable(s) }"
         :title="expandable(s) ? (expanded === s.id ? '点击收起' : '点击展开') : ''"
         @click="expandable(s) && toggleTools(s)">
      <div class="mcp-card-info">
        <div class="mcp-card-head">
          <a-checkbox v-if="batchMode && !isPlatform(s)" class="mcp-check" :checked="selected.includes(s.id)"
                      @click.stop @change="toggleSelect(s.id)" />
          <span class="mcp-dot" :class="stateCls(s)"></span>
          <span class="mcp-card-name">{{ s.name }}</span>
          <span v-if="isPlatform(s)" class="mcp-pill-platform"
                title="平台内置服务：全员只读可用，地址与工具名由管理员维护">平台</span>
          <span v-if="expandable(s)" class="mcp-chev" :class="{ up: expanded === s.id }" aria-hidden="true">
            <down-outlined />
          </span>
        </div>
        <div class="mcp-card-sub">
          <span class="mcp-state" :class="stateCls(s)" :title="s.state || ''">{{ stateText(s) }}</span>
          <span class="mcp-type-pill">{{ s.type }}</span>
          <span class="mcp-url" :title="s.url">{{ s.url }}</span>
          <code v-for="k in (s.headerKeys || [])" :key="k" class="mcp-hdr-pill" :title="k">{{ k }}</code>
          <span v-if="usageOf(s)" class="mcp-usage" :title="usageTitle(s)">{{ usageOf(s) }}</span>
        </div>
      </div>
      <div class="mcp-card-actions" @click.stop>
        <a-tooltip v-if="canEdit(s)" :title="s.enabled ? '停用后断开连接、不再暴露它的工具' : '启用后自动连接'">
          <a-switch size="small" :checked="!!s.enabled" :loading="togglingId === s.id"
                    @change="v => toggleEnabled(s, v)" />
        </a-tooltip>
        <a-tooltip :title="s.enabled ? '只重连这一个服务（远程抖动/卡连接中/假绿时手动拉一把）' : '启用后再重连'">
          <button class="app-link-btn" :disabled="!s.enabled || !!reconnectingId"
                  @click="reconnectServer(s)">{{ reconnectingId === s.id ? '重连中…' : '重连' }}</button>
        </a-tooltip>
        <button v-if="canEdit(s)" class="app-link-btn" @click="openEdit(s)">编辑</button>
        <a-popconfirm v-if="!isPlatform(s)" title="删除该服务？其工具将不再可用" ok-text="删除" cancel-text="取消" @confirm="removeServer(s)">
          <button class="app-link-btn danger">删除</button>
        </a-popconfirm>
      </div>
    </div>

    <!-- 已连接：展开工具清单（行尾可试调用 / 改名） -->
    <div v-if="expanded === s.id && s.connected" class="mcp-tools">
      <div v-for="t in s.tools" :key="t.name" class="mcp-tool">
        <template v-if="toolEditing === s.id + '|' + t.name">
          <input v-model="toolDraft" class="app-input mcp-tool-name-input" maxlength="16"
                 :placeholder="'留空恢复原名 ' + t.name"
                 @keyup.enter="saveToolLabel(s, t)" @keyup.esc="cancelToolEdit" />
          <button class="app-link-btn" :disabled="toolSaving" @click="saveToolLabel(s, t)">
            {{ toolSaving ? '保存中…' : '保存' }}
          </button>
          <button class="app-link-btn" @click="cancelToolEdit">取消</button>
        </template>
        <template v-else>
          <code class="mcp-tool-label" :class="{ named: t.label && t.label !== t.name }"
                :title="t.name">{{ t.label && t.label !== t.name ? t.label : t.name }}</code>
          <code v-if="t.label && t.label !== t.name" class="mcp-tool-raw" title="工具原名">{{ t.name }}</code>
          <span class="mcp-tool-desc">{{ t.description || '（无描述）' }}</span>
          <span class="mcp-tool-ops">
            <button class="app-link-btn mcp-tool-try" @click.stop="openInvoke(s, t)">试一下</button>
            <button class="app-link-btn mcp-tool-rename" @click.stop="startToolEdit(s, t)">
              {{ t.label && t.label !== t.name ? '改名' : '起中文名' }}
            </button>
          </span>
        </template>
      </div>
      <div v-if="!s.tools.length" class="key-dim">该服务未提供任何工具</div>
    </div>

    <!-- 失败：展开错误详情（人话原因 + 折叠原文/建议 + 手动重连/复测） -->
    <div v-else-if="expanded === s.id && isFailed(s)" class="mcp-fail">
      <div class="mcp-fail-reason">
        <warning-outlined />
        <span>{{ failInfo(s).reason }}</span>
      </div>
      <div class="mcp-fail-fold">
        <button class="mcp-fold-head" type="button" @click="toggleRaw(s.id)">
          <down-outlined :class="{ up: rawOpenId === s.id }" />
          <span>错误原文与排查建议</span>
        </button>
        <div v-if="rawOpenId === s.id" class="mcp-fold-body">
          <div class="mcp-err-code">
            <code>{{ failInfo(s).raw || '（无错误原文）' }}</code>
            <button class="app-link-btn" @click="copyText(failInfo(s).raw)">复制</button>
          </div>
          <ul class="mcp-tips">
            <li v-for="(tip, i) in failInfo(s).tips" :key="i">{{ tip }}</li>
          </ul>
        </div>
      </div>
      <div class="mcp-fail-foot">
        <span class="mcp-retry-hint">失败按 30 秒 → 10 分钟退避重试</span>
        <span class="mcp-fail-ops">
          <button class="app-btn ghost small" :disabled="!s.enabled || !!reconnectingId"
                  @click="reconnectServer(s)">重连</button>
          <button class="app-btn ghost small" :disabled="!!testingId" @click="testFailed(s)">
            {{ testingId === s.id ? '测试中…' : '测试连接' }}
          </button>
        </span>
      </div>
    </div>
  </div>
</template>
</template>

<script setup>
import { inject } from 'vue'
import { DownOutlined, WarningOutlined } from '@ant-design/icons-vue'
// 服务卡片列表（从 McpPanel.vue 抽出）：状态行 + 展开工具清单 / 失败详情。
// 只做渲染；连接与批量在 useMcpServers。
const {
  toolsEnabled, loading, servers, filtered, keyword,
  batchMode, isPlatform, selected, toggleSelect, stateCls,
  stateText, expandable, expanded, toggleTools, canEdit,
  togglingId, toggleEnabled, reconnectingId, reconnectServer, openEdit, openAdd,
  removeServer, isFailed, failInfo, rawOpenId, toggleRaw,
  copyText, testingId, testFailed, usageOf, usageTitle,
  toolEditing, toolDraft, toolSaving, saveToolLabel, cancelToolEdit,
  startToolEdit, openInvoke
} = inject('mcpCtx')
</script>

<style scoped src="./McpPanel.css"></style>
