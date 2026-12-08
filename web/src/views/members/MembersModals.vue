<template>
<!-- 用户弹窗 -->
<a-modal v-model:open="userModal" :title="userForm.isEdit ? '编辑用户' : '新建用户'" :width="480"
         :confirm-loading="saving" ok-text="保存" cancel-text="取消" @ok="saveUser">
  <a-form layout="vertical" style="margin-top:4px">
    <a-form-item label="登录账号" :validate-status="uidError ? 'error' : ''" :help="uidError">
      <a-input v-model:value="userForm.uid" :disabled="userForm.isEdit"
               placeholder="请输入登录账号" @change="uidError = ''" />
    </a-form-item>
    <a-form-item label="用户昵称">
      <a-input v-model:value="userForm.username" :maxlength="100" placeholder="显示昵称，如 张三" />
    </a-form-item>
    <template v-if="!userForm.isEdit">
      <a-form-item label="初始密码" :validate-status="pwdError ? 'error' : ''" :help="pwdError">
        <a-input-password v-model:value="userForm.password" placeholder="至少 6 位；用户用它登录"
                          autocomplete="new-password" @change="pwdError = ''" />
      </a-form-item>
      <a-form-item label="确认密码">
        <a-input-password v-model:value="userForm.confirm" placeholder="再次输入密码" autocomplete="new-password" />
      </a-form-item>
    </template>
    <a-form-item label="部门">
      <a-select v-model:value="userForm.departmentId" :options="deptOptions" allow-clear
                placeholder="未分配" style="width:100%"
                :not-found-content="'暂无部门，可切换到「部门」页先新建'" />
    </a-form-item>
    <a-form-item label="角色">
      <a-select v-model:value="userForm.roles" :options="roleOptions" mode="multiple" style="width:100%"
                placeholder="至少选一个角色" />
      <div class="form-tip">{{ roleTip }}</div>
    </a-form-item>
    <!-- 临时授权到期。默认折成一行摘要——「这个角色什么时候失效」不是每次编辑都要动的事，
         但不给口就等於只能永久授权 -->
    <a-form-item v-if="userForm.isEdit && manualRoleList.length" label="临时授权">
      <div v-if="!expiryKnown" class="form-tip mem-expire-warn">
        到期时间没读到，保存会被挡住。
        <button class="app-link-btn" @click="loadExpiring">重试</button>
      </div>
      <div v-else-if="!expiryOpen" class="form-tip">
        {{ expirySummary }}
        <button class="app-link-btn" style="margin-left:8px" @click="expiryOpen = true">调整到期</button>
      </div>
      <div v-else class="mem-expire-list">
        <div v-for="c in manualRoleList" :key="c" class="mem-expire-row">
          <code class="mem-expire-role">{{ c }}</code>
          <a-date-picker :value="(userForm.roleExpires || {})[c]"
                         :disabled-date="d => d && d.valueOf() < Date.now() - 86400000"
                         show-time
                         size="small" value-format="YYYY-MM-DDTHH:mm:ss" placeholder="永久"
                         style="width:196px" @update:value="v => setExpiry(c, v)" />
          <button v-if="(userForm.roleExpires || {})[c]" class="app-link-btn"
                  @click="setExpiry(c, null)">改回永久</button>
        </div>
        <div class="form-tip">到期自动回收；留空 = 永久</div>
        <button class="app-link-btn" @click="expiryOpen = false">收起</button>
      </div>
    </a-form-item>
    <a-form-item v-if="isSuper && enterprise" label="所属租户">
      <a-select v-model:value="userForm.tenantId" :options="tenantOptionsList" style="width:100%" />
      <div class="form-tip">只改所属租户，已有数据留在原租户</div>
    </a-form-item>
    <a-form-item v-if="userForm.isEdit" label="状态">
      <a-radio-group v-model:value="userForm.status" button-style="solid" size="small">
        <a-radio-button :value="1">启用</a-radio-button>
        <a-radio-button :value="0">禁用</a-radio-button>
      </a-radio-group>
      <div class="form-tip">禁用后不再有部门与管理员权益</div>
    </a-form-item>
  </a-form>
