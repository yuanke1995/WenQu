<template>
  <div class="akp">
    <!-- 工具栏：搜索 + 概览统计 + 主操作 -->
    <div class="key-bar">
      <div class="key-bar-left">
        <a-input v-model:value="keyKeyword" placeholder="搜索名称 / Key 前缀" allow-clear size="small" class="res-search">
          <template #prefix><search-outlined class="res-search-ic" /></template>
        </a-input>
        <span class="key-stat">
          共 <b>{{ keys.length }}</b> 个 Key · 生效中 <b>{{ activeKeyCount }}</b>
          <span v-if="lastUsedKey" class="key-dim">· 最近使用 {{ fmtTs(lastUsedKey.lastUsedAt) }}</span>
        </span>
      </div>
      <div class="key-bar-actions">
        <a-tooltip title="刷新列表">
          <button class="app-icon-btn" aria-label="刷新 Key 列表" :disabled="keysLoading" @click="refreshAll"><reload-outlined /></button>
        </a-tooltip>
        <button class="app-btn small" @click="openCreateKey">＋ 创建 API Key</button>
      </div>
    </div>

    <!-- 接入漏斗（B5）：签发之后到底有没有被用起来、卡在哪一步。
         数据来自后端 v1 调用台账（按日聚合 + 现场归因），这里只负责展示，不另算口径。 -->
    <div v-if="keys.length && funnel" class="key-funnel">
      <div class="kf-head">
        <span class="kf-title">接入情况</span>
        <span class="key-dim">近 {{ funnel.days }} 天</span>
        <span class="kf-kpi"><b>{{ funnel.calls.total }}</b> 次调用</span>
        <span class="kf-kpi">成功率 <b :class="{ 'kf-bad-text': funnel.calls.successRate !== null && funnel.calls.successRate < 0.9 }">
          {{ fmtPct(funnel.calls.successRate) }}</b></span>
        <span class="kf-kpi" title="窗口内签发的 Key 中，至少成功调用过一次的占比">首调率
          <b>{{ fmtPct(funnel.keySummary.firstCallRate) }}</b></span>
        <span class="kf-kpi" title="签发满 7 天的 Key 中，第 7–13 天仍在成功调用的占比">7 日留存
          <b>{{ fmtPct(funnel.keySummary.retentionRate) }}</b></span>
        <button class="kf-toggle" @click="funnelOpen = !funnelOpen">
          {{ funnelOpen ? '收起' : '详情' }}
        </button>
      </div>

      <!-- 趋势：一根柱一天，实色=成功、浅色=失败；没调用的日子留空，一眼能看出「哪天才开始真的接上」 -->
      <div v-if="funnelBars.length" class="kf-trend" :title="funnel.since + ' 起逐日调用'">
        <span v-for="b in funnelBars" :key="b.date" class="kf-bar-wrap" :title="b.title">
          <span v-if="b.empty" class="kf-bar-empty"></span>
          <template v-else>
            <span class="kf-bar-bad" :style="{ height: b.badH + 'px' }"></span>
            <span class="kf-bar-ok" :style="{ height: b.okH + 'px' }"></span>
          </template>
        </span>
      </div>

      <div v-if="funnelOpen" class="kf-body">
        <div class="kf-col">
          <div class="kf-col-title">失败原因 <span class="key-dim">（按次数排序，前三条基本就是接入方卡住的地方）</span></div>
          <div v-if="!funnel.reasons.length" class="kf-empty-line">窗口内没有失败调用。</div>
          <div v-for="r in funnel.reasons.slice(0, 6)" :key="r.reason" class="kf-row">
            <div class="kf-row-head">
              <span class="kf-row-label">{{ r.label }}</span>
              <span class="kf-row-calls">{{ r.calls }} 次 · {{ fmtPct(r.share) }}</span>
            </div>
            <div v-if="r.action" class="kf-row-hint">{{ r.action }}</div>
          </div>
        </div>
        <div class="kf-col">
          <div class="kf-col-title">端点热度 <span class="key-dim">（按契约模板聚合，不同 runId 不会拆成多行）</span></div>
          <div v-if="!funnel.endpoints.length" class="kf-empty-line">窗口内没有调用。</div>
          <div v-for="e in funnel.endpoints.slice(0, 8)" :key="e.endpoint" class="kf-row kf-row--ep">
            <code class="kf-ep">{{ e.endpoint }}</code>
            <span class="kf-row-calls">{{ e.calls }} 次<span v-if="e.calls - e.ok > 0" class="kf-bad"> · 失败 {{ e.calls - e.ok }}</span></span>
          </div>
        </div>
      </div>
    </div>

    <!-- 空态：没有 Key 时给引导；有 Key 但搜索无匹配时提示清除搜索 -->
    <div v-if="!keys.length" class="key-empty">
      <div class="key-empty-title">还没有 API Key</div>
      <div class="key-empty-desc">
        创建后，外部系统在请求头带 <code>X-Api-Key</code> 即可调用问答接口，无需平台 token。
      </div>
      <button class="app-btn small" @click="openCreateKey">创建第一个 API Key</button>
    </div>
    <div v-else-if="!filteredKeys.length" class="key-empty">
      <div class="key-empty-title">没有匹配的 Key</div>
      <div class="key-empty-desc">没有名称或前缀包含「{{ keyKeyword }}」的 Key。</div>
      <button class="app-btn ghost small" @click="keyKeyword = ''">清除搜索</button>
    </div>

    <a-table v-else :data-source="filteredKeys" :columns="keyCols" size="small" row-key="id"
             :pagination="false" table-layout="fixed" :scroll="{ x: 1010 }">
      <template #bodyCell="{ column, record }">
        <template v-if="column.key === 'name'">
          <span class="key-name-wrap">
            <span class="key-name">{{ record.name || '未命名' }}</span>
            <span v-if="record.expired" class="app-pill err key-tag">已过期</span>
          </span>
        </template>
        <template v-else-if="column.key === 'prefix'">
          <span class="key-cell">
            <code class="key-prefix" :class="{ plain: !!revealed[record.id] }"
                  :title="revealed[record.id] || ''">{{ revealed[record.id] || (record.keyPrefix + '••••••••') }}</code>
            <button class="key-mini" :disabled="revealingId === record.id"
                    :title="revealed[record.id] ? '隐藏明文' : '显示明文'" @click="toggleReveal(record)">
              <eye-invisible-outlined v-if="revealed[record.id]" /><eye-outlined v-else />
            </button>
            <button class="key-mini" :disabled="revealingId === record.id" title="复制明文" @click="copyKey(record)">
              <check-outlined v-if="copiedKeyId === record.id" class="key-copy-ok" /><copy-outlined v-else />
            </button>
          </span>
        </template>
        <template v-else-if="column.key === 'status'">
          <a-tooltip :title="record.expired ? '已过期，不可启用' : (record.disabled ? '已停用，点击启用' : '生效中，点击停用')">
            <a-switch size="small" :checked="!record.disabled" :disabled="!!record.expired"
                      :loading="keyTogglingId === record.id" @change="toggleKey(record)" />
          </a-tooltip>
        </template>
        <template v-else-if="column.key === 'mcp'">
          <a-tooltip :title="record.mcpEnabled ? '可访问平台级 MCP 入口 /ai/mcp' : '未授权 MCP 入口（点击授权）'">
            <a-switch size="small" :checked="!!record.mcpEnabled"
                      :loading="keyMcpTogglingId === record.id" @change="toggleKeyMcp(record)" />
          </a-tooltip>
        </template>
        <template v-else-if="column.key === 'scopes'">
          <a-tooltip :title="'能力范围：' + scopeNames(record.scopes).join(' / ')">
            <span class="key-dim">{{ isDefaultScopes(record.scopes) ? '默认' : scopeNames(record.scopes).length + ' 项' }}</span>
          </a-tooltip>
        </template>
        <template v-else-if="column.key === 'lastUsed'">
          <span :class="{ 'key-dim': !record.lastUsedAt }">{{ record.lastUsedAt ? fmtTs(record.lastUsedAt) : '从未使用' }}</span>
        </template>
        <template v-else-if="column.key === 'usage30d'">
          <span class="key-dim" :title="'近 30 天：' + (record.usage30dCalls || 0) + ' 次调用 / ' + (record.usage30dTokens || 0) + ' tokens（含 OpenAI 兼容端点）'">
            {{ (record.usage30dCalls || 0) }} 次 · {{ fmtTokens(record.usage30dTokens || 0) }}
          </span>
          <!-- 这把 Key 在窗口内有失败调用时单独标出来：看板上「整体成功率」不痛不痒，
               真正会出事的是「某一把 Key 一直在 403」 -->
          <span v-if="keyFailed(record.id)" class="kf-bad"
                :title="'近 ' + (funnel?.days || 30) + ' 天有 ' + keyFailed(record.id) + ' 次失败（含未带凭据/缺 scope 等，见上方「接入情况 → 失败原因」'">
            · 失败 {{ keyFailed(record.id) }}
          </span>
        </template>
        <template v-else-if="column.key === 'created'">
          <span class="key-dim">{{ fmtDate(record.createTime) }}</span>
        </template>
        <template v-else-if="column.key === 'expire'">
          <span class="key-dim">{{ record.expireAt ? fmtDate(record.expireAt) : '长期' }}</span>
        </template>
        <template v-else-if="column.key === 'act'">
          <button class="app-link-btn" @click="openQuota(record)">配额</button>
          <button class="app-link-btn" @click="openEditKey(record)">编辑</button>
          <a-popconfirm title="轮换后旧明文立即失效，调用方须更新 Key。确认轮换？" ok-text="轮换" cancel-text="取消" @confirm="rotateKey(record)">
            <button class="app-link-btn" :disabled="rotatingId === record.id">{{ rotatingId === record.id ? '轮换中…' : '轮换' }}</button>
          </a-popconfirm>
          <a-popconfirm title="删除该 Key？调用方将立即失效" ok-text="删除" cancel-text="取消" @confirm="delKey(record.id)">
            <button class="app-link-btn danger">删除</button>
          </a-popconfirm>
        </template>
      </template>
    </a-table>
    <!-- 如何使用：拿到 Key 之后怎么调，比堆一段说明文字有用 -->
    <div class="key-usage">
      <div class="fold-head" @click="usageOpen = !usageOpen">
        <span class="fold-caret">{{ usageOpen ? '▾' : '▸' }}</span> 如何使用
        <span class="key-dim">（调用方式与权限边界）</span>
        <a class="fold-head-link" @click.stop="router.push('/docs')">完整对接文档 →</a>
      </div>
      <div v-if="usageOpen" class="key-usage-body">
        <div class="key-usage-label">调用问答接口（curl 示例）</div>
        <div class="key-code">
          <code>{{ curlSample }}</code>
          <button class="key-copy" :title="copiedSample === 'curl' ? '已复制' : '复制'"
                  @click="copySample('curl', curlSample)">
            <check-outlined v-if="copiedSample === 'curl'" class="key-copy-ok" /><copy-outlined v-else />
          </button>
        </div>
        <ul class="key-usage-list">
          <li><code>X-Api-Key: sk-…</code> 作为访问凭据，无需平台登录令牌</li>
          <li>Key 恒以<b>签发人本人</b>的身份发问：开放的是你自己的智能体、知识库与额度，不存在指定别人</li>
          <li>明文在服务端加密保管：列表点「眼睛」随时回显、点「复制」直接拷贝；怀疑泄露就停用重签</li>
          <li>权限仅限问答链路（问答 / 会话 / 反馈 / 引用溯源 / 附件上传等）：白名单之外对 Key 一律 403，
            改密、技能与 MCP 配置、共享管理、删会话这些端点都不从 Key 走</li>
          <li>问的是哪一个智能体，由请求体里的 <code>agentId</code> 决定（不传则用代表账号的默认助手）；
            可用清单用 <code>GET /api/ai/agent/available</code> 拉</li>
          <li>打开「MCP」开关后，该 Key 还可作为平台级 MCP 入口 <code>/ai/mcp</code> 的凭据
            （请求头带 <code>Authorization: Bearer sk-…</code>），供 Claude / Cursor 等客户端调用：检索知识库、提问、列出可见库与智能体</li>
          <li>不再使用建议「停用」而非删除：停用可保留审计线索，删除记录即消失</li>
        </ul>

        <!-- 平台级 MCP 接入点：开关只是授权，这里给的是"粘上就能用"的地址与配置 -->
        <div class="mcp-entry">
          <div class="key-usage-label">MCP 接入点（平台级 · 一个地址调用整套能力）</div>
          <div class="key-code">
            <code>{{ mcpPlatformUrl }}</code>
            <button class="key-copy" :title="copiedSample === 'mcpUrl' ? '已复制' : '复制'"
                    @click="copySample('mcpUrl', mcpPlatformUrl)">
              <check-outlined v-if="copiedSample === 'mcpUrl'" class="key-copy-ok" /><copy-outlined v-else />
            </button>
          </div>
          <div class="key-usage-label">mcp.json（粘贴到 Cursor 的 .cursor/mcp.json 或 Claude Desktop 配置）</div>
          <div class="key-code">
            <pre class="key-code-pre">{{ mcpPlatformJson }}</pre>
            <button class="key-copy" :title="copiedSample === 'mcpJson' ? '已复制' : '复制'"
                    @click="copySample('mcpJson', mcpPlatformJson)">
              <check-outlined v-if="copiedSample === 'mcpJson'" class="key-copy-ok" /><copy-outlined v-else />
            </button>
          </div>
          <ul class="key-usage-list">
            <li>需要<strong>该 Key 打开上方「MCP」开关</strong>，且管理员在「系统设置 → MCP 服务（双向）」开启「对外提供 MCP 端点」——总开关同时约束平台级入口与每个智能体自己的端点</li>
            <li>对外域名访问（不是 localhost）时，还须把前端域名填进「MCP 服务（双向）→ 允许的 Origin」，否则浏览器型客户端会被 403 拒绝（Claude / Cursor 这类本地进程客户端不带 Origin，不受影响）</li>
            <li>可见范围与 Key 创建者在网页上看到的完全一致</li>
            <li>想让某一个智能体单独对外，改用它的「公开发布 → MCP 端点」标签页，那是另一个地址（<code>/ai/mcp/{token}</code>），凭据是分享 token 而不是 Key</li>
          </ul>
        </div>
      </div>
    </div>

    <!-- MCP 调用审计（仅管理员）：入站=外部客户端调平台端点，出站=平台调用户接入的外部工具 -->
    <div v-if="isAdmin" class="key-usage">
      <div class="fold-head" @click="toggleAudit">
        <span class="fold-caret">{{ auditOpen ? '▾' : '▸' }}</span> MCP 调用审计
        <span class="key-dim">（入站：外部客户端调用平台能力；出站：模型调用你接入的外部工具）</span>
      </div>
      <div v-if="auditOpen" class="key-usage-body">
        <div class="audit-summary">
          <template v-if="auditSummary">
            <span>累计调用 <b>{{ auditSummary.total }}</b></span>
            <span>成功 <b class="ok">{{ auditSummary.success }}</b></span>
            <span>失败 <b class="bad">{{ auditSummary.failed }}</b></span>
            <span v-if="auditTopTool">最常调用 <b>{{ auditTopTool.toolName }}</b>（{{ auditTopTool.cnt }} 次）</span>
          </template>
          <span v-else class="key-dim">暂无汇总</span>
        </div>
        <div class="audit-filter">
          <a-select v-model:value="auditFilter.channel" size="small" style="width: 130px"
                    allow-clear placeholder="全部渠道" @change="loadAudit(true)">
            <a-select-option value="agent">智能体端点</a-select-option>
            <a-select-option value="platform">平台级入口</a-select-option>
            <a-select-option value="outbound">出站（外部工具）</a-select-option>
          </a-select>
          <a-select v-model:value="auditFilter.success" size="small" style="width: 100px"
                    allow-clear placeholder="全部结果" @change="loadAudit(true)">
            <a-select-option :value="1">成功</a-select-option>
            <a-select-option :value="0">失败</a-select-option>
          </a-select>
          <a-input v-model:value="auditFilter.tool" size="small" style="width: 180px"
                   placeholder="工具名（模糊）" allow-clear @press-enter="loadAudit(true)" />
          <button class="app-btn small" :disabled="auditLoading" @click="loadAudit(true)">查询</button>
          <a-tooltip title="刷新">
            <button class="app-icon-btn" aria-label="刷新审计记录" :disabled="auditLoading" @click="loadAudit(true)">
              <reload-outlined />
            </button>
          </a-tooltip>
        </div>
        <a-table :data-source="auditRows" :columns="auditCols" size="small" row-key="id" :pagination="false"
                 :loading="auditLoading" table-layout="fixed" :scroll="{ x: 908 }">
          <template #bodyCell="{ column, record }">
            <template v-if="column.key === 'time'">
              <span class="key-dim">{{ fmtTs(record.createdAt) }}</span>
            </template>
            <template v-else-if="column.key === 'channel'">
              <span class="audit-chip" :class="record.channel">{{ auditChannelText(record.channel) }}</span>
            </template>
            <template v-else-if="column.key === 'tool'">
              <code class="audit-mono">{{ record.toolName }}</code>
            </template>
            <template v-else-if="column.key === 'cred'">
              <code class="audit-mono">{{ record.credentialRef || '—' }}</code>
            </template>
            <template v-else-if="column.key === 'owner'">{{ record.ownerUid || '—' }}</template>
            <template v-else-if="column.key === 'ip'">{{ record.callerIp || '—' }}</template>
            <template v-else-if="column.key === 'dur'">{{ record.durationMs }}ms</template>
            <template v-else-if="column.key === 'ok'">
              <a-tooltip v-if="!record.success && record.errorMsg" :title="record.errorMsg">
                <span class="audit-chip fail">失败</span>
              </a-tooltip>
              <span v-else class="audit-chip pass">成功</span>
            </template>
          </template>
        </a-table>
        <div class="audit-pager">
          <span class="key-dim">共 {{ auditTotal }} 条</span>
          <a-pagination size="small" :current="auditPage" :page-size="auditSize" :total="auditTotal"
                        :show-size-changer="false" @change="onAuditPage" />
        </div>
      </div>
    </div>

    <!-- 创建弹窗：两步式（表单 → 明文展示，列表眼睛可随时回显） -->
    <a-modal v-model:open="createOpen" :title="createStep === 'form' ? '创建 API Key' : 'Key 已创建'"
             :footer="null" :width="580" :mask-closable="false" @cancel="closeCreateKey">
      <template v-if="createStep === 'form'">
        <a-form layout="vertical">
          <a-form-item label="用途模板">
            <div class="key-tpl-row">
              <button v-for="t in KEY_TEMPLATES" :key="t.key" type="button" class="key-tpl"
                      :class="{ on: createTemplate === t.key }" @click="applyKeyTemplate(t)">
                {{ t.label }}
              </button>
            </div>
            <div class="key-field-hint">{{ currentTemplateHint }}</div>
          </a-form-item>
          <a-form-item label="用途名称" required>
            <a-input v-model:value="createForm.name" placeholder="如：报表系统集成 / 运维脚本 / 定时巡检"
                     :maxlength="200" @press-enter="submitCreateKey" />
          </a-form-item>
          <a-form-item label="有效期">
            <a-radio-group v-model:value="createForm.expireMode" size="small" button-style="solid">
              <a-radio-button value="never">长期有效</a-radio-button>
              <a-radio-button value="30">30 天</a-radio-button>
              <a-radio-button value="90">90 天</a-radio-button>
              <a-radio-button value="custom">自定义</a-radio-button>
            </a-radio-group>
            <a-date-picker v-if="createForm.expireMode === 'custom'" v-model:value="createForm.expireDate"
                           style="margin-top:8px" placeholder="选择到期日期"
                           :disabled-date="d => d && d.valueOf() < Date.now() - 86400000" />
          </a-form-item>
          <a-form-item label="发问身份">
            <div class="key-self-bind"><code>{{ selfUid }}</code>（本人）</div>
            <div class="key-field-hint">
              Key 恒以签发人本人身份发问：开放的是你自己的智能体、知识库与额度，不存在指定别人。
              对接系统要用的 Key，就用对接时归属的那个账号签发。
            </div>
          </a-form-item>
          <a-form-item label="能力范围">
            <a-checkbox-group v-model:value="createForm.scopes" class="key-scope-group">
              <a-checkbox v-for="s in scopeCatalog.all" :key="s" :value="s">{{ SCOPE_LABELS[s] || s }}</a-checkbox>
            </a-checkbox-group>
            <div class="key-field-hint">
              默认开放除「知识库写入」外的全部能力；勾选越少，Key 泄露时的爆炸半径越小。
              「知识库写入」允许外部系统向你的库上传文档，只在确实需要时勾选。
            </div>
          </a-form-item>
        </a-form>
        <div class="key-modal-foot">
          <button class="app-btn ghost" @click="closeCreateKey">取消</button>
          <button class="app-btn" :disabled="keyCreating" @click="submitCreateKey">{{ keyCreating ? '创建中…' : '创建' }}</button>
        </div>
      </template>
      <template v-else>
        <div class="key-done-warn">
          可先复制保存；之后也能随时在列表点「眼睛」回显（明文由服务端加密保管）
        </div>
        <div class="key-done-meta">用途：<b>{{ createdKey.name }}</b></div>
        <div class="key-done-box">
          <code>{{ createdKey.apiKey }}</code>
          <button class="key-copy" :title="copiedKey ? '已复制' : '复制'" @click="copyCreatedKey">
            <check-outlined v-if="copiedKey" class="key-copy-ok" /><copy-outlined v-else />
          </button>
        </div>
        <div class="key-selfcheck">
          <div class="sc-head">
            <b>接入自检</b>
            <span>用刚签出的这把 Key 真实调一次 <code>GET /v1/me</code></span>
            <button class="app-link-btn" :disabled="selfCheck.state === 'loading'"
                    @click="runSelfCheck(createdKey.apiKey)">重新自检</button>
          </div>
          <div v-if="selfCheck.state === 'loading'" class="sc-body">自检中…</div>
          <div v-else-if="selfCheck.state === 'error'" class="sc-body err">
            自检失败：{{ selfCheck.error }}。Key 已创建成功，可复制后手动重试。
          </div>
          <template v-else-if="selfCheck.state === 'ok'">
            <div class="sc-grid">
              <div><span>能力范围</span><b>{{ (selfCheck.data.scopes || []).join(' / ') || '—' }}</b></div>
              <div><span>发问身份</span><b>{{ selfCheck.data.actAs || '—' }}（签发人本人）</b></div>
              <div><span>限流</span><b>{{ selfCheck.data.limits?.enabled ? selfCheck.data.limits.chatPerMinute + ' 次/分（chat 桶）' : '未启用' }}</b></div>
              <div><span>近 30 天</span><b>{{ selfCheck.data.usage30d?.available ? selfCheck.data.usage30d.calls + ' 次 · ' + selfCheck.data.usage30d.tokens + ' tokens' : '暂不可查' }}</b></div>
            </div>
            <div class="sc-hint">已真实通过网关鉴权。限流按平台分桶，不是这把 Key 的独占额度；完整端点清单见 <code>{{ publicUrl('/ai/api/ai/v1/openapi.json') }}</code>。</div>
          </template>
        </div>
        <div class="key-modal-foot">
          <button class="app-btn" @click="closeCreateKey">我已保存，关闭</button>
        </div>
      </template>
    </a-modal>

    <!-- 配额与用量（只读）：与 GET /api/ai/v1/me 的 quotas[] 同口径，数据由后端组装 -->
    <a-modal v-model:open="quotaOpen" title="配额与用量" :footer="null" :width="620">
      <div class="key-quota-head">
        <b>{{ quotaData.name || '未命名' }}</b>
        <code class="key-prefix">{{ quotaData.keyPrefix }}••••••••</code>
      </div>
      <div class="key-field-hint" style="margin-bottom:10px">
        配额主体是这把 Key 自己（<code>api_key:{keyId}</code>），不与你的网页问答或其他 Key 共用额度。
        额度由管理员在「配额与限流」调整，这里只读。
      </div>
      <div v-if="quotaData.rateLimitEnabled === false" class="key-field-hint" style="margin-bottom:10px">
        平台请求限流总闸当前关闭：速率维度不拦，并发 / 挂起维度仍生效。
      </div>
      <a-table :data-source="quotaData.quotas || []" :columns="quotaCols" size="small" row-key="dimension"
               :pagination="false" :loading="quotaLoading" :scroll="{ x: 560 }">
        <template #bodyCell="{ column, record }">
          <template v-if="column.key === 'dimension'">
            <b>{{ dimLabel(record.dimension) }}</b>
            <div class="key-dim audit-mono">{{ record.dimension }}</div>
          </template>
          <template v-else-if="column.key === 'limit'">
            <b>{{ record.limit > 0 ? record.limit : '不限' }}</b>
            <span v-if="record.windowSeconds" class="key-dim"> / {{ record.windowSeconds }}s</span>
          </template>
          <template v-else-if="column.key === 'used'">{{ record.used }} / {{ record.remaining }}</template>
          <template v-else-if="column.key === 'usage'">
            <span class="key-quota-bar" :title="quotaPct(record)"><i :style="{ width: quotaBarWidth(record) }"></i></span>
            <span class="key-dim">{{ quotaPct(record) }}</span>
          </template>
          <template v-else-if="column.key === 'reset'">{{ record.resetAt ? fmtTs(record.resetAt) : '—' }}</template>
          <template v-else-if="column.key === 'source'">{{ sourceLabel(record.source) }}</template>
        </template>
      </a-table>
    </a-modal>

    <!-- 编辑弹窗：名称与有效期都能改（Key 本身与发问身份改不了——恒为签发人本人） -->
    <a-modal v-model:open="editOpen" title="编辑 API Key" :footer="null" :width="460">
      <a-form layout="vertical">
        <a-form-item label="用途名称" required>
          <a-input v-model:value="editForm.name" placeholder="如：报表系统集成"
                   :maxlength="200" @press-enter="submitEditKey" />
        </a-form-item>
        <a-form-item label="有效期">
          <a-radio-group v-model:value="editForm.expireMode" size="small" button-style="solid">
            <a-radio-button value="never">长期有效</a-radio-button>
            <a-radio-button value="30">30 天</a-radio-button>
            <a-radio-button value="90">90 天</a-radio-button>
            <a-radio-button value="custom">选日期</a-radio-button>
          </a-radio-group>
          <a-date-picker v-if="editForm.expireMode === 'custom'" v-model:value="editForm.expireDate"
                         style="margin-top:8px" placeholder="选择到期日期"
                         :disabled-date="d => d && d.valueOf() < Date.now() - 86400000" />
          <div class="key-field-hint">「30 天 / 90 天」从今天起算；到期后该 Key 立即不可调用，改回长期即恢复</div>
        </a-form-item>
        <a-form-item label="能力范围">
          <a-checkbox-group v-model:value="editForm.scopes" class="key-scope-group">
            <a-checkbox v-for="s in scopeCatalog.all" :key="s" :value="s">{{ SCOPE_LABELS[s] || s }}</a-checkbox>
          </a-checkbox-group>
          <div class="key-field-hint">收紧立即生效（下一次调用就被拒绝）；至少保留一项</div>
        </a-form-item>
      </a-form>
      <div class="key-modal-foot">
        <button class="app-btn ghost" @click="editOpen = false">取消</button>
        <button class="app-btn" @click="submitEditKey">保存</button>
      </div>
    </a-modal>
  </div>
