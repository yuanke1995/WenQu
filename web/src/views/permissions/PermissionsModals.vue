<template>
<a-modal v-model:open="menuModal" :title="menuForm.id ? '编辑菜单' : '新建菜单'" :width="500"
         :confirm-loading="saving" ok-text="保存" cancel-text="取消" @ok="saveMenu">
  <a-form layout="vertical" style="margin-top:4px">
    <a-form-item label="父菜单（可选）">
      <a-tree-select v-model:value="menuForm.parentId" allow-clear tree-default-expand-all
                     placeholder="空 = 顶级菜单" style="width:100%"
                     :tree-data="parentTreeData" :field-names="{ label: 'name', value: 'id', children: 'children' }" />
    </a-form-item>
    <a-form-item label="渲染位置">
      <a-radio-group v-model:value="menuForm.renderAs" button-style="solid" size="small">
        <a-radio-button value="sidebar">侧栏入口</a-radio-button>
        <a-radio-button value="tab">页内 Tab</a-radio-button>
        <a-radio-button value="group">分组标题</a-radio-button>
        <a-radio-button value="hidden">仅权限</a-radio-button>
      </a-radio-group>
      <div class="form-tip">
        侧栏入口=左侧导航可点项；页内 Tab=宿主页面顶部的标签页（可单独授权）；
        分组标题=侧栏里不可点的小标题；仅权限=不出现在任何界面，只作为接口归属的容器。
      </div>
    </a-form-item>
    <a-form-item label="菜单名称">
      <a-input v-model:value="menuForm.name" :maxlength="50" placeholder="如 数据看板" />
    </a-form-item>
    <a-form-item label="路由路径">
      <a-input v-model:value="menuForm.path" placeholder="如 /quality（留空 = 仅作分组节点）" />
    </a-form-item>
    <a-form-item label="图标">
      <a-select v-model:value="menuForm.icon" allow-clear show-search style="width:100%"
                placeholder="默认图标" :options="iconOptions" :filter-option="filterIcon">
        <template #option="opt">
          <span class="pg-icon-opt">
            <component :is="iconOf(opt.value)" class="pg-icon-opt-ic" />
            <span class="pg-icon-opt-name">{{ opt.label }}</span>
            <span class="pg-code">{{ opt.value }}</span>
          </span>
        </template>
        <template #optionLabel="opt">
          <span class="pg-icon-opt">
            <component :is="iconOf(opt?.value)" class="pg-icon-opt-ic" />
            <span class="pg-icon-opt-name">{{ opt?.label }}</span>
          </span>
        </template>
      </a-select>
    </a-form-item>
    <a-form-item label="排序">
      <a-input-number v-model:value="menuForm.sort" :min="0" :max="9999" style="width:100%" />
      <div class="form-tip">数字小的排前，也可拖拽调整</div>
    </a-form-item>
  </a-form>
</a-modal>

<!-- ==================== 接口弹窗 ==================== -->
<a-modal v-model:open="apiModal" :title="apiForm.id ? '编辑接口' : '登记接口'" :width="520"
         :confirm-loading="saving" ok-text="保存" cancel-text="取消" @ok="saveApi">
  <a-form layout="vertical" style="margin-top:4px">
    <a-form-item label="HTTP 方法">
      <a-select v-model:value="apiForm.method" style="width:100%" :disabled="!!apiForm.builtin"
                :options="['GET','POST','PUT','DELETE','PATCH','ALL'].map(m => ({ label: m, value: m }))" />
    </a-form-item>
    <a-form-item label="接口路径">
      <a-input v-model:value="apiForm.path" :disabled="!!apiForm.builtin"
               placeholder="以 /api/ 开头；占位符用 {id}，如 /api/ai/agent/{id}" />
      <div v-if="apiForm.builtin" class="form-tip">扫描登记的接口以代码为准</div>
    </a-form-item>
    <a-form-item label="名称">
      <a-input v-model:value="apiForm.name" :maxlength="100" placeholder="展示用名称（可选）" />
    </a-form-item>
    <a-form-item label="模块">
      <a-input v-model:value="apiForm.module" :maxlength="50" placeholder="如 智能体（可自定义归类）" />
    </a-form-item>
    <a-form-item label="所属菜单（可多选）">
      <a-tree-select v-model:value="apiMenuSelectValue" multiple tree-checkable :tree-check-strictly="true"
                     :tree-data="menuSelectTree" :field-names="{ label: 'name', value: 'id', children: 'children' }"
                     allow-clear tree-default-expand-all :max-tag-count="4" style="width:100%"
                     placeholder="不选择 = 归入「其他接口」分组" />
      <div class="form-tip">决定接口挂在哪个菜单下，不影响鉴权</div>
    </a-form-item>
  </a-form>
