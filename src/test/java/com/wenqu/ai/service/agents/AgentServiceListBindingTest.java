package com.wenqu.ai.service.agents;

import com.wenqu.ai.mapper.AgentMapper;
import com.wenqu.ai.mapper.AgentVersionMapper;
import com.wenqu.ai.model.Agent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.knowledge.ResourceVisibilityService;
import com.wenqu.ai.service.org.RoleService;

/** 列表回显：能力列退役后，列表逐行从绑定表灌回知识库范围/能力，不能读成默认空值。 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AgentServiceListBindingTest {

    @Mock AgentMapper agentMapper;
    @Mock AgentVersionMapper versionMapper;
    @Mock AgentBindingService bindingService;
    @Mock ConfigService configService;
    @Mock ResourceVisibilityService resourceVisibilityService;
    @Mock PlatformAgentLookup platformAgentLookup;

    private AgentService service() {
        AgentVersionService versions = new AgentVersionService(versionMapper, bindingService,
                mock(com.wenqu.ai.service.httptool.HttpToolService.class));
        com.wenqu.ai.service.httptool.HttpToolService httpToolService =
                mock(com.wenqu.ai.service.httptool.HttpToolService.class);
        AgentAccessGuard accessGuard = new AgentAccessGuard(resourceVisibilityService, mock(RoleService.class));
        AgentVersionFacade versionFacade = new AgentVersionFacade(agentMapper, versionMapper, versions,
                httpToolService, accessGuard, platformAgentLookup, bindingService);
        AgentWriteService writeService = new AgentWriteService(agentMapper,
                mock(com.wenqu.ai.mapper.AgentBindingMapper.class), bindingService,
                mock(AgentFieldMapper.class), versionFacade, httpToolService, accessGuard);
        return new AgentService(platformAgentLookup, agentMapper, configService, httpToolService,
                bindingService, accessGuard, versionFacade, writeService);
    }

    @Test
    @DisplayName("列表逐行灌回绑定表：指定知识库与能力开关能正确回显")
    void listAppliesBindings() {
        Agent a = new Agent();
        a.setId("a1");
        a.setName("助手");
        when(agentMapper.selectList(any())).thenReturn(new ArrayList<>(List.of(a)));
        when(platformAgentLookup.find(anyString())).thenReturn(null);
        when(bindingService.isBindingRead()).thenReturn(true);
        doAnswer(inv -> {
            Agent target = inv.getArgument(0);
            target.setKnowledgeBaseIds("kb-1,kb-2");
            target.setKnowledgeDisabled(0);
            target.setToolKnowledge(1);
            return null;
        }).when(bindingService).applyTo(any(Agent.class));

        List<Agent> out = service().list();

        assertThat(out).hasSize(1);
        assertThat(out.get(0).getKnowledgeBaseIds()).isEqualTo("kb-1,kb-2");
        assertThat(out.get(0).getKnowledgeDisabled()).isZero();
        assertThat(out.get(0).getToolKnowledge()).isEqualTo(1);
    }
}
