package com.wenqu.ai.service.workflow;

import com.alibaba.cloud.ai.graph.CompiledGraph;
import com.alibaba.cloud.ai.graph.OverAllState;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.service.retrieval.HybridRetrievalService.Hit;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * 工作流执行引擎：DSL → StateGraph 的<b>唯一翻译层</b>（上游 API 变动只改这里）。
 * <p>
 * <b>节点要点</b>：
 * <ul>
 *   <li>approval 采用<b>挂起-快照-短路重放</b>方案：节点落 PENDING 审批记录后抛
 *       {@link WorkflowSuspendException}，run 落 waiting_approval + 状态快照；
 *       审批接口按快照恢复（已完成节点短路回放，仅挂起节点及其下游真正执行），
 *       不依赖框架 checkpoint；</li>
 *   <li>loop 节点打破 DAG 限制：校验器只放行<b>源自 loop 节点</b>的回跳边，
 *       运行期 loopCount 计数 + maxSteps 双闸。</li>
 * </ul>
 * <p>
 * 结构决策（继承 SubAgentOrchestrator 的已验证结论）：图按次编译、动作闭包
 * {@link WorkflowRunCtx}；节点内身份/配置一律经 {@code withReplay} 显式重放；
 * 输出键按 {@code wf:<nodeId>.<key>} 命名进 state；条件类节点（condition/approval/loop）
 * 在节点体内裁决路由、出边动作只读映射。
 * <p>本类为对外门面，图翻译/节点体/运行时支持已拆给独立协作者。
 *
 * @author yuanke
 */
@Service
public class WorkflowEngine {

    /** 变量引用语法：{{nodeId.key}}（与校验器/表达式求值器同一口径） */
    public static final Pattern VAR_REF =
            Pattern.compile("\\{\\{\\s*([A-Za-z0-9_-]+)\\.([A-Za-z0-9_]+)\\s*\\}\\}");

    /**
     * 代码节点的上游数据注入路径：引擎进沙盒执行代码前，把<b>开始节点入参</b>（裸键，如 {@code question}）
     * 与<b>各节点输出</b>（{@code wf:<id>.<key>}）序列化成 JSON 写到该路径，代码自行读取——code 节点不做
     * {{}} 渲染，这是动态数据进入代码的唯一通道（契约固定：/tmp/wf_inputs.json）。
     */
    static final String CODE_INPUTS_PATH = "/tmp/wf_inputs.json";

    private final WorkflowGraphBuilder graphBuilder;
    private final WorkflowRuntimeSupport runtimeSupport;

    public WorkflowEngine(WorkflowGraphBuilder graphBuilder, WorkflowRuntimeSupport runtimeSupport) {
        this.graphBuilder = graphBuilder;
        this.runtimeSupport = runtimeSupport;
    }

    /**
     * 当前可编译执行的节点类型（start/end 虚实各半见 buildGraph）。
     */
    public static final List<String> EXECUTABLE = List.of(
            "start", "end", "llm", "retrieval", "condition",
            "http", "code", "subagent", "approval", "loop", "template",
            "skill", "mcp", "kb_write");

    /** 条件类（路由器）节点：出边携带分支键、节点体内裁决路由（condition/approval/loop 同范式） */
    public static final Set<String> ROUTER_TYPES = Set.of("condition", "approval", "loop");

    /** 节点输出在 state 中的键前缀：wf:&lt;nodeId&gt;.&lt;key&gt;（nodeId 不含 "."，键注入安全） */
    static String nsKey(String nodeId, String key) {
        return WorkflowExprSupport.nsKey(nodeId, key);
    }

    /** 编译 dry-run（校验接口用）：结构与类型门通过即图可编译，不执行 */
    public CompiledGraph compile(WorkflowDsl dsl) {
        return graphBuilder.compileDry(dsl);
    }

    /** 执行编译：节点动作闭包 ctx（trace 收集/身份重放/模型引用/恢复快照），recursionLimit 用本轮 maxSteps */
    public CompiledGraph compile(WorkflowDsl dsl, WorkflowRunCtx ctx) {
        return graphBuilder.compile(dsl, ctx);
    }

    // --------------------------------------------------------------------------------------------------
    // 节点执行体
    // --------------------------------------------------------------------------------------------------

    /** 节点体执行结果：output 进 state（裸键，包装层再加节点前缀）；traceOutput 只进 trace 不进 state */
    record NodeOut(Map<String, Object> output, Integer promptTokens, Integer completionTokens,
                           Object traceOutput) {
        public static NodeOut of(Map<String, Object> output) {
            return new NodeOut(output, null, null, output);
        }
    }

    /** 节点显式声明的低分阈值（config.minScore）；未声明返回 null = 跟随命中库的库级门 */
    private Double declaredMinScore(WorkflowDsl.Node n) {
        return WorkflowRetrievalNode.declaredMinScore(n);
    }

