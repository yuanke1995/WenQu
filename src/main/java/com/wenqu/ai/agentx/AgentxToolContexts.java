package com.wenqu.ai.agentx;

import com.wenqu.ai.agent.runcode.RunCodeSubCallRuntime;
import com.wenqu.ai.engine.RunEventType;
import com.wenqu.ai.service.agents.PresentArtifactTool;
import com.wenqu.ai.service.sandbox.SandboxTools;
import com.wenqu.ai.service.agents.TodoService;
import com.wenqu.ai.service.agents.ToolSpillService;
import com.alibaba.fastjson2.JSON;

import java.util.HashMap;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;

/**
 * 工具调用的「本轮落点」上下文拼装（从 {@link WenquAgentxTools} 抽出）。
 *
 * <p>两块落点必须都显式透传，不能静默回落：
 * <ul>
 *   <li>{@link #sandboxContext}：权限档位、输出增量、基建异常、大输出外溢、run_code 子调用回程。
 *       工具跑在容器回程线程上，缺一项就是「看着没在跑」或「故障静默」。</li>
 *   <li>{@link #withBaseContext}：这一轮是谁、哪条会话。跨线程读不到 {@code RequestUser}，
 *       缺了就建不出沙盒——而它<b>绝不</b>静默回落 SYSTEM 建沙盒（那是越权归属）。</li>
 * </ul>
 *
 * <p>拆出来的理由：这是「把当轮运行时数据交给工具」的唯一出口，键名与语义必须成对出现，
 * 集中一处才能保证每个族拿到的落点是同一套。
 */
final class AgentxToolContexts {

    private final ToolSpillService toolSpillService;
    private final RunCodeSubCallRuntime subCall;
    private final AgentxTodoWriter todoWriter;

    AgentxToolContexts(ToolSpillService toolSpillService, RunCodeSubCallRuntime subCall,
                       AgentxTodoWriter todoWriter) {
        this.toolSpillService = toolSpillService;
        this.subCall = subCall;
        this.todoWriter = todoWriter;
    }

    /**
     * 沙盒工具的本轮落点，四个都给：权限档位（写入是否落在允许区）、输出增量（转成
     * {@code tool_output} 帧，前端「看着它跑」）、基建异常（登记到本轮 {@code InfraTrack} 供
     * {@code tool/result} 定性 + 转成 {@code warn} 帧，与命令退出码非 0 是两回事）、
     * 大输出外溢（截断前把整份原文落盘，卡片才有「查看完整输出」）。
     * 载荷一律交给 fastjson 序列化——沙盒输出里出现引号与换行是常态。
     */
    Map<String, Object> sandboxContext(String toolName, AgentxTurnSlot.Turn t) {
        WenquAgentxTools.TurnHooks hooks = t.hooks();
        Map<String, Object> m = new HashMap<>();
        m.put(SandboxTools.CTX_SANDBOX_POLICY, t.policy());
        // run_code 的子调用回程：每轮在 ensureRunCodeTurn 里现装（没建出来时工具自己会回一句可见降级）
        var rcTurn = hooks.runCode().turn();
        if (rcTurn != null) {
            m.put(SandboxTools.CTX_RUN_CODE_BRIDGE, subCall.runCodeBridge(rcTurn));
        }
        m.put(SandboxTools.CTX_SPILL,
                (BiFunction<String, String, String>)
                        (name, text) -> toolSpillService.spill(hooks.sessionId(), hooks.userId(), name, text));
        m.put(SandboxTools.CTX_SPILL_REPORT,
                (BiConsumer<String, String>)
                        (name, spillId) -> hooks.spills().offer(name + "|" + spillId));
        m.put(SandboxTools.CTX_OUTPUT_SINK,
                (Consumer<String>) delta -> t.channel().emit(RunEventType.TOOL_OUTPUT,
                        JSON.toJSONString(Map.of("name", toolName,
                                "delta", delta == null ? "" : delta))));
        m.put(SandboxTools.CTX_INFRA_ERROR_SINK,
                (Consumer<String>) msg -> {
                    // 基建故障登记到本轮：引擎在紧接着的那次 tool/result 定性时取走，该工具卡落 error。
                    // WARN 帧同时发一条——排查时聊天流里也能看见这次故障。
                    t.hooks().infra().mark(toolName, msg);
                    t.channel().emit(RunEventType.WARN, "沙盒基建异常：" + msg);
                });
        return m;
    }

    /**
     * 每次调用都带上「这一轮是谁、哪条会话、这一轮的清单往哪写」。沙盒与产物族按前两个键取会话归属
     * （{@code PresentArtifactTool.CTX_SESSION_ID/CTX_USER_ID}）：跨线程读不到 {@code RequestUser}，
     * 缺了就建不出沙盒——而它必须显式透传，绝不静默回落 SYSTEM 建沙盒（那是越权归属）。
     * <p>任务清单写入器同样放在这份共用落点上：主链路的 {@code toolContext} 就是全族一张表，
     * 按族挂会漏（{@code writeTodo} 属任务清单族而不是内置族）。
     */
    Map<String, Object> withBaseContext(AgentxTurnSlot.Turn t, Map<String, Object> perFamily) {
        WenquAgentxTools.TurnHooks hooks = t.hooks();
        Map<String, Object> m = new HashMap<>(perFamily);
        m.putIfAbsent(PresentArtifactTool.CTX_SESSION_ID, hooks.sessionId());
        m.putIfAbsent(PresentArtifactTool.CTX_USER_ID, hooks.userId() == null ? "" : hooks.userId());
        m.putIfAbsent(TodoService.CTX_TODO, todoWriter.of(t.channel(), hooks));
        return m;
    }
}
