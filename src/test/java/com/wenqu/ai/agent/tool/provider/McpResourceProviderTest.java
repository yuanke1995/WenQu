package com.wenqu.ai.agent.tool.provider;

import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.wenqu.ai.agent.tool.ToolMountContext;
import com.wenqu.ai.service.mcp.McpClientService;
import com.wenqu.ai.service.mcp.McpResourceTools;

/** MCP 资源族：没登记任何 MCP 服务时静默不挂，不为一次用不到的调用预先告警。 */
class McpResourceProviderTest {

    @Test
    void silentUnmountWhenNoServerRegistered() {
        McpClientService client = mock(McpClientService.class);
        when(client.serverNames("u1")).thenReturn(Set.of());
        ToolMountContext mc = mock(ToolMountContext.class);
        when(mc.masterOn()).thenReturn(true);
        when(mc.guestMode()).thenReturn(false);
        when(mc.userId()).thenReturn("u1");

        McpResourceProvider provider = new McpResourceProvider(mock(McpResourceTools.class), client);

        assertThat(provider.callbacks(mc)).isEmpty();
        verify(mc, never()).degrade(anyString(), anyString());
    }
}
