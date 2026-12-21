package com.wenqu.ai.service.workflow;

import com.alibaba.cloud.ai.graph.CompileConfig;
import com.alibaba.cloud.ai.graph.CompiledGraph;
import com.alibaba.cloud.ai.graph.KeyStrategyFactory;
import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.StateGraph;
import com.alibaba.cloud.ai.graph.action.AsyncEdgeAction;
import com.alibaba.cloud.ai.graph.action.AsyncNodeAction;
import com.wenqu.ai.common.BizException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * 工作流 DSL → StateGraph 翻译协作者：校验门、节点/边翻译、条件边映射与节点包装（恢复短路/重试/trace）。
 *
 * <p>从 {@link WorkflowEngine} 拆出，收敛单类耦合与单方法复杂度。
 *
 * @author yuanke
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WorkflowGraphBuilder {

    private final WorkflowValidator validator;
    private final WorkflowNodeDispatcher dispatcher;

    /** 编译 dry-run（校验接口用）：结构与类型门通过即图可编译，不执行 */
    CompiledGraph compileDry(WorkflowDsl dsl) {
        return buildGraph(dsl, null, 100);
    }

    /** 执行编译：节点动作闭包 ctx（trace 收集/身份重放/模型引用/恢复快照），recursionLimit 用本轮 maxSteps */
    CompiledGraph compile(WorkflowDsl dsl, WorkflowRunCtx ctx) {
        return buildGraph(dsl, ctx, Math.max(1, ctx.maxSteps));
    }

    private CompiledGraph buildGraph(WorkflowDsl dsl, WorkflowRunCtx ctx, int maxSteps) {
        validateDsl(dsl);
        try {
            // 未注册键默认 REPLACE（OverAllState.updateState 源码口径）——节点输出键 wf:* 动态生长，无需预登记
            KeyStrategyFactory ksf = () -> new HashMap<>();
            StateGraph graph = new StateGraph("workflow", ksf);
            addNodes(graph, dsl, ctx);
            addEdges(graph, dsl);
            CompiledGraph compiled = graph.compile(CompileConfig.builder().recursionLimit(maxSteps).build());
            log.info("[WORKFLOW] DSL 编译通过：{} 节点 / {} 边（maxSteps={}）", dsl.getNodes()
                .size(), dsl.getEdges().size(), maxSteps);
            return compiled;
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException("图编译失败：" + e.getMessage());
        }
    }

    /** 结构校验 + 可执行类型门。 */
    private void validateDsl(WorkflowDsl dsl) {
        List<String> errors = validator.validate(dsl);
        if (!errors.isEmpty()) {
            throw new BizException("工作流校验未通过：" + String.join("；", errors));
        }
        for (WorkflowDsl.Node n : dsl.getNodes()) {
            if (!WorkflowEngine.EXECUTABLE.contains(n.getType())) {
                throw new BizException("节点「" + n.getId() + "」的类型 " + n.getType() + " 未注册");
            }
        }
    }

    /** 加真实节点（start 虚拟不加；end 也是真实节点：渲染 outputs 进 state）。 */
    private void addNodes(StateGraph graph, WorkflowDsl dsl, WorkflowRunCtx ctx) throws Exception {
        // ---- 真实节点（end 也是真实节点：渲染 outputs 进 state）----
        for (WorkflowDsl.Node n : dsl.getNodes()) {
            if ("start".equals(n.getType())){ continue; }// 虚拟：出边改从 START 出发// 虚拟：出边改从 START 出发
            graph.addNode(n.getId(), wrap(n, ctx, dispatcher.bodyOf(n, ctx)));
        }
    }

    /**
     * 边翻译：start 虚拟（出边从 START 出发）；end 是真实节点，end→END 终止边统一补；
     * 路由出边攒 mappings 后统一 addConditionalEdges（同一节点两种出边会被库拒）。
     */
    private void addEdges(StateGraph graph, WorkflowDsl dsl) throws Exception {
        // ---- 边翻译：start 虚拟（出边从 START 出发）；end 是真实节点，end→END 终止边统一补 ----
        Map<String, WorkflowDsl.Node> byId = new LinkedHashMap<>();
        for (WorkflowDsl.Node n : dsl.getNodes()){ byId.put(n.getId(), n); }
        for (WorkflowDsl.Node n : dsl.getNodes()) {
            if (!"end".equals(n.getType())){ continue; }
            graph.addEdge(n.getId(), StateGraph.END);
        }
        Set<String> translated = new LinkedHashSet<>();
        Map<String, Map<String, String>> condMappings = new LinkedHashMap<>();   // 路由节点 → branch→target
        for (WorkflowDsl.Edge e : dsl.getEdges()) {
            String fromType = byId.get(e.getFrom()).getType();
            if (WorkflowEngine.ROUTER_TYPES.contains(fromType)) {
                // 路由出边：不 addEdge，攒 mappings 后统一 addConditionalEdges（同一节点两种出边会被库拒）
                condMappings.computeIfAbsent(e.getFrom(), k -> new LinkedHashMap<>())
                        .put(e.getBranch(), e.getTo());
                continue;
            }
            addDirectEdge(graph, e, "start".equals(fromType) ? StateGraph.START : e.getFrom(), translated);
        }
        addConditionalEdges(graph, condMappings);
    }

    /** 无条件边：检测重复连线后 addEdge。 */
    private static void addDirectEdge(StateGraph graph, WorkflowDsl.Edge e, String from,
                                      Set<String> translated) throws Exception {
        if (!translated.add(from + ">" + e.getTo())) {
            throw new BizException("节点「" + e.getFrom() + "」有多条无条件出边指向「" + e.getTo()
                    + "」：重复连线（多个后继请改用条件分支区分路径）");
        }
        graph.addEdge(from, e.getTo());
    }

    /** 路由节点的条件边：路由键取自 state 的 wf:&lt;id&gt;.route。 */
    private static void addConditionalEdges(StateGraph graph,
                                            Map<String, Map<String, String>> condMappings) throws Exception {
        for (Map.Entry<String, Map<String, String>> en : condMappings.entrySet()) {
            graph.addConditionalEdges(en.getKey(),
                    AsyncEdgeAction.edge_async(state -> routeOf(en.getKey(), state)),
                    en.getValue());
        }
    }

    private static String routeOf(String nodeId, OverAllState state) {
        Object route = state.value(WorkflowExprSupport.nsKey(nodeId, "route")).orElse(null);
        if (route == null) {
            throw new BizException("路由节点「" + nodeId + "」未产出路由键（节点体未执行或未命中任何分支）");
        }
        return String.valueOf(route);
    }

    /**
     * 节点包装层：恢复短路 + 计时 + trace + 失败重试 + 输出键加节点前缀进 state。
     * <ul>
     *   <li><b>恢复短路</b>：resumeOutputs 含该节点（上次运行的快照）→ 直接回放输出，不执行节点体——
     *       人工审核恢复与失败检查点续跑时已完成节点零成本续跑；</li>
     *   <li><b>失败重试</b>：config.retries（0~3，默认 0）声明瞬时失败（LLM 网关抖动/HTTP 超时等）
     *       的自动重试次数——每次失败记一条 retrying trace（含第几次与原因），重试成功记 success trace；
     *       {@link WorkflowSuspendException}（人工审核挂起）不是失败，不重试；</li>
     *   <li>重试耗尽 fail-loud：记 failed trace 后上抛，让整轮 run 落 failed（带检查点快照）。</li>
     * </ul>
     */
    private AsyncNodeAction wrap(WorkflowDsl.Node n, WorkflowRunCtx ctx,
                                 Function<OverAllState, WorkflowEngine.NodeOut> body) {
        return AsyncNodeAction.node_async(state -> {
            if (ctx != null && ctx.resumeOutputs.containsKey(n.getId())) {
                return namespace(n.getId(), ctx.resumeOutputs.get(n.getId()));
            }
            long t0 = System.currentTimeMillis();
            // 并发可视化：节点开始事件（重试不重复回调；挂起/短路重放的节点不回调——它们不是"开始"）
            if (ctx != null){ ctx.nodeStart(n.getId(), n.getType()); }
            Map<String, Object> inputSnapshot = ctx == null ? Map.of()
                    : WorkflowExprSupport.inputSnapshot(n, ctx, state);
            int attempts = WorkflowNodeConfig.cfgInt(n, "retries", 0, 0, 3) + 1;
            Exception last = null;
            final long startMs = ctx == null ? 0 : t0 - ctx.t0;   // 执行起点偏移：历史页并行段重建用
            for (int attempt = 1; attempt <= attempts; attempt++) {
                try {
                    WorkflowEngine.NodeOut out = body.apply(state);
                    traceSuccess(new TraceSpan(ctx, n, inputSnapshot,
                            System.currentTimeMillis() - t0, startMs), out, attempt);
                    return namespace(n.getId(), out.output());
                } catch (WorkflowSuspendException e) {
                    if (ctx != null) {
                        ctx.trace(new WorkflowRunCtx.TraceEvent(n.getId(), n.getType(), "waiting",
                                inputSnapshot, e.traceOutput, System.currentTimeMillis() - t0,
                                startMs, null, null, null));
                    }
                    throw e;
                } catch (Exception e) {
                    last = e;
                    // 还有重试余量 → 记 retrying trace 进入下一轮；耗尽 → 落 failed trace 上抛
                    if (attempt < attempts) {
                        traceRetrying(new TraceSpan(ctx, n, inputSnapshot,
                                System.currentTimeMillis() - t0, startMs), attempt, attempts, e);
                        continue;
                    }
                }
            }
            traceFailed(new TraceSpan(ctx, n, inputSnapshot,
                    System.currentTimeMillis() - t0, startMs), attempts, last);
            throw last instanceof RuntimeException re ? re : new IllegalStateException(last);
        });
    }

    /** 节点 trace 的共享参数包：上下文、节点、输入快照与耗时/起点偏移。 */
    private record TraceSpan(WorkflowRunCtx ctx, WorkflowDsl.Node n,
                             Map<String, Object> inputSnapshot, long ms, long startMs) {
    }

    /** 成功 trace 与全量输出登记。 */
    private static void traceSuccess(TraceSpan span, WorkflowEngine.NodeOut out, int attempt) {
        WorkflowRunCtx ctx = span.ctx();
        if (ctx == null){ return; }
        WorkflowDsl.Node n = span.n();
        ctx.trace(new WorkflowRunCtx.TraceEvent(n.getId(), n.getType(), "success",
                span.inputSnapshot(), out.traceOutput(), span.ms(), span.startMs(),
                out.promptTokens(), out.completionTokens(),
                attempt > 1 ? "第 " + attempt + " 次尝试成功（前 " + (attempt - 1) + " 次失败已重试）" : null));
        ctx.fullOutputs.put(n.getId(), out.output());
    }

    /** 重试中的 trace。 */
    private static void traceRetrying(TraceSpan span, int attempt, int attempts, Exception e) {
        WorkflowRunCtx ctx = span.ctx();
        if (ctx == null){ return; }
        WorkflowDsl.Node n = span.n();
        ctx.trace(new WorkflowRunCtx.TraceEvent(n.getId(), n.getType(), "retrying",
                span.inputSnapshot(), null, span.ms(), span.startMs(), null, null,
                "第 " + attempt + " 次失败，重试中（共 " + (attempts - 1) + " 次重试）："
                        + WorkflowRunCtx.abbreviate(errorText(e), 300)));
    }

    /** 重试耗尽的 failed trace。 */
    private static void traceFailed(TraceSpan span, int attempts, Exception last) {
        WorkflowRunCtx ctx = span.ctx();
        if (ctx == null){ return; }
        WorkflowDsl.Node n = span.n();
        ctx.trace(new WorkflowRunCtx.TraceEvent(n.getId(), n.getType(), "failed",
                span.inputSnapshot(), null, span.ms(), span.startMs(), null, null,
                attempts > 1 && last != null
                        ? "重试 " + (attempts - 1) + " 次后仍失败：" + WorkflowRunCtx.abbreviate(errorText(last), 300)
                        : (last == null ? null : last.getMessage())));
    }

    private static String errorText(Exception e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }

    private static Map<String, Object> namespace(String nodeId, Map<String, Object> out) {
        Map<String, Object> namespaced = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : out.entrySet()) {
            if (e.getValue() != null){ namespaced.put(WorkflowExprSupport.nsKey(nodeId, e.getKey()), e.getValue()); }
        }
        return namespaced;
    }
}
