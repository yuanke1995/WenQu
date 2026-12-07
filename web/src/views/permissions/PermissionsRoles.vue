<template>
<div class="app-card pg-card pg-card-flush">
  <a-spin :spinning="rolesLoading">
    <role-workbench :roles="roles" :stats="roleStats" :menus="menus" :catalog="catalog"
                    :initial-code="String(route.query.code || '')"
                    @edit-role="openRoleEdit" @clone-role="cloneRole" @delete-role="askDeleteRole"
                    @effective="openEffective" @open-members="goMembers"
                    @refresh="refreshRoles" @select="onRoleSelect" />
  </a-spin>
</div>
</template>

<script setup>
import { inject } from 'vue'
import RoleWorkbench from '../../components/permissions/RoleWorkbench.vue'
// 角色页签（从 PermissionsPage.vue 抽出）：角色中心工作台。
// 只做渲染；角色增删改与数据范围在 usePermissionsRoles。
const {
  view, route, roles, roleStats, menus,
  catalog, rolesLoading, openRoleEdit, cloneRole, askDeleteRole,
  openEffective, goMembers, refreshRoles, onRoleSelect
} = inject('permPageCtx')
</script>

<style scoped src="./PermissionsPage.css"></style>
