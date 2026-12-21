package com.wenqu.ai.service.workflow;

import com.alibaba.cloud.ai.graph.OverAllState;
import com.wenqu.ai.common.BizException;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * 工作流控制类节点体：条件路由（含 loop 计数闸）、template 与 end 节点。
 *
 * <p>从 {@link WorkflowEngine} 拆出，收敛单类耦合与单方法复杂度。
 *
 * @author yuanke
 */
@Component
public class WorkflowControlNodes {

    // ----条件路由（condition 原语义 + loop 计数闸共用一个节点体）----

    /**
     * 路由节点体：按 config.branches 声明序求值，首个命中的分支键写进 state（wf:&lt;id&gt;.route），
     * 由出边动作映射目标。key=else 的分支视为兜底。全落空且无 else → fail-loud。
     * <p>loop 节点在同一体上叠加<b>迭代计数</b>：每次执行 loopCount+1（持久在 state，跨迭代累加），
     * 超过 config.maxLoops 即 fail-loud（编译期校验 maxLoops 声明 + 运行期计数 = 双闸；
     * 另有 recursionLimit 硬兜底）。
     */
    Function<OverAllState, WorkflowEngine.NodeOut> routerBody(WorkflowDsl.Node n, WorkflowRunCtx ctx,
                                                              boolean isLoop) {
        return state -> {
            Integer loopCount = isLoop ? nextLoopCount(n, state) : null;
            Map<String, Object> output = new LinkedHashMap<>();
            if (loopCount != null) {
                output.put("loopCount", loopCount);
            }
            List<Map<String, Object>> branches = branchesOf(n);
            Map<String, Object> refs = new LinkedHashMap<>();
            for (Map<String, Object> b : branches) {
                String key = String.valueOf(b.get("key"));
                String expr = b.get("expr") == null ? "" : String.valueOf(b.get("expr")).trim();
                if ("else".equals(key)) {
                    output.put("route", key);
                    return routeOut(n, output, key, "兜底分支");
                }
                for (String ref : WorkflowExprSupport.refsOf(b.get("expr"))) {
                    refs.put(ref, WorkflowExprSupport.resolveRef(ref, ctx, state));
                }
                boolean hit = evalBranch(n, isLoop, key, expr, refs);
                if (hit) {
                    output.put("route", key);
                    return routeOut(n, output, key, expr);
                }
            }
            throw new BizException((isLoop ? "循环节点" : "条件节点") + "「" + n.getId()
                    + "」所有分支均未命中且未声明 else 兜底分支");
        };
    }

    /** loop 节点迭代计数：超 maxLoops fail-loud；非 loop 返回 null。 */
    private static Integer nextLoopCount(WorkflowDsl.Node n, OverAllState state) {
        int maxLoops = WorkflowNodeConfig.cfgInt(n, "maxLoops", 5, 1, 100);
        int count = 1;
        try {
            Object prev = state.value(WorkflowExprSupport.nsKey(n.getId(), "loopCount")).orElse(null);
            if (prev instanceof Number num){ count = num.intValue() + 1; }
        } catch (Exception ignored) {
        }
        if (count > maxLoops) {
            throw new BizException("循环节点「" + n.getId() + "」已达最大迭代次数 " + maxLoops
                    + "（当前第 " + count + " 轮）——请检查回跳条件是否永远为真");
        }
        return count;
    }

    /** 单分支表达式求值（异常补节点与分支上下文）。 */
    private static boolean evalBranch(WorkflowDsl.Node n, boolean isLoop, String key, String expr,
                                      Map<String, Object> refs) {
        try {
            return WorkflowExpr.eval(expr, refs);
        } catch (BizException e) {
            throw new BizException((isLoop ? "循环节点" : "条件节点")
                + "「" + n.getId() + "」分支「" + key + "」：" + e.getMessage());
        }
    }

    private static WorkflowEngine.NodeOut routeOut(WorkflowDsl.Node n, Map<String, Object> output,
                                                   String key, String matchedExpr) {
        Map<String, Object> trace = new LinkedHashMap<>(output);   // loop 时带 loopCount
        trace.put("branch", key);
        trace.put("matched", WorkflowRunCtx.abbreviate(matchedExpr, 200));
        return new WorkflowEngine.NodeOut(output, null, null, trace);
    }

    /** config.branches：[{key, expr}, ...]（结构校验已保证声明与出边对账，这里只做形状兜底） */
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> branchesOf(WorkflowDsl.Node n) {
        Object v = n.getConfig() == null ? null : n.getConfig().get("branches");
        List<Map<String, Object>> out = new ArrayList<>();
        if (v instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> m){ out.add((Map<String, Object>) m); }
            }
        }
        return out;
    }

    // ----template ----

    /** 模板/变量聚合节点：多路输出拼 prompt——纯文本渲染，输出 {text}（多视角并行的汇总场景） */
    Function<OverAllState, WorkflowEngine.NodeOut> templateBody(WorkflowDsl.Node n, WorkflowRunCtx ctx) {
        return state -> {
            String text = WorkflowExprSupport.render(WorkflowNodeConfig.cfgStr(n, "template", true),
                    ref -> WorkflowExprSupport.resolveRef(ref, ctx, state));
            return WorkflowEngine.NodeOut.of(Map.of("text", text));
        };
    }

    // ----end ----

    /** 结束节点：渲染 config.outputs（值 = 模板或字面量）写进 state——到达路径与产出均可回放 */
    Function<OverAllState, WorkflowEngine.NodeOut> endBody(WorkflowDsl.Node n, WorkflowRunCtx ctx) {
        return state -> {
            Object outputs = n.getConfig() == null ? null : n.getConfig().get("outputs");
            Map<String, Object> rendered = new LinkedHashMap<>();
            if (outputs instanceof Map<?, ?> m) {
                for (Map.Entry<?, ?> e : m.entrySet()) {
                    String key = String.valueOf(e.getKey());
                    Object v = e.getValue();
                    rendered.put(key, v instanceof String s
                            ? WorkflowExprSupport.render(s, ref -> WorkflowExprSupport.resolveRef(ref, ctx, state))
                            : v);
                }
            }
            return WorkflowEngine.NodeOut.of(rendered);
        };
    }
}
