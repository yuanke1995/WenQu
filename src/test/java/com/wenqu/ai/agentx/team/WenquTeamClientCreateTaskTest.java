package com.wenqu.ai.agentx.team;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import io.agentscope.harness.agent.team.TeamClient;
import io.agentscope.harness.agent.team.TeamConflictException;
import io.agentscope.harness.agent.team.TeamTask;
import reactor.core.publisher.Mono;

/** 并行 createTask 撞号：按 CAS 冲突重试重新取号，不再用 JVM 内 synchronized/intern 串行化。 */
class WenquTeamClientCreateTaskTest {

    private static TeamTask task(String id) {
        return new TeamTask(id, "team-1", "default", "subject", "", "pending", "",
                List.of(), "", 1L);
    }

    private static TeamClient delegateReturning(TeamTask task) {
        TeamClient delegate = mock(TeamClient.class);
        when(delegate.createTask(anyString(), anyString(), anyString(), anyString(), any(), anyString()))
                .thenReturn(Mono.error(new TeamConflictException("task-1 create cas failed")))
                .thenReturn(Mono.error(new TeamConflictException("task-1 create cas failed")))
                .thenReturn(Mono.just(task));
        return delegate;
    }

    @Test
    @DisplayName("createTask 遇 CAS 冲突按次重试，成功后返回新任务号")
    void retriesOnCasConflict() {
        TeamClient delegate = delegateReturning(task("task-3"));
        WenquTeamClient client = new WenquTeamClient(delegate, null, null);

        TeamTask created = client.createTask("default", "team-1", "subject", "", List.of(), "").block();

        assertThat(created).isNotNull();
        assertThat(created.taskId()).isEqualTo("task-3");
        verify(delegate, times(3)).createTask(anyString(), anyString(), anyString(),
                anyString(), any(), anyString());
    }

    @Test
    @DisplayName("重试耗尽仍冲突则 fail-loud 抛原冲突异常")
    void throwsAfterMaxAttempts() {
        TeamClient delegate = mock(TeamClient.class);
        when(delegate.createTask(anyString(), anyString(), anyString(), anyString(), any(), anyString()))
                .thenReturn(Mono.error(new TeamConflictException("create cas failed")));
        WenquTeamClient client = new WenquTeamClient(delegate, null, null);

        assertThatThrownBy(() -> client.createTask("default", "team-1", "s", "", List.of(), "").block())
                .isInstanceOf(TeamConflictException.class)
                .hasMessageContaining("create cas failed");
        verify(delegate, times(WenquTeamClient.CREATE_TASK_MAX_ATTEMPTS))
                .createTask(anyString(), anyString(), anyString(), anyString(), any(), anyString());
    }
}
