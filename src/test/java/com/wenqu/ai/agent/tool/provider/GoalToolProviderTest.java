package com.wenqu.ai.agent.tool.provider;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.wenqu.ai.agent.tool.ToolMountContext;
import com.wenqu.ai.model.Goal;
import com.wenqu.ai.service.agents.PresentArtifactTool;
import com.wenqu.ai.service.goal.GoalService;

/** create_goal 模型工具：挂载判据与直接人类轮证明/参数校验/GoalService 透传。 */
class GoalToolProviderTest {

    private GoalService goalService;
    private GoalToolProvider provider;

    @BeforeEach
    void setUp() {
        goalService = mock(GoalService.class);
        @SuppressWarnings("unchecked")
        org.springframework.beans.factory.ObjectProvider<GoalService> lazy =
                mock(org.springframework.beans.factory.ObjectProvider.class);
        when(lazy.getObject()).thenReturn(goalService);
        provider = new GoalToolProvider(lazy);
    }

    private static Map<String, Object> ctx(boolean human) {
        Map<String, Object> m = new HashMap<>();
        m.put(PresentArtifactTool.CTX_SESSION_ID, "s1");
        m.put(PresentArtifactTool.CTX_USER_ID, "u1");
        m.put(GoalToolProvider.CTX_AGENT_ID, "ag1");
        m.put(GoalToolProvider.CTX_DIRECT_HUMAN, human);
        return m;
    }

    @Test
    @DisplayName("非直接人类轮拒绝创建")
    void rejectsNonHuman() {
        String out = provider.createGoal("整理材料", new ToolContext(ctx(false)));
        assertTrue(out.contains("只能在用户直接发起的顶层对话"), out);
        verify(goalService, org.mockito.Mockito.never()).start(any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("正常创建：透传 GoalService.start 并回紧凑 JSON")
    void createsGoal() {
        Goal g = new Goal();
        g.setId("g1");
        g.setObjective("整理材料");
        when(goalService.start(eq("s1"), eq("u1"), eq("ag1"), eq("整理材料"), eq(null))).thenReturn(g);
        String out = provider.createGoal("整理材料", new ToolContext(ctx(true)));
        assertTrue(out.contains("\"goalId\":\"g1\""), out);
        assertTrue(out.contains("整理材料"), out);
    }

    @Test
    @DisplayName("已有目标等业务异常转可读错误文本")
    void mapsBusinessError() {
        when(goalService.start(any(), any(), any(), any(), any()))
                .thenThrow(new IllegalStateException("这条会话已有目标，先改它、继续它或删除它"));
        String out = provider.createGoal("整理材料", new ToolContext(ctx(true)));
        assertTrue(out.contains("已有目标"), out);
    }

    @Test
    @DisplayName("挂载判据：非直接人类轮/未开目标模式/总闸关时不挂")
    void mountGuards() {
        ToolMountContext human = mock(ToolMountContext.class,
                org.mockito.Answers.CALLS_REAL_METHODS);
        when(human.masterOn()).thenReturn(true);
        when(human.directHumanTurn()).thenReturn(true);
        when(human.goalEnabled()).thenReturn(true);
        when(human.approvalOff()).thenReturn(false);
        when(human.guestMode()).thenReturn(false);
        assertFalse(provider.callbacks(human).isEmpty());

        ToolMountContext guest = mock(ToolMountContext.class, org.mockito.Answers.CALLS_REAL_METHODS);
        when(guest.masterOn()).thenReturn(true);
        when(guest.directHumanTurn()).thenReturn(false);
        when(guest.guestMode()).thenReturn(false);
        assertTrue(provider.callbacks(guest).isEmpty());

        ToolMountContext goalOff = mock(ToolMountContext.class, org.mockito.Answers.CALLS_REAL_METHODS);
        when(goalOff.masterOn()).thenReturn(true);
        when(goalOff.directHumanTurn()).thenReturn(true);
        when(goalOff.goalEnabled()).thenReturn(false);
        when(goalOff.guestMode()).thenReturn(false);
        assertTrue(provider.callbacks(goalOff).isEmpty());
    }

    @Test
    @DisplayName("描述符声明与 @Tool 名一致")
    void descriptor() {
        assertEquals("create_goal", provider.descriptors().get(0).name());
        ToolCallback[] cbs = org.springframework.ai.support.ToolCallbacks.from(provider.holder());
        assertEquals(1, cbs.length);
        assertEquals("create_goal", cbs[0].getToolDefinition().name());
    }

    private void assertEquals(Object expected, Object actual) {
        org.junit.jupiter.api.Assertions.assertEquals(expected, actual);
    }
}
