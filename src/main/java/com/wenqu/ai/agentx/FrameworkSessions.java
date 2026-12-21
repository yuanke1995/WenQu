package com.wenqu.ai.agentx;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.function.Function;
import org.springframework.stereotype.Component;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.hitl.HitlDecisionService;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.sandbox.SandboxService;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.session.SessionEvent;
import io.agentscope.core.state.AgentState;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.session.AgentSession;
import lombok.extern.slf4j.Slf4j;

/**
 * 按 {@code (userId, sessionId)} 持有框架会话（由 AgentSession 原生接管轮次）。
 * <p>为什么要常驻而不是「每请求建一个用完就关」：待办持久化（{@code pending()}）、
 * 答复后续跑（{@code respond} 自动接续原任务与工具调用，应用不必拼工具 ID）、断线按游标读增量事件
 * 这几件事挂在 {@code AgentSession} 上，而它必须活到后台执行结束。用完即关的实例等于把这些能力又丢掉。
 * <p>与 per-user 模型覆盖的冲突这样解：实例按「会话本轮使用的模型引用」键控，
 * <b>模型换了就重建实例并接管同一条会话</b>——沿用同一 {@code (userId, sessionId)} 能读到完整历史并接着答，
 * 所以接续不靠实例永生，靠框架的会话存储。
 * <p>待办的归属同时落 {@code c_ai_tool_approval}，所以进程重启后还能从表里取回 {@code (userId, sessionId,
 * turnId)} 重建实例接回那一张卡（{@link ResumeHandler#resume}）——唤醒句柄在 {@link AgentSession} 上、
 * 随进程没了，但状态在框架的 stateStore 里，缺的只是「把实例按归属重建回来」这一步。
 */
@Component
@Slf4j
public class FrameworkSessions {
    /** 常驻实例上限：超出的按最久未用关闭。框架实例带工作区与传输层，不能有上限地攒。 */
    private static final int MAX_HELD = 200;

    /**
     * 常驻实例。
     *
     * @param bindingKey 建实例时用到的智能体配置指纹（见 {@code AgentscopeChatEngine#bindingOf}）。
     *                   人设、工具挂载、技能范围都是 <b>build 期</b>定死的，换了智能体或改了它的配置
     *                   而只比 {@code modelRef} 的话，旧实例会继续用上一个人的提示词与工具表作答。
     */
    record Held(HarnessAgent agent, AgentSession session, String modelRef, String bindingKey) {
    }

    private final Map<String, Held> held = new ConcurrentHashMap<>();
    private final ConcurrentLinkedDeque<String> order = new ConcurrentLinkedDeque<>();
    /**
     * 本会话最近一次建实例时<b>沙盒装配是否成功</b>（key 与 {@link #held} 同一套）。
     * <p>为什么要传下去：装配超时后 {@code openLocked} 只是不挂 {@code SandboxContext}，
     * 可框架建实例时 {@code WorkspaceManager.validate()} 还会对 workspace 做一次 {@code exists()}，
     * 而那份 AbstractFilesystem 是 {@code buildAgent} 另外装配的沙盒文件系统；沙盒还没建好时
     * 这个 exists 正好卡在仍在进行的 create 上。
     * 所以引擎要按这个标记决定「本轮是否把沙盒文件系统交给框架」——没装上就退回本地文件系统。
     */
    private final Map<String, Boolean> sandboxAttached = new ConcurrentHashMap<>();
    /** 待办 → 所属会话：{@code /tool-approval/{approvalId}} 只带得到审批号，得靠它找回是哪条会话。 */
    private final Map<String, String> pendingOwner = new ConcurrentHashMap<>();
    /**
     * 每条常驻会话的步数预算闸：middleware 只能在 build 期登记进实例，而它的计数按「轮」归零，
     * 所以引擎要在开轮时拿到<b>这一个实例自己的</b>那把闸——放进本表随实例一起淘汰，
     * 模型切换重建实例时旧的自动作废（键相同、直接覆盖）。
     */
    private final Map<String, AgentxStepBudget> stepBudgets = new ConcurrentHashMap<>();

    /**
     * 每条常驻会话的重复调用闸：形态与 {@link #stepBudgets} 相同——middleware 只能在 build 期登记、
     * 计数按轮归零，所以建实例时进本表、开轮时由引擎拿<b>这一个实例自己的</b>那把闸归零。
     */
    private final Map<String, AgentxRepeatGuard> repeatGuards = new ConcurrentHashMap<>();

    /**
     * 这一路会话的主链模型包装器（断流计数用）。形态与 {@link #stepBudgets} 相同：
     * 实例按会话常驻、跨轮复用，所以读的是本轮前后的<b>差值</b>，不是累计值。
     */
    private final Map<String, MeteredModel> chatModels = new ConcurrentHashMap<>();

    /**
     * 框架工具的档位闸。形态与 {@link #stepBudgets} 相同：
     * 闸随实例常驻，登记后由引擎在开轮时更新当前轮标签。
     */
    private final Map<String, AgentxFrameworkToolGate> frameworkToolGates = new ConcurrentHashMap<>();

    /**
     * 每条常驻会话的「当前轮」槽位。
     * <p>实例与工具表按会话常驻，而引用池/通道/轮号/咨询台账是<b>一轮</b>的——
     * 工具只能捕获这个会话级槽位，由引擎在每轮 {@code submit} 前换掉里面的 {@code Turn}。
     * <b>重建实例时不换槽位</b>：工具闭包指向它，换一份新的会让已注册的工具失去落点；
     * 只在没有实例、也没有在跑的轮、且总量超过高水位时清理，避免长跑进程按会话无限增长。
     */
    private final Map<String, AgentxTurnSlot> turnSlots = new ConcurrentHashMap<>();

    /** 取（必要时创建）这条会话的当前轮槽位。开轮与建实例都认同一份。 */
    public AgentxTurnSlot turnSlot(ChatCommand cmd) {
        return turnSlots.computeIfAbsent(key(cmd), k -> new AgentxTurnSlot());
    }

    /** 按会话键取槽位；没有就创建一个（续跑/接回那条路手里只有 key）。 */
    public AgentxTurnSlot turnSlot(String sessionKey) {
        return turnSlots.computeIfAbsent(sessionKey, k -> new AgentxTurnSlot());
    }

    /**
     * 哪几条会话此刻有「把这一轮跟到收尾」的循环。
     * <p>这不是实例存活判据（那是 {@link #held}）：循环有墙钟上限、也会因超时退出，退了实例还在。
     * 答复端点要问的是「我这次答完，有没有人接着把这一轮跑完并落库」——只有这个表能答。
     */
    private final Map<String, Boolean> followers = new ConcurrentHashMap<>();
    /** 工具面组激活集管理（每轮写组激活集 + 双跑比对，独立协作者） */
    private final FrameworkToolSurface toolSurface = new FrameworkToolSurface(this::heldOrNull, this::key);
    /** 计划模式进出（独立协作者） */
    private final FrameworkPlanMode planMode = new FrameworkPlanMode(this::heldOrNull, this::key);
    /** 手动 /compact 的就地压缩（独立协作者） */
    private final FrameworkCompaction compaction = new FrameworkCompaction(this::heldOrNull, this::requestCompact);
    /**
     * 待办的持久化落点（同一张 {@code c_ai_tool_approval}）。
     * <p>不落这一行的后果是用户看得见的具体问题：<b>刷新页面后框架引擎的确认卡/提问卡/计划卡取不回来</b>
     * ——三个 {@code /*&#47;pending} 恢复端点都是按这张表列的。
     */
    private final com.wenqu.ai.agent.hitl.HitlDecisionService hitl;

    /** 根会话级工具放行：「本次会话都允许」跨子助手/团队成员生效（Redis 存储）。 */
    private final SessionToolGrants sessionToolGrants;

    /**
     * 沙盒装配：按官网「自管沙箱实例」的 {@code externalSandbox} 模式，
     * 在建会话实例时把本轮沙盒上下文挂进 {@link RuntimeContext}——框架的 {@code SandboxLifecycleMiddleware}
     * 从这里取到沙箱，只在 call 期间借用，call 结束只 stop() 不 shutdown()。
     */
    private final SandboxService sandboxService;

