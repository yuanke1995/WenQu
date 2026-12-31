package com.wenqu.ai.agentx;

import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.hitl.HitlCardStore;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.sandbox.SandboxService;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.session.AgentSession;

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
public class FrameworkSessions extends FrameworkSessionsApiB {

    /**
     * 常驻实例。
     *
     * @param bindingKey 建实例时用到的智能体配置指纹（见 {@code AgentscopeChatEngine#bindingOf}）。
     *                   人设、工具挂载、技能范围都是 <b>build 期</b>定死的，换了智能体或改了它的配置
     *                   而只比 {@code modelRef} 的话，旧实例会继续用上一个人的提示词与工具表作答。
     */
    record Held(HarnessAgent agent, AgentSession session, String modelRef, String bindingKey) {
    }

    /**
     * 进程重启后的续跑入口（由引擎在装配期登记）。唤醒句柄在 {@code AgentSession} 上，进程一重启就没了；
     * 若只回一句「已批准」，用户看到的是一次成功的操作加上一件什么都没发生的事——框架的会话状态本就
     * 持久化在 {@code stateStore} 里，完全可以从表里取回归属、把这条待办重新接上跑完并落库。
     */
    /** 待办裁决接续请求包：会话归属 + 裁决内容（askUser 回答 / 工具审批）。 */
    public record ResumeReq(String sessionId, String userId, String turnId, String requestId,
                            String kind, boolean approved, String reason, String answer,
                            String agentOverride) {
    }

    public interface ResumeHandler {
        AgentSession.Task resume(ResumeReq req);

        void follow(String sessionId, String userId, String turnId, boolean recover, String guestUid);

        /** 答复入口已占用会话轮锁时的补跟：收尾时由延续方归还锁。 */
        void followAfterAnswer(String sessionId, String userId, String turnId);
    }

    /**
     * 框架待办出现时登记归属并落库。toolName：确认类填真实工具名；提问卡填 {@code askUser}；
     * 计划卡填 {@code planApproval}（与手写侧同词，恢复端点就是按这两个名字分流的）。
     */
    /** 挂起待办登记请求包：归属轮次 + 工具名与题面（reason 为「为什么问」，审批卡用）。 */
    public record PendingReq(ChatCommand cmd, String sessionKey, String turnId, String requestId,
                             String toolName, String requestArgs, String reason) {
    }

    /** 构建会话协作者所需的全部依赖。 */
    private record CollaboratorDeps(HitlCardStore cards, SandboxService sandboxService,
                                    SessionLogArchive archive, AgentxCluster cluster,
                                    ConfigService configService, TransientSessionState transientState,
                                    SessionToolGrants sessionToolGrants) {
    }

    public FrameworkSessions(
            HitlCardStore cards,
            SandboxService sandboxService,
            SessionLogArchive archive,
            AgentxCluster cluster,
            ConfigService configService,
            TransientSessionState transientState,
            SessionToolGrants sessionToolGrants) {
        super(buildCollaborators(new CollaboratorDeps(cards, sandboxService, archive, cluster,
                configService, transientState, sessionToolGrants)));
    }

    private static FrameworkSessionCollaborators buildCollaborators(CollaboratorDeps deps) {
        HitlCardStore cards = deps.cards();
        SandboxService sandboxService = deps.sandboxService();
        SessionLogArchive archive = deps.archive();
        AgentxCluster cluster = deps.cluster();
        ConfigService configService = deps.configService();
        TransientSessionState transientState = deps.transientState();
        SessionToolGrants sessionToolGrants = deps.sessionToolGrants();
        FrameworkSessionStore store = new FrameworkSessionStore();
        FrameworkSessionLookup lookup = new FrameworkSessionLookup(store);
        FrameworkSessionFeatures features = new FrameworkSessionFeatures(store, transientState);
        FrameworkSessionLifecycle lifecycle = new FrameworkSessionLifecycle(store, cluster, transientState);
        FrameworkPendingService pending = new FrameworkPendingService(store, cards, cluster);
        FrameworkAnswerService answer = new FrameworkAnswerService(store, cards, cluster, sessionToolGrants,
                pending, features);
        FrameworkSessionContextBuilder contextBuilder = new FrameworkSessionContextBuilder(
                configService, sandboxService, archive, store);
        FrameworkSessionOpener opener = new FrameworkSessionOpener(store, transientState, cluster,
                lifecycle, contextBuilder);
        return new FrameworkSessionCollaborators(store, lookup, features, lifecycle, pending, answer, opener);
    }

    /** 持有者侧执行方：答复在别的副本点下来时，由<b>持有实例的这个进程</b>照本地路径跑一遍 */
    @PostConstruct
    void bindClusterAnswers() {
        answer.bindClusterAnswers();
    }

}
