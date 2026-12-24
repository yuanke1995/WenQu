package com.wenqu.ai.agentx;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.engine.RunChannel;
import com.wenqu.ai.engine.RunEvent;
import com.wenqu.ai.engine.RunEventType;

/**
 * 计划模式的持久化写只在「两次 run 之间、无活写者」的开轮窗口做 reconcile：
 * 上一轮被中断后，下一轮无论想不想进计划位，都必须按本轮目标值对齐，
 * 否则计划位会泄漏到后续轮，且收尾期 exitPlanMode 会撞框架的 active writer。
 */
class PlanModeReconcileTest {

    private static final class RecordingChannel implements RunChannel {
        final List<RunEventType> events = new ArrayList<>();

        @Override
        public boolean emit(RunEvent event) {
            events.add(event.type());
            return true;
        }

        @Override
        public org.springframework.web.servlet.mvc.method.annotation.SseEmitter emitter() {
            return null;
        }

        @Override
        public String sessionId() {
            return "s1";
        }

        @Override
        public String lastWarn() {
            return null;
        }

        @Override
        public void offerSnapshot(Supplier<Map<String, Object>> snapshotSource) {
        }

        @Override
        public void complete() {
        }
    }

    private static ChatCommand cmd(boolean planMode) {
        return ChatCommand.builder().sessionId("s1").question("q").planMode(planMode).build();
    }

    private static boolean record(List<Boolean> calls, boolean on) {
        calls.add(on);
        return true;
    }

    private static boolean reject(List<Boolean> calls, boolean on) {
        calls.add(on);
        return false;
    }

    @Test
    @DisplayName("用户轮：wanted 进计划位，不 wanted 显式退出清残留；失败时才告警")
    void userTurnReconcilesPlanMode() {
        RecordingChannel channel = new RecordingChannel();
        List<Boolean> calls = new ArrayList<>();
        AgentxTurnInput input = new AgentxTurnInput(null, null, null);

        assertThat(input.engagePlan(cmd(true), channel, (c, on) -> record(calls, on))).isTrue();
        assertThat(calls).containsExactly(true);
        assertThat(channel.events).isEmpty();

        assertThat(input.engagePlan(cmd(false), channel, (c, on) -> record(calls, on))).isFalse();
        assertThat(calls).containsExactly(true, false);
        assertThat(channel.events).isEmpty();

        assertThat(input.engagePlan(cmd(true), channel, (c, on) -> reject(calls, on))).isFalse();
        assertThat(channel.events).contains(RunEventType.WARN);
    }
}