    /** 跨副本协调：实例租约、跟随位互斥、人在回路答复转投 */
    private final AgentxCluster cluster;

    /** 计划裁决/退回意见/强制压缩这簇跨轮瞬时状态：Redis 里活过重启。 */
    private final TransientSessionState transientState;

    public FrameworkSessions(
            com.wenqu.ai.agent.hitl.HitlDecisionService hitl,
            SandboxService sandboxService,
            SessionLogArchive archive,
            AgentxCluster cluster,
            ConfigService configService,
            TransientSessionState transientState,
            SessionToolGrants sessionToolGrants) {
        this.hitl = hitl;
        this.sandboxService = sandboxService;
        this.archive = archive;
        this.cluster = cluster;
        this.configService = configService;
        this.transientState = transientState;
        this.sessionToolGrants = sessionToolGrants;
    }

    /** 持有者侧执行方：答复在别的副本点下来时，由<b>持有实例的这个进程</b>照本地路径跑一遍 */
    @jakarta.annotation.PostConstruct
    void bindClusterAnswers() {
        cluster.bindAnswer("approval", req -> respondLocal(req.getString("requestId"),
                Boolean.TRUE.equals(req.getBoolean("approved")), req.getString("reason"),
                "session".equals(req.getString("scope"))));
        cluster.bindAnswer("ask", req -> respondAskLocal(req.getString("requestId"), req.getString("answer")));
        cluster.bindAnswer("plan", req -> respondPlanLocal(req.getString("requestId"),
                Boolean.TRUE.equals(req.getBoolean("approved")), req.getString("reason"),
                req.getString("outcome")));
    }

    /** 会话事件日志的归档出口（框架 SessionExportSink，开关关闭时不挂） */
    private final SessionLogArchive archive;
    /** 配置读取（子助手强制同步等待的开关与秒数） */
    private final ConfigService configService;

    /**
     * 进程重启后的续跑入口（由引擎在装配期登记）。唤醒句柄在 {@code AgentSession} 上，进程一重启就没了；
     * 若只回一句「已批准」，用户看到的是一次成功的操作加上一件什么都没发生的事——框架的会话状态本就
     * 持久化在 {@code stateStore} 里，完全可以从表里取回归属、把这条待办重新接上跑完并落库。
     */
    /** 待办裁决接续请求包：会话归属 + 裁决内容（askUser 回答 / 工具审批）。 */
    public record ResumeReq(String sessionId, String userId, String turnId, String requestId,
                            String kind, boolean approved, String reason, String answer) {
    }

    public interface ResumeHandler {
        AgentSession.Task resume(ResumeReq req);

        void follow(String sessionId, String userId, String turnId, boolean recover, String guestUid);
    }

    private volatile ResumeHandler resumeHandler;

    public void bindResume(ResumeHandler handler) {
        this.resumeHandler = handler;
    }

    /**
     * 请引擎替一条没人跟的轮补上跟随者（启动/周期扫描用，见 {@code OrphanTurnRunner}）。
     * <p>该不该起、能不能起仍由引擎那侧的原子占位决定（同一条会话不许两个循环对着跟），
     * 这里只负责问一声：判据留在扫描器，占位规则留在引擎，别在两边各写一遍。
     */
    public void requestFollow(String sessionId, String userId, String turnId, boolean recover, String guestUid) {
        ResumeHandler h = resumeHandler;
        if (h == null || turnId == null){ return; }
        h.follow(sessionId, userId, turnId, recover, guestUid);
    }

    AgentSession.Task resume(String requestId, String kind, boolean approved, String reason, String answer) {
        ResumeHandler h = resumeHandler;
        if (h == null || requestId == null){ return null; }
        var row = hitl.findApproval(requestId);
        if (row == null){ return null; }
        AgentSession.Task task = h.resume(new ResumeReq(row.getSessionId(), row.getUserId(),
                row.getTurnId(), requestId, kind, approved, reason, answer));
        if (task == null){ return null; }
        // 接回来之后这条待办又回到「进程内有主」的状态：归属、终态都在这一处落，三条通道不各写一遍
        pendingOwner.put(requestId, (row.getUserId() == null || row.getUserId().isBlank()
                ? "guest" : row.getUserId()) + "|" + row.getSessionId());
        hitl.resolveFrameworkPending(requestId, "ask".equals(kind) ? "ANSWERED"
                : (approved ? "APPROVED" : "REJECTED"), null, answer != null ? answer : reason);
        log.info("[agentx] 重启后接回待办 {}（{}）：已重新起一轮续跑 session={}",
                requestId, kind, row.getSessionId());
        return task;
    }

    /**
     * 框架待办出现时登记归属并落库。toolName：确认类填真实工具名；提问卡填 {@code askUser}；
     * 计划卡填 {@code planApproval}（与手写侧同词，恢复端点就是按这两个名字分流的）。
     */
    /** 挂起待办登记请求包：归属轮次 + 工具名与题面（reason 为「为什么问」，审批卡用）。 */
    public record PendingReq(ChatCommand cmd, String sessionKey, String turnId, String requestId,
                             String toolName, String requestArgs, String reason) {
    }

    public boolean recordPending(ChatCommand cmd, String sessionKey, String turnId, String requestId,
                                 String toolName, String requestArgs) {
        return recordPending(new PendingReq(cmd, sessionKey, turnId, requestId, toolName, requestArgs, ""));
    }

    /** 带「为什么问」的版本（审批卡）：reason 一并落库（空 reason 与旧口径逐字一致）。 */
    public boolean recordPending(PendingReq req) {
        if (req.requestId() == null || req.requestId().isBlank()){ return false; }
        pendingOwner.put(req.requestId(), req.sessionKey());
        // 归集父会话：分支轮用直接的 parent，团队成员轮用根（成员轮 parent 为空，但审批必须归到根，
        // 否则「本会话都允许」与同工具待办的批量放行找不到它）。
        ChatCommand cmd = req.cmd();
        String approvalParent = cmd.getRootSessionId() != null && !cmd.getRootSessionId().isBlank()
                ? cmd.getRootSessionId() : cmd.getParentSessionId();
        return hitl.recordFrameworkPending(new HitlDecisionService.FrameworkPending(
                req.requestId(), cmd.getSessionId(), cmd.getUserId(), req.turnId(),
                req.toolName(), req.requestArgs(), approvalParent, cmd.getParentTurnId(), req.reason()));
    }

    /**
     * open 的按会话分片串行锁（固定 64 片）：open 本体是 check-then-act（held.get → 建实例 → held.put）。
     * 用户问答轮有轮级互斥挡着，但目标续跑/接回待办/答完补跟随三条旁路不经过它——两路同时 open 同一个
     * (uid, sessionId) 会各建一个 HarnessAgent 且都 session.start()，后写者覆盖 held，前一个泄漏且握着
     * 会话写租约（后续轮撞 "Session already has an active writer"）。冷启动建实例可达数十秒，同一会话的
     * 并发 open 本就该串行等；不同会话落在不同分片，互不牵连。固定分片免掉锁表清理与竞争移除麻烦。
     */
    private static final Object[] OPEN_LOCKS = new Object[64];
    static {
        for (int i = 0; i < OPEN_LOCKS.length; i++){ OPEN_LOCKS[i] = new Object(); }
    }

    public AgentSession open(ChatCommand cmd, String modelRef, String bindingKey,
                             Function<RuntimeContext, HarnessAgent> agentFactory) {
        return open(cmd, modelRef, bindingKey, agentFactory, true);
    }

    /**
     * @param attachSandbox false = 本轮是聊天档：不装配沙盒容器，直接建实例；
     *                      文件系统由调用方换成宿主临时目录（见 {@code SandboxService#chatScratchFilesystem}）。
     */
    public AgentSession open(ChatCommand cmd, String modelRef, String bindingKey,
                             Function<RuntimeContext, HarnessAgent> agentFactory,
                             boolean attachSandbox) {
        String key = key(cmd);
        synchronized (OPEN_LOCKS[Math.floorMod(key.hashCode(), OPEN_LOCKS.length)]) {
            return openLocked(new OpenSpec(cmd, modelRef, bindingKey, agentFactory, key, attachSandbox));
        }
    }