</template>

<script setup>
/*
 * API 密钥面板（个人资产）：普通用户与管理员共用同一套规则：
 *   ① 发问身份恒为签发人本人（服务端强制，Key 不存在指定/改绑别人）；
 *   ② 明文由服务端加密保管（JWE），列表「眼睛」随时回显、「复制」直接拷贝；
 *      存量 Key 无密文，眼睛会明确提示重签。
 *   ③ MCP 调用审计：管理视角的折叠块，仅管理员渲染。
 * 列表按归属过滤（谁建归谁）：只返回本人签发的 Key，管理员也没有全量短路，
 * 所以同一份组件不需要分叉，也不需要一列「代表账号」（恒等于本人）。
 */
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { message } from 'ant-design-vue'
import dayjs from 'dayjs'
import { CheckOutlined, CopyOutlined, EyeInvisibleOutlined, EyeOutlined, ReloadOutlined, SearchOutlined } from '@ant-design/icons-vue'
import { listApiKeys, getApiKeyQuota, createApiKey, setApiKeyDisabled, setApiKeyMcp, deleteApiKey,
         updateApiKey, revealApiKey, getMcpAuditLogs, getMcpAuditSummary,
         getApiKeyScopes, setApiKeyScopes, rotateApiKey, getApiKeyInsights } from '../api'
