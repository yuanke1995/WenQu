package com.wenqu.ai.service.workflow;

import com.alibaba.cloud.ai.graph.OverAllState;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;

/**
 * 工作流表达式/引用解析协作者：变量引用解析、模板渲染、引用键收集、节点输入快照与配置序列化小工具。
 *
 * <p>从 {@link WorkflowEngine} 拆出，收敛单类耦合与单方法复杂度。
 *
 * @author yuanke
 */
final class WorkflowExprSupport {

    private WorkflowExprSupport() {
    }

    /** 节点输出在 state 中的键前缀：wf:&lt;nodeId&gt;.&lt;key&gt;（nodeId 不含 "."，键注入安全） */
    static String nsKey(String nodeId, String key) {
        return "wf:" + nodeId + "." + key;
    }

    /** 引用解析（渲染与输入快照共用）：start.* 取入参，其余取 state 里目标节点的输出键 */
    static Object resolveRef(String ref, WorkflowRunCtx ctx, OverAllState state) {
        int dot = ref.indexOf('.');
        String owner = ref.substring(0, dot);
        String key = ref.substring(dot + 1);
        if (WorkflowValidator.START_SEMANTIC.equals(owner)) {
            return ctx.inputs.get(key);
        }
        try {
            return state.value(nsKey(owner, key)).orElse(null);
        } catch (Exception e) {
            return null;   // state 异常按缺值渲染为空（校验器已在结构期拦过悬空引用）
        }
    }

    /** 模板渲染（节点体共用）：{{nodeId.key}} → 引用值（null → 空串） */
    static String render(String template, java.util.function.Function<String, Object> lookup) {
        if (template == null || template.isEmpty()){ return template; }
        Matcher m = WorkflowEngine.VAR_REF.matcher(template);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            Object v = lookup.apply(m.group(1) + "." + m.group(2));
            m.appendReplacement(sb, Matcher.quoteReplacement(v == null ? "" : String.valueOf(v)));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /** 模板/配置片段里的全部引用键（形如 "nodeId.key"，去重保序）——输入快照与条件求值共用 */
    static List<String> refsOf(Object v) {
        List<String> out = new ArrayList<>();
        collectRefs(v, out);
        return out;
    }

    private static void collectRefs(Object v, List<String> out) {
        if (v instanceof String s) {
            Matcher m = WorkflowEngine.VAR_REF.matcher(s);
            while (m.find()) {
                String ref = m.group(1) + "." + m.group(2);
                if (!out.contains(ref)){ out.add(ref); }
            }
        } else if (v instanceof Map<?, ?> map) {
            for (Object o : map.values()){ collectRefs(o, out); }
        } else if (v instanceof List<?> list) {
            for (Object o : list){ collectRefs(o, out); }
        }
    }

    /** 节点输入快照：配置声明的每个引用 → 渲染时刻的值（trace 展示"这一步拿到的输入"） */
    static Map<String, Object> inputSnapshot(WorkflowDsl.Node n, WorkflowRunCtx ctx, OverAllState state) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        for (String ref : refsOf(n.getConfig())) {
            snapshot.put(ref, WorkflowRunCtx.truncateForTrace(resolveRef(ref, ctx, state), 200));
        }
        return snapshot;
    }

    /** 本 run 的链深（事件触发派发时注入 inputs._wfChainDepth；手动/API/定时/智能体触发 = 0） */
    static int chainDepthOf(WorkflowRunCtx ctx) {
        Object v = ctx == null || ctx.inputs == null ? null : ctx.inputs.get("_wfChainDepth");
        if (v instanceof Number num){ return Math.max(0, num.intValue()); }
        if (v instanceof String s && s.matches("\\d+")){ return Math.max(0, Integer.parseInt(s)); }
        return 0;
    }

    /** MCP 参数模板：config.args（Map 或 [{key,value}] 列表）逐值渲染 {{node.key}}；键为参数名 */
    static Map<String, Object> renderArgs(WorkflowDsl.Node n, WorkflowRunCtx ctx, OverAllState state) {
        Object raw = n.getConfig() == null ? null : n.getConfig().get("args");
        Map<String, Object> out = new LinkedHashMap<>();
        if (raw instanceof Map<?, ?> m) {
            for (Map.Entry<?, ?> e : m.entrySet()) {
                if (e.getKey() == null){ continue; }
                out.put(String.valueOf(e.getKey()), renderValue(e.getValue(), ctx, state));
            }
        } else if (raw instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> m && m.get("key") != null) {
                    out.put(String.valueOf(m.get("key")), renderValue(m.get("value"), ctx, state));
                }
            }
        }
        return out;
    }

    /** 参数值渲染：字符串做 {{node.key}} 替换；数字/布尔原样保留（JSON 类型不丢） */
    private static Object renderValue(Object v, WorkflowRunCtx ctx, OverAllState state) {
        if (v instanceof String s){ return render(s, ref -> resolveRef(ref, ctx, state)); }
        return v;
    }

    /** 字符串列表配置（数组或逗号分隔；去空去重保序） */
    static List<String> cfgStrList(WorkflowDsl.Node n, String key) {
        Object v = n.getConfig() == null ? null : n.getConfig().get(key);
        List<String> out = new ArrayList<>();
        if (v instanceof List<?> list) {
            for (Object o : list) {
                String s = o == null ? "" : String.valueOf(o).trim();
                if (!s.isEmpty() && !out.contains(s)){ out.add(s); }
            }
        } else if (v != null) {
            for (String part : String.valueOf(v).split(",")) {
                String s = part.trim();
                if (!s.isEmpty() && !out.contains(s)){ out.add(s); }
            }
        }
        return out;
    }
}