    /** 实例开启请求包：open 的全部参数 + 预算的会话键（openLocked 在锁内复用）。 */
    private record OpenSpec(ChatCommand cmd, String modelRef, String bindingKey,
                            Function<RuntimeContext, HarnessAgent> agentFactory, String key,
                            boolean attachSandbox) {
    }

    private AgentSession openLocked(OpenSpec spec) {
        String wantBinding = spec.bindingKey() == null ? "" : spec.bindingKey();
        Held current = held.get(spec.key());
        // /compact 强制压缩那一实例的 triggerMessages(1) 只应作用一轮：下次开轮丢掉它、用默认配置重建。
        // 两个标记都要取走（用 | 而不是 ||，否则第二个 remove 被短路、标记永久留着）。
        boolean stale = transientState.consumeRebuildAfterCompact(spec.key()) | staleConfigKeys.remove(spec.key());
        if (stale && current != null) {
            closeQuietly(spec.key(), current);
            held.remove(spec.key());
            current = null;
        }
        if (current != null && current.modelRef().equals(spec.modelRef())
                && current.bindingKey().equals(wantBinding)) {
            touch(spec.key());
            return current.session();
        }
        if (current != null) {
            // 旧实例不再能用：模型、人设、工具表、技能范围都只能在 build 期定。关掉并接管同一条会话
            // ——会话状态在 stateStore 里，重建不丢历史（与换模型同一套依据）。
            boolean modelChanged = !current.modelRef().equals(spec.modelRef());
            closeQuietly(spec.key(), current);
            held.remove(spec.key());
            if (modelChanged) {
                log.info("[agentx] 会话 {} 模型切换 {}→{}，重建实例并接管同一会话", spec.key(), current.modelRef(), spec.modelRef());
            } else {
                // spec.bindingKey() 现在含本机绝对路径（显式工作区的 root、隐式会话的 wsRoot），不落日志原文：
                // 只打短哈希供「这次是不是同一份键」排障，完整串仅内存比较。
                log.info("[agentx] 会话 {} 智能体换绑/改配置（binding {}→{}），重建实例并接管同一会话",
                        spec.key(), FrameworkKeys.bindingFingerprint(current.bindingKey()),
                            FrameworkKeys.bindingFingerprint(wantBinding));
            }
        }
        String ctxUid = spec.cmd().getUserId() == null || spec.cmd().getUserId().isBlank()
                ? "guest" : spec.cmd().getUserId();
        RuntimeContext.Builder ctxBuilder = RuntimeContext.builder()
                .userId(ctxUid)
                .sessionId(spec.cmd().getSessionId());
        // 子助手强制同步等待：父轮要等到人的审批答复，而不是模型填的 30s 就转异步、结果没人接。
        // 超时时框架会调 WenquConsultSubagent.interrupt()，那一支会被真正 stopTurn 收口。
        if (ConfigDefaults.AGENT_SPAWN_FORCE_SYNC) {
            int syncSeconds = com.wenqu.ai.agent.subagent.SubAgentBranchRuntime.spawnSyncTimeoutSeconds(configService);
            ctxBuilder.put("agentscope.subagent.force_sync", Boolean.TRUE);
            ctxBuilder.put("agentscope.subagent.force_sync_timeout_seconds", syncSeconds);
            log.info("[agentx] 子助手强制同步等待：{}s（session={}；超时后由 interrupt 真停分支）",
                    syncSeconds, spec.cmd().getSessionId());
        }
        // 沙盒上下文：挂上后框架的文件工具与 ShellExecuteTool 才有沙箱可用。
        // 取不到时返回 null（沙盒不可用 / 无会话），此时本轮不挂框架沙箱，
        // 模型退回无沙箱工具，而不是整轮失败。
        boolean sandboxOk = false;
        if (spec.attachSandbox() && sandboxService != null) {
            String uid = spec.cmd().getUserId();
            String sessionId = spec.cmd().getSessionId();
            if (uid != null && !uid.isBlank() && sessionId != null && !sessionId.isBlank()) {
                try {
                    // 有界装配：只等 10 秒。沙盒装配（建容器）挂在开轮路径上，基础设施一慢
                    // 整轮就一个字节都出不来；超时本轮退回无沙盒形态，
                    // 装配继续在后台跑完、下一轮命中。
                    io.agentscope.harness.agent.sandbox.SandboxContext sandboxCtx =
                            sandboxService.frameworkSandboxContextBounded(sessionId, uid,
                                    /* unrestrictedWrites */ false);
                    if (sandboxCtx != null) {
                        sandboxOk = true;
                        // 只挂 SandboxContext：文件系统由 build 期的 .abstractFilesystem(...) 那一份负责。
                        // 框架的 FilesystemTool / ShellExecuteTool 在 build 期就绑好了文件系统，
                        // 往这里再塞一份 AbstractFilesystem 只会多出一个「与内部消费者不同源」的第二实例
                        // （同一个容器、两份对象）；框架自己在 ensureSessionDefaults 里会把 build 期那份
                        // （workspaceManager.getFilesystem()）补进 ctx 供 sessionLog 等内部消费者用。
                        // 缺 SandboxContext 才是真缺：没有 defaultSandboxContext（问渠不走声明式 spec 路线），
                        // 框架解析不到沙箱。
                        ctxBuilder.put(io.agentscope.harness.agent.sandbox.SandboxContext.class, sandboxCtx);
                    }
                } catch (RuntimeException e) {
                    log.warn("[agentx] 框架沙箱上下文注入失败（session={}）：{}", sessionId, e.toString());
                }
            }
        }
        sandboxAttached.put(spec.key(), sandboxOk);
        // 本轮落点槽位必须进 RuntimeContext：重建实例时 buildAgent 里的工具闭包要捕获它，
        // 而工具调用发生在框架的弹性线程上，只有 ctx 里的这一份能保证「同一个会话同一个槽位」。
        ctxBuilder.put(AgentxTurnSlot.class, turnSlot(spec.key()));
        // 事件日志归档（框架的导出 outbox）：sink 挂在 RuntimeContext 上，框架建 SessionRecorder 时
        // 从这一份取（ReActAgent 认 SessionExportSink.CONTEXT_KEY），此后每轮心跳按持久游标增量送。
        // 按会话各挂一个 sink：事件本身不带会话号，写哪个文件只能由 sink 自己带着归属。
        if (archive != null && archive.enabled()) {
            ctxBuilder.put(io.agentscope.core.session.SessionExportSink.CONTEXT_KEY,
                    archive.sinkFor(ctxUid, spec.cmd().getSessionId()));
        }
        RuntimeContext ctx = ctxBuilder.build();
        HarnessAgent agent = spec.agentFactory().apply(ctx);
        AgentSession session = agent.session(ctx);
        session.start();
        held.put(spec.key(), new Held(agent, session, spec.modelRef(), wantBinding));
        cluster.claimHeld(spec.key());   // 实例归本副本：别的副本据此把人在回路的答复转投过来，而不是本地重建第二个
        touch(spec.key());
        evictOverflow();
        return session;
    }

    /**
     * 按「谁 + 哪条会话」取<b>当前进程内</b>的框架会话实例（只读，不新建、不建实例）。
     *
     * <p>给谁用：任务清单要按框架 state 回显，而 state 挂在常驻实例上。REST 端点读清单时
     * 实例可能不在（服务重启过、或这条会话还没在本进程答过一轮）——那属于「读不到」，
     * 调用方该回落别的来源，而不是在这里悄悄建一个空实例（建了就是凭空多一份状态）。
     *
     * @return null=这条会话当前没有进程内实例
     */
    public AgentSession peek(String userId, String sessionId) {
        if (sessionId == null || sessionId.isBlank()){ return null; }
        String uid = (userId == null || userId.isBlank()) ? "guest" : userId;
        Held h = held.get(uid + "|" + sessionId);
        return h == null ? null : h.session();
    }

