<template>
<!-- ==================== 直开租户 ==================== -->
<a-modal v-model:open="createOpen" title="直接开通租户" :confirm-loading="saving" @ok="submitCreate">
  <a-form layout="vertical" autocomplete="off">
    <a-form-item label="租户标识" required :help="createIdHint"
                 :validate-status="createIdState === 'taken' || createIdState === 'invalid' ? 'error' : (createIdState === 'ok' ? 'success' : '')">
      <a-input v-model:value="createForm.id" placeholder="如 huazhang" @input="onCreateIdInput" @blur="checkCreateId" />
      <template #extra>2-32 位小写字母、数字、- 或 _；直接作为数据归属标识，开通后不可改。</template>
    </a-form-item>
    <a-form-item label="显示名" required><a-input v-model:value="createForm.name" placeholder="如 华章智造集团" /></a-form-item>
    <div class="tx-two">
      <a-form-item label="套餐">
        <a-select v-model:value="createForm.plan" :options="planOptions" />
      </a-form-item>
      <a-form-item label="企业域名"><a-input v-model:value="createForm.domain" placeholder="company.com" /></a-form-item>
    </div>
    <a-form-item label="联系人"><a-input v-model:value="createForm.contact" /></a-form-item>
    <a-form-item label="备注"><a-textarea v-model:value="createForm.note" :rows="2" placeholder="这个租户是谁、怎么开通的（审计要看）" /></a-form-item>
  </a-form>
</a-modal>

<!-- ==================== 租户详情抽屉 ==================== -->
<a-drawer :open="detailOpen" :title="detail ? detail.name + ' · ' + detail.id : '租户详情'" width="720" @close="detailOpen = false">
  <a-spin :spinning="detailLoading">
    <template v-if="detail">
      <div class="tx-detail-head">
        <span class="tx-avatar">{{ (detail.name || '租').slice(0, 1) }}</span>
        <div>
          <div class="tx-detail-name">{{ detail.name }}</div>
          <div class="tx-sub">{{ detail.id }} · 创建于 {{ fmtDate(detail.createTime) }}</div>
        </div>
        <span class="tx-spacer"></span>
        <a-tag :color="detail.status === 1 ? 'green' : (detail.status === 2 ? 'orange' : 'red')">{{ statusText(detail.status) }}</a-tag>
      </div>

      <div class="tx-detail-kpis">
        <div><b>{{ detail.members }}</b><span>成员</span></div>
        <div><b>{{ detail.knowledgeBases }}</b><span>知识库</span></div>
        <div><b>{{ detail.documents }}</b><span>文档</span></div>
        <div><b>{{ fmtTokens(detail.tokensThisMonth) }}</b><span>本月 Tokens</span></div>
      </div>

      <div class="tx-detail-facts">
        <div><span>套餐</span><b>{{ planLabel(detail.plan) }}</b></div>
        <div><span>套餐上限</span>{{ detail.limits ? detail.limits.monthlyTokens.toLocaleString() + ' tokens / 月 · ' + detail.limits.members + ' 人' : '—' }}</div>
        <div><span>企业域名</span>{{ detail.domain || '未配置' }}</div>
        <div><span>单点登录</span>
          <router-link v-if="detail.ssoRequested" to="/permissions?tab=identity">已申请 · 去配置</router-link>
          <span v-else>未申请</span>
        </div>
        <div><span>联系人</span>{{ detail.contact || '—' }}</div>
        <div><span>最近活跃</span>{{ detail.lastActive ? fmtTime(detail.lastActive) : '暂无用量' }}</div>
        <div><span>品牌</span>{{ detail.brandName || '默认' }}{{ detail.brandColor ? ' · ' + detail.brandColor : '' }}</div>
        <div v-if="detail.archiveTime" class="span2"><span>归档</span>{{ fmtTime(detail.archiveTime) }} · {{ detail.archiveBy || '—' }}</div>
        <div class="span2"><span>备注</span>{{ detail.note || '—' }}</div>
      </div>

      <div class="tx-detail-actions">
        <template v-if="superadmin">
          <a-button v-if="detail.status === 1 && detail.id !== 'default'" @click="onToggleTenant(detail, false)">停用</a-button>
          <a-button v-if="detail.status === 0" @click="onToggleTenant(detail, true)">启用</a-button>
          <a-button @click="openBrand(detail)">编辑品牌</a-button>
          <a-button @click="openPlan(detail)">套餐与域名</a-button>
          <a-button @click="openInventory(detail)">落点清单</a-button>
          <a-popconfirm v-if="detail.status === 2" title="恢复后该租户成员即可重新登录" ok-text="恢复" cancel-text="取消"
                        @confirm="doRestore(detail)">
            <a-button>恢复</a-button>
          </a-popconfirm>
          <a-button v-else-if="detail.id !== 'default'" danger @click="openArchive(detail)">归档</a-button>
        </template>
        <template v-else>
          <a-button @click="openBrand(detail)">编辑品牌</a-button>
        </template>
      </div>
    </template>
  </a-spin>
