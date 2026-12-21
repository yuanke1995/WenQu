package com.wenqu.ai.agent.subagent;

import com.wenqu.ai.agent.team.AgentTeamService;
import com.wenqu.ai.agentx.team.TeamMemberLiveFeed;
import com.wenqu.ai.agentx.team.WenquTeamGateway;
import com.wenqu.ai.service.chat.CollectingSseEmitter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.function.Function;

/**
 * 子智能体分支的直播台与团队名册桥接：团队会话的运行/空闲状态、成员登记、正文直播抄送。
 *
 * <p>从 {@link SubAgentBranchRuntime} 拆出；直播台与团队服务仍按原方式延迟/可选注入以避环。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SubAgentBranchLiveBridge {

    /** 后台轮直播台（可选）：挂上之后分支的正文 token 与思考也能被父轮接走。 */
    private volatile TeamMemberLiveFeed liveFeed;

    /** 延迟取团队服务（ObjectProvider 延迟解析，避免构造环：团队服务由问答侧装配）。 */
    private final ObjectProvider<AgentTeamService> teamService;

    /** 框架团队门面（可能不存在）：团队成员创建后补一条名册（任务板/邮箱由框架 TeamClient 承担）。 */
    private final ObjectProvider<WenquTeamGateway> teamGateway;

    /** 装配期绑定直播台（启动期一次；不绑也能跑，只是子轮正文不上翻）。 */
    public void bindLiveFeed(TeamMemberLiveFeed feed) {
        this.liveFeed = feed;
    }

    /** 分支开跑时登记团队成员状态与名册。 */
    void initTeam(BranchRequest req, String childSession) {
        if (req.teamMode()) {
            AgentTeamService svc = teamService.getIfAvailable();
            if (svc != null) {
                svc.markRunning(childSession);
            }
            WenquTeamGateway gateway = teamGateway.getIfAvailable();
            if (gateway != null) {
                String rootId = req.teamRootSessionId() == null ? req.parentSessionId() : req.teamRootSessionId();
                String rosterName = (req.memberName() == null || req.memberName().isBlank())
                        ? req.childAgentName() : req.memberName();
                gateway.addMember(rootId, rosterName, req.childAgentId(), childSession);
            }
        }
    }

    /** 团队成员会话持久：不删，只回到 IDLE，等待下一次 team_send 唤醒。 */
    void finishTeam(BranchRequest req, String childSession) {
        if (req.teamMode()) {
            AgentTeamService svc = teamService.getIfAvailable();
            if (svc != null){ svc.markIdle(childSession); }
        }
    }

    /**
     * 开启子轮正文直播并返回收台动作（取消订阅 + 通知观众终帧）；未绑定直播台返回 null。
     */
    Runnable startLive(String childSession, CollectingSseEmitter sink, Function<String, Runnable> intoText) {
        TeamMemberLiveFeed live = liveFeed;
        if (live == null) {
            return null;
        }
        // lambda 只能捕获 effectively final：childSession 在上面被赋值过，这里取一份 final 别名
        final String liveSession = childSession;
        live.open(liveSession);
        // 把这个出口的每一帧都抄给直播台：TurnRunner 的契约钉死 SseEmitter（换通道类型要改接口），
        // 而 CollectingSseEmitter 本来就有「全帧转发口」——复用它，不新增子类也不替换 sink。
        // 抄送目标是 childSession，所以只能在这里装（上面才刚算出来）。
        sink.forwardAllFrames((type, raw) -> {
            try {
                var kind = com.wenqu.ai.engine.RunEventType.bySseName(type);
                if (kind == null){ return; }
                int at = raw == null ? -1 : raw.indexOf("data:");
                if (at < 0){ return; }
                var o = com.alibaba.fastjson2.JSON.parseObject(raw.substring(at + 5).trim());
                if (o == null){ return; }
                live.relay(liveSession,
                        com.wenqu.ai.engine.RunEvent.of(kind, o.getString("content"), false));
            } catch (RuntimeException ignored) {
                // 单帧抄送失败不影响这一轮：观众少一帧，落库与收尾一切照旧
            }
        });
        // 父轮卡片订阅这一支的正文：开台必须在订阅之前（订阅时先回 snapshot，
        // 否则开头那几帧会落在订阅之前，卡片上看到的是半截话）
        Runnable untap = null;
        if (intoText != null) {
            try {
                untap = intoText.apply(liveSession);
            } catch (RuntimeException e) {
                log.warn("[SUBAGENT] 子轮正文订阅失败（退化为只有步骤上翻）session={}: {}",
                        childSession, e.toString());
            }
        }
        final Runnable finalUntap = untap;
        return () -> {
            if (finalUntap != null) {
                try { finalUntap.run(); } catch (RuntimeException ignored) { /* 订阅已摘 */ }
            }
            // 直播收台：无论成功/失败/超时/异常，观众都要收到终帧，否则父轮卡片会一直转圈
            live.finish(liveSession, "子助手这一支已结束");
        };
    }
}
