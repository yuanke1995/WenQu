package com.wenqu.ai.agentx.team;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import org.springframework.stereotype.Component;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.chat.ChatRunRuntime;
import com.wenqu.ai.agent.team.AgentTeamService;
import com.wenqu.ai.model.Session;
import com.wenqu.ai.service.user.UserIdentityService;
import com.wenqu.ai.service.chat.CollectingSseEmitter;
import com.wenqu.ai.service.chat.TurnSource;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.thread.ManagedPools;
import lombok.extern.slf4j.Slf4j;

/**
 * 团队消息的「唤醒承接器」：框架 {@code TeamsMiddleware} 把 mailbox 消息落进目标会话收件箱后，
 * 经 {@code MessageBus.enqueueWakeup} 回调到这里，由问渠起一轮把收件箱读出来处理。
 *
 * <p>这是宿主在框架里的角色（框架网关在别的部署里干这件事），不是重写唤醒语义：准入规则
 * 「已有活轮就只入队、不重复起轮」在这里收口——活轮的下一次模型步会由框架 InboxMiddleware
 * 自己 drain 收件箱。
 *
 * @author yuanke
 */
@Component
@Slf4j
public class TeamWakeService {
    private final SessionService sessionService;
    private final ChatRunRuntime runtime;
    /** 成员轮直播台：唤醒起的这一轮在无请求线程上跑，帧经它抄送给成员会话页里的观众。 */
    private final TeamMemberLiveFeed liveFeed;
    private final AgentTeamService teamService;
    private final UserIdentityService userIdentityService;
    private final TeamWakeDeferrer wakeDeferrer;
    private final TeamLeadResolver leadResolver;
    private volatile BiConsumer<ChatCommand, org.springframework.web.servlet.mvc.method.annotation.SseEmitter> runner;

    /**
     * 成员轮专用有界池（核心 4、峰值 16、队列 256）。
     * <p>原先挂在 {@code ForkJoinPool.commonPool()} 上：成员轮是长阻塞（在等人的审批卡上一挂就是几分钟），
     * 公共池被拖住会连带压垮同一个 JVM 里所有走公共池的杂活。队列满时<b>直接丢弃并记 warn</b>：
     * 消息已经在框架收件箱里，下一轮或用户手动发一句都能捞回来——比无声阻塞强。
     */
    private final java.util.concurrent.ThreadPoolExecutor executor;
    /** 同时在跑的唤醒数量上限：与池的峰值一致，超出的直接放弃（同上：消息不丢，只少一次自动唤醒）。 */
    private final Semaphore inFlight = new Semaphore(16);
    /** 已受理、尚未跑完的会话（占坑防并发重复起轮：运行时 turnId 登记前有窗口）。 */
    private final Set<String> waking = ConcurrentHashMap.newKeySet();
    public TeamWakeService(SessionService sessionService, ChatRunRuntime runtime, TeamMemberLiveFeed liveFeed,
                           AgentTeamService teamService, UserIdentityService userIdentityService,
                           TeamWakeDeferrer wakeDeferrer, TeamLeadResolver leadResolver) {
        this.sessionService = sessionService;
        this.runtime = runtime;
        this.liveFeed = liveFeed;
        this.teamService = teamService;
        this.userIdentityService = userIdentityService;
        this.wakeDeferrer = wakeDeferrer;
        this.leadResolver = leadResolver;
        java.util.concurrent.atomic.AtomicInteger n = new java.util.concurrent.atomic.AtomicInteger();
        this.executor = ManagedPools.register("team-wake",
                new java.util.concurrent.ThreadPoolExecutor(4, 16, 60L, TimeUnit.SECONDS,
                new java.util.concurrent.LinkedBlockingQueue<>(256),
                r -> {
                    Thread t = new Thread(r, "team-wake-" + n.incrementAndGet());
                    t.setDaemon(true);
                    return t;
                },
                (r, pool) -> log.warn("[TEAM] 唤醒队列已满，放弃一次自动唤醒（消息仍在收件箱，下一轮或手动发消息可捞回）")));
    }

    /** 由问答侧绑定「起一轮」入口（chatService::chat），避免 TeamWakeService ↔ ChatService 构造环。 */
    public void bindRunner(
            BiConsumer<ChatCommand, org.springframework.web.servlet.mvc.method.annotation.SseEmitter> runner) {
        this.runner = runner;
    }