</a-drawer>

<!-- ==================== 租户品牌（带实时预览） ==================== -->
<a-modal v-model:open="brandOpen" title="租户品牌" :confirm-loading="saving" width="720" @ok="saveBrand">
  <div class="tx-brand-wrap">
    <a-form layout="vertical" autocomplete="off" class="tx-brand-form">
      <a-form-item label="登录页展示名" extra="留空=用租户显示名">
        <a-input v-model:value="brandForm.brandName" :maxlength="100" placeholder="如 北辰科技" />
      </a-form-item>
      <a-form-item label="Logo 地址" extra="相对路径或 https 图片地址；留空=问渠默认标">
        <a-input v-model:value="brandForm.brandLogo" :maxlength="200" placeholder="/ai/images/branding/xxx.png" />
      </a-form-item>
      <a-form-item label="登录页主色" extra="6 位十六进制色值，仅登录页生效">
        <a-input v-model:value="brandForm.brandColor" :maxlength="7" placeholder="#1f8a63" />
      </a-form-item>
      <a-form-item label="登录页副标题">
        <a-input v-model:value="brandForm.loginHint" :maxlength="200" placeholder="留空=答案，自有源头 · Ask the source." />
      </a-form-item>
    </a-form>
    <div class="tx-brand-preview">
      <div class="tx-preview-label">登录页预览</div>
      <div class="tx-preview-card" :style="{ '--pv': brandColorSafe }">
        <div class="tx-preview-brand">
          <img v-if="brandForm.brandLogo && !brandLogoBroken" :src="brandForm.brandLogo" alt="" class="tx-preview-logo" @error="brandLogoBroken = true" />
          <span v-else class="tx-preview-mark">问</span>
          <div>
            <div class="tx-preview-name">{{ brandForm.brandName || detail?.name || '问渠' }}</div>
            <div class="tx-preview-hint">{{ brandForm.loginHint || '答案，自有源头' }}</div>
          </div>
        </div>
        <div class="tx-preview-form">
          <div class="tx-preview-input">登录账号</div>
          <div class="tx-preview-input">密码</div>
          <div class="tx-preview-btn">登录</div>
        </div>
        <div class="tx-preview-alt">还没有独立工作区？申请开通</div>
      </div>
      <div class="form-tip">预览只示意品牌色、名称与标语；实际登录页还会带品牌插图与背景。</div>
    </div>
  </div>
</a-modal>

<!-- ==================== 套餐与域名 ==================== -->
<a-modal v-model:open="planOpen" title="套餐与域名" :confirm-loading="saving" @ok="savePlan">
  <a-form layout="vertical">
    <a-form-item label="套餐" extra="套餐会同步到租户级月 token 配额，展示与拦截使用同一个上限">
      <a-select v-model:value="planForm.plan" :options="planOptions" />
    </a-form-item>
    <a-form-item label="企业域名" extra="用于 SSO 与自动开通白名单；留空=不限定">
      <a-input v-model:value="planForm.domain" :maxlength="190" placeholder="company.com" />
    </a-form-item>
    <div class="tx-plan-preview">
      <div><span>月 Tokens</span><b>{{ currentPlanLimit.monthlyTokens.toLocaleString() }}</b></div>
      <div><span>成员上限</span><b>{{ currentPlanLimit.members }} 人</b></div>
    </div>
  </a-form>
</a-modal>

