package com.wenqu.ai.service.agents;

import java.util.List;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.wenqu.ai.mapper.AgentMapper;
import com.wenqu.ai.mapper.AgentVersionMapper;
import com.wenqu.ai.model.Agent;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.service.knowledge.ResourceVisibilityService;
import com.wenqu.ai.service.config.ConfigService;
import com.wenqu.ai.service.org.RoleService;

/**
 * 派遣候选清单判据单测：{@code subAgentIds} 是运行时的派遣白名单，不是只给编排图看的声明。
 * <p>
 * 不起 Spring 上下文：Mapper/可见性全部 Mockito 假件。覆盖空清单默认拒绝（不派遣任何助手）、
 * 显式清单收窄、清单里已删除或读不到的 id 逐个跳过。@ 点名授权不在这份清单的判据里（由问答侧按点名 id 放行）。
 *
 * @author yuanke
 */
class AgentConsultCandidatesTest {

    private AgentMapper mapper;
    private ResourceVisibilityService visibility;
    private PlatformAgentLookup platformAgentLookup;
    private AgentService agentService;

    @BeforeEach
    void setUp() throws Exception {
        // LambdaQueryWrapper 依赖 MP 的 TableInfo lambda 缓存；纯单测无 MyBatis 上下文，手动补登记
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Agent.class);
        RequestUser.set("u1", null, "user");
        mapper = mock(AgentMapper.class);
        visibility = mock(ResourceVisibilityService.class);
        platformAgentLookup = mock(PlatformAgentLookup.class);
        when(visibility.canRead(any(), any())).thenReturn(true);
        com.wenqu.ai.service.httptool.HttpToolService httpToolService =
                mock(com.wenqu.ai.service.httptool.HttpToolService.class);
        AgentBindingService bindingService = mock(AgentBindingService.class);
        AgentAccessGuard accessGuard = new AgentAccessGuard(visibility, mock(RoleService.class));
        AgentVersionFacade versionFacade = new AgentVersionFacade(mapper,
                mock(AgentVersionMapper.class), mock(AgentVersionService.class), httpToolService,
                accessGuard, platformAgentLookup, bindingService);
        AgentWriteService writeService = new AgentWriteService(mapper,
                mock(com.wenqu.ai.mapper.AgentBindingMapper.class), bindingService,
                mock(AgentFieldMapper.class), versionFacade, httpToolService, accessGuard);
        agentService = new AgentService(platformAgentLookup, mapper, mock(ConfigService.class),
                httpToolService, bindingService, accessGuard, versionFacade, writeService);
    }

    private static Agent agent(String id, Integer isSubagent, String subAgentIds) {
        Agent a = new Agent();
        a.setId(id);
        a.setName(id);
        a.setCreatedBy("u1");
        a.setIsSubagent(isSubagent);
        a.setSubAgentIds(subAgentIds);
        return a;
    }

    private void givenRows(Agent... rows) {
        when(mapper.selectList(any())).thenReturn(List.of(rows));
    }

    @Test
    @DisplayName("空清单默认拒绝：不派遣任何助手（含可读主智能体与子智能体）")
    void emptyListDispatchesNobody() {
        Agent self = agent("main", 0, null);
        Agent otherMain = agent("other-main", 0, null);
        Agent sub = agent("sub", 1, null);
        givenRows(self, otherMain, sub);
        when(mapper.selectById("main")).thenReturn(self);

        List<Agent> out = agentService.consultCandidates("main");

        assertThat(out).isEmpty();
    }

    @Test
    @DisplayName("空清单且查不到自身（agentId 为空/不存在）同样不派遣")
    void emptyDeclaredWithUnknownSelfStillDenies() {
        Agent sub = agent("sub", 1, "main");
        givenRows(sub);

        assertThat(agentService.consultCandidates("")).isEmpty();
        assertThat(agentService.consultCandidates("missing")).isEmpty();
    }

    @Test
    @DisplayName("显式清单收窄：只派清单里的那几位")
    void declaredListNarrowsCandidates() {
        Agent self = agent("main", 0, "sub-a, sub-b");
        Agent subA = agent("sub-a", 1, null);
        Agent subB = agent("sub-b", 1, null);
        Agent subC = agent("sub-c", 1, null);
        givenRows(self, subA, subB, subC);
        when(mapper.selectById("main")).thenReturn(self);

        List<Agent> out = agentService.consultCandidates("main");

        assertThat(out).extracting(Agent::getId).containsExactlyInAnyOrder("sub-a", "sub-b");
    }

    @Test
    @DisplayName("清单里已删除的 id 逐个跳过，不拖累其余项")
    void danglingIdIsSkipped() {
        Agent self = agent("main", 0, "gone,sub-a");
        Agent subA = agent("sub-a", 1, null);
        givenRows(self, subA);
        when(mapper.selectById("main")).thenReturn(self);

        List<Agent> out = agentService.consultCandidates("main");

        assertThat(out).extracting(Agent::getId).containsExactly("sub-a");
    }

    @Test
    @DisplayName("清单里读不到的 id 跳过（白名单不越权）")
    void unreadableIdIsSkipped() {
        Agent self = agent("main", 0, "sub-a");
        Agent subA = agent("sub-a", 1, null);
        subA.setCreatedBy("someone-else");
        givenRows(self, subA);
        when(mapper.selectById("main")).thenReturn(self);
        when(visibility.canRead(any(), eq("someone-else"))).thenReturn(false);

        List<Agent> out = agentService.consultCandidates("main");

        assertThat(out).isEmpty();
    }
}