import { authUser } from '../utils/auth'
import { writeClipboard } from '../utils/clipboard'
import { publicUrl } from '../utils/publicUrl'
import { FUNNEL_DAYS, fmtPct, buildFunnelBars, KEY_COLS as keyCols, AUDIT_COLS as auditCols,
         SCOPE_LABELS, KEY_TEMPLATES, scopeNamesOf, fmtTs, fmtTokens, fmtDate, expirePayload } from './apikeys/keyFormat.js'

const keys = ref([])
const keysLoading = ref(false)

// ==================== 接入漏斗（B5） ====================
// 口径全部在后端 OpenApiFunnelService：签发量/首调率/留存的分母写在那里，前端只做展示，
// 免得同一个比率在两端各算一遍、迟早对不上。
const funnel = ref(null)
const funnelOpen = ref(false)
const loadInsights = async () => {
  try {
    const r = await getApiKeyInsights(FUNNEL_DAYS)
    if (r.success && r.data) funnel.value = r.data
  } catch (e) { /* 看板是增强信息：拉取失败不挡 Key 列表，也不弹错 */ }
}
/** 该 Key 窗口内的失败次数（0 不显示）：逐把 Key 看比看整体成功率更能定位问题 */
const keyFailed = id => {
  const row = funnel.value?.perKey?.[id]
  return row && row.failed > 0 ? row.failed : 0
}
/**
 * 趋势柱：一天一根，成功在下、失败在上（堆叠顺序与视觉一致）。
 * 高度按窗口内单日最大值归一，不写死固定高度——月初只有 1 次调用时也能看出「那天开始接上了」。
 */
