package com.wenqu.ai.service.chat;

import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.chat.ChatRunRuntime;
import com.wenqu.ai.agent.team.ModeIntentService;
import com.wenqu.ai.engine.RunEventType;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 开轮前模式门的执行壳：在轮锁内、引擎构建本轮实例之前调用 {@link ModeIntentService}，
 * 并发送 team_state / warn 帧；异常按原轮继续（不阻断问答）。
 *
 * @author yuanke
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChatTurnModeGate {

    private final ModeIntentService modeIntentService;
    private final ChatRunRuntime runtime;

    public ChatCommand apply(ChatCommand cmd, SseEmitter emitter, String sessionId) {
        try {
            ModeIntentService.Result gate = modeIntentService.applyForTurn(cmd);
            if (gate.teamJustEnabled()) {
                runtime.sendSseEvent(emitter, RunEventType.TEAM_STATE.sseName(),
                        "{\"enabled\":true}", sessionId);
            }
            if (gate.teamFailed()) {
                runtime.sendSseEvent(emitter, RunEventType.WARN.sseName(),
                        "团队模式开启失败，本轮按普通模式回答", sessionId);
            }
            return gate.command();
        } catch (RuntimeException e) {
            log.warn("[MODE-INTENT] 开轮前模式门异常，按原轮继续 session={}: {}", sessionId, e.toString());
            return cmd;
        }
    }
}
