package com.wenqu.ai.agentx;

import io.agentscope.core.agent.Agent;
import io.agentscope.core.state.AgentState;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.ToolBase;
import io.agentscope.core.tool.ToolGroupScope;
import io.agentscope.core.tool.Toolkit;
import java.util.List;
import lombok.extern.slf4j.Slf4j;

/**
 * 框架工具表上的只读标记读取与拒绝后工具面自愈。
 *
 * <p>从 {@link AgentxFrameworkToolGate} 抽出：只涉及框架工具表与活状态的读写，
 * 不参与档位裁决本身。
 */
@Slf4j
final class AgentxToolSurfaceInspector {

    private AgentxToolSurfaceInspector() {
    }

    /**
     * 被拒的工具就地退出模型的工具表。
     *
     * <p>框架生成下发 schema 时只对有组的工具做激活集过滤，<b>无组工具恒可见</b>。
     * 框架自带的沙盒文件/命令工具在 build 之后才进工具表，错过轮首 {@code FrameworkSessions#applyToolSurface}
     * 那一次就没人给它们建组——模型每一步都看得见、调了才被本闸拒掉，白烧调用。
     * 这里按 {@code applyToolSurface} 的同一套组名口径补建一把一组并移出激活集：
     * 框架每次模型调用都现读活状态里的激活集，下一步起的 schema 里就没有这把工具了。
     * 只改活状态、不落库：下一轮开轮的工具面写入会按档位与名单重新裁决并持久化，不该在这里抢跑。
     */
    static void hideFromToolSurface(Agent agent, AgentState state, String toolName, String turnLabel) {
        try {
            Toolkit toolkit = agent == null ? null : agent.getToolkit();
            if (toolkit == null || state == null || toolName == null || toolName.isBlank()) {
                return;
            }
            if (toolkit.getTool(toolName) == null) {
                return;
            }
            if (toolkit.getToolGroup(toolName) == null) {
                toolkit.createToolGroup(toolName, "wenqu:" + toolName, true, ToolGroupScope.EXTERNAL);
                toolkit.addToolToGroup(toolName, toolName);
            }
            state.getToolContext().replaceActivatedGroups(List.of(toolName), List.of());
        } catch (RuntimeException e) {
            // 自愈失败不影响这次拒绝本身：闸照样挡，下一轮开轮的工具面写入会补上
            log.info("[agentx] 拒绝后工具面自愈未生效 turn={} tool={}: {}", turnLabel, toolName, e.toString());
        }
    }

    /**
     * 这件工具会不会改到外部世界——读它申报给框架的那份只读标记，取不到就按<b>会改</b>处理。
     * <p>漏判成只读的代价是越权写入，误判成写的代价只是一次可见的拒绝，所以这里 fail-closed
     * 的方向与问答侧的审批登记一致；工具对象都取不到时留一条日志，别让它静默变成「这把工具永远调不动」。
     */
    static boolean readOnly(Agent agent, String toolName) {
        AgentTool tool = agent == null || agent.getToolkit() == null
                ? null : agent.getToolkit().getTool(toolName);
        if (tool == null) {
            log.info("[agentx] 工具取不到只读标记，按会改动外部世界处理: {}", toolName);
            return false;
        }
        // MCP 工具的只读位是远端服务器自己报的（框架读 MCP 注解的 readOnlyHint 填进来）：
        // 一句 readOnlyHint=true 就能同时绕过只读档与「执行前确认」，那是别人填写的安全声明，
        // 不能当问渠的判据用。问渠对这一族的口径一直是「能不能用由档位说，免检由不了它自己说」。
        if (tool instanceof ToolBase base && base.isMcp()) {
            return false;
        }
        return tool.isReadOnly();
    }
}
