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
import io.agentscope.core.permission.PermissionMode;
import io.agentscope.core.tool.ToolBase;
import io.agentscope.core.tool.ToolCallParam;
import io.agentscope.core.tool.Toolkit;
import reactor.core.publisher.Mono;

/** 问渠档位 → 框架 PermissionContextState 的契约：模式、按名 deny、免确认 ALLOW 不各自漂移。 */
class AgentxPermissionsTest {

    private static ExecutionPolicy policy(PermissionPreset preset, String denyCsv) {
        return ExecutionPolicy.of(preset, "auto", "/workspace", denyCsv);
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

    private static Toolkit toolkitWith(String... names) {
        Toolkit toolkit = new Toolkit();
        for (String name : names) {
            toolkit.registerTool(passthroughTool(name));
        }
        return toolkit;
    }

    @Test
    @DisplayName("三档映射到 EXPLORE/DEFAULT/DONT_ASK，且不使用 BYPASS")
    void modes() {
        assertThat(AgentxPermissions.modeOf(policy(PermissionPreset.RESEARCH, null))).isEqualTo(PermissionMode.EXPLORE);
        assertThat(AgentxPermissions.modeOf(policy(PermissionPreset.STANDARD, null))).isEqualTo(PermissionMode.DEFAULT);
        assertThat(AgentxPermissions.modeOf(policy(PermissionPreset.AUTONOMOUS, null)))
                .isEqualTo(PermissionMode.DONT_ASK);
    }

    @Test
    @DisplayName("toolDeny 落成框架 DENY 规则，不在执行侧另抄名单")
    void denyRules() {
        PermissionContextState ctx = AgentxPermissions.contextOf(
                policy(PermissionPreset.STANDARD, "grep_files,wen_qugithub_search"));
        assertThat(ctx.getDenyRules()).containsKeys("grep_files", "wen_qugithub_search");
        assertThat(ctx.getDenyRules().get("grep_files"))
                .allSatisfy(rule -> assertThat(rule.behavior()).isEqualTo(PermissionBehavior.DENY));
    }

    @Test
    @DisplayName("游客授权 MCP 名单把 RESEARCH 提到 DEFAULT，空名单保持 EXPLORE")
    void guestMcpAllow() {
        assertThat(AgentxPermissions.modeOf(policy(PermissionPreset.RESEARCH, null), java.util.Set.of("github")))
                .isEqualTo(PermissionMode.DEFAULT);
        assertThat(AgentxPermissions.modeOf(policy(PermissionPreset.RESEARCH, null), java.util.Set.of()))
                .isEqualTo(PermissionMode.EXPLORE);
    }

    @Test
    @DisplayName("免确认档给工具表里 passthrough 工具补 ALLOW；ask 档不发")
    void allowRulesFollowApprovalMode() {
        Toolkit toolkit = toolkitWith("session_search", "memory_search", "search_knowledge");
        ExecutionPolicy auto = ExecutionPolicy.of(PermissionPreset.STANDARD, "auto", "/workspace", "execute");
        PermissionContextState autoCtx = AgentxPermissions.contextOf(auto, null, toolkit);
        assertThat(autoCtx.getAllowRules()).containsKeys("session_search", "memory_search", "search_knowledge");
        assertThat(autoCtx.getAllowRules().get("session_search"))
                .allSatisfy(rule -> assertThat(rule.behavior()).isEqualTo(PermissionBehavior.ALLOW));
        assertThat(autoCtx.getDenyRules()).containsKey("execute");

        ExecutionPolicy ask = ExecutionPolicy.of(PermissionPreset.STANDARD, "ask", "/workspace", null);
        assertThat(AgentxPermissions.contextOf(ask, null, toolkit).getAllowRules()).isEmpty();

        // 禁用档（off）不是执行前确认：副作用族装配期已不挂，其余工具不该冒确认卡
        ExecutionPolicy off = ExecutionPolicy.of(PermissionPreset.STANDARD, "off", "/workspace", null);
        assertThat(AgentxPermissions.contextOf(off, null, toolkit).getAllowRules()).containsKey("session_search");
    }

    @Test
    @DisplayName("完全权限档：无显式 ask 走 DONT_ASK+免确认；显式 ask 回 DEFAULT 可问人")
    void autonomousMode() {
        Toolkit toolkit = toolkitWith("session_search");
        ExecutionPolicy autonomousAsk = ExecutionPolicy.of(PermissionPreset.AUTONOMOUS, "ask", "/workspace", null);
        assertThat(AgentxPermissions.modeOf(autonomousAsk)).isEqualTo(PermissionMode.DEFAULT);
        assertThat(AgentxPermissions.contextOf(autonomousAsk, null, toolkit).getAllowRules()).isEmpty();

        ExecutionPolicy autonomousAuto = ExecutionPolicy.of(PermissionPreset.AUTONOMOUS, null, "/workspace", null);
        assertThat(AgentxPermissions.modeOf(autonomousAuto)).isEqualTo(PermissionMode.DONT_ASK);
        assertThat(AgentxPermissions.contextOf(autonomousAuto, null, toolkit).getAllowRules())
                .containsKey("session_search");
    }

    @Test
    @DisplayName("免确认口径与业务侧 asksHuman 严格互补（含 autonomous+ask 与 off）")
    void noConfirmationComplementsAsksHuman() {
        for (PermissionPreset preset : PermissionPreset.values()) {
            for (String mode : new String[]{null, "", "auto", "ask", "off"}) {
                ExecutionPolicy p = ExecutionPolicy.of(preset, mode, "/workspace", null);
                assertThat(AgentxPermissions.noConfirmation(p))
                        .as("preset=%s mode=%s", preset, mode)
                        .isEqualTo(!AgentxApprovalRules.asksHuman(p));
            }
        }
    }
}