<!-- ==================== 归档确认 ==================== -->
<a-modal v-model:open="archiveOpen" title="归档租户" :ok-button-props="{ danger: true, disabled: archiveConfirm !== archiveTarget?.id }"
         ok-text="确认归档" cancel-text="取消" :confirm-loading="saving" @ok="doArchive">
  <template v-if="archiveTarget">
    <p class="tx-archive-title">归档「{{ archiveTarget.name }}」</p>
    <div class="tx-archive-consequences">
      <div>· {{ archiveTarget.members }} 名成员<strong>立即无法登录</strong>，会话保留</div>
      <div>· 数据转为只读，可随时导出</div>
      <div>· <strong>不会删除任何数据</strong>，可随时恢复</div>
      <div>· 品牌与邀请链接同时失效</div>
    </div>
    <a-form layout="vertical">
      <a-form-item :label="'输入租户标识 ' + archiveTarget.id + ' 以确认'">
        <a-input v-model:value="archiveConfirm" :placeholder="archiveTarget.id" />
      </a-form-item>
    </a-form>
  </template>
</a-modal>

<!-- ==================== 批准开通 ==================== -->
<a-modal v-model:open="approveOpen" title="批准开通申请" :confirm-loading="saving" ok-text="批准并开通" @ok="submitApprove">
  <a-form layout="vertical" autocomplete="off">
    <a-form-item label="申请机构">
      <span>{{ approving.orgName }} · {{ approving.contactName || '未填联系人' }}（{{ approving.contactEmail }}）</span>
      <div class="form-tip">{{ approving.purpose }}</div>
    </a-form-item>
    <a-form-item label="租户标识" required :help="approveIdHint"
                 :validate-status="approveIdState === 'taken' || approveIdState === 'invalid' ? 'error' : (approveIdState === 'ok' ? 'success' : '')">
      <a-input v-model:value="approveForm.tenantId" placeholder="2-32 位小写字母、数字、- 或 _" @input="onApproveIdInput" @blur="checkApproveId" />
    </a-form-item>
    <div class="form-tip">批准＝开一家新客户：建租户 + 建首位管理员账号（标识「租户-admin」，随机口令只在这次结果里出现一次）。</div>
  </a-form>
</a-modal>

<!-- ==================== 交付凭据 ==================== -->
<a-modal v-model:open="deliveryOpen" title="已开通 · 交付凭据" :footer="null" width="560">
  <a-alert type="warning" show-icon style="margin-bottom:12px"
           message="初始口令只显示这一次，关闭后无法再次查看；可在申请详情里重发或重置。" />
  <div class="tx-delivery">
    <div><span>工作区地址</span><code>{{ loginUrl }}</code><a @click="copyText(loginUrl)">复制</a></div>
    <div><span>租户标识</span><code>{{ delivery.tenantId }}</code><a @click="copyText(delivery.tenantId)">复制</a></div>
    <div><span>管理员账号</span><code>{{ delivery.adminUid }}</code><a @click="copyText(delivery.adminUid)">复制</a></div>
    <div v-if="delivery.password"><span>初始口令</span><code>{{ delivery.password }}</code><a @click="copyText(delivery.password)">复制</a></div>
    <div><span>送达方式</span>
      <b :class="delivery.emailSent ? 'tx-ok' : 'tx-warn'">{{ delivery.emailSent ? '已发送到 ' + delivery.email : '邮件未发出，请手动交付' }}</b>
    </div>
  </div>
  <div class="tx-delivery-actions">
    <a-button type="primary" @click="copyText(deliveryText)">复制全部</a-button>
    <a-button @click="downloadDelivery">下载凭据</a-button>
    <a-button @click="resendDelivery({ id: delivery.requestId }, false)" :loading="deliveryBusy">重发邮件</a-button>
    <a-button danger ghost @click="resetDelivery({ id: delivery.requestId })" :loading="deliveryBusy">重置口令</a-button>
    <span class="tx-spacer"></span>
    <a-button @click="deliveryOpen = false">完成</a-button>
  </div>
  <div class="form-tip" style="margin-top:8px">{{ delivery.note }}</div>
</a-modal>

<!-- ==================== 驳回 ==================== -->
<a-modal v-model:open="rejectOpen" title="驳回开通申请" :confirm-loading="saving" @ok="submitReject">
  <a-form layout="vertical">
    <a-form-item label="驳回说明" extra="会展示在申请人的进度页，并随结果邮件发送">
      <a-textarea v-model:value="rejectForm.note" :rows="3" placeholder="如：主体资料不全，请补充营业执照后重新提交" />
    </a-form-item>
  </a-form>