    /**
     * 起一轮并把它跑完；无论正常/异常都收台。
     * <p>为什么用 {@code awaitDone} 而不是等回调：收集型通道没有完成回调，{@code awaitDone} 是它
     * 唯一能「等到 done/error 帧」的口径（也正因为如此，这里必须给它一个上限，不能在无观众时无限等）。
     */
    private void runWake(BiConsumer<ChatCommand, org.springframework.web.servlet.mvc.method.annotation.SseEmitter> r,
                         ChatCommand cmd, String sessionId) {
        if (!inFlight.tryAcquire()) {
            waking.remove(sessionId);
            log.warn("[TEAM] 同时唤醒的成员已达上限，放弃一次自动唤醒（消息仍在收件箱）session={}", sessionId);
            return;
        }
        // 开台与起跑必须在同一个任务里、并且紧挨着：在提交线程上开台的话，
        // 排队期间进页面的观众会拿到一份空快照然后干等；在这里开，快照里至少已经有这一轮的开头帧。
        String cmdUid = cmd.getUserId();
        Session memberRow = lookupSession(cmdUid, sessionId);
        boolean member = memberRow != null && SessionService.KIND_TEAM.equals(memberRow.getKind());
        String ownerUid = cmdUid != null && !cmdUid.isBlank() ? cmdUid
                : (memberRow != null && memberRow.getUserId() != null ? memberRow.getUserId() : "");
        liveFeed.open(sessionId);
        if (member) { markMemberRunning(ownerUid, sessionId); }
        CollectingSseEmitter sink = new CollectingSseEmitter();
        String ending = "这一轮已结束";
        String turnId = null;
        boolean started = false;
        try {
            r.accept(cmd, sink);
            started = true;
            if (!member) {
                // 根会话唤醒轮：先发轮次开始，前端长期订阅据此立即 /chat/resume 接流（不靠定时探测）
                turnId = runtime.turnIdOf(sessionId);
                liveFeed.publishRootTurn(sessionId, "turn_started", turnId);
            }
            // 上限取整轮预算的同量级：成员轮最长就跑这么久，超过就是异常残留，如实收台而不是挂着
            sink.awaitDone(60L * 60_000L);
        } catch (Exception e) {
            ending = "这一轮没跑成：" + e.getClass().getSimpleName();
            log.warn("[TEAM] 唤醒失败 session={}: {}", sessionId, e.toString());
        } finally {
            if (!member && started) {
                if (turnId == null){ turnId = runtime.turnIdOf(sessionId); }
                liveFeed.publishRootTurn(sessionId, "turn_finished", turnId);
            }
            inFlight.release();
            waking.remove(sessionId);
            liveFeed.finish(sessionId, ending);
            if (member) { finishMemberTurn(ownerUid, sessionId); }
        }
    }

    /** 后台线程取会话行：按 command 的 uid 重放身份/租户，避免非 default 租户下查不到行。 */
    private Session lookupSession(String uid, String sessionId) {
        try {
            if (uid != null && !uid.isBlank()) {
                return userIdentityService.asUser(uid, () -> sessionService.sessionById(sessionId));
            }
            return sessionService.sessionById(sessionId);
        } catch (Exception e) {
            log.warn("[TEAM] 读取成员会话失败 session={}: {}", sessionId, e.toString());
            return null;
        }
    }

    /** 唤醒起轮时标 RUNNING（成员状态与团队面板同步）；身份/租户在后台线程上重放。 */
    private void markMemberRunning(String uid, String sessionId) {
        try {
            if (uid != null && !uid.isBlank()) {
                userIdentityService.asUser(uid, () -> teamService.markRunning(sessionId));
            } else {
                teamService.markRunning(sessionId);
            }
        } catch (Exception e) {
            log.warn("[TEAM] 成员 RUNNING 状态写入失败 session={}: {}", sessionId, e.toString());
        }
    }

    /** 一轮结束回到 IDLE；但用户叫停（STOPPED）或开关挂起（SUSPENDED）时保留显式状态。 */
    private void finishMemberTurn(String uid, String sessionId) {
        Runnable body = () -> {
            Session cur = sessionService.sessionById(sessionId);
            if (cur != null && !"RUNNING".equals(cur.getMemberState())) { return; }
            teamService.markIdle(sessionId);
        };
        try {
            if (uid != null && !uid.isBlank()) {
                userIdentityService.asUser(uid, body);
            } else {
                body.run();
            }
        } catch (Exception e) {
            log.warn("[TEAM] 成员 IDLE 状态写入失败 session={}: {}", sessionId, e.toString());
        }
    }

    /** 唤醒一名成员：已有活轮则跳过（收件箱由活轮的 InboxMiddleware 读）。 */
    public void wake(String uid, String sessionId, String agentIdHint) {
        wake(uid, sessionId, agentIdHint, null);
    }