    /** 低分门：排序分（重排分??融合分，与主链路同口径）低于阈值的块剔除；阈值 ≤0 原样返回（公开纯函数，供用例直接验证） */
    public static List<Hit> filterByMinScore(List<Hit> hits, double minScore) {
        return filterByMinScore(hits, minScore, minScore, false);
    }

    /**
     * 低分门（分域双门 + 单侧约束，与主链路上下文填充同款语义）：
     * 重排分走 rerankGate；未重排（重排关闭/失败回退）的融合分走 fusionGate——两个分值域分布不同，
     * 一个绝对门不可能同时对两者成立；重排已实际执行时，未重排候选（超出重排区间的尾部）不得借融合门入场。
     * 两侧阈值都 ≤0 且重排未执行时原样返回（公开纯函数，供用例直接验证）。
     */
    public static List<Hit> filterByMinScore(List<Hit> hits, double rerankGate, double fusionGate,
        boolean rerankActive) {
        if (hits == null || hits.isEmpty()){ return hits; }
        if (rerankGate <= 0 && fusionGate <= 0 && !rerankActive){ return hits; }
        List<Hit> out = new ArrayList<>(hits.size());
        for (Hit h : hits) {
            if (rerankActive && h.rerankScore() == null){ continue; }
            double rankScore = h.rerankScore() != null ? h.rerankScore() : h.score();
            double gate = h.rerankScore() != null ? rerankGate : fusionGate;
            if (gate <= 0 || rankScore >= gate){ out.add(h); }
        }
        return out;
    }

    /** 本 run 的链深（事件触发派发时注入 inputs._wfChainDepth；手动/API/定时/智能体触发 = 0） */
    static int chainDepthOf(WorkflowRunCtx ctx) {
        return WorkflowExprSupport.chainDepthOf(ctx);
    }

    // --------------------------------------------------------------------------------------------------
    // 运行支持：身份/配置重放、变量解析渲染、输入快照、出参提取、模型预解析
    // --------------------------------------------------------------------------------------------------

    /** 模板渲染（节点体共用）：{{nodeId.key}} → 引用值（null → 空串） */
    static String render(String template, Function<String, Object> lookup) {
        return WorkflowExprSupport.render(template, lookup);
    }

    /** 模板/配置片段里的全部引用键（形如 "nodeId.key"，去重保序）——输入快照与条件求值共用 */
    static List<String> refsOf(Object v) {
        return WorkflowExprSupport.refsOf(v);
    }

    /**
     * 从终态提取结束节点出参：按 DSL 中 end 节点顺序收集 state 里该节点的输出键（wf:&lt;id&gt;.&lt;key&gt;）。
     * 未被执行到的 end（state 无其键）自然不出现——多 end 工作流按实际路径产出。
     */
    public Map<String, Object> extractOutputs(WorkflowDsl dsl, OverAllState finalState) {
        Map<String, Object> outputs = new LinkedHashMap<>();
        if (finalState == null){ return outputs; }
        for (WorkflowDsl.Node n : dsl.getNodes()) {
            if (!"end".equals(n.getType())){ continue; }
            Object outputsCfg = n.getConfig() == null ? null : n.getConfig().get("outputs");
            if (outputsCfg instanceof Map<?, ?> m) {
                for (Object k : m.keySet()) {
                    try {
                        finalState.value(nsKey(n.getId(), String.valueOf(k)))
                                .ifPresent(v -> outputs.put(String.valueOf(k), v));
                    } catch (Exception ignored) {
                        // 单键读取失败不拖垮整体出参
                    }
                }
            }
        }
        return outputs;
    }

    /**
     * run 前的模型预解析（fail-fast：不让模型问题拖到节点执行时才炸）：
     * llm 节点 config.modelRef 为空时回落触发者个人默认聊天模型；均无 → 报错引导配置。
     * 统一过 assertUsable（他人个人级供应商拒用）与类型判定（非 chat 引用拒用）。
     */
    public void resolveModels(WorkflowDsl dsl, WorkflowRunCtx ctx) {
        runtimeSupport.resolveModels(dsl, ctx);
    }

    /** 开始节点入参校验：required 且缺失（null/空串）→ fail-loud，逐项报 */
    public static void checkStartInputs(WorkflowDsl dsl, Map<String, Object> inputs) {
        Map<String, Object> provided = inputs == null ? Map.of() : inputs;
        for (WorkflowDsl.Node n : dsl.getNodes()) {
            if (!"start".equals(n.getType())){ continue; }
            Object cfg = n.getConfig() == null ? null : n.getConfig().get("inputs");
            if (!(cfg instanceof List<?> list)){ continue; }
            for (Object o : list) {
                if (!(o instanceof Map<?, ?> m)){ continue; }
                Object key = m.get("key");
                if (key == null){ continue; }
                boolean required = Boolean.TRUE.equals(m.get("required"));
                Object val = provided.get(String.valueOf(key));
                if (required && (val == null || (val instanceof String s && s.isBlank()))) {
                    throw new BizException("开始节点缺少必填入参「" + key + "」");
                }
            }
        }
    }
}
