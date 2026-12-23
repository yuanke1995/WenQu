package com.wenqu.ai.service.chat;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.chat.ChatRunRuntime;
import com.wenqu.ai.agent.chat.TurnDeadline;
import com.wenqu.ai.agent.chat.TurnHandle;
import com.wenqu.ai.agent.chat.TurnRegistry;
import com.wenqu.ai.agent.subagent.SubAgentBranchRuntime;
import com.wenqu.ai.engine.ChatEngineFactory;
import com.wenqu.ai.engine.RunEventType;
import com.wenqu.ai.engine.SseRunEventChannel;
import com.wenqu.ai.service.goal.GoalService;
import com.wenqu.ai.service.session.SessionService;
import lombok.extern.slf4j.Slf4j;

/**
 * 一轮问答的外壳执行协作者：会话轮级互斥、断线续跑总线、看门狗、流水线提交与收尾清理。
 *
 * <p>从 {@link ChatService} 拆出，收敛单类耦合与单方法复杂度；
 * 推理循环本身由 AgentScope 框架引擎接管。
 *
 * @author yuanke
 */
@Slf4j
@Component
public class ChatTurnRunner {

    /** 让位等待上限：目标轮是协作式中断，等它放开轮锁；超时如实拒绝而不是并发跑两轮。 */
    private static final long GOAL_YIELD_WAIT_MS = 5_000L;

    private final SessionService sessionService;
    private final ChatRunBus chatRunBus;
    private final ChatRunRuntime runtime;
    private final ChatEngineFactory chatEngines;
    private final GoalService goalService;
    private final SubAgentBranchRuntime branchRuntime;
    private final ChatTurnPipeline pipeline;
    private final ChatIdentityLoader identityLoader;
    private final ChatRejectionRecorder rejectionRecorder;
    private final ChatTurnModeGate modeGate;

    public ChatTurnRunner(SessionService sessionService, ChatRunBus chatRunBus, ChatRunRuntime runtime,
                          ChatEngineFactory chatEngines, GoalService goalService,
                          SubAgentBranchRuntime branchRuntime, ChatTurnPipeline pipeline,
                          ChatIdentityLoader identityLoader, ChatRejectionRecorder rejectionRecorder,
                          ChatTurnModeGate modeGate) {
        this.sessionService = sessionService;
        this.chatRunBus = chatRunBus;
        this.runtime = runtime;
        this.chatEngines = chatEngines;
        this.goalService = goalService;
        this.branchRuntime = branchRuntime;
        this.pipeline = pipeline;
        this.identityLoader = identityLoader;
        this.rejectionRecorder = rejectionRecorder;
        this.modeGate = modeGate;
    }

    /**
     * 处理用户问题（可含上传图片与附件），通过 SSE 流式返回。
     * <p>参数统一收进 {@link ChatCommand}：避免重载层层委托（10 参一路加到 19 参），
     * 加能力不必改调用方，相邻同类型实参写反也能由类型拦住（见 ChatCommand 类注释）。
     * <p>{@code emitter} 刻意不进命令对象：它是这一轮的<b>出口</b>而不是内容——工作流子 agent 用
     * CollectingSseEmitter，定时任务与对外 MCP 端点各有自己的收集通道，与「问了什么」正交；
     * 混进同一个列表就又多一层重载。整条流水线在独立线程池执行（重活不占 Tomcat 请求线程）。
     */
    public void chat(ChatCommand cmd, SseEmitter emitter) {
        // 只解包这一段外壳真正要用的几个名字，其余字段由引擎整包收 cmd 后自取（见 ChatEngine#chat）
        final String sessionId = cmd.getSessionId();
        final String agentId = cmd.getAgentId();
        final String userId = cmd.getUserId();

        // 会话轮级互斥：同一会话同时只允许一轮在跑。并发两问会历史交错、ArtifactService EMITTERS
        // 相互覆盖（后轮覆盖前轮，先完成者注销掉后轮的推送）、首问智能体绑定竞态。断线后台续跑
        // 与 askUser 等待期同样占坑——等待作答时再发新消息正是要挡的交错。限频/归属校验已在上游。
        // 目标轮现在也占同一把锁（见 GoalService.bindSessionGate）：用户说话先让目标轮让位，
        // 等它真正退出再抢锁——不是并发跑两轮，也不是把用户的话直接拒掉。
        boolean preempted = goalService.preemptForUserTurn(sessionId, userId);
        if (!beginTurnYielding(sessionId, preempted)) {
            rejectionRecorder.rejectTurn(emitter, cmd, null,
                    preempted ? "目标轮正在让位，请稍后重发这条消息"
                              : "该会话上一轮还在回答中，请等回答结束或先停止本轮，再发送新消息");
            return;
        }
        startTurn(cmd, emitter);
    }

