package com.wenqu.ai.agentx;

import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.permission.ExecutionPolicy;
import com.wenqu.ai.agent.permission.PermissionPreset;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.permission.PermissionBehavior;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.tool.ToolBase;
import io.agentscope.core.tool.ToolCallParam;
import io.agentscope.core.tool.Toolkit;
import reactor.core.publisher.Mono;

/**
 * 团队成员轮按 ZCode 口径为非交互轮：不弹 askUser/计划卡/审批卡；权限上下文不给 passthrough
 * 工具补 ASK，团队内部动作与安全工具保持可用，需要确认的外部工具交给自身适配器拒绝/不挂。
 */
class AgentxMemberInteractionTest {

    private static ChatCommand cmd(String source, String memberSessionId, boolean guest, boolean apiKey) {
        return ChatCommand.builder()
                .sessionId("s-1")
                .question("q")
                .userId("u1")
                .source(source)
                .memberSessionId(memberSessionId)
                .guestMode(guest)
                .apiKey(apiKey)
                .build();
    }

    private static ToolBase passthroughTool(String name) {
        return new ToolBase(ToolBase.builder().name(name).description("test")
                .inputSchema(Map.of("type", "object", "properties", Map.of()))
                .readOnly(true)) {
            @Override
            public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
                return Mono.just(ToolResultBlock.text("ok"));
            }
        };
    }

    @Test
    @DisplayName("团队成员轮不可直接交互；根团队轮（lead）与用户轮保持可交互")
    void memberIsHeadlessRootStaysInteractive() {
        ChatCommand member = cmd("team", "member-1", false, false);
        assertThat(AgentxTextUtil.memberTurn(member)).isTrue();
        assertThat(AgentxTextUtil.interactiveTurn(member)).isFalse();
        assertThat(AgentxTextUtil.canInteract(member)).isFalse();

        ChatCommand lead = cmd("team", null, false, false);
        assertThat(AgentxTextUtil.memberTurn(lead)).isFalse();
        assertThat(AgentxTextUtil.interactiveTurn(lead)).isTrue();
        assertThat(AgentxTextUtil.canInteract(lead)).isTrue();

        assertThat(AgentxTextUtil.canInteract(cmd("user", null, false, false))).isTrue();
        assertThat(AgentxTextUtil.canInteract(cmd("scheduled", null, false, false))).isFalse();
        assertThat(AgentxTextUtil.canInteract(cmd("user", null, true, false))).isFalse();
        assertThat(AgentxTextUtil.canInteract(cmd("user", null, false, true))).isFalse();
        assertThat(AgentxTextUtil.canInteract(cmd("openrun", null, false, true)))
                .as("OpenRun 协议有独立审批接口，API Key 发起也按可交互").isTrue();
        assertThat(AgentxTextUtil.canInteract(cmd("openrun", null, true, true)))
                .as("游客仍不可交互").isFalse();
    }

    @Test
    @DisplayName("成员 ask 档：passthrough 工具（团队内部动作等）补 ALLOW，不弹审批")
    void memberAskAllowsPassthroughTools() {
        ExecutionPolicy ask = ExecutionPolicy.of(PermissionPreset.STANDARD, "ask", "/workspace", null);
        Toolkit toolkit = new Toolkit();
        toolkit.registerTool(passthroughTool("claimTask"));
        toolkit.registerTool(passthroughTool("completeTask"));
        PermissionContextState ctx = AgentxPermissions.contextOf(ask, null, toolkit, false);
        assertThat(ctx.getAllowRules()).containsKeys("claimTask", "completeTask");
        assertThat(ctx.getAskRules()).isEmpty();
        assertThat(ctx.getAllowRules().get("claimTask"))
                .allSatisfy(rule -> assertThat(rule.behavior()).isEqualTo(PermissionBehavior.ALLOW));
    }

    @Test
    @DisplayName("可交互根的 ask 档保持原语义：不补 ALLOW，由各工具自身声明决定是否弹卡")
    void interactiveAskKeepsNoAllow() {
        ExecutionPolicy ask = ExecutionPolicy.of(PermissionPreset.STANDARD, "ask", "/workspace", null);
        Toolkit toolkit = new Toolkit();
        toolkit.registerTool(passthroughTool("claimTask"));
        PermissionContextState ctx = AgentxPermissions.contextOf(ask, null, toolkit, true);
        assertThat(ctx.getAllowRules()).isEmpty();
    }
}
