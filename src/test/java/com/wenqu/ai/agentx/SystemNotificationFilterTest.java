package com.wenqu.ai.agentx;

import java.util.concurrent.ConcurrentLinkedQueue;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

/** 团队通知协议块流式剥离：任意分片都能剥干净，且普通正文里的标签前缀不丢字。 */
class SystemNotificationFilterTest {

    private static String run(SystemNotificationFilter filter, String input, int chunk) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < input.length(); i += chunk) {
            out.append(filter.feed(input.substring(i, Math.min(input.length(), i + chunk))));
        }
        out.append(filter.flush());
        return out.toString();
    }

    @Test
    @DisplayName("跨分片的 <system-notification> 块整体剥离，并吃掉块后空白")
    void stripsBlockAcrossChunks() {
        String input = "<system-notification>Team event for lead\nResult: xxx</system-notification>\n\n"
                + "两个任务均已完成";
        for (int chunk : new int[]{1, 3, 7, 64}) {
            assertThat(run(new SystemNotificationFilter(), input, chunk))
                    .as("chunk=%d", chunk)
                    .isEqualTo("两个任务均已完成");
        }
    }

    @Test
    @DisplayName("正文中的普通文本与标签前缀样式字符不丢字")
    void keepsOrdinaryTextAndTagLikePrefix() {
        assertThat(run(new SystemNotificationFilter(), "前面 < 标签 后面", 1)).isEqualTo("前面 < 标签 后面");
        assertThat(run(new SystemNotificationFilter(), "abc<system-notif xyz", 2)).isEqualTo("abc<system-notif xyz");
    }

    @Test
    @DisplayName("多个块与非块正文混合")
    void stripsMultipleBlocks() {
        String input = "A<system-notification>x</system-notification>\nB"
                + "<system-notification>y</system-notification> C";
        assertThat(run(new SystemNotificationFilter(), input, 4)).isEqualTo("ABC");
    }

    @Test
    @DisplayName("记录器入口过滤后，流式返回与 answerText 同源干净")
    void recordingAnswerUsesFilteredText() {
        AgentxTurnRecording recording = new AgentxTurnRecording(
                new ConcurrentLinkedQueue<>(), null, null, null, "u1");
        StringBuilder streamed = new StringBuilder();
        streamed.append(recording.answer("<system-notification>Team "));
        streamed.append(recording.answer("event</system-notification>\n\n正文开始"));
        recording.flushAnswer();
        assertThat(streamed.toString()).isEqualTo("正文开始");
        assertThat(recording.answerText()).isEqualTo("正文开始");
    }
}