</a-modal>

<!-- 部门弹窗 -->
<a-modal v-model:open="deptModal" :title="deptForm.id ? '编辑部门' : '新建部门'" :width="440"
         :confirm-loading="saving" ok-text="保存" cancel-text="取消" @ok="saveDept">
  <a-form layout="vertical" style="margin-top:4px">
    <a-form-item label="父部门（可选）">
      <a-tree-select v-model:value="deptForm.parentId" allow-clear tree-default-expand-all
                     placeholder="空 = 顶级部门" style="width:100%"
                     :tree-data="deptParentTreeData" :field-names="{ label: 'name', value: 'id', children: 'children' }" />
    </a-form-item>
    <a-form-item label="部门名称">
      <a-input v-model:value="deptForm.name" :maxlength="100" placeholder="如 研发部" />
    </a-form-item>
    <a-form-item label="描述（可选）">
      <a-input v-model:value="deptForm.description" :maxlength="255" placeholder="部门说明" />
    </a-form-item>
  </a-form>
</a-modal>

<!-- 重置密码 -->
<a-modal v-model:open="pwdModal" title="重置密码" :width="420" :confirm-loading="saving"
         ok-text="重置" cancel-text="取消" @ok="savePwd">
  <p class="form-tip" style="margin-top:0">将重置用户 <b>{{ pwdForm.uid }}</b> 的密码，并清除其登录失败锁定。</p>
  <a-form layout="vertical">
    <a-form-item label="新密码" :validate-status="pwdError ? 'error' : ''" :help="pwdError">
      <a-input-password v-model:value="pwdForm.password" placeholder="至少 6 位" autocomplete="new-password" @change="pwdError = ''" />
    </a-form-item>
    <a-form-item label="确认密码">
      <a-input-password v-model:value="pwdForm.confirm" placeholder="再次输入密码" autocomplete="new-password" />
    </a-form-item>
  </a-form>
</a-modal>

<!-- 成员 360 抽屉：一个成员的四段聚合面 -->
<Member360Drawer v-model:open="drawerOpen" :member="currentMember" :departments="departments"
                 :tenants="tenants" :roles="roles" :providers="providers" :expiring="expiringAll"
                 @edit="openUserEdit" @reset-password="openResetPwd" @toggle-status="toggleStatus"
                 @remove="delUser" @reload="reloadUsers" @goto-department="gotoUsersByDept"
                 @adjust-expiry="adjustExpiry" />

<!-- 批量操作：变更摘要 → 执行 → 逐条结果 -->
<BatchActionModal v-model:open="batchOpen" :action="batchAction" :members="selectedMembers"
                  :departments="departments" :roles="roles" @done="reloadUsers" />
</template>

<script setup>
import { inject } from 'vue'
import Member360Drawer from '../../components/members/Member360Drawer.vue'
import BatchActionModal from '../../components/members/BatchActionModal.vue'

// 四个弹窗 + 360 抽屉 + 批量操作（从 MembersPage.vue 抽出）。
// 只做渲染；保存/删除/到期调整在 useMembersEdit。
const {
  batchAction, batchOpen, currentMember, delUser, departments, adjustExpiry,
  deptForm, deptModal, deptOptions, deptParentTreeData, drawerOpen,
  enterprise, expiringAll, expiryKnown, expiryOpen, expirySummary,
  gotoUsersByDept, isSuper, loadExpiring, manualRoleList, openResetPwd,
  openUserEdit, providers, pwdError, pwdForm, pwdModal,
  reloadUsers, roleOptions, roleTip, roles, saveDept,
  savePwd, saveUser, saving, selectedMembers, setExpiry,
  tenantOptionsList, tenants, toggleStatus, uidError, userForm,
  userModal
} = inject('memPageCtx')
</script>

<style scoped src="./MembersPage.css"></style>