    /**
     * 取这条会话当前进程里的框架实例（目标同步/验收要往<b>活状态</b>上写）。
     * <p>与 {@link #peek} 的分工：那个给「会话在不在本进程」用，这个给「要改框架状态」用——
     * 写活状态唯一的入口是实例上的 {@code updateAgentState}，{@code session.inspect()} 那份
     * 快照改完即丢。
     *
     * @return null=这条会话当前不在本进程（重启过/从未在本进程答过）：调用方按「下一轮开跑前
     *         再同步」处理，不报错——框架侧写本来就是每轮覆盖写，不缺这一笔
     */
    public HarnessAgent agentOf(String userId, String sessionId) {
        if (sessionId == null || sessionId.isBlank()){ return null; }
        String uid = (userId == null || userId.isBlank()) ? "guest" : userId;
        Held h = held.get(uid + "|" + sessionId);
        return h == null ? null : h.agent();
    }

    /** 本轮新出现的待办登记归属，供答复端点找回会话。 */
    public void notePending(String sessionKey, Map<String, SessionEvent> pending) {
        for (String requestId : pending.keySet()) {
            pendingOwner.put(requestId, sessionKey);
        }
    }

    /**
     * 这张待办属于哪条会话：本进程的登记表是快路径，查不到就问 {@code c_ai_tool_approval}——
     * 它是待办归属的真相源，所以<b>不另在 Redis 记一份</b>（两份归属迟早漂移，一份不会）。
     * 答复打到没有跑过这一轮的副本上，也能靠这里找回会话。
     */
    private String ownerOf(String requestId) {
        if (requestId == null){ return null; }
        String local = pendingOwner.get(requestId);
        if (local != null){ return local; }
        var row = hitl.findApproval(requestId);
        if (row == null || row.getSessionId() == null){ return null; }
        String uid = (row.getUserId() == null || row.getUserId().isBlank()) ? "guest" : row.getUserId();
        String sessionKey = uid + "|" + row.getSessionId();
        pendingOwner.put(requestId, sessionKey);
        return sessionKey;
    }

    /**
     * 占住这一条会话的跟随位：占到才该起一轮续跑（占不到说明已经有人在跟，不该有两个循环读同一条会话——
     * 那会各落一条助手消息）。
     */
    public boolean reserveFollower(String sessionKey) {
        if (sessionKey == null){ return false; }
        if (followers.putIfAbsent(sessionKey, Boolean.TRUE) != null){ return false; }// 本副本已有人在跟// 本副本已有人在跟
        if (cluster.acquireFollow(sessionKey)){ return true; }
        followers.remove(sessionKey);   // 别的副本占着这个位置，让位并撤销本地那格
        return false;
    }

    /**
     * 开新一轮问答时强制占位：这一路是权威的提问者（轮级互斥已经保证同会话同时只有一轮在答），
     * 不能因为上一轮的续跑还没让位就不跟。
     */
    public void claimFollower(String sessionKey) {
        if (sessionKey == null){ return; }
        followers.put(sessionKey, Boolean.TRUE);
        cluster.claimFollow(sessionKey);   // 新一轮的提问者权威：跨副本也照样占住
    }

    /** 跟随循环退出（正常收尾、超时、叫停都算）：让位，之后再有答复就补起一个新的。 */
    public void releaseFollower(String sessionKey) {
        if (sessionKey == null){ return; }
        followers.remove(sessionKey);
        cluster.releaseFollow(sessionKey);
    }

    public boolean hasFollower(String sessionKey) {
        // 「答完有没有人接着把这一轮跑完并落库」必须跨副本答：跟随循环在别的副本上也在读同一条会话
        return sessionKey != null && (followers.containsKey(sessionKey) || cluster.followHeld(sessionKey));
    }

    /**
     * 当前进程里活着的框架会话的工具表（系统巡检用）。
     * <p>只读快照，不新建实例：巡检要答的是「这个进程里挂着的会话有没有漏闸」，
     * 为了看一眼就建实例等于凭空多一份状态。
     */
    public java.util.List<io.agentscope.core.tool.Toolkit> liveToolkits() {
        java.util.List<io.agentscope.core.tool.Toolkit> out = new java.util.ArrayList<>();
        for (Held h : held.values()) {
            if (h.agent() != null && h.agent().getToolkit() != null){ out.add(h.agent().getToolkit()); }
        }
        return out;
    }

    /**
     * 答复之后确认「有人把这一轮跟到收尾」，没有就补起一个。
     * <p>归属记录（{@code c_ai_tool_approval} 那一行）在这一刻已经是终态，所以 turnId 只能从表里取——
     * 它是续跑那一跑的记账身份（待办、任务清单、步数预算都挂在它下面）。
     */
    private void ensureFollowing(String requestId) {
        ResumeHandler h = resumeHandler;
        if (h == null || requestId == null){ return; }
        var row = hitl.findApproval(requestId);
        if (row == null){ return; }
        // 该不该起、能不能起（同一条会话不许两个循环对着跟）由引擎那侧的原子占坑决定，这里只负责问一声
        h.follow(row.getSessionId(), row.getUserId(), row.getTurnId(), false, null);
    }

    /**
     * 答复一张确认卡：本副本持有实例就本地执行，别的副本持有就转投过去。
     *
     * @param scope {@code "session"} = 本次会话都允许（同一工具后续不再弹卡）；空/null = 只批这一步
     * @return false = 这个审批号不属于框架引擎的任何会话（交回人在回路的旧通道处理）
     */
    public boolean respond(String approvalId, boolean approved, String reason, String scope) {
        if (routeAnswerElsewhere(new AnswerRoute(approvalId, "approval", approved, reason, null, null, scope))) {
            return true;
        }
        return respondLocal(approvalId, approved, reason, "session".equals(scope));
    }

    /**
     * 「本次会话都允许」之后，把同一根会话下同一把工具<b>已经挂着</b>的其它卡一并批准。
     * <p>为什么必须做：同一步并发发出 4 个 SQL 时，框架会挂 4 张卡；只批第一张并写下会话放行，
     * 另外 3 张仍停在审批等待里——放行只影响「下一次调用」，救不了已经在等的那几次。
     * <p>失败不抛出：单张卡投递失败只留它与用户的点击，不让一次放行回滚。
     *
     * @return 成功一并批准的审批号（前端据此把这些卡一起收掉）
     */
    public java.util.List<String> resolveSiblingsAfterSessionGrant(String approvalId) {
        var row = hitl.findApproval(approvalId);
        if (row == null){ return java.util.List.of(); }
        String root = sessionToolGrants.rootSessionIdForApproval(row);
        var others = hitl.pendingSameToolUnderRoot(root, row.getToolName(), row.getUserId(), approvalId);
        if (others.isEmpty()){ return java.util.List.of(); }
        java.util.List<String> resolved = new java.util.ArrayList<>();
        for (var other : others) {
            String id = other.getId();
            if (id == null || id.isBlank()){ continue; }
            try {
                if (respond(id, true, null, null)){ resolved.add(id); }
            } catch (RuntimeException e) {
                log.warn("[agentx] 会话放行后一并批准失败（保留原卡） id={} tool={}: {}",
                        id, row.getToolName(), e.toString());
            }
        }
        if (!resolved.isEmpty()) {
            log.info("[agentx] 会话放行后一并批准同工具待办: approval={} tool={} count={}",
                    approvalId, row.getToolName(), resolved.size());
        }
        return resolved;
    }

    /**
     * 实例在别的副本上：把这次裁决转投给持有者执行。
     * <p>不在本地重建实例是刻意的——同一条会话两个进程各持一份框架实例会撞会话写租约
     * （"Session already has an active writer"），而且两边都会各落一条助手消息。
     * 只有<b>确实没人持有</b>时才走下面的接续重建路径（与进程重启后接回同一套）。
     */
    /** 裁决转投包：本机没有该待办的实例时，整包转给持有副本。 */
    private record AnswerRoute(String requestId, String kind, boolean approved, String reason,
                               String answer, String outcome, String scope) {
    }

