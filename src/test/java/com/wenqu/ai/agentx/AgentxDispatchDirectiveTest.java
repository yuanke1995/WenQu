package com.wenqu.ai.agentx;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.dto.ChatRequest;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.service.agents.AgentService;

/**
 * @ 点名的派遣指令口径：点名视为本轮当场授权，不再查主智能体的委派清单；
 * 不能派给自己、查无此人也都不注入指令。
 */
class AgentxDispatchDirectiveTest {

    private final AgentxDispatchDirective directive = new AgentxDispatchDirective();
    private AgentService agentService;

    @BeforeEach
    void setUp() {
        agentService = mock(AgentService.class);
    }

    private static ChatRequest.Mention mention(String type, String id, String name) {
        ChatRequest.Mention m = new ChatRequest.Mention();
        m.setType(type);
        m.setId(id);
        m.setName(name);
        return m;
    }

    private static ChatCommand.ChatCommandBuilder cmdWith(ChatRequest.Mention... mentions) {
        return ChatCommand.builder().agentId("self-main").userId("u1")
                .mentions(List.of(mentions));
    }

    @Test
    @DisplayName("点名可读助手（即使不在委派清单）→ 注入 agent_spawn 指令")
    void mentionReadableAgentInjectsDirective() {
        Agent picked = new Agent();
        picked.setId("sub-a");
        picked.setName("智报助手");
        when(agentService.resolveForTurn("sub-a", null)).thenReturn(picked);
        when(agentService.consultCandidates("self-main")).thenReturn(List.of());

        String r = directive.mentionDirective(
                cmdWith(mention("agent", "sub-a", "智报助手")).build(), null, true, agentService);

        assertThat(r).contains("sub-a", "智报助手", "agent_spawn");
        verify(agentService, never()).consultCandidates("self-main");
    }

    @Test
    @DisplayName("先 @ 文档再 @ 助手：取的是助手那一位")
    void skipsNonAgentMentions() {
        Agent picked = new Agent();
        picked.setId("sub-a");
        when(agentService.resolveForTurn("sub-a", null)).thenReturn(picked);

        String r = directive.mentionDirective(cmdWith(
                mention("doc", "doc-1", "需求.docx"),
                mention("agent", "sub-a", "智报助手")).build(), null, true, agentService);

        assertThat(r).contains("sub-a").doesNotContain("doc-1");
    }

    @Test
    @DisplayName("点名当前作答方自己 → 不注入指令")
    void mentionSelfInjectsNothing() {
        assertThat(directive.mentionDirective(
                cmdWith(mention("agent", "self-main", "我自己")).build(), null, true, agentService))
                .isEmpty();
        verify(agentService, never()).resolveForTurn("self-main", null);
    }

    @Test
    @DisplayName("点名查无此人/已不可读 → 不注入指令")
    void mentionUnknownInjectsNothing() {
        when(agentService.resolveForTurn("ghost", null)).thenReturn(null);
        assertThat(directive.mentionDirective(
                cmdWith(mention("agent", "ghost", "幽灵助手")).build(), null, true, agentService))
                .isEmpty();
    }

    @Test
    @DisplayName("本轮不允许派遣（allowed=false）→ 不注入指令")
    void disallowedInjectsNothing() {
        Agent picked = new Agent();
        picked.setId("sub-a");
        assertThat(directive.mentionDirective(
                cmdWith(mention("agent", "sub-a", "智报助手")).build(), null, false, agentService))
                .isEmpty();
        verify(agentService, never()).resolveForTurn("sub-a", null);
    }
}
