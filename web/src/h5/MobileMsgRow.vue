<template>
  <!-- 移动壳的消息行：与 PC 版同源的数据（引擎的 messages 数组），不同的呈现——
       正文与过程分离：正文只渲染最终答案、永远连续；过程收在顶部可展开的过程块里；操作行不靠 hover（触屏没有 hover）：
       点一下气泡把它「选中」，选中态或最新一条才显示操作行。 -->
  <!-- data-row-index 是会话内查找与「新问题置顶」共用的行契约：
       定位按它算出来，不做 "第 N 个子节点" 这种易碎假设；PC 版消息行带同一个属性，
       所以 src/chat/useChatSearch.js 两份壳体共用一套 Range/Highlight 逻辑。 -->
  <div class="mrow" :class="[m.role === 'user' ? 'is-user' : 'is-ai', { active }]"
       :data-row-index="index" :data-role="m.role === 'user' ? 'user' : 'ai'">
    <div class="mrow-inner" @click="onRowTap">
      <!-- ==================== 用户消息 ==================== -->
      <template v-if="m.role === 'user'">
        <!-- 目标指令回声的身份胶囊：压在气泡上方，不占正文那行（与 PC 共用外壳同一形状、
             与输入框上方那条目标条同源）。/deep 那串字收进悬浮行；状态词只在这一条就是当前目标时才给 -->
        <div v-if="m.goalCommand || m.goalPending" class="cmd-pill"
             :class="cmdState ? 'st-' + cmdState.cls : ''" :title="goalEchoTipOf(goal, m.goalCommand)">
          <aim-outlined class="cmd-ic" /><span>深度</span><span v-if="cmdState"> · {{ cmdState.label }}</span>
        </div>
        <div class="ububble">
          <div v-if="m.content" class="u-text">{{ m.content }}</div>
          <div v-if="m.images && m.images.length" class="u-imgs">
            <!-- 定尺缩略图（.u-imgs img 88×88）+ 延迟加载：手机上翻开一条长会话，
                 不该一上来就把几十张上传图全拉下来 -->
            <img v-for="(u, ii) in m.images" :key="ii" :src="resolveImg(u)" alt="图片"
                 loading="lazy" decoding="async" @click.stop="$emit('preview', m.images.map(resolveImg), ii)">
          </div>
          <div v-if="m.attachments && m.attachments.length" class="chips">
            <template v-for="(a, ai) in m.attachments" :key="ai">
              <span v-if="isPastedText(a)" class="mp-card" @click.stop="$emit('paste-view', a)">
                <file-text-outlined class="mp-ic" />
                <span class="mp-txt">
                  <span class="mp-name">{{ pasteTitle(a.name) }}</span>
                  <span class="mp-sub">{{ pasteSub(a) }}</span>
                </span>
              </span>
              <span v-else class="chip chip-file">
                <paper-clip-outlined />{{ a.name }}<em v-if="a.size"> · {{ fmtSize(a.size) }}</em>
              </span>
            </template>
          </div>
          <div v-if="m.skills && m.skills.length" class="chips">
            <span v-for="s in m.skills" :key="s" class="chip chip-skill">技能 · {{ s }}</span>
          </div>
          <div v-if="m.mentions && m.mentions.length" class="chips">
            <span v-for="(mm, mi) in m.mentions" :key="mi" class="chip chip-mention">{{ mm.name || mm.id }}</span>
          </div>
        </div>
        <!-- 叫停且本轮没产出回答：说明记在「这一问」上，与 PC 端同一口径（不造空回答气泡） -->
        <div v-if="m.endReason === 'stopped'" class="u-stopped">
          <pause-circle-outlined /> 本轮已停止 · 未产生回答
        </div>
        <!-- 断线超过宽限被系统收束：不是用户点停的，文案与图标都要区分开 -->
        <div v-if="m.endReason === 'interrupted'" class="u-stopped">
          <exclamation-circle-outlined /> 本轮已中断 · 未产生回答
        </div>
        <!-- 这一轮被挡下或跑挂了、且什么都没产出：原因挂在「这一问」上（与 PC 端同一份库里的同一句），
             重发入口本就在下面的动作行里，不另摆一颗按钮 -->
        <div v-if="m.errorCard" class="u-stopped u-fail" :title="m.errorCard.message">
          <close-circle-outlined /> {{ errorBrief(m.errorCard.message, m.errorCard.kind) }}
        </div>
        <!-- 目标终态卡：挂在「设为目标」那条回声下（goalId 认），与 PC 同一份组件 -->
        <GoalTerminalCard v-if="terminalGoal" :goal="terminalGoal"
                          :title="goalTerminalTitleOf(terminalGoal)"
                          :note="goalTerminalNoteOf(terminalGoal)"
                          :version="goalVersionLabelOf(terminalGoal)"
                          :has-delivery="!!goalDelivery"
                          @view="$emit('goal-view')"
                          @delivery="$emit('goal-delivery')"
                          @edit="$emit('goal-edit')"
                          @restart="$emit('goal-restart', terminalGoal.objective)"
                          @delete="$emit('goal-delete')" />
        <div v-if="showActions" class="u-actions">
          <template v-if="showUserActs">
            <div v-if="m.variantCount > 1" class="ver-switch">
              <button class="ver-btn" :disabled="(m.variantIndex || 1) <= 1 || variantSwitching" @click.stop="$emit('switch-version', index, -1)">‹</button>
              <span class="ver-idx">{{ m.variantIndex || 1 }}/{{ m.variantCount }}</span>
              <button class="ver-btn" :disabled="(m.variantIndex || 1) >= m.variantCount || variantSwitching" @click.stop="$emit('switch-version', index, 1)">›</button>
            </div>
            <button class="act-btn" title="复制问题" aria-label="复制问题" @click.stop="$emit('copy-user', m)"><copy-outlined /></button>
            <button class="act-btn" title="编辑此问题，从这一轮重新生成" aria-label="编辑此问题，从这一轮重新生成" @click.stop="$emit('edit', index)"><edit-outlined /></button>
          </template>
          <span v-if="m.time" class="act-time">{{ fmtMsgTime(m.time) }}</span>
        </div>
      </template>

      <!-- ==================== 助手消息 ==================== -->
      <template v-else>
        <div v-if="showAgentTag && debugDisplay" class="agent-tag">
          <AgentAvatar class="agent-tag-ava" :agent="badgeOf(m.agentId, m.agentName)" :size="14" /> 由「{{ m.agentName }}」回答
        </div>

        <!-- 整轮用时那一条：它同时是过程块的开关。跑着的时候过程自动展开，答完收起只留正文 -->
        <TurnBar :m="m" mobile />

        <!-- 正文 / 过程分离（统一正文流，与 PC 同构）：正文＝整段 content，工具调用只作过程步骤、
             不切正文；过程全部收在顶部过程块，永远不插进正文 -->
        <div class="md bubble-md" :data-msg-index="index">
          <div v-if="turnOpen(m) && turnProcessRows(m).length" class="tl-turn-process">
          <template v-for="(seg, si) in turnProcessRows(m)" :key="si">
            <!-- 思考段（簇外）：这一轮在想什么就长在哪一行，只有正在长的那一段自动展开。
                 被过程簇收进去的那些不走这一支——落在帽体清单里所属那一步的展开详情内（与 PC 同一份 clusterLiveRows） -->
            <div v-if="seg.kind === 'think'" class="card think-card">
              <button class="card-head" type="button" :aria-expanded="thinkSegOpen(m, seg)" @click.stop="toggleThinkSeg(m, seg)">
                <span class="card-title">深度思考</span>
                <!-- 卡头右侧挂这一段思考的开头几个字（与 PC 同构）：收着也读得出它在想什么，
                     一行、按可用宽度省略，不把 40px 的卡头撑成两行；标题与提要间点一颗分隔点 -->
                <template v-if="thinkPeek(m, seg)">
                  <span class="live-sep" aria-hidden="true"></span>
                  <span class="card-peek">{{ thinkPeek(m, seg) }}</span>
                </template>
                <span v-if="thinkGrowing(m, seg)" class="spinner" aria-label="进行中"></span>
                <caret-right-outlined class="caret" :class="{ open: thinkSegOpen(m, seg) }" />
              </button>
              <div v-show="thinkSegOpen(m, seg)" class="card-body">
                <AnswerBody class="think-md" :content="thinkSlice(m, seg)" :viewer="false"
                            :streaming="thinkGrowing(m, seg)" />
              </div>
            </div>
            <!-- 过程簇头（与 PC 同构，DSH ProcessGroupHeader 同款文案法则）：
                 行首活动图标（展开让位下开三角），文字=做过什么的罗列 / 跑动中带扫光的进行时 -->
            <div v-else-if="seg.kind === 'cluster'" class="card proc-cluster" :class="{ open: clusterOpen(m, seg) }">
              <button class="card-head tl-head" type="button" @click.stop="toggleCluster(m, seg)">
                <span class="tl-cluster-ic">
                  <span class="tl-ic-a">
                    <close-circle-outlined v-if="clusterHasError(seg) && !clusterRunning(seg)" class="ic-err" />
                    <component :is="clusterIconOf(seg)" v-else />
                  </span>
                  <span class="tl-ic-c"><down-outlined /></span>
                </span>
                <span class="card-title" :class="{ shimmer: clusterRunning(seg) || (m.loading && seg.grow) }">
                  {{ clusterLiveText(m, seg) || clusterTitle(seg) }}<template v-if="clusterRunning(seg) && runBoardText(m)"> · {{ runBoardText(m) }}</template>
                </span>
              </button>
              <!-- 帽体：跑轮中自动开并贴底跟随、用户点开停顶部。固定高度裸排清单（180px 内滚、边缘渐隐），
                   与 PC 同构；点行在帽内展开该步详情（入参/输出/错误）。 -->
              <div v-if="clusterOpen(m, seg)" v-follow-bottom="!!(m.loading && seg.grow)" v-edge-fade
                   class="cluster-live" :class="{ reading: clusterReading(seg) }">
                <template v-for="(lr, li) in clusterLiveRows(seg)" :key="li">
                  <!-- 头与详情同一盒：头在自己这盒内贴顶吸附（见 .live-step），滚过这一盒自然让位 -->
                  <div v-if="lr.t" class="live-step">
                    <div class="live-row" :data-spawn="spawnAnchorOf(lr.t)"
                         :class="{ run: lr.t.status === 'start' && !lr.t.denied, err: lr.t.status === 'error', off: lr.t.denied, open: lr.t._open }"
                         @click.stop="lr.t._open = !lr.t._open">
                      <span class="tl-cluster-ic live-ic">
                        <span class="tl-ic-a">
                          <loading-outlined v-if="lr.t.status === 'start' && !lr.t.denied" spin />
                          <check-outlined v-else-if="lr.t.status === 'done'" />
                          <close-circle-outlined v-else-if="lr.t.status === 'error'" class="ic-err" />
                          <pause-circle-outlined v-else />
                        </span>
                        <span class="tl-ic-c"><down-outlined /></span>
                      </span>
                      <span class="live-name" :title="lr.t.hint">{{ toolLabel(lr.t.name, lr.t.label) }}</span>
                      <template v-if="toolBrief(lr.t)">
                        <span class="live-sep" aria-hidden="true"></span>
                        <span class="live-brief">{{ toolBrief(lr.t) }}</span>
                      </template>
                      <span v-if="lr.t.denied" class="live-flag">被挡下</span>
                    </div>
                    <div v-if="lr.t._open && (lr.t.args || liveOutput(lr.t) || lr.t.error || (lr.notes && lr.notes.length))" class="live-detail" @click.stop>
                      <template v-if="lr.notes && lr.notes.length">
                        <div class="live-think">
                          <div class="live-think-label">思考</div>
                          <div v-for="(nn, ni) in lr.notes" :key="'n' + ni" class="think-seg">
                            <NoteBody :m="m" :note="nn" always bare :viewer="false"
                                      @citation="onBodyCitation" @preview="onBodyPreview" />
                          </div>
                        </div>
                        <div v-if="lr.t.args || liveOutput(lr.t) || lr.t.error" class="io-div" aria-hidden="true"></div>
                      </template>
                      <div v-if="lr.t.args" class="io-sec">
                        <div class="io-label">入参</div>
                        <div class="io-body">
                          <pre class="io-pre">{{ prettyIo(lr.t.args) }}</pre>
                          <ToolSpillButton v-if="lr.t.argsSpillId" :id="lr.t.argsSpillId" :tool="lr.t.name" kind="入参" />
                        </div>
                      </div>
                      <div v-if="lr.t.args && liveOutput(lr.t)" class="io-div" aria-hidden="true"></div>
                      <div v-if="liveOutput(lr.t)" class="io-sec">
                        <div class="io-label">{{ lr.t.status === 'start' ? '实时输出' : (lr.t.result ? '输出' : '输出（执行期）') }}</div>
                        <div class="io-body">
                          <pre class="io-pre" :class="{ live: lr.t.status === 'start' }">{{ liveOutput(lr.t) }}</pre>
                          <ToolSpillButton v-if="lr.t.spillId" :id="lr.t.spillId" :tool="lr.t.name" kind="输出" />
                        </div>
                      </div>
                      <div v-if="(lr.t.args || liveOutput(lr.t)) && lr.t.error" class="io-div" aria-hidden="true"></div>
                      <div v-if="lr.t.error" class="io-sec">
                        <div class="io-label">错误</div>
                        <div class="io-body">
                          <pre class="io-pre io-err">{{ lr.t.error }}</pre>
                          <ToolSpillButton v-if="lr.t.spillId" :id="lr.t.spillId" :tool="lr.t.name" kind="输出" />
                        </div>
                      </div>
                    </div>
                  </div>
                  <!-- 尾行：转圈只在真的还在长时出现；整组可点开看正文（与 PC 同一份口径） -->
                  <template v-if="!lr.t">
                    <div class="live-row" :class="{ run: tailNotesGrowing(m, lr.tailNotes), open: tailOpen(m, seg) }">
                      <button type="button" class="live-tail-btn" @click.stop="toggleTail(m, seg)">
                        <span class="tl-cluster-ic live-ic">
                          <span class="tl-ic-a">
                            <loading-outlined v-if="tailNotesGrowing(m, lr.tailNotes)" spin />
                            <check-outlined v-else />
                          </span>
                          <span class="tl-ic-c"><down-outlined /></span>
                        </span>
                        <span class="live-name" :class="{ shimmer: tailNotesGrowing(m, lr.tailNotes) }">{{ tailNotesTag(lr.tailNotes) }}</span>
                        <!-- 尾行右边同样跟上这一组的开头几个字（与 PC 同构），中间点一颗分隔点 -->
                        <template v-if="tailNotesPeek(m, lr.tailNotes)">
                          <span class="live-sep" aria-hidden="true"></span>
                          <span class="live-peek">{{ tailNotesPeek(m, lr.tailNotes) }}</span>
                        </template>
                      </button>
                    </div>
                    <div v-if="tailOpen(m, seg)" class="live-tail-body">
                      <div v-for="(nn, ni) in lr.tailNotes" :key="'t' + ni" class="think-seg">
                        <NoteBody :m="m" :note="nn" always bare :viewer="false"
                                  @citation="onBodyCitation" @preview="onBodyPreview" />
                      </div>
                    </div>
                  </template>
                </template>
              </div>
            </div>
            <!-- 过程独白段（簇外）：标题行常驻、内容可折叠。被簇收进去的落在所属那一步的展开详情里 -->
            <div v-else-if="seg.kind === 'process'" class="card proc-card">
              <button class="card-head" type="button" @click.stop="toggleProc(m, seg)">
                <span class="card-title">执行过程</span>
                <caret-right-outlined class="caret" :class="{ open: procOpen(m, seg) }" />
              </button>
              <div v-show="procOpen(m, seg)" class="card-body proc-body">{{ procSlice(m, seg) }}</div>
            </div>
            <div v-else-if="seg.kind === 'group'" class="tl-group">
              <button v-if="groupHasBar(seg)" class="card-head" type="button" @click.stop="seg.tools[0]._groupOpen = !seg.tools[0]._groupOpen">
                <span v-if="groupRunning(seg)" class="spinner"></span>
                <check-outlined v-else-if="!groupHasError(seg)" class="ic-ok" />
                <close-circle-outlined v-else class="ic-err" />
                <span class="card-title">执行了 {{ executedCount(seg.tools) }} 个操作</span>
                <span v-if="runBoardText(m)" class="run-board">{{ runBoardText(m) }}</span>
                <NoteTag v-for="(nt, ni) in seg.notes" :key="ni" :m="m" :note="nt" />
                <caret-right-outlined class="caret" :class="{ open: seg.tools[0]._groupOpen }" />
              </button>
              <!-- 有组条时全文挂在组条下面（批次折叠着也点得开）；没有组条时挂在它所属那张卡下面 -->
              <template v-if="groupHasBar(seg)">
                <NoteBody v-for="(nt, ni) in seg.notes" :key="'note' + ni"
                          :m="m" :note="nt" :viewer="false" @citation="onBodyCitation" @preview="onBodyPreview" />
              </template>
              <div v-if="seg.tools.length === 1 || seg.tools[0]._groupOpen" class="tl-group-body">
                <div v-for="(t, ti) in seg.tools" :key="ti" class="card tool-card" :data-spawn="spawnAnchorOf(t)"
                     :class="{ run: t.status === 'start', err: t.status === 'error' }">
                  <button class="card-head" type="button" @click.stop="toggleToolCard(t)">
                    <span v-if="t.status === 'start'" class="spinner"></span>
                    <check-outlined v-else-if="t.status === 'done'" class="ic-ok" />
                    <close-circle-outlined v-else class="ic-err" />
                    <span class="card-title">{{ toolLabel(t.name, t.label) }}</span>
                    <code v-if="toolBrief(t)" class="tool-brief">{{ toolBrief(t) }}</code>
                    <!-- 派遣那一支跑到第几步：子轮过程帧原样转发（subagent_step），只活一次不落库 -->
                    <span v-if="t._live && t.status === 'start'" class="tool-live" :title="t._live">{{ t._live }}</span>
                    <span v-if="t.attempts > 1" class="card-dim">重试 {{ t.attempts - 1 }} 次</span>
                    <span v-if="fanHasBoard(t.fanOut)" class="card-dim">{{ fanHead(t) }}</span>
                    <span v-if="fanRun(t)" class="fan-run">{{ fanRun(t) }}</span>
                    <!-- 这一轮的思考/独白并到步的行尾（与 PC 同形）：标签只写类别名，量级展开后自己看 -->
                    <template v-if="ti === 0 && !groupHasBar(seg)">
                      <NoteTag v-for="(nt, ni) in seg.notes" :key="ni" :m="m" :note="nt" />
                    </template>
                    <caret-right-outlined class="caret" :class="{ open: toolCardOpen(t) }" />
                  </button>
                  <template v-if="!groupHasBar(seg)">
                    <NoteBody v-for="(nt, ni) in seg.notes" :key="'note' + ni"
                              :m="m" :note="nt" :viewer="false" @citation="onBodyCitation" @preview="onBodyPreview" />
                  </template>
                  <!-- askUser 问答记录：可折叠（默认展开），与 PC 同构 -->
                  <AskRecordCard v-if="t.name === 'askUser' && t.status !== 'start'" :t="t" />
                  <SubAgentChatCard v-if="(t.subChat || (t._steps && t._steps.length)) && toolCardOpen(t)" :t="t" :sources="m.sources"
                                    :session-id="sessionId" :turn-id="m.turnId || ''"
                                    :viewer="false" @citation="onBodyCitation" @preview="onBodyPreview" />
                  <div v-show="t._open" class="card-body">
                    <!-- 脚本扇出清单（P3b 过程下钻）：子调用不各占一张顶层卡片，结构收在这里 -->
                    <template v-if="fanHasBoard(t.fanOut)">
                      <div class="io-label">{{ fanTitle(t.fanOut) }}</div>
                      <div class="fan-list">
                        <div v-for="(s, fi) in t.fanOut.items" :key="fi" class="fan-row"
                             :class="{ err: s.status === 'error', run: s.status === 'start' }">
                          <span class="fan-idx">{{ fi + 1 }}</span>
                          <span class="fan-name">{{ toolLabel(s.name, s.label) }}</span>
                          <span class="fan-dur">{{ fanRowState(s) }}</span>
                          <span class="fan-brief">{{ s.brief }}</span>
                        </div>
                        <div v-if="t.fanOut.omitted" class="card-dim">另有 {{ t.fanOut.omitted }} 次未列出</div>
                      </div>
                      <div v-if="fanBudget(t.fanOut)" class="fan-budget">{{ fanBudget(t.fanOut) }}</div>
                    </template>
                    <template v-if="t.args">
                      <div class="io-label">入参</div><pre class="io-pre">{{ prettyIo(t.args) }}</pre>
                      <ToolSpillButton v-if="t.argsSpillId" :id="t.argsSpillId" :tool="t.name" kind="入参" />
                    </template>
                    <template v-if="liveOutput(t)">
                      <div class="io-label">{{ t.status === 'start' ? '实时输出' : (t.result ? '输出' : '输出（执行期）') }}</div>
                      <pre class="io-pre" :class="{ live: t.status === 'start' }">{{ liveOutput(t) }}</pre>
                      <ToolSpillButton v-if="t.spillId" :id="t.spillId" :tool="t.name" kind="输出" />
                    </template>
                    <template v-if="t.error">
                      <div class="io-label">错误</div><pre class="io-pre io-err">{{ t.error }}</pre>
                      <ToolSpillButton v-if="t.spillId" :id="t.spillId" :tool="t.name" kind="输出" />
                    </template>
                  </div>
                </div>
              </div>
            </div>
          </template>
          </div>
          <!-- 正文按时间线还原：插话气泡长在模型真听到那句的位置，而不是整段正文的头顶（与 PC 同构） -->
          <template v-for="row in turnBodyRows(m)" :key="row.key">
            <div v-if="row.kind === 'steer'" class="tl-steer">
              <div class="tl-steer-col">
                <div v-if="row.images && row.images.length" class="tl-steer-imgs">
                  <img v-for="(src, ii) in row.images" :key="ii" :src="src" alt="插话图片" loading="lazy" />
                </div>
                <!-- 随插话送出的文档附件：气泡被这段顶掉后，材料也要留在这里 -->
                <div v-if="row.attachments && row.attachments.length" class="tl-steer-atts">
                  <span v-for="(a, ai) in row.attachments" :key="ai" class="tl-steer-att">
                    <file-text-outlined class="tl-steer-att-ic" />
                    <span class="tl-steer-att-name">{{ a.name }}</span>
                    <span v-if="a.size" class="tl-steer-att-size">{{ fmtSize(a.size) }}</span>
                  </span>
                </div>
                <span class="tl-steer-txt">{{ row.text }}</span>
              </div>
            </div>
            <AnswerBody v-else class="tl-answer" :content="pendingAnswerText(row.content) || row.content"
                        :images="m.images" :sources="m.sources" :msg-index="index"
                        runnable :session-id="sessionId"
                        :streaming="!!(m.loading && !m.failed && row.last)"
                        :viewer="false" @citation="onBodyCitation" @preview="onBodyPreview" />
          </template>
        </div>

        <!-- 智能体提问（askUser）的「待答」态不在气泡里渲染：移动壳与 PC 同语义，把底部输入卡
             整块替换成提问面板（见 MobileChatPage 的 m-askp）；答复后问答记录以工具卡形态留在本气泡 -->

        <!-- 错误卡：保留半程内容，给分类文案 + 重新生成 -->
        <div v-if="m.errorCard" class="err-card" :class="{ net: m.errorCard.kind === 'interrupted' || m.errorCard.kind === 'unreachable' }">
          <div class="err-head"><close-circle-outlined /> {{ errorBrief(m.errorCard.message, m.errorCard.kind) }}</div>
          <div v-if="m.errorCard.kind === 'interrupted'" class="err-tip">重新生成会重跑本轮并重新计费。</div>
          <div v-else-if="m.errorCard.kind === 'unreachable'" class="err-tip">这条提问没有发出去；重新生成会把它重新发送一遍。</div>
          <button class="btn-ghost" @click.stop="$emit('retry', index)"><redo-outlined /> 重新生成</button>
        </div>


        <!-- 执行计划卡（人在回路）：与 PC 同一份组件；裁决入口在底部确认栏，这里只读留痕。
             .stop：卡在卡片里的「查看完整计划/修改记录」不该顺手把整行选中 -->
        <div v-if="m.planCard" @click.stop>
          <PlanCard :card="m.planCard" :deep="!!goal" :sid="sessionId" :pkey="m.planCard.id || index"
                    :progress="progress" :artifact-count="(m.artifacts || []).length"
                    :adjusts="adjusts"
                    @open="(v, tab) => emit('open-plan', { m, index, version: v, tab })"
                    @adjust="emit('adjust')"
                    @locate-replanned="emit('locate-replanned')"
                    @locate-source="emit('locate-source')" />
        </div>

        <!-- 工具审批（人在回路）：贴着被审批的那一步；通知深链也定位到这一张 -->
        <div v-for="a in (m.approvals || [])" :key="a.id" class="approval" :data-approval-id="a.id">
          <div class="approval-head">
            <exclamation-circle-outlined class="approval-warn" />
            <span class="approval-lead">需要你批准</span>
            <span v-if="a.subagent && a.subagent.agent" class="approval-src">{{ a.subagent.agent }}</span>
            <span class="approval-tool">{{ toolLabel(a.tool, a.label) }}</span>
            <code v-if="a.label && a.label !== a.tool" class="approval-raw">{{ a.tool }}</code>
            <span class="approval-clock" :class="{ over: approvalLeftOf(a) <= 0 }">
              <clock-circle-outlined />
              {{ approvalLeftOf(a) > 0 ? '剩 ' + approvalLeftOf(a) + ' 秒' : '已超时' }}
            </span>
          </div>
          <p v-if="a.reason" class="approval-why">{{ a.reason }}</p>
          <pre v-if="approvalArgsText(a.args)" class="io-pre">{{ approvalArgsText(a.args) }}</pre>
          <div class="approval-actions">
            <span class="approval-hint">{{ approvalLeftOf(a) > 0 ? '批准后立即执行这一步' : '已超时，本轮将按拒绝继续' }}</span>
            <button class="btn-ghost" :disabled="a.busy || approvalLeftOf(a) <= 0" @click.stop="$emit('approve', m, a, false)">拒绝</button>
            <button class="btn-primary" :disabled="a.busy || approvalLeftOf(a) <= 0" @click.stop="$emit('approve', m, a, true)">批准执行</button>
          </div>
          <!-- 触屏没有下拉箭头的位置：会话级放行做成动作行下面的一行弱链接（同一工具后续不再弹卡） -->
          <button class="approval-allowall" type="button"
                  :disabled="a.busy || approvalLeftOf(a) <= 0"
                  @click.stop="$emit('approve', m, a, true, 'session')">本次会话都允许</button>
        </div>

        <!-- 生成态：本轮还没有产物、正在生成/交付文件时先占位（与 PC 同一份组件） -->
        <ArtifactPendingCard v-if="m.role === 'ai' && pending" :pending="pending" />
        <!-- 交付包：这一轮的产物收进一张卡（与 PC 同一份 DeliveryCard），第一件产物到达即成卡。
             mobile：缩略不跑网页 iframe，只做图片与文本。 -->
        <DeliveryCard v-if="delivery" :delivery="delivery" mobile :fresh="fresh"
                      @view="$emit('delivery-view', delivery)"
                      @zip="$emit('delivery-zip', delivery)" />

        <!-- 每轮文件改动卡：与 PC 气泡同一组件同一数据源（行点击进预览台 diff 档，浮层两端通吃） -->
        <TurnChangesCard v-if="m.role === 'ai' && m.changes" class="tcc-mobile"
                         :changes="m.changes" :message-id="m.messageId || ''" />

        <!-- 降级/警告：与 PC 那份 DegradationBar 同一套判据（同一屏只出一份，失败原因由错误卡说） -->
        <div v-if="degradationItems(m).length" class="warn-bar">
          <span v-for="(d, di) in degradationItems(m)" :key="di">{{ d.msg }}</span>
        </div>
        <div v-else-if="degradationWarn(m)" class="warn-bar">{{ degradationWarn(m) }}</div>

        <!-- 检索行：折叠看检索词与引用片段 -->
        <div v-if="retrievalLineTitle(m) || toolSearchQueries(m).length || (m.sources && m.sources.length)" class="card">
          <!-- 检索行的展开态挂在消息对象上（与 PC 共用同一份 m）：显式豁免 prop 变异规则 -->
          <!-- eslint-disable-next-line vue/no-mutating-props -->
          <button class="card-head" type="button" @click.stop="m.rtOpen = !m.rtOpen">
            <search-outlined class="ic-accent" />
            <span class="card-title">{{ retrievalLineTitle(m) }}</span>
            <caret-right-outlined class="caret" :class="{ open: m.rtOpen }" />
          </button>
          <div v-show="m.rtOpen" class="card-body rt-body">
            <div v-if="m.retrieved && m.retrieved.terms && m.retrieved.terms.length" class="rt-terms">检索词：{{ (m.retrieved.terms || []).join('、') }}</div>
            <div v-if="toolSearchQueries(m).length" class="rt-terms">精确检索：{{ toolSearchQueries(m).join('；') }}</div>
            <div v-for="(s, si) in (m.sources || [])" :key="si" class="rt-ref" @click.stop="$emit('source', s)">
              <span class="rt-ref-tag">[{{ s.ref }}]</span>
              <span v-if="s.origin === 'WEB'" class="rt-origin">联网</span>
              <span v-else-if="s.origin === 'MCP'" class="rt-origin">MCP</span>{{ sourceName(s) }}
              <div v-if="s.snippet" class="rt-snip">{{ s.snippet }}</div>
            </div>
          </div>
        </div>

        <!-- 追问建议：与 PC 同口径，只在最新一轮出现（更早那几轮的建议已被后面的对话取代） -->
        <div v-if="lastRound && showRelated && m.related && m.related.length" class="related">
          <span class="card-dim">接下来可以：</span>
          <button v-for="(q, qi) in m.related" :key="qi" class="related-tag" type="button" @click.stop="$emit('ask', q)">{{ q }}</button>
        </div>

        <!-- 操作行：选中态或最新一条可见（触屏没有 hover） -->
        <div v-if="showActions" class="ai-actions">
          <div v-if="(m.versions && m.versions.length > 1) || m.variantCount > 1" class="ver-switch">
            <button class="ver-btn" :disabled="!canSwitchPrev(m)" @click.stop="$emit('switch-version', index, -1)">‹</button>
            <span class="ver-idx">{{ verLabel(m) }}</span>
            <button class="ver-btn" :disabled="!canSwitchNext(m)" @click.stop="$emit('switch-version', index, 1)">›</button>
          </div>
          <template v-if="m.messageId">
            <button class="act-btn" title="复制" aria-label="复制" @click.stop="$emit('copy', m)"><copy-outlined /></button>
            <button class="act-btn" :class="{ on: m.fb === 1 }" :disabled="m.fb != null" title="有帮助" aria-label="有帮助" @click.stop="$emit('feedback', m, 1)"><like-outlined /></button>
            <button class="act-btn" :class="{ on: m.fb === 0 }" :disabled="m.fb != null" title="没帮助" aria-label="没帮助" @click.stop="$emit('feedback', m, 0)"><dislike-outlined /></button>
            <button class="act-btn" :disabled="loading" title="重新生成" aria-label="重新生成" @click.stop="$emit('retry', index)"><reload-outlined /></button>
            <!-- 单轮操作（PC 是 a-dropdown）：导出这轮 / 加入评测集 / 检索调试 / 删除本轮。
                 触屏没有 hover 菜单，收进底部 sheet（MobileRoundSheet） -->
            <button class="act-btn" title="更多操作" aria-label="更多操作" @click.stop="$emit('more', index)"><more-outlined /></button>
          </template>
          <span v-if="usageCtxTokens(m.tokens)" class="act-time">上下文{{ m.tokens.outputIsReal ? ' ' : ' ≈' }}{{ fmtTokens(usageCtxTokens(m.tokens)) }} tokens</span>
          <span v-if="m.time" class="act-time">{{ fmtMsgTime(m.time) }}</span>
        </div>
      </template>
    </div>
  </div>
