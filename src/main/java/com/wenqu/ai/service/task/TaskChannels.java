package com.wenqu.ai.service.task;

/** 任务事件推送通道名：订阅端与发布端共用，避免字符串散落。 */
public final class TaskChannels {

    public static final String EVAL_ANSWER = "eval-answer";
    public static final String AGENT_EVAL_SUMMARY = "agent-eval-summary";
    public static final String SEARCH_INDEX = "search-index";
    public static final String SCHEDULE = "schedule";

    private TaskChannels() {
    }

    public static String evalRun(String runId) {
        return "eval-run:" + runId;
    }

    public static String agentEvalRun(String runId) {
        return "agent-eval-run:" + runId;
    }

    public static String graph(String kbId) {
        return "graph:" + kbId;
    }

    public static String mcp(String uid) {
        return "mcp:" + uid;
    }
}
