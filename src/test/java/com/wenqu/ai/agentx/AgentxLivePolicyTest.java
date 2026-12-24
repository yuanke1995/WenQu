package com.wenqu.ai.agentx;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.permission.ExecutionPolicy;
import com.wenqu.ai.agent.permission.PermissionPreset;
import com.wenqu.ai.agent.permission.SandboxEnforcement;
import com.wenqu.ai.agent.permission.SandboxMode;
import io.agentscope.core.permission.PermissionBehavior;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.permission.PermissionMode;

/**
 * 会话权限中途切换：工具裁决前现对一次权威源，变了就在同一把锁里换掉本轮派生状态。
 */
class AgentxLivePolicyTest {

    private static ExecutionPolicy policy(PermissionPreset preset) {
        return ExecutionPolicy.of(preset, null, "/work", null);
    }

    private static AgentxTurnSlot slotWith(ExecutionPolicy policy, ChatCommand cmd) {
        AgentxTurnSlot slot = new AgentxTurnSlot();
        slot.begin(new AgentxTurnSlot.Turn("t1", null, null, null, policy, null, new AgentxTaint(), cmd));
        return slot;
    }

    @Test
    @DisplayName("裁决前刷新：源已变成新档位时，同一轮策略与权限上下文/run_code 清单一起换掉")
    void refreshAppliesNewPolicyToLiveTurn() {
        var policyService = mock(WenquAgentxPolicyService.class);
        var surface = mock(WenquAgentxToolSurfaceService.class);
        var runCode = mock(WenquAgentxRunCodeService.class);
        var sessions = mock(FrameworkSessions.class);
        var cmd = mock(ChatCommand.class);
        var before = policy(PermissionPreset.STANDARD);
        var after = policy(PermissionPreset.AUTONOMOUS);
        var slot = slotWith(before, cmd);
        when(cmd.getSessionId()).thenReturn("s1");
        when(policyService.policyFor(cmd)).thenReturn(after);

        var live = new AgentxLivePolicy(policyService, surface, runCode, sessions);
        var applied = live.refresh(cmd, slot);

        assertThat(applied).isEqualTo(after);
        assertThat(slot.current().policy()).isEqualTo(after);
        verify(runCode).ensureRunCodeTurn(slot, cmd);
    }

    @Test
    @DisplayName("源没变：不改本轮策略，也不重写框架权限上下文/工具面")
    void skipsWhenPolicyUnchanged() {
        var policyService = mock(WenquAgentxPolicyService.class);
        var surface = mock(WenquAgentxToolSurfaceService.class);
        var runCode = mock(WenquAgentxRunCodeService.class);
        var sessions = mock(FrameworkSessions.class);
        var cmd = mock(ChatCommand.class);
        var unchanged = policy(PermissionPreset.STANDARD);
        var slot = slotWith(unchanged, cmd);
        when(policyService.policyFor(cmd)).thenReturn(unchanged);

        var live = new AgentxLivePolicy(policyService, surface, runCode, sessions);
        var applied = live.refresh(cmd, slot);

        assertThat(applied).isEqualTo(unchanged);
        verify(runCode, never()).ensureRunCodeTurn(any(), any());
        assertThat(slot.current().policy()).isEqualTo(unchanged);
    }

    @Test
    @DisplayName("没有活轮：refresh 返回 null，调用方回落到自己手里的策略")
    void returnsNullWithoutLiveTurn() {
        var live = new AgentxLivePolicy(mock(WenquAgentxPolicyService.class),
                mock(WenquAgentxToolSurfaceService.class), mock(WenquAgentxRunCodeService.class),
                mock(FrameworkSessions.class));
        assertThat(live.refresh(mock(ChatCommand.class), new AgentxTurnSlot())).isNull();
    }

    @Test
    @DisplayName("switchPolicy 只改自己的那一轮：已收口或已换轮返回 false 且不改档")
    void switchPolicyOnlyMatchesItsOwnTurn() {
        var before = policy(PermissionPreset.STANDARD);
        var after = policy(PermissionPreset.AUTONOMOUS);
        var slot = slotWith(before, null);

        assertThat(slot.switchPolicy("other", after)).isFalse();
        assertThat(slot.current().policy()).isEqualTo(before);

        slot.end("t1");
        assertThat(slot.switchPolicy("t1", after)).isFalse();
    }

    @Test
    @DisplayName("交互轮装配按权限全开备工具（真可见性仍由组激活集按生效档位裁）；off/非交互轮不放宽")
    void mountAllOnlyRelaxesInteractiveNonOffTurns() {
        var research = policy(PermissionPreset.RESEARCH);
        var mount = AgentxToolSurface.mountAllPolicy(research, true);
        assertThat(mount.sandboxMode()).isEqualTo(SandboxMode.DANGER_FULL_ACCESS);
        assertThat(mount.approvalMode()).isEqualTo("auto");
        assertThat(AgentxToolSurface.mountAllPolicy(research, false)).isEqualTo(research);

        var off = new ExecutionPolicy(PermissionPreset.STANDARD,
                SandboxMode.WORKSPACE_WRITE, "off", SandboxEnforcement.FULL, "/work", Set.of());
        assertThat(AgentxToolSurface.mountAllPolicy(off, true)).isEqualTo(off);
    }

    @Test
    @DisplayName("适配器按调用现读「要不要问人」：切档后下一次 checkPermissions 立即变，不用重建")
    void adapterReadsApprovalRequirementLive() {
        ToolCallback cb = mock(ToolCallback.class);
        when(cb.getToolDefinition()).thenReturn(ToolDefinition.builder()
                .name("write_file").description("test").inputSchema("{\"type\":\"object\"}").build());
        var asks = new AtomicBoolean(false);
        var adapter = new SpringAiToolAdapter(cb, false, () -> Map.of(),
                () -> policy(PermissionPreset.STANDARD), asks::get, true, false, null, () -> false);
        var ctx = PermissionContextState.builder().mode(PermissionMode.DEFAULT).build();

        assertThat(adapter.checkPermissions(Map.of(), ctx).block().getBehavior())
                .isEqualTo(PermissionBehavior.ALLOW);
        asks.set(true);
        assertThat(adapter.checkPermissions(Map.of(), ctx).block().getBehavior())
                .isEqualTo(PermissionBehavior.ASK);
    }
}
