package com.wenqu.ai.service.chat;

import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.run.RunLiveControl;
import com.wenqu.ai.agent.team.ModeIntentService;
import com.wenqu.ai.engine.RunChannel;
import com.wenqu.ai.engine.RunEventType;
import com.wenqu.ai.run.RunExecutionRegistry;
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
    private final RunLiveControl runtime;

    public ChatCommand apply(ChatCommand cmd, SseEmitter emitter, String sessionId) {
        try {
            ModeIntentService.Result gate = modeIntentService.applyForTurn(cmd);
            RunChannel active = RunExecutionRegistry.channel(sessionId);
            if (gate.teamJustEnabled()) {
                emit(active, emitter, sessionId, RunEventType.TEAM_STATE.sseName(), "{\"enabled\":true}");
            }
            if (gate.teamFailed()) {
                emit(active, emitter, sessionId, RunEventType.WARN.sseName(),
                        "团队模式开启失败，本轮按普通模式回答");
            }
            return gate.command();
        } catch (RuntimeException e) {
            log.warn("[MODE-INTENT] 开轮前模式门异常，按原轮继续 session={}: {}", sessionId, e.toString());
            return cmd;
        }
    }

    private void emit(RunChannel active, SseEmitter emitter, String sessionId, String type, String content) {
        if (active != null) {
            active.emit(RunEventType.bySseName(type), content);
            return;
        }
        runtime.sendSseEvent(emitter, type, content, sessionId);
    }
}
