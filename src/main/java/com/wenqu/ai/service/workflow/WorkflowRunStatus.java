package com.wenqu.ai.service.workflow;

/** 工作流运行状态常量（避免同组字符串散落在收口/流式/回调/恢复/触发各处）。 */
public final class WorkflowRunStatus {

    public static final String RUNNING = "running";
    public static final String SUCCESS = "success";
    public static final String FAILED = "failed";
    public static final String TIMEOUT = "timeout";
    public static final String CANCELLED = "cancelled";
    public static final String WAITING_APPROVAL = "waiting_approval";

    private WorkflowRunStatus() {
    }
}