</template>

<script setup>
import { computed, inject } from 'vue'
import {
  CaretRightOutlined, CheckOutlined, CloseCircleOutlined, CopyOutlined, EditOutlined, LikeOutlined,
  DislikeOutlined, ReloadOutlined, RedoOutlined, RobotOutlined, ThunderboltOutlined, SearchOutlined,
  FileTextOutlined, PaperClipOutlined, ExclamationCircleOutlined, MoreOutlined,
  QuestionCircleOutlined, CheckCircleOutlined, PauseCircleOutlined, AimOutlined,
  LoadingOutlined, DownOutlined, ApiOutlined, BulbOutlined, GlobalOutlined, ClockCircleOutlined
} from '@ant-design/icons-vue'
import { resolveImg } from '../utils/markdown'
import { approvalArgsText, approvalLeftSec } from '../chat/approval'
import { pendingAnswerText } from '../chat/askUser'
// 跑轮中簇帽体的贴底跟随与上下边缘渐隐（与 PC 共用同一份指令）
import { vFollowBottom, vEdgeFade } from '../chat/followBottom'
import AnswerBody from '../components/AnswerBody.vue'
import { fmtTokens } from '../utils/token'
import {
  procOpen, toggleProc, procSlice,
  turnProcessRows, turnBodyRows, turnOpen,
  thinkSegOpen, toggleThinkSeg, thinkSlice, thinkPeek, thinkGrowing, toolLabel, toolBrief, spawnAnchorOf,
  clusterOpen, toggleCluster, clusterTools, clusterRunning, clusterHasError, clusterProcCount,
  clusterAutoOpen, clusterLiveRows, clusterTitle, clusterLiveText, clusterHeadKind, toolDuration,
  groupHasBar,
  tailNotesTag, tailNotesPeek, tailNotesGrowing, tailOpen, toggleTail,
  prettyIo, liveOutput, groupRunning, groupHasError,
  fanHasBoard, fanHead, fanTitle, fanRowState, fanBudget, fanRun, runBoardText,
  toolCallsView, executedCount, toolSearchQueries, retrievalLineTitle,
  fmtMsgTime, fmtSize, errorBrief, sourceName, canSwitchPrev, canSwitchNext, verLabel, agentBadgeOf,
  pasteTitle, pasteSub, isPastedText, usageCtxTokens, goalEchoStateOf, goalEchoTipOf,
  goalTerminalCardOf, goalTerminalTitleOf, goalTerminalNoteOf, goalVersionLabelOf,
  degradationItems, degradationWarn,
  toolCardOpen, toggleToolCard
} from '../chat/projections'
import AskRecordCard from '../components/AskRecordCard.vue'
import TurnChangesCard from '../components/TurnChangesCard.vue'
import NoteTag from '../components/NoteTag.vue'
import NoteBody from '../components/NoteBody.vue'
import PlanCard from '../components/PlanCard.vue'
import TurnBar from '../components/TurnBar.vue'
import SubAgentChatCard from '../components/SubAgentChatCard.vue'
import ToolSpillButton from '../components/ToolSpillButton.vue'
import GoalTerminalCard from '../components/GoalTerminalCard.vue'
import DeliveryCard from '../components/DeliveryCard.vue'
import ArtifactPendingCard from '../components/ArtifactPendingCard.vue'
import AgentAvatar from '../components/AgentAvatar.vue'