    private boolean routeAnswerElsewhere(AnswerRoute route) {
        String requestId = route.requestId();
        String kind = route.kind();
        String sessionKey = ownerOf(requestId);
        if (sessionKey == null || held.containsKey(sessionKey)){ return false; }
        if (!cluster.heldElsewhere(sessionKey)){ return false; }
        boolean ok = cluster.forwardAnswer(sessionKey, kind, requestId, route.approved(), route.reason(),
                route.answer(), route.outcome(), route.scope());
        if (ok) {
            pendingOwner.remove(requestId);
            log.info("[agentx] 答复已转投持有副本: kind={} id={} host={}", kind, requestId, cluster.heldBy(sessionKey));
        }
        return ok;
    }

    /**
     * 登记「本次会话都允许」：按审批行上的工具名落到<b>根会话</b>的作用域。
     * <p>为什么不是执行侧的子会话：用户点的「本会话」是对话页那条根会话，而执行发生在一次次派出去的
     * 临时子会话/团队成员会话里。挂在子会话上，下一次派遣就换了一条会话，放行随之丢失。
     * <p>写 Redis 是刻意的：审批可能在另一个副本上点、下一次派遣可能在另一个副本建实例，
     * 进程内槽位跨不过去。工具名取库里的那一行，不信客户端传的名字。
     */
    private void allowToolForSession(String approvalId, String sessionKey) {
        var row = hitl.findApproval(approvalId);
        if (row == null){ return; }
        String tool = row.getToolName();
        if (tool == null || tool.isBlank()){ return; }
        String scope = sessionToolGrants.scopeKeyForApproval(row);
        if (scope == null) {
            // 审批行缺会话归属时保留旧行为：至少让当前执行会话下一次不再问
            log.warn("[FAIL-LOUD] 本会话放行找不到根会话作用域 approval={} session={}", approvalId, sessionKey);
            return;
        }
        sessionToolGrants.grant(scope, tool);
        log.info("[agentx] 本次会话都允许: scope={} tool={} approval={}", scope, tool, approvalId);
    }

    private boolean respondLocal(String approvalId, boolean approved, String reason, boolean forSession) {
        // 归属不先摘：会话正忙导致这次没投递出去时，用户再点一次还要靠它找回这条会话
        String sessionKey = pendingOwner.get(approvalId);
        Held h = sessionKey == null ? null : held.get(sessionKey);
        if (h == null) {
            boolean ok = resume(approvalId, "approval", approved, reason, null) != null;
            if (ok && forSession && approved){ allowToolForSession(approvalId, sessionKey); }
            return ok;
        }
        // 框架自己找回待办所属的原任务与工具调用并安排接续执行，这里不拼工具 ID、也不再调 resume
        AgentSession.Task resumed;
        try {
            resumed = respondWhenIdle(() -> h.session().respond(approvalId,
                    approved ? io.agentscope.harness.agent.session.SessionAnswer.approve()
                            : io.agentscope.harness.agent.session.SessionAnswer.reject(reason)));
        } catch (IllegalStateException busy) {
            log.warn("[agentx] 裁决未投递：会话仍在执行上一步，卡片保留可重试 id={} session={}: {}",
                    approvalId, sessionKey, busy.getMessage());
            return false;
        }
        pendingOwner.remove(approvalId);
        hitl.resolveFrameworkPending(approvalId, approved ? "APPROVED" : "REJECTED", null, reason);
        // 只在裁决真的投递进去之后登记会话级放行：投递失败时卡片仍挂着，用户还可能改点拒绝
        if (forSession && approved){ allowToolForSession(approvalId, sessionKey); }
        log.info("[agentx] 待办已答复 requestId={} approved={} → 接续任务={}",
                approvalId, approved, resumed == null ? "无" : resumed.commandId());
        ensureFollowing(approvalId);
        return resumed != null;
    }

    /**
     * 等会话空闲再投递一次裁决。
     * <p>为什么需要等：框架的 {@code AgentSession.respond} 要求会话空闲（{@code requireIdle}）。
     * 同一会话并行挂着多张待办时，用户先批一张、子轮立刻开跑，紧接着批第二张就会撞上
     * 「Wait for the current execution to stop」而失败。这里在繁忙时短暂重试：执行通常只是在跑上一步的工具，
     * 几秒内就会回到等人状态。
     * <p>超时仍繁忙就抛回给调用方，由它返回「稍后重试」而不是把卡片作废（待办行保持 PENDING）。
     */
    private static AgentSession.Task respondWhenIdle(java.util.function.Supplier<AgentSession.Task> call) {
        long deadline = System.currentTimeMillis() + 8_000L;
        long waitMs = 100L;
        while (true) {
            try {
                return call.get();
            } catch (IllegalStateException busy) {
                String m = busy.getMessage();
                boolean idleGuard = m != null && m.contains("current execution to stop");
                if (!idleGuard || System.currentTimeMillis() >= deadline){ throw busy; }
                try {
                    Thread.sleep(waitMs);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw busy;
                }
                waitMs = Math.min(400L, waitMs * 2);
            }
        }
    }

    /**
     * 答复一个提问卡（问题类待办）。与确认卡同一条通道：框架自己找回是哪一次工具调用在等人。
     *
     * @return false = 该 askId 不属于框架会话（交回人在回路的旧通道）
     */
    public boolean respondAsk(String askId, String answerText) {
        if (routeAnswerElsewhere(new AnswerRoute(askId, "ask", true, null, answerText, null, null))) {
            return true;
        }
        return respondAskLocal(askId, answerText);
    }

    private boolean respondAskLocal(String askId, String answerText) {
        String sessionKey = pendingOwner.get(askId);
        Held h = sessionKey == null ? null : held.get(sessionKey);
        if (h == null){ return resume(askId, "ask", true, null, answerText) != null; }
        AgentSession.Task resumed;
        try {
            resumed = respondWhenIdle(() -> h.session().respond(askId,
                    io.agentscope.harness.agent.session.SessionAnswer.text(answerText)));
        } catch (IllegalStateException busy) {
            log.warn("[agentx] 提问答复未投递：会话仍在执行上一步，卡片保留可重试 askId={} session={}: {}",
                    askId, sessionKey, busy.getMessage());
            return false;
        }
        pendingOwner.remove(askId);
        hitl.resolveFrameworkPending(askId, "ANSWERED", null, answerText);
        log.info("[agentx] 提问已答复 askId={} → 接续任务={}", askId, resumed.commandId());
        ensureFollowing(askId);
        return true;
    }

    /**
    // 计划卡的界面终态/退回状态/修改意见：跨轮瞬时状态，统一落 TransientSessionState（Redis）。
    // 进程重启后仍在——计划卡不会因为一次重启丢掉「已拒绝/已取代」的定格。

    /** 计划卡的裁决：批准走 approve，其余按拒绝并把用户意见作为理由送回模型。 */
    public boolean respondPlanApproval(String planApprovalId, boolean approved, String reason) {
        return respondPlanApproval(planApprovalId, approved, reason, approved ? "approve" : "reject");
    }

    /**
     * @param outcome 界面终态：approve / revise（退回重出）/ supersede（继续对话、本版作废）/ reject（取消本轮）
     */
    public boolean respondPlanApproval(String planApprovalId, boolean approved, String reason, String outcome) {
        if (routeAnswerElsewhere(new AnswerRoute(planApprovalId, "plan", approved, reason, null, outcome, null))) {
            return true;
        }
        return respondPlanLocal(planApprovalId, approved, reason, outcome);
    }

