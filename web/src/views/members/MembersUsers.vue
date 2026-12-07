<template>
    <!-- 临期授权提醒：页顶一条，说清是谁、什么时候回收 -->
    <a-alert v-if="expiringSoon.length" type="warning" show-icon style="margin-bottom:10px">
      <template #message>
        {{ expiringSoon.length }} 项临时授权将在 7 天内到期
      </template>
      <template #description>
        <div v-for="e in expiringSoon.slice(0, 5)" :key="e.uid + e.roleCode" class="form-tip">
          <code>{{ e.uid }}</code> 的 <b>{{ roleLabel(e.roleCode) }}</b> 将于 {{ fmt(e.expireAt) }} 到期（到期后自动回收）
        </div>
      </template>
      <template #action>
        <button class="app-link-btn" @click="preset('expiring')">查看临期清单</button>
      </template>
    </a-alert>

    <!-- 到期清单读不出来要说清并给重试：静默当作「没有临期」会让保存把已有的到期洗成永久 -->
    <div v-if="expiringFailed" class="form-tip mem-expire-warn" style="margin-bottom:10px">
      临时授权到期清单没读到，编辑成员里的保存会暂时被挡住。
      <button class="app-link-btn" @click="loadExpiring">重试</button>
    </div>

    <div class="app-card mem-card" style="padding:0;overflow:hidden">
      <!-- 工具栏：搜索 + 筛选 + 计数 + 导出 -->
      <div class="mem-toolbar">
        <a-input v-model:value="filters.users.kw" allow-clear size="small" class="mem-search"
                 placeholder="搜索昵称 / 登录账号" @change="reloadUsers">
          <template #prefix><search-outlined class="mem-search-ic" /></template>
        </a-input>
        <a-select v-model:value="filters.users.status" allow-clear size="small" class="mem-filter"
                  placeholder="全部状态" :options="statusOptions" @change="reloadUsers" />
        <a-select v-model:value="filters.users.authSource" allow-clear size="small" class="mem-filter"
                  placeholder="全部认证方式" :options="authSourceOptions" @change="reloadUsers" />
        <a-select v-model:value="filters.users.departmentId" allow-clear size="small" class="mem-filter"
                  placeholder="全部部门" :options="deptFilterOptions" @change="reloadUsers" />
        <a-select v-model:value="filters.users.roleSource" allow-clear size="small" class="mem-filter"
                  placeholder="全部角色来源" :options="roleSourceOptions" @change="reloadUsers" />
        <span class="app-list-spacer"></span>
        <span class="app-list-count">共 {{ usersTotal }} 人 · 按最近登录倒序</span>
        <button class="app-btn ghost sm" @click="exportCsv"><DownloadOutlined /> 导出 CSV</button>
      </div>

      <!-- 批量条：选中即浮出。IdP 授予的角色在批量追加里同样置灰 -->
      <div v-if="selectedUids.length" class="mem-batchbar">
        <span>已选 <b>{{ selectedUids.length }}</b> 项</span>
        <span class="app-list-spacer"></span>
        <button class="app-btn ghost sm" @click="openBatch('setDepartment')"><FolderOutlined /> 批量改部门</button>
        <button class="app-btn ghost sm" @click="openBatch('addRoles')"><KeyOutlined /> 批量追加角色</button>
        <button class="app-btn ghost sm" @click="openBatch('setStatus')">批量启用 / 禁用</button>
        <button class="app-link-btn" @click="selectedUids = []">清除</button>
      </div>

      <a-spin :spinning="loading">
        <a-table :data-source="users" :row-key="r => r.uid" size="middle" :pagination="false"
                 :row-selection="{ selectedRowKeys: selectedUids, onChange: onSelect }" :scroll="{ x: 900 }">
          <a-table-column key="member" title="成员" width="210">
            <template #default="{ record }">
              <div class="mem-user">
                <UserAvatar :avatar="record.avatar" :name="record.username" :size="26" />
                <div class="mem-user-txt">
                  <span class="mem-name">{{ record.username || '（未命名）' }}</span>
                  <code class="mem-uid">{{ record.uid }}</code>
                </div>
              </div>
            </template>
          </a-table-column>
          <a-table-column key="department" title="部门" width="120">
            <template #default="{ record }">
              <span v-if="record.departmentId" class="mem-dept">{{ deptName(record.departmentId) }}</span>
              <span v-else class="mem-none">未分配</span>
            </template>
          </a-table-column>
          <!-- 角色与来源：角色名 + 「手动 / 组映射·不可改」两段显示，与编辑弹窗的置灰口径同源 -->
          <a-table-column key="roles" title="角色与来源" width="230">
            <template #default="{ record }">
              <span class="mem-roles">
                <span v-for="rc in roleCodes(record)" :key="rc" class="role-pill" :class="'r-' + rc">
                  {{ roleLabel(rc) }}
                </span>
                <span v-if="hasIdpRole(record)" class="mem-src lock">组映射 · 不可改</span>
                <span v-else class="mem-src">手动</span>
              </span>
            </template>
          </a-table-column>
          <a-table-column key="identities" title="认证方式" width="140">
            <template #default="{ record }">
              <span v-if="(record.identities || []).length" class="mem-auth">
                {{ record.identities.map(i => providerName(i.providerId)).join('、') }}
              </span>
              <span v-else class="mem-none">本地账号</span>
            </template>
          </a-table-column>
          <a-table-column key="status" title="状态" width="92">
            <template #default="{ record }">
              <span class="app-pill" :class="statusPill(record)">{{ statusText(record) }}</span>
            </template>
          </a-table-column>
          <a-table-column key="lastLoginTime" title="最近登录" width="140">
            <template #default="{ record }">
              <span v-if="record.lastLoginTime" class="mem-login-time">{{ fmt(record.lastLoginTime) }}</span>
              <span v-else class="mem-none">从未登录</span>
            </template>
          </a-table-column>
          <a-table-column key="action" title="操作" width="150">
            <template #default="{ record }">
              <span class="mem-inline">
                <button class="app-link-btn" @click="open360(record)">详情</button>
                <button class="app-link-btn" @click="openUserEdit(record)">编辑</button>
                <a-dropdown :trigger="['click']">
                  <button class="mem-more" aria-label="更多操作"><MoreOutlined /></button>
                  <template #overlay>
                    <a-menu>
                      <a-menu-item @click="openResetPwd(record)">重置密码</a-menu-item>
                      <a-menu-item @click="toggleStatus(record)">
                        {{ record.status === 0 ? '启用账号' : '禁用账号' }}
                      </a-menu-item>
                      <a-menu-item danger @click="delUser(record)">删除</a-menu-item>
                    </a-menu>
                  </template>
                </a-dropdown>
              </span>
            </template>
          </a-table-column>
          <template #emptyText>
            <div class="mem-empty">
              <span>{{ filters.users.kw || activeFilterCount ? '没有匹配的成员' : '暂无成员' }}</span>
              <span v-if="activeFilterCount" class="form-tip">当前有 {{ activeFilterCount }} 个筛选条件</span>
              <button v-if="activeFilterCount" class="app-link-btn" @click="clearFilters">清空筛选</button>
              <button v-else class="app-link-btn" @click="openUserCreate">新建第一个用户</button>
            </div>
          </template>
        </a-table>

        <!-- 分页：服务端分页 -->
        <div class="mem-pager">
          <span class="app-list-count">共 {{ usersTotal }} 条 · 每页 {{ pageSize }} 条</span>
          <span class="app-list-spacer"></span>
          <a-pagination size="small" :current="page" :page-size="pageSize" :total="usersTotal"
                        :show-size-changer="true" :page-size-options="['20', '50', '100']"
                        @change="onPageChange" />
        </div>
      </a-spin>
    </div>
</template>

<script setup>
import { inject } from 'vue'
import {
  SearchOutlined, FolderOutlined, KeyOutlined, MoreOutlined, DownloadOutlined
} from '@ant-design/icons-vue'
import UserAvatar from '../../components/UserAvatar.vue'
// 用户页签（从 MembersPage.vue 抽出）：筛选工具栏 + 服务端分页表格 + 批量条。
// 只做渲染；筛选与取数在 useMembersUsers，切换/跳转一律回调页面侧方法。
const {
  activeFilterCount, authSourceOptions, clearFilters, delUser, deptFilterOptions,
  deptName, expiringFailed, expiringSoon, exportCsv, filters,
  fmt, hasIdpRole, loadExpiring, loading, onPageChange,
  onSelect, open360, openBatch, openResetPwd, openUserCreate,
  openUserEdit, page, pageSize, preset, providerName,
  reloadUsers, roleCodes, roleLabel, roleSourceOptions, roles,
  selectedUids, statusOptions, statusPill, statusText, tab,
  toggleStatus, users, usersTotal
} = inject('memPageCtx')
</script>

<style scoped src="./MembersPage.css"></style>
