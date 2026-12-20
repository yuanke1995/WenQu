package com.wenqu.ai.service.mcpapi;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.config.AdminGuard;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.mapper.McpCallLogMapper;
import com.wenqu.ai.model.McpCallLog;
import com.wenqu.ai.util.RequestUser;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** MCP 调用统计与管理员审计查询。 */
@Service
@RequiredArgsConstructor
public class McpCallLogWebService {

    private final McpCallLogMapper mcpCallLogMapper;
    private final AdminGuard adminGuard;

    public ResultJson selfStats(Integer days) {
        int d = Math.max(1, Math.min(30, days == null ? 7 : days));
        String uid = RequestUser.uid();
        LocalDateTime since = LocalDateTime.now().minusDays(d);

        List<Map<String, Object>> sums = mcpCallLogMapper.selectMaps(new QueryWrapper<McpCallLog>()
                .select("COUNT(*) AS total", "SUM(CASE WHEN success = 0 THEN 1 ELSE 0 END) AS failedCnt",
                        "ROUND(AVG(duration_ms)) AS avgMs")
                .eq("channel", "outbound").eq("owner_uid", uid).ge("created_at", since));
        Map<String, Object> sum = sums.isEmpty() ? Map.of() : sums.get(0);
        long total = num(sum.get("total"));
        long failed = num(sum.get("failedCnt"));
        long avgMs = num(sum.get("avgMs"));

        List<Map<String, Object>> byServerRaw = mcpCallLogMapper.selectMaps(new QueryWrapper<McpCallLog>()
                .select("credential_ref AS credRef", "COUNT(*) AS calls",
                        "SUM(CASE WHEN success = 0 THEN 1 ELSE 0 END) AS failedCnt",
                        "ROUND(AVG(duration_ms)) AS avgMs")
                .eq("channel", "outbound").eq("owner_uid", uid).ge("created_at", since)
                .groupBy("credential_ref").orderByDesc("calls"));
        List<Map<String, Object>> byServer = new ArrayList<>();
        for (Map<String, Object> r : byServerRaw) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("server", serverOfCredentialRef(str(r.get("credRef"))));
            m.put("calls", num(r.get("calls")));
            m.put("failed", num(r.get("failedCnt")));
            m.put("avgMs", num(r.get("avgMs")));
            byServer.add(m);
        }

        List<Map<String, Object>> byToolRaw = mcpCallLogMapper.selectMaps(new QueryWrapper<McpCallLog>()
                .select("tool_name AS toolName", "COUNT(*) AS calls",
                        "SUM(CASE WHEN success = 0 THEN 1 ELSE 0 END) AS failedCnt",
                        "ROUND(AVG(duration_ms)) AS avgMs")
                .eq("channel", "outbound").eq("owner_uid", uid).ge("created_at", since)
                .groupBy("tool_name").orderByDesc("calls").last("LIMIT 20"));
        List<Map<String, Object>> byTool = new ArrayList<>();
        for (Map<String, Object> r : byToolRaw) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("tool", bareToolName(str(r.get("toolName"))));
            m.put("calls", num(r.get("calls")));
            m.put("failed", num(r.get("failedCnt")));
            m.put("avgMs", num(r.get("avgMs")));
            byTool.add(m);
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("total", total);
        data.put("success", total - failed);
        data.put("failed", failed);
        data.put("avgMs", avgMs);
        data.put("byServer", byServer);
        data.put("byTool", byTool);
        return ResultJson.ok(data);
    }

    public ResultJson auditLogs(String channel, String tool, Integer success,
                                Integer page, Integer size, HttpServletRequest httpRequest) {
        requireAdmin(httpRequest);
        int p = Math.max(1, page == null ? 1 : page);
        int n = Math.min(100, Math.max(1, size == null ? 20 : size));
        LambdaQueryWrapper<McpCallLog> qw = new LambdaQueryWrapper<McpCallLog>()
                .orderByDesc(McpCallLog::getCreatedAt);
        if (channel != null && !channel.isBlank()) qw.eq(McpCallLog::getChannel, channel.trim());
        if (tool != null && !tool.isBlank()) qw.like(McpCallLog::getToolName, tool.trim());
        if (success != null) qw.eq(McpCallLog::getSuccess, success);
        long total = mcpCallLogMapper.selectCount(qw);
        qw.last("LIMIT " + (long) (p - 1) * n + ", " + n);
        List<McpCallLog> rows = mcpCallLogMapper.selectList(qw);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("total", total);
        data.put("page", p);
        data.put("size", n);
        data.put("rows", rows);
        return ResultJson.ok(data);
    }

    public ResultJson auditSummary(HttpServletRequest httpRequest) {
        requireAdmin(httpRequest);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("total", mcpCallLogMapper.selectCount(null));
        data.put("success", mcpCallLogMapper.selectCount(new LambdaQueryWrapper<McpCallLog>().eq(McpCallLog::getSuccess, 1)));
        data.put("failed", mcpCallLogMapper.selectCount(new LambdaQueryWrapper<McpCallLog>().eq(McpCallLog::getSuccess, 0)));
        QueryWrapper<McpCallLog> gw = new QueryWrapper<McpCallLog>()
                .select("tool_name AS toolName", "channel", "COUNT(*) AS cnt",
                        "SUM(CASE WHEN success = 0 THEN 1 ELSE 0 END) AS failCnt",
                        "ROUND(AVG(duration_ms)) AS avgMs")
                .groupBy("tool_name", "channel")
                .orderByDesc("cnt")
                .last("LIMIT 20");
        data.put("byTool", mcpCallLogMapper.selectMaps(gw));
        return ResultJson.ok(data);
    }

    /** 出站凭据指代 mcp:{uid}/{服务名} → 服务名（服务名本身不允许含 /） */
    private static String serverOfCredentialRef(String ref) {
        if (ref == null || ref.isBlank()) return "";
        int slash = ref.lastIndexOf('/');
        return slash >= 0 && slash < ref.length() - 1 ? ref.substring(slash + 1) : ref;
    }

    /** Spring AI callback 名带短前缀（现为 w_q_，历史值 wen_qu_）：统计展示回裸名 */
    private static String bareToolName(String name) {
        if (name == null) return "";
        for (String p : new String[]{"w_q_", "wen_qu_"}) {
            if (name.startsWith(p)) return name.substring(p.length());
        }
        return name;
    }

    private static long num(Object v) {
        return v instanceof Number n ? n.longValue() : 0L;
    }

    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v);
    }

    private void requireAdmin(HttpServletRequest request) {
        if (!adminGuard.requirePermission(request, "mcp:read")) {
            throw new BizException(403, "仅管理员可查看 MCP 调用审计");
        }
    }
}
