<template>
<a-modal v-model:open="pubVisible" :width="640" :footer="null" class="ap-pub-modal" destroy-on-close>
      <template #title>
        <div class="pub-title">
          <AgentAvatar :agent="pubAgent" :size="22" />
          <span>公开发布</span>
          <span class="pub-title-sub">{{ pubAgentName || '智能体' }}</span>
        </div>
      </template>

      <!-- 状态卡：发布与否一眼可见，说明只有一句 -->
      <div class="pub-status" :class="pubEnabled ? 'on' : 'off'">
        <div class="pub-status-l">
          <div class="pub-status-t">{{ pubEnabled ? '已发布' : '未发布' }}</div>
          <div class="pub-status-d">
            {{ pubEnabled ? '拿到下方链接的人可免登录与该智能体对话' : '开启后生成一条公开链接；停用时链接保留、立即失效' }}
          </div>
          <!-- 发布出去后唯一能回收的信号：被提问了多少次、最近一次何时（对话内容不对发布者开放） -->
          <div v-if="pubEnabled && pubVisitCount" class="pub-status-stat">
            <history-outlined />
            <span>已被提问 {{ pubVisitCount }} 次<template v-if="pubLastVisitAt"> · 最近 {{ fmtTime(pubLastVisitAt) }}</template></span>
          </div>
        </div>
        <a-switch v-model:checked="pubEnabled" @change="savePublish" />
      </div>

      <!-- 游客能力：模型归属发布者（只能选自己可用的），MCP 端点是分享的附加形态 -->
      <div class="pub-block">
        <div class="pub-block-h">游客能力</div>
        <div class="pub-field" data-fix="pubModelRef">
          <span class="pub-label">对话模型</span>
          <!-- 发布者就是当前登录用户：跟随档位直接点名其个人默认聊天模型 -->
          <ModelSelect v-model="pubModelRef" type="chat" width="100%" inherit-label="跟随发布者个人默认模型"
                       inherit-resolve="personalDefault" @change="savePublish" />
        </div>
        <div class="pub-switch-row">
          <a-switch v-model:checked="pubMcpEnabled" :disabled="!pubEnabled" size="small" @change="savePublish" />
          <div class="pub-switch-t">
            <div class="pub-switch-label">开放 MCP 端点</div>
            <div class="pub-switch-d">开启后同一条链接兼作 MCP 凭据，Claude / Cursor 等客户端可直连，并可挑选对游客开放的 MCP 工具</div>
            <!-- 游客 MCP 授权名单：挂在端点开关之下（从属关系一眼可见），端点关着时不出现。
                 勾选项=智能体配置里实际绑定的 MCP 服务（指定模式列它绑的、
                 跟随全局列全部已启用），与运行期「游客名单 ∩ 智能体具体项选择」的装配口径一致 -->
            <div v-if="pubMcpEnabled && myMcpServerChoices.length" class="pub-mcp-sub">
              <div class="pub-mcp-sub-h">
                <span class="pub-label">游客可用 MCP 工具</span>
                <span class="pub-mcp-sub-act">
                  <button class="app-link-btn" @click="pubGuestMcp = myMcpServerChoices.filter(s => s.connected).map(s => s.name); saveMcpChecks()">全选</button>
                  <button class="app-link-btn" @click="pubGuestMcp = []; saveMcpChecks()">清空</button>
                </span>
              </div>
              <a-checkbox-group v-model:value="pubGuestMcp" class="pub-mcp-checks" @change="saveMcpChecks">
                <a-checkbox v-for="s in myMcpServerChoices" :key="s.name" :value="s.name" :disabled="!s.connected">
                  {{ s.name }}<template v-if="!s.connected">（未连接，暂不可勾）</template>
                </a-checkbox>
              </a-checkbox-group>
              <div class="pub-switch-d">勾选后这些 MCP 服务的工具对访客开放且免逐次审批</div>
              <!-- 档位=禁用是确定翻车：运行期 approvalPolicyAllows 直接不挂 MCP 工具族，游客一个都调不动。
                   只在这种确定场景就地警告，不再无条件念规则 -->
              <div v-if="pubAgentApprovalOff" class="pub-warn">
                <exclamation-circle-outlined />
                <span>该智能体的「工具执行确认」当前是「禁用」：游客一个 MCP 工具都调不动。请到「配置 → 工具执行确认」改成「自动执行」或「执行前确认」</span>
              </div>
            </div>
            <div v-else-if="pubMcpEnabled" class="pub-switch-d" style="margin-top:8px">
              没有可对游客开放的 MCP 工具：该智能体的「MCP 外部工具」为「不使用」或未指定任何服务，或者你名下没有已启用的 MCP 服务
            </div>
          </div>
        </div>
        <div v-if="!pubEnabled" class="pub-warn">
          <exclamation-circle-outlined />
          <span>MCP 端点依赖公开分享，且需管理员在「系统设置 → MCP 服务（双向）」开启「对外提供 MCP 端点」</span>
        </div>
      </div>

      <!-- 游客输入：访客能发什么。默认全关——游客模型由上面那一项选定，看不懂图的模型收到图片
           只会报错或被静默忽略，视觉 token 的成本却记在发布者账上，所以这是「发布者有没有明确同意」
           的问题而不是体验偏好。两个开关分开而不是合成一个：纯文本模型读 PDF 恰恰是最擅长的，
           合成一个会逼发布者做无谓的取舍 -->
      <div class="pub-block">
        <div class="pub-block-h">游客输入</div>
        <div class="pub-switch-row">
          <a-switch v-model:checked="pubGuestImages" :disabled="!pubEnabled" size="small" @change="savePublish" />
          <div class="pub-switch-t">
            <div class="pub-switch-label">允许发图</div>
            <div class="pub-switch-d">访客可粘贴 / 拖入 / 拍照提问；图片压缩到 1280px 后随本轮送出（需模型能看图）</div>
          </div>
        </div>
        <!-- 模型看不懂图时的就地提示：不拦（「跟随个人默认模型」这一档在发布时解析不到具体模型，
             拦了会把正确配置也挡在门外），但要说清楚会发生什么 -->
        <div v-if="pubVisionWarn" class="pub-warn">
          <exclamation-circle-outlined />
          <span v-if="pubVisionWarn === 'model'">当前对话模型不具备图片理解能力，访客发图会被忽略或报错；请换一个支持看图的模型</span>
          <span v-else>对话模型为「跟随发布者个人默认模型」，此处无法判定它能否看图；请确认你的个人默认模型支持图片理解，否则访客发来的图会被忽略</span>
        </div>
        <div class="pub-switch-row">
          <a-switch v-model:checked="pubGuestFiles" :disabled="!pubEnabled" size="small" @change="savePublish" />
          <div class="pub-switch-t">
            <div class="pub-switch-label">允许上传文档附件</div>
            <div class="pub-switch-d">访客可上传 PDF / Word / Excel / 代码等；逐访客隔离落盘，24 小时后自动清理</div>
          </div>
        </div>
        <!-- 调用变量：嵌入页 JS 随轮传业务上下文（如当前用户/单号）。默认关——变量直进模型上下文，
             等于给了宿主页面向提示词塞上下文的通道，发布者显式同意才生效；关闭时传入的变量静默忽略 -->
        <div class="pub-switch-row">
          <a-switch v-model:checked="pubVariables" :disabled="!pubEnabled" size="small" @change="savePublish" />
          <div class="pub-switch-t">
            <div class="pub-switch-label">允许调用变量</div>
            <div class="pub-switch-d">传入的变量注入本轮作答；关闭时忽略</div>
          </div>
        </div>
        <div v-if="!pubEnabled" class="pub-warn">
          <exclamation-circle-outlined />
          <span>这两项依赖公开分享：分享停用后访客入口随之消失</span>
        </div>
      </div>

      <!-- 分发形态：三选一。共享同一个 token，切换不产生新链接 -->
      <div v-if="pubToken && pubEnabled" class="pub-block">
        <div class="pub-block-h">分发方式</div>
        <a-tabs v-model:active-key="pubTab" size="small" class="pub-tabs">
          <a-tab-pane key="link" tab="分享链接">
            <div class="pub-code-box">
              <code class="pub-code">{{ shareUrl }}</code>
              <!-- 按钮浮在代码框内右上角：不独占一列，单行的 URL 不会被挤成两行 -->
              <div class="pub-code-act">
                <a :href="shareUrl" target="_blank" rel="noopener" class="pub-icon-btn" title="在新标签打开" aria-label="打开链接">
                  <export-outlined />
                </a>
                <button class="pub-icon-btn" title="复制链接" aria-label="复制链接"
                        @click="copyText(shareUrl, '链接已复制')"><copy-outlined /></button>
              </div>
            </div>
            <div class="pub-hint">免登录对话；检索按你的可见范围</div>
          </a-tab-pane>

          <a-tab-pane key="iframe" tab="嵌入网页">
            <div class="pub-size-row">
              <label class="pub-size">
                <span>宽</span>
                <a-input-number v-model:value="pubFrameW" :min="280" :max="1200" :step="20" size="small" />
              </label>
              <label class="pub-size">
                <span>高</span>
                <a-input-number v-model:value="pubFrameH" :min="360" :max="1000" :step="20" size="small" />
              </label>
            </div>
            <div class="pub-code-box">
              <pre class="pub-code block">{{ iframeSnippet }}</pre>
              <div class="pub-code-act">
                <button class="pub-icon-btn" title="复制嵌入代码" aria-label="复制嵌入代码"
                        @click="copyText(iframeSnippet, '嵌入代码已复制')"><copy-outlined /></button>
              </div>
            </div>
            <div class="pub-hint">游客不暴露沙盒 / 产物 / MCP / 技能</div>
          </a-tab-pane>

          <a-tab-pane key="mcp" tab="MCP 端点">
            <template v-if="pubMcpEnabled">
              <div class="pub-sub-label">端点地址</div>
              <div class="pub-code-box">
                <code class="pub-code">{{ mcpUrl }}</code>
                <div class="pub-code-act">
                  <button class="pub-icon-btn" title="复制地址" aria-label="复制 MCP 地址"
                          @click="copyText(mcpUrl, 'MCP 地址已复制')"><copy-outlined /></button>
                </div>
              </div>
              <div class="pub-sub-label">mcp.json（Cursor / Claude Desktop）</div>
              <div class="pub-code-box">
                <pre class="pub-code block">{{ mcpJson }}</pre>
                <div class="pub-code-act">
                  <button class="pub-icon-btn" title="复制 mcp.json" aria-label="复制 mcp.json"
                          @click="copyText(mcpJson, 'mcp.json 已复制')"><copy-outlined /></button>
                </div>
              </div>
              <div class="pub-hint">
                粘贴到 Claude Desktop 的 Integrations 或仓库根目录 .cursor/mcp.json。
                地址含凭据等同密钥：撤销分享或关掉上面开关立即失效。外部调用同样受限——沙盒 / 产物 / 个人技能与个人 MCP 不暴露。
              </div>
            </template>
            <div v-else class="pub-placeholder">
              <ApiOutlined />
              <div>尚未开放 MCP 端点</div>
              <div class="pub-hint">打开「游客能力」后给出端点与配置</div>
            </div>
          </a-tab-pane>
        </a-tabs>
      </div>

      <!-- 停用但 token 保留：给出一句说明，替换掉上面的分发区 -->
      <div v-else-if="pubToken && !pubEnabled" class="pub-block">
        <div class="pub-block-h">分发方式</div>
        <div class="pub-placeholder">
          <link-outlined />
          <div>链接已随分享停用而失效</div>
          <div class="pub-hint">重新开启总开关即恢复，链接不变。</div>
        </div>
      </div>

      <div class="pub-foot">
        <a-popconfirm title="撤销后链接立即失效，重新发布会生成新链接，确定撤销？" ok-text="撤销" cancel-text="取消" @confirm="doRevoke">
          <button class="app-link-btn danger" :disabled="!pubToken">撤销分享</button>
        </a-popconfirm>
        <span v-if="pubToken && pubEnabled" class="pub-foot-hint">链接即凭据，请勿公开到不受控的渠道</span>
      </div>
    </a-modal>