    /**
     * 团队收件箱唤醒的专用入口：抢不到共享轮锁就如实返回 {@code false}，不写拒绝气泡、不落一条
     * 「用户提问」（唤醒轮不是真人说话）。队列项留在原处，由持锁轮或它收尾后的 reconcile 接手。
     */
    public boolean tryTeamWake(ChatCommand cmd, SseEmitter emitter) {
        if (cmd == null || cmd.getSessionId() == null || cmd.getSessionId().isBlank()){ return false; }
        if (!runtime.tryBeginTurn(cmd.getSessionId())){ return false; }
        startTurn(cmd, emitter);
        return true;
    }

    /** 持有轮锁之后的本轮启动（身份登记、总线、模式门、看门狗与流水线提交）。 */
    private void startTurn(ChatCommand cmd, SseEmitter emitter) {
        final String sessionId = cmd.getSessionId();
        final String userId = cmd.getUserId();
        // 本轮身份在这一刻起可用（早于流状态构造）：账本的每条事件都挂得到同一个 turnId
        final String turnId = UUID.randomUUID().toString().replace("-", "");
        TurnRegistry.registerHandle(sessionId, new TurnHandle(turnId, userId, emitter));
        // 断开跟踪：登记查表项并绑定生命周期回调清理；发送失败也会打标（见 runtime.sendSseEvent），各等待点据此短路后续 LLM/检索开销
        runtime.trackChannel(emitter);
        openRunBus(cmd, emitter, sessionId, userId, turnId);
        sendTurnStartFrame(cmd, emitter, sessionId);
        // 开轮前模式门（轮锁内、引擎建本轮实例之前）：团队/计划要本轮即刻生效只能在这里定
        ChatCommand effectiveCmd = modeGate.apply(cmd, emitter, sessionId);
        TurnDeadline deadline = attachDeadline(emitter, sessionId, turnId);
        emitter.onCompletion(() -> runtime.releaseSseChannel(emitter, deadline, sessionId));
        emitter.onTimeout(() -> runtime.releaseSseChannel(emitter, deadline, sessionId));
        emitter.onError(t -> runtime.releaseSseChannel(emitter, deadline, sessionId));
        submitTurn(new TurnJob(effectiveCmd, emitter, sessionId, userId, effectiveCmd.getAgentId(), turnId));
    }

    /**
     * 抢会话轮锁。目标轮在飞（刚被让位）时给它一个协作式退出的窗口：
     * 目标轮挂在一张审批卡上时，跟随循环下一拍（200ms）就能看见叫停标记并收尾。
     * <p>只在这种情况下等：平时抢不到就是「真的有一轮在答」，立刻如实拒绝，不拖用户。
     */
    private boolean beginTurnYielding(String sessionId, boolean preempted) {
        if (runtime.tryBeginTurn(sessionId)){ return true; }
        if (!preempted){ return false; }
        return runtime.waitBeginTurn(sessionId, GOAL_YIELD_WAIT_MS);
    }