// 簇头活动图标（与 PC 同位）：类别 → 图标，收起时常显、展开让位给下开三角（触屏无 hover）
const CLUSTER_ICONS = { search: SearchOutlined, web: GlobalOutlined, tools: ApiOutlined, thinking: BulbOutlined }
const clusterIconOf = seg => CLUSTER_ICONS[clusterHeadKind(seg)] || BulbOutlined

/** 帽体里有没有把某一步摊开在读（与 PC 同一判据）：有则撤掉顶部渐隐，
 *  否则贴顶吸附的行头会整行落在渐隐带里被抹透明（见 .cluster-live.reading） */
const clusterReading = seg => clusterLiveRows(seg).some(r => r.t && r.t._open)

const props = defineProps({
  m: { type: Object, required: true },
  index: { type: Number, required: true },
  /** 选中态（点气泡切换）：选中或最新一条才显示操作行 */
  active: { type: Boolean, default: false },
  /** 是否最新一条 AI 消息 */
  isLast: { type: Boolean, default: false },
  /** 是否最新一轮（最后一条 AI 消息，含进行中）：「接下来可以」只在这一轮渲染，与 PC 同口径 */
  lastRound: { type: Boolean, default: false },
  /** 「接下来可以」是否展示（个人设置 → 对话显示；与 PC 同口径） */
  showRelated: { type: Boolean, default: true },
  /** 排障显示开关（归属徽标/派遣提示，engine 的 debugDisplayVisible） */
  debugDisplay: { type: Boolean, default: false },
  /** 沙盒运行等富渲染按钮需要会话上下文 */
  sessionId: { type: String, default: '' },
  /** 本轮是否正在生成（禁用重新生成入口） */
  loading: { type: Boolean, default: false },
  variantSwitching: { type: Boolean, default: false },
  /** 会话当前目标：回声胶囊的状态词只认它那一条 goalId（与 PC 共用外壳同一判据） */
  goal: { type: Object, default: null },
  /** 这一条回答的交付包（父级按 deliveryCardOfMessage 取；null=不支卡） */
  delivery: { type: Object, default: null },
  /** 这一轮正在生成的产物占位（父级按 artifactPendingOf 取；null=不显示） */
  pending: { type: Object, default: null },
  /** 交付卡里是否有刚刚实时到达的产物（入场只播一次） */
  fresh: { type: Boolean, default: false },
  /** 当前目标的交付包（终态卡上的「查看交付」入口用） */
  goalDelivery: { type: Object, default: null },
  /** 审批倒计时基准（引擎每秒推进的 approvalNow）：与 PC 的 approvalLeftSecOf 同一份口径 */
  approvalNow: { type: Number, default: 0 },
  /** 计划卡执行进度（planExecProgress 的产物；无清单/不属于本轮时 null） */
  progress: { type: Object, default: null },
  /** 本轮调整记录（执行中插话） */
  adjusts: { type: Array, default: () => [] }
})
const emit = defineEmits(['activate', 'preview', 'paste-view', 'source', 'retry', 'edit', 'feedback', 'approve',
  'switch-version', 'ask', 'copy', 'copy-user', 'more', 'open-plan',
  'adjust', 'locate-replanned', 'locate-source',
  'goal-view', 'goal-edit', 'goal-restart', 'goal-delete', 'goal-delivery',
  'delivery-view', 'delivery-zip'])

