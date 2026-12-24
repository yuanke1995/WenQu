package com.wenqu.ai.agentx;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.alibaba.fastjson2.JSON;
import io.agentscope.harness.agent.tools.ToolsConfig;

/**
 * 把工作区 {@code .wenqu/tools.json} 的 allow / deny 应用到本轮工具面：<b>只收窄，不放宽</b>。
 * allow 取与当前允许集合的交集；deny 从允许集合里去掉。非法 JSON 只记警告并忽略。
 */
final class AgentxWorkspaceToolsJson {

    private AgentxWorkspaceToolsJson() {
    }

    static ToolsConfig apply(ToolsConfig base, String json) {
        if (json == null || json.isBlank()){ return base; }
        try {
            var o = JSON.parseObject(json);
            if (o == null){ return base; }
            List<String> allow = base.getAllow() == null ? null : new ArrayList<>(base.getAllow());
            if (allow == null){ return base; }
            allow = applyAllow(allow, o.getJSONArray("allow"));
            allow = applyDeny(allow, o.getJSONArray("deny"));
            base.setAllow(allow);
            mergeMcpServers(base, o.getJSONObject("mcpServers"));
            return base;
        } catch (RuntimeException e) {
            org.slf4j.LoggerFactory.getLogger(AgentxWorkspaceToolsJson.class)
                    .warn("[agentx] .wenqu/tools.json 解析失败（忽略）: {}", e.getMessage());
            return base;
        }
    }

    /** tools.json 的 mcpServers：不覆盖服务端已经挂过的同名 server（只新增）。 */
    private static void mergeMcpServers(ToolsConfig base, com.alibaba.fastjson2.JSONObject servers) {
        if (servers == null || servers.isEmpty()){ return; }
        Map<String, io.agentscope.harness.agent.tools.McpServerConfig> merged =
                base.getMcpServers() == null ? new LinkedHashMap<>() : new LinkedHashMap<>(base.getMcpServers());
        for (String name : servers.keySet()) {
            if (merged.containsKey(name)){ continue; }
            try {
                var cfg = JSON.parseObject(String.valueOf(servers.get(name)),
                        io.agentscope.harness.agent.tools.McpServerConfig.class);
                if (cfg != null) { merged.put(name, cfg); }
            } catch (RuntimeException e) {
                org.slf4j.LoggerFactory.getLogger(AgentxWorkspaceToolsJson.class)
                        .warn("[agentx] .wenqu/tools.json mcpServers.{} 解析失败（跳过）: {}", name, e.getMessage());
            }
        }
        base.setMcpServers(merged);
    }

    private static List<String> applyAllow(List<String> allow, com.alibaba.fastjson2.JSONArray fileAllow) {
        if (fileAllow == null || fileAllow.isEmpty()){ return allow; }
        Set<String> names = new HashSet<>();
        for (Object x : fileAllow) {
            if (x != null) { names.add(String.valueOf(x)); }
        }
        allow.retainAll(names);
        return allow;
    }

    private static List<String> applyDeny(List<String> allow, com.alibaba.fastjson2.JSONArray fileDeny) {
        if (fileDeny == null){ return allow; }
        for (Object x : fileDeny) {
            if (x != null) { allow.remove(String.valueOf(x)); }
        }
        return allow;
    }
}
