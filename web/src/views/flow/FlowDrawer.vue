<template>
  <a-drawer v-model:open="drawer" :title="selected ? `${TYPE_META[selected.data.nodeType]?.label || ''} · ${selected.id}` : ''"
            width="460" destroy-on-close @close="closeDrawer">
    <a-tabs v-if="selected" v-model:active-key="drawerTab">
      <a-tab-pane key="config" tab="属性">
        <div class="wf-form">
          <!-- 节点说明卡：类型色图标 + 一句话作用 + 输出/入参键（下游引用什么一眼看到，不必猜） -->
          <div class="wf-node-brief" :style="{ '--nc': colorOf(selected.data.nodeType) }">
            <span class="wf-node-ico" :style="{ background: tint(colorOf(selected.data.nodeType)), color: colorOf(selected.data.nodeType) }">
              <span class="wf-node-icon">{{ TYPE_META[selected.data.nodeType]?.icon }}</span>
            </span>
            <div class="wf-brief-body">
              <div class="wf-brief-title">
                {{ TYPE_META[selected.data.nodeType]?.label }}
                <span class="wf-node-id">{{ selected.id }}</span>
              </div>
              <div class="wf-brief-desc">{{ TYPE_META[selected.data.nodeType]?.brief }}</div>
              <div v-if="briefOut.length" class="wf-brief-out">
                <span class="wf-out-label">{{ selected.data.nodeType === 'start' ? '入参' : '输出' }}</span>
                <code v-for="k in briefOut" :key="k">{{ k }}</code>
              </div>
            </div>
          </div>

          <!-- start：入参列表 -->
          <template v-if="selected.data.nodeType === 'start'">
            <div class="wf-form-item"><label>入参定义</label></div>
            <div v-for="(p, i) in editConfig.inputs" :key="i" class="wf-rows">
              <a-input v-model:value="p.key" placeholder="参数名，如 question" class="wf-row-grow" />
              <!-- 必填：checkbox 文字禁换行（行内空间紧张时"必填"会被压成竖排） -->
              <a-checkbox v-model:checked="p.required" class="wf-req-cb" title="运行时此入参必填">必填</a-checkbox>
              <button class="app-btn ghost small wf-row-del" @click="editConfig.inputs.splice(i, 1)">删</button>
              <!-- 类型与说明（可选）：工作流挂为智能体工具时，入参 schema 由这两项生成；
                   缺省 string、说明缺省用参数名——存量工作流不填这两项，行为零变化 -->
              <a-select v-model:value="p.type" class="wf-row-type" :options="INPUT_TYPES"
                        placeholder="类型" size="small" allow-clear title="挂为智能体工具时的入参类型" />
              <a-input v-model:value="p.desc" placeholder="给模型看的参数说明（可选）" class="wf-row-desc" />
            </div>
            <button class="app-btn ghost small" @click="editConfig.inputs.push({ key: '', required: true })">+ 添加入参</button>
            <div class="wf-hint">运行时填写；下游用 <code v-pre>{{start.参数名}}</code> 引用</div>
          </template>

          <!-- end：出参映射 -->
          <template v-else-if="selected.data.nodeType === 'end'">
            <div class="wf-form-item"><label>出参映射</label></div>
            <div v-for="(o, i) in editConfig.outputs" :key="i" class="wf-rows">
              <a-input v-model:value="o.key" placeholder="输出名，如 answer" class="wf-row-key" />
              <a-input v-model:value="o.value" class="wf-row-value"
                       :placeholder="LBB + 'llm.answer' + RBB + ' 或固定文本'" />
              <button class="app-btn ghost small wf-row-del" @click="editConfig.outputs.splice(i, 1)">删</button>
            </div>
            <button class="app-btn ghost small" @click="editConfig.outputs.push({ key: '', value: '' })">+ 添加出参</button>
            <div class="wf-hint">可写变量 <code v-pre>{{nodeId.key}}</code> 或固定文本</div>
          </template>

          <!-- llm -->
          <template v-else-if="selected.data.nodeType === 'llm'">
            <div class="wf-form-item"><label>模型</label>
              <ModelSelect v-model="editConfig.modelRef" type="chat" width="100%" inherit-label="跟随个人默认模型"
                           inherit-resolve="personalDefault" />
            </div>
            <div class="wf-form-item"><label>Prompt（支持 <code v-pre>{{nodeId.key}}</code> 引用，可直接选）</label>
              <a-textarea v-model:value="editConfig.prompt" :rows="7"
                          :placeholder="'如：基于以下资料回答问题：{{retrieval.text}}\n\n问题：{{start.question}}'" />
              <a-select v-if="refGroups.length" class="wf-ref-pick" size="small" :value="null"
                        :options="refGroups" show-search option-filter-prop="label"
                        placeholder="+ 插入上游引用（选节点 · 输出键）" @change="v => insertRef('prompt', v, '\n')" />
            </div>
            <div class="wf-form-item"><label>温度</label>
              <a-input-number v-model:value="editConfig.temperature" :min="0" :max="2" :step="0.1" style="width: 180px"
                              :placeholder="temperaturePh" />
            </div>
            <div class="wf-form-item"><label>超时（秒，留空默认 600；到时按节点失败终止）</label>
              <a-input-number v-model:value="editConfig.timeoutSeconds" :min="1" :max="3600" style="width: 140px" />
            </div>
            <div class="wf-hint">下游用 <code>{{ LBB + selected.id + '.answer' + RBB }}</code> 引用本节点回答。</div>
          </template>

          <!-- retrieval -->
          <template v-else-if="selected.data.nodeType === 'retrieval'">
            <div class="wf-form-item"><label>检索词（支持 <code v-pre>{{nodeId.key}}</code> 引用，可直接选）</label>
              <a-input v-model:value="editConfig.query" :placeholder="'如：{{start.question}}'" />
              <a-select v-if="refGroups.length" class="wf-ref-pick" size="small" :value="null"
                        :options="refGroups" show-search option-filter-prop="label"
                        placeholder="+ 插入上游引用（选节点 · 输出键）" @change="v => insertRef('query', v, ' ')" />
            </div>
            <div class="wf-form-item"><label>知识库范围（不选 = 全部）</label>
              <a-select v-model:value="editConfig.kbIds" mode="multiple" style="width: 100%" allow-clear
                        placeholder="全部知识库" :options="kbOptions" />
            </div>
            <div class="wf-form-item"><label>召回条数</label>
              <a-input-number v-model:value="editConfig.topK" :min="1" :max="20" style="width: 140px" />
            </div>
            <div class="wf-form-item"><label>低分过滤 minScore</label>
              <a-input-number v-model:value="editConfig.minScore" :min="0" :max="2" :step="0.05" style="width: 180px"
                              :placeholder="minScorePh" />
              <div class="wf-hint">低于此分的块不入结果，也不占召回名额</div>
            </div>
            <div class="wf-hint"><code>text</code> 是可直接拼进提示词的拼接文本；<code>chunks</code> 保留结构（标题/路径/得分），<code>count</code> 是命中数。</div>
          </template>

          <!-- kb_write -->
          <template v-else-if="selected.data.nodeType === 'kb_write'">
            <div class="wf-form-item"><label>目标知识库（只有你创建的库可写）</label>
              <a-select v-model:value="editConfig.kbId" style="width: 100%" show-search option-filter-prop="label"
                        placeholder="选择要写入的知识库" :options="kbOptions" />
            </div>
            <div class="wf-form-item"><label>写入模式</label>
              <a-radio-group v-model:value="editConfig.mode">
                <a-radio value="create">新建文档</a-radio>
                <a-radio value="update">更新已有文档</a-radio>
              </a-radio-group>
            </div>
            <div v-if="editConfig.mode === 'update'" class="wf-form-item"><label>文档ID（支持引用上游输出）</label>
              <a-input v-model:value="editConfig.docId" :placeholder="'如：{{http.docId}}'" />
              <a-select v-if="refGroups.length" class="wf-ref-pick" size="small" :value="null"
                        :options="refGroups" show-search option-filter-prop="label"
                        placeholder="+ 插入上游引用（选节点 · 输出键）" @change="v => insertRef('docId', v, ' ')" />
              <div class="wf-hint">只换内容并重新解析（不含网页文档）。</div>
            </div>
            <div class="wf-form-item"><label>文档标题（支持 <code v-pre>{{nodeId.key}}</code> 引用）</label>
              <a-input v-model:value="editConfig.title" :disabled="editConfig.mode === 'update'"
                       :placeholder="editConfig.mode === 'update' ? '更新模式不改动标题' : '如：{{start.title}}'" />
              <a-select v-if="editConfig.mode !== 'update' && refGroups.length" class="wf-ref-pick" size="small" :value="null"
                        :options="refGroups" show-search option-filter-prop="label"
                        placeholder="+ 插入上游引用（选节点 · 输出键）" @change="v => insertRef('title', v, ' ')" />
            </div>
            <div class="wf-form-item"><label>文档内容（支持 <code v-pre>{{nodeId.key}}</code> 引用）</label>
              <a-textarea v-model:value="editConfig.content" :rows="6"
                          :placeholder="'如：{{retrieval.text}} 或 {{llm.answer}}'" />
              <a-select v-if="refGroups.length" class="wf-ref-pick" size="small" :value="null"
                        :options="refGroups" show-search option-filter-prop="label"
                        placeholder="+ 插入上游引用（选节点 · 输出键）" @change="v => insertRef('content', '\n' + v)" />
            </div>
            <div class="wf-hint">异步解析入库；输出 <code>docId</code> 供下游引用。</div>
          </template>

          <!-- condition -->
          <template v-else-if="selected.data.nodeType === 'condition'">
            <div class="wf-form-item"><label>分支（按声明序求值，首个命中生效）</label></div>
            <div v-for="(b, i) in editConfig.branches" :key="i" class="wf-branch">
              <div class="wf-rows">
                <a-input v-model:value="b.key" placeholder="分支键，如 ok" class="wf-row-key" />
                <button class="app-btn ghost small" @click="removeBranch(i)">删</button>
              </div>
              <a-input v-if="b.key !== 'else'" v-model:value="b.expr"
                       :placeholder="'表达式，如 {{llm.answer}}.length() > 0'" />
              <div v-else class="wf-hint" style="margin-top:4px">else 为默认分支，无需表达式。</div>
            </div>
            <button class="app-btn ghost small" @click="editConfig.branches.push({ key: '', expr: '' })">+ 添加分支</button>
            <div class="wf-hint">
              表达式为 SpEL 安全子集：引用写 <code v-pre>{{nodeId.key}}</code>；可用
              <code>.length()</code>、<code>.contains('…')</code>、<code>.isEmpty()</code>、比较与 and/or/not（not 取反要加括号）。
              每个分支需连一条出边（连线时选分支键）。
            </div>
          </template>

          <!-- http -->
          <template v-else-if="selected.data.nodeType === 'http'">
            <div class="wf-form-item"><label>请求方法</label>
              <a-select v-model:value="editConfig.method" style="width: 140px"
                        :options="['GET', 'POST', 'PUT', 'DELETE'].map(m => ({ value: m, label: m }))" />
            </div>
            <div class="wf-form-item"><label>URL（仅公网 http/https，重定向逐跳校验）</label>
              <a-input v-model:value="editConfig.url" :placeholder="'https://api.example.com/data?q={{start.question}}'" />
              <a-select v-if="refGroups.length" class="wf-ref-pick" size="small" :value="null"
                        :options="refGroups" show-search option-filter-prop="label"
                        placeholder="+ 插入上游引用（选节点 · 输出键）" @change="v => insertRef('url', v, '')" />
            </div>
            <div class="wf-form-item">
              <label>请求头</label>
              <button class="app-btn ghost small" @click="openCredentials">🔑 管理凭据</button>
            </div>
            <div v-for="(h, i) in editConfig.headers" :key="i" class="wf-rows">
              <a-input v-model:value="h.key" placeholder="Header" class="wf-row-key" />
              <a-input v-model:value="h.value" placeholder="值（支持引用 / 凭据）" class="wf-row-value" />
              <a-popover v-if="credentialNames.length" trigger="click" placement="bottomRight">
                <template #content>
                  <div class="sel-panel">
                    <div class="sel-head"><span class="sel-title">插入凭据</span></div>
                    <div class="sel-list">
                      <div v-for="cn in credentialNames" :key="cn" class="sel-item" @click="insertCredential(i, cn)">
                        <span class="sel-label">{{ cn }}</span>
                      </div>
                    </div>
                  </div>
                </template>
                <button class="app-btn ghost small" title="插入凭据引用">🔑</button>
              </a-popover>
              <button class="app-btn ghost small" @click="editConfig.headers.splice(i, 1)">删</button>
            </div>
            <button class="app-btn ghost small" @click="editConfig.headers.push({ key: '', value: '' })">+ 添加请求头</button>
            <div class="wf-hint">
              Header 值可写 <code v-pre>{{credential:名称}}</code>：运行时按运行发起人解密填入，
              明文不进 DSL、不进运行 trace；未配置该名称会直接报错。
            </div>
            <div v-if="editConfig.method !== 'GET'" class="wf-form-item" style="margin-top:8px"><label>请求体（支持引用）</label>
              <a-textarea v-model:value="editConfig.body" :rows="4" placeholder="原始请求体，如 JSON" />
              <a-select v-if="refGroups.length" class="wf-ref-pick" size="small" :value="null"
                        :options="refGroups" show-search option-filter-prop="label"
                        placeholder="+ 插入上游引用（选节点 · 输出键）" @change="v => insertRef('body', v, '\n')" />
            </div>
            <div class="wf-form-item"><label>超时（ms，1s~60s）</label>
              <a-input-number v-model:value="editConfig.timeoutMs" :min="1000" :max="60000" :step="1000" style="width: 140px" />
            </div>
            <div class="wf-form-item"><label>渲染抓取（SPA 页面）</label>
              <a-checkbox v-model:checked="editConfig.render">用无头浏览器执行 JS 后取内容</a-checkbox>
              <div class="wf-hint" style="margin-top:4px">前端渲染页面（抓到的只有"启用 JavaScript"壳）勾选此项；需沙盒开启，且超时下限 30s。注意：目标站反爬（如百度安全验证）仍会拦截。</div>
            </div>
            <div class="wf-hint">state 截断 2 万字符，渲染模式截 3 万。</div>
          </template>

          <!-- code -->
          <template v-else-if="selected.data.nodeType === 'code'">
            <div class="wf-form-item"><label>语言</label>
              <a-select v-model:value="editConfig.language" style="width: 140px"
                        :options="[{ value: 'python', label: 'Python' }, { value: 'node', label: 'Node' }]" />
            </div>
            <div class="wf-form-item"><label>代码（原样执行，不做变量渲染）</label>
              <a-textarea v-model:value="editConfig.code" :rows="10"
                          :placeholder="codePlaceholder" />
            </div>
            <div class="wf-form-item"><label>超时（秒，1~300）</label>
              <a-input-number v-model:value="editConfig.timeoutSeconds" :min="1" :max="300" style="width: 140px" />
            </div>
            <div class="wf-hint">
              依赖沙盒（设置页「沙盒 API 与工作流节点」开关）；非 0 退出码视为节点失败，stdout 在 <code>output</code> 里。
            </div>
          </template>

          <!-- subagent -->
          <template v-else-if="selected.data.nodeType === 'subagent'">
            <div class="wf-form-item"><label>智能体（可见性按运行发起人）</label>
              <a-select v-model:value="editConfig.agentId" style="width: 100%" show-search option-filter-prop="label"
                        placeholder="选择要委派的智能体" :options="agentOptions" />
            </div>
            <div class="wf-form-item"><label>指令（支持 <code v-pre>{{nodeId.key}}</code> 引用，可直接选）</label>
              <a-textarea v-model:value="editConfig.prompt" :rows="6"
                          :placeholder="'如：请基于你的知识库回答：{{start.question}}'" />
              <a-select v-if="refGroups.length" class="wf-ref-pick" size="small" :value="null"
                        :options="refGroups" show-search option-filter-prop="label"
                        placeholder="+ 插入上游引用（选节点 · 输出键）" @change="v => insertRef('prompt', v, '\n')" />
            </div>
            <div class="wf-form-item"><label>模型（留空走发起人个人默认）</label>
              <ModelSelect v-model="editConfig.modelRef" type="chat" width="100%" inherit-label="跟随个人默认模型"
                           inherit-resolve="personalDefault" />
            </div>
            <div class="wf-hint">复用完整问答管线，回答在 <code>answer</code>。</div>
          </template>

          <!-- approval -->
          <template v-else-if="selected.data.nodeType === 'approval'">
            <div class="wf-form-item"><label>审批提示（给人看的内容，支持引用）</label>
              <a-textarea v-model:value="editConfig.prompt" :rows="5"
                          :placeholder="'如：以下回答即将交付，请确认：\n{{llm.answer}}'" />
              <a-select v-if="refGroups.length" class="wf-ref-pick" size="small" :value="null"
                        :options="refGroups" show-search option-filter-prop="label"
                        placeholder="+ 插入上游引用（选节点 · 输出键）" @change="v => insertRef('prompt', v, '\n')" />
            </div>
            <div class="wf-form-item"><label>超时（秒，超时按拒绝终止本轮运行）</label>
              <a-input-number v-model:value="editConfig.timeoutSeconds" :min="30" :max="86400" style="width: 160px" />
            </div>
            <div class="wf-hint">
              分支固定为 <code>approve</code> / <code>reject</code>，各连一条出边（批准走 approve、拒绝走 reject）。
              运行到此挂起，在运行详情的审批卡上裁决后从断点续跑（已完成节点不重复执行）。
            </div>
          </template>

          <!-- loop -->
          <template v-else-if="selected.data.nodeType === 'loop'">
            <div class="wf-form-item"><label>最大迭代次数（防回跳失控）</label>
              <a-input-number v-model:value="editConfig.maxLoops" :min="1" :max="100" style="width: 140px" />
            </div>
            <div class="wf-form-item"><label>分支（按声明序求值；某分支的出边指回前面的节点即构成循环）</label></div>
            <div v-for="(b, i) in editConfig.branches" :key="i" class="wf-branch">
              <div class="wf-rows">
                <a-input v-model:value="b.key" placeholder="分支键，如 retry" class="wf-row-key" />
                <button class="app-btn ghost small" @click="removeBranch(i)">删</button>
              </div>
              <a-input v-if="b.key !== 'else'" v-model:value="b.expr"
                       :placeholder="'表达式，如 {{llm.answer}}.contains(\'DONE\') == false'" />
              <div v-else class="wf-hint" style="margin-top:4px">else 为默认分支，无需表达式。</div>
            </div>
            <button class="app-btn ghost small" @click="editConfig.branches.push({ key: '', expr: '' })">+ 添加分支</button>
            <div class="wf-hint">
              表达式语法同条件分支；超过最大迭代次数即失败终止（当前轮次可见于 trace 的 loopCount）。
            </div>
          </template>

          <!-- template -->
          <template v-else-if="selected.data.nodeType === 'template'">
            <div class="wf-form-item"><label>模板（聚合多路上游输出拼 prompt）</label>
              <a-textarea v-model:value="editConfig.template" :rows="8"
                          :placeholder="'视角一要点：{{subagent_1.answer}}\n\n视角二要点：{{subagent_2.answer}}\n\n请综合以上视角回答：{{start.question}}'" />
              <a-select v-if="refGroups.length" class="wf-ref-pick" size="small" :value="null"
                        :options="refGroups" show-search option-filter-prop="label"
                        placeholder="+ 插入上游引用（选节点 · 输出键）" @change="v => insertRef('template', v, '\n')" />
            </div>
            <div class="wf-hint">结果在 <code>text</code>，可接模型或直接作答。</div>
          </template>

          <!-- skill（第 3 期）：技能全文注入下游上下文 -->
          <template v-else-if="selected.data.nodeType === 'skill'">
            <div class="wf-form-item"><label>技能（可多选，全文注入下游模型上下文）</label>
              <a-select v-model:value="editConfig.skills" mode="multiple" size="small" style="width:100%"
                        :options="skillOptions" show-search option-filter-prop="label"
                        placeholder="选择你名下的技能（不含已停用的）" />
            </div>
            <div class="wf-hint">
              输出 <code>text</code>：把所选技能全文拼成一段「按技能要求作答」的上下文，下游 LLM 节点用
              <code v-pre>{{skill_1.text}}</code> 引用即可；运行时取用发起人自己名下的技能。
            </div>
          </template>

          <!-- mcp（第 3 期）：调用 MCP 工具 -->
          <template v-else-if="selected.data.nodeType === 'mcp'">
            <div class="wf-form-item"><label>MCP 服务（你名下已启用的）</label>
              <a-select v-model:value="editConfig.server" size="small" style="width:100%"
                        :options="mcpServerOptions" show-search option-filter-prop="label"
                        placeholder="选择 MCP 服务" @change="onMcpServerChange" />
            </div>
            <div class="wf-form-item"><label>工具</label>
              <a-select v-model:value="editConfig.tool" size="small" style="width:100%"
                        :options="mcpToolOptions" show-search option-filter-prop="label"
                        :disabled="!editConfig.server" placeholder="选择该服务下的工具" />
            </div>
            <div class="wf-form-item"><label>参数（支持 <code v-pre>{{nodeId.key}}</code> 引用）</label></div>
            <div v-for="(a, i) in editConfig.args" :key="i" class="wf-rows">
              <a-input v-model:value="a.key" size="small" placeholder="参数名" style="width:38%" />
              <a-input v-model:value="a.value" size="small" placeholder="值 / {{nodeId.key}}" style="width:44%" />
              <button class="app-btn ghost small" @click="editConfig.args.splice(i, 1)">删</button>
            </div>
            <button class="app-btn ghost small" @click="editConfig.args.push({ key: '', value: '' })">+ 添加参数</button>
            <div class="wf-hint">
              输出 <code>result</code>（工具返回文本）。只调用你名下已启用的服务：服务未启用、连接失败或不属于当前用户会直接报错。
            </div>
          </template>
        </div>
        <!-- M5 节点级失败重试：所有执行型节点通用（start/end 无执行体不显示）；0=不重试 -->
        <div v-if="selected && !['start', 'end'].includes(selected.data.nodeType)" class="wf-retry-row">
          <span class="wf-hint" style="margin:0">失败自动重试，记录在运行记录里</span>
          <a-input-number v-model:value="editConfig.retries" :min="0" :max="3" :step="1" style="width: 150px"
                          placeholder="0" addon-before="重试" />
        </div>
        <div class="wf-drawer-actions">
          <button v-if="!readonly" class="app-btn small" @click="applyConfig">应用到画布</button>
        </div>
      </a-tab-pane>

      <a-tab-pane key="run" tab="运行输出">
        <!-- 排队中（第 2 期）：并发满时进入队列，可取消（条件更新 queued→failed） -->
        <div v-if="runResult?.status === 'queued'" class="wf-queued-card">
          <a-spin size="small" />
          <span class="wf-queued-txt">已进入运行队列，等待执行…</span>
          <button class="app-btn ghost small" @click="doCancelQueued">取消排队</button>
        </div>
        <!-- 人工审核审批卡：run 挂起在 waiting_approval 时出现，裁决即续跑 -->
        <div v-if="runResult?.status === 'waiting_approval' && approvalInfo" class="wf-approval-card">
          <div class="wf-approval-head"><span class="wf-node-ico" style="background: rgba(250, 140, 22, 0.12); color: #d4380d"><span class="wf-node-icon">✋</span></span> 等待人工审核</div>
          <div class="wf-approval-prompt">{{ approvalInfo.prompt || approvalInfo.requestArgs }}</div>
          <div class="wf-approval-meta">
            <span v-if="approvalInfo.createdAt">挂起于 {{ fmtTime(approvalInfo.createdAt) }}</span>
            <span>超时按拒绝终止本轮</span>
          </div>
          <div class="wf-approval-actions">
            <button class="app-btn small" :disabled="busy" @click="doApprove(true)">✓ 批准（approve）</button>
            <button class="app-btn danger small" :disabled="busy" @click="doApprove(false)">✕ 拒绝（reject）</button>
          </div>
        </div>
        <template v-if="nodeTrace">
          <div class="wf-trace-meta">
            <a-tag :color="traceTagColor(nodeTrace.status)">{{ traceTagText(nodeTrace.status) }}</a-tag>
            <span>耗时 {{ fmtMs(nodeTrace.elapsedMs) }}</span>
            <span v-if="nodeTrace.promptTokens != null">入 {{ nodeTrace.promptTokens }} tokens</span>
            <span v-if="nodeTrace.completionTokens != null">出 {{ nodeTrace.completionTokens }} tokens</span>
          </div>
          <div v-if="nodeTrace.error" class="wf-trace-error">{{ nodeTrace.error }}</div>
          <div v-if="nodeTrace.input && Object.keys(nodeTrace.input).length" class="wf-trace-block">
            <div class="wf-trace-label">输入</div>
            <pre class="wf-trace-pre">{{ JSON.stringify(nodeTrace.input, null, 2) }}</pre>
          </div>
          <div v-if="nodeTrace.output" class="wf-trace-block">
            <div class="wf-trace-label">输出</div>
            <pre class="wf-trace-pre">{{ JSON.stringify(nodeTrace.output, null, 2) }}</pre>
          </div>
        </template>
        <div v-else class="wf-hint">还没有运行记录——点工具栏「运行」试一次。</div>
      </a-tab-pane>
    </a-tabs>
  </a-drawer>
