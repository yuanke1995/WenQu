package com.wenqu.ai.run;

/** 停止端点结果：立即 STOPPED / 已登记由 worker 收口 / 终态 / 不存在。 */
public enum StopOutcome {
    STOPPED,
    REQUESTED,
    TERMINAL,
    NOT_FOUND
}