/** 终态卡只挂在那条「设为目标」的回声下：同一个 goalId 且当前目标已到终态 */
const terminalGoal = computed(() => {
  if (props.m.role !== 'user' || !props.m.goalCommand || !props.goal) return null
  if (props.goal.goalId !== props.m.goalCommand) return null
  return goalTerminalCardOf(props.goal) ? props.goal : null
})

const approvalLeftOf = card => approvalLeftSec(card, props.approvalNow)

// 操作行的出现条件（触屏没有 hover）：选中那条、或最后一条回答。
// 目标指令回声撤的只是里面的动作键（见 showUserActs），行本身照挂——时间要看得见
const showActions = computed(() => props.active || (props.m.role === 'ai' && props.isLast))
// 目标指令回声不挂复制/编辑重发：那句「把这件事做到什么算完」是一条指令，
// 不是一等回答的提问（与 PC 端 msg-edit-row 撤动作同一条判据）。
// goalPending 是同一条判据的空窗补丁：乐观气泡先落地、goalId 要等建目标的响应回来才补上
const showUserActs = computed(() => !props.m.goalCommand && !props.m.goalPending)
// 回声胶囊的状态词（身份词「目标」恒在，状态词只在这一条就是当前目标时才给）
const cmdState = computed(() => goalEchoStateOf(props.goal, props.m.goalCommand))
// 归属徽标去重（与 PC 的 showAgentTag 同口径，但简化：只在首条或归属变化时显示）
const showAgentTag = computed(() => {
  const m = props.m
  return m.role === 'ai' && !!m.agentName
})
// 徽标头像数据源：可用智能体清单由引擎持有（同 provide 'wqChat' 的其它 sheet 同一取法）；
// 查不到时 agentBadgeOf 返回 null → AgentAvatar 落回默认机器人，与改动前一致
const engine = inject('wqChat', null)
const badgeOf = (agentId, agentName) => agentBadgeOf(engine?.agentList?.value, agentId, agentName)

const onRowTap = () => { if (!props.active) emit('activate', props.index) }

/**
 * 正文点击的复制/沙盒运行/角标/图片四分支已在 chat/answerViewer 的 handleBodyClick 里收口
 * （与 PC 同一份）。移动壳只是把后两分支接到自己的底部抽屉与简化灯箱上 —— 所以这里
 * 只剩两个转发函数，不再自己写一遍委托逻辑。
 */
const onBodyCitation = src => emit('source', src)
const onBodyPreview = (urls, index) => emit('preview', urls, index)
</script>

<style scoped src="./mobilechat/MobileMsgRow.css"></style>
