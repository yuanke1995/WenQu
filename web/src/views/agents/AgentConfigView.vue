<template>
  <!-- 配置视图（独立整页）：运行方式 / 身份与角色 / 资料范围 / 能力 / 高级设置 / 生效摘要 -->
  <div class="app-page-head ap-edit-head">
        <button class="app-icon-btn" title="返回列表" aria-label="返回列表" @click="closeEdit"><arrow-left-outlined /></button>
        <div class="ap-head-main">
          <h1 class="app-page-title ap-title">{{ form.name || '未命名智能体' }}</h1>
          <div class="ap-head-chips">
            <span class="ap-head-chip">{{ summaryScope }}</span>
            <span v-if="modeChip" class="ap-head-chip">{{ modeChip }}</span>
            <span v-if="form.disabled === 1" class="ap-head-chip is-danger">已停用</span>
            <span class="ap-head-chip" :class="{ 'is-accent': capsOverriddenCount > 0 }">
              {{ capsOverriddenCount ? `${capsOverriddenCount} 处与系统默认不同` : '能力全部跟随系统默认' }}
            </span>
          </div>
        </div>
        <div class="ap-head-r">
          <a-tooltip v-if="canShowStar" :title="form.isDefault ? '当前默认智能体' : '设为默认智能体（对话页预选）'">
            <button class="app-icon-btn ap-star-btn" :class="{ 'is-default': form.isDefault }"
                    :disabled="form.isDefault" aria-label="设为默认" @click="doSetDefault(editingId)">
              <star-outlined />
            </button>
          </a-tooltip>
          <button v-if="editingId && !editingPreset" class="app-btn ghost small" @click="openEvalTab">
            <experiment-outlined style="margin-right:4px" />评测
          </button>
          <button v-if="editingId && !editingPreset" class="app-btn ghost small" @click="openVersions">
            <history-outlined style="margin-right:4px" />历史版本
          </button>
          <button class="app-btn ghost small" @click="closeEdit">取消</button>
          <button class="app-btn small" :disabled="saving" @click="save">{{ saving ? '保存中…' : '保存' }}</button>
        </div>
      </div>

      <div class="app-page-body">
        <div class="ap-layout">
          <a-form layout="vertical" class="ap-form">
            <!-- 运行方式 -->
            <section class="app-card">
              <div class="ap-sec-head">
                <h2 class="app-card-title"><apartment-outlined class="ap-sec-ic" />运行方式</h2>
              </div>
              <a-segmented v-model:value="runMode" :options="runModeOptions" class="ap-mode-seg" @change="onRunModeChange" />
              <p class="ap-hint ap-mode-note">{{ runModeHint }}</p>
              <!-- 停用开关：与「保存」解耦，点一下立即生效；新建的智能体默认启用，不露出这一行 -->
              <div v-if="editingId" class="ap-enable-row">
                <div class="ap-enable-main">
                  <b>启用状态</b>
                  <p class="ap-hint">停用后从对话页移除，已有会话、@ 与公开分享链接立即不可用；配置与历史版本保留，可随时启用。</p>
                </div>
                <a-switch :checked="form.disabled !== 1" :loading="disabledBusy"
                          checked-children="启用" un-checked-children="停用" @change="onEnabledSwitch" />
              </div>
            </section>

            <!-- 身份与角色 -->
            <section class="app-card">
              <h2 class="app-card-title"><idcard-outlined class="ap-sec-ic" />身份与角色</h2>
              <div class="ap-id-row">
                <a-popover v-if="!identityLocked" v-model:open="iconOpen" trigger="click"
                           placement="bottomLeft" :overlay-style="{ width: '300px' }">
                  <template #content>
                    <div class="ap-icon-grid">
                      <button v-for="opt in iconOptions" :key="opt.value || 'default'" type="button"
                              class="ap-icon-opt" :class="{ on: (form.icon || '') === opt.value }"
                              :title="opt.label" :aria-pressed="(form.icon || '') === opt.value"
                              @click="form.icon = opt.value; iconOpen = false">
                        <AgentAvatar :agent="{ icon: opt.value, isBuiltin: 0 }" :size="26" />
                      </button>
                    </div>
                  </template>
                  <button type="button" class="ap-avatar-btn" title="更换图标">
                    <AgentAvatar :agent="{ icon: form.icon, isBuiltin: form.isBuiltin }" :size="46" />
                    <span class="ap-avatar-pen"><edit-outlined /></span>
                  </button>
                </a-popover>
                <span v-else class="ap-avatar-btn is-locked" :title="form.isBuiltin === 1 ? '内置「问渠」图标固定' : '平台预置智能体图标固定'">
                  <AgentAvatar :agent="{ icon: form.icon, isBuiltin: form.isBuiltin }" :size="46" />
                </span>
                <div class="ap-id-name">
                  <label class="ap-field-label">名称</label>
                  <a-input v-model:value="form.name" :maxlength="200" :disabled="identityLocked"
                           placeholder="如：合同审查助手 / 运维排障 / 产品 FAQ" />
                  <div v-if="identityLocked" class="ap-hint">{{ form.isBuiltin === 1 ? '名称、用途与图标随产品固定。' : '平台预置助手：名称、图标、用途（子智能体）与系统提示词随产品固定，仅能力配置可改。' }}</div>
                </div>
              </div>

              <a-form-item label="描述" class="ap-field">
                <a-textarea v-model:value="form.description" :maxlength="500" :rows="2"
                            placeholder="写清职责范围与典型问题（如：负责《操作手册》的界面操作与表单填写问题）" />
              </a-form-item>
              <div class="ap-field ap-field-last">
                <div class="ap-prompt-head">
                  <label class="ap-field-label" style="margin:0">系统提示词</label>
                  <!-- 布局三档：编辑=全宽书写（长提示词不用挤半栏），分屏=边写边看，预览=纯阅读；选择记住，下次进来保持 -->
                  <a-radio-group v-if="!identityLocked" v-model:value="promptPane" size="small" class="ap-pane-mode">
                    <a-radio-button value="edit">编辑</a-radio-button>
                    <a-radio-button value="split">分屏</a-radio-button>
                    <a-radio-button value="preview">预览</a-radio-button>
                  </a-radio-group>
                </div>
                <MdPreview v-if="identityLocked" editor-id="ap-system-prompt-view" :model-value="form.systemPrompt"
                           :theme="mdTheme" class="ap-md-editor ap-md-preview" />
                <template v-else>
                  <MdEditor v-if="promptPane !== 'preview'" :key="promptPane" v-model="form.systemPrompt"
                            editor-id="ap-system-prompt" language="zh-CN" :theme="mdTheme" :toolbars="mdToolbars"
                            :no-prettier="true" :footers="[]" :preview="promptPane === 'split'" placeholder="填写后完全替换全局系统提示词；留空沿用全局"
                            class="ap-md-editor" @on-save="save" />
                  <MdPreview v-else editor-id="ap-system-prompt-view" :model-value="form.systemPrompt"
                             :theme="mdTheme" class="ap-md-editor ap-md-preview" />
                </template>
                <div class="ap-hint">{{ identityLocked ? '系统提示词随产品固定，不可修改。' : '支持 Markdown，' + saveKeyLabel() + ' 保存' }}</div>
              </div>
            </section>

            <!-- 资料范围 -->
            <section class="app-card">
              <h2 class="app-card-title"><database-outlined class="ap-sec-ic" />资料范围</h2>
              <template v-if="form.isBuiltin === 1">
                <div class="ap-kb-fixed"><span class="ap-chip">「问渠」知识库</span><span class="ap-chip">问渠使用手册</span></div>
                <div class="ap-hint" style="margin-top:8px">
                  固定检索你的默认知识库「问渠」与官方《问渠使用手册》：上传到「问渠」库的资料就是它的检索范围，不可改为其它库。
                </div>
              </template>
              <template v-else>
                <div class="ap-scope-cards">
                  <button v-for="opt in scopeOptions" :key="opt.value" type="button"
                          class="ap-scope-card" :class="{ on: scopeMode === opt.value }"
                          :aria-pressed="scopeMode === opt.value" @click="scopeMode = opt.value">
                    <span class="ap-scope-dot" />
                    <span class="ap-scope-text"><b>{{ opt.label }}</b><small>{{ opt.hint }}</small></span>
                  </button>
                </div>
                <div v-if="scopeMode === 'pick'" class="ap-kb-pick">
                  <a-select v-model:value="form.knowledgeBaseIds" mode="multiple" :options="kbOptions" allow-clear
                            show-search option-filter-prop="label" :max-tag-count="6" style="width:100%"
                            placeholder="选择允许检索的知识库" />
                  <div class="ap-hint">已选 {{ form.knowledgeBaseIds.length }} 个；不选则检索不到内容</div>
                  <a-select v-model:value="form.knowledgeTags" mode="tags" :max-tag-count="8" allow-clear
                            :options="kbTagOptions" style="width:100%;margin-top:8px"
                            placeholder="检索标签收窄（可选）：如 部门A、合同——只检索打了这些标签的文档" />
                  <div class="ap-hint">
                    <template v-if="kbTagFetchFailed">标签候选加载失败，仍可手动输入</template>
                    <template v-else-if="kbTagOptions.length">候选来自所选知识库已打标的文档；也可手动输入新标签</template>
                    <template v-else>所选知识库还没有打过标签的文档（到文档管理页给文档打标）；也可手动输入</template>
                  </div>
                  <div class="ap-filter-row">
                    <a-select v-model:value="form.knowledgeFileTypes" mode="multiple" allow-clear
                              :max-tag-count="3" :options="KB_FILE_TYPE_OPTIONS"
                              style="flex:1;min-width:180px" placeholder="文档类型：全部" />
                    <a-select v-model:value="form.knowledgeUpdatedDays" allow-clear
                              :options="KB_UPDATED_OPTIONS"
                              style="width:148px" placeholder="最近更新：不限" />
                  </div>
                </div>
                <div v-else-if="scopeMode === 'none'" class="ap-hint">
                  纯角色智能体：完全不查资料，仅凭系统提示词与对话上下文作答；对话中手动 @ 的文档仍会被参考。
                </div>
                <div v-else class="ap-hint">检索全部知识库，阈值与权重随库。</div>
              </template>
            </section>

            <!-- 能力 -->
            <section class="app-card">
              <div class="ap-sec-head">
                <h2 class="app-card-title"><control-outlined class="ap-sec-ic" />能力</h2>
                <span class="ap-head-diff" :class="{ diff: capsOverriddenCount > 0 }">
                  <template v-if="capsOverriddenCount">
                    {{ capsOverriddenCount }} 处与系统默认不同
                    <button type="button" class="ap-diff-reset" @click="resetOverrides">恢复跟随</button>
                  </template>
                  <template v-else>全部跟随系统默认</template>
                </span>
              </div>
              <div v-if="form.isBuiltin === 1" class="ap-hint" style="margin-bottom:8px">
                内置问渠的「指定」只列平台内置资源（平台 MCP、内置技能）；系统提示词、HTTP 工具、工作流工具与轮终回调已退役、改由「外部回调」独立管理。
              </div>
              <div class="ap-cap-list">
                <template v-for="g in CAP_GROUPS" :key="g">
                  <div class="ap-cap-grp-h">{{ g }}</div>
                  <!-- 目标模式：资源级二态（没有「跟随」档），这一格就是唯一判据 -->
                  <div v-if="g === '执行与交付'" class="ap-cap" :class="{ overridden: form.goalEnabled === 0 }">
                    <span class="ap-cap-ic"><aim-outlined /></span>
                    <div class="ap-cap-l">
                      <div class="ap-cap-name">允许目标模式 <span v-if="form.goalEnabled === 0" class="ap-cap-badge">已关闭</span></div>
                      <div class="ap-cap-desc" title="允许把这个助手交出去做长任务：输入框打 /goal 即可把一件事交出去，助手自己跨轮推进、做完就停；关掉时入口与执行面板都不出现。">
                        把长任务交出去：跨轮自动推进，做完就停
                      </div>
                    </div>
                    <div class="ap-seg">
                      <button type="button" :class="{ on: form.goalEnabled === 1 }" @click="form.goalEnabled = 1">开</button>
                      <button type="button" :class="{ on: form.goalEnabled === 0 }" @click="form.goalEnabled = 0">关</button>
                    </div>
                  </div>
                  <template v-for="c in capsOfGroup(g)" :key="c.key">
                    <div class="ap-cap" :class="{ overridden: capOverridden(c) }">
                      <span class="ap-cap-ic"><component :is="c.icon" /></span>
                      <div class="ap-cap-l">
                        <div class="ap-cap-name">
                          {{ c.label }}
                          <span v-if="capOverridden(c)" class="ap-cap-badge">与系统默认不同</span>
                        </div>
                        <div class="ap-cap-desc" :title="(c.detail || c.desc) + (globalText(c) ? '（系统默认' + globalText(c) + '）' : '')">
                          {{ c.desc }}
                        </div>
                      </div>
                      <span v-if="form.isBuiltin === 1 && (c.key === 'toolHttp' || c.key === 'toolWorkflow')"
                            class="ap-seg-lock" :title="'内置问渠不支持' + c.label + '（随产品固定）'">
                        <lock-outlined />随产品固定
                      </span>
                      <div v-else class="ap-seg">
                        <button v-for="s in capSegItems(c)" :key="s.v" type="button"
                                :class="{ on: capSegValue(c) === s.v }" @click="setCapState(c, s.v)">
                          {{ s.label }}<span v-if="s.gv" class="ap-seg-gv">{{ s.gv }}</span>
                        </button>
                      </div>
                    </div>
                    <!-- 「指定」的多选贴在自己那行下面；不要 pooled 到列表尾，否则看起来像挂在最后一行能力上 -->
                    <div v-if="needsPick(c)" class="ap-cap-pick">
                      <a-select v-model:value="form[c.listKey]" mode="multiple" :options="optionsOf(c)" allow-clear
                                size="small" style="width:100%"
                                :placeholder="'选择' + c.label + '（一项都不选则等同「不使用」）'" />
                      <div v-if="c.listKey === 'skills' && form[c.listKey].length" class="ap-pick-docs">
                        已选正文：<button v-for="n in form[c.listKey]" :key="n" class="app-link-btn"
                                      @click="openSkillDoc(n)">{{ skillRefName(n) }}</button>
                      </div>
                      <div v-if="!optionsOf(c).length" class="ap-pick-empty">
                        当前系统里没有可选项 —— 需先在设置页配置{{ c.label }}
                      </div>
                    </div>
                    <!-- HTTP 工具集管理：挂在开关行下方（从属关系一眼可见），开关不开不出现 -->
                    <div v-if="c.key === 'toolHttp' && form.toolHttp === '1' && form.isBuiltin !== 1" class="ap-cap-pick">
                      <HttpToolsEditor v-model="form.httpTools" />
                      <div class="ap-pick-empty" style="margin-top:4px">
                        工具名 = 工具集名_操作名；执行审批跟随「工具执行确认」档位；游客分享与 API Key 白名单外的通道不暴露
                      </div>
                    </div>
                    <!-- 工作流工具管理：同样挂在开关行下方，勾选已发布工作流 -->
                    <div v-if="c.key === 'toolWorkflow' && form.toolWorkflow === '1' && form.isBuiltin !== 1" class="ap-cap-pick">
                      <WorkflowToolsEditor v-model="form.workflowTools" />
                      <div class="ap-pick-empty" style="margin-top:4px">
                        工具名 = wf_工作流名_短id；运行取该工作流当前发布版本的出参；嵌套调用有 2 层防环上限；游客分享与 API Key 白名单外的通道不暴露
                      </div>
                    </div>
                  </template>
                </template>
              </div>
            </section>

            <!-- 高级设置：与能力平级的独立卡片；全部配置项平铺 -->
            <section class="app-card">
              <div class="ap-sec-head">
                <h2 class="app-card-title"><setting-outlined class="ap-sec-ic" />高级设置</h2>
                <span class="ap-hint">治理与执行策略{{ advOverriddenCount ? ` · ${advOverriddenCount} 处与系统默认不同` : ' · 全部跟随系统默认' }}</span>
              </div>
              <div class="ap-adv-grid">
                <div class="ap-adv-field">
                  <label class="ap-field-label">权限档位</label>
                  <a-select v-model:value="form.permissionPreset" :options="presetOptions" allow-clear
                            size="small" :placeholder="presetPlaceholder" style="width:100%" />
                  <div v-if="presetError" class="ap-pick-empty">权限档位名册加载失败 —— <button type="button" class="app-btn ghost small" @click="loadPermissionPresets">重试</button></div>
                  <div v-else class="ap-hint">{{ presetHint() || '只读调研 / 常规 / 全自主' }}</div>
                </div>
                <div class="ap-adv-field">
                  <label class="ap-field-label">工具执行确认</label>
                  <a-select v-model:value="form.toolApprovalMode" :options="approvalOptions" size="small" style="width:100%" />
                  <div class="ap-hint">默认跟随档位，也可单独覆盖。</div>
                </div>
                <div class="ap-adv-field">
                  <label class="ap-field-label">记忆域</label>
                  <a-select v-model:value="form.memoryMode" :options="memoryModeOptions" size="small" style="width:100%" />
                  <div class="ap-hint">专属=独立记忆；叠加=再加用户级记忆</div>
                </div>
                <div v-if="runMode === 'main'" class="ap-adv-field">
                  <label class="ap-field-label">子智能体委派</label>
                  <a-select v-model:value="form.subAgentIds" mode="multiple" :options="visibleSubOptions" allow-clear
                            show-search option-filter-prop="label" :max-tag-count="6" style="width:100%"
                            :placeholder="form.isBuiltin === 1
                              ? (visibleSubOptions.length ? '选择允许委派的平台子智能体' : '内置问渠不绑定个人子智能体')
                              : (subOptions.length ? '选择允许委派的子智能体' : '还没有子智能体 —— 先把运行方式设为「子智能体」')" />
                  <div v-if="(form.subAgentIds || []).length" class="ap-hint" style="display:flex;align-items:center;gap:10px">
                    <span>把这条并行编排变成可画可跑的工作流？</span>
                    <button type="button" class="app-btn ghost small" :disabled="toWfLoading" @click="toWorkflow">
                      <partition-outlined /> 转成工作流
                    </button>
                  </div>
                  <div v-else class="ap-hint">未勾选则不派遣任何助手；对话里 @ 点名视为当场授权。</div>
                </div>
                <div class="ap-adv-field ap-adv-full">
                  <label class="ap-field-label">工具黑名单</label>
                  <a-select v-model:value="form.toolDeny" mode="tags" :options="denyOptions" allow-clear
                            size="small" style="width:100%" :max-tag-count="6"
                            placeholder="不禁用任何工具（可下拉选，或直接输入外部工具名）" />
                  <div v-if="toolCatalogError" class="ap-pick-empty">工具名册加载失败 —— <button type="button" class="app-btn ghost small" @click="loadToolCatalog">重试</button></div>
                  <div v-else class="ap-hint">只写要禁用的工具名，其余照旧。</div>
                </div>
                <div class="ap-adv-field">
                  <label class="ap-field-label">单轮工具步数</label>
                  <a-input-number v-model:value="form.maxToolSteps" :min="0" :max="1000" :step="1" size="small"
                                  style="width:100%" :placeholder="maxToolStepsPh" />
                  <div class="ap-hint">留空跟随默认，0 = 不限</div>
                </div>
                <div class="ap-adv-field">
                  <label class="ap-field-label">检索重排</label>
                  <a-select v-model:value="form.qpRerank" :options="rerankOptions" size="small" style="width:100%" />
                  <div class="ap-hint">重排由知识库绑定的重排模型决定（选了才重排）；低延迟可在此强制关</div>
                </div>
                <div class="ap-adv-field ap-adv-full" data-fix="agentCallback">
                  <label class="ap-field-label">外部回调</label>
                  <template v-if="form.isBuiltin !== 1">
                    <div class="cb-entry">
                      <div class="cb-entry-top">
                        <span class="cb-ic"><api-outlined /></span>
                        <div class="cb-entry-lines">
                          <div class="cb-entry-name">外部回调
                            <span class="cb-badge" :class="cbStatusClass">
                              <i class="cb-dot" />{{ cbStatusText }}
                            </span>
                          </div>
                          <div class="cb-entry-sub">{{ cbSummary }}</div>
                        </div>
                        <div class="cb-entry-acts">
                          <button type="button" class="app-btn ghost small" @click="openCallbacks('test')">发送测试</button>
                          <button type="button" class="app-btn small" @click="openCallbacks()">管理回调<right-outlined /></button>
                        </div>
                      </div>
                      <div v-if="cbUrls.length" class="cb-entry-urls">
                        <span v-for="u in cbUrls" :key="u" class="cb-url-chip">{{ u }}</span>
                        <span v-if="cbPausedCount" class="cb-badge warn" style="margin-left:auto">
                          <i class="cb-dot" />{{ cbPausedCount }} 个订阅已暂停
                        </span>
                      </div>
                    </div>
                    <div class="ap-hint">宿主系统在本智能体触发事件时收到签名通知；失败自动重试、连续失败自动暂停。<b>独立保存、即时生效</b>，不随本页「保存」提交。</div>
                  </template>
                  <div v-else class="ap-hint" style="margin-top:4px">内置问渠不提供外部回调。</div>
                </div>
                <div v-if="agentDefaultsError" class="ap-pick-empty ap-adv-full">
                  系统默认值加载失败 —— 上面的「跟随系统」没点名当前值 ——
                  <button type="button" class="app-btn ghost small" @click="loadAgentDefaults">重试</button>
                </div>
              </div>
            </section>
          </a-form>

          <aside class="ap-side">
            <section class="app-card ap-side-card">
              <h3 class="ap-side-title">生效摘要</h3>
              <div class="ap-sum-row"><span>资料</span><b>{{ summaryScope }}</b></div>
              <div class="ap-sum-row"><span>能力</span><b>{{ summaryCapsList }}</b></div>
              <div class="ap-sum-row"><span>执行</span><b>{{ summaryExecution }}</b></div>
              <div class="ap-sum-row"><span>委派</span><b>{{ summaryDelegation }}</b></div>
              <div class="ap-sum-row"><span>默认</span><b>{{ form.isDefault ? '是' : '否' }}</b></div>
              <div v-if="overrideCount" class="ap-diff">
                <span>与系统默认不同 {{ overrideCount }} 处</span>
                <button class="app-link-btn" @click="resetOverrides">恢复跟随</button>
              </div>
            </section>
            <section class="app-card ap-side-card ap-side-tip">
              <h3 class="ap-side-title">这页只放例外</h3>
              <p>「跟随系统」的项不会被写进这个助手。要改系统默认，去「系统设置 → 工具与检索」。</p>
            </section>
            <section v-if="editingId" class="app-card ap-side-card">
              <h3 class="ap-side-title">最近保存</h3>
              <p class="ap-side-meta">{{ recentSavedText }}</p>
              <button class="app-link-btn" @click="openVersions">查看历史版本</button>
            </section>
          </aside>
        </div>
  </div>