    /**
     * 本轮是否挂运行总线。普通有响应通道一律挂；收集型通道默认不挂（定时任务/MCP/工作流节点没有真实响应），
     * 但团队根会话的唤醒轮（成员完成叫醒 lead 汇总）例外：用户首轮问答结束后浏览器已没有打开的流，
     * 只有把这一轮登记到总线，前端才能靠 /chat/run 探到并用 /chat/resume 实时接回 lead 汇总。
     * 成员轮仍走成员直播台，不挂根会话总线。
     */
    static boolean busAttachable(ChatCommand cmd, SseEmitter emitter) {
        if (!(emitter instanceof CollectingSseEmitter)){ return true; }
        if (cmd == null || !TurnSource.TEAM.equalsIgnoreCase(cmd.getSource())){ return false; }
        return cmd.getMemberSessionId() == null || cmd.getMemberSessionId().isBlank();
    }

    /** 运行总线登记：本轮的执行不再绑死在发起时那条通道上，刷新/换设备能接回来看它。 */
    private void openRunBus(ChatCommand cmd, SseEmitter emitter, String sessionId, String userId,
                            String turnId) {
        // 运行总线登记：本轮的执行不再绑死在发起时那条通道上——刷新/换设备能接回来看它
        // 继续长出来，观众走光也只是「暂时没人看」，宽限（chat.detachGraceMs）到点才由总线回调按中断收束，
        // 走的还是既有半程截断落库那条路。默认不登记：收集型通道（定时任务/MCP/工作流节点没有真实响应）、
        // 开关关闭（行为回到「断开即中止」）；团队根会话唤醒轮的例外见 {@link #busAttachable}。
        // 游客分享会话<b>也登记</b>：归属用的是访客自己的身份（share-visitor:{随机}）
        // 而不是发布者——用发布者的 uid 挂归属，等于任何拿到分享链接的人都能接走别人会话的流。
        // 访客身份缺失（老链接没带 visitorId）就退回不登记，照旧按历史回显，绝不退成「按发布者放行」。
        final String runOwner = cmd.isGuestMode() ? cmd.getGuestUid() : userId;
        if (chatRunBus.enabled() && runOwner != null && !runOwner.isBlank()
                && busAttachable(cmd, emitter)) {
            chatRunBus.open(new ChatRunBus.OpenSpec(sessionId, turnId, runOwner, emitter,
                    () -> resumeSnapshot(sessionId, turnId, cmd.getReceivedAtMs()),
                    () -> runtime.abortTurnWithoutViewer(sessionId),
                    () -> {
                        TurnHandle h = TurnRegistry.handle(sessionId);
                        return h != null && turnId.equals(h.turnId());
                    }));
        }
    }

    /** 开流第一秒把「本轮从服务端收到提问起已经过了多久」交给前端（起表基准早帧）。 */
    private void sendTurnStartFrame(ChatCommand cmd, SseEmitter emitter, String sessionId) {
        // 起表基准早帧：开流第一秒就把「这一轮从服务端收到提问起已经过了多久」交给前端。
        // 没有它，屏幕上的秒表只能从本地「按下回车」起表，收尾换成落库那份服务端墙钟时会
        // 掉一个网络往返。只给时长不给绝对时刻，
        // 两端钟差进不来。引擎开轮起表时还会再发一帧校准 prepMs（同一基准，读数不跳）。
        // 定时/目标/工作流没有请求体（receivedAtMs=0）：基准是引擎开轮时刻，由引擎自己发那一帧。
        if (cmd.getReceivedAtMs() > 0L && !(emitter instanceof CollectingSseEmitter)) {
            long elapsed = Math.max(0L, System.currentTimeMillis() - cmd.getReceivedAtMs());
            runtime.sendSseEvent(emitter, RunEventType.TURN_START.sseName(),
                    JSON.toJSONString(Map.of("wallMs", elapsed, "prepMs", elapsed)), sessionId);
        }
    }

