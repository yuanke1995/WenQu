<template>
<a-drawer v-model:open="verOpen" title="配置历史版本" :width="'min(680px, 94vw)'" destroy-on-close>
      <p class="ap-block-hint" style="margin-top:0">
        每次保存都会留下一份配置快照。回滚会把历史版本的配置重新应用（并生成一条新的版本记录）——
        历史版本本身不会被改写，回滚动作也可以再回滚。
      </p>
      <a-spin :spinning="verLoading">
        <div v-if="verList.length" class="ap-ver-list">
          <div v-for="v in verList" :key="v.version" class="ap-ver-item" :class="{ cur: v.current }">
            <div class="ap-ver-head" @click="toggleVer(v.version)">
              <span class="ap-ver-no">v{{ v.version }}</span>
              <span v-if="v.current" class="ap-ver-cur">当前</span>
              <span class="ap-ver-reason">{{ v.reason || '保存' }}</span>
              <span class="ap-ver-changes">{{ (v.changes || []).length ? `${v.changes.length} 项变更` : '无变更' }}</span>
              <span class="ap-ver-time">{{ fmtTime(v.createTime) }}</span>
              <down-outlined class="ap-ver-caret" :class="{ open: verExpanded.includes(v.version) }" />
            </div>
            <div v-if="verExpanded.includes(v.version)" class="ap-ver-body">
              <div v-if="!(v.changes || []).length" class="ap-ver-empty">与上一版相比没有字段变化。</div>
              <table v-else class="ap-ver-diff">
                <tbody>
                  <tr v-for="c in v.changes" :key="c.field">
                    <td class="ap-ver-lbl">{{ c.label }}</td>
                    <td class="ap-ver-old" :title="c.from">{{ clip(c.from) || '（空）' }}</td>
                    <td class="ap-ver-arrow">→</td>
                    <td class="ap-ver-new" :title="c.to">{{ clip(c.to) || '（空）' }}</td>
                  </tr>
                </tbody>
              </table>
              <div v-if="!v.identical" class="ap-ver-act">
                <button class="app-btn ghost small" :disabled="verRolling === v.version" @click="doRollback(v)">
                  {{ verRolling === v.version ? '回滚中…' : `回滚到此版本` }}
                </button>
              </div>
              <div v-else class="ap-ver-act ap-ver-same">内容与当前配置一致，无需回滚</div>
            </div>
          </div>
        </div>
        <div v-else-if="!verLoading" class="ap-ver-none">暂无历史版本</div>
      </a-spin>
    </a-drawer>
</template>

<script setup>
// 配置历史版本抽屉（每次保存落一版快照，可查字段级 diff、一键回滚）：从 AgentsPage.vue 抽出。
import { inject } from 'vue'
import { DownOutlined } from '@ant-design/icons-vue'
import { clip, fmtTime } from '../../agents/agentBasics'

const ctx = inject('agentPageCtx')
const { verOpen, verLoading, verList, verExpanded, verRolling, toggleVer, doRollback } = ctx
</script>

<style scoped src="./AgentsPage.css"></style>
