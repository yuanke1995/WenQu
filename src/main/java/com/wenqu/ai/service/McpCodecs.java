package com.wenqu.ai.service;

import com.wenqu.ai.util.McpHeaders;
import io.modelcontextprotocol.client.McpSyncClient;

import com.wenqu.ai.model.UserMcp;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.mcp.SyncMcpToolCallback;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;


/**
 * MCP 调用结果塑形与错误解释的纯工具（从 {@link McpClientService} 抽出）。
 *
 * <p>无连接状态：失败信封、工具裸名、描述截断、异常链根因、连接指纹、连接关闭。
 * 与池代次管理（bumpToken/tokenCurrent 等持有 UserPool 的操作）分开，后者仍留在服务类。
 */
public final class McpCodecs {

    private McpCodecs() {}

    public static Map<String, Object> invokeFail(String error, long start) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", false);
        out.put("error", error);
        out.put("durationMs", System.currentTimeMillis() - start);
        return out;
    }

    /** 回调的裸工具名（MCP server 报的名字）：{@code SyncMcpToolCallback.getOriginalToolName()}。 */
    public static String originalToolName(ToolCallback c) {
        if (c instanceof SyncMcpToolCallback sync) return sync.getOriginalToolName();
        return c.getToolDefinition() == null ? null : c.getToolDefinition().name();
    }

    /** 工具描述截断（界面展开用，避免超长描述撑坏卡片） */
    public static String brief(String s) {
        if (s == null) return "";
        String one = s.replaceAll("\\s+", " ").trim();
        return one.length() > 100 ? one.substring(0, 100) + "…" : one;
    }

    /**
     * 取异常链最深一层的消息。SDK 把初始化/传输失败层层包装（如 "Client failed to initialize
     * by explicit API call" ← TimeoutException / McpTransportException），只打 getMessage()
     * 会丢掉真正的原因（本次排查 context7 超时即栽在这里），状态与日志都展示根因。
     */
    public static String rootMessage(Throwable e) {
        Throwable cur = e, cause = e.getCause();
        while (cause != null && cause != cur) {
            cur = cause;
            cause = cur.getCause();
        }
        String msg = cur.getMessage() == null ? cur.getClass().getSimpleName() : cur.getMessage();
        return msg.length() > 300 ? msg.substring(0, 300) + "…" : msg;
    }

    /** 服务连接配置（地址+类型+请求头摘要）：变了就必须重连，没变就沿用现有连接 */
    public static String specOf(UserMcp row) {
        String url = row.getUrl() == null ? "" : row.getUrl().trim();
        String type = row.getType() == null || row.getType().isBlank() ? "streamable" : row.getType().trim();
        return url + "|" + type.toLowerCase() + "|h:" + McpHeaders.digest(row.getHeaders());
    }

    /** 关闭一批已摘出池的连接（必须锁外调用）；单个关闭失败不影响其余 */
    public static void closeQuietly(List<McpSyncClient> clients) {
        for (McpSyncClient c : clients) {
            try {
                c.closeGracefully();
            } catch (Exception ignore) {
                // 关闭失败不影响重建/回收
            }
        }
    }

}