const funnelBars = computed(() => buildFunnelBars(funnel.value?.daily || []))
// 列宽只能走 :columns + table-layout="fixed"：写成 <a-table-column width="..."> 不进 colgroup，
// 浏览器按内容排宽——点「眼睛」回显 48 字明文时 Key 列被撑到 500px，其余列挤成竖排两行字，行高翻三倍。
// scroll.x 必须 ≥ 固定列宽总和（850）+ 名称列保底（96）：定宽列之和超过 scroll.x 时，
// fixed 布局会把没写宽度的名称列压成 0px（列整个消失），滚动条行程也对不上实际内容宽。
// 列宽按内容实测收紧（Key 密文态约 200px）：留太宽会在 Key 列里空出一大片，
// 总宽超过卡片宽度还会平白多出横向滚动条。
// 「代表账号」列不展示：服务端把 actAsUid 恒写成签发人，列表又只返回本人建的 Key，每行都是同一个 uid。
const keyKeyword = ref('')
const keyTogglingId = ref('')
const keyMcpTogglingId = ref('')
const keyCreating = ref(false)
const usageOpen = ref(false)
const copiedSample = ref('')
const copiedKey = ref(false)

// ==================== 能力范围（scope） ====================
// 名册由后端下发（GET /api-key/scopes）：合法值与默认集以后端为唯一真源，前端不硬编码名单。
// scope 只约束 API Key 通道（登录态不受约束）；默认集=除「知识库写入」外全部，写库需显式勾选。
const scopeCatalog = ref({ all: [], default: [] })
const createTemplate = ref('')
const currentTemplateHint = computed(() =>
  (KEY_TEMPLATES.find(t => t.key === createTemplate.value)?.hint)
  || '按用途选一个模板自动预选能力范围；选完仍可逐项调整。')
