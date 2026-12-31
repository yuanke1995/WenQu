package com.wenqu.ai.agentx;

import java.util.concurrent.ConcurrentLinkedQueue;
import io.agentscope.harness.agent.session.AgentSession;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 为一轮续跑装配上下文（从 AgentscopeChatEngine 抽出）：按归属重建或复用常驻会话实例、
 * 建引用池与本轮身份。通道挂在收集型 emitter 上——这一跑未必有真实观众，但事件仍走同一条
 * sendSseEvent（账本、运行总线、落库都不变），断线重连那一份 HTTP 响应才是观众。
 *
 * <p>本类只做编排：「开跑前的前提」归 {@link AgentxContinuationPrep}，
 * 「实例与会话状态」归 {@link AgentxContinuationSession}，
 * 「录制器与游标」归 {@link AgentxTurnRecordingFactory}。
 *
 * @author yuanke
 */
@Slf4j
@RequiredArgsConstructor
public class AgentxContinuationOpener {

    private final AgentxContinuationPrep prep;
    private final AgentxContinuationSession continuationSession;
    private final AgentxTurnRecordingFactory recordingFactory;
    private final WenquAgentxTools tools;
    private final AgentxContinuationSession.BuildFn buildAgent;
    private final AgentxPermissionContextSync permissionContextSync;

    /** 父轮/子轮挂起后会话实例仍活着时直接挂回同一实例继续跟随，不重建、不重置轮状态。 */
    public AgentxFollowing attachHeld(AgentxContinuationPrep.Request req) {
        AgentxContinuationPrep.Prepared p = prep.prepare(req);
        if (p == null){ return null; }
        AgentSession session = continuationSession.peekHeld(req.userId(), req.sessionId());
        if (session == null){ return null; }
        AgentxTurnRecordingFactory.Created created = recordingFactory.create(p.cmd(), session, p.hooks(),
                new ConcurrentLinkedQueue<>());
        return new AgentxFollowing(p.cmd(), p.channel(), p.pool(), p.route(), p.hooks(), p.policy(), session,
                created.historyBefore(), created.startCursor(), created.recording(),
                p.binding().contextWindow(), false);
    }

    public AgentxFollowing open(AgentxContinuationPrep.Request req) {
        boolean recover = req.recover();
        AgentxContinuationPrep.Prepared p = prep.prepare(req);
        if (p == null){ return null; }
        AgentSession session = continuationSession.open(new AgentxContinuationSession.OpenSpec(
                p.cmd(), p.ref(), p.route(), p.policy(), p.hooks(), p.binding(), p.slot(),
                p.sandboxWanted(), p.ew(), buildAgent));
        if (session == null){ return null; }
        permissionContextSync.sync(p.cmd(), p.policy());
        continuationSession.warnSurface(p.cmd(), p.policy(), p.channel());
        // 先归档上一轮遗留（让框架 turn 记成 ended），再 reconcile 计划位：两步都是会话状态写，
        // 必须在 submit 之前、没有活写者的窗口里按顺序完成。
        continuationSession.warm(p.cmd(), session, req.turnId(), recover, tools);
        continuationSession.engagePlan(p.cmd(), req.planFirst(), p.channel());
        AgentxTurnRecordingFactory.Created created = recordingFactory.create(p.cmd(), session, p.hooks(),
                new ConcurrentLinkedQueue<>());
        return new AgentxFollowing(p.cmd(), p.channel(), p.pool(), p.route(), p.hooks(), p.policy(), session,
                created.historyBefore(), created.startCursor(), created.recording(),
                p.binding().contextWindow(), recover);
    }
}