    /**
     * 唤醒一名成员并把「这一句」作为本轮问题带进去（null=用默认的“处理收件箱”文案）。
     * <p>为什么要显式带内容：框架 {@code TeamWakeups} 依赖已实例化的 TeamsMiddleware 才会
     * 把消息 push 进 inbox；刚 spawn、还没跑过的成员拿不到那个 hook，收件箱可能是空的。
     * 由宿主直接把消息正文作为本轮问题，保证成员一定看得到要它做什么。
     */
    public void wake(String uid, String sessionId, String agentIdHint, String question) {
        if (sessionId == null || sessionId.isBlank()){ return; }
        BiConsumer<ChatCommand, org.springframework.web.servlet.mvc.method.annotation.SseEmitter> r = runner;
        if (r == null){ return; }
        Session s = sessionService.sessionById(sessionId);
        if (s == null){ return; }
        // 框架总线回调里 userId 可能为空（尤其是 lead 根会话）：从会话行回填，否则唤醒轮会以无身份执行，
        // 挂不到用户自己的 MCP/知识库，还会落一条「没有登记任何 MCP 服务」的假降级。
        String effectiveUid = (uid == null || uid.isBlank()) && s.getUserId() != null ? s.getUserId() : uid;
        boolean member = SessionService.KIND_TEAM.equals(s.getKind());
        // 成员轮唤醒成员；lead 会话唤醒根（成员完成任务后要能让 lead 接着汇总）。
        if (!member && !sessionService.isTeamEnabled(sessionId)){ return; }
        if (runtime.turnIdOf(sessionId) != null) {
            // 已经有活轮在跑：消息已入收件箱，活轮下一步会读到，不另起一轮；
            // 但若消息是在活轮最后一步之后才到的，活轮会直接收尾、来不及再读——记下来等收尾后补唤醒。
            wakeDeferrer.defer(effectiveUid, sessionId, agentIdHint, question,
                    (u, sid, aid, q) -> wake(u, sid, aid, q));
            return;
        }
        if (!waking.add(sessionId)) {
            // 坑位已被占：同一会话的唤醒在排队/刚起跑（turnId 还没登记），这次消息留在收件箱即可
            return;
        }
        ChatCommand cmd = buildTeamCommand(effectiveUid, sessionId, agentIdHint, question, s);
        // 直播：先开台再起跑。前端成员会话页订阅 /team/member/{sid}/live，拿到的就是这一轮
        // 逐字长出来的正文与逐步追加的工具卡——与主问答同一套事件契约，只换了出口。
        dispatchWake(r, cmd, sessionId);
    }

    private ChatCommand buildTeamCommand(String uid, String sessionId, String agentIdHint,
                                         String question, Session s) {
        boolean member = SessionService.KIND_TEAM.equals(s.getKind());
        String agent = member ? s.getAgentId() : leadResolver.resolve(uid, sessionId);
        if (agent == null || agent.isBlank()){ agent = s.getAgentId(); }
        if (agent == null || agent.isBlank()){ agent = agentIdHint; }
        String root = member ? s.getRootSessionId() : sessionId;
        String q = (question != null && !question.isBlank()) ? question
                : (member
                    ? "你收到了团队消息，请先处理收件箱里的内容（如需执行任务按任务板执行），处理完简要回报。"
                    : "团队成员有新的进展或任务结果，请查看任务板与收件箱，必要时继续推进，并把结论汇总给用户。");
        return ChatCommand.builder()
                .sessionId(sessionId)
                .question(q)
                .userId(uid)
                .userImages(List.of())
                .attachments(List.of())
                .skills(List.of())
                .agentId(agent)
                .teamMode(true)
                .memberSessionId(member ? sessionId : null)
                .memberName(member ? s.getMemberName() : null)
                .teamRootSessionId(root)
                // 审批卡与放行按「根会话」归集；成员轮本身仍是顶层轮（parentSessionId 为空），
                // 通知/看门狗不该因为审批归集而被当成子轮静音。
                .rootSessionId(root)
                .source(TurnSource.TEAM)
                .build();
    }

    private void dispatchWake(
            BiConsumer<ChatCommand, org.springframework.web.servlet.mvc.method.annotation.SseEmitter> r,
            ChatCommand cmd, String sessionId) {
        try {
            executor.execute(() -> runWake(r, cmd, sessionId));
        } catch (java.util.concurrent.RejectedExecutionException rejected) {
            // 池已关（进程收尾）或队列已满：这一轮没起跑，也就不开台——成员页照旧读历史
            waking.remove(sessionId);
            log.warn("[TEAM] 唤醒被拒绝 session={}: {}", sessionId, rejected.toString());
        }
    }
}