const applyKeyTemplate = t => {
  createTemplate.value = t.key
  createForm.value.scopes = t.scopes ? [...t.scopes] : [...(scopeCatalog.value.default || [])]
  // 只在名称还空着 / 仍是上一个模板预填名时覆盖，不抢用户已经手改的名字
  if (!createForm.value.name.trim() || KEY_TEMPLATES.some(x => x.name === createForm.value.name)) {
    createForm.value.name = t.name
  }
}
const scopeNames = list => scopeNamesOf(list, scopeCatalog.value.default)
const isDefaultScopes = list => {
  const d = scopeCatalog.value.default
  if (!d.length) return true
  const cur = list || d
  return cur.length === d.length && d.every(s => cur.includes(s))
}
const loadScopeCatalog = async () => {
  try {
    const r = await getApiKeyScopes()
    if (r.success && r.data) scopeCatalog.value = r.data
  } catch (e) { /* 名册拉取失败不挡列表；弹窗里勾选项为空时用户仍可保存（后端按默认集处理） */ }
}

/** 管理员判据与 /auth/me 缓存同源（ensureAuth 在路由进入前已拉好）——只管审计折叠块的显隐 */
const isAdmin = computed(() => Boolean(authUser.value && authUser.value.admin))
const selfUid = computed(() => (authUser.value && authUser.value.user) || '')
const router = useRouter()

