package com.wenqu.ai.agentx;

import org.springframework.stereotype.Component;
import com.wenqu.ai.model.Goal;
import io.agentscope.harness.agent.session.AgentSession;

/**
 * 框架引擎续跑/目标门面：重启后接续、补跟入口与目标续跑发起。
 * <p>从 {@code AgentscopeChatEngine} 拆出，收敛单类耦合。
 */
@Component
public class AgentxFollowService {

    private final AgentxFollowCore core;

    public AgentxFollowService(AgentxFollowCore core) {
        this.core = core;
    }

    /**
     * 进程重启后接回一条待办并把它跑完（{@link FrameworkSessions.ResumeHandler} 的实现）。
     */
    public AgentSession.Task resume(FrameworkSessions.ResumeReq req) {
        return core.resumeHandler().resume(req);
    }

    /** RunWorker 同步续跑（无异步池、不注册挂起表）。 */
    public AgentxFollowRunner.FollowResult resumeSync(FrameworkSessions.ResumeReq req) {
        return core.resumeHandler().resumeSync(req);
    }

    /** 子 Run 收尾后同步续跑父轮（无待办卡可答复，只重建并继续跟随）。 */
    public AgentxFollowRunner.FollowResult followSync(String sessionId, String userId, String turnId,
                                                      String agentOverride, String childReport) {
        return core.resumeHandler().followSync(sessionId, userId, turnId, agentOverride, childReport);
    }

    public void follow(String sessionId, String userId, String turnId, boolean recover, String guestUid) {
        core.resumeHandler().follow(sessionId, userId, turnId, recover, guestUid);
    }

    public void followAfterAnswer(String sessionId, String userId, String turnId) {
        core.resumeHandler().followAfterAnswer(sessionId, userId, turnId);
    }

    public void continueGoalTurn(Goal goal, String input, int n) {
        core.goalRunner().continueTurn(goal, input, n, 0);
    }

    public void submitGoalTurn(Goal goal, String input, int n) {
        core.goalRunner().submit(goal, input, n);
    }
}