    /** 整轮存活看门狗：收集型通道不挂（它没有真实响应、节奏由调用方 awaitDone 控制）。 */
    private TurnDeadline attachDeadline(SseEmitter emitter, String sessionId, String turnId) {
        // 整轮存活看门狗：emitter 无容器超时，截断由台账按机器耗时判定（人工等待不计入，见 TurnDeadline）。
        // 收集型通道（定时任务/MCP/子智能体节点）不挂：它没有真实响应、节奏由调用方 awaitDone 控制。
        TurnDeadline ledger = null;
        if (!(emitter instanceof CollectingSseEmitter)) {
            ledger = new TurnDeadline(runtime.turnMachineBudgetMs(), turnId);
            TurnRegistry.registerDeadline(emitter, ledger);
            runtime.startTurnWatchdog(emitter, sessionId, ledger);
        }
        return ledger;
    }

    /** 一轮执行的装配包（提交给流水线线程）。 */
    private record TurnJob(ChatCommand cmd, SseEmitter emitter, String sessionId, String userId,
                           String agentId, String turnId) {
    }

    /** 提交本轮到流水线线程池；被拒绝时同步释放互斥并回错误帧。 */
    private void submitTurn(TurnJob job) {
        ChatCommand cmd = job.cmd();
        SseEmitter emitter = job.emitter();
        String sessionId = job.sessionId();
        String userId = job.userId();
        String agentId = job.agentId();
        String turnId = job.turnId();
        if (pipeline.execute(() -> runTurn(job))) {
            return;
        }
        // 任务未入队即拒绝：轮级互斥标记须同步放掉，否则该会话从此被永久挡在门外
        TurnRegistry.removeHandle(sessionId);
        runtime.endTurnMutex(sessionId);
        // L7 fail-loud：繁忙拒绝时告知当前队列长度（用户可感知拥堵程度）
        int queued = pipeline.queueSize();
        log.warn("[FAIL-LOUD] 问答流水线繁忙，拒绝请求（排队 {}）: session={}", queued, sessionId);
        rejectionRecorder.rejectTurn(emitter, cmd, turnId,
                "系统繁忙（当前排队 " + queued + " 个请求），请稍后重试");
    }

    /** 流水线线程上的整轮执行：装载身份/覆盖 → 跑引擎 → 收尾清理。 */
    private void runTurn(TurnJob job) {
        ChatCommand cmd = job.cmd();
        SseEmitter emitter = job.emitter();
        String sessionId = job.sessionId();
        String userId = job.userId();
        String agentId = job.agentId();
        String turnId = job.turnId();
        // 流水线线程是池化复用的：上一轮留下的身份/租户必须先清干净，
        // 否则这一轮会拿别人的租户去过滤（跨租户串读）或拿上一轮的身份判可见性。
        identityLoader.resetThreadState();
        identityLoader.bindTurn(userId, agentId, cmd.getAgentConfigOverride());
        try {
            dispatchEngine(cmd, emitter, sessionId, turnId);
        } finally {
            finalizeTurn(cmd, emitter, sessionId, turnId);
        }
    }

    /** 分派给单一 AgentScope 引擎并管理轮次把手/总线收口与异常兜底帧。 */
    private void dispatchEngine(ChatCommand cmd, SseEmitter emitter, String sessionId, String turnId) {
        // 分派点刻意放在这一段：会话轮级互斥、turnId 登记、断线总线、看门狗、身份与个人覆盖
        // 装载都是「这一轮」的外壳，两种引擎都要；被替换的只是外壳里面那段推理循环本身。
        var dispatchChannel = new SseRunEventChannel(runtime, emitter, sessionId);
        // 摘把手 + 收总线 run 是两种引擎共同的收尾（此前只在框架引擎分支做，工作流轮跑完后
        // 把手挂在会话上——约 5 分钟后被看门狗补发一条假「已到整轮时间上限」、runStatus 长达
        // 一个宽限期报「在跑」），现在两个分支各自跑完都收，异常路径的 catch 也收。
        try {
            // 单一问答路径：AgentScope 框架引擎。chatflow 绑定已退役，工作流只以「工具」或
            // 自动化入口存在，不再接管某条智能体的整轮回答。
            chatEngines.select(cmd).chat(cmd, dispatchChannel);
            // 框架引擎同步跑完整轮：方法返回即本轮已终结（待办/计划批准期间引擎是在循环里
            // 阻塞等待的，不会提前返回）。必须在这里摘轮次把手 + 收掉总线 run——总线 run 的
            // turnAlive 判的是「TurnRegistry 里的把手是否还是本轮」，不摘就恒为真：会话被永久
            // 当成「正在跑」，刷新/换设备接回来永远转圈，直到 300s 看门狗超时才收。
            TurnRegistry.removeHandle(sessionId);
            chatRunBus.finish(sessionId);
        } catch (Exception e) {
            // 引擎会把可预期的失败收成 error+done 帧；走到这里的是它没接住的崩坏——
            // 不收口的话用户对着输入框干转到 300s 看门狗兜底，把手与总线 run 也悬到宽限 sweep 才清。
            log.error("[FAIL-LOUD] 本轮问答引擎执行异常: session={} turn={}", sessionId, turnId, e);
            emitEngineFailure(dispatchChannel, sessionId);
            TurnRegistry.removeHandle(sessionId);
            chatRunBus.finish(sessionId);
            runtime.completeEmitter(emitter);
        }
    }