    private boolean respondPlanLocal(String planApprovalId, boolean approved, String reason, String outcome) {
        String sessionKey = ownerOf(planApprovalId);
        Held live = sessionKey == null ? null : held.get(sessionKey);
        String why = reason == null || reason.isBlank() ? "用户未批准这版计划" : reason;
        if (live == null) {
            // 重启后接回：续跑起来才算裁决送达；界面终态按这条会话的归属键留下
            // （原写法在 remove 之后再回查 pendingOwner，取到的永远是空串——终态存进空键，
            //  引擎按会话键取不到，卡片就在「已拒绝」之后仍挂着「等待中」）
            if (sessionKey == null || resume(planApprovalId, "plan", approved, why, null) == null){ return false; }
            pendingOwner.remove(planApprovalId);
            transientState.putPlanOutcome(sessionKey, outcome);
            notePlanOutcomeState(sessionKey, outcome, why);
            return true;
        }
        Held h = live;
        try {
            respondWhenIdle(() -> h.session().respond(planApprovalId, approved
                    ? io.agentscope.harness.agent.session.SessionAnswer.approve()
                    : io.agentscope.harness.agent.session.SessionAnswer.reject(why)));
        } catch (IllegalStateException busy) {
            log.warn("[agentx] 计划裁决未投递：会话仍在执行上一步，卡片保留可重试 id={} session={}: {}",
                    planApprovalId, sessionKey, busy.getMessage());
            return false;
        }
        pendingOwner.remove(planApprovalId);
        hitl.resolveFrameworkPending(planApprovalId, approved ? "APPROVED"
                : "supersede".equals(outcome) ? "SUPERSEDED" : "REJECTED", null, why);
        transientState.putPlanOutcome(sessionKey, outcome);
        notePlanOutcomeState(sessionKey, outcome, why);
        log.info("[agentx] 计划卡已裁决 id={} approved={} outcome={}", planApprovalId, approved, outcome);
        ensureFollowing(planApprovalId);
        return true;
    }

    /** 记下界面计划状态：退回重出期间 planRevising=true，意见留给下一版的 feedback。 */
    private void notePlanOutcomeState(String sessionKey, String outcome, String reason) {
        if (sessionKey == null){ return; }
        if ("revise".equals(outcome)) {
            transientState.planRevising(sessionKey, true, reason);
        } else {
            transientState.planRevising(sessionKey, false, null);
        }
    }

    /** 新的 deep_plan_approval 已落地：退回重出状态结束，等待用户裁决这一版。 */
    public void markPlanPending(String sessionKey) {
        if (sessionKey == null){ return; }
        transientState.clearPlanRevision(sessionKey);
    }

    /** 这一会话此刻是否处于「已提交修改、新稿还没落地」的等待期 */
    public boolean isPlanRevising(String sessionKey) {
        return transientState.isPlanRevising(sessionKey);
    }

    /** 最近一次「退回重出」提交的修改意见（产出下一版计划的那条） */
    public String peekPlanFeedback(String sessionKey) {
        return transientState.peekPlanFeedback(sessionKey);
    }

    /** 引擎取走并清掉本轮的计划裁决（一次裁决只对应一次定格）。 */
    public String takePlanOutcome(String sessionKey) {
        return transientState.takePlanOutcome(sessionKey);
    }

    /** 只看不取：跟随循环要在「还在跑」的时候就知道用户点了继续对话，取走了收尾就没得发帧。 */
    public String peekPlanOutcome(String sessionKey) {
        return transientState.peekPlanOutcome(sessionKey);
    }

    /**
     * 这张待办此刻是否真能被答（进程内还持有那条会话）。
     * <p>恢复端点的 {@code live=false} 语义是「卡片取回也没人能唤醒」（进程重启/多副本在别的实例上）；
     * 框架待办的唤醒句柄在 {@code AgentSession} 上，所以存活判据是这里而不是旧通道的内存表。
     */
    public boolean isLive(String requestId) {
        String sessionKey = ownerOf(requestId);
        if (sessionKey == null){ return false; }
        // 「答了有没有人接着跑」要跨副本答：实例在别的副本上也一样能唤醒这张卡
        return held.containsKey(sessionKey) || cluster.heldBy(sessionKey) != null;
    }

    /**
     * 提问卡前台等待到点、已按 pending 把说明送回模型：这一行不作废，落成 {@code CONTINUED}
     * （DSH 的同名状态）——卡片仍可答，答案不再回灌那次工具调用，而是作为一条用户消息 steer 进会话。
     * <p>摘掉归属：框架那条待办已经结算，本轮收尾的「一锅端」不该再碰它。
     */
    public void markAskContinued(String requestId, String notice) {
        if (requestId == null){ return; }
        pendingOwner.remove(requestId);
        hitl.markAskContinued(requestId, notice);
    }

    /**
     * 这条会话当前挂着的第一个框架待办 requestId（团队消息等待用）：
     * team_wait 挂起后，后来的成员消息要据此 respond 恢复那一轮。没有待办返回 null。
     */
    public String pendingRequestIdOf(String userId, String sessionId) {
        if (sessionId == null || sessionId.isBlank()){ return null; }
        String key = (userId == null || userId.isBlank() ? "guest" : userId) + "|" + sessionId;
        for (Map.Entry<String, String> e : pendingOwner.entrySet()) {
            if (key.equals(e.getValue())){ return e.getKey(); }
        }
        return null;
    }

    /**
     * 等待预算用尽或用户叫停：把这条会话还挂着的待办落成终态并摘掉归属。
     * <p>不落终态的话库里永远留着 PENDING——刷新后端点还会把一张已经作废的卡片重建出来，
     * 用户答了才发现什么都没发生。超时与叫停都不替用户代答（既有口径），这里只改状态。
     *
     * @param status {@code TIMEOUT}=等满预算，{@code STOPPED}=用户叫停（与手写侧
     *               {@code HitlDecisionService.terminateSessionWaits} 同一组词）
     */
    public void markPendingTerminal(String userId, String sessionId, String status) {
        if (sessionId == null || sessionId.isBlank()){ return; }
        markPendingTerminal((userId == null || userId.isBlank() ? "guest" : userId) + "|" + sessionId, status);
    }

    public void markPendingTerminal(String sessionKey, String status) {
        if (sessionKey == null){ return; }
        for (Map.Entry<String, String> e : new java.util.LinkedHashMap<>(pendingOwner).entrySet()) {
            if (!sessionKey.equals(e.getValue())){ continue; }
            hitl.resolveFrameworkPending(e.getKey(), status, null, null);
            pendingOwner.remove(e.getKey());
        }
    }

    /**
     * 这些待办在问渠侧是不是都已经没人能答了（记录已落终态，或压根没落过库）。
     * <p>给「上一轮停在等人裁决、这一轮再也起不动」的自愈判据用：恢复端点只列 PENDING，
     * 所以非 PENDING 就等于这张卡不会再有人答——框架那一轮不该继续占着会话。见 {@code abandoned} 的调用方。
     */
    public boolean abandoned(java.util.Collection<String> requestIds) {
        if (requestIds == null || requestIds.isEmpty()){ return true; }
        for (String id : requestIds) {
            var rec = hitl.findApproval(id);
            if (rec != null && "PENDING".equals(rec.getStatus())){ return false; }
        }
        return true;
    }

    /**
     * 按「这一轮」进出计划模式。实例是按会话常驻的，所以计划模式不能在 build 期定死；
     * 框架给的是 {@code enterPlanMode(userId, sessionId)} 这一对显式开关，用完必须退出，
     * 否则下一条不想要计划的轮会继承它。
     *
     * @return 这一轮计划模式最终是否真的处于激活位（on=true 时若没能进入即返回 false）
     */
    public boolean setPlanMode(ChatCommand cmd, boolean on) {
        return planMode.setPlanMode(cmd, on);
    }

    /**
     * 手动 /compact 在框架引擎下的落点：这一条会话下一次建实例时强制压缩。
     * <p>为什么是「下一次」而不是「当场」：框架的压缩长在推理循环里（{@code CompactionMiddleware} 在
     * 每次模型调用前判阈值），它没有「把已有会话就地压一次」的入口。而 /compact 要的结果就是
     * 「下一次提问别再背着那些旧对话」——在下一次提问开跑之前压，效果与用户要的是同一件事。
     * <p>值=用户给这一次压缩的摘要要求（空串＝没提要求）：随强制压缩一起进那一个实例的摘要提示词，
     * 取走即清，不会串到之后的轮次（{@link #markRebuildAfterCompact} 保证强制配置只作用一次）。
     */
    // 强制压缩的「下一次提问生效」指令：同样落 TransientSessionState（Redis），取走即清。

