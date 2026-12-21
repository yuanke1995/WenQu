package com.wenqu.ai.agentx;

import com.wenqu.ai.agent.chat.ChatCommand;
import lombok.extern.slf4j.Slf4j;

import java.util.function.Function;

/**
 * 框架计划模式的进出（从 {@link FrameworkSessions} 抽出的协作者）。
 *
 * <p>实例按会话常驻，计划模式不能在 build 期定死；框架给的是 enter/exit 这一对显式开关，
 * 用完必须退出，否则下一条不想要计划的轮会继承它。实例查找通过 {@code heldLookup} 回调注入。
 */
@Slf4j
public class FrameworkPlanMode {

    private final Function<String, FrameworkSessions.Held> heldLookup;
    private final Function<ChatCommand, String> keyOf;

    public FrameworkPlanMode(Function<String, FrameworkSessions.Held> heldLookup,
                             Function<ChatCommand, String> keyOf) {
        this.heldLookup = heldLookup;
        this.keyOf = keyOf;
    }

    /**
     * 按「这一轮」进出计划模式，返回最终是否真的处于激活位（on=true 时若没能进入即返回 false）。
     */
    public boolean setPlanMode(ChatCommand cmd, boolean on) {
        FrameworkSessions.Held h = heldLookup.apply(keyOf.apply(cmd));
        if (h == null){ return false; }
        String userId = cmd.getUserId() == null || cmd.getUserId().isBlank() ? "guest" : cmd.getUserId();
        try {
            if (on) {
                h.agent().enterPlanMode(userId, cmd.getSessionId());
                // 计划模式是不是真的进了，直接决定 plan_* 那一族工具能不能被模型调用
                // （框架的 PlanModeMiddleware 会把不在计划位上的计划工具调用滤掉，症状是「空补全」而不是报错）
                boolean active = h.agent().isPlanModeActive(userId, cmd.getSessionId());
                log.info("[agentx] 计划模式已开启？key={} active={}", keyOf.apply(cmd), active);
                return active;
            } else if (h.agent().isPlanModeActive(userId, cmd.getSessionId())) {
                h.agent().exitPlanMode(userId, cmd.getSessionId());
            }
        } catch (Exception e) {
            log.warn("[agentx] 计划模式切换失败 on={}: {}", on, e.toString());
            return false;
        }
        return false;
    }
}
