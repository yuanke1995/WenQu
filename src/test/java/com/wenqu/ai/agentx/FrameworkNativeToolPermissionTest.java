package com.wenqu.ai.agentx;

import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import com.wenqu.ai.agent.permission.ExecutionPolicy;
import com.wenqu.ai.agent.permission.PermissionPreset;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.permission.PermissionBehavior;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.permission.PermissionDecision;
import io.agentscope.core.permission.PermissionEngine;
import io.agentscope.core.tool.ToolBase;
import io.agentscope.core.tool.ToolCallParam;
import io.agentscope.core.tool.Toolkit;
import reactor.core.publisher.Mono;

/**
 * 免确认 ALLOW 由工具自身 {@code checkPermissions} 声明驱动（而非问渠维护工具名名单）：
 * <ul>
 *   <li>passthrough（把决定权交给框架默认分支）→ 免确认档补 ALLOW，不再弹卡；</li>
 *   <li>自带 ASK/DENY/ALLOW → 尊重工具主张，不补 ALLOW。</li>
 * </ul>
 * 这样框架新增/改名任何工具都按自身声明自动适配，不需要回来同步名单。
 */
class FrameworkNativeToolPermissionTest {

    /** 模拟框架反射注册的 @Tool：继承 ToolBase 默认 checkPermissions（passthrough）。 */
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

    /** 模拟 plan_exit：工具自身恒返回不带 safety 理由的 ASK。 */
    private static ToolBase alwaysAskTool(String name) {
        return new ToolBase(ToolBase.builder().name(name).description("test")
                .inputSchema(Map.of("type", "object", "properties", Map.of()))
                .readOnly(false)) {
            @Override
            public Mono<PermissionDecision> checkPermissions(Map<String, Object> input,
                                                             PermissionContextState context) {
                return Mono.just(PermissionDecision.ask("submit plan for approval"));
            }

            @Override
            public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
                return Mono.just(ToolResultBlock.text("ok"));
            }
        };
    }

    private static ToolBase askTool(String name) {
        return alwaysAskTool(name);
    }

    private static Toolkit toolkitWith(ToolBase... tools) {
        Toolkit toolkit = new Toolkit();
        for (ToolBase tool : tools) {
            toolkit.registerTool(tool);
        }
        return toolkit;
    }

    private static PermissionBehavior decision(PermissionContextState ctx, ToolBase tool) {
        PermissionDecision d = new PermissionEngine(ctx).checkPermission(tool, Map.of()).block();
        assertThat(d).isNotNull();
        return d.getBehavior();
    }

    @Test
    @DisplayName("passthrough 工具：auto 档补 ALLOW；ask 档保持默认确认")
    void passthroughToolFollowsApprovalMode() {
        Toolkit toolkit = toolkitWith(passthroughTool("session_search"));
        ExecutionPolicy auto = ExecutionPolicy.of(PermissionPreset.STANDARD, "auto", "/workspace", "execute");
        PermissionContextState autoCtx = AgentxPermissions.contextOf(auto, null, toolkit);
        assertThat(decision(autoCtx, passthroughTool("session_search"))).isEqualTo(PermissionBehavior.ALLOW);

        ExecutionPolicy ask = ExecutionPolicy.of(PermissionPreset.STANDARD, "ask", "/workspace", "execute");
        PermissionContextState askCtx = AgentxPermissions.contextOf(ask, null, toolkit);
        assertThat(decision(askCtx, passthroughTool("session_search"))).isEqualTo(PermissionBehavior.ASK);
    }

    @Test
    @DisplayName("按名禁用仍然优先：免确认规则不能把被禁的工具放回来")
    void denyRuleStillWins() {
        Toolkit toolkit = toolkitWith(passthroughTool("session_search"));
        ExecutionPolicy policy = ExecutionPolicy.of(PermissionPreset.STANDARD, "auto", "/workspace", "session_search");
        PermissionContextState ctx = AgentxPermissions.contextOf(policy, null, toolkit);
        assertThat(decision(ctx, passthroughTool("session_search"))).isEqualTo(PermissionBehavior.DENY);
    }

    @Test
    @DisplayName("ask 档无黑名单（上下文 trivial）也必须弹卡：显式补 ASK 规则，避免框架走 PASSTHROUGH 捷径放行")
    void askModeWithoutDenyRulesStillAsks() {
        Toolkit toolkit = toolkitWith(passthroughTool("session_search"));
        // 无 deny 规则：若不加 ask 规则，context 就是 trivial——框架跳过 PermissionEngine、
        // 直调 ToolBase.checkPermissions 得 PASSTHROUGH 后当「无意见」放行，审批卡不会出现。
        ExecutionPolicy policy = ExecutionPolicy.of(PermissionPreset.STANDARD, "ask", "/workspace", null);
        PermissionContextState ctx = AgentxPermissions.contextOf(policy, null, toolkit);
        assertThat(ctx.isTrivial()).isFalse();
        assertThat(ctx.getAskRules()).containsKey("session_search");
        assertThat(ctx.getAllowRules()).isEmpty();
        assertThat(decision(ctx, passthroughTool("session_search"))).isEqualTo(PermissionBehavior.ASK);
    }

    @Test
    @DisplayName("工具自带 ASK（如 plan_exit）：auto 档也不补 ALLOW，其确认卡不被吞")
    void selfDeclaredAskIsRespected() {
        Toolkit toolkit = toolkitWith(askTool("plan_exit"), passthroughTool("session_search"));
        ExecutionPolicy policy = ExecutionPolicy.of(PermissionPreset.STANDARD, "auto", "/workspace", "execute");
        PermissionContextState ctx = AgentxPermissions.contextOf(policy, null, toolkit);

        // 恒 ASK 工具没有被补 ALLOW；走 PermissionEngine 时其 ASK 保留
        assertThat(ctx.getAllowRules()).doesNotContainKey("plan_exit");
        assertThat(ctx.getAllowRules()).containsKey("session_search");
        assertThat(decision(ctx, askTool("plan_exit"))).isEqualTo(PermissionBehavior.ASK);
        assertThat(decision(ctx, passthroughTool("session_search"))).isEqualTo(PermissionBehavior.ALLOW);
    }

    @Test
    @DisplayName("完全权限档 + 显式 ask：mode 回 DEFAULT，passthrough 工具仍走确认不被拒")
    void autonomousWithExplicitAskAsks() {
        Toolkit toolkit = toolkitWith(passthroughTool("session_search"));
        ExecutionPolicy policy = ExecutionPolicy.of(PermissionPreset.AUTONOMOUS, "ask", "/workspace", "execute");
        PermissionContextState ctx = AgentxPermissions.contextOf(policy, null, toolkit);
        assertThat(decision(ctx, passthroughTool("session_search"))).isEqualTo(PermissionBehavior.ASK);
    }

    @Test
    @DisplayName("完全权限档（autonomous，无显式 ask）：passthrough 工具放行不被 DONT_ASK 拒")
    void autonomousPresetAllowsPassthrough() {
        Toolkit toolkit = toolkitWith(passthroughTool("session_search"));
        ExecutionPolicy policy = ExecutionPolicy.of(PermissionPreset.AUTONOMOUS, null, "/workspace", null);
        PermissionContextState ctx = AgentxPermissions.contextOf(policy, null, toolkit);
        assertThat(decision(ctx, passthroughTool("session_search"))).isEqualTo(PermissionBehavior.ALLOW);
    }
}
