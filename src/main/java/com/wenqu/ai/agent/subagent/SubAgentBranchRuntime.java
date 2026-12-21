package com.wenqu.ai.agent.subagent;

import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.service.ConfigService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.function.Function;

/**
 * 子智能体分支的簿记：派一支、收一支的回报、
 * 把子轮用过的引用与图片回填进父轮编号表、给下一层准备继承用的父轮上下文。
 * <p><b>「跑一整轮」仍然是交进来的函数</b>（{@link TurnRunner}）。分支是一条完整的问答轮，
 * 而流水线还在问答服务里——注入进来就是运行时候选之间的一根环。
 * 一族能不能做成 bean，看它要不要回头调用问答入口；子调用通道不需要，所以它是 bean；
 * 这一族需要，所以只有簿记搬得动。
 * <p>回填为什么要在这里做而不能在编排处做：编排那一刻父轮的编号还没定稿，先编必撞号。
 * 范围外的那几块只摘编号不注册——库范围是能力边界，不能因为「分支跑在另一个会话里」绕过去。
 *
 * @author yuanke
 */
@Service
@RequiredArgsConstructor
public class SubAgentBranchRuntime {

    /** 跑一整轮的口子：由问答侧按轮传入（通常是 {@code ChatService::chat}） */
    public interface TurnRunner {
        void run(ChatCommand cmd, SseEmitter sink);
    }

    private final SubAgentBranchExecutor executor;
    private final SubAgentBranchRegistry registry;
    private final SubAgentBranchLiveBridge liveBridge;

    /** 装配期绑定直播台（启动期一次；不绑也能跑，只是子轮正文不上翻）。 */
    public void bindLiveFeed(com.wenqu.ai.agentx.team.TeamMemberLiveFeed feed) {
        liveBridge.bindLiveFeed(feed);
    }

    /**
     * 子助手强制同步等待秒数：框架 ctx（{@code FrameworkSessions}）与分支自身收口共用这一份。
     * <p>同步等待上限为平台常量（{@code ConfigDefaults.AGENT_SPAWN_SYNC_TIMEOUT_SECONDS}，
     * 0=自动：取 max(咨询预算, 审批预算) + 60s，夹在 [60, 600]（框架上限）。
     */
    public static int spawnSyncTimeoutSeconds(ConfigService configService) {
        int configured = ConfigDefaults.AGENT_SPAWN_SYNC_TIMEOUT_SECONDS;
        if (configured > 0){ return Math.min(600, Math.max(30, configured)); }
        long budget = Math.max((long) ConfigDefaults.AGENT_CONSULT_TIMEOUT_MS,
                configService.getLong("chat.approvalTimeoutMs", 600_000L));
        return (int) Math.min(600L, Math.max(60L, budget / 1000L + 60L));
    }

    public BranchRunner branchRunner(TurnRunner turn, String parentSessionId, String parentTurnId, String userId,
                                     boolean guestMode, boolean apiKey, SseEmitter parentEmitter) {
        return branchRunner(turn, parentSessionId, parentTurnId, userId, guestMode, apiKey, parentEmitter, null, null);
    }

    /**
     * 带父轮审批档位与来源的版本：{@code inheritedApprovalMode} 供子轮「未显式设置才继承」，
     * {@code source} 让子轮沿用父轮发起方身份（无观众链路 fail-closed 的判据）。
     */
    public BranchRunner branchRunner(TurnRunner turn, String parentSessionId, String parentTurnId, String userId,
                                     boolean guestMode, boolean apiKey, SseEmitter parentEmitter,
                                     String inheritedApprovalMode, String source) {
        return branchRunner(turn, parentSessionId, parentTurnId, userId, guestMode, apiKey, parentEmitter,
                inheritedApprovalMode, source, null);
    }

    /**
     * 带「子轮正文上翻」入口的版本。
     *
     * @param intoText 子会话 id → 订阅其直播帧（父轮卡片据此刻画出这一支正在写的正文）。
     *                 返回的是取消订阅句柄；null=不订阅（本轮不需要正文直播）
     */
    public BranchRunner branchRunner(TurnRunner turn, String parentSessionId, String parentTurnId, String userId,
                                     boolean guestMode, boolean apiKey, SseEmitter parentEmitter,
                                     String inheritedApprovalMode, String source,
                                     Function<String, Runnable> intoText) {
        return executor.create(turn, parentSessionId, parentTurnId, userId, guestMode, apiKey, parentEmitter,
                inheritedApprovalMode, source, intoText);
    }

    /** 父轮结束（正常/停止/异常）：这一轮派出去、还在跑的分支全部收口。 */
    public void cancelAll(String parentSessionId) {
        registry.cancelAll(parentSessionId);
    }

    /**
     * 父轮收尾：回收这一轮建出来的临时子会话（团队成员的持久会话只回 IDLE，不删）。
     * <p>延迟几秒再删：父轮收口时的 cancelAll 只是叫停，子轮可能还在写终态；立即删会把那一段截断。
     */
    public void cleanupChildSessions(String parentSessionId) {
        registry.cleanupChildSessions(parentSessionId);
    }
}