/** 明文回显：id → 明文（点眼睛拉一次后记忆，再点隐藏只藏显示不动请求）；revealingId 是请求中的行 */
const revealed = ref({})
/** 点复制取到的明文：只缓存不显示——行不会被 48 字明文撑开换行，再点一次还能同步写剪贴板（保住用户手势） */
const plainCache = ref({})
const revealingId = ref('')
const copiedKeyId = ref('')
const fetchPlain = async rec => {
  revealingId.value = rec.id
  try {
    const r = await revealApiKey(rec.id)
    if (r.success && r.data?.apiKey) return r.data.apiKey
    message.error(r.msg || '明文回显失败')
    return ''
  } catch (e) {
    message.error(e.message || '明文回显失败')
    return ''
  } finally { revealingId.value = '' }
}
const ensureRevealed = async rec => {
  if (revealed.value[rec.id]) return revealed.value[rec.id]
  const plain = await fetchPlain(rec)
  if (plain) revealed.value = { ...revealed.value, [rec.id]: plain }
  return plain
}
const toggleReveal = async rec => {
  if (revealed.value[rec.id]) {
    const next = { ...revealed.value }
    delete next[rec.id]
    revealed.value = next
    return
  }
  await ensureRevealed(rec)
}
const copyKey = rec => {
  // 明文已在手时同步发起写入：await 过一轮网络就把用户手势丢了，Safari 那类浏览器会直接拒绝剪贴板写入
  const cached = revealed.value[rec.id] || plainCache.value[rec.id]
  if (cached) return writePlain(rec, cached, true)
  fetchPlain(rec).then(plain => {
    if (!plain) return
    plainCache.value = { ...plainCache.value, [rec.id]: plain }
    writePlain(rec, plain, false)
  })
}
const writePlain = async (rec, plain, hadPlain) => {
  const ok = await writeClipboard(plain)
  copiedKeyId.value = ok ? rec.id : ''
  if (!ok) message.warning(hadPlain ? '复制失败：请检查浏览器的剪贴板权限' : '明文已取出，再点一次复制图标')
}

const activeKeyCount = computed(() => keys.value.filter(k => !k.disabled && !k.expired).length)
const filteredKeys = computed(() => {
  const kw = keyKeyword.value.trim().toLowerCase()
  if (!kw) return keys.value
  return keys.value.filter(k =>
    String(k.name || '').toLowerCase().includes(kw) || String(k.keyPrefix || '').toLowerCase().includes(kw))
})
const lastUsedKey = computed(() => keys.value
    .filter(k => k.lastUsedAt)
    .sort((a, b) => String(b.lastUsedAt).localeCompare(String(a.lastUsedAt)))[0] || null)
const loadKeys = async () => {
  keysLoading.value = true
  try {
    const r = await listApiKeys()
    if (r.success && Array.isArray(r.data)) keys.value = r.data
  } catch (e) { /* 拉取失败不打扰，保留上次列表 */ }
  finally { keysLoading.value = false }
}
/** 工具栏刷新：列表与漏斗一起拉（一个是凭据清单，一个是凭据的使用情况，只刷一半会显示矛盾的数据） */
const refreshAll = () => { loadKeys(); loadInsights() }
/** 示例随第一个 Key 的前缀变化，让用户一眼看到"在哪儿带" */
const curlSample = computed(() => {
  const k = keys.value[0]?.keyPrefix || 'sk-你的Key'
  return `curl -X POST http://<你的服务地址>/ai/api/ai/chat \\
  -H "Content-Type: application/json" \\
  -H "X-Api-Key: ${k}..." \\
  -d '{"question":"如何创建评分组件？","agentId":"<智能体id>"}'`
})