</template>

<script setup>
// @ts-check
// 工作流右侧抽屉（从 FlowEditor.vue 抽出）：属性编辑（14 类节点的表单）+ 运行输出/节点记录。
//
// 抽出理由：约 390 行模板，是这一页最厚的一块；状态与动作全部由页面 provide 的 wfPageCtx 下发。

import { inject } from 'vue'
import ModelSelect from '../../components/ModelSelect.vue'

const ctx = inject('wfPageCtx')
const {
  drawer, drawerTab, selected, editConfig, busy, colorOf, tint, TYPE_META,
  briefOut, refGroups, insertRef, INPUT_TYPES, kbOptions, agentOptions,
  skillOptions, mcpServerOptions, mcpToolOptions, onMcpServerChange,
  minScorePh, temperaturePh, removeBranch, applyConfig, closeDrawer,
  nodeTrace, runResult, approvalInfo, doApprove, doCancelQueued,
  fmtTime, fmtMs, traceTagColor, traceTagText,
  insertCredential, openCredentials,
  credentialNames, LBB, RBB, readonly
} = ctx

/** code 节点默认提示（多行文案写在脚本里，模板只挂一个名字，免去引号转义） */
const codePlaceholder = '# Python 示例\nvalue = "处理结果"\nprint(value)'
</script>

<style scoped src="./FlowEditor.css"></style>
