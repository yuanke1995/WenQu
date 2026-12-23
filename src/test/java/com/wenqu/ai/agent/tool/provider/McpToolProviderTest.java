package com.wenqu.ai.agent.tool.provider;

import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.wenqu.ai.agent.tool.ToolFamily;
import com.wenqu.ai.agent.tool.ToolMountContext;
import com.wenqu.ai.service.mcp.McpClientService;

/** MCP 外部工具族：审批档拦下时的提示只在本轮真有可挂服务时才发。 */
class McpToolProviderTest {

    private static ToolMountContext approvalBlockedContext(String uid) {
        ToolMountContext mc = mock(ToolMountContext.class);
        when(mc.masterOn()).thenReturn(true);
        when(mc.guestMode()).thenReturn(false);
        when(mc.userId()).thenReturn(uid);
        when(mc.agentFlag(ToolFamily.MCP)).thenReturn(null);
        when(mc.agentSelection(ToolFamily.MCP)).thenReturn(null);
        when(mc.approvalPolicyAllows(ToolFamily.MCP)).thenReturn(false);
        when(mc.approvalOff()).thenReturn(true);
        return mc;
    }

    @Test
    void silentWhenUserHasNoMcpServer() {
        McpClientService client = mock(McpClientService.class);
        when(client.serverNames("u1")).thenReturn(Set.of());
        ToolMountContext mc = approvalBlockedContext("u1");

        assertThat(new McpToolProvider(client).callbacks(mc)).isEmpty();
        verify(mc, never()).degrade(eq("mcpApprovalOff"), anyString());
    }

    @Test
    void reportsApprovalBlockedWhenServersExist() {
        McpClientService client = mock(McpClientService.class);
        when(client.serverNames("u1")).thenReturn(Set.of("github"));
        ToolMountContext mc = approvalBlockedContext("u1");

        assertThat(new McpToolProvider(client).callbacks(mc)).isEmpty();
        verify(mc).degrade(eq("mcpApprovalOff"), anyString());
    }

    @Test
    void silentWhenAgentTurnsMcpOff() {
        McpClientService client = mock(McpClientService.class);
        when(client.serverNames("u1")).thenReturn(Set.of("github"));
        ToolMountContext mc = approvalBlockedContext("u1");
        when(mc.agentFlag(ToolFamily.MCP)).thenReturn(0);

        assertThat(new McpToolProvider(client).callbacks(mc)).isEmpty();
        verify(mc, never()).degrade(anyString(), anyString());
    }
}