    /**
     * 这条会话<b>当前生效</b>的那份框架摘要：只读进程内活实例的框架状态，绝不新建实例。
     * <p><b>为什么读状态而不是读会话日志</b>：压缩产物只被 {@code CompactionMiddleware} 写进
     * {@code AgentState.contextMutable()} 首位，框架的原生日志里根本没有这条消息
     * （{@code SessionViews.transcript()} 只回放 message/user、message/assistant、tool/result、
     * turn/output 四类事件）。拿 transcript 找摘要，判据永远不成立。
     *
     * @return null=本进程没有这条会话的活实例，或它当前没有摘要
     */
    public CompactionViews.CompactionSummary liveCompactionSummary(String userId, String sessionId) {
        if (sessionId == null || sessionId.isBlank()){ return null; }
        String uid = (userId == null || userId.isBlank()) ? "guest" : userId;
        Held h = held.get(uid + "|" + sessionId);
        if (h == null || h.agent() == null){ return null; }
        try {
            RuntimeContext ctx = RuntimeContext.builder().userId(uid).sessionId(sessionId).build();
            AgentState state = h.agent().getDelegate().getAgentState(ctx);
            return state == null ? null : CompactionViews.summaryOf(state.contextMutable());
        } catch (Exception e) {
            log.warn("[agentx] 框架活摘要读不出 (session={}): {}", sessionId, e.toString());
            return null;
        }
    }

    /**
     * 丢掉某会话的常驻实例，让下一轮按最新配置重建（会话状态在 stateStore，历史不丢）。
     * <p>用于「会话级配置改变，只影响 build 期装配」的场景——典型是团队开关：团队模式决定
     * 是否挂 team_* / team_task_* 工具与团队提示词，这些都烤在常驻实例里，开关一变必须重建，
     * 否则新工具永远挂不上、模型永远看不到。
     */
    public void evictSession(String userId, String sessionId) {
        if (sessionId == null || sessionId.isBlank()){ return; }
        String key = (userId == null || userId.isBlank() ? "guest" : userId) + "|" + sessionId;
        Held h = held.remove(key);
        if (h != null) {
            order.remove(key);
            cluster.releaseHeld(key);
            closeQuietly(key, h);
        }
        turnSlots.remove(key);
    }

    /** 登记一次强制压缩并丢掉常驻实例（下一轮会带新配置重建；会话状态在 stateStore 里，不丢历史）。 */
    public void requestCompact(String userId, String sessionId, String instruction) {
        String key = (userId == null || userId.isBlank() ? "guest" : userId) + "|" + sessionId;
        transientState.putCompactRequest(key, instruction);
        Held h = held.remove(key);
        if (h != null) {
            order.remove(key);
            cluster.releaseHeld(key);
            closeQuietly(key, h);
        }
        // 实例与槽位一起丢：下一轮会按新配置重建，槽位由 turnSlot(cmd) 现建
        turnSlots.remove(key);
    }

    /**
     * 取走并清掉这次强制压缩（一次请求只对应一次生效）。
     *
     * @return 用户给这一次压缩的摘要要求（空串＝没提）；null=没有待生效的强制压缩
     */
    public String takeCompactRequest(String sessionKey) {
        return transientState.takeCompactRequest(sessionKey);
    }

    /**
     * 标「下一次开轮重建」：配合 {@code takeCompactRequest} 的强制压缩用——强制压缩的
     * {@code triggerMessages(1)} 会烤进常驻实例，若不复位会被该会话后续每一轮继承（每轮都压）。
     * 标记后，下一轮 {@link #open} 会丢掉这个实例、用默认压缩配置重建，保证「/compact 只压一次」。
     */
    public void markRebuildAfterCompact(String sessionKey) {
        transientState.markRebuildAfterCompact(sessionKey);
    }

    /**
     * 标「这个人的会话下一次开轮重建实例」——用于**只能在 build 期定**的个人偏好发生变化时。
     * <p>典型就是「自动提炼记忆」：它落到 {@code MemoryConfig.flushTrigger}，而配置烤在常驻实例里，
     * 不重建就会让用户看到「我关了，它还在往记忆里写」（或反过来：开了却没生效）。
     * <p>只标不删：正在跑的那一轮不受影响，下一轮 {@link #open} 才换实例——历史在 stateStore 里，
     * 换实例不等于丢上下文。
     */
    private final java.util.Set<String> staleConfigKeys = ConcurrentHashMap.newKeySet();

    public void markConfigStale(String uid) {
        if (uid == null || uid.isBlank()){ return; }
        String prefix = uid + "|";
        for (String key : held.keySet()) {
            if (key.startsWith(prefix)){ staleConfigKeys.add(key); }
        }
    }

    /**
     * 标「全部活跃会话下一轮重建」——用于**平台级**且只能在 build 期定的配置变化
     * （当前是 {@code memory.*}：flush 节流、consolidation 上限、硬上限、日账保留期）。
     * <p>只标不删：正在跑的那一轮不受影响；没有活实例的会话下次 open 本来就会按新配置建。
     */
    public void markAllConfigStale() {
        staleConfigKeys.addAll(held.keySet());
    }

    /**
     * 关掉某个用户的全部常驻实例（清空长期记忆/删除账号时用）。
     * <p>只 mark stale 不够：正在跑的会话收尾时还会 flush，清空后又被写回一条。
     * 这里先关实例再删文件，语义才是「清空」；下一次提问会按 stateStore 里的历史重建实例。
     *
     * @return 关掉的实例数
     */
    public int evictUser(String uid) {
        if (uid == null || uid.isBlank()){ return 0; }
        String prefix = uid + "|";
        int closed = 0;
        for (String key : new java.util.ArrayList<>(held.keySet())) {
            if (!key.startsWith(prefix)){ continue; }
            Held h = held.remove(key);
            cluster.releaseHeld(key);
            order.remove(key);
            stepBudgets.remove(key);
            repeatGuards.remove(key);
            chatModels.remove(key);
            frameworkToolGates.remove(key);
            turnSlots.remove(key);
            followers.remove(key);
            transientState.clear(key);
            staleConfigKeys.remove(key);
            if (h != null) {
                closeQuietly(key, h);
                closed++;
            }
        }
        return closed;
    }

    /** 建实例时登记这一路会话的步数预算闸（引擎在 {@code buildAgent} 里回调）。 */
    public void noteStepBudget(String sessionKey, AgentxStepBudget budget) {
        if (sessionKey != null && budget != null){ stepBudgets.put(sessionKey, budget); }
    }

    /** 取这一轮所属实例的步数预算闸；实例还没建出来时返回 null（开轮即会建，不该长期为空）。 */
    public AgentxStepBudget stepBudget(String sessionKey) {
        return stepBudgets.get(sessionKey);
    }

    /** 建实例时登记这一路会话的重复调用闸（与 {@link #noteStepBudget} 同一套登记口）。 */
    public void noteRepeatGuard(String sessionKey, AgentxRepeatGuard guard) {
        if (sessionKey != null && guard != null){ repeatGuards.put(sessionKey, guard); }
    }

    /** 取这一轮所属实例的重复调用闸；实例还没建出来时返回 null。 */
    public AgentxRepeatGuard repeatGuard(String sessionKey) {
        return repeatGuards.get(sessionKey);
    }

    /** 建实例时登记这一路会话的主链模型包装器（引擎在 {@code buildAgent} 里回调）。 */
    public void noteChatModel(String sessionKey, MeteredModel model) {
        if (sessionKey != null && model != null){ chatModels.put(sessionKey, model); }
    }

    /** 这一路会话的主链模型包装器；实例没建出来时返回 null（本轮没有模型调用，也就没有断流可判）。 */
    public MeteredModel chatModel(String sessionKey) {
        return chatModels.get(sessionKey);
    }