</a-modal>

<!-- ==================== 落点清单 ==================== -->
<a-drawer :open="inventoryOpen" :title="`落点清单 — ${inventoryTenant ? inventoryTenant.name : ''}`"
          width="680" @close="inventoryOpen = false">
  <a-spin :spinning="invLoading">
    <template v-if="inventory">
      <div class="inv-overview">
        <div class="inv-cell"><div class="stat-num">{{ inventory.members.length }}</div><div class="stat-label">成员</div></div>
        <div class="inv-cell"><div class="stat-num">{{ inventory.kbCount ?? '—' }}</div><div class="stat-label">知识库</div></div>
        <div class="inv-cell"><div class="stat-num">{{ inventory.rows }}</div><div class="stat-label">库内行数</div></div>
        <div class="inv-cell"><div class="stat-num">{{ fmtBytes(inventory.filesBytes) }}</div><div class="stat-label">磁盘占用</div></div>
        <div class="inv-cell" v-if="inventory.filesMissing"><div class="stat-num" style="color:#d4380d">{{ inventory.filesMissing }}</div><div class="stat-label">目录缺失</div></div>
      </div>
      <a-divider orientation="left" class="inv-divider">库内落点（{{ inventory.tables.length }} 张表）</a-divider>
      <div class="inv-tables">
        <div v-for="t in inventory.tables" :key="t.table" class="inv-table-row">
          <code>{{ t.table }}</code><span class="inv-rows">{{ t.rows }} 行</span>
        </div>
      </div>
      <a-divider orientation="left" class="inv-divider">磁盘目录</a-divider>
      <div class="inv-tables">
        <div v-for="f in inventory.files" :key="f.path" class="inv-table-row">
          <span class="inv-kind">{{ f.kind }}</span>
          <span class="inv-path" :title="f.path">{{ f.path }}</span>
          <a-tag v-if="!f.exists" color="red">缺失</a-tag>
          <span class="inv-rows">{{ fmtBytes(f.bytes) }}</span>
        </div>
      </div>
      <a-divider orientation="left" class="inv-divider">Redis 键形态</a-divider>
      <div style="margin-bottom:8px">
        <a-tag v-for="k in inventory.redisKeyPatterns || []" :key="k" class="inv-key"><code>{{ k }}</code></a-tag>
        <span v-if="!(inventory.redisKeyPatterns || []).length" class="metric-sub">无</span>
      </div>
      <a-divider orientation="left" class="inv-divider">不随租户走的全局部分</a-divider>
      <ul class="inv-global">
        <li v-for="(g, i) in inventory.notInTenantScope || []" :key="i">{{ g }}</li>
      </ul>
    </template>
  </a-spin>
</a-drawer>
</template>

<script setup>
import { inject } from 'vue'
import { planOptions, planLabel, statusText, fmtTokens, fmtDate, fmtBytes } from './tenantsFormat'

// 六个弹窗 + 两个抽屉（从 TenantsPage.vue 抽出）：直开租户 / 品牌 / 套餐 / 归档 / 批准 / 交付 / 驳回
// 以及租户详情与落点清单两个抽屉。只做渲染；保存逻辑在 useTenantsList / useTenantRequests。
const {
  approveForm, approveIdHint, approveIdState, approveOpen, approving,
  archiveConfirm, archiveOpen, archiveTarget, brandColorSafe, brandForm,
  brandLogoBroken, brandOpen, checkApproveId, checkCreateId, copyText, createForm,
  createIdHint, createIdState, createOpen, currentPlanLimit, delivery,
  deliveryBusy, deliveryOpen, deliveryText, detail, detailLoading,
  detailOpen, doArchive, doRestore, downloadDelivery,
  fmtTime, invLoading, inventory,
  inventoryOpen, inventoryTenant, loading, loginUrl, onApproveIdInput, onCreateIdInput,
  onToggleTenant, openArchive, openBrand, openInventory, openPlan, planForm,
  planOpen, rejectForm, rejectOpen,
  resendDelivery, resetDelivery, saveBrand, savePlan, saving,
  submitApprove, submitCreate, submitReject, superadmin
} = inject('txPageCtx')
</script>

<style scoped src="./TenantsPage.css"></style>