</template>

<script setup>
// 智能体配置视图（整页）：从 AgentsPage.vue 抽出。
// 表单对象与全部派生量经 provide('agentPageCtx') 交进来——本视图对 form 是双向绑定
// （a-input / a-select / a-segmented 直接改字段），props 只读且会被代理成只读对象。
import { inject, ref, computed, watch } from 'vue'
import {
  ArrowLeftOutlined, ApartmentOutlined, IdcardOutlined, DatabaseOutlined, ControlOutlined,
  StarOutlined, ExperimentOutlined, HistoryOutlined, AimOutlined, SettingOutlined, EditOutlined,
  LockOutlined, PartitionOutlined, ApiOutlined, RightOutlined
} from '@ant-design/icons-vue'
import { MdEditor, MdPreview } from 'md-editor-v3'
import 'md-editor-v3/lib/style.css'
import { useRouter } from 'vue-router'
import { listWebhookSubscriptions, getWebhookOverview } from '../../api'
import AgentAvatar from '../../components/AgentAvatar.vue'
import HttpToolsEditor from '../../components/agent/HttpToolsEditor.vue'
import WorkflowToolsEditor from '../../components/agent/WorkflowToolsEditor.vue'

const ctx = inject('agentPageCtx')
const router = useRouter()
const CB_EVENT_LABEL = {
  'agent.turn.finished': '轮次结束', 'approval.required': '审批挂起',
  'askuser.required': '提问挂起', 'run.finished': '运行结束',
  'approval.resolved': '审批结果', 'askuser.resolved': '提问结果'
}
const {
  editing, editingId, editingPreset, form, saving, closeEdit, save, doSetDefault, openEvalTab, openVersions,
  canShowStar, identityLocked, modeChip, summaryScope, capsOverriddenCount, advOverriddenCount,
  runMode, runModeOptions, runModeHint, onRunModeChange, disabledBusy, onEnabledSwitch,
  iconOpen, iconOptions, promptPane, mdTheme, mdToolbars, saveKeyLabel,
  scopeMode, scopeOptions, kbOptions, kbTagOptions, kbTagFetchFailed, KB_FILE_TYPE_OPTIONS, KB_UPDATED_OPTIONS,
  CAP_GROUPS, capsOfGroup, capSegValue, capSegItems, globalText, globalSuffix, capOverridden, resetOverrides,
  needsPick, optionsOf, setCapState, skillRefName, openSkillDoc,
  presetOptions, presetPlaceholder, presetError, presetHint, loadPermissionPresets,
  approvalOptions, memoryModeOptions, visibleSubOptions, subOptions, toWorkflow, toWfLoading,
  denyOptions, toolCatalogError, loadToolCatalog, maxToolStepsPh, rerankOptions,
  agentDefaultsError, loadAgentDefaults,
  summaryCapsList, summaryExecution, summaryDelegation, overrideCount, recentSavedText
} = ctx
// 外部回调入口卡：独立保存、即时生效；状态与最近送达从订阅概览实时读取
const cbOverview = ref(null)
const cbSubs = ref([])
const cbStatusClass = computed(() => {
  if (!cbSubs.value.length) return 'off'
  if ((cbOverview.value?.pausedSubscriptions || 0) > 0) return 'warn'
  return (cbOverview.value?.enabledSubscriptions || 0) > 0 ? 'ok' : 'off'
})
const cbStatusText = computed(() => {
  if (!cbSubs.value.length) return '未配置'
  const o = cbOverview.value
  if ((o?.pausedSubscriptions || 0) > 0) return `已启用 · ${o.pausedSubscriptions} 个已暂停`
  return (o?.enabledSubscriptions || 0) > 0
    ? `已启用 · 最近送达 ${relCb(o?.lastSuccessAt)}` : '已关闭'
})
const cbSummary = computed(() => {
  const n = cbOverview.value?.enabledSubscriptions || cbSubs.value.length
  const evs = [...new Set(cbSubs.value.flatMap(s => s.events || []))]
  const labels = evs.slice(0, 3).map(e => CB_EVENT_LABEL[e] || e).join('、')
  return `${n} 个订阅${labels ? ' · 接收 ' + labels : ''}`
})
const cbUrls = computed(() => cbSubs.value.map(s => (s.url || '').replace(/^https?:\/\//, '')).slice(0, 3))
const cbPausedCount = computed(() => cbOverview.value?.pausedSubscriptions || 0)
const relCb = iso => {
  if (!iso) return '尚未送达'
  const diff = Math.max(0, Date.now() - new Date(iso).getTime())
  if (diff < 60000) return '刚刚'
  if (diff < 3600000) return `${Math.floor(diff / 60000)} 分钟前`
  if (diff < 86400000) return `${Math.floor(diff / 3600000)} 小时前`
  return `${Math.floor(diff / 86400000)} 天前`
}
async function loadCbOverview () {
  const id = editingId.value
  if (!id || form.value.isBuiltin === 1) { cbSubs.value = []; cbOverview.value = null; return }
  try {
    const [rSubs, rOv] = await Promise.all([listWebhookSubscriptions(id), getWebhookOverview(id)])
    if (rSubs?.success) cbSubs.value = rSubs.data || []
    if (rOv?.success) cbOverview.value = rOv.data || null
  } catch { /* 入口状态加载失败不阻塞配置页 */ }
}
function openCallbacks (mode) {
  const id = editingId.value
  if (!id) return
  router.push({ path: `/agents/${id}/callbacks`, query: mode === 'test' ? { test: '1' } : {} })
}
watch(editingId, () => loadCbOverview(), { immediate: true })
</script>

<style scoped src="./AgentsPage.css"></style>
