package com.wenqu.ai.service;

import com.wenqu.ai.common.BizException;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * 工作流节点配置读取的纯工具（从 {@link WorkflowEngine} 抽出）。
 *
 * <p>统一「缺键/类型不对/范围钳制/必填 fail-loud」口径：画布落 boolean、手写 DSL 给 "1"/"true"
 * 等差异都在这里归一，节点执行体只拿最终值。无状态、不碰上下文与运行态。
 */
public final class WorkflowNodeConfig {

    private WorkflowNodeConfig() {}

    public static String cfgStr(WorkflowDsl.Node n, String key, boolean required) {
        Object v = n.getConfig() == null ? null : n.getConfig().get(key);
        String s = v == null ? "" : String.valueOf(v).trim();
        if (required && s.isEmpty()) {
            throw new BizException("节点「" + n.getId() + "」缺少必填配置 " + key);
        }
        return s;
    }

    public static int cfgInt(WorkflowDsl.Node n, String key, int dft, int min, int max) {
        Object v = n.getConfig() == null ? null : n.getConfig().get(key);
        int val = v instanceof Number num ? num.intValue() : dft;
        return Math.max(min, Math.min(max, val));
    }

    public static boolean cfgBool(WorkflowDsl.Node n, String key, boolean dft) {
        Object v = n.getConfig() == null ? null : n.getConfig().get(key);
        if (v == null) return dft;
        if (v instanceof Boolean b) return b;
        String s = String.valueOf(v).trim().toLowerCase();
        return "true".equals(s) || "1".equals(s);
    }

    public static Collection<String> kbIdsOf(WorkflowDsl.Node n) {
        Object v = n.getConfig() == null ? null : n.getConfig().get("kbIds");
        if (!(v instanceof List<?> list) || list.isEmpty()) return null;
        List<String> ids = new ArrayList<>();
        for (Object o : list) {
            if (o != null && !String.valueOf(o).isBlank()) ids.add(String.valueOf(o).trim());
        }
        return ids.isEmpty() ? null : ids;
    }
}
