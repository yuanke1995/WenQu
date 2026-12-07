<template>
<div class="app-card pg-card pg-card-flush">
  <div class="app-list-bar in-card">
    <a-input v-model:value="menuKeyword" allow-clear size="small" class="pg-search"
             placeholder="搜索菜单名称 / 路径">
      <template #prefix><search-outlined class="pg-search-ic" /></template>
    </a-input>
    <button v-for="f in MENU_FILTERS" :key="f.key" type="button" class="pg-chip"
            :class="{ on: menuRenderFilter === f.key }" @click="menuRenderFilter = f.key">
      {{ f.label }}
    </button>
    <div class="pg-spacer"></div>
    <button class="app-btn ghost" type="button" @click="toggleAllMenus">
      {{ menuExpanded ? '收起全部' : '展开全部' }}
    </button>
    <button class="app-btn" type="button" @click="openMenuCreate"><plus-outlined /> 新建菜单</button>
  </div>

  <a-spin :spinning="menusLoading">
    <a-table :data-source="menuRows" :row-key="r => r.id" size="middle" :pagination="false" :scroll="{ x: 1040 }">
      <a-table-column title="" key="drag" width="34">
        <template #default="{ record }">
          <span class="pg-drag" draggable="true" title="拖拽到同级另一行上可调整顺序"
                @dragstart="onDragStart(record)" @dragend="dragId = ''"
                @dragover.prevent @drop.prevent="dropOn(record)">⠿</span>
        </template>
      </a-table-column>
      <a-table-column title="菜单" key="name">
        <template #default="{ record }">
          <span class="pg-menu" @dragover.prevent @drop.prevent="dropOn(record)">
            <span class="pg-indent" :style="{ width: Math.max(0, (record.__depth || 0)) * 16 + 'px' }"></span>
            <component :is="iconOf(record.icon)" class="pg-menu-ic" />
            <span class="pg-name">{{ record.name }}</span>
            <span v-if="record.builtin === 1" class="app-pill blue">内置</span>
            <span v-if="record.renderAs === 'tab'" class="app-pill violet">页内 Tab</span>
            <span v-else-if="record.renderAs === 'group'" class="app-pill muted">分组</span>
            <span v-else-if="record.renderAs === 'hidden'" class="app-pill muted">仅权限</span>
          </span>
        </template>
      </a-table-column>
      <a-table-column title="路径" key="path">
        <template #default="{ record }">
          <code v-if="record.path" class="pg-path">{{ record.path }}</code>
          <span v-else class="pg-none">—</span>
        </template>
      </a-table-column>
      <a-table-column title="渲染位置" key="renderAs" width="100">
        <template #default="{ record }">
          <span class="app-pill" :class="record.renderAs === 'tab' ? 'violet' : 'muted'">
            {{ renderLabel(record.renderAs) }}
          </span>
        </template>
      </a-table-column>
      <a-table-column title="排序" key="sort" width="70">
        <template #default="{ record }"><span class="pg-none">{{ record.sortOrder ?? 0 }}</span></template>
      </a-table-column>
      <a-table-column title="可见角色" key="roles" width="200">
        <template #default="{ record }">
          <template v-if="menuRolesFailed">
            <button class="app-link-btn" @click="loadMenuRoles">取数失败 · 重试</button>
          </template>
          <template v-else>
            <span v-for="rc in (menuRoles[record.id] || []).slice(0, 3)" :key="rc" class="pg-role-chip">{{ rc }}</span>
            <span v-if="(menuRoles[record.id] || []).length > 3" class="pg-role-chip more">
              +{{ menuRoles[record.id].length - 3 }}
            </span>
            <span v-if="!(menuRoles[record.id] || []).length" class="pg-none">无</span>
          </template>
        </template>
      </a-table-column>
      <a-table-column title="可见" key="visible" width="80">
        <template #default="{ record }">
          <a-switch size="small" :checked="record.visible !== 0" :loading="visibleSaving === record.id"
                    @change="v => toggleMenuVisible(record, v)" />
        </template>
      </a-table-column>
      <a-table-column title="操作" key="action" width="120">
        <template #default="{ record }">
          <span class="pg-inline">
            <button class="app-link-btn" @click="openMenuEdit(record)">编辑</button>
            <a-popconfirm v-if="record.builtin !== 1" title="删除后绑定该菜单的角色将不再看到它，确定？"
                          ok-text="删除" cancel-text="取消" @confirm="delMenu(record.id)">
              <button class="app-link-btn danger">删除</button>
            </a-popconfirm>
          </span>
        </template>
      </a-table-column>
    </a-table>
    <div v-if="!menuRows.length" class="pg-empty">没有匹配的菜单</div>
  </a-spin>
  <div class="pg-foot-tip">拖拽仅同级生效；隐藏父级会一并影响其 Tab</div>
</div>
</template>

<script setup>
import { inject } from 'vue'
import { SearchOutlined, PlusOutlined } from '@ant-design/icons-vue'
import { iconOf, renderLabel, MENU_FILTERS } from './permissionsMeta'
// 菜单页签（从 PermissionsPage.vue 抽出）：树形菜单表 + 可见性开关 + 同级拖拽排序。
// 只做渲染；排序与增删改在 usePermissionsMenus。
const {
  view, menuKeyword, menuRenderFilter, menuExpanded,
  toggleAllMenus, openMenuCreate, menusLoading, menuRows, onDragStart,
  dragId, dropOn, menuRolesFailed,
  loadMenuRoles, menuRoles, visibleSaving, toggleMenuVisible, openMenuEdit,
  delMenu
} = inject('permPageCtx')
</script>

<style scoped src="./PermissionsPage.css"></style>