/**
 * 平台级 MCP 接入点。基址走 publicUrl（本地连线上后端时按 VITE_PROXY_TARGET 推导服务器地址）：
 * 本地起 web 调试时地址也要能被外部客户端真实访问，不能固化成 vite 的 5800。
 *
 * 凭据头用真 Key 前缀 + "..."：完整明文在列表「眼睛」里随时可回显，这里不可能拿到，
 * 用前缀是为了让粘贴的人一眼知道该换成什么，而不是留一句"你的 Key"让人猜位置。
 */
const mcpPlatformUrl = computed(() => publicUrl('/ai/mcp'))
const mcpPlatformJson = computed(() => {
  const k = keys.value.find(x => !x.disabled && !x.expired)?.keyPrefix || 'sk-你的Key'
  return JSON.stringify({
    mcpServers: {
      wenqu: { url: mcpPlatformUrl.value, headers: { Authorization: `Bearer ${k}...` } }
    }
  }, null, 2)
})
// 创建走两步式弹窗：form（填名称/有效期）→ done（明文展示，之后列表眼睛随时可回显）
const createOpen = ref(false)
const createStep = ref('form')
const createForm = ref({ name: '', expireMode: 'never', expireDate: null, scopes: [] })
const createdKey = ref({ name: '', apiKey: '' })
/**
 * 一键自检：刻意用原生 fetch 而不是项目的 request()——自检要模拟「外部系统只带一把 Key」
 * 的真实调用，不能顺手带上登录 JWT / cookie，否则查到的不是集成方实际会遇到的结果。
 * 也不解包平台 {success,data}：/v1/me 是 v1 契约，直接回对象，错误是 OpenAI 形状。
 */
const selfCheck = ref({ state: 'idle', data: null, error: '' })
const runSelfCheck = async plain => {
  if (!plain) return
  selfCheck.value = { state: 'loading', data: null, error: '' }
  try {
    const res = await fetch(publicUrl('/ai/api/ai/v1/me'), { headers: { 'X-Api-Key': plain } })
    const body = await res.json()
    if (!res.ok) throw new Error(body?.error?.message || ('HTTP ' + res.status))
    selfCheck.value = { state: 'ok', data: body, error: '' }
  } catch (e) {
    selfCheck.value = { state: 'error', data: null, error: e.message || '自检失败' }
  }
}
// ==================== Key 配额与用量（只读） ====================
const quotaOpen = ref(false)
const quotaLoading = ref(false)
const quotaData = ref({})
const quotaCols = [
  { title: '维度', key: 'dimension', width: 170 },
  { title: '上限', key: 'limit', width: 110 },
  { title: '已用 / 剩余', key: 'used', width: 110 },
  { title: '用量', key: 'usage', width: 120 },
  { title: '重置时间', key: 'reset', width: 140 },
  { title: '来源', key: 'source', width: 90 }
]
const QUOTA_DIM_LABELS = {
  'rate.chat': '对话', 'rate.embedding': '向量化', 'rate.retrieval': '知识检索',
  'rate.kbWrite': '知识库写入', 'rate.workflowRun': '工作流触发', 'rate.upload': '上传',
  'concurrency.run': '并发运行', 'concurrency.workflow': '工作流并发', 'suspended.run': '挂起运行'
}
const dimLabel = d => QUOTA_DIM_LABELS[d] || d
const quotaBarWidth = r => (r.limit > 0 ? Math.min(100, Math.round((r.used / r.limit) * 100)) + '%' : '0%')
const quotaPct = r => (r.limit > 0 ? Math.round((r.used / r.limit) * 100) + '%' : '不限')
const QUOTA_SOURCE_LABELS = { platform: '平台默认', tenant: '租户覆盖', subject: '主体覆盖', unavailable: '暂不可查' }
const sourceLabel = s => (s ? QUOTA_SOURCE_LABELS[s] || s : '—')
const openQuota = async rec => {
  quotaData.value = { name: rec.name, keyPrefix: rec.keyPrefix, quotas: [] }
  quotaOpen.value = true
  quotaLoading.value = true
  try {
    const r = await getApiKeyQuota(rec.id)
    if (r.success && r.data) quotaData.value = r.data
    else message.error(r.msg || '配额加载失败')
  } catch (e) { message.error(e.message || '配额加载失败') }
  finally { quotaLoading.value = false }
}
const editOpen = ref(false)
const editForm = ref({ id: '', name: '', expireMode: 'never', expireDate: null, scopes: [] })

const openCreateKey = () => {
  createForm.value = { name: '', expireMode: 'never', expireDate: null, scopes: [...scopeCatalog.value.default] }
  createdKey.value = { name: '', apiKey: '' }
  createTemplate.value = ''
  selfCheck.value = { state: 'idle', data: null, error: '' }
  copiedKey.value = false
  createStep.value = 'form'
  createOpen.value = true
}
const closeCreateKey = () => {
  createOpen.value = false
  if (createStep.value === 'done') loadKeys()
}
const submitCreateKey = async () => {
  // 空名不静默兜底成「未命名 Key」——直接提示，避免签出一堆分不清用途的 Key
  if (!createForm.value.name.trim()) { message.warning('请先填写用途名称'); return }
  if (createForm.value.expireMode === 'custom' && !createForm.value.expireDate) { message.warning('请选择到期日期'); return }
  keyCreating.value = true
  try {
    // 恒绑签发人：不传 actAsUid（传了别人的 uid 后端也会拒）
    const body = { name: createForm.value.name.trim(), expireAt: expirePayload(createForm.value),
                   scopes: createForm.value.scopes }
    const r = await createApiKey(body)
    if (r.success) {
      createdKey.value = { name: r.data?.name || createForm.value.name.trim(), apiKey: r.data?.apiKey || '' }
      createStep.value = 'done'
      copiedKey.value = await writeClipboard(createdKey.value.apiKey)
      // 签出即自检：不等用户点，先证明这把 Key 真能穿过网关（失败也如实显示，不吞）
      runSelfCheck(createdKey.value.apiKey)
    } else message.error(r.msg || '创建失败')
  } catch (e) { message.error(e.message || '创建失败') }
  finally { keyCreating.value = false }
}
const copyCreatedKey = async () => {
  const ok = await writeClipboard(createdKey.value.apiKey)
  copiedKey.value = ok
  if (!ok) message.warning('浏览器未授权剪贴板，请手动选中复制')
}
const copySample = async (k, text) => {
  const ok = await writeClipboard(text)
  copiedSample.value = ok ? k : ''
  if (!ok) message.warning('浏览器未授权剪贴板，请手动选中复制')
}
const openEditKey = rec => {
  // 有效期回填：有到期日 → 「选日期」并显示那一天（已过期的也显示，改到未来或切长期才恢复可用）；无 → 长期有效
  const exp = rec.expireAt ? dayjs(String(rec.expireAt).slice(0, 10)) : null
  editForm.value = { id: rec.id, name: rec.name || '', expireMode: exp ? 'custom' : 'never', expireDate: exp,
                     scopes: [...(rec.scopes || scopeCatalog.value.default)] }
  editOpen.value = true
}
const submitEditKey = async () => {
  const name = editForm.value.name.trim()
  if (!name) { message.warning('名称不能为空'); return }
  if (editForm.value.expireMode === 'custom' && !editForm.value.expireDate) { message.warning('请选择到期日期'); return }
  if (!editForm.value.scopes.length) { message.warning('至少保留一项能力范围'); return }
  try {
    // 发问身份恒为签发人，编辑不涉及（服务端不收也不认）
    const body = { name, expireAt: expirePayload(editForm.value) }
    const r = await updateApiKey(editForm.value.id, body)
    if (!r.success) { message.error(r.msg || '保存失败'); return }
    // scope 独立提交（整组替换）；与当前值一致时跳过一次写库
    const cur = (keys.value.find(k => k.id === editForm.value.id) || {}).scopes || []
    const changed = editForm.value.scopes.length !== cur.length
      || editForm.value.scopes.some(s => !cur.includes(s))
    if (changed) {
      const s = await setApiKeyScopes(editForm.value.id, editForm.value.scopes)
      if (!s.success) { message.error(s.msg || '能力范围保存失败'); return }
    }
    message.success('已保存'); editOpen.value = false; loadKeys()
  } catch (e) { message.error(e.message || '保存失败') }
}