</a-modal>

<!-- ==================== 批量归属菜单 ==================== -->
<a-modal v-model:open="batchModal" title="批量归属菜单" :width="460"
         :confirm-loading="batchSaving" ok-text="应用" cancel-text="取消" @ok="saveBatchMenu">
  <p class="form-tip" style="margin-top:0">
    将 {{ selectedApiIds.length }} 个接口的所属菜单设为下面所选（覆盖原有归属）。归属只影响权限页分组，不影响鉴权。
  </p>
  <a-tree-select v-model:value="batchMenuIds" multiple tree-checkable :tree-check-strictly="true"
                 :tree-data="menuSelectTree" :field-names="{ label: 'name', value: 'id', children: 'children' }"
                 allow-clear tree-default-expand-all :max-tag-count="4" style="width:100%"
                 placeholder="不选择 = 清空归属" />
</a-modal>

<!-- ==================== 角色弹窗 ==================== -->
<a-modal v-model:open="roleModal" :title="roleForm.isEdit ? '编辑角色' : '新建角色'" :width="480"
         :confirm-loading="saving" ok-text="保存" cancel-text="取消" @ok="saveRole">
  <a-form layout="vertical" style="margin-top:4px">
    <a-form-item label="角色编码">
      <a-input v-model:value="roleForm.code" :disabled="roleForm.isEdit"
               placeholder="小写字母开头，如 editor（建后不可修改）" />
    </a-form-item>
    <a-form-item label="角色名称">
      <a-input v-model:value="roleForm.name" :maxlength="50" placeholder="如 内容编辑" />
    </a-form-item>
    <a-form-item label="描述（可选）">
      <a-input v-model:value="roleForm.description" :maxlength="255" placeholder="角色说明" />
    </a-form-item>
    <a-form-item label="管理员级">
      <a-switch v-model:checked="roleAdmin" :disabled="!!roleForm.builtin" checked-children="是" un-checked-children="否" />
      <div class="form-tip">管理员级默认拥有全部动作</div>
    </a-form-item>
    <a-form-item v-if="!roleForm.builtin" label="状态">
      <a-radio-group v-model:value="roleForm.status" button-style="solid" size="small">
        <a-radio-button :value="1">启用</a-radio-button>
        <a-radio-button :value="0">停用</a-radio-button>
      </a-radio-group>
      <div class="form-tip">停用后只剩问答白名单能力</div>
    </a-form-item>
    <a-form-item label="数据范围">
      <a-select v-model:value="roleForm.scopeType" style="width:100%"
                :options="[
                  { label: '本人创建的（默认）', value: 'own' },
                  { label: '本部门创建的可读', value: 'department' },
                  { label: '本部门及下级部门创建的可读', value: 'department_and_children' },
                  { label: '全部资源可读（只读口径）', value: 'all' }]" />
      <div class="form-tip">范围只授予查看权</div>
    </a-form-item>
    <a-form-item v-if="roleForm.scopeType.startsWith('department')" label="生效部门">
      <a-select v-model:value="roleForm.scopeDepartmentId" :options="scopeDeptOptions" allow-clear
                placeholder="空 = 按成员自己的部门判定" style="width:100%" />
    </a-form-item>
  </a-form>
</a-modal>

<effective-permissions-modal v-model:open="effectiveOpen" :initial-uid="effectiveUid" :catalog="catalog" />
</template>

<script setup>
import { inject } from 'vue'
import EffectivePermissionsModal from '../../components/permissions/EffectivePermissionsModal.vue'
import { renderLabel, iconOptions, filterIcon, iconOf } from './permissionsMeta'

// 四个弹窗（从 PermissionsPage.vue 抽出）：菜单 / 接口 / 批量归属菜单 / 角色 + 有效权限查询。
// 只做渲染；保存逻辑在各 use* 域模块里。
const {
  menuModal, menuForm, saving, saveMenu, parentTreeData,
  apiModal,
  apiForm, apiMenuSelectValue, menuSelectTree, saveApi, batchModal,
  batchSaving, selectedApiIds, batchMenuIds, saveBatchMenu, roleModal,
  roleForm, roleAdmin, scopeDeptOptions, saveRole, effectiveOpen, effectiveUid,
  catalog
} = inject('permPageCtx')
</script>

<style scoped src="./PermissionsPage.css"></style>
