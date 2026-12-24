package com.wenqu.ai.agentx;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Component;
import com.wenqu.ai.agent.chat.ChatCommand;
import com.wenqu.ai.agent.chat.TurnRunBoard;
import com.wenqu.ai.agent.runcode.FrameworkToolCallback;
import com.wenqu.ai.agent.runcode.RunCodeSubCallRuntime;
import com.wenqu.ai.agent.runcode.RunCodeTurn;
import com.wenqu.ai.agent.runcode.RunCodeTurn.FrameworkInput;
import com.wenqu.ai.agent.tool.ToolRegistry;
import com.wenqu.ai.config.ConfigDefaults;
import com.wenqu.ai.engine.RunEventType;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.tool.ToolBase;
import io.agentscope.core.tool.Toolkit;
import lombok.RequiredArgsConstructor;

/**
 * run_code 子调用通道装配与运行面板生命周期。
 */
@Component
@RequiredArgsConstructor
class WenquAgentxRunCodeService {

    private final ToolRegistry toolRegistry;
    private final RunCodeSubCallRuntime subCall;
    private volatile WenquAgentxTools tools;

    /**
     * 每轮把脚本子调用通道重新装一遍：轮号、通道、台账、档位都是当轮的。
     * <p>工具面（{@code rawCallbacks}）在 build 期已随 {@link AgentxTurnSlot#surface()} 固定；
     * 实例复用时不能沿用建实例那一轮装好的 {@code RunCodeTurn}——那会把脚本进度与产物记到旧轮上。
     */
    public void ensureRunCodeTurn(AgentxTurnSlot slot, ChatCommand cmd) {
        AgentxTurnSlot.Turn t = slot.current();
        AgentxTurnSlot.Surface surface = slot.surface();
        if (t == null || !surface.runCodeMounted()) {
            return;
        }
        var turn = RunCodeTurn.ofFramework(
                new FrameworkInput(cmd.getSessionId(), t.turnId(),
                        cmd.getUserId(), new TurnRunBoard(), new HashMap<>(),
                        t.channel()::emitter, new AgentxToolTurnContext(tools, slot, cmd, surface)));
        t.hooks().runCode().turn(turn);
        // 「会不会问人」认的是问渠那条审批档（auto/ask/off），不是框架的 PermissionMode：
        // 框架 DEFAULT 下模型直调照样弹卡（那是看得见的逐项确认），但脚本里没有那个卡位。
        boolean asksHuman = AgentxApprovalRules.asksHuman(t.policy());
        List<ToolCallback> forScript = scriptCallbacks(surface, asksHuman);
        appendFrameworkReadOnlyTools(slot, cmd, t, forScript);
        subCall.prepareSubCallPipeline(turn, forScript);
        if (asksHuman) {
            t.channel().emit(RunEventType.WARN,
                    "脚本可调用的工具已按档位收窄：本轮要求执行前确认，而脚本里没有能答的人"
                            + "（需确认的那几把不进脚本清单；全自主档不受此限）");
        }
    }

    void bindTools(WenquAgentxTools tools) {
        this.tools = tools;
    }

    private List<ToolCallback> scriptCallbacks(AgentxTurnSlot.Surface surface, boolean asksHuman) {
        List<ToolCallback> forScript = new ArrayList<>();
        for (ToolCallback cb : surface.rawCallbacks()) {
            String name = cb.getToolDefinition() == null ? null : cb.getToolDefinition().name();
            if (name == null) {
                continue;
            }
            if (asksHuman && toolRegistry.requiresApproval(name)) {
                continue;
            }
            forScript.add(cb);
        }
        return forScript;
    }

    private void appendFrameworkReadOnlyTools(AgentxTurnSlot slot, ChatCommand cmd,
                                              AgentxTurnSlot.Turn t, List<ToolCallback> forScript) {
        // 框架原生的只读工具也进脚本名册（批量读文件、跨文件搜索、查记忆与会话日志——
        // 这些正是「一次模型往返换几十次脚本调用」要用的）。判据只用框架自己那份申报：
        // 只读=不改世界、框架侧免审批，扇出几十次也不会挂出一排没人点的确认卡；
        // 写文件/编辑/命令/交付/写长期记忆一把都不给（与「脚本里不给 execute」同一条理由）。
        var scriptToolkit = slot.toolkit();
        if (scriptToolkit == null) {
            return;
        }
        RuntimeContext rc = RuntimeContext.builder()
                .userId(cmd.getUserId() == null || cmd.getUserId().isBlank() ? "guest" : cmd.getUserId())
                .sessionId(cmd.getSessionId())
                .build();
        long subCallTimeoutMs = (long) ConfigDefaults.TOOL_RUNCODE_SUB_CALL_TIMEOUT_MS;
        for (String fwName : AgentxToolSurface.FRAMEWORK_SURFACE_TOOLS) {
            ToolCallback cb = frameworkReadOnlyCallback(t, scriptToolkit, fwName, rc, subCallTimeoutMs);
            if (cb != null) {
                forScript.add(cb);
            }
        }
    }

    private ToolCallback frameworkReadOnlyCallback(AgentxTurnSlot.Turn t, Toolkit toolkit, String fwName,
                                                   RuntimeContext rc, long subCallTimeoutMs) {
        var fwTool = toolkit.getTool(fwName);
        if (fwTool == null || !fwTool.isReadOnly()) {
            return null;
        }
        // 只读位要问得来路才算：MCP 那批是远端自己报的，不当问渠的判据（同 tierAllows）
        if (fwTool instanceof ToolBase base && base.isMcp()) {
            return null;
        }
        if (t.policy() != null && t.policy().denies(fwName)) {
            return null;
        }
        return new FrameworkToolCallback(fwTool, () -> rc, subCallTimeoutMs);
    }

    /**
     * run_code 起头：开这块扇出面板（每秒把在途与已完成合成一帧下发）。
     * <p>由引擎在工具卡转 running 时调用——面板的作用域是<b>一次运行</b>，两段脚本要各自复位。
     */
    public void beginRunCode(WenquAgentxTools.TurnHooks hooks) {
        var turn = hooks == null ? null : hooks.runCode().turn();
        if (turn != null) {
            subCall.startRunBoard(turn);
        }
    }

    /**
     * run_code 收尾：停掉 ticker，并交出卡片要带的两份看板数据（扇出清单 + 这次运行的结构化结果）。
     * <p>只带终态那一份、随卡片落库——刷新后仍然点得开。
     */
    public Map<String, Object> finishRunCodeCard(WenquAgentxTools.TurnHooks hooks) {
        var turn = hooks == null ? null : hooks.runCode().turn();
        if (turn == null) {
            return Map.of();
        }
        RunCodeSubCallRuntime.stopRunBoardTicker(turn);
        Map<String, Object> card = new HashMap<>();
        if (!turn.board().subCallLog.isEmpty()) {
            card.put("fanOut", subCall.buildFanOut(turn, false));
        }
        if (turn.board().runOutcome != null) {
            card.put("run", turn.board().runOutcome);
            turn.board().runOutcome = null;
        }
        return card;
    }
}
