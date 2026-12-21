package com.wenqu.ai.agentx;

import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.agent.chat.ChatCommand;
import lombok.RequiredArgsConstructor;

import java.util.Map;

import static com.wenqu.ai.agentx.AgentxToolCardCodec.str;

/**
 * 计划卡快照的构建（从 AgentscopeChatEngine 抽出）。
 *
 * <p>接流/快照端点要把一张「正在跑的计划卡」完整重建给新页签：草稿/待确认/退回重出/已批准
 * 各阶段的字段、版本链与血缘都在这里拼。原先埋在引擎 77 行的方法体里，只依赖 sessions 与
 * 配置两个外部对象，与一轮的控制流无关——抽出来后引擎只负责在需要快照时调它。
 *
 * @author yuanke
 */
@RequiredArgsConstructor
public class AgentxPlanCardSnapshot {

    private final FrameworkSessions sessions;
    private final ConfigService configService;

    public Map<String, Object> build(ChatCommand cmd, AgentxTurnRecording recording) {
        if (recording == null || !recording.hasPlanActivity()){ return null; }
        String sessionKey = sessions.key(cmd);
        String outcome = sessions.peekPlanOutcome(sessionKey);
        String revisionFeedback = sessions.peekPlanFeedback(sessionKey);
        boolean revising = sessions.isPlanRevising(sessionKey);
        long timeoutMs = configService.getInt("chat.planTimeoutMs", 3600000);
        java.util.List<Map<String, Object>> all = recording.planVersionsCopy();
        String draft = recording.planDraftText();

        Map<String, Object> card = baseCard(recording, timeoutMs);
        boolean ok = "approve".equals(outcome) || "supersede".equals(outcome) || "reject".equals(outcome);
        if (ok) {
            if (!fillFinal(card, outcome, all)){ return null; }
        } else if (!draft.isEmpty()) {
            fillDraft(card, draft, all, revising, revisionFeedback);
        } else if (recording.planPendingNow() && !all.isEmpty()) {
            fillPending(card, all, new RevisionState(revising, revisionFeedback), recording, timeoutMs);
        } else {
            return null;
        }

        addLineage(card, cmd);
        return card;
    }

    /** 每张卡共有的固定字段（id 与几个前端必然要读的占位）。 */
    private Map<String, Object> baseCard(AgentxTurnRecording recording, long timeoutMs) {
        Map<String, Object> card = new java.util.LinkedHashMap<>();
        card.put("id", recording.planApprovalIdValue() == null ? "" : recording.planApprovalIdValue());
        card.put("auto", false);
        card.put("busy", false);
        card.put("editText", "");
        card.put("revising", false);
        card.put("revisingStarted", false);
        card.put("pendingFeedback", "");
        card.put("timeoutMs", timeoutMs);
        card.put("remainingMs", 0L);
        return card;
    }

    /** 终态：最后一条版本是结果，前面的进 prior。版本链空 = 这条卡已经没有可展示内容。 */
    private boolean fillFinal(Map<String, Object> card, String outcome, java.util.List<Map<String, Object>> all) {
        if (all.isEmpty()){ return false; }
        Map<String, Object> last = all.get(all.size() - 1);
        java.util.List<Map<String, Object>> prior = new java.util.ArrayList<>();
        for (int i = 0; i < all.size() - 1; i++){ prior.add(AgentxPlanSteerUtil.planVersionOut(all.get(i))); }
        card.put("status", "approve".equals(outcome) ? "approved"
                : "supersede".equals(outcome) ? "superseded" : "rejected");
        card.put("plan", str(last.get("plan")));
        card.put("feedback", str(last.get("feedback")));
        card.put("versions", prior);
        return true;
    }

    /** 草稿态：整条版本链都进 prior，plan 用当前草稿文本。 */
    private void fillDraft(Map<String, Object> card, String draft, java.util.List<Map<String, Object>> all,
                           boolean revising, String revisionFeedback) {
        java.util.List<Map<String, Object>> prior = new java.util.ArrayList<>();
        for (Map<String, Object> v : all){ prior.add(AgentxPlanSteerUtil.planVersionOut(v)); }
        card.put("status", "drafting");
        card.put("plan", draft);
        card.put("feedback", revising ? (revisionFeedback == null ? "" : revisionFeedback) : "");
        card.put("versions", prior);
        if (revising){ markRevising(card, true, revisionFeedback); }
    }

    /** 退回重出状态：是否正在重出与上一次退回意见。 */
    private record RevisionState(boolean revising, String revisionFeedback) {
    }

    /** 待确认态：最后一条版本是待批稿；有退回意见时保留「重出中」标记，否则给倒计时。 */
    private void fillPending(Map<String, Object> card, java.util.List<Map<String, Object>> all,
                             RevisionState revision, AgentxTurnRecording recording, long timeoutMs) {
        boolean revising = revision.revising();
        String revisionFeedback = revision.revisionFeedback();
        Map<String, Object> last = all.get(all.size() - 1);
        java.util.List<Map<String, Object>> prior = new java.util.ArrayList<>();
        for (int i = 0; i < all.size() - 1; i++){ prior.add(AgentxPlanSteerUtil.planVersionOut(all.get(i))); }
        card.put("status", "pending");
        card.put("plan", str(last.get("plan")));
        card.put("feedback", str(last.get("feedback")));
        card.put("versions", prior);
        if (revising) {
            markRevising(card, false, revisionFeedback);
        } else {
            long remaining = Math.max(0L, recording.planPendingAtMs() + timeoutMs - System.currentTimeMillis());
            card.put("remainingMs", remaining);
        }
    }

    /** 退回重出的三个标记（revising/revisingStarted/pendingFeedback）始终一起写。 */
    private void markRevising(Map<String, Object> card, boolean started, String revisionFeedback) {
        card.put("revising", true);
        card.put("revisingStarted", started);
        card.put("pendingFeedback", revisionFeedback == null ? "" : revisionFeedback);
        card.put("busy", true);
    }

    /** 重新计划的血缘：只在请求显式带了 planBaseId 时写入。 */
    private void addLineage(Map<String, Object> card, ChatCommand cmd) {
        if (cmd.getPlanBaseId() == null || cmd.getPlanBaseId().isBlank()){ return; }
        Map<String, Object> from = new java.util.LinkedHashMap<>();
        from.put("cardId", cmd.getPlanBaseId());
        from.put("version", cmd.getPlanBaseVersion());
        from.put("done", cmd.getPlanBaseDone());
        from.put("total", cmd.getPlanBaseTotal());
        from.put("failed", cmd.getPlanBaseFailed());
        card.put("adjustFrom", from);
    }
}