    /** 引擎崩坏时补发 error+done 收口帧（发不出去只记日志）。 */
    private void emitEngineFailure(SseRunEventChannel dispatchChannel, String sessionId) {
        try {
            dispatchChannel.emit(RunEventType.ERROR,
                    "回答这一轮时服务内部出现异常，请重试；反复出现请换一个模型或新建会话");
            dispatchChannel.emit(RunEventType.DONE,
                    "{\"finalContent\":\"\",\"sources\":[],\"degradations\":[],\"engine\":\"agentscope\"}");
        } catch (Exception notifyFailed) {
            log.warn("[FAIL-LOUD] 异常收口帧没发出去（通道可能已被收）: session={}", sessionId);
        }
    }

    /** 本轮收尾：失败原因落消息行、停止标记、子分支收口、释放轮锁与身份/租户/覆盖清理。 */
    private void finalizeTurn(ChatCommand cmd, SseEmitter emitter, String sessionId, String turnId) {
        // 本轮那句失败原因落到消息行（正常轮取不到即返回）。发帧时的 completeEmitter 通常
        // 已经落过，这一句只兜「通道没走到收尾就散了」那几条路——取走即清，两处都调不会写两遍
        runtime.persistTurnError(emitter);
        markStopIfNeeded(sessionId, turnId);
        cancelChildBranchesIfTopLevel(cmd, sessionId);
        runtime.endTurnMutex(sessionId);
        // 身份与租户同生命周期：池化线程复用，必须清，否则下一轮会带着上一轮的身份
        // 判可见性、带着上一轮的租户去过滤别人的行（跨租户串读）。
        identityLoader.clearTurnState();
    }

    /** 「这一问没有回答」的停止标记：显式停止与无观众中止分开写。 */
    private void markStopIfNeeded(String sessionId, String turnId) {
        // 「这一问没有回答」的标记只能在本线程走到底时打——早一步判会抢在落库之前，
        // 晚一步这里已经出不来了。断线宽限到点的中止也在这一并判：那条路径由总线线程
        // 摘掉把手，只看 runtime.turnStopRequested 会漏打标记，用户下次进来读到的会是
        // 「问出去了却什么都没有」的空档。
        // 两种终止要分开写：用户点停止 ≠ 没人看超时——后者不是用户做的事，文案不许怪他。
        // 显式停止必须排在最前：慢启动（沙盒装配卡住几分钟）时用户先点了停止，随后
        // 宽限到点的「无观众中断」也会登记一笔——先取 bareAbort 就会把用户的动作记成
        // 系统中断。
        final boolean userStopped = runtime.takeStopMark(sessionId, turnId);
        final boolean bareAbort = runtime.takeBareAbort(sessionId, turnId);
        if (userStopped) {
            sessionService.markTurnStopped(sessionId, "stopped");
        } else if (bareAbort) {
            sessionService.markTurnStopped(sessionId, "interrupted");
        } else if (runtime.turnStopRequested(sessionId)) {
            // 只剩「把手还挂着」的路径（如收集型通道）靠它判：stopMark 已在上面取过，
            // 两种桥同一语义（用户点停）
            sessionService.markTurnStopped(sessionId, "stopped");
        }
    }

