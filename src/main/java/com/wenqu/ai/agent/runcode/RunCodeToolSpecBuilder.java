package com.wenqu.ai.agent.runcode;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.wenqu.ai.agent.tool.ToolDescriptor;
import com.wenqu.ai.agent.tool.ToolRegistry;
import com.wenqu.ai.agentx.FrameworkToolLabels;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 把工具回调转换成 Python 客户端可读的调用节。
 */
@Slf4j
class RunCodeToolSpecBuilder {

    private final ToolRegistry toolRegistry;

    RunCodeToolSpecBuilder(ToolRegistry toolRegistry) {
        this.toolRegistry = toolRegistry;
    }

    /** 工具回调 → Python 客户端的一节（参数名与说明都取自它自己的 inputSchema，脚本侧不必猜） */
    RunCodeBridge.Spec specOf(ToolCallback cb) {
        ToolDefinition def = cb.getToolDefinition();
        String name = def == null ? "" : def.name();
        String label = toolRegistry.find(name).map(ToolDescriptor::displayLabel)
                // 框架原生那几把没有描述符（名册只纳了它们申报只读的），展示名取自框架工具名册那一份，
                // 不在这里另抄一张表——否则脚本清单里出现的是 read_file 这种英文裸名
                .orElseGet(() -> {
                    String fw = FrameworkToolLabels.label(name);
                    return fw == null ? name : fw;
                });
        List<String> params = new ArrayList<>();
        Map<String, String> docs = new LinkedHashMap<>();
        List<String> required = new ArrayList<>();
        try {
            JSONObject schema = parseSchemaObject(def);
            if (schema != null) {
                JSONObject props = schema.getJSONObject("properties");
                if (props != null) {
                    collectPropertyDocs(props, params, docs);
                }
                collectRequired(schema, required);
            }
        } catch (Exception e) {
            // schema 解析失败不影响这次子调用能用什么：退化成"只给 call_tool，参数由模型自己按工具说明传"
            log.warn("[P3B] 工具 {} 的入参 schema 解析失败（脚本侧只走 call_tool）: {}", name, e.getMessage());
        }
        return new RunCodeBridge.Spec(name, label, List.copyOf(params),
                Map.copyOf(docs), List.copyOf(required));
    }

    private JSONObject parseSchemaObject(ToolDefinition def) {
        return def == null || def.inputSchema() == null
                ? null : JSON.parseObject(def.inputSchema());
    }

    private void collectPropertyDocs(JSONObject props, List<String> params, Map<String, String> docs) {
        for (String k : props.keySet()) {
            params.add(k);
            JSONObject p = props.getJSONObject(k);
            if (p != null && p.getString("description") != null) {
                docs.put(k, p.getString("description"));
            }
        }
    }

    private void collectRequired(JSONObject schema, List<String> required) {
        JSONArray req = schema.getJSONArray("required");
        if (req == null) {
            return;
        }
        for (Object o : req) {
            if (o != null) {
                required.add(String.valueOf(o));
            }
        }
    }
}
