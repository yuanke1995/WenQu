<template>
    <div class="mem-invite-wrap">
      <div class="app-card mem-invite-left">
        <div class="app-card-title">生成邀请链接</div>
        <div class="form-tip" style="margin-top:0">
          一次性短链，对方打开即注册并加入 <b>{{ inviteTenantName }}</b>，链接只显示一次。
        </div>
        <a-form layout="vertical">
          <a-form-item label="角色（可多选）">
            <a-select v-model:value="inviteForm.roleIds" mode="multiple" :options="inviteRoleOptions"
                      placeholder="选择角色" :max-tag-count="3" />
          </a-form-item>
          <a-form-item label="部门">
            <a-select v-model:value="inviteForm.deptId" allow-clear :options="inviteDeptOptions" placeholder="不指定" />
          </a-form-item>
          <div class="mem-invite-grid">
            <a-form-item label="有效期">
              <a-radio-group v-model:value="inviteForm.expireDays" size="small">
                <a-radio-button :value="7">7 天</a-radio-button>
                <a-radio-button :value="15">15 天</a-radio-button>
                <a-radio-button :value="30">30 天</a-radio-button>
              </a-radio-group>
            </a-form-item>
            <a-form-item label="可用次数">
              <a-radio-group v-model:value="inviteForm.maxUses" size="small">
                <a-radio-button :value="1">1 次</a-radio-button>
                <a-radio-button :value="5">5 次</a-radio-button>
                <a-radio-button :value="0">不限</a-radio-button>
              </a-radio-group>
            </a-form-item>
          </div>
          <a-form-item label="限定邮箱（可选）">
            <a-input v-model:value="inviteForm.email" :maxlength="160" placeholder="name@company.com" />
            <div class="form-tip">当前版本不校验邮箱归属，持有链接即可注册。</div>
          </a-form-item>
        </a-form>
        <button class="app-btn mem-invite-submit" @click="submitInvite">
          <LinkOutlined /> 生成邀请链接
        </button>
        <div v-if="inviteUrl" class="mem-invite-result">
          <div class="mem-invite-result-t">邀请链接（只显示这一次）</div>
          <div class="mem-invite-link">
            <code>{{ inviteUrl }}</code>
            <button class="app-btn sm" @click="copyInvite">复制链接</button>
          </div>
          <div class="form-tip">关闭后无法再次查看明文链接。</div>
        </div>
        <div class="form-tip mem-dept-tip">
          链接只在生成后显示一次，关闭后无法再次查看明文；撤销后立即不可用。
        </div>
      </div>

      <div class="app-card mem-invite-right">
        <div class="mem-dept-head">
          <div>
            <div class="mem-dept-title">在途邀请</div>
            <div class="mem-dept-sub">状态口径：有效 / 已撤销 / 已用尽 / 已过期</div>
          </div>
          <span class="app-list-spacer"></span>
          <span class="app-list-count">共 {{ pendingInvites.length }} 条</span>
        </div>
        <a-table :data-source="pendingInvites" :row-key="r => r.id" size="small" :pagination="false"
                 :loading="invitesLoading">
          <a-table-column key="roles" title="角色 / 部门">
            <template #default="{ record }">
              <div class="mem-name">{{ inviteRoleText(record.roleIds) }}</div>
              <div class="form-tip">{{ record.deptId ? deptName(record.deptId) : '未指定部门' }} · 邀请人 {{ record.createdBy || '—' }}</div>
            </template>
          </a-table-column>
          <a-table-column key="uses" title="已用" width="84">
            <template #default="{ record }">{{ record.usedCount || 0 }} / {{ record.maxUses === 0 ? '不限' : record.maxUses }}</template>
          </a-table-column>
          <a-table-column key="expiresAt" title="到期" width="140">
            <template #default="{ record }">{{ fmt(record.expiresAt) }}</template>
          </a-table-column>
          <a-table-column key="status" title="状态" width="88">
            <template #default="{ record }">
              <span class="app-pill" :class="inviteStatusPill(record.status)">{{ inviteStatusText(record.status) }}</span>
            </template>
          </a-table-column>
          <a-table-column key="action" title="操作" width="90">
            <template #default="{ record }">
              <button v-if="record.status === 'active'" class="app-link-btn danger" @click="revokeInvite(record)">撤销</button>
              <span v-else class="mem-none">—</span>
            </template>
          </a-table-column>
          <template #emptyText>
            <div class="mem-empty">暂无在途邀请</div>
          </template>
        </a-table>

        <div class="mem-dept-members">
          <div class="app-card-title">
            已失效邀请 · 近 30 天
            <span class="app-list-count">不可再使用，但保留痕迹</span>
          </div>
          <a-table :data-source="expiredInvites" :row-key="r => r.id" size="small" :pagination="false">
            <a-table-column key="roles" title="角色 / 部门">
              <template #default="{ record }">
                <div class="mem-name">{{ inviteRoleText(record.roleIds) }}</div>
                <div class="form-tip">{{ record.deptId ? deptName(record.deptId) : '未指定部门' }} · 邀请人 {{ record.createdBy || '—' }}</div>
              </template>
            </a-table-column>
            <a-table-column key="uses" title="已用" width="84">
              <template #default="{ record }">{{ record.usedCount || 0 }} / {{ record.maxUses === 0 ? '不限' : record.maxUses }}</template>
            </a-table-column>
            <a-table-column key="expiresAt" title="到期" width="140">
              <template #default="{ record }">{{ fmt(record.expiresAt) }}</template>
            </a-table-column>
            <a-table-column key="status" title="状态" width="88">
              <template #default="{ record }">
                <span class="app-pill" :class="inviteStatusPill(record.status)">{{ inviteStatusText(record.status) }}</span>
              </template>
            </a-table-column>
            <template #emptyText><div class="mem-empty">近 30 天没有失效的邀请</div></template>
          </a-table>
          <div class="form-tip" style="margin-top:8px">
            已失效的邀请不删除：出问题时需要知道「当时发过什么、什么时候失效的」，审计链才完整。
          </div>
        </div>
      </div>
    </div>
</template>

<script setup>
import { inject } from 'vue'
import { LinkOutlined } from '@ant-design/icons-vue'
// 邀请与在途页签（从 MembersPage.vue 抽出）：左侧生成链接、右侧在途/失效两张表。
// 只做渲染；生成/撤销/复制在 useMembersInvites。
const {
  copyInvite, deptName, expiredInvites, fmt, inviteDeptOptions,
  inviteForm, inviteRoleOptions, inviteRoleText, inviteStatusPill, inviteStatusText,
  inviteTenantName, inviteUrl, invitesLoading, loading, pendingInvites,
  revokeInvite, roles, submitInvite
} = inject('memPageCtx')
</script>

<style scoped src="./MembersPage.css"></style>