    /** 顶层轮结束时把挂在审批/执行上的子分支与临时子会话同步收口。 */
    private void cancelChildBranchesIfTopLevel(ChatCommand cmd, String sessionId) {
        // 顶层轮结束（正常/停止/异常）：这一轮派出去、还挂在审批或执行上的子分支同步收口。
        // 分支轮本身不走这里（parentSessionId 非空），否则会把自己也停掉。
        if (cmd.getParentSessionId() == null || cmd.getParentSessionId().isBlank()) {
            try {
                branchRuntime.cancelAll(sessionId);
            } catch (Exception e) {
                log.warn("[SUBAGENT] 父轮结束收分支失败 session={}: {}", sessionId, e.getMessage());
            }
        }
        // 临时子会话保留到父轮收尾（同一轮的续问要复用上下文与审批放行），
        // 这里统一回收；团队成员的持久会话只回 IDLE，不删。子轮自己的孙代也在这里收。
        try {
            branchRuntime.cleanupChildSessions(sessionId);
        } catch (Exception e) {
            log.warn("[SUBAGENT] 回收临时子会话失败 session={}: {}", sessionId, e.getMessage());
        }
    }

    /**
     * 接流快照：从本轮的权威缓冲重建「到此刻为止看得见的东西」。
     * <p>这些缓冲本来就是 done 落库与实时流的同源数据，所以接流方拿到的形状与刷新后回看历史一致。
     * <p>不含：待裁决卡片（提问/计划/审批）——它们的时限与答案记录以 c_ai_tool_approval 为准，
     * 前端走既有的 {@code /ask-user/pending}、{@code /plan-approval/pending} 恢复入口，
     * 那里才有剩余的等待毫秒数与「唤醒句柄是否还在」（进程重启过就答不进去）；逐字增量事件也不含，
     * 正文取缓冲本身比回放上千条 token 事件快得多。
     */
    private Map<String, Object> resumeSnapshot(String sessionId, String turnId, long receivedAtMs) {
        Map<String, Object> snap = new LinkedHashMap<>();
        TurnHandle h = TurnRegistry.handle(sessionId);
        // stopped 与「把手已摘」同列：用户已经点过停止的这一轮不再是「在跑的轮」。装配期（沙盒要
        // 几十秒到几分钟）线程还卡在 sessions.open，把手与总线 run 都还在，若不在这里判 stopped，
        // 刷新就会把刚停掉的那一轮接回来继续显示「正在溯源」，直到装配超时才收。
        if (h == null || !turnId.equals(h.turnId()) || h.stopped().get()) {
            snap.put("running", false);
            return snap;
        }
        // 框架运行时没有问渠侧的状态袋：前置阶段（检索/思考）与生成中共用「pre」快照，
        // 阶段文案、计划步骤与任务清单由总线镜像在 snapshot.events 里，前端重放即可复现界面
        snap.put("running", true);
        snap.put("phase", "pre");
        // 这一拍引擎可能还没开轮（限流/校验/会话补建/实例装配要几秒，快照仍由外壳这份顶着）：
        // 不给「已跑多久」，接流方只能从刷新那一刻重新起跳，已经跑掉的准备时间在用户眼里不算数
        // （症状：刷新后「正在溯源，用时 0 秒」重新数）。按服务端收到提问起表给时长——与 done、
        // 落库 tokens.turnWallMs 同一个口径，刷新前后才接得上。
        // prepMs 此刻把已过去的全部算作准备：这一拍确实还没有开轮，事实如此；引擎开出自己的
        // 快照供给后由那份给准确值，收尾 done 再以最终值覆盖（只影响跑动中悬停的拆分）。
        if (receivedAtMs > 0L) {
            long wallMs = Math.max(0L, System.currentTimeMillis() - receivedAtMs);
            snap.put("wallMs", wallMs);
            snap.put("prepMs", wallMs);
        }
        return snap;
    }
}
