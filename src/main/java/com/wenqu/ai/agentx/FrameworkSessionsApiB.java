package com.wenqu.ai.agentx;

import com.wenqu.ai.agent.chat.ChatCommand;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.session.AgentSession;

import java.util.List;
import java.util.function.Function;

/**
 * FrameworkSessions 公共 API 第二层：打开实例、待办登记与答复。
 */
public abstract class FrameworkSessionsApiB extends FrameworkSessionsApiA {

    protected final FrameworkSessionOpener opener;
    protected final FrameworkAnswerService answer;

    protected FrameworkSessionsApiB(FrameworkSessionCollaborators c) {
        super(c.store(), c.lookup(), c.features(), c.lifecycle(), c.pending());
        this.opener = c.opener();
        this.answer = c.answer();
    }

    public void bindResume(FrameworkSessions.ResumeHandler handler) {
        answer.bindResume(handler);
    }

    /**
     * 请引擎替一条没人跟的轮补上跟随者（启动/周期扫描用，见 {@code OrphanTurnRunner}）。
     * <p>该不该起、能不能起仍由引擎那侧的原子占位决定（同一条会话不许两个循环对着跟），
     * 这里只负责问一声：判据留在扫描器，占位规则留在引擎，别在两边各写一遍。
     */
    public void requestFollow(String sessionId, String userId, String turnId, boolean recover, String guestUid) {
        answer.requestFollow(sessionId, userId, turnId, recover, guestUid);
    }

    AgentSession.Task resume(String requestId, String kind, boolean approved, String reason, String answer) {
        return this.answer.resume(requestId, kind, approved, reason, answer);
    }

    /**
     * 框架待办出现时登记归属并落库。toolName：确认类填真实工具名；提问卡填 {@code askUser}；
     * 计划卡填 {@code planApproval}（与手写侧同词，恢复端点就是按这两个名字分流的）。
     */
    public boolean recordPending(ChatCommand cmd, String sessionKey, String turnId, String requestId,
                                 String toolName, String requestArgs) {
        return pending.recordPending(cmd, sessionKey, turnId, requestId, toolName, requestArgs);
    }

    /** 带「为什么问」的版本（审批卡）：reason 一并落库（空 reason 与旧口径逐字一致）。 */
    public boolean recordPending(FrameworkSessions.PendingReq req) {
        return pending.recordPending(req);
    }

    public AgentSession open(ChatCommand cmd, String modelRef, String bindingKey,
                             Function<RuntimeContext, HarnessAgent> agentFactory) {
        return opener.open(cmd, modelRef, bindingKey, agentFactory);
    }

    /**
     * @param attachSandbox false = 本轮是聊天档：不装配沙盒容器，直接建实例；
     *                      文件系统由调用方换成宿主临时目录（见 {@code SandboxService#chatScratchFilesystem}）。
     */
    public AgentSession open(ChatCommand cmd, String modelRef, String bindingKey,
                             Function<RuntimeContext, HarnessAgent> agentFactory,
                             boolean attachSandbox) {
        return opener.open(cmd, modelRef, bindingKey, agentFactory, attachSandbox);
    }

    /**
     * 答复一张确认卡：本副本持有实例就本地执行，别的副本持有就转投过去。
     *
     * @param scope {@code "session"} = 本次会话都允许（同一工具后续不再弹卡）；空/null = 只批这一步
     * @return false = 这个审批号不属于框架引擎的任何会话（交回人在回路的旧通道处理）
     */
    public boolean respond(String approvalId, boolean approved, String reason, String scope) {
        return answer.respond(approvalId, approved, reason, scope);
    }

    /**
     * 「本次会话都允许」之后，把同一根会话下同一把工具<b>已经挂着</b>的其它卡一并批准。
     *
     * @return 成功一并批准的审批号（前端据此把这些卡一起收掉）
     */
    public List<String> resolveSiblingsAfterSessionGrant(String approvalId) {
        return answer.resolveSiblingsAfterSessionGrant(approvalId);
    }

    /**
     * 答复一个提问卡（问题类待办）。与确认卡同一条通道：框架自己找回是哪一次工具调用在等人。
     *
     * @return false = 该 askId 不属于框架会话（交回人在回路的旧通道）
     */
    public boolean respondAsk(String askId, String answerText) {
        return answer.respondAsk(askId, answerText);
    }

    /** 计划卡的裁决：批准走 approve，其余按拒绝并把用户意见作为理由送回模型。 */
    public boolean respondPlanApproval(String planApprovalId, boolean approved, String reason) {
        return answer.respondPlanApproval(planApprovalId, approved, reason);
    }

    /**
     * @param outcome 界面终态：approve / revise（退回重出）/ supersede（继续对话、本版作废）/ reject（取消本轮）
     */
    public boolean respondPlanApproval(String planApprovalId, boolean approved, String reason, String outcome) {
        return answer.respondPlanApproval(planApprovalId, approved, reason, outcome);
    }

    /**
     * 按会话键直接答复一条待办——<b>不</b>走「归属查不到就重启接回」那一层。
     * <p>恢复路径自己要用这个口：那条路是先查表、重建实例、再 respond，若再走回带兜底的入口，
     * 就会自己绕回重启分支。
     */
    public AgentSession.Task respondRaw(String sessionKey, FrameworkSessions.ResumeReq req) {
        return answer.respondRaw(sessionKey, req);
    }

    /** 会话键 → 进程内实例（工具面协作者的回调落点）。 */
    FrameworkSessions.Held heldOrNull(String sessionKey) {
        return store.heldOrNull(sessionKey);
    }
}
