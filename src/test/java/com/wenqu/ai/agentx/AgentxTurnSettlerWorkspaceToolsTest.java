package com.wenqu.ai.agentx;

import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 工作区云端兜底提示的触发判据：本轮记录里出现过文件/命令类工具才算用过，
 * 纯聊天/检索轮不触发。
 */
class AgentxTurnSettlerWorkspaceToolsTest {

    private static AgentxTurnRecording recordingWith(String... toolNames) {
        AgentxTurnRecording r = new AgentxTurnRecording(new ConcurrentLinkedQueue<>(), null, null, null, "u1");
        for (String name : toolNames) {
            r.toolCalls.add(Map.of("name", name));
        }
        return r;
    }

    @Test
    void countsFileAndShellTools() {
        assertThat(AgentxTurnSettler.usedWorkspaceTools(recordingWith("read_file"))).isTrue();
        assertThat(AgentxTurnSettler.usedWorkspaceTools(recordingWith("write_file"))).isTrue();
        assertThat(AgentxTurnSettler.usedWorkspaceTools(recordingWith("execute"))).isTrue();
        assertThat(AgentxTurnSettler.usedWorkspaceTools(recordingWith("run_code"))).isTrue();
        assertThat(AgentxTurnSettler.usedWorkspaceTools(recordingWith("officeRender"))).isTrue();
    }

    @Test
    void ignoresTurnWithoutWorkspaceTools() {
        assertThat(AgentxTurnSettler.usedWorkspaceTools(recordingWith())).isFalse();
        assertThat(AgentxTurnSettler.usedWorkspaceTools(recordingWith("search_knowledge", "writeTodo", "team")))
                .isFalse();
    }
}