    /**
     * 登记这条会话的框架工具档位闸。
     *
     * <p>与 {@link #noteStepBudget} 同一形态：middleware 只能在 build 期挂载，
     * 而闸的状态（当前轮标签）要按轮更新，所以实例随会话常驻、这里只做登记。
     */
    public void noteFrameworkToolGate(String sessionKey, AgentxFrameworkToolGate gate) {
        if (sessionKey != null && gate != null){ frameworkToolGates.put(sessionKey, gate); }
    }

    /** 取这一轮所属实例的框架工具档位闸；实例还没建出来时返回 null。 */
    public AgentxFrameworkToolGate frameworkToolGate(String sessionKey) {
        return frameworkToolGates.get(sessionKey);
    }

    /**
     * 按会话键直接答复一条待办——<b>不</b>走「归属查不到就重启接回」那一层。
     * <p>恢复路径自己要用这个口：那条路是先查表、重建实例、再 respond，若再走回带兜底的入口，
     * 就会自己绕回重启分支。
     */
    public AgentSession.Task respondRaw(String sessionKey, ResumeReq req) {
        Held h = sessionKey == null ? null : held.get(sessionKey);
        if (h == null || req.requestId() == null){ return null; }
        io.agentscope.harness.agent.session.SessionAnswer a = switch (req.kind() == null ? "approval" : req.kind()) {
            case "ask" -> io.agentscope.harness.agent.session.SessionAnswer.text(
                    req.answer() == null ? "" : req.answer());
            default -> req.approved() ? io.agentscope.harness.agent.session.SessionAnswer.approve()
                    : io.agentscope.harness.agent.session.SessionAnswer.reject(
                            req.reason() == null || req.reason().isBlank() ? "用户未批准" : req.reason());
        };
        return h.session().respond(req.requestId(), a);
    }

    /**
     * 把这句话插进此刻正在跑的那一轮（框架原生 steer，运行中插话）。
     * <p><b>为什么这条能保底</b>：框架只在「真的有在跑的 run 且写租约还活着」时收货
     * （{@code SessionRecorder} 每秒续租，长工具调用期间也算活着），收下之后它在<b>下一次调模型之前</b>
     * 被写进会话上下文并记一条 {@code inbox/applied}；而这一轮没读到这句就<b>不收尾</b>
     * （{@code ReActAgent#settleSession} → {@code SessionExecution#continueOrClose}）。
     * 插话必须走框架自己的通道：框架引擎的模型直调工具不经过把插话附在工具结果尾部的守卫链，
     * 否则那句话只进历史不进模型；收据号留给收尾对账。
     *
     * @return 框架的收据号（{@code InputReceipt.inputId}，与 {@code inbox/applied} 里那些 commandId 同源）；
     *         null=这一轮不收插话：进程内没有这条会话的实例（工作流轮、重启后还没在本机答过）、
     *         没有在跑的 run、或租约已过期
     */
    public String steer(String userId, String sessionId, String modelText) {
        return steer(userId, sessionId, modelText, null, false);
    }

    /**
     * 带图的插话：图片以 data URL 在<b>内存里</b>拼成多模态消息，不落盘——交付成功之后才由调用方落库，
     * 框架拒收时不能留下孤儿图片文件。
     *
     * @param imageDataUrls 原始 data URL（未落盘）；空/不可读图时退回纯文本插话
     * @param visionCapable 本轮模型能不能读图（判据由装配方注入，与正常轮同一个口径）
     */
    public String steer(String userId, String sessionId, String modelText,
                        java.util.List<String> imageDataUrls, boolean visionCapable) {
        AgentSession session = peek(userId, sessionId);
        if (session == null){ return null; }
        try {
            io.agentscope.core.message.Msg multimodal =
                    (visionCapable && imageDataUrls != null && !imageDataUrls.isEmpty())
                            ? com.wenqu.ai.agentx.turn.TurnPromptAssembler
                                    .buildMultimodalMsgFromDataUrls(modelText, imageDataUrls)
                            : null;
            return (multimodal != null ? session.steer(java.util.List.of(multimodal)) : session.steer(modelText))
                    .inputId();
        } catch (RuntimeException e) {
            // 框架对「没有正在跑的轮」抛 IllegalStateException：这不是失败，是插话时机没赶上，
            // 调用方按「未接受」处理（内容退回输入框），不能让人看到 500
            log.info("[agentx] 插话未被框架会话接收 session={}: {}", sessionId, e.toString());
            return null;
        }
    }

    /**
     * 这条会话常驻实例的模型引用：插话要按「这一轮能不能读图」决定送不送图片。
     * @return null=这条会话当前没有进程内实例（插话本来也会被框架拒绝）
     */
    public String modelRefOf(String userId, String sessionId) {
        if (sessionId == null || sessionId.isBlank()){ return null; }
        String uid = (userId == null || userId.isBlank()) ? "guest" : userId;
        Held h = held.get(uid + "|" + sessionId);
        return h == null ? null : h.modelRef();
    }

    public void interrupt(ChatCommand cmd) {
        Held h = held.get(key(cmd));
        if (h != null){ h.session().interrupt(); }
    }

    public String key(ChatCommand cmd) {
        return (cmd.getUserId() == null ? "guest" : cmd.getUserId()) + "|" + cmd.getSessionId();
    }

    /**
     * 本会话这一轮建实例时沙盒是否装配成功（见 {@link #sandboxAttached}）。
     * 只在 <b>build 期间</b>有意义：openLocked 在调 agentFactory 之前写，引擎在 buildAgent 里读。
     */
    public boolean sandboxAttached(String sessionKey) {
        return Boolean.TRUE.equals(sandboxAttached.get(sessionKey));
    }

    /** 这条会话当前是否有常驻实例（续跑轮判档位时用：有实例就沿用它上一次的档位）。 */
    public boolean hasHeld(String sessionKey) {
        return held.containsKey(sessionKey);
    }

    private void touch(String key) {
        order.remove(key);
        order.addLast(key);
    }

    private void evictOverflow() {
        while (order.size() > MAX_HELD) {
            String oldest = order.pollFirst();
            Held h = oldest == null ? null : held.remove(oldest);
            if (h != null) {
                cluster.releaseHeld(oldest);
                closeQuietly(oldest, h);
            }
        }
        // 槽位不跟着实例立刻删：工具闭包捕获的是它，删了之后这条会话下一轮会拿到一个新槽位，
        // 已建好的工具却还指着旧的那个（又变回「工具写上一轮」）。只在高水位时清理<b>没有实例、
        // 也没有在跑</b>的槽位，避免长跑进程里按会话无限增长。
        if (turnSlots.size() > MAX_HELD * 4) {
            turnSlots.entrySet().removeIf(e ->
                    !held.containsKey(e.getKey()) && !e.getValue().active());
        }
    }

    private void closeQuietly(String key, Held h) {
        sandboxAttached.remove(key);
        try {
            h.session().close();
        } catch (Exception e) {
            log.warn("[agentx] 关闭会话失败 {}: {}", key, e.toString());
        }
        try {
            h.agent().close();
        } catch (Exception e) {
            log.warn("[agentx] 关闭框架实例失败 {}: {}", key, e.toString());
        }
    }

    public void noteGroupedSurface(String sessionKey, java.util.Set<String> names) {
        toolSurface.noteGroupedSurface(sessionKey, names);
    }

    public java.util.List<String> applyToolSurface(ChatCommand cmd, java.util.Set<String> allowed,
                                                   com.wenqu.ai.agent.permission.ExecutionPolicy policy) {
        return toolSurface.applyToolSurface(cmd, allowed, policy);
    }

    /**
     * 手动 /compact：有活实例就地压并写回，没有则排到下一次提问前（实现见 {@link FrameworkCompaction}）。
     */
    public Map<String, Object> compactNow(String userId, String sessionId, String instruction) {
        return compaction.compactNow(userId, sessionId, instruction);
    }

    /** 会话键 → 进程内实例（工具面协作者的回调落点）。 */
    FrameworkSessions.Held heldOrNull(String sessionKey) {
        return sessionKey == null ? null : held.get(sessionKey);
    }
}
