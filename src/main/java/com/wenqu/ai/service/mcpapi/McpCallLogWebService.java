package com.wenqu.ai.service.mcpapi;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.wenqu.ai.common.BizException;
import com.wenqu.ai.config.AdminGuard;
import com.wenqu.ai.dto.McpAuditQuery;
import com.wenqu.ai.dto.ResultJson;
import com.wenqu.ai.mapper.McpCallLogMapper;
import com.wenqu.ai.model.McpCallLog;
import com.wenqu.ai.util.RequestUser;
import com.wenqu.ai.vo.mcp.McpAuditPageVo;
import com.wenqu.ai.vo.mcp.McpAuditSummaryVo;
import com.wenqu.ai.vo.mcp.McpSelfStatsVo;
import com.wenqu.ai.vo.mcp.McpServerStatVo;
import com.wenqu.ai.vo.mcp.McpToolStatVo;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** MCP 调用统计与管理员审计查询。 */
@Service
@RequiredArgsConstructor
public class McpCallLogWebService {

    private final McpCallLogMapper mcpCallLogMapper;
    private final AdminGuard adminGuard;

    public ResultJson<McpSelfStatsVo> selfStats(Integer days) {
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
        List<McpServerStatVo> byServer = new ArrayList<>();
        for (Map<String, Object> r : byServerRaw) {
            byServer.add(new McpServerStatVo(serverOfCredentialRef(str(r.get("credRef"))),
                    num(r.get("calls")), num(r.get("failedCnt")), num(r.get("avgMs"))));
        }

        List<Map<String, Object>> byToolRaw = mcpCallLogMapper.selectMaps(new QueryWrapper<McpCallLog>()
                .select("tool_name AS toolName", "COUNT(*) AS calls",
                        "SUM(CASE WHEN success = 0 THEN 1 ELSE 0 END) AS failedCnt",
                        "ROUND(AVG(duration_ms)) AS avgMs")
                .eq("channel", "outbound").eq("owner_uid", uid).ge("created_at", since)
                .groupBy("tool_name").orderByDesc("calls").last("LIMIT 20"));
        List<McpToolStatVo> byTool = new ArrayList<>();
        for (Map<String, Object> r : byToolRaw) {
            byTool.add(new McpToolStatVo(bareToolName(str(r.get("toolName"))),
                    num(r.get("calls")), num(r.get("failedCnt")), num(r.get("avgMs"))));
        }
        return ResultJson.ok(new McpSelfStatsVo(total, total - failed, failed, avgMs, byServer, byTool));
    }

    public ResultJson<McpAuditPageVo> auditLogs(McpAuditQuery query, HttpServletRequest httpRequest) {
        requireAdmin(httpRequest);
        String channel = query.getChannel();
        String tool = query.getTool();
        Integer success = query.getSuccess();
        int p = Math.max(1, query.getPage() == null ? 1 : query.getPage());
        int n = Math.min(100, Math.max(1, query.getSize() == null ? 20 : query.getSize()));
        LambdaQueryWrapper<McpCallLog> qw = new LambdaQueryWrapper<McpCallLog>()
                .orderByDesc(McpCallLog::getCreatedAt);
        if (channel != null && !channel.isBlank()){ qw.eq(McpCallLog::getChannel, channel.trim()); }
        if (tool != null && !tool.isBlank()){ qw.like(McpCallLog::getToolName, tool.trim()); }
        if (success != null){ qw.eq(McpCallLog::getSuccess, success); }
        long total = mcpCallLogMapper.selectCount(qw);
        qw.last("LIMIT " + (long) (p - 1) * n + ", " + n);
        List<McpCallLog> rows = mcpCallLogMapper.selectList(qw);
        return ResultJson.ok(new McpAuditPageVo(total, p, n, List.copyOf(rows)));
    }

    public ResultJson<McpAuditSummaryVo> auditSummary(HttpServletRequest httpRequest) {
        requireAdmin(httpRequest);
        long total = mcpCallLogMapper.selectCount(null);
        long ok = mcpCallLogMapper.selectCount(new LambdaQueryWrapper<McpCallLog>().eq(McpCallLog::getSuccess, 1));
        long failed = mcpCallLogMapper.selectCount(new LambdaQueryWrapper<McpCallLog>().eq(McpCallLog::getSuccess, 0));
        QueryWrapper<McpCallLog> gw = new QueryWrapper<McpCallLog>()
                .select("tool_name AS toolName", "channel", "COUNT(*) AS cnt",
                        "SUM(CASE WHEN success = 0 THEN 1 ELSE 0 END) AS failCnt",
                        "ROUND(AVG(duration_ms)) AS avgMs")
                .groupBy("tool_name", "channel")
                .orderByDesc("cnt")
                .last("LIMIT 20");
        return ResultJson.ok(new McpAuditSummaryVo(total, ok, failed, mcpCallLogMapper.selectMaps(gw)));
    }

    /** 出站凭据指代 mcp:{uid}/{服务名} → 服务名（服务名本身不允许含 /） */
    private static String serverOfCredentialRef(String ref) {
        if (ref == null || ref.isBlank()){ return ""; }
        int slash = ref.lastIndexOf('/');
        return slash >= 0 && slash < ref.length() - 1 ? ref.substring(slash + 1) : ref;
    }

    /** Spring AI callback 名带短前缀（现为 w_q_，历史值 wen_qu_）：统计展示回裸名 */
    private static String bareToolName(String name) {
        if (name == null){ return ""; }
        for (String p : new String[]{"w_q_", "wen_qu_"}) {
            if (name.startsWith(p)){ return name.substring(p.length()); }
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
