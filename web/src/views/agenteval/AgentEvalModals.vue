<template>
  <!-- 三个弹窗：运行确认 / 用例编辑 / 选择智能体建评测集 + 版本对比 -->
  <a-modal v-model:open="runConfirmOpen" :width="480" title="运行回归" ok-text="开始回归" :confirm-loading="starting"
           @ok="doStartRun" @cancel="runConfirmOpen = false">
    <div v-if="runTarget" class="rc-body">
      <div class="rc-line">智能体：<b>{{ runTarget.agentName }}</b> · 用例 <b>{{ runTarget.caseCount }}</b> 条</div>
      <div class="rc-line">预计模型调用：<b>{{ runTarget.caseCount * 2 }}</b> 次（每条 = 1 次作答 + {{ hasJudge ? 1 : 0 }} 次评判{{ hasJudge ? '' : '，未配置评判模型' }}）+ 每条 1 次检索</div>
      <div class="rc-line">预计耗时：约 {{ runMinutes }} 分钟；评测默认<b>只读</b>，不会执行需要人工确认的工具。</div>
      <div v-if="prefixCaseCount" class="rc-line muted">{{ prefixCaseCount }} 条用例带前文回放，前文计入作答上下文，token 消耗高于普通用例。</div>
      <div class="rc-line muted">评测调用的 token 按「智能体评测 / 对话问答」记入个人使用统计，可在那里核对。</div>
    </div>
  </a-modal>

  <a-modal v-model:open="caseEditorOpen" :width="560" :title="caseForm.id ? '编辑用例' : '新增用例'" ok-text="保存"
           :confirm-loading="caseSaving" @ok="saveCase" @cancel="caseEditorOpen = false">
    <div class="case-form">
      <div class="cf-row"><label>问题（一题一轮）</label>
        <a-textarea v-model:value="caseForm.question" :rows="2" :maxlength="2000" placeholder="例如：违约责任条款是否缺失？" /></div>
      <div class="cf-row"><label>期望引用 · 知识块 ID（每行一个，可留空；「会话采样」会自动填好）</label>
        <a-textarea v-model:value="caseForm.kbIds" :rows="3" placeholder="知识块 ID 列表" /></div>
      <div class="cf-row"><label>期望引用 · 文档 ID（每行一个，可留空）</label>
        <a-textarea v-model:value="caseForm.docIds" :rows="2" placeholder="文档 ID 列表" /></div>
      <div class="cf-row"><label>忠实度口径</label>
        <a-select v-model:value="caseForm.judgeMode" size="small" style="width:100%"
                  :options="[
                    { value: '', label: '自动（有期望引用→考知识库，无→考开放）' },
                    { value: 'strict', label: '考知识库：事实断言必须有资料/工具结果依据' },
                    { value: 'open', label: '考开放：只判矛盾与明显错误，常识不要求出处' }
                  ]" /></div>
      <div class="cf-row two">
        <div><label>备注 / 考察点</label><a-input v-model:value="caseForm.note" :maxlength="500" /></div>
        <div><label>启用</label><a-switch v-model:checked="caseForm.enabled" size="small" /></div>
      </div>
    </div>
  </a-modal>

  <a-modal v-model:open="createSuiteOpen" :width="420" title="为智能体建立评测集" :footer="null">
    <div class="pick-list">
      <div v-if="!unevaluatedAgents.length" class="empty-line">所有可见智能体都已建立评测集</div>
      <div v-for="a in unevaluatedAgents" :key="a.agentId" class="pick-row" @click="openAgent(a.agentId, 'suite')">
        <AgentAvatar :agent="{ icon: a.agentIcon, isBuiltin: a.isBuiltin }" :size="22" />
        <span class="agent-name">{{ a.agentName }}</span>
        <span class="sp"></span>
        <right-outlined class="ic" />
      </div>
    </div>
  </a-modal>

  <EvalCompareModal v-model:open="compareOpen" :agent-id="currentAgentId" :runs="runsRows" :initial-b="detail?.run?.id" />
</template>

<script setup>
// @ts-check
// 弹窗集合（从 AgentEvalPage.vue 抽出）：运行确认、用例编辑、建评测集选智能体、版本对比。
// 弹窗只是表单壳，状态与提交动作全部来自页面 provide 的 aePageCtx。

import { inject } from 'vue'
import { RightOutlined } from '@ant-design/icons-vue'
import AgentAvatar from '../../components/AgentAvatar.vue'
import EvalCompareModal from '../../components/agent/EvalCompareModal.vue'

const ctx = inject('aePageCtx')
const {
  runConfirmOpen, runTarget, starting, doStartRun, hasJudge, runMinutes, prefixCaseCount,
  caseEditorOpen, caseForm, caseSaving, saveCase,
  createSuiteOpen, unevaluatedAgents, openAgent,
  compareOpen, currentAgentId, runsRows, detail
} = ctx
</script>

<style scoped src="./AgentEvalPage.css"></style>
