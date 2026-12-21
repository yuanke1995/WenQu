package com.wenqu.ai.service.mcp;

import com.wenqu.ai.model.McpCallLog;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.extern.slf4j.Slf4j;

import java.time.LocalDateTime;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * MCP 调用审计（c_ai_mcp_call_log；从 {@link McpServerService} 抽出）。
 */
@Slf4j
final class McpAuditSupport {

    private McpAuditSupport() {
    }

    /**
     * 统一调用埋点：计时 → 执行 → 按 {@code isError}/异常判定结果 → 落一行调用日志。
     * 覆盖全部五个工具 handler（两类入口），是"谁在什么时候用哪个凭据调了哪个工具、
     * 成没成功、花了多久"的唯一记录点。
     * <p>
     * 日志写失败只告警不外抛：审计是旁路观察面，不能反过来打断外部客户端的正常调用；
     * 但告警必须显式出现在日志里，不允许静默吞掉。
     */
    /** 一次外部调用的审计上下文：渠道/工具/归属/凭据/来源 IP 与执行体。 */
    record AuditEntry(String channel, String tool, String ownerUid, String credentialRef,
                      String apiKeyId, String agentId, String ip,
                      Supplier<McpSchema.CallToolResult> body) {
    }

    static McpSchema.CallToolResult audit(McpServerService service, AuditEntry entry) {
        long start = System.currentTimeMillis();
        McpSchema.CallToolResult res;
        boolean success = false;   // 兜底初始化：Error 型异常直接穿 finally 时按失败记录
        String error = null;
        try {
            res = entry.body().get();
            success = !Boolean.TRUE.equals(res.isError());
            if (!success){ error = firstText(res); }
        } catch (RuntimeException e) {
            success = false;
            error = e.getMessage() == null || e.getMessage().isBlank()
                    ? e.getClass().getSimpleName() : e.getMessage();
            res = McpRequestSupport.toolError("调用处理异常: " + error);
        } finally {
            long cost = System.currentTimeMillis() - start;
            writeLog(service, entry, cost, success, error);
        }
        return res;
    }

    private static void writeLog(McpServerService service, AuditEntry entry, long cost,
                                 boolean success, String error) {
        try {
            McpCallLog row = new McpCallLog();
            row.setId(UUID.randomUUID().toString());
            row.setChannel(entry.channel());
            row.setToolName(entry.tool());
            row.setOwnerUid(entry.ownerUid());
            row.setCredentialRef(entry.credentialRef());
            row.setApiKeyId(entry.apiKeyId());
            row.setAgentId(entry.agentId());
            row.setCallerIp(entry.ip());
            row.setDurationMs(cost);
            row.setSuccess(success ? 1 : 0);
            row.setErrorMsg(error == null ? null : error.substring(0, Math.min(error.length(), 500)));
            row.setCreatedAt(LocalDateTime.now());
            service.mcpCallLogMapper().insert(row);
        } catch (Exception logEx) {
            log.warn("[MCP-AUDIT] 调用日志落库失败（不影响本次调用）: {}", logEx.getMessage());
        }
    }

    /** isError 结果里的首段文本（审计记录失败原因用） */
    private static String firstText(McpSchema.CallToolResult res) {
        try {
            if (res.content() == null || res.content().isEmpty()){ return "工具返回错误（无文本详情）"; }
            Object c = res.content().get(0);
            if (c instanceof McpSchema.TextContent tc){ return tc.text(); }
            return String.valueOf(c);
        } catch (Exception e) {
            return "工具返回错误（详情解析失败）";
        }
    }
}
