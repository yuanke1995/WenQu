<template>
    <div class="mem-dept-wrap">
      <div class="app-card mem-dept-left">
        <div class="mem-dept-search">
          <a-input v-model:value="deptKeyword" allow-clear size="small" placeholder="搜索部门">
            <template #prefix><search-outlined class="mem-search-ic" /></template>
          </a-input>
        </div>
        <div class="mem-dept-sec">组织架构</div>
        <div class="mem-dept-tree">
          <div v-for="n in deptTreeRows" :key="n.id" class="mem-dnode"
               :class="{ on: selectedDeptId === n.id, dim: n.depth > 0 }"
               :style="{ paddingLeft: (8 + n.depth * 16) + 'px' }"
               @click="selectDept(n.id)">
            <ApartmentOutlined v-if="n.depth === 0" />
            <FolderOutlined v-else />
            <span class="nm">{{ n.name }}</span>
            <span class="ct">{{ deptCount(n.id) }} 人</span>
          </div>
        </div>
        <div class="mem-dept-sec">归属</div>
        <div class="mem-dnode" :class="{ on: selectedDeptId === '' }" @click="selectDept('')">
          <UserOutlined />
          <span class="nm">未分配</span>
          <span class="ct">{{ deptCount('') }} 人</span>
        </div>
        <div class="form-tip mem-dept-tip">
          点部门看成员清单，点人数跳到用户页签并自动筛选该部门。
        </div>
      </div>

      <div class="app-card mem-dept-right">
        <template v-if="selectedDeptId !== null">
          <div class="mem-dept-head">
            <div>
              <div class="mem-dept-title">{{ selectedDeptId ? deptName(selectedDeptId) : '未分配' }}</div>
              <div class="mem-dept-sub">{{ deptDesc(selectedDeptId) }}</div>
            </div>
            <span class="app-list-spacer"></span>
            <button v-if="selectedDeptId" class="app-btn ghost sm" @click="openDeptEdit(selectedDept)">
              <EditOutlined /> 编辑部门
            </button>
            <button v-if="selectedDeptId" class="app-btn ghost sm" @click="delDept(selectedDeptId)">
              <DeleteOutlined /> 删除部门
            </button>
            <button class="app-btn sm" @click="openDeptCreate"><PlusOutlined /> 新建部门</button>
          </div>

          <div class="mem-dept-tiles">
            <div class="mem-tile"><b>{{ deptCount(selectedDeptId) }}</b><span>成员</span></div>
            <div class="mem-tile"><b>{{ childCount(selectedDeptId) }}</b><span>子部门</span></div>
            <div class="mem-tile"><b>{{ deptRoleCounts(selectedDeptId).admin }}</b><span>管理员级成员</span></div>
            <div class="mem-tile"><b>{{ deptNeverLogged(selectedDeptId) }}</b><span>未登录过</span></div>
          </div>

          <div class="mem-dept-members">
            <div class="app-card-title">
              部门成员 · {{ deptCount(selectedDeptId) }} 人
              <span class="app-list-spacer"></span>
              <button class="app-link-btn" @click="gotoUsersByDept(selectedDeptId)">在用户页签查看</button>
            </div>
            <a-table :data-source="deptMembers" :row-key="r => r.uid" size="small" :pagination="false">
              <a-table-column key="member" title="成员">
                <template #default="{ record }">
                  <div class="mem-user">
                    <UserAvatar :avatar="record.avatar" :name="record.username" :size="24" />
                    <div class="mem-user-txt">
                      <span class="mem-name">{{ record.username || '（未命名）' }}</span>
                      <code class="mem-uid">{{ record.uid }}</code>
                    </div>
                  </div>
                </template>
              </a-table-column>
              <a-table-column key="roles" title="角色" width="220">
                <template #default="{ record }">
                  <span class="mem-roles">
                    <span v-for="rc in roleCodes(record)" :key="rc" class="role-pill" :class="'r-' + rc">
                      {{ roleLabel(rc) }}
                    </span>
                  </span>
                </template>
              </a-table-column>
              <a-table-column key="status" title="状态" width="88">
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
            </a-table>
            <div class="form-tip" style="margin-top:8px">
              删除部门前先看清人数：后端在部门下仍有人时会拒绝删除，界面前置提示而不是先删了再说。
            </div>
          </div>
        </template>
        <div v-else class="mem-empty">从左侧选择一个部门</div>
      </div>
    </div>
</template>

<script setup>
import { inject } from 'vue'
import {
  SearchOutlined, ApartmentOutlined, FolderOutlined, UserOutlined, EditOutlined, DeleteOutlined, PlusOutlined
} from '@ant-design/icons-vue'
import UserAvatar from '../../components/UserAvatar.vue'
// 部门页签（从 MembersPage.vue 抽出）：左树右详情。
// 只做渲染；树构造/成员清单/增删改在 useMembersDepts。
const {
  childCount, delDept, departments, deptCount, deptDesc,
  deptKeyword, deptMembers, deptName, deptNeverLogged, deptRoleCounts,
  deptTreeRows, fmt, gotoUsersByDept, openDeptCreate, openDeptEdit,
  roleCodes, roleLabel, roles, selectDept, selectedDept,
  selectedDeptId, statusPill, statusText, tab
} = inject('memPageCtx')
</script>

<style scoped src="./MembersPage.css"></style>