</template>

<script setup>
// 公开发布弹窗（/s/{token} 免登录对话 + iframe 嵌入 + MCP 端点）：从 AgentsPage.vue 抽出。
// 状态与动作来自 ../agents/useAgentPublish；本组件只负责这一个弹窗的渲染。
import { inject } from 'vue'
import {
  ExclamationCircleOutlined, HistoryOutlined, CopyOutlined, ExportOutlined, LinkOutlined, ApiOutlined
} from '@ant-design/icons-vue'
import AgentAvatar from '../../components/AgentAvatar.vue'
import ModelSelect from '../../components/ModelSelect.vue'
import { copyText } from '../../utils/clipboard'
import { fmtTime } from '../../agents/agentBasics'

const ctx = inject('agentPageCtx')
const {
  pubVisible, pubAgent, pubAgentName, pubEnabled, pubVisitCount, pubLastVisitAt,
  pubModelRef, pubMcpEnabled, myMcpServerChoices, pubGuestMcp, pubAgentApprovalOff,
  pubGuestImages, pubGuestFiles, pubVariables, pubVisionWarn, pubTab, pubToken,
  pubFrameW, pubFrameH, shareUrl, iframeSnippet, mcpUrl, mcpJson,
  savePublish, saveMcpChecks, doRevoke
} = ctx
</script>

<style scoped src="./AgentsPage.css"></style>
