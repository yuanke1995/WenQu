package com.wenqu.ai.run;

import java.util.Set;

/** Run 状态常量集合：与 c_ai_run.status 列一一对应。 */
public enum RunStatus {
    QUEUED,
    RUNNING,
    WAITING_HUMAN,
    SUCCEEDED,
    FAILED,
    STOPPED,
    INTERRUPTED;

    private static final Set<RunStatus> ACTIVE = Set.of(QUEUED, RUNNING, WAITING_HUMAN);
    private static final Set<RunStatus> TERMINAL = Set.of(SUCCEEDED, FAILED, STOPPED, INTERRUPTED);

    public boolean active() {
        return ACTIVE.contains(this);
    }

    public boolean terminal() {
        return TERMINAL.contains(this);
    }

    public static boolean isTerminal(String code) {
        try {
            return code != null && valueOf(code).terminal();
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
