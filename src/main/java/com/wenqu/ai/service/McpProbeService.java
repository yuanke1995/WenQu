package com.wenqu.ai.service;

import com.wenqu.ai.mapper.UserMcpMapper;
import com.wenqu.ai.model.UserMcp;
import com.wenqu.ai.util.McpHeaders;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MCP 服务的「先测再存」探测（从 {@link McpClientService} 抽出）。
 *
 * <p>探测连接<b>不落配置、不进该用户的连接池</b>：连上取一次工具清单即关闭。
 * 这样填错地址时不需要「先保存、再回来删」。
 *
 * <p>拆出来的理由：这是一条完全独立的短生命周期链路（建连 → initialize → listTools → 关闭），
 * 与常驻连接池的增量对齐/代次/退避重试没有任何共享状态。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class McpProbeService {

    private final UserMcpMapper userMcp;
    private final ConfigCryptoService cryptoService;

    /**
     * 临时连接测试：连上取工具清单即关闭。
     *
     * @param headersJson 本次显式填写的请求头（明文 JSON，已由 Controller 校验）；为空时若给了
     *                    {@code serverId} 则取该服务已保存的凭据——编辑态回显只有键名、拿不到明文，
     *                    不这样「测试连接」会对已存凭据的服务必然失败
     */
    public Map<String, Object> probe(String url, String type, String headersJson, boolean headersExplicit,
                                     String uid, String serverId,
                                     java.util.function.BiFunction<String, Map<String, String>, McpSyncClient> connector) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (url == null || url.isBlank()) {
            out.put("available", false);
            out.put("error", "地址为空");
            return out;
        }
        String t = (type == null || type.isBlank()) ? "streamable" : type;
        McpSyncClient client = null;
        try {
            client = connector.apply(url.trim(), resolveHeaders(headersJson, headersExplicit, uid, serverId));
            client.initialize();
            List<Map<String, String>> tools = new ArrayList<>();
            for (McpSchema.Tool tool : client.listTools().tools()) {
                tools.add(Map.of("name", tool.name(), "description", McpCodecs.brief(tool.description())));
            }
            out.put("available", true);
            out.put("tools", tools);
            out.put("toolCount", tools.size());
            return out;
        } catch (Exception e) {
            out.put("available", false);
            out.put("error", e.getMessage() == null ? "连接失败" : e.getMessage());
            return out;
        } finally {
            if (client != null) {
                try {
                    client.closeGracefully();
                } catch (Exception ignore) {
                    // 探测用连接，关闭失败无需处理
                }
            }
        }
    }

    /**
     * 探测用的请求头：显式传了 headers 就以它为准（空对象=明确不带凭据），
     * 没传才回落到本人已保存的服务凭据。
     */
    private Map<String, String> resolveHeaders(String headersJson, boolean headersExplicit,
                                               String uid, String serverId) {
        if (headersExplicit) return headersJson == null ? Map.of() : McpHeaders.parse(headersJson);
        if (serverId == null || serverId.isBlank() || uid == null || uid.isBlank()) return Map.of();
        try {
            UserMcp row = userMcp.selectById(serverId);
            if (row == null || !uid.equals(row.getUid())) return Map.of();
            return McpTransports.headersOf(row.getHeaders(), cryptoService);
        } catch (Exception e) {
            return Map.of();
        }
    }
}