// ==================== 轮换（泄露处置：换明文，不换身份与权限） ====================
const rotatingId = ref('')
const rotateKey = async (rec) => {
  rotatingId.value = rec.id
  try {
    const r = await rotateApiKey(rec.id)
    if (!r.success) { message.error(r.msg || '轮换失败'); return }
    const plain = (r.data && r.data.apiKey) || r.apiKey
    if (plain) {
      revealed.value = { ...revealed.value, [rec.id]: plain }
      plainCache.value = { ...plainCache.value, [rec.id]: plain }
    }
    await loadKeys()
    message.success('已轮换：旧明文立即失效，请复制上方显示的新 Key 给调用方')
  } catch (e) { message.error(e.message || '轮换失败') }
  finally { rotatingId.value = '' }
}

// ==================== 启停 / MCP 授权 / 删除 ====================
const toggleKey = async rec => {
  if (keyTogglingId.value) return
  keyTogglingId.value = rec.id
  try {
    const r = await setApiKeyDisabled(rec.id, !rec.disabled)
    if (r.success) loadKeys()
    else message.error(r.msg || '操作失败')
  } catch (e) { message.error(e.message || '操作失败') }
  finally { keyTogglingId.value = '' }
}
/** MCP 列：授权 / 收回该 Key 访问平台级 MCP 入口（/ai/mcp）的资格（与「停用」是两件事） */
const toggleKeyMcp = async rec => {
  if (keyMcpTogglingId.value) return
  keyMcpTogglingId.value = rec.id
  try {
    const r = await setApiKeyMcp(rec.id, !rec.mcpEnabled)
    if (r.success) loadKeys()
    else message.error(r.msg || '操作失败')
  } catch (e) { message.error(e.message || '操作失败') }
  finally { keyMcpTogglingId.value = '' }
}
const delKey = async id => {
  try {
    const r = await deleteApiKey(id)
    if (r.success) { message.success('已删除'); loadKeys() }
    else message.error(r.msg || '删除失败')
  } catch (e) { message.error(e.message || '删除失败') }
}

// ==================== MCP 调用审计（仅管理员，后端 requireAdmin 兜底） ====================
const auditOpen = ref(false)
const auditLoading = ref(false)
const auditRows = ref([])
const auditTotal = ref(0)
const auditPage = ref(1)
const auditSize = 20
const auditSummary = ref(null)
const auditFilter = ref({ channel: null, success: null, tool: '' })
/** 渠道中文名：入站两类 + 出站（平台调用户接入的外部 MCP 工具） */
const auditChannelText = c =>
  c === 'agent' ? '智能体端点' : (c === 'outbound' ? '出站工具' : (c === 'platform' ? '平台级' : (c || '—')))
const auditTopTool = computed(() => {
  const list = auditSummary.value?.byTool || []
  return list.length ? list[0] : null
})

/** 首次展开时懒加载（带汇总）；resetPage=true 表示筛选变化回第一页 */
const loadAudit = async (resetPage = false) => {
  if (resetPage) auditPage.value = 1
  auditLoading.value = true
  try {
    // 明细与汇总分开请求：任何一个 403/失败都不能连累另一个（Promise.all 会整体 throw）
    const r = await getMcpAuditLogs({ ...auditFilter.value, page: auditPage.value, size: auditSize })
    if (r.success && r.data) {
      auditRows.value = r.data.rows || []
      auditTotal.value = r.data.total || 0
    } else message.error(r.msg || '审计明细加载失败')
    if (!auditSummary.value) {
      const s = await getMcpAuditSummary()
      if (s.success && s.data) auditSummary.value = s.data
    }
  } catch (e) { message.error(e.message || '审计数据加载失败') }
  finally { auditLoading.value = false }
}
const toggleAudit = () => {
  auditOpen.value = !auditOpen.value
  if (auditOpen.value && !auditSummary.value && !auditLoading.value) loadAudit(true)
}
const onAuditPage = p => { auditPage.value = p; loadAudit(false) }

// 面板随页签挂载（v-if 控制），挂载即拉一次最新列表（数据可能在别处改过）与 scope 名册；
// 漏斗跟着列表一起拉：Key 列表是「有哪些凭据」，漏斗是「凭据有没有被用起来」，分开看没意义
onMounted(() => { loadScopeCatalog(); loadKeys(); loadInsights() })
</script>

<style scoped src="./apikeys/ApiKeysPanel.css"></style>
