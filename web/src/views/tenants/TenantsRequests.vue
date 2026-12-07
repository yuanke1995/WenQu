<template>
<a-spin :spinning="reqLoading">
  <template v-if="superadmin">
    <div class="tx-queue-wrap">
      <aside class="tx-queue">
        <div class="tx-queue-head">
          <a-segmented v-model:value="reqFilter" size="small" :options="[
            { value: 'pending', label: '待审' }, { value: 'all', label: '全部' },
            { value: 'approved', label: '已开通' }, { value: 'rejected', label: '已驳回' }]" />
        </div>
        <div v-if="filteredRequests.length" class="tx-queue-list">
          <button v-for="r in filteredRequests" :key="r.id" class="tx-queue-item"
                  :class="{ on: activeRequest && activeRequest.id === r.id }" @click="activeRequest = r">
            <div class="tx-queue-row">
              <b>{{ r.orgName }}</b>
              <span class="tx-queue-time" :class="{ hot: r.status === 'pending' && r.waitingHours >= 24 }">
                {{ r.status === 'pending' ? r.waitingHours + 'h' : reqStatusLabel(r.status) }}
              </span>
            </div>
            <div class="tx-queue-sub">{{ r.desiredId || '未填标识' }} · {{ r.contactName || '未填联系人' }}</div>
            <div v-if="r.scale" class="tx-queue-sub">{{ r.scale }} 人 · {{ r.domain || '未填域名' }}</div>
          </button>
        </div>
        <a-empty v-else :description="reqFilter === 'pending' ? '暂无待审申请' : '没有符合条件的申请'" />
      </aside>

      <section v-if="activeRequest" class="tx-approval">
        <div class="tx-approval-head">
          <div>
            <div class="tx-approval-title">{{ activeRequest.orgName }}</div>
            <div class="tx-approval-sub">申请编号 {{ activeRequest.id }} · {{ fmtTime(activeRequest.createTime) }} 提交</div>
          </div>
          <span class="tx-spacer"></span>
          <a-tag :color="reqStatusColor(activeRequest.status)">{{ reqStatusLabel(activeRequest.status) }}</a-tag>
        </div>

        <div class="tx-facts">
          <div><span>期望标识</span><code>{{ activeRequest.desiredId || '（未填）' }}</code></div>
          <div><span>团队规模</span>{{ activeRequest.scale || '未填' }}</div>
          <div><span>联系人</span>{{ activeRequest.contactName || '未填' }}</div>
          <div><span>联系邮箱</span>{{ activeRequest.contactEmail }}</div>
          <div><span>企业域名</span>{{ activeRequest.domain || '未填' }}</div>
          <div><span>单点登录</span>{{ activeRequest.ssoRequested ? '需要' : '暂不需要' }}</div>
          <div class="span2"><span>用途</span>{{ activeRequest.purpose }}</div>
          <div v-if="activeRequest.resubmitOf" class="span2"><span>重新提交</span>关联原单 {{ activeRequest.resubmitOf }}</div>
          <div v-if="materialsOf(activeRequest).length" class="span2">
            <span>认证材料</span>
            <a v-for="m in materialsOf(activeRequest)" :key="m.path" :href="m.url" target="_blank" rel="noopener" class="tx-material-link">{{ m.name }}</a>
          </div>
        </div>

        <div v-if="activeRequest.status === 'pending'" class="tx-approval-preview">
          <b>批准后将创建</b>
          <div>租户 <code>{{ activeRequest.desiredId || '（批准时指定）' }}</code>（{{ activeRequest.orgName }}）</div>
          <div>首位管理员 <code>{{ (activeRequest.desiredId || '租户') + '-admin' }}</code> · 角色「管理员」</div>
          <div>初始口令一次性生成，交付方式：邮件 + 复制</div>
        </div>
        <div v-else class="tx-approval-preview done">
          <b>审批结果</b>
          <div>租户 <code>{{ activeRequest.openedTenant || '—' }}</code> · 管理员 <code>{{ activeRequest.adminUid || '—' }}</code></div>
          <div>{{ activeRequest.reviewer || '—' }} · {{ fmtTime(activeRequest.reviewedAt) }}</div>
          <div v-if="activeRequest.reviewNote">说明：{{ activeRequest.reviewNote }}</div>
        </div>

        <div class="tx-approval-actions">
          <template v-if="activeRequest.status === 'pending'">
            <a-button danger ghost @click="openReject(activeRequest)">驳回</a-button>
            <span class="tx-spacer"></span>
            <a-button @click="openApprove(activeRequest)">批准并开通</a-button>
          </template>
          <template v-else-if="activeRequest.status === 'approved'">
            <span class="tx-spacer"></span>
            <a-button @click="resendDelivery(activeRequest, false)">重发凭据提醒</a-button>
            <a-button type="primary" @click="resetDelivery(activeRequest)">重置口令并发送</a-button>
          </template>
        </div>
      </section>
      <section v-else class="tx-approval tx-approval-empty">
        <a-empty description="从左侧选择一条申请" />
      </section>
    </div>
  </template>
  <a-empty v-else description="开通申请仅平台级管理员可查看与处理" />
</a-spin>
</template>

<script setup>
import { inject } from 'vue'

// 开通申请工作台（从 TenantsPage.vue 抽出）：左队列 + 右审批详情。
// 只做渲染；审批与凭据交付在 useTenantRequests。
const {
  reqLoading, superadmin, reqFilter, filteredRequests, activeRequest,
  pendingCount, reqStatusLabel, reqStatusColor, materialsOf, fmtTime,
  openReject, openApprove, resendDelivery, resetDelivery
} = inject('txPageCtx')
</script>

<style scoped src="./TenantsPage.css"></style>
