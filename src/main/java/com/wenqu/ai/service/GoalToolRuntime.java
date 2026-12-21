package com.wenqu.ai.service;

import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.agent.goal.GoalContinuation;
import com.wenqu.ai.agent.goal.GoalPhase;
import com.wenqu.ai.agent.goal.GoalProposal;
import com.wenqu.ai.mapper.GoalMapper;
import com.wenqu.ai.mapper.GoalRoundMapper;
import com.wenqu.ai.model.Goal;
import com.wenqu.ai.model.GoalRound;

import java.util.Map;

/**
 * 模型工具入口（goal_submit / goal_note）与目标轮上下文判定（从 {@link GoalService} 抽出）。
 */
final class GoalToolRuntime {

    private static final int MAX_SUMMARY_CHARS = 2000;
    private static final int MAX_PROPOSAL_SUMMARY_CHARS = 4000;

    private final GoalMapper goalMapper;
    private final GoalRoundMapper roundMapper;
    private final SessionEventService sessionEventService;
    private final GoalStateRuntime state;
    private final GoalQueryRuntime query;

    GoalToolRuntime(GoalMapper goalMapper, GoalRoundMapper roundMapper,
                    SessionEventService sessionEventService, GoalStateRuntime state,
                    GoalQueryRuntime query) {
        this.goalMapper = goalMapper;
        this.roundMapper = roundMapper;
        this.sessionEventService = sessionEventService;
        this.state = state;
        this.query = query;
    }

    public String recordProposal(GoalService.Proposal proposal) {
        return recordProposal(proposal.turnId(), proposal.summary(), proposal.evidenceJson(),
                proposal.remainingJson(), proposal.blocked(), proposal.blockedReason());
    }

    public String recordProposal(String turnId, String summary, String evidenceJson,
                                 String remainingJson, Boolean blocked, String blockedReason) {
        GoalRound round = turnId == null ? null : roundMapper.byTurnId(turnId);
        if (round == null){ return "当前没有进行中的目标轮次，目标申请未记录。"; }
        // 执行期鉴权（对齐 DSH 的 authority-at-execution）：只认「还在跑的目标 + 还在跑的这一轮」。
        // 少了这两道，用户取消/停止之后，在飞的那一轮仍能把「已完成」写进来——线上就出现过
        // 取消 4 秒后目标照跑、17:50 照收完成申请、17:52 照发交付正文。
        if (!GoalRound.RUNNING.equals(round.getStatus())) {
            return "这一轮已经结束（被叫停或已收尾），目标申请未记录。";
        }
        Goal owner = query.get(round.getGoalId());
        if (owner == null || !GoalService.ACTIVE.contains(owner.getStatus())) {
            return "目标已结束，目标申请未记录。";
        }
        GoalProposal p = new GoalProposal();
        p.setSummary(GoalTexts.clip(summary, MAX_PROPOSAL_SUMMARY_CHARS));
        p.setBlocked(Boolean.TRUE.equals(blocked));
        p.setBlockedReason(GoalTexts.clip(blockedReason, MAX_SUMMARY_CHARS));
        p.setRoundN(round.getN());
        p.setEvidence(GoalTexts.parseEvidence(evidenceJson));
        p.setRemaining(GoalTexts.parseList(remainingJson));
        round.setProposalJson(p.toJson());
        round.setSummary(GoalTexts.clip(summary, MAX_SUMMARY_CHARS));
        roundMapper.updateById(round);
        sessionEventService.appendForGoal(owner, turnId, "deep_verify",
                JSON.toJSONString(Map.of(
                        "blocked", p.isBlocked(),
                        "summary", p.getSummary() == null ? "" : p.getSummary(),
                        "evidence", p.getEvidence().size(),
                        "remaining", p.getRemaining().size())));
        if (p.isBlocked()) {
            return "已记录受阻申请。平台会在本轮收尾时判定是否暂停目标；不要为了让目标停下而把未完成说成完成。";
        }
        return "已收到完成申请（证据 " + p.getEvidence().size() + " 条）。平台会逐条核验；"
                + "未通过的缺口会进入下一轮。不要再重复提交同一份申请。";
    }

    public String recordNote(GoalService.NoteRecord note) {
        return recordNote(note.turnId(), note.planJson(), note.factsJson(), note.artifactsJson(),
                note.stage(), note.summary(), note.remainingJson());
    }

    public String recordNote(String turnId, String planJson, String factsJson, String artifactsJson,
                             String stage, String summary, String remainingJson) {
        GoalRound round = turnId == null ? null : roundMapper.byTurnId(turnId);
        if (round == null){ return "当前没有进行中的目标轮次，记录未保存。"; }
        Goal goal = query.get(round.getGoalId());
        if (goal == null){ return "当前没有进行中的目标轮次，记录未保存。"; }
        // 与 goal_submit 同一道执行期鉴权：终态目标的轮不得再改跨轮续跑状态
        if (!GoalService.ACTIVE.contains(goal.getStatus()) || !GoalRound.RUNNING.equals(round.getStatus())) {
            return "目标已结束，记录未保存。";
        }
        synchronized (state.lockFor(goal.getId())) {
            goal = query.reload(goal.getId());
            GoalContinuation c = query.continuation(goal);
            c.merge(GoalTexts.parseList(planJson), GoalTexts.parseList(factsJson),
                    GoalTexts.parseList(artifactsJson), GoalTexts.normalizeStage(stage), summary);
            if (remainingJson != null) {
                c.getGaps().clear();
                c.getGaps().addAll(GoalTexts.parseList(remainingJson));
                c.normalized();
            }
            goal.setContinuationJson(c.toJson());
            goalMapper.updateById(goal);
            sessionEventService.appendForGoal(goal, turnId, "deep_note", JSON.toJSONString(Map.of(
                            "stage", c.getStage(),
                            "plan", c.getPlan().size(),
                            "facts", c.getFacts().size(),
                            "artifacts", c.getArtifacts().size(),
                            "remaining", c.getGaps().size(),
                            "completionCheck", c.isCompletionCheck(),
                            // 过程抽屉按轮读的那句交付说明：没有它时间线只剩「第 N 轮」，
                            // 用户点进来还是看不出这一轮做了什么。空串而不是 null（Map.of 不收 null）
                            "summary", c.getLastSummary() == null ? "" : c.getLastSummary())));
        }
        return "已记录。";
    }

    /** 这个轮号是不是「完成检查轮」（引擎据此收窄工具面）。 */
    public boolean isCompletionCheck(String turnId) {
        if (!GoalTexts.isGoalTurn(turnId)){ return false; }
        Goal goal = query.get(GoalTexts.goalIdOfTurn(turnId));
        if (goal == null){ return false; }
        GoalContinuation c = query.continuation(goal);
        return c != null && c.isCompletionCheck();
    }

    /** 目标轮是否还能提交（提交前复查：目标可能刚被用户删掉/停掉）。 */
    public boolean runnable(Goal goal) {
        if (goal == null){ return false; }
        Goal fresh = goalMapper.selectById(goal.getId());
        return fresh != null && GoalService.ACTIVE.contains(fresh.getStatus())
                && (GoalPhase.EXECUTING.equals(fresh.getPhase())
                    || GoalPhase.COMPLETION_CHECK.equals(fresh.getPhase()));
    }
}
