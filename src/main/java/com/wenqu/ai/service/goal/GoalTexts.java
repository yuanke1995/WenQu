package com.wenqu.ai.service.goal;

import com.alibaba.fastjson2.JSON;
import com.wenqu.ai.model.Goal;
import com.wenqu.ai.agent.goal.GoalContinuation;
import com.wenqu.ai.agent.goal.GoalPhase;
import com.wenqu.ai.agent.goal.GoalProposal;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 目标模式的文本判定、解析与数值工具（从 {@link GoalService} 抽出的纯函数集合）。
 *
 * <p>职责边界：只做「输入 → 输出」的判定/归一化/解析，不碰数据库、会话事件与调度状态。
 * 放在这里而不是留在 {@code GoalService}，是因为收尾标记判错会直接让长目标半途停下或多烧轮，
 * 这组口径必须能被 {@code GoalMarkerTest} 单独钉死，不被服务类的其它职责淹没。
 */
public final class GoalTexts {

    private GoalTexts() {}


    /** 老行归一（只读内存，不写库）：把历史的中间态与终态映射到当前状态机。 */
    static Goal normalize(Goal goal) {
        if (goal == null){ return null; }
        normalizeStatus(goal);
        normalizePhase(goal);
        if (goal.getObjectiveVersion() == null){ goal.setObjectiveVersion(0); }
        if (goal.getAttempt() == null){ goal.setAttempt(0); }
        if (goal.getNoProgressRounds() == null){ goal.setNoProgressRounds(0); }
        if (goal.getRecoveryCount() == null){ goal.setRecoveryCount(0); }
        if (goal.getRowVersion() == null){ goal.setRowVersion(0L); }
        return goal;
    }

    /** 历史中间态 → 现行状态（不动 phase；phase 由下一方法按归一后的状态决定）。 */
    private static void normalizeStatus(Goal goal) {
        String status = goal.getStatus();
        if (status == null) {
            goal.setStatus(GoalService.PAUSED);
            return;
        }
        switch (status) {
            case "DRAFT", "CLARIFYING", "AWAITING_CONFIRMATION", "WAITING_INPUT" -> goal.setStatus(GoalService.PAUSED);
            case "ENDED_INCOMPLETE" -> goal.setStatus(GoalService.CANCELLED);
            default -> { /* 原样 */ }
        }
    }

    /** 终态强制 DONE；非终态且 phase 缺失时按状态补默认阶段。 */
    private static void normalizePhase(Goal goal) {
        if (java.util.Set.of(GoalService.ACHIEVED, GoalService.FAILED, GoalService.CANCELLED)
                .contains(goal.getStatus())) {
            // 存量库补列时 phase 默认 QUEUED，终态行必须按状态纠正，否则 UI/恢复会把它当成可调度目标。
            goal.setPhase(GoalPhase.DONE);
            return;
        }
        if (goal.getPhase() == null || goal.getPhase().isBlank()) {
            goal.setPhase(phaseOf(goal.getStatus()));
        }
    }

    private static String phaseOf(String status) {
        return switch (status) {
            case GoalService.RUNNING -> GoalPhase.EXECUTING;
            case GoalService.VERIFYING -> GoalPhase.VERIFYING;
            case GoalService.WAITING_APPROVAL -> GoalPhase.WAITING_APPROVAL;
            case GoalService.WAITING_EVENT -> GoalPhase.WAITING_EVENT;
            default -> GoalPhase.QUEUED;
        };
    }

    /**
     * 目标行的续跑上下文：库里的 JSON 解析不出时按目标原文重建一份（老行没有这一列）。
     * <p>重建而不是返回 null：调用方（提示词装配、进展判定）都要一份可写的上下文，
     * 返回 null 会让它们各自再写一遍「空了怎么办」，口径就漂了。
     */
    static GoalContinuation continuationOf(Goal goal) {
        GoalContinuation c = GoalContinuation.fromJson(goal == null ? null : goal.getContinuationJson());
        if (c == null && goal != null){ c = GoalContinuation.of(goal.getObjective()); }
        if (c != null && goal != null) {
            if (c.getObjective() == null || c.getObjective().isBlank()){ c.setObjective(goal.getObjective()); }
            if (c.getObjectiveVersion() == 0 && goal.getObjectiveVersion() != null) {
                c.setObjectiveVersion(goal.getObjectiveVersion());
            }
        }
        return c;
    }

    static boolean isGoalTurn(String turnId) {
        return turnId != null && turnId.startsWith(GoalService.GOAL_TURN_ID_PREFIX);
    }

    static String goalIdOfTurn(String turnId) {
        if (!isGoalTurn(turnId)){ return null; }
        String rest = turnId.substring(GoalService.GOAL_TURN_ID_PREFIX.length());
        int colon = rest.indexOf(':');
        return colon > 0 ? rest.substring(0, colon) : rest;
    }

    /** 助手有没有在这一轮自报「做完了」：回答最后一行以完成标记开头算。 */
    static boolean declaresDone(String answer) {
        String last = lastNonBlankLine(answer);
        if (last == null){ return false; }
        String compact = last.replaceAll("[\\s*`#>_]+", "");
        return compact.startsWith(GoalCopy.DONE_MARKER);
    }

