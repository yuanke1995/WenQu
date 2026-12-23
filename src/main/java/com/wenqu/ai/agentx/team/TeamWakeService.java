package com.wenqu.ai.agentx.team;

import org.springframework.stereotype.Component;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.chat.ChatRunRuntime;
import com.wenqu.ai.agent.team.AgentTeamService;
import com.wenqu.ai.model.Session;
import com.wenqu.ai.service.chat.CollectingSseEmitter;
import com.wenqu.ai.service.chat.TurnSource;
import com.wenqu.ai.service.session.SessionService;
import com.wenqu.ai.service.user.UserIdentityService;
import lombok.extern.slf4j.Slf4j;

/**
 * 团队成员/根会话唤醒轮的「执行器」：只负责把一轮团队唤醒轮真正跑完并同步收台。
 *
 * <p>是否该起轮、何时补偿起轮、重复项如何去重，全部归 {@link TeamWakeCoordinator}；本类不再持有
 * 挂账队列，也不再把唤醒正文当新一轮 user 问题——正文只通过框架 inbox hint 在模型步前注入。
 *
 * @author yuanke
 */
@Component
@Slf4j
public class TeamWakeService {

    /** 唤醒轮起轮入口（由问答侧绑定 chatService::tryTeamWake）：返回是否受理（抢不到轮锁=false）。 */
    @FunctionalInterface
    public interface TurnStarter {
        boolean start(ChatCommand cmd, org.springframework.web.servlet.mvc.method.annotation.SseEmitter emitter);
    }

    private final SessionService sessionService;
    private final ChatRunRuntime runtime;
    /** 成员轮直播台：唤醒起的这一轮在无请求线程上跑，帧经它抄送给成员会话页里的观众。 */
    private final TeamMemberLiveFeed liveFeed;
    private final AgentTeamService teamService;
    private final UserIdentityService userIdentityService;
    private final TeamLeadResolver leadResolver;
    private volatile TurnStarter runner;

    public TeamWakeService(SessionService sessionService, ChatRunRuntime runtime, TeamMemberLiveFeed liveFeed,
                           AgentTeamService teamService, UserIdentityService userIdentityService,
                           TeamLeadResolver leadResolver) {
        this.sessionService = sessionService;
        this.runtime = runtime;
        this.liveFeed = liveFeed;
        this.teamService = teamService;
        this.userIdentityService = userIdentityService;
        this.leadResolver = leadResolver;
    }

    /** 由问答侧绑定「起一轮」入口（chatService::tryTeamWake），避免构造环。 */
    public void bindRunner(TurnStarter runner) {
        this.runner = runner;
    }

    /**
     * 同步执行一轮唤醒轮（阻塞到该轮结束）。
     *
     * @return true=轮锁已占到并跑完（无论模型是否报错）；false=未受理（轮锁被占/运行器未绑定/会话不存在）
     */
    public boolean execute(String uid, String sessionId) {
        if (sessionId == null || sessionId.isBlank()){ return false; }
        TurnStarter r = runner;
        if (r == null){ return false; }
        Session row = lookupSession(uid, sessionId);
        if (row == null){ return false; }
        WakeRun run = prepare(uid, sessionId, row);
        return runAndSettle(r, run);
    }

    private record WakeRun(String sessionId, boolean member, String ownerUid,
                           ChatCommand cmd, CollectingSseEmitter sink) {
    }

    private WakeRun prepare(String uid, String sessionId, Session row) {
        boolean member = SessionService.KIND_TEAM.equals(row.getKind());
        String ownerUid = uid != null && !uid.isBlank() ? uid
                : (row.getUserId() != null ? row.getUserId() : "");
        ChatCommand cmd = buildTeamCommand(ownerUid, sessionId, row);
        liveFeed.open(sessionId);
        if (member) { markMemberRunning(ownerUid, sessionId); }
        return new WakeRun(sessionId, member, ownerUid, cmd, new CollectingSseEmitter());
    }

    private boolean runAndSettle(TurnStarter r, WakeRun run) {
        boolean accepted = false;
        String ending = "这一轮已结束";
        String rootTurnId = null;
        try {
            accepted = r.start(run.cmd(), run.sink());
            if (!accepted) {
                ending = "轮锁被占用，未起轮";
                return false;
            }
            rootTurnId = onAccepted(run);
            // 上限取整轮预算的同量级：成员轮最长就跑这么久，超过就是异常残留，如实收台而不是挂着
            run.sink().awaitDone(60L * 60_000L);
            return true;
        } catch (Exception e) {
            ending = "这一轮没跑成：" + e.getClass().getSimpleName();
            log.warn("[TEAM] 唤醒失败 session={}: {}", run.sessionId(), e.toString());
            return accepted;
        } finally {
            settleRun(run, accepted, rootTurnId, ending);
        }
    }

    private String onAccepted(WakeRun run) {
        if (run.member()){ return null; }
        // 根会话唤醒轮：先发轮次开始，前端长期订阅据此立即 /chat/resume 接流（不靠定时探测）
        String turnId = runtime.turnIdOf(run.sessionId());
        liveFeed.publishRootTurn(run.sessionId(), "turn_started", turnId);
        return turnId;
    }

    private void settleRun(WakeRun run, boolean accepted, String rootTurnId, String ending) {
        if (!run.member() && accepted) {
            String tid = rootTurnId != null ? rootTurnId : runtime.turnIdOf(run.sessionId());
            liveFeed.publishRootTurn(run.sessionId(), "turn_finished", tid);
        }
        liveFeed.finish(run.sessionId(), ending);
        if (run.member()) { finishMemberTurn(run.ownerUid(), run.sessionId()); }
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

    /** 唤醒轮的命令：固定提示，不携带消息正文（正文由收件箱 hint 在模型步前注入）。 */
    private ChatCommand buildTeamCommand(String uid, String sessionId, Session s) {
        boolean member = SessionService.KIND_TEAM.equals(s.getKind());
        String agent = member ? s.getAgentId() : leadResolver.resolve(uid, sessionId);
        if (agent == null || agent.isBlank()) { agent = s.getAgentId(); }
        String root = member ? s.getRootSessionId() : sessionId;
        String q = member
                ? "你收到了团队消息，请先处理收件箱里的内容（如需执行任务按任务板执行），处理完简要回报。"
                : "团队成员有新的进展或任务结果，请查看任务板与收件箱，必要时继续推进，并把结论汇总给用户。";
        return ChatCommand.builder()
                .sessionId(sessionId)
                .question(q)
                .userId(uid)
                .userImages(java.util.List.of())
                .attachments(java.util.List.of())
                .skills(java.util.List.of())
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
}
