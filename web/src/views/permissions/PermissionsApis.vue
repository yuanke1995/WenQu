<template>
<div class="app-card pg-card pg-card-flush">
  <div class="app-list-bar in-card pg-api-bar">
    <div class="pg-seg" role="tablist" aria-label="按治理状态筛选">
      <button v-for="f in API_STATUS" :key="f.key" type="button" class="pg-seg-item"
              :class="{ on: apiStatus === f.key, warn: f.key === 'problem' && f.count() > 0 }"
              role="tab" :aria-selected="apiStatus === f.key" @click="apiStatus = f.key">
        {{ f.label }}<span class="pg-seg-n">{{ f.count() }}</span>
      </button>
    </div>
    <div class="pg-spacer"></div>
    <div class="pg-api-tools">
      <a-input v-model:value="apiKeyword" allow-clear size="small" class="pg-search"
               placeholder="搜索路径 / 接口名 / 授权点">
        <template #prefix><search-outlined class="pg-search-ic" /></template>
      </a-input>
      <a-select v-model:value="apiModule" size="small" show-search class="pg-module-select"
                :options="moduleSelectOptions" option-filter-prop="label" placeholder="全部模块" />
      <button class="app-btn ghost" type="button" @click="loadApis">刷新</button>
      <button class="app-btn" type="button" @click="openApiCreate"><plus-outlined /> 登记接口</button>
    </div>
  </div>

  <a-spin :spinning="apisLoading">
    <a-table :data-source="pagedApis" :row-key="r => r.id" size="middle" :pagination="false"
             :row-selection="{ selectedRowKeys: selectedApiIds, onChange: onSelectApis }">
      <a-table-column title="方法" key="method" width="78">
        <template #default="{ record }">
          <span class="method-pill" :class="'m-' + (record.method || 'ALL').toLowerCase()">{{ record.method }}</span>
        </template>
      </a-table-column>
      <a-table-column title="接口" key="iface">
        <template #default="{ record }">
          <div class="pg-iface">
            <code class="pg-path" :title="record.path">{{ record.path }}</code>
            <span v-if="record.builtin !== 1" class="app-pill violet pg-iface-src">手工</span>
          </div>
          <div v-if="record.name" class="pg-iface-sub">{{ record.name }}</div>
        </template>
      </a-table-column>
      <a-table-column title="授权点" key="perm" width="156">
        <template #default="{ record }">
          <template v-if="record.permissionCode">
            <a-tooltip :title="record.permissionCode">
              <b class="pg-perm-name">{{ permTitle(record.permissionCode) }}</b>
            </a-tooltip>
            <div class="pg-perm-sub">
              <template v-if="permRolesFailed">
                <button class="app-link-btn" @click="loadPermRoles">角色反查失败 · 重试</button>
              </template>
              <template v-else-if="!permRolesReady">
                <span class="pg-none">读取中…</span>
              </template>
              <template v-else-if="rolesOfPerm(record.permissionCode).length">
                <span class="pg-role-chip">{{ rolesOfPerm(record.permissionCode)[0] }}</span>
                <span v-if="rolesOfPerm(record.permissionCode).length > 1" class="pg-role-chip more">
                  +{{ rolesOfPerm(record.permissionCode).length - 1 }}
                </span>
              </template>
              <span v-else class="pg-none">未授予角色</span>
            </div>
          </template>
          <span v-else class="app-pill warn">未标注</span>
        </template>
      </a-table-column>
      <a-table-column title="治理状态" key="health" width="102">
        <template #default="{ record }">
          <a-tooltip :title="governanceOf(record).tip">
            <span class="app-pill" :class="governanceOf(record).tone">{{ governanceOf(record).label }}</span>
          </a-tooltip>
          <span v-if="governanceOf(record).more" class="pg-more">+{{ governanceOf(record).more }}</span>
        </template>
      </a-table-column>
      <a-table-column title="操作" key="action" width="92">
        <template #default="{ record }">
          <span class="pg-inline">
            <button class="app-link-btn" @click="openApiEdit(record)">编辑</button>
            <a-popconfirm :title="record.builtin === 1 ? '代码中仍存在的端点重启后会重新登记，确定删除？' : '确定删除该接口登记？'"
                          ok-text="删除" cancel-text="取消" @confirm="delApi(record.id)">
              <button class="app-link-btn danger">删除</button>
            </a-popconfirm>
          </span>
        </template>
      </a-table-column>

      <!-- 展开行：把授权点编码、完整角色与菜单列表收进按需展开，列表本身只留一列结论 -->
      <template #expandedRowRender="{ record }">
        <div class="pg-detail">
          <div class="pg-detail-item">
            <span class="pg-detail-k">授权点</span>
            <template v-if="record.permissionCode">
              <b>{{ permTitle(record.permissionCode) }}</b>
              <code class="pg-code">{{ record.permissionCode }}</code>
            </template>
            <span v-else class="pg-none">未标注</span>
          </div>
          <div class="pg-detail-item">
            <span class="pg-detail-k">已授权角色</span>
            <template v-if="rolesOfPerm(record.permissionCode || '').length">
              <span v-for="rc in rolesOfPerm(record.permissionCode)" :key="rc" class="pg-role-chip">{{ rc }}</span>
            </template>
            <span v-else-if="!permRolesReady" class="pg-none">读取中…</span>
            <span v-else-if="record.permissionCode" class="pg-none">暂未授予任何角色</span>
            <span v-else class="pg-none">—</span>
          </div>
          <div class="pg-detail-item">
            <span class="pg-detail-k">所属菜单</span>
            <template v-if="(record.menuIds || []).length">
              <span v-for="mid in (record.menuIds || [])" :key="mid" class="pg-role-chip">{{ menuNameOf(mid) }}</span>
            </template>
            <span v-else class="pg-none">未挂菜单</span>
          </div>
          <div class="pg-detail-item">
            <span class="pg-detail-k">模块 / 来源</span>
            <span>{{ record.module || '未归类' }}</span>
            <span class="pg-none">·</span>
            <span>{{ record.builtin === 1 ? '启动扫描登记' : '手工登记' }}</span>
          </div>
        </div>
      </template>
    </a-table>

    <div v-if="!pagedApis.length" class="pg-empty">
      {{ apiKeyword || apiModule || apiStatus !== 'all' ? '没有匹配的接口' : '暂无接口（启动时会自动扫描登记）' }}
    </div>

    <div class="pg-pager">
      <span>共 {{ filteredApis.length }} 条 · 第 {{ apiPage }} / {{ apiPageCount }} 页</span>
      <div class="pg-spacer"></div>
      <button class="pg-pbtn" type="button" :disabled="apiPage <= 1" @click="apiPage--">‹</button>
      <span class="pg-pbtn on">{{ apiPage }}</span>
      <button class="pg-pbtn" type="button" :disabled="apiPage >= apiPageCount" @click="apiPage++">›</button>
    </div>
  </a-spin>

  <div v-if="selectedApiIds.length" class="pg-bulk">
    <div class="pg-bulk-sel">
      已选 {{ selectedApiIds.length }} 个接口
      <span>· 批量归属菜单</span>
    </div>
    <div class="pg-spacer"></div>
    <button class="app-btn ghost" type="button" @click="selectedApiIds = []">取消选择</button>
    <button class="app-btn" type="button" @click="openBatchMenu">批量归属菜单</button>
  </div>
</div>
</template>

<script setup>
import { inject } from 'vue'
import { SearchOutlined, PlusOutlined } from '@ant-design/icons-vue'
// 接口页签（从 PermissionsPage.vue 抽出）：接口清单 + 治理状态 + 展开行明细 + 批量归属菜单。
// 只做渲染；筛选与治理判定在 usePermissionsApis。
const {
  view, API_STATUS, apiStatus, apiKeyword, apiModule,
  moduleSelectOptions, loadApis, openApiCreate, apisLoading, pagedApis,
  selectedApiIds, onSelectApis, permTitle, permRolesFailed, loadPermRoles,
  permRolesReady, rolesOfPerm, governanceOf, menuNameOf, filteredApis,
  apiPage, apiPageCount, openBatchMenu, openApiEdit, delApi
} = inject('permPageCtx')
</script>

<style scoped src="./PermissionsPage.css"></style>