    /**
     * 回答里有没有明确的「已交付/已完成」语义（完成检查的触发条件之一）。
     * <p>刻意排除「未完成/还差/待补」等否定句：模型说“还差最后一步”不能被当成完成。
     * 它只决定“要不要起一次便宜的检查轮”，不决定终态——终态仍由 Verifier 判。
     */
    static boolean declaresDelivery(String answer) {
        if (answer == null || answer.isBlank()){ return false; }
        String a = answer.toLowerCase();
        if (a.contains("未完成") || a.contains("没完成") || a.contains("还差")
                || a.contains("未交付") || a.contains("待补") || a.contains("尚未")
                || a.contains("不能交付") || a.contains("没有完成")) {
            return false;
        }
        return a.contains("已交付") || a.contains("已完成") || a.contains("定稿")
                || a.contains("已生成") || a.contains("已保存") || a.contains("已导出")
                || a.contains("已写入") || a.contains("完成并交付");
    }

    /** 助手有没有在这一轮自报「受阻」：最后一行以受阻标记开头算。 */
    static String declaresBlocked(String answer) {
        String last = lastNonBlankLine(answer);
        if (last == null){ return null; }
        String cleaned = stripDecorations(last);
        if (!cleaned.startsWith(GoalCopy.BLOCKED_MARKER)){ return null; }
        String reason = cleaned.substring(GoalCopy.BLOCKED_MARKER.length())
                .replaceFirst("^[*`\\s：:，,。.]+", "")
                .strip();
        return reason.isEmpty() ? "助手报告目标受阻" : reason;
    }

    /** 把收尾标记从回答里摘掉（落库/下发前调）。 */
    public static String stripMarkers(String answer) {
        if (answer == null || answer.isBlank()){ return answer; }
        List<String> lines = new ArrayList<>(answer.lines().toList());
        int last = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (!lines.get(i).isBlank()){ last = i; }
        }
        if (last < 0){ return answer; }
        String line = lines.get(last);
        if (!declaresDone(line) && declaresBlocked(line) == null){ return answer; }
        lines.remove(last);
        return String.join("\n", lines).stripTrailing();
    }

    private static String lastNonBlankLine(String answer) {
        if (answer == null || answer.isBlank()){ return null; }
        String last = null;
        for (String line : answer.lines().toList()) {
            if (!line.isBlank()){ last = line; }
        }
        return last;
    }

    private static String stripDecorations(String line) {
        return line.strip()
                .replaceAll("^[*`#>_\\s]+", "")
                .replaceAll("[*`。！!，,；;.\\s]+$", "");
    }

    static String normalizeObjective(String objective) {
        String text = objective == null ? "" : objective.strip();
        if (text.isEmpty()){ throw new IllegalArgumentException("目标不能为空"); }
        if (text.length() > GoalService.MAX_OBJECTIVE_CHARS) {
            throw new IllegalArgumentException("目标太长（上限 " + GoalService.MAX_OBJECTIVE_CHARS + " 字）");
        }
        return text;
    }

    static String normalizeStage(String stage) {
        if (stage == null){ return null; }
        String s = stage.strip().toUpperCase();
        return switch (s) {
            case "EXPLORE", "PLAN", "EXECUTE", "VERIFY", "DELIVER" -> s;
            default -> null;
        };
    }

    static List<String> parseList(String jsonOrText) {
        if (jsonOrText == null || jsonOrText.isBlank()){ return new ArrayList<>(); }
        String s = jsonOrText.strip();
        if (s.startsWith("[")) {
            try {
                List<String> list = JSON.parseArray(s, String.class);
                return list == null ? new ArrayList<>() : list;
            } catch (Exception ignored) {
                // 不是字符串数组，可能是对象数组；让下面按行拆，至少不丢内容
            }
        }
        List<String> out = new ArrayList<>();
        for (String line : s.split("\\r?\\n")) {
            String v = line.strip().replaceFirst("^[-*\\d.、\\s]+", "");
            if (!v.isBlank()){ out.add(v); }
        }
        return out;
    }

    static List<GoalProposal.Item> parseEvidence(String json) {
        List<GoalProposal.Item> out = new ArrayList<>();
        if (json == null || json.isBlank()){ return out; }
        try {
            List<GoalProposal.Item> items = JSON.parseArray(json, GoalProposal.Item.class);
            if (items != null){ out.addAll(items); }
            return out;
        } catch (Exception ignored) {
            // 兼容模型只给了文件名列表/一行文本
        }
        for (String s : parseList(json)) {
            out.add(new GoalProposal.Item(com.wenqu.ai.model.GoalEvidence.KIND_ARTIFACT, s, null));
        }
        return out;
    }

    static String sha256(String text) {
        // 摘要失败不再降级为 hashCode()：8 位 32 位哈希会让同一条证据被误判为「重复」或「不同」，
        // 而目标核验正是靠这个指纹判断证据有没有变。见 com.wenqu.ai.util.Hashes 类注释。
        return com.wenqu.ai.util.Hashes.sha256Hex(text);
    }

    static String clip(String s, int max) {
        if (s == null){ return null; }
        String v = s.strip();
        return v.length() <= max ? v : v.substring(0, max) + "…";
    }

    static long nz(Long v) {
        return v == null ? 0L : v;
    }

    static long nz(Integer v) {
        return v == null ? 0L : v.longValue();
    }

    static String iso(LocalDateTime t) {
        return t == null ? null : t.toString();
    }

    static int ni(Integer v) {
        return v == null ? 0 : v;
    }

    static String progressHash(GoalContinuation c) {
        if (c == null){ return ""; }
        String raw = String.join("\u0001", c.getPlan()) + "\u0002"
                + String.join("\u0001", c.getFacts()) + "\u0002"
                + String.join("\u0001", c.getArtifacts()) + "\u0002"
                + String.join("\u0001", c.getGaps());
        return sha256(raw);
    }
}
