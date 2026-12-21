package com.wenqu.ai.agentx;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.Msg;
import io.agentscope.core.state.AgentState;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.memory.MemoryFlushManager;
import io.agentscope.harness.agent.memory.compaction.CompactionConfig;
import io.agentscope.harness.agent.memory.compaction.ConversationCompactor;
import io.agentscope.harness.agent.memory.compaction.TokenCounterUtil;
import io.agentscope.harness.agent.workspace.WorkspaceManager;
import com.wenqu.ai.util.TokenCounter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 手动 /compact 的「就地压缩」（从 {@link FrameworkSessions} 抽出的协作者）。
 *
 * <p>语义只有一套：取 state 上下文 → {@code ConversationCompactor.compactIfNeeded(forceConfig)} →
 * 写回 {@code state.contextMutable()}。两条路：
 * <ul>
 *   <li><b>进程内持有活实例</b>：当场压并写回——用户立即拿到压缩结果（摘要、腾出多少 token），
 *       不必等下一次提问开跑才生效。</li>
 *   <li><b>无活实例</b>（进程重启后 / 从未在本进程答过）：回落排到下一次建实例时压
 *       （下一轮 open 会带 triggerMessages(1) 强制压）。</li>
 * </ul>
 *
 * <p>拆出来的理由：这段是「读框架状态 → 跑压缩器 → 写回状态」的一整条事务式流程，与常驻实例的
 * 生命周期管理不是一回事；留在 FrameworkSessions 里会让那个类同时管实例池与压缩语义。
 */
@Slf4j
@RequiredArgsConstructor
class FrameworkCompaction {

    /** 排到下一次建实例时压（无活实例 / 压缩失败回落）。 */
    private static final Map<String, Object> SCHEDULED = Map.of("scheduled", true, "compressedTurns", 0);

    /** 按会话键取进程内实例（null=不在本进程）。 */
    private final java.util.function.Function<String, FrameworkSessions.Held> heldLookup;
    /** 把这次压缩要求排到下一次开轮（无活实例时用）。 */
    private final CompactRequestSink requestSink;

    /** 排强制压缩的出口（FrameworkSessions#requestCompact）。 */
    interface CompactRequestSink {
        void requestCompact(String userId, String sessionId, String instruction);
    }

    /**
     * 手动 /compact：有活实例就地压并写回，没有则排到下一次提问前。
     *
     * @param instruction 这一次摘要的附加要求（可空）：非空时并进框架的摘要提示词；
     *                    走回落那一路时随强制压缩一起留下一次提问生效
     * @return 压缩结果（与前端 {@code compactContext} 按同套键渲染）：
     *         {@code scheduled=true} = 没压成、排到了下一次提问前；
     *         否则 {@code compressedTurns}/{@code freedTokens}/{@code summary}/{@code summaryTokens}
     */
    Map<String, Object> compactNow(String userId, String sessionId, String instruction) {
        String key = uidOf(userId) + "|" + sessionId;
        String req = instruction == null ? "" : instruction.trim();
        FrameworkSessions.Held h = heldLookup.apply(key);
        if (h == null){ return schedule(userId, sessionId, req); }
        HarnessAgent agent = h.agent();
        RuntimeContext ctx = RuntimeContext.builder().userId(uidOf(userId)).sessionId(sessionId).build();
        try {
            AgentState state = agent.getDelegate().getAgentState(ctx);
            if (state == null){ return schedule(userId, sessionId, req); }
            List<Msg> conversation = conversationOf(state);
            if (conversation.isEmpty()){ return CompactionViews.noneCompacted(); }
            int before = TokenCounterUtil.calculateToken(conversation);
            Optional<List<Msg>> opt = runCompactor(agent, ctx, conversation, req, sessionId);
            if (opt == null || opt.isEmpty()) {
                // 压不动（safe cutoff 0 等）：不是失败，就是没得压
                return CompactionViews.noneCompacted();
            }
            return writeBack(agent, ctx, opt.get(), before, sessionId);
        } catch (Exception e) {
            log.warn("[agentx] 手动 /compact 就地压缩失败，回落排到下一次: session={}, {}",
                    sessionId, e.toString());
            return schedule(userId, sessionId, req);
        }
    }

    private static String uidOf(String userId) {
        return userId == null || userId.isBlank() ? "guest" : userId;
    }

    /** 回落：把这次压缩要求排到下一次建实例时压。 */
    private Map<String, Object> schedule(String userId, String sessionId, String req) {
        requestSink.requestCompact(userId, sessionId, req);
        return SCHEDULED;
    }

    /**
     * 上下文里可能混有 SYSTEM / 合成消息：压缩器只吃对话消息（与 CompactionMiddleware 的拆分一致——
     * SYSTEM 由 HarnessContextBuilder 单独装配，不参与压缩）。
     */
    private static List<Msg> conversationOf(AgentState state) {
        List<Msg> conversation = new ArrayList<>();
        for (Msg m : state.contextMutable()) {
            if (m.getRole() != null && "SYSTEM".equals(String.valueOf(m.getRole()))){ continue; }
            conversation.add(m);
        }
        return conversation;
    }

    /** 跑框架压缩器（与框架 forceCompactAndRetry 同一套压缩器与强制配置：有一条就先压，留最近 20 条）。 */
    private Optional<List<Msg>> runCompactor(HarnessAgent agent, RuntimeContext ctx,
                                             List<Msg> conversation, String req, String sessionId) {
        WorkspaceManager ws = agent.getWorkspaceManager();
        MemoryFlushManager fm = new MemoryFlushManager(ws, agent.getModel());
        ConversationCompactor compactor = new ConversationCompactor(agent.getModel(), fm);
        CompactionConfig.Builder force = CompactionConfig.builder().triggerMessages(1);
        if (!req.isEmpty()){ force.summaryPrompt(CompactionViews.summaryPromptWith(req)); }
        return compactor
                .compactIfNeeded(ctx, conversation, force.build(), agent.getName(), sessionId)
                .block(Duration.ofSeconds(120));
    }

    /** 写回压缩结果并拼出返回值（摘要与覆盖消息数从首位摘要消息提取）。 */
    private Map<String, Object> writeBack(HarnessAgent agent, RuntimeContext ctx,
                                          List<Msg> compacted, int before, String sessionId) {
        int after = TokenCounterUtil.calculateToken(compacted);
        List<Msg> finalCompacted = compacted;
        // 写回：native 模式走 SessionStateAccess.update（writer lease + context/replaced）
        agent.getDelegate().updateAgentState(ctx, "manual_compact", s -> {
            s.contextMutable().clear();
            s.contextMutable().addAll(finalCompacted);
        });
        CompactionViews.CompactionSummary cs = CompactionViews.summaryOf(compacted);
        String summary = cs == null ? "" : cs.text();
        int covered = cs == null ? 0 : cs.coveredMessages();
        // 按问渠自己的计数器数这份正文：分隔线那条「摘要规模」两条路径（当场 /compact 与刷新后按会话读）
        // 必须是同一个口径，用框架数整条消息的口径会比出另一个数
        int summaryTokens = TokenCounter.estimate(summary);
        log.info("[agentx] 手动 /compact 就地压缩完成: session={} covered={} freedTokens={}",
                sessionId, covered, Math.max(0, before - after));
        return Map.of(
                "scheduled", false,
                "compressedTurns", Math.max(1, covered),
                "freedTokens", Math.max(0, before - after),
                "summary", summary,
                "summaryTokens", summaryTokens);
    }
}
