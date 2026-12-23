package com.wenqu.ai.service.chat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import static org.assertj.core.api.Assertions.assertThat;
import com.wenqu.ai.agent.chat.ChatCommand;

/**
 * 团队根会话唤醒轮的运行总线例外判据：收集型通道只允许「团队来源 + 根会话」挂总线，
 * 成员轮与定时/MCP/工作流等收集型轮仍不挂，普通有响应通道保持原有行为。
 */
class ChatTurnRunnerBusAttachTest {

    private static ChatCommand cmd(String source, String memberSessionId) {
        return ChatCommand.builder()
                .sessionId("root-1")
                .question("q")
                .userId("u1")
                .source(source)
                .memberSessionId(memberSessionId)
                .build();
    }

    @Test
    @DisplayName("普通有响应通道照常挂总线")
    void normalEmitterAttaches() {
        assertThat(ChatTurnRunner.busAttachable(cmd(TurnSource.USER, null), new SseEmitter(0L))).isTrue();
        assertThat(ChatTurnRunner.busAttachable(cmd(TurnSource.TEAM, null), new SseEmitter(0L))).isTrue();
    }

    @Test
    @DisplayName("团队根会话唤醒轮（收集型通道、source=team、无 memberSessionId）挂总线")
    void teamRootWakeCollectingAttaches() {
        assertThat(ChatTurnRunner.busAttachable(
                cmd(TurnSource.TEAM, null), new CollectingSseEmitter())).isTrue();
        assertThat(ChatTurnRunner.busAttachable(
                cmd(TurnSource.TEAM, "  "), new CollectingSseEmitter())).isTrue();
    }

    @Test
    @DisplayName("团队成员轮与其它收集型轮不挂根会话总线")
    void memberAndOtherCollectingDoNotAttach() {
        assertThat(ChatTurnRunner.busAttachable(
                cmd(TurnSource.TEAM, "member-1"), new CollectingSseEmitter())).isFalse();
        assertThat(ChatTurnRunner.busAttachable(
                cmd(TurnSource.SCHEDULED, null), new CollectingSseEmitter())).isFalse();
        assertThat(ChatTurnRunner.busAttachable(
                cmd(TurnSource.WORKFLOW, null), new CollectingSseEmitter())).isFalse();
        assertThat(ChatTurnRunner.busAttachable(
                cmd(TurnSource.USER, null), new CollectingSseEmitter())).isFalse();
        assertThat(ChatTurnRunner.busAttachable(null, new CollectingSseEmitter())).isFalse();
    }
}
